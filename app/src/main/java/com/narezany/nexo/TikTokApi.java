package com.narezany.nexo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class TikTokApi {
    private TikTokApi() {}

    public static class Live {
        public boolean live = false;
        public String reason = "not_live";
        public String detail = "";
        public String title = "";
        public String selectedQuality = "";
        public String selectedUrl = "";
        public long viewers = 0;
        public Map<String, String> urls = new LinkedHashMap<>();
    }

    public static String cookieHeader() {
        StringBuilder sb = new StringBuilder();
        String text = Config.getString("tiktok_cookies_text", "").trim();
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
            String path = Config.getString("tiktok_cookies_path", "").trim();
            if (!path.isEmpty()) {
                try {
                    File f = new File(path);
                    if (f.exists() && f.isFile() && f.length() < 2 * 1024 * 1024) {
                        parseNetscape(Storage.readText(f), sb);
                    }
                } catch (Exception e) {
                    LogBus.w("TikTok", "não consegui ler cookies em " + path + ": " + Fmt.humanError(e));
                }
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
            if (!p[0].contains("tiktok.com")) continue;
            if (sb.length() > 0) sb.append("; ");
            sb.append(p[5]).append('=').append(p[6]);
        }
    }

    public static boolean hasSessionCookie() {
        String c = cookieHeader();
        return c.contains("sessionid=");
    }

    public static Live check(String username) throws Exception {
        Live out = new Live();
        String ua = Config.getString("tiktok_user_agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
        Map<String, String> q = new LinkedHashMap<>();
        q.put("aid", "1988");
        q.put("app_language", "en");
        q.put("app_name", "tiktok_web");
        q.put("app_preset", "live");
        q.put("device_platform", "web");
        q.put("sourceType", "54");
        q.put("uniqueId", username);
        q.put("is_super", "false");
        String url = "https://www.tiktok.com/api-live/user/room/?" + Fmt.query(q);
        Map<String, String> h = Net.headers(
                "User-Agent", ua,
                "Accept", "application/json, text/plain, */*",
                "Accept-Language", "en-US,en;q=0.9",
                "Referer", "https://www.tiktok.com/@" + username + "/live");
        String cookies = cookieHeader();
        if (!cookies.isEmpty()) h.put("Cookie", cookies);
        Net.Response r;
        try {
            r = Net.get(url, h, 20000, 25000);
        } catch (Exception e) {
            out.reason = "error";
            out.detail = Fmt.humanError(e);
            return out;
        }
        if (r.code == 403) { out.reason = "forbidden"; out.detail = "HTTP 403 (rate-limit/bloqueio do TikTok)"; return out; }
        if (r.code == 404) { out.reason = "not_live"; out.detail = "não está ao vivo"; return out; }
        if (!r.ok()) { out.reason = "error"; out.detail = "HTTP " + r.code + " " + Fmt.truncate(r.body, 160); return out; }
        JSONObject root;
        try { root = new JSONObject(r.body); } catch (Exception e) { out.reason = "error"; out.detail = "resposta não-JSON do TikTok"; return out; }
        JSONObject data = root.optJSONObject("data");
        if (data == null) {
            out.reason = root.optInt("status_code", 0) == 19881007 ? "not_live" : "error";
            out.detail = root.optString("message", root.optString("prompts", "sem dados"));
            return out;
        }
        JSONObject liveRoom = data.optJSONObject("liveRoom");
        int status = liveRoom == null ? 4 : liveRoom.optInt("status", 4);
        if (status == 4 || status == 0) {
            out.reason = "not_live";
            out.detail = "usuário não está ao vivo";
            return out;
        }
        out.title = liveRoom == null ? "" : liveRoom.optString("title", "");
        out.viewers = data.optLong("stats", data.optJSONObject("liveRoom") != null ? data.optJSONObject("liveRoom").optLong("liveSubInfo", 0) : 0);
        // coleta URLs de todos os campos de stream
        List<String> roots = new ArrayList<>();
        JSONObject streamData = data.optJSONObject("streamData");
        if (streamData != null) {
            JSONObject pull = streamData.optJSONObject("pull_data");
            if (pull != null) {
                Object sd = pull.opt("stream_data");
                if (sd instanceof String) roots.add((String) sd);
                else if (sd != null) roots.add(sd.toString());
            }
            Object hevc = streamData.opt("hevcStreamData");
            if (hevc == null) hevc = streamData.opt("hevc_stream_data");
            if (hevc != null) {
                if (hevc instanceof String) roots.add((String) hevc);
                else roots.add(hevc.toString());
            }
        }
        if (liveRoom != null) {
            Object hevc = liveRoom.opt("hevcStreamData");
            if (hevc != null) roots.add(hevc instanceof String ? (String) hevc : hevc.toString());
        }
        for (String s : roots) {
            try {
                JSONObject j = new JSONObject(s);
                collectFlv(j, "", false, out.urls, 0);
            } catch (Exception ignored) {
                // pode ser JSON array ou string escapada; tenta achar o primeiro '{'
                int i = s.indexOf('{');
                if (i >= 0) {
                    try { collectFlv(new JSONObject(s.substring(i)), "", false, out.urls, 0); } catch (Exception ignored2) { }
                }
            }
        }
        if (out.urls.isEmpty()) {
            out.reason = "not_live";
            out.detail = "ao vivo, mas sem URL FLV disponível (status " + status + ")";
            return out;
        }
        out.live = true;
        out.reason = "ok";
        // escolhe pela ordem de qualidade configurada
        String[] pref = Config.getString("tiktok_quality", "h264_origin,h264_hd,h264_sd,h264_ld,best").split(",");
        String chosenKey = null;
        for (String raw : pref) {
            String token = raw.trim().toLowerCase();
            if (token.isEmpty()) continue;
            if (token.equals("best")) {
                // melhor H.264 disponível na ordem origin/hd/sd/ld
                for (String lvl : new String[]{"origin", "hd", "sd", "ld"}) {
                    for (Map.Entry<String, String> e : out.urls.entrySet()) {
                        String k = e.getKey();
                        if (!k.contains("hevc") && k.endsWith(":" + lvl)) { chosenKey = k; break; }
                    }
                    if (chosenKey != null) break;
                }
                if (chosenKey == null && !out.urls.isEmpty()) chosenKey = out.urls.keySet().iterator().next();
            } else {
                for (Map.Entry<String, String> e : out.urls.entrySet()) {
                    String k = e.getKey();
                    boolean kHevc = k.contains("hevc");
                    boolean tHevc = token.contains("hevc");
                    String qOnly = token.replace("h264_", "").replace("hevc_", "");
                    if (token.startsWith("hevc_") || token.startsWith("h264_")) {
                        if (kHevc != tHevc) continue;
                        if (k.endsWith(":" + qOnly)) { chosenKey = k; break; }
                    } else if (token.equals("origin") || token.equals("hd") || token.equals("sd") || token.equals("ld")) {
                        if (!kHevc && k.endsWith(":" + qOnly)) { chosenKey = k; break; }
                    } else if (token.equals("hevc")) {
                        if (kHevc) { chosenKey = k; break; }
                    } else if (token.equals("h264")) {
                        if (!kHevc) { chosenKey = k; break; }
                    } else if (k.equals(token)) {
                        chosenKey = k; break;
                    }
                }
            }
            if (chosenKey != null) break;
        }
        if (chosenKey == null) chosenKey = out.urls.keySet().iterator().next();
        out.selectedQuality = chosenKey;
        out.selectedUrl = out.urls.get(chosenKey);
        return out;
    }

    private static void collectFlv(JSONObject obj, String path, boolean hevcHint, Map<String, String> out, int depth) {
        if (depth > 10) return;
        JSONArray names = obj.names();
        if (names == null) return;
        for (int i = 0; i < names.length(); i++) {
            String key = names.optString(i);
            Object val = obj.opt(key);
            String childPath = path.isEmpty() ? key : path + "." + key;
            boolean hevc = hevcHint || childPath.toLowerCase().contains("hevc");
            if (val instanceof JSONObject) {
                collectFlv((JSONObject) val, childPath, hevc, out, depth + 1);
            } else if (val instanceof JSONArray) {
                JSONArray arr = (JSONArray) val;
                for (int j = 0; j < arr.length(); j++) {
                    Object av = arr.opt(j);
                    if (av instanceof JSONObject) collectFlv((JSONObject) av, childPath + "[" + j + "]", hevc, out, depth + 1);
                }
            } else if (val instanceof String) {
                String s = ((String) val).trim();
                if (s.startsWith("{") || s.startsWith("[")) {
                    try {
                        if (s.startsWith("{")) collectFlv(new JSONObject(s), childPath, hevc, out, depth + 1);
                    } catch (Exception ignored) { }
                } else if ((key.equalsIgnoreCase("flv") || key.toLowerCase().endsWith("_flv")) && (s.startsWith("http://") || s.startsWith("https://"))) {
                    // qualidade = penúltimo/antepenúltimo segmento conhecido
                    String quality = "origin";
                    String[] seg = childPath.split("\\.");
                    for (int k = seg.length - 1; k >= 0; k--) {
                        String sg = seg[k].toLowerCase().replace("stream_data", "");
                        if (sg.startsWith("origin") || sg.startsWith("hd") || sg.startsWith("sd") || sg.startsWith("ld") || sg.startsWith("uhd") || sg.startsWith("full")) {
                            quality = sg.startsWith("uhd") || sg.startsWith("full") ? "origin" : (sg.startsWith("hd") ? "hd" : sg.startsWith("sd") ? "sd" : sg.startsWith("ld") ? "ld" : "origin");
                            break;
                        }
                    }
                    String full = (hevc ? "hevc:" : "h264:") + quality + (out.containsKey((hevc ? "hevc:" : "h264:") + quality) ? ":" + depth + "_" + i : "");
                    // mantém também a chave original do caminho para escolha manual
                    out.put(childPath, s);
                    if (!out.containsKey((hevc ? "hevc:" : "h264:") + quality)) out.put((hevc ? "hevc:" : "h264:") + quality, s);
                }
            }
        }
    }
}
