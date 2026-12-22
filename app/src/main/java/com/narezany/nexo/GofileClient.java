package com.narezany.nexo;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;

public final class GofileClient {
    private final String token;
    private final String api;
    private final String uploadUrl;
    private final String ua;

    public GofileClient(String token) {
        this.token = token;
        this.api = Config.getString("tiktok_gofile_api", "https://api.gofile.io").replaceAll("/+$", "");
        this.uploadUrl = Config.getString("tiktok_gofile_upload_url", "https://upload.gofile.io/uploadfile");
        this.ua = Config.getString("tiktok_user_agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36");
    }

    private Map<String, String> authHeaders() {
        return Net.headers("Authorization", "Bearer " + token, "User-Agent", ua, "Accept", "application/json");
    }

    private JSONObject call(String method, String url, Net.Body body, String contentType) throws Exception {
        Net.Response r = Net.request(method, url, authHeaders(), body, contentType, 30000, 600000);
        JSONObject j;
        try { j = new JSONObject(r.body); } catch (Exception e) { throw new Exception("Gofile: resposta inválida (HTTP " + r.code + ")"); }
        if (!"ok".equals(j.optString("status"))) {
            String msg = j.optString("message", j.optString("error", ""));
            throw new Exception("Gofile: " + j.optString("status", "erro") + " (HTTP " + r.code + (msg.isEmpty() ? "" : " — " + Fmt.truncate(msg, 120)) + ")");
        }
        JSONObject data = j.optJSONObject("data");
        return data == null ? new JSONObject() : data;
    }

    private JSONObject createFolder(String parent, String name) throws Exception {
        JSONObject req = new JSONObject();
        req.put("parentFolderId", parent);
        req.put("folderName", name);
        return call("POST", api + "/contents/createFolder", Net.bytesBody(req.toString().getBytes(StandardCharsets.UTF_8)), "application/json");
    }

    private String tokenFingerprint() throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(token.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 6; i++) sb.append(String.format("%02x", d[i]));
        return sb.toString();
    }

    public String userFolder(String username, boolean refresh) throws Exception {
        String fp = tokenFingerprint();
        String baseKey = "gf:" + fp + ":base";
        String userKey = "gf:" + fp + ":" + username;
        if (refresh) {
            CloudStore.cacheRemove(baseKey);
            CloudStore.cacheRemove(userKey);
        }
        if (!Config.getBool("tiktok_expire_old_cache", false)) {
            String cached = CloudStore.cacheGet(userKey);
            if (!cached.isEmpty()) return cached;
        }
        String base = Config.getString("tiktok_gofile_base_id", "").trim();
        if (base.isEmpty()) base = CloudStore.cacheGet(baseKey);
        if (base.isEmpty()) {
            JSONObject idData = call("GET", api + "/accounts/getid", null, null);
            String acc = idData.optString("id", "");
            if (acc.isEmpty()) throw new Exception("Gofile: conta sem id (token inválido?)");
            JSONObject accData = call("GET", api + "/accounts/" + acc, null, null);
            String root = accData.optString("rootFolder", "");
            if (root.isEmpty()) throw new Exception("Gofile: conta sem rootFolder");
            String rootName = Config.getString("tiktok_root_folder", "tiktok-lives");
            base = createFolder(root, rootName).optString("id", "");
            if (base.isEmpty()) throw new Exception("Gofile: não consegui criar a pasta base");
            CloudStore.cachePut(baseKey, base);
        }
        String user = createFolder(base, "@" + username).optString("id", "");
        if (user.isEmpty()) throw new Exception("Gofile: não consegui criar a pasta do usuário");
        CloudStore.cachePut(userKey, user);
        return user;
    }

    public JSONObject upload(File path, String filename, String username, String sha256) throws Exception {
        String folder = userFolder(username, false);
        try {
            return doUpload(folder, path, filename);
        } catch (Exception e) {
            // pasta pode ter sido apagada — recria e tenta uma vez
            folder = userFolder(username, true);
            return doUpload(folder, path, filename);
        }
    }

    private JSONObject doUpload(String folder, File path, String filename) throws Exception {
        Net.Multipart mp = new Net.Multipart();
        mp.field("folderId", folder);
        mp.file("file", path, filename, "video/mp4");
        Net.Response r = Net.request("POST", uploadUrl, authHeaders(), mp.body(), mp.contentType(), 30000, 900000);
        JSONObject j;
        try { j = new JSONObject(r.body); } catch (Exception e) { throw new Exception("Gofile upload: resposta inválida (HTTP " + r.code + ")"); }
        if (!"ok".equals(j.optString("status"))) {
            throw new Exception("Gofile upload: " + j.optString("status", "erro") + " (HTTP " + r.code + ") " + Fmt.truncate(j.optString("message", ""), 120));
        }
        JSONObject data = j.optJSONObject("data");
        if (data == null) data = new JSONObject();
        JSONObject out = new JSONObject();
        out.put("provider", "gofile");
        out.put("id", data.optString("id", ""));
        out.put("link", data.optString("downloadPage", ""));
        return out;
    }

    public JSONObject accountInfo() throws Exception {
        JSONObject idData = call("GET", api + "/accounts/getid", null, null);
        String acc = idData.optString("id", "");
        if (acc.isEmpty()) throw new Exception("Gofile: token inválido");
        return call("GET", api + "/accounts/" + acc, null, null);
    }
}
