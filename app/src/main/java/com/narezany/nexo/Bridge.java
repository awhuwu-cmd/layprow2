package com.narezany.nexo;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.StatFs;
import android.webkit.JavascriptInterface;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Ponte JavaScript ↔ Java exposta ao WebView como window.Nexo. */
public final class Bridge {
    private final MainActivity activity;
    private long lastPermCheck = 0;

    public Bridge(MainActivity activity) {
        this.activity = activity;
    }

    // ------------------------------------------------------------------ estado / logs

    @JavascriptInterface
    public String poll(long afterSeq) {
        JSONObject out = new JSONObject();
        try {
            JSONArray logs;
            if (afterSeq <= 0) logs = LogBus.tail(250);
            else {
                logs = LogBus.since(afterSeq, 300);
                if (logs.length() == 0) logs = LogBus.since(afterSeq, 1);
            }
            out.put("seq", LogBus.lastSeq());
            out.put("logs", logs);
            out.put("tiktok", TikTokManager.get().snapshot());
            out.put("tiktokAccount", TikTokApi.cachedAccountJson());
            out.put("seedream", SeedreamClient.get().snapshot());
            out.put("youtube", YtEngine.get().snapshot());
            out.put("stats", stats());
        } catch (Exception e) {
            try { out.put("error", Fmt.humanError(e)); } catch (Exception ignored) { }
        }
        return out.toString();
    }

    private JSONObject stats() {
        JSONObject s = new JSONObject();
        try {
            long now = System.currentTimeMillis();
            if (now - lastPermCheck > 4000) {
                lastPermCheck = now;
                Storage.refreshPermission();
            }
            Runtime rt = Runtime.getRuntime();
            long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
            long maxMb = rt.maxMemory() / (1024 * 1024);
            s.put("memUsedMb", usedMb);
            s.put("memMaxMb", maxMb);
            try {
                File base = new File("/storage/emulated/0");
                if (!base.exists()) base = Storage.filesDir();
                StatFs st = new StatFs(base.getAbsolutePath());
                long free = st.getAvailableBytes();
                long total = st.getTotalBytes();
                s.put("storageFreeMb", free / (1024 * 1024));
                s.put("storageTotalMb", total / (1024 * 1024));
                s.put("storageFreeText", Fmt.size(free));
            } catch (Exception ignored) { }
            s.put("allFiles", Storage.hasAllFiles());
            s.put("activeTasks", Tasks.activeCount());
            s.put("ffmpeg", Ffmpeg.available());
            s.put("ffmpegVersion", Ffmpeg.version());
            s.put("uptimeMs", System.currentTimeMillis() - NexoApp.STARTED_AT);
            s.put("version", NexoApp.VERSION);
            s.put("publicDir", Storage.publicDir("out_tiktok_dir", "TikTok").getAbsolutePath());
            s.put("fallbackDir", Storage.fallbackRoot().getAbsolutePath());
            s.put("verbose", Config.getBool("dev_verbose", true));
        } catch (Exception ignored) { }
        return s;
    }

    @JavascriptInterface
    public String getThumb(String path, int maxPx) {
        try {
            File f = new File(path);
            if (!f.exists()) return "";
            return Images.thumbDataUrl(f, Math.max(48, Math.min(1280, maxPx)));
        } catch (Exception e) {
            return "";
        }
    }

    // ------------------------------------------------------------------ configuração

    @JavascriptInterface
    public String getConfig() {
        return Config.toJson();
    }

    @JavascriptInterface
    public String getCatalog() {
        return SeedreamClient.get().catalogJson();
    }

    @JavascriptInterface
    public String updateConfig(String patchJson) {
        try {
            JSONObject patch = new JSONObject(patchJson == null ? "{}" : patchJson);
            Config.update(patch);
            applyConfigSideEffects();
            if (patch.has("tiktok_cookies_text") || patch.has("tiktok_cookies_path") || patch.has("tiktok_user_agent")) {
                refreshTikTokAccount();
            }
            return Config.toJson();
        } catch (Exception e) {
            LogBus.w("Config", "updateConfig: " + Fmt.humanError(e));
            return Config.toJson();
        }
    }

    @JavascriptInterface
    public String replaceConfig(String fullJson) {
        try {
            JSONObject full = new JSONObject(fullJson == null ? "{}" : fullJson);
            Config.replace(full);
            applyConfigSideEffects();
            refreshTikTokAccount();
            return Config.toJson();
        } catch (Exception e) {
            LogBus.w("Config", "replaceConfig: " + Fmt.humanError(e));
            return Config.toJson();
        }
    }

