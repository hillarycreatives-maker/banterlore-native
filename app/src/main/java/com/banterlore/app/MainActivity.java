package com.banterlore.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.ValueCallback;
import android.webkit.PermissionRequest;

import androidx.annotation.Nullable;
import androidx.webkit.WebViewAssetLoader;

import com.banterlore.app.camera.CameraActivity;
import com.banterlore.app.onboarding.OnboardingActivity;
import com.banterlore.app.service.BanterLoreMediaPlaybackService;
import com.banterlore.app.upload.MediaUploadService;
import com.banterlore.app.upload.SupabaseClient;
import com.banterlore.app.utils.ContactsHelper;
import com.banterlore.app.utils.HapticsHelper;
import com.google.firebase.messaging.FirebaseMessaging;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Android host for BanterLore.
 * Bridges native CameraX, Media3 video player, Onboarding, Foreground Uploads,
 * Haptics, Audio playback, and Contacts while delivering the web application bundle.
 */
public class MainActivity extends Activity {
    private WebView webView;
    private WebViewAssetLoader assetLoader;
    private String pendingAuthCallback;
    private String pendingRoute;
    private boolean pageReady;
    private PermissionRequest pendingWebPermissionRequest;
    private ValueCallback<Uri[]> pendingFileCallback;
    private static final int FILE_PICKER_REQUEST = 4101;
    private static final int NOTIFICATION_PERMISSION_REQUEST = 4102;
    private static final int MEDIA_PERMISSION_REQUEST = 4103;
    private static final String APP_ASSET_ORIGIN = "https://appassets.androidplatform.net";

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

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                handleWebPermissionRequest(request);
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
        String initialRoute = resolveIncomingIntent(getIntent());
        webView.loadUrl(APP_ASSET_ORIGIN + (initialRoute == null ? "/" : initialRoute));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String route = resolveIncomingIntent(intent);
        if (route != null) navigateToRoute(route);
    }

    private String resolveIncomingIntent(@Nullable Intent intent) {
        if (intent == null) return null;
        Uri data = intent.getData();
        if (data != null && "banterlore".equalsIgnoreCase(data.getScheme())
                && "auth-callback".equalsIgnoreCase(data.getHost())) {
            pendingAuthCallback = data.toString();
        }

        String route = DeepLinkRouter.routeFromIncomingUrl(intent.getStringExtra("notification_route"));
        if (route == null && data != null) route = DeepLinkRouter.routeFromIncomingUrl(data.toString());
        intent.removeExtra("notification_route");
        return route;
    }

    private void navigateToRoute(String route) {
        if (webView == null || !pageReady) {
            pendingRoute = route;
            return;
        }
        String safe = JSONObject.quote(route);
        webView.evaluateJavascript("(function(){var p=" + safe + ";if(window.location.pathname+window.location.search+window.location.hash===p)return;window.history.pushState({},'',p);window.dispatchEvent(new PopStateEvent('popstate'));})()", null);
    }

    private void deliverPendingRoute() {
        if (pendingRoute == null || webView == null || !pageReady) return;
        String route = pendingRoute;
        pendingRoute = null;
        navigateToRoute(route);
    }

    private void handleWebPermissionRequest(PermissionRequest request) {
        if (request == null) return;
        runOnUiThread(() -> {
            Uri origin = request.getOrigin();
            if (origin == null || !"appassets.androidplatform.net".equalsIgnoreCase(origin.getHost())) {
                request.deny();
                return;
            }

            List<String> requiredPermissions = new ArrayList<>();
            boolean supported = true;
            for (String resource : request.getResources()) {
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)) {
                    if (!requiredPermissions.contains("android.permission.CAMERA")) requiredPermissions.add("android.permission.CAMERA");
                } else if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)) {
                    if (!requiredPermissions.contains("android.permission.RECORD_AUDIO")) requiredPermissions.add("android.permission.RECORD_AUDIO");
                } else {
                    supported = false;
                }
            }
            if (!supported || requiredPermissions.isEmpty()) {
                request.deny();
                return;
            }

            ArrayList<String> missingPermissions = new ArrayList<>();
            for (String permission : requiredPermissions) {
                if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) missingPermissions.add(permission);
            }
            if (missingPermissions.isEmpty()) {
                request.grant(request.getResources());
                return;
            }

            if (pendingWebPermissionRequest != null) pendingWebPermissionRequest.deny();
            pendingWebPermissionRequest = request;
            requestPermissions(missingPermissions.toArray(new String[0]), MEDIA_PERMISSION_REQUEST);
        });
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == NOTIFICATION_PERMISSION_REQUEST) {
            dispatchNotificationPermissionResult(Build.VERSION.SDK_INT < 33
                    || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED);
            return;
        }
        if (requestCode != MEDIA_PERMISSION_REQUEST || pendingWebPermissionRequest == null) return;

        boolean granted = true;
        for (String permission : permissions) {
            if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) granted = false;
        }
        PermissionRequest request = pendingWebPermissionRequest;
        pendingWebPermissionRequest = null;
        if (granted) request.grant(request.getResources());
        else request.deny();
    }

    private void dispatchNotificationPermissionResult(boolean granted) {
        if (webView == null) return;
        webView.evaluateJavascript("window.dispatchEvent(new CustomEvent('banterlore:native-notification-permission',{detail:{granted:"
                + granted + "}}))", null);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != FILE_PICKER_REQUEST || pendingFileCallback == null) return;
        Uri[] results = resultCode == RESULT_OK && data != null ? WebChromeClient.FileChooserParams.parseResult(resultCode, data) : null;
        pendingFileCallback.onReceiveValue(results);
        pendingFileCallback = null;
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

    public void syncOnboardedNameWithWebClient(WebView view) {
        if (view == null) return;
        SharedPreferences prefs = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE);
        String dName = prefs.getString("display_name", "");
        String uName = prefs.getString("username", "");
        if ((dName != null && !dName.isEmpty()) || (uName != null && !uName.isEmpty())) {
            String safeDisplayName = JSONObject.quote(dName != null ? dName : "");
            String safeUsername = JSONObject.quote(uName != null ? uName : "");
            String script = "(function() {" +
                    "  var dn = " + safeDisplayName + ";" +
                    "  var un = " + safeUsername + ";" +
                    "  if (dn) window.__banterLoreOnboardedDisplayName = dn;" +
                    "  if (un) window.__banterLoreOnboardedUsername = un;" +
                    "  try {" +
                    "    var localUser = localStorage.getItem('user');" +
                    "    if (localUser) {" +
                    "      var parsed = JSON.parse(localUser);" +
                    "      if (dn && (!parsed.display_name || parsed.display_name === 'user')) parsed.display_name = dn;" +
                    "      if (un && (!parsed.username || parsed.username === 'user')) parsed.username = un;" +
                    "      localStorage.setItem('user', JSON.stringify(parsed));" +
                    "    }" +
                    "  } catch(e) {}" +
                    "})();";
            view.evaluateJavascript(script, null);
        }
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
        if (webView != null) {
            webView.onResume();
            syncOnboardedNameWithWebClient(webView);
        }
    }

    @Override
    protected void onDestroy() {
        if (pendingWebPermissionRequest != null) {
            pendingWebPermissionRequest.deny();
            pendingWebPermissionRequest = null;
        }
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
            MainActivity activity = (MainActivity) view.getContext();
            activity.pageReady = true;
            activity.deliverPendingAuthCallback();
            activity.syncOnboardedNameWithWebClient(view);
            activity.deliverPendingRoute();
        }
    }

    /** Native bridge surface provided to the BanterLore web client. */
    private final class AndroidBridge {
        @JavascriptInterface
        public boolean isAndroidApp() {
            return true;
        }

        @JavascriptInterface
        public void openExternalBrowser(String url) {
            if (url == null || url.trim().isEmpty()) return;
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
                startActivity(intent);
            } catch (Exception error) {
                Log.e("BanterLoreAuth", "Unable to open OAuth browser", error);
            }
        }

        @JavascriptInterface
        public void clearPendingAuthCallback() {
            pendingAuthCallback = null;
        }

        @JavascriptInterface
        public String getFcmToken() {
            return BanterLoreMessagingService.getStoredToken(MainActivity.this);
        }

        @JavascriptInterface
        public void getFcmTokenAsync(String userId) {
            FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
                if (!task.isSuccessful() || task.getResult() == null) return;
                String token = task.getResult();
                getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
                        .edit().putString("fcm_token", token).apply();
                String safeToken = JSONObject.quote(token);
                String safeUserId = JSONObject.quote(userId == null ? "" : userId);
                runOnUiThread(() -> {
                    if (webView == null) return;
                    String script = "window.dispatchEvent(new CustomEvent('banterlore:native-fcm-token',{detail:{token:"
                            + safeToken + ",userId:" + safeUserId + "}}))";
                    webView.evaluateJavascript(script, null);
                });
            });
        }

        @JavascriptInterface
        public void requestNotificationPermission() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT < 33 || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED) {
                    dispatchNotificationPermissionResult(true);
                } else requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, NOTIFICATION_PERMISSION_REQUEST);
            });
        }

        @JavascriptInterface
        public void openNativeFeed() {
            Intent intent = new Intent(MainActivity.this, com.banterlore.app.feed.NativeFeedActivity.class);
            startActivity(intent);
        }

        @JavascriptInterface
        public void openNativeFeed(String postId) {
            Intent intent = new Intent(MainActivity.this, com.banterlore.app.feed.NativeFeedActivity.class);
            if (postId != null) intent.putExtra("initial_post_id", postId);
            startActivity(intent);
        }

        @JavascriptInterface
        public void startCamera(String mode) {
            Intent intent = new Intent(MainActivity.this, CameraActivity.class);
            if (mode != null && !mode.isEmpty()) {
                intent.putExtra("launch_mode", mode);
            }
            startActivity(intent);
        }

        @JavascriptInterface
        public void startNativeFeed() {
            Intent intent = new Intent(MainActivity.this, com.banterlore.app.feed.NativeFeedActivity.class);
            startActivity(intent);
        }

        @JavascriptInterface
        public void startNativeFeedWithData(String feedItemsJson) {
            Intent intent = new Intent(MainActivity.this, com.banterlore.app.player.NativeFeedActivity.class);
            if (feedItemsJson != null && !feedItemsJson.isEmpty()) {
                intent.putExtra("feed_items_json", feedItemsJson);
            }
            startActivity(intent);
        }

        @JavascriptInterface
        public void startOnboarding(String userId) {
            Intent intent = new Intent(MainActivity.this, OnboardingActivity.class);
            if (userId != null && !userId.isEmpty()) {
                intent.putExtra("user_id", userId);
            }
            startActivity(intent);
        }

        @JavascriptInterface
        public void checkOnboarding(String userId) {
            SharedPreferences prefs = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE);
            String dName = prefs.getString("display_name", "");
            String uName = prefs.getString("username", "");
            if (dName == null || dName.isEmpty() || uName == null || uName.isEmpty()) {
                startOnboarding(userId);
            }
        }

        @JavascriptInterface
        public String getOnboardedDisplayName() {
            SharedPreferences prefs = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE);
            return prefs.getString("display_name", "");
        }

        @JavascriptInterface
        public String getOnboardedUsername() {
            SharedPreferences prefs = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE);
            return prefs.getString("username", "");
        }

        @JavascriptInterface
        public void setUserSession(String userId, String accessToken, String email, String username, String displayName) {
            if (userId != null && !userId.isEmpty()) {
                SupabaseClient.INSTANCE.setCurrentUserId(userId);
            }
            if (accessToken != null && !accessToken.isEmpty()) {
                SupabaseClient.INSTANCE.setCurrentUserToken(accessToken);
            }
            SharedPreferences.Editor editor = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE).edit();
            if (displayName != null && !displayName.isEmpty()) editor.putString("display_name", displayName);
            if (username != null && !username.isEmpty()) editor.putString("username", username);
            if (userId != null && !userId.isEmpty()) editor.putString("user_id", userId);
            editor.apply();
        }

        @JavascriptInterface
        public void triggerHaptic(String style) {
            HapticsHelper.HapticType type = HapticsHelper.HapticType.LIGHT_TICK;
            if ("shutter".equalsIgnoreCase(style)) type = HapticsHelper.HapticType.SHUTTER;
            else if ("like".equalsIgnoreCase(style)) type = HapticsHelper.HapticType.LIKE;
            else if ("gift".equalsIgnoreCase(style)) type = HapticsHelper.HapticType.GIFT;
            else if ("tab_switch".equalsIgnoreCase(style)) type = HapticsHelper.HapticType.TAB_SWITCH;
            else if ("error".equalsIgnoreCase(style)) type = HapticsHelper.HapticType.ERROR;

            HapticsHelper.INSTANCE.trigger(MainActivity.this, type);
        }

        @JavascriptInterface
        public String getMatchedContacts() {
            try {
                return ContactsHelper.INSTANCE.contactsToJsonArray(
                        ContactsHelper.INSTANCE.getAddressBookContacts(MainActivity.this)
                ).toString();
            } catch (Exception e) {
                return "[]";
            }
        }

        @JavascriptInterface
        public void playSong(String audioUrl, String title, String artist, String artworkUrl) {
            BanterLoreMediaPlaybackService.Companion.playSong(MainActivity.this, audioUrl, title, artist, artworkUrl);
        }

        @JavascriptInterface
        public void uploadFeedPost(String mediaPath, String contentType, String caption, String tags) {
            MediaUploadService.Companion.startFeedPostUpload(
                    MainActivity.this,
                    mediaPath,
                    contentType != null ? contentType : "video",
                    caption != null ? caption : "",
                    tags != null ? tags : ""
            );
        }

        @JavascriptInterface
        public void uploadSong(String audioPath, String title, String artist, String coverPath, String genre, long previewStartMs) {
            MediaUploadService.Companion.startSongUpload(
                    MainActivity.this,
                    audioPath,
                    title,
                    artist,
                    coverPath,
                    genre,
                    previewStartMs
            );
        }

        @JavascriptInterface
        public void uploadVideoSong(String audioPath, String videoPath, String title, String artist, String coverPath, String genre) {
            MediaUploadService.Companion.startVideoSongUpload(
                    MainActivity.this,
                    audioPath,
                    videoPath,
                    title,
                    artist,
                    coverPath,
                    genre
            );
        }

        @JavascriptInterface
        public void uploadProduct(String mediaListJson, String title, String description, double price, String currency, String buyLink) {
            ArrayList<String> mediaPaths = new ArrayList<>();
            try {
                if (mediaListJson != null && !mediaListJson.isEmpty()) {
                    JSONArray arr = new JSONArray(mediaListJson);
                    for (int i = 0; i < arr.length(); i++) {
                        mediaPaths.add(arr.getString(i));
                    }
                }
            } catch (Exception ignored) {}

            MediaUploadService.Companion.startProductUpload(
                    MainActivity.this,
                    title,
                    description,
                    price,
                    currency,
                    buyLink,
                    mediaPaths,
                    false
            );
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
            if (lower.endsWith(".gif")) return "image/gif";
            if (lower.endsWith(".avif")) return "image/avif";
            if (lower.endsWith(".ico")) return "image/x-icon";
            if (lower.endsWith(".webp")) return "image/webp";
            if (lower.endsWith(".mp4") || lower.endsWith(".m4v")) return "video/mp4";
            if (lower.endsWith(".webm")) return "video/webm";
            if (lower.endsWith(".mp3")) return "audio/mpeg";
            if (lower.endsWith(".m4a")) return "audio/mp4";
            if (lower.endsWith(".wav")) return "audio/wav";
            if (lower.endsWith(".ogg")) return "audio/ogg";
            if (lower.endsWith(".woff2")) return "font/woff2";
            if (lower.endsWith(".woff")) return "font/woff";
            return "application/octet-stream";
        }
    }
}
