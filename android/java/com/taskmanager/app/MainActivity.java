package com.taskmanager.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.InputType;
import android.util.Base64;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 任务管理系统 Android 客户端：原生 WebView 直接加载服务器页面，
 * 与手机端网页版保持完全一致的界面与交互。
 */
public class MainActivity extends Activity {

    private static final String PREFS = "task_manager_app";
    private static final String KEY_SERVER = "server_url";
    private static final int REQ_FILE_CHOOSER = 1001;

    private WebView webView;
    private ProgressBar progressBar;
    private ValueCallback<Uri[]> filePathCallback;
    private Uri cameraOutputUri;
    private SharedPreferences prefs;
    private String serverUrl = "";
    private AlertDialog serverDialog;
    private boolean errorDialogShown = false;
    private long lastBackPressed = 0L;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);

        webView = new WebView(this);
        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        progressBar = new ProgressBar(this);
        FrameLayout.LayoutParams pbParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbParams.gravity = Gravity.CENTER;
        root.addView(progressBar, pbParams);

        setContentView(root);
        configureWebView();

        serverUrl = prefs.getString(KEY_SERVER, "");
        if (serverUrl == null) {
            serverUrl = "";
        }
        if (serverUrl.isEmpty()) {
            showServerDialog(true);
        } else {
            loadServer(serverUrl);
        }
    }

    private void configureWebView() {
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(false);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setTextZoom(100);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        String versionName = "1.0";
        try {
            versionName = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        settings.setUserAgentString(settings.getUserAgentString() + " TaskManagerApp/" + versionName);

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(webView, true);

        webView.setBackgroundColor(Color.WHITE);
        webView.addJavascriptInterface(new ExportSaver(), "AndroidSaver");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                errorDialogShown = false;
                progressBar.setVisibility(View.VISIBLE);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                progressBar.setVisibility(View.GONE);
                injectExportBridge(view);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
                if ("http".equals(scheme) || "https".equals(scheme)) {
                    if (isSameServer(uri)) {
                        return false;
                    }
                    openExternally(uri);
                    return true;
                }
                if ("mailto".equals(scheme) || "tel".equals(scheme)) {
                    openExternally(uri);
                    return true;
                }
                return false;
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame() && !errorDialogShown) {
                    errorDialogShown = true;
                    progressBar.setVisibility(View.GONE);
                    showLoadErrorDialog();
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                try {
                    startActivityForResult(buildFileChooserIntent(params), REQ_FILE_CHOOSER);
                    return true;
                } catch (ActivityNotFoundException e) {
                    filePathCallback = null;
                    Toast.makeText(MainActivity.this, "没有可用的文件选择器", Toast.LENGTH_SHORT).show();
                    return false;
                }
            }
        });

        webView.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimeType, long contentLength) {
                handleDownload(url, mimeType);
            }
        });
    }

    // ─── 服务器地址 ───

    private void showServerDialog(final boolean required) {
        if (serverDialog != null && serverDialog.isShowing()) {
            return;
        }
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("http://192.168.1.10:9090");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(serverUrl);
        input.setSelection(input.getText().length());

        FrameLayout container = new FrameLayout(this);
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        container.setPadding(padding, padding / 2, padding, 0);
        container.addView(input, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("连接服务器")
                .setMessage("请输入任务管理系统的访问地址")
                .setView(container)
                .setCancelable(!required)
                .setPositiveButton("连接", null)
                .setNegativeButton(required ? "退出" : "取消", (dialog, which) -> {
                    if (required) {
                        finish();
                    }
                });

        serverDialog = builder.create();
        serverDialog.setCanceledOnTouchOutside(!required);
        serverDialog.show();
        serverDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String normalized = normalizeServer(input.getText().toString());
            if (normalized == null) {
                input.setError("地址格式不正确，例如 http://192.168.1.10:9090");
                return;
            }
            serverUrl = normalized;
            prefs.edit().putString(KEY_SERVER, normalized).apply();
            serverDialog.dismiss();
            loadServer(normalized);
        });
    }

    private String normalizeServer(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (!value.matches("(?i)^https?://.*")) {
            value = "http://" + value;
        }
        Uri uri = Uri.parse(value);
        String host = uri.getHost();
        if (host == null || host.isEmpty()) {
            return null;
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    private boolean isSameServer(Uri uri) {
        if (serverUrl.isEmpty() || uri.getHost() == null) {
            return false;
        }
        Uri base = Uri.parse(serverUrl);
        if (!uri.getHost().equalsIgnoreCase(base.getHost())) {
            return false;
        }
        int basePort = base.getPort();
        if (basePort == -1) {
            basePort = "https".equalsIgnoreCase(base.getScheme()) ? 443 : 80;
        }
        int uriPort = uri.getPort();
        if (uriPort == -1) {
            uriPort = "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
        }
        return basePort == uriPort;
    }

    private void loadServer(String url) {
        errorDialogShown = false;
        progressBar.setVisibility(View.VISIBLE);
        webView.loadUrl(url + "/");
    }

    private void showLoadErrorDialog() {
        new AlertDialog.Builder(this)
                .setTitle("无法连接服务器")
                .setMessage("请确认手机与服务器处于同一网络，并检查服务器地址是否正确。")
                .setCancelable(false)
                .setPositiveButton("重试", (dialog, which) -> loadServer(serverUrl))
                .setNegativeButton("修改地址", (dialog, which) -> showServerDialog(false))
                .show();
    }

    // ─── 文件选择（相册 / 拍照） ───

    private Intent buildFileChooserIntent(WebChromeClient.FileChooserParams params) {
        boolean acceptImage = false;
        String[] acceptTypes = params == null ? null : params.getAcceptTypes();
        if (acceptTypes != null) {
            for (String type : acceptTypes) {
                if (type != null && type.toLowerCase().contains("image")) {
                    acceptImage = true;
                    break;
                }
            }
        }

        Intent content = new Intent(Intent.ACTION_GET_CONTENT);
        content.addCategory(Intent.CATEGORY_OPENABLE);
        content.setType(acceptImage ? "image/*" : "*/*");

        Intent chooser = Intent.createChooser(content, "选择文件");
        if (acceptImage && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Images.Media.DISPLAY_NAME,
                        "IMG_" + System.currentTimeMillis() + ".jpg");
                values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                cameraOutputUri = getContentResolver()
                        .insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (cameraOutputUri != null) {
                    Intent capture = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                    capture.putExtra(MediaStore.EXTRA_OUTPUT, cameraOutputUri);
                    capture.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
                    chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[]{capture});
                }
            } catch (Exception ignored) {
                cameraOutputUri = null;
            }
        }
        return chooser;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_FILE_CHOOSER) {
            if (filePathCallback == null) {
                super.onActivityResult(requestCode, resultCode, data);
                return;
            }
            Uri[] results = null;
            if (resultCode == RESULT_OK) {
                Uri picked = data != null ? data.getData() : null;
                if (picked != null) {
                    results = new Uri[]{picked};
                } else if (cameraOutputUri != null) {
                    results = new Uri[]{cameraOutputUri};
                }
            }
            if (results == null && cameraOutputUri != null) {
                try {
                    getContentResolver().delete(cameraOutputUri, null, null);
                } catch (Exception ignored) {
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
            cameraOutputUri = null;
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    // ─── 下载处理 ───

    private void handleDownload(String url, String mimeType) {
        if (url == null || url.isEmpty()) {
            return;
        }
        String lowerUrl = url.toLowerCase();
        boolean isApk = lowerUrl.contains(".apk")
                || "application/vnd.android.package-archive".equals(mimeType);
        if (isApk && url.startsWith("http")) {
            downloadApk(url);
            return;
        }
        openExternally(Uri.parse(url));
    }

    /** 应用内下载安装包并调起系统安装界面 */
    private void downloadApk(final String url) {
        Toast.makeText(this, "开始下载安装包…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            File temp = new File(getCacheDir(), "update.apk");
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setInstanceFollowRedirects(true);
                int code = conn.getResponseCode();
                if (code != HttpURLConnection.HTTP_OK) {
                    throw new IllegalStateException("HTTP " + code);
                }
                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(temp)) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        out.write(buffer, 0, read);
                    }
                }
                installApk(temp);
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this,
                        "下载失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void installApk(File file) {
        final String mime = "application/vnd.android.package-archive";
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                File dest = new File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS),
                        "TaskManager-update.apk");
                copyFile(file, dest);
                runOnUiThread(() -> Toast.makeText(this,
                        "安装包已保存：" + dest.getAbsolutePath(), Toast.LENGTH_LONG).show());
                return;
            }
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, "TaskManager-update.apk");
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            Uri target = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (target == null) {
                throw new IllegalStateException("无法创建下载文件");
            }
            OutputStream out = getContentResolver().openOutputStream(target);
            try (InputStream in = new FileInputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                }
            }
            out.close();
            file.delete();

            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(target, mime);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            runOnUiThread(() -> Toast.makeText(this,
                    "安装包保存失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
        }
    }

    private void copyFile(File from, File to) throws Exception {
        File parent = to.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try (InputStream in = new FileInputStream(from);
             FileOutputStream out = new FileOutputStream(to)) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
        }
    }

    private void openExternally(Uri uri) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "无法打开该链接", Toast.LENGTH_SHORT).show();
        }
    }

    // ─── 导出文件（blob 下载兼容） ───

    private void injectExportBridge(WebView view) {
        String script = "(function(){"
                + "if(window.__tmExportBridge){return;}window.__tmExportBridge=true;"
                + "var original=HTMLAnchorElement.prototype.click;"
                + "HTMLAnchorElement.prototype.click=function(){"
                + "try{var href=this.href||'';var name=this.getAttribute('download');"
                + "if(name&&href.indexOf('blob:')===0){"
                + "fetch(href).then(function(r){return r.blob();}).then(function(b){"
                + "var fr=new FileReader();fr.onload=function(){"
                + "if(window.AndroidSaver){window.AndroidSaver.save(name,fr.result);}};"
                + "fr.readAsDataURL(b);});return;}}catch(e){}"
                + "return original.apply(this,arguments);};})();";
        view.evaluateJavascript(script, null);
    }

    private class ExportSaver {
        @JavascriptInterface
        public void save(String filename, String dataUrl) {
            try {
                if (filename == null || filename.isEmpty()) {
                    filename = "任务数据导出.txt";
                }
                int comma = dataUrl.indexOf(',');
                if (comma < 0) {
                    return;
                }
                String meta = dataUrl.substring(0, comma);
                String mime = "application/octet-stream";
                int colon = meta.indexOf(':');
                int semicolon = meta.indexOf(';');
                if (colon >= 0 && semicolon > colon) {
                    mime = meta.substring(colon + 1, semicolon);
                }
                byte[] bytes = Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT);
                String location;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.MediaColumns.DISPLAY_NAME, filename);
                    values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                    Uri target = getContentResolver()
                            .insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (target == null) {
                        throw new IllegalStateException("create download item failed");
                    }
                    OutputStream out = getContentResolver().openOutputStream(target);
                    out.write(bytes);
                    out.close();
                    location = "下载目录";
                } else {
                    File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                    if (dir != null && !dir.exists()) {
                        dir.mkdirs();
                    }
                    File file = new File(dir, filename);
                    FileOutputStream out = new FileOutputStream(file);
                    out.write(bytes);
                    out.close();
                    location = file.getAbsolutePath();
                }
                final String message = "已保存到" + location + "：" + filename;
                runOnUiThread(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show());
            } catch (Exception e) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "文件保存失败", Toast.LENGTH_SHORT).show());
            }
        }
    }

    // ─── 生命周期与返回键 ───

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (webView != null && webView.canGoBack()) {
                webView.goBack();
                return true;
            }
            long now = System.currentTimeMillis();
            if (now - lastBackPressed < 2000) {
                finish();
                return true;
            }
            lastBackPressed = now;
            Toast.makeText(this, "再按一次退出", Toast.LENGTH_SHORT).show();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.removeJavascriptInterface("AndroidSaver");
            webView.loadUrl("about:blank");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
