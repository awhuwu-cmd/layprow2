package com.narezany.nexo;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.os.Build;
import android.os.Environment;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public final class Storage {
    private static Context app;
    private static boolean hasPermission = false;

    private Storage() {}

    public static void init(Context ctx) {
        app = ctx.getApplicationContext();
        hasPermission = checkPermissionRaw();
    }

    public static void refreshPermission() {
        hasPermission = checkPermissionRaw();
    }

    private static boolean checkPermissionRaw() {
        if (app == null) return false;
        if (Build.VERSION.SDK_INT >= 30) {
            try { return Environment.isExternalStorageManager(); } catch (Exception e) { return false; }
        }
        return app.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    public static boolean hasAllFiles() { return hasPermission; }

    public static File filesDir() { return app.getFilesDir(); }

    public static File cacheDir() { return app.getCacheDir(); }

    public static File privateDir(String name) {
        File f = new File(app.getFilesDir(), name);
        if (!f.exists()) f.mkdirs();
        return f;
    }

    public static File tempDir(String name) {
        File f = new File(app.getCacheDir(), name);
        if (!f.exists()) f.mkdirs();
        return f;
    }

    public static File fallbackRoot() {
        File base = app.getExternalFilesDir(null);
        if (base == null) base = app.getFilesDir();
        File f = new File(base, "NexoFallback");
        if (!f.exists()) f.mkdirs();
        return f;
    }

    /** Resolve a configured public folder; if all-files access is missing or the path is unwritable, uses app external fallback. */
    public static File publicDir(String key, String fallbackName) {
        String raw = Config.getString(key, "").trim();
        File wanted = raw.isEmpty() ? new File("/storage/emulated/0/Download/Nexo/" + fallbackName) : new File(raw);
        if (canWritePath(wanted)) {
            if (!wanted.exists()) wanted.mkdirs();
            if (wanted.isDirectory()) return wanted;
        }
        File fb = new File(fallbackRoot(), fallbackName);
        if (!fb.exists()) fb.mkdirs();
        return fb;
    }

    public static boolean canWritePath(File dir) {
        try {
            if (dir == null) return false;
            String p = dir.getAbsolutePath();
            boolean publicPath = p.startsWith("/storage/emulated/0") || p.startsWith("/sdcard");
            if (publicPath && !hasPermission) return false;
            if (!dir.exists()) {
                File parent = dir.getParentFile();
                if (parent != null && !parent.exists()) publicPath = publicPath; // mkdirs handles it if permission allows
                if (!dir.mkdirs() && !dir.isDirectory()) return false;
            }
            if (!dir.isDirectory() || !dir.canWrite()) return false;
            File probe = new File(dir, ".nexo_write_test");
            boolean ok = probe.createNewFile() || probe.exists();
            if (ok) probe.delete();
            return ok;
        } catch (Exception e) {
            return false;
        }
    }

    public static File ensureDir(File dir) throws IOException {
        if (dir == null) throw new IOException("pasta inválida");
        if (!dir.exists() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException("não consegui criar a pasta " + dir);
        return dir;
    }

    public static void writeText(File file, String text) throws IOException {
        File parent = file.getParentFile();
        if (parent != null) ensureDir(parent);
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(text.getBytes(StandardCharsets.UTF_8));
            fos.flush();
            try { fos.getFD().sync(); } catch (Exception ignored) { }
        }
        if (file.exists()) file.delete();
        if (!tmp.renameTo(file)) {
            try (FileOutputStream fos = new FileOutputStream(file)) {
                fos.write(text.getBytes(StandardCharsets.UTF_8));
            }
            tmp.delete();
        }
    }

    public static String readText(File file) throws IOException {
        try (FileInputStream fis = new FileInputStream(file)) {
            byte[] data = readAll(fis, 8 * 1024 * 1024);
            return new String(data, StandardCharsets.UTF_8);
        }
    }

    public static String readTextOr(File file, String def) {
        try { return file.exists() ? readText(file) : def; } catch (Exception e) { return def; }
    }

    public static byte[] readAll(InputStream in, long max) throws IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > max) throw new IOException("resposta grande demais");
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    public static void copy(File src, File dst) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null) ensureDir(parent);
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    public static void scan(Context ctx, File file) {
        try {
            if (file == null || !file.exists() || ctx == null) return;
            MediaScannerConnection.scanFile(ctx.getApplicationContext(), new String[]{file.getAbsolutePath()}, null, null);
        } catch (Exception ignored) { }
    }

    public static String relativeToPublic(File file) {
        String p = file.getAbsolutePath();
        String root = "/storage/emulated/0/";
        if (p.startsWith(root)) return p;
        File fb = fallbackRoot();
        if (p.startsWith(fb.getAbsolutePath())) return p;
        return p;
    }
}
