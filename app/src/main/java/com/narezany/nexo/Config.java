package com.narezany.nexo;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Iterator;

public final class Config {
    private static final Object LOCK = new Object();
    private static SharedPreferences prefs;
    private static JSONObject data = new JSONObject();
    private static JSONObject defaults = new JSONObject();

    private Config() {}

    public static void init(Context ctx) {
        synchronized (LOCK) {
            prefs = ctx.getSharedPreferences("nexo_config", Context.MODE_PRIVATE);
            defaults = buildDefaults();
            JSONObject loaded = null;
            try {
                String raw = prefs.getString("json", null);
                if (raw != null) loaded = new JSONObject(raw);
            } catch (Exception e) {
                LogBus.w("Config", "configuração antiga inválida, usando padrões");
            }
            data = merge(defaults, loaded);
            saveLocked();
        }
    }

    private static JSONObject merge(JSONObject base, JSONObject over) {
        JSONObject out = new JSONObject();
        Iterator<String> it = base.keys();
        while (it.hasNext()) {
            String k = it.next();
            try { out.put(k, base.get(k)); } catch (Exception ignored) { }
        }
        if (over != null) {
            Iterator<String> it2 = over.keys();
            while (it2.hasNext()) {
                String k = it2.next();
                try { out.put(k, over.get(k)); } catch (Exception ignored) { }
            }
        }
        return out;
    }

    private static void saveLocked() {
        try { prefs.edit().putString("json", data.toString()).apply(); } catch (Exception ignored) { }
    }

    public static JSONObject snapshot() {
        synchronized (LOCK) { return data; }
    }

    public static String toJson() {
        synchronized (LOCK) { return data.toString(); }
    }

    public static String getString(String key, String def) {
        synchronized (LOCK) {
            if (!data.has(key) || data.isNull(key)) return def;
            Object v = data.opt(key);
            return v == null ? def : String.valueOf(v);
        }
    }

    public static boolean getBool(String key, boolean def) {
        synchronized (LOCK) {
            if (!data.has(key) || data.isNull(key)) return def;
            Object v = data.opt(key);
            if (v instanceof Boolean) return (Boolean) v;
            if (v instanceof Number) return ((Number) v).intValue() != 0;
            String s = String.valueOf(v).trim().toLowerCase();
            return s.equals("true") || s.equals("1") || s.equals("yes") || s.equals("on") || s.equals("sim");
        }
    }

    public static int getInt(String key, int def) {
        synchronized (LOCK) {
            Object v = data.opt(key);
            if (v == null) return def;
            if (v instanceof Number) return ((Number) v).intValue();
            try { return Integer.parseInt(String.valueOf(v).trim()); } catch (Exception e) { return def; }
        }
    }

    public static long getLong(String key, long def) {
        synchronized (LOCK) {
            Object v = data.opt(key);
            if (v == null) return def;
            if (v instanceof Number) return ((Number) v).longValue();
            try { return Long.parseLong(String.valueOf(v).trim()); } catch (Exception e) { return def; }
        }
    }

    public static void set(String key, Object value) {
        synchronized (LOCK) {
            try { data.put(key, value); saveLocked(); } catch (Exception ignored) { }
        }
    }

