package com.narezany.nexo;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.Locale;

public final class Images {
    private Images() {}

    public static class Dims { public int w, h; }

    public static Dims dims(File f) {
        Dims d = new Dims();
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            d.w = o.outWidth; d.h = o.outHeight;
        } catch (Exception ignored) { }
        return d;
    }

    public static String mimeOf(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".gif")) return "image/gif";
        if (n.endsWith(".bmp")) return "image/bmp";
        return "image/jpeg";
    }

    private static Bitmap decodeScaled(File f, int targetW, int targetH) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        int sample = 1;
        if (o.outWidth > 0 && o.outHeight > 0 && targetW > 0 && targetH > 0) {
            while ((o.outWidth / (sample * 2)) >= targetW && (o.outHeight / (sample * 2)) >= targetH) sample *= 2;
        }
        BitmapFactory.Options o2 = new BitmapFactory.Options();
        o2.inSampleSize = Math.max(1, sample);
        o2.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), o2);
        if (b == null) return null;
        if (targetW > 0 && targetH > 0 && (b.getWidth() > targetW || b.getHeight() > targetH)) {
            float sc = Math.min((float) targetW / b.getWidth(), (float) targetH / b.getHeight());
            int nw = Math.max(1, Math.round(b.getWidth() * sc));
            int nh = Math.max(1, Math.round(b.getHeight() * sc));
            Bitmap s = Bitmap.createScaledBitmap(b, nw, nh, true);
            if (s != b) b.recycle();
            b = s;
        }
        return b;
    }

    /** Returns a resized temporary copy if image pixels exceed maxPixels; otherwise the original file. */
    public static File resizeIfNeeded(File src, long maxPixels) {
        try {
            Dims d = dims(src);
            if (d.w <= 0 || d.h <= 0) return src;
            long pixels = (long) d.w * (long) d.h;
            if (pixels <= maxPixels) return src;
            double scale = Math.sqrt((double) maxPixels / (double) pixels) * 0.99;
            int tw = Math.max(16, (int) Math.floor(d.w * scale));
            int th = Math.max(16, (int) Math.floor(d.h * scale));
            Bitmap b = decodeScaled(src, tw, th);
            if (b == null) return src;
            File out = new File(Storage.tempDir("seedream_refs"), "resized_" + System.nanoTime() + (mimeOf(src).equals("image/png") ? ".png" : ".jpg"));
            try (FileOutputStream fos = new FileOutputStream(out)) {
                if (mimeOf(src).equals("image/png")) b.compress(Bitmap.CompressFormat.PNG, 100, fos);
                else b.compress(Bitmap.CompressFormat.JPEG, 94, fos);
            }
            b.recycle();
            LogBus.i("Imagem", Fmt.truncate(src.getName(), 40) + " redimensionada de " + d.w + "x" + d.h + " para " + tw + "x" + th + " (limite " + maxPixels + " px)");
            return out;
        } catch (Throwable t) {
            LogBus.w("Imagem", "não consegui redimensionar " + src.getName() + ": " + Fmt.humanError(t));
            return src;
        }
    }

    public static String thumbDataUrl(File f, int maxPx) {
        if (f == null || !f.exists()) return "";
        String low = f.getName().toLowerCase(Locale.ROOT);
        boolean video = low.endsWith(".mp4") || low.endsWith(".mov") || low.endsWith(".webm") || low.endsWith(".mkv");
        Bitmap b = null;
        try {
            if (video) {
                MediaMetadataRetriever mmr = new MediaMetadataRetriever();
                try {
                    mmr.setDataSource(f.getAbsolutePath());
                    String dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                    long ms = 0;
                    try { ms = Long.parseLong(dur == null ? "0" : dur); } catch (Exception ignored) { }
                    b = mmr.getFrameAtTime(Math.min(ms * 200, Math.max(0, ms - 1000) * 1000), MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    if (b == null) b = mmr.getFrameAtTime(0);
                } finally { try { mmr.release(); } catch (Exception ignored) { } }
                if (b == null) return "";
                b = scaleBitmap(b, maxPx);
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                b.compress(Bitmap.CompressFormat.JPEG, 78, bos);
                return "data:image/jpeg;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
            } else {
                Dims d = dims(f);
                if (d.w <= 0 || d.h <= 0) return "";
                double sc = Math.min(1.0, (double) maxPx / Math.max(d.w, d.h));
                int tw = Math.max(1, (int) (d.w * sc));
                int th = Math.max(1, (int) (d.h * sc));
                b = decodeScaled(f, tw, th);
                if (b == null) return "";
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                b.compress(Bitmap.CompressFormat.JPEG, 80, bos);
                return "data:image/jpeg;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
            }
        } catch (Throwable t) {
            return "";
        } finally {
            if (b != null && !b.isRecycled()) b.recycle();
        }
    }

    private static Bitmap scaleBitmap(Bitmap src, int maxPx) {
        int w = src.getWidth(), h = src.getHeight();
        int m = Math.max(w, h);
        if (m <= maxPx) return src;
        float sc = (float) maxPx / m;
        Bitmap s = Bitmap.createScaledBitmap(src, Math.max(1, (int) (w * sc)), Math.max(1, (int) (h * sc)), true);
        if (s != src) src.recycle();
        return s;
    }

    public static class Inline {
        public String base64;
        public String mediaType;
    }

    public static Inline toInline(File f, int maxBytes) throws IOException {
        Inline in = new Inline();
        String mime = mimeOf(f);
        byte[] data = null;
        if (f.length() <= maxBytes) {
            try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
                data = Storage.readAll(fis, maxBytes + 1024);
            }
        }
        if (data == null) {
            Bitmap b = decodeScaled(f, 4096, 4096);
            if (b == null) throw new IOException("não consegui abrir a imagem " + f.getName());
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            boolean png = mime.equals("image/png");
            b.compress(png ? Bitmap.CompressFormat.PNG : Bitmap.CompressFormat.JPEG, png ? 100 : 90, bos);
            b.recycle();
            data = bos.toByteArray();
            mime = png ? "image/png" : "image/jpeg";
        }
        in.base64 = Base64.encodeToString(data, Base64.NO_WRAP);
        in.mediaType = mime;
        return in;
    }

    public static boolean makeCoverJpg(File video, File jpg, int width) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        Bitmap b = null;
        try {
            mmr.setDataSource(video.getAbsolutePath());
            String dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            long ms = 0;
            try { ms = Long.parseLong(dur == null ? "0" : dur); } catch (Exception ignored) { }
            long at = (long) (ms * 0.2 * 1000.0);
            b = mmr.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (b == null) b = mmr.getFrameAtTime(0);
            if (b == null) return false;
            int w = b.getWidth(), h = b.getHeight();
            if (w > width) {
                int nh = Math.max(1, Math.round((float) h * width / w));
                Bitmap s = Bitmap.createScaledBitmap(b, width, nh, true);
                if (s != b) { b.recycle(); b = s; }
            }
            try (FileOutputStream fos = new FileOutputStream(jpg)) {
                return b.compress(Bitmap.CompressFormat.JPEG, 80, fos);
            }
        } catch (Throwable t) {
            return false;
        } finally {
            if (b != null && !b.isRecycled()) b.recycle();
            try { mmr.release(); } catch (Exception ignored) { }
        }
    }
}
