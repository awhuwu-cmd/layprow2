package com.narezany.nexo;

import android.content.Context;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SeedreamClient {
    private static final SeedreamClient INSTANCE = new SeedreamClient();
    private JSONObject catalog = new JSONObject();
    private JSONObject hosts = new JSONObject();
    private JSONObject models = new JSONObject();
    private File historyFile;
    private final LinkedList<Task> tasks = new LinkedList<>();
    private final Map<String, JSONObject> credits = new ConcurrentHashMap<>();
    private int idCounter = 0;
    private boolean initialized = false;

    private SeedreamClient() { }

    public static SeedreamClient get() { return INSTANCE; }

    public synchronized void init(Context ctx) {
        if (initialized) return;
        initialized = true;
        try {
            try (InputStream is = ctx.getAssets().open("seedream_catalog.json")) {
                String raw = new String(Storage.readAll(is, 2 * 1024 * 1024), StandardCharsets.UTF_8);
                catalog = new JSONObject(raw);
                hosts = catalog.optJSONObject("hosts");
                models = catalog.optJSONObject("models");
            }
            historyFile = new File(Storage.privateDir("data"), "seedream_history.json");
            if (historyFile.exists()) {
                try {
                    JSONArray arr = new JSONArray(Storage.readText(historyFile));
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        Task t = Task.fromJson(o);
                        if ("running".equals(t.status) || "queued".equals(t.status)) {
                            t.status = "error";
                            t.phase = "interrompida";
                            t.error = "o app foi fechado antes de terminar";
                        }
                        tasks.add(t);
                    }
                    if (tasks.size() > 80) tasks.subList(0, tasks.size() - 80).clear();
                } catch (Exception ignored) { }
            }
        } catch (Exception e) {
            LogBus.e("Seedream", "não consegui carregar o catálogo: " + Fmt.humanError(e));
        }
    }

    public String catalogJson() {
        return catalog == null ? "{}" : catalog.toString();
    }

    public JSONObject hostInfo(String host) { return hosts == null ? null : hosts.optJSONObject(host); }
    public JSONObject modelInfo(String key) { return models == null ? null : models.optJSONObject(key); }

    // ------------------------------------------------------------------ tasks

    public static final class Task {
        public String id = "";
        public String host = "";
        public String modelKey = "";
        public String modelLabel = "";
        public String category = "image";
        public String prompt = "";
        public volatile String status = "queued"; // queued, running, done, error, cancelled
        public volatile String phase = "na fila";
        public volatile int progress = 0;
        public volatile String resultPath = "";
        public volatile String resultUrl = "";
        public volatile String error = "";
        public volatile String creditsUsed = "";
        public int refCount = 0;
        public long createdAt = System.currentTimeMillis();
        public long startedAt = 0;
        public long endedAt = 0;
        public transient String thumb = null;
        public transient AtomicBoolean cancel = new AtomicBoolean(false);

        public JSONObject toJson(boolean withThumb) {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id); o.put("host", host); o.put("modelKey", modelKey); o.put("modelLabel", modelLabel);
                o.put("category", category); o.put("prompt", Fmt.truncate(prompt, 300)); o.put("status", status);
                o.put("phase", phase); o.put("progress", progress); o.put("resultPath", resultPath);
                o.put("resultUrl", resultUrl); o.put("error", error); o.put("creditsUsed", creditsUsed);
                o.put("refCount", refCount); o.put("createdAt", createdAt); o.put("startedAt", startedAt); o.put("endedAt", endedAt);
                if (withThumb && thumb != null) o.put("thumb", thumb);
            } catch (Exception ignored) { }
            return o;
        }

        public static Task fromJson(JSONObject o) {
            Task t = new Task();
            t.id = o.optString("id"); t.host = o.optString("host"); t.modelKey = o.optString("modelKey");
            t.modelLabel = o.optString("modelLabel"); t.category = o.optString("category", "image");
            t.prompt = o.optString("prompt"); t.status = o.optString("status", "done"); t.phase = o.optString("phase", "");
            t.progress = o.optInt("progress", 100); t.resultPath = o.optString("resultPath"); t.resultUrl = o.optString("resultUrl");
            t.error = o.optString("error"); t.creditsUsed = o.optString("creditsUsed"); t.refCount = o.optInt("refCount", 0);
            t.createdAt = o.optLong("createdAt", 0); t.startedAt = o.optLong("startedAt", 0); t.endedAt = o.optLong("endedAt", 0);
            return t;
        }
    }

    private static class Cancelled extends Exception {
        Cancelled() { super("cancelado"); }
    }

    private synchronized void persist() {
        try {
            if (historyFile == null) return;
            JSONArray arr = new JSONArray();
            int start = Math.max(0, tasks.size() - 80);
            for (int i = start; i < tasks.size(); i++) arr.put(tasks.get(i).toJson(false));
            Storage.writeText(historyFile, arr.toString());
        } catch (Exception ignored) { }
    }

    public JSONObject generate(JSONObject req) throws Exception {
        if (!initialized) init(NexoApp.get());
        String host = req.optString("host", "");
        String modelKey = req.optString("modelKey", req.optString("model", ""));
        JSONObject hostInfo = hosts.optJSONObject(host);
        JSONObject model = models.optJSONObject(modelKey);
        if (hostInfo == null) throw new Exception("host inválido: " + host);
        if (model == null) throw new Exception("modelo inválido: " + modelKey);
        if (!host.equals(model.optString("host"))) throw new Exception("o modelo " + modelKey + " não pertence ao host " + host);
        String prompt = req.optString("prompt", "").trim();
        if (prompt.isEmpty()) throw new Exception("digite um prompt");
        String key = Config.getString(hostInfo.optString("keyConfig"), "").trim();
        if (key.isEmpty()) throw new Exception("configure a chave " + hostInfo.optString("keyVar") + " em Ajustes");
        JSONArray images = req.optJSONArray("images");
        if (images == null) images = new JSONArray();
        int maxImages = model.optInt("maxImages", 0);
        if (images.length() > maxImages) throw new Exception("este modelo aceita no máximo " + maxImages + " imagem(ns) de referência");
        String family = model.optString("family");
        boolean requiresImage = family.equals("vercel_seedream_img") || family.equals("kling_vid") || family.equals("bytedance_vid");
        if (requiresImage && images.length() == 0) throw new Exception("este modelo exige pelo menos 1 imagem de referência");
        for (int i = 0; i < images.length(); i++) {
            String p = images.optString(i, "");
            File f = new File(p);
            if (p.isEmpty() || !f.exists() || !f.isFile()) throw new Exception("imagem de referência não encontrada: " + p);
        }
        JSONObject params = req.optJSONObject("params");
        if (params == null) params = new JSONObject();
        Task t = new Task();
        idCounter++;
        t.id = "sr" + System.currentTimeMillis() + "_" + idCounter;
        t.host = host;
        t.modelKey = modelKey;
        t.modelLabel = model.optString("label", modelKey);
        t.category = model.optString("category", "image");
        t.prompt = prompt;
        t.refCount = images.length();
        t.createdAt = System.currentTimeMillis();
        t.phase = "na fila";
        synchronized (this) {
            tasks.add(t);
            if (tasks.size() > 100) tasks.removeFirst();
            persist();
        }
        Config.set("seedream_host", host);
        Config.set("seedream_model", modelKey);
        final JSONObject fParams = new JSONObject(params.toString());
        final JSONArray fImages = new JSONArray(images.toString());
        final String fPrompt = prompt;
        LogBus.i("Seedream", "Tarefa criada: " + model.optString("label", modelKey) + " • " + images.length() + " ref.(s) • " + Fmt.truncate(prompt, 80));
        Tasks.launch("Seedream " + modelKey, () -> runTask(t, host, model, fParams, fPrompt, fImages, key));
        JSONObject out = new JSONObject();
        out.put("id", t.id);
        out.put("status", t.status);
        return out;
    }

    private void runTask(Task t, String host, JSONObject model, JSONObject params, String prompt, JSONArray images, String key) {
        t.status = "running";
        t.startedAt = System.currentTimeMillis();
        t.phase = "preparando";
        t.progress = 3;
        persist();
        try {
            File outDir = new File(Config.getString("out_seedream_dir", "/storage/emulated/0/Download/Nexo/Seedream").trim());
            String reqOut = params.optString("_out_dir", "").trim();
            if (!reqOut.isEmpty()) outDir = new File(reqOut);
            try { Storage.ensureDir(outDir); } catch (Exception e) {
                outDir = new File(Storage.publicDir("out_seedream_dir", "Seedream"), "fallback");
                Storage.ensureDir(outDir);
                LogBus.w("Seedream", "pasta configurada indisponível (" + Fmt.humanError(e) + ") — usando " + outDir.getAbsolutePath());
            }
            if (host.equals("vercel")) {
                LogBus.i("Seedream", "Enviando para Vercel AI Gateway / Seedream 5.0 Pro…");
                t.phase = "enviando para Vercel";
                t.progress = 15;
                File saved = generateVercel(model, params, prompt, images, t, key, outDir);
                finishSuccess(t, saved, "", "", host);
                return;
            }
            JSONArray urls = new JSONArray();
            if (images.length() > 0) {
                t.phase = host.equals("evolink") ? "enviando referências ao EvoLink" : "enviando referências";
                t.progress = 8;
                urls = uploadReferences(host, images, key, t);
                if (host.equals("evolink")) LogBus.i("Seedream", "→ " + urls.length() + " imagem(ns) enviada(s) diretamente ao EvoLink.");
                else if (Config.getBool("seedream_confirm_links", true)) {
                    for (int i = 0; i < urls.length(); i++) {
                        if (t.cancel.get()) throw new Cancelled();
                        if (!linkAccessible(urls.optString(i))) LogBus.w("Seedream", "Aviso: link da imagem " + (i + 1) + " não confirmado acessível, seguindo mesmo assim.");
                    }
                }
            }
            checkCancel(t);
            t.phase = "montando pedido";
            t.progress = 25;
            JSONObject body = buildBody(host, model, params, prompt, urls);
            JSONObject created = createTask(host, model, key, body);
            String taskId = extractTaskId(host, created);
            if (taskId.isEmpty()) {
                String msg = errMsg(created, "a API não retornou o id da tarefa");
                throw new Exception("Erro ao criar tarefa: " + msg);
            }
            LogBus.i("Seedream", "Task ID: " + taskId + " • aguardando geração…");
            t.phase = "gerando";
            t.progress = 40;
            String[] result = pollTask(host, key, taskId, t);
            String resultUrl = result[0];
            String creditsUsed = result.length > 1 ? result[1] : "";
            if (resultUrl.isEmpty()) throw new Exception("a tarefa terminou sem URL de resultado");
            checkCancel(t);
            String ext = resultExtension(host, model, params, resultUrl);
            File out = uniqueOut(outDir, host, ext);
            final File target = out;
            t.phase = "baixando resultado";
            t.progress = 62;
            LogBus.i("Seedream", "Baixando resultado…");
            String ua = Config.getString("seedream_user_agent", "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36");
            final int[] lastPct = {-1};
            Net.download(resultUrl, Net.headers("User-Agent", ua), target, false, 30000, 180000, 65536, 0, (done, total) -> {
                if (total > 0) {
                    int pct = 62 + (int) Math.min(37, done * 37 / total);
                    if (pct != lastPct[0]) { lastPct[0] = pct; t.progress = pct; }
                    if (t.phase.startsWith("baixando")) t.phase = "baixando " + Fmt.size(done) + " / " + Fmt.size(total);
                }
            }, () -> t.cancel.get());
            if (!target.exists() || target.length() == 0) throw new Exception("download do resultado falhou (arquivo vazio)");
            finishSuccess(t, target, resultUrl, creditsUsed, host);
        } catch (Throwable e) {
            if (e instanceof Cancelled || (e.getMessage() != null && e.getMessage().equals("cancelado"))) {
                t.status = "cancelled";
                t.phase = "cancelada";
                t.error = "cancelada pelo usuário";
                LogBus.w("Seedream", "Tarefa cancelada: " + Fmt.truncate(t.prompt, 60));
            } else {
                t.status = "error";
                t.phase = "falhou";
                t.error = Fmt.humanError(e);
                LogBus.e("Seedream", "Falhou: " + Fmt.truncate(t.error, 400));
            }
            t.endedAt = System.currentTimeMillis();
            persist();
        }
    }

    private void checkCancel(Task t) throws Cancelled {
        if (t.cancel.get()) throw new Cancelled();
    }

    private void finishSuccess(Task t, File file, String url, String creditsUsed, String host) {
        t.status = "done";
        t.phase = "concluída";
        t.progress = 100;
        t.resultPath = file.getAbsolutePath();
        t.resultUrl = url;
        t.creditsUsed = creditsUsed == null ? "" : creditsUsed;
        t.endedAt = System.currentTimeMillis();
        try { Storage.scan(NexoApp.get(), file); } catch (Exception ignored) { }
        try { t.thumb = Images.thumbDataUrl(file, 520); } catch (Exception ignored) { }
        persist();
        LogBus.i("Seedream", "Pronto! Salvo em: " + file.getAbsolutePath());
        if (creditsUsed != null && !creditsUsed.isEmpty()) LogBus.i("Seedream", "Custo real desta geração: " + creditsUsed + " créditos");
        if (!host.equals("vercel")) {
            try { refreshCredits(host); } catch (Exception ignored) { }
        }
    }

    // ------------------------------------------------------------------ catalog helpers

    private String getParam(JSONObject model, JSONObject params, String key, String def) {
        if (params != null && params.has(key) && !params.isNull(key)) {
            Object v = params.opt(key);
            String s = String.valueOf(v).trim();
            if (!s.isEmpty()) return s;
        }
        JSONArray ps = model.optJSONArray("params");
        if (ps != null) {
            for (int i = 0; i < ps.length(); i++) {
                JSONObject p = ps.optJSONObject(i);
                if (p != null && key.equals(p.optString("key"))) return p.optString("default", def);
            }
        }
        return def;
    }

    private static boolean bval(String s) {
        if (s == null) return false;
        s = s.trim().toLowerCase(Locale.ROOT);
        return s.equals("true") || s.equals("1") || s.equals("yes") || s.equals("on") || s.equals("sim");
    }

    private JSONArray optUrls(JSONArray urls) { return urls == null ? new JSONArray() : urls; }

    private JSONObject buildBody(String host, JSONObject model, JSONObject params, String prompt, JSONArray urls) throws Exception {
        String fam = model.optString("family");
        String modelId = model.optString("id");
        JSONObject body = new JSONObject();
        switch (fam) {
            case "kie_seedream55_img": {
                JSONObject in = new JSONObject();
                in.put("prompt", prompt);
                in.put("image_urls", optUrls(urls));
                in.put("aspect_ratio", getParam(model, params, "aspect_ratio", "1:1"));
                in.put("size", getParam(model, params, "size", "2K"));
                in.put("output_format", getParam(model, params, "output_format", "png"));
                in.put("nsfw_checker", bval(getParam(model, params, "nsfw_checker", "false")));
                body.put("model", modelId); body.put("input", in);
                break;
            }
            case "kie_seedream55_t2i_img": {
                JSONObject in = new JSONObject();
                in.put("prompt", prompt);
                in.put("aspect_ratio", getParam(model, params, "aspect_ratio", "1:1"));
                in.put("size", getParam(model, params, "size", "2K"));
                in.put("output_format", getParam(model, params, "output_format", "png"));
                in.put("nsfw_checker", bval(getParam(model, params, "nsfw_checker", "false")));
                body.put("model", modelId); body.put("input", in);
                break;
            }
            case "seedream_img": {
                JSONObject in = new JSONObject();
                in.put("prompt", prompt);
                in.put("image_urls", optUrls(urls));
                in.put("aspect_ratio", getParam(model, params, "aspect_ratio", "1:1"));
                in.put("quality", getParam(model, params, "quality", "high"));
                in.put("output_format", getParam(model, params, "output_format", "png"));
                in.put("nsfw_checker", bval(getParam(model, params, "nsfw_checker", "false")));
                body.put("model", modelId); body.put("input", in);
                break;
            }
            case "google_img": {
                JSONObject in = new JSONObject();
                in.put("prompt", prompt);
                in.put("image_urls", optUrls(urls));
                in.put("output_format", getParam(model, params, "output_format", "png"));
                in.put("aspect_ratio", getParam(model, params, "aspect_ratio", "1:1"));
                body.put("model", modelId); body.put("input", in);
                break;
            }
            case "flux2_img": {
                JSONObject in = new JSONObject();
                in.put("input_urls", optUrls(urls));
                in.put("prompt", prompt);
                in.put("aspect_ratio", getParam(model, params, "aspect_ratio", "1:1"));
                in.put("resolution", getParam(model, params, "resolution", "2K"));
                in.put("nsfw_checker", bval(getParam(model, params, "nsfw_checker", "false")));
                body.put("model", modelId); body.put("input", in);
                break;
            }
            case "kling_vid": {
                JSONObject in = new JSONObject();
                in.put("prompt", prompt);
                in.put("image_url", urls.length() > 0 ? urls.optString(0) : "");
                in.put("duration", getParam(model, params, "duration", "5"));
                String neg = getParam(model, params, "negative_prompt", "blur, distort, and low quality");
                in.put("negative_prompt", neg.isEmpty() ? "blur, distort, and low quality" : neg);
                double cfg = 0.5;
                try { cfg = Double.parseDouble(getParam(model, params, "cfg_scale", "0.5")); } catch (Exception ignored) { }
                in.put("cfg_scale", cfg);
                body.put("model", modelId); body.put("input", in);
                break;
            }
            case "bytedance_vid": {
                JSONObject in = new JSONObject();
                in.put("prompt", prompt);
                in.put("image_url", urls.length() > 0 ? urls.optString(0) : "");
                in.put("end_image_url", urls.length() > 1 ? urls.optString(1) : "");
                in.put("resolution", getParam(model, params, "video_resolution", "720p"));
                in.put("duration", getParam(model, params, "duration", "5"));
                in.put("camera_fixed", bval(getParam(model, params, "camera_fixed", "false")));
                in.put("seed", -1);
                in.put("enable_safety_checker", true);
                in.put("nsfw_checker", bval(getParam(model, params, "nsfw_checker", "false")));
                body.put("model", modelId); body.put("input", in);
                break;
            }
            case "reapi_seedream55_img": {
                body.put("model", modelId);
                body.put("prompt", prompt);
                body.put("size", getParam(model, params, "size", "2K"));
                body.put("background", getParam(model, params, "background", "auto"));
                body.put("output_format", getParam(model, params, "output_format", "png"));
                body.put("watermark", false);
                body.put("content_filter", bval(getParam(model, params, "content_filter", "true")));
                body.put("image", optUrls(urls));
                break;
            }
            case "reapi_seedream_pro_img": {
                body.put("model", modelId);
                body.put("prompt", prompt);
                body.put("aspect_ratio", getParam(model, params, "aspect_ratio", "1:1"));
                body.put("quality", getParam(model, params, "quality", "high"));
                body.put("content_filter", bval(getParam(model, params, "content_filter", "true")));
                body.put("image_urls", optUrls(urls));
                break;
            }
            case "reapi_seedream_lite_img": {
                body.put("model", modelId);
                body.put("prompt", prompt);
                body.put("size", getParam(model, params, "size", "1:1"));
                body.put("resolution", getParam(model, params, "resolution", "2K"));
                int n = 1;
                try { n = Integer.parseInt(getParam(model, params, "n", "1")); } catch (Exception ignored) { }
                body.put("n", Math.max(1, Math.min(4, n)));
                body.put("output_format", getParam(model, params, "output_format", "jpeg"));
                body.put("watermark", bval(getParam(model, params, "watermark", "false")));
                body.put("image_urls", optUrls(urls));
                break;
            }
            case "piapi_seedream_img": {
                JSONObject in = new JSONObject();
                in.put("prompt", prompt);
                in.put("aspect_ratio", getParam(model, params, "aspect_ratio", "1:1"));
                in.put("size", getParam(model, params, "size", "1K"));
                in.put("output_format", getParam(model, params, "output_format", "jpeg"));
                in.put("image_urls", optUrls(urls));
                body.put("model", "seedream");
                body.put("task_type", modelId);
                body.put("input", in);
                break;
            }
            case "evolink_seedream_img": {
                String bg = getParam(model, params, "background", "opaque");
                String format = getParam(model, params, "output_format", "jpeg");
                if ("transparent".equals(bg)) format = "png";
                body.put("model", modelId);
                body.put("prompt", prompt);
                body.put("size", getParam(model, params, "aspect_ratio", "auto"));
                body.put("quality", getParam(model, params, "quality", "1.5K"));
                body.put("output_format", format);
                body.put("watermark", bval(getParam(model, params, "watermark", "false")));
                body.put("background", bg);
                body.put("image_urls", optUrls(urls));
                break;
            }
            case "wavespeed_seedream55_edit_img": {
                body.put("prompt", prompt);
                body.put("images", optUrls(urls));
                String ratio = getParam(model, params, "aspect_ratio", "auto");
                if (!ratio.isEmpty() && !"auto".equals(ratio)) body.put("aspect_ratio", ratio);
                body.put("resolution", getParam(model, params, "resolution", "1k"));
                body.put("output_format", getParam(model, params, "output_format", "jpeg"));
                body.put("background", getParam(model, params, "background", "auto"));
                break;
            }
            case "wavespeed_seedream55_t2i_img": {
                String ratio = getParam(model, params, "aspect_ratio", "1:1");
                if (ratio.isEmpty() || "auto".equals(ratio)) ratio = "1:1";
                body.put("prompt", prompt);
                body.put("aspect_ratio", ratio);
                body.put("resolution", getParam(model, params, "resolution", "1k"));
                body.put("output_format", getParam(model, params, "output_format", "jpeg"));
                body.put("background", getParam(model, params, "background", "auto"));
                break;
            }
            case "wavespeed_seedream_edit_img": {
                body.put("prompt", prompt);
                body.put("images", optUrls(urls));
                String ratio = getParam(model, params, "aspect_ratio", "auto");
                if (!ratio.isEmpty() && !"auto".equals(ratio)) body.put("aspect_ratio", ratio);
                body.put("resolution", getParam(model, params, "resolution", "1.5k"));
                body.put("output_format", getParam(model, params, "output_format", "jpeg"));
                body.put("prompt_optimization_mode", getParam(model, params, "prompt_optimization_mode", "standard"));
                break;
            }
            case "wavespeed_seedream_t2i_img": {
                String ratio = getParam(model, params, "aspect_ratio", "1:1");
                if (ratio.isEmpty() || "auto".equals(ratio)) ratio = "1:1";
                body.put("prompt", prompt);
                body.put("aspect_ratio", ratio);
                body.put("resolution", getParam(model, params, "resolution", "1.5k"));
                body.put("output_format", getParam(model, params, "output_format", "jpeg"));
                body.put("prompt_optimization_mode", getParam(model, params, "prompt_optimization_mode", "standard"));
                break;
            }
            default:
                throw new Exception("family sem build_body: " + fam);
        }
        return body;
    }

    private String resultExtension(String host, JSONObject model, JSONObject params, String url) {
        if ("video".equals(model.optString("category"))) return "mp4";
        String fam = model.optString("family");
        if (fam.equals("reapi_seedream_pro_img")) return "jpg";
        if (fam.equals("reapi_seedream_lite_img")) return getParam(model, params, "output_format", "jpeg");
        if (fam.equals("piapi_seedream_img")) return getParam(model, params, "output_format", "jpeg");
        if (fam.equals("evolink_seedream_img")) {
            String bg = getParam(model, params, "background", "opaque");
            return "transparent".equals(bg) ? "png" : getParam(model, params, "output_format", "jpeg");
        }
        if (!host.equals("vercel")) {
            String f = getParam(model, params, "output_format", "");
            if (!f.isEmpty() && (fam.startsWith("kie_") || fam.startsWith("seedream_") || fam.equals("google_img")
                    || fam.startsWith("reapi_") || fam.startsWith("wavespeed_"))) return f;
        }
        String low = url.toLowerCase(Locale.ROOT).split("\\?")[0];
        if (low.endsWith(".png")) return "png";
        if (low.endsWith(".webp")) return "webp";
        if (low.endsWith(".jpeg") || low.endsWith(".jpg")) return "jpg";
        return "png";
    }

    // ------------------------------------------------------------------ uploads

    private JSONArray uploadReferences(String host, JSONArray images, String key, Task t) throws Exception {
        JSONArray urls = new JSONArray();
        int total = images.length();
        long maxPixels = Config.getLong("seedream_max_pixels", 36000000L);
        for (int i = 0; i < total; i++) {
            checkCancel(t);
            File orig = new File(images.optString(i));
            if (!orig.exists()) throw new Exception("imagem não encontrada: " + orig.getAbsolutePath());
            File up = Images.resizeIfNeeded(orig, maxPixels);
            boolean temp = !up.getAbsolutePath().equals(orig.getAbsolutePath());
            try {
                t.phase = "subindo imagem " + (i + 1) + "/" + total;
                LogBus.i("Seedream", "→ subindo imagem " + (i + 1) + "/" + total + "…");
                String url;
                if (host.equals("evolink")) url = uploadEvolink(up, key);
                else url = uploadOneImage(up);
                if (url == null || !(url.startsWith("https://") || url.startsWith("http://"))) throw new Exception("upload da imagem " + (i + 1) + " falhou (nenhum provedor retornou link)");
                urls.put(url);
                LogBus.i("Seedream", "  Imagem " + (i + 1) + " enviada: " + url);
            } finally {
                if (temp) up.delete();
            }
        }
        return urls;
    }

    private String uploadOneImage(File file) {
        if (Config.getBool("seedream_upload_pomf", true)) {
            LogBus.i("Seedream", "  → tentando pomf…");
            String u = uploadWithRetry("pomf", file);
            if (u != null) return u;
        }
        if (Config.getBool("seedream_upload_tmpfiles", true)) {
            LogBus.i("Seedream", "  → tentando tmpfiles…");
            String u = uploadWithRetry("tmpfiles", file);
            if (u != null) return u;
        }
        LogBus.w("Seedream", "  Upload temporário falhou: todos os provedores habilitados falharam.");
        return null;
    }

    private Net.Response uploadMultipart(String url, String field, File file, Map<String, String> headers, int readMs) throws Exception {
        String ua = Config.getString("seedream_user_agent", "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36");
        Map<String, String> h = headers == null ? new LinkedHashMap<>() : new LinkedHashMap<>(headers);
        h.put("User-Agent", ua);
        h.put("Accept", "application/json, */*");
        Net.Multipart mp = new Net.Multipart();
        mp.file(field, file, file.getName(), Images.mimeOf(file));
        return Net.request("POST", url, h, mp.body(), mp.contentType(), 20000, readMs);
    }

    private String uploadWithRetry(String provider, File file) {
        int timeoutSec = Math.max(30, Config.getInt("seedream_upload_timeout_seconds", 180));
        String ua = Config.getString("seedream_user_agent", "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36");
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                Net.Response r;
                String url;
                if (provider.equals("pomf")) {
                    String endpoint = Config.getString("seedream_upload_pomf_url", "https://pomf.lain.la/upload.php");
                    r = uploadMultipart(endpoint, "files[]", file, null, timeoutSec * 1000);
                    url = "";
                    if (r.ok()) {
                        try {
                            JSONObject j = new JSONObject(r.body);
                            JSONArray files = j.optJSONArray("files");
                            if (files != null && files.length() > 0) {
                                JSONObject f = files.optJSONObject(0);
                                if (f != null) url = f.optString("url", "");
                            }
                            if (url.isEmpty()) {
                                JSONObject d = j.optJSONObject("data");
                                if (d != null) url = d.optString("url", "");
                            }
                            if (url.isEmpty()) url = j.optString("url", "");
                        } catch (Exception ignored) { }
                    }
                } else {
                    String endpoint = Config.getString("seedream_upload_tmpfiles_url", "https://tmpfiles.org/api/v1/upload");
                    r = uploadMultipart(endpoint, "file", file, null, timeoutSec * 1000);
                    url = "";
                    try {
                        JSONObject j = new JSONObject(r.body);
                        JSONObject d = j.optJSONObject("data");
                        if (d != null) url = d.optString("url", "");
                        if (url.isEmpty()) url = j.optString("url", "");
                    } catch (Exception ignored) { }
                    if (r.ok() && (url.startsWith("http://") || url.startsWith("https://"))) {
                        Net.Response page = Net.get(url, Net.headers("User-Agent", ua), 20000, 60000);
                        Matcher m = Pattern.compile("https://tmpfiles\\.org/dl/[^\"\\s<]+").matcher(page.body);
                        if (m.find()) url = m.group().replace("&amp;", "&");
                        else {
                            LogBus.w("Seedream", "  tmpfiles: não encontrei o link direto na página.");
                            if (attempt < 3) sleepQuiet(attempt * 2000L);
                            continue;
                        }
                    }
                }
                if (r.ok() && (url.startsWith("https://") || url.startsWith("http://"))) return url;
                LogBus.w("Seedream", "  " + provider + ": tentativa " + attempt + "/3 falhou (HTTP " + r.code + (r.body.isEmpty() ? "" : " — " + Fmt.truncate(r.body, 120)) + ").");
            } catch (Exception e) {
                LogBus.w("Seedream", "  " + provider + ": tentativa " + attempt + "/3 falhou (" + Fmt.humanError(e) + ").");
            }
            if (attempt < 3) sleepQuiet(attempt * 2000L);
        }
        return null;
    }

    private String uploadEvolink(File file, String key) {
        String endpoint = Config.getString("seedream_evolink_upload_url", "https://files-api.evolink.ai/api/v1/files/upload/stream");
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                Map<String, String> h = Net.headers("Authorization", "Bearer " + key);
                Net.Response r = uploadMultipart(endpoint, "file", file, h, 240000);
                JSONObject j = null;
                try { j = new JSONObject(r.body); } catch (Exception ignored) { }
                String url = "";
                if (j != null) {
                    JSONObject d = j.optJSONObject("data");
                    if (d != null) url = d.optString("file_url", "");
                }
                if (r.ok() && url.startsWith("https://")) return url;
                LogBus.w("Seedream", "  EvoLink upload: tentativa " + attempt + "/3 falhou (HTTP " + r.code + (j == null ? "" : " — " + errMsg(j, "")) + ").");
            } catch (Exception e) {
                LogBus.w("Seedream", "  EvoLink upload: tentativa " + attempt + "/3 falhou (" + Fmt.humanError(e) + ").");
            }
            if (attempt < 3) sleepQuiet(attempt * 2000L);
        }
        return null;
    }

    private boolean linkAccessible(String url) {
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                String ua = Config.getString("seedream_user_agent", "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36");
                HttpURLConnection c = Net.openStream(url, Net.headers("User-Agent", ua, "Range", "bytes=0-0"), 20000, 20000);
                try { c.getResponseCode(); return true; } finally { c.disconnect(); }
            } catch (Exception ignored) { }
            if (attempt < 3) sleepQuiet(3000L);
        }
        return false;
    }

    private static void sleepQuiet(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    // ------------------------------------------------------------------ Vercel

    private File generateVercel(JSONObject model, JSONObject params, String prompt, JSONArray images, Task t, String key, File outDir) throws Exception {
        JSONObject promptObj = new JSONObject();
        promptObj.put("text", prompt);
        JSONArray arr = new JSONArray();
        for (int i = 0; i < images.length(); i++) {
            checkCancel(t);
            File f = new File(images.optString(i));
            t.phase = "preparando imagem " + (i + 1) + "/" + images.length();
            Images.Inline in = Images.toInline(f, 6 * 1024 * 1024);
            JSONObject im = new JSONObject();
            im.put("type", "file");
            im.put("mediaType", in.mediaType);
            im.put("data", in.base64);
            arr.put(im);
        }
        promptObj.put("images", arr);
        JSONObject body = new JSONObject();
        body.put("prompt", promptObj);
        body.put("n", 1);
        String ratio = getParam(model, params, "aspect_ratio", "auto");
        if (!ratio.isEmpty() && !"auto".equals(ratio)) body.put("aspectRatio", ratio);
        String base = Config.getString("seedream_base_vercel", "https://ai-gateway.vercel.sh").replaceAll("/+$", "");
        String path = Config.getString("seedream_vercel_path", "/v4/ai/image-model");
        String url = base + (path.startsWith("/") ? path : "/" + path);
        String modelId = Config.getString("seedream_vercel_model", "").trim();
        if (modelId.isEmpty()) modelId = model.optString("id", "bytedance/seedream-5.0-pro");
        Map<String, String> h = Net.headers(
                "Authorization", "Bearer " + key,
                "Content-Type", "application/json",
                "ai-image-model-specification-version", Config.getString("seedream_vercel_spec", "4"),
                "ai-model-id", modelId,
                "Accept", "application/json, image/*, text/event-stream");
        int attempts = Math.max(1, Config.getInt("seedream_create_attempts", 4));
        Net.Response r = null;
        for (int a = 1; a <= attempts; a++) {
            checkCancel(t);
            r = Net.request("POST", url, h, Net.bytesBody(body.toString().getBytes(StandardCharsets.UTF_8)), "application/json", 30000, 300000);
            if (r.ok()) break;
            String msg = extractErrFromBody(r.body);
            LogBus.w("Seedream", "Vercel: tentativa " + a + "/" + attempts + " falhou (HTTP " + r.code + (msg.isEmpty() ? "" : " — " + Fmt.truncate(msg, 160)) + ").");
            if (r.code >= 400 && r.code < 500) throw new Exception("Vercel AI Gateway recusou (HTTP " + r.code + "): " + Fmt.truncate(msg.isEmpty() ? r.body : msg, 300));
            if (a < attempts) sleepQuiet(3000L);
        }
        if (r == null || !r.ok()) throw new Exception("Vercel AI Gateway falhou: HTTP " + (r == null ? "?" : r.code));
        String ct = r.header("Content-Type");
        ct = ct == null ? "" : ct.toLowerCase(Locale.ROOT);
        t.phase = "baixando resultado";
        t.progress = 65;
        File out;
        if (ct.startsWith("image/")) {
            String ext = ct.contains("jpeg") || ct.contains("jpg") ? "jpg" : ct.contains("webp") ? "webp" : "png";
            out = uniqueOut(outDir, "vercel", ext);
            try (FileOutputStream fos = new FileOutputStream(out)) { fos.write(r.raw); fos.flush(); }
            return out;
        }
        String bodyText = r.body == null ? "" : r.body;
        VercelImage vi = extractVercelImage(bodyText);
        if (vi == null) {
            LogBus.w("Seedream", "Resposta inesperada do Vercel: " + Fmt.truncate(bodyText, 300));
            throw new Exception("Vercel: resposta sem imagem reconhecida");
        }
        if (vi.dataUrl != null && !vi.dataUrl.isEmpty()) {
            String[] parts = vi.dataUrl.split(",", 2);
            byte[] data = Base64.decode(parts.length > 1 ? parts[1] : vi.dataUrl, Base64.DEFAULT);
            String ext = "png";
            if (parts[0].contains("jpeg") || parts[0].contains("jpg")) ext = "jpg";
            else if (parts[0].contains("webp")) ext = "webp";
            out = uniqueOut(outDir, "vercel", ext);
            try (FileOutputStream fos = new FileOutputStream(out)) { fos.write(data); fos.flush(); }
            return out;
        }
        if (vi.url != null && !vi.url.isEmpty()) {
            String lowUrl = vi.url.toLowerCase(Locale.ROOT);
            String ext = lowUrl.contains(".webp") ? "webp" : lowUrl.contains(".jp") ? "jpg" : "png";
            out = uniqueOut(outDir, "vercel", ext);
            String ua = Config.getString("seedream_user_agent", "Mozilla/5.0 (Linux; Android 10; Mobile) AppleWebKit/537.36 Chrome/124 Mobile Safari/537.36");
            Net.download(vi.url, Net.headers("User-Agent", ua), out, false, 30000, 180000, 65536, 0, (d, tot) -> { }, () -> t.cancel.get());
            return out;
        }
        throw new Exception("Vercel: resposta sem dados de imagem");
    }

    private static class VercelImage { String dataUrl, url; }

    private VercelImage extractVercelImage(String text) {
        if (text == null) return null;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.startsWith("data:image/")) { VercelImage v = new VercelImage(); v.dataUrl = trimmed; return v; }
        try {
            VercelImage v = extractFromJson(new JSONObject(trimmed));
            if (v != null) return v;
        } catch (Exception ignored) { }
        for (String line : text.split("\\r?\\n")) {
            String l = line.trim();
            if (l.startsWith("data:")) l = l.substring(5).trim();
            if (l.isEmpty() || l.equals("[DONE]") || l.startsWith("event:") || l.startsWith(":")) continue;
            try {
                JSONObject j = new JSONObject(l);
                VercelImage v = extractFromJson(j);
                if (v != null) return v;
            } catch (Exception ignored) { }
        }
        return null;
    }

    private VercelImage extractFromJson(JSONObject j) {
        if (j == null) return null;
        for (String key : new String[]{"images", "data", "output", "results"}) {
            JSONArray arr = j.optJSONArray(key);
            if (arr == null) continue;
            for (int i = 0; i < arr.length(); i++) {
                Object item = arr.opt(i);
                if (item instanceof String) {
                    VercelImage v = fromString(String.valueOf(item));
                    if (v != null) return v;
                } else if (item instanceof JSONObject) {
                    VercelImage v = extractFromJsonObject((JSONObject) item);
                    if (v != null) return v;
                }
            }
        }
        return extractFromJsonObject(j);
    }

    private VercelImage extractFromJsonObject(JSONObject o) {
        for (String key : new String[]{"b64_json", "base64", "data", "image", "bytesBase64Encoded"}) {
            Object v = o.opt(key);
            if (v instanceof String) {
                VercelImage vi = fromString((String) v);
                if (vi != null) return vi;
            } else if (v instanceof JSONObject) {
                VercelImage vi = extractFromJsonObject((JSONObject) v);
                if (vi != null) return vi;
            }
        }
        Object url = o.opt("url");
        if (url instanceof String && !((String) url).isEmpty()) {
            VercelImage vi = new VercelImage();
            vi.url = (String) url;
            return vi;
        }
        JSONObject image = o.optJSONObject("image");
        if (image != null) {
            String d = image.optString("base64", image.optString("data", ""));
            if (!d.isEmpty()) { VercelImage vi = new VercelImage(); vi.dataUrl = d; return vi; }
        }
        return null;
    }

    private VercelImage fromString(String s) {
        if (s == null) return null;
        s = s.trim();
        if (s.isEmpty()) return null;
        VercelImage vi = new VercelImage();
        if (s.startsWith("data:image/")) { vi.dataUrl = s; return vi; }
        if (s.startsWith("http://") || s.startsWith("https://")) { vi.url = s; return vi; }
        if (s.length() > 200 && s.matches("^[A-Za-z0-9+/=\\r\\n]+$")) { vi.dataUrl = "data:image/png;base64," + s; return vi; }
        return null;
    }

    private File uniqueOut(File dir, String prefix, String ext) {
        File out = new File(dir, prefix + "_" + Fmt.stamp() + "." + ext);
        int n = 1;
        while (out.exists()) out = new File(dir, prefix + "_" + Fmt.stamp() + "_" + (++n) + "." + ext);
        return out;
    }

    // ------------------------------------------------------------------ create / poll / credits

    private String extractTaskId(String host, JSONObject j) {
        switch (host) {
            case "kie": { JSONObject d = j.optJSONObject("data"); return d == null ? "" : d.optString("taskId", ""); }
            case "reapi": return j.optString("id", "");
            case "evolink": return j.optString("id", "");
            case "wavespeed": { JSONObject d = j.optJSONObject("data"); return d == null ? "" : d.optString("id", ""); }
            case "piapi": { JSONObject d = j.optJSONObject("data"); return d == null ? "" : d.optString("task_id", ""); }
        }
        return "";
    }

    private JSONObject createTask(String host, JSONObject model, String key, JSONObject body) throws Exception {
        String base = Config.getString("seedream_base_" + host, hostBaseDefault(host)).replaceAll("/+$", "");
        String url; Map<String, String> h;
        switch (host) {
            case "kie":
                url = base + "/api/v1/jobs/createTask";
                h = Net.headers("Authorization", "Bearer " + key, "Content-Type", "application/json");
                break;
            case "reapi":
                url = base + "/api/v1/images/generations";
                h = Net.headers("Authorization", "Bearer " + key, "Content-Type", "application/json");
                break;
            case "evolink":
                url = base + "/v1/images/generations";
                h = Net.headers("Authorization", "Bearer " + key, "Content-Type", "application/json");
                break;
            case "wavespeed":
                url = base + "/api/v3/" + model.optString("id");
                h = Net.headers("Authorization", "Bearer " + key, "Content-Type", "application/json");
                break;
            default:
                url = base + "/api/v1/task";
                h = Net.headers("X-API-Key", key, "Content-Type", "application/json");
                break;
        }
        int attempts = Math.max(1, Config.getInt("seedream_create_attempts", host.equals("kie") ? 4 : 3));
        String lastMsg = "";
        for (int a = 1; a <= attempts; a++) {
            Net.Response r = Net.request("POST", url, h, Net.bytesBody(body.toString().getBytes(StandardCharsets.UTF_8)), "application/json", 30000, 180000);
            JSONObject j;
            try { j = new JSONObject(r.body); } catch (Exception e) { j = new JSONObject(); }
            String id = extractTaskId(host, j);
            if (!id.isEmpty()) return j;
            String msg = errMsg(j, r.body == null ? "" : Fmt.truncate(r.body, 300));
            lastMsg = "HTTP " + r.code + (msg.isEmpty() ? "" : " — " + msg);
            LogBus.w("Seedream", "Criação tentativa " + a + "/" + attempts + " falhou: " + Fmt.truncate(lastMsg, 220));
            boolean transientErr = r.code >= 500 || r.code == 429 || r.code == 0;
            boolean kieTimeout = host.equals("kie") && msg.toLowerCase(Locale.ROOT).contains("timeout while downloading");
            if (kieTimeout) transientErr = true;
            if (!transientErr) break;
            if (a < attempts) sleepQuiet(kieTimeout ? 5000L : 3000L);
        }
        throw new Exception("Erro ao criar tarefa (" + host + "): " + Fmt.truncate(lastMsg, 300));
    }

    private String[] pollTask(String host, String key, String taskId, Task t) throws Exception {
        String base = Config.getString("seedream_base_" + host, hostBaseDefault(host)).replaceAll("/+$", "");
        int pollSec = Math.max(2, Config.getInt("seedream_poll_seconds", 8));
        long timeoutMs = Math.max(1, Config.getInt("seedream_poll_timeout_minutes", 30)) * 60_000L;
        long deadline = System.currentTimeMillis() + timeoutMs;
        String lastStatus = "";
        while (true) {
            checkCancel(t);
            long endSleep = System.currentTimeMillis() + pollSec * 1000L;
            while (System.currentTimeMillis() < endSleep) {
                checkCancel(t);
                try { Thread.sleep(Math.min(300, Math.max(1, endSleep - System.currentTimeMillis()))); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new Cancelled(); }
            }
            checkCancel(t);
            try {
                Net.Response r;
                String url; Map<String, String> h;
                switch (host) {
                    case "kie":
                        url = base + "/api/v1/jobs/recordInfo?taskId=" + Fmt.enc(taskId);
                        h = Net.headers("Authorization", "Bearer " + key, "Accept", "application/json");
                        break;
                    case "reapi":
                        url = base + "/api/v1/tasks/" + taskId;
                        h = Net.headers("Authorization", "Bearer " + key);
                        break;
                    case "evolink":
                        url = base + "/v1/tasks/" + taskId;
                        h = Net.headers("Authorization", "Bearer " + key);
                        break;
                    case "wavespeed":
                        url = base + "/api/v3/predictions/" + taskId + "/result";
                        h = Net.headers("Authorization", "Bearer " + key);
                        break;
                    default:
                        url = base + "/api/v1/task/" + taskId;
                        h = Net.headers("X-API-Key", key);
                        break;
                }
                r = Net.get(url, h, 30000, 60000);
                JSONObject j;
                try { j = new JSONObject(r.body); } catch (Exception e) { j = new JSONObject(); }
                String raw = "", failMsg = "", resultUrl = "", credits = "";
                boolean success = false, failed = false;
                switch (host) {
                    case "kie": {
                        JSONObject d = j.optJSONObject("data");
                        raw = d == null ? "" : d.optString("state", "");
                        if ("success".equals(raw)) {
                            success = true;
                            String rj = d.optString("resultJson", "");
                            try { JSONObject rjo = new JSONObject(rj); JSONArray a = rjo.optJSONArray("resultUrls"); if (a != null && a.length() > 0) resultUrl = a.optString(0); } catch (Exception ignored) { }
                            credits = d.optString("creditsConsumed", "");
                            if ("null".equals(credits)) credits = "";
                        } else if ("fail".equals(raw)) { failed = true; failMsg = d == null ? "" : d.optString("failMsg", ""); }
                        break;
                    }
                    case "reapi": {
                        raw = j.optString("status", "");
                        if ("completed".equals(raw)) {
                            success = true;
                            JSONObject out = j.optJSONObject("output");
                            if (out != null) { JSONArray a = out.optJSONArray("image_urls"); if (a != null && a.length() > 0) resultUrl = a.optString(0); }
                            JSONObject usage = j.optJSONObject("usage");
                            credits = usage != null ? usage.optString("credits", "") : j.optString("credits_used", "");
                            if ("null".equals(credits)) credits = "";
                        } else if ("failed".equals(raw) || "error".equals(raw)) { failed = true; failMsg = nestedErr(j); }
                        break;
                    }
                    case "evolink": {
                        raw = j.optString("status", "");
                        if ("completed".equals(raw)) {
                            success = true;
                            JSONArray a = j.optJSONArray("results");
                            if (a != null && a.length() > 0) resultUrl = a.optString(0);
                            if (resultUrl.isEmpty()) {
                                JSONArray rd = j.optJSONArray("result_data");
                                if (rd != null && rd.length() > 0) { JSONObject o = rd.optJSONObject(0); if (o != null) resultUrl = o.optString("url", ""); }
                            }
                            JSONObject usage = j.optJSONObject("usage");
                            if (usage != null) { credits = usage.optString("credits_used", ""); if ("null".equals(credits)) credits = ""; }
                        } else if ("failed".equals(raw)) { failed = true; failMsg = nestedErr(j); }
                        break;
                    }
                    case "wavespeed": {
                        JSONObject d = j.optJSONObject("data");
                        raw = d == null ? "" : d.optString("status", "");
                        if ("completed".equals(raw)) {
                            success = true;
                            if (d != null) { JSONArray a = d.optJSONArray("outputs"); if (a != null && a.length() > 0) resultUrl = a.optString(0); }
                        } else if ("failed".equals(raw) || "cancelled".equals(raw) || "timeout".equals(raw) || "deleted".equals(raw)) {
                            failed = true; failMsg = d == null ? "" : String.valueOf(d.opt("error"));
                            if ("null".equals(failMsg)) failMsg = "";
                        }
                        break;
                    }
                    default: {
                        JSONObject d = j.optJSONObject("data");
                        raw = d == null ? "" : d.optString("status", "");
                        if ("completed".equals(raw)) {
                            success = true;
                            JSONObject out = d.optJSONObject("output");
                            if (out != null) {
                                resultUrl = out.optString("image_url", "");
                                if (resultUrl.isEmpty()) { JSONArray a = out.optJSONArray("image_urls"); if (a != null && a.length() > 0) resultUrl = a.optString(0); }
                            }
                            JSONObject meta = d.optJSONObject("meta");
                            if (meta != null) {
                                JSONObject usage = meta.optJSONObject("usage");
                                if (usage != null) { credits = usage.optString("consume", ""); if ("null".equals(credits)) credits = ""; }
                            }
                        } else if ("failed".equals(raw) || "error".equals(raw)) { failed = true; failMsg = nestedErr(d); }
                        break;
                    }
                }
                if (!raw.isEmpty() && !raw.equals(lastStatus)) {
                    lastStatus = raw;
                    t.phase = "gerando (" + raw + ")";
                    LogBus.i("Seedream", "Status: " + raw);
                }
                if (success && !resultUrl.isEmpty()) return new String[]{resultUrl, credits};
                if (failed) throw new Exception("Falhou (" + host + "): " + Fmt.truncate(failMsg.isEmpty() ? "sem motivo informado" : failMsg, 350));
                if (success && resultUrl.isEmpty()) throw new Exception("API informou sucesso mas não retornou URL");
            } catch (Cancelled c) {
                throw c;
            } catch (Exception e) {
                if (e.getMessage() != null && e.getMessage().startsWith("Falhou (")) throw e;
                if (e.getMessage() != null && e.getMessage().contains("API informou sucesso")) throw e;
                LogBus.w("Seedream", "Consulta de status falhou (tentando de novo): " + Fmt.humanError(e));
            }
            if (System.currentTimeMillis() > deadline) throw new Exception("tempo esgotado aguardando a geração (" + Config.getInt("seedream_poll_timeout_minutes", 30) + " min)");
        }
    }

    private static String nestedErr(JSONObject j) {
        if (j == null) return "";
        JSONObject e = j.optJSONObject("error");
        if (e != null) return e.optString("message", e.optString("raw_message", e.toString()));
        Object eo = j.opt("error");
        if (eo != null && !(eo instanceof JSONObject) && !"null".equals(String.valueOf(eo))) return String.valueOf(eo);
        JSONObject d = j.optJSONObject("data");
        if (d != null) {
            JSONObject de = d.optJSONObject("error");
            if (de != null) return de.optString("message", de.optString("raw_message", de.toString()));
            if (d.has("failMsg")) return d.optString("failMsg", "");
        }
        return errMsg(j, "");
    }

    private static String errMsg(JSONObject j, String fallback) {
        if (j == null) return fallback;
        JSONObject e = j.optJSONObject("error");
        if (e != null) { String s = e.optString("message", e.toString()); if (!s.isEmpty() && !"null".equals(s)) return s; }
        for (String k : new String[]{"error", "message", "msg"}) {
            Object v = j.opt(k);
            if (v != null && !(v instanceof JSONObject)) {
                String s = String.valueOf(v);
                if (!s.isEmpty() && !"null".equals(s) && !"success".equals(s)) return s;
            }
        }
        JSONObject d = j.optJSONObject("data");
        if (d != null) {
            Object de = d.opt("error");
            if (de instanceof JSONObject) { String s = ((JSONObject) de).optString("message", de.toString()); if (!s.isEmpty() && !"null".equals(s)) return s; }
            Object fm = d.opt("failMsg");
            if (fm != null && !"null".equals(String.valueOf(fm)) && !String.valueOf(fm).isEmpty()) return String.valueOf(fm);
        }
        return fallback;
    }

    private static String extractErrFromBody(String body) {
        if (body == null) return "";
        try { return errMsg(new JSONObject(body), ""); } catch (Exception e) { return Fmt.truncate(body, 200); }
    }

    private static String hostBaseDefault(String host) {
        switch (host) {
            case "kie": return "https://api.kie.ai";
            case "reapi": return "https://reapi.ai";
            case "piapi": return "https://api.piapi.ai";
            case "evolink": return "https://api.evolink.ai";
            case "wavespeed": return "https://api.wavespeed.ai";
            case "vercel": return "https://ai-gateway.vercel.sh";
        }
        return "";
    }

    public void checkCredits(String host) {
        JSONObject hi = hosts.optJSONObject(host);
        if (hi == null) return;
        Tasks.launch("Seedream saldo " + host, () -> {
            try { refreshCredits(host); } catch (Exception e) { LogBus.w("Seedream", "Saldo " + host + ": " + Fmt.humanError(e)); }
        });
    }

    private void refreshCredits(String host) throws Exception {
        JSONObject hi = hosts.optJSONObject(host);
        if (hi == null) return;
        String key = Config.getString(hi.optString("keyConfig"), "").trim();
        String base = Config.getString("seedream_base_" + host, hi.optString("base")).replaceAll("/+$", "");
        JSONObject out = new JSONObject();
        String text; boolean ok = false;
        if (key.isEmpty()) {
            text = "Chave ausente — configure " + hi.optString("keyVar") + " em Ajustes";
        } else if (host.equals("vercel")) {
            text = "Saldo do Vercel AI Gateway: consulte https://vercel.com/ai-gateway";
            ok = true;
        } else if (host.equals("reapi")) {
            text = "Saldo reapi.ai: confira em https://reapi.ai/settings/credits";
            ok = true;
        } else if (host.equals("evolink")) {
            text = "Saldo evolink.ai: confira em https://evolink.ai/dashboard/credits";
            ok = true;
        } else if (host.equals("wavespeed")) {
            Net.Response r = Net.get(base + "/api/v3/balance", Net.headers("Authorization", "Bearer " + key), 20000, 30000);
            JSONObject j = new JSONObject(r.body);
            JSONObject d = j.optJSONObject("data");
            String bal = d == null ? "" : d.optString("balance", "");
            if (r.ok() && !bal.isEmpty() && !"null".equals(bal)) { text = "Saldo atual na conta wavespeed.ai: $" + bal; ok = true; }
            else text = "Não consegui checar o saldo agora (wavespeed.ai). HTTP " + r.code + " " + Fmt.truncate(r.body, 160);
        } else if (host.equals("piapi")) {
            Net.Response r = Net.get(base + "/account/info", Net.headers("X-API-Key", key), 20000, 30000);
            JSONObject j = new JSONObject(r.body);
            JSONObject d = j.optJSONObject("data");
            String bal = firstNonEmpty(j, d, new String[]{"credits", "remaining_credits"});
            String usd = firstNonEmpty(j, d, new String[]{"equivalent_in_usd"});
            if (r.ok() && !bal.isEmpty()) { text = "Créditos restantes na conta piapi.ai: " + bal + (usd.isEmpty() ? "" : " (≈ $" + usd + ")"); ok = true; }
            else text = "Não consegui checar os créditos agora (piapi.ai). HTTP " + r.code + " " + Fmt.truncate(r.body, 160);
        } else {
            Net.Response r = Net.get(base + "/api/v1/chat/credit", Net.headers("Authorization", "Bearer " + key), 20000, 30000);
            JSONObject j; try { j = new JSONObject(r.body); } catch (Exception e) { j = new JSONObject(); }
            if (r.code == 401) text = "Falha de autenticação (HTTP 401): " + j.optString("msg", "Unauthorized");
            else if (r.code != 200) text = "Não consegui checar os créditos agora (HTTP " + r.code + ") " + Fmt.truncate(r.body, 160);
            else {
                Object d = j.opt("data");
                if (d != null && !"null".equals(String.valueOf(d))) { text = "Créditos restantes na conta kie.ai: " + d; ok = true; }
                else text = "Não consegui checar os créditos agora. " + Fmt.truncate(r.body, 160);
            }
        }
        out.put("text", text); out.put("ok", ok); out.put("ts", System.currentTimeMillis());
        out.put("panel", hi.optString("panel", ""));
        credits.put(host, out);
        if (ok) LogBus.i("Seedream", "[" + host + "] " + text);
        else LogBus.w("Seedream", "[" + host + "] " + text);
    }

    private static String firstNonEmpty(JSONObject root, JSONObject data, String[] keys) {
        for (String k : keys) {
            if (data != null && data.has(k) && !data.isNull(k)) {
                Object v = data.opt(k);
                if (v != null && !"null".equals(String.valueOf(v)) && !String.valueOf(v).isEmpty()) return String.valueOf(v);
            }
            if (root != null && root.has(k) && !root.isNull(k)) {
                Object v = root.opt(k);
                if (v != null && !"null".equals(String.valueOf(v)) && !String.valueOf(v).isEmpty()) return String.valueOf(v);
            }
        }
        return "";
    }

    // ------------------------------------------------------------------ snapshot / controls

    public void cancel(String taskId) {
        Task t = find(taskId);
        if (t == null) return;
        if ("queued".equals(t.status) || "running".equals(t.status)) {
            t.cancel.set(true);
            t.phase = "cancelando…";
            LogBus.w("Seedream", "Cancelamento solicitado para " + Fmt.truncate(t.prompt, 60));
        }
    }

    public void clearHistory() {
        synchronized (this) {
            Iterator<Task> it = tasks.iterator();
            while (it.hasNext()) {
                Task t = it.next();
                if (!"running".equals(t.status) && !"queued".equals(t.status)) it.remove();
            }
            persist();
        }
    }

    private synchronized Task find(String id) {
        for (Task t : tasks) if (t.id.equals(id)) return t;
        return null;
    }

    public JSONObject snapshot() {
        JSONObject out = new JSONObject();
        try {
            JSONArray arr = new JSONArray();
            List<Task> copy;
            synchronized (this) { copy = new ArrayList<>(tasks); }
            Collections.reverse(copy);
            int n = 0, active = 0;
            for (Task t : copy) {
                if (n++ >= 30) break;
                if ("running".equals(t.status) || "queued".equals(t.status)) active++;
                arr.put(t.toJson(false));
            }
            out.put("tasks", arr);
            out.put("active", active);
            JSONObject cr = new JSONObject();
            for (Map.Entry<String, JSONObject> e : credits.entrySet()) cr.put(e.getKey(), e.getValue());
            out.put("credits", cr);
        } catch (Exception ignored) { }
        return out;
    }

    public String taskResultPath(String id) {
        Task t = find(id);
        return t == null ? "" : t.resultPath;
    }
}
