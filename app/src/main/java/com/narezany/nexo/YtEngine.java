package com.narezany.nexo;

import org.json.JSONArray;
import org.json.JSONObject;
import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Motor do YouTube: análise via NewPipeExtractor, download direto + FFmpeg e fallbacks. */
public final class YtEngine {
    private static final YtEngine INSTANCE = new YtEngine();
    private boolean npeReady = false;

    private final Map<String, Analysis> analyses = new LinkedHashMap<>();
    private final LinkedList<Task> tasks = new LinkedList<>();
    private volatile String lastAnalysisId = "";
    private volatile boolean analyzing = false;
    private volatile String analysisError = "";
    private int idSeq = 0;

    private YtEngine() { }

    public static YtEngine get() { return INSTANCE; }

    private synchronized void initNpe() {
        if (npeReady) return;
        NewPipe.init(new NpeDownloader(), Localization.fromLocale(Locale.US));
        npeReady = true;
    }

    // ------------------------------------------------------------------ models

    static final class StreamRef {
        String id, kind, codec = "", format = "", url = "", label = "";
        int itag = 0, height = 0, fps = 0, bitrate = 0;
        long size = -1;

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("kind", kind);
                o.put("itag", itag);
                o.put("height", height);
                o.put("fps", fps);
                o.put("codec", codec);
                o.put("format", format);
                o.put("bitrate", bitrate);
                o.put("size", size);
                o.put("label", label);
            } catch (Exception ignored) { }
            return o;
        }
    }

    static final class Analysis {
        String id = "", url = "", title = "", uploader = "", thumb = "";
        long duration = 0, createdAt = 0;
        final List<StreamRef> streams = new ArrayList<>();

        StreamRef find(String sid) {
            if (sid == null) return null;
            for (StreamRef s : streams) if (s.id.equals(sid)) return s;
            return null;
        }

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("url", url);
                o.put("title", title);
                o.put("uploader", uploader);
                o.put("thumb", thumb);
                o.put("duration", duration);
                JSONArray muxed = new JSONArray(), video = new JSONArray(), audio = new JSONArray();
                for (StreamRef s : streams) {
                    if ("muxed".equals(s.kind)) muxed.put(s.toJson());
                    else if ("video".equals(s.kind)) video.put(s.toJson());
                    else if ("audio".equals(s.kind)) audio.put(s.toJson());
                }
                o.put("muxed", muxed);
                o.put("video", video);
                o.put("audio", audio);
                o.put("defaultVideoId", defaultVideoId(this));
                o.put("defaultAudioId", defaultAudioId(this));
                o.put("nexoEnabled", Config.getBool("youtube_enable_nexo", true));
                o.put("fallbackEnabled", Config.getBool("youtube_enable_cobalt", true) || Config.getBool("youtube_enable_loader", true) || Config.getBool("youtube_enable_y2down", true));
                o.put("preferH264", Config.getBool("youtube_prefer_h264", true));
                o.put("defaultAudioOnly", Config.getBool("youtube_default_audio_only", false));
                o.put("defaultHeight", Config.getInt("youtube_default_height", 1080));
            } catch (Exception ignored) { }
            return o;
        }
    }

    public static final class Task {
        public String id = "", mode = "nexo", title = "", sourceUrl = "", phase = "na fila", status = "queued";
        public String error = "", outputPath = "", qualityLabel = "";
        public volatile int progress = 0;
        public volatile long doneBytes = 0, totalBytes = -1, speedBps = 0;
        public long createdAt = System.currentTimeMillis(), startedAt = 0, endedAt = 0;
        public transient AtomicBoolean cancel = new AtomicBoolean(false);
        transient long lastSpeedAt = 0, lastSpeedBytes = 0;

        JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id); o.put("mode", mode); o.put("title", title); o.put("sourceUrl", sourceUrl);
                o.put("phase", phase); o.put("status", status); o.put("progress", progress);
                o.put("doneBytes", doneBytes); o.put("totalBytes", totalBytes); o.put("speedBps", speedBps);
                o.put("error", error); o.put("outputPath", outputPath); o.put("qualityLabel", qualityLabel);
                o.put("createdAt", createdAt); o.put("startedAt", startedAt); o.put("endedAt", endedAt);
            } catch (Exception ignored) { }
            return o;
        }
    }

    private static class Cancelled extends Exception {
        Cancelled() { super("cancelado"); }
    }

    // ------------------------------------------------------------------ analysis

    public JSONObject analyzeAsync(String rawUrl) throws Exception {
        String url = rawUrl == null ? "" : rawUrl.trim();
        if (url.isEmpty()) throw new Exception("cole uma URL do YouTube");
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            if (url.matches("^[A-Za-z0-9_-]{11}$")) url = "https://www.youtube.com/watch?v=" + url;
            else throw new Exception("URL inválida");
        }
        if (analyzing) throw new Exception("já existe uma análise em andamento");
        analyzing = true;
        analysisError = "";
        final String finalUrl = url;
        Tasks.launch("YouTube análise", () -> {
            try {
                initNpe();
                LogBus.i("YouTube", "Analisando " + finalUrl + "…");
                StreamInfo info = StreamInfo.getInfo(ServiceList.YouTube, finalUrl);
                Analysis a = new Analysis();
                synchronized (this) { a.id = "yt" + (++idSeq) + "_" + System.currentTimeMillis(); }
                a.url = finalUrl;
                a.title = info.getName() == null ? "" : info.getName();
                a.uploader = info.getUploaderName() == null ? "" : info.getUploaderName();
                a.duration = info.getDuration();
                a.createdAt = System.currentTimeMillis();
                // miniatura: pega a maior
                try {
                    List<Image> thumbs = info.getThumbnails();
                    if (thumbs != null) {
                        int best = -1, bestH = -1;
                        for (int i = 0; i < thumbs.size(); i++) {
                            Image im = thumbs.get(i);
                            if (im == null) continue;
                            int hgt = im.getHeight();
                            if (im.getUrl() != null && hgt >= bestH) { bestH = hgt; best = i; }
                        }
                        if (best >= 0) a.thumb = thumbs.get(best).getUrl();
                    }
                } catch (Exception ignored) { }
                int mi = 0, vi = 0, ai = 0;
                try {
                    for (VideoStream vs : info.getVideoStreams()) {
                        if (vs == null) continue;
                        StreamRef r = videoRef("m" + (mi++), "muxed", vs);
                        if (r.url.isEmpty()) continue;
                        r.label = r.height + "p" + (r.fps > 30 ? " " + r.fps + "fps" : "") + " • " + codecLabel(r.codec)
                                + (r.format.isEmpty() ? "" : " " + r.format) + (r.size > 0 ? " • " + Fmt.size(r.size) : "") + " • vídeo+áudio";
                        a.streams.add(r);
                    }
                } catch (Exception e) { LogBus.w("YouTube", "streams muxed: " + Fmt.humanError(e)); }
                try {
                    for (VideoStream vs : info.getVideoOnlyStreams()) {
                        if (vs == null) continue;
                        StreamRef r = videoRef("v" + (vi++), "video", vs);
                        if (r.url.isEmpty()) continue;
                        r.label = r.height + "p" + (r.fps > 30 ? " " + r.fps + "fps" : "") + " • " + codecLabel(r.codec)
                                + (r.format.isEmpty() ? "" : " " + r.format) + (r.size > 0 ? " • " + Fmt.size(r.size) : "") + " • sem áudio";
                        a.streams.add(r);
                    }
                } catch (Exception e) { LogBus.w("YouTube", "streams video-only: " + Fmt.humanError(e)); }
                try {
                    for (AudioStream as : info.getAudioStreams()) {
                        if (as == null) continue;
                        StreamRef r = new StreamRef();
                        r.id = "a" + (ai++);
                        r.kind = "audio";
                        r.itag = as.getItag();
                        r.codec = as.getCodec() == null ? "" : as.getCodec();
                        r.format = as.getFormat() == null || as.getFormat().suffix == null ? "" : as.getFormat().suffix;
                        r.bitrate = as.getAverageBitrate();
                        try { r.size = as.getItagItem() == null ? -1 : as.getItagItem().getContentLength(); } catch (Exception ignored) { r.size = -1; }
                        r.url = as.getContent() == null ? "" : as.getContent();
                        if (r.url.isEmpty()) continue;
                        r.label = (r.format.isEmpty() ? "áudio" : r.format) + " • " + codecLabel(r.codec)
                                + (r.bitrate > 0 ? " • " + r.bitrate + " kbps" : "") + (r.size > 0 ? " • " + Fmt.size(r.size) : "");
                        a.streams.add(r);
                    }
                } catch (Exception e) { LogBus.w("YouTube", "streams de áudio: " + Fmt.humanError(e)); }
                if (a.streams.isEmpty()) throw new Exception("nenhum stream disponível (vídeo privado, bloqueado ou removido?)");
                synchronized (this) {
                    analyses.put(a.id, a);
                    while (analyses.size() > 6) {
                        String first = analyses.keySet().iterator().next();
                        analyses.remove(first);
                    }
                    lastAnalysisId = a.id;
                }
                analyzing = false;
                int nV = 0, nA = 0;
                for (StreamRef s : a.streams) { if ("audio".equals(s.kind)) nA++; else nV++; }
                LogBus.i("YouTube", "Análise concluída: " + Fmt.truncate(a.title, 80) + " • " + Fmt.duration(a.duration) + " • " + nV + " vídeo(s) e " + nA + " áudio(s).");
            } catch (Throwable t) {
                analysisError = Fmt.humanError(t);
                analyzing = false;
                LogBus.e("YouTube", "Falha na análise: " + Fmt.truncate(analysisError, 400));
            }
        });
        JSONObject out = new JSONObject();
        out.put("started", true);
        return out;
    }

    private static StreamRef videoRef(String id, String kind, VideoStream vs) {
        StreamRef r = new StreamRef();
        r.id = id;
        r.kind = kind;
        r.itag = vs.getItag();
        r.height = vs.getHeight();
        r.fps = vs.getFps();
        r.codec = vs.getCodec() == null ? "" : vs.getCodec();
        r.format = vs.getFormat() == null || vs.getFormat().suffix == null ? "" : vs.getFormat().suffix;
        r.bitrate = vs.getBitrate();
        try { r.size = vs.getItagItem() == null ? -1 : vs.getItagItem().getContentLength(); } catch (Exception ignored) { r.size = -1; }
        r.url = vs.getContent() == null ? "" : vs.getContent();
        return r;
    }

    static boolean isH264(String codec) {
        String c = codec == null ? "" : codec.toLowerCase(Locale.ROOT);
        return c.contains("avc") || c.contains("h264") || c.contains("h.264");
    }

    static String codecLabel(String codec) {
        String c = codec == null ? "" : codec.toLowerCase(Locale.ROOT);
        if (c.contains("avc") || c.contains("h264")) return "H.264";
        if (c.contains("vp9") || c.contains("vp09")) return "VP9";
        if (c.contains("av01") || c.contains("av1")) return "AV1";
        if (c.contains("mp4a") || c.contains("aac")) return "AAC";
        if (c.contains("opus")) return "Opus";
        if (c.contains("vorbis")) return "Vorbis";
        return codec == null || codec.isEmpty() ? "?" : codec;
    }

    static String defaultVideoId(Analysis a) {
        int wanted = Config.getInt("youtube_default_height", 1080);
        boolean preferH264 = Config.getBool("youtube_prefer_h264", true);
        StreamRef best = null;
        int bestScore = Integer.MIN_VALUE;
        for (StreamRef s : a.streams) {
            if (!"video".equals(s.kind) && !"muxed".equals(s.kind)) continue;
            int score = 0;
            if (s.height <= wanted) score += 1000 - Math.abs(wanted - s.height);
            else score += 900 - Math.min(400, (s.height - wanted));
            if ("video".equals(s.kind)) score += 60; // preferir video-only (mais qualidade)
            if (preferH264 && isH264(s.codec)) score += 200;
            if (s.fps > 30) score += 10;
            if (s.size > 0) score += (int) Math.min(50, s.size / (20L * 1024 * 1024) + 5);
            if (score > bestScore) { bestScore = score; best = s; }
        }
        if (best == null) return "";
        return best.id;
    }

    static String defaultAudioId(Analysis a) {
        StreamRef best = null;
        int bestScore = Integer.MIN_VALUE;
        for (StreamRef s : a.streams) {
            if (!"audio".equals(s.kind)) continue;
            int score = s.bitrate;
            String f = s.format.toLowerCase(Locale.ROOT);
            if (f.equals("m4a")) score += 100000;
            if (f.equals("webm")) score += 50000;
            if (s.codec.toLowerCase(Locale.ROOT).contains("mp4a")) score += 20000;
            if (score > bestScore) { bestScore = score; best = s; }
        }
        return best == null ? "" : best.id;
    }

    // ------------------------------------------------------------------ start download

    public JSONObject start(JSONObject req) throws Exception {
        if (!initializedOk()) {
            // ok mesmo sem NPE para fallback
        }
        String mode = req.optString("mode", "nexo");
        if (!"fallback".equals(mode) && !Config.getBool("youtube_enable_nexo", true)) {
            LogBus.i("YouTube", "Download direto (Nexo) desativado nas configurações — usando fallback.");
            mode = "fallback";
        }
        String analysisId = req.optString("analysisId", "");
        String videoId = req.optString("videoId", "");
        String audioId = req.optString("audioId", "");
        boolean audioOnly = req.optBoolean("audioOnly", false);
        String trimStart = req.optString("trimStart", "").trim();
        String trimEnd = req.optString("trimEnd", "").trim();
        long t0 = parseTime(trimStart);
        long t1 = parseTime(trimEnd);
        if (t0 < 0 || t1 < 0) throw new Exception("tempo de recorte inválido (use segundos ou mm:ss)");
        if (t1 > 0 && t0 > 0 && t1 <= t0) throw new Exception("o fim do recorte precisa ser maior que o início");

        Analysis a = null;
        synchronized (this) {
            if (!analysisId.isEmpty()) a = analyses.get(analysisId);
            if (a == null && !lastAnalysisId.isEmpty()) a = analyses.get(lastAnalysisId);
        }

        Task t = new Task();
        synchronized (this) {
            t.id = "yd" + (++idSeq) + "_" + System.currentTimeMillis();
            t.createdAt = System.currentTimeMillis();
        }
        t.mode = mode;
        t.sourceUrl = a != null ? a.url : req.optString("url", "");

        if ("fallback".equals(mode)) {
            if (t.sourceUrl.isEmpty()) throw new Exception("analise o link primeiro");
            if (!Config.getBool("youtube_fallback_trim", true) && (t0 > 0 || t1 > 0)) {
                LogBus.i("YouTube", "Recorte desativado para fallback nas configurações — baixando completo.");
                t0 = 0; t1 = 0;
            }
            t.title = a != null && !a.title.isEmpty() ? a.title : req.optString("title", "video");
            int height = req.optInt("height", Config.getInt("youtube_default_height", 1080));
            t.qualityLabel = "fallback " + height + "p";
            register(t);
            LogBus.i("YouTube", "[FALLBACK] " + Fmt.truncate(t.title, 70) + " • " + height + "p" + (t0 > 0 || t1 > 0 ? " • recorte " + t0 + "s–" + (t1 > 0 ? t1 + "s" : "fim") : ""));
            final long ft0 = t0, ft1 = t1;
            final int fh = height;
            Tasks.launch("YouTube fallback", () -> runFallback(t, fh, ft0, ft1));
            return t.toJson();
        }

        if (a == null) throw new Exception("analise o link do YouTube primeiro");
        t.title = a.title;
        StreamRef audioRef = null;
        if (audioOnly) {
            audioRef = a.find(audioId);
            if (audioRef == null || !"audio".equals(audioRef.kind)) audioRef = a.find(defaultAudioId(a));
            if (audioRef == null) throw new Exception("nenhum stream de áudio disponível");
        } else {
            StreamRef vref = a.find(videoId);
            if (vref == null || "audio".equals(vref.kind)) vref = a.find(defaultVideoId(a));
            if (vref == null) throw new Exception("nenhum stream de vídeo disponível");
            videoId = vref.id;
            if ("video".equals(vref.kind)) {
                audioRef = a.find(audioId);
                if (audioRef == null || !"audio".equals(audioRef.kind)) audioRef = a.find(defaultAudioId(a));
                if (audioRef == null) throw new Exception("nenhum stream de áudio disponível para juntar com o vídeo");
            }
        }
        final StreamRef videoRef = audioOnly ? null : a.find(videoId);
        final StreamRef audioFinal = audioRef;
        if (audioOnly) t.qualityLabel = "áudio " + (audioRef.format.isEmpty() ? "m4a" : audioRef.format);
        else {
            t.qualityLabel = videoRef.height + "p" + (videoRef.fps > 30 ? " " + videoRef.fps + "fps" : "") + " " + codecLabel(videoRef.codec);
            if (isH264(videoRef.codec) == false) LogBus.w("YouTube", "Aviso: o stream escolhido é " + codecLabel(videoRef.codec) + " (sem reencode para H.264; o vídeo será mantido nesse codec).");
        }
        register(t);
        LogBus.i("YouTube", "[NEXO] " + Fmt.truncate(t.title, 70) + " • " + t.qualityLabel
                + (audioFinal != null ? " + áudio " + (audioFinal.format.isEmpty() ? "?" : audioFinal.format) : "")
                + (t0 > 0 || t1 > 0 ? " • recorte " + t0 + "s–" + (t1 > 0 ? t1 + "s" : "fim") : ""));
        final long ft0 = t0, ft1 = t1;
        final boolean faudioOnly = audioOnly;
        Tasks.launch("YouTube " + t.qualityLabel, () -> runDirect(t, videoRef, audioFinal, faudioOnly, ft0, ft1));
        return t.toJson();
    }

    private boolean initializedOk() { return true; }

    private synchronized void register(Task t) {
        tasks.add(t);
        while (tasks.size() > 40) {
            Task old = tasks.getFirst();
            if ("running".equals(old.status) || "queued".equals(old.status)) break;
            tasks.removeFirst();
        }
    }

    public void cancel(String id) {
        Task t = find(id);
        if (t == null) return;
        if ("running".equals(t.status) || "queued".equals(t.status)) {
            t.cancel.set(true);
            LogBus.w("YouTube", "Cancelamento solicitado: " + Fmt.truncate(t.title, 60));
        }
    }

    public void clearFinished() {
        synchronized (this) {
            LinkedList<Task> keep = new LinkedList<>();
            for (Task t : tasks) {
                if ("running".equals(t.status) || "queued".equals(t.status)) keep.add(t);
            }
            tasks.clear();
            tasks.addAll(keep);
        }
    }

    private synchronized Task find(String id) {
        for (Task t : tasks) if (t.id.equals(id)) return t;
        return null;
    }

    // ------------------------------------------------------------------ direct pipeline

    private void checkCancel(Task t) throws Cancelled {
        if (t.cancel.get() || Thread.currentThread().isInterrupted()) throw new Cancelled();
    }

    private void runDirect(Task t, StreamRef vref, StreamRef aref, boolean audioOnly, long t0, long t1) {
        t.status = "running";
        t.startedAt = System.currentTimeMillis();
        File tmpDir = Storage.tempDir("yt/" + t.id);
        try {
            t.phase = audioOnly ? "baixando áudio" : "baixando vídeo";
            long total = -1;
            if (vref != null && vref.size > 0) total = vref.size;
            if (aref != null && aref.size > 0) total = (total < 0 ? 0 : total) + aref.size;
            t.totalBytes = total;

            File vfile = null, afile = null;
            if (!audioOnly) {
                vfile = new File(tmpDir, "video.bin");
                downloadStream(t, vref, vfile, "vídeo", 0, total, 0, 92);
                checkCancel(t);
            }
            if (aref != null) {
                afile = new File(tmpDir, "audio.bin");
                long base = 0;
                int from = 0, to = 92;
                if (!audioOnly) {
                    if (total > 0 && vref != null && vref.size > 0) base = vref.size;
                    from = 55; to = 92;
                }
                t.phase = "baixando áudio";
                downloadStream(t, aref, afile, "áudio", base, total, from, to);
                checkCancel(t);
            }

            checkCancel(t);
            String container;
            boolean muxedHasAudio = false;
            if (audioOnly) {
                container = audioContainer(aref);
            } else if ("muxed".equals(vref.kind)) {
                String sf = vref.format.toLowerCase(Locale.ROOT);
                if (sf.equals("mp4") || sf.equals("m4v")) container = "mp4";
                else if (sf.equals("webm")) container = "webm";
                else container = "mkv";
                muxedHasAudio = true;
            } else {
                boolean h264 = isH264(vref.codec);
                boolean aac = aref == null || aref.codec.toLowerCase(Locale.ROOT).contains("mp4a") || aref.format.equalsIgnoreCase("m4a");
                container = (h264 && aac) ? "mp4" : "mkv";
            }
            t.phase = (aref != null && !audioOnly) ? "juntando vídeo + áudio" : (t0 > 0 || t1 > 0 ? "recortando" : "finalizando");
            if (audioOnly && (t0 > 0 || t1 > 0)) t.phase = "recortando áudio";
            t.progress = 93;
            File tmpOut = new File(tmpDir, "out." + container);
            List<String> args = buildFfmpegArgs(audioOnly ? null : vfile, audioOnly ? afile : afile, audioOnly ? false : muxedHasAudio, t0, t1, container, tmpOut);
            Ffmpeg.Result res = Ffmpeg.run(args.toArray(new String[0]), 30 * 60 * 1000L, null);
            if (!res.ok() || !tmpOut.exists() || tmpOut.length() == 0) {
                throw new Exception("FFmpeg falhou ao montar o arquivo: " + Fmt.truncate(res.output == null ? "sem saída" : res.output.trim(), 300));
            }
            checkCancel(t);
            t.phase = "salvando";
            t.progress = 98;
            File outDir = Storage.publicDir("out_youtube_dir", "YouTube");
            File out = uniqueOut(outDir, t.title, t.qualityLabel, container);
            boolean moved = tmpOut.renameTo(out);
            if (!moved) {
                Storage.copy(tmpOut, out);
                tmpOut.delete();
            }
            t.outputPath = out.getAbsolutePath();
            t.doneBytes = out.length();
            if (t.totalBytes < 0) t.totalBytes = out.length();
            t.status = "done";
            t.phase = "concluída";
            t.progress = 100;
            t.endedAt = System.currentTimeMillis();
            Storage.scan(NexoApp.get(), out);
            LogBus.i("YouTube", "[OK] Salvo em: " + out.getAbsolutePath() + " (" + Fmt.size(out.length()) + ")");
        } catch (Throwable e) {
            failTask(t, e);
        } finally {
            if (!Config.getBool("youtube_keep_temp", false)) deleteTree(tmpDir);
        }
    }

    private static String ffSeconds(long ms) {
        return String.format(Locale.US, "%.3f", ms / 1000.0);
    }

    private String audioContainer(StreamRef aref) {
        String f = aref.format.toLowerCase(Locale.ROOT);
        String c = aref.codec.toLowerCase(Locale.ROOT);
        boolean aac = c.contains("mp4a") || c.contains("aac");
        boolean opus = c.contains("opus");
        boolean vorbis = c.contains("vorbis");
        String nativeC;
        if (f.equals("m4a") || f.equals("mp4") || (f.isEmpty() && aac)) nativeC = "m4a";
        else if (f.equals("webm")) nativeC = "webm";
        else if (f.equals("ogg") || f.equals("opus")) nativeC = "ogg";
        else if (aac) nativeC = "m4a";
        else if (opus || vorbis) nativeC = "webm";
        else nativeC = "m4a";
        String want = Config.getString("youtube_audio_format", "m4a").toLowerCase(Locale.ROOT).trim();
        // Só troca o contêiner se o codec for compatível (sem reencode).
        if (want.equals("m4a") || want.equals("mp4")) return aac ? "m4a" : nativeC;
        if (want.equals("webm")) return (opus || vorbis || nativeC.equals("webm")) ? "webm" : nativeC;
        if (want.equals("ogg") || want.equals("opus")) return (opus || vorbis) ? "ogg" : nativeC;
        if (want.equals("mkv") || want.equals("matroska")) return "mkv";
        return nativeC;
    }

    private void downloadStream(Task t, StreamRef s, File dest, String label, long baseDone, long grandTotal, int fromPct, int toPct) throws Exception {
        int retries = Math.max(0, Config.getInt("youtube_max_retries", 2));
        int bufKb = Math.max(64, Config.getInt("youtube_buffer_kb", 512));
        int rate = Math.max(0, Config.getInt("youtube_rate_limit_kbps", 0));
        Map<String, String> h = Net.headers(
                "User-Agent", Config.getString("youtube_user_agent", "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"),
                "Referer", "https://www.youtube.com/",
                "Origin", "https://www.youtube.com",
                "Accept", "*/*",
                "Range", "bytes=0-");
        Exception last = null;
        for (int attempt = 0; attempt <= retries; attempt++) {
            checkCancel(t);
            if (dest.exists()) dest.delete();
            final int[] lastPct = {-1};
            final long fBase = baseDone;
            try {
                if (attempt > 0) LogBus.w("YouTube", "  " + label + ": tentativa " + (attempt + 1) + "/" + (retries + 1) + "…");
                Net.download(s.url, h, dest, false,
                        Math.max(10, Config.getInt("youtube_connect_timeout_seconds", 30)) * 1000,
                        Math.max(20, Config.getInt("youtube_read_timeout_seconds", 60)) * 1000,
                        bufKb * 1024, rate,
                        (done, total) -> {
                            long now = System.currentTimeMillis();
                            long doneAll = fBase + done;
                            t.doneBytes = doneAll;
                            if (t.lastSpeedAt == 0) { t.lastSpeedAt = now; t.lastSpeedBytes = doneAll; }
                            else if (now - t.lastSpeedAt >= 400) {
                                long dt = Math.max(1, now - t.lastSpeedAt);
                                t.speedBps = Math.max(0, (doneAll - t.lastSpeedBytes) * 1000L / dt);
                                t.lastSpeedAt = now;
                                t.lastSpeedBytes = doneAll;
                            }
                            if (total > 0) {
                                t.totalBytes = grandTotal > 0 ? grandTotal : total;
                                if (grandTotal > 0) {
                                    int pct = fromPct + (int) Math.min(toPct - fromPct, (doneAll * 100 / grandTotal) * (toPct - fromPct) / 100);
                                    if (pct != lastPct[0]) { lastPct[0] = pct; t.progress = Math.max(1, pct); }
                                } else {
                                    int pct = fromPct + (int) ((toPct - fromPct) * done / Math.max(1, total));
                                    if (pct != lastPct[0]) { lastPct[0] = pct; t.progress = Math.max(1, pct); }
                                }
                                t.phase = "baixando " + label + " " + Fmt.size(done) + " / " + Fmt.size(total);
                            } else {
                                t.progress = Math.max(t.progress, fromPct);
                                t.phase = "baixando " + label + " " + Fmt.size(done);
                            }
                        },
                        () -> t.cancel.get() || Thread.currentThread().isInterrupted());
                if (!dest.exists() || dest.length() == 0) throw new Exception("arquivo vazio");
                // tenta um GET sem Range se o servidor devolveu algo inesperado
                return;
            } catch (Exception e) {
                last = e;
                if (t.cancel.get() || "cancelado".equals(e.getMessage())) throw new Cancelled();
                LogBus.w("YouTube", "  " + label + " tentativa " + (attempt + 1) + "/" + (retries + 1) + " falhou: " + Fmt.humanError(e));
                if (attempt < retries) {
                    try { Thread.sleep(2500); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                }
            }
        }
        throw new Exception("download do " + label + " falhou: " + (last == null ? "?" : Fmt.humanError(last)));
    }

    private static List<String> buildFfmpegArgs(File video, File audio, boolean muxedHasAudio, long t0, long t1, String container, File out) {
        List<String> args = new ArrayList<>();
        args.add("-v"); args.add("error"); args.add("-y");
        if (video != null) { args.add("-i"); args.add(video.getAbsolutePath()); }
        if (audio != null) { args.add("-i"); args.add(audio.getAbsolutePath()); }
        if (t0 > 0) { args.add("-ss"); args.add(ffSeconds(t0)); }
        if (t1 > 0) { args.add("-to"); args.add(ffSeconds(t1)); }
        if (video != null) {
            args.add("-map"); args.add("0:v:0");
            if (audio != null) { args.add("-map"); args.add("1:a:0"); }
            else if (muxedHasAudio) { args.add("-map"); args.add("0:a:0?"); }
        } else {
            args.add("-vn");
            args.add("-map"); args.add("0:a:0");
        }
        args.add("-c"); args.add("copy");
        args.add("-avoid_negative_ts"); args.add("make_zero");
        if ("mp4".equals(container) || "m4a".equals(container)) {
            args.add("-movflags"); args.add("+faststart");
        }
        if ("mkv".equals(container)) { args.add("-f"); args.add("matroska"); }
        else if ("webm".equals(container)) { args.add("-f"); args.add("webm"); }
        else if ("m4a".equals(container)) { args.add("-f"); args.add("mp4"); }
        else if ("ogg".equals(container)) { args.add("-f"); args.add("ogg"); }
        args.add(out.getAbsolutePath());
        return args;
    }

    // ------------------------------------------------------------------ fallback pipeline

    private void runFallback(Task t, int height, long t0, long t1) {
        t.status = "running";
        t.startedAt = System.currentTimeMillis();
        File tmpDir = Storage.tempDir("yt/" + t.id);
        StringBuilder errs = new StringBuilder();
        try {
            String direct = null;
            String used = "";
            if (Config.getBool("youtube_enable_cobalt", true)) {
                t.phase = "fallback: Cobalt";
                try { direct = YtFallbacks.resolveCobalt(t.sourceUrl, height); used = "Cobalt"; }
                catch (Exception e) { errs.append("Cobalt: ").append(Fmt.humanError(e)).append(" | "); LogBus.w("YouTube", "   Cobalt falhou: " + Fmt.truncate(Fmt.humanError(e), 200)); }
            }
            if (direct == null && Config.getBool("youtube_enable_loader", true)) {
                checkCancel(t);
                t.phase = "fallback: loader.to";
                try { direct = YtFallbacks.resolveLoaderTo(t.sourceUrl, height); used = "loader.to"; }
                catch (Exception e) { errs.append("loader.to: ").append(Fmt.humanError(e)).append(" | "); LogBus.w("YouTube", "   loader.to falhou: " + Fmt.truncate(Fmt.humanError(e), 200)); }
            }
            if (direct == null && Config.getBool("youtube_enable_y2down", true)) {
                checkCancel(t);
                t.phase = "fallback: y2down";
                try { direct = YtFallbacks.resolveY2down(t.sourceUrl, height); used = "y2down"; }
                catch (Exception e) { errs.append("y2down: ").append(Fmt.humanError(e)).append(" | "); LogBus.w("YouTube", "   y2down falhou: " + Fmt.truncate(Fmt.humanError(e), 200)); }
            }
            if (direct == null) throw new Exception("todos os fallbacks falharam: " + Fmt.truncate(errs.toString(), 350));
            final String usedLabel = used;
            checkCancel(t);
            t.phase = "baixando (" + usedLabel + ")";
            t.progress = 0;
            File tmpIn = new File(tmpDir, "fallback.bin");
            Map<String, String> h = Net.headers(
                    "User-Agent", Config.getString("youtube_user_agent", "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"),
                    "Referer", "https://www.youtube.com/",
                    "Accept", "*/*");
            final long[] lastReport = {0};
            final long[] speedAt = {0}, speedBytes = {0};
            Net.download(direct, h, tmpIn, false,
                    Math.max(10, Config.getInt("youtube_connect_timeout_seconds", 30)) * 1000,
                    Math.max(30, Config.getInt("youtube_read_timeout_seconds", 60)) * 1000,
                    Math.max(64, Config.getInt("youtube_buffer_kb", 512)) * 1024,
                    Math.max(0, Config.getInt("youtube_rate_limit_kbps", 0)),
                    (done, total) -> {
                        long now = System.currentTimeMillis();
                        t.doneBytes = done;
                        t.totalBytes = total;
                        if (speedAt[0] == 0) { speedAt[0] = now; speedBytes[0] = done; }
                        else if (now - speedAt[0] >= 400) {
                            t.speedBps = Math.max(0, (done - speedBytes[0]) * 1000L / Math.max(1, now - speedAt[0]));
                            speedAt[0] = now; speedBytes[0] = done;
                        }
                        if (total > 0) {
                            t.progress = (int) Math.min(92, done * 92 / total);
                            if (now - lastReport[0] > 500) {
                                lastReport[0] = now;
                                t.phase = "baixando (" + usedLabel + ") " + Fmt.size(done) + " / " + Fmt.size(total);
                            }
                        } else {
                            t.progress = -1;
                            if (now - lastReport[0] > 500) {
                                lastReport[0] = now;
                                t.phase = "baixando (" + usedLabel + ") " + Fmt.size(done);
                            }
                        }
                    },
                    () -> t.cancel.get() || Thread.currentThread().isInterrupted());
            if (!tmpIn.exists() || tmpIn.length() == 0) throw new Exception("fallback baixou arquivo vazio");
            checkCancel(t);
            t.phase = (t0 > 0 || t1 > 0) ? "recortando" : "finalizando";
            t.progress = 94;
            File tmpOut = new File(tmpDir, "out.mp4");
            String container = "mp4";
            List<String> args = buildFfmpegArgs(tmpIn, null, true, t0, t1, "mp4", tmpOut);
            Ffmpeg.Result res = Ffmpeg.run(args.toArray(new String[0]), 30 * 60 * 1000L, null);
            if (!res.ok() || !tmpOut.exists() || tmpOut.length() == 0) {
                // tenta MKV (arquivo pode ser webm/opus ou outro contêiner)
                tmpOut = new File(tmpDir, "out.mkv");
                container = "mkv";
                args = buildFfmpegArgs(tmpIn, null, true, t0, t1, "mkv", tmpOut);
                res = Ffmpeg.run(args.toArray(new String[0]), 30 * 60 * 1000L, null);
            }
            if (!res.ok() || !tmpOut.exists() || tmpOut.length() == 0) {
                throw new Exception("FFmpeg não conseguiu montar o arquivo do fallback: " + Fmt.truncate(res.output == null ? "" : res.output.trim(), 240));
            }
            checkCancel(t);
            t.phase = "salvando";
            t.progress = 98;
            File outDir = Storage.publicDir("out_youtube_dir", "YouTube");
            File out = uniqueOut(outDir, t.title, t.qualityLabel, container);
            boolean moved = tmpOut.renameTo(out);
            if (!moved) { Storage.copy(tmpOut, out); tmpOut.delete(); }
            t.outputPath = out.getAbsolutePath();
            t.doneBytes = out.length();
            t.status = "done";
            t.phase = "concluída";
            t.progress = 100;
            t.endedAt = System.currentTimeMillis();
            Storage.scan(NexoApp.get(), out);
            LogBus.i("YouTube", "[OK] (" + used + ") Salvo em: " + out.getAbsolutePath() + " (" + Fmt.size(out.length()) + ")");
        } catch (Throwable e) {
            failTask(t, e);
        } finally {
            if (!Config.getBool("youtube_keep_temp", false)) deleteTree(tmpDir);
        }
    }

    private void failTask(Task t, Throwable e) {
        if (e instanceof Cancelled || "cancelado".equals(e.getMessage()) || t.cancel.get()) {
            t.status = "cancelled";
            t.phase = "cancelada";
            t.error = "cancelada pelo usuário";
            t.progress = 0;
            LogBus.w("YouTube", "Tarefa cancelada: " + Fmt.truncate(t.title, 60));
        } else {
            t.status = "error";
            t.phase = "falhou";
            t.error = Fmt.humanError(e);
            LogBus.e("YouTube", "Falhou: " + Fmt.truncate(t.error, 400));
        }
        t.endedAt = System.currentTimeMillis();
    }

    // ------------------------------------------------------------------ helpers

    private static File uniqueOut(File dir, String title, String label, String ext) throws Exception {
        Storage.ensureDir(dir);
        String base = Fmt.safeName(title == null || title.trim().isEmpty() ? "video" : title.trim());
        if (base.length() > 80) base = base.substring(0, 80).trim();
        String suffix = label == null || label.trim().isEmpty() ? "" : " [" + Fmt.safeName(label) + "]";
        File out = new File(dir, base + suffix + "." + ext);
        int n = 1;
        while (out.exists()) out = new File(dir, base + suffix + " (" + (++n) + ")." + ext);
        return out;
    }

    public static long parseTime(String s) throws Exception {
        if (s == null) return 0;
        s = s.trim();
        if (s.isEmpty()) return 0;
        s = s.replace(',', '.');
        String[] parts = s.split(":");
        if (parts.length > 3) throw new Exception("tempo inválido: " + s);
        double total = 0;
        try {
            for (String p : parts) {
                if (p.trim().isEmpty()) throw new NumberFormatException();
                double v = Double.parseDouble(p.trim());
                if (v < 0) throw new NumberFormatException();
                total = total * 60 + v;
            }
        } catch (Exception e) {
            throw new Exception("tempo inválido: " + s + " (use segundos, mm:ss ou hh:mm:ss)");
        }
        return Math.round(total * 1000.0);
    }

    public static long parseTimeToSecondsOrMs(String s) {
        try { return parseTime(s); } catch (Exception e) { return 0; }
    }

    private static void deleteTree(File f) {
        try {
            if (f == null || !f.exists()) return;
            if (f.isDirectory()) {
                File[] cs = f.listFiles();
                if (cs != null) for (File c : cs) deleteTree(c);
            }
            f.delete();
        } catch (Exception ignored) { }
    }

    public JSONObject snapshot() {
        JSONObject out = new JSONObject();
        try {
            out.put("analyzing", analyzing);
            out.put("analysisError", analysisError);
            Analysis a;
            synchronized (this) { a = lastAnalysisId.isEmpty() ? null : analyses.get(lastAnalysisId); }
            out.put("analysis", a == null ? JSONObject.NULL : a.toJson());
            JSONArray arr = new JSONArray();
            List<Task> copy;
            synchronized (this) { copy = new ArrayList<>(tasks); }
            Collections.reverse(copy);
            int n = 0;
            for (Task t : copy) {
                if (n++ >= 25) break;
                arr.put(t.toJson());
            }
            out.put("tasks", arr);
        } catch (Exception ignored) { }
        return out;
    }
}
