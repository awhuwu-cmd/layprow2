package com.narezany.nexo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

public final class CloudStore {
    private static final Object FOLDER_LOCK = new Object();
    private static File folderFile;
    private static JSONObject folderCache = new JSONObject();

    private CloudStore() {}

    public static void init() {
        synchronized (FOLDER_LOCK) {
            folderFile = new File(Storage.privateDir("data"), "cloud_folders.json");
            try { if (folderFile.exists()) folderCache = new JSONObject(Storage.readText(folderFile)); }
            catch (Exception e) { folderCache = new JSONObject(); }
        }
    }

    public static String cacheGet(String key) {
        synchronized (FOLDER_LOCK) { return folderCache.optString(key, ""); }
    }

    public static void cachePut(String key, String value) {
        synchronized (FOLDER_LOCK) {
            try { folderCache.put(key, value); Storage.writeText(folderFile, folderCache.toString(2)); }
            catch (Exception ignored) { }
        }
    }

    public static void cacheRemove(String key) {
        synchronized (FOLDER_LOCK) {
            folderCache.remove(key);
            try { Storage.writeText(folderFile, folderCache.toString(2)); } catch (Exception ignored) { }
        }
    }

    private static File tiktokDir() { return Storage.privateDir("data/tiktok"); }

    public static File journalFile(String user) { return new File(tiktokDir(), "journal_" + user + ".jsonl"); }

    public static synchronized JSONArray loadJournal(String user) {
        JSONArray arr = new JSONArray();
        File f = journalFile(user);
        if (!f.exists()) return arr;
        try {
            for (String line : Storage.readText(f).split("\\r?\\n")) {
                line = line.trim();
                if (line.isEmpty()) continue;
                try { arr.put(new JSONObject(line)); } catch (Exception ignored) { }
            }
        } catch (Exception ignored) { }
        return arr;
    }

    public static synchronized void appendJournal(String user, JSONObject rec) {
        try {
            File f = journalFile(user);
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(f, true)) {
                fos.write((rec.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                fos.flush();
                try { fos.getFD().sync(); } catch (Exception ignored) { }
            }
        } catch (Exception e) {
            LogBus.w("TikTok", "não consegui gravar journal de @" + user + ": " + Fmt.humanError(e));
        }
    }

    public static synchronized int nextIndex(String user) {
        File f = new File(tiktokDir(), "counter_" + user + ".json");
        int val = 0;
        try {
            if (f.exists()) val = new JSONObject(Storage.readText(f)).optInt("last_index", 0);
        } catch (Exception ignored) { }
        val++;
        try {
            JSONObject o = new JSONObject();
            o.put("last_index", val);
            Storage.writeText(f, o.toString());
        } catch (Exception ignored) { }
        return val;
    }

    public static File linksFile(String user) {
        return new File(new File(Storage.publicDir("out_tiktok_dir", "TikTok"), "links"), "@" + user + ".txt");
    }

    public static synchronized void appendLink(String user, String filename, long size, JSONArray copies) {
        try {
            File f = linksFile(user);
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            boolean isNew = !f.exists() || f.length() == 0;
            StringBuilder sb = new StringBuilder();
            if (isNew) sb.append("Links de @").append(user).append("\n");
            String when = new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.US).format(new Date());
            for (int i = 0; i < copies.length(); i++) {
                JSONObject c = copies.optJSONObject(i);
                if (c == null) continue;
                String who = c.optString("account", "").isEmpty() ? "" : " " + c.optString("account");
                sb.append(when).append(" | ").append(filename).append(" | ")
                        .append(String.format(Locale.US, "%.1f", size / 1e6)).append("MB | ")
                        .append(c.optString("provider")).append(who).append(" | ")
                        .append(c.optString("link")).append("\n");
            }
            try (FileOutputStream fos = new FileOutputStream(f, true)) {
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            LogBus.w("TikTok", "não consegui salvar links de @" + user + ": " + Fmt.humanError(e));
        }
    }

    public static String hex(byte[] data, String algo) {
        try {
            MessageDigest md = MessageDigest.getInstance(algo);
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) { return ""; }
    }

    public static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[1024 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
