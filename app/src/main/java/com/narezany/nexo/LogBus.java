package com.narezany.nexo;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;

public final class LogBus {
    private static final int MAX_MEM = 4000;
    private static final long MAX_FILE = 5L * 1024 * 1024;
    private static final ArrayList<JSONObject> BUF = new ArrayList<>();
    private static final Object LOCK = new Object();
    private static long seq = 0;
    private static File logFile;
    private static BufferedWriter writer;
    private static boolean verbose = true;

    private LogBus() {}

    public static void init(Context ctx) {
        synchronized (LOCK) {
            try {
                File dir = new File(ctx.getFilesDir(), "logs");
                if (!dir.exists()) dir.mkdirs();
                logFile = new File(dir, "nexo.log");
                if (logFile.exists() && logFile.length() > MAX_FILE) {
                    File old = new File(dir, "nexo.old.log");
                    if (old.exists()) old.delete();
                    logFile.renameTo(old);
                }
                writer = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(logFile, true), StandardCharsets.UTF_8), 8192);
            } catch (Exception e) {
                Log.w("NEXO", "log init: " + e);
            }
            BUF.clear();
            seq = 0;
        }
    }

    public static void setVerbose(boolean v) { verbose = v; }

    public static void d(String tag, String msg) { add("debug", tag, msg); }
    public static void i(String tag, String msg) { add("info", tag, msg); }
    public static void w(String tag, String msg) { add("warn", tag, msg); }
    public static void e(String tag, String msg) { add("error", tag, msg); }

    public static void add(String level, String tag, String msg) {
        if (msg == null) msg = "";
        String[] lines = msg.replace("\r", "").split("\n", -1);
        for (String line : lines) {
            if (line.length() > 4000) line = line.substring(0, 4000) + "…";
            append(level, tag, line);
        }
    }

    private static void append(String level, String tag, String line) {
        synchronized (LOCK) {
            seq++;
            try {
                JSONObject o = new JSONObject();
                o.put("seq", seq);
                o.put("t", Fmt.clock());
                o.put("lvl", level);
                o.put("tag", tag == null ? "" : tag);
                o.put("msg", line);
                BUF.add(o);
                if (BUF.size() > MAX_MEM) BUF.subList(0, BUF.size() - MAX_MEM).clear();
                if (writer != null) {
                    writer.write("[" + Fmt.iso() + "] [" + level.toUpperCase() + "] [" + tag + "] " + line);
                    writer.newLine();
                    writer.flush();
                }
            } catch (Exception ignored) { }
        }
    }

    public static long lastSeq() {
        synchronized (LOCK) { return seq; }
    }

    public static JSONArray since(long after, int limit) {
        JSONArray arr = new JSONArray();
        synchronized (LOCK) {
            int start = 0;
            if (after > 0 && !BUF.isEmpty()) {
                long first = BUF.get(0).optLong("seq", 0);
                long idx = after - first + 1;
                if (idx > 0) start = (int) Math.min(idx, BUF.size());
            }
            int n = 0;
            for (int k = start; k < BUF.size() && n < limit; k++, n++) arr.put(BUF.get(k));
        }
        return arr;
    }

    public static JSONArray tail(int count) {
        JSONArray arr = new JSONArray();
        synchronized (LOCK) {
            int start = Math.max(0, BUF.size() - count);
            for (int k = start; k < BUF.size(); k++) arr.put(BUF.get(k));
        }
        return arr;
    }

    public static void clear() {
        synchronized (LOCK) {
            BUF.clear();
            try {
                if (writer != null) { writer.close(); }
                if (logFile != null) {
                    new FileOutputStream(logFile, false).close();
                }
                if (logFile != null) {
                    writer = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(logFile, true), StandardCharsets.UTF_8), 8192);
                }
            } catch (Exception ignored) { }
        }
    }

    public static String export(String dirPath) throws Exception {
        File dir = new File(dirPath);
        if (!dir.exists()) dir.mkdirs();
        File out = new File(dir, "nexo-log-" + Fmt.stamp() + ".txt");
        synchronized (LOCK) {
            try (BufferedWriter w = new BufferedWriter(new FileWriter(out, false))) {
                for (JSONObject o : BUF) {
                    w.write("[" + o.optString("t") + "] [" + o.optString("lvl").toUpperCase() + "] [" + o.optString("tag") + "] " + o.optString("msg"));
                    w.newLine();
                }
            }
        }
        return out.getAbsolutePath();
    }
}
