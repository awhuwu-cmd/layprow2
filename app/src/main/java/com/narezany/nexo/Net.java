package com.narezany.nexo;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.zip.GZIPInputStream;

public final class Net {
    private static final int MAX_BODY = 16 * 1024 * 1024;
    private static final String DEFAULT_UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36";

    private Net() {}

    public interface Body {
        long length();
        void writeTo(OutputStream out) throws IOException;
    }

    public interface Progress {
        void onProgress(long done, long total);
    }

    public interface Cancel {
        boolean isCancelled();
    }

    public static class HttpException extends IOException {
        public final int code;
        public final String body;
        public HttpException(int code, String body) {
            super("HTTP " + code + (body == null || body.isEmpty() ? "" : " — " + Fmt.truncate(body, 300)));
            this.code = code;
            this.body = body == null ? "" : body;
        }
    }

    public static class Response {
        public int code;
        public String body = "";
        public byte[] raw = new byte[0];
        public Map<String, List<String>> headers = new LinkedHashMap<>();
        public String url = "";

        public boolean ok() { return code >= 200 && code < 300; }

        public String header(String name) {
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name) && e.getValue() != null && !e.getValue().isEmpty()) {
                    return e.getValue().get(0);
                }
            }
            return null;
        }

        public List<String> headers(String name) {
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name) && e.getValue() != null) return e.getValue();
            }
            return new ArrayList<>();
        }

        public JSONObject json() throws Exception {
            return new JSONObject(body == null ? "" : body);
        }
    }

    public static Map<String, String> headers(String... kv) {
        Map<String, String> h = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) h.put(kv[i], kv[i + 1]);
        return h;
    }

    public static Response get(String url, Map<String, String> headers, int connectMs, int readMs) throws IOException {
        return request("GET", url, headers, null, null, connectMs, readMs);
    }

    public static Response get(String url, Map<String, String> headers) throws IOException {
        return request("GET", url, headers, null, null, 20000, 30000);
    }

    public static Response postJson(String url, JSONObject json, Map<String, String> headers, int connectMs, int readMs) throws IOException {
        byte[] data = (json == null ? "{}" : json.toString()).getBytes(StandardCharsets.UTF_8);
        Map<String, String> h = headers == null ? new LinkedHashMap<>() : new LinkedHashMap<>(headers);
        return request("POST", url, h, bytesBody(data), "application/json", connectMs, readMs);
    }

    public static Response postForm(String url, Map<String, String> form, Map<String, String> headers, int connectMs, int readMs) throws IOException {
        String q = Fmt.query(form);
        return request("POST", url, headers, bytesBody(q.getBytes(StandardCharsets.UTF_8)), "application/x-www-form-urlencoded", connectMs, readMs);
    }

    public static Body bytesBody(byte[] data) {
        return new Body() {
            public long length() { return data.length; }
            public void writeTo(OutputStream out) throws IOException { out.write(data); }
        };
    }

    public static Body stringBody(String s) {
        return bytesBody(s.getBytes(StandardCharsets.UTF_8));
    }

    public static Response request(String method, String url, Map<String, String> headers, Body body, String contentType, int connectMs, int readMs) throws IOException {
        int redirects = 0;
        String cur = url;
        String m = method;
        Body b = body;
        String ct = contentType;
        while (true) {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(cur).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(connectMs);
                c.setReadTimeout(readMs);
                c.setRequestMethod(m);
                c.setRequestProperty("User-Agent", DEFAULT_UA);
                if (!hasHeader(headers, "Accept-Encoding")) c.setRequestProperty("Accept-Encoding", "gzip");
                if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
                if (b != null) {
                    c.setDoOutput(true);
                    if (ct != null) c.setRequestProperty("Content-Type", ct);
                    long len = b.length();
                    if (len >= 0) c.setFixedLengthStreamingMode(len);
                    else c.setChunkedStreamingMode(65536);
                    try (OutputStream os = c.getOutputStream()) {
                        b.writeTo(os);
                        os.flush();
                    }
                }
                int code = c.getResponseCode();
                String loc = c.getHeaderField("Location");
                if (isRedirect(code) && loc != null && redirects < 8) {
                    String next = new URL(new URL(cur), loc).toString();
                    drainQuietly(c);
                    c.disconnect();
                    if (code == 303 || ((code == 301 || code == 302) && !"GET".equals(m) && !"HEAD".equals(m))) {
                        m = "GET";
                        b = null;
                        ct = null;
                    }
                    cur = next;
                    redirects++;
                    continue;
                }
                Response r = new Response();
                r.code = code;
                r.url = cur;
                for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
                    if (e.getKey() != null) r.headers.put(e.getKey(), e.getValue());
                }
                InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
                byte[] raw = is == null ? new byte[0] : readLimited(is, MAX_BODY);
                if (is != null) is.close();
                if (raw.length > 0 && "gzip".equalsIgnoreCase(c.getContentEncoding())) {
                    raw = readAllLimited(new GZIPInputStream(new ByteArrayInputStream(raw)), MAX_BODY);
                }
                r.raw = raw;
                r.body = new String(raw, StandardCharsets.UTF_8);
                return r;
            } catch (IOException e) {
                if (c != null) c.disconnect();
                throw e;
            }
        }
    }

    private static boolean isRedirect(int code) {
        return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
    }

    private static boolean hasHeader(Map<String, String> h, String name) {
        if (h == null) return false;
        for (String k : h.keySet()) if (k != null && k.equalsIgnoreCase(name)) return true;
        return false;
    }

    private static void drainQuietly(HttpURLConnection c) {
        try {
            InputStream is = c.getErrorStream();
            if (is == null) is = c.getInputStream();
            if (is != null) { byte[] buf = new byte[2048]; while (is.read(buf) > 0) { } is.close(); }
        } catch (Exception ignored) { }
    }

    private static byte[] readLimited(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (bos.size() + n > max) throw new IOException("resposta grande demais (" + max + " bytes)");
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private static byte[] readAllLimited(InputStream in, int max) throws IOException {
        try { return readLimited(in, max); } finally { try { in.close(); } catch (Exception ignored) { } }
    }

    /** Opens a stream, following redirects, and checks the HTTP status. Caller must close the returned stream/connection. */
    public static HttpURLConnection openStream(String url, Map<String, String> headers, int connectMs, int readMs) throws IOException {
        int redirects = 0;
        String cur = url;
        while (true) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(connectMs);
            c.setReadTimeout(readMs);
            c.setRequestMethod("GET");
            c.setRequestProperty("User-Agent", DEFAULT_UA);
            c.setRequestProperty("Accept-Encoding", "identity");
            if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
            int code = c.getResponseCode();
            if (isRedirect(code)) {
                String loc = c.getHeaderField("Location");
                if (loc == null || redirects >= 8) { c.disconnect(); throw new IOException("redirecionamento inválido"); }
                String next = new URL(new URL(cur), loc).toString();
                drainQuietly(c);
                c.disconnect();
                cur = next;
                redirects++;
                continue;
            }
            if (code < 200 || code >= 300) {
                String err = "";
                try {
                    InputStream es = c.getErrorStream();
                    if (es != null) { err = new String(readLimited(es, 4096), StandardCharsets.UTF_8); es.close(); }
                } catch (Exception ignored) { }
                c.disconnect();
                throw new HttpException(code, err);
            }
            return c;
        }
    }

    /**
     * Downloads to a file; optionally resumes a partial file with Range.
     * Returns final HTTP code. Throws IOException("cancelado") when cancelled.
     */
    public static int download(String url, Map<String, String> headers, File dest, boolean resume, int connectMs, int readMs,
                               int bufferBytes, int rateLimitKbps, Progress progress, Cancel cancel) throws IOException {
        int redirects = 0;
        String cur = url;
        while (true) {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(cur).openConnection();
                c.setInstanceFollowRedirects(false);
                c.setConnectTimeout(connectMs);
                c.setReadTimeout(readMs);
                c.setRequestMethod("GET");
                c.setRequestProperty("User-Agent", DEFAULT_UA);
                c.setRequestProperty("Accept-Encoding", "identity");
                if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
                long existing = (resume && dest.exists()) ? dest.length() : 0;
                if (existing > 0) c.setRequestProperty("Range", "bytes=" + existing + "-");
                int code = c.getResponseCode();
                if (isRedirect(code)) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null || redirects >= 8) throw new IOException("redirecionamento inválido");
                    String next = new URL(new URL(cur), loc).toString();
                    drainQuietly(c);
                    c.disconnect();
                    cur = next;
                    redirects++;
                    continue;
                }
                if (code != 200 && code != 206) {
                    String err = "";
                    try {
                        InputStream es = c.getErrorStream();
                        if (es != null) { err = new String(readLimited(es, 4096), StandardCharsets.UTF_8); es.close(); }
                    } catch (Exception ignored) { }
                    throw new HttpException(code, err);
                }
                boolean append = code == 206 && existing > 0;
                long contentLen = c.getContentLengthLong();
                long total = contentLen > 0 ? (append ? existing + contentLen : contentLen) : -1;
                long done = append ? existing : 0;
                File parent = dest.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                try (InputStream is = c.getInputStream(); FileOutputStream fos = new FileOutputStream(dest, append)) {
                    byte[] buf = new byte[Math.max(8192, bufferBytes)];
                    int n;
                    long windowStart = System.currentTimeMillis();
                    long windowBytes = 0;
                    long lastReport = 0;
                    if (progress != null) progress.onProgress(done, total);
                    while ((n = is.read(buf)) > 0) {
                        if (cancel != null && cancel.isCancelled()) throw new IOException("cancelado");
                        fos.write(buf, 0, n);
                        done += n;
                        windowBytes += n;
                        long now = System.currentTimeMillis();
                        if (rateLimitKbps > 0) {
                            long expected = windowBytes * 1000L / (rateLimitKbps * 1024L);
                            long elapsed = now - windowStart;
                            if (expected > elapsed) {
                                try { Thread.sleep(Math.min(1000, expected - elapsed)); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw new IOException("cancelado"); }
                            }
                            if (now - windowStart > 1000) { windowStart = now; windowBytes = 0; }
                        }
                        if (progress != null && now - lastReport >= 300) {
                            lastReport = now;
                            progress.onProgress(done, total != -1 ? total : done);
                        }
                    }
                    fos.flush();
                    try { fos.getFD().sync(); } catch (Exception ignored) { }
                    if (progress != null) progress.onProgress(done, total != -1 ? total : done);
                }
                return code;
            } catch (IOException e) {
                throw e;
            } finally {
                if (c != null) c.disconnect();
            }
        }
    }

    public static class Multipart {
        private static final Random RND = new Random();
        private final String boundary;
        private final List<Object[]> parts = new ArrayList<>();

        public Multipart() {
            boundary = "----NexoBoundary" + Long.toHexString(System.nanoTime()) + Long.toHexString(RND.nextLong());
        }

        public String contentType() { return "multipart/form-data; boundary=" + boundary; }

        public Multipart field(String name, String value) {
            parts.add(new Object[]{"field", name, value, null, null});
            return this;
        }

        public Multipart file(String name, File file, String filename, String mime) {
            parts.add(new Object[]{"file", name, file, filename, mime});
            return this;
        }

        public Multipart bytes(String name, byte[] data, String filename, String mime) {
            parts.add(new Object[]{"bytes", name, data, filename, mime});
            return this;
        }

        private byte[] head(Object[] p) {
            StringBuilder sb = new StringBuilder();
            sb.append("--").append(boundary).append("\r\n");
            sb.append("Content-Disposition: form-data; name=\"").append(p[1]).append("\"");
            if (p[0].equals("file") || p[0].equals("bytes")) {
                sb.append("; filename=\"").append(String.valueOf(p[3]).replace("\"", "'")).append("\"");
            }
            sb.append("\r\n");
            if (p[0].equals("file") || p[0].equals("bytes")) {
                sb.append("Content-Type: ").append(p[4] == null ? "application/octet-stream" : p[4]).append("\r\n");
            }
            sb.append("\r\n");
            return sb.toString().getBytes(StandardCharsets.UTF_8);
        }

        public Body body() {
            long len = 0;
            for (Object[] p : parts) {
                len += head(p).length;
                if (p[0].equals("field")) len += String.valueOf(p[2]).getBytes(StandardCharsets.UTF_8).length;
                else if (p[0].equals("file")) len += ((File) p[2]).length();
                else len += ((byte[]) p[2]).length;
                len += 2;
            }
            len += ("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8).length;
            final long total = len;
            return new Body() {
                public long length() { return total; }
                public void writeTo(OutputStream out) throws IOException {
                    for (Object[] p : parts) {
                        out.write(head(p));
                        if (p[0].equals("field")) {
                            out.write(String.valueOf(p[2]).getBytes(StandardCharsets.UTF_8));
                        } else if (p[0].equals("file")) {
                            try (InputStream in = new java.io.FileInputStream((File) p[2])) {
                                byte[] buf = new byte[65536];
                                int n;
                                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                            }
                        } else {
                            out.write((byte[]) p[2]);
                        }
                        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
                    }
                    out.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
                }
            };
        }
    }

    public static String urlDecode(String s) {
        try { return java.net.URLDecoder.decode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    public static String lower(String s) { return s == null ? "" : s.toLowerCase(Locale.ROOT); }
}
