package be.materiale.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    // The app page is downloaded from the public repo at start, so changes arrive without a new APK.
    private static final String UPDATE_URL =
            "https://raw.githubusercontent.com/luchianul/materiale-electrice/main/app/src/main/assets/index.html";
    // Same base as the bundled page: keeps the same storage (saved projects) whichever copy is shown.
    private static final String BASE_URL = "file:///android_asset/index.html";
    private static final long CHECK_EVERY_MS = 15 * 60 * 1000;

    private WebView web;
    private SharedPreferences prefs;
    private File downloaded;
    private volatile boolean checking = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.parseColor("#1f2937"));
        prefs = getSharedPreferences("update", MODE_PRIVATE);
        downloaded = new File(new File(getFilesDir(), "web"), "index.html");

        // A newly installed APK carries a fresh page: drop the older downloaded copy.
        int vc = appVersionCode();
        if (prefs.getInt("apkVersion", -1) != vc) {
            downloaded.delete();
            prefs.edit().putInt("apkVersion", vc).remove("etag").putLong("lastCheck", 0).apply();
        }

        web = new WebView(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new Bridge(), "AndroidApp");
        setContentView(web);
        loadPage();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (System.currentTimeMillis() - prefs.getLong("lastCheck", 0) > CHECK_EVERY_MS) checkForUpdate();
    }

    @SuppressWarnings("deprecation")
    private int appVersionCode() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionCode; }
        catch (Exception e) { return 0; }
    }

    private void loadPage() {
        String html = downloaded.exists() ? readFile(downloaded) : null;
        if (html != null && looksValid(html)) {
            web.loadDataWithBaseURL(BASE_URL, html, "text/html", "utf-8", null);
        } else {
            web.loadUrl(BASE_URL);
        }
    }

    private String currentHtml() {
        if (downloaded.exists()) { String h = readFile(downloaded); if (h != null) return h; }
        try (InputStream in = getAssets().open("index.html")) { return new String(readAll(in), StandardCharsets.UTF_8); }
        catch (Exception e) { return ""; }
    }

    private static boolean looksValid(String html) {
        return html.length() > 10000 && html.contains("<!DOCTYPE html") && html.contains("</html>") && html.contains("function render(");
    }

    private void checkForUpdate() {
        if (checking) return;
        checking = true;
        new Thread(() -> {
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(UPDATE_URL).openConnection();
                c.setConnectTimeout(6000);
                c.setReadTimeout(10000);
                c.setUseCaches(false);
                String etag = prefs.getString("etag", null);
                if (etag != null) c.setRequestProperty("If-None-Match", etag);
                int code = c.getResponseCode();
                prefs.edit().putLong("lastCheck", System.currentTimeMillis()).apply();
                if (code == 200) {
                    String html;
                    try (InputStream in = c.getInputStream()) { html = new String(readAll(in), StandardCharsets.UTF_8); }
                    String newTag = c.getHeaderField("ETag");
                    if (looksValid(html) && !html.equals(currentHtml())) {
                        File dir = downloaded.getParentFile();
                        dir.mkdirs();
                        File tmp = new File(dir, "index.tmp");
                        try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(html.getBytes(StandardCharsets.UTF_8)); }
                        if (tmp.renameTo(downloaded)) {
                            if (newTag != null) prefs.edit().putString("etag", newTag).apply();
                            runOnUiThread(() -> {
                                loadPage();
                                Toast.makeText(this, "✓ Aplicația a fost actualizată / Application mise à jour", Toast.LENGTH_LONG).show();
                            });
                        }
                    } else if (newTag != null) {
                        prefs.edit().putString("etag", newTag).apply();
                    }
                }
                c.disconnect();
            } catch (Exception ignored) {
                // offline: keep the copy we have
            } finally {
                checking = false;
            }
        }).start();
    }

    private static String readFile(File f) {
        try (InputStream in = new FileInputStream(f)) { return new String(readAll(in), StandardCharsets.UTF_8); }
        catch (Exception e) { return null; }
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return b.toByteArray();
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.appBack ? window.appBack() : false", value -> {
            if (!"true".equals(value)) MainActivity.super.onBackPressed();
        });
    }

    private class Bridge {
        @JavascriptInterface
        public boolean savePdf(String base64, String name) {
            try {
                byte[] data = Base64.decode(base64, Base64.DEFAULT);
                if (Build.VERSION.SDK_INT >= 29) {
                    try {
                        ContentValues v = new ContentValues();
                        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
                        v.put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf");
                        v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                        Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                        if (u != null) try (OutputStream o = getContentResolver().openOutputStream(u)) { o.write(data); }
                    } catch (Exception ignored) { }
                }
                File dir = new File(getCacheDir(), "pdf");
                dir.mkdirs();
                File f = new File(dir, name);
                try (FileOutputStream o = new FileOutputStream(f)) { o.write(data); }
                Uri uri = androidx.core.content.FileProvider.getUriForFile(MainActivity.this, "be.materiale.app.files", f);
                Intent share = new Intent(Intent.ACTION_SEND);
                share.setType("application/pdf");
                share.putExtra(Intent.EXTRA_STREAM, uri);
                share.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                runOnUiThread(() -> startActivity(Intent.createChooser(share, name)));
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        @JavascriptInterface
        public void copyText(String text) {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("lista", text));
        }

        @JavascriptInterface
        public void checkUpdate() { prefs.edit().putLong("lastCheck", 0).apply(); checkForUpdate(); }
    }
}
