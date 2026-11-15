package com.banterlore.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.widget.Toast;
import android.app.DownloadManager;
import android.os.Bundle;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.Log;
import android.view.View;
import android.view.animation.Animation;
import android.view.animation.AnimationUtils;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.webkit.CookieManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.ValueCallback;

import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;
import androidx.webkit.ServiceWorkerClientCompat;
import androidx.webkit.ServiceWorkerControllerCompat;
import androidx.webkit.WebViewAssetLoader;
import androidx.webkit.WebViewFeature;

import android.app.PictureInPictureParams;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.util.Rational;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import com.banterlore.app.update.PlayStoreUpdateManager;

import com.banterlore.app.camera.CameraActivity;
import com.banterlore.app.live.NativeLiveBroadcaster;
import com.banterlore.app.onboarding.OnboardingActivity;
import com.banterlore.app.upload.SupabaseClient;
import com.banterlore.app.work.UploadWorker;
import com.banterlore.app.work.WorkUploadScheduler;
import com.banterlore.app.utils.ContactsHelper;
import com.banterlore.app.utils.HapticsHelper;
import com.banterlore.app.utils.InstallReferrerHelper;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.SurfaceViewRenderer;

/**
 * Android host for BanterLore.
 * Bridges native CameraX, Media3 video player, Onboarding, WorkManager Uploads,
 * Haptics, Audio playback, and Contacts while delivering the web application bundle.
 */
