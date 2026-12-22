package com.narezany.nexo;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/** Grava várias lives do TikTok ao mesmo tempo: cada usuário tem sua própria sessão independente. */
public final class TikTokManager {
    private static final TikTokManager INSTANCE = new TikTokManager();
    private static final Random RND = new Random();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    private TikTokManager() { }

    public static TikTokManager get() { return INSTANCE; }

    public static final class Session {
        public final String user;
        public final boolean loop;
        public final AtomicBoolean stop = new AtomicBoolean(false);
        public final long startedAt = System.currentTimeMillis();
        public volatile String phase = "iniciando";
        public volatile boolean live = false;
        public volatile boolean recording = false;
        public volatile String quality = "";
        public volatile String segment = "";
        public volatile long segBytes = 0;
        public volatile long sessionBytes = 0;
        public volatile int uploaded = 0;
        public volatile int errors = 0;
        public volatile int lives = 0;
        public volatile String lastError = "";
        public volatile boolean active = true;
        volatile String activeDir = null;
        volatile HttpURLConnection conn;
        volatile Process ff;
        volatile Thread pumpThread;
        volatile long lastDataAt = 0;
        volatile String sniffError = "";
        final LinkedList<String> ffLog = new LinkedList<>();
        final Object stateLock = new Object();

        Session(String user, boolean loop) {
            this.user = user;
            this.loop = loop;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("user", user);
                o.put("loop", loop);
                o.put("active", active);
                o.put("phase", phase);
                o.put("live", live);
                o.put("recording", recording);
                o.put("quality", quality);
                o.put("segment", segment);
                o.put("segBytes", segBytes);
                o.put("sessionBytes", sessionBytes);
                o.put("uploaded", uploaded);
                o.put("errors", errors);
                o.put("lives", lives);
                o.put("lastError", lastError);
                o.put("startedAt", startedAt);
                o.put("elapsed", System.currentTimeMillis() - startedAt);
            } catch (Exception ignored) { }
            return o;
        }
    }

    public JSONArray snapshot() {
        JSONArray arr = new JSONArray();
        List<Session> list = new ArrayList<>(sessions.values());
        Collections.sort(list, (a, b) -> {
            int c = Boolean.compare(b.active, a.active);
            return c != 0 ? c : a.user.compareToIgnoreCase(b.user);
        });
        for (Session s : list) arr.put(s.toJson());
        return arr;
    }

    public boolean isActive(String user) {
        Session s = sessions.get(Fmt.cleanUser(user));
        return s != null && s.active;
    }

    public synchronized JSONObject start(String rawUser, boolean loop) throws Exception {
        String user = Fmt.cleanUser(rawUser);
        if (user.isEmpty()) throw new Exception("usuário inválido");
        Session existing = sessions.get(user);
        if (existing != null && existing.active) throw new Exception("@" + user + " já está sendo gravado nesta sessão");
        if (!Ffmpeg.available()) throw new Exception("FFmpeg indisponível neste APK");
        String emails = Config.getString("tiktok_emails", "").trim();
        String gofileToken = Config.getString("tiktok_gofile_token", "").trim();
        boolean hasMf = !emails.isEmpty() && !Config.getString("tiktok_password", "").trim().isEmpty();
        if (!hasMf && gofileToken.isEmpty()) throw new Exception("configure contas do MediaFire ou o token do Gofile em Ajustes");
        Session s = new Session(user, loop);
        sessions.put(user, s);
        LogBus.i("TikTok", "[SESSÃO] @" + user + " iniciada" + (loop ? " em modo plantão (loop)" : "") + ". Várias lives podem rodar juntas: cada uma tem sua sessão.");
        Tasks.launch("TikTok @" + user, () -> runSession(s));
        return s.toJson();
    }

    public void stop(String rawUser) {
        String user = Fmt.cleanUser(rawUser);
        Session s = sessions.get(user);
        if (s == null || !s.active) return;
        s.stop.set(true);
        s.phase = "parando";
        LogBus.w("TikTok", "[SINAL] @" + user + ": parada solicitada — encerrando a captura com segurança…");
        closeStreamOnly(s);
    }

    public void stopAll() {
        for (Session s : sessions.values()) {
            if (s.active) stop(s.user);
        }
    }

    private void closeStreamOnly(Session s) {
        try { HttpURLConnection c = s.conn; if (c != null) c.disconnect(); } catch (Exception ignored) { }
    }

    private static long jitter(double seconds) {
        double j = seconds * 0.25;
        return Math.max(1000L, Math.round((seconds + (RND.nextDouble() * 2 - 1) * j) * 1000.0));
    }

    private static long jitter(long ms) {
        double j = ms * 0.25;
        return Math.max(1000L, Math.round(ms + (RND.nextDouble() * 2 - 1) * j));
    }

    private static void sleepInterruptible(Session s, long ms) {
        long end = System.currentTimeMillis() + ms;
        while (!s.stop.get() && System.currentTimeMillis() < end) {
            try { Thread.sleep(Math.min(500, Math.max(1, end - System.currentTimeMillis()))); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
    }

    private static String tag(Session s) { return "@" + s.user; }

    private void runSession(Session s) {
        try {
            sleepInterruptible(s, RND.nextInt(2500));
            int segSec = Math.max(10, Config.getInt("tiktok_segment_seconds", 90));
            String quality = Config.getString("tiktok_quality", "h264_origin,h264_hd,h264_sd,h264_ld,best");
            LogBus.i(tag(s), "[INÍCIO] @" + s.user + " | segmentos de " + segSec + "s | qualidade: " + quality + " | cookies: " + (TikTokApi.hasSessionCookie() ? "com sessionid" : "sem sessionid"));
            if (!Ffmpeg.available()) {
                s.phase = "erro";
                s.lastError = "FFmpeg indisponível";
                LogBus.e(tag(s), "FFmpeg indisponível — não dá pra gravar.");
                return;
            }
            File workRoot = Storage.privateDir("data/tiktok/work/" + s.user);
            cleanupDeadAttempts(workRoot);
            List<MediaFire> accounts = buildAccounts();
            GofileClient gofile = null;
            String gt = Config.getString("tiktok_gofile_token", "").trim();
            if (!gt.isEmpty()) gofile = new GofileClient(gt);
            if (accounts.isEmpty() && gofile == null) {
                s.phase = "erro";
                s.lastError = "nenhum destino de upload configurado";
                LogBus.e(tag(s), "Nenhum destino configurado (MediaFire/Gofile).");
                return;
            }
            if (accounts.isEmpty()) LogBus.w(tag(s), "[MEDIAFIRE] contas não configuradas — usando só o Gofile.");
            else LogBus.i(tag(s), "[MEDIAFIRE] " + accounts.size() + " conta(s) configurada(s).");

            List<File> leftover = attemptDirs(workRoot);
            if (!leftover.isEmpty()) LogBus.i(tag(s), "[RECOVERY] " + leftover.size() + " pasta(s) de execução anterior de @" + s.user + " — subindo em segundo plano.");

            final List<MediaFire> acc = accounts;
            final GofileClient gf = gofile;
            final AtomicBoolean watcherRunning = new AtomicBoolean(true);
            Thread watcher = new Thread(() -> watchAndUpload(s, workRoot, acc, gf, watcherRunning), "tiktok-watch-" + s.user);
            watcher.setDaemon(true);
            watcher.start();

            int maxMinutes = Math.max(0, Config.getInt("tiktok_live_poll_minutes", 20));
            boolean firstWait = true;
            while (!s.stop.get()) {
                s.phase = "aguardando live";
                boolean started = waitForLive(s, firstWait ? maxMinutes : (Config.getBool("tiktok_loop_wait_unlimited", true) ? 0 : maxMinutes));
                if (!started) break;
                s.live = true;
                s.phase = "ao vivo";
                LogBus.i(tag(s), "[LIVE] Ao vivo confirmado. Iniciando gravação de @" + s.user + ".");
                boolean ended = recordSession(s);
                s.live = false;
                s.lives++;
                if (!s.loop || s.stop.get()) break;
                LogBus.i(tag(s), "[LIVE] Live #" + s.lives + " de @" + s.user + " encerrada" + (ended ? "" : " (interrompida)") + " — modo loop: aguardando a próxima.");
                cleanupDeadAttempts(workRoot);
                s.phase = "aguardando próxima live";
                sleepInterruptible(s, Math.max(0, Config.getInt("tiktok_loop_after_seconds", 30)) * 1000L);
                firstWait = false;
            }

            s.activeDir = null;
            s.phase = "finalizando envios";
            watcherRunning.set(false);
            try { watcher.join(); } catch (InterruptedException ignored) { }
            cleanupDeadAttempts(workRoot);
            LogBus.i(tag(s), "===== RELATÓRIO FINAL @" + s.user + " =====");
            LogBus.i(tag(s), "Lives gravadas: " + s.lives + " | partes enviadas: " + s.uploaded + " | erros (arquivo mantido p/ retry): " + s.errors);
            LogBus.i(tag(s), "Links salvos em: " + CloudStore.linksFile(s.user).getAbsolutePath());
            s.phase = "encerrada";
        } catch (Throwable t) {
            s.phase = "erro";
            s.lastError = Fmt.humanError(t);
            LogBus.e(tag(s), "Sessão encerrada por erro: " + Fmt.humanError(t));
        } finally {
            s.active = false;
            s.recording = false;
            s.live = false;
        }
    }

    private List<MediaFire> buildAccounts() {
        List<MediaFire> list = new ArrayList<>();
        String pw = Config.getString("tiktok_password", "").trim();
        if (pw.isEmpty()) return list;
        for (String e : Config.getString("tiktok_emails", "").split("\\r?\\n")) {
            e = e.trim();
            if (!e.isEmpty() && e.contains("@")) list.add(new MediaFire(e, pw));
        }
        return list;
    }

    private List<File> attemptDirs(File workRoot) {
        List<File> out = new ArrayList<>();
        File[] fs = workRoot.listFiles();
        if (fs == null) return out;
        for (File f : fs) if (f.isDirectory() && f.getName().startsWith("attempt_")) out.add(f);
        Collections.sort(out, (a, b) -> a.getName().compareTo(b.getName()));
        return out;
    }

    private void cleanupDeadAttempts(File workRoot) {
        for (File d : attemptDirs(workRoot)) {
            File[] fs = d.listFiles();
            boolean hasSeg = false;
            if (fs != null) for (File f : fs) if (f.getName().startsWith("seg_") && f.getName().endsWith(".mp4")) { hasSeg = true; break; }
            if (!hasSeg) deleteTree(d);
        }
    }

    private static void deleteTree(File f) {
        try {
            if (f.isDirectory()) {
                File[] cs = f.listFiles();
                if (cs != null) for (File c : cs) deleteTree(c);
            }
            f.delete();
        } catch (Exception ignored) { }
    }

    private boolean waitForLive(Session s, int maxMinutes) {
        LogBus.i(tag(s), "[LIVE] Verificando se @" + s.user + " está ao vivo…");
        long started = System.currentTimeMillis();
        int n = 0, misses = 0, forbidden = 0;
        String lastReason = null;
        while (!s.stop.get()) {
            n++;
            TikTokApi.Live live;
            try { live = TikTokApi.check(s.user); }
            catch (Exception e) {
                live = new TikTokApi.Live();
                live.reason = "error";
                live.detail = Fmt.humanError(e);
            }
            if (live.live) {
                s.quality = live.selectedQuality;
                LogBus.i(tag(s), "[LIVE] checagem #" + n + ": AO VIVO ✔" + (live.title.isEmpty() ? "" : " — " + Fmt.truncate(live.title, 80)));
                return true;
            }
            long waited = System.currentTimeMillis() - started;
            if (maxMinutes > 0 && waited >= maxMinutes * 60_000L) {
                LogBus.i(tag(s), "[LIVE] @" + s.user + " não ficou ao vivo depois de " + maxMinutes + " min — encerrando a espera.");
                return false;
            }
            long waitSec; String motivo;
            if ("forbidden".equals(live.reason)) {
                forbidden++; misses = 0;
                waitSec = Math.min(180, 30L * (1L << Math.min(forbidden, 3)));
                motivo = "bloqueio 403 do TikTok (rate-limit/IP)";
            } else if ("error".equals(live.reason)) {
                forbidden = 0; waitSec = 30;
                motivo = "erro ao consultar o TikTok" + (live.detail.isEmpty() ? "" : " (" + Fmt.truncate(live.detail, 100) + ")");
            } else {
                forbidden = 0; misses++;
                waitSec = Math.min(60, Math.round(20 * Math.pow(1.25, Math.min(misses, 6))));
                motivo = "não está ao vivo" + (live.detail.isEmpty() ? "" : " (" + Fmt.truncate(live.detail, 80) + ")");
            }
            if (n == 1 || n % 5 == 0 || !live.reason.equals(lastReason)) {
                String limite = maxMinutes > 0 ? "/" + maxMinutes : "";
                LogBus.i(tag(s), "[LIVE] checagem #" + n + " @" + s.user + ": NÃO ao vivo — " + motivo + ". Próxima em ~" + waitSec + "s (esperando há " + (waited / 60000) + limite + " min)");
            }
            lastReason = live.reason;
            sleepInterruptible(s, jitter(waitSec));
        }
        LogBus.i(tag(s), "[LIVE] Parada solicitada antes da live de @" + s.user + " começar.");
        return false;
    }

    private boolean confirmStreamReallyEnded(Session s) {
        int checks = Math.max(1, Config.getInt("tiktok_end_checks", 4));
        int delay = Math.max(1, Config.getInt("tiktok_end_check_delay_seconds", 15));
        for (int i = 0; i < checks; i++) {
            if (s.stop.get()) return false;
            try {
                TikTokApi.Live l = TikTokApi.check(s.user);
                if (l.live) return false;
            } catch (Exception ignored) { }
            if (i < checks - 1) sleepInterruptible(s, jitter(delay));
        }
        return true;
    }

    private boolean recordSession(Session s) {
        int maxStartAttempts = Math.max(1, Config.getInt("tiktok_max_start_attempts", 12));
        int maxForbidden = Math.max(1, Config.getInt("tiktok_max_forbidden_attempts", 25));
        int reconnectBase = Math.max(1, Config.getInt("tiktok_reconnect_wait_seconds", 8));
        int reconnectMax = Math.max(reconnectBase, Config.getInt("tiktok_reconnect_wait_max_seconds", 45));
        int forbBase = Math.max(1, Config.getInt("tiktok_forbidden_wait_seconds", 15));
        int forbMax = Math.max(forbBase, Config.getInt("tiktok_forbidden_wait_max_seconds", 120));
        int consecutiveFailures = 0, consecutiveForbidden = 0, attemptNum = 0;
        String runPrefix = Fmt.stamp();
        File workRoot = Storage.privateDir("data/tiktok/work/" + s.user);

        while (!s.stop.get()) {
            attemptNum++;
            TikTokApi.Live live;
            try { live = TikTokApi.check(s.user); }
            catch (Exception e) {
                live = new TikTokApi.Live(); live.reason = "error"; live.detail = Fmt.humanError(e);
            }
            if (!live.live) {
                if ("not_live".equals(live.reason)) {
                    LogBus.i(tag(s), "[REC] [tentativa " + attemptNum + "] stream encerrou (" + live.detail + ") — confirmando se @" + s.user + " realmente saiu do ar…");
                    if (confirmStreamReallyEnded(s)) { LogBus.i(tag(s), "[LIVE] A live de @" + s.user + " terminou de verdade."); return true; }
                    LogBus.w(tag(s), "[REC] Falso alarme — @" + s.user + " ainda está ao vivo. Reconectando.");
                    sleepInterruptible(s, jitter(reconnectBase));
                    continue;
                }
                boolean isForb = "forbidden".equals(live.reason);
                consecutiveFailures = 0;
                if (isForb) {
                    consecutiveForbidden++;
                    LogBus.w(tag(s), "[REC] [tentativa " + attemptNum + "] falhou: erro passageiro do TikTok (403) " + consecutiveForbidden + "/" + maxForbidden + (live.detail.isEmpty() ? "" : " — " + Fmt.truncate(live.detail, 120)));
                    if (consecutiveForbidden >= maxForbidden) { LogBus.e(tag(s), "[REC] Excedeu as tentativas mesmo com backoff — encerrando @" + s.user + "."); return false; }
                    long wait = Math.min(forbMax, forbBase * (1L << Math.min(consecutiveForbidden, 4)));
                    LogBus.i(tag(s), "[REC] Esperando " + wait + "s antes de tentar de novo.");
                    sleepInterruptible(s, jitter(wait));
                } else {
                    consecutiveFailures++;
                    LogBus.w(tag(s), "[REC] [tentativa " + attemptNum + "] falhou ao consultar a live (" + consecutiveFailures + "/" + maxStartAttempts + ")" + (live.detail.isEmpty() ? "" : ": " + Fmt.truncate(live.detail, 140)));
                    if (consecutiveFailures >= maxStartAttempts) { LogBus.e(tag(s), "[REC] Excedeu as tentativas de iniciar a gravação — encerrando @" + s.user + "."); return false; }
                    long wait = Math.min(reconnectMax, (long) reconnectBase * consecutiveFailures);
                    LogBus.i(tag(s), "[REC] Esperando " + wait + "s antes de tentar de novo.");
                    sleepInterruptible(s, jitter(wait));
                }
                continue;
            }
            s.quality = live.selectedQuality;
            File outDir = new File(workRoot, "attempt_" + runPrefix + "_" + String.format(Locale.US, "%03d", attemptNum));
            if (!outDir.exists()) outDir.mkdirs();
            s.activeDir = outDir.getAbsolutePath();
            s.phase = "conectando";
            s.sniffError = "";
            LogBus.i(tag(s), "[REC] [tentativa " + attemptNum + "] conectando (qualidade=" + live.selectedQuality + ")…");
            boolean started = startPipeline(s, live, outDir);
            if (started) started = waitForRecordingStart(s, outDir);
            if (!started) {
                killPipeline(s);
                s.activeDir = null;
                s.recording = false;
                dumpFfLog(s);
                String err = s.sniffError.isEmpty() ? lastFfLine(s) : s.sniffError;
                s.lastError = err;
                LogBus.w(tag(s), "[REC] motivo: " + err);
                boolean isForbidden = err.contains("403") || err.toLowerCase(Locale.ROOT).contains("forbidden");
                if (isForbidden) {
                    consecutiveFailures = 0; consecutiveForbidden++;
                    LogBus.w(tag(s), "[REC] [tentativa " + attemptNum + "] falhou: erro passageiro do TikTok (403) " + consecutiveForbidden + "/" + maxForbidden);
                    if (consecutiveForbidden >= maxForbidden) { LogBus.e(tag(s), "[REC] Excedeu as tentativas — encerrando."); return false; }
                    long wait = Math.min(forbMax, forbBase * (1L << Math.min(consecutiveForbidden, 4)));
                    LogBus.i(tag(s), "[REC] Esperando " + wait + "s antes de tentar de novo.");
                    sleepInterruptible(s, jitter(wait));
                } else {
                    consecutiveForbidden = 0; consecutiveFailures++;
                    LogBus.w(tag(s), "[REC] [tentativa " + attemptNum + "] falhou em confirmar gravação (" + consecutiveFailures + "/" + maxStartAttempts + ").");
                    if (consecutiveFailures >= maxStartAttempts) { LogBus.e(tag(s), "[REC] Excedeu as tentativas de iniciar a gravação — encerrando."); return false; }
                    long wait = Math.min(reconnectMax, (long) reconnectBase * consecutiveFailures);
                    LogBus.i(tag(s), "[REC] Esperando " + wait + "s antes de tentar de novo.");
                    sleepInterruptible(s, jitter(wait));
                }
                continue;
            }
            consecutiveFailures = 0; consecutiveForbidden = 0;
            s.recording = true;
            s.phase = "gravando";
            LogBus.i(tag(s), "[REC] [tentativa " + attemptNum + "] gravação de @" + s.user + " confirmada — dados chegando.");

            long heartbeatMs = Math.max(5, Config.getInt("tiktok_heartbeat_seconds", 20)) * 1000L;
            long stallMs = Math.max(15, Config.getInt("tiktok_stall_timeout_seconds", 35)) * 1000L;
            long lastHeartbeat = System.currentTimeMillis();
            long lastSegBytes = -1, stallSince = 0;
            boolean stalled = false;
            while (!s.stop.get()) {
                Process fp = s.ff;
                if (fp == null || !fp.isAlive()) break;
                try { Thread.sleep(2000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
                long now = System.currentTimeMillis();
                long[] st = currentSegment(outDir);
                s.segment = st[0] == -1 ? "" : nameOfSegment(outDir, st[0]);
                s.segBytes = st[1];
                if (st[1] == lastSegBytes) {
                    if (stallSince == 0) stallSince = now;
                    else if (now - stallSince >= stallMs) {
                        LogBus.w(tag(s), "[watchdog] @" + s.user + ": segmento parado há " + (stallMs / 1000) + "s (" + Fmt.size(st[1]) + ") — reiniciando a captura.");
                        stalled = true;
                        break;
                    }
                } else stallSince = 0;
                lastSegBytes = st[1];
                if (now - lastHeartbeat >= heartbeatMs) {
                    lastHeartbeat = now;
                    String segInfo = s.segment.isEmpty() ? "sem dados ainda" : s.segment + " (" + Fmt.size(st[1]) + ")";
                    LogBus.i(tag(s), "[REC] @" + s.user + " gravando — " + segInfo + " | enviadas: " + s.uploaded + " | erros: " + s.errors);
                }
            }
            if (s.stop.get()) {
                LogBus.i(tag(s), "[SINAL] @" + s.user + ": encerrando captura de forma segura…");
                closeStreamOnly(s);
                waitProcess(s, 10000);
                killPipeline(s);
                s.recording = false;
                s.activeDir = null;
                return false;
            }
            killPipeline(s);
            s.recording = false;
            s.activeDir = null;
            int exit = -1;
            try { if (s.ff != null) exit = s.ff.exitValue(); } catch (Exception ignored) { }
            boolean badExit = stalled || (exit != 0 && exit != 143);
            if (badExit) {
                dumpFfLog(s);
                LogBus.w(tag(s), "[REC] motivo: " + lastFfLine(s));
            }
            LogBus.w(tag(s), "[REC] [tentativa " + attemptNum + "] captura de @" + s.user + " parou (" + (stalled ? "travamento" : "stream encerrado/caiu") + ") — checando se ainda está ao vivo…");
            boolean stillLive = false;
            try { stillLive = TikTokApi.check(s.user).live; } catch (Exception ignored) { }
            if (stillLive) {
                LogBus.i(tag(s), "[REC] @" + s.user + " ainda está ao vivo — reconectando.");
                sleepInterruptible(s, jitter(reconnectBase));
                continue;
            }
            LogBus.i(tag(s), "[LIVE] Sem live na 1ª checagem de @" + s.user + " — confirmando antes de desistir…");
            if (!confirmStreamReallyEnded(s)) {
                LogBus.i(tag(s), "[REC] Falso alarme — @" + s.user + " ainda está ao vivo. Reconectando.");
                sleepInterruptible(s, jitter(reconnectBase));
                continue;
            }
            LogBus.i(tag(s), "[LIVE] A live de @" + s.user + " terminou de verdade.");
            return true;
        }
        return false;
    }

    private static String nameOfSegment(File dir, long idx) { return String.format(Locale.US, "seg_%06d.mp4", idx); }

    /** returns [index, size] of newest segment, or [-1, 0]. */
    private long[] currentSegment(File dir) {
        File[] fs = dir.listFiles();
        if (fs == null) return new long[]{-1, 0};
        long bestIdx = -1; long size = 0;
        for (File f : fs) {
            String n = f.getName();
            if (!n.startsWith("seg_") || !n.endsWith(".mp4")) continue;
            try {
                long idx = Long.parseLong(n.substring(4, n.length() - 4));
                if (idx > bestIdx) { bestIdx = idx; size = f.length(); }
            } catch (Exception ignored) { }
        }
        return new long[]{bestIdx, size};
    }

    // ------------------------------------------------------------------ pipeline

    private boolean startPipeline(Session s, TikTokApi.Live live, File outDir) {
        if (!Ffmpeg.available()) { s.sniffError = "ffmpeg indisponível"; return false; }
        if (s.stop.get()) return false;
        String ua = Config.getString("tiktok_user_agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
        Map<String, String> headers = Net.headers(
                "User-Agent", ua,
                "Accept", "*/*",
                "Referer", "https://www.tiktok.com/@" + s.user + "/live",
                "Accept-Language", "en-US,en;q=0.9");
        String cookies = TikTokApi.cookieHeader();
        if (!cookies.isEmpty()) headers.put("Cookie", cookies);
        HttpURLConnection conn = null;
        try {
            conn = Net.openStream(live.selectedUrl, headers, 20000, 25000);
            s.conn = conn;
            InputStream is = conn.getInputStream();
            byte[] head = readHead(s, is, 4096, 20000);
            if (s.stop.get()) { try { is.close(); } catch (Exception ignored) { } return false; }
            if (head.length == 0) { s.sniffError = "SNIFF: o servidor não enviou nenhum byte"; try { conn.disconnect(); } catch (Exception ignored) { } return false; }
            String fmt = sniffFormat(head, s);
            if (s.sniffError != null && !s.sniffError.isEmpty()) { try { conn.disconnect(); } catch (Exception ignored) { } return false; }
            LogBus.i(tag(s), "[REC] formato detectado: " + (fmt.isEmpty() ? "desconhecido (ffmpeg adivinha)" : fmt));

            String pat = new File(outDir, "seg_%06d.mp4").getAbsolutePath();
            List<String> args = new ArrayList<>();
            args.add("-v"); args.add("warning"); args.add("-y");
            args.add("-fflags"); args.add("+genpts");
            String probeSize = Config.getString("tiktok_probesize", "5M").trim();
            String analyzeDur = Config.getString("tiktok_analyzeduration", "5000000").trim();
            if (!probeSize.isEmpty()) { args.add("-probesize"); args.add(probeSize); }
            if (!analyzeDur.isEmpty()) { args.add("-analyzeduration"); args.add(analyzeDur); }
            if (!fmt.isEmpty()) { args.add("-f"); args.add(fmt); }
            args.add("-i"); args.add("pipe:0");
            // mapeia somente vídeo + áudio (ignora streams de dados/legendas que o mp4 não aceita)
            args.add("-map"); args.add("0:v:0"); args.add("-map"); args.add("0:a:0?");
            args.add("-c"); args.add("copy");
            args.add("-f"); args.add("segment");
            args.add("-segment_time"); args.add(String.valueOf(Math.max(10, Config.getInt("tiktok_segment_seconds", 90))));
            args.add("-segment_format"); args.add("mp4");
            args.add("-segment_format_options"); args.add("movflags=+frag_keyframe+empty_moov+default_base_moof");
            args.add("-reset_timestamps"); args.add("1");
            args.add(pat);
            List<String> cmd = new ArrayList<>();
            cmd.add(Ffmpeg.path());
            cmd.addAll(args);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process proc = pb.start();
            s.ff = proc;
            final File logFile = new File(outDir, "ffmpeg.log");
            synchronized (s.ffLog) { s.ffLog.clear(); }
            Thread logThread = new Thread(() -> {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8), 8192);
                     BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(logFile, true), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        bw.write(line); bw.newLine(); bw.flush();
                        synchronized (s.ffLog) {
                            s.ffLog.addLast(line);
                            while (s.ffLog.size() > 40) s.ffLog.removeFirst();
                        }
                    }
                } catch (Exception ignored) { }
            }, "tiktok-fflog-" + s.user);
            logThread.setDaemon(true);
            logThread.start();

            s.lastDataAt = System.currentTimeMillis();
            s.pumpThread = new Thread(() -> pump(s, proc, is, head, logFile), "tiktok-pump-" + s.user);
            s.pumpThread.setDaemon(true);
            s.pumpThread.start();
            return true;
        } catch (Exception e) {
            s.sniffError = "conexão FLV falhou: " + Fmt.humanError(e);
            try { if (conn != null) conn.disconnect(); } catch (Exception ignored) { }
            return false;
        }
    }

    private static String sniffFormat(byte[] head, Session s) {
        if (head.length >= 3 && head[0] == 'F' && head[1] == 'L' && head[2] == 'V') return "flv";
        if (head.length > 376 && (head[0] & 0xFF) == 0x47 && (head[188] & 0xFF) == 0x47) return "mpegts";
        if (head.length >= 8) {
            String t = new String(head, 4, 4, StandardCharsets.ISO_8859_1);
            if (t.equals("ftyp") || t.equals("moov") || t.equals("styp") || t.equals("moof")) return "mp4";
        }
        if (head.length >= 4 && head[0] == 'O' && head[1] == 'g' && head[2] == 'g' && head[3] == 'S') return "ogg";
        String start = new String(head, 0, Math.min(head.length, 300), StandardCharsets.UTF_8).trim();
        if (start.startsWith("<") || start.startsWith("{") || start.startsWith("HTTP/") || start.startsWith("#EXTM3U")) {
            s.sniffError = "SNIFF: o servidor devolveu texto em vez de vídeo: " + Fmt.truncate(start, 200);
            return "";
        }
        return "";
    }

    private byte[] readHead(Session s, InputStream is, int minBytes, long timeoutMs) throws IOException {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        long deadline = System.currentTimeMillis() + timeoutMs;
        byte[] buf = new byte[8192];
        while (bos.size() < minBytes && System.currentTimeMillis() < deadline && !s.stop.get()) {
            int n = is.read(buf);
            if (n < 0) break;
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private void pump(Session s, Process proc, InputStream is, byte[] head, File logFile) {
        OutputStream ffIn = proc.getOutputStream();
        try {
            if (head.length > 0) { ffIn.write(head); ffIn.flush(); s.sessionBytes += head.length; s.lastDataAt = System.currentTimeMillis(); }
            byte[] buf = new byte[65536];
            int n;
            while (!s.stop.get() && (n = is.read(buf)) > 0) {
                ffIn.write(buf, 0, n);
                ffIn.flush();
                s.sessionBytes += n;
                s.lastDataAt = System.currentTimeMillis();
            }
        } catch (Exception e) {
            try (FileOutputStream fos = new FileOutputStream(logFile, true)) {
                fos.write(("\n[pump] " + Fmt.humanError(e) + "\n").getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) { }
        } finally {
            try { ffIn.close(); } catch (Exception ignored) { }
            try { is.close(); } catch (Exception ignored) { }
            try { HttpURLConnection c = s.conn; if (c != null) c.disconnect(); } catch (Exception ignored) { }
        }
    }

    private boolean waitForRecordingStart(Session s, File outDir) {
        long timeout = Math.max(15, Config.getInt("tiktok_start_timeout_seconds", 90)) * 1000L;
        long deadline = System.currentTimeMillis() + timeout;
        while (System.currentTimeMillis() < deadline) {
            if (s.stop.get()) return false;
            Process fp = s.ff;
            if (fp == null) return false;
            if (!fp.isAlive()) { LogBus.w(tag(s), "[watchdog] ffmpeg encerrou antes de gravar nada (código " + fp.exitValue() + ")."); return false; }
            long[] st = currentSegment(outDir);
            if (st[0] >= 0) {
                s.segment = nameOfSegment(outDir, st[0]); s.segBytes = st[1];
                if (st[1] > 0) return true;
            }
            try { Thread.sleep(1000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        }
        LogBus.w(tag(s), "[watchdog] nenhum dado chegou em " + (timeout / 1000) + "s.");
        return false;
    }

    private void waitProcess(Session s, long ms) {
        Process fp = s.ff;
        if (fp == null) return;
        long end = System.currentTimeMillis() + ms;
        while (fp.isAlive() && System.currentTimeMillis() < end) {
            try { Thread.sleep(200); } catch (InterruptedException e) { break; }
        }
        if (fp.isAlive()) fp.destroy();
    }

    private void killPipeline(Session s) {
        try { HttpURLConnection c = s.conn; if (c != null) c.disconnect(); } catch (Exception ignored) { }
        try { Thread p = s.pumpThread; if (p != null) p.join(1500); } catch (Exception ignored) { }
        // pump closes ffmpeg stdin when the stream ends; wait for it to finalize the segment
        waitProcess(s, 10000);
        Process fp = s.ff;
        if (fp != null && fp.isAlive()) {
            fp.destroy();
            try { fp.waitFor(5, java.util.concurrent.TimeUnit.SECONDS); } catch (Exception ignored) { }
            if (fp.isAlive()) fp.destroyForcibly();
        }
        s.conn = null;
        s.pumpThread = null;
    }

    private String lastFfLine(Session s) {
        synchronized (s.ffLog) {
            String last = null, cause = null;
            for (int i = s.ffLog.size() - 1; i >= 0; i--) {
                String l = s.ffLog.get(i);
                if (l == null) continue;
                l = l.trim();
                if (l.isEmpty()) continue;
                if (last == null) { last = l; continue; }
                if (isGenericFfError(last) && isFfRootCause(l)) { cause = l; break; }
            }
            if (last == null) return "(sem mensagem de erro nos logs)";
            if (cause != null) return "ffmpeg: " + Fmt.truncate(cause, 150) + " → " + Fmt.truncate(last, 170);
            return "ffmpeg: " + Fmt.truncate(last, 220);
        }
    }

    private static boolean isGenericFfError(String l) {
        String s = l.toLowerCase();
        return s.contains("could not write header") || s.contains("error initializing output stream") || s.contains("conversion failed");
    }

    private static boolean isFfRootCause(String l) {
        String s = l.toLowerCase();
        if (s.contains("estimating the duration") || s.contains("codec frame size is not set")) return false;
        return s.contains("dimensions not set") || s.contains("could not find tag") || s.contains("unknown codec")
                || s.contains("codec not currently supported") || s.contains("not supported") || s.contains("unsupported")
                || s.contains("could not find codec parameters") || s.contains("error") || s.contains("invalid")
                || s.contains("no such file") || s.contains("permission denied") || s.contains("failed");
    }

    private void dumpFfLog(Session s) {
        List<String> copy;
        synchronized (s.ffLog) { copy = new ArrayList<>(s.ffLog); }
        if (copy.isEmpty()) { LogBus.i(tag(s), "  [ffmpeg] (vazio)"); return; }
        int from = Math.max(0, copy.size() - 10);
        LogBus.i(tag(s), "  [ffmpeg] últimas " + (copy.size() - from) + " linha(s):");
        for (int i = from; i < copy.size(); i++) LogBus.i(tag(s), "    " + Fmt.truncate(copy.get(i), 220));
    }

    // ------------------------------------------------------------------ watcher / upload

    private static class JournalState {
        Set<String> doneHashes = new HashSet<>();
        Set<String> doneNames = new HashSet<>();
    }

    private JournalState loadJournalState(String user) {
        JournalState st = new JournalState();
        JSONArray arr = CloudStore.loadJournal(user);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject r = arr.optJSONObject(i);
            if (r == null) continue;
            String h = r.optString("sha256", "");
            if (!h.isEmpty()) st.doneHashes.add(h);
            String n = r.optString("filename", "");
            if (!n.isEmpty()) st.doneNames.add(n);
        }
        return st;
    }

    private void watchAndUpload(Session s, File workRoot, List<MediaFire> accounts, GofileClient gofile, AtomicBoolean running) {
        JournalState journal = loadJournalState(s.user);
        Map<String, Long> sizes = new HashMap<>();
        Set<String> discarded = new HashSet<>();
        Map<String, Long> retryAfter = new HashMap<>();
        Set<String> finalized = new HashSet<>();
        int stable = Math.max(1, Config.getInt("tiktok_stable_seconds", 5));
        while (running.get()) {
            try { scanOnce(s, workRoot, accounts, gofile, journal, sizes, discarded, retryAfter, finalized, false); }
            catch (Throwable t) { LogBus.e(tag(s), "[UPLOAD] falha inesperada na varredura: " + Fmt.humanError(t)); }
            long end = System.currentTimeMillis() + stable * 1000L;
            while (running.get() && System.currentTimeMillis() < end) {
                try { Thread.sleep(250); } catch (InterruptedException e) { break; }
            }
        }
        try { Thread.sleep(1500); } catch (InterruptedException ignored) { }
        try { scanOnce(s, workRoot, accounts, gofile, journal, sizes, discarded, retryAfter, finalized, true); }
        catch (Throwable t) { LogBus.e(tag(s), "[UPLOAD] falha na varredura final: " + Fmt.humanError(t)); }
    }

    private void scanOnce(Session s, File workRoot, List<MediaFire> accounts, GofileClient gofile, JournalState journal,
                          Map<String, Long> sizes, Set<String> discarded, Map<String, Long> retryAfter, Set<String> finalized, boolean finalPass) {
        for (File d : attemptDirs(workRoot)) {
            boolean isActive = !finalPass && d.getAbsolutePath().equals(s.activeDir);
            File[] fs = d.listFiles();
            if (fs == null) continue;
            List<File> files = new ArrayList<>();
            for (File f : fs) {
                String n = f.getName();
                if (n.startsWith("seg_") && n.endsWith(".mp4")) files.add(f);
            }
            Collections.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
            int limit = (isActive && !files.isEmpty()) ? files.size() - 1 : files.size();
            for (int i = 0; i < limit; i++) {
                File f = files.get(i);
                String path = f.getAbsolutePath();
                if (discarded.contains(path)) continue;
                if (!f.exists() || f.length() == 0) continue;
                long cur = f.length();
                Long prev = sizes.get(path);
                sizes.put(path, cur);
                if (finalPass || (prev != null && prev == cur)) {
                    processReady(s, f, accounts, gofile, journal, discarded, retryAfter, finalized);
                    sizes.remove(path);
                }
            }
        }
    }

    private void processReady(Session s, File path, List<MediaFire> accounts, GofileClient gofile, JournalState journal,
                              Set<String> discarded, Map<String, Long> retryAfter, Set<String> finalized) {
        if (discarded.contains(path.getAbsolutePath()) || !path.exists() || path.length() == 0) return;
        long maxBytes = Math.max(16, Config.getInt("tiktok_max_part_mb", 480)) * 1024L * 1024L;
        List<File> parts = splitIfTooBig(s, path, maxBytes);
        for (File p : parts) handleOnePart(s, p, accounts, gofile, journal, discarded, retryAfter, finalized);
    }

    private List<File> splitIfTooBig(Session s, File path, long maxBytes) {
        List<File> out = new ArrayList<>();
        long size = path.length();
        if (size <= maxBytes) { out.add(path); return out; }
        LogBus.i(tag(s), "  Segmento " + path.getName() + " tem " + String.format(Locale.US, "%.1f", size / 1e6) + "MB, acima do limite — refatiando…");
        String base = path.getName();
        int dot = base.lastIndexOf('.');
        String stem = dot > 0 ? base.substring(0, dot) : base;
        String ext = dot > 0 ? base.substring(dot) : ".mp4";
        String pattern = new File(path.getParentFile(), stem + ".sub%03d" + ext).getAbsolutePath();
        Ffmpeg.MediaInfo mi = Ffmpeg.probe(path);
        double dur = mi.durationMs / 1000.0;
        if (dur <= 0) { out.add(path); return out; }
        int partSeconds = Math.max(15, (int) (dur * ((double) maxBytes / (double) size) * 0.92));
        Ffmpeg.Result r = Ffmpeg.run(new String[]{"-v", "error", "-y", "-i", path.getAbsolutePath(), "-map", "0:v:0", "-map", "0:a:0?", "-c", "copy",
                "-f", "segment", "-segment_time", String.valueOf(partSeconds), "-segment_format", "mp4",
                "-segment_format_options", "movflags=+frag_keyframe+empty_moov+default_base_moof",
                "-reset_timestamps", "1", pattern}, 15 * 60 * 1000L, null);
        if (!r.ok()) {
            LogBus.w(tag(s), "  não consegui refatiar " + path.getName() + ": " + Fmt.truncate(r.output, 200));
            out.add(path); return out;
        }
        File[] fs = path.getParentFile().listFiles();
        if (fs != null) for (File f : fs) {
            if (f.getName().startsWith(stem + ".sub") && f.isFile() && f.length() > 0) out.add(f);
        }
        Collections.sort(out, (a, b) -> a.getName().compareTo(b.getName()));
        if (out.isEmpty()) { LogBus.w(tag(s), "  refatiamento não gerou partes — mantendo original"); out.add(path); return out; }
        path.delete();
        return out;
    }

    private void handleOnePart(Session s, File part, List<MediaFire> accounts, GofileClient gofile, JournalState journal,
                               Set<String> discarded, Map<String, Long> retryAfter, Set<String> finalized) {
        String pkey = part.getAbsolutePath();
        if (discarded.contains(pkey)) return;
        if (!part.exists() || part.length() == 0) return;
        Long ra = retryAfter.get(pkey);
        if (ra != null && System.currentTimeMillis() < ra) return;

        if (!finalized.contains(pkey)) {
            File tmp = new File(part.getParentFile(), "fix_" + part.getName());
            if (Ffmpeg.finalizeMp4(part, tmp)) {
                if (part.delete()) {
                    if (!tmp.renameTo(part)) {
                        try { Storage.copy(tmp, part); tmp.delete(); }
                        catch (Exception e) { LogBus.w(tag(s), "falha ao finalizar " + part.getName() + ": " + Fmt.humanError(e)); }
                    }
                } else { tmp.delete(); }
                finalized.add(pkey);
            } else {
                if (tmp.exists()) tmp.delete();
            }
        }
        Ffmpeg.MediaInfo mi = Ffmpeg.probe(part);
        if (!mi.hasVideo) {
            LogBus.w(tag(s), "[DIAG] " + part.getName() + " reprovado na checagem (sem vídeo detectado). Preservado e encaminhado ao Gofile mesmo assim.");
        }
        String digest;
        try { digest = CloudStore.sha256(part); }
        catch (Exception e) { LogBus.w(tag(s), "não consegui calcular hash de " + part.getName() + ": " + Fmt.humanError(e)); return; }
        if (journal.doneHashes.contains(digest)) {
            LogBus.i(tag(s), "[duplicado] " + part.getName() + " já enviado antes — apagando cópia local.");
            part.delete(); discarded.add(pkey); return;
        }
        String filename, fileIdxName;
        synchronized (journal) {
            int idx;
            do {
                idx = CloudStore.nextIndex(s.user);
                filename = String.format(Locale.US, "%s_%04d.mp4", s.user, idx);
            } while (journal.doneNames.contains(filename));
        }
        long size = part.length();
        LogBus.i(tag(s), "[subindo] @" + s.user + " " + filename + " (" + String.format(Locale.US, "%.1f", size / 1e6) + "MB)…");
        JSONArray results = uploadEverywhere(s, part, filename, digest, accounts, gofile);
        if (results == null || results.length() == 0) {
            LogBus.e(tag(s), "[UPLOAD] [ERRO] " + filename + " não subiu em lugar nenhum — guardado, tenta em 2 min.");
            retryAfter.put(pkey, System.currentTimeMillis() + 120_000L);
            s.errors++;
            return;
        }
        try {
            JSONObject rec = new JSONObject();
            rec.put("filename", filename);
            rec.put("sha256", digest);
            rec.put("size", size);
            JSONObject main = results.optJSONObject(0);
            rec.put("provider", main.optString("provider"));
            rec.put("remote_id", main.optString("id"));
            rec.put("download_page", main.optString("link"));
            rec.put("copies", results);
            rec.put("ts", Fmt.iso());
            rec.put("user", s.user);
            CloudStore.appendJournal(s.user, rec);
            CloudStore.appendLink(s.user, filename, size, results);
        } catch (Exception e) {
            LogBus.w(tag(s), "não consegui registrar journal/links de " + filename + ": " + Fmt.humanError(e));
        }
        journal.doneHashes.add(digest);
        journal.doneNames.add(filename);
        retryAfter.remove(pkey);
        boolean keep = Config.getBool("tiktok_keep_local", false);
        if (keep) {
            try {
                File keepDir = new File(new File(Storage.publicDir("out_tiktok_dir", "TikTok"), "gravados"), "@" + s.user);
                if (!keepDir.exists()) keepDir.mkdirs();
                File dst = new File(keepDir, filename);
                if (!part.renameTo(dst)) { Storage.copy(part, dst); part.delete(); }
                Storage.scan(NexoApp.get(), dst);
            } catch (Exception e) {
                LogBus.w(tag(s), "não consegui manter cópia local de " + filename + ": " + Fmt.humanError(e));
            }
        } else {
            part.delete();
        }
        discarded.add(pkey);
        s.uploaded++;
        StringBuilder providers = new StringBuilder();
        for (int i = 0; i < results.length(); i++) {
            JSONObject rr = results.optJSONObject(i);
            if (rr == null) continue;
            if (providers.length() > 0) providers.append(" + ");
            providers.append(rr.optString("provider"));
        }
        LogBus.i(tag(s), "[UPLOAD] [OK] @" + s.user + " " + filename + " no " + providers + ".");
        try { File[] left = part.getParentFile().listFiles(); if (left != null && left.length == 0) part.getParentFile().delete(); } catch (Exception ignored) { }
    }

    private JSONObject tryUpload(Object client, String filename, File path, String username, String sha, int attempts) {
        for (int n = 1; n <= attempts; n++) {
            try {
                if (client instanceof GofileClient) return ((GofileClient) client).upload(path, filename, username, sha);
                if (client instanceof MediaFire) return ((MediaFire) client).upload(path, filename, username, sha);
            } catch (Exception e) {
                LogBus.w("TikTok", "[envio] @" + username + " " + filename + " tentativa " + n + "/" + attempts + " falhou: " + Fmt.humanError(e));
                if (n < attempts) { try { Thread.sleep(5000); } catch (InterruptedException ie) { break; } }
            }
        }
        return null;
    }

    private JSONArray uploadEverywhere(Session s, File path, String filename, String sha, List<MediaFire> accounts, GofileClient gofile) {
        JSONArray results = new JSONArray();
        int attempts = Math.max(1, Config.getInt("tiktok_upload_attempts", 2));
        boolean copyGofile = Config.getBool("tiktok_copy_gofile", true);
        boolean gofileFirst = copyGofile && gofile != null;
        if (copyGofile && gofile == null) {
            LogBus.w(tag(s), "[GOFILE] Cliente não configurado — usando MediaFire como destino principal para " + filename + ".");
        }
        if (gofileFirst) {
            // Gofile é o destino principal; MediaFire é cópia adicional.
            JSONObject gf = tryUpload(gofile, filename, path, s.user, sha, attempts);
            if (gf == null) {
                LogBus.e(tag(s), "[GOFILE] [ERRO] " + filename + ": upload não confirmado. Arquivo preservado para retry.");
                return results;
            }
            results.put(gf);
            addMediaFireCopy(s, path, filename, sha, accounts, attempts, results);
        } else {
            // Sem Gofile (ou modo alternativo): MediaFire primeiro; Gofile só se o MediaFire falhar.
            addMediaFireCopy(s, path, filename, sha, accounts, attempts, results);
            if (results.length() == 0) {
                if (gofile == null) {
                    LogBus.e(tag(s), "[UPLOAD] [ERRO] " + filename + ": nenhum destino conseguiu enviar (MediaFire falhou/vazio e Gofile não configurado).");
                    return results;
                }
                JSONObject gf = tryUpload(gofile, filename, path, s.user, sha, attempts);
                if (gf == null) {
                    LogBus.e(tag(s), "[GOFILE] [ERRO] " + filename + ": upload não confirmado. Arquivo preservado para retry.");
                    return results;
                }
                results.put(gf);
            }
        }
        return results;
    }

    private void addMediaFireCopy(Session s, File path, String filename, String sha, List<MediaFire> accounts, int attempts, JSONArray results) {
        long size = path.length();
        long margin = Math.max(0, Config.getInt("tiktok_mediafire_margin_mb", 20)) * 1024L * 1024L;
        for (MediaFire account : accounts) {
            String email = account.accountEmail();
            boolean full = false;
            try { full = account.freeBytes() < size + margin; }
            catch (Exception e) { LogBus.w(tag(s), "[MEDIAFIRE] " + email + " indisponível: " + Fmt.humanError(e)); continue; }
            if (full) { LogBus.i(tag(s), "[MEDIAFIRE] " + email + " está cheia — passando pra próxima."); continue; }
            JSONObject done = tryUpload(account, filename, path, s.user, sha, attempts);
            if (done != null) {
                results.put(done);
                uploadCover(account, path, filename, s.user);
                break;
            }
        }
    }

    private String emailLabel(MediaFire a) { return a.accountEmail(); }

    private void uploadCover(MediaFire account, File video, String filename, String username) {
        File jpg = null;
        try {
            String base = filename;
            int dot = base.lastIndexOf('.');
            if (dot > 0) base = base.substring(0, dot);
            String name = base + ".jpg";
            jpg = new File(Storage.tempDir("tiktok_cover"), name + "_" + System.nanoTime() + ".jpg");
            if (!Images.makeCoverJpg(video, jpg, 360)) return;
            String sha = CloudStore.sha256(jpg);
            // mantém o nome final correto no upload
            File named = new File(jpg.getParentFile(), name + "." + System.nanoTime() + ".up");
            if (!jpg.renameTo(named)) named = jpg;
            account.upload(named, name, username, sha);
            if (named != jpg) named.delete();
        } catch (Exception e) {
            LogBus.w("TikTok", "[capa] @" + username + " " + filename + ": não enviada (" + Fmt.humanError(e) + ")");
        } finally {
            try { if (jpg != null && jpg.exists()) jpg.delete(); } catch (Exception ignored) { }
        }
    }

    // ------------------------------------------------------------------ downloads / diagnostics

    public JSONArray history(String rawUser, int limit) {
        String user = Fmt.cleanUser(rawUser);
        JSONArray all = CloudStore.loadJournal(user);
        JSONArray out = new JSONArray();
        int start = Math.max(0, all.length() - limit);
        for (int i = all.length() - 1; i >= start; i--) {
            JSONObject r = all.optJSONObject(i);
            if (r != null) out.put(r);
        }
        return out;
    }

    public void downloadSent(String rawUser) {
        final String user = Fmt.cleanUser(rawUser);
        if (user.isEmpty()) return;
        Tasks.launch("Baixar enviados @" + user, () -> {
            LogBus.i("TikTok", "[DOWNLOAD] @" + user + ": preparando download dos vídeos enviados…");
            JSONArray journal = CloudStore.loadJournal(user);
            if (journal.length() == 0) { LogBus.w("TikTok", "Nada enviado ainda para @" + user + "."); return; }
            File dest = new File(new File(Storage.publicDir("out_tiktok_dir", "TikTok"), "baixados"), "@" + user);
            if (!dest.exists()) dest.mkdirs();
            Map<String, MediaFire> accounts = new HashMap<>();
            for (MediaFire m : buildAccounts()) accounts.put(emailLabel(m), m);
            List<String[]> manual = new ArrayList<>();
            int okCount = 0;
            for (int i = 0; i < journal.length(); i++) {
                JSONObject rec = journal.optJSONObject(i);
                if (rec == null) continue;
                String name = rec.optString("filename", "");
                if (name.isEmpty()) continue;
                File out = new File(dest, name);
                if (out.exists() && out.length() > 0) continue;
                JSONArray copies = rec.optJSONArray("copies");
                if (copies == null) {
                    copies = new JSONArray();
                    try {
                        JSONObject c = new JSONObject();
                        c.put("provider", rec.optString("provider"));
                        c.put("id", rec.optString("remote_id"));
                        c.put("link", rec.optString("download_page"));
                        copies.put(c);
                    } catch (Exception ignored) { }
                }
                boolean ok = false;
                for (int k = 0; k < copies.length(); k++) {
                    JSONObject c = copies.optJSONObject(k);
                    if (c == null) continue;
                    if (!"mediafire".equals(c.optString("provider"))) continue;
                    MediaFire acc = accounts.get(c.optString("account"));
                    if (acc == null) continue;
                    File tmp = new File(dest, name + ".parte");
                    try {
                        String url = acc.directLink(c.optString("id"));
                        Net.download(url, null, tmp, false, 30000, 120000, 65536, 0,
                                (done, total) -> { }, () -> false);
                        if (tmp.exists() && tmp.length() > 0) {
                            if (out.exists()) out.delete();
                            if (tmp.renameTo(out)) {
                                ok = true;
                                Storage.scan(NexoApp.get(), out);
                                okCount++;
                                LogBus.i("TikTok", "  baixado @" + user + "/" + name);
                                break;
                            }
                        }
                    } catch (Exception e) {
                        LogBus.w("TikTok", "  " + name + ": o MediaFire não liberou download direto (" + Fmt.humanError(e) + ")");
                        try { if (tmp.exists()) tmp.delete(); } catch (Exception ignored) { }
                    }
                }
                if (!ok) {
                    for (int k = 0; k < copies.length(); k++) {
                        JSONObject c = copies.optJSONObject(k);
                        if (c == null) continue;
                        String link = c.optString("link", "");
                        if (!link.isEmpty()) manual.add(new String[]{name, link});
                    }
                }
            }
            if (!manual.isEmpty()) {
                try {
                    StringBuilder html = new StringBuilder("<!doctype html><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width\"><title>Links @" + user + "</title><body style=\"background:#0b0b0c;color:#eee;font-family:sans-serif;padding:16px\"><h3>@" + user + " — links para baixar manualmente</h3>");
                    for (String[] m : manual) html.append("<p><a style=\"color:#ff8a65\" href=\"").append(m[1]).append("\">").append(m[0]).append("</a></p>");
                    html.append("</body>");
                    File page = new File(dest, "baixar.html");
                    Storage.writeText(page, html.toString());
                    Storage.scan(NexoApp.get(), page);
                    LogBus.i("TikTok", manual.size() + " link(s) pra baixar tocando um por um: " + page.getAbsolutePath());
                } catch (Exception e) {
                    LogBus.w("TikTok", "não consegui criar baixar.html: " + Fmt.humanError(e));
                }
            }
            LogBus.i("TikTok", "[DOWNLOAD] @" + user + ": " + okCount + " baixado(s) do MediaFire • pasta: " + dest.getAbsolutePath());
        });
    }

    public void testAccounts() {
        Tasks.launch("Testar contas", () -> {
            LogBus.i("TikTok", "[TESTE] verificando contas do MediaFire…");
            List<MediaFire> accounts = buildAccounts();
            if (accounts.isEmpty()) LogBus.w("TikTok", "  nenhuma conta MediaFire configurada.");
            for (MediaFire m : accounts) {
                try {
                    long free = m.freeBytes();
                    LogBus.i("TikTok", "  OK   " + emailLabel(m) + ": " + String.format(Locale.US, "%.2f", free / 1e9) + " GB livres");
                } catch (Exception e) {
                    LogBus.e("TikTok", "  ERRO " + emailLabel(m) + ": " + Fmt.humanError(e));
                }
            }
            String gt = Config.getString("tiktok_gofile_token", "").trim();
            if (!gt.isEmpty()) {
                try {
                    JSONObject info = new GofileClient(gt).accountInfo();
                    LogBus.i("TikTok", "[TESTE] Gofile OK — conta " + info.optString("email", info.optString("id", "válida")));
                } catch (Exception e) {
                    LogBus.e("TikTok", "[TESTE] Gofile ERRO: " + Fmt.humanError(e));
                }
            } else LogBus.w("TikTok", "[TESTE] token do Gofile vazio.");
            LogBus.i("TikTok", "[TESTE] cookies TikTok: " + (TikTokApi.hasSessionCookie() ? "sessionid presente" : "sem sessionid (pode funcionar mesmo assim)"));
        });
    }
}
