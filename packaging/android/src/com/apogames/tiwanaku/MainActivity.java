package com.apogames.tiwanaku;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Runs the unchanged desktop game: the bundled Java runtime starts tiwanaku.jar on the
 * loopback interface and a fullscreen landscape WebView shows its web interface.
 */
public final class MainActivity extends Activity {
    private static final String TAG = "Tiwanaku";
    /** Fixed so the WebView origin, and therefore its localStorage, stays the same across launches. */
    private static final int PORT = 47917;
    private static final String ORIGIN = "http://127.0.0.1:" + PORT;
    private static final int FILE_CHOOSER = 1;
    private static final long START_TIMEOUT_MS = 300_000;

    /** Static so that an activity recreation keeps talking to the same server process. */
    private static Process server;

    private FrameLayout root;
    private WebView web;
    private ScrollView statusScroll;
    private TextView status;
    private View customView;
    private WebChromeClient.CustomViewCallback customViewCallback;
    private ValueCallback<Uri[]> fileCallback;
    private volatile boolean starting;
    private boolean loaded;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getWindow().getAttributes().layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);

        web = new WebView(this);
        configureWebView();
        web.setVisibility(View.INVISIBLE);
        root.addView(web, matchParent());

        status = new TextView(this);
        status.setTextColor(Color.rgb(230, 222, 200));
        status.setTextSize(16);
        int padding = (int) (32 * getResources().getDisplayMetrics().density);
        status.setPadding(padding, padding, padding, padding);
        status.setText("Tiwanaku\n\nDémarrage…");
        statusScroll = new ScrollView(this);
        statusScroll.addView(status);
        root.addView(statusScroll, matchParent());

        setContentView(root);
        hideSystemUi();
    }

    @Override
    protected void onResume() {
        super.onResume();
        hideSystemUi();
        web.onResume();
        ensureServer();
    }

    @Override
    protected void onPause() {
        web.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (isFinishing() && server != null) {
            server.destroy();
            server = null;
        }
        root.removeView(web);
        web.destroy();
        super.onDestroy();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemUi();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (customView != null) {
            customViewCallback.onCustomViewHidden();
        } else if (web.getVisibility() == View.VISIBLE && web.canGoBack()) {
            web.goBack();
        } else {
            // Keeps the server warm instead of paying the Java start-up again.
            moveTaskToBack(true);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FILE_CHOOSER && fileCallback != null) {
            fileCallback.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data));
            fileCallback = null;
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @SuppressWarnings("deprecation")
    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    private static FrameLayout.LayoutParams matchParent() {
        return new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    // ---------------------------------------------------------------- WebView

    private void configureWebView() {
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setTextZoom(100);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        web.setBackgroundColor(Color.BLACK);
        web.addJavascriptInterface(new DownloadBridge(), "TiwanakuAndroid");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                String host = url.getHost();
                if ("127.0.0.1".equals(host) || "localhost".equals(host)) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, url));
                } catch (ActivityNotFoundException ignored) {
                    // No browser installed: the link is simply ignored.
                }
                return true;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) ensureServer();
            }

            @Override
            public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
                Log.w(TAG, "WebView renderer gone, recreating the activity");
                root.removeView(web);
                web.destroy();
                web = new WebView(MainActivity.this);
                configureWebView();
                root.addView(web, 0, matchParent());
                web.loadUrl(ORIGIN + "/");
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    startActivityForResult(params.createIntent(), FILE_CHOOSER);
                    return true;
                } catch (ActivityNotFoundException missing) {
                    fileCallback = null;
                    return false;
                }
            }

            /** Element fullscreen (the board's "Fullscreen" button). */
            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = view;
                customViewCallback = callback;
                root.addView(view, matchParent());
                hideSystemUi();
            }

            @Override
            public void onHideCustomView() {
                if (customView == null) return;
                root.removeView(customView);
                customView = null;
                customViewCallback = null;
                hideSystemUi();
            }
        });
    }

    /** blob: downloads do not work in a WebView, so the web app hands files over to this bridge. */
    private final class DownloadBridge {
        @JavascriptInterface
        public String saveDownload(String filename, String type, String base64) {
            try {
                String name = saveToDownloads(filename, type, Base64.decode(base64, Base64.DEFAULT));
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "Enregistré dans Téléchargements : " + name, Toast.LENGTH_LONG).show());
                return "";
            } catch (Exception failure) {
                Log.e(TAG, "Download failed", failure);
                return String.valueOf(failure.getMessage());
            }
        }
    }

    private String saveToDownloads(String filename, String type, byte[] bytes) throws IOException {
        String name = filename.replaceAll("[\\\\/:*?\"<>|]", "_");
        ContentResolver resolver = getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, type == null || type.isEmpty() ? "application/octet-stream" : type);
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("MediaStore refused " + name);
        try (OutputStream out = resolver.openOutputStream(uri)) {
            if (out == null) throw new IOException("Cannot write " + name);
            out.write(bytes);
        } catch (IOException failure) {
            resolver.delete(uri, null, null);
            throw failure;
        }
        values.clear();
        values.put(MediaStore.MediaColumns.IS_PENDING, 0);
        resolver.update(uri, values, null, null);
        return name;
    }

    // ---------------------------------------------------------------- Java server

    /** Starts (or restarts) the server when it does not answer, then shows the game. Idempotent. */
    private void ensureServer() {
        if (starting) return;
        starting = true;
        new Thread(() -> {
            try {
                boolean restarted = false;
                if (!ping()) {
                    restarted = true;
                    startServer();
                    waitUntilReady();
                }
                boolean reload = restarted;
                runOnUiThread(() -> showGame(reload));
            } catch (Exception failure) {
                Log.e(TAG, "Server start failed", failure);
                runOnUiThread(() -> showFailure(failure));
            } finally {
                starting = false;
            }
        }, "tiwanaku-start").start();
    }

    private void showGame(boolean reload) {
        if (!loaded) {
            web.loadUrl(ORIGIN + "/");
            loaded = true;
        } else if (reload) {
            web.reload();
        }
        statusScroll.setVisibility(View.GONE);
        web.setVisibility(View.VISIBLE);
    }

    private void setStatus(String text) {
        runOnUiThread(() -> {
            web.setVisibility(View.INVISIBLE);
            statusScroll.setVisibility(View.VISIBLE);
            status.setText(text);
            status.setOnClickListener(null);
        });
    }

    private static boolean ping() {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(ORIGIN + "/api/v1/bootstrap").openConnection();
            connection.setConnectTimeout(1000);
            connection.setReadTimeout(2000);
            if (connection.getResponseCode() != 200) return false;
            try (InputStream in = connection.getInputStream()) {
                return new String(readAll(in), StandardCharsets.UTF_8).contains("processInstanceId");
            }
        } catch (IOException notReady) {
            return false;
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private void startServer() throws IOException {
        if (server != null && server.isAlive()) return;
        File runtime = prepareRuntime();
        File data = new File(getFilesDir(), "data");
        File tmp = new File(getCacheDir(), "java-tmp");
        if (!data.isDirectory() && !data.mkdirs()) throw new IOException("Cannot create " + data);
        if (!tmp.isDirectory() && !tmp.mkdirs()) throw new IOException("Cannot create " + tmp);

        String java = getApplicationInfo().nativeLibraryDir + "/libtiwanaku_java.so";
        List<String> command = new ArrayList<>();
        command.add(java);
        command.add("-Xmx512m");
        command.add("-XX:+UseSerialGC");
        command.add("-XX:-UsePerfData");
        command.add("-Djava.io.tmpdir=" + tmp.getAbsolutePath());
        command.add("-Duser.home=" + getFilesDir().getAbsolutePath());
        command.add("-Duser.timezone=" + TimeZone.getDefault().getID());
        command.add("-Dfile.encoding=UTF-8");
        command.add("-Djava.awt.headless=true");
        command.add("-jar");
        command.add(new File(runtime, "tiwanaku.jar").getAbsolutePath());

        ProcessBuilder builder = new ProcessBuilder(command).directory(getFilesDir());
        Map<String, String> env = builder.environment();
        env.remove("JAVA_TOOL_OPTIONS");
        env.remove("_JAVA_OPTIONS");
        // libjvm's directory first: the launcher then skips its LD_LIBRARY_PATH re-exec.
        env.put("LD_LIBRARY_PATH", runtime + "/lib/server:" + runtime + "/lib:"
                + getApplicationInfo().nativeLibraryDir);
        env.put("JAVA_HOME", runtime.getAbsolutePath());
        env.put("HOME", getFilesDir().getAbsolutePath());
        env.put("TMPDIR", tmp.getAbsolutePath());
        env.put("TIWANAKU_DATA_DIR", data.getAbsolutePath());
        env.put("TIWANAKU_PORT", String.valueOf(PORT));

        File log = logFile();
        if (log.length() > 2_000_000 && !log.delete()) Log.w(TAG, "Cannot rotate " + log);
        try (OutputStream out = new FileOutputStream(log, true)) {
            out.write(("\n===== " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date())
                    + " | Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ") | "
                    + Build.MANUFACTURER + " " + Build.MODEL + " | " + String.join(",", Build.SUPPORTED_ABIS)
                    + "\n" + String.join(" ", command) + "\n").getBytes(StandardCharsets.UTF_8));
        }
        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(log));
        setStatus("Tiwanaku\n\nDémarrage du moteur de jeu…");
        server = builder.start();
    }

    private void waitUntilReady() throws IOException, InterruptedException {
        long start = System.currentTimeMillis();
        long lastStatus = 0;
        while (System.currentTimeMillis() - start < START_TIMEOUT_MS) {
            if (ping()) return;
            Process process = server;
            if (process == null || !process.isAlive()) {
                throw new IOException("Le moteur Java s'est arrêté (code "
                        + (process == null ? "?" : process.exitValue()) + ").");
            }
            long now = System.currentTimeMillis();
            if (now - lastStatus > 1000) {
                lastStatus = now;
                setStatus("Tiwanaku\n\nDémarrage du moteur de jeu… " + (now - start) / 1000 + " s\n"
                        + "(le premier lancement est plus long)\n\n" + tail(logFile(), 6));
            }
            Thread.sleep(400);
        }
        throw new IOException("Le moteur Java n'a pas répondu en " + START_TIMEOUT_MS / 1000 + " s.");
    }

    private void showFailure(Exception failure) {
        String log = tail(logFile(), 80);
        String saved;
        try {
            saved = "Journal copié dans Téléchargements : " + saveToDownloads(
                    "tiwanaku-journal-" + System.currentTimeMillis() + ".txt", "text/plain",
                    (failure + "\n\n" + readText(logFile())).getBytes(StandardCharsets.UTF_8));
        } catch (Exception copyFailure) {
            saved = "Impossible de copier le journal : " + copyFailure.getMessage();
        }
        web.setVisibility(View.INVISIBLE);
        statusScroll.setVisibility(View.VISIBLE);
        status.setText("Le jeu n'a pas pu démarrer.\n" + failure.getMessage() + "\n\n" + saved
                + "\nTouchez l'écran pour réessayer.\n\n----- journal -----\n" + log);
        status.setOnClickListener(view -> ensureServer());
    }

    private File logFile() {
        return new File(getFilesDir(), "server.log");
    }

    // ---------------------------------------------------------------- Runtime extraction

    /** Extracts assets/runtime.zip once per installed APK version into files/runtime. */
    private File prepareRuntime() throws IOException {
        File runtime = new File(getFilesDir(), "runtime");
        File stamp = new File(runtime, ".stamp");
        String wanted;
        try {
            wanted = String.valueOf(getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime);
        } catch (Exception impossible) {
            throw new IOException(impossible);
        }
        if (stamp.isFile() && wanted.equals(readText(stamp))) return runtime;

        setStatus("Tiwanaku\n\nInstallation du moteur de jeu (premier lancement)…");
        File staging = new File(getFilesDir(), "runtime.tmp");
        deleteRecursively(staging);
        String base = staging.getCanonicalPath() + File.separator;
        byte[] buffer = new byte[1 << 16];
        try (ZipInputStream zip = new ZipInputStream(getAssets().open("runtime.zip"))) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                File target = new File(staging, entry.getName());
                if (!target.getCanonicalPath().startsWith(base)) throw new IOException("Bad entry " + entry.getName());
                if (entry.isDirectory()) {
                    if (!target.isDirectory() && !target.mkdirs()) throw new IOException("Cannot create " + target);
                    continue;
                }
                File parent = target.getParentFile();
                if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create " + parent);
                try (OutputStream out = new FileOutputStream(target)) {
                    for (int read; (read = zip.read(buffer)) > 0; ) out.write(buffer, 0, read);
                }
            }
        }
        try (OutputStream out = new FileOutputStream(new File(staging, ".stamp"))) {
            out.write(wanted.getBytes(StandardCharsets.UTF_8));
        }
        deleteRecursively(runtime);
        if (!staging.renameTo(runtime)) throw new IOException("Cannot rename " + staging + " to " + runtime);
        return runtime;
    }

    private static void deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        if (file.exists() && !file.delete()) Log.w(TAG, "Cannot delete " + file);
    }

    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int read; (read = in.read(buffer)) > 0; ) out.write(buffer, 0, read);
        return out.toByteArray();
    }

    private static String readText(File file) {
        try (InputStream in = new FileInputStream(file)) {
            return new String(readAll(in), StandardCharsets.UTF_8);
        } catch (IOException missing) {
            return "";
        }
    }

    private static String tail(File file, int lines) {
        ArrayDeque<String> last = new ArrayDeque<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            for (String line; (line = reader.readLine()) != null; ) {
                if (last.size() == lines) last.removeFirst();
                last.addLast(line);
            }
        } catch (IOException missing) {
            return "";
        }
        return String.join("\n", last);
    }
}