    @JavascriptInterface
    public String resetConfig() {
        Config.reset();
        applyConfigSideEffects();
        refreshTikTokAccount();
        return Config.toJson();
    }

    private void applyConfigSideEffects() {
        LogBus.setVerbose(Config.getBool("dev_verbose", true));
        activity.applyKeepAwake();
    }

    private void refreshTikTokAccount() {
        try {
            TikTokApi.invalidateAccount();
            TikTokApi.refreshAccountAsync(true);
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------------ ações

    @JavascriptInterface
    public String action(String name, String payloadJson) {
        JSONObject out = new JSONObject();
        try {
            JSONObject p = new JSONObject(payloadJson == null || payloadJson.trim().isEmpty() ? "{}" : payloadJson);
            String n = name == null ? "" : name;
            switch (n) {
                // ---------- TikTok
                case "tiktok_start": {
                    JSONObject r = TikTokManager.get().start(p.optString("user", ""), p.optBoolean("loop", false));
                    out.put("ok", true);
                    out.put("session", r);
                    break;
                }
                case "tiktok_stop":
                    TikTokManager.get().stop(p.optString("user", ""));
                    out.put("ok", true);
                    break;
                case "tiktok_stop_all":
                    TikTokManager.get().stopAll();
                    out.put("ok", true);
                    break;
                case "tiktok_check": {
                    final String user = Fmt.cleanUser(p.optString("user", ""));
                    if (user.isEmpty()) throw new Exception("usuário inválido");
                    LogBus.i("TikTok", "[TESTE] consultando @ " + user + "…");
                    Tasks.launch("TikTok teste @" + user, () -> {
                        try {
                            TikTokApi.Live live = TikTokApi.check(user);
                            if (live.live) {
                                LogBus.i("TikTok", "[TESTE] @" + user + " está AO VIVO — " + Fmt.truncate(live.title, 80) + " | qualidade escolhida: " + live.selectedQuality);
                                for (java.util.Map.Entry<String, String> e : live.urls.entrySet()) {
                                    if (e.getKey().contains(":") || e.getKey().split("\\.").length <= 3) LogBus.d("TikTok", "  opção " + e.getKey() + " → " + Fmt.truncate(e.getValue(), 90));
                                }
                                LogBus.i("TikTok", "[TESTE] " + live.urls.size() + " URL(s) de stream encontradas.");
                            } else {
                                LogBus.w("TikTok", "[TESTE] @" + user + " não está ao vivo (" + live.reason + (live.detail.isEmpty() ? "" : " — " + live.detail) + ").");
                            }
                        } catch (Exception e) {
                            LogBus.e("TikTok", "[TESTE] falha ao consultar @" + user + ": " + Fmt.humanError(e));
                        }
                    });
                    out.put("ok", true);
                    break;
                }
                case "tiktok_test":
                    TikTokManager.get().testAccounts();
                    out.put("ok", true);
                    break;
                case "tiktok_account_check":
                    TikTokApi.refreshAccountAsync(p.optBoolean("log", true));
                    out.put("ok", true);
                    out.put("account", TikTokApi.cachedAccountJson());
                    break;
                case "tiktok_history": {
                    JSONArray items = TikTokManager.get().history(p.optString("user", ""), Math.max(1, Math.min(500, p.optInt("limit", 100))));
                    out.put("ok", true);
                    out.put("items", items);
                    break;
                }
                case "tiktok_links": {
                    String user = Fmt.cleanUser(p.optString("user", ""));
                    File f = CloudStore.linksFile(user);
                    out.put("ok", true);
                    out.put("path", f.getAbsolutePath());
                    out.put("text", Storage.readTextOr(f, ""));
                    break;
                }
                case "tiktok_download_sent":
                    TikTokManager.get().downloadSent(p.optString("user", ""));
                    out.put("ok", true);
                    break;
                // ---------- Seedream
                case "seedream_generate": {
                    JSONObject r = SeedreamClient.get().generate(p);
                    out.put("ok", true);
                    out.put("task", r);
                    break;
                }
                case "seedream_cancel":
                    SeedreamClient.get().cancel(p.optString("id", ""));
                    out.put("ok", true);
                    break;
                case "seedream_credits":
                    SeedreamClient.get().checkCredits(p.optString("host", ""));
                    out.put("ok", true);
                    break;
                case "seedream_clear_history":
                    SeedreamClient.get().clearHistory();
                    out.put("ok", true);
                    break;
                // ---------- Prompts
                case "prompt_list":
                    out.put("ok", true);
                    out.put("items", PromptStore.list());
                    break;
                case "prompt_save": {
                    JSONArray items = PromptStore.save(p.optString("name", ""), p.optString("text", ""));
                    out.put("ok", true);
                    out.put("items", items);
                    LogBus.i("Prompts", "Prompt salvo: " + Fmt.truncate(p.optString("name", ""), 60));
                    break;
                }
                case "prompt_delete": {
                    JSONArray items = PromptStore.delete(p.optString("name", ""));
                    out.put("ok", true);
                    out.put("items", items);
                    break;
                }
                case "prompt_rename": {
                    JSONArray items = PromptStore.rename(p.optString("oldName", ""), p.optString("newName", ""));
                    out.put("ok", true);
                    out.put("items", items);
                    break;
                }
                // ---------- YouTube
                case "yt_analyze": {
                    JSONObject r = YtEngine.get().analyzeAsync(p.optString("url", ""));
                    out.put("ok", true);
                    out.put("analysis", r);
                    break;
                }
                case "yt_download": {
                    JSONObject r = YtEngine.get().start(p);
                    out.put("ok", true);
                    out.put("task", r);
                    break;
                }
                case "yt_cancel":
                    YtEngine.get().cancel(p.optString("id", ""));
                    out.put("ok", true);
                    break;
                case "yt_clear":
                    YtEngine.get().clearFinished();
                    out.put("ok", true);
                    break;
                // ---------- sistema / diagnóstico
                case "ffmpeg_check": {
                    Ffmpeg.reset();
                    boolean ok = Ffmpeg.available();
                    String ver = Ffmpeg.version();
                    String path = Ffmpeg.path();
                    out.put("ok", ok);
                    out.put("version", ver == null ? "" : ver);
                    out.put("path", path == null ? "" : path);
                    if (ok) LogBus.i("FFmpeg", "OK — " + ver + " (" + path + ")");
                    else LogBus.e("FFmpeg", "binário ffmpeg indisponível neste APK/dispositivo");
                    break;
                }
                case "perm_refresh": {
                    Storage.refreshPermission();
                    out.put("ok", true);
                    out.put("allFiles", Storage.hasAllFiles());
                    break;
                }
                case "open_storage_settings":
                    activity.openStorageSettings();
                    out.put("ok", true);
                    break;
                case "log_clear":
                    LogBus.clear();
                    out.put("ok", true);
                    break;
                case "log_export": {
                    File dir = Storage.publicDir("nexo_log_dir", "logs");
                    String path = LogBus.export(dir.getAbsolutePath());
                    out.put("ok", true);
                    out.put("path", path);
                    LogBus.i("Logs", "Log exportado: " + path);
                    break;
                }
                case "list_output": {
                    String which = p.optString("which", "seedream");
                    out.put("ok", true);
                    out.put("files", listOutput(which, p.optString("sub", "")));
                    out.put("dir", outputDir(which).getAbsolutePath());
                    break;
                }
                case "open_file":
                    activity.openFile(p.optString("path", ""));
                    out.put("ok", true);
                    break;
                case "open_url":
                    activity.openUrl(p.optString("url", ""));
                    out.put("ok", true);
                    break;
                case "share_text":
                    activity.shareText(p.optString("text", ""));
                    out.put("ok", true);
                    break;
                case "copy_text":
                    activity.copyText(p.optString("text", ""), p.optString("label", ""));
                    out.put("ok", true);
                    break;
                case "delete_file": {
                    String path = p.optString("path", "");
                    File f = new File(path);
                    boolean ok = false;
                    if (f.exists() && f.isFile() && isInsideAllowed(f)) {
                        ok = f.delete();
                        LogBus.i("Arquivos", (ok ? "Apagado: " : "Não consegui apagar: ") + path);
                    } else LogBus.w("Arquivos", "recusado apagar fora das pastas do NEXO: " + path);
                    out.put("ok", ok);
                    break;
                }
                case "storage_fix": {
                    // recria pastas e informa onde está gravando
                    Storage.refreshPermission();
                    File t = Storage.publicDir("out_tiktok_dir", "TikTok");
                    File s = Storage.publicDir("out_seedream_dir", "Seedream");
                    File y = Storage.publicDir("out_youtube_dir", "YouTube");
                    LogBus.i("Armazenamento", "Permissão total: " + (Storage.hasAllFiles() ? "SIM" : "NÃO (usando pasta do app)"));
                    LogBus.i("Armazenamento", "TikTok: " + t.getAbsolutePath());
                    LogBus.i("Armazenamento", "Seedream: " + s.getAbsolutePath());
                    LogBus.i("Armazenamento", "YouTube: " + y.getAbsolutePath());
                    out.put("ok", true);
                    out.put("allFiles", Storage.hasAllFiles());
                    break;
                }
                default:
                    throw new Exception("ação desconhecida: " + n);
            }
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("error", Fmt.humanError(t));
            } catch (Exception ignored) { }
            LogBus.w("NEXO", "ação " + name + " falhou: " + Fmt.humanError(t));
        }
        return out.toString();
    }

    private File outputDir(String which) {
        switch (which) {
            case "tiktok": return Storage.publicDir("out_tiktok_dir", "TikTok");
            case "youtube": return Storage.publicDir("out_youtube_dir", "YouTube");
            default: return Storage.publicDir("out_seedream_dir", "Seedream");
        }
    }

    private boolean isInsideAllowed(File f) {
        String p = f.getAbsolutePath();
        String[] keys = {"out_tiktok_dir", "out_seedream_dir", "out_youtube_dir"};
        String[] names = {"TikTok", "Seedream", "YouTube"};
        for (int i = 0; i < keys.length; i++) {
            try {
                File d = Storage.publicDir(keys[i], names[i]);
                if (p.startsWith(d.getAbsolutePath() + File.separator)) return true;
                File fb = new File(Storage.fallbackRoot(), names[i]);
                if (p.startsWith(fb.getAbsolutePath() + File.separator)) return true;
            } catch (Exception ignored) { }
        }
        return false;
    }

    private JSONArray listOutput(String which, String sub) {
        JSONArray out = new JSONArray();
        try {
            File dir = outputDir(which);
            if (sub != null && !sub.isEmpty()) {
                File child = new File(dir, sub);
                if (child.isDirectory()) dir = child;
            }
            List<File> found = new ArrayList<>();
            walk(dir, found, 0, 350);
            Collections.sort(found, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (File f : found) {
                JSONObject o = new JSONObject();
                o.put("name", f.getName());
                o.put("path", f.getAbsolutePath());
                String rel = f.getAbsolutePath();
                String base = dir.getAbsolutePath();
                if (rel.startsWith(base)) rel = rel.substring(base.length());
                if (rel.startsWith(File.separator)) rel = rel.substring(1);
                o.put("rel", rel);
                o.put("size", f.length());
                o.put("mtime", f.lastModified());
                String low = f.getName().toLowerCase(Locale.ROOT);
                boolean video = low.matches(".*\\.(mp4|mkv|webm|mov)$");
                boolean image = low.matches(".*\\.(jpg|jpeg|png|webp|gif)$");
                boolean audio = low.matches(".*\\.(m4a|mp3|ogg|opus)$");
                o.put("kind", video ? "video" : image ? "image" : audio ? "audio" : "file");
                out.put(o);
            }
        } catch (Exception e) {
            LogBus.w("Arquivos", "list_output: " + Fmt.humanError(e));
        }
        return out;
    }

    private void walk(File dir, List<File> out, int depth, int limit) {
        if (dir == null || !dir.isDirectory() || depth > 2 || out.size() >= limit) return;
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            if (out.size() >= limit) return;
            if (f.isDirectory()) {
                if (!f.getName().startsWith(".")) walk(f, out, depth + 1, limit);
            } else if (!f.getName().startsWith(".")) {
                String low = f.getName().toLowerCase(Locale.ROOT);
                if (low.matches(".*\\.(mp4|mkv|webm|mov|jpg|jpeg|png|webp|gif|m4a|mp3|ogg|opus|txt|html)$")) out.add(f);
            }
        }
    }

    // ------------------------------------------------------------------ picker / clipboard

    @JavascriptInterface
    public void pickImages(int max) {
        activity.pickImages(Math.max(1, Math.min(20, max)));
    }

    @JavascriptInterface
    public void copyText(String text) {
        activity.copyText(text == null ? "" : text, "");
    }

    @JavascriptInterface
    public void requestStoragePermission() {
        activity.openStorageSettings();
    }

    @JavascriptInterface
    public void toast(String msg) {
        activity.toast(msg == null ? "" : msg);
    }
}