public class MainActivity extends Activity {
    private WebView webView;
    private SurfaceViewRenderer nativeLiveRenderer;
    private NativeLiveBroadcaster nativeLiveBroadcaster;
    private FrameLayout splashContainer;
    private ImageView splashLogo;
    private final Handler splashHandler = new Handler(Looper.getMainLooper());
    private long splashStartElapsedMs = 0L;
    private volatile boolean splashDismissed = false;
    private WebViewAssetLoader assetLoader;
    private String pendingAuthCallback;
    private String pendingNotificationRoute;
    private ValueCallback<Uri[]> pendingFileCallback;
    private Uri pendingCaptureUri;
    private PermissionRequest pendingWebPermissionRequest;
    private volatile boolean isWatchingLiveStream = false;
    private BroadcastReceiver uploadCompletionReceiver;
    private BroadcastReceiver uploadProgressReceiver;
    private android.window.OnBackInvokedCallback backInvokedCallback;
    private String pendingNativeCameraMode = "video";
    private String pendingNativeCameraTarget = "upload";
    private Uri pendingOemCameraUri;
    private String pendingOemCameraFileName;
    private String pendingOemCameraMode = "photo";
    private String pendingOemCameraTarget = "upload";
    private String pendingLivePreviewFacing = "user";
    private static final int FILE_PICKER_REQUEST = 4101;
    private static final int NOTIFICATION_PERMISSION_REQUEST = 4102;
    private static final int MEDIA_PERMISSION_REQUEST = 4103;
    private static final int WEB_PERMISSION_REQUEST = 4104;
    private static final int NATIVE_CAMERA_REQUEST = 4105;
    private static final int OEM_CAMERA_REQUEST = 4106;
    private static final int NATIVE_CAMERA_PERM_REQUEST = 4107;
    private static final int NATIVE_LIVE_PERM_REQUEST = 4108;

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            String savedUri = savedInstanceState.getString("pending_capture_uri");
            if (savedUri != null && !savedUri.isEmpty()) {
                pendingCaptureUri = Uri.parse(savedUri);
            }
            String savedOemUri = savedInstanceState.getString("pending_oem_camera_uri");
            if (savedOemUri != null && !savedOemUri.isEmpty()) {
                pendingOemCameraUri = Uri.parse(savedOemUri);
            }
            pendingOemCameraFileName = savedInstanceState.getString("pending_oem_camera_file");
            String savedOemMode = savedInstanceState.getString("pending_oem_camera_mode");
            if (savedOemMode != null) pendingOemCameraMode = savedOemMode;
            String savedOemTarget = savedInstanceState.getString("pending_oem_camera_target");
            if (savedOemTarget != null) pendingOemCameraTarget = savedOemTarget;
            String savedNativeTarget = savedInstanceState.getString("pending_native_camera_target");
            if (savedNativeTarget != null) pendingNativeCameraTarget = savedNativeTarget;
        }
        if (pendingCaptureUri == null) {
            String persistedUri = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
                    .getString("pending_capture_uri", null);
            if (persistedUri != null && !persistedUri.isEmpty()) {
                pendingCaptureUri = Uri.parse(persistedUri);
            }
        }
        setContentView(R.layout.activity_main);
        splashContainer = findViewById(R.id.splashContainer);
        splashLogo = findViewById(R.id.splashLogo);
        splashStartElapsedMs = SystemClock.elapsedRealtime();

        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        WindowInsetsControllerCompat insetsController = new WindowInsetsControllerCompat(getWindow(), getWindow().getDecorView());
        insetsController.setAppearanceLightStatusBars(false);
        insetsController.setAppearanceLightNavigationBars(false);

        if (splashLogo != null) {
            Animation introAnim = AnimationUtils.loadAnimation(this, R.anim.splash_intro);
            splashLogo.startAnimation(introAnim);
        }
        splashHandler.postDelayed(this::dismissSplashScreen, 4500L);

        assetLoader = new WebViewAssetLoader.Builder()
                .setDomain("appassets.androidplatform.net")
                .setHttpAllowed(true)
                .addPathHandler("/__native_capture__/", new NativeCapturePathHandler(this))
                .addPathHandler("/", new RootSpaPathHandler(this))
                .build();

        nativeLiveRenderer = findViewById(R.id.nativeLiveRenderer);
        if (nativeLiveRenderer != null) {
            nativeLiveRenderer.setZOrderOnTop(false);
            nativeLiveRenderer.setZOrderMediaOverlay(false);
        }
        nativeLiveBroadcaster = new NativeLiveBroadcaster(this, signal -> {
            dispatchNativeLiveP2PSignal(signal);
            return kotlin.Unit.INSTANCE;
        });

        webView = findViewById(R.id.webView);
        if (webView == null) {
            webView = new WebView(this);
        }
        webView.setBackgroundColor(Color.parseColor("#f0f2f5"));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        ViewCompat.setOnApplyWindowInsetsListener(webView, (v, windowInsets) -> {
            Insets sysBars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime());
            v.setPadding(sysBars.left, sysBars.top, sysBars.right, sysBars.bottom);
            return windowInsets;
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Nullable
            @Override
            public android.graphics.Bitmap getDefaultVideoPoster() {
                return android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888);
            }

            @Override
            public boolean onConsoleMessage(ConsoleMessage message) {
                Log.d("BanterLoreWeb", message.message() + " @" + message.sourceId() + ":" + message.lineNumber());
                return true;
            }

            @Override
            public void onPermissionRequest(final PermissionRequest request) {
                if (request == null) return;
                runOnUiThread(() -> handleWebPermissionRequest(request));
            }

            @Override
            public void onPermissionRequestCanceled(PermissionRequest request) {
                if (pendingWebPermissionRequest == request) {
                    pendingWebPermissionRequest = null;
                }
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (pendingFileCallback != null) pendingFileCallback.onReceiveValue(null);
                pendingFileCallback = callback;
                try {
                    Intent picker = buildCompliantFilePickerIntent(params);
                    startActivityForResult(picker, FILE_PICKER_REQUEST);
                } catch (SecurityException secErr) {
                    persistPendingCaptureUri(null);
                    pendingFileCallback = null;
                    if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO}, MEDIA_PERMISSION_REQUEST);
                        Toast.makeText(MainActivity.this, "Please allow Camera permission and try again.", Toast.LENGTH_SHORT).show();
                    }
                    callback.onReceiveValue(null);
                } catch (Exception error) {
                    persistPendingCaptureUri(null);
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
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setSupportZoom(false);
        settings.setUseWideViewPort(false);
        settings.setLoadWithOverviewMode(false);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setUserAgentString(settings.getUserAgentString() + " BanterLoreAndroid/1.0");
        webView.setLayerType(View.LAYER_TYPE_HARDWARE, null);

        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.FORCE_DARK)) {
            androidx.webkit.WebSettingsCompat.setForceDark(settings, androidx.webkit.WebSettingsCompat.FORCE_DARK_OFF);
        }
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.FORCE_DARK_STRATEGY)) {
            androidx.webkit.WebSettingsCompat.setForceDarkStrategy(settings, androidx.webkit.WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING);
        }

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);
        NotificationHelper.createNotificationChannels(this);
        splashHandler.postDelayed(this::requestNativePermissions, 3200L);
        registerUploadCompletionReceiver();
        registerBackNavigationCallback();
        WorkUploadScheduler.scheduleNotificationPolling(this);
        InstallReferrerHelper.INSTANCE.checkOnce(this, deferredRoute -> {
            runOnUiThread(() -> {
                if (deferredRoute != null && !deferredRoute.trim().isEmpty()) {
                    if (pendingNotificationRoute == null || pendingNotificationRoute.trim().isEmpty()) {
                        pendingNotificationRoute = deferredRoute;
                        executeRouteNavigation(deferredRoute);
                    }
                }
            });
            return kotlin.Unit.INSTANCE;
        });
        webView.loadUrl("https://appassets.androidplatform.net/");
        handleAuthIntent(getIntent());
        deliverNotificationRoute(getIntent());
        if (pendingNotificationRoute == null) {
            String savedDeferred = InstallReferrerHelper.peekPendingRoute(this);
            if (savedDeferred != null && !savedDeferred.trim().isEmpty()) {
                pendingNotificationRoute = savedDeferred;
            }
        }
        PlayStoreUpdateManager.INSTANCE.checkForUpdates(this);
    }

    private void registerUploadCompletionReceiver() {
        uploadCompletionReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                deliverCompletedWorkUploads();
            }
        };
        ContextCompat.registerReceiver(
                this,
                uploadCompletionReceiver,
                new IntentFilter(UploadWorker.ACTION_UPLOAD_COMPLETED),
                ContextCompat.RECEIVER_NOT_EXPORTED
        );
        uploadProgressReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (webView == null || intent == null) return;
                try {
                    JSONObject detail = new JSONObject();
                    String uId = intent.getStringExtra("upload_id");
                    detail.put("id", uId);
                    detail.put("uploadId", uId);
                    detail.put("channel", intent.getStringExtra("channel"));
                    detail.put("mediaType", intent.getStringExtra("media_type"));
                    detail.put("title", intent.getStringExtra("title"));
                    detail.put("progress", intent.getIntExtra("progress", 0));
                    detail.put("status", intent.getStringExtra("status"));
                    String err = intent.getStringExtra("error");
                    if (err != null) detail.put("error", err);
                    final String safeDetail = JSONObject.quote(detail.toString());
                    webView.evaluateJavascript(
                            "(function(){try{var d=JSON.parse(" + safeDetail + ");" +
                                    "window.dispatchEvent(new CustomEvent('banterlore:upload-progress',{detail:d}));" +
                                    "}catch(e){}})()",
                            null
                    );
                } catch (Exception ignored) {}
            }
        };
        ContextCompat.registerReceiver(
                this,
                uploadProgressReceiver,
                new IntentFilter(UploadWorker.ACTION_UPLOAD_PROGRESS),
                ContextCompat.RECEIVER_NOT_EXPORTED
        );
    }

    private void deliverCompletedWorkUploads() {
        if (webView == null) return;
        SharedPreferences prefs = getSharedPreferences(UploadWorker.PREFS_UPLOAD_EVENTS, Context.MODE_PRIVATE);
        String raw = prefs.getString(UploadWorker.KEY_COMPLETED_EVENTS, "[]");
        if (raw == null || raw.equals("[]")) return;
        try {
            JSONArray arr = new JSONArray(raw);
            if (arr.length() == 0) return;
            prefs.edit().putString(UploadWorker.KEY_COMPLETED_EVENTS, "[]").apply();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String postJson = item.optString("postJson", "{}");
                String uId = item.optString("uploadId", "");
                String safeJson = JSONObject.quote(postJson);
                String safeUploadId = JSONObject.quote(uId);
                webView.evaluateJavascript(
                        "(function(){try{var p=JSON.parse(" + safeJson + "),u=" + safeUploadId + ";" +
                                "window.dispatchEvent(new CustomEvent('banterlore:post-uploaded',{detail:{post:p,uploadId:u}}));" +
                                "window.dispatchEvent(new CustomEvent('banterlore-post-created',{detail:{post:p,uploadId:u}}));" +
                                "}catch(e){}})()",
                        null
                );
            }
        } catch (Exception e) {
            Log.w("BanterLoreWork", "deliverCompletedWorkUploads error: " + e.getMessage());
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAuthIntent(intent);
        deliverNotificationRoute(intent);
    }

    private void requestNativePermissions() {
        List<String> needed = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (Build.VERSION.SDK_INT >= 23) {
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.CAMERA);
            }
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.RECORD_AUDIO);
            }
        }
        if (!needed.isEmpty()) {
            requestPermissions(needed.toArray(new String[0]), MEDIA_PERMISSION_REQUEST);
        }
    }

    private void handleWebPermissionRequest(final PermissionRequest request) {
        String[] requestedResources = request.getResources();
        if (requestedResources == null || requestedResources.length == 0) {
            request.deny();
            return;
        }
        List<String> missingAndroidPerms = new ArrayList<>();
        for (String res : requestedResources) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res)) {
                if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    if (!missingAndroidPerms.contains(Manifest.permission.CAMERA)) {
                        missingAndroidPerms.add(Manifest.permission.CAMERA);
                    }
                }
            } else if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)) {
                if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    if (!missingAndroidPerms.contains(Manifest.permission.RECORD_AUDIO)) {
                        missingAndroidPerms.add(Manifest.permission.RECORD_AUDIO);
                    }
                }
            }
        }
        if (missingAndroidPerms.isEmpty()) {
            try {
                request.grant(requestedResources);
            } catch (Exception e) {
                Log.w("BanterLoreWeb", "Error granting web permission: " + e.getMessage());
            }
        } else {
            if (pendingWebPermissionRequest != null) {
                try {
                    pendingWebPermissionRequest.deny();
                } catch (Exception ignored) {}
            }
            pendingWebPermissionRequest = request;
            if (Build.VERSION.SDK_INT >= 23) {
                requestPermissions(missingAndroidPerms.toArray(new String[0]), WEB_PERMISSION_REQUEST);
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == WEB_PERMISSION_REQUEST && pendingWebPermissionRequest != null) {
            PermissionRequest req = pendingWebPermissionRequest;
            pendingWebPermissionRequest = null;
            List<String> grantedResources = new ArrayList<>();
            for (String res : req.getResources()) {
                if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res)) {
                    if (Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        grantedResources.add(res);
                    }
                } else if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(res)) {
                    if (Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                        grantedResources.add(res);
                    }
                } else {
                    grantedResources.add(res);
                }
            }
            try {
                if (!grantedResources.isEmpty()) {
                    req.grant(grantedResources.toArray(new String[0]));
                } else {
                    req.deny();
                }
            } catch (Exception e) {
                Log.w("BanterLoreWeb", "Error resolving pending web permission: " + e.getMessage());
            }
        } else if (requestCode == NATIVE_CAMERA_PERM_REQUEST) {
            boolean camOk = Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
            if (camOk) {
                launchNativeCameraActivity(pendingNativeCameraMode, pendingNativeCameraTarget);
            } else {
                Toast.makeText(this, "Camera permission is required to record video or take photos.", Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == NATIVE_LIVE_PERM_REQUEST) {
            boolean camOk = Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
            boolean micOk = Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            if (camOk && micOk) {
                activateNativeLivePreview(pendingLivePreviewFacing);
            } else {
                Toast.makeText(this, "Camera & Microphone permissions are required to Go Live.", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void deliverNotificationRoute(@Nullable Intent intent) {
        if (intent == null) return;
        String route = resolveDeepLinkRoute(intent);
        if (route == null || route.trim().isEmpty()) return;

        pendingNotificationRoute = route;
        executeRouteNavigation(route);
        intent.removeExtra("notification_route");
        intent.removeExtra("route");
        intent.removeExtra("url");
        intent.setData(null);
    }

    private String resolveDeepLinkRoute(@Nullable Intent intent) {
        if (intent == null) return null;

        // 1. Check explicit extras
        String route = intent.getStringExtra("notification_route");
        if (route == null || route.trim().isEmpty()) {
            route = intent.getStringExtra("route");
        }
        if (route == null || route.trim().isEmpty()) {
            route = intent.getStringExtra("url");
        }
        if (route != null && !route.trim().isEmpty()) {
            String sanitized = sanitizeRouteString(route);
            captureInviteRefFromRoute(sanitized);
            return sanitized;
        }

        // 2. Resolve URI data (from WhatsApp, external browser, or custom scheme)
        Uri data = intent.getData();
        if (data == null) return null;

        String scheme = data.getScheme();
        if (scheme == null) return null;

        // Custom scheme: banterlore://...
        if ("banterlore".equalsIgnoreCase(scheme)) {
            String host = data.getHost();
            if (host == null) host = "";
            String path = data.getPath() != null ? data.getPath() : "";
            String query = data.getQuery();
            String qSuffix = (query != null && !query.trim().isEmpty()) ? ("?" + query) : "";

            if ("open".equalsIgnoreCase(host)) {
                String r = data.getQueryParameter("route");
                if (r != null && !r.trim().isEmpty()) {
                    String s = sanitizeRouteString(r);
                    captureInviteRefFromRoute(s);
                    return s;
                }
            }
            if ("auth-callback".equalsIgnoreCase(host) || "native-feed".equalsIgnoreCase(host)) {
                return null;
            }
            if ("home".equalsIgnoreCase(host)) {
                return "/" + qSuffix;
            }
            if ("profile".equalsIgnoreCase(host)) {
                return sanitizeRouteString("/user" + path + qSuffix);
            }
            String combined = "/" + host + path + qSuffix;
            String normalized = sanitizeRouteString(combined);
            captureInviteRefFromRoute(normalized);
            return normalized;
        }

        // HTTP / HTTPS App Links (e.g. https://banterlore.app/post/xyz or /join?ref=...)
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
            String path = data.getPath();
            String query = data.getQuery();
            if (path == null || path.isEmpty() || "/".equals(path)) {
                String postParam = data.getQueryParameter("post");
                if (postParam != null && !postParam.trim().isEmpty()) {
                    return "/post/" + postParam.trim();
                }
                String songParam = data.getQueryParameter("song");
                if (songParam != null && !songParam.trim().isEmpty()) {
                    return "/song/" + songParam.trim();
                }
                String refParam = data.getQueryParameter("ref");
                if (refParam != null && !refParam.trim().isEmpty()) {
                    InstallReferrerHelper.setPendingInviteRef(this, refParam.trim());
                    return "/join?ref=" + Uri.encode(refParam.trim());
                }
                return "/";
            }
            String raw = (query != null && !query.trim().isEmpty()) ? (path + "?" + query) : path;
            String normalized = sanitizeRouteString(raw);
            captureInviteRefFromRoute(normalized);
            return normalized;
        }

        return null;
    }

    private void captureInviteRefFromRoute(@Nullable String route) {
        if (route == null || route.trim().isEmpty()) return;
        try {
            Uri parsed = Uri.parse("https://banterlore.app" + (route.startsWith("/") ? route : "/" + route));
            String ref = parsed.getQueryParameter("ref");
            if (ref != null && !ref.trim().isEmpty()) {
                InstallReferrerHelper.setPendingInviteRef(this, ref.trim());
            }
        } catch (Exception ignored) {}
    }

    private static String sanitizeRouteString(String r) {
        String trimmed = r.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            try {
                Uri parsed = Uri.parse(trimmed);
                String p = parsed.getPath();
                String q = parsed.getQuery();
                if (p == null || p.isEmpty()) p = "/";
                trimmed = (q != null && !q.isEmpty()) ? (p + "?" + q) : p;
            } catch (Exception ignored) {}
        }
        if (!trimmed.startsWith("/")) {
            trimmed = "/" + trimmed;
        }
        if (trimmed.startsWith("/s/profile/")) {
            return "/user/" + trimmed.substring("/s/profile/".length());
        }
        if (trimmed.startsWith("/s/post/")) {
            return "/post/" + trimmed.substring("/s/post/".length());
        }
        if (trimmed.startsWith("/s/song/")) {
            return "/song/" + trimmed.substring("/s/song/".length());
        }
        if (trimmed.startsWith("/s/comic/")) {
            return "/comic/" + trimmed.substring("/s/comic/".length());
        }
        if (trimmed.startsWith("/s/group/")) {
            String rest = trimmed.substring("/s/group/".length());
            int qIdx = rest.indexOf('?');
            String gid = qIdx >= 0 ? rest.substring(0, qIdx) : rest;
            String codeSuffix = "";
            if (qIdx >= 0) {
                try {
                    Uri qUri = Uri.parse("https://banterlore.app/?" + rest.substring(qIdx + 1));
                    String code = qUri.getQueryParameter("code");
                    if (code != null && !code.trim().isEmpty()) {
                        codeSuffix = "&code=" + Uri.encode(code.trim());
                    }
                } catch (Exception ignored) {}
            }
            return "/messages?group_invite=" + Uri.encode(gid) + codeSuffix;
        }
        if (trimmed.startsWith("/profile/")) {
            return "/user/" + trimmed.substring("/profile/".length());
        }
        return trimmed;
    }

    public void executeRouteNavigation(String route) {
        if (webView == null || route == null || route.trim().isEmpty()) return;
        final String targetRoute = sanitizeRouteString(route);
        captureInviteRefFromRoute(targetRoute);
        final String safe = JSONObject.quote(targetRoute);

        if (targetRoute.contains("/live") || targetRoute.contains("live-hub")) {
            isWatchingLiveStream = true;
        } else {
            isWatchingLiveStream = false;
        }

        String js = "(function(){" +
                "var p=" + safe + ";" +
                "if(!p) return;" +
                "try {" +
                "  var current = window.location.pathname + window.location.search;" +
                "  if(current === p) { window.__banterLorePendingRoute = null; return; }" +
                "  window.__banterLorePreviousRoute = current;" +
                "  try { sessionStorage.setItem('banterlore_deep_link_origin', current); } catch(e0) {}" +
                "  if(typeof window.__banterLoreNavigate === 'function') {" +
                "    window.__banterLorePendingRoute = null;" +
                "    window.__banterLoreNavigate(p);" +
                "  } else {" +
                "    window.__banterLorePendingRoute = p;" +
                "    window.dispatchEvent(new CustomEvent('banterlore:navigate', {detail: {route: p}}));" +
                "  }" +
                "} catch(e) {" +
                "  window.__banterLorePendingRoute = p;" +
                "}" +
                "})();";
        webView.evaluateJavascript(js, null);
    }

    @Nullable
    private Uri createTempCaptureUri(String prefix, String extension) {
        try {
            File dir = new File(getCacheDir(), "camera");
            if (!dir.exists()) dir.mkdirs();
            File tempFile = File.createTempFile(prefix + System.currentTimeMillis() + "_", extension, dir);
            return FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", tempFile);
        } catch (Exception e) {
            Log.w("BanterLoreCapture", "Could not create temp capture URI: " + e.getMessage());
            return null;
        }
    }

    private void persistPendingCaptureUri(@Nullable Uri uri) {
        pendingCaptureUri = uri;
        try {
            SharedPreferences.Editor ed = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE).edit();
            if (uri != null) {
                ed.putString("pending_capture_uri", uri.toString());
            } else {
                ed.remove("pending_capture_uri");
            }
            ed.apply();
        } catch (Exception ignored) {}
    }

    private boolean isNonEmptyUri(@Nullable Uri uri) {
        if (uri == null) return false;
        try (android.content.res.AssetFileDescriptor afd = getContentResolver().openAssetFileDescriptor(uri, "r")) {
            return afd != null && afd.getLength() > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private Intent buildCompliantFilePickerIntent(@Nullable WebChromeClient.FileChooserParams params) {
        persistPendingCaptureUri(null);
        String[] acceptTypes = params != null ? params.getAcceptTypes() : null;
        boolean allowMultiple = params != null && params.getMode() == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE;
        boolean captureEnabled = params != null && params.isCaptureEnabled();

        boolean hasImage = false;
        boolean hasVideo = false;
        boolean hasNonVisualType = false;

        if (acceptTypes != null) {
            for (String raw : acceptTypes) {
                if (raw == null) continue;
                for (String token : raw.split(",")) {
                    String t = token.trim().toLowerCase(java.util.Locale.US);
                    if (t.isEmpty()) continue;
                    if (t.startsWith("image/") || t.equals(".jpg") || t.equals(".jpeg") || t.equals(".png")
                            || t.equals(".webp") || t.equals(".gif") || t.equals(".heic") || t.equals(".avif")) {
                        hasImage = true;
                    } else if (t.startsWith("video/") || t.equals(".mp4") || t.equals(".mov")
                            || t.equals(".webm") || t.equals(".mkv")) {
                        hasVideo = true;
                    } else {
                        hasNonVisualType = true;
                    }
                }
            }
        }

        if (captureEnabled && hasVideo && !hasImage) {
            Intent videoIntent = new Intent(MediaStore.ACTION_VIDEO_CAPTURE);
            Uri captureUri = createTempCaptureUri("chat_vid_", ".mp4");
            if (captureUri != null) {
                persistPendingCaptureUri(captureUri);
                videoIntent.putExtra(MediaStore.EXTRA_OUTPUT, captureUri);
                videoIntent.setClipData(ClipData.newRawUri("", captureUri));
                videoIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            }
            if (videoIntent.resolveActivity(getPackageManager()) != null) {
                return videoIntent;
            }
            persistPendingCaptureUri(null);
        }

        if (captureEnabled && hasImage && !hasVideo) {
            Intent imageIntent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
            Uri captureUri = createTempCaptureUri("chat_img_", ".jpg");
            if (captureUri != null) {
                persistPendingCaptureUri(captureUri);
                imageIntent.putExtra(MediaStore.EXTRA_OUTPUT, captureUri);
                imageIntent.setClipData(ClipData.newRawUri("", captureUri));
                imageIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            }
            if (imageIntent.resolveActivity(getPackageManager()) != null) {
                return imageIntent;
            }
            persistPendingCaptureUri(null);
        }

        if ((hasImage || hasVideo) && !hasNonVisualType
                && ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(this)) {
            ActivityResultContracts.PickVisualMedia.VisualMediaType mediaType;
            if (hasImage && hasVideo) {
                mediaType = ActivityResultContracts.PickVisualMedia.ImageAndVideo.INSTANCE;
            } else if (hasVideo) {
                mediaType = ActivityResultContracts.PickVisualMedia.VideoOnly.INSTANCE;
            } else {
                mediaType = ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE;
            }
            PickVisualMediaRequest request = new PickVisualMediaRequest.Builder()
                    .setMediaType(mediaType)
                    .build();
            return allowMultiple
                    ? new ActivityResultContracts.PickMultipleVisualMedia().createIntent(this, request)
                    : new ActivityResultContracts.PickVisualMedia().createIntent(this, request);
        }

        Intent fallback = params != null ? params.createIntent() : new Intent(Intent.ACTION_GET_CONTENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
        if (allowMultiple) {
            fallback.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        }
        return fallback;
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (pendingCaptureUri != null) {
            outState.putString("pending_capture_uri", pendingCaptureUri.toString());
        }
        if (pendingOemCameraUri != null) {
            outState.putString("pending_oem_camera_uri", pendingOemCameraUri.toString());
        }
        if (pendingOemCameraFileName != null) {
            outState.putString("pending_oem_camera_file", pendingOemCameraFileName);
        }
        if (pendingOemCameraMode != null) {
            outState.putString("pending_oem_camera_mode", pendingOemCameraMode);
        }
        if (pendingOemCameraTarget != null) {
            outState.putString("pending_oem_camera_target", pendingOemCameraTarget);
        }
        if (pendingNativeCameraTarget != null) {
            outState.putString("pending_native_camera_target", pendingNativeCameraTarget);
        }
    }

    private void launchNativeCameraActivity(String mode, String target) {
        String cleanMode = (mode != null && mode.equalsIgnoreCase("photo")) ? "photo" : "video";
        String cleanTarget = (target != null && !target.trim().isEmpty()) ? target.trim() : "upload";
        pendingNativeCameraMode = cleanMode;
        pendingNativeCameraTarget = cleanTarget;
        if (Build.VERSION.SDK_INT >= 23) {
            List<String> missing = new ArrayList<>();
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.CAMERA);
            }
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.RECORD_AUDIO);
            }
            if (!missing.isEmpty()) {
                requestPermissions(missing.toArray(new String[0]), NATIVE_CAMERA_PERM_REQUEST);
                return;
            }
        }
        Intent intent = new Intent(MainActivity.this, CameraActivity.class);
        intent.putExtra("launch_mode", cleanMode);
        startActivityForResult(intent, NATIVE_CAMERA_REQUEST);
    }

    private void launchOemSystemCamera(String mode, String target) {
        String cleanMode = (mode != null && mode.equalsIgnoreCase("photo")) ? "photo" : "video";
        pendingOemCameraMode = cleanMode;
        pendingOemCameraTarget = (target != null && !target.trim().isEmpty()) ? target.trim() : "upload";
        try {
            File capturesDir = new File(getCacheDir(), "native_captures");
            if (!capturesDir.exists()) capturesDir.mkdirs();
            String ext = "photo".equals(cleanMode) ? ".jpg" : ".mp4";
            String fname = "bl_oem_" + System.currentTimeMillis() + ext;
            File outFile = new File(capturesDir, fname);
            Uri outUri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", outFile);
            pendingOemCameraUri = outUri;
            pendingOemCameraFileName = fname;

            Intent intent = new Intent("photo".equals(cleanMode)
                    ? MediaStore.ACTION_IMAGE_CAPTURE
                    : MediaStore.ACTION_VIDEO_CAPTURE);
            intent.putExtra(MediaStore.EXTRA_OUTPUT, outUri);
            intent.setClipData(ClipData.newRawUri("", outUri));
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            startActivityForResult(intent, OEM_CAMERA_REQUEST);
        } catch (Exception e) {
            Log.e("BanterLoreCamera", "Unable to open phone camera app", e);
            Toast.makeText(this, "Could not open phone camera app.", Toast.LENGTH_SHORT).show();
        }
    }

    private void deliverNativeCameraResult(String target, String mediaType, List<String> fileNames) {
        if (fileNames == null || fileNames.isEmpty()) return;
        try {
            JSONArray urls = new JSONArray();
            for (String fname : fileNames) {
                if (fname != null && !fname.isEmpty()) {
                    urls.put("https://appassets.androidplatform.net/__native_capture__/" + Uri.encode(fname));
                }
            }
            if (urls.length() == 0) return;
            JSONObject payload = new JSONObject();
            payload.put("target", (target != null && !target.isEmpty()) ? target : "upload");
            payload.put("mediaType", "photo".equalsIgnoreCase(mediaType) ? "photo" : "video");
            payload.put("urls", urls);
            payload.put("captureId", "cap_" + System.currentTimeMillis());
            String quoted = JSONObject.quote(payload.toString());
            runOnUiThread(() -> {
                if (webView == null) return;
                String js = "(function(){try{var d=JSON.parse(" + quoted + ");" +
                        "if(typeof window.__banterLoreOnNativeCameraResult==='function'){" +
                        "  window.__banterLorePendingNativeCameraResult=null;" +
                        "  window.__banterLoreOnNativeCameraResult(d);" +
                        "}else{" +
                        "  window.__banterLorePendingNativeCameraResult=d;" +
                        "}" +
                        "window.dispatchEvent(new CustomEvent('banterlore:native-camera-result',{detail:d}));" +
                        "}catch(e){console.warn('nativeCameraResult err',e);}})()";
                webView.evaluateJavascript(js, null);
            });
        } catch (Exception e) {
            Log.e("BanterLoreCamera", "deliverNativeCameraResult error", e);
        }
    }

    private void dispatchNativeLiveP2PSignal(JSONObject signal) {
        if (signal == null || webView == null) return;
        final String quoted = JSONObject.quote(signal.toString());
        runOnUiThread(() -> {
            if (webView == null) return;
            webView.evaluateJavascript(
                    "(function(){try{var s=JSON.parse(" + quoted + ");" +
                            "if(typeof window.__banterLoreOnNativeLiveP2PSignal==='function'){window.__banterLoreOnNativeLiveP2PSignal(s);}" +
                            "}catch(e){}})()",
                    null
            );
        });
    }

    private void activateNativeLivePreview(String facing) {
        String cleanFacing = "environment".equalsIgnoreCase(facing) ? "environment" : "user";
        pendingLivePreviewFacing = cleanFacing;
        if (Build.VERSION.SDK_INT >= 23) {
            List<String> missing = new ArrayList<>();
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.CAMERA);
            }
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.RECORD_AUDIO);
            }
            if (!missing.isEmpty()) {
                requestPermissions(missing.toArray(new String[0]), NATIVE_LIVE_PERM_REQUEST);
                return;
            }
        }
        runOnUiThread(() -> {
            try {
                if (nativeLiveRenderer != null) {
                    nativeLiveRenderer.setVisibility(View.VISIBLE);
                }
                if (webView != null) {
                    webView.setBackgroundColor(Color.TRANSPARENT);
                }
                if (nativeLiveBroadcaster != null && nativeLiveRenderer != null) {
                    nativeLiveBroadcaster.startPreview(nativeLiveRenderer, cleanFacing);
                }
            } catch (Exception e) {
                Log.e("BanterLoreLive", "activateNativeLivePreview error", e);
            }
        });
    }

    private void deactivateNativeLiveBroadcast() {
        runOnUiThread(() -> {
            try {
                if (nativeLiveBroadcaster != null) {
                    nativeLiveBroadcaster.stopAll();
                }
            } catch (Exception ignored) {}
            try {
                if (nativeLiveRenderer != null) {
                    nativeLiveRenderer.setVisibility(View.GONE);
                }
                if (webView != null) {
                    webView.setBackgroundColor(Color.parseColor("#f0f2f5"));
                }
            } catch (Exception ignored) {}
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == NATIVE_CAMERA_REQUEST) {
            if (resultCode == RESULT_OK && data != null) {
                String switchTab = data.getStringExtra("switch_upload_tab");
                if (switchTab != null && !switchTab.isEmpty()) {
                    final String quotedTab = JSONObject.quote(switchTab);
                    runOnUiThread(() -> {
                        if (webView != null) {
                            webView.evaluateJavascript(
                                    "(function(){try{window.dispatchEvent(new CustomEvent('upload-mode-switch',{detail:" + quotedTab + "}));}catch(e){}})()",
                                    null
                            );
                        }
                    });
                    return;
                }
                String oemMode = data.getStringExtra("open_oem_camera");
                if (oemMode != null && !oemMode.isEmpty()) {
                    launchOemSystemCamera(oemMode, pendingNativeCameraTarget);
                    return;
                }
                String mediaType = data.getStringExtra("media_type");
                ArrayList<String> filePaths = data.getStringArrayListExtra("file_paths");
                if (filePaths != null && !filePaths.isEmpty()) {
                    try {
                        File capturesRoot = new File(getCacheDir(), "native_captures").getCanonicalFile();
                        String rootPrefix = capturesRoot.getCanonicalPath() + File.separator;
                        List<String> names = new ArrayList<>();
                        for (String p : filePaths) {
                            if (p == null) continue;
                            File f = new File(p).getCanonicalFile();
                            if (f.exists() && f.length() > 0L && f.getCanonicalPath().startsWith(rootPrefix)) {
                                names.add(f.getName());
                            }
                        }
                        if (!names.isEmpty()) {
                            deliverNativeCameraResult(pendingNativeCameraTarget, mediaType, names);
                        }
                    } catch (Exception e) {
                        Log.e("BanterLoreCamera", "Error collecting native camera files", e);
                    }
                }
            } else if (resultCode == RESULT_CANCELED) {
                runOnUiThread(() -> {
                    if (webView != null) {
                        webView.evaluateJavascript(
                                "(function(){try{window.dispatchEvent(new CustomEvent('banterlore:camera-cancelled'));}catch(e){}})()",
                                null
                        );
                    }
                });
            }
            return;
        }

        if (requestCode == OEM_CAMERA_REQUEST) {
            if (resultCode == RESULT_OK) {
                try {
                    File capturesDir = new File(getCacheDir(), "native_captures").getCanonicalFile();
                    if (!capturesDir.exists()) capturesDir.mkdirs();
                    String deliveredName = null;
                    if (pendingOemCameraFileName != null) {
                        File expected = new File(capturesDir, pendingOemCameraFileName);
                        if (expected.exists() && expected.length() > 0L) {
                            deliveredName = expected.getName();
                        }
                    }
                    if (deliveredName == null && data != null && data.getData() != null) {
                        String ext = "photo".equalsIgnoreCase(pendingOemCameraMode) ? ".jpg" : ".mp4";
                        File dest = new File(capturesDir, "bl_oem_" + System.currentTimeMillis() + ext);
                        try (InputStream is = getContentResolver().openInputStream(data.getData());
                             FileOutputStream fos = new FileOutputStream(dest)) {
                            if (is != null) {
                                byte[] buf = new byte[16384];
                                int len;
                                while ((len = is.read(buf)) > 0) {
                                    fos.write(buf, 0, len);
                                }
                            }
                        }
                        if (dest.exists() && dest.length() > 0L) {
                            deliveredName = dest.getName();
                        }
                    }
                    if (deliveredName != null) {
                        List<String> list = new ArrayList<>();
                        list.add(deliveredName);
                        deliverNativeCameraResult(pendingOemCameraTarget, pendingOemCameraMode, list);
                    }
                } catch (Exception e) {
                    Log.e("BanterLoreCamera", "OEM camera result error", e);
                }
            }
            pendingOemCameraUri = null;
            pendingOemCameraFileName = null;
            return;
        }

        if (requestCode != FILE_PICKER_REQUEST || pendingFileCallback == null) return;
        Uri captureFallback = pendingCaptureUri;
        if (captureFallback == null) {
            String persistedUri = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
                    .getString("pending_capture_uri", null);
            if (persistedUri != null && !persistedUri.isEmpty()) {
                captureFallback = Uri.parse(persistedUri);
            }
        }
        Uri[] results = null;
        if (resultCode == RESULT_OK) {
            if (data != null) {
                ClipData clipData = data.getClipData();
                if (clipData != null && clipData.getItemCount() > 0) {
                    List<Uri> uris = new ArrayList<>();
                    for (int i = 0; i < clipData.getItemCount(); i++) {
                        Uri u = clipData.getItemAt(i).getUri();
                        if (u != null) uris.add(u);
                    }
                    if (!uris.isEmpty()) {
                        results = uris.toArray(new Uri[0]);
                    }
                }
                if (results == null) {
                    results = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
                }
                if (results == null && data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            if (results == null && isNonEmptyUri(captureFallback)) {
                results = new Uri[]{captureFallback};
            }
        }
        persistPendingCaptureUri(null);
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

    public void syncOnboardedNameWithWebClient(WebView view) {
        if (view == null) return;
        SharedPreferences prefs = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE);
        String dName = prefs.getString("display_name", "");
        String uName = prefs.getString("username", "");
        String phoneNum = prefs.getString("phone_number", "");
        if ((dName != null && !dName.isEmpty()) || (uName != null && !uName.isEmpty()) || (phoneNum != null && !phoneNum.isEmpty())) {
            String safeDisplayName = JSONObject.quote(dName != null ? dName : "");
            String safeUsername = JSONObject.quote(uName != null ? uName : "");
            String safePhone = JSONObject.quote(phoneNum != null ? phoneNum : "");
            String script = "(function() {" +
                    "  var dn = " + safeDisplayName + ";" +
                    "  var un = " + safeUsername + ";" +
                    "  var ph = " + safePhone + ";" +
                    "  if (dn) window.__banterLoreOnboardedDisplayName = dn;" +
                    "  if (un) window.__banterLoreOnboardedUsername = un;" +
                    "  if (ph) window.__banterLoreOnboardedPhone = ph;" +
                    "  try {" +
                    "    var localUser = localStorage.getItem('user');" +
                    "    if (localUser) {" +
                    "      var parsed = JSON.parse(localUser);" +
                    "      if (dn && (!parsed.display_name || String(parsed.display_name).toLowerCase() === 'user')) parsed.display_name = dn;" +
                    "      if (un && (!parsed.username || String(parsed.username).toLowerCase() === 'user')) parsed.username = un;" +
                    "      if (ph && !parsed.phone_number) parsed.phone_number = ph;" +
                    "      localStorage.setItem('user', JSON.stringify(parsed));" +
                    "    }" +
                    "  } catch(e) {}" +
                    "})();";
            view.evaluateJavascript(script, null);
        }
    }

    private void registerBackNavigationCallback() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backInvokedCallback = this::handleHardwareBackPress;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    backInvokedCallback
            );
        }
    }

    private void handleHardwareBackPress() {
        if (webView != null) {
            webView.evaluateJavascript("(function(){" +
                "try {" +
                "  if (typeof window.__banterLoreHandleHardwareBack === 'function') {" +
                "    return window.__banterLoreHandleHardwareBack();" +
                "  }" +
                "  var cur = window.location.pathname;" +
                "  if (cur !== '/' && cur !== '') {" +
                "    var origin = window.__banterLorePreviousRoute || sessionStorage.getItem('banterlore_deep_link_origin');" +
                "    if (origin && origin !== cur) {" +
                "      window.__banterLorePreviousRoute = null;" +
                "      sessionStorage.removeItem('banterlore_deep_link_origin');" +
                "      window.history.pushState({}, '', origin);" +
                "      window.dispatchEvent(new PopStateEvent('popstate'));" +
                "      return 'handled';" +
                "    }" +
                "    window.history.pushState({}, '', '/');" +
                "    window.dispatchEvent(new PopStateEvent('popstate'));" +
                "    return 'handled';" +
                "  }" +
                "} catch(e) {}" +
                "return 'exit';" +
            "})()", result -> {
                String clean = result != null ? result.replace("\"", "") : "exit";
                if ("exit".equals(clean)) {
                    moveTaskToBack(true);
                }
            });
        } else {
            moveTaskToBack(true);
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        handleHardwareBackPress();
    }

    @Override
    protected void onPause() {
        boolean inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode();
        if (webView != null && !inPip && splashDismissed) {
            webView.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onStop() {
        boolean inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode();
        if (webView != null && !inPip && splashDismissed) {
            webView.onPause();
        }
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
            syncOnboardedNameWithWebClient(webView);
            deliverCompletedWorkUploads();
        }
        PlayStoreUpdateManager.INSTANCE.checkForUpdates(this);
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        // STRICT REQUIREMENT: Only livestreams can enter Picture-in-Picture mode!
        if (isWatchingLiveStream && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            enterLivestreamPictureInPicture();
        }
    }

    private void syncAutoEnterPiPState(boolean enabled) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                PictureInPictureParams params = new PictureInPictureParams.Builder()
                        .setAspectRatio(new Rational(9, 16))
                        .setAutoEnterEnabled(enabled)
                        .setSeamlessResizeEnabled(true)
                        .build();
                setPictureInPictureParams(params);
            } catch (Exception e) {
                Log.w("BanterLorePiP", "syncAutoEnterPiPState notice: " + e.getMessage());
            }
        }
    }

    public void enterLivestreamPictureInPicture() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                PictureInPictureParams.Builder pipBuilder = new PictureInPictureParams.Builder();
                Rational aspectRatio = new Rational(9, 16);
                pipBuilder.setAspectRatio(aspectRatio);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    pipBuilder.setAutoEnterEnabled(true);
                    pipBuilder.setSeamlessResizeEnabled(true);
                }
                enterPictureInPictureMode(pipBuilder.build());
            } catch (Exception e) {
                Log.e("BanterLorePiP", "Error entering PiP mode for Livestream: " + e.getMessage());
            }
        }
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
        if (webView != null) {
            if (isInPictureInPictureMode) {
                webView.onResume();
            }
            webView.evaluateJavascript(
                "(function(){window.__banterLoreInPiP=" + isInPictureInPictureMode + ";" +
                        "document.body.classList.toggle('banterlore-pip-mode'," + isInPictureInPictureMode + ");" +
                        "window.dispatchEvent(new CustomEvent('banterlore:pip-change',{detail:{inPiP:" + isInPictureInPictureMode + "}}));" +
                        "})()",
                null
            );
        }
    }

    void scheduleSplashDismissalOnAppReady() {
        if (splashDismissed || splashContainer == null) return;
        checkReactMountedAndDismiss(0);
    }

    private void checkReactMountedAndDismiss(int attempt) {
        if (splashDismissed || splashContainer == null) return;
        if (webView == null || attempt >= 18) {
            dismissSplashScreen();
            return;
        }
        webView.evaluateJavascript(
                "(function(){try{var r=document.getElementById('root');return !!(r&&r.children.length>0&&!document.querySelector('#root .bl-boot-splash'));}catch(e){return false;}})()",
                res -> {
                    boolean mounted = "true".equals(res);
                    if (mounted) {
                        long elapsed = SystemClock.elapsedRealtime() - splashStartElapsedMs;
                        long minSplashMs = 1200L;
                        long remaining = Math.max(0L, minSplashMs - elapsed);
                        splashHandler.postDelayed(this::dismissSplashScreen, remaining);
                    } else {
                        splashHandler.postDelayed(() -> checkReactMountedAndDismiss(attempt + 1), 150L);
                    }
                }
        );
    }

    private void dismissSplashScreen() {
        if (splashDismissed) return;
        splashDismissed = true;
        splashHandler.removeCallbacksAndMessages(null);

        getWindow().setStatusBarColor(Color.parseColor("#f0f2f5"));
        getWindow().setNavigationBarColor(Color.parseColor("#f0f2f5"));
        WindowInsetsControllerCompat insetsController = new WindowInsetsControllerCompat(getWindow(), getWindow().getDecorView());
        insetsController.setAppearanceLightStatusBars(true);
        insetsController.setAppearanceLightNavigationBars(true);

        if (splashContainer == null) return;
        splashContainer.animate()
                .alpha(0f)
                .setDuration(350L)
                .withEndAction(() -> {
                    if (splashLogo != null) {
                        splashLogo.clearAnimation();
                    }
                    if (splashContainer != null) {
                        splashContainer.setVisibility(View.GONE);
                    }
                })
                .start();
    }

    @Override
    protected void onDestroy() {
        splashHandler.removeCallbacksAndMessages(null);
        if (uploadCompletionReceiver != null) {
            try {
                unregisterReceiver(uploadCompletionReceiver);
            } catch (Exception ignored) {}
            uploadCompletionReceiver = null;
        }
        if (uploadProgressReceiver != null) {
            try {
                unregisterReceiver(uploadProgressReceiver);
            } catch (Exception ignored) {}
            uploadProgressReceiver = null;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backInvokedCallback != null) {
            try {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backInvokedCallback);
            } catch (Exception ignored) {}
            backInvokedCallback = null;
        }
        PlayStoreUpdateManager.INSTANCE.unregister(this);
        if (nativeLiveBroadcaster != null) {
            try {
                nativeLiveBroadcaster.release();
            } catch (Exception ignored) {}
            nativeLiveBroadcaster = null;
        }
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.onPause();
            } catch (Exception ignored) {}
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
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (uri != null) {
                String scheme = uri.getScheme();
                String host = uri.getHost();
                if ("mailto".equalsIgnoreCase(scheme) || "tel".equalsIgnoreCase(scheme)) {
                    try {
                        Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        view.getContext().startActivity(intent);
                    } catch (Exception e) {
                        Log.w("BanterLoreBridge", "Cannot open scheme: " + scheme, e);
                    }
                    return true;
                }
                // External browser links (e.g., https://banterlore.app/menu for buying coins)
                // should open in the user's browser so livestream PiP activates cleanly.
                if (request.isForMainFrame()
                        && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                        && host != null
                        && !"appassets.androidplatform.net".equalsIgnoreCase(host)) {
                    try {
                        Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        view.getContext().startActivity(intent);
                        return true;
                    } catch (Exception e) {
                        Log.w("BanterLoreBridge", "Cannot open external link: " + uri, e);
                    }
                }
            }
            return false;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            Uri url = request.getUrl();
            String path = url != null ? url.getPath() : "";

            if ("OPTIONS".equalsIgnoreCase(request.getMethod())) {
                Map<String, String> headers = new HashMap<>();
                headers.put("Access-Control-Allow-Origin", "*");
                headers.put("Access-Control-Allow-Methods", "GET, POST, PATCH, PUT, DELETE, OPTIONS, HEAD");
                headers.put("Access-Control-Allow-Headers", "*");
                return new WebResourceResponse("text/plain", "UTF-8", 200, "OK", headers, new ByteArrayInputStream(new byte[0]));
            }

            // Supply default platform economy parameters and exchange rates for missing backend tables
            if (path != null) {
                if (path.contains("platform_economy_settings")) {
                    String json = "{\"coin_to_ksh\":2,\"gift_receiver_percent\":90,\"song_unlock_cost_coins\":0.25,\"song_owner_share_coins\":0.2,\"movie_creator_pool_percent\":90,\"withdrawal_fee_percent\":0,\"withdrawal_fee_flat_ksh\":0,\"withdrawal_mpesa_fee_percent\":0,\"withdrawal_bank_fee_percent\":0,\"withdrawal_paypal_fee_percent\":0}";
                    String accept = request.getRequestHeaders() != null ? request.getRequestHeaders().get("Accept") : "";
                    if (accept != null && !accept.contains("vnd.pgrst.object")) {
                        json = "[" + json + "]";
                    }
                    Map<String, String> headers = new HashMap<>();
                    headers.put("Content-Type", "application/json");
                    headers.put("Access-Control-Allow-Origin", "*");
                    headers.put("Access-Control-Allow-Methods", "GET, POST, PATCH, PUT, DELETE, OPTIONS, HEAD");
                    headers.put("Access-Control-Allow-Headers", "*");
                    return new WebResourceResponse("application/json", "UTF-8", 200, "OK", headers,
                            new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
                }

                if (path.contains("exchange_rates")) {
                    String currency = url != null ? url.getQueryParameter("currency_code") : null;
                    if (currency == null || currency.isEmpty()) currency = "USD";
                    currency = currency.replace("eq.", "").trim().toUpperCase(java.util.Locale.US);
                    double rate = getFallbackRatePerKsh(currency);
                    String json = "{\"currency_code\":\"" + currency + "\",\"rate_per_ksh\":" + rate + "}";
                    String accept = request.getRequestHeaders() != null ? request.getRequestHeaders().get("Accept") : "";
                    if (accept != null && !accept.contains("vnd.pgrst.object")) {
                        json = "[" + json + "]";
                    }
                    Map<String, String> headers = new HashMap<>();
                    headers.put("Content-Type", "application/json");
                    headers.put("Access-Control-Allow-Origin", "*");
                    headers.put("Access-Control-Allow-Methods", "GET, POST, PATCH, PUT, DELETE, OPTIONS, HEAD");
                    headers.put("Access-Control-Allow-Headers", "*");
                    return new WebResourceResponse("application/json", "UTF-8", 200, "OK", headers,
                            new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
                }

                if (path.contains("exchange-rates")) {
                    String json = "{\"success\":true,\"base\":\"KES\",\"rates\":{\"KES\":1.0,\"USD\":0.00775,\"EUR\":0.00715,\"GBP\":0.00610,\"NGN\":12.40,\"GHS\":0.120,\"ZAR\":0.140,\"UGX\":28.60,\"TZS\":20.80,\"RWF\":10.60,\"ETB\":0.94,\"EGP\":0.38,\"MAD\":0.077,\"XAF\":4.68,\"XOF\":4.68,\"ZMW\":0.21,\"BWP\":0.105,\"NAD\":0.140,\"MZN\":0.495,\"AOA\":7.05,\"CDF\":22.0,\"CAD\":0.0108,\"AUD\":0.0118,\"MXN\":0.155,\"BRL\":0.044,\"ARS\":7.80,\"COP\":33.0,\"CLP\":7.50,\"JMD\":1.22,\"SEK\":0.083,\"CHF\":0.0068,\"INR\":0.655,\"JPY\":1.18,\"AED\":0.0285}}";
                    Map<String, String> headers = new HashMap<>();
                    headers.put("Content-Type", "application/json");
                    headers.put("Access-Control-Allow-Origin", "*");
                    headers.put("Access-Control-Allow-Methods", "GET, POST, PATCH, PUT, DELETE, OPTIONS, HEAD");
                    headers.put("Access-Control-Allow-Headers", "*");
                    return new WebResourceResponse("application/json", "UTF-8", 200, "OK", headers,
                            new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)));
                }
            }

            WebResourceResponse response = loader.shouldInterceptRequest(request.getUrl());
            if (response != null) {
                Map<String, String> headers = response.getResponseHeaders();
                if (headers == null) {
                    headers = new HashMap<>();
                } else {
                    headers = new HashMap<>(headers);
                }
                headers.put("Access-Control-Allow-Origin", "*");
                headers.put("Access-Control-Allow-Methods", "GET, POST, PATCH, PUT, DELETE, OPTIONS, HEAD");
                headers.put("Access-Control-Allow-Headers", "*");
                response.setResponseHeaders(headers);
            }
            return response;
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            super.onReceivedError(view, request, error);
            Log.d("BanterLoreWeb", "Resource status on " + request.getUrl() + ": " + error.getDescription());
        }

        @Override
        public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
            super.onReceivedHttpError(view, request, errorResponse);
            Log.d("BanterLoreWeb", "HTTP status on " + request.getUrl() + " status: " + errorResponse.getStatusCode());
        }

        @Override
        public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail detail) {
            Log.w("BanterLoreWeb", "WebView renderer process exited; recovering gracefully.");
            try {
                if (view != null && view.getContext() instanceof MainActivity) {
                    MainActivity activity = (MainActivity) view.getContext();
                    activity.runOnUiThread(() -> {
                        try {
                            activity.recreate();
                        } catch (Exception ignored) {}
                    });
                }
            } catch (Exception ignored) {}
            return true;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            Log.d("BanterLoreWeb", "Page finished loading: " + url);
            MainActivity activity = (MainActivity) view.getContext();
            if (url != null) {
                if (url.contains("/live") || url.contains("live-hub")) {
                    activity.isWatchingLiveStream = true;
                } else if (url.contains("/explore") || url.contains("/feed") || url.contains("/profile") || url.contains("/messages")) {
                    activity.isWatchingLiveStream = false;
                }
            }
            activity.scheduleSplashDismissalOnAppReady();
            activity.deliverPendingAuthCallback();
            activity.syncOnboardedNameWithWebClient(view);
            view.postDelayed(activity::deliverCompletedWorkUploads, 600);
            String routeToDeliver = activity.pendingNotificationRoute;
            if (routeToDeliver == null || routeToDeliver.trim().isEmpty()) {
                routeToDeliver = InstallReferrerHelper.peekPendingRoute(activity);
            }
            if (routeToDeliver != null && !routeToDeliver.trim().isEmpty()) {
                final String finalRoute = routeToDeliver;
                activity.pendingNotificationRoute = null;
                InstallReferrerHelper.consumePendingRoute(activity);
                view.postDelayed(() -> activity.executeRouteNavigation(finalRoute), 450);
            }
            String script = "(function() {" +
                "if (window.__banterLoreNativeEnhancementsActive) return;" +
                "window.__banterLoreNativeEnhancementsActive = true;" +
                "document.addEventListener('click', function(e) {" +
                "  var backdrop = e.target.closest('[role=\"dialog\"], .modal, .dropdown-menu, [data-modal], [data-menu], .fixed.inset-0');" +
                "  if (backdrop && (e.target === backdrop || e.target.classList.contains('bg-black/50') || e.target.classList.contains('bg-black/70') || e.target.classList.contains('bg-neutral-950/80'))) {" +
                "    var closeBtn = backdrop.querySelector('button[aria-label*=\"Close\"], button.close, svg, .close-btn');" +
                "    if (closeBtn) { closeBtn.click(); } else { backdrop.style.display = 'none'; }" +
                "  }" +
                "}, true);" +
                "window.addEventListener('keydown', function(e) {" +
                "  if (e.key === 'Escape') {" +
                "    window.dispatchEvent(new CustomEvent('banterlore-hierarchical-back'));" +
                "    document.querySelectorAll('[role=\"dialog\"], .modal, .dropdown-menu').forEach(function(m) { m.style.display = 'none'; });" +
                "  }" +
                "});" +
                "console.log('BanterLore Native UI Enhancements Enforced');" +
                "})();";
            view.evaluateJavascript(script, null);
        }

        private static double getFallbackRatePerKsh(String code) {
            switch (code) {
                case "KES": return 1.0;
                case "NGN": return 12.40;
                case "GHS": return 0.120;
                case "ZAR": return 0.140;
                case "UGX": return 28.60;
                case "TZS": return 20.80;
                case "RWF": return 10.60;
                case "ETB": return 0.94;
                case "EGP": return 0.38;
                case "MAD": return 0.077;
                case "XAF":
                case "XOF": return 4.68;
                case "ZMW": return 0.21;
                case "BWP": return 0.105;
                case "NAD": return 0.140;
                case "MZN": return 0.495;
                case "AOA": return 7.05;
                case "CDF": return 22.0;
                case "CAD": return 0.0108;
                case "AUD": return 0.0118;
                case "GBP": return 0.00610;
                case "EUR": return 0.00715;
                case "INR": return 0.655;
                case "JPY": return 1.18;
                case "MXN": return 0.155;
                case "BRL": return 0.044;
                case "AED": return 0.0285;
                default: return 0.00775;
            }
        }
    }

    /** Native bridge surface provided to the BanterLore web client. */
    private final class AndroidBridge {
        @JavascriptInterface
        public boolean isAndroidApp() {
            return true;
        }

        @JavascriptInterface
        public void copyToClipboard(String text) {
            runOnUiThread(() -> {
                try {
                    ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    ClipData clip = ClipData.newPlainText("BanterLore", text);
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(clip);
                    }
                    Toast.makeText(MainActivity.this, "Copied to clipboard: " + text, Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Log.e("BanterLoreBridge", "copyToClipboard error: " + e.getMessage());
                }
            });
        }

        @JavascriptInterface
        public void setWatchingLiveStream(boolean isWatching) {
            MainActivity.this.isWatchingLiveStream = isWatching;
            runOnUiThread(() -> syncAutoEnterPiPState(isWatching));
        }

        @JavascriptInterface
        public boolean isWatchingLiveStream() {
            return MainActivity.this.isWatchingLiveStream;
        }

        @JavascriptInterface
        public void enterLiveStreamPiP() {
            runOnUiThread(() -> {
                if (MainActivity.this.isWatchingLiveStream) {
                    MainActivity.this.enterLivestreamPictureInPicture();
                }
            });
        }

        @JavascriptInterface
        public void openWebCoinTopUp() {
            runOnUiThread(() -> {
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://banterlore.app/menu"));
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(intent);
                } catch (Exception e) {
                    Log.e("BanterLoreBridge", "Error opening web coin top-up: " + e.getMessage());
                }
            });
        }

        @JavascriptInterface
        public void checkPlayStoreUpdate() {
            runOnUiThread(() -> {
                PlayStoreUpdateManager.INSTANCE.checkForUpdates(MainActivity.this);
            });
        }

        @JavascriptInterface
        public void openPlayStore() {
            runOnUiThread(() -> {
                PlayStoreUpdateManager.INSTANCE.openPlayStorePage(MainActivity.this);
            });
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
        public void openSocialApp(String appKey, String text, String url) {
            runOnUiThread(() -> {
                try {
                    String fullText = (text != null ? text + " " : "") + (url != null ? url : "");
                    Intent intent;
                    if ("whatsapp".equals(appKey) || "wa-status".equals(appKey)) {
                        intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?text=" + Uri.encode(fullText)));
                    } else if ("facebook".equals(appKey) || "fb-feed".equals(appKey) || "fb-story".equals(appKey) || "fb-msg".equals(appKey)) {
                        intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.facebook.com/sharer/sharer.php?u=" + Uri.encode(url != null ? url : "https://banterlore.app")));
                    } else if ("instagram".equals(appKey) || "ig-dm".equals(appKey) || "ig-story".equals(appKey)) {
                        intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com/"));
                    } else if ("tiktok".equals(appKey)) {
                        intent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.tiktok.com/"));
                    } else {
                        intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url != null ? url : "https://banterlore.app"));
                    }
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(intent);
                } catch (Exception e) {
                    Log.e("BanterLoreBridge", "openSocialApp error: " + e.getMessage());
                }
            });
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
        public void requestNotificationPermission() {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, NOTIFICATION_PERMISSION_REQUEST);
                }
            });
        }

        @JavascriptInterface
        public void showPushNotification(String title, String message, String route, String type, String imageUrl) {
            runOnUiThread(() -> {
                int id = Math.abs(((title != null ? title : "") + (message != null ? message : "") + System.currentTimeMillis()).hashCode());
                NotificationHelper.showNotification(MainActivity.this, title, message, id, route, type, imageUrl);
            });
        }

        @JavascriptInterface
        public void showPushNotification(String title, String message, String route) {
            showPushNotification(title, message, route, "center", null);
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
        public boolean hasActivePostUpload() {
            return WorkUploadScheduler.hasActivePostUpload(MainActivity.this);
        }

        @JavascriptInterface
        public void startCamera(String mode) {
            startNativeCameraStudio(mode, "upload");
        }

        @JavascriptInterface
        public void startNativeCameraStudio(String mode, String target) {
            runOnUiThread(() -> launchNativeCameraActivity(mode, target));
        }

        @JavascriptInterface
        public void startNativeLivePreview(String facing) {
            activateNativeLivePreview(facing);
        }

        @JavascriptInterface
        public void flipNativeLiveCamera() {
            if (nativeLiveBroadcaster == null) return;
            nativeLiveBroadcaster.flipCamera(nowFront -> {
                String newFacing = nowFront ? "user" : "environment";
                pendingLivePreviewFacing = newFacing;
                if (webView != null) {
                    webView.evaluateJavascript(
                            "(function(){try{if(typeof window.__banterLoreOnNativeLiveFacing==='function'){window.__banterLoreOnNativeLiveFacing(" + JSONObject.quote(newFacing) + ");}}catch(e){}})()",
                            null
                    );
                }
                return kotlin.Unit.INSTANCE;
            });
        }

        @JavascriptInterface
        public void setNativeLiveAudioMuted(boolean muted) {
            if (nativeLiveBroadcaster != null) {
                nativeLiveBroadcaster.setAudioMuted(muted);
            }
        }

        @JavascriptInterface
        public void setNativeLiveVideoMuted(boolean muted) {
            if (nativeLiveBroadcaster != null) {
                nativeLiveBroadcaster.setVideoMuted(muted);
            }
        }

        @JavascriptInterface
        public void startNativeLiveWhip(String streamId, String hostUserId, String primaryWhipUrl, String fallbackWhipUrl) {
            if (nativeLiveBroadcaster == null) return;
            nativeLiveBroadcaster.configureSessionIds(
                    streamId != null ? streamId : "",
                    hostUserId != null ? hostUserId : ""
            );
            nativeLiveBroadcaster.startWhipBroadcast(
                    primaryWhipUrl != null ? primaryWhipUrl : "",
                    fallbackWhipUrl,
                    (ok, errorMsg) -> {
                        try {
                            JSONObject res = new JSONObject();
                            res.put("ok", ok);
                            res.put("error", errorMsg != null ? errorMsg : "");
                            final String quoted = JSONObject.quote(res.toString());
                            runOnUiThread(() -> {
                                if (webView == null) return;
                                webView.evaluateJavascript(
                                        "(function(){try{var r=JSON.parse(" + quoted + ");" +
                                                "if(typeof window.__banterLoreOnNativeWhipResult==='function'){window.__banterLoreOnNativeWhipResult(r);}" +
                                                "}catch(e){}})()",
                                        null
                                );
                            });
                        } catch (Exception ignored) {}
                        return kotlin.Unit.INSTANCE;
                    }
            );
        }

        @JavascriptInterface
        public void handleNativeLiveP2PSignal(String eventName, String payloadJson) {
            if (nativeLiveBroadcaster == null || eventName == null || payloadJson == null) return;
            try {
                JSONObject p = new JSONObject(payloadJson);
                if ("viewer_request_video".equals(eventName)) {
                    String viewerId = p.optString("viewerId", "");
                    if (!viewerId.isEmpty()) {
                        nativeLiveBroadcaster.handleViewerRequestVideo(viewerId);
                    }
                } else if ("webrtc_answer".equals(eventName)) {
                    String fromId = p.optString("fromViewerId", p.optString("fromId", ""));
                    JSONObject ans = p.optJSONObject("answer");
                    if (!fromId.isEmpty() && ans != null) {
                        nativeLiveBroadcaster.handleViewerAnswer(
                                fromId,
                                ans.optString("type", "answer"),
                                ans.optString("sdp", "")
                        );
                    }
                } else if ("webrtc_ice".equals(eventName)) {
                    String fromId = p.optString("fromId", "");
                    JSONObject cand = p.optJSONObject("candidate");
                    if (!fromId.isEmpty() && cand != null) {
                        nativeLiveBroadcaster.handleViewerIce(
                                fromId,
                                cand.optString("sdpMid", "0"),
                                cand.optInt("sdpMLineIndex", 0),
                                cand.optString("candidate", "")
                        );
                    }
                } else if ("viewer_leave".equals(eventName)) {
                    String viewerId = p.optString("viewerId", "");
                    if (!viewerId.isEmpty()) {
                        nativeLiveBroadcaster.closeViewerPeer(viewerId);
                    }
                }
            } catch (Exception e) {
                Log.w("BanterLoreLive", "handleNativeLiveP2PSignal error: " + e.getMessage());
            }
        }

        @JavascriptInterface
        public void stopNativeLiveBroadcast() {
            deactivateNativeLiveBroadcast();
        }

        @JavascriptInterface
        public void startNativeFeed() {
            Intent intent = new Intent(MainActivity.this, com.banterlore.app.feed.NativeFeedActivity.class);
            startActivity(intent);
        }

        @JavascriptInterface
        public void startNativeFeedWithData(String feedItemsJson) {
            Intent intent = new Intent(MainActivity.this, com.banterlore.app.feed.NativeFeedActivity.class);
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
        public String getOnboardedPhoneNumber() {
            SharedPreferences prefs = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE);
            return prefs.getString("phone_number", "");
        }

        @JavascriptInterface
        public void setOnboardedPhoneNumber(String phone) {
            SharedPreferences prefs = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE);
            prefs.edit().putString("phone_number", phone != null ? phone : "").apply();
        }

        @JavascriptInterface
        public void setUserSession(String userId, String accessToken, String email, String username, String displayName) {
            SupabaseClient.persistSession(MainActivity.this, userId, accessToken, displayName, username);
        }

        @JavascriptInterface
        public void setUserSessionWithRefresh(String userId, String accessToken, String refreshToken, String email, String username, String displayName) {
            SupabaseClient.persistSession(MainActivity.this, userId, accessToken, displayName, username, refreshToken);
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
            Log.d("BanterLoreAudio", "Web player manages audio playback without foreground service: " + title);
        }

        @JavascriptInterface
        public void preCacheMedia(String urlsJson, long bytesToPrecache) {
            try {
                if (urlsJson == null || urlsJson.isEmpty()) return;
                org.json.JSONArray array = new org.json.JSONArray(urlsJson);
                java.util.List<String> urls = new java.util.ArrayList<>();
                for (int i = 0; i < array.length(); i++) {
                    String u = array.optString(i, "");
                    if (!u.isEmpty()) urls.add(u);
                }
                long bytes = bytesToPrecache > 0 ? bytesToPrecache : com.banterlore.app.cache.BanterLoreMediaCache.DEFAULT_PRECACHE_BYTES;
                WorkUploadScheduler.enqueueMediaPreCache(MainActivity.this, urls, bytes);
            } catch (Exception e) {
                android.util.Log.e("BanterLoreBridge", "preCacheMedia error: " + e.getMessage());
            }
        }

        @JavascriptInterface
        public void preCacheNextPost(String url) {
            if (url != null && !url.isEmpty()) {
                java.util.List<String> list = java.util.Collections.singletonList(url);
                WorkUploadScheduler.enqueueMediaPreCache(
                        MainActivity.this,
                        list,
                        com.banterlore.app.cache.BanterLoreMediaCache.DEFAULT_PRECACHE_BYTES
                );
            }
        }

        @JavascriptInterface
        public boolean isMediaCached(String url) {
            if (url == null || url.isEmpty()) return false;
            return com.banterlore.app.cache.BanterLoreMediaCache.INSTANCE.isCached(
                    MainActivity.this,
                    url,
                    256 * 1024L
            );
        }

        @JavascriptInterface
        public void clearMediaCache() {
            com.banterlore.app.cache.BanterLoreMediaCache.INSTANCE.clearCache(MainActivity.this);
        }

        @JavascriptInterface
        public String prepareStagedUploadFile(String fileKey) {
            return WorkUploadScheduler.prepareStagedUploadFile(MainActivity.this, fileKey);
        }

        @JavascriptInterface
        public String appendStagedUploadChunk(String fileKey, String base64Chunk) {
            return WorkUploadScheduler.appendStagedUploadChunk(MainActivity.this, fileKey, base64Chunk);
        }

        @JavascriptInterface
        public String enqueueStagedPostUpload(
                String uploadId,
                String userId,
                String accessToken,
                String mediaFileKey,
                String thumbFileKey,
                String mediaType,
                String caption,
                String tagsJson,
                String soundId
        ) {
            if (userId != null && !userId.isEmpty() && accessToken != null && !accessToken.isEmpty()) {
                SupabaseClient.persistSession(MainActivity.this, userId, accessToken, null, null);
            }
            return WorkUploadScheduler.enqueueWebPostUpload(
                    MainActivity.this,
                    uploadId,
                    userId != null ? userId : "",
                    accessToken,
                    mediaFileKey,
                    thumbFileKey,
                    mediaType != null ? mediaType : "video",
                    caption != null ? caption : "",
                    tagsJson != null ? tagsJson : "[]",
                    soundId
            );
        }

        @JavascriptInterface
        public void uploadFeedPost(String mediaPath, String contentType, String caption, String tags) {
            WorkUploadScheduler.enqueueFeedPostUpload(
                    MainActivity.this,
                    mediaPath,
                    contentType != null ? contentType : "video",
                    caption != null ? caption : "",
                    tags != null ? tags : ""
            );
        }

        @JavascriptInterface
        public void uploadSong(String audioPath, String title, String artist, String coverPath, String genre, long previewStartMs) {
            WorkUploadScheduler.enqueueSongUpload(
                    MainActivity.this,
                    audioPath,
                    title,
                    artist,
                    coverPath,
                    genre
            );
        }

        @JavascriptInterface
        public void uploadVideoSong(String audioPath, String videoPath, String title, String artist, String coverPath, String genre) {
            WorkUploadScheduler.enqueueVideoSongUpload(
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

            WorkUploadScheduler.enqueueProductUpload(
                    MainActivity.this,
                    title,
                    mediaPaths
            );
        }

        @JavascriptInterface
        public String getStoredPushNotifications() {
            return NotificationHelper.getStoredNotificationsJson(MainActivity.this);
        }

        @JavascriptInterface
        public void markPushNotificationRead(String id) {
            NotificationHelper.markNotificationAsRead(MainActivity.this, id);
        }

        @JavascriptInterface
        public void markAllPushNotificationsRead() {
            NotificationHelper.markAllNotificationsAsRead(MainActivity.this);
        }

        @JavascriptInterface
        public void triggerFriendActivityNotification(String friendName, String action, String postId) {
            String name = (friendName != null && !friendName.trim().isEmpty()) ? friendName.trim() : "A friend";
            String title;
            String message;
            if ("like".equalsIgnoreCase(action)) {
                title = name + " liked this post";
                message = name + " liked a post on BanterLore. Check it out!";
            } else {
                title = name + " just shared a new post!";
                message = name + " just posted new content. Check it out!";
            }
            int id = Math.abs((title + postId + System.currentTimeMillis()).hashCode());
            NotificationHelper.showNotification(MainActivity.this, title, message, id, "/post/" + postId, "friend_activity", null);
        }

        @JavascriptInterface
        public void triggerCollaborationNotification(String authorName, String role, String contentId, boolean isSong) {
            String name = (authorName != null && !authorName.trim().isEmpty()) ? authorName.trim() : "A creator";
            String route = isSong ? "/song/" + contentId : "/post/" + contentId;
            boolean isCollab = "collab".equalsIgnoreCase(role) || "collaborator".equalsIgnoreCase(role);
            String title = isCollab ? name + " added you as a collaborator" : name + " tagged you in a post";
            String message = isCollab ? name + " invited you as a collaborator. Tap to view!" : name + " tagged you in their post. Check it out!";
            int id = Math.abs((title + contentId + System.currentTimeMillis()).hashCode());
            NotificationHelper.showNotification(MainActivity.this, title, message, id, route, "collaboration", null);
        }

        @JavascriptInterface
        public void triggerContactRecommendationNotification(String contactName, String userId, String avatarUrl) {
            String title = "Profile you may know from your contacts";
            String message = contactName + " is on BanterLore. Tap to view profile.";
            int id = Math.abs((userId + System.currentTimeMillis()).hashCode());
            NotificationHelper.showNotification(MainActivity.this, title, message, id, "/user/" + userId, "contact_recommendation", avatarUrl);
        }

        @JavascriptInterface
        public void scanContactRecommendations() {
            com.banterlore.app.recommendations.ContactRecommendationManager.INSTANCE.scanAndRecommend(MainActivity.this);
        }

        @JavascriptInterface
        public String getDeviceToken() {
            return com.banterlore.app.utils.DeviceFingerprintHelper.INSTANCE.getHardwareDeviceToken(MainActivity.this);
        }

        @JavascriptInterface
        public String consumeInstallReferrer() {
            String r = InstallReferrerHelper.consumePendingRoute(MainActivity.this);
            return r != null ? r : "";
        }

        @JavascriptInterface
        public String getPendingDeepLinkRoute() {
            String r = MainActivity.this.pendingNotificationRoute;
            if (r != null && !r.trim().isEmpty()) {
                MainActivity.this.pendingNotificationRoute = null;
                InstallReferrerHelper.consumePendingRoute(MainActivity.this);
                return r;
            }
            String refRoute = InstallReferrerHelper.consumePendingRoute(MainActivity.this);
            return refRoute != null ? refRoute : "";
        }

        @JavascriptInterface
        public String getPendingInviteRef() {
            String ref = InstallReferrerHelper.getPendingInviteRef(MainActivity.this);
            return ref != null ? ref : "";
        }

        @JavascriptInterface
        public void setPendingInviteRef(String ref) {
            InstallReferrerHelper.setPendingInviteRef(MainActivity.this, ref);
        }

        @JavascriptInterface
        public void markActiveChatPartner(String partnerId) {
            NotificationHelper.setActiveChatPartner(MainActivity.this, partnerId);
        }

        @JavascriptInterface
        public boolean wasNotificationShown(String dedupKey) {
            return NotificationHelper.wasAlreadyNotified(MainActivity.this, dedupKey);
        }

        @JavascriptInterface
        public void markNotificationShown(String dedupKey) {
            NotificationHelper.markAsNotified(MainActivity.this, dedupKey);
        }

        @JavascriptInterface
        public void clearAllMediaCache() {
            com.banterlore.app.cache.BanterLoreMediaCache.INSTANCE.clearCache(MainActivity.this);
        }

        @JavascriptInterface
        public void onAccountSwitched() {
            runOnUiThread(() -> {
                try {
                    if (webView != null) {
                        webView.clearHistory();
                    }
                } catch (Exception ignored) {}
                try {
                    File capturesDir = new File(getCacheDir(), "native_captures");
                    if (capturesDir.exists() && capturesDir.isDirectory()) {
                        File[] files = capturesDir.listFiles();
                        if (files != null) {
                            for (File f : files) {
                                try { f.delete(); } catch (Exception ignored) {}
                            }
                        }
                    }
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void downloadMedia(String url, String filename) {
            if (url == null || url.trim().isEmpty()) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Nothing to download", Toast.LENGTH_SHORT).show());
                return;
            }
            final String trimmedUrl = url.trim();
            final String baseCleanName = (filename != null && !filename.trim().isEmpty())
                    ? filename.trim().replaceAll("[^a-zA-Z0-9._-]", "_")
                    : "banterlore_" + System.currentTimeMillis() + ".jpg";

            if (trimmedUrl.startsWith("data:")) {
                new Thread(() -> {
                    try {
                        int commaIdx = trimmedUrl.indexOf(',');
                        if (commaIdx < 0) throw new IllegalArgumentException("Invalid data URI");
                        String header = trimmedUrl.substring(5, commaIdx);
                        String body = trimmedUrl.substring(commaIdx + 1);
                        String mime = "image/png";
                        int semi = header.indexOf(';');
                        if (semi > 0) mime = header.substring(0, semi);
                        else if (!header.isEmpty()) mime = header;

                        byte[] bytes;
                        if (header.contains("base64")) {
                            bytes = android.util.Base64.decode(body, android.util.Base64.DEFAULT);
                        } else {
                            bytes = Uri.decode(body).getBytes(StandardCharsets.UTF_8);
                        }
                        String finalName = baseCleanName;
                        if (!finalName.contains(".")) {
                            if (mime.contains("svg")) finalName += ".svg";
                            else if (mime.contains("webp")) finalName += ".webp";
                            else if (mime.contains("gif")) finalName += ".gif";
                            else if (mime.contains("mp4")) finalName += ".mp4";
                            else finalName += ".png";
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            android.content.ContentValues values = new android.content.ContentValues();
                            values.put(MediaStore.Downloads.DISPLAY_NAME, finalName);
                            values.put(MediaStore.Downloads.MIME_TYPE, mime);
                            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/BanterLore");
                            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                            if (uri != null) {
                                try ( java.io.OutputStream os = getContentResolver().openOutputStream(uri)) {
                                    if (os != null) os.write(bytes);
                                }
                            }
                        } else {
                            File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                            if (!dir.exists()) dir.mkdirs();
                            File outFile = new File(dir, finalName);
                            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                                fos.write(bytes);
                            }
                        }
                        runOnUiThread(() -> Toast.makeText(MainActivity.this, "Saved to Downloads!", Toast.LENGTH_SHORT).show());
                    } catch (Exception e) {
                        Log.w("BanterLoreDownload", "Data URI save error: " + e.getMessage());
                        runOnUiThread(() -> Toast.makeText(MainActivity.this, "Could not save file to device", Toast.LENGTH_SHORT).show());
                    }
                }).start();
                return;
            }

            if (!trimmedUrl.startsWith("http://") && !trimmedUrl.startsWith("https://")) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Unsupported download link", Toast.LENGTH_SHORT).show());
                return;
            }
            String cleanName = baseCleanName;
            if (!cleanName.contains(".")) {
                String lower = trimmedUrl.toLowerCase(java.util.Locale.US);
                if (lower.contains(".mp4")) cleanName += ".mp4";
                else if (lower.contains(".webp")) cleanName += ".webp";
                else if (lower.contains(".gif")) cleanName += ".gif";
                else if (lower.contains(".png")) cleanName += ".png";
                else cleanName += ".jpg";
            }
            try {
                DownloadManager dm = (DownloadManager) MainActivity.this.getSystemService(Context.DOWNLOAD_SERVICE);
                if (dm == null) {
                    openExternalBrowser(trimmedUrl);
                    return;
                }
                DownloadManager.Request req = new DownloadManager.Request(Uri.parse(trimmedUrl));
                req.setTitle(cleanName);
                req.setDescription("Saving BanterLore media");
                req.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                try {
                    req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "BanterLore/" + cleanName);
                } catch (Exception destErr) {
                    req.setDestinationInExternalFilesDir(MainActivity.this, Environment.DIRECTORY_DOWNLOADS, cleanName);
                }
                dm.enqueue(req);
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Saved to Downloads!", Toast.LENGTH_SHORT).show());
            } catch (Exception e) {
                Log.w("BanterLoreDownload", "DownloadManager failed, opening externally: " + e.getMessage());
                openExternalBrowser(trimmedUrl);
            }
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
            int q = clean.indexOf('?');
            if (q >= 0) clean = clean.substring(0, q);
            int h = clean.indexOf('#');
            if (h >= 0) clean = clean.substring(0, h);
            while (clean.startsWith("/")) clean = clean.substring(1);
            String assetPath = clean.isEmpty() ? "web/index.html" : "web/" + clean;

            Map<String, String> headers = new HashMap<>();
            headers.put("Access-Control-Allow-Origin", "*");
            headers.put("Access-Control-Allow-Methods", "GET, POST, PATCH, PUT, DELETE, OPTIONS, HEAD");
            headers.put("Access-Control-Allow-Headers", "*");
            headers.put("Cache-Control", "no-store, no-cache, must-revalidate");

            try {
                InputStream stream = context.getAssets().open(assetPath);
                String mime = mimeType(assetPath);
                String encoding = (mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json") || mime.contains("xml")) ? "UTF-8" : null;
                return new WebResourceResponse(mime, encoding, 200, "OK", headers, stream);
            } catch (IOException missingAsset) {
                // If it has a file extension (.js, .css, .png, etc.), do NOT return index.html
                // because a JS file containing HTML syntax crashes the JavaScript parser!
                if (hasFileExtension(clean)) {
                    byte[] notFoundBytes = ("Asset not found: " + clean).getBytes(StandardCharsets.UTF_8);
                    return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", headers, new ByteArrayInputStream(notFoundBytes));
                }
                // BrowserRouter deep links are not physical files; serve the SPA shell.
                try {
                    InputStream stream = context.getAssets().open("web/index.html");
                    return new WebResourceResponse("text/html", "UTF-8", 200, "OK", headers, stream);
                } catch (IOException missingIndex) {
                    return null;
                }
            }
        }

        private static boolean hasFileExtension(String path) {
            int lastSlash = path.lastIndexOf('/');
            String filename = lastSlash >= 0 ? path.substring(lastSlash + 1) : path;
            int lastDot = filename.lastIndexOf('.');
            return lastDot > 0 && lastDot < filename.length() - 1;
        }

        private static String mimeType(String path) {
            String lower = path.toLowerCase();
            if (lower.endsWith(".html")) return "text/html";
            if (lower.endsWith(".js") || lower.endsWith(".mjs")) return "application/javascript";
            if (lower.endsWith(".css")) return "text/css";
            if (lower.endsWith(".json")) return "application/json";
            if (lower.endsWith(".svg")) return "image/svg+xml";
            if (lower.endsWith(".png")) return "image/png";
            if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
            if (lower.endsWith(".gif")) return "image/gif";
            if (lower.endsWith(".webp")) return "image/webp";
            if (lower.endsWith(".avif")) return "image/avif";
            if (lower.endsWith(".woff")) return "font/woff";
            if (lower.endsWith(".woff2")) return "font/woff2";
            if (lower.endsWith(".ttf")) return "font/ttf";
            if (lower.endsWith(".otf")) return "font/otf";
            if (lower.endsWith(".mp4")) return "video/mp4";
            if (lower.endsWith(".webm")) return "video/webm";
            if (lower.endsWith(".mp3")) return "audio/mpeg";
            if (lower.endsWith(".m4a")) return "audio/mp4";
            if (lower.endsWith(".ogg")) return "audio/ogg";
            if (lower.endsWith(".wav")) return "audio/wav";
            return "application/octet-stream";
        }
    }

    /** Serves temporary native CameraX / OEM camera captures cleanly without base64 memory bloat. */
    private static final class NativeCapturePathHandler implements WebViewAssetLoader.PathHandler {
        private final Context context;

        private NativeCapturePathHandler(Context context) {
            this.context = context;
        }

        @Override
        public WebResourceResponse handle(String path) {
            Map<String, String> headers = new HashMap<>();
            headers.put("Access-Control-Allow-Origin", "*");
            headers.put("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
            headers.put("Access-Control-Allow-Headers", "*");
            headers.put("Cache-Control", "no-store, no-cache, must-revalidate");

            try {
                String clean = path == null ? "" : path;
                int q = clean.indexOf('?');
                if (q >= 0) clean = clean.substring(0, q);
                while (clean.startsWith("/")) clean = clean.substring(1);
                if (clean.isEmpty()) return null;

                File rootDir = new File(context.getCacheDir(), "native_captures").getCanonicalFile();
                File targetFile = new File(rootDir, clean).getCanonicalFile();
                if (!targetFile.getCanonicalPath().startsWith(rootDir.getCanonicalPath() + File.separator) || !targetFile.isFile()) {
                    return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", headers, new ByteArrayInputStream(new byte[0]));
                }
                String lower = targetFile.getName().toLowerCase(java.util.Locale.US);
                String mime = "application/octet-stream";
                if (lower.endsWith(".mp4")) mime = "video/mp4";
                else if (lower.endsWith(".webm")) mime = "video/webm";
                else if (lower.endsWith(".mov")) mime = "video/quicktime";
                else if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) mime = "image/jpeg";
                else if (lower.endsWith(".webp")) mime = "image/webp";
                else if (lower.endsWith(".png")) mime = "image/png";

                headers.put("Content-Length", String.valueOf(targetFile.length()));
                return new WebResourceResponse(mime, null, 200, "OK", headers, new FileInputStream(targetFile));
            } catch (Exception e) {
                return new WebResourceResponse("text/plain", "UTF-8", 500, "Error", headers, new ByteArrayInputStream(new byte[0]));
            }
        }
    }
}
