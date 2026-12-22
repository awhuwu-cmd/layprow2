package com.narezany.nexo;

import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** Downloader do NewPipeExtractor com User-Agent, timeouts e cookies configuráveis. */
public final class NpeDownloader extends Downloader {
    private static final int MAX_BODY = 16 * 1024 * 1024;

    private static String ua() {
        return Config.getString("youtube_user_agent", "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36");
    }

    private static String cookieHeader() {
        StringBuilder sb = new StringBuilder();
        String text = Config.getString("youtube_cookies_text", "").trim();
        if (!text.isEmpty()) {
            if (text.contains("\t")) parseNetscape(text, sb);
            else if (text.contains("=")) {
                for (String part : text.split(";")) {
                    String p = part.trim();
                    if (p.isEmpty()) continue;
                    if (sb.length() > 0) sb.append("; ");
                    sb.append(p);
                }
            }
        }
        if (sb.length() == 0) {
            String path = Config.getString("youtube_cookies_path", "").trim();
            if (!path.isEmpty()) {
                try {
                    File f = new File(path);
                    if (f.exists() && f.isFile() && f.length() < 2 * 1024 * 1024) parseNetscape(Storage.readText(f), sb);
                } catch (Exception ignored) { }
            }
        }
        return sb.toString();
    }

    private static void parseNetscape(String text, StringBuilder sb) {
        for (String line : text.split("\\r?\\n")) {
            String l = line.trim();
            if (l.isEmpty() || l.startsWith("#")) continue;
            String[] p = l.split("\t");
            if (p.length != 7) continue;
            if (!p[0].contains("youtube.com") && !p[0].contains("google.com")) continue;
            if (sb.length() > 0) sb.append("; ");
            sb.append(p[5]).append('=').append(p[6]);
        }
    }

    @Override
    public Response execute(Request req) throws IOException, ReCaptchaException {
        HttpURLConnection c = null;
        try {
            URL u = new URL(req.url());
            c = (HttpURLConnection) u.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(Math.max(5, Config.getInt("youtube_connect_timeout_seconds", 30)) * 1000);
            c.setReadTimeout(Math.max(10, Config.getInt("youtube_read_timeout_seconds", 60)) * 1000);
            c.setRequestMethod(req.httpMethod() == null ? "GET" : req.httpMethod());
            boolean hasUA = false, hasAE = false, hasCookie = false;
            if (req.headers() != null) {
                for (Map.Entry<String, List<String>> e : req.headers().entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    for (String v : e.getValue()) c.addRequestProperty(e.getKey(), v);
                    String k = e.getKey().toLowerCase(Locale.ROOT);
                    if (k.equals("user-agent")) hasUA = true;
                    if (k.equals("accept-encoding")) hasAE = true;
                    if (k.equals("cookie")) hasCookie = true;
                }
            }
            if (!hasUA) c.setRequestProperty("User-Agent", ua());
            if (!hasAE) c.setRequestProperty("Accept-Encoding", "gzip");
            if (!hasCookie) {
                String host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
                if (host.contains("youtube.com") || host.contains("google.com") || host.contains("googlevideo.com")) {
                    String ck = cookieHeader();
                    if (!ck.isEmpty()) c.setRequestProperty("Cookie", ck);
                }
            }
            byte[] payload = req.dataToSend();
            if (payload != null) {
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(payload.length);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(payload);
                    os.flush();
                }
            }
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            byte[] data = is == null ? new byte[0] : readLimited(is, MAX_BODY);
            if (is != null) try { is.close(); } catch (Exception ignored) { }
            String enc = c.getContentEncoding();
            if (enc != null && enc.toLowerCase(Locale.ROOT).contains("gzip") && data.length > 0) {
                try {
                    data = readLimited(new GZIPInputStream(new ByteArrayInputStream(data)), MAX_BODY);
                } catch (Exception ignored) { }
            }
            Map<String, List<String>> rh = new LinkedHashMap<>();
            if (c.getHeaderFields() != null) {
                for (Map.Entry<String, List<String>> e : c.getHeaderFields().entrySet()) {
                    if (e.getKey() != null) rh.put(e.getKey(), e.getValue());
                }
            }
            return new Response(code, c.getResponseMessage(), rh, new String(data, StandardCharsets.UTF_8), c.getURL().toString());
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException(Fmt.humanError(e));
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static byte[] readLimited(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            if (bos.size() + n > max) throw new IOException("resposta grande demais");
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }
}
