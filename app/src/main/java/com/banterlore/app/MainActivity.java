package com.banterlore.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.ValueCallback;

import androidx.annotation.Nullable;
import androidx.webkit.WebViewAssetLoader;

import java.io.IOException;
import java.io.InputStream;

import org.json.JSONObject;

/**
 * Android host for the unchanged BanterLore website bundle.
 * The UI comes from hcu-chronicle-hub/dist; this class only supplies native
 * storage, media, browser and lifecycle integration around that UI.
 */
public class MainActivity extends Activity {
    private WebView webView;
    private WebViewAssetLoader assetLoader;
    private String pendingAuthCallback;
    private ValueCallback<Uri[]> pendingFileCallback;
    private static final int FILE_PICKER_REQUEST = 4101;
    private static final int NOTIFICATION_PERMISSION_REQUEST = 4102;
    private static final int MEDIA_PERMISSION_REQUEST = 4103;

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(Color.parseColor("#f0f2f5"));
        getWindow().setNavigationBarColor(Color.parseColor("#f0f2f5"));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
        }

        assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/", new RootSpaPathHandler(this))
                .build();

        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor("#f0f2f5"));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage message) {
                Log.d("BanterLoreWeb", message.message() + " @" + message.sourceId() + ":" + message.lineNumber());
                return true;
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (pendingFileCallback != null) pendingFileCallback.onReceiveValue(null);
                pendingFileCallback = callback;
                try {
                    Intent picker = params.createIntent();
                    startActivityForResult(picker, FILE_PICKER_REQUEST);
                } catch (Exception error) {
                    pendingFileCallback = null;
                    callback.onReceiveValue(null);
                }
                return true;
            }
        });
        webView.setWebViewClient(new LocalBundleClient(assetLoader));
        webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setSupportZoom(false);
        settings.setUseWideViewPort(false);
        settings.setLoadWithOverviewMode(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setUserAgentString(settings.getUserAgentString() + " BanterLoreAndroid/1.0");

        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.FORCE_DARK)) {
            androidx.webkit.WebSettingsCompat.setForceDark(settings, androidx.webkit.WebSettingsCompat.FORCE_DARK_OFF);
        }
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.FORCE_DARK_STRATEGY)) {
            androidx.webkit.WebSettingsCompat.setForceDarkStrategy(settings, androidx.webkit.WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING);
        }

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);
        setContentView(webView);
        NotificationHelper.createNotificationChannel(this);
        requestNativePermissions();
        webView.loadUrl("https://appassets.androidplatform.net/");
        handleAuthIntent(getIntent());
        deliverNotificationRoute(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAuthIntent(intent);
        deliverNotificationRoute(intent);
    }

    private void requestNativePermissions() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, NOTIFICATION_PERMISSION_REQUEST);
        }
        if (Build.VERSION.SDK_INT >= 23) {
            boolean camera = checkSelfPermission("android.permission.CAMERA") != PackageManager.PERMISSION_GRANTED;
            boolean microphone = checkSelfPermission("android.permission.RECORD_AUDIO") != PackageManager.PERMISSION_GRANTED;
            if (camera || microphone) requestPermissions(new String[]{"android.permission.CAMERA", "android.permission.RECORD_AUDIO"}, MEDIA_PERMISSION_REQUEST);
        }
    }

    private void deliverNotificationRoute(@Nullable Intent intent) {
        if (intent == null) return;
        String route = intent.getStringExtra("notification_route");
        if (route == null || route.trim().isEmpty() || webView == null) return;
        String safe = JSONObject.quote(route);
        webView.evaluateJavascript("(function(){var p=" + safe + ";window.history.pushState({},'',p);window.dispatchEvent(new PopStateEvent('popstate'));})()", null);
        intent.removeExtra("notification_route");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != FILE_PICKER_REQUEST || pendingFileCallback == null) return;
        Uri[] results = resultCode == RESULT_OK && data != null ? WebChromeClient.FileChooserParams.parseResult(resultCode, data) : null;
        pendingFileCallback.onReceiveValue(results);
        pendingFileCallback = null;
    }

    private void handleAuthIntent(@Nullable Intent intent) {
        if (intent == null || intent.getData() == null) return;
        Uri data = intent.getData();
        if ("banterlore".equalsIgnoreCase(data.getScheme()) && "native-feed".equalsIgnoreCase(data.getHost())) {
            Intent feedIntent = new Intent(this, com.banterlore.app.feed.NativeFeedActivity.class);
            startActivity(feedIntent);
            return;
        }
        if (!"banterlore".equalsIgnoreCase(data.getScheme()) || !"auth-callback".equalsIgnoreCase(data.getHost())) return;
        pendingAuthCallback = data.toString();
        deliverPendingAuthCallback();
    }

    private void deliverPendingAuthCallback() {
        if (webView == null || pendingAuthCallback == null) return;
        final String callback = pendingAuthCallback;
        String escaped = JSONObject.quote(callback);
        webView.evaluateJavascript(
                "(function(){var u=" + escaped + ";" +
                        "if(typeof window.__banterLoreAndroidAuthCallback==='function'){" +
                        "window.__banterLoreAndroidAuthCallback(u);return true;}return false;})()",
                result -> {
                    if ("true".equals(result)) pendingAuthCallback = null;
                });
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onPause() {
        if (webView != null) webView.onPause();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) webView.onResume();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.loadUrl("about:blank");
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    private static final class LocalBundleClient extends WebViewClient {
        private final WebViewAssetLoader loader;

        private LocalBundleClient(WebViewAssetLoader loader) {
            this.loader = loader;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            return loader.shouldInterceptRequest(request.getUrl());
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            ((MainActivity) view.getContext()).deliverPendingAuthCallback();
        }
    }

    /** Minimal native surface required by the existing website auth code. */
    private final class AndroidBridge {
        @android.webkit.JavascriptInterface
        public boolean isAndroidApp() {
            return true;
        }

        @android.webkit.JavascriptInterface
        public void openExternalBrowser(String url) {
            if (url == null || url.trim().isEmpty()) return;
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                startActivity(intent);
            } catch (Exception error) {
                Log.e("BanterLoreAuth", "Unable to open OAuth browser", error);
            }
        }

        @android.webkit.JavascriptInterface
        public void clearPendingAuthCallback() {
            pendingAuthCallback = null;
        }

        @android.webkit.JavascriptInterface
        public String getFcmToken() {
            return BanterLoreMessagingService.getStoredToken(MainActivity.this);
        }

        @android.webkit.JavascriptInterface
        public void requestNotificationPermission() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, NOTIFICATION_PERMISSION_REQUEST);
                }
            });
        }

        @android.webkit.JavascriptInterface
        public void openNativeFeed() {
            Intent intent = new Intent(MainActivity.this, com.banterlore.app.feed.NativeFeedActivity.class);
            startActivity(intent);
        }

        @android.webkit.JavascriptInterface
        public void openNativeFeed(String postId) {
            Intent intent = new Intent(MainActivity.this, com.banterlore.app.feed.NativeFeedActivity.class);
            if (postId != null) intent.putExtra("initial_post_id", postId);
            startActivity(intent);
        }
    }

    /** Maps the root local origin to the website's bundled dist directory. */
    private static final class RootSpaPathHandler implements WebViewAssetLoader.PathHandler {
        private final Context context;

        private RootSpaPathHandler(Context context) {
            this.context = context;
        }

        @Override
        public WebResourceResponse handle(String path) {
            String clean = path == null ? "" : path;
            while (clean.startsWith("/")) clean = clean.substring(1);
            String assetPath = clean.isEmpty() ? "web/index.html" : "web/" + clean;
            try {
                InputStream stream = context.getAssets().open(assetPath);
                return new WebResourceResponse(mimeType(assetPath), "UTF-8", stream);
            } catch (IOException missingAsset) {
                // BrowserRouter deep links are not physical files; serve the SPA shell.
                try {
                    InputStream stream = context.getAssets().open("web/index.html");
                    return new WebResourceResponse("text/html", "UTF-8", stream);
                } catch (IOException missingIndex) {
                    return null;
                }
            }
        }

        private static String mimeType(String path) {
            String lower = path.toLowerCase();
            if (lower.endsWith(".html")) return "text/html";
            if (lower.endsWith(".js")) return "application/javascript";
            if (lower.endsWith(".css")) return "text/css";
            if (lower.endsWith(".json")) return "application/json";
            if (lower.endsWith(".svg")) return "image/svg+xml";
            if (lower.endsWith(".png")) return "image/png";
            if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
            if (lower.endsWith(".webp")) return "image/webp";
            if (lower.endsWith(".woff") || lower.endsWith(".woff2")) return "font/woff2";
            return "application/octet-stream";
        }
    }
}
