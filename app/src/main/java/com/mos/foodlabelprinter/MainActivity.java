package com.mos.foodlabelprinter;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import java.util.concurrent.atomic.AtomicBoolean;
import android.os.Environment;
import android.provider.MediaStore;
import android.speech.RecognizerIntent;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {

    private static final int REQ_LOCAL_NETWORK = 1001;
    private static final int REQ_FILE_CHOOSER = 1002;
    private static final int REQ_VOICE_RECOGNITION = 1003;
    private static final String PERMISSION_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK";

    private WebView webView;
    private final AtomicBoolean isPrinterBusy = new AtomicBoolean(false);
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor();

    private Runnable pendingNetworkTask;
    private ValueCallback<Uri[]> fileChooserCallback;
    private String pendingVoiceTarget = "search";
    private long lastBackPressMs = 0L;

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 廚房／出單平板保持螢幕常亮
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        webView = new WebView(this);
        setContentView(webView);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setAllowUniversalAccessFromFileURLs(true);
        settings.setAllowFileAccessFromFileURLs(true);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (uri != null && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
                    // 外部測試連結（例如「新分頁測試 Apps Script ↗」）以系統瀏覽器開啟
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, uri));
                        return true;
                    } catch (Exception ignored) {
                    }
                }
                return false;
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> filePathCallback, FileChooserParams fileChooserParams) {
                if (fileChooserCallback != null) {
                    fileChooserCallback.onReceiveValue(null);
                }
                fileChooserCallback = filePathCallback;
                try {
                    Intent intent = fileChooserParams.createIntent();
                    startActivityForResult(intent, REQ_FILE_CHOOSER);
                    return true;
                } catch (Exception e) {
                    fileChooserCallback = null;
                    Toast.makeText(MainActivity.this, "無法開啟檔案選擇器", Toast.LENGTH_SHORT).show();
                    return false;
                }
            }
        });

        webView.addJavascriptInterface(new PrinterJsBridge(), "AndroidPrinter");
        webView.loadUrl("file:///android_asset/index.html");
    }

    private void runWithLocalNetworkPermission(Runnable task) {
        if (Build.VERSION.SDK_INT >= 37) {
            if (checkSelfPermission(PERMISSION_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED) {
                task.run();
            } else {
                pendingNetworkTask = task;
                requestPermissions(new String[]{PERMISSION_LOCAL_NETWORK}, REQ_LOCAL_NETWORK);
            }
        } else {
            task.run();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_LOCAL_NETWORK) {
            Runnable task = pendingNetworkTask;
            pendingNetworkTask = null;
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED && task != null) {
                task.run();
            } else {
                Toast.makeText(this, "未授權區域網路權限，無法連線至 IP 打印機", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE_CHOOSER) {
            if (fileChooserCallback != null) {
                Uri[] results = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
                fileChooserCallback.onReceiveValue(results);
                fileChooserCallback = null;
            }
        } else if (requestCode == REQ_VOICE_RECOGNITION) {
            if (resultCode == RESULT_OK && data != null) {
                ArrayList<String> matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
                if (matches != null && !matches.isEmpty()) {
                    String spoken = matches.get(0);
                    String js = "window.__onAndroidVoiceResult && window.__onAndroidVoiceResult("
                            + JSONObject.quote(pendingVoiceTarget) + ","
                            + JSONObject.quote(spoken) + ");";
                    webView.post(() -> webView.evaluateJavascript(js, null));
                }
            }
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastBackPressMs < 2000L) {
            super.onBackPressed();
        } else {
            lastBackPressMs = now;
            Toast.makeText(this, "再按一次返回鍵退出系統", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        ioExecutor.shutdownNow();
        if (webView != null) {
            webView.destroy();
        }
        super.onDestroy();
    }

    private void notifyPrinterCallback(String reqId, boolean ok, String message) {
        String js = "window.__onAndroidPrinterResult && window.__onAndroidPrinterResult("
                + JSONObject.quote(reqId) + ","
                + (ok ? "true" : "false") + ","
                + JSONObject.quote(message == null ? "" : message) + ");";
        webView.post(() -> webView.evaluateJavascript(js, null));
    }

    private final class PrinterJsBridge {

        @JavascriptInterface
        public boolean isAndroidApp() {
            return true;
        }

        @JavascriptInterface
        public void testConnection(final String reqId, final String ip, final int port) {
            runOnUiThread(() -> runWithLocalNetworkPermission(() -> ioExecutor.execute(() -> {
                try {
                    String msg = ThermalPrinterEngine.testConnection(ip, port);
                    notifyPrinterCallback(reqId, true, msg);
                } catch (Exception e) {
                    notifyPrinterCallback(reqId, false, e.getMessage() != null ? e.getMessage() : e.toString());
                }
            })));
        }

        @JavascriptInterface
        public void printBatch(final String reqId, final String payloadJson) {
            runOnUiThread(() -> runWithLocalNetworkPermission(() -> {
                if (!isPrinterBusy.compareAndSet(false, true)) {
                    notifyJsResult(reqId, false, "打印佇列處理中，請稍候");
                    return;
                }
                ioExecutor.execute(() -> {
                    try {
                        JSONObject obj = new JSONObject(payloadJson);
                        String ip = obj.optString("ip", "192.168.1.141");
                        int port = obj.optInt("port", 9100);
                        String charset = obj.optString("charset", "Big5");
                        int paperWidthMm = obj.optInt("paperWidthMm", 58);
                        boolean rotate90 = obj.optBoolean("rotate90", true);
                        String fontSize = obj.optString("fontSize", "md");
                        int fontSizePx = obj.optInt("fontSizePx", 0);
                        float foodNameScale = (float) obj.optDouble("foodNameScale", 1.3);
                        boolean compactMargin = obj.optBoolean("compactMargin", true);
                        int feedLines = obj.optInt("feedLines", 1);
                        int autoRetryCount = obj.optInt("autoRetryCount", 2);
                        boolean autoCut = obj.optBoolean("autoCut", true);

                        JSONArray methodsArr = obj.optJSONArray("methods");
                        boolean useRaster = false;
                        boolean useTspl = false;
                        if (methodsArr != null) {
                            for (int i = 0; i < methodsArr.length(); i++) {
                                String m = methodsArr.optString(i, "");
                                if ("escpos_raster".equals(m)) useRaster = true;
                                if ("tspl_label".equals(m)) useTspl = true;
                            }
                        } else {
                            useRaster = true;
                        }

                        JSONArray labelsArr = obj.getJSONArray("labels");
                        List<List<String>> labels = new ArrayList<>();
                        for (int i = 0; i < labelsArr.length(); i++) {
                            JSONArray lineArr = labelsArr.getJSONArray(i);
                            List<String> lines = new ArrayList<>();
                            for (int j = 0; j < lineArr.length(); j++) {
                                lines.add(lineArr.optString(j, ""));
                            }
                            labels.add(lines);
                        }

                        final String msg = ThermalPrinterEngine.printBatchWithRetry(
                                ip, port, charset, paperWidthMm, rotate90,
                                fontSize, fontSizePx, foodNameScale, compactMargin, feedLines,
                                useRaster, useTspl, autoCut, labels, autoRetryCount
                        );
                        runOnUiThread(() -> notifyJsResult(reqId, true, msg));
                    } catch (Exception e) {
                        final String errMsg = e.getMessage() != null ? e.getMessage() : e.toString();
                        runOnUiThread(() -> notifyJsResult(reqId, false, errMsg));
                    } finally {
                        isPrinterBusy.set(false);
                    }
                });
            }));
        }

        @JavascriptInterface
        public void startVoice(final String target) {
            pendingVoiceTarget = (target == null || target.isEmpty()) ? "search" : target;
            runOnUiThread(() -> {
                try {
                    Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
                    intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
                    intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-HK");
                    intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "zh-HK");
                    intent.putExtra(RecognizerIntent.EXTRA_PROMPT,
                            "print".equals(pendingVoiceTarget) ? "請說出分類（如雪櫃A）或食材名稱" : "請開始說話...");
                    startActivityForResult(intent, REQ_VOICE_RECOGNITION);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "此裝置未安裝語音辨識服務", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public String saveExportFile(String filename, String content, String mimeType) throws Exception {
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentValues values = new ContentValues();
                values.put(MediaStore.Downloads.DISPLAY_NAME, filename);
                values.put(MediaStore.Downloads.MIME_TYPE, mimeType != null ? mimeType : "text/plain");
                values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                ContentResolver resolver = getContentResolver();
                Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                if (uri == null) {
                    throw new IllegalStateException("無法建立下載檔案");
                }
                try (OutputStream os = resolver.openOutputStream(uri)) {
                    if (os == null) throw new IllegalStateException("無法寫入檔案");
                    os.write(bytes);
                }
                return "Downloads/" + filename;
            } else {
                File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null) dir = getFilesDir();
                File file = new File(dir, filename);
                try (FileOutputStream fos = new FileOutputStream(file)) {
                    fos.write(bytes);
                }
                return file.getAbsolutePath();
            }
        }
    }
}
