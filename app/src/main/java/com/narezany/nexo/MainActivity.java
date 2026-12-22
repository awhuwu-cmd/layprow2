package com.narezany.nexo;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import org.json.JSONArray;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final int REQ_PICK = 4101;
    private static final int REQ_PERM = 4102;
    private static final int REQ_NOTIF = 4103;

    private WebView web;
    private Bridge bridge;
    private volatile boolean pageReady = false;
    private long lastBack = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        try { getWindow().setStatusBarColor(Color.parseColor("#050506")); } catch (Exception ignored) { }
        try { getWindow().setNavigationBarColor(Color.parseColor("#050506")); } catch (Exception ignored) { }

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.parseColor("#050506"));
        web = new WebView(this);
        web.setBackgroundColor(Color.parseColor("#050506"));
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setTextZoom(100);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setDefaultTextEncodingName("utf-8");
        if (Build.VERSION.SDK_INT >= 26) s.setSafeBrowsingEnabled(false);

        bridge = new Bridge(this);
        web.addJavascriptInterface(bridge, "Nexo");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String url = request.getUrl() == null ? "" : request.getUrl().toString();
                if (url.startsWith("file:///android_asset/")) return false;
                if (url.startsWith("http://") || url.startsWith("https://") || url.startsWith("mailto:")) {
                    openUrl(url);
                    return true;
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                pageReady = true;
                dispatchPermission();
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage cm) {
                try {
                    if (cm != null && cm.message() != null) {
                        if (cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                            LogBus.e("JS", cm.message() + " (" + cm.lineNumber() + ")");
                        } else if (cm.messageLevel() == ConsoleMessage.MessageLevel.WARNING) {
                            LogBus.w("JS", cm.message() + " (" + cm.lineNumber() + ")");
                        }
                    }
                } catch (Exception ignored) { }
                return true;
            }
        });
        root.addView(web, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);
        web.loadUrl("file:///android_asset/index.html");

        applyKeepAwake();
        askNotificationPermission();
        Storage.refreshPermission();
    }

    private void askNotificationPermission() {
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF);
                }
            }
        } catch (Exception ignored) { }
    }

    public void applyKeepAwake() {
        runOnUiThread(() -> {
            try {
                boolean keep = Config.getBool("keep_awake", true);
                if (keep) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            } catch (Exception ignored) { }
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        try {
            Storage.refreshPermission();
            applyKeepAwake();
            dispatchPermission();
        } catch (Exception ignored) { }
    }

    private void dispatchPermission() {
        if (!pageReady || web == null) return;
        final boolean all = Storage.hasAllFiles();
        runOnUiThread(() -> {
            try {
                web.evaluateJavascript("window.__onPermission && window.__onPermission(" + all + ")", null);
            } catch (Exception ignored) { }
        });
    }

    @Override
    public void onBackPressed() {
        if (web == null) { super.onBackPressed(); return; }
        web.evaluateJavascript("(window.__onBackPressed ? window.__onBackPressed() : false)", value -> {
            if ("true".equals(value)) return;
            long now = System.currentTimeMillis();
            if (now - lastBack < 2200) {
                finish();
            } else {
                lastBack = now;
                toast("Toque voltar de novo para sair");
            }
        });
    }

    // ------------------------------------------------------------------ file picker

    public void pickImages(int max) {
        runOnUiThread(() -> {
            try {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("image/*");
                i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, max > 1);
                startActivityForResult(i, REQ_PICK);
            } catch (Exception e) {
                LogBus.w("UI", "não consegui abrir o seletor de imagens: " + Fmt.humanError(e));
                toast("Seletor de arquivos indisponível");
            }
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK || resultCode != RESULT_OK || data == null) return;
        final List<Uri> uris = new ArrayList<>();
        try {
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) uris.add(u);
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
        } catch (Exception ignored) { }
        if (uris.isEmpty()) return;
        new Thread(() -> {
            JSONArray paths = new JSONArray();
            File dir = Storage.tempDir("picked");
            ContentResolver cr = getContentResolver();
            int idx = 0;
            for (Uri u : uris) {
                idx++;
                try {
                    String mime = cr.getType(u);
                    String ext = "jpg";
                    if (mime != null) {
                        if (mime.contains("png")) ext = "png";
                        else if (mime.contains("webp")) ext = "webp";
                        else if (mime.contains("gif")) ext = "gif";
                        else if (mime.contains("jpeg") || mime.contains("jpg")) ext = "jpg";
                    }
                    File out = new File(dir, "ref_" + Fmt.stamp() + "_" + idx + "_" + (System.nanoTime() % 100000) + "." + ext);
                    try (InputStream in = cr.openInputStream(u); OutputStream os = new FileOutputStream(out)) {
                        if (in == null) throw new Exception("stream vazio");
                        byte[] buf = new byte[65536];
                        int n;
                        while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
                    }
                    if (out.length() > 0) paths.put(out.getAbsolutePath());
                } catch (Exception e) {
                    LogBus.w("Imagens", "não consegui copiar a imagem selecionada: " + Fmt.humanError(e));
                }
            }
            LogBus.i("Imagens", paths.length() + " imagem(ns) adicionada(s) como referência.");
            final String js = "(window.__onFilesPicked && window.__onFilesPicked(" + paths.toString() + "))";
            runOnUiThread(() -> {
                try { if (web != null) web.evaluateJavascript(js, null); } catch (Exception ignored) { }
            });
        }, "nexo-picker").start();
    }

    // ------------------------------------------------------------------ intents / util

    public void openStorageSettings() {
        runOnUiThread(() -> {
            try {
                if (Build.VERSION.SDK_INT >= 30) {
                    Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + getPackageName()));
                    try {
                        startActivity(i);
                    } catch (Exception e) {
                        startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    }
                } else {
                    requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE, android.Manifest.permission.READ_EXTERNAL_STORAGE}, REQ_PERM);
                }
            } catch (Exception e) {
                toast("Não consegui abrir as configurações de armazenamento");
                LogBus.w("UI", "openStorageSettings: " + Fmt.humanError(e));
            }
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        Storage.refreshPermission();
        dispatchPermission();
    }

    public void openFile(String path) {
        if (path == null || path.trim().isEmpty()) return;
        runOnUiThread(() -> {
            try {
                File f = new File(path);
                if (!f.exists()) {
                    toast("Arquivo não encontrado");
                    return;
                }
                Uri uri = new Uri.Builder().scheme("content").authority("com.narezany.nexo.files")
                        .appendPath("open").appendQueryParameter("p", f.getAbsolutePath()).build();
                Intent i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(uri, NexoProvider.guessMime(path));
                i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                try { i.setClipData(ClipData.newRawUri("nexo", uri)); } catch (Exception ignored) { }
                startActivity(i);
            } catch (Exception e) {
                toast("Nenhum app instalado para abrir este arquivo");
                LogBus.w("UI", "openFile: " + Fmt.humanError(e));
            }
        });
    }

    public void openUrl(String url) {
        if (url == null || url.trim().isEmpty()) return;
        runOnUiThread(() -> {
            try {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url.trim()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception e) {
                toast("Não consegui abrir o link");
            }
        });
    }

    public void shareText(String text) {
        runOnUiThread(() -> {
            try {
                Intent i = new Intent(Intent.ACTION_SEND);
                i.setType("text/plain");
                i.putExtra(Intent.EXTRA_TEXT, text == null ? "" : text);
                startActivity(Intent.createChooser(i, "Compartilhar"));
            } catch (Exception ignored) { }
        });
    }

    public void copyText(String text, String label) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText(label == null || label.isEmpty() ? "NEXO" : label, text == null ? "" : text));
                toast("Copiado");
            }
        } catch (Exception e) {
            LogBus.w("UI", "copyText: " + Fmt.humanError(e));
        }
    }

    public void toast(String msg) {
        runOnUiThread(() -> {
            try { Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show(); } catch (Exception ignored) { }
        });
    }

    @Override
    protected void onDestroy() {
        try {
            if (web != null) {
                web.removeJavascriptInterface("Nexo");
                web.loadUrl("about:blank");
                web.destroy();
            }
        } catch (Exception ignored) { }
        super.onDestroy();
    }
}
