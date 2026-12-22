package com.narezany.nexo;

import android.content.Context;
import android.os.Build;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class Ffmpeg {
    private static volatile String binPath = null;
    private static volatile boolean checked = false;
    private static volatile String version = "";
    private static final Object LOCK = new Object();

    private Ffmpeg() {}

    public interface LineListener { void onLine(String line); }

    public static class Result {
        public int code;
        public String output = "";
        public boolean timedOut = false;
        public boolean ok() { return code == 0 && !timedOut; }
    }

    public static class MediaInfo {
        public boolean hasVideo, hasAudio;
        public String videoCodec = "", audioCodec = "";
        public long durationMs = 0;
        public int width = 0, height = 0;
    }

    public static String path() {
        if (checked) return binPath;
        synchronized (LOCK) {
            if (checked) return binPath;
            checked = true;
            try {
                Context ctx = NexoApp.get();
                File dir = new File(ctx.getApplicationInfo().nativeLibraryDir);
                File f = new File(dir, "libffmpeg.so");
                if (!f.exists()) {
                    File alt = new File(dir, "libffmpeg.so");
                    if (alt.exists()) f = alt;
                }
                if (f.exists()) {
                    if (!f.canExecute()) f.setExecutable(true, false);
                    if (f.canExecute()) {
                        binPath = f.getAbsolutePath();
                    }
                }
                if (binPath == null) {
                    // fallback: copia para files/bin (funciona em aparelhos mais antigos; em Android 10+ pode ser bloqueado)
                    File out = new File(ctx.getFilesDir(), "bin/ffmpeg");
                    File bundled = new File(dir, "libffmpeg.so");
                    if (bundled.exists()) {
                        if (!out.getParentFile().exists()) out.getParentFile().mkdirs();
                        Storage.copy(bundled, out);
                        out.setExecutable(true, false);
                        if (out.canExecute()) binPath = out.getAbsolutePath();
                    }
                }
                if (binPath != null) {
                    Result r = runRaw(binPath, new String[]{"-version"}, 10000, null);
                    if (r.code == 0) {
                        String[] lines = r.output.split("\\r?\\n");
                        version = lines.length > 0 ? lines[0] : "ffmpeg";
                    } else {
                        LogBus.e("FFmpeg", "binário encontrado mas não executou (código " + r.code + "): " + Fmt.truncate(r.output, 300));
                        binPath = null;
                    }
                } else {
                    LogBus.e("FFmpeg", "binário ffmpeg não encontrado em " + dir.getAbsolutePath());
                }
            } catch (Throwable t) {
                LogBus.e("FFmpeg", "falha ao localizar ffmpeg: " + Fmt.humanError(t));
            }
            return binPath;
        }
    }

    public static void reset() {
        synchronized (LOCK) { checked = false; binPath = null; version = ""; }
    }

    public static boolean available() { return path() != null; }

    public static String version() {
        path();
        return version;
    }

    public static String statusText() {
        String p = path();
        return p == null ? "indisponível" : "pronto";
    }

    public static Result run(String[] args, long timeoutMs, LineListener listener) {
        String p = path();
        if (p == null) {
            Result r = new Result();
            r.code = -1;
            r.output = "ffmpeg indisponível";
            return r;
        }
        return runRaw(p, args, timeoutMs, listener);
    }

    private static Result runRaw(String bin, String[] args, long timeoutMs, LineListener listener) {
        Result res = new Result();
        Process proc = null;
        StringBuilder all = new StringBuilder();
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(bin);
            for (String a : args) cmd.add(a);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            proc = pb.start();
            final Process fp = proc;
            Thread killer = null;
            if (timeoutMs > 0) {
                killer = new Thread(() -> {
                    try { Thread.sleep(timeoutMs); fp.destroy(); } catch (Exception ignored) { }
                }, "ffmpeg-timeout");
                killer.setDaemon(true);
                killer.start();
            }
            try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8), 8192)) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (all.length() < 200000) all.append(line).append('\n');
                    if (listener != null) {
                        try { listener.onLine(line); } catch (Exception ignored) { }
                    }
                }
            }
            boolean finished = proc.waitFor(timeoutMs > 0 ? Math.max(1000, timeoutMs) : 10, TimeUnit.MILLISECONDS);
            if (!finished) {
                res.timedOut = true;
                proc.destroyForcibly();
            } else {
                res.code = proc.exitValue();
            }
            res.output = all.toString();
            return res;
        } catch (Exception e) {
            res.code = -1;
            res.output = all + "\n" + Fmt.humanError(e);
            return res;
        } finally {
            if (proc != null && proc.isAlive()) proc.destroy();
        }
    }

    private static final Pattern P_DUR = Pattern.compile("Duration:\\s*(\\d+):(\\d+):(\\d+(?:\\.\\d+)?)");
    private static final Pattern P_VID = Pattern.compile("Video:\\s*([A-Za-z0-9_]+)");
    private static final Pattern P_AUD = Pattern.compile("Audio:\\s*([A-Za-z0-9_]+)");
    private static final Pattern P_DIM = Pattern.compile(",\\s*(\\d{2,5})x(\\d{2,5})[\\s,\\[]");

    public static MediaInfo probe(File file) {
        MediaInfo mi = new MediaInfo();
        if (file == null || !file.exists() || !available()) return mi;
        Result r = run(new String[]{"-hide_banner", "-i", file.getAbsolutePath()}, 20000, null);
        String out = r.output == null ? "" : r.output;
        Matcher m = P_DUR.matcher(out);
        if (m.find()) {
            try {
                long h = Long.parseLong(m.group(1));
                long mi2 = Long.parseLong(m.group(2));
                double sec = Double.parseDouble(m.group(3));
                mi.durationMs = (long) ((h * 3600 + mi2 * 60 + sec) * 1000);
            } catch (Exception ignored) { }
        }
        boolean videoSeen = false, audioSeen = false;
        for (String line : out.split("\\r?\\n")) {
            if (line.contains("Stream #") && line.contains("Video:") && !videoSeen) {
                Matcher v = P_VID.matcher(line);
                if (v.find()) { mi.videoCodec = v.group(1).toLowerCase(); mi.hasVideo = true; videoSeen = true; }
                Matcher d = P_DIM.matcher(line + " ");
                if (d.find()) {
                    try { mi.width = Integer.parseInt(d.group(1)); mi.height = Integer.parseInt(d.group(2)); } catch (Exception ignored) { }
                }
            } else if (line.contains("Stream #") && line.contains("Audio:") && !audioSeen) {
                Matcher a = P_AUD.matcher(line);
                if (a.find()) { mi.audioCodec = a.group(1).toLowerCase(); mi.hasAudio = true; audioSeen = true; }
            }
        }
        return mi;
    }

    public static boolean isHevc(MediaInfo mi) {
        return mi != null && (mi.videoCodec.equals("hevc") || mi.videoCodec.equals("h265"));
    }

    /** Remux fragmented MP4 to a normal faststart MP4 without re-encoding. */
    public static boolean finalizeMp4(File in, File out) {
        if (!available()) return false;
        MediaInfo mi = probe(in);
        List<String> args = new ArrayList<>();
        args.add("-v"); args.add("error"); args.add("-y"); args.add("-fflags"); args.add("+genpts");
        args.add("-i"); args.add(in.getAbsolutePath());
        args.add("-map"); args.add("0:v:0"); args.add("-map"); args.add("0:a:0?");
        args.add("-c"); args.add("copy");
        args.add("-avoid_negative_ts"); args.add("make_zero");
        args.add("-movflags"); args.add("+faststart");
        if (isHevc(mi)) { args.add("-tag:v"); args.add("hvc1"); }
        args.add(out.getAbsolutePath());
        Result r = run(args.toArray(new String[0]), 15 * 60 * 1000L, null);
        if (!r.ok()) {
            LogBus.w("FFmpeg", "finalizar mp4 falhou: " + Fmt.truncate(r.output, 240));
            try { if (out.exists()) out.delete(); } catch (Exception ignored) { }
            return false;
        }
        return out.exists() && out.length() > 0;
    }
}
