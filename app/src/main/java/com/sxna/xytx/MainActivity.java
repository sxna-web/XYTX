package com.sxna.xytx;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.ClipboardManager;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.SpannableString;
import android.provider.Settings;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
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
import android.widget.TextView;
import android.text.TextUtils;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.Toolbar;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

public class MainActivity extends AppCompatActivity {
    private static final String APP_VERSION = "1.2.13";
    private static final String UPDATE_API = "https://api.github.com/repos/sxna-web/XYTX/releases/latest";
    private static final String PREFS = "xytx_agent";
    private static final String KEY_SITE = "site_index";
    private static final String KEY_CUSTOM = "custom_url";
    private static final String[] SITES = {
            "https://navshop.xingchi.work",
            "https://navshop2.xingchi.work"
    };
    private static final int FILE_CHOOSER = 1001;
    private static final int REQ_PERMS = 2001;

    private WebView webView;
    private ProgressBar progress;
    private Toolbar toolbar;
    private volatile boolean threadOpen = false;
    private boolean mqttNotifyOn = false, mqttTextOn = false, mqttOnline = false;
    private boolean presenceOnline = false;
    private String presenceSuffix = "";
    private String appTitle = "XYTX 客服";
    private ValueCallback<Uri[]> filePathCallback;
    private String baseUrl;
    private int siteIndex;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        toolbar.setNavigationOnClickListener(v -> {
            webView.evaluateJavascript("(function(){if(window.xytxList){window.xytxList();return 'ok';}return 'no';})()", value -> {
                if (value == null || !value.contains("ok")) loadSupportList();
            });
        });
        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle("XYTX 客服");
        }

        progress = findViewById(R.id.progress);
        webView = findViewById(R.id.webView);
        setupWebView();
        webView.addJavascriptInterface(new AgentBridge(), "AndroidAgent");

        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        siteIndex = readBase(sp);
        String extraBase = getIntent().getStringExtra("base_url");
        if (extraBase != null && extraBase.startsWith("https://")) {
            baseUrl = trimSlash(extraBase);
        } else {
            baseUrl = resolveBase(sp, siteIndex);
        }
        SharedPreferences cacheSp = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (cacheSp.getInt("cache_version", 0) < 9) {
            webView.clearCache(true);
            cacheSp.edit().putInt("cache_version", 9).apply();
        }
        loadSupport();

        requestRuntimePermissions();
        AgentService.start(this, baseUrl);
        checkUpdate();
        maybeShowKeepAliveGuide();
        checkForUpdate(false);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (threadOpen) {
                    webView.evaluateJavascript("window.xytxList && window.xytxList()", null);
                } else if (webView != null && webView.canGoBack()) {
                    webView.goBack();
                } else {
                    finish();
                }
            }
        });
    }


    private void bindActionView(Menu menu, int id, Runnable action) {
        MenuItem item = menu.findItem(id);
        if (item != null && item.getActionView() != null) item.getActionView().setOnClickListener(v -> action.run());
    }

    private void renderCombinedTitle() {
        try {
            StringBuilder sb = new StringBuilder();
            boolean mqtt = mqttNotifyOn || mqttTextOn;
            if (mqtt) sb.append("● ").append(mqttTextOn ? "MQTT" : "MQ");
            if (!presenceSuffix.isEmpty()) { if (sb.length() > 0) sb.append("\n"); sb.append("● ").append(presenceSuffix); }
            else if (!mqtt) sb.append(appTitle);
            else { sb.append("\n").append(appTitle); }
            SpannableString s = new SpannableString(sb.toString());
            if (mqtt) s.setSpan(new android.text.style.ForegroundColorSpan(mqttOnline ? 0xFF22C55E : 0xFF94A3B8), 0, 1, 0);
            int p = sb.indexOf("● ", mqtt ? 2 : 0);
            if (p >= 0) s.setSpan(new android.text.style.ForegroundColorSpan(presenceOnline ? 0xFF22C55E : 0xFF94A3B8), p, p + 1, 0);
            applyToolbarTitle(s);
        } catch (Exception ignored) {}
    }

    private void applyToolbarTitle(CharSequence title) {
        if (getSupportActionBar() != null) getSupportActionBar().setTitle(title);
        if (toolbar == null) return;
        try {
            int id = getResources().getIdentifier("action_bar_title", "id", getPackageName());
            TextView tv = id != 0 ? toolbar.findViewById(id) : null;
            if (tv == null) {
                for (int i = 0; i < toolbar.getChildCount(); i++) {
                    if (toolbar.getChildAt(i) instanceof TextView) { tv = (TextView) toolbar.getChildAt(i); break; }
                }
            }
            if (tv != null) {
                float d = getResources().getDisplayMetrics().density;
                tv.setTextSize(11);
                tv.setSingleLine(false);
                tv.setMaxLines(2);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setPadding((int) (14 * d), 0, 0, 0);
                tv.setLineSpacing(5 * d, 1f);
                tv.setMaxWidth(Math.max((int) (110 * d), getResources().getDisplayMetrics().widthPixels - (int) (260 * d)));
                tv.setGravity(android.view.Gravity.BOTTOM | android.view.Gravity.START);
                tv.setTranslationY(7 * d);
            }
        } catch (Exception ignored) {}
    }

    private class AgentBridge {
        @JavascriptInterface
        public void setThreadOpen(final boolean open) {
            runOnUiThread(() -> {
                threadOpen = open;
                if (toolbar != null) toolbar.setNavigationIcon(open ? getDrawable(R.drawable.ic_arrow_back) : getDrawable(R.drawable.ic_blank));
            });
        }

        @JavascriptInterface
        public void openUrl(final String url) {
            runOnUiThread(() -> {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void copyText(final String text) {
            runOnUiThread(() -> {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("下载链接", text));
                    android.widget.Toast.makeText(MainActivity.this, "下载链接已复制", android.widget.Toast.LENGTH_SHORT).show();
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void setMqttStatus(final boolean notifyOn, final boolean textOn, final boolean online) {
            runOnUiThread(() -> {
                mqttNotifyOn = notifyOn; mqttTextOn = textOn; mqttOnline = online;
                renderCombinedTitle();
            });
        }

        @JavascriptInterface
        public void setPresenceTitle(final boolean online, final String suffix) {
            runOnUiThread(() -> {
                try {
                    presenceOnline = online; presenceSuffix = suffix == null ? "" : String.format("%-6s", suffix.length() > 6 ? suffix.substring(suffix.length() - 6) : suffix);
                    renderCombinedTitle();
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void setTitle(final String title) {
            runOnUiThread(() -> {
                appTitle = title == null || title.isEmpty() ? "XYTX 客服" : title;
                presenceSuffix = "";
                renderCombinedTitle();
            });
        }
    }

    private int readBase(SharedPreferences sp) {
        int idx = sp.getInt(KEY_SITE, 0);
        return idx == 1 ? 1 : 0;
    }

    private String resolveBase(SharedPreferences sp, int idx) {
        String custom = sp.getString(KEY_CUSTOM, "");
        if (custom != null && custom.startsWith("https://")) return trimSlash(custom);
        return SITES[idx];
    }

    private void checkUpdate() {
        final String base = baseUrl;
        if (base == null || base.isEmpty()) return;
        final int currentVersion;
        try { currentVersion = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode; }
        catch (Exception e) { return; }
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(base + "/api/agent/version").openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("Accept", "application/json");
                if (conn.getResponseCode() != 200) return;
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                }
                JSONObject j = new JSONObject(sb.toString());
                int code = j.optInt("version_code", 0);
                String url = j.optString("url", "");
                String name = j.optString("version_name", "");
                String notes = j.optString("notes", "");
                if (code > currentVersion && url.startsWith("https://")) {
                    runOnUiThread(() -> new android.app.AlertDialog.Builder(this)
                        .setTitle("发现新版本 " + name)
                        .setMessage(notes.isEmpty() ? "有新版本可用，建议更新。" : notes)
                        .setPositiveButton("去更新", (d, w) -> {
                            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) {}
                        })
                        .setNegativeButton("稍后", null)
                        .show());
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        }, "xytx-update").start();
    }

    private String trimSlash(String url) {
        String s = url.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setupWebView() {
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setUserAgentString(s.getUserAgentString() + " XYTXAgent/1.0");

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, true);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String host = uri.getHost();
                if ("navshop.xingchi.work".equalsIgnoreCase(host)
                        || "navshop2.xingchi.work".equalsIgnoreCase(host)) {
                    return false;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                } catch (ActivityNotFoundException ignored) {
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                progress.setVisibility(View.GONE);
                if (url != null && url.contains("/support")) {
                    view.evaluateJavascript("(function(){document.body&&document.body.classList.add('app-mode');var s=document.createElement('style');s.textContent='.support-head,.thread-head,.product-fab{display:none!important}';document.head&&document.head.appendChild(s);})()", null);
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    progress.setVisibility(View.GONE);
                }
            }

            @Override
            public void onReceivedHttpError(WebView view, WebResourceRequest request, android.webkit.WebResourceResponse errorResponse) {
                if (!request.isForMainFrame()) return;
                String path = request.getUrl().getPath();
                if (path != null && path.startsWith("/support") && errorResponse.getStatusCode() == 404) {
                    showPendingPage();
                }
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progress.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
                progress.setProgress(newProgress);
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             WebChromeClient.FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                try {
                    Intent intent = params.createIntent();
                    intent.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(intent, FILE_CHOOSER);
                    return true;
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
            }

            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                runOnUiThread(() -> {
                    try { request.grant(request.getResources()); }
                    catch (Exception e) { request.deny(); }
                });
            }
        });
    }

    private void showPendingPage() {
        String html = "<!doctype html><meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<style>body{font-family:-apple-system,sans-serif;background:#f5f7fb;color:#0f172a;padding:28px;line-height:1.7}"
                + "h2{font-size:20px}button{border:0;border-radius:10px;background:#2f6fed;color:#fff;padding:12px 18px;font-size:15px}"
                + ".box{background:#fff;border-radius:14px;padding:22px;box-shadow:0 10px 30px rgba(15,23,42,.08)}</style>"
                + "<div class='box'><h2>客服页面正在接入</h2><p>客服聊天后端还没有上线。上线后这个入口会自动打开。</p>"
                + "<button onclick='location.reload()'>重新加载</button></div>";
        webView.loadDataWithBaseURL(baseUrl, html, "text/html", "UTF-8", null);
    }

    private void loadSupport() {
        String conv = getIntent().getStringExtra("conversation");
        if (conv == null || conv.isEmpty()) {
            loadSupportList();
            return;
        }
        String path = "/support?app=1&_=" + System.currentTimeMillis() + "&conversation=" + Uri.encode(conv);
        webView.loadUrl(baseUrl + path);
    }

    private void loadSupportList() {
        webView.loadUrl(baseUrl + "/support?app=1&list=1&_=" + System.currentTimeMillis());
        appTitle = "XYTX 客服";
        presenceSuffix = "";
        renderCombinedTitle();
    }

    private void selectSite() {
        String[] labels = {"第一套 · navshop.xingchi.work", "第二套 · navshop2.xingchi.work"};
        new AlertDialog.Builder(this)
                .setTitle("选择客服站点")
                .setSingleChoiceItems(labels, siteIndex, (dialog, which) -> {
                    siteIndex = which;
                    SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
                    sp.edit().putInt(KEY_SITE, which).remove(KEY_CUSTOM).apply();
                    baseUrl = SITES[which];
                    dialog.dismiss();
                    AgentService.start(MainActivity.this, baseUrl);
                    loadSupport();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void customUrl() {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setText(getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_CUSTOM, ""));
        input.setHint("https://你的客服地址");
        FrameLayout wrap = new FrameLayout(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        wrap.setPadding(pad, pad / 2, pad, 0);
        wrap.addView(input);
        new AlertDialog.Builder(this)
                .setTitle("自定义客服地址")
                .setView(wrap)
                .setPositiveButton("保存", (d, w) -> {
                    String u = input.getText().toString().trim();
                    if (!u.startsWith("https://")) return;
                    u = trimSlash(u);
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_CUSTOM, u).apply();
                    baseUrl = u;
                    AgentService.start(this, baseUrl);
                    loadSupport();
                })
                .setNeutralButton("恢复默认", (d, w) -> {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(KEY_CUSTOM).apply();
                    baseUrl = SITES[siteIndex];
                    AgentService.start(this, baseUrl);
                    loadSupport();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void requestRuntimePermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return;
        java.util.List<String> list = new java.util.ArrayList<>();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            list.add(Manifest.permission.RECORD_AUDIO);
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            list.add(Manifest.permission.CAMERA);
        }
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            list.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!list.isEmpty()) {
            ActivityCompat.requestPermissions(this, list.toArray(new String[0]), REQ_PERMS);
        }
    }



    private void checkForUpdate(boolean manual) {
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(UPDATE_API);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("User-Agent", "XYTX-Agent/" + APP_VERSION);
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                if (conn.getResponseCode() != 200) throw new Exception("bad status");
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream(), "UTF-8"))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                }
                JSONObject d = new JSONObject(sb.toString());
                String tag = d.optString("tag_name", "").replace("v", "").trim();
                String page = d.optString("html_url", "https://github.com/sxna-web/XYTX/releases");
                if (compareVersion(tag, APP_VERSION) > 0) {
                    SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
                    String dismissed = sp.getString("dismissed_update", "");
                    if (!manual && tag.equals(dismissed)) return;
                    runOnUiThread(() -> {
                        new AlertDialog.Builder(this)
                                .setTitle("发现新版本 v" + tag)
                                .setMessage("当前 v" + APP_VERSION + "，建议更新到最新版。\n更新会打开浏览器下载 APK。")
                                .setPositiveButton("去更新", (dialog, which) -> {
                                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(page))); } catch (Exception ignored) {}
                                })
                                .setNegativeButton("稍后", (dialog, which) -> sp.edit().putString("dismissed_update", tag).apply())
                                .show();
                    });
                } else if (manual) {
                    runOnUiThread(() -> new AlertDialog.Builder(this).setTitle("检查更新").setMessage("已经是最新版本 v" + APP_VERSION).setPositiveButton("好", null).show());
                }
            } catch (Exception e) {
                if (manual) runOnUiThread(() -> new AlertDialog.Builder(this).setTitle("检查更新").setMessage("检查失败，请稍后再试").setPositiveButton("好", null).show());
            } finally {
                if (conn != null) conn.disconnect();
            }
        }, "xytx-update").start();
    }

    private int compareVersion(String a, String b) {
        String[] aa = a.split("\\.");
        String[] bb = b.split("\\.");
        int n = Math.max(aa.length, bb.length);
        for (int i = 0; i < n; i++) {
            int x = i < aa.length ? parseIntSafe(aa[i]) : 0;
            int y = i < bb.length ? parseIntSafe(bb[i]) : 0;
            if (x != y) return x > y ? 1 : -1;
        }
        return 0;
    }

    private int parseIntSafe(String s) {
        try { return Integer.parseInt(s.replaceAll("[^0-9]", "")); } catch (Exception e) { return 0; }
    }

    private void maybeShowKeepAliveGuide() {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (sp.getBoolean("keepalive_guide", false)) return;
        sp.edit().putBoolean("keepalive_guide", true).apply();
        new AlertDialog.Builder(this)
                .setTitle("让消息及时到达")
                .setMessage("建议完成 3 项设置：\n\n1. 允许通知和声音\n2. 电池优化选择“不限制/允许后台运行”\n3. 系统设置里允许自启动\n\n国产手机还需要在最近任务里锁定本应用。")
                .setPositiveButton("去设置", (d, w) -> openBatterySettings())
                .setNegativeButton("稍后", null)
                .show();
    }

    private void openBatterySettings() {
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } catch (Exception ignored) {
            }
        }
    }

    private void logout() {
        CookieManager.getInstance().removeAllCookies(null);
        CookieManager.getInstance().flush();
        webView.clearCache(true);
        webView.loadUrl(baseUrl + "/login");
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.main, menu);
        bindActionView(menu, R.id.action_admin, () -> webView.loadUrl(baseUrl + "/admin"));
        bindActionView(menu, R.id.action_shop, () -> webView.loadUrl(baseUrl + "/"));
        bindActionView(menu, R.id.action_reload, () -> webView.evaluateJavascript("window.xytxReload ? window.xytxReload() : location.reload()", null));
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        MenuItem a = menu.findItem(R.id.action_mqtt_notify);
        MenuItem b = menu.findItem(R.id.action_mqtt_text);
        if (a != null) a.setChecked(sp.getBoolean("mqtt_notify", true));
        if (b != null) b.setChecked(sp.getBoolean("mqtt_text", false));
        return super.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_console) {
            SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
            String console = sp.getString("console_url", "https://admin.xingchi.work/");
            Intent it = new Intent(this, AdminWebActivity.class);
            it.putExtra("url", console);
            startActivity(it);
            return true;
        }
        if (id == R.id.action_chat) {
            loadSupport();
            return true;
        } else if (id == R.id.action_mqtt_notify) {
            SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
            boolean on = !sp.getBoolean("mqtt_notify", true);
            sp.edit().putBoolean("mqtt_notify", on).apply();
            item.setChecked(on);
            webView.evaluateJavascript("window.xytxSetMqttNotify && window.xytxSetMqttNotify(" + on + ")", null);
            return true;
        } else if (id == R.id.action_mqtt_text) {
            SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
            boolean on = !sp.getBoolean("mqtt_text", false);
            if (on) {
                new android.app.AlertDialog.Builder(this)
                    .setTitle("开启 MQTT 文字（风险提示）")
                    .setMessage("MQTT 文字会把聊天正文经过公共 Broker，可能被其他人订阅看到消息内容、伪造或丢失；仅建议在额度不足或明显延迟时临时开启。\n\n图片、语音、文件仍走服务器，额度用完时不可用。")
                    .setPositiveButton("仍然开启", (d, w) -> {
                        sp.edit().putBoolean("mqtt_text", true).apply();
                        item.setChecked(true);
                        webView.evaluateJavascript("window.xytxSetMqttText && window.xytxSetMqttText(true)", null);
                    })
                    .setNegativeButton("取消", null)
                    .show();
                return true;
            }
            sp.edit().putBoolean("mqtt_text", false).apply();
            item.setChecked(false);
            webView.evaluateJavascript("window.xytxSetMqttText && window.xytxSetMqttText(false)", null);
            return true;
        } else if (id == R.id.action_auto) {
            webView.evaluateJavascript("window.xytxOpenAuto && window.xytxOpenAuto()", null);
            return true;
        } else if (id == R.id.action_update) {
            checkForUpdate(true);
            return true;
        } else if (id == R.id.action_notify) {
            webView.evaluateJavascript("window.xytxOpenNotify && window.xytxOpenNotify()", null);
            return true;
        } else if (id == R.id.action_list) {
            webView.evaluateJavascript("window.xytxList ? window.xytxList() : (location.href='" + baseUrl + "/support?app=1&list=1')", null);
            return true;
        } else if (id == R.id.action_pin) {
            webView.evaluateJavascript("window.xytxPin && window.xytxPin()", null);
            return true;
        } else if (id == R.id.action_mute) {
            webView.evaluateJavascript("window.xytxMute && window.xytxMute()", null);
            return true;
        } else if (id == R.id.action_delete) {
            webView.evaluateJavascript("window.xytxDelete && window.xytxDelete()", null);
            return true;
        } else if (id == R.id.action_clear) {
            webView.evaluateJavascript("window.xytxClear && window.xytxClear()", null);
            return true;
        } else if (id == R.id.action_admin) {
            webView.loadUrl(baseUrl + "/admin");
            return true;
        } else if (id == R.id.action_shop) {
            webView.loadUrl(baseUrl + "/");
            return true;
        } else if (id == R.id.action_site) {
            selectSite();
            return true;
        } else if (id == R.id.action_custom) {
            customUrl();
            return true;
        } else if (id == R.id.action_reload) {
            webView.evaluateJavascript("window.xytxReload ? window.xytxReload() : location.reload()", null);
            return true;
        } else if (id == R.id.action_battery) {
            openBatterySettings();
            return true;
        } else if (id == R.id.action_logout) {
            logout();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FILE_CHOOSER) {
            if (filePathCallback != null) {
                Uri[] result = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
                filePathCallback.onReceiveValue(result);
                filePathCallback = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) webView.evaluateJavascript("window.xytxRefreshNow && window.xytxRefreshNow()", null);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String b = intent.getStringExtra("base_url");
        if (b != null && b.startsWith("https://")) {
            baseUrl = trimSlash(b);
            AgentService.start(this, baseUrl);
            loadSupport();
        }
    }
}
