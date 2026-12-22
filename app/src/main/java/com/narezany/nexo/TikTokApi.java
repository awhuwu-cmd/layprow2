package com.narezany.nexo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.LinkedHashMap;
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
            if (l.startsWith("#HttpOnly_")) l = l.substring("#HttpOnly_".length());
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
        for (String part : c.split(";")) {
            String p = part.trim();
            int i = p.indexOf('=');
            if (i > 0 && "sessionid".equals(p.substring(0, i).trim()) && i + 1 < p.length() && !p.substring(i + 1).trim().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** Resultado da verificação da conta logada nos cookies do TikTok. */
    public static class Account {
        public boolean configured = false;
        public boolean hasSessionId = false;
        public boolean ok = false;
        public String username = "";
        public String state = "no_cookies";
        public String detail = "";
        public long checkedAt = 0;

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("configured", configured);
                o.put("hasSessionId", hasSessionId);
                o.put("ok", ok);
                o.put("username", username);
                o.put("state", state);
                o.put("detail", detail);
                o.put("checkedAt", checkedAt);
            } catch (Exception ignored) { }
            return o;
        }
    }

    private static volatile Account lastAccount = null;
    private static volatile boolean accountCheckRunning = false;
    private static volatile boolean accountCheckPending = false;
    private static final Object ACCOUNT_LOCK = new Object();

    public static Account cachedAccount() { return lastAccount; }

    public static void invalidateAccount() { lastAccount = null; }

    public static JSONObject cachedAccountJson() {
        Account a = lastAccount;
        if (a == null) {
            JSONObject o = new JSONObject();
            try {
                o.put("state", accountCheckRunning ? "checking" : "pending");
                o.put("detail", accountCheckRunning ? "verificando conta pelos cookies…" : "toque em “verificar conta” para consultar os cookies");
                o.put("ok", false);
            } catch (Exception ignored) { }
            return o;
        }
        return a.toJson();
    }

    /**
     * Consulta a conta logada usando os cookies salvos (mesmo endpoint usado pelo script original).
     * Nunca expõe os valores dos cookies; apenas o estado e o @ da conta.
     */
    public static Account checkAccount() {
        Account a = new Account();
        a.checkedAt = System.currentTimeMillis();
        String text = Config.getString("tiktok_cookies_text", "").trim();
        String path = Config.getString("tiktok_cookies_path", "").trim();
        boolean pathExists = false;
        if (!path.isEmpty()) {
            try { File f = new File(path); pathExists = f.exists() && f.isFile(); } catch (Exception ignored) { }
        }
        a.configured = !text.isEmpty() || pathExists;
        String cookies = cookieHeader();
        if (cookies.isEmpty()) {
            a.state = "no_cookies";
            if (!a.configured) {
                a.detail = "cookies.txt não existe/não configurado — rodando sem sessão";
            } else if (!text.isEmpty() || pathExists) {
                a.detail = "cookies configurados, mas sem cookies do tiktok.com (formato Netscape?)";
            } else {
                a.detail = "sem cookies do tiktok.com — rodando sem sessão";
            }
            return a;
        }
        a.hasSessionId = hasSessionCookie();
        if (!a.hasSessionId) {
            a.state = "no_sessionid";
            a.detail = "SEM 'sessionid' — exportado deslogado. Exporte de novo logado.";
            return a;
        }
        String ua = Config.getString("tiktok_user_agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
        Map<String, String> h = Net.headers(
                "User-Agent", ua,
                "Accept", "application/json, text/plain, */*",
                "Accept-Language", "en-US,en;q=0.9",
                "Referer", "https://www.tiktok.com/",
                "Cookie", cookies);
        Net.Response r;
        try {
            r = Net.get("https://www.tiktok.com/passport/web/account/info/?aid=1988&app_language=en&device_platform=web_pc", h, 20000, 20000);
        } catch (Exception e) {
            a.state = "error";
            a.detail = "tem sessionid, mas não consegui confirmar a conta (" + Fmt.humanError(e) + ")";
            return a;
        }
        if (!r.ok()) {
            a.state = "error";
            a.detail = "tem sessionid, mas não consegui confirmar a conta (HTTP " + r.code + ")";
            return a;
        }
        try {
            JSONObject root = new JSONObject(r.body);
            JSONObject data = root.optJSONObject("data");
            String name = data == null ? "" : data.optString("username", data.optString("screen_name", "")).trim();
            if (name.isEmpty() && data != null) name = data.optString("screen_name", "").trim();
            if (!name.isEmpty()) {
                a.ok = true;
                a.username = name;
                a.state = "ok";
                a.detail = "logado como @" + name;
                return a;
            }
            a.state = "unconfirmed";
            String msg = root.optString("message", "");
            a.detail = "tem sessionid, mas o TikTok não confirmou a conta (sessão expirada ou endpoint mudou)";
            if (!msg.isEmpty() && !"success".equalsIgnoreCase(msg)) a.detail += " [" + Fmt.truncate(msg, 80) + "]";
        } catch (Exception e) {
            a.state = "unconfirmed";
            a.detail = "tem sessionid, mas o TikTok não confirmou a conta (resposta inválida do endpoint)";
        }
        return a;
    }

    public static void logAccount(Account a) {
        if (a == null) return;
        if (a.ok) LogBus.i("TikTok", "[COOKIE] ✔ logado como @" + a.username);
        else if ("no_sessionid".equals(a.state)) LogBus.w("TikTok", "[COOKIE] ✘ SEM 'sessionid' — exportado deslogado. Exporte de novo logado.");
        else if ("no_cookies".equals(a.state)) LogBus.w("TikTok", "[COOKIE] ✘ " + a.detail);
        else if ("unconfirmed".equals(a.state)) LogBus.w("TikTok", "[COOKIE] ? " + a.detail);
        else LogBus.w("TikTok", "[COOKIE] ? " + a.detail);
    }

    public static Account refreshAccountSync(boolean log) {
        Account a = checkAccount();
        lastAccount = a;
        if (log) logAccount(a);
        return a;
    }

    public static void refreshAccountAsync(boolean log) {
        synchronized (ACCOUNT_LOCK) {
            if (accountCheckRunning) {
                accountCheckPending = true;
                return;
            }
            accountCheckRunning = true;
        }
        Thread t = new Thread(() -> {
            boolean again = true;
            while (again) {
                try {
                    refreshAccountSync(log);
                } catch (Throwable ignored) {
                }
                synchronized (ACCOUNT_LOCK) {
                    if (accountCheckPending) {
                        accountCheckPending = false;
                    } else {
                        accountCheckRunning = false;
                        again = false;
                    }
                }
            }
        }, "nexo-tiktok-account");
        t.setDaemon(true);
        t.start();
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
        JSONObject stats = data.optJSONObject("stats");
        out.viewers = stats != null ? stats.optLong("userCount", 0) : 0;

        // streamData (H.264 por padrão) e hevcStreamData (H.265) ficam dentro de liveRoom.
        // O codec real de cada variante é lido de sdk_params.VCodec/v_codec quando presente.
        Object sdObj = liveRoom != null ? liveRoom.opt("streamData") : null;
        if (sdObj == null) sdObj = data.opt("streamData");
        Object hevcObj = liveRoom != null ? liveRoom.opt("hevcStreamData") : null;
        if (hevcObj == null && liveRoom != null) hevcObj = liveRoom.opt("hevc_stream_data");
        if (hevcObj == null) hevcObj = data.opt("hevcStreamData");

        parseStreams(sdObj, "h264", out.urls, 0);
        parseStreams(hevcObj, "hevc", out.urls, 0);

        // Formatos antigos/alternativos: procura objetos com stream_data em qualquer lugar do "data".
        if (out.urls.isEmpty()) {
            collectFlv(data, "data", "h264", out.urls, 0);
        }

        if (out.urls.isEmpty()) {
            out.reason = "not_live";
            out.detail = "ao vivo, mas sem URL FLV disponível (status " + status + ")";
            return out;
        }
        out.live = true;
        out.reason = "ok";

        String[] pref = Config.getString("tiktok_quality", "h264_origin,h264_hd,h264_sd,h264_ld,best").split(",");
        String chosenKey = null;
        for (String raw : pref) {
            String key = pickToken(out.urls, raw);
            if (key != null) { chosenKey = key; break; }
        }
        if (chosenKey == null) chosenKey = pickBestH264(out.urls);
        if (chosenKey == null) chosenKey = out.urls.keySet().iterator().next();
        out.selectedQuality = chosenKey;
        out.selectedUrl = out.urls.get(chosenKey);
        return out;
    }

    private static final String[] H264_ORDER = {"origin", "full", "uhd_60", "uhd", "hd_60", "hd", "sd", "ld", "ao", "auto"};

    private static String pickBestH264(Map<String, String> urls) {
        for (String q : H264_ORDER) {
            String k = "h264:" + q;
            if (urls.containsKey(k)) return k;
        }
        for (String k : urls.keySet()) if (k.startsWith("h264:")) return k;
        return null;
    }

    private static String pickFirst(Map<String, String> urls, String prefix) {
        for (String k : urls.keySet()) if (k.startsWith(prefix)) return k;
        return null;
    }

    /** Aceita tokens como h264_origin, h264:origin, hevc_hd, h265_origin, best, h264, hevc, origin... */
    private static String pickToken(Map<String, String> urls, String rawToken) {
        if (rawToken == null) return null;
        String token = rawToken.trim().toLowerCase().replace('-', '_');
        if (token.isEmpty()) return null;
        if (token.equals("best") || token.equals("worst") || token.equals("h264") || token.equals("avc") || token.equals("auto")) {
            return pickBestH264(urls);
        }
        if (token.equals("hevc") || token.equals("h265")) {
            return pickFirst(urls, "hevc:");
        }
        String codec = null;
        String q = null;
        if (token.startsWith("h264_") || token.startsWith("h264:")) { codec = "h264"; q = token.substring(5); }
        else if (token.startsWith("avc_") || token.startsWith("avc:")) { codec = "h264"; q = token.substring(4); }
        else if (token.startsWith("hevc_") || token.startsWith("hevc:")) { codec = "hevc"; q = token.substring(5); }
        else if (token.startsWith("h265_") || token.startsWith("h265:")) { codec = "hevc"; q = token.substring(5); }
        if (codec != null) {
            if (q.isEmpty() || q.equals("best")) return codec.equals("h264") ? pickBestH264(urls) : pickFirst(urls, "hevc:");
            String k = codec + ":" + q;
            return urls.containsKey(k) ? k : null;
        }
        // token só com a qualidade: prefere H.264
        String k264 = "h264:" + token;
        if (urls.containsKey(k264)) return k264;
        String khevc = "hevc:" + token;
        if (urls.containsKey(khevc)) return khevc;
        return urls.containsKey(token) ? token : null;
    }

    private static String normalizeCodec(String c) {
        if (c == null) return "";
        String v = c.trim().toLowerCase();
        if (v.equals("avc") || v.equals("avc1") || v.equals("h264") || v.equals("h.264")) return "h264";
        if (v.equals("hevc") || v.equals("h265") || v.equals("h.265") || v.equals("hvc1") || v.equals("hev1")) return "hevc";
        return "";
    }

    private static String normalizeQuality(String q) {
        if (q == null) return "origin";
        String v = q.trim().toLowerCase();
        for (String p : new String[]{"h264_", "h265_", "hevc_", "avc_"}) {
            if (v.startsWith(p)) v = v.substring(p.length());
        }
        return v.isEmpty() ? "origin" : v;
    }

    private static String codecOfVariant(JSONObject vo, String defaultCodec) {
        Object sp = vo.opt("sdk_params");
        JSONObject spObj = null;
        if (sp instanceof JSONObject) spObj = (JSONObject) sp;
        else if (sp instanceof String) {
            try { spObj = new JSONObject((String) sp); } catch (Exception ignored) { }
        }
        if (spObj != null) {
            String c = normalizeCodec(spObj.optString("VCodec", spObj.optString("v_codec", "")));
            if (!c.isEmpty()) return c;
        }
        String c2 = normalizeCodec(vo.optString("vcodec", vo.optString("codec", "")));
        if (!c2.isEmpty()) return c2;
        return "hevc".equals(defaultCodec) ? "hevc" : "h264";
    }

    private static void addVariant(JSONObject qobj, String quality, JSONObject vo, String defaultCodec, Map<String, String> out) {
        if (vo == null) return;
        String flv = vo.optString("flv", "").trim();
        if (!(flv.startsWith("http://") || flv.startsWith("https://"))) return;
        String codec = codecOfVariant(vo, defaultCodec);
        String key = codec + ":" + normalizeQuality(quality);
        if (!out.containsKey(key)) out.put(key, flv);
    }

    /** Recebe um objeto {"pull_data":{"stream_data":"..."}} ou a string JSON do stream_data. */
    private static JSONObject asJsonObject(Object node) {
        Object v = node;
        for (int d = 0; d < 5 && v != null; d++) {
            if (v instanceof JSONObject) {
                JSONObject o = (JSONObject) v;
                JSONObject pull = o.optJSONObject("pull_data");
                Object inner = pull != null ? pull.opt("stream_data") : null;
                if (inner == null) inner = o.opt("stream_data");
                if (inner != null) { v = inner; continue; }
                return o;
            }
            if (v instanceof String) {
                String s = ((String) v).trim();
                int i = s.indexOf('{');
                if (i < 0) return null;
                try { v = new JSONObject(s.substring(i)); } catch (Exception e) { return null; }
                continue;
            }
            return null;
        }
        return v instanceof JSONObject ? (JSONObject) v : null;
    }

    private static void parseStreams(Object node, String defaultCodec, Map<String, String> out, int depth) {
        JSONObject j = asJsonObject(node);
        if (j == null || depth > 6) return;
        JSONObject container = j;
        JSONObject inner = j.optJSONObject("data");
        if (inner != null) container = inner;
        JSONArray names = container.names();
        if (names != null) {
            for (int i = 0; i < names.length(); i++) {
                String name = names.optString(i);
                Object val = container.opt(name);
                if (!(val instanceof JSONObject)) continue;
                JSONObject qobj = (JSONObject) val;
                // variante principal primeiro
                JSONObject main = qobj.optJSONObject("main");
                if (main != null) addVariant(qobj, name, main, defaultCodec, out);
                if (qobj.has("flv")) addVariant(qobj, name, qobj, defaultCodec, out);
                JSONArray vnames = qobj.names();
                if (vnames != null) {
                    for (int k = 0; k < vnames.length(); k++) {
                        String vn = vnames.optString(k);
                        if (vn.equals("main")) continue;
                        Object vv = qobj.opt(vn);
                        if (vv instanceof JSONObject) addVariant(qobj, name, (JSONObject) vv, defaultCodec, out);
                    }
                }
            }
        }
        // fallback para estruturas fora do padrão (ex.: FLV em campos aninhados)
        collectFlv(container, "", defaultCodec, out, depth + 1);
    }

    private static void collectFlv(JSONObject obj, String path, String defaultCodec, Map<String, String> out, int depth) {
        if (depth > 10) return;
        JSONArray names = obj.names();
        if (names == null) return;
        for (int i = 0; i < names.length(); i++) {
            String key = names.optString(i);
            Object val = obj.opt(key);
            String childPath = path.isEmpty() ? key : path + "." + key;
            String lowPath = childPath.toLowerCase();
            boolean hevc = lowPath.contains("hevc") || lowPath.contains("h265") || "hevc".equals(defaultCodec);
            if (val instanceof JSONObject) {
                collectFlv((JSONObject) val, childPath, defaultCodec, out, depth + 1);
            } else if (val instanceof JSONArray) {
                JSONArray arr = (JSONArray) val;
                for (int j = 0; j < arr.length(); j++) {
                    Object av = arr.opt(j);
                    if (av instanceof JSONObject) collectFlv((JSONObject) av, childPath + "[" + j + "]", defaultCodec, out, depth + 1);
                }
            } else if (val instanceof String) {
                String s = ((String) val).trim();
                if (s.startsWith("{")) {
                    try { collectFlv(new JSONObject(s), childPath, defaultCodec, out, depth + 1); } catch (Exception ignored) { }
                } else if (key.equalsIgnoreCase("flv") && (s.startsWith("http://") || s.startsWith("https://"))) {
                    String quality = null;
                    String[] seg = childPath.split("\\.");
                    for (int k = seg.length - 1; k >= 0; k--) {
                        String sg = seg[k].toLowerCase().replace("stream_data", "");
                        if (sg.matches("(origin|uhd|hd|sd|ld|ao|full|auto)(_60)?")) { quality = sg; break; }
                    }
                    if (quality == null) continue;
                    String full = (hevc ? "hevc:" : "h264:") + quality;
                    if (!out.containsKey(full)) out.put(full, s);
                }
            }
        }
    }
}
