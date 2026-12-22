package com.narezany.nexo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class MediaFire {
    public static class UploadError extends Exception {
        public UploadError(String m) { super(m); }
    }

    private final String email, password, host, clientId;
    private String token = null;
    private Long secret = null;
    private String time = null;
    private int[] versions = new int[]{2, 1};
    private String cookieHeader = "";

    public String accountEmail() { return email; }

    public MediaFire(String email, String password) {
        this.email = email;
        this.password = password;
        this.host = Config.getString("tiktok_mediafire_host", "https://www.mediafire.com").replaceAll("/+$", "");
        this.clientId = Config.getString("tiktok_mediafire_client_id", "42511");
    }

    private void captureCookies(Net.Response r) {
        try {
            List<String> cs = r.headers("Set-Cookie");
            if (cs == null || cs.isEmpty()) return;
            Map<String, String> jar = new LinkedHashMap<>();
            for (String part : cookieHeader.split(";")) {
                int i = part.indexOf('=');
                if (i > 0) jar.put(part.substring(0, i).trim(), part.substring(i + 1).trim());
            }
            for (String c : cs) {
                String first = c.split(";", 2)[0];
                int i = first.indexOf('=');
                if (i > 0) jar.put(first.substring(0, i).trim(), first.substring(i + 1).trim());
            }
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : jar.entrySet()) {
                if (sb.length() > 0) sb.append("; ");
                sb.append(e.getKey()).append('=').append(e.getValue());
            }
            cookieHeader = sb.toString();
        } catch (Exception ignored) { }
    }

    private JSONObject rawPost(String url, Map<String, String> form, int readMs) throws Exception {
        Map<String, String> h = Net.headers("Content-Type", "application/x-www-form-urlencoded", "Accept", "application/json");
        if (!cookieHeader.isEmpty()) h.put("Cookie", cookieHeader);
        Net.Response r = Net.request("POST", url, h, Net.stringBody(Fmt.query(form)), "application/x-www-form-urlencoded", 30000, readMs);
        captureCookies(r);
        JSONObject j;
        try { j = new JSONObject(r.body); } catch (Exception e) { throw new UploadError("MediaFire: resposta inválida (HTTP " + r.code + ")"); }
        JSONObject resp = j.optJSONObject("response");
        return resp == null ? new JSONObject() : resp;
    }

    public synchronized void login() throws UploadError {
        try {
            String sign = CloudStore.hex((email + password + clientId).getBytes(StandardCharsets.UTF_8), "SHA-1");
            StringBuilder errs = new StringBuilder();
            for (int version : versions) {
                Map<String, String> form = new LinkedHashMap<>();
                form.put("email", email);
                form.put("password", password);
                form.put("application_id", clientId);
                form.put("signature", sign);
                form.put("response_format", "json");
                form.put("token_version", String.valueOf(version));
                JSONObject data;
                try {
                    data = rawPost(host + "/api/1.5/user/get_session_token.php", form, 60000);
                } catch (Exception e) {
                    errs.append("v").append(version).append(": ").append(Fmt.humanError(e)).append(" | ");
                    continue;
                }
                if ("Success".equals(data.optString("result"))) {
                    token = data.optString("session_token", "");
                    String sk = data.optString("secret_key", "");
                    try { secret = sk.isEmpty() ? null : Long.parseLong(sk); } catch (Exception e) { secret = null; }
                    time = data.optString("time", "");
                    if (token.isEmpty()) throw new UploadError("MediaFire: login sem token");
                    return;
                }
                errs.append("v").append(version).append(": ").append(data.optString("message", data.toString())).append(" (erro ").append(data.optString("error", "?")).append(") | ");
            }
            throw new UploadError("login de " + email + " recusado — " + errs);
        } catch (UploadError e) {
            throw e;
        } catch (Exception e) {
            throw new UploadError("login de " + email + " falhou: " + Fmt.humanError(e));
        }
    }

    private synchronized JSONObject call(String endpoint, Map<String, String> params, Net.Body body, Map<String, String> extraHeaders, boolean retry) throws UploadError {
        try {
            if (token == null || (body != null && secret == null)) login();
            String path = "/api/1.5/" + endpoint + ".php";
            Map<String, String> qp = new LinkedHashMap<>();
            if (params != null) qp.putAll(params);
            qp.put("session_token", token);
            qp.put("response_format", "json");
            String query = Fmt.query(qp);
            String queryWithSig = query;
            if (secret != null) {
                String sig = CloudStore.hex(((secret % 256) + "" + time + path + "?" + query).getBytes(StandardCharsets.UTF_8), "MD5");
                queryWithSig = query + "&signature=" + sig;
            }
            Net.Response r;
            if (body == null) {
                Map<String, String> h = Net.headers("Content-Type", "application/x-www-form-urlencoded", "Accept", "application/json");
                if (!cookieHeader.isEmpty()) h.put("Cookie", cookieHeader);
                r = Net.request("POST", host + path, h, Net.stringBody(queryWithSig), "application/x-www-form-urlencoded", 30000, 600000);
            } else {
                Map<String, String> h = new LinkedHashMap<>();
                h.put("Accept", "application/json");
                if (!cookieHeader.isEmpty()) h.put("Cookie", cookieHeader);
                if (extraHeaders != null) h.putAll(extraHeaders);
                r = Net.request("POST", host + path + "?" + queryWithSig, h, body, null, 30000, 900000);
            }
            captureCookies(r);
            JSONObject j;
            try { j = new JSONObject(r.body); } catch (Exception e) { throw new UploadError("MediaFire " + endpoint + ": resposta inválida (HTTP " + r.code + ")"); }
            JSONObject data = j.optJSONObject("response");
            if (data == null) {
                String msg = j.optString("message", "");
                String err = j.optString("error", "");
                String extra = (err.isEmpty() ? "" : " (erro " + err + ")") + (msg.isEmpty() ? "" : " " + Fmt.truncate(msg, 160));
                throw new UploadError("MediaFire " + endpoint + ": resposta sem 'response' (HTTP " + r.code + extra + ")");
            }
            if ("yes".equals(data.optString("new_key")) && secret != null) secret = secret * 16807L % 2147483647L;
            // a API pode devolver SessionToken em camelCase em versões antigas
            if (!"Success".equals(data.optString("result"))) {
                token = null;
                String msg = data.optString("message", data.toString());
                if (secret != null && msg.toLowerCase().contains("signature")) {
                    versions = new int[]{1};
                    secret = null;
                    if (body == null && retry) return call(endpoint, params, null, extraHeaders, false);
                }
                if (retry && body == null) return call(endpoint, params, null, extraHeaders, false);
                throw new UploadError("MediaFire " + endpoint + ": " + Fmt.truncate(msg, 200));
            }
            return data;
        } catch (UploadError e) {
            throw e;
        } catch (Exception e) {
            throw new UploadError("MediaFire " + endpoint + ": " + Fmt.humanError(e));
        }
    }

    public long freeBytes() throws UploadError {
        JSONObject data = call("user/get_info", null, null, null, true);
        JSONObject info = data.optJSONObject("user_info");
        if (info == null) throw new UploadError("MediaFire: resposta sem user_info");
        try {
            return Long.parseLong(info.optString("storage_limit", "0")) - Long.parseLong(info.optString("used_storage_size", "0"));
        } catch (Exception e) {
            throw new UploadError("MediaFire: dados de armazenamento inválidos");
        }
    }

    private String child(String parentKey, String name) throws UploadError {
        int chunk = 1;
        while (true) {
            Map<String, String> p = new LinkedHashMap<>();
            p.put("folder_key", parentKey);
            p.put("content_type", "folders");
            p.put("chunk", String.valueOf(chunk));
            p.put("chunk_size", "1000");
            JSONObject data = call("folder/get_content", p, null, null, true);
            JSONObject fc = data.optJSONObject("folder_content");
            if (fc != null) {
                JSONArray folders = fc.optJSONArray("folders");
                if (folders != null) {
                    for (int i = 0; i < folders.length(); i++) {
                        JSONObject f = folders.optJSONObject(i);
                        if (f != null && name.equals(f.optString("name"))) return f.optString("folderkey", f.optString("folder_key", ""));
                    }
                }
                if (!"yes".equals(fc.optString("more_chunks"))) break;
            } else break;
            chunk++;
        }
        Map<String, String> n = new LinkedHashMap<>();
        n.put("parent_key", parentKey);
        n.put("foldername", name);
        n.put("action_on_duplicate", "skip");
        JSONObject created = call("folder/create", n, null, null, true);
        return created.optString("folder_key", created.optString("folderkey", ""));
    }

    public String userFolder(String username, boolean refresh) throws UploadError {
        String key = "mf:" + email + ":" + username;
        if (refresh) CloudStore.cacheRemove(key);
        String cached = CloudStore.cacheGet(key);
        if (!cached.isEmpty()) return cached;
        String rootName = Config.getString("tiktok_root_folder", "tiktok-lives");
        String base = child("myfiles", rootName);
        if (base.isEmpty()) throw new UploadError("MediaFire: não consegui acessar/criar a pasta " + rootName);
        String folder = child(base, "@" + username);
        if (folder.isEmpty()) throw new UploadError("MediaFire: não consegui criar a pasta @" + username);
        CloudStore.cachePut(key, folder);
        return folder;
    }

    public JSONObject upload(File path, String filename, String username, String sha256) throws UploadError {
        String folder = userFolder(username, false);
        try {
            return doUpload(folder, path, filename, sha256);
        } catch (UploadError e) {
            // pasta pode ter sido apagada: recria e tenta de novo
            folder = userFolder(username, true);
            return doUpload(folder, path, filename, sha256);
        }
    }

    private JSONObject doUpload(String folder, File path, String filename, String sha256) throws UploadError {
        long size = path.length();
        Net.Multipart mp = new Net.Multipart();
        String mime = filename.toLowerCase().endsWith(".jpg") || filename.toLowerCase().endsWith(".jpeg") ? "image/jpeg" : "video/mp4";
        mp.file("file", path, filename, mime);
        Map<String, String> p = new LinkedHashMap<>();
        p.put("folder_key", folder);
        p.put("action_on_duplicate", "keep");
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Content-Type", mp.contentType());
        h.put("x-filesize", String.valueOf(size));
        h.put("x-filehash", sha256);
        JSONObject data = call("upload/simple", p, mp.body(), h, true);
        JSONObject du = data.optJSONObject("doupload");
        String key = du == null ? "" : du.optString("key", "");
        if (key.isEmpty()) throw new UploadError("MediaFire não aceitou o arquivo: " + Fmt.truncate(du == null ? data.toString() : du.toString(), 200));
        for (int i = 0; i < 120; i++) {
            Map<String, String> pp = new LinkedHashMap<>();
            pp.put("key", key);
            JSONObject res = call("upload/poll_upload", pp, null, null, true);
            JSONObject info = res.optJSONObject("doupload");
            if (info == null) info = new JSONObject();
            String fileerror = info.optString("fileerror", "");
            if (!fileerror.isEmpty() && !"0".equals(fileerror) && !"null".equals(fileerror)) {
                throw new UploadError("MediaFire erro no arquivo: " + Fmt.truncate(info.toString(), 200));
            }
            String result = info.optString("result", "0");
            if (!result.isEmpty() && !"0".equals(result) && !"null".equals(result)) {
                throw new UploadError("MediaFire erro no arquivo: " + Fmt.truncate(info.toString(), 200));
            }
            if ("99".equals(info.optString("status")) && !info.optString("quickkey").isEmpty()) {
                String sz = info.optString("size", "");
                if (!sz.isEmpty() && !sz.equals("null")) {
                    try { if (Long.parseLong(sz) != size) throw new UploadError("tamanho no MediaFire não bate (" + sz + " != " + size + ")"); }
                    catch (NumberFormatException ignored) { }
                }
                try {
                    JSONObject out = new JSONObject();
                    out.put("provider", "mediafire");
                    out.put("account", email);
                    out.put("id", info.optString("quickkey"));
                    out.put("link", host + "/file/" + info.optString("quickkey"));
                    return out;
                } catch (Exception e) {
                    throw new UploadError("MediaFire: falha ao montar resposta: " + Fmt.humanError(e));
                }
            }
            try { Thread.sleep(3000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw new UploadError("MediaFire: upload interrompido"); }
        }
        throw new UploadError("MediaFire não confirmou o envio a tempo");
    }

    public String directLink(String quickKey) throws UploadError {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("quick_key", quickKey);
        p.put("link_type", "direct_download");
        JSONObject data = call("file/get_links", p, null, null, true);
        JSONArray links = data.optJSONArray("links");
        if (links == null || links.length() == 0) throw new UploadError("MediaFire não retornou links");
        JSONObject l = links.optJSONObject(0);
        String url = l == null ? "" : l.optString("direct_download", "");
        if (url.isEmpty()) throw new UploadError("MediaFire sem link direto");
        return url;
    }
}
