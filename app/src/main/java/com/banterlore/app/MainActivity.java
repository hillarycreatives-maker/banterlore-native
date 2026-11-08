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
import java.util.ArrayList;

import org.json.JSONArray;
import org.json.JSONObject;

import com.banterlore.app.camera.CameraActivity;
import com.banterlore.app.onboarding.OnboardingActivity;
import com.banterlore.app.player.NativeFeedActivity;
import com.banterlore.app.upload.MediaUploadService;
import com.banterlore.app.service.BanterLoreMediaPlaybackService;
import com.banterlore.app.utils.HapticsHelper;
import com.banterlore.app.utils.ContactsHelper;
import com.banterlore.app.upload.SupabaseClient;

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
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);

        assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/", new RootSpaPathHandler(this))
                .build();

        webView = new WebView(this);
        webView.setBackgroundColor(Color.BLACK);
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
            MainActivity activity = (MainActivity) view.getContext();
            activity.deliverPendingAuthCallback();
            activity.syncOnboardedNameWithWebClient(view);
        }
    }

    private void syncOnboardedNameWithWebClient(WebView view) {
        if (view == null) return;
        android.content.SharedPreferences prefs = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE);
        String name = prefs.getString("display_name", null);
        String username = prefs.getString("username", null);
        if (name != null && !name.trim().isEmpty() && !name.equalsIgnoreCase("user")) {
            String qName = JSONObject.quote(name);
            String qUser = username != null ? JSONObject.quote(username) : "null";
            String js = "(function(){try{" +
                    "window.__banterLoreOnboardedName=" + qName + ";" +
                    "window.__banterLoreOnboardedUsername=" + qUser + ";" +
                    "localStorage.setItem('banterlore_display_name'," + qName + ");" +
                    "if(" + qUser + ") localStorage.setItem('banterlore_username'," + qUser + ");" +
                    "}catch(e){}})();";
            view.evaluateJavascript(js, null);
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
        public void startCamera(String mode) {
            Intent intent = new Intent(MainActivity.this, CameraActivity.class);
            if (mode != null) intent.putExtra("mode", mode);
            startActivity(intent);
        }

        @android.webkit.JavascriptInterface
        public void startNativeFeed(String feedJson) {
            Intent intent = new Intent(MainActivity.this, NativeFeedActivity.class);
            if (feedJson != null) intent.putExtra("feed_items_json", feedJson);
            startActivity(intent);
        }

        @android.webkit.JavascriptInterface
        public void checkOnboarding(String profileJson) {
            try {
                if (profileJson == null || profileJson.trim().isEmpty()) return;
                JSONObject profile = new JSONObject(profileJson);
                String username = profile.optString("username", "");
                String birthDate = profile.optString("birth_date", "");
                String phone = profile.optString("phone", "");
                String userId = profile.optString("id", profile.optString("user_id", ""));

                if (username.isEmpty() || birthDate.isEmpty() || phone.isEmpty()) {
                    runOnUiThread(() -> {
                        Intent intent = new Intent(MainActivity.this, OnboardingActivity.class);
                        intent.putExtra("user_id", userId);
                        startActivity(intent);
                    });
                }
            } catch (Exception e) {
                Log.e("BanterLoreBridge", "Error checking onboarding", e);
            }
        }

        @android.webkit.JavascriptInterface
        public void startOnboarding(String userId) {
            runOnUiThread(() -> {
                Intent intent = new Intent(MainActivity.this, OnboardingActivity.class);
                intent.putExtra("user_id", userId != null ? userId : "user");
                startActivity(intent);
            });
        }

        @android.webkit.JavascriptInterface
        public void uploadFeedPost(String mediaPath, String contentType, String caption, String tags) {
            MediaUploadService.Companion.startFeedPostUpload(
                    MainActivity.this,
                    mediaPath != null ? mediaPath : "",
                    contentType != null ? contentType : "video",
                    caption != null ? caption : "",
                    tags != null ? tags : ""
            );
        }

        @android.webkit.JavascriptInterface
        public void uploadSong(String audioPath, String title, String artist, String coverPath, String genre, long previewStartMs) {
            MediaUploadService.Companion.startSongUpload(
                    MainActivity.this,
                    audioPath != null ? audioPath : "",
                    title != null ? title : "Track",
                    artist != null ? artist : "Artist",
                    coverPath,
                    genre != null ? genre : "Afrobeats",
                    previewStartMs
            );
        }

        @android.webkit.JavascriptInterface
        public void uploadVideoSong(String audioPath, String videoPath, String title, String artist, String coverPath, String genre) {
            MediaUploadService.Companion.startVideoSongUpload(
                    MainActivity.this,
                    audioPath != null ? audioPath : "",
                    videoPath != null ? videoPath : "",
                    title != null ? title : "Music Video",
                    artist != null ? artist : "Artist",
                    coverPath,
                    genre != null ? genre : "Music Video"
            );
        }

        @android.webkit.JavascriptInterface
        public void uploadProduct(String title, String description, double price, String currency, String buyLink, String mediaPathsJson, boolean isVideo) {
            ArrayList<String> paths = new ArrayList<>();
            try {
                if (mediaPathsJson != null) {
                    JSONArray arr = new JSONArray(mediaPathsJson);
                    for (int i = 0; i < arr.length(); i++) {
                        paths.add(arr.getString(i));
                    }
                }
            } catch (Exception ignored) {}

            MediaUploadService.Companion.startProductUpload(
                    MainActivity.this,
                    title != null ? title : "",
                    description != null ? description : "",
                    price,
                    currency != null ? currency : "USD",
                    buyLink != null ? buyLink : "",
                    paths,
                    isVideo
            );
        }

        @android.webkit.JavascriptInterface
        public void playSong(String audioUrl, String title, String artist, String artworkUrl) {
            BanterLoreMediaPlaybackService.Companion.playSong(
                    MainActivity.this,
                    audioUrl != null ? audioUrl : "",
                    title != null ? title : "BanterLore Track",
                    artist != null ? artist : "BanterLore Artist",
                    artworkUrl
            );
        }

        @android.webkit.JavascriptInterface
        public void triggerHaptic(String type) {
            HapticsHelper.HapticType hType = HapticsHelper.HapticType.LIGHT_TICK;
            if ("shutter".equalsIgnoreCase(type)) hType = HapticsHelper.HapticType.SHUTTER;
            else if ("like".equalsIgnoreCase(type)) hType = HapticsHelper.HapticType.LIKE;
            else if ("gift".equalsIgnoreCase(type)) hType = HapticsHelper.HapticType.GIFT;
            else if ("tab".equalsIgnoreCase(type)) hType = HapticsHelper.HapticType.TAB_SWITCH;
            HapticsHelper.INSTANCE.trigger(MainActivity.this, hType);
        }

        @android.webkit.JavascriptInterface
        public String getMatchedContacts() {
            try {
                if (checkSelfPermission("android.permission.READ_CONTACTS") == PackageManager.PERMISSION_GRANTED) {
                    return ContactsHelper.INSTANCE.contactsToJsonArray(
                            ContactsHelper.INSTANCE.getAddressBookContacts(MainActivity.this)
                    ).toString();
                }
            } catch (Exception ignored) {}
            return "[]";
        }

        @android.webkit.JavascriptInterface
        public void setUserSession(String userId, String token) {
            SupabaseClient.INSTANCE.setCurrentUserId(userId);
            SupabaseClient.INSTANCE.setCurrentUserToken(token);
        }

        @android.webkit.JavascriptInterface
        public String getOnboardedDisplayName() {
            return getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
                    .getString("display_name", "");
        }

        @android.webkit.JavascriptInterface
        public String getOnboardedUsername() {
            return getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
                    .getString("username", "");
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