    public static JSONObject update(JSONObject patch) {
        synchronized (LOCK) {
            if (patch != null) {
                Iterator<String> it = patch.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    try {
                        Object v = patch.get(k);
                        if (v == JSONObject.NULL) data.remove(k);
                        else data.put(k, v);
                    } catch (Exception ignored) { }
                }
                data = merge(defaults, data);
                saveLocked();
            }
            return data;
        }
    }

    public static JSONObject replace(JSONObject full) {
        synchronized (LOCK) {
            data = merge(defaults, full);
            saveLocked();
            return data;
        }
    }

    public static JSONObject reset() {
        synchronized (LOCK) {
            data = merge(defaults, null);
            saveLocked();
            return data;
        }
    }

    public static JSONArray linesArray(String key) {
        JSONArray arr = new JSONArray();
        String raw = getString(key, "");
        for (String s : raw.split("\\r?\\n")) {
            s = s.trim();
            if (!s.isEmpty()) arr.put(s);
        }
        return arr;
    }

    private static JSONObject buildDefaults() {
        JSONObject d = new JSONObject();
        try {
            // Geral
            d.put("out_tiktok_dir", "/storage/emulated/0/Download/Nexo/TikTok");
            d.put("out_seedream_dir", "/storage/emulated/0/Download/Nexo/Seedream");
            d.put("out_youtube_dir", "/storage/emulated/0/Download/Nexo/YouTube");
            d.put("nexo_log_dir", "/storage/emulated/0/Download/Nexo/logs");
            d.put("keep_awake", true);
            d.put("dev_verbose", true);
            d.put("dev_poll_ms", 1000);

            // TikTok
            d.put("tiktok_emails", "alvhugo1001@gmail.com\nalvhugo1002@gmail.com\nalvhugo1003@gmail.com\nalvhugo1004@gmail.com\nalvhugo1005@gmail.com\nalvhugo1006@gmail.com");
            d.put("tiktok_password", "23532008tp.");
            d.put("tiktok_gofile_token", "KhOMxZ5svgAz30RhyfRhrejDpf4OT4q1");
            d.put("tiktok_gofile_base_id", "");
            d.put("tiktok_root_folder", "tiktok-lives");
            d.put("tiktok_copy_gofile", true);
            d.put("tiktok_max_part_mb", 480);
            d.put("tiktok_segment_seconds", 90);
            d.put("tiktok_live_poll_minutes", 20);
            d.put("tiktok_loop_wait_unlimited", true);
            d.put("tiktok_loop_after_seconds", 30);
            d.put("tiktok_stable_seconds", 5);
            d.put("tiktok_stall_timeout_seconds", 35);
            d.put("tiktok_start_timeout_seconds", 90);
            d.put("tiktok_heartbeat_seconds", 20);
            d.put("tiktok_reconnect_wait_seconds", 8);
            d.put("tiktok_reconnect_wait_max_seconds", 45);
            d.put("tiktok_max_start_attempts", 12);
            d.put("tiktok_max_forbidden_attempts", 25);
            d.put("tiktok_forbidden_wait_seconds", 15);
            d.put("tiktok_forbidden_wait_max_seconds", 120);
            d.put("tiktok_end_checks", 4);
            d.put("tiktok_end_check_delay_seconds", 15);
            d.put("tiktok_upload_attempts", 2);
            d.put("tiktok_mediafire_margin_mb", 20);
            d.put("tiktok_quality", "h264_origin,h264_uhd_60,h264_uhd,h264_hd_60,h264_hd,h264_sd,h264_ld,h264_ao,best");
            d.put("tiktok_probesize", "5M");
            d.put("tiktok_analyzeduration", "5000000");
            d.put("tiktok_cookies_path", "/storage/emulated/0/1/cookies.txt");
            d.put("tiktok_cookies_text", "");
            d.put("tiktok_user_agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
            d.put("tiktok_keep_local", false);
            d.put("tiktok_download_workers", 2);
            d.put("tiktok_gofile_api", "https://api.gofile.io");
            d.put("tiktok_gofile_upload_url", "https://upload.gofile.io/uploadfile");
            d.put("tiktok_mediafire_host", "https://www.mediafire.com");
            d.put("tiktok_mediafire_client_id", "42511");
            d.put("tiktok_expire_old_cache", false);

            // Seedream
            d.put("seedream_key_kie", "");
            d.put("seedream_key_reapi", "");
            d.put("seedream_key_piapi", "");
            d.put("seedream_key_evolink", "");
            d.put("seedream_key_wavespeed", "");
            d.put("seedream_key_vercel", "");
            d.put("seedream_base_kie", "https://api.kie.ai");
            d.put("seedream_base_reapi", "https://reapi.ai");
            d.put("seedream_base_piapi", "https://api.piapi.ai");
            d.put("seedream_base_evolink", "https://api.evolink.ai");
            d.put("seedream_base_wavespeed", "https://api.wavespeed.ai");
            d.put("seedream_base_vercel", "https://ai-gateway.vercel.sh");
            d.put("seedream_host", "kie");
            d.put("seedream_model", "seedream_55");
            d.put("seedream_poll_seconds", 8);
            d.put("seedream_create_attempts", 4);
            d.put("seedream_poll_timeout_minutes", 30);
            d.put("seedream_max_pixels", 36000000);
            d.put("seedream_upload_pomf", true);
            d.put("seedream_upload_tmpfiles", true);
            d.put("seedream_upload_pomf_url", "https://pomf.lain.la/upload.php");
            d.put("seedream_upload_tmpfiles_url", "https://tmpfiles.org/api/v1/upload");
            d.put("seedream_upload_timeout_seconds", 180);
            d.put("seedream_evolink_upload_url", "https://files-api.evolink.ai/api/v1/files/upload/stream");
            d.put("seedream_vercel_model", "bytedance/seedream-5.0-pro");
            d.put("seedream_vercel_spec", "4");
            d.put("seedream_vercel_path", "/v4/ai/image-model");
            d.put("seedream_confirm_links", true);
            d.put("seedream_user_agent", "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36");

            // YouTube
            d.put("youtube_default_height", 1080);
            d.put("youtube_prefer_h264", true);
            d.put("youtube_default_audio_only", false);
            d.put("youtube_enable_nexo", true);
            d.put("youtube_enable_cobalt", true);
            d.put("youtube_enable_loader", true);
            d.put("youtube_enable_y2down", true);
            d.put("youtube_cobalt_instances", "https://api.cobalt.tools\nhttps://cobalt.api.timelessnesses.me\nhttps://co.wuk.sh");
            d.put("youtube_loader_host", "https://loader.to");
            d.put("youtube_y2down_hosts", "https://y2down.to\nhttps://y2down.cc\nhttps://en.y2down.app");
            d.put("youtube_user_agent", "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36");
            d.put("youtube_connect_timeout_seconds", 30);
            d.put("youtube_read_timeout_seconds", 60);
            d.put("youtube_max_retries", 2);
            d.put("youtube_buffer_kb", 512);
            d.put("youtube_rate_limit_kbps", 0);
            d.put("youtube_audio_format", "m4a");
            d.put("youtube_keep_temp", false);
            d.put("youtube_cookies_path", "/storage/emulated/0/1/cookies.txt");
            d.put("youtube_cookies_text", "");
            d.put("youtube_fallback_trim", true);
            d.put("youtube_loader_timeout_seconds", 120);
            d.put("youtube_default_trim_start", "");
            d.put("youtube_default_trim_end", "");
        } catch (Exception ignored) { }
        return d;
    }
}
