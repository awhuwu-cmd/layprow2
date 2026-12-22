package com.narezany.nexo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Fallbacks de download do YouTube portados do yt9.js: Cobalt, loader.to e y2down. */
public final class YtFallbacks {
    private YtFallbacks() { }

    private static String ua() {
        return Config.getString("youtube_user_agent", "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36");
    }

    private static int connMs() { return Math.max(5, Config.getInt("youtube_connect_timeout_seconds", 30)) * 1000; }
    private static int readMs() { return Math.max(10, Config.getInt("youtube_read_timeout_seconds", 60)) * 1000; }

    private static List<String> lines(String key, String def) {
        List<String> out = new ArrayList<>();
        String raw = Config.getString(key, def);
        for (String s : raw.split("\\r?\\n")) {
            s = s.trim();
            if (!s.isEmpty()) out.add(s.replaceAll("/+$", ""));
        }
        return out;
    }

    // ------------------------------------------------------------------ Cobalt

    public static String resolveCobalt(String videoUrl, int height) throws Exception {
        int nearest = nearestHeight(height);
        String q = String.valueOf(nearest);
        List<String> instances = lines("youtube_cobalt_instances", "https://api.cobalt.tools\nhttps://cobalt.api.timelessnesses.me\nhttps://co.wuk.sh");
        if (instances.isEmpty()) throw new Exception("nenhuma instância do Cobalt configurada");
        StringBuilder errs = new StringBuilder();
        for (String base : instances) {
            try {
                LogBus.i("YouTube", "   Cobalt: tentando " + base + "…");
                Map<String, String> h = Net.headers(
                        "Accept", "application/json",
                        "Content-Type", "application/json",
                        "User-Agent", ua(),
                        "Origin", "https://cobalt.tools",
                        "Referer", "https://cobalt.tools/");
                JSONObject body = new JSONObject();
                body.put("url", videoUrl);
                body.put("videoQuality", q);
                body.put("audioFormat", "mp4");
                body.put("downloadMode", "auto");
                body.put("filenameStyle", "basic");
                body.put("vQuality", q);
                body.put("vCodec", "h264");
                body.put("filenamePattern", "basic");
                body.put("isAudioMuted", false);
                Net.Response r = Net.request("POST", base + "/", h, Net.bytesBody(body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)), "application/json", connMs(), 40000);
                if (r.code == 404 || r.code == 405) {
                    // instância antiga: tenta GET ?url=
                    Map<String, String> gh = Net.headers("Accept", "application/json", "User-Agent", ua());
                    r = Net.get(base + "/?url=" + Fmt.enc(videoUrl) + "&vQuality=" + q + "&vCodec=h264", gh, connMs(), 40000);
                }
                if (r.code != 200) { errs.append(base).append(" HTTP ").append(r.code).append(" | "); continue; }
                JSONObject j;
                try { j = new JSONObject(r.body); } catch (Exception e) { errs.append(base).append(" não-JSON | "); continue; }
                String status = j.optString("status", "");
                String url = j.optString("url", "");
                if ("error".equals(status)) {
                    String err = j.optJSONObject("error") != null ? j.optJSONObject("error").optString("code", j.optJSONObject("error").toString()) : j.optString("text", "erro");
                    errs.append(base).append(" ").append(Fmt.truncate(err, 80)).append(" | ");
                    continue;
                }
                if (!url.isEmpty()) {
                    LogBus.i("YouTube", "   Cobalt encontrou link em " + base + ".");
                    return url;
                }
                JSONArray picker = j.optJSONArray("picker");
                if (picker != null && picker.length() > 0) {
                    String best = "";
                    int bestDiff = Integer.MAX_VALUE;
                    for (int i = 0; i < picker.length(); i++) {
                        JSONObject p = picker.optJSONObject(i);
                        if (p == null) continue;
                        String u = p.optString("url", "");
                        if (u.isEmpty()) continue;
                        int hgt = parseHeight(p.optString("quality", p.optString("label", "0")));
                        int diff = Math.abs(hgt - height);
                        if (best.isEmpty() || diff < bestDiff) { best = u; bestDiff = diff; }
                    }
                    if (!best.isEmpty()) {
                        LogBus.i("YouTube", "   Cobalt (picker) escolheu um link em " + base + ".");
                        return best;
                    }
                }
                errs.append(base).append(" resposta sem url | ");
            } catch (Exception e) {
                errs.append(base).append(" ").append(Fmt.humanError(e)).append(" | ");
            }
        }
        throw new Exception("Cobalt falhou: " + Fmt.truncate(errs.toString(), 300));
    }

    // ------------------------------------------------------------------ loader.to

    public static String resolveLoaderTo(String videoUrl, int height) throws Exception {
        String host = Config.getString("youtube_loader_host", "https://loader.to").replaceAll("/+$", "");
        int nearest = nearestHeight(height);
        String fmt;
        if (nearest >= 2160) fmt = "4k";
        else if (nearest >= 1440) fmt = "1440p";
        else fmt = String.valueOf(nearest);
        LogBus.i("YouTube", "   loader.to (" + fmt + "): iniciando requisição…");
        Map<String, String> h = Net.headers(
                "Accept", "application/json",
                "X-Requested-With", "XMLHttpRequest",
                "User-Agent", ua(),
                "Referer", host + "/");
        Net.Response init = Net.get(host + "/api/button/?url=" + Fmt.enc(videoUrl) + "&f=" + Fmt.enc(fmt), h, connMs(), 30000);
        if (init.code != 200) throw new Exception("loader.to HTTP " + init.code);
        JSONObject initData;
        try { initData = new JSONObject(init.body); } catch (Exception e) { throw new Exception("loader.to resposta não-JSON"); }
        String id = initData.optString("id", "");
        if (id.isEmpty()) throw new Exception("loader.to não retornou id");
        long timeoutMs = Math.max(15, Config.getInt("youtube_loader_timeout_seconds", 120)) * 1000L;
        long deadline = System.currentTimeMillis() + timeoutMs;
        Map<String, String> ph = Net.headers("Accept", "application/json", "User-Agent", ua(), "Referer", host + "/");
        int dots = 0;
        while (System.currentTimeMillis() < deadline) {
            try { Thread.sleep(3000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw new Exception("loader.to interrompido"); }
            try {
                Net.Response poll = Net.get(host + "/api/button/download/?id=" + Fmt.enc(id), ph, connMs(), 20000);
                if (poll.code != 200) continue;
                JSONObject pd;
                try { pd = new JSONObject(poll.body); } catch (Exception e) { continue; }
                String dl = "";
                if (pd.optBoolean("success", false)) dl = pd.optString("download_url", pd.optString("url", ""));
                if (dl.isEmpty() && pd.optJSONObject("download") != null) dl = pd.optJSONObject("download").optString("url", "");
                if (dl.isEmpty()) dl = pd.optString("url", pd.optString("dlink", ""));
                if (!dl.isEmpty()) {
                    LogBus.i("YouTube", "   loader.to pronto.");
                    return dl;
                }
            } catch (Exception ignored) { }
        }
        throw new Exception("loader.to não gerou o link a tempo (" + (timeoutMs / 1000) + "s)");
    }

    // ------------------------------------------------------------------ y2down

    public static String resolveY2down(String videoUrl, int height) throws Exception {
        List<String> hosts = lines("youtube_y2down_hosts", "https://y2down.to\nhttps://y2down.cc\nhttps://en.y2down.app");
        if (hosts.isEmpty()) throw new Exception("nenhum host do y2down configurado");
        StringBuilder errs = new StringBuilder();
        for (String host : hosts) {
            try {
                LogBus.i("YouTube", "   y2down: tentando " + host + "…");
                Map<String, String> hh = Net.headers("User-Agent", ua(), "Accept", "text/html");
                Net.Response home = Net.get(host + "/en/", hh, connMs(), 30000);
                String csrf = "";
                Matcher m = Pattern.compile("name=\"_token\"\\s+value=\"([^\"]+)\"").matcher(home.body == null ? "" : home.body);
                if (m.find()) csrf = m.group(1);
                String cookies = cookiesFrom(home);
                String form = (csrf.isEmpty() ? "" : "_token=" + Fmt.enc(csrf) + "&") + "url=" + Fmt.enc(videoUrl);
                Map<String, String> ah = Net.headers(
                        "User-Agent", ua(),
                        "Accept", "application/json, text/javascript, */*",
                        "Referer", host + "/en/",
                        "X-Requested-With", "XMLHttpRequest",
                        "Content-Type", "application/x-www-form-urlencoded");
                if (!cookies.isEmpty()) ah.put("Cookie", cookies);
                Net.Response analyze = Net.request("POST", host + "/en/analyze", ah, Net.stringBody(form), "application/x-www-form-urlencoded", connMs(), 40000);
                JSONObject info = null;
                if (analyze.code == 200) {
                    try { info = new JSONObject(analyze.body); } catch (Exception ignored) { }
                }
                if (info == null) {
                    Map<String, String> altH = Net.headers(
                            "User-Agent", ua(),
                            "Accept", "application/json",
                            "Referer", host + "/",
                            "X-Requested-With", "XMLHttpRequest");
                    if (!cookies.isEmpty()) altH.put("Cookie", cookies);
                    Net.Response alt = Net.request("POST", host + "/api/json", altH, Net.stringBody("url=" + Fmt.enc(videoUrl)), "application/x-www-form-urlencoded", connMs(), 40000);
                    try { info = new JSONObject(alt.body); } catch (Exception e) {
                        errs.append(host).append(" HTTP ").append(analyze.code).append(" sem JSON | ");
                        continue;
                    }
                }
                String dl = pickY2downLink(info, height);
                if (!dl.isEmpty()) {
                    LogBus.i("YouTube", "   y2down pronto (" + host + ").");
                    return dl;
                }
                errs.append(host).append(" sem links | ");
            } catch (Exception e) {
                errs.append(host).append(" ").append(Fmt.humanError(e)).append(" | ");
            }
        }
        throw new Exception("y2down falhou: " + Fmt.truncate(errs.toString(), 300));
    }

    private static String pickY2downLink(JSONObject info, int height) {
        if (info == null) return "";
        List<JSONObject> links = new ArrayList<>();
        Object raw = info.opt("links");
        if (raw == null) raw = info.opt("formats");
        if (raw == null) raw = info.opt("data");
        if (raw == null) {
            for (String k : new String[]{"medias", "items", "result"}) {
                if (info.has(k)) { raw = info.opt(k); break; }
            }
        }
        collectLinks(raw, links, 0);
        if (links.isEmpty()) return "";
        String best = "";
        int bestDiff = Integer.MAX_VALUE;
        for (JSONObject l : links) {
            String u = firstStr(l, new String[]{"url", "link", "download_url"});
            if (u.isEmpty() || !(u.startsWith("http://") || u.startsWith("https://"))) continue;
            String type = firstStr(l, new String[]{"type", "format", "ext", "mime"}).toLowerCase(Locale.ROOT);
            if (type.matches(".*(audio|mp3|m4a).*") && !type.contains("mp4")) continue;
            int q = parseHeight(firstStr(l, new String[]{"q", "quality", "height", "label"}));
            if (q <= 0) q = parseHeight(u);
            int diff = q > 0 ? Math.abs(q - height) : 1000;
            if (best.isEmpty() || diff < bestDiff) { best = u; bestDiff = diff; }
        }
        if (best.isEmpty()) {
            for (JSONObject l : links) {
                String u = firstStr(l, new String[]{"url", "link", "download_url"});
                if (!u.isEmpty() && (u.startsWith("http://") || u.startsWith("https://"))) return u;
            }
        }
        return best;
    }

    private static void collectLinks(Object node, List<JSONObject> out, int depth) {
        if (node == null || depth > 5) return;
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            for (int i = 0; i < arr.length(); i++) collectLinks(arr.opt(i), out, depth + 1);
        } else if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            if (o.has("url") || o.has("link") || o.has("download_url")) out.add(o);
            for (String k : new String[]{"links", "formats", "data", "medias", "items", "list", "video", "videos"}) {
                if (o.has(k)) collectLinks(o.opt(k), out, depth + 1);
            }
        }
    }

    private static String firstStr(JSONObject o, String[] keys) {
        for (String k : keys) {
            if (o.has(k) && !o.isNull(k)) {
                String s = String.valueOf(o.opt(k)).trim();
                if (!s.isEmpty() && !"null".equals(s)) return s;
            }
        }
        return "";
    }

    private static String cookiesFrom(Net.Response r) {
        StringBuilder sb = new StringBuilder();
        try {
            List<String> cs = r.headers("Set-Cookie");
            if (cs == null) return "";
            for (String c : cs) {
                if (c == null) continue;
                String first = c.split(";", 2)[0].trim();
                if (first.isEmpty() || !first.contains("=")) continue;
                if (sb.length() > 0) sb.append("; ");
                sb.append(first);
            }
        } catch (Exception ignored) { }
        return sb.toString();
    }

    public static int parseHeight(String s) {
        if (s == null) return 0;
        Matcher m = Pattern.compile("(\\d{3,4})").matcher(s);
        if (m.find()) {
            try { return Integer.parseInt(m.group(1)); } catch (Exception ignored) { }
        }
        return 0;
    }

    public static int nearestHeight(int h) {
        int[] hs = {2160, 1440, 1080, 720, 480, 360, 240, 144};
        for (int x : hs) if (x <= h) return x;
        return 144;
    }
}
