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
import android.text.TextUtils;
import android.view.View;
import android.view.inputmethod.InputMethodManager;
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
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import com.banterlore.app.update.PlayStoreRateManager;
import com.banterlore.app.update.PlayStoreUpdateManager;

import com.banterlore.app.camera.CameraActivity;
import com.banterlore.app.camera.MediaPickerActivity;
import com.banterlore.app.live.AgoraLiveEngine;
import com.banterlore.app.live.LiveStreamActivity;
import com.banterlore.app.onboarding.OnboardingActivity;
import com.banterlore.app.upload.SupabaseClient;
import com.banterlore.app.work.UploadWorker;
import com.banterlore.app.work.WorkUploadScheduler;
import com.banterlore.app.ai.AppCheckInitKt;
import com.banterlore.app.ai.BanterLoreAiEngine;
import com.banterlore.app.utils.ContactsHelper;
import com.banterlore.app.utils.FontScaleHelper;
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

/**
 * Android host for BanterLore.
 * Bridges native CameraX, Media3 video player, Agora RTC livestreaming, Onboarding,
 * WorkManager Uploads, Haptics, Audio playback, and Contacts while delivering the web app bundle.
 */
public class MainActivity extends Activity {
    private View mainRoot;
    private FrameLayout webViewContainer;
    private WebView webView;
    private FrameLayout agoraVideoStage;
    private AgoraLiveEngine agoraLiveEngine;
    private Runnable pendingAgoraActionAfterPerm;
    private FrameLayout splashContainer;
    private ImageView splashLogo;

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(FontScaleHelper.lockMediumFontScale(newBase));
    }
    private final Handler splashHandler = new Handler(Looper.getMainLooper());
    private long splashStartElapsedMs = 0L;
    private volatile boolean splashDismissed = false;
    private volatile boolean isActivityResumed = false;
    private volatile boolean webViewPausedForBg = false;
    private volatile boolean needsReloadOnResume = false;
    private volatile String currentSystemTheme = "light";
    private WebViewAssetLoader assetLoader;
    private String pendingAuthCallback;
    private String pendingNotificationRoute;
    // The main launcher stays on the Web Explore feed, which contains Explore/Music/Live/Movie/Shop.
    private boolean nativeExploreAutoLaunchPending = false;
    private String pendingNotificationTargetUserId;
    private String pendingNotificationTargetEmail;
    private String pendingNotificationTargetHandle;
    private String pendingNotificationTargetDisplayName;
    private ValueCallback<Uri[]> pendingFileCallback;
    private boolean isFileChooserInFlight = false;
    private long lastFileChooserLaunchMs = 0L;
    private Uri pendingCaptureUri;
    private PermissionRequest pendingWebPermissionRequest;
    private volatile boolean isWatchingLiveStream = false;
    private volatile String pendingLiveReturnOrigin = "";
    private static final class NativeReturnEntry {
        final String token;
        final String routePath;
        NativeReturnEntry(String token, String routePath) {
            this.token = token;
            this.routePath = routePath;
        }
    }
    private final ArrayList<NativeReturnEntry> activeNativeReturnStack = new ArrayList<>();
    private BroadcastReceiver uploadCompletionReceiver;
    private BroadcastReceiver uploadProgressReceiver;
    private BroadcastReceiver directReplySentReceiver;
    private BroadcastReceiver alertsBadgeReceiver;
    private BroadcastReceiver chatsBadgeReceiver;
    private final java.util.concurrent.atomic.AtomicBoolean badgeSyncInFlight = new java.util.concurrent.atomic.AtomicBoolean(false);
    private android.window.OnBackInvokedCallback backInvokedCallback;
    private volatile boolean awaitingExternalOAuth = false;
    // True while a Paystack hosted checkout is open in a Custom Tab. The feed
    // WebView is never navigated to Paystack, so its post/scroll state is
    // exactly as left; onResume uses this to skip idle feed rotation.
    private volatile boolean awaitingPaystackCheckout = false;
    private volatile long lastPaystackLaunchMs = 0L;
    private kotlin.jvm.functions.Function1<com.banterlore.app.player.NativeAudioState, kotlin.Unit> nativeAudioStateListener;
    private String pendingNativeCameraMode = "video";
    private String pendingNativeCameraTarget = "upload";
    private Uri pendingOemCameraUri;
    private String pendingOemCameraFileName;
    private String pendingOemCameraMode = "photo";
    private String pendingOemCameraTarget = "upload";
    private boolean pendingNativeCameraVideosOnly = false;
    private String pendingNativePickerTarget = "upload";
    private boolean pendingNativePickerAppend = false;
    private String pendingLivePreviewFacing = "user";
    private long lastSyncedNativeRotationMs = 0L;
    private long lastBackgroundedAtMs = 0L;
    // Same threshold as the native feed (FeedSessionPolicy) so the bundled
    // web home feed and NativeFeedActivity agree on fresh vs preserve.
    private static final long BACKGROUND_IDLE_REFRESH_MS =
            com.banterlore.app.feed.FeedSessionPolicy.STALE_AFTER_MS;
    private static final String KEY_BACKGROUNDED_AT_MS = "feed_backgrounded_at_ms";
    // Process-scoped: false only in a brand-new process (cold launch,
    // swipe-away, force-stop, process death). A recreated activity in the
    // same process (rotation, native screen return) is not a cold start.
    private static boolean processFeedSessionStarted = false;
    private boolean pendingFreshFeedOnLoad = false;
    private String lastAccountSwitchResetUid = "";
    private long lastAccountSwitchResetAtMs = 0L;
    private String activeWebBundleSignature = "";
    private long lastRendererCrashElapsedMs = 0L;
    private int recentRendererCrashCount = 0;
    private String lastActiveWebUrl = "https://appassets.androidplatform.net/";
    private static final int FILE_PICKER_REQUEST = 4101;
    private static final int NOTIFICATION_PERMISSION_REQUEST = 4102;
    private static final int MEDIA_PERMISSION_REQUEST = 4103;
    private static final int WEB_PERMISSION_REQUEST = 4104;
    private static final int NATIVE_CAMERA_REQUEST = 4105;
    private static final int OEM_CAMERA_REQUEST = 4106;
    private static final int NATIVE_CAMERA_PERM_REQUEST = 4107;
    private static final int NATIVE_LIVE_PERM_REQUEST = 4108;
    private static final int NATIVE_MEDIA_PICKER_REQUEST = 4109;
    private static final int NATIVE_LIVE_ACTIVITY_REQUEST = 4110;
    private Runnable pendingPushAfterPerm = null;

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Configure Firebase App Check with launch intent before any UI or Firebase calls.
        AppCheckInitKt.configureAppCheck(this, getIntent());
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
            String savedNativeMode = savedInstanceState.getString("pending_native_camera_mode");
            if (savedNativeMode != null) pendingNativeCameraMode = savedNativeMode;
            pendingNativeCameraVideosOnly = savedInstanceState.getBoolean("pending_native_camera_videos_only", false);
            String savedPickerTarget = savedInstanceState.getString("pending_native_picker_target");
            if (savedPickerTarget != null) pendingNativePickerTarget = savedPickerTarget;
            awaitingPaystackCheckout = savedInstanceState.getBoolean("awaiting_paystack_checkout", false);
        }
        if (pendingCaptureUri == null) {
            String persistedUri = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
                    .getString("pending_capture_uri", null);
            if (persistedUri != null && !persistedUri.isEmpty()) {
                pendingCaptureUri = Uri.parse(persistedUri);
            }
        }
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_main);
        mainRoot = findViewById(R.id.mainRoot);
        webViewContainer = findViewById(R.id.webViewContainer);
        splashContainer = findViewById(R.id.splashContainer);
        splashLogo = findViewById(R.id.splashLogo);
        splashStartElapsedMs = SystemClock.elapsedRealtime();
        currentSystemTheme = com.banterlore.app.utils.BanterThemePrefs.isDarkMode(this) ? "dark" : "light";

        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getWindow().setStatusBarContrastEnforced(false);
            getWindow().setNavigationBarContrastEnforced(false);
        }
        WindowInsetsControllerCompat insetsController = new WindowInsetsControllerCompat(getWindow(), getWindow().getDecorView());
        insetsController.setAppearanceLightStatusBars(false);
        insetsController.setAppearanceLightNavigationBars(false);

        if (splashLogo != null) {
            Animation introAnim = AnimationUtils.loadAnimation(this, R.anim.splash_intro);
            splashLogo.startAnimation(introAnim);
        }
        splashHandler.postDelayed(this::dismissSplashScreen, 2200L);

        assetLoader = new WebViewAssetLoader.Builder()
                .setDomain("appassets.androidplatform.net")
                .setHttpAllowed(false)
                .addPathHandler("/__native_capture__/", new NativeCapturePathHandler(this))
                .addPathHandler("/__itunes_media__/", new ItunesMediaProxyHandler())
                .addPathHandler("/", new RootSpaPathHandler(this))
                .build();

        agoraVideoStage = findViewById(R.id.agoraVideoStage);

        boolean coldProcessStart = !processFeedSessionStarted;
        processFeedSessionStarted = true;
        if (coldProcessStart
                || (getIntent() != null && getIntent().getBooleanExtra("fresh_restart", false))) {
            // Cold / swipe-away / force-stop / process death: fresh ranked
            // session. Previously only fresh_restart rotated the seed and
            // the background timestamp lived in memory, so a killed process
            // relaunched onto the web layer's restored first post.
            pendingFreshFeedOnLoad = true;
            try {
                com.banterlore.app.feed.FeedRotationManager.rotateSessionSeed();
                com.banterlore.app.feed.SupabaseFeedRepository.invalidateCachedPool();
            } catch (Exception ignored) {}
        }
        boolean webBundleChanged = refreshAndDetectWebBundleChange();
        int initialBgColor = "dark".equalsIgnoreCase(currentSystemTheme) ? Color.parseColor("#0A0A0A") : Color.WHITE;
        if (mainRoot != null) {
            mainRoot.setBackgroundColor(initialBgColor);
        }
        if (webViewContainer != null) {
            webViewContainer.setBackgroundColor(initialBgColor);
        }

        webView = findViewById(R.id.webView);
        if (webView == null) {
            webView = new WebView(this);
            if (webViewContainer != null) {
                webViewContainer.addView(webView, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                ));
            }
        }
        attachWebViewGestureExclusion(webView);
        if (agoraVideoStage != null) {
            try {
                agoraLiveEngine = new AgoraLiveEngine(
                        this,
                        agoraVideoStage,
                        () -> webView,
                        eventJson -> {
                            dispatchAgoraEventToWeb(eventJson);
                            return kotlin.Unit.INSTANCE;
                        }
                );
            } catch (Throwable t) {
                Log.e("BanterLoreLive", "AgoraLiveEngine init deferred/failed: " + t.getMessage(), t);
            }
        }
        final View insetHost = mainRoot != null ? mainRoot : webView;
        final View insetTarget = webViewContainer != null ? webViewContainer : webView;
        int initialTopInset = getFallbackStatusBarHeight();
        if (initialTopInset > 0 && insetTarget.getPaddingTop() == 0) {
            insetTarget.setPadding(0, initialTopInset, 0, 0);
        }
        ViewCompat.setOnApplyWindowInsetsListener(insetHost, (v, windowInsets) -> {
            Insets sysBars = windowInsets.getInsets(
                    WindowInsetsCompat.Type.systemBars()
                            | WindowInsetsCompat.Type.displayCutout()
            );
            Insets stableBars = windowInsets.getInsetsIgnoringVisibility(
                    WindowInsetsCompat.Type.statusBars()
                            | WindowInsetsCompat.Type.navigationBars()
                            | WindowInsetsCompat.Type.displayCutout()
            );
            Insets ime = windowInsets.getInsets(WindowInsetsCompat.Type.ime());

            int topInset = sysBars.top;
            if (topInset <= 0 && windowInsets.isVisible(WindowInsetsCompat.Type.statusBars())) {
                topInset = stableBars.top > 0 ? stableBars.top : getFallbackStatusBarHeight();
            }
            int bottomInset = Math.max(sysBars.bottom, ime.bottom);
            if (bottomInset <= 0 && windowInsets.isVisible(WindowInsetsCompat.Type.navigationBars())) {
                bottomInset = stableBars.bottom;
            }
            int leftInset = sysBars.left;
            int rightInset = sysBars.right;

            if (insetTarget.getPaddingLeft() != leftInset
                    || insetTarget.getPaddingTop() != topInset
                    || insetTarget.getPaddingRight() != rightInset
                    || insetTarget.getPaddingBottom() != bottomInset) {
                insetTarget.setPadding(leftInset, topInset, rightInset, bottomInset);
                insetTarget.requestLayout();
            }
            // Consume system bar, cutout & IME insets so child WebView never applies duplicate env(safe-area-inset-*) gaps
            return WindowInsetsCompat.CONSUMED;
        });
        insetHost.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
                ViewCompat.requestApplyInsets(v);
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {}
        });
        if (insetHost.isAttachedToWindow()) {
            ViewCompat.requestApplyInsets(insetHost);
        }
        configureWebViewInstance(webView, webBundleChanged);
        Intent startupIntent = getIntent();
        boolean defaultLauncherLaunch = startupIntent != null
                && Intent.ACTION_MAIN.equals(startupIntent.getAction())
                && startupIntent.getData() == null
                && TextUtils.isEmpty(startupIntent.getStringExtra("notification_route"))
                && TextUtils.isEmpty(startupIntent.getStringExtra("route"))
                && TextUtils.isEmpty(startupIntent.getStringExtra("url"));
        boolean restoredWebViewState = false;
        if (savedInstanceState != null && !webBundleChanged && webView != null && !defaultLauncherLaunch) {
            try {
                android.webkit.WebBackForwardList restoredHistory = webView.restoreState(savedInstanceState);
                restoredWebViewState = restoredHistory != null && restoredHistory.getSize() > 0;
            } catch (Exception error) {
                Log.w("BanterLoreWeb", "Unable to restore WebView state: " + error.getMessage());
            }
        }
        NotificationHelper.createNotificationChannels(this);
        NotificationHelper.setOnNotificationSavedListener(() -> runOnUiThread(() -> {
            if (webView != null) {
                try {
                    webView.evaluateJavascript(
                            "(function(){try{window.dispatchEvent(new CustomEvent('banterlore-notifications-updated'));window.dispatchEvent(new CustomEvent('banterlore-alerts-refresh'));}catch(e){}})()",
                            null
                    );
                } catch (Exception ignored) {}
            }
        }));
        initFcmTokenRegistration();
        splashHandler.postDelayed(this::requestNativePermissions, 3200L);
        registerUploadCompletionReceiver();
        registerBackNavigationCallback();
        WorkUploadScheduler.scheduleNotificationPolling(this);
        InstallReferrerHelper.INSTANCE.checkOnce(this, deferredRoute -> {
            runOnUiThread(() -> {
                if (deferredRoute != null && !deferredRoute.trim().isEmpty() && !deferredRoute.trim().startsWith("/join")) {
                    if (pendingNotificationRoute == null || pendingNotificationRoute.trim().isEmpty()) {
                        pendingNotificationRoute = deferredRoute;
                        executeRouteNavigation(deferredRoute);
                        if (webView != null) {
                            webView.postDelayed(() -> {
                                if (deferredRoute.equals(pendingNotificationRoute)) executeRouteNavigation(deferredRoute);
                            }, 150);
                            webView.postDelayed(() -> {
                                if (deferredRoute.equals(pendingNotificationRoute)) executeRouteNavigation(deferredRoute);
                            }, 600);
                            webView.postDelayed(() -> {
                                if (deferredRoute.equals(pendingNotificationRoute)) executeRouteNavigation(deferredRoute);
                            }, 1400);
                        }
                    }
                }
            });
            return kotlin.Unit.INSTANCE;
        });
        SupabaseClient.init(this);
        com.banterlore.app.feed.FeedRotationManager.init(this);
        com.banterlore.app.cache.BanterLoreMediaCache.warmUpAsync(this);
        nativeAudioStateListener = audioState -> {
            if (webView != null && !isFinishing() && !isDestroyed()) {
                final String json = audioState.toJson();
                runOnUiThread(() -> {
                    if (webView != null) {
                        webView.evaluateJavascript(
                                "try{window.dispatchEvent(new CustomEvent('banterlore:native-audio-state',{detail:" + json + "}));}catch(e){}",
                                null
                        );
                    }
                });
            }
            return kotlin.Unit.INSTANCE;
        };
        com.banterlore.app.player.NativeAudioManager.addStateListener(nativeAudioStateListener);
        lastSyncedNativeRotationMs = SupabaseClient.getLastNativeTokenRotationMs(this);
        if (!restoredWebViewState) {
            String restoreUrl = !defaultLauncherLaunch && savedInstanceState != null
                    ? savedInstanceState.getString("last_active_web_url", "https://appassets.androidplatform.net/")
                    : "https://appassets.androidplatform.net/";
            if (restoreUrl == null || !restoreUrl.startsWith("https://appassets.androidplatform.net/")) {
                restoreUrl = "https://appassets.androidplatform.net/";
            }
            webView.loadUrl(restoreUrl);
        }
        handleAuthIntent(getIntent());
        deliverNotificationRoute(getIntent());
        if (pendingNotificationRoute == null) {
            String savedDeferred = InstallReferrerHelper.peekPendingRoute(this);
            if (savedDeferred != null && !savedDeferred.trim().isEmpty()) {
                pendingNotificationRoute = savedDeferred;
            }
        }
        PlayStoreUpdateManager.INSTANCE.checkForUpdates(this);
        PlayStoreRateManager.INSTANCE.onAppLaunched(this, () -> agoraVideoStage != null && agoraVideoStage.getVisibility() == View.VISIBLE);
    }

    private String computeWebBundleSignature() {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            md.update(String.valueOf(BuildConfig.VERSION_CODE).getBytes(StandardCharsets.UTF_8));
            md.update(String.valueOf(BuildConfig.VERSION_NAME).getBytes(StandardCharsets.UTF_8));
            try {
                android.content.pm.PackageInfo pInfo = getPackageManager().getPackageInfo(getPackageName(), 0);
                if (pInfo != null) {
                    md.update(String.valueOf(pInfo.lastUpdateTime).getBytes(StandardCharsets.UTF_8));
                }
            } catch (Exception ignored) {}
            String[] fingerprintedAssets = new String[] {
                    "web/index.html",
                    "web/assets/index-BlZXKlh4.js",
                    "web/assets/index-C3n_mMuA.css",
                    "web/assets/UploadDashboard-CxqQSQMa.js",
                    "web/assets/native-upload-video-renderer.js"
            };
            byte[] buf = new byte[8192];
            for (String asset : fingerprintedAssets) {
                try (InputStream is = getAssets().open(asset)) {
                    int n;
                    while ((n = is.read(buf)) > 0) {
                        md.update(buf, 0, n);
                    }
                } catch (Exception ignored) {}
            }
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(16);
            for (int i = 0; i < 8 && i < digest.length; i++) {
                sb.append(String.format(java.util.Locale.US, "%02x", digest[i] & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            return BuildConfig.VERSION_CODE + "_" + System.currentTimeMillis();
        }
    }

    private boolean refreshAndDetectWebBundleChange() {
        String sig = computeWebBundleSignature();
        activeWebBundleSignature = sig;
        SharedPreferences prefs = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE);
        String prevSig = prefs.getString("web_bundle_signature", "");
        boolean changed = !sig.equals(prevSig);
        if (changed) {
            prefs.edit().putString("web_bundle_signature", sig).apply();
            Log.i("BanterLoreWeb", "Detected new web bundle signature (" + sig + "); clearing stale WebView caches.");
        }
        return changed;
    }

    private void attachWebViewGestureExclusion(WebView target) {
        if (target == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            target.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                int w = right - left;
                int h = bottom - top;
                if (w <= 0 || h <= 0) return;
                float density = getResources().getDisplayMetrics().density;
                int edgePx = Math.round(40f * density);
                int maxBandPx = Math.min(h, Math.round(200f * density));
                int bandTop = Math.max(0, (h - maxBandPx) / 2);
                int bandBottom = Math.min(h, bandTop + maxBandPx);
                List<android.graphics.Rect> rects = new ArrayList<>(2);
                rects.add(new android.graphics.Rect(0, bandTop, edgePx, bandBottom));
                rects.add(new android.graphics.Rect(Math.max(0, w - edgePx), bandTop, w, bandBottom));
                try {
                    v.setSystemGestureExclusionRects(rects);
                } catch (Throwable ignored) {}
            });
        }
    }

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    private void configureWebViewInstance(WebView targetWebView, boolean forceClearCache) {
        if (targetWebView == null) return;
        boolean liveStageVisible = agoraVideoStage != null && agoraVideoStage.getVisibility() == View.VISIBLE;
        int bgColor = "dark".equalsIgnoreCase(currentSystemTheme) ? Color.parseColor("#0A0A0A") : Color.WHITE;
        targetWebView.setBackgroundColor(liveStageVisible ? Color.TRANSPARENT : bgColor);
        targetWebView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                targetWebView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true);
            } catch (Throwable ignored) {}
        }

        targetWebView.setWebChromeClient(new WebChromeClient() {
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
                long nowMs = android.os.SystemClock.elapsedRealtime();
                if (isFileChooserInFlight && (nowMs - lastFileChooserLaunchMs) < 3000L) {
                    try { callback.onReceiveValue(null); } catch (Exception ignored) {}
                    return true;
                }
                if (pendingFileCallback != null) pendingFileCallback.onReceiveValue(null);
                pendingFileCallback = callback;
                isFileChooserInFlight = true;
                lastFileChooserLaunchMs = nowMs;
                try {
                    Intent picker = buildCompliantFilePickerIntent(params);
                    startActivityForResult(picker, FILE_PICKER_REQUEST);
                } catch (SecurityException secErr) {
                    persistPendingCaptureUri(null);
                    pendingFileCallback = null;
                    isFileChooserInFlight = false;
                    if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO}, MEDIA_PERMISSION_REQUEST);
                        Toast.makeText(MainActivity.this, "Please allow Camera permission and try again.", Toast.LENGTH_SHORT).show();
                    }
                    callback.onReceiveValue(null);
                } catch (Exception error) {
                    persistPendingCaptureUri(null);
                    pendingFileCallback = null;
                    isFileChooserInFlight = false;
                    callback.onReceiveValue(null);
                }
                return true;
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, android.os.Message resultMsg) {
                if (resultMsg == null) return false;
                try {
                    final android.app.Dialog popupDialog = new android.app.Dialog(MainActivity.this, android.R.style.Theme_DeviceDefault_Light_NoActionBar);
                    android.widget.LinearLayout root = new android.widget.LinearLayout(MainActivity.this);
                    root.setOrientation(android.widget.LinearLayout.VERTICAL);
                    root.setLayoutParams(new android.view.ViewGroup.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT));

                    android.widget.LinearLayout topBar = new android.widget.LinearLayout(MainActivity.this);
                    topBar.setOrientation(android.widget.LinearLayout.HORIZONTAL);
                    topBar.setGravity(android.view.Gravity.END | android.view.Gravity.CENTER_VERTICAL);
                    topBar.setBackgroundColor(Color.parseColor("#111318"));
                    int padPx = Math.round(8f * getResources().getDisplayMetrics().density);
                    topBar.setPadding(padPx, padPx, padPx, padPx);

                    android.widget.TextView closeBtn = new android.widget.TextView(MainActivity.this);
                    closeBtn.setText("Close");
                    closeBtn.setTextColor(Color.WHITE);
                    closeBtn.setTextSize(14f);
                    closeBtn.setPadding(padPx * 2, padPx, padPx * 2, padPx);
                    topBar.addView(closeBtn);
                    root.addView(topBar);

                    final WebView popupWebView = new WebView(MainActivity.this);
                    popupWebView.setLayoutParams(new android.widget.LinearLayout.LayoutParams(
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            0,
                            1f));
                    WebSettings ps = popupWebView.getSettings();
                    ps.setJavaScriptEnabled(true);
                    ps.setDomStorageEnabled(true);
                    ps.setDatabaseEnabled(true);
                    ps.setAllowFileAccess(false);
                    ps.setJavaScriptCanOpenWindowsAutomatically(true);
                    ps.setSupportMultipleWindows(true);
                    ps.setUseWideViewPort(true);
                    ps.setLoadWithOverviewMode(true);
                    ps.setSupportZoom(false);
                    ps.setTextZoom(FontScaleHelper.WEBVIEW_TEXT_ZOOM_PERCENT);
                    ps.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
                    CookieManager.getInstance().setAcceptCookie(true);
                    CookieManager.getInstance().setAcceptThirdPartyCookies(popupWebView, true);

                    final Runnable dismissPopup = () -> {
                        try {
                            if (popupDialog.isShowing()) popupDialog.dismiss();
                        } catch (Exception ignored) {}
                        try {
                            popupWebView.stopLoading();
                            popupWebView.destroy();
                        } catch (Exception ignored) {}
                    };

                    closeBtn.setOnClickListener(v -> dismissPopup.run());
                    popupDialog.setOnDismissListener(d -> {
                        try { popupWebView.destroy(); } catch (Exception ignored) {}
                    });

                    popupWebView.setWebChromeClient(new WebChromeClient() {
                        @Override
                        public void onCloseWindow(WebView window) {
                            runOnUiThread(dismissPopup);
                        }
                    });
                    popupWebView.setWebViewClient(new WebViewClient() {
                        @Override
                        public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                            Uri u = req != null ? req.getUrl() : null;
                            if (u == null) return false;
                            String sc = u.getScheme() != null ? u.getScheme().toLowerCase(java.util.Locale.US) : "";
                            String hs = u.getHost() != null ? u.getHost().toLowerCase(java.util.Locale.US) : "";
                            String lowerUrl = u.toString().toLowerCase(java.util.Locale.US);

                            if (isBlockedNavigationScheme(sc)) {
                                return true;
                            }
                            if ("banterlore".equals(sc) || "intent".equals(sc) || "market".equals(sc)
                                    || isExternalAppScheme(sc) || isPlayStoreUri(u)) {
                                handleExternalOrAppUri(MainActivity.this, u, false);
                                dismissPopup.run();
                                return true;
                            }
                            // Paystack never runs in a popup WebView (taps are
                            // unresponsive there and the feed keeps playing
                            // behind it): hand it to a Custom Tab instead.
                            if (isPaystackHost(hs) && "https".equals(sc)) {
                                dismissPopup.run();
                                openPaystackCheckout(u);
                                return true;
                            }
                            // Keep OAuth flows inside the popup WebView.
                            boolean keepInPopup = isLocalAppAssetHost(hs)
                                    || hs.equals("accounts.google.com")
                                    || hs.endsWith(".google.com") && lowerUrl.contains("oauth")
                                    || hs.endsWith("supabase.co") && lowerUrl.contains("/auth")
                                    || hs.equals("appleid.apple.com")
                                    || lowerUrl.contains("/auth/v1/authorize")
                                    || isOAuthCallbackUri(u);
                            if (keepInPopup) {
                                return false;
                            }
                            if (isBanterLoreHost(hs) && !isForceExternalUri(u)) {
                                handleExternalOrAppUri(MainActivity.this, u, false);
                                dismissPopup.run();
                                return true;
                            }
                            if ("http".equals(sc) || "https".equals(sc)) {
                                handleExternalOrAppUri(MainActivity.this, u, true);
                                dismissPopup.run();
                                return true;
                            }
                            return false;
                        }
                    });

                    root.addView(popupWebView);
                    popupDialog.setContentView(root);
                    popupDialog.show();
                    popupWebView.setFocusable(true);
                    popupWebView.setFocusableInTouchMode(true);
                    popupWebView.requestFocus();

                    WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                    transport.setWebView(popupWebView);
                    resultMsg.sendToTarget();
                    return true;
                } catch (Exception e) {
                    Log.w("BanterLoreWeb", "onCreateWindow fallback failed: " + e.getMessage());
                    return false;
                }
            }
        });
        targetWebView.setWebViewClient(new LocalBundleClient(assetLoader));
        targetWebView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");

        WebSettings settings = targetWebView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setAllowContentAccess(true);
        settings.setGeolocationEnabled(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setSupportZoom(false);
        settings.setTextZoom(FontScaleHelper.WEBVIEW_TEXT_ZOOM_PERCENT);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        boolean appUpdated = false;
        try {
            android.content.SharedPreferences cachePrefs = getSharedPreferences("banterlore_webview_cache", MODE_PRIVATE);
            String stamp = "web_v20261220_6";
            try {
                long lut = getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime;
                stamp = stamp + "_" + lut;
            } catch (Exception ignored) {}
            String prev = cachePrefs.getString("bundle_stamp", "");
            if (!stamp.equals(prev)) {
                appUpdated = true;
                cachePrefs.edit().putString("bundle_stamp", stamp).apply();
            }
        } catch (Exception ignored) {}
        // Use LOAD_NO_CACHE instead of clearCache(true) during startup/update: local bundle assets
        // load straight from the APK via WebViewAssetLoader, and deleting disk cache files while
        // Chromium initializes triggers Simple Cache Backend directory errors on Code Cache/wasm.
        settings.setCacheMode((forceClearCache || appUpdated) ? WebSettings.LOAD_NO_CACHE : WebSettings.LOAD_DEFAULT);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setUserAgentString(settings.getUserAgentString() + " BanterLoreAndroid/1.0");
        targetWebView.setLayerType(View.LAYER_TYPE_NONE, null);

        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.FORCE_DARK)) {
            androidx.webkit.WebSettingsCompat.setForceDark(settings, androidx.webkit.WebSettingsCompat.FORCE_DARK_OFF);
        }
        if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.FORCE_DARK_STRATEGY)) {
            androidx.webkit.WebSettingsCompat.setForceDarkStrategy(settings, androidx.webkit.WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING);
        }

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(targetWebView, true);
    }

    private void handleWebViewRenderProcessGone(WebView deadView, android.webkit.RenderProcessGoneDetail detail) {
        boolean crashed = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && detail != null) {
            crashed = detail.didCrash();
        }
        Log.w("BanterLoreWeb", "WebView renderer exited (didCrash=" + crashed + "); recovering silently in place.");
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            long nowMs = SystemClock.elapsedRealtime();
            if (nowMs - lastRendererCrashElapsedMs < 15000L) {
                recentRendererCrashCount++;
            } else {
                recentRendererCrashCount = 1;
            }
            lastRendererCrashElapsedMs = nowMs;

            String restoreUrl = lastActiveWebUrl;
            try {
                if (deadView != null) {
                    String u = deadView.getUrl();
                    if (u != null && !u.trim().isEmpty() && !"about:blank".equalsIgnoreCase(u.trim())) {
                        restoreUrl = u;
                    }
                }
            } catch (Exception ignored) {}
            if (restoreUrl == null || !restoreUrl.startsWith("https://appassets.androidplatform.net/")) {
                restoreUrl = "https://appassets.androidplatform.net/";
            }
            if (recentRendererCrashCount >= 3) {
                restoreUrl = "https://appassets.androidplatform.net/";
            }

            if (deadView != null) {
                try { deadView.stopLoading(); } catch (Exception ignored) {}
                try {
                    if (webViewContainer != null) {
                        webViewContainer.removeView(deadView);
                    } else if (deadView.getParent() instanceof android.view.ViewGroup) {
                        ((android.view.ViewGroup) deadView.getParent()).removeView(deadView);
                    }
                } catch (Exception ignored) {}
                try { deadView.removeAllViews(); } catch (Exception ignored) {}
                try { deadView.destroy(); } catch (Exception ignored) {}
            }
            if (webView == deadView) {
                webView = null;
            }

            int bgColor = "dark".equalsIgnoreCase(currentSystemTheme) ? Color.parseColor("#0A0A0A") : Color.WHITE;
            if (mainRoot != null) mainRoot.setBackgroundColor(bgColor);
            if (webViewContainer != null) webViewContainer.setBackgroundColor(bgColor);

            final String finalUrl = restoreUrl;
            if (!isActivityResumed) {
                lastActiveWebUrl = finalUrl;
                needsReloadOnResume = true;
                return;
            }

            long delayMs = recentRendererCrashCount >= 3 ? 900L : 50L;
            splashHandler.postDelayed(() -> rebuildWebViewInPlace(finalUrl, recentRendererCrashCount >= 3), delayMs);
        });
    }

    private void rebuildWebViewInPlace(String targetUrl, boolean clearCache) {
        if (isFinishing() || isDestroyed()) return;
        String safeUrl = (targetUrl != null && targetUrl.startsWith("https://appassets.androidplatform.net/"))
                ? targetUrl
                : "https://appassets.androidplatform.net/";
        try {
            if (webView != null) {
                try { webView.stopLoading(); } catch (Exception ignored) {}
                try {
                    if (webViewContainer != null) webViewContainer.removeView(webView);
                } catch (Exception ignored) {}
                try { webView.removeAllViews(); } catch (Exception ignored) {}
                try { webView.destroy(); } catch (Exception ignored) {}
                webView = null;
            }
            WebView freshWebView = new WebView(this);
            freshWebView.setId(R.id.webView);
            if (webViewContainer != null) {
                webViewContainer.addView(freshWebView, new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                ));
            }
            attachWebViewGestureExclusion(freshWebView);
            configureWebViewInstance(freshWebView, clearCache);
            webView = freshWebView;
            lastActiveWebUrl = safeUrl;
            freshWebView.loadUrl(safeUrl);
        } catch (Exception e) {
            Log.e("BanterLoreWeb", "rebuildWebViewInPlace failed: " + e.getMessage());
        }
    }

    private void initFcmTokenRegistration() {
        try {
            com.google.firebase.messaging.FirebaseMessaging.getInstance().getToken()
                    .addOnSuccessListener(token -> {
                        if (token != null && !token.trim().isEmpty()) {
                            getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
                                    .edit()
                                    .putString("fcm_token", token.trim())
                                    .apply();
                            BanterLoreMessagingService.syncStoredTokenAsync(MainActivity.this);
                            runOnUiThread(() -> {
                                if (webView != null) {
                                    String safeToken = JSONObject.quote(token.trim());
                                    webView.evaluateJavascript(
                                            "(function(){try{window.dispatchEvent(new CustomEvent('banterlore:fcm-token',{detail:{token:" + safeToken + "}}));}catch(e){}})()",
                                            null
                                    );
                                }
                            });
                        }
                    })
                    .addOnFailureListener(err -> Log.w("BanterLoreFCM", "FCM getToken skipped: " + err.getMessage()));
        } catch (Throwable err) {
            Log.w("BanterLoreFCM", "FCM initialization skipped: " + err.getMessage());
        }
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
        directReplySentReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (webView == null || intent == null) return;
                String partnerId = intent.getStringExtra(DirectReplyReceiver.EXTRA_PARTNER_ID);
                String replyText = intent.getStringExtra(DirectReplyReceiver.EXTRA_REPLY_TEXT);
                final String safePartner = JSONObject.quote(partnerId != null ? partnerId : "");
                final String safeReply = JSONObject.quote(replyText != null ? replyText : "");
                runOnUiThread(() -> {
                    if (webView == null) return;
                    webView.evaluateJavascript(
                            "(function(){try{var p=" + safePartner + ",m=" + safeReply + ";" +
                                    "window.dispatchEvent(new CustomEvent('banterlore:chat_read',{detail:{partnerId:p}}));" +
                                    "var md={partnerId:p,timestamp:new Date().toISOString()};if(m){md.lastMessage=m;}" +
                                    "window.dispatchEvent(new CustomEvent('banterlore:message_sent',{detail:md}));" +
                                    "window.dispatchEvent(new CustomEvent('banterlore:unread-updated'));" +
                                    "}catch(e){}})()",
                            null
                    );
                });
            }
        };
        ContextCompat.registerReceiver(
                this,
                directReplySentReceiver,
                new IntentFilter(DirectReplyReceiver.ACTION_DIRECT_REPLY_SENT),
                ContextCompat.RECEIVER_NOT_EXPORTED
        );
        alertsBadgeReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                if ("com.banterlore.app.ALERTS_BADGE_REFRESH_REQUESTED".equals(intent.getAction())) {
                    // A push can arrive while the app is open; refresh the server unread counts immediately.
                    syncUnreadBadgesAsync();
                    return;
                }
                final int count = intent.getIntExtra("count", -1);
                if (count < 0) return;
                final String badgeUid = intent.getStringExtra("user_id");
                com.banterlore.app.upload.SupabaseClient.init(MainActivity.this);
                final String activeUid = com.banterlore.app.upload.SupabaseClient.getCurrentUserId();
                if (badgeUid != null && !badgeUid.trim().isEmpty()
                        && activeUid != null && !activeUid.trim().isEmpty()
                        && !badgeUid.trim().equals(activeUid.trim())) {
                    return;
                }
                final String safeUid = org.json.JSONObject.quote(badgeUid != null ? badgeUid.trim() : "");
                runOnUiThread(() -> {
                    if (webView == null) return;
                    webView.evaluateJavascript(
                            "try{if(window.__banterLoreSetAlertsBadge){window.__banterLoreSetAlertsBadge(" + count + "," + safeUid + ");}}catch(e){}",
                            null
                    );
                });
            }
        };
        IntentFilter alertsBadgeFilter = new IntentFilter("com.banterlore.app.ALERTS_BADGE_UPDATED");
        alertsBadgeFilter.addAction("com.banterlore.app.ALERTS_BADGE_REFRESH_REQUESTED");
        ContextCompat.registerReceiver(
                this,
                alertsBadgeReceiver,
                alertsBadgeFilter,
                ContextCompat.RECEIVER_NOT_EXPORTED
        );
        chatsBadgeReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                final int count = intent.getIntExtra("count", -1);
                if (count < 0) return;
                final String badgeUid = intent.getStringExtra("user_id");
                com.banterlore.app.upload.SupabaseClient.init(MainActivity.this);
                final String activeUid = com.banterlore.app.upload.SupabaseClient.getCurrentUserId();
                if (badgeUid != null && !badgeUid.trim().isEmpty()
                        && activeUid != null && !activeUid.trim().isEmpty()
                        && !badgeUid.trim().equals(activeUid.trim())) {
                    return;
                }
                final String safeUid = org.json.JSONObject.quote(badgeUid != null ? badgeUid.trim() : "");
                runOnUiThread(() -> {
                    if (webView == null) return;
                    webView.evaluateJavascript(
                            "try{if(window.__banterLoreSetChatsBadge){window.__banterLoreSetChatsBadge(" + count + "," + safeUid + ");}}catch(e){}",
                            null
                    );
                });
            }
        };
        ContextCompat.registerReceiver(
                this,
                chatsBadgeReceiver,
                new IntentFilter("com.banterlore.app.CHATS_BADGE_UPDATED"),
                ContextCompat.RECEIVER_NOT_EXPORTED
        );
    }

    private void syncUnreadBadgesAsync() {
        if (!badgeSyncInFlight.compareAndSet(false, true)) return;
        new Thread(() -> {
            try {
                SupabaseClient.init(MainActivity.this);
                String uid = SupabaseClient.getCurrentUserId();
                if (uid == null || uid.trim().isEmpty()) {
                    uid = NotificationHelper.getCurrentAccountId(MainActivity.this);
                }
                String token = SupabaseClient.getCurrentUserToken();
                if (uid == null || uid.trim().isEmpty() || token == null || token.trim().isEmpty()) {
                    return;
                }
                okhttp3.OkHttpClient http = new okhttp3.OkHttpClient.Builder()
                        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                        .readTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
                        .build();

                java.util.LinkedHashSet<String> idSet = new java.util.LinkedHashSet<>();
                String cleanUid = uid.trim();
                idSet.add(cleanUid);
                try {
                    String profUrl = SupabaseClient.SUPABASE_URL + "/rest/v1/profiles"
                            + "?or=(id.eq." + cleanUid + ",user_id.eq." + cleanUid + ")"
                            + "&select=id&limit=3";
                    okhttp3.Request profReq = new okhttp3.Request.Builder()
                            .url(profUrl)
                            .addHeader("apikey", SupabaseClient.ANON_KEY)
                            .addHeader("Authorization", "Bearer " + token)
                            .build();
                    try (okhttp3.Response pResp = http.newCall(profReq).execute()) {
                        if (pResp.isSuccessful() && pResp.body() != null) {
                            org.json.JSONArray pArr = new org.json.JSONArray(pResp.body().string());
                            for (int i = 0; i < pArr.length(); i++) {
                                org.json.JSONObject pRow = pArr.optJSONObject(i);
                                String pid = pRow != null ? pRow.optString("id", "").trim() : "";
                                if (!pid.isEmpty()) idSet.add(pid);
                            }
                        }
                    }
                } catch (Exception ignored) {}
                StringBuilder inBuf = new StringBuilder();
                for (String id : idSet) {
                    if (inBuf.length() > 0) inBuf.append(",");
                    inBuf.append(id);
                }
                String idFilter = idSet.size() > 1 ? "in.(" + inBuf + ")" : "eq." + cleanUid;

                // 1. Unread Direct Messages count
                int unreadChats = -1;
                try {
                    String dmUrl = SupabaseClient.SUPABASE_URL + "/rest/v1/direct_messages"
                            + "?receiver_id=" + idFilter
                            + "&is_read=eq.false&select=id,sender_id&limit=200";
                    okhttp3.Request dmReq = new okhttp3.Request.Builder()
                            .url(dmUrl)
                            .addHeader("apikey", SupabaseClient.ANON_KEY)
                            .addHeader("Authorization", "Bearer " + token)
                            .build();
                    try (okhttp3.Response resp = http.newCall(dmReq).execute()) {
                        if (resp.isSuccessful() && resp.body() != null) {
                            org.json.JSONArray arr = new org.json.JSONArray(resp.body().string());
                            int c = 0;
                            for (int i = 0; i < arr.length(); i++) {
                                org.json.JSONObject row = arr.optJSONObject(i);
                                if (row == null) continue;
                                String sid = row.optString("sender_id", "").trim();
                                if (!sid.isEmpty() && idSet.contains(sid)) continue;
                                c++;
                            }
                            unreadChats = c;
                        }
                    }
                } catch (Exception ignored) {}

                // 2. Unread Alerts count (excluding legacy "Time for a Laugh")
                int unreadAlerts = -1;
                try {
                    String alertsUrl = SupabaseClient.SUPABASE_URL + "/rest/v1/user_notifications"
                            + "?user_id=" + idFilter
                            + "&is_read=eq.false&select=id,notifications(title,message)&limit=100";
                    okhttp3.Request alertsReq = new okhttp3.Request.Builder()
                            .url(alertsUrl)
                            .addHeader("apikey", SupabaseClient.ANON_KEY)
                            .addHeader("Authorization", "Bearer " + token)
                            .build();
                    try (okhttp3.Response resp = http.newCall(alertsReq).execute()) {
                        if (resp.isSuccessful() && resp.body() != null) {
                            org.json.JSONArray arr = new org.json.JSONArray(resp.body().string());
                            int c = 0;
                            for (int i = 0; i < arr.length(); i++) {
                                org.json.JSONObject row = arr.optJSONObject(i);
                                if (row == null) continue;
                                org.json.JSONObject nObj = row.optJSONObject("notifications");
                                String tl = nObj != null ? nObj.optString("title", "") : "";
                                String ms = nObj != null ? nObj.optString("message", "") : "";
                                if (NotificationHelper.isRemovedLaughNotification("", tl + " " + ms)) continue;
                                c++;
                            }
                            unreadAlerts = c;
                        }
                    }
                } catch (Exception ignored) {}

                final int finalChats = unreadChats;
                final int finalAlerts = unreadAlerts;
                final String safeUid = org.json.JSONObject.quote(uid.trim());
                if (finalChats >= 0) {
                    getSharedPreferences("banterlore_native_chats_v2", MODE_PRIVATE)
                            .edit()
                            .putInt("last_chats_unread_count_" + uid.trim(), finalChats)
                            .apply();
                }
                if (finalAlerts >= 0) {
                    getSharedPreferences("banterlore_native_alerts_v2", MODE_PRIVATE)
                            .edit()
                            .putInt("last_alerts_unread_count_" + uid.trim(), finalAlerts)
                            .apply();
                }
                runOnUiThread(() -> {
                    if (webView == null) return;
                    StringBuilder js = new StringBuilder("try{");
                    if (finalChats >= 0) {
                        js.append("if(window.__banterLoreSetChatsBadge){window.__banterLoreSetChatsBadge(")
                                .append(finalChats).append(",").append(safeUid).append(");}");
                    }
                    if (finalAlerts >= 0) {
                        js.append("if(window.__banterLoreSetAlertsBadge){window.__banterLoreSetAlertsBadge(")
                                .append(finalAlerts).append(",").append(safeUid).append(");}");
                    }
                    js.append("}catch(e){}");
                    webView.evaluateJavascript(js.toString(), null);
                });
            } catch (Exception ignored) {
            } finally {
                badgeSyncInFlight.set(false);
            }
        }, "bl-badge-sync").start();
    }

    private void sweepOrphanedUploadNotifications() {
        try {
            // Always clean up any progress notifications older than 10 minutes
            NotificationHelper.cancelStaleUploadNotifications(getApplicationContext(), 10L * 60L * 1000L);
            new Thread(() -> {
                boolean hasRunningNativeUpload = false;
                try {
                    java.util.List<androidx.work.WorkInfo> infos = androidx.work.WorkManager.getInstance(getApplicationContext())
                            .getWorkInfosByTag("banterlore_upload")
                            .get();
                    if (infos != null) {
                        for (androidx.work.WorkInfo wi : infos) {
                            if (wi != null && (wi.getState() == androidx.work.WorkInfo.State.RUNNING
                                    || wi.getState() == androidx.work.WorkInfo.State.ENQUEUED)) {
                                hasRunningNativeUpload = true;
                                break;
                            }
                        }
                    }
                } catch (Throwable ignored) {}
                if (hasRunningNativeUpload) return;
                runOnUiThread(() -> {
                    if (webView == null) {
                        NotificationHelper.cancelAllUploadNotifications(getApplicationContext());
                        return;
                    }
                    try {
                        webView.evaluateJavascript(
                                "(function(){try{return !!(window.__banterLoreIsUploadActive&&window.__banterLoreIsUploadActive());}catch(e){return false;}})()",
                                val -> {
                                    if (!"true".equalsIgnoreCase(val != null ? val.replace("\"", "").trim() : "")) {
                                        NotificationHelper.cancelAllUploadNotifications(getApplicationContext());
                                    }
                                }
                        );
                    } catch (Throwable ignored) {}
                });
            }).start();
        } catch (Throwable ignored) {}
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
            grantWebPermissionSafely(request, requestedResources);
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
            if (!grantedResources.isEmpty()) {
                grantWebPermissionSafely(req, grantedResources.toArray(new String[0]));
            } else {
                try {
                    req.deny();
                } catch (Exception e) {
                    Log.w("BanterLoreWeb", "Error denying pending web permission: " + e.getMessage());
                }
            }
        } else if (requestCode == NATIVE_CAMERA_PERM_REQUEST) {
            boolean camOk = Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
            Intent intent = new Intent(MainActivity.this, CameraActivity.class);
            intent.putExtra("launch_mode", pendingNativeCameraMode);
            intent.putExtra("initial_upload_tab", camOk ? "camera" : "media");
            intent.putExtra("initial_picker_tab", pendingNativeCameraMode);
            intent.putExtra("videos_only", pendingNativeCameraVideosOnly);
            intent.putExtra("picker_target", pendingNativeCameraTarget);
            startActivityForResult(intent, NATIVE_CAMERA_REQUEST);
            overridePendingTransition(0, 0);
            if (!camOk) {
                Toast.makeText(this, "Camera permission is required to record video or take photos.", Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == NATIVE_LIVE_PERM_REQUEST) {
            boolean camOk = Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
            boolean micOk = Build.VERSION.SDK_INT < 23 || checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            Runnable queued = pendingAgoraActionAfterPerm;
            pendingAgoraActionAfterPerm = null;
            if (camOk && micOk) {
                if (queued != null) {
                    queued.run();
                } else {
                    activateNativeLivePreview(pendingLivePreviewFacing);
                }
            } else {
                Toast.makeText(this, "Camera & Microphone permissions are required to Go Live.", Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == NOTIFICATION_PERMISSION_REQUEST) {
            boolean granted = Build.VERSION.SDK_INT < 33 || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
            if (granted) {
                try {
                    BanterLoreMessagingService.syncStoredTokenAsync(MainActivity.this);
                } catch (Exception ignored) {}
            }
            if (granted && pendingPushAfterPerm != null) {
                Runnable r = pendingPushAfterPerm;
                pendingPushAfterPerm = null;
                r.run();
            } else {
                pendingPushAfterPerm = null;
            }
        }
    }

    private void deliverNotificationRoute(@Nullable Intent intent) {
        if (intent == null) return;
        String route = resolveDeepLinkRoute(intent);
        if (route == null || route.trim().isEmpty()) return;

        pendingNotificationTargetUserId = intent.getStringExtra("target_user_id");
        String openedPushRecordId = intent.getStringExtra("native_push_record_id");
        String openedServerNotificationId = intent.getStringExtra("server_notification_id");
        if (!TextUtils.isEmpty(openedPushRecordId)) {
            NotificationHelper.markNotificationAsRead(this, openedPushRecordId);
        }
        if (!TextUtils.isEmpty(openedServerNotificationId) && !TextUtils.isEmpty(pendingNotificationTargetUserId)) {
            NotificationHelper.markServerNotificationAsRead(this, openedServerNotificationId, pendingNotificationTargetUserId);
        }
        intent.removeExtra("native_push_record_id");
        intent.removeExtra("server_notification_id");
        pendingNotificationTargetEmail = intent.getStringExtra("target_email");
        pendingNotificationTargetHandle = intent.getStringExtra("target_handle");
        pendingNotificationTargetDisplayName = intent.getStringExtra("target_display_name");

        if (tryLaunchNativeDmFromRoute(route, intent)) {
            intent.removeExtra("notification_route");
            intent.removeExtra("route");
            intent.removeExtra("url");
            intent.removeExtra("target_user_id");
            intent.removeExtra("target_email");
            intent.removeExtra("target_handle");
            intent.removeExtra("target_display_name");
            intent.setData(null);
            return;
        }

        String nativeReturnToken = intent.getStringExtra(
                com.banterlore.app.utils.NativeReturnOriginStore.EXTRA_NATIVE_RETURN_TOKEN
        );
        if (nativeReturnToken != null && !nativeReturnToken.trim().isEmpty()) {
            String normalizedPath = normalizeRoutePath(route);
            synchronized (activeNativeReturnStack) {
                activeNativeReturnStack.add(new NativeReturnEntry(nativeReturnToken.trim(), normalizedPath));
                if (activeNativeReturnStack.size() > 16) {
                    activeNativeReturnStack.remove(0);
                }
            }
        }

        pendingNotificationRoute = route;
        executeRouteNavigation(route, nativeReturnToken);
        intent.removeExtra(com.banterlore.app.utils.NativeReturnOriginStore.EXTRA_NATIVE_RETURN_TOKEN);
        intent.removeExtra("notification_route");
        intent.removeExtra("route");
        intent.removeExtra("url");
        intent.removeExtra("target_user_id");
        intent.removeExtra("target_email");
        intent.removeExtra("target_handle");
        intent.removeExtra("target_display_name");
        intent.setData(null);
    }

    private String normalizeRoutePath(@Nullable String route) {
        if (route == null) return "/";
        String clean = sanitizeRouteString(route).trim();
        if (clean.isEmpty()) return "/";
        int qIdx = clean.indexOf('?');
        if (qIdx >= 0) clean = clean.substring(0, qIdx);
        int hIdx = clean.indexOf('#');
        if (hIdx >= 0) clean = clean.substring(0, hIdx);
        return clean.isEmpty() ? "/" : clean;
    }

    private boolean hasMatchingNativeReturn(@Nullable String currentPath) {
        synchronized (activeNativeReturnStack) {
            if (activeNativeReturnStack.isEmpty()) return false;
            NativeReturnEntry top = activeNativeReturnStack.get(activeNativeReturnStack.size() - 1);
            if (top == null || com.banterlore.app.utils.NativeReturnOriginStore.peek(top.token) == null) {
                return false;
            }
            String cur = normalizeRoutePath(currentPath);
            return "/".equals(cur) || cur.equals(top.routePath);
        }
    }

    private boolean popAndReturnToNativeOrigin() {
        NativeReturnEntry entry = null;
        synchronized (activeNativeReturnStack) {
            while (!activeNativeReturnStack.isEmpty()) {
                NativeReturnEntry cand = activeNativeReturnStack.remove(activeNativeReturnStack.size() - 1);
                Intent peeked = com.banterlore.app.utils.NativeReturnOriginStore.peek(cand.token);
                if (peeked != null) {
                    entry = cand;
                    break;
                }
            }
        }
        if (entry == null) return false;
        Intent targetIntent = com.banterlore.app.utils.NativeReturnOriginStore.consume(entry.token);
        if (targetIntent == null) return false;

        final String nextNativeRoute;
        synchronized (activeNativeReturnStack) {
            nextNativeRoute = activeNativeReturnStack.isEmpty()
                    ? ""
                    : activeNativeReturnStack.get(activeNativeReturnStack.size() - 1).routePath;
        }
        runOnUiThread(() -> {
            try {
                if (webView != null) {
                    String safeNext = JSONObject.quote(nextNativeRoute);
                    webView.evaluateJavascript(
                            "(function(){try{" +
                                    "window.__banterLoreNativeReturnRoute=" + safeNext + ";" +
                                    "if(typeof window.__banterLoreNavigate==='function'){window.__banterLorePoppingRoute=true;window.__banterLoreNavigate('/',{replace:true});}" +
                                    "else{window.history.replaceState({},'','/');window.dispatchEvent(new PopStateEvent('popstate'));}" +
                                    "window.__banterLoreRouteHistory=['/'];" +
                                    "try{sessionStorage.setItem('banterlore-route-stack',JSON.stringify(['/']));}catch(e0){}" +
                                    "try{sessionStorage.removeItem('banterlore_auth_return_to');}catch(e1){}" +
                                    "}catch(e){}})()",
                            null
                    );
                }
            } catch (Exception ignored) {}
            try {
                startActivity(targetIntent);
            } catch (Exception e) {
                Log.w("BanterLoreNav", "Failed to return to native origin: " + e.getMessage());
            }
        });
        return true;
    }

    private boolean tryLaunchNativeDmFromRoute(String route, @Nullable Intent sourceIntent) {
        if (route == null) return false;
        String clean = route.trim();
        if (clean.contains("force_web=1")) return false;


        if (clean.startsWith("/search")) {
            String q = "";
            try {
                q = Uri.parse("https://banterlore.app" + clean).getQueryParameter("q");
            } catch (Exception ignored) {}
            startActivity(com.banterlore.app.search.NativeSearchActivity.createIntent(this, q != null ? q : ""));
            return true;
        }
        if (clean.startsWith("/post/")
                && !clean.contains("type=song")
                && !clean.contains("openComments=1")
                && !clean.contains("comments=true")
                && !clean.contains("comment=")) {
            String restPost = clean.substring("/post/".length()).split("[?#/]")[0].trim();
            if (!restPost.isEmpty()) {
                com.banterlore.app.player.NativeAudioManager.pause();
                Intent postIntent = new Intent(this, com.banterlore.app.feed.NativeFeedActivity.class);
                postIntent.putExtra("initial_post_id", restPost);
                startActivity(postIntent);
                return true;
            }
        }

        SupabaseClient.init(this);
        String tok = SupabaseClient.getCurrentUserToken();
        boolean isAuthed = tok != null && !tok.isEmpty() && !tok.equals(SupabaseClient.ANON_KEY);

        // Dashboard/profile restoration (Stops 2-5): exact routes only, so
        // /dashboard/revenue and /dashboard/post/:id stay on web; force_web=1
        // already returned above. Native screens keep their existing design
        // (Verification Badge + Invite & Win cards live there).
        String routePath = clean.split("[?#]")[0];
        if ("/dashboard".equals(routePath)) {
            if (!isAuthed) return false;
            startActivity(com.banterlore.app.dashboard.NativeDashboardActivity.createIntent(this));
            return true;
        }
        if ("/profile".equals(routePath)) {
            if (!isAuthed) return false;
            startActivity(com.banterlore.app.profile.NativeProfileActivity.createOwnIntent(this));
            return true;
        }
        if (routePath.startsWith("/user/")) {
            String uid = Uri.decode(routePath.substring("/user/".length()).split("/")[0].trim());
            if (!uid.isEmpty()) {
                startActivity(com.banterlore.app.profile.NativeProfileActivity.createUserIntent(this, uid));
                return true;
            }
        }

        if (clean.equals("/notifications") || clean.startsWith("/notifications?") || clean.startsWith("/notifications#")) {
            if (!isAuthed) return false;
            startActivity(com.banterlore.app.notifications.NativeNotificationsActivity.createIntent(this, clean));
            return true;
        }
        // Admin Center stays on its established web route (openNativeAdminBadges /
        // Currency subpanels unchanged); dashboard/profile restored to native above.
        // Groups are native. Every group route shape lands on the native
        // Groups tab / group thread / account group settings; previously
        // /messages?tab=groups and /messages/groups fell through to the
        // bundled web screen, which is where groups got lost.
        if (clean.equals("/messages/settings/groups") || clean.equals("/settings/groups")) {
            if (!isAuthed) return false;
            startActivity(com.banterlore.app.chat.NativeChatActivity.createGroupSettingsIntent(this));
            return true;
        }
        if (clean.equals("/messages") || clean.startsWith("/messages?")
                || clean.startsWith("/messages#")) {
            if (!isAuthed) return false;
            try {
                Uri u = Uri.parse("https://banterlore.app" + clean);
                // Story deep links keep their existing web handling.
                if (u.getQueryParameter("story_id") != null) return false;
                String gid = u.getQueryParameter("group_id");
                String invite = u.getQueryParameter("group_invite");
                String code = u.getQueryParameter("code");
                String messageId = u.getQueryParameter("message");
                if (messageId == null) messageId = u.getQueryParameter("message_id");
                if (gid != null && !gid.trim().isEmpty()) {
                    startActivity(com.banterlore.app.chat.NativeChatActivity.createGroupThreadIntent(
                            this, gid.trim(), "", "", "", false, false, false, 1,
                            messageId != null ? messageId.trim() : "",
                            code != null ? code.trim() : ""));
                    return true;
                }
                if (invite != null && !invite.trim().isEmpty()) {
                    if (code != null && !code.trim().isEmpty()) {
                        // Legacy invite link: group id + invite code.
                        startActivity(com.banterlore.app.chat.NativeChatActivity.createGroupThreadIntent(
                                this, invite.trim(), "", "", "", false, false, false, 1,
                                "", code.trim()));
                    } else {
                        startActivity(com.banterlore.app.chat.NativeChatActivity
                                .createGroupInviteIntent(this, invite.trim()));
                    }
                    return true;
                }
                if ("groups".equalsIgnoreCase(u.getQueryParameter("tab"))) {
                    String sub = u.getQueryParameter("subtab");
                    com.banterlore.app.chat.GroupSubTab subTab =
                            "private".equalsIgnoreCase(sub)
                                    ? com.banterlore.app.chat.GroupSubTab.PRIVATE
                                    : ("mine".equalsIgnoreCase(sub) || "my".equalsIgnoreCase(sub)
                                            ? com.banterlore.app.chat.GroupSubTab.MINE
                                            : com.banterlore.app.chat.GroupSubTab.PUBLIC);
                    startActivity(com.banterlore.app.chat.NativeChatActivity.createGroupsIntent(this, subTab));
                    return true;
                }
            } catch (Exception ignored) {}
            startActivity(com.banterlore.app.chat.NativeChatActivity.createInboxIntent(this));
            return true;
        }
        if (clean.startsWith("/groups/invite/") || clean.startsWith("/groups/join/")) {
            if (!isAuthed) return false;
            String prefix = clean.startsWith("/groups/invite/") ? "/groups/invite/" : "/groups/join/";
            String code = clean.substring(prefix.length()).split("[?#/]")[0].trim();
            if (!code.isEmpty()) {
                startActivity(com.banterlore.app.chat.NativeChatActivity
                        .createGroupInviteIntent(this, Uri.decode(code)));
                return true;
            }
            return false;
        }

        if (!clean.startsWith("/messages/")) return false;
        String rest = clean.substring("/messages/".length());
        String partnerId = rest.split("[?#/]")[0].trim();
        if ("groups".equalsIgnoreCase(partnerId) || "group".equalsIgnoreCase(partnerId)) {
            if (!isAuthed) return false;
            String[] segs = rest.split("[?#]")[0].split("/");
            if (segs.length >= 2 && segs[1] != null && !segs[1].trim().isEmpty()) {
                String messageId = "";
                String code = "";
                try {
                    Uri u = Uri.parse("https://banterlore.app" + clean);
                    String m = u.getQueryParameter("message");
                    if (m == null) m = u.getQueryParameter("message_id");
                    if (m != null) messageId = m.trim();
                    String c = u.getQueryParameter("code");
                    if (c != null) code = c.trim();
                } catch (Exception ignored) {}
                startActivity(com.banterlore.app.chat.NativeChatActivity.createGroupThreadIntent(
                        this, Uri.decode(segs[1].trim()), "", "", "", false, false, false, 1,
                        messageId, code));
                return true;
            }
            startActivity(com.banterlore.app.chat.NativeChatActivity.createGroupsIntent(this));
            return true;
        }
        if (partnerId.isEmpty() || "settings".equalsIgnoreCase(partnerId)) {
            return false;
        }
        if (!isAuthed) {
            return false;
        }
        String partnerName = sourceIntent != null ? sourceIntent.getStringExtra("target_display_name") : "";
        Intent chatIntent = com.banterlore.app.chat.NativeChatActivity.createThreadIntent(
                this,
                partnerId,
                partnerName != null ? partnerName : "",
                ""
        );
        startActivity(chatIntent);
        return true;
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
                String refQ = data.getQueryParameter("ref");
                if (refQ != null && !refQ.trim().isEmpty()) {
                    InstallReferrerHelper.setPendingInviteRef(this, refQ.trim());
                }
                String r = data.getQueryParameter("route");
                if (r != null && !r.trim().isEmpty()) {
                    String s = sanitizeRouteString(r);
                    captureInviteRefFromRoute(s);
                    return s;
                }
            }
            if ("auth-callback".equalsIgnoreCase(host)
                    || "native-feed".equalsIgnoreCase(host)
                    || "native-messages".equalsIgnoreCase(host)
                    || "native-chat".equalsIgnoreCase(host)) {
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
            if (isOAuthCallbackUri(data)) {
                return null;
            }
            String path = data.getPath();
            String query = data.getQuery();
            String refParam = data.getQueryParameter("ref");
            if (refParam == null || refParam.trim().isEmpty()) {
                refParam = data.getQueryParameter("invite");
            }
            if (refParam != null && !refParam.trim().isEmpty()) {
                InstallReferrerHelper.recordSilentInviteInstall(this, refParam.trim());
                com.banterlore.app.utils.ExternalShareAttributionManager.captureAndProcessAsync(this, data);
            }
            if (path == null || path.isEmpty() || "/".equals(path)) {
                String routeParam = data.getQueryParameter("route");
                if (routeParam != null && !routeParam.trim().isEmpty()) {
                    String s = sanitizeRouteString(routeParam);
                    captureInviteRefFromRoute(s);
                    return s;
                }
                String postParam = data.getQueryParameter("post");
                if (postParam != null && !postParam.trim().isEmpty()) {
                    return "/post/" + postParam.trim();
                }
                String songParam = data.getQueryParameter("song");
                if (songParam != null && !songParam.trim().isEmpty()) {
                    return "/song/" + songParam.trim();
                }
                String userParam = data.getQueryParameter("user");
                if (userParam == null || userParam.trim().isEmpty()) {
                    userParam = data.getQueryParameter("profile");
                }
                if (userParam != null && !userParam.trim().isEmpty()) {
                    return "/user/" + userParam.trim();
                }
                String liveParam = data.getQueryParameter("live");
                if (liveParam != null && !liveParam.trim().isEmpty()) {
                    return "/live/" + liveParam.trim();
                }
                String soundParam = data.getQueryParameter("sound");
                if (soundParam != null && !soundParam.trim().isEmpty()) {
                    return "/sound/" + soundParam.trim();
                }
                String comicParam = data.getQueryParameter("comic");
                if (comicParam != null && !comicParam.trim().isEmpty()) {
                    return "/comic/" + comicParam.trim();
                }
                String hashtagParam = data.getQueryParameter("hashtag");
                if (hashtagParam != null && !hashtagParam.trim().isEmpty()) {
                    return "/hashtag/" + Uri.encode(hashtagParam.trim());
                }
                String productParam = data.getQueryParameter("product");
                if (productParam != null && !productParam.trim().isEmpty()) {
                    return "/shop/product/" + productParam.trim();
                }
                String storyParam = data.getQueryParameter("story");
                if (storyParam == null || storyParam.trim().isEmpty()) {
                    storyParam = data.getQueryParameter("story_id");
                }
                if (storyParam != null && !storyParam.trim().isEmpty()) {
                    return "/messages?story_id=" + Uri.encode(storyParam.trim());
                }
                String groupParam = data.getQueryParameter("group_invite");
                if (groupParam == null || groupParam.trim().isEmpty()) {
                    groupParam = data.getQueryParameter("group");
                }
                if (groupParam != null && !groupParam.trim().isEmpty()) {
                    String codeParam = data.getQueryParameter("code");
                    String codeSuffix = (codeParam != null && !codeParam.trim().isEmpty())
                            ? ("&code=" + Uri.encode(codeParam.trim()))
                            : "";
                    return "/messages?group_invite=" + Uri.encode(groupParam.trim()) + codeSuffix;
                }
                if (refParam != null && !refParam.trim().isEmpty()) {
                    // Process invite silently in background; open app normally.
                    return "/";
                }
                return "/";
            }
            if ("/join".equalsIgnoreCase(path)) {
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
            com.banterlore.app.utils.ExternalShareAttributionManager.captureAndProcessFromRouteAsync(this, route);
            Uri parsed = Uri.parse("https://banterlore.app" + (route.startsWith("/") ? route : "/" + route));
            String ref = parsed.getQueryParameter("ref");
            if (ref == null || ref.trim().isEmpty()) {
                ref = parsed.getQueryParameter("invite");
            }
            if (ref != null && !ref.trim().isEmpty()) {
                InstallReferrerHelper.setPendingInviteRef(this, ref.trim());
            }
        } catch (Exception ignored) {}
    }

    private static String sanitizeRouteString(String r) {
        String trimmed = r.trim();
        String lower = trimmed.toLowerCase(java.util.Locale.US);
        if (lower.startsWith("javascript:") || lower.startsWith("data:")
                || lower.startsWith("file:") || lower.startsWith("content:")
                || lower.startsWith("blob:") || lower.startsWith("vbscript:")) {
            return "/";
        }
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
        if (trimmed.startsWith("/s/live/")) {
            return "/live/" + trimmed.substring("/s/live/".length());
        }
        if (trimmed.startsWith("/s/sound/")) {
            return "/sound/" + trimmed.substring("/s/sound/".length());
        }
        if (trimmed.startsWith("/s/story/")) {
            String rest = trimmed.substring("/s/story/".length());
            int qIdx = rest.indexOf('?');
            String sid = qIdx >= 0 ? rest.substring(0, qIdx) : rest;
            return "/messages?story_id=" + Uri.encode(sid.trim());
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
        executeRouteNavigation(route, null);
    }

    public void executeRouteNavigation(String route, @Nullable String nativeReturnToken) {
        if (webView == null || route == null || route.trim().isEmpty()) return;
        final String targetRoute = sanitizeRouteString(route);
        captureInviteRefFromRoute(targetRoute);
        final String safe = JSONObject.quote(targetRoute);
        final String safeNativeReturnRoute = (nativeReturnToken != null && !nativeReturnToken.trim().isEmpty())
                ? JSONObject.quote(normalizeRoutePath(targetRoute))
                : "null";
        final String pendingRef = InstallReferrerHelper.getPendingInviteRef(this);
        final String safeRef = JSONObject.quote(pendingRef != null ? pendingRef : "");
        final String safeTargetUserId = JSONObject.quote(pendingNotificationTargetUserId != null ? pendingNotificationTargetUserId : "");
        final String safeTargetEmail = JSONObject.quote(pendingNotificationTargetEmail != null ? pendingNotificationTargetEmail : "");
        final String safeTargetHandle = JSONObject.quote(pendingNotificationTargetHandle != null ? pendingNotificationTargetHandle : "");
        final String safeTargetDisplay = JSONObject.quote(pendingNotificationTargetDisplayName != null ? pendingNotificationTargetDisplayName : "");

        if (targetRoute.contains("/live") || targetRoute.contains("live-hub")) {
            isWatchingLiveStream = true;
            if (targetRoute.contains("from=push")) {
                pendingLiveReturnOrigin = "push";
            } else if (targetRoute.contains("from=notifications")) {
                pendingLiveReturnOrigin = "notifications";
            }
        } else {
            isWatchingLiveStream = false;
        }

        String js = "(function(){" +
                "var p=" + safe + ";" +
                "var nRet=" + safeNativeReturnRoute + ";" +
                "var ref=" + safeRef + ";" +
                "var tUid=" + safeTargetUserId + ";" +
                "var tEmail=" + safeTargetEmail + ";" +
                "var tHandle=" + safeTargetHandle + ";" +
                "var tDisplay=" + safeTargetDisplay + ";" +
                "if(nRet){try{window.__banterLoreNativeReturnRoute=nRet;}catch(eN){}}" +
                "if(ref){try{localStorage.setItem('banterlore_pending_invite_ref',ref);window.dispatchEvent(new CustomEvent('banterlore:invite_congrats_check',{detail:{ref:ref}}));}catch(eR){}}" +
                "if(!p) return;" +
                "try {" +
                "  if(tUid && typeof window.__banterLoreHandleNotificationTap === 'function') {" +
                "    window.__banterLoreHandleNotificationTap({route:p,targetUserId:tUid,targetEmail:tEmail,targetHandle:tHandle,targetDisplayName:tDisplay});" +
                "    return;" +
                "  }" +
                "  var current = window.location.pathname + window.location.search;" +
                "  if(current === p) { return; }" +
                "  if(nRet){try{window.__banterLoreRouteHistory=['/'];sessionStorage.setItem('banterlore-route-stack',JSON.stringify(['/']));if(nRet==='/auth'){sessionStorage.removeItem('banterlore_auth_return_to');}}catch(eS){}}" +
                "  window.__banterLorePreviousRoute = current;" +
                "  window.__banterLorePendingRoute = p;" +
                "  if(tUid){window.__banterLorePendingNotifTarget={route:p,targetUserId:tUid,targetEmail:tEmail,targetHandle:tHandle,targetDisplayName:tDisplay};}" +
                "  try { sessionStorage.setItem('banterlore_deep_link_origin', current); } catch(e0) {}" +
                "  if(typeof window.__banterLoreNavigate === 'function') {" +
                "    window.__banterLoreNavigate(p);" +
                "  }" +
                "  window.dispatchEvent(new CustomEvent('banterlore:navigate', {detail: {route: p}}));" +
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
        boolean hasAudio = false;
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
                    } else if (t.startsWith("audio/") || t.equals(".mp3") || t.equals(".wav")
                            || t.equals(".m4a") || t.equals(".aac") || t.equals(".ogg")
                            || t.equals(".flac") || t.equals(".opus")) {
                        hasAudio = true;
                        hasNonVisualType = true;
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

        if (hasAudio && !hasImage && !hasVideo) {
            Intent audioIntent = new Intent(Intent.ACTION_GET_CONTENT);
            audioIntent.addCategory(Intent.CATEGORY_OPENABLE);
            audioIntent.setType("audio/*");
            audioIntent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "audio/*", "audio/mpeg", "audio/mp4", "audio/x-m4a",
                    "audio/wav", "audio/x-wav", "audio/aac", "audio/ogg",
                    "audio/flac", "audio/webm"
            });
            audioIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (allowMultiple) {
                audioIntent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            }
            return Intent.createChooser(audioIntent, "Select Audio Track");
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
        // Preserve the WebView history and current SPA route when Android recreates
        // this activity after configuration changes or process recreation.
        if (webView != null) {
            try {
                webView.saveState(outState);
            } catch (Exception error) {
                Log.w("BanterLoreWeb", "Unable to save WebView state: " + error.getMessage());
            }
        }
        if (lastActiveWebUrl != null) {
            outState.putString("last_active_web_url", lastActiveWebUrl);
        }
        outState.putBoolean("awaiting_paystack_checkout", awaitingPaystackCheckout);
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
        if (pendingNativeCameraMode != null) {
            outState.putString("pending_native_camera_mode", pendingNativeCameraMode);
        }
        outState.putBoolean("pending_native_camera_videos_only", pendingNativeCameraVideosOnly);
        if (pendingNativePickerTarget != null) {
            outState.putString("pending_native_picker_target", pendingNativePickerTarget);
        }
    }

    private static boolean isUploadAreaTarget(@Nullable String target) {
        if (target == null || target.trim().isEmpty()) return true;
        String t = target.trim();
        return "upload".equalsIgnoreCase(t)
                || "media".equalsIgnoreCase(t)
                || "camera".equalsIgnoreCase(t)
                || "words".equalsIgnoreCase(t)
                || "text".equalsIgnoreCase(t)
                || "photo".equalsIgnoreCase(t)
                || "photos".equalsIgnoreCase(t)
                || "video".equalsIgnoreCase(t);
    }

    private void launchNativeCameraActivity(String mode, String target) {
        String cleanTarget = (target != null && !target.trim().isEmpty()) ? target.trim() : "upload";
        boolean uploadArea = isUploadAreaTarget(cleanTarget);
        String rawMode = mode != null ? mode.trim().toLowerCase(java.util.Locale.US) : "video";
        boolean videosOnly = !uploadArea && !"photo".equals(rawMode) && !"photos".equals(rawMode);
        String initialUploadTab;
        String cleanMode;
        if (!videosOnly && ("words".equals(rawMode) || "text".equals(rawMode))) {
            initialUploadTab = "words";
            cleanMode = "video";
        } else if ("media".equals(rawMode) || "picker".equals(rawMode)) {
            initialUploadTab = "media";
            cleanMode = "video";
        } else if (!videosOnly && ("photo".equals(rawMode) || "photos".equals(rawMode))) {
            initialUploadTab = "camera";
            cleanMode = "photo";
        } else {
            initialUploadTab = "camera";
            cleanMode = "video";
        }
        pendingNativeCameraMode = cleanMode;
        pendingNativeCameraTarget = cleanTarget;
        pendingNativeCameraVideosOnly = videosOnly;
        releaseWebViewCameras();
        if (uploadArea && webView != null) {
            webView.evaluateJavascript(
                    "(function(){try{" +
                    "window.__banterLoreEnteringNativeStudio=true;" +
                    "var p=window.location.pathname||'';" +
                    "if(p!=='/upload/media'&&typeof window.__banterLoreNavigate==='function'){" +
                    "  window.__banterLoreNavigate('/upload/media');" +
                    "}" +
                    "}catch(e){}})()",
                    null
            );
        }
        if ("camera".equals(initialUploadTab) && Build.VERSION.SDK_INT >= 23) {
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
        intent.putExtra("initial_upload_tab", initialUploadTab);
        intent.putExtra("initial_picker_tab", cleanMode);
        intent.putExtra("videos_only", videosOnly);
        intent.putExtra("picker_target", cleanTarget);
        startActivityForResult(intent, NATIVE_CAMERA_REQUEST);
        overridePendingTransition(0, 0);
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

    private void launchNativeMediaPicker(@Nullable String initialTab, boolean appendPhotos) {
        String tab = initialTab != null ? initialTab : "video";
        if (webView != null) {
            webView.evaluateJavascript(
                    "(function(){try{" +
                    "window.__banterLoreEnteringNativeStudio=true;" +
                    "var p=window.location.pathname||'';" +
                    "if(p!=='/upload/media'&&typeof window.__banterLoreNavigate==='function'){" +
                    "  window.__banterLoreNavigate('/upload/media');" +
                    "}" +
                    "}catch(e){}})()",
                    null
            );
        }
        if (!appendPhotos) {
            Intent intent = new Intent(MainActivity.this, CameraActivity.class);
            intent.putExtra("launch_mode", tab);
            intent.putExtra("initial_upload_tab", "media");
            intent.putExtra("initial_picker_tab", tab);
            startActivityForResult(intent, NATIVE_CAMERA_REQUEST);
            overridePendingTransition(0, 0);
            return;
        }
        pendingNativePickerTarget = "upload";
        pendingNativePickerAppend = true;
        Intent intent = new Intent(MainActivity.this, MediaPickerActivity.class);
        intent.putExtra("initial_tab", tab);
        intent.putExtra("append_photos", true);
        intent.putExtra("picker_target", "upload");
        startActivityForResult(intent, NATIVE_MEDIA_PICKER_REQUEST);
        overridePendingTransition(0, 0);
    }

    private void launchNativeMediaPickerVideosOnly(String target) {
        String cleanTarget = (target != null && !target.trim().isEmpty()) ? target.trim() : "shop";
        pendingNativePickerTarget = cleanTarget;
        pendingNativePickerAppend = false;
        Intent intent = new Intent(MainActivity.this, MediaPickerActivity.class);
        intent.putExtra("initial_tab", "video");
        intent.putExtra("append_photos", false);
        intent.putExtra("videos_only", true);
        intent.putExtra("picker_target", cleanTarget);
        startActivityForResult(intent, NATIVE_MEDIA_PICKER_REQUEST);
        overridePendingTransition(0, 0);
    }

    private void deliverNativeWordsPublish(String text, String bgKey) {
        if (text == null || text.trim().isEmpty()) return;
        try {
            JSONObject payload = new JSONObject();
            payload.put("text", text.trim());
            payload.put("bgKey", (bgKey != null && !bgKey.trim().isEmpty()) ? bgKey.trim() : "ember");
            final String quoted = JSONObject.quote(payload.toString());
            runOnUiThread(() -> {
                if (webView == null) return;
                try {
                    webView.onResume();
                    webView.resumeTimers();
                } catch (Exception ignored) {}
                String js = "(function(){try{" +
                        "window.__banterLoreEnteringNativeStudio=false;" +
                        "var p=window.location.pathname||'';" +
                        "if(p.indexOf('/upload')===0&&typeof window.__banterLoreNavigate==='function'){" +
                        "  window.__banterLoreNavigate('/',{replace:true});" +
                        "}" +
                        "var d=JSON.parse(" + quoted + ");" +
                        "window.__banterLorePendingWordsPublish=d;" +
                        "if(typeof window.__banterLorePublishWordsPost==='function'){" +
                        "  window.__banterLorePendingWordsPublish=null;" +
                        "  window.__banterLorePublishWordsPost(d.text, d.bgKey);" +
                        "}else{" +
                        "  window.dispatchEvent(new CustomEvent('banterlore:publish-words',{detail:d}));" +
                        "}" +
                        "}catch(e){console.warn('publishWords err',e);}})()";
                webView.evaluateJavascript(js, null);
            });
        } catch (Exception e) {
            Log.e("BanterLoreWords", "deliverNativeWordsPublish error", e);
        }
    }

    private void deliverNativeCameraResult(String target, String mediaType, List<String> fileNames) {
        deliverNativeCameraResult(target, mediaType, fileNames, "camera", false);
    }

    private void deliverNativeCameraResult(
            String target,
            String mediaType,
            List<String> fileNames,
            String source,
            boolean append
    ) {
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
            payload.put("target", (target != null && !target.isEmpty()) ? target : "media");
            payload.put("mediaType", "photo".equalsIgnoreCase(mediaType) ? "photo" : "video");
            payload.put("source", source != null ? source : "camera");
            payload.put("append", append);
            payload.put("urls", urls);
            payload.put("captureId", "cap_" + System.currentTimeMillis());
            String quoted = JSONObject.quote(payload.toString());
            runOnUiThread(() -> {
                if (webView == null) return;
                try {
                    webView.onResume();
                    webView.resumeTimers();
                } catch (Exception ignored) {}
                String js = "(function(){try{var d=JSON.parse(" + quoted + ");" +
                        "window.__banterLorePendingNativeCameraResult=d;" +
                        "window.dispatchEvent(new CustomEvent('upload-mode-switch',{detail:'media'}));" +
                        "var p=window.location.pathname||'';" +
                        "var onMedia=(p==='/upload/media'||p==='/upload/video'||p==='/upload/photo'||p==='/upload/photos');" +
                        "if(!onMedia && typeof window.__banterLoreNavigate==='function'){" +
                        "  window.__banterLoreNavigate('/upload/media');" +
                        "}" +
                        "if(typeof window.__banterLoreOnNativeCameraResult==='function'){" +
                        "  window.__banterLoreOnNativeCameraResult(d);" +
                        "}" +
                        "window.dispatchEvent(new CustomEvent('banterlore:native-camera-result',{detail:d}));" +
                        "}catch(e){console.warn('nativeCameraResult err',e);}})()";
                webView.evaluateJavascript(js, null);
            });
        } catch (Exception e) {
            Log.e("BanterLoreCamera", "deliverNativeCameraResult error", e);
        }
    }

    private void deliverTargetedNativeMediaResult(
            String target,
            String mediaType,
            List<String> fileNames,
            String source
    ) {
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
            payload.put("target", (target != null && !target.isEmpty()) ? target : "shop");
            payload.put("mediaType", "photo".equalsIgnoreCase(mediaType) ? "photo" : "video");
            payload.put("source", source != null ? source : "picker");
            payload.put("urls", urls);
            payload.put("captureId", "tgt_" + System.currentTimeMillis());
            final String quoted = JSONObject.quote(payload.toString());
            runOnUiThread(() -> {
                if (webView == null) return;
                try {
                    webView.onResume();
                    webView.resumeTimers();
                } catch (Exception ignored) {}
                String js = "(function(){try{var d=JSON.parse(" + quoted + ");" +
                        "window.__banterLorePendingTargetedMedia=d;" +
                        "if(typeof window.__banterLoreOnTargetedMediaResult==='function'){" +
                        "  window.__banterLoreOnTargetedMediaResult(d);" +
                        "}" +
                        "window.dispatchEvent(new CustomEvent('banterlore:targeted-media-result',{detail:d}));" +
                        "}catch(e){console.warn('targetedMediaResult err',e);}})()";
                webView.evaluateJavascript(js, null);
            });
        } catch (Exception e) {
            Log.e("BanterLoreCamera", "deliverTargetedNativeMediaResult error", e);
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

    private void dispatchAgoraEventToWeb(JSONObject eventJson) {
        if (eventJson == null) return;
        final String quoted = JSONObject.quote(eventJson.toString());
        runOnUiThread(() -> {
            if (webView == null) return;
            try {
                webView.evaluateJavascript(
                        "(function(){try{var e=JSON.parse(" + quoted + ");" +
                                "if(typeof window.__banterLoreOnAgoraEvent==='function'){window.__banterLoreOnAgoraEvent(e);}" +
                                "}catch(err){}})()",
                        null
                );
            } catch (Exception ignored) {}
        });
    }

    private boolean ensureCameraAndMicPermissions(Runnable onGranted) {
        if (Build.VERSION.SDK_INT >= 23) {
            List<String> missing = new ArrayList<>();
            if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.CAMERA);
            }
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.RECORD_AUDIO);
            }
            if (!missing.isEmpty()) {
                pendingAgoraActionAfterPerm = onGranted;
                requestPermissions(missing.toArray(new String[0]), NATIVE_LIVE_PERM_REQUEST);
                return false;
            }
        }
        return true;
    }

    private void activateNativeLivePreview(String facing) {
        activateAgoraLocalPreview(AgoraLiveEngine.DEFAULT_APP_ID, facing);
    }

    private void activateAgoraLocalPreview(String appId, String facing) {
        final String cleanAppId = (appId != null && !appId.trim().isEmpty()) ? appId.trim() : AgoraLiveEngine.DEFAULT_APP_ID;
        final String cleanFacing = "environment".equalsIgnoreCase(facing) ? "environment" : "user";
        pendingLivePreviewFacing = cleanFacing;
        if (!ensureCameraAndMicPermissions(() -> activateAgoraLocalPreview(cleanAppId, cleanFacing))) {
            return;
        }
        runOnUiThread(() -> {
            try {
                releaseWebViewCameras();
                if (webView != null) {
                    webView.setBackgroundColor(Color.TRANSPARENT);
                    webView.invalidate();
                }
                if (agoraLiveEngine != null) {
                    agoraLiveEngine.startLocalPreview(cleanAppId, cleanFacing);
                }
            } catch (Exception e) {
                Log.e("BanterLoreLive", "activateAgoraLocalPreview error", e);
            }
        });
    }

    private void releaseWebViewCameras() {
        runOnUiThread(() -> {
            if (webView == null) return;
            try {
                webView.evaluateJavascript(
                        "(function(){try{if(typeof window.__banterLoreStopAllWebCameras==='function'){window.__banterLoreStopAllWebCameras();}}catch(e){}})()",
                        null
                );
            } catch (Exception ignored) {}
        });
    }

    private void grantWebPermissionSafely(final PermissionRequest request, final String[] resources) {
        if (request == null || resources == null || resources.length == 0) return;
        boolean wantsVideo = false;
        for (String res : resources) {
            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(res)) {
                wantsVideo = true;
                break;
            }
        }
        boolean nativeCamActive = wantsVideo && agoraLiveEngine != null && agoraLiveEngine.isActive();
        if (nativeCamActive) {
            deactivateNativeLiveBroadcast();
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                try {
                    request.grant(resources);
                } catch (Exception e) {
                    Log.w("BanterLoreWeb", "Error granting delayed web camera permission: " + e.getMessage());
                }
            }, 220L);
        } else {
            try {
                request.grant(resources);
            } catch (Exception e) {
                Log.w("BanterLoreWeb", "Error granting web permission: " + e.getMessage());
            }
        }
    }

    private void applyNativeLiveRendererViewport(boolean minimized, float topHeightRatio) {
        if (agoraLiveEngine == null) return;
        if (minimized) {
            agoraLiveEngine.setSlotRect("local", 0f, 0f, 1f, topHeightRatio, 0f, 215, 320);
        } else {
            agoraLiveEngine.setSlotRect("local", 0f, 0f, 1f, 1f, 0f, 0, 0);
        }
    }

    private void applyNativeLiveRendererRect(float leftRatio, float topRatio, float widthRatio, float heightRatio, int minDpHeight, int maxDpHeight, float cornerRadiusDp) {
        if (agoraLiveEngine == null) return;
        agoraLiveEngine.setSlotRect("local", leftRatio, topRatio, widthRatio, heightRatio, cornerRadiusDp, minDpHeight, maxDpHeight);
    }

    private void deactivateNativeLiveBroadcast() {
        runOnUiThread(() -> {
            try {
                if (agoraLiveEngine != null) {
                    agoraLiveEngine.stopAll();
                }
            } catch (Exception ignored) {}
            try {
                if (webView != null) {
                    int bgColor = "dark".equalsIgnoreCase(currentSystemTheme) ? Color.parseColor("#0A0A0A") : Color.WHITE;
                    webView.setBackgroundColor(bgColor);
                    webView.invalidate();
                }
            } catch (Exception ignored) {}
        });
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == NATIVE_LIVE_ACTIVITY_REQUEST) {
            isWatchingLiveStream = false;
            final String endedId = (data != null) ? data.getStringExtra(LiveStreamActivity.RESULT_ENDED_STREAM_ID) : null;
            final boolean openTopUp = data != null && data.getBooleanExtra(LiveStreamActivity.RESULT_OPEN_TOPUP, false);
            final String returnOrigin = pendingLiveReturnOrigin != null ? pendingLiveReturnOrigin : "";
            pendingLiveReturnOrigin = "";
            runOnUiThread(() -> {
                if (webView == null) return;
                try {
                    webView.onResume();
                    webView.resumeTimers();
                } catch (Exception ignored) {}
                String quotedEnded = JSONObject.quote(endedId != null ? endedId : "");
                String targetRoute = "notifications".equals(returnOrigin)
                        ? "/notifications"
                        : ("push".equals(returnOrigin) ? "/" : "");
                String quotedTarget = JSONObject.quote(targetRoute);
                String js = "(function(){try{" +
                        "var eid=" + quotedEnded + ";" +
                        "var ret=" + quotedTarget + ";" +
                        "if(eid){window.dispatchEvent(new CustomEvent('banterlore:stream-ended',{detail:{streamId:eid}}));}" +
                        "window.dispatchEvent(new CustomEvent('banterlore:refresh-live'));" +
                        "window.dispatchEvent(new Event('banterlore-live-closed'));" +
                        "window.dispatchEvent(new Event('banterlore-resume-all'));" +
                        "if(ret){window.__BL_LIVE_RETURN_ORIGIN='';try{window.history.replaceState({},'',ret);window.dispatchEvent(new PopStateEvent('popstate'));}catch(e){}}" +
                        "setTimeout(function(){try{window.dispatchEvent(new Event('banterlore-live-closed'));window.dispatchEvent(new Event('banterlore-resume-all'));}catch(e){}},180);" +
                        "}catch(e){}})()";
                webView.evaluateJavascript(js, null);
                if (openTopUp) {
                    webView.postDelayed(() -> {
                        if (webView != null) {
                            webView.evaluateJavascript(
                                    "(function(){try{window.dispatchEvent(new CustomEvent('banterlore:open-buy-coins',{detail:{source:'native_live'}}));}catch(e){}})()",
                                    null
                            );
                        }
                    }, 220);
                }
            });
            return;
        }
        if (requestCode == NATIVE_CAMERA_REQUEST) {
            if (resultCode == RESULT_OK && data != null) {
                String wordsText = data.getStringExtra("publish_words_text");
                if (wordsText != null && !wordsText.trim().isEmpty()) {
                    String wordsBg = data.getStringExtra("publish_words_bg");
                    deliverNativeWordsPublish(wordsText.trim(), wordsBg != null ? wordsBg : "ember");
                    return;
                }
                if (data.getBooleanExtra("open_qa_composer", false)) {
                    String qaBg = data.getStringExtra("qa_bg_key");
                    String safeBg = (qaBg != null && !qaBg.trim().isEmpty()) ? qaBg.trim() : "ember";
                    String route = "/upload/text?mode=qa&bg=" + Uri.encode(safeBg);
                    runOnUiThread(() -> {
                        if (webView != null) {
                            try {
                                webView.onResume();
                                webView.resumeTimers();
                                webView.evaluateJavascript("window.__banterLoreEnteringNativeStudio=false;", null);
                            } catch (Exception ignored) {}
                        }
                        executeRouteNavigation(route);
                    });
                    return;
                }
                String switchTab = data.getStringExtra("switch_upload_tab");
                if (switchTab != null && !switchTab.isEmpty()) {
                    if ("media".equalsIgnoreCase(switchTab)) {
                        launchNativeMediaPicker("video", false);
                        return;
                    }
                    if ("words".equalsIgnoreCase(switchTab)) {
                        launchNativeCameraActivity("words", "upload");
                        return;
                    }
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
                String source = data.getStringExtra("source");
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
                            if (isUploadAreaTarget(pendingNativeCameraTarget)) {
                                deliverNativeCameraResult(
                                        pendingNativeCameraTarget,
                                        mediaType,
                                        names,
                                        (source != null && !source.isEmpty()) ? source : "camera",
                                        false
                                );
                            } else {
                                deliverTargetedNativeMediaResult(
                                        pendingNativeCameraTarget,
                                        mediaType,
                                        names,
                                        (source != null && !source.isEmpty()) ? source : "camera"
                                );
                            }
                        }
                    } catch (Exception e) {
                        Log.e("BanterLoreCamera", "Error collecting native camera files", e);
                    }
                }
            } else if (resultCode == RESULT_CANCELED) {
                final boolean wasUploadTarget = isUploadAreaTarget(pendingNativeCameraTarget);
                runOnUiThread(() -> {
                    if (webView != null) {
                        webView.evaluateJavascript(
                                "(function(){try{" +
                                "window.__banterLoreEnteringNativeStudio=false;" +
                                "window.dispatchEvent(new CustomEvent('banterlore:camera-cancelled'));" +
                                (wasUploadTarget
                                        ? "var p=window.location.pathname||'';if(p.indexOf('/upload')===0&&typeof window.__banterLoreNavigate==='function'){window.__banterLoreNavigate('/',{replace:true});}"
                                        : "") +
                                "}catch(e){}})()",
                                null
                        );
                    }
                });
            }
            return;
        }

        if (requestCode == NATIVE_MEDIA_PICKER_REQUEST) {
            if (resultCode == RESULT_OK && data != null) {
                String mediaType = data.getStringExtra("media_type");
                boolean appendPhotos = data.getBooleanExtra("append_photos", false);
                String pickerTarget = data.getStringExtra("picker_target");
                if (pickerTarget == null || pickerTarget.trim().isEmpty()) {
                    pickerTarget = pendingNativePickerTarget;
                }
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
                            if (!isUploadAreaTarget(pickerTarget)) {
                                deliverTargetedNativeMediaResult(pickerTarget, mediaType, names, "picker");
                            } else {
                                deliverNativeCameraResult("media", mediaType, names, "picker", appendPhotos);
                            }
                        }
                    } catch (Exception e) {
                        Log.e("BanterLorePicker", "Error collecting native picker files", e);
                    }
                }
            } else if (resultCode == RESULT_CANCELED) {
                final boolean wasUploadTarget = isUploadAreaTarget(pendingNativePickerTarget);
                final boolean wasAppend = pendingNativePickerAppend;
                pendingNativePickerAppend = false;
                runOnUiThread(() -> {
                    if (webView != null) {
                        webView.evaluateJavascript(
                                "(function(){try{" +
                                "window.__banterLoreEnteringNativeStudio=false;" +
                                (wasUploadTarget && !wasAppend
                                        ? "window.dispatchEvent(new CustomEvent('banterlore:camera-cancelled'));var p=window.location.pathname||'';if(p.indexOf('/upload')===0&&typeof window.__banterLoreNavigate==='function'){window.__banterLoreNavigate('/',{replace:true});}"
                                        : "") +
                                "}catch(e){}})()",
                                null
                        );
                    }
                });
            }
            pendingNativePickerAppend = false;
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
                        if (isUploadAreaTarget(pendingOemCameraTarget)) {
                            deliverNativeCameraResult(pendingOemCameraTarget, pendingOemCameraMode, list);
                        } else {
                            deliverTargetedNativeMediaResult(pendingOemCameraTarget, pendingOemCameraMode, list, "camera");
                        }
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
        isFileChooserInFlight = false;
        pendingFileCallback.onReceiveValue(results);
        pendingFileCallback = null;
    }

    private static boolean hasOAuthParams(@Nullable String raw) {
        if (raw == null || raw.isEmpty()) return false;
        return raw.contains("code=") || raw.contains("access_token=")
                || raw.contains("refresh_token=") || raw.contains("error=")
                || raw.contains("error_description=");
    }

    private static boolean isOAuthCallbackUri(@Nullable Uri data) {
        if (data == null) return false;
        String scheme = data.getScheme();
        String host = data.getHost();
        if ("banterlore".equalsIgnoreCase(scheme) && "auth-callback".equalsIgnoreCase(host)) {
            return true;
        }
        if (("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                && isBanterLoreHost(host)) {
            String path = data.getPath() != null ? data.getPath().toLowerCase(java.util.Locale.US) : "";
            String query = data.getQuery() != null ? data.getQuery() : "";
            String fragment = data.getFragment() != null ? data.getFragment() : "";
            // Group invite links legitimately use ?group_invite=...&code=...; never swallow them as OAuth callbacks.
            if (path.startsWith("/s/group/") || path.startsWith("/messages")
                    || query.contains("group_invite=") || query.contains("group=")) {
                return false;
            }
            if (fragment.contains("access_token=") || fragment.contains("refresh_token=")
                    || query.contains("access_token=") || query.contains("refresh_token=")
                    || query.contains("error_description=")) {
                return true;
            }
            boolean isAuthPath = path.isEmpty() || "/".equals(path)
                    || path.startsWith("/auth") || path.startsWith("/login")
                    || path.startsWith("/claim-artist");
            return isAuthPath && hasOAuthParams(query);
        }
        return false;
    }

    private static boolean isBanterLoreHost(@Nullable String host) {
        if (host == null) return false;
        String h = host.toLowerCase(java.util.Locale.US);
        return "banterlore.app".equals(h) || "www.banterlore.app".equals(h);
    }

    private static boolean isLocalAppAssetHost(@Nullable String host) {
        return host != null && "appassets.androidplatform.net".equalsIgnoreCase(host);
    }

    private static boolean isPaystackHost(@Nullable String host) {
        if (host == null) return false;
        String h = host.toLowerCase(java.util.Locale.US);
        return h.equals("paystack.com") || h.endsWith(".paystack.com")
                || h.equals("paystack.co") || h.endsWith(".paystack.co");
    }

    private static boolean isPlayStoreUri(@Nullable Uri uri) {
        if (uri == null) return false;
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(java.util.Locale.US) : "";
        if ("market".equals(scheme)) return true;
        if (!"https".equals(scheme) && !"http".equals(scheme)) return false;
        String host = uri.getHost() != null ? uri.getHost().toLowerCase(java.util.Locale.US) : "";
        String path = uri.getPath() != null ? uri.getPath().toLowerCase(java.util.Locale.US) : "";
        return "play.google.com".equals(host) && path.startsWith("/store");
    }

    private static boolean isBlockedNavigationScheme(@Nullable String scheme) {
        if (scheme == null) return false;
        String s = scheme.toLowerCase(java.util.Locale.US);
        return "javascript".equals(s) || "vbscript".equals(s)
                || "file".equals(s) || "content".equals(s)
                || "data".equals(s) || "blob".equals(s);
    }

    private static boolean isExternalAppScheme(@Nullable String scheme) {
        if (scheme == null) return false;
        String s = scheme.toLowerCase(java.util.Locale.US);
        return "mailto".equals(s) || "tel".equals(s)
                || "sms".equals(s) || "smsto".equals(s)
                || "whatsapp".equals(s) || "fb".equals(s)
                || "fb-messenger".equals(s) || "instagram".equals(s)
                || "snssdk1233".equals(s) || "tiktok".equals(s)
                || "tg".equals(s) || "twitter".equals(s)
                || "snapchat".equals(s);
    }

    private static boolean isSafeFallbackScheme(@Nullable String scheme) {
        if (scheme == null) return false;
        String s = scheme.toLowerCase(java.util.Locale.US);
        return "https".equals(s) || "http".equals(s) || "market".equals(s) || "banterlore".equals(s);
    }

    private static boolean isForceExternalUri(@Nullable Uri uri) {
        if (uri == null) return false;
        try {
            String flag = uri.getQueryParameter("open_external");
            if ("1".equals(flag) || "true".equalsIgnoreCase(flag)) return true;
        } catch (Exception ignored) {}
        return false;
    }

    private static boolean isValidAndroidPackageName(@Nullable String pkg) {
        return pkg != null && pkg.matches("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$");
    }

    private static void openPlayStoreListing(Context context, Uri uri) {
        String rawQuery = uri.getQuery();
        String idParam = null;
        try {
            idParam = uri.getQueryParameter("id");
        } catch (Exception ignored) {}

        // Build canonical Play Store app URI and HTTPS web fallback
        Uri marketUri = null;
        Uri webUri = null;
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(java.util.Locale.US) : "";
        String path = uri.getPath() != null ? uri.getPath() : "";

        if ("market".equals(scheme)) {
            marketUri = uri;
            String safeQuery = (rawQuery != null && !rawQuery.isEmpty()) ? ("?" + rawQuery) : "?id=com.banterlore.app";
            webUri = Uri.parse("https://play.google.com/store/apps/details" + safeQuery);
        } else {
            webUri = uri;
            if (idParam != null && isValidAndroidPackageName(idParam.trim())) {
                String safeQuery = (rawQuery != null && !rawQuery.isEmpty()) ? rawQuery : ("id=" + Uri.encode(idParam.trim()));
                if (path.startsWith("/store/apps/details")) {
                    marketUri = Uri.parse("market://details?" + safeQuery);
                }
            }
        }

        if (marketUri != null) {
            try {
                Intent playAppIntent = new Intent(Intent.ACTION_VIEW, marketUri);
                playAppIntent.setPackage("com.android.vending");
                playAppIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                context.startActivity(playAppIntent);
                return;
            } catch (Exception ignored) {}
            try {
                Intent genericMarket = new Intent(Intent.ACTION_VIEW, marketUri);
                genericMarket.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                context.startActivity(genericMarket);
                return;
            } catch (Exception ignored) {}
        }

        try {
            Intent browserIntent = new Intent(Intent.ACTION_VIEW, webUri);
            browserIntent.addCategory(Intent.CATEGORY_BROWSABLE);
            browserIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(browserIntent);
        } catch (Exception e) {
            Log.w("BanterLoreBridge", "Unable to open Play Store link: " + uri, e);
            showLinkUnavailableToast(context, "Unable to open Google Play link");
        }
    }

    private static void showLinkUnavailableToast(Context context, String message) {
        try {
            if (context instanceof Activity) {
                Activity act = (Activity) context;
                act.runOnUiThread(() -> Toast.makeText(act, message, Toast.LENGTH_SHORT).show());
            } else {
                new Handler(Looper.getMainLooper()).post(() ->
                        Toast.makeText(context.getApplicationContext(), message, Toast.LENGTH_SHORT).show()
                );
            }
        } catch (Exception ignored) {}
    }

    static boolean handleExternalOrAppUri(Context context, @Nullable Uri uri, boolean forceExternalForBanterHost) {
        if (uri == null || context == null) return false;
        String rawUrl = uri.toString();
        String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(java.util.Locale.US) : "";
        String host = uri.getHost() != null ? uri.getHost().toLowerCase(java.util.Locale.US) : "";

        if (isBlockedNavigationScheme(scheme)) {
            return true;
        }

        // 1. Custom BanterLore deep links -> route strictly in-app
        if ("banterlore".equals(scheme)) {
            if (context instanceof MainActivity) {
                MainActivity act = (MainActivity) context;
                Intent synthetic = new Intent(Intent.ACTION_VIEW, uri);
                String route = act.resolveDeepLinkRoute(synthetic);
                if (route != null && !route.trim().isEmpty()) {
                    act.runOnUiThread(() -> {
                        if (!act.tryLaunchNativeDmFromRoute(route, synthetic)) {
                            act.executeRouteNavigation(route);
                        }
                    });
                }
            } else {
                try {
                    Intent launch = new Intent(context, MainActivity.class);
                    launch.setAction(Intent.ACTION_VIEW);
                    launch.setData(uri);
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    context.startActivity(launch);
                } catch (Exception e) {
                    Log.w("BanterLoreBridge", "Cannot handle banterlore URI: " + rawUrl, e);
                }
            }
            return true;
        }

        // 2. Android intent:// URIs with safe validation & Play Store fallback
        if ("intent".equals(scheme)) {
            try {
                Intent parsedIntent = Intent.parseUri(rawUrl, Intent.URI_INTENT_SCHEME);
                parsedIntent.addCategory(Intent.CATEGORY_BROWSABLE);
                parsedIntent.setComponent(null);
                parsedIntent.setSelector(null);
                parsedIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

                Uri dataUri = parsedIntent.getData();
                if (dataUri != null) {
                    String dataScheme = dataUri.getScheme() != null ? dataUri.getScheme().toLowerCase(java.util.Locale.US) : "";
                    if (isBlockedNavigationScheme(dataScheme)) {
                        return true;
                    }
                    if ("banterlore".equals(dataScheme) || (isBanterLoreHost(dataUri.getHost()) && !isForceExternalUri(dataUri) && !isOAuthCallbackUri(dataUri))) {
                        return handleExternalOrAppUri(context, dataUri, false);
                    }
                }
                if (parsedIntent.resolveActivity(context.getPackageManager()) != null) {
                    context.startActivity(parsedIntent);
                    return true;
                }
                String fallbackUrl = parsedIntent.getStringExtra("browser_fallback_url");
                if (fallbackUrl != null && !fallbackUrl.trim().isEmpty()) {
                    Uri fbUri = Uri.parse(fallbackUrl.trim());
                    if (isSafeFallbackScheme(fbUri.getScheme())) {
                        return handleExternalOrAppUri(context, fbUri, true);
                    }
                }
                String pkg = parsedIntent.getPackage();
                if (isValidAndroidPackageName(pkg)) {
                    openPlayStoreListing(context, Uri.parse("market://details?id=" + Uri.encode(pkg)));
                    return true;
                }
            } catch (Exception e) {
                Log.w("BanterLoreBridge", "Cannot handle intent URI: " + rawUrl, e);
                showLinkUnavailableToast(context, "Unable to open link");
            }
            return true;
        }

        // 3. Google Play Store links (market:// or https://play.google.com/store/...)
        if (isPlayStoreUri(uri)) {
            openPlayStoreListing(context, uri);
            return true;
        }

        // 4. Phone, email, SMS, and social app schemes
        if (isExternalAppScheme(scheme)) {
            try {
                Intent appIntent = new Intent(Intent.ACTION_VIEW, uri);
                appIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(appIntent);
            } catch (Exception e) {
                Log.w("BanterLoreBridge", "Cannot open scheme: " + scheme, e);
                showLinkUnavailableToast(context, "No app available to open this link");
            }
            return true;
        }

        // 5. Internal banterlore.app HTTP(S) links (unless explicitly requested external or OAuth)
        if (("http".equals(scheme) || "https".equals(scheme))
                && isBanterLoreHost(host)
                && !forceExternalForBanterHost
                && !isForceExternalUri(uri)
                && !isOAuthCallbackUri(uri)) {
            if (context instanceof MainActivity) {
                MainActivity act = (MainActivity) context;
                Intent synthetic = new Intent(Intent.ACTION_VIEW, uri);
                String route = act.resolveDeepLinkRoute(synthetic);
                if (route != null && !route.trim().isEmpty()) {
                    act.runOnUiThread(() -> {
                        if (!act.tryLaunchNativeDmFromRoute(route, synthetic)) {
                            act.executeRouteNavigation(route);
                        }
                    });
                    return true;
                }
            }
        }

        // 5b. Paystack hosted checkout -> Custom Tab in this task, never a
        // WebView and never a NEW_TASK browser window: taps work in Chrome,
        // the background post is paused by onPause, and Back returns to the
        // same feed post. (MainActivity callers use openPaystackCheckout,
        // which also pauses web media before launching.)
        if ("https".equals(scheme) && isPaystackHost(host)) {
            if (context instanceof MainActivity) {
                ((MainActivity) context).openPaystackCheckout(uri);
                return true;
            }
            try {
                androidx.browser.customtabs.CustomTabsIntent cti =
                        new androidx.browser.customtabs.CustomTabsIntent.Builder()
                                .setShowTitle(true)
                                .build();
                cti.launchUrl(context, uri);
                return true;
            } catch (Exception ignored) {
                // fall through to the default-browser branch below
            }
        }

        // 6. Standard external HTTP(S) outside links -> default browser
        if ("http".equals(scheme) || "https".equals(scheme)) {
            try {
                Intent browserIntent = new Intent(Intent.ACTION_VIEW, uri);
                browserIntent.addCategory(Intent.CATEGORY_BROWSABLE);
                browserIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                context.startActivity(browserIntent);
                return true;
            } catch (Exception e) {
                Log.w("BanterLoreBridge", "Cannot open external link: " + uri, e);
                showLinkUnavailableToast(context, "No browser available to open this link");
                return true;
            }
        }

        return false;
    }

    /**
     * Opens a Paystack hosted checkout in a Chrome Custom Tab.
     *
     * Why not the WebView: a main-frame load replaces the SPA and loses
     * feed state, Back then runs SPA back logic on the Paystack origin,
     * and the background feed post keeps playing/advancing behind a popup
     * dialog. (The inline PaystackPop iframe is different: it stays in
     * the WebView, with PaystackCheckout's touch unlock undoing the
     * opening dialog's pointer-events lock on its frames.)
     * A Custom Tab is the pattern WebRouteActivity already uses for
     * openExternalBrowser (the working Subscribe path): real Chrome taps,
     * same task so Back returns to the untouched feed, and onPause pauses
     * the background post until return. No NO_HISTORY / CLEAR_TOP /
     * NEW_TASK flags, so the task stack and feed state are preserved.
     */
    void openPaystackCheckout(@Nullable Uri uri) {
        if (uri == null || !isPaystackHost(uri.getHost())
                || !"https".equalsIgnoreCase(uri.getScheme())) {
            return;
        }
        long nowMs = SystemClock.elapsedRealtime();
        if (nowMs - lastPaystackLaunchMs < 1500L) {
            // Bridge + navigation interception can both fire for one tap.
            return;
        }
        lastPaystackLaunchMs = nowMs;
        awaitingPaystackCheckout = true;
        runOnUiThread(() -> {
            // Pause the background post first and give the JS a beat to run
            // while still resumed; onPause's evaluateJavascript races
            // webView.onPause() and may never execute.
            pauseWebViewMediaForBackground();
            Runnable launch = () -> {
                if (isFinishing() || isDestroyed()) {
                    awaitingPaystackCheckout = false;
                    return;
                }
                try {
                    androidx.browser.customtabs.CustomTabsIntent cti =
                            new androidx.browser.customtabs.CustomTabsIntent.Builder()
                                    .setShowTitle(true)
                                    .build();
                    cti.launchUrl(MainActivity.this, uri);
                } catch (Exception ctErr) {
                    try {
                        Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                        intent.addCategory(Intent.CATEGORY_BROWSABLE);
                        startActivity(intent);
                    } catch (Exception fbErr) {
                        awaitingPaystackCheckout = false;
                        Log.e("BanterLorePay", "Unable to launch Paystack checkout", fbErr);
                        showLinkUnavailableToast(MainActivity.this, "Unable to open checkout");
                    }
                }
            };
            if (webView != null) {
                webView.postDelayed(launch, 120L);
            } else {
                launch.run();
            }
        });
    }

    private void handleAuthIntent(@Nullable Intent intent) {
        if (intent == null || intent.getData() == null) return;
        Uri data = intent.getData();
        if ("banterlore".equalsIgnoreCase(data.getScheme()) && "native-feed".equalsIgnoreCase(data.getHost())) {
            com.banterlore.app.player.NativeAudioManager.pause();
            Intent feedIntent = new Intent(this, com.banterlore.app.feed.NativeFeedActivity.class);
            startActivity(feedIntent);
            return;
        }
        if ("banterlore".equalsIgnoreCase(data.getScheme()) && "native-messages".equalsIgnoreCase(data.getHost())) {
            startActivity(com.banterlore.app.chat.NativeChatActivity.createInboxIntent(this));
            return;
        }
        if ("banterlore".equalsIgnoreCase(data.getScheme()) && "native-chat".equalsIgnoreCase(data.getHost())) {
            String partnerId = data.getLastPathSegment();
            if (partnerId != null && !partnerId.trim().isEmpty()) {
                startActivity(com.banterlore.app.chat.NativeChatActivity.createThreadIntent(this, partnerId.trim(), "", ""));
            } else {
                startActivity(com.banterlore.app.chat.NativeChatActivity.createInboxIntent(this));
            }
            return;
        }
        if (!isOAuthCallbackUri(data)) return;
        awaitingExternalOAuth = false;
        pendingAuthCallback = data.toString();
        intent.setData(null);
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
                    if ("true".equals(result)) {
                        pendingAuthCallback = null;
                        // The web callback establishes the Supabase session asynchronously.
                        // Check shortly afterward so a newly selected email reaches the native
                        // profile onboarding before the user starts using the main app.
                        splashHandler.postDelayed(this::launchOnboardingIfRequired, 1400L);
                    }
                });
    }

    private void launchOnboardingIfRequired() {
        if (isFinishing() || isDestroyed()) return;
        try {
            SupabaseClient.init(this);
            String userId = SupabaseClient.getCurrentUserId();
            String token = SupabaseClient.getCurrentUserToken();
            if (userId == null || userId.trim().isEmpty() || token == null || token.trim().isEmpty()) return;
            SharedPreferences prefs = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE);
            if (prefs.getBoolean("onboarding_completed_" + userId.trim(), false)) return;
            Intent onboarding = new Intent(this, OnboardingActivity.class).putExtra("user_id", userId.trim());
            startActivity(onboarding);
        } catch (Throwable error) {
            Log.w("BanterLoreOnboarding", "Unable to launch post-auth onboarding: " + error.getMessage());
        }
    }

    public void syncOnboardedNameWithWebClient(WebView view) {
        if (view == null) return;
        SupabaseClient.init(this);
        String activeUserId = SupabaseClient.getCurrentUserId();
        String activeToken = SupabaseClient.getCurrentUserToken();
        if (activeUserId == null || activeUserId.trim().isEmpty() || activeToken == null || activeToken.trim().isEmpty()) {
            view.evaluateJavascript(
                    "(function(){window.__banterLoreOnboardedDisplayName=null;window.__banterLoreOnboardedUsername=null;window.__banterLoreOnboardedPhone=null;})();",
                    null
            );
            return;
        }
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
                    android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY,
                    backInvokedCallback
            );
        }
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (event != null && event.getKeyCode() == android.view.KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == android.view.KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                return true;
            }
            if (event.getAction() == android.view.KeyEvent.ACTION_UP && !event.isCanceled()) {
                handleHardwareBackPress();
                return true;
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private boolean hideSoftKeyboardIfVisible() {
        try {
            View decor = getWindow() != null ? getWindow().getDecorView() : null;
            WindowInsetsCompat insets = decor != null ? ViewCompat.getRootWindowInsets(decor) : null;
            boolean imeVisible = insets != null && insets.isVisible(WindowInsetsCompat.Type.ime());
            if (!imeVisible) return false;
            View focus = getCurrentFocus();
            if (focus == null) focus = webView != null ? webView : decor;
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && focus != null) {
                imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
            }
            if (getWindow() != null && decor != null) {
                new WindowInsetsControllerCompat(getWindow(), decor).hide(WindowInsetsCompat.Type.ime());
            }
            if (webView != null) {
                webView.evaluateJavascript(
                        "(function(){try{var a=document.activeElement;if(a&&(/^(INPUT|TEXTAREA)$/.test(a.tagName)||a.isContentEditable)){a.blur();}}catch(e){}})()",
                        null
                );
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private long lastHardwareBackPressMs = 0L;

    private void handleHardwareBackPress() {
        long now = SystemClock.uptimeMillis();
        if (now - lastHardwareBackPressMs < 250L) {
            return;
        }
        lastHardwareBackPressMs = now;
        if (hideSoftKeyboardIfVisible()) {
            return;
        }
        // Defence in depth: checkout normally runs in a Custom Tab (Back is
        // Chrome's and returns here untouched). If a Paystack page ever is
        // in the main WebView, Back must not run SPA route logic on the
        // Paystack origin or exit the app and lose the feed.
        if (webView != null) {
            String curUrl = null;
            try { curUrl = webView.getUrl(); } catch (Exception ignored) {}
            if (curUrl != null && isPaystackHost(Uri.parse(curUrl).getHost())) {
                if (webView.canGoBack()) {
                    webView.goBack();
                }
                return;
            }
        }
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
                "      window.history.replaceState({}, '', origin);" +
                "      window.dispatchEvent(new PopStateEvent('popstate'));" +
                "      return 'handled';" +
                "    }" +
                "    window.history.replaceState({}, '', '/');" +
                "    window.dispatchEvent(new PopStateEvent('popstate'));" +
                "    return 'handled';" +
                "  }" +
                "} catch(e) {}" +
                "return 'exit';" +
            "})()", result -> {
                String clean = result != null ? result.replace("\"", "") : "exit";
                if ("returned_native".equals(clean) || "handled".equals(clean)) {
                    return;
                }
                if ("return_native".equals(clean)) {
                    if (!popAndReturnToNativeOrigin()) {
                        pauseWebViewMediaForBackground();
                        performCleanAppExit();
                    }
                } else if ("exit".equals(clean)) {
                    pauseWebViewMediaForBackground();
                    performCleanAppExit();
                }
            });
        } else {
            pauseWebViewMediaForBackground();
            performCleanAppExit();
        }
    }

    private void performCleanAppExit() {
        lastBackgroundedAtMs = 0L;
        try {
            com.banterlore.app.feed.FeedRotationManager.rotateSessionSeed();
            com.banterlore.app.feed.FeedRotationManager.flushSyncAsync(this);
        } catch (Exception ignored) {}
        try {
            CookieManager.getInstance().flush();
        } catch (Exception ignored) {}
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            finishAndRemoveTask();
        } else {
            finish();
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        handleHardwareBackPress();
    }

    private void pauseWebViewMediaForBackground() {
        // Snapshot was-playing + muted/volume, then background-pause. Shared
        // with WebRouteActivity so a native screen (notifications/search/
        // chat/profile) or Paystack Custom Tab over the feed cannot leave
        // the returning video muted. See WebViewMediaPause.
        WebViewMediaPause.pauseForBackground(webView);
    }

    private void notifyWebViewAppForegrounded() {
        // Restores the pre-background mute/volume state before play(); a
        // user-muted video stays muted and a user-paused video (no
        // snapshot) is never restarted.
        WebViewMediaPause.resumeFromBackground(webView, false);
    }

    /**
     * Push a fresh feed session into the bundled web home feed: new native
     * seed, restored post/index cleared, seen-fallback cleared, reload
     * event dispatched. Guarded in JS by seed so a duplicate dispatch
     * (page-finished + resume) cannot double-reload. This is the bridge
     * the web feed actually listens to (__BL_UNIFIED_ROTATION.rotateSeed +
     * banterlore:reload-active-feed); rotating the native seed alone never
     * reached a web feed that had already mounted/restored its first post.
     */
    private void dispatchFreshFeedReloadToWeb() {
        if (webView == null) return;
        long seed;
        String lastFirstPostId = "";
        try {
            seed = com.banterlore.app.feed.FeedRotationManager.rotateSessionSeed();
            lastFirstPostId = com.banterlore.app.feed.FeedRotationManager.getLastFirstPostId(this);
        } catch (Exception ignored) {
            seed = System.currentTimeMillis();
        }
        final String seedText = String.valueOf(seed);
        final String lastFirstJson = org.json.JSONObject.quote(
                lastFirstPostId == null ? "" : lastFirstPostId.trim());
        // Fresh session (cold start / force-stop / long background):
        // - Keep seen-history and the previous first-post id: clearing them
        //   (the old code did) removed every demotion, so the deterministic
        //   top post won again on every reopen -- the sticky first post.
        // - Drop cached post lists + last-active stamp so the web layer
        //   cannot repaint/restore the cached pager or decide "preserve"
        //   for a brand-new process.
        // - The "Refreshing Explore" pill loads in the background only:
        //   hide it on sight, and if a refresh is still showing after 9s
        //   hide it and re-dispatch the reload once instead of leaving a
        //   stuck indicator over an unchanged feed.
        webView.evaluateJavascript(
                "(function(){try{" +
                        "if(window.__blFreshSessionSeedApplied===" + seedText + ")return;" +
                        "window.__blFreshSessionSeedApplied=" + seedText + ";" +
                        "sessionStorage.removeItem('banterlore_feed_post_id');" +
                        "sessionStorage.removeItem('banterlore_feed_index');" +
                        "localStorage.removeItem('banterlore_feed_last_active_at');" +
                        "try{var ks=[];for(var i=0;i<localStorage.length;i++){var k=localStorage.key(i);" +
                        "if(k&&(k.indexOf('feed_posts_cache')>=0||k.indexOf('offline_backup_posts')>=0))ks.push(k);}" +
                        "ks.forEach(function(k){localStorage.removeItem(k);});}catch(e){}" +
                        "var lf=" + lastFirstJson + ";" +
                        "if(lf){localStorage.setItem('bl_last_first_post_id_v1',lf);}" +
                        "if(!window.__blHideRefreshingPill){" +
                        "window.__blHideRefreshingPill=function(){" +
                        "var found=false;" +
                        "try{document.querySelectorAll('div,span,p').forEach(function(el){" +
                        "var t=(el.textContent||'').trim();" +
                        "if(t.length<40&&/^Refreshing\\b/.test(t)){found=true;el.style.display='none';}" +
                        "});}catch(e){}return found;};" +
                        "try{var mo=new MutationObserver(function(){window.__blHideRefreshingPill();});" +
                        "mo.observe(document.documentElement,{childList:true,subtree:true});" +
                        "setTimeout(function(){try{mo.disconnect();}catch(e){}},20000);}catch(e){}" +
                        "}" +
                        "window.__blHideRefreshingPill();" +
                        "if(window.__BL_UNIFIED_ROTATION&&typeof window.__BL_UNIFIED_ROTATION.rotateSeed==='function'){window.__BL_UNIFIED_ROTATION.rotateSeed();}" +
                        "var path=window.location.pathname||'';" +
                        "var fire=function(){" +
                        "var tab=window.__banterLoreActiveFeedTab||'home';" +
                        "window.dispatchEvent(new CustomEvent('banterlore:reload-active-feed',{detail:{tab:tab,seed:'" + seedText + "'}}));" +
                        "window.dispatchEvent(new CustomEvent('banterlore-resume-all'));" +
                        "};" +
                        "if(path==='/'||path===''||path.indexOf('/explore')===0||path.indexOf('/feed')===0){fire();}" +
                        "setTimeout(function(){try{" +
                        "var stuck=window.__blHideRefreshingPill&&window.__blHideRefreshingPill();" +
                        "if(stuck&&(path==='/'||path===''||path.indexOf('/explore')===0||path.indexOf('/feed')===0)){fire();}" +
                        "}catch(e){}},9000);" +
                        "}catch(e){}})()",
                null
        );
    }

    /**
     * Verified account-switch reset. The feed is only reset/entered once
     * the persisted native user id AND the access-token subject match the
     * account switched to; a mismatch retries briefly (web may persist the
     * session a beat after calling) and then surfaces
     * banterlore:account-switch-mismatch instead of silently entering the
     * feed as the previous account. expectedUserId may be empty for the
     * legacy no-arg bridge call, which resets unverified as before.
     */
    private void handleAccountSwitchedVerified(String expectedUserId, int attempt) {
        String expected = expectedUserId != null ? expectedUserId.trim() : "";
        SupabaseClient.init(this);
        String nativeUid = SupabaseClient.getCurrentUserId();
        String subject = SupabaseClient.extractJwtSub(SupabaseClient.getCurrentUserToken());
        com.banterlore.app.feed.FeedSessionPolicy.AccountSwitchVerdict verdict =
                com.banterlore.app.feed.FeedSessionPolicy.INSTANCE
                        .accountSwitchVerdict(expected, nativeUid, subject);
        if (verdict == com.banterlore.app.feed.FeedSessionPolicy.AccountSwitchVerdict.MISMATCH
                || (verdict == com.banterlore.app.feed.FeedSessionPolicy.AccountSwitchVerdict.UNVERIFIED
                    && !expected.isEmpty())) {
            if (attempt < 2) {
                splashHandler.postDelayed(
                        () -> handleAccountSwitchedVerified(expected, attempt + 1), 600L);
                return;
            }
            Log.w("BanterLoreAuth", "Account switch could not be verified; feed not entered");
            if (webView != null) {
                webView.evaluateJavascript(
                        "try{window.dispatchEvent(new CustomEvent('banterlore:account-switch-mismatch'));}catch(e){}",
                        null);
            }
            return;
        }
        // De-dupe: setUserSession change detection and an explicit
        // onAccountSwitched call for the same switch reset only once.
        String resetUid = nativeUid != null ? nativeUid : expected;
        long now = System.currentTimeMillis();
        if (resetUid.equals(lastAccountSwitchResetUid)
                && now - lastAccountSwitchResetAtMs < 3000L) {
            return;
        }
        lastAccountSwitchResetUid = resetUid;
        lastAccountSwitchResetAtMs = now;
        try {
            com.banterlore.app.feed.SupabaseFeedRepository.invalidateCachedPool();
            com.banterlore.app.feed.FeedRotationManager.init(this);
            if (nativeUid != null && !nativeUid.trim().isEmpty()) {
                com.banterlore.app.feed.FeedRotationManager.pullCloudSeenAsync(this, true);
            }
        } catch (Exception ignored) {}
        runOnUiThread(() -> {
            if (webView != null) {
                webView.evaluateJavascript(
                        "try{if(window.__banterLoreSetAlertsBadge){window.__banterLoreSetAlertsBadge(0,'');}if(window.__banterLoreSetChatsBadge){window.__banterLoreSetChatsBadge(0,'');}}catch(e){}",
                        null);
            }
            dispatchFreshFeedReloadToWeb();
        });
    }

    @Override
    protected void onPause() {
        isActivityResumed = false;
        pauseWebViewMediaForBackground();
        try {
            com.banterlore.app.feed.FeedRotationManager.flushSyncAsync(this);
        } catch (Exception ignored) {}
        try {
            CookieManager.getInstance().flush();
        } catch (Exception ignored) {}
        if (webView != null && splashDismissed && !webViewPausedForBg) {
            webViewPausedForBg = true;
            webView.onPause();
        }
        super.onPause();
    }

    @Override
    protected void onStop() {
        isActivityResumed = false;
        if (!isFinishing()) {
            lastBackgroundedAtMs = System.currentTimeMillis();
            // Persist (commit, not apply): if the process is killed while
            // backgrounded, the next cold start still knows how long the
            // feed was away instead of treating it as a short return.
            try {
                getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
                        .edit().putLong(KEY_BACKGROUNDED_AT_MS, lastBackgroundedAtMs).commit();
            } catch (Exception ignored) {}
        }
        pauseWebViewMediaForBackground();
        try {
            com.banterlore.app.feed.FeedRotationManager.flushSyncAsync(this);
        } catch (Exception ignored) {}
        try {
            CookieManager.getInstance().flush();
        } catch (Exception ignored) {}
        if (webView != null && splashDismissed && !webViewPausedForBg) {
            webViewPausedForBg = true;
            webView.onPause();
        }
        super.onStop();
    }

    private void syncNativeRotatedTokensToWeb() {
        if (webView == null) return;
        try {
            long rotationMs = SupabaseClient.getLastNativeTokenRotationMs(this);
            if (rotationMs > lastSyncedNativeRotationMs) {
                lastSyncedNativeRotationMs = rotationMs;
                SupabaseClient.init(this);
                String uid = SupabaseClient.getCurrentUserId();
                String at = SupabaseClient.getCurrentUserToken();
                String rt = SupabaseClient.getCurrentRefreshToken();
                if (at != null && !at.isEmpty() && rt != null && !rt.isEmpty()) {
                    String jwtSub = SupabaseClient.extractJwtSub(at);
                    // Refuse to sync tokens whose JWT sub is missing or does not match the active native account
                    if (jwtSub == null || jwtSub.isEmpty()) return;
                    if (uid != null && !uid.isEmpty() && !jwtSub.equals(uid)) return;
                    String safeAt = JSONObject.quote(at);
                    String safeRt = JSONObject.quote(rt);
                    String safeUid = JSONObject.quote(jwtSub);
                    webView.evaluateJavascript(
                            "(function(){try{if(typeof window.__banterLoreSyncNativeTokens==='function'){window.__banterLoreSyncNativeTokens(" + safeAt + "," + safeRt + "," + safeUid + ");}}catch(e){}})()",
                            null
                    );
                }
            }
        } catch (Exception ignored) {}
    }

    @Override
    protected void onResume() {
        super.onResume();
        isActivityResumed = true;
        if (isFileChooserInFlight && pendingFileCallback == null) {
            isFileChooserInFlight = false;
        }
        if (webView == null || needsReloadOnResume) {
            needsReloadOnResume = false;
            rebuildWebViewInPlace(lastActiveWebUrl, true);
        }
        if (webView != null) {
            webView.setVisibility(View.VISIBLE);
            webView.onResume();
            webView.resumeTimers();
            webViewPausedForBg = false;
            if (lastBackgroundedAtMs <= 0L) {
                try {
                    lastBackgroundedAtMs = getSharedPreferences(
                            "banterlore_native_runtime", Context.MODE_PRIVATE)
                            .getLong(KEY_BACKGROUNDED_AT_MS, 0L);
                } catch (Exception ignored) {}
            }
            boolean returnedAfterStop = lastBackgroundedAtMs > 0L;
            boolean returnedFromPaystack = awaitingPaystackCheckout;
            awaitingPaystackCheckout = false;
            // A long checkout is not idle time: never rotate/reload the feed
            // out from under the post the user was paying from.
            boolean idleExpired = returnedAfterStop && !returnedFromPaystack
                    && (System.currentTimeMillis() - lastBackgroundedAtMs) >= BACKGROUND_IDLE_REFRESH_MS;
            lastBackgroundedAtMs = 0L;
            try {
                getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE)
                        .edit().remove(KEY_BACKGROUNDED_AT_MS).apply();
            } catch (Exception ignored) {}
            // Returning from Android Home / Recents is not itself a feed reload request.
            // Resume media and app state immediately, but rotate the feed only after a
            // genuinely long background interval. Short returns preserve the
            // post and its audio exactly as left (WebViewMediaPause).
            notifyWebViewAppForegrounded();
            if (idleExpired) {
                try {
                    com.banterlore.app.feed.SupabaseFeedRepository.invalidateCachedPool();
                } catch (Exception ignored) {}
                dispatchFreshFeedReloadToWeb();
            }
            webView.getSettings().setTextZoom(FontScaleHelper.WEBVIEW_TEXT_ZOOM_PERCENT);
            boolean liveStageVisible = agoraVideoStage != null && agoraVideoStage.getVisibility() == View.VISIBLE;
            int resumeBgColor = "dark".equalsIgnoreCase(currentSystemTheme) ? Color.parseColor("#0A0A0A") : Color.WHITE;
            webView.setBackgroundColor(liveStageVisible ? Color.TRANSPARENT : resumeBgColor);
            webView.invalidate();
            String currentUrl = null;
            try {
                currentUrl = webView.getUrl();
            } catch (Exception ignored) {}
            if (currentUrl != null && currentUrl.startsWith("https://appassets.androidplatform.net/")) {
                lastActiveWebUrl = currentUrl;
            }
            if (currentUrl == null || currentUrl.trim().isEmpty() || "about:blank".equalsIgnoreCase(currentUrl.trim())) {
                webView.loadUrl("https://appassets.androidplatform.net/");
            } else {
                scheduleResumeBlankRecoveryCheck(0);
            }
            syncNativeRotatedTokensToWeb();
            deliverPendingAuthCallback();
            syncOnboardedNameWithWebClient(webView);
            deliverCompletedWorkUploads();
            sweepOrphanedUploadNotifications();
            BanterLoreMessagingService.syncStoredTokenAsync(MainActivity.this);
            try {
                com.banterlore.app.work.WorkUploadScheduler.triggerImmediateNotificationPoll(MainActivity.this);
            } catch (Exception ignored) {}
            syncUnreadBadgesAsync();
            try {
                com.banterlore.app.recommendations.ContactRecommendationManager.INSTANCE.registerContactsObserver(MainActivity.this);
                com.banterlore.app.work.WorkUploadScheduler.scheduleContactUriTrigger(MainActivity.this);
                com.banterlore.app.recommendations.ContactRecommendationManager.INSTANCE.scanAndRecommend(MainActivity.this);
            } catch (Exception ignored) {}
        }
        if (mainRoot != null) {
            ViewCompat.requestApplyInsets(mainRoot);
        }
        if (awaitingExternalOAuth && pendingAuthCallback == null) {
            splashHandler.postDelayed(() -> {
                if (awaitingExternalOAuth && pendingAuthCallback == null) {
                    awaitingExternalOAuth = false;
                    if (webView != null) {
                        webView.evaluateJavascript(
                                "(function(){try{" +
                                        "if(typeof window.__banterLoreClearAuthPending==='function'){window.__banterLoreClearAuthPending();}" +
                                        "window.dispatchEvent(new CustomEvent('banterlore:oauth-cancelled'));" +
                                        "}catch(e){}})()",
                                null
                        );
                    }
                }
            }, 450L);
        }
        PlayStoreUpdateManager.INSTANCE.checkForUpdates(this);
    }

    private int getFallbackStatusBarHeight() {
        try {
            int resId = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (resId > 0) {
                return getResources().getDimensionPixelSize(resId);
            }
        } catch (Exception ignored) {}
        return 0;
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            if (webView != null) {
                webView.getSettings().setTextZoom(FontScaleHelper.WEBVIEW_TEXT_ZOOM_PERCENT);
            }
            if (mainRoot != null) {
                ViewCompat.requestApplyInsets(mainRoot);
            }
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration newConfig) {
        if (newConfig.fontScale != FontScaleHelper.FIXED_MEDIUM_FONT_SCALE) {
            newConfig.fontScale = FontScaleHelper.FIXED_MEDIUM_FONT_SCALE;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && newConfig.fontWeightAdjustment != 0) {
            newConfig.fontWeightAdjustment = 0;
        }
        super.onConfigurationChanged(newConfig);
        if (webView != null) {
            webView.getSettings().setTextZoom(FontScaleHelper.WEBVIEW_TEXT_ZOOM_PERCENT);
        }
        if (mainRoot != null) {
            ViewCompat.requestApplyInsets(mainRoot);
        }
    }

    @Override
    protected void onUserLeaveHint() {
        pauseWebViewMediaForBackground();
        super.onUserLeaveHint();
        // Picture-in-Picture is disabled so tapping Home backgrounds the app normally.
    }

    private void syncAutoEnterPiPState(boolean enabled) {
        // Picture-in-Picture is disabled by design.
    }

    public void enterLivestreamPictureInPicture() {
        // Picture-in-Picture is disabled by design.
    }

    @Override
    public void onPictureInPictureModeChanged(boolean isInPictureInPictureMode, Configuration newConfig) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig);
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
                        long minSplashMs = 150L;
                        long remaining = Math.max(0L, minSplashMs - elapsed);
                        splashHandler.postDelayed(this::dismissSplashScreen, remaining);
                    } else {
                        splashHandler.postDelayed(() -> checkReactMountedAndDismiss(attempt + 1), 100L);
                    }
                }
        );
    }

    private void dismissSplashScreen() {
        if (splashDismissed) return;
        splashDismissed = true;
        splashHandler.removeCallbacksAndMessages(null);

        applySystemThemeBars(currentSystemTheme);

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

    private void applySystemThemeBars(String theme) {
        boolean isDark = "dark".equalsIgnoreCase(theme);
        currentSystemTheme = isDark ? "dark" : "light";
        if (isFinishing() || isDestroyed()) return;
        try {
            int bgColor = isDark ? Color.parseColor("#0A0A0A") : Color.WHITE;
            if (mainRoot != null) {
                mainRoot.setBackgroundColor(bgColor);
            }
            if (webViewContainer != null) {
                webViewContainer.setBackgroundColor(bgColor);
            }
            if (webView != null && (agoraVideoStage == null || agoraVideoStage.getVisibility() != View.VISIBLE)) {
                webView.setBackgroundColor(bgColor);
            }
            android.view.Window window = getWindow();
            if (window != null) {
                window.setStatusBarColor(bgColor);
                window.setNavigationBarColor(bgColor);
                View decorView = window.getDecorView();
                if (decorView != null) {
                    WindowInsetsControllerCompat insetsController = new WindowInsetsControllerCompat(window, decorView);
                    insetsController.setAppearanceLightStatusBars(!isDark);
                    insetsController.setAppearanceLightNavigationBars(!isDark);
                }
            }
        } catch (Exception e) {
            Log.w("BanterLoreTheme", "applySystemThemeBars skipped: " + e.getMessage());
        }
    }

    private void trimWebViewMemory(boolean critical) {
        if (webView == null) return;
        try {
            String aggressiveArg = critical ? "true" : "false";
            webView.evaluateJavascript(
                    "(function(){try{" +
                            "if(typeof window.__banterLoreOptimizeMediaMemory==='function'){window.__banterLoreOptimizeMediaMemory(" + aggressiveArg + ");}" +
                            "else if(typeof window.__banterLoreTrimMemory==='function'){window.__banterLoreTrimMemory(" + aggressiveArg + ");}" +
                            "}catch(e){}})()",
                    null
            );
            if (critical) {
                // RAM-only cache clear (false keeps persistent disk cache & user sessions intact)
                webView.clearCache(false);
            }
        } catch (Exception ignored) {}
    }

    private void scheduleResumeBlankRecoveryCheck(int attempt) {
        if (webView == null || isFinishing() || isDestroyed() || !isActivityResumed) return;
        long delayMs = attempt == 0 ? 900L : 2400L;
        splashHandler.postDelayed(() -> {
            if (webView == null || isFinishing() || isDestroyed() || !isActivityResumed) return;
            try {
                webView.evaluateJavascript(
                        "(function(){try{var r=document.getElementById('root');if(!r)return 'empty';if(r.children.length===0)return 'empty';if(document.querySelector('#root .bl-boot-splash')&&r.children.length===1)return 'splash';return 'ok';}catch(e){return 'err';}})()",
                        res -> {
                            String clean = res != null ? res.replace("\"", "") : "err";
                            if ("ok".equals(clean)) {
                                if (webView != null) webView.invalidate();
                                return;
                            }
                            if (attempt == 0) {
                                scheduleResumeBlankRecoveryCheck(1);
                            } else if (isActivityResumed && webView != null && "empty".equals(clean)) {
                                Log.w("BanterLoreWeb", "Blank WebView detected on resume (" + clean + "); reloading bundle.");
                                webView.loadUrl("https://appassets.androidplatform.net/");
                            }
                        }
                );
            } catch (Exception ignored) {}
        }, delayMs);
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW || level == TRIM_MEMORY_UI_HIDDEN) {
            boolean critical = level >= TRIM_MEMORY_RUNNING_CRITICAL;
            trimWebViewMemory(critical);
        }
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        trimWebViewMemory(true);
    }

    @Override
    protected void onDestroy() {
        try {
            com.banterlore.app.recommendations.ContactRecommendationManager.INSTANCE.unregisterContactsObserver();
        } catch (Exception ignored) {}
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
        if (directReplySentReceiver != null) {
            try {
                unregisterReceiver(directReplySentReceiver);
            } catch (Exception ignored) {}
            directReplySentReceiver = null;
        }
        if (alertsBadgeReceiver != null) {
            try {
                unregisterReceiver(alertsBadgeReceiver);
            } catch (Exception ignored) {}
            alertsBadgeReceiver = null;
        }
        if (chatsBadgeReceiver != null) {
            try {
                unregisterReceiver(chatsBadgeReceiver);
            } catch (Exception ignored) {}
            chatsBadgeReceiver = null;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backInvokedCallback != null) {
            try {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backInvokedCallback);
            } catch (Exception ignored) {}
            backInvokedCallback = null;
        }
        if (nativeAudioStateListener != null) {
            try {
                com.banterlore.app.player.NativeAudioManager.removeStateListener(nativeAudioStateListener);
            } catch (Exception ignored) {}
            nativeAudioStateListener = null;
        }
        if (isFinishing()) {
            try {
                com.banterlore.app.player.NativeAudioManager.release();
            } catch (Exception ignored) {}
        }
        PlayStoreUpdateManager.INSTANCE.unregister(this);
        PlayStoreRateManager.INSTANCE.cancelPendingPrompt();
        if (agoraLiveEngine != null) {
            try {
                agoraLiveEngine.release();
            } catch (Exception ignored) {}
            agoraLiveEngine = null;
        }
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.onPause();
                if (webViewContainer != null) {
                    webViewContainer.removeView(webView);
                }
                webView.removeAllViews();
                webView.destroy();
            } catch (Exception ignored) {}
            webView = null;
        }
        super.onDestroy();
    }

    static WebViewAssetLoader createSharedAssetLoader(Context context) {
        return new WebViewAssetLoader.Builder()
                .setDomain("appassets.androidplatform.net")
                .setHttpAllowed(false)
                .addPathHandler("/__native_capture__/", new NativeCapturePathHandler(context))
                .addPathHandler("/__itunes_media__/", new ItunesMediaProxyHandler())
                .addPathHandler("/", new RootSpaPathHandler(context))
                .build();
    }

    static WebViewClient createSharedBundleClient(WebViewAssetLoader loader) {
        return new LocalBundleClient(loader);
    }

    private static final class LocalBundleClient extends WebViewClient {
        private final WebViewAssetLoader loader;

        private LocalBundleClient(WebViewAssetLoader loader) {
            this.loader = loader;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request != null ? request.getUrl() : null;
            if (uri != null) {
                String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(java.util.Locale.US) : "";
                String host = uri.getHost() != null ? uri.getHost().toLowerCase(java.util.Locale.US) : "";

                if (request.isForMainFrame()
                        && (isLocalAppAssetHost(host) || "banterlore.app".equals(host)
                            || "www.banterlore.app".equals(host))
                        && view.getContext() instanceof MainActivity) {
                    String path = uri.getPath() != null ? uri.getPath() : "";
                    String query = uri.getQuery();
                    boolean exactNativeRoute = "/dashboard".equals(path) || "/profile".equals(path)
                            || (path.startsWith("/user/") && path.length() > "/user/".length()
                                && !path.substring("/user/".length()).contains("/"));
                    if (exactNativeRoute && (query == null || !query.contains("force_web=1"))) {
                        String route = path + (query != null && !query.isEmpty() ? "?" + query : "");
                        if (((MainActivity) view.getContext()).tryLaunchNativeDmFromRoute(route, null)) {
                            return true;
                        }
                    }
                }

                if (isBlockedNavigationScheme(scheme)) {
                    return true;
                }
                if ("banterlore".equals(scheme)
                        || "intent".equals(scheme)
                        || isPlayStoreUri(uri)
                        || isExternalAppScheme(scheme)) {
                    return handleExternalOrAppUri(view.getContext(), uri, false);
                }

                // Hosted Paystack checkout never loads as the main frame
                // (would replace the SPA and lose feed state): it goes to a
                // Custom Tab and the feed WebView stays exactly where it
                // was. The inline PaystackPop iframe is the opposite: its
                // /popup URL carries no transaction (that arrives by
                // postMessage and the crediting callback lives in this
                // page), so it must stay in the WebView. Its dead
                // payment-method taps were the opening Radix dialog's
                // body pointer-events lock, inherited by the iframe
                // appended outside the dialog; PaystackCheckout's touch
                // unlock re-enables pointer-events on the Paystack frames
                // only. Note Android does not call this method for iframe
                // loads at all, so the unlock is installed on page finish
                // and from shouldInterceptRequest below; this subframe
                // branch is only a safety net if a WebView ever does
                // report one, and it must never hijack the iframe into a
                // Custom Tab.
                if ("https".equals(scheme) && isPaystackHost(host)) {
                    if (request.isForMainFrame()) {
                        return handleExternalOrAppUri(view.getContext(), uri, true);
                    }
                    if (PaystackCheckout.isInlineCheckoutSubframe(request)) {
                        PaystackCheckout.installTouchUnlock(view);
                    }
                    return false;
                }

                // Keep local bundled assets inside the in-app WebView.
                // Route banterlore.app content links in-app unless explicitly marked open_external=1.
                // Open all other external HTTP(S) links cleanly in the user's browser.
                if (request.isForMainFrame()
                        && ("http".equals(scheme) || "https".equals(scheme))
                        && !host.isEmpty()
                        && !isLocalAppAssetHost(host)) {
                    return handleExternalOrAppUri(view.getContext(), uri, false);
                }
            }
            return false;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            // Inline PaystackPop iframe document: this callback (unlike
            // shouldOverrideUrlLoading) fires for subframe loads, so use it
            // to (re)install the pointer-events touch unlock the moment
            // checkout starts. The request itself loads normally (null).
            if (PaystackCheckout.isInlineCheckoutSubframe(request)) {
                view.post(() -> PaystackCheckout.installTouchUnlock(view));
                return null;
            }
            Uri url = request.getUrl();
            String path = url != null ? url.getPath() : "";

            String method = request.getMethod() != null ? request.getMethod().toUpperCase(java.util.Locale.US) : "GET";
            boolean isReadMethod = "GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method);

            String host = url != null ? url.getHost() : "";
            boolean isLocalAppHost = "appassets.androidplatform.net".equalsIgnoreCase(host);
            if ("OPTIONS".equals(method)) {
                if (isLocalAppHost) {
                    Map<String, String> headers = new HashMap<>();
                    headers.put("Access-Control-Allow-Origin", "https://appassets.androidplatform.net");
                    headers.put("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
                    headers.put("Access-Control-Allow-Headers", "*");
                    return new WebResourceResponse("text/plain", "UTF-8", 200, "OK", headers, new ByteArrayInputStream(new byte[0]));
                }
                return null;
            }

            // No synthetic platform_economy_settings / exchange_rates / exchange-rates
            // responses: those reads go to Supabase so admin coin value and rates apply.
            if (path != null) {
                if (path.contains("/__native_capture__/")) {
                    int idx = path.indexOf("/__native_capture__/");
                    String fname = Uri.decode(path.substring(idx + "/__native_capture__/".length()));
                    int qIdx = fname.indexOf('?');
                    if (qIdx >= 0) fname = fname.substring(0, qIdx);
                    while (fname.startsWith("/")) fname = fname.substring(1);
                    if (!fname.isEmpty()) {
                        try {
                            File rootDir = new File(view.getContext().getCacheDir(), "native_captures").getCanonicalFile();
                            File targetFile = new File(rootDir, fname).getCanonicalFile();
                            if (targetFile.getCanonicalPath().startsWith(rootDir.getCanonicalPath() + File.separator) && targetFile.isFile()) {
                                return serveLocalFileWithRangeSupport(targetFile, request, false);
                            }
                        } catch (Exception ignored) {}
                    }
                }

                if (url != null && (path.contains("/user-posts/") || path.contains("/media-uploads/"))) {
                    File cachedUpload = getUploadedMediaCacheFile(view.getContext(), url.toString());
                    if (cachedUpload != null && cachedUpload.isFile() && cachedUpload.length() > 0L) {
                        return serveLocalFileWithRangeSupport(cachedUpload, request, true);
                    }
                }

                // Strictly non-blocking L1 RAM / L2 Disk / local SimpleCache fast-path
                // (never blocks WebView IO threads on network or locks; cache misses return null immediately)
                try {
                    WebResourceResponse proxiedMedia = com.banterlore.app.cache.BanterLoreWebMediaProxy
                            .interceptMediaRequest(view.getContext().getApplicationContext(), request);
                    if (proxiedMedia != null) {
                        return proxiedMedia;
                    }
                } catch (Throwable ignored) {}
            }

            if (url != null && "appassets.androidplatform.net".equalsIgnoreCase(url.getHost()) && !isReadMethod) {
                Map<String, String> roHeaders = new HashMap<>();
                roHeaders.put("Access-Control-Allow-Origin", "https://appassets.androidplatform.net");
                roHeaders.put("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
                return new WebResourceResponse("text/plain", "UTF-8", 405, "Method Not Allowed", roHeaders,
                        new ByteArrayInputStream("Read-only local asset".getBytes(StandardCharsets.UTF_8)));
            }

            WebResourceResponse response = loader.shouldInterceptRequest(request.getUrl());
            if (response != null) {
                Map<String, String> headers = response.getResponseHeaders();
                if (headers == null) {
                    headers = new HashMap<>();
                } else {
                    headers = new HashMap<>(headers);
                }
                headers.put("Access-Control-Allow-Origin", "https://appassets.androidplatform.net");
                headers.put("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
                headers.put("Access-Control-Allow-Headers", "*");
                response.setResponseHeaders(headers);
            }
            return response;
        }

        private static WebResourceResponse serveLocalFileWithRangeSupport(
                File targetFile,
                WebResourceRequest request,
                boolean immutableCache
        ) {
            Map<String, String> headers = new HashMap<>();
            headers.put("Access-Control-Allow-Origin", "*");
            headers.put("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
            headers.put("Access-Control-Allow-Headers", "*");
            headers.put("Accept-Ranges", "bytes");
            headers.put("Cache-Control", immutableCache ? "public, max-age=31536000, immutable" : "private, max-age=3600");

            String lower = targetFile.getName().toLowerCase(java.util.Locale.US);
            String mime = "application/octet-stream";
            if (lower.endsWith(".mp4")) mime = "video/mp4";
            else if (lower.endsWith(".webm")) mime = "video/webm";
            else if (lower.endsWith(".mov")) mime = "video/quicktime";
            else if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) mime = "image/jpeg";
            else if (lower.endsWith(".webp")) mime = "image/webp";
            else if (lower.endsWith(".png")) mime = "image/png";

            try {
                long totalLen = targetFile.length();
                String rangeHeader = null;
                if (request != null && request.getRequestHeaders() != null) {
                    for (Map.Entry<String, String> entry : request.getRequestHeaders().entrySet()) {
                        if (entry.getKey() != null && "range".equalsIgnoreCase(entry.getKey())) {
                            rangeHeader = entry.getValue();
                            break;
                        }
                    }
                }

                if (rangeHeader != null && rangeHeader.startsWith("bytes=") && totalLen > 0) {
                    String spec = rangeHeader.substring(6).trim();
                    int commaIdx = spec.indexOf(',');
                    if (commaIdx >= 0) {
                        spec = spec.substring(0, commaIdx).trim();
                    }
                    int dash = spec.indexOf('-');
                    if (dash >= 0) {
                        String startStr = spec.substring(0, dash).trim();
                        String endStr = spec.substring(dash + 1).trim();
                        try {
                            long start;
                            long end;
                            if (startStr.isEmpty() && !endStr.isEmpty()) {
                                long suffixLen = Long.parseLong(endStr);
                                start = Math.max(0L, totalLen - suffixLen);
                                end = totalLen - 1L;
                            } else {
                                start = startStr.isEmpty() ? 0L : Long.parseLong(startStr);
                                end = endStr.isEmpty() ? (totalLen - 1L) : Long.parseLong(endStr);
                            }
                            if (start < 0L) start = 0L;
                            if (end >= totalLen) end = totalLen - 1L;
                            if (start <= end) {
                                long contentLen = end - start + 1L;
                                FileInputStream fis = new FileInputStream(targetFile);
                                if (start > 0L) {
                                    fis.getChannel().position(start);
                                }
                                headers.put("Content-Range", "bytes " + start + "-" + end + "/" + totalLen);
                                headers.put("Content-Length", String.valueOf(contentLen));
                                return new WebResourceResponse(mime, null, 206, "Partial Content", headers, fis);
                            }
                        } catch (NumberFormatException ignored) {
                            // Fall through to full 200 response on malformed Range header
                        }
                    }
                }

                headers.put("Content-Length", String.valueOf(totalLen));
                return new WebResourceResponse(mime, null, 200, "OK", headers, new FileInputStream(targetFile));
            } catch (Exception e) {
                return new WebResourceResponse("text/plain", "UTF-8", 500, "Error", headers, new ByteArrayInputStream(new byte[0]));
            }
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
            try {
                if (view != null && view.getContext() instanceof MainActivity) {
                    ((MainActivity) view.getContext()).handleWebViewRenderProcessGone(view, detail);
                    return true;
                }
            } catch (Exception ignored) {}
            return true;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            Log.d("BanterLoreWeb", "Page finished loading: " + url);
            MainActivity activity = (MainActivity) view.getContext();
            if (url != null && url.startsWith("https://appassets.androidplatform.net/")) {
                activity.lastActiveWebUrl = url;
            }
            if (url != null) {
                if (url.contains("/live") || url.contains("live-hub")) {
                    activity.isWatchingLiveStream = true;
                } else if (url.contains("/explore") || url.contains("/feed") || url.contains("/profile") || url.contains("/messages")) {
                    activity.isWatchingLiveStream = false;
                }
            }
            activity.scheduleSplashDismissalOnAppReady();
            if (activity.pendingFreshFeedOnLoad
                    && url != null && url.startsWith("https://appassets.androidplatform.net/")) {
                // Cold/process-death start: push the fresh seed + reload
                // into the web feed once it has mounted (seed-guarded in
                // JS, so the delayed retry cannot double-reload).
                activity.pendingFreshFeedOnLoad = false;
                view.postDelayed(activity::dispatchFreshFeedReloadToWeb, 600L);
            }
            activity.deliverPendingAuthCallback();
            activity.syncOnboardedNameWithWebClient(view);
            view.evaluateJavascript(
                    "(function(){try{" +
                    "if(window.__blNativeDashboardRouteHook)return;window.__blNativeDashboardRouteHook=true;" +
                    "document.addEventListener('click',function(e){try{" +
                    "if((window.location.pathname||'').toLowerCase().startsWith('/admin'))return;" +
                    "var el=e.target&&e.target.closest&&e.target.closest('a[href],button,[role=button]');if(!el||window.__blNativeDashboardOpening)return;" +
                    "var href=el.getAttribute('href')||'';if(href.indexOf('force_web=1')>=0)return;var path='';try{path=new URL(href,window.location.href).pathname;}catch(_){}" +
                    "var aria=(el.getAttribute('aria-label')||'').trim().toLowerCase();var label=(el.innerText||el.textContent||'').trim().toLowerCase();" +
                    "if(path!=='/dashboard'&&aria.indexOf('dashboard')<0&&label!=='dashboard'&&label!=='creator dashboard')return;" +
                    "e.preventDefault();e.stopImmediatePropagation();window.__blNativeDashboardOpening=true;" +
                    "if(window.AndroidBridge&&typeof window.AndroidBridge.openNativeDashboard==='function')window.AndroidBridge.openNativeDashboard();" +
                    "setTimeout(function(){window.__blNativeDashboardOpening=false;},700);" +
                    "}catch(_){}},true);" +
                    "}catch(_){}})();",
                    null
            );
            // Bundled (old) Admin web assets still show stale Monetization
            // Criteria defaults and an empty Verified tab, because they read
            // a dead table / direct badge rows. Route those two taps to the
            // native Verification & Monetization screen, which reads the
            // live server criteria and badge holders. All other Admin
            // sections stay on their established web route.
            view.evaluateJavascript(
                    "(function(){try{" +
                    "if(window.__blNativeAdminBadgesHook)return;window.__blNativeAdminBadgesHook=true;" +
                    "document.addEventListener('click',function(e){try{" +
                    "if(!(window.location.pathname||'').toLowerCase().startsWith('/admin'))return;" +
                    "var el=e.target&&e.target.closest&&e.target.closest('a[href],button,[role=button]');if(!el||window.__blNativeAdminBadgesOpening)return;" +
                    "var label=(el.innerText||el.textContent||'').trim().toLowerCase().replace(/\\s+/g,' ');" +
                    "var section='';" +
                    "if(label==='monetization criteria')section='monetization';" +
                    "else if(/^verified(\\s*\\(\\d+\\))?$/.test(label))section='verified';" +
                    "else if(label==='paid verification & monetization')section='badges';" +
                    "if(!section)return;" +
                    "e.preventDefault();e.stopImmediatePropagation();window.__blNativeAdminBadgesOpening=true;" +
                    "if(window.AndroidBridge&&typeof window.AndroidBridge.openNativeAdminBadgesSection==='function')window.AndroidBridge.openNativeAdminBadgesSection(section);" +
                    "setTimeout(function(){window.__blNativeAdminBadgesOpening=false;},700);" +
                    "}catch(_){}},true);" +
                    "}catch(_){}})();",
                    null
            );
            view.postDelayed(activity::deliverCompletedWorkUploads, 600);
            String routeToDeliver = activity.pendingNotificationRoute;
            if (routeToDeliver == null || routeToDeliver.trim().isEmpty()) {
                routeToDeliver = InstallReferrerHelper.peekPendingRoute(activity);
            }
            if (routeToDeliver != null && !routeToDeliver.trim().isEmpty()) {
                final String finalRoute = routeToDeliver;
                view.postDelayed(() -> {
                    if (finalRoute.equals(activity.pendingNotificationRoute)
                            || finalRoute.equals(InstallReferrerHelper.peekPendingRoute(activity))) {
                        activity.executeRouteNavigation(finalRoute);
                    }
                }, 150);
                view.postDelayed(() -> {
                    if (finalRoute.equals(activity.pendingNotificationRoute)
                            || finalRoute.equals(InstallReferrerHelper.peekPendingRoute(activity))) {
                        activity.executeRouteNavigation(finalRoute);
                    }
                }, 600);
                view.postDelayed(() -> {
                    if (finalRoute.equals(activity.pendingNotificationRoute)
                            || finalRoute.equals(InstallReferrerHelper.peekPendingRoute(activity))) {
                        activity.executeRouteNavigation(finalRoute);
                    }
                }, 1400);
            }
            if (activity.nativeExploreAutoLaunchPending) {
                activity.nativeExploreAutoLaunchPending = false;
                Intent launchIntent = activity.getIntent();
                boolean hasExplicitLaunchRoute = launchIntent == null
                        || !Intent.ACTION_MAIN.equals(launchIntent.getAction())
                        || launchIntent.getData() != null
                        || !TextUtils.isEmpty(launchIntent.getStringExtra("notification_route"))
                        || !TextUtils.isEmpty(launchIntent.getStringExtra("route"))
                        || !TextUtils.isEmpty(launchIntent.getStringExtra("url"));
                // The launcher icon always opens the feed. Explicit notification/deep-link intents
                // retain their requested destination, while deferred install attribution is handled
                // separately and must not replace the normal app entry screen.
                if (!hasExplicitLaunchRoute) {
                    view.postDelayed(() -> {
                        if (activity.isFinishing() || activity.isDestroyed()) return;
                        com.banterlore.app.player.NativeAudioManager.pause();
                        Intent exploreIntent = new Intent(activity, com.banterlore.app.feed.NativeFeedActivity.class);
                        exploreIntent.putExtra("native_explore_default_entry", true);
                        activity.startActivity(exploreIntent);
                    }, 350L);
                }
            }
            // Do not mutate modal display styles directly from native; React state & Radix DismissableLayer
            // handle Escape/back and backdrop clicks cleanly without leaving body pointer-events locked.
            // The one exception is Paystack's own checkout iframes, which
            // Radix's body lock leaves tap-dead when checkout is opened
            // from a dialog (Buy Coins): unlock those frames only.
            PaystackCheckout.installTouchUnlock(view);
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
        public boolean hasNativeReturnOrigin(String currentPath) {
            return hasMatchingNativeReturn(currentPath);
        }

        @JavascriptInterface
        public boolean returnToNativeOrigin() {
            return popAndReturnToNativeOrigin();
        }

        @JavascriptInterface
        public void setWatchingLiveStream(boolean isWatching) {
            MainActivity.this.isWatchingLiveStream = false;
        }

        @JavascriptInterface
        public boolean isWatchingLiveStream() {
            return false;
        }

        @JavascriptInterface
        public void enterLiveStreamPiP() {
            // Picture-in-Picture is disabled by design.
        }

        @JavascriptInterface
        public void openWebCoinTopUp() {
            runOnUiThread(() -> {
                try {
                    if (webView != null) {
                        webView.evaluateJavascript(
                                "(function(){try{window.dispatchEvent(new CustomEvent('banterlore:open-buy-coins',{detail:{source:'bridge'}}));}catch(e){}})()",
                                null
                        );
                    }
                } catch (Exception e) {
                    Log.e("BanterLoreBridge", "Error opening in-app coin checkout: " + e.getMessage());
                }
            });
        }

        @JavascriptInterface
        public void clearAllUploadNotifications() {
            try {
                NotificationHelper.cancelAllUploadNotifications(getApplicationContext());
            } catch (Exception ignored) {}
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
        public void openPlayStoreUrl(String urlOrPackage) {
            if (urlOrPackage == null || urlOrPackage.trim().isEmpty()) {
                openPlayStore();
                return;
            }
            final String raw = urlOrPackage.trim();
            runOnUiThread(() -> {
                try {
                    Uri target;
                    if (isValidAndroidPackageName(raw)) {
                        target = Uri.parse("market://details?id=" + Uri.encode(raw));
                    } else {
                        target = Uri.parse(raw);
                    }
                    if (isPlayStoreUri(target)) {
                        openPlayStoreListing(MainActivity.this, target);
                    } else {
                        PlayStoreUpdateManager.INSTANCE.openPlayStorePage(MainActivity.this);
                    }
                } catch (Exception e) {
                    Log.w("BanterLoreBridge", "Unable to open Play Store URL: " + raw, e);
                    PlayStoreUpdateManager.INSTANCE.openPlayStorePage(MainActivity.this);
                }
            });
        }

        @JavascriptInterface
        public void openRateUs() {
            runOnUiThread(() -> {
                PlayStoreRateManager.INSTANCE.openPlayStoreRating(MainActivity.this);
            });
        }

        @JavascriptInterface
        public boolean hasDeviceRated() {
            return PlayStoreRateManager.INSTANCE.hasDeviceRated(MainActivity.this);
        }

        @JavascriptInterface
        public void openExternalBrowser(String url) {
            if (url == null || url.trim().isEmpty()) return;
            try {
                String cleanUrl = url.trim();
                Uri parsed = Uri.parse(cleanUrl);
                String scheme = parsed != null && parsed.getScheme() != null
                        ? parsed.getScheme().toLowerCase(java.util.Locale.US)
                        : "";
                if (isBlockedNavigationScheme(scheme)) {
                    return;
                }
                if ("https".equals(scheme) && isPaystackHost(parsed.getHost())) {
                    // Hosted checkout (Buy Coins / Subscribe / badge): Custom
                    // Tab, like WebRouteActivity. Previously this fell
                    // through to ACTION_VIEW + NEW_TASK (separate browser
                    // task; Back does not return to the feed post).
                    openPaystackCheckout(parsed);
                    return;
                }
                if ("https".equals(scheme) || "http".equals(scheme)) {
                    String lower = cleanUrl.toLowerCase(java.util.Locale.US);
                    if (lower.contains("accounts.google.com")
                            || lower.contains("/auth/v1/authorize")
                            || lower.contains("supabase.co/auth")
                            || lower.contains("provider=google")) {
                        awaitingExternalOAuth = true;
                        runOnUiThread(() -> {
                            try {
                                androidx.browser.customtabs.CustomTabsIntent customTabsIntent =
                                        new androidx.browser.customtabs.CustomTabsIntent.Builder()
                                                .setShowTitle(true)
                                                .build();
                                customTabsIntent.intent.addFlags(
                                        Intent.FLAG_ACTIVITY_NO_HISTORY
                                                | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                                );
                                customTabsIntent.launchUrl(MainActivity.this, parsed);
                            } catch (Exception ctErr) {
                                try {
                                    Intent intent = new Intent(Intent.ACTION_VIEW, parsed);
                                    intent.addCategory(Intent.CATEGORY_BROWSABLE);
                                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                            | Intent.FLAG_ACTIVITY_CLEAR_TOP
                                            | Intent.FLAG_ACTIVITY_NO_HISTORY
                                            | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
                                    startActivity(intent);
                                } catch (Exception fbErr) {
                                    awaitingExternalOAuth = false;
                                    Log.e("BanterLoreAuth", "Unable to launch OAuth URL", fbErr);
                                    showLinkUnavailableToast(MainActivity.this, "Unable to open sign-in");
                                }
                            }
                        });
                        return;
                    }
                }
                handleExternalOrAppUri(MainActivity.this, parsed, true);
            } catch (Exception error) {
                awaitingExternalOAuth = false;
                Log.e("BanterLoreAuth", "Unable to open external link", error);
                showLinkUnavailableToast(MainActivity.this, "Unable to open link");
            }
        }

        private boolean isPackageInstalled(String pkg) {
            try {
                getPackageManager().getPackageInfo(pkg, 0);
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        private String firstInstalledPackage(String... pkgs) {
            for (String p : pkgs) {
                if (p != null && isPackageInstalled(p)) return p;
            }
            return null;
        }

        private void copyTextQuietly(String text) {
            try {
                if (text == null || text.trim().isEmpty()) return;
                ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("BanterLore", text));
                }
            } catch (Exception ignored) {}
        }

        @Nullable
        private Uri writeShareMediaDataUrlToCache(@Nullable String mediaDataUrl) {
            if (mediaDataUrl == null || !mediaDataUrl.startsWith("data:")) return null;
            try {
                int commaIdx = mediaDataUrl.indexOf(',');
                if (commaIdx < 0) return null;
                String header = mediaDataUrl.substring(5, commaIdx);
                String body = mediaDataUrl.substring(commaIdx + 1);
                byte[] bytes = header.contains("base64")
                        ? android.util.Base64.decode(body, android.util.Base64.DEFAULT)
                        : Uri.decode(body).getBytes(StandardCharsets.UTF_8);
                String ext = header.contains("jpeg") || header.contains("jpg") ? ".jpg" : ".png";
                File dir = new File(getCacheDir(), "native_captures");
                if (!dir.exists()) dir.mkdirs();
                File outFile = new File(dir, "share_card_" + System.currentTimeMillis() + ext);
                try (FileOutputStream fos = new FileOutputStream(outFile)) {
                    fos.write(bytes);
                }
                return FileProvider.getUriForFile(MainActivity.this, getPackageName() + ".fileprovider", outFile);
            } catch (Exception e) {
                Log.w("BanterLoreBridge", "Failed writing share media card: " + e.getMessage());
                return null;
            }
        }

        private boolean tryStartIntent(Intent intent) {
            try {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                if (intent.resolveActivity(getPackageManager()) != null) {
                    startActivity(intent);
                    return true;
                }
            } catch (Exception ignored) {}
            return false;
        }

        @JavascriptInterface
        public void openSocialApp(String appKey, String text, String url) {
            openSocialAppWithMedia(appKey, text, url, null);
        }

        @JavascriptInterface
        public void openSocialAppWithMedia(String appKey, String text, String url, String mediaDataUrl) {
            final String key = appKey != null ? appKey.trim().toLowerCase(java.util.Locale.US) : "";
            final String cleanText = text != null ? text.trim() : "";
            final String cleanUrl = (url != null && !url.trim().isEmpty()) ? url.trim() : "https://banterlore.app";
            final String shareMessage = cleanText.isEmpty() ? cleanUrl : (cleanText + "\n" + cleanUrl);

            new Thread(() -> {
                final Uri mediaUri = writeShareMediaDataUrlToCache(mediaDataUrl);
                runOnUiThread(() -> {
                    try {
                        copyTextQuietly(shareMessage);

                        if ("whatsapp".equals(key) || "wa-status".equals(key)) {
                            String pkg = firstInstalledPackage("com.whatsapp", "com.whatsapp.w4b");
                            if (pkg != null) {
                                Intent send = new Intent(Intent.ACTION_SEND);
                                send.setPackage(pkg);
                                if (mediaUri != null) {
                                    send.setType("image/*");
                                    send.putExtra(Intent.EXTRA_STREAM, mediaUri);
                                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                } else {
                                    send.setType("text/plain");
                                }
                                send.putExtra(Intent.EXTRA_TEXT, shareMessage);
                                if (tryStartIntent(send)) return;
                            }
                            if (tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("whatsapp://send?text=" + Uri.encode(shareMessage))))) return;
                            tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?text=" + Uri.encode(shareMessage))));
                            return;
                        }

                        if ("fb-story".equals(key)) {
                            String pkg = firstInstalledPackage("com.facebook.katana", "com.facebook.lite");
                            if (pkg != null) {
                                Intent story = new Intent("com.facebook.stories.ADD_TO_STORY");
                                story.setPackage(pkg);
                                story.putExtra("com_facebook_story_content_url", cleanUrl);
                                if (mediaUri != null) {
                                    story.setDataAndType(mediaUri, "image/png");
                                    story.putExtra("interactive_asset_uri", mediaUri);
                                    story.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                } else {
                                    story.setType("image/*");
                                }
                                if (tryStartIntent(story)) return;

                                Intent send = new Intent(Intent.ACTION_SEND);
                                send.setPackage(pkg);
                                if (mediaUri != null) {
                                    send.setType("image/*");
                                    send.putExtra(Intent.EXTRA_STREAM, mediaUri);
                                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                } else {
                                    send.setType("text/plain");
                                }
                                send.putExtra(Intent.EXTRA_TEXT, shareMessage);
                                if (tryStartIntent(send)) return;
                            }
                            tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.facebook.com/sharer/sharer.php?u=" + Uri.encode(cleanUrl) + "&quote=" + Uri.encode(cleanText))));
                            return;
                        }

                        if ("facebook".equals(key) || "fb-feed".equals(key)) {
                            String pkg = firstInstalledPackage("com.facebook.katana", "com.facebook.lite");
                            if (pkg != null) {
                                Intent send = new Intent(Intent.ACTION_SEND);
                                send.setPackage(pkg);
                                if (mediaUri != null) {
                                    send.setType("image/*");
                                    send.putExtra(Intent.EXTRA_STREAM, mediaUri);
                                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                    send.putExtra(Intent.EXTRA_TEXT, shareMessage);
                                } else {
                                    send.setType("text/plain");
                                    send.putExtra(Intent.EXTRA_TEXT, cleanUrl);
                                }
                                if (tryStartIntent(send)) return;
                            }
                            if (tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("fb://facewebmodal/f?href=" + Uri.encode(cleanUrl))))) return;
                            tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.facebook.com/sharer/sharer.php?u=" + Uri.encode(cleanUrl) + "&quote=" + Uri.encode(cleanText))));
                            return;
                        }

                        if ("fb-msg".equals(key) || "messenger".equals(key)) {
                            String pkg = firstInstalledPackage("com.facebook.orca", "com.facebook.mlite");
                            if (pkg != null) {
                                Intent send = new Intent(Intent.ACTION_SEND);
                                send.setPackage(pkg);
                                if (mediaUri != null) {
                                    send.setType("image/*");
                                    send.putExtra(Intent.EXTRA_STREAM, mediaUri);
                                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                } else {
                                    send.setType("text/plain");
                                }
                                send.putExtra(Intent.EXTRA_TEXT, shareMessage);
                                if (tryStartIntent(send)) return;
                            }
                            if (tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("fb-messenger://share?link=" + Uri.encode(cleanUrl))))) return;
                            tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.facebook.com/dialog/send?link=" + Uri.encode(cleanUrl) + "&app_id=291494419107518&redirect_uri=" + Uri.encode(cleanUrl))));
                            return;
                        }

                        if ("ig-story".equals(key)) {
                            String pkg = firstInstalledPackage("com.instagram.android");
                            if (pkg != null) {
                                Intent story = new Intent("com.instagram.share.ADD_TO_STORY");
                                story.setPackage(pkg);
                                story.putExtra("content_url", cleanUrl);
                                if (mediaUri != null) {
                                    story.setDataAndType(mediaUri, "image/png");
                                    story.putExtra("interactive_asset_uri", mediaUri);
                                    story.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                } else {
                                    story.setType("image/*");
                                }
                                if (tryStartIntent(story)) return;

                                if (tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("instagram://story-camera")).setPackage(pkg))) return;

                                Intent send = new Intent(Intent.ACTION_SEND);
                                send.setPackage(pkg);
                                send.setType(mediaUri != null ? "image/*" : "text/plain");
                                if (mediaUri != null) {
                                    send.putExtra(Intent.EXTRA_STREAM, mediaUri);
                                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                }
                                send.putExtra(Intent.EXTRA_TEXT, shareMessage);
                                if (tryStartIntent(send)) return;
                            }
                            tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com/")));
                            return;
                        }

                        if ("ig-feed".equals(key) || "instagram".equals(key)) {
                            String pkg = firstInstalledPackage("com.instagram.android");
                            if (pkg != null) {
                                if (mediaUri != null) {
                                    Intent feed = new Intent("com.instagram.share.ADD_TO_FEED");
                                    feed.setPackage(pkg);
                                    feed.setType("image/*");
                                    feed.putExtra(Intent.EXTRA_STREAM, mediaUri);
                                    feed.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                    if (tryStartIntent(feed)) return;
                                }
                                Intent send = new Intent(Intent.ACTION_SEND);
                                send.setPackage(pkg);
                                send.setType(mediaUri != null ? "image/*" : "text/plain");
                                if (mediaUri != null) {
                                    send.putExtra(Intent.EXTRA_STREAM, mediaUri);
                                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                }
                                send.putExtra(Intent.EXTRA_TEXT, shareMessage);
                                if (tryStartIntent(send)) return;
                                Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
                                if (launch != null && tryStartIntent(launch)) return;
                            }
                            if (tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("instagram://app")))) return;
                            tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com/")));
                            return;
                        }

                        if ("ig-dm".equals(key)) {
                            String pkg = firstInstalledPackage("com.instagram.android");
                            if (pkg != null) {
                                Toast.makeText(MainActivity.this, "Link copied! Pick a chat on Instagram to paste.", Toast.LENGTH_SHORT).show();
                                if (tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("instagram://direct-inbox")).setPackage(pkg))) return;
                                Intent send = new Intent(Intent.ACTION_SEND);
                                send.setPackage(pkg);
                                send.setType("text/plain");
                                send.putExtra(Intent.EXTRA_TEXT, shareMessage);
                                if (tryStartIntent(send)) return;
                                Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
                                if (launch != null && tryStartIntent(launch)) return;
                            }
                            tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.instagram.com/direct/inbox/")));
                            return;
                        }

                        if ("tiktok-msg".equals(key)) {
                            String pkg = firstInstalledPackage("com.zhiliaoapp.musically", "com.ss.android.ugc.trill");
                            if (pkg != null) {
                                Toast.makeText(MainActivity.this, "Link copied! Paste in TikTok Messages.", Toast.LENGTH_SHORT).show();
                                if (tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("snssdk1233://chat")).setPackage(pkg))) return;
                                if (tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("snssdk1233://messages")).setPackage(pkg))) return;
                                if (tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("tiktok://messages")).setPackage(pkg))) return;
                                Intent send = new Intent(Intent.ACTION_SEND);
                                send.setPackage(pkg);
                                send.setType("text/plain");
                                send.putExtra(Intent.EXTRA_TEXT, shareMessage);
                                if (tryStartIntent(send)) return;
                                Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
                                if (launch != null && tryStartIntent(launch)) return;
                            }
                            tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.tiktok.com/messages")));
                            return;
                        }

                        if ("tiktok".equals(key)) {
                            String pkg = firstInstalledPackage("com.zhiliaoapp.musically", "com.ss.android.ugc.trill");
                            if (pkg != null) {
                                Intent send = new Intent(Intent.ACTION_SEND);
                                send.setPackage(pkg);
                                if (mediaUri != null) {
                                    send.setType("image/*");
                                    send.putExtra(Intent.EXTRA_STREAM, mediaUri);
                                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                } else {
                                    send.setType("text/plain");
                                }
                                send.putExtra(Intent.EXTRA_TEXT, shareMessage);
                                if (tryStartIntent(send)) return;
                                if (tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("snssdk1233://feed")).setPackage(pkg))) return;
                                Intent launch = getPackageManager().getLaunchIntentForPackage(pkg);
                                if (launch != null && tryStartIntent(launch)) return;
                            }
                            tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.tiktok.com/")));
                            return;
                        }

                        if ("x".equals(key) || "twitter".equals(key)) {
                            String pkg = firstInstalledPackage("com.twitter.android");
                            if (pkg != null) {
                                Intent send = new Intent(Intent.ACTION_SEND);
                                send.setPackage(pkg);
                                send.setType("text/plain");
                                send.putExtra(Intent.EXTRA_TEXT, shareMessage);
                                if (tryStartIntent(send)) return;
                            }
                            tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("https://twitter.com/intent/tweet?text=" + Uri.encode(cleanText) + "&url=" + Uri.encode(cleanUrl))));
                            return;
                        }

                        if ("telegram".equals(key)) {
                            String pkg = firstInstalledPackage("org.telegram.messenger", "org.telegram.plus", "org.thunderdog.challegram");
                            if (pkg != null) {
                                Intent send = new Intent(Intent.ACTION_SEND);
                                send.setPackage(pkg);
                                send.setType("text/plain");
                                send.putExtra(Intent.EXTRA_TEXT, shareMessage);
                                if (tryStartIntent(send)) return;
                            }
                            tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/share/url?url=" + Uri.encode(cleanUrl) + "&text=" + Uri.encode(cleanText))));
                            return;
                        }

                        if ("snap".equals(key) || "snapchat".equals(key)) {
                            String pkg = firstInstalledPackage("com.snapchat.android");
                            if (pkg != null) {
                                Intent send = new Intent(Intent.ACTION_SEND);
                                send.setPackage(pkg);
                                send.setType(mediaUri != null ? "image/*" : "text/plain");
                                if (mediaUri != null) {
                                    send.putExtra(Intent.EXTRA_STREAM, mediaUri);
                                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                                }
                                send.putExtra(Intent.EXTRA_TEXT, shareMessage);
                                if (tryStartIntent(send)) return;
                            }
                            tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.snapchat.com/scan?attachmentUrl=" + Uri.encode(cleanUrl))));
                            return;
                        }

                        tryStartIntent(new Intent(Intent.ACTION_VIEW, Uri.parse(cleanUrl)));
                    } catch (Exception e) {
                        Log.e("BanterLoreBridge", "openSocialAppWithMedia error: " + e.getMessage());
                    }
                });
            }).start();
        }

        private final Map<String, String> shareIconDataUrlCache = new HashMap<>();

        private String drawableToBase64Png(android.graphics.drawable.Drawable drawable) {
            if (drawable == null) return "";
            try {
                int size = 96;
                android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888);
                android.graphics.Canvas canvas = new android.graphics.Canvas(bmp);
                drawable.setBounds(0, 0, size, size);
                drawable.draw(canvas);
                java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, baos);
                bmp.recycle();
                return "data:image/png;base64," + android.util.Base64.encodeToString(baos.toByteArray(), android.util.Base64.NO_WRAP);
            } catch (Exception e) {
                return "";
            }
        }

        private String getCachedAppIconDataUrl(PackageManager pm, String pkg) {
            if (pkg == null || pkg.isEmpty()) return "";
            synchronized (shareIconDataUrlCache) {
                String cached = shareIconDataUrlCache.get(pkg);
                if (cached != null) return cached;
            }
            String dataUrl = "";
            try {
                android.graphics.drawable.Drawable icon = pm.getApplicationIcon(pkg);
                dataUrl = drawableToBase64Png(icon);
            } catch (Exception ignored) {}
            synchronized (shareIconDataUrlCache) {
                shareIconDataUrlCache.put(pkg, dataUrl);
            }
            return dataUrl;
        }

        private int getAppSharePriority(String pkg) {
            if (pkg == null) return 999;
            switch (pkg) {
                case "com.whatsapp": return 1;
                case "com.whatsapp.w4b": return 2;
                case "com.facebook.katana": return 3;
                case "com.facebook.lite": return 4;
                case "com.instagram.android": return 5;
                case "com.zhiliaoapp.musically": return 6;
                case "com.ss.android.ugc.trill": return 7;
                case "org.telegram.messenger": return 8;
                case "org.telegram.plus": return 9;
                case "com.twitter.android": return 10;
                case "com.snapchat.android": return 11;
                case "com.facebook.orca": return 12;
                case "com.facebook.mlite": return 13;
                case "com.google.android.apps.messaging": return 14;
                case "com.android.mms": return 15;
                case "com.google.android.gm": return 16;
                default: return 100;
            }
        }

        private int classifyShareTargetOrder(String labelLower, String activityLower) {
            String combined = (labelLower + " " + activityLower).toLowerCase(java.util.Locale.US);
            if (combined.contains("story") || combined.contains("stories") || combined.contains("status")) return 1;
            if (combined.contains("message") || combined.contains("messenger") || combined.contains("direct")
                    || combined.contains("chat") || combined.contains("inbox") || combined.contains("dm")
                    || combined.contains("send")) return 2;
            if (combined.contains("feed") || combined.contains("post") || combined.contains("timeline")
                    || combined.contains("news") || combined.contains("reel") || combined.contains("tweet")
                    || combined.contains("compose") || combined.contains("share")) return 3;
            return 4;
        }

        private String classifyShareTargetCategory(int order) {
            if (order == 1) return "stories";
            if (order == 2) return "messages";
            if (order == 3) return "posts";
            return "other";
        }

        private JSONObject buildShareTargetJson(String id, String label, String subtitle, String category, int order, String pkg, String activityName, String action, String legacyKey) throws Exception {
            JSONObject t = new JSONObject();
            t.put("id", id);
            t.put("label", label);
            t.put("subtitle", subtitle);
            t.put("category", category);
            t.put("order", order);
            t.put("packageName", pkg != null ? pkg : "");
            t.put("activityName", activityName != null ? activityName : "");
            t.put("action", action != null ? action : Intent.ACTION_SEND);
            t.put("legacyKey", legacyKey != null ? legacyKey : "");
            return t;
        }

        @JavascriptInterface
        public String getInstalledShareApps() {
            try {
                PackageManager pm = getPackageManager();
                String myPkg = getPackageName();
                java.util.LinkedHashMap<String, List<android.content.pm.ResolveInfo>> byPkg = new java.util.LinkedHashMap<>();

                String[] mimeTypes = new String[]{"text/plain", "image/*"};
                for (String mime : mimeTypes) {
                    Intent q = new Intent(Intent.ACTION_SEND);
                    q.setType(mime);
                    List<android.content.pm.ResolveInfo> infos = pm.queryIntentActivities(q, PackageManager.MATCH_DEFAULT_ONLY);
                    if (infos == null) continue;
                    for (android.content.pm.ResolveInfo ri : infos) {
                        if (ri == null || ri.activityInfo == null || !ri.activityInfo.exported) continue;
                        String pkg = ri.activityInfo.packageName;
                        if (pkg == null || pkg.isEmpty() || pkg.equals(myPkg)) continue;
                        if (pkg.equals("com.android.bluetooth") || pkg.equals("com.android.nfc")
                                || pkg.equals("com.google.android.gms") || pkg.equals("com.android.printspooler")) continue;
                        List<android.content.pm.ResolveInfo> list = byPkg.get(pkg);
                        if (list == null) {
                            list = new ArrayList<>();
                            byPkg.put(pkg, list);
                        }
                        boolean dup = false;
                        for (android.content.pm.ResolveInfo existing : list) {
                            if (existing.activityInfo != null && existing.activityInfo.name.equals(ri.activityInfo.name)) {
                                dup = true;
                                break;
                            }
                        }
                        if (!dup) list.add(ri);
                    }
                }

                // Ensure major installed social apps are visible even if a device omits them from text/plain
                String[] knownSocialPkgs = new String[]{
                        "com.whatsapp", "com.whatsapp.w4b",
                        "com.facebook.katana", "com.facebook.lite",
                        "com.facebook.orca", "com.facebook.mlite",
                        "com.instagram.android",
                        "com.zhiliaoapp.musically", "com.ss.android.ugc.trill",
                        "org.telegram.messenger", "com.twitter.android", "com.snapchat.android"
                };
                for (String kp : knownSocialPkgs) {
                    if (!byPkg.containsKey(kp) && firstInstalledPackage(kp) != null) {
                        byPkg.put(kp, new ArrayList<>());
                    }
                }

                boolean hasFacebookMain = byPkg.containsKey("com.facebook.katana") || byPkg.containsKey("com.facebook.lite");
                String messengerPkg = firstInstalledPackage("com.facebook.orca", "com.facebook.mlite");

                List<JSONObject> appObjects = new ArrayList<>();

                for (Map.Entry<String, List<android.content.pm.ResolveInfo>> entry : byPkg.entrySet()) {
                    String pkg = entry.getKey();
                    // If Facebook is installed, group Messenger inside Facebook's "Messages" share area instead of splitting Facebook into separate apps
                    if (hasFacebookMain && ("com.facebook.orca".equals(pkg) || "com.facebook.mlite".equals(pkg))) {
                        continue;
                    }

                    String appLabel = "";
                    try {
                        android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                        CharSequence cs = pm.getApplicationLabel(ai);
                        if (cs != null) appLabel = cs.toString().trim();
                    } catch (Exception ignored) {}
                    if (appLabel.isEmpty()) continue;

                    String iconDataUrl = getCachedAppIconDataUrl(pm, pkg);
                    List<JSONObject> targets = new ArrayList<>();

                    if ("com.facebook.katana".equals(pkg) || "com.facebook.lite".equals(pkg)) {
                        targets.add(buildShareTargetJson("fb-story", "Stories", "Share to your Facebook Story", "stories", 1, pkg, "", "com.facebook.stories.ADD_TO_STORY", "fb-story"));
                        if (messengerPkg != null) {
                            targets.add(buildShareTargetJson("fb-msg", "Messages", "Send via Facebook Messenger", "messages", 2, messengerPkg, "", Intent.ACTION_SEND, "fb-msg"));
                        } else {
                            targets.add(buildShareTargetJson("fb-msg", "Messages", "Send in Facebook Messages", "messages", 2, pkg, "", Intent.ACTION_SEND, "fb-msg"));
                        }
                        targets.add(buildShareTargetJson("fb-feed", "Posts", "Share as a Facebook Post", "posts", 3, pkg, "", Intent.ACTION_SEND, "fb-feed"));
                    } else if ("com.instagram.android".equals(pkg)) {
                        targets.add(buildShareTargetJson("ig-story", "Stories", "Share to your Instagram Story", "stories", 1, pkg, "", "com.instagram.share.ADD_TO_STORY", "ig-story"));
                        targets.add(buildShareTargetJson("ig-dm", "Messages", "Send in Instagram Messages", "messages", 2, pkg, "", Intent.ACTION_SEND, "ig-dm"));
                        targets.add(buildShareTargetJson("ig-feed", "Posts", "Share as an Instagram Post", "posts", 3, pkg, "", "com.instagram.share.ADD_TO_FEED", "ig-feed"));
                    } else if ("com.whatsapp".equals(pkg) || "com.whatsapp.w4b".equals(pkg)) {
                        targets.add(buildShareTargetJson("wa-status", "Stories", "Share to WhatsApp Status", "stories", 1, pkg, "", Intent.ACTION_SEND, "wa-status"));
                        targets.add(buildShareTargetJson("whatsapp", "Messages", "Send to a WhatsApp Chat", "messages", 2, pkg, "", Intent.ACTION_SEND, "whatsapp"));
                    } else if ("com.zhiliaoapp.musically".equals(pkg) || "com.ss.android.ugc.trill".equals(pkg)) {
                        targets.add(buildShareTargetJson("tiktok-msg", "Messages", "Send in TikTok Messages", "messages", 2, pkg, "", Intent.ACTION_SEND, "tiktok-msg"));
                        targets.add(buildShareTargetJson("tiktok", "Posts", "Share as a TikTok Post", "posts", 3, pkg, "", Intent.ACTION_SEND, "tiktok"));
                    } else {
                        List<android.content.pm.ResolveInfo> actList = entry.getValue();
                        java.util.LinkedHashMap<String, JSONObject> dedupTargets = new java.util.LinkedHashMap<>();
                        if (actList != null && !actList.isEmpty()) {
                            for (android.content.pm.ResolveInfo ri : actList) {
                                String actName = ri.activityInfo.name;
                                String rawLabel = "";
                                try {
                                    CharSequence rl = ri.loadLabel(pm);
                                    if (rl != null) rawLabel = rl.toString().trim();
                                } catch (Exception ignored) {}
                                if (rawLabel.isEmpty()) rawLabel = appLabel;

                                int order = classifyShareTargetOrder(rawLabel, actName);
                                String cat = classifyShareTargetCategory(order);
                                String displayTargetLabel = rawLabel;
                                String sub = "Share via " + appLabel;
                                if (order == 1) {
                                    displayTargetLabel = "Stories";
                                    sub = "Share to " + appLabel + " Stories";
                                } else if (order == 2) {
                                    displayTargetLabel = "Messages";
                                    sub = "Send via " + appLabel + " Messages";
                                } else if (order == 3) {
                                    displayTargetLabel = "Posts";
                                    sub = "Share as a " + appLabel + " Post";
                                }
                                String dedupKey = order <= 3 ? cat : ("other:" + displayTargetLabel.toLowerCase(java.util.Locale.US));
                                if (!dedupTargets.containsKey(dedupKey)) {
                                    String legacy = "";
                                    if ("org.telegram.messenger".equals(pkg) || "org.telegram.plus".equals(pkg)) legacy = "telegram";
                                    else if ("com.twitter.android".equals(pkg)) legacy = "x";
                                    else if ("com.snapchat.android".equals(pkg)) legacy = "snap";
                                    dedupTargets.put(dedupKey, buildShareTargetJson(
                                            pkg + ":" + dedupKey,
                                            displayTargetLabel,
                                            sub,
                                            cat,
                                            order,
                                            pkg,
                                            actName,
                                            Intent.ACTION_SEND,
                                            legacy
                                    ));
                                }
                            }
                        } else {
                            String legacy = "";
                            if ("org.telegram.messenger".equals(pkg) || "org.telegram.plus".equals(pkg)) legacy = "telegram";
                            else if ("com.twitter.android".equals(pkg)) legacy = "x";
                            else if ("com.snapchat.android".equals(pkg)) legacy = "snap";
                            else if ("com.facebook.orca".equals(pkg) || "com.facebook.mlite".equals(pkg)) legacy = "fb-msg";
                            dedupTargets.put("default", buildShareTargetJson(pkg + ":default", appLabel, "Share via " + appLabel, "messages", 2, pkg, "", Intent.ACTION_SEND, legacy));
                        }
                        targets.addAll(dedupTargets.values());
                    }

                    targets.sort((a, b) -> Integer.compare(a.optInt("order", 9), b.optInt("order", 9)));

                    JSONArray targetsArr = new JSONArray();
                    for (JSONObject t : targets) targetsArr.put(t);

                    JSONObject appObj = new JSONObject();
                    appObj.put("packageName", pkg);
                    appObj.put("name", appLabel);
                    appObj.put("icon", iconDataUrl);
                    appObj.put("priority", getAppSharePriority(pkg));
                    appObj.put("targets", targetsArr);
                    appObjects.add(appObj);
                }

                appObjects.sort((a, b) -> {
                    int pa = a.optInt("priority", 999);
                    int pb = b.optInt("priority", 999);
                    if (pa != pb) return Integer.compare(pa, pb);
                    return a.optString("name", "").compareToIgnoreCase(b.optString("name", ""));
                });

                JSONArray result = new JSONArray();
                int limit = Math.min(appObjects.size(), 24);
                for (int i = 0; i < limit; i++) {
                    result.put(appObjects.get(i));
                }
                return result.toString();
            } catch (Exception e) {
                Log.w("BanterLoreBridge", "getInstalledShareApps error: " + e.getMessage());
                return "[]";
            }
        }

        @JavascriptInterface
        public void shareToInstalledApp(String packageName, String activityName, String action, String legacyKey, String text, String url, String mediaDataUrl) {
            final String cleanLegacy = legacyKey != null ? legacyKey.trim().toLowerCase(java.util.Locale.US) : "";
            final String cleanPkg = packageName != null ? packageName.trim() : "";
            final String cleanAct = activityName != null ? activityName.trim() : "";
            final String cleanAction = (action != null && !action.trim().isEmpty()) ? action.trim() : Intent.ACTION_SEND;
            final String cleanText = text != null ? text.trim() : "";
            final String rawUrl = (url != null && !url.trim().isEmpty()) ? url.trim() : "https://banterlore.app";
            final String cleanUrl = com.banterlore.app.utils.ExternalShareAttributionManager.appendRefParam(rawUrl, MainActivity.this);
            final String shareMessage = cleanText.isEmpty() ? cleanUrl : (cleanText + "\n" + cleanUrl);

            // For curated social targets with specialized story/DM/feed handlers, use openSocialAppWithMedia
            if (!cleanLegacy.isEmpty() && cleanAct.isEmpty()) {
                openSocialAppWithMedia(cleanLegacy, cleanText, cleanUrl, mediaDataUrl);
                return;
            }

            new Thread(() -> {
                final Uri mediaUri = writeShareMediaDataUrlToCache(mediaDataUrl);
                runOnUiThread(() -> {
                    try {
                        copyTextQuietly(shareMessage);
                        if (!cleanPkg.isEmpty()) {
                            Intent intent = new Intent(cleanAction);
                            if (!cleanAct.isEmpty()) {
                                intent.setComponent(new android.content.ComponentName(cleanPkg, cleanAct));
                            } else {
                                intent.setPackage(cleanPkg);
                            }
                            if (mediaUri != null) {
                                intent.setType("image/*");
                                intent.putExtra(Intent.EXTRA_STREAM, mediaUri);
                                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                            } else {
                                intent.setType("text/plain");
                            }
                            intent.putExtra(Intent.EXTRA_TEXT, shareMessage);
                            if (tryStartIntent(intent)) return;

                            // Fallback to package-level ACTION_SEND if explicit activity rejected the MIME type
                            Intent pkgIntent = new Intent(Intent.ACTION_SEND);
                            pkgIntent.setPackage(cleanPkg);
                            pkgIntent.setType("text/plain");
                            pkgIntent.putExtra(Intent.EXTRA_TEXT, shareMessage);
                            if (tryStartIntent(pkgIntent)) return;
                        }
                        if (!cleanLegacy.isEmpty()) {
                            openSocialAppWithMedia(cleanLegacy, cleanText, cleanUrl, mediaDataUrl);
                            return;
                        }
                        Intent chooser = new Intent(Intent.ACTION_SEND);
                        chooser.setType("text/plain");
                        chooser.putExtra(Intent.EXTRA_TEXT, shareMessage);
                        startActivity(Intent.createChooser(chooser, "Share Banter"));
                    } catch (Exception e) {
                        Log.e("BanterLoreBridge", "shareToInstalledApp error: " + e.getMessage());
                    }
                });
            }).start();
        }

        @JavascriptInterface
        public void clearPendingAuthCallback() {
            pendingAuthCallback = null;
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
        public void showPushNotification(String title, String message, String route, String type, String imageUrl, String targetUserId) {
            runOnUiThread(() -> {
                int id = Math.abs(((title != null ? title : "") + (message != null ? message : "") + System.currentTimeMillis()).hashCode());
                String safeUid = (targetUserId != null && !targetUserId.trim().isEmpty()) ? targetUserId.trim() : NotificationHelper.getCurrentAccountId(MainActivity.this);
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                    pendingPushAfterPerm = () -> NotificationHelper.showNotification(MainActivity.this, title, message, id, route, type, imageUrl, safeUid, null, null, null);
                    // Still save into Alert Center immediately even before user responds to system dialog
                    NotificationHelper.saveNotificationRecord(MainActivity.this, "push_" + id, title, message, route, type, NotificationHelper.CHANNEL_CENTER, imageUrl);
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, NOTIFICATION_PERMISSION_REQUEST);
                    return;
                }
                NotificationHelper.showNotification(MainActivity.this, title, message, id, route, type, imageUrl, safeUid, null, null, null);
            });
        }

        @JavascriptInterface
        public void showPushNotification(String title, String message, String route, String type, String imageUrl) {
            showPushNotification(title, message, route, type, imageUrl, null);
        }

        @JavascriptInterface
        public void showPushNotification(String title, String message, String route) {
            showPushNotification(title, message, route, "center", null, null);
        }

        private final java.util.Map<String, Runnable> scheduledReminderTasks = new java.util.HashMap<>();
        private final android.os.Handler reminderHandler = new android.os.Handler(android.os.Looper.getMainLooper());

        @JavascriptInterface
        public void schedulePushNotification(String reminderId, String title, String message, String route, long delayMs, String imageUrl) {
            if (reminderId == null || reminderId.trim().isEmpty()) return;
            final String key = reminderId.trim();
            final long safeDelay = Math.max(0L, delayMs);
            final String safeRoute = (route != null && !route.trim().isEmpty()) ? route.trim() : "/live";
            final String activeUid = NotificationHelper.getCurrentAccountId(MainActivity.this);
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, NOTIFICATION_PERMISSION_REQUEST);
                }
                // 1. Schedule durable background WorkManager task so reminder fires even if app is closed
                try {
                    androidx.work.Data input = new androidx.work.Data.Builder()
                            .putString(LiveReminderWorker.KEY_REMINDER_ID, key)
                            .putString(LiveReminderWorker.KEY_TITLE, title != null ? title : "Upcoming Livestream Starting")
                            .putString(LiveReminderWorker.KEY_MESSAGE, message != null ? message : "Tap to watch now!")
                            .putString(LiveReminderWorker.KEY_ROUTE, safeRoute)
                            .putString(LiveReminderWorker.KEY_IMAGE_URL, imageUrl != null ? imageUrl : "")
                            .putString(LiveReminderWorker.KEY_USER_ID, activeUid != null ? activeUid : "")
                            .build();
                    androidx.work.OneTimeWorkRequest work = new androidx.work.OneTimeWorkRequest.Builder(LiveReminderWorker.class)
                            .setInitialDelay(safeDelay, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .setInputData(input)
                            .addTag("live_rem_" + key)
                            .build();
                    androidx.work.WorkManager.getInstance(getApplicationContext())
                            .enqueueUniqueWork("live_rem_" + key, androidx.work.ExistingWorkPolicy.REPLACE, work);
                } catch (Exception e) {
                    Log.w("BanterLoreNotif", "WorkManager live reminder fallback: " + e.getMessage());
                }

                // 2. Also schedule exact in-process handler for instant delivery while app is open
                Runnable prev = scheduledReminderTasks.remove(key);
                if (prev != null) reminderHandler.removeCallbacks(prev);
                Runnable task = () -> {
                    scheduledReminderTasks.remove(key);
                    try {
                        String dedupKey = "live_rem_fired_" + key;
                        if (NotificationHelper.wasAlreadyNotified(MainActivity.this, dedupKey)) return;
                        NotificationHelper.markAsNotified(MainActivity.this, dedupKey);
                        int nid = Math.abs(("live_rem_" + key).hashCode());
                        NotificationHelper.showNotification(MainActivity.this, title, message, nid, safeRoute, "live", imageUrl, activeUid, null, null, null);
                    } catch (Exception ignored) {}
                };
                scheduledReminderTasks.put(key, task);
                if (safeDelay <= 0L) {
                    reminderHandler.post(task);
                } else {
                    reminderHandler.postDelayed(task, safeDelay);
                }
            });
        }

        @JavascriptInterface
        public void cancelScheduledPushNotification(String reminderId) {
            if (reminderId == null || reminderId.trim().isEmpty()) return;
            final String key = reminderId.trim();
            runOnUiThread(() -> {
                Runnable prev = scheduledReminderTasks.remove(key);
                if (prev != null) reminderHandler.removeCallbacks(prev);
                try {
                    androidx.work.WorkManager.getInstance(getApplicationContext()).cancelUniqueWork("live_rem_" + key);
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void openNativeFeed() {
            com.banterlore.app.player.NativeAudioManager.pause();
            Intent intent = new Intent(MainActivity.this, com.banterlore.app.feed.NativeFeedActivity.class);
            startActivity(intent);
        }

        @JavascriptInterface
        public void openNativeFeed(String postId) {
            com.banterlore.app.player.NativeAudioManager.pause();
            Intent intent = new Intent(MainActivity.this, com.banterlore.app.feed.NativeFeedActivity.class);
            if (postId != null) intent.putExtra("initial_post_id", postId);
            startActivity(intent);
        }

        @JavascriptInterface
        public void openNativeMessages() {
            runOnUiThread(() -> {
                Intent intent = com.banterlore.app.chat.NativeChatActivity.createInboxIntent(MainActivity.this);
                startActivity(intent);
            });
        }

        @JavascriptInterface
        public void openNativeGroups() {
            openNativeGroups("");
        }

        @JavascriptInterface
        public void openNativeGroups(String subTab) {
            runOnUiThread(() -> {
                com.banterlore.app.chat.GroupSubTab tab =
                        "private".equalsIgnoreCase(subTab != null ? subTab.trim() : "")
                                ? com.banterlore.app.chat.GroupSubTab.PRIVATE
                                : ("mine".equalsIgnoreCase(subTab != null ? subTab.trim() : "")
                                        ? com.banterlore.app.chat.GroupSubTab.MINE
                                        : com.banterlore.app.chat.GroupSubTab.PUBLIC);
                startActivity(com.banterlore.app.chat.NativeChatActivity.createGroupsIntent(
                        MainActivity.this, tab));
            });
        }

        @JavascriptInterface
        public void openNativeGroup(String groupId, String messageId) {
            openNativeGroup(groupId, messageId, "");
        }

        @JavascriptInterface
        public void openNativeGroup(String groupId, String messageId, String inviteCode) {
            if (groupId == null || groupId.trim().isEmpty()) {
                openNativeGroups("");
                return;
            }
            runOnUiThread(() -> startActivity(
                    com.banterlore.app.chat.NativeChatActivity.createGroupThreadIntent(
                            MainActivity.this, groupId.trim(), "", "", "",
                            false, false, false, 1,
                            messageId != null ? messageId.trim() : "",
                            inviteCode != null ? inviteCode.trim() : "")));
        }

        @JavascriptInterface
        public void openNativeGroupInvite(String inviteCode) {
            if (inviteCode == null || inviteCode.trim().isEmpty()) {
                openNativeGroups("");
                return;
            }
            runOnUiThread(() -> startActivity(
                    com.banterlore.app.chat.NativeChatActivity.createGroupInviteIntent(
                            MainActivity.this, inviteCode.trim())));
        }

        @JavascriptInterface
        public void openNativeGroupSettings() {
            runOnUiThread(() -> startActivity(
                    com.banterlore.app.chat.NativeChatActivity.createGroupSettingsIntent(
                            MainActivity.this)));
        }

        @JavascriptInterface
        public void openNativeChat(String partnerId, String partnerName, String partnerAvatar) {
            if (partnerId == null || partnerId.trim().isEmpty()) {
                openNativeMessages();
                return;
            }
            runOnUiThread(() -> {
                Intent intent = com.banterlore.app.chat.NativeChatActivity.createThreadIntent(
                        MainActivity.this,
                        partnerId.trim(),
                        partnerName != null ? partnerName : "",
                        partnerAvatar != null ? partnerAvatar : ""
                );
                startActivity(intent);
            });
        }

        @JavascriptInterface
        public void openNativeSearch() {
            openNativeSearch("");
        }

        @JavascriptInterface
        public void openNativeSearch(String query) {
            runOnUiThread(() -> startActivity(
                    com.banterlore.app.search.NativeSearchActivity.createIntent(
                            MainActivity.this, query != null ? query : ""
                    )
            ));
        }

        @JavascriptInterface
        public void openNativeNotifications() {
            SupabaseClient.init(MainActivity.this);
            final String uid = SupabaseClient.getCurrentUserId();
            runOnUiThread(() -> startActivity(
                    com.banterlore.app.notifications.NativeNotificationsActivity.createIntent(MainActivity.this, null, uid)
            ));
        }

        @JavascriptInterface
        public void openNativeProfile() {
            openNativeProfile("");
        }

        @JavascriptInterface
        public void openNativeProfile(String userIdOrUsername) {
            runOnUiThread(() -> {
                String clean = userIdOrUsername != null ? userIdOrUsername.trim() : "";
                if (clean.isEmpty()) {
                    startActivity(com.banterlore.app.profile.NativeProfileActivity
                            .createOwnIntent(MainActivity.this));
                } else {
                    startActivity(com.banterlore.app.profile.NativeProfileActivity
                            .createUserIntent(MainActivity.this, clean));
                }
            });
        }

        @JavascriptInterface
        public void openNativeSettings() {
            runOnUiThread(() -> executeRouteNavigation("/settings"));
        }

        @JavascriptInterface
        public void openNativeBlockedUsers() {
            runOnUiThread(() -> executeRouteNavigation("/blocked-users?force_web=1"));
        }

        @JavascriptInterface
        public void openNativeTransactions() {
            runOnUiThread(() -> executeRouteNavigation("/transactions?force_web=1"));
        }

        @JavascriptInterface
        public void openNativeDashboard() {
            runOnUiThread(() -> startActivity(
                    com.banterlore.app.dashboard.NativeDashboardActivity.createIntent(MainActivity.this)));
        }

        @JavascriptInterface
        public void openNativeAdmin() {
            runOnUiThread(() -> executeRouteNavigation("/admin"));
        }

        @JavascriptInterface
        public void openNativeAdminCurrency() {
            runOnUiThread(() -> startActivity(
                    com.banterlore.app.admin.NativeAdminActivity.createIntent(
                            MainActivity.this,
                            com.banterlore.app.admin.AdminTab.CURRENCY
                    )
            ));
        }

        @JavascriptInterface
        public void openNativeAdminBadges() {
            openNativeAdminBadgesSection("");
        }

        @JavascriptInterface
        public void openNativeAdminBadgesSection(String section) {
            runOnUiThread(() -> {
                String focus = section == null ? "" : section.trim().toLowerCase(java.util.Locale.US);
                if ("verified".equals(focus) || "monetization".equals(focus)) {
                    getSharedPreferences("banterlore_native_runtime", MODE_PRIVATE)
                            .edit().putString("admin_badges_focus", focus).apply();
                }
                startActivity(
                        com.banterlore.app.admin.NativeAdminActivity.createIntent(
                                MainActivity.this,
                                com.banterlore.app.admin.AdminTab.BADGES
                        )
                );
            });
        }

        @JavascriptInterface
        public void playNativeAudio(String url, String title, String artist, String artworkUrl, String trackId, long clipStartMs, long clipEndMs, boolean loop, boolean muted) {
            if (url == null || url.trim().isEmpty()) return;
            com.banterlore.app.player.NativeAudioManager.play(
                    MainActivity.this,
                    url.trim(),
                    title != null ? title : "",
                    artist != null ? artist : "",
                    artworkUrl != null ? artworkUrl : "",
                    trackId != null ? trackId : "",
                    clipStartMs,
                    clipEndMs,
                    loop,
                    muted
            );
        }

        @JavascriptInterface
        public void pauseNativeAudio() {
            com.banterlore.app.player.NativeAudioManager.pause();
        }

        @JavascriptInterface
        public void resumeNativeAudio() {
            com.banterlore.app.player.NativeAudioManager.resume();
        }

        @JavascriptInterface
        public void seekNativeAudio(long positionMs) {
            com.banterlore.app.player.NativeAudioManager.seekTo(positionMs);
        }

        @JavascriptInterface
        public void setNativeAudioMuted(boolean muted) {
            com.banterlore.app.player.NativeAudioManager.setMuted(muted);
        }

        @JavascriptInterface
        public void stopNativeAudio() {
            com.banterlore.app.player.NativeAudioManager.stop();
        }

        @JavascriptInterface
        public String getNativeAudioState() {
            return com.banterlore.app.player.NativeAudioManager.getStateJson();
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
        public void openNativeMediaPicker(String tab) {
            runOnUiThread(() -> launchNativeMediaPicker(tab, false));
        }

        @JavascriptInterface
        public void openNativeMediaPicker(String tab, boolean appendPhotos) {
            runOnUiThread(() -> launchNativeMediaPicker(tab, appendPhotos));
        }

        @JavascriptInterface
        public void openNativeMediaPickerVideosOnly(String target) {
            runOnUiThread(() -> launchNativeMediaPickerVideosOnly(target));
        }

        @JavascriptInterface
        public void updateUploadProgressNotification(String uploadId, String title, String subtitle, int progress, String route) {
            try {
                NotificationHelper.showUploadProgressNotification(
                        MainActivity.this,
                        uploadId,
                        title,
                        subtitle,
                        progress,
                        route
                );
            } catch (Throwable ignored) {}
        }

        @JavascriptInterface
        public void finishUploadProgressNotification(String uploadId, boolean success, String title, String message, String route) {
            try {
                if (success) {
                    NotificationHelper.showUploadCompleteNotification(
                            MainActivity.this,
                            uploadId,
                            title,
                            message,
                            route
                    );
                } else {
                    NotificationHelper.showUploadFailedNotification(
                            MainActivity.this,
                            uploadId,
                            title,
                            message,
                            route
                    );
                }
            } catch (Throwable ignored) {}
        }

        @JavascriptInterface
        public void cancelUploadProgressNotification(String uploadId) {
            try {
                NotificationHelper.cancelUploadNotification(MainActivity.this, uploadId);
            } catch (Throwable ignored) {}
        }

        @JavascriptInterface
        public void prepareNativeVideoForUpload(String callbackId, String captureUrlOrStagedKey) {
            final String cbId = callbackId != null ? callbackId : ("vid_" + System.currentTimeMillis());
            final String inputRef = captureUrlOrStagedKey != null ? captureUrlOrStagedKey : "";
            com.banterlore.app.upload.NativeMediaPipelineHelper.prepareVideoForWebAsync(
                    MainActivity.this,
                    inputRef,
                    cbId,
                    pct -> {
                        runOnUiThread(() -> {
                            if (webView == null) return;
                            webView.evaluateJavascript(
                                    "(function(){try{if(typeof window.__banterLoreOnVideoPrepareProgress==='function'){window.__banterLoreOnVideoPrepareProgress(" + JSONObject.quote(cbId) + "," + pct + ");}}catch(e){}})()",
                                    null
                            );
                        });
                        return kotlin.Unit.INSTANCE;
                    },
                    resultJson -> {
                        final String quotedJson = JSONObject.quote(resultJson != null ? resultJson : "{}");
                        runOnUiThread(() -> {
                            if (webView == null) return;
                            webView.evaluateJavascript(
                                    "(function(){try{var r=JSON.parse(" + quotedJson + ");if(typeof window.__banterLoreOnVideoPrepared==='function'){window.__banterLoreOnVideoPrepared(" + JSONObject.quote(cbId) + ",r);}}catch(e){}})()",
                                    null
                            );
                        });
                        return kotlin.Unit.INSTANCE;
                    }
            );
        }

        @JavascriptInterface
        public void uploadNativeFileToR2(
                String callbackId,
                String bucket,
                String path,
                String captureUrlOrStagedKey,
                String contentType,
                String accessToken
        ) {
            final String cbId = callbackId != null ? callbackId : ("r2_" + System.currentTimeMillis());
            final String safeBucket = bucket != null ? bucket : "media-uploads";
            final String safePath = path != null ? path : "";
            final String inputRef = captureUrlOrStagedKey != null ? captureUrlOrStagedKey : "";
            final String safeMime = contentType != null ? contentType : "application/octet-stream";
            com.banterlore.app.upload.NativeMediaPipelineHelper.uploadFileForWebAsync(
                    MainActivity.this,
                    cbId,
                    safeBucket,
                    safePath,
                    inputRef,
                    safeMime,
                    accessToken,
                    pct -> {
                        runOnUiThread(() -> {
                            if (webView == null) return;
                            webView.evaluateJavascript(
                                    "(function(){try{if(typeof window.__banterLoreOnNativeR2Progress==='function'){window.__banterLoreOnNativeR2Progress(" + JSONObject.quote(cbId) + "," + pct + ");}}catch(e){}})()",
                                    null
                            );
                        });
                        return kotlin.Unit.INSTANCE;
                    },
                    resultJson -> {
                        final String quotedJson = JSONObject.quote(resultJson != null ? resultJson : "{}");
                        runOnUiThread(() -> {
                            if (webView == null) return;
                            webView.evaluateJavascript(
                                    "(function(){try{var r=JSON.parse(" + quotedJson + ");if(typeof window.__banterLoreOnNativeR2Done==='function'){window.__banterLoreOnNativeR2Done(" + JSONObject.quote(cbId) + ",r);}}catch(e){}})()",
                                    null
                            );
                        });
                        return kotlin.Unit.INSTANCE;
                    }
            );
        }

        @JavascriptInterface
        public boolean isAgoraLiveSupported() {
            return agoraLiveEngine != null;
        }

        @JavascriptInterface
        public void startNativeLivePreview(String facing) {
            activateNativeLivePreview(facing);
        }

        @JavascriptInterface
        public void agoraStartPreview(String appId, String facing) {
            activateAgoraLocalPreview(appId, facing);
        }

        @JavascriptInterface
        public void agoraJoinChannel(String appId, String token, String channelName, int uid, boolean isBroadcaster, int hostUidHint) {
            if (agoraLiveEngine == null) return;
            final String cleanAppId = (appId != null && !appId.trim().isEmpty()) ? appId.trim() : AgoraLiveEngine.DEFAULT_APP_ID;
            final String cleanToken = token != null ? token.trim() : "";
            final String cleanChannel = channelName != null ? channelName.trim() : "";
            Runnable doJoin = () -> runOnUiThread(() -> {
                if (webView != null) {
                    webView.setBackgroundColor(Color.TRANSPARENT);
                    webView.invalidate();
                }
                if (agoraLiveEngine != null) {
                    agoraLiveEngine.joinPrimaryChannel(cleanAppId, cleanToken, cleanChannel, uid, isBroadcaster, hostUidHint);
                }
            });
            if (isBroadcaster) {
                if (!ensureCameraAndMicPermissions(doJoin)) return;
            }
            doJoin.run();
        }

        @JavascriptInterface
        public void agoraJoinSecondaryChannel(String appId, String token, String channelName, int uid) {
            if (agoraLiveEngine == null) return;
            final String cleanAppId = (appId != null && !appId.trim().isEmpty()) ? appId.trim() : AgoraLiveEngine.DEFAULT_APP_ID;
            agoraLiveEngine.joinSecondaryChannel(cleanAppId, token != null ? token.trim() : "", channelName != null ? channelName.trim() : "", uid);
        }

        @JavascriptInterface
        public void agoraLeaveSecondaryChannel() {
            if (agoraLiveEngine != null) {
                agoraLiveEngine.leaveSecondaryChannel();
            }
        }

        @JavascriptInterface
        public void agoraLeavePrimaryChannel() {
            runOnUiThread(() -> {
                if (agoraLiveEngine != null) {
                    agoraLiveEngine.leavePrimaryChannelOnly();
                }
                if (webView != null) {
                    int bgColor = "dark".equalsIgnoreCase(currentSystemTheme) ? Color.parseColor("#0A0A0A") : Color.WHITE;
                    webView.setBackgroundColor(bgColor);
                    webView.invalidate();
                }
            });
        }

        @JavascriptInterface
        public void agoraSwitchRole(boolean isBroadcaster, String newToken, boolean enableCamera, boolean enableMic) {
            if (agoraLiveEngine == null) return;
            Runnable doSwitch = () -> {
                if (agoraLiveEngine != null) {
                    agoraLiveEngine.switchRole(isBroadcaster, newToken, enableCamera, enableMic);
                }
            };
            if (isBroadcaster && (enableCamera || enableMic)) {
                if (!ensureCameraAndMicPermissions(doSwitch)) return;
            }
            doSwitch.run();
        }

        @JavascriptInterface
        public void agoraRenewToken(String token) {
            if (agoraLiveEngine != null && token != null) {
                agoraLiveEngine.renewPrimaryToken(token.trim());
            }
        }

        @JavascriptInterface
        public void agoraSetSlotRect(String slotId, float leftRatio, float topRatio, float widthRatio, float heightRatio, float cornerRadiusDp) {
            if (agoraLiveEngine != null) {
                agoraLiveEngine.setSlotRect(slotId != null ? slotId : "local", leftRatio, topRatio, widthRatio, heightRatio, cornerRadiusDp, 0, 0);
            }
        }

        @JavascriptInterface
        public void agoraHideSlot(String slotId) {
            if (agoraLiveEngine != null && slotId != null) {
                agoraLiveEngine.hideSlot(slotId);
            }
        }

        @JavascriptInterface
        public void agoraSetRemoteAudioMuted(boolean muted) {
            if (agoraLiveEngine != null) {
                agoraLiveEngine.setRemoteAudioMuted(muted);
            }
        }

        @JavascriptInterface
        public void flipNativeLiveCamera() {
            if (agoraLiveEngine == null) return;
            agoraLiveEngine.flipCamera(nowFront -> {
                String newFacing = nowFront ? "user" : "environment";
                pendingLivePreviewFacing = newFacing;
                runOnUiThread(() -> {
                    if (webView != null) {
                        webView.evaluateJavascript(
                                "(function(){try{if(typeof window.__banterLoreOnNativeLiveFacing==='function'){window.__banterLoreOnNativeLiveFacing(" + JSONObject.quote(newFacing) + ");}}catch(e){}})()",
                                null
                        );
                    }
                });
                return kotlin.Unit.INSTANCE;
            });
        }

        @JavascriptInterface
        public void setNativeLiveAudioMuted(boolean muted) {
            if (agoraLiveEngine != null) {
                agoraLiveEngine.setAudioMuted(muted);
            }
        }

        @JavascriptInterface
        public void setNativeLiveVideoMuted(boolean muted) {
            if (agoraLiveEngine != null) {
                agoraLiveEngine.setVideoMuted(muted);
            }
        }

        @JavascriptInterface
        public void setNativeLiveTorch(boolean enabled) {
            if (agoraLiveEngine != null) {
                agoraLiveEngine.setTorchEnabled(enabled);
            }
        }

        @JavascriptInterface
        public void setNativeLiveZoomPreset(int preset) {
            // Agora handles auto-framing cleanly across front & rear lenses
        }

        @JavascriptInterface
        public void setNativeLiveFrontClarity(boolean enabled) {
            if (agoraLiveEngine != null) {
                agoraLiveEngine.setFrontClarityEnabled(enabled);
            }
        }

        @JavascriptInterface
        public void setNativeLiveViewport(boolean minimized, float topHeightRatio) {
            runOnUiThread(() -> applyNativeLiveRendererViewport(minimized, topHeightRatio));
        }

        @JavascriptInterface
        public void setNativeLiveViewportRect(float leftRatio, float topRatio, float widthRatio, float heightRatio, int minDpHeight, int maxDpHeight) {
            runOnUiThread(() -> applyNativeLiveRendererRect(leftRatio, topRatio, widthRatio, heightRatio, minDpHeight, maxDpHeight, 0f));
        }

        @JavascriptInterface
        public void setNativeLiveBox(float leftRatio, float topRatio, float widthRatio, float heightRatio, float cornerRadiusDp) {
            runOnUiThread(() -> applyNativeLiveRendererRect(leftRatio, topRatio, widthRatio, heightRatio, 0, 0, cornerRadiusDp));
        }

        @JavascriptInterface
        public void captureNativeLiveSnapshot(String callbackId) {
            final String cbId = callbackId != null ? callbackId : "";
            if (agoraLiveEngine == null) {
                runOnUiThread(() -> {
                    if (webView == null) return;
                    webView.evaluateJavascript(
                            "(function(){try{if(typeof window.__banterLoreOnNativeLiveSnapshot==='function'){window.__banterLoreOnNativeLiveSnapshot(" + JSONObject.quote(cbId) + ",null,0,0);}}catch(e){}})()",
                            null
                    );
                });
                return;
            }
            agoraLiveEngine.captureLocalSnapshot((dataUri, width, height) -> {
                runOnUiThread(() -> {
                    if (webView == null) return;
                    String uriArg = dataUri != null ? JSONObject.quote(dataUri) : "null";
                    webView.evaluateJavascript(
                            "(function(){try{if(typeof window.__banterLoreOnNativeLiveSnapshot==='function'){window.__banterLoreOnNativeLiveSnapshot(" + JSONObject.quote(cbId) + "," + uriArg + "," + width + "," + height + ");}}catch(e){}})()",
                            null
                    );
                });
                return kotlin.Unit.INSTANCE;
            });
        }

        @JavascriptInterface
        public void startNativeLiveWhip(String streamId, String hostUserId, String primaryWhipUrl, String fallbackWhipUrl) {
            // Superseded by Agora RTC (agoraJoinChannel)
        }

        @JavascriptInterface
        public void handleNativeLiveP2PSignal(String eventName, String payloadJson) {
            // Superseded by Agora RTC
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
            if (userId == null || userId.trim().isEmpty()) return;
            SharedPreferences prefs = getSharedPreferences("banterlore_native_runtime", Context.MODE_PRIVATE);
            boolean completed = prefs.getBoolean("onboarding_completed_" + userId.trim(), false);
            if (completed) return;
            startOnboarding(userId.trim());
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
            if (userId == null || userId.trim().isEmpty() || accessToken == null || accessToken.trim().isEmpty()) {
                return;
            }
            SupabaseClient.init(MainActivity.this);
            String previousUid = SupabaseClient.getCurrentUserId();
            SupabaseClient.persistSession(MainActivity.this, userId, accessToken, displayName, username);
            NotificationHelper.setCurrentAccountInfo(MainActivity.this, userId, email, username);
            BanterLoreMessagingService.syncStoredTokenAsync(MainActivity.this);
            com.banterlore.app.feed.FeedRotationManager.pullCloudSeenAsync(MainActivity.this, true);
            // Do not rely on the web layer also calling onAccountSwitched:
            // a changed account resets the feed here, verified against the
            // persisted id + token subject before entering it.
            if (previousUid != null && !previousUid.trim().isEmpty()
                    && !previousUid.equals(userId)) {
                clearAllPerAccountCachesInternal();
                handleAccountSwitchedVerified(userId, 0);
            }
        }

        @JavascriptInterface
        public void setUserSessionWithRefresh(String userId, String accessToken, String refreshToken, String email, String username, String displayName) {
            if (userId == null || userId.trim().isEmpty() || accessToken == null || accessToken.trim().isEmpty()) {
                return;
            }
            SupabaseClient.init(MainActivity.this);
            String previousUid = SupabaseClient.getCurrentUserId();
            SupabaseClient.persistSession(MainActivity.this, userId, accessToken, displayName, username, refreshToken);
            NotificationHelper.setCurrentAccountInfo(MainActivity.this, userId, email, username);
            BanterLoreMessagingService.syncStoredTokenAsync(MainActivity.this);
            com.banterlore.app.feed.FeedRotationManager.pullCloudSeenAsync(MainActivity.this, true);
            if (previousUid != null && !previousUid.trim().isEmpty()
                    && !previousUid.equals(userId)) {
                clearAllPerAccountCachesInternal();
                handleAccountSwitchedVerified(userId, 0);
            }
        }

        @JavascriptInterface
        public void clearUserSession() {
            // Do not wipe pendingAuthCallback here to prevent race conditions during OAuth return
            SupabaseClient.clearSession(MainActivity.this);
            NotificationHelper.setCurrentAccountInfo(MainActivity.this, "", "", "");
            // Logout is an account change too: no previous-account feed,
            // pool or seen state may leak into the next session.
            clearAllPerAccountCachesInternal();
            try {
                com.banterlore.app.feed.SupabaseFeedRepository.invalidateCachedPool();
                com.banterlore.app.feed.FeedRotationManager.init(MainActivity.this);
            } catch (Exception ignored) {}
            runOnUiThread(MainActivity.this::dispatchFreshFeedReloadToWeb);
        }

        @JavascriptInterface
        public String getPersistedAuthItem(String key) {
            return SupabaseClient.getWebAuthBlob(MainActivity.this, key != null ? key : "");
        }

        @JavascriptInterface
        public void setPersistedAuthItem(String key, String value) {
            if (key == null || key.trim().isEmpty() || value == null || value.trim().isEmpty()) return;
            SupabaseClient.saveWebAuthBlob(MainActivity.this, key, value);
        }

        @JavascriptInterface
        public void removePersistedAuthItem(String key, boolean isExplicit) {
            SupabaseClient.removeWebAuthBlob(MainActivity.this, key != null ? key : "", isExplicit);
            if (isExplicit) {
                NotificationHelper.setCurrentAccountInfo(MainActivity.this, "", "", "");
            }
        }

        @JavascriptInterface
        public String getNativeSessionJson() {
            return SupabaseClient.getNativeSessionJson(MainActivity.this);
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
                // Privacy gate: never hand the address book to the WebView
                // unless the active account gave in-app contact-sync consent
                // AND the OS READ_CONTACTS permission is granted (same rule
                // ContactRecommendationManager.shouldScanContacts enforces).
                com.banterlore.app.recommendations.ContactRecommendationManager mgr =
                        com.banterlore.app.recommendations.ContactRecommendationManager.INSTANCE;
                String uid = SupabaseClient.getCurrentUserId();
                if (uid == null || uid.trim().isEmpty()) {
                    uid = NotificationHelper.getCurrentAccountId(MainActivity.this);
                }
                if (!mgr.shouldScanContacts(
                        mgr.hasContactsPermission(MainActivity.this),
                        mgr.getContactSyncConsent(MainActivity.this, uid))) {
                    return "[]";
                }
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
                // Bounded at the bridge as well as in the cache: at most
                // the next 2 videos x 2 MB, whatever the web layer asks.
                if (urls.size() > com.banterlore.app.feed.FeedSessionPolicy.MAX_PRELOAD_AHEAD) {
                    urls = new java.util.ArrayList<>(urls.subList(
                            0, com.banterlore.app.feed.FeedSessionPolicy.MAX_PRELOAD_AHEAD));
                }
                long bytes = bytesToPrecache > 0
                        ? Math.min(bytesToPrecache, com.banterlore.app.cache.BanterLoreMediaCache.DEFAULT_PRECACHE_BYTES)
                        : com.banterlore.app.cache.BanterLoreMediaCache.DEFAULT_PRECACHE_BYTES;
                // Run immediately on IO coroutines (zero WorkManager scheduling latency!)
                com.banterlore.app.cache.BanterLoreMediaCache.INSTANCE.preCacheMedia(MainActivity.this, urls, bytes);
            } catch (Exception e) {
                android.util.Log.e("BanterLoreBridge", "preCacheMedia error: " + e.getMessage());
            }
        }

        @JavascriptInterface
        public void preCacheImages(String urlsJson) {
            try {
                if (urlsJson == null || urlsJson.isEmpty()) return;
                org.json.JSONArray array = new org.json.JSONArray(urlsJson);
                java.util.List<String> urls = new java.util.ArrayList<>();
                for (int i = 0; i < array.length(); i++) {
                    String u = array.optString(i, "");
                    if (!u.isEmpty()) urls.add(u);
                }
                if (!urls.isEmpty()) {
                    com.banterlore.app.cache.BanterLoreWebMediaProxy.preCacheImages(MainActivity.this, urls);
                }
            } catch (Exception e) {
                android.util.Log.e("BanterLoreBridge", "preCacheImages error: " + e.getMessage());
            }
        }

        @JavascriptInterface
        public void preCacheNextPost(String url) {
            if (url != null && !url.isEmpty()) {
                java.util.List<String> list = java.util.Collections.singletonList(url);
                com.banterlore.app.cache.BanterLoreMediaCache.INSTANCE.preCacheMedia(
                        MainActivity.this,
                        list,
                        com.banterlore.app.cache.BanterLoreMediaCache.DEFAULT_PRECACHE_BYTES
                );
            }
        }

        @JavascriptInterface
        public void prioritizeMediaUrl(String url) {
            if (url != null && !url.trim().isEmpty()) {
                com.banterlore.app.cache.BanterLoreMediaCache.INSTANCE.prioritizeActiveUrl(
                        MainActivity.this,
                        url.trim()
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
            com.banterlore.app.cache.BanterLoreWebMediaProxy.clearImageCache(MainActivity.this);
            com.banterlore.app.work.CacheCleanupWorker.clearAllAppMediaCaches(MainActivity.this);
        }

        @JavascriptInterface
        public void registerUploadedMediaAlias(String remoteUrl, String localCaptureUrl) {
            if (remoteUrl == null || remoteUrl.trim().isEmpty() || localCaptureUrl == null || localCaptureUrl.trim().isEmpty()) {
                return;
            }
            try {
                int idx = localCaptureUrl.indexOf("/__native_capture__/");
                String fname = idx >= 0
                        ? Uri.decode(localCaptureUrl.substring(idx + "/__native_capture__/".length()))
                        : localCaptureUrl.trim();
                int qIdx = fname.indexOf('?');
                if (qIdx >= 0) fname = fname.substring(0, qIdx);
                while (fname.startsWith("/")) fname = fname.substring(1);
                if (fname.isEmpty()) return;

                File capturesDir = new File(getCacheDir(), "native_captures").getCanonicalFile();
                File srcFile = new File(capturesDir, fname).getCanonicalFile();
                if (!srcFile.getCanonicalPath().startsWith(capturesDir.getCanonicalPath() + File.separator) || !srcFile.isFile()) {
                    return;
                }

                File dstFile = getUploadedMediaCacheTarget(MainActivity.this, remoteUrl.trim(), srcFile.getName());
                if (dstFile == null) return;
                dstFile.getParentFile().mkdirs();
                try (FileInputStream fis = new FileInputStream(srcFile);
                     FileOutputStream fos = new FileOutputStream(dstFile)) {
                    byte[] buf = new byte[32768];
                    int r;
                    while ((r = fis.read(buf)) > 0) {
                        fos.write(buf, 0, r);
                    }
                }
                com.banterlore.app.cache.BanterLoreWebMediaProxy.warmUploadedImageFromFile(MainActivity.this, remoteUrl.trim(), dstFile);
            } catch (Exception e) {
                Log.w("BanterLoreCache", "registerUploadedMediaAlias notice: " + e.getMessage());
            }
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
                String contentDeclarationJson,
                String soundId,
                long trimStartMs,
                long trimEndMs,
                double clipStart,
                double clipEnd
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
                    contentDeclarationJson != null ? contentDeclarationJson : "",
                    soundId,
                    trimStartMs,
                    trimEndMs,
                    clipStart,
                    clipEnd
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
        public void deleteStoredPushNotification(String id) {
            NotificationHelper.deleteStoredNotification(MainActivity.this, id);
        }

        @JavascriptInterface
        public void setNotificationMutesJson(String mutesJson) {
            NotificationHelper.setNotificationMutesJson(MainActivity.this, mutesJson);
        }

        @JavascriptInterface
        public String getNotificationMutesJson() {
            return NotificationHelper.getNotificationMutesJson(MainActivity.this);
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
        public boolean isOnboardingCompleted(String userId) {
            return com.banterlore.app.recommendations.ContactRecommendationManager.INSTANCE.isOnboardingCompleted(MainActivity.this, userId);
        }

        @JavascriptInterface
        public void markOnboardingCompleted(String userId) {
            com.banterlore.app.recommendations.ContactRecommendationManager.INSTANCE.markOnboardingCompleted(MainActivity.this, userId);
        }

        @JavascriptInterface
        public boolean hasCompletedContactSyncForAccount(String userId) {
            return com.banterlore.app.recommendations.ContactRecommendationManager.INSTANCE.hasCompletedForAccount(MainActivity.this, userId);
        }

        @JavascriptInterface
        public void markContactSyncCompletedForAccount(String userId) {
            com.banterlore.app.recommendations.ContactRecommendationManager.INSTANCE.markCompletedForAccount(MainActivity.this, userId);
        }

        @JavascriptInterface
        public String getContactSyncConsent(String userId) {
            return com.banterlore.app.recommendations.ContactRecommendationManager.INSTANCE.getContactSyncConsent(MainActivity.this, userId);
        }

        @JavascriptInterface
        public void setContactSyncConsent(String userId, String state) {
            com.banterlore.app.recommendations.ContactRecommendationManager mgr = com.banterlore.app.recommendations.ContactRecommendationManager.INSTANCE;
            mgr.setContactSyncConsent(MainActivity.this, userId, state != null ? state : "prompt");
            if ("granted".equalsIgnoreCase(state)) {
                mgr.registerContactsObserver(MainActivity.this);
                com.banterlore.app.work.WorkUploadScheduler.scheduleContactUriTrigger(MainActivity.this);
                mgr.scanAndRecommend(MainActivity.this);
            } else {
                mgr.unregisterContactsObserver();
                com.banterlore.app.work.WorkUploadScheduler.cancelContactWatchWork(MainActivity.this);
            }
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
        public String getFcmToken() {
            String t = BanterLoreMessagingService.getStoredToken(MainActivity.this);
            return t != null ? t : "";
        }

        @JavascriptInterface
        public String getHashedDeviceId() {
            return InstallReferrerHelper.getHashedDeviceId(MainActivity.this);
        }

        @JavascriptInterface
        public void recordSilentInviteInstall(String ref) {
            InstallReferrerHelper.recordSilentInviteInstall(MainActivity.this, ref);
        }

        @JavascriptInterface
        public void setCurrentAccountInfo(String userId, String email, String handle) {
            NotificationHelper.setCurrentAccountInfo(MainActivity.this, userId, email, handle);
            if (userId != null && !userId.trim().isEmpty()) {
                BanterLoreMessagingService.syncStoredTokenAsync(MainActivity.this);
                InstallReferrerHelper.linkDeviceHashToUserAsync(MainActivity.this);
                com.banterlore.app.feed.FeedRotationManager.pullCloudSeenAsync(MainActivity.this, true);
                com.banterlore.app.utils.ExternalShareAttributionManager.retryPendingIfAuthenticatedAsync(MainActivity.this);
            }
        }

        @JavascriptInterface
        public void clearPendingNotificationTarget() {
            MainActivity.this.pendingNotificationRoute = null;
            MainActivity.this.pendingNotificationTargetUserId = null;
            MainActivity.this.pendingNotificationTargetEmail = null;
            MainActivity.this.pendingNotificationTargetHandle = null;
            MainActivity.this.pendingNotificationTargetDisplayName = null;
        }

        @JavascriptInterface
        public void markActiveChatPartner(String partnerId) {
            NotificationHelper.setActiveChatPartner(MainActivity.this, partnerId);
        }

        @JavascriptInterface
        public void clearDmNotifications(String partnerId) {
            if (partnerId == null || partnerId.trim().isEmpty()) return;
            NotificationHelper.markDmPartnerRepliedNow(MainActivity.this, partnerId);
            NotificationHelper.clearDmNotificationHistory(MainActivity.this, partnerId);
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

        private void clearAllPerAccountCachesInternal() {
            lastSyncedNativeRotationMs = 0L;
            try {
                com.banterlore.app.chat.ChatLocalStore.clearAllInMemoryCaches();
            } catch (Exception ignored) {}
            try {
                com.banterlore.app.recommendations.ContactRecommendationManager.INSTANCE.unregisterContactsObserver();
                com.banterlore.app.work.WorkUploadScheduler.cancelContactWatchWork(MainActivity.this);
            } catch (Exception ignored) {}
            try {
                NotificationHelper.clearTransientAccountState(MainActivity.this);
            } catch (Exception ignored) {}
            try {
                SupabaseClient.clearProfileAndRotationCache(MainActivity.this);
                getSharedPreferences("banterlore_native_alerts_v2", MODE_PRIVATE)
                        .edit()
                        .remove("last_alerts_unread_count")
                        .commit();
                getSharedPreferences("banterlore_native_chats_v2", MODE_PRIVATE)
                        .edit()
                        .clear()
                        .commit();
                com.banterlore.app.feed.FeedRotationManager.rotateSessionSeed();
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void onAccountSwitched() {
            onAccountSwitched("");
        }

        /**
         * Preferred switch signal: pass the user id switched TO. Native
         * verifies the persisted id + token subject match it (retrying
         * briefly) before resetting/entering the feed; on mismatch it
         * dispatches banterlore:account-switch-mismatch instead of
         * silently showing the previous account.
         */
        @JavascriptInterface
        public void onAccountSwitched(String expectedUserId) {
            clearAllPerAccountCachesInternal();
            handleAccountSwitchedVerified(expectedUserId, 0);
            runOnUiThread(() -> {
                try {
                    if (webView != null) {
                        webView.clearHistory();
                        webView.clearCache(false);
                        webView.clearFormData();
                    }
                } catch (Exception ignored) {}
                try {
                    android.webkit.CookieManager.getInstance().flush();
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
        public void coldRestartForNewAccount() {
            clearAllPerAccountCachesInternal();
            runOnUiThread(() -> {
                try {
                    if (webView != null) {
                        webView.stopLoading();
                        webView.clearHistory();
                        webView.clearCache(false);
                        webView.clearFormData();
                    }
                } catch (Exception ignored) {}
                try {
                    android.webkit.CookieManager.getInstance().flush();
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
                try {
                    Intent restart = new Intent(MainActivity.this, MainActivity.class);
                    restart.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                    restart.putExtra("fresh_restart", true);
                    startActivity(restart);
                    overridePendingTransition(0, 0);
                    finish();
                } catch (Exception e) {
                    try {
                        if (webView != null) webView.loadUrl("https://appassets.androidplatform.net/assets/web/index.html");
                    } catch (Exception ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void setSystemTheme(String theme) {
            final String resolved = "dark".equalsIgnoreCase(theme) ? "dark" : "light";
            currentSystemTheme = resolved;
            com.banterlore.app.utils.BanterThemePrefs.setTheme(MainActivity.this, resolved);
            runOnUiThread(() -> {
                if (splashDismissed && !isFinishing() && !isDestroyed()) {
                    applySystemThemeBars(resolved);
                }
            });
        }

        private void dispatchDownloadResultToWeb(final boolean ok, final String filename, final String error, final long bytes, final String location) {
            runOnUiThread(() -> {
                try {
                    JSONObject detail = new JSONObject();
                    detail.put("ok", ok);
                    detail.put("filename", filename != null ? filename : "");
                    detail.put("error", error != null ? error : "");
                    detail.put("bytes", bytes);
                    detail.put("location", (location != null && !location.isEmpty()) ? location : "Downloads");
                    if (webView != null) {
                        String js = "(function(){try{window.dispatchEvent(new CustomEvent('banterlore:download-result',{detail:" + detail.toString() + "}));}catch(e){}})();";
                        webView.evaluateJavascript(js, null);
                    }
                } catch (Exception ignored) {}
            });
        }

        private void dispatchDownloadResultToWeb(final boolean ok, final String filename, final String error, final long bytes) {
            dispatchDownloadResultToWeb(ok, filename, error, bytes, "Downloads");
        }

        private String sanitizeDownloadFilename(String rawName) {
            String fallback = "banterlore_" + System.currentTimeMillis() + ".mp4";
            if (rawName == null || rawName.trim().isEmpty()) return fallback;
            String cleaned = rawName.trim()
                    .replace("/", "_")
                    .replace("\\", "_")
                    .replaceAll("[^a-zA-Z0-9._-]", "_")
                    .replaceAll("\\.{2,}", "_")
                    .replaceAll("^[._-]+", "");
            if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
                return fallback;
            }
            if (cleaned.length() > 96) {
                int dot = cleaned.lastIndexOf('.');
                if (dot > 0 && cleaned.length() - dot <= 8) {
                    String ext = cleaned.substring(dot);
                    cleaned = cleaned.substring(0, Math.min(84, dot)) + ext;
                } else {
                    cleaned = cleaned.substring(0, 96);
                }
            }
            return cleaned;
        }

        private String inferDownloadMime(String contentTypeHeader, String cleanName, String urlLower) {
            if (contentTypeHeader != null) {
                String ct = contentTypeHeader.split(";")[0].trim().toLowerCase(java.util.Locale.US);
                if (ct.startsWith("video/") || ct.startsWith("image/") || ct.startsWith("audio/")) {
                    return ct;
                }
            }
            String check = (cleanName + " " + urlLower).toLowerCase(java.util.Locale.US);
            if (check.contains(".mp4")) return "video/mp4";
            if (check.contains(".webm")) return "video/webm";
            if (check.contains(".mov")) return "video/quicktime";
            if (check.contains(".mp3")) return "audio/mpeg";
            if (check.contains(".m4a")) return "audio/mp4";
            if (check.contains(".wav")) return "audio/wav";
            if (check.contains(".png")) return "image/png";
            if (check.contains(".webp")) return "image/webp";
            if (check.contains(".gif")) return "image/gif";
            if (check.contains(".jpg") || check.contains(".jpeg")) return "image/jpeg";
            return "application/octet-stream";
        }

        private String ensureDownloadExtension(String cleanName, String mime, String urlLower) {
            String base = cleanName;
            int dot = base.lastIndexOf('.');
            String ext = dot > 0 ? base.substring(dot).toLowerCase(java.util.Locale.US) : "";
            boolean badExt = ext.isEmpty() || ext.equals(".bin") || ext.equals(".m3u8") || ext.length() > 6;
            if (!badExt) return base;
            if (dot > 0 && badExt) base = base.substring(0, dot);
            if (base.isEmpty()) base = "banterlore_" + System.currentTimeMillis();
            if ("video/mp4".equals(mime) || urlLower.contains(".mp4")) return base + ".mp4";
            if ("video/webm".equals(mime) || urlLower.contains(".webm")) return base + ".webm";
            if ("video/quicktime".equals(mime) || urlLower.contains(".mov")) return base + ".mov";
            if ("audio/mpeg".equals(mime) || urlLower.contains(".mp3")) return base + ".mp3";
            if ("audio/mp4".equals(mime) || urlLower.contains(".m4a")) return base + ".m4a";
            if ("image/png".equals(mime) || urlLower.contains(".png")) return base + ".png";
            if ("image/webp".equals(mime) || urlLower.contains(".webp")) return base + ".webp";
            if ("image/gif".equals(mime) || urlLower.contains(".gif")) return base + ".gif";
            if ("image/jpeg".equals(mime) || urlLower.contains(".jpg") || urlLower.contains(".jpeg")) return base + ".jpg";
            return base + ".mp4";
        }

        private final class DownloadTarget {
            Uri mediaUri;
            File file;
            java.io.OutputStream outputStream;
            String locationLabel;
            String finalName;
            boolean usedPendingFlag;
        }

        private DownloadTarget tryOpenMediaStoreTarget(Uri collection, String finalName, String mime, String relativePath, String locationLabel) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null;
            Uri inserted = null;
            try {
                android.content.ContentValues values = new android.content.ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, finalName);
                values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                if (relativePath != null && !relativePath.isEmpty()) {
                    values.put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath);
                }
                values.put(MediaStore.MediaColumns.IS_PENDING, 1);
                inserted = getContentResolver().insert(collection, values);
                if (inserted == null) return null;
                java.io.OutputStream os = getContentResolver().openOutputStream(inserted, "w");
                if (os == null) {
                    try { getContentResolver().delete(inserted, null, null); } catch (Exception ignored) {}
                    return null;
                }
                DownloadTarget target = new DownloadTarget();
                target.mediaUri = inserted;
                target.outputStream = os;
                target.locationLabel = locationLabel;
                target.finalName = finalName;
                target.usedPendingFlag = true;
                return target;
            } catch (Exception e) {
                Log.w("BanterLoreDownload", "MediaStore attempt failed (" + collection + ", rel=" + relativePath + "): " + e.getMessage());
                if (inserted != null) {
                    try { getContentResolver().delete(inserted, null, null); } catch (Exception ignored) {}
                }
                return null;
            }
        }

        private DownloadTarget tryOpenFileTarget(File dir, String finalName, String locationLabel) {
            if (dir == null) return null;
            File outFile = null;
            try {
                if (dir.exists()) {
                    if (!dir.isDirectory()) return null;
                } else if (!dir.mkdirs() && !dir.isDirectory()) {
                    return null;
                }
                String resolvedName = finalName;
                outFile = new File(dir, resolvedName);
                if (outFile.exists()) {
                    int dot = resolvedName.lastIndexOf('.');
                    String stem = dot > 0 ? resolvedName.substring(0, dot) : resolvedName;
                    String ext = dot > 0 ? resolvedName.substring(dot) : "";
                    resolvedName = stem + "_" + System.currentTimeMillis() + ext;
                    outFile = new File(dir, resolvedName);
                }
                FileOutputStream fos = new FileOutputStream(outFile);
                DownloadTarget target = new DownloadTarget();
                target.file = outFile;
                target.outputStream = fos;
                target.locationLabel = locationLabel;
                target.finalName = resolvedName;
                return target;
            } catch (Exception e) {
                Log.w("BanterLoreDownload", "File target attempt failed (" + dir + "): " + e.getMessage());
                if (outFile != null && outFile.exists()) {
                    try { outFile.delete(); } catch (Exception ignored) {}
                }
                return null;
            }
        }

        private DownloadTarget openPublicDownloadTarget(String finalName, String mime) throws IOException {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // 1. Primary: directly in phone's public Downloads folder (avoids any BanterLore file-vs-folder ENOTDIR collision)
                DownloadTarget t = tryOpenMediaStoreTarget(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        finalName,
                        mime,
                        Environment.DIRECTORY_DOWNLOADS + "/",
                        "Downloads"
                );
                if (t != null) return t;

                // 2. Fallback: Downloads collection without explicit RELATIVE_PATH (handles OEM MediaProvider quirks)
                t = tryOpenMediaStoreTarget(
                        MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                        finalName,
                        mime,
                        null,
                        "Downloads"
                );
                if (t != null) return t;

                // 3. Fallback: media-type specific public collection (Movies / Pictures / Music)
                if (mime != null && mime.startsWith("video/")) {
                    t = tryOpenMediaStoreTarget(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, finalName, mime, Environment.DIRECTORY_MOVIES + "/", "Movies");
                    if (t != null) return t;
                    t = tryOpenMediaStoreTarget(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, finalName, mime, null, "Movies");
                    if (t != null) return t;
                } else if (mime != null && mime.startsWith("image/")) {
                    t = tryOpenMediaStoreTarget(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, finalName, mime, Environment.DIRECTORY_PICTURES + "/", "Pictures");
                    if (t != null) return t;
                    t = tryOpenMediaStoreTarget(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, finalName, mime, null, "Pictures");
                    if (t != null) return t;
                } else if (mime != null && mime.startsWith("audio/")) {
                    t = tryOpenMediaStoreTarget(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, finalName, mime, Environment.DIRECTORY_MUSIC + "/", "Music");
                    if (t != null) return t;
                    t = tryOpenMediaStoreTarget(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, finalName, mime, null, "Music");
                    if (t != null) return t;
                }

                // 4. Last-resort fallback on Q+: app's external Downloads directory
                t = tryOpenFileTarget(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), finalName, "Downloads");
                if (t != null) return t;

                throw new IOException("Could not create file in phone storage");
            } else {
                File downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                DownloadTarget t = tryOpenFileTarget(downloadsDir, finalName, "Downloads");
                if (t != null) return t;
                t = tryOpenFileTarget(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), finalName, "Downloads");
                if (t != null) return t;
                throw new IOException("Could not create file in phone Downloads");
            }
        }

        private void finalizePublicDownloadTarget(DownloadTarget target, String mime) {
            if (target == null) return;
            if (target.mediaUri != null && target.usedPendingFlag && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    android.content.ContentValues done = new android.content.ContentValues();
                    done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    getContentResolver().update(target.mediaUri, done, null, null);
                } catch (Exception e) {
                    Log.w("BanterLoreDownload", "Clear IS_PENDING note: " + e.getMessage());
                }
            } else if (target.file != null) {
                try {
                    android.media.MediaScannerConnection.scanFile(
                            MainActivity.this,
                            new String[]{target.file.getAbsolutePath()},
                            new String[]{mime},
                            null
                    );
                } catch (Exception ignored) {}
            }
        }

        private void abortDownloadTarget(DownloadTarget target) {
            if (target == null) return;
            if (target.outputStream != null) {
                try { target.outputStream.close(); } catch (Exception ignored) {}
            }
            if (target.mediaUri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try { getContentResolver().delete(target.mediaUri, null, null); } catch (Exception ignored) {}
            }
            if (target.file != null && target.file.exists()) {
                try { target.file.delete(); } catch (Exception ignored) {}
            }
        }

        @JavascriptInterface
        public void downloadMedia(String url, String filename) {
            if (url == null || url.trim().isEmpty()) {
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Nothing to download", Toast.LENGTH_SHORT).show());
                dispatchDownloadResultToWeb(false, "", "Nothing to download", 0L);
                return;
            }
            final String trimmedUrl = url.trim();
            final String baseCleanName = sanitizeDownloadFilename(filename);

            if (trimmedUrl.startsWith("data:")) {
                new Thread(() -> {
                    DownloadTarget target = null;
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
                        if (bytes == null || bytes.length == 0) {
                            throw new IOException("Empty file data");
                        }
                        String finalName = ensureDownloadExtension(baseCleanName, mime, "");
                        target = openPublicDownloadTarget(finalName, mime);
                        try (java.io.OutputStream os = target.outputStream) {
                            os.write(bytes);
                            os.flush();
                        }
                        target.outputStream = null;
                        finalizePublicDownloadTarget(target, mime);
                        final String savedLoc = target.locationLabel;
                        dispatchDownloadResultToWeb(true, target.finalName, "", bytes.length, savedLoc);
                        runOnUiThread(() -> Toast.makeText(MainActivity.this, "Saved to your phone's " + savedLoc, Toast.LENGTH_SHORT).show());
                    } catch (Exception e) {
                        abortDownloadTarget(target);
                        Log.w("BanterLoreDownload", "Data URI save error: " + e.getMessage());
                        dispatchDownloadResultToWeb(false, baseCleanName, e.getMessage() != null ? e.getMessage() : "Could not save file", 0L);
                        runOnUiThread(() -> Toast.makeText(MainActivity.this, "Download failed", Toast.LENGTH_SHORT).show());
                    }
                }).start();
                return;
            }

            if (!trimmedUrl.startsWith("http://") && !trimmedUrl.startsWith("https://")) {
                dispatchDownloadResultToWeb(false, baseCleanName, "Unsupported download link", 0L);
                runOnUiThread(() -> Toast.makeText(MainActivity.this, "Unsupported download link", Toast.LENGTH_SHORT).show());
                return;
            }

            new Thread(() -> {
                java.net.HttpURLConnection conn = null;
                DownloadTarget target = null;
                String finalName = baseCleanName;
                try {
                    String currentUrl = trimmedUrl;
                    int redirects = 0;
                    while (redirects <= 6) {
                        java.net.URL u = new java.net.URL(currentUrl);
                        conn = (java.net.HttpURLConnection) u.openConnection();
                        conn.setInstanceFollowRedirects(false);
                        conn.setConnectTimeout(20000);
                        conn.setReadTimeout(60000);
                        conn.setRequestMethod("GET");
                        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36");
                        conn.setRequestProperty("Accept", "*/*");
                        conn.connect();
                        int code = conn.getResponseCode();
                        if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                            String loc = conn.getHeaderField("Location");
                            conn.disconnect();
                            if (loc == null || loc.trim().isEmpty()) {
                                throw new IOException("Empty redirect location");
                            }
                            currentUrl = new java.net.URL(u, loc.trim()).toString();
                            redirects++;
                            continue;
                        }
                        if (code < 200 || code >= 300) {
                            throw new IOException("Server returned HTTP " + code);
                        }
                        break;
                    }
                    if (conn == null) throw new IOException("Connection failed");

                    String ctHeader = conn.getContentType();
                    String ctLower = ctHeader != null ? ctHeader.toLowerCase(java.util.Locale.US) : "";
                    if (ctLower.contains("text/html") || ctLower.contains("application/json")) {
                        throw new IOException("Media file unavailable on server");
                    }
                    if (ctLower.contains("mpegurl") || currentUrl.toLowerCase(java.util.Locale.US).contains(".m3u8")) {
                        throw new IOException("Streaming video cannot be saved directly");
                    }

                    String urlLower = currentUrl.toLowerCase(java.util.Locale.US);
                    String mime = inferDownloadMime(ctHeader, baseCleanName, urlLower);
                    finalName = ensureDownloadExtension(baseCleanName, mime, urlLower);

                    target = openPublicDownloadTarget(finalName, mime);
                    finalName = target.finalName;

                    long totalBytes = 0L;
                    byte[] buffer = new byte[16384];
                    try (InputStream is = conn.getInputStream();
                         java.io.OutputStream os = target.outputStream) {
                        int read;
                        while ((read = is.read(buffer)) != -1) {
                            if (read > 0) {
                                os.write(buffer, 0, read);
                                totalBytes += read;
                            }
                        }
                        os.flush();
                    }
                    target.outputStream = null;
                    if (totalBytes <= 0L) {
                        throw new IOException("Downloaded file was empty");
                    }

                    finalizePublicDownloadTarget(target, mime);
                    final String savedLoc = target.locationLabel;
                    dispatchDownloadResultToWeb(true, finalName, "", totalBytes, savedLoc);
                    runOnUiThread(() -> Toast.makeText(MainActivity.this, "Saved to your phone's " + savedLoc, Toast.LENGTH_LONG).show());
                } catch (Exception e) {
                    Log.w("BanterLoreDownload", "Direct download failed: " + e.getMessage());
                    abortDownloadTarget(target);
                    String errMsg = (e.getMessage() != null && !e.getMessage().trim().isEmpty())
                            ? e.getMessage().trim()
                            : "Could not download file";
                    dispatchDownloadResultToWeb(false, finalName, errMsg, 0L);
                    runOnUiThread(() -> Toast.makeText(MainActivity.this, "Download failed: " + errMsg, Toast.LENGTH_LONG).show());
                } finally {
                    if (conn != null) {
                        try { conn.disconnect(); } catch (Exception ignored) {}
                    }
                }
            }).start();
        }

        @JavascriptInterface
        public boolean isNativeLiveScreenSupported() {
            return true;
        }

        @JavascriptInterface
        public void openNativeLiveBroadcast(
                String initialMode,
                String preferredPartnerJson,
                String userId,
                String accessToken,
                String refreshToken,
                String displayName,
                String username
        ) {
            if ((userId != null && !userId.trim().isEmpty()) || (accessToken != null && !accessToken.trim().isEmpty())) {
                SupabaseClient.persistSession(
                        MainActivity.this,
                        userId,
                        accessToken,
                        displayName,
                        username,
                        refreshToken
                );
            }
            runOnUiThread(() -> {
                try {
                    releaseWebViewCameras();
                    deactivateNativeLiveBroadcast();
                    if (webView != null) {
                        webView.evaluateJavascript("(function(){try{window.dispatchEvent(new Event('banterlore-live-opened'));window.dispatchEvent(new Event('banterlore-pause-all'));}catch(e){}})();", null);
                    }
                    isWatchingLiveStream = false;
                    Intent intent = new Intent(MainActivity.this, LiveStreamActivity.class);
                    intent.putExtra(LiveStreamActivity.EXTRA_ROLE, LiveStreamActivity.ROLE_HOST);
                    if (initialMode != null && !initialMode.trim().isEmpty()) {
                        intent.putExtra(LiveStreamActivity.EXTRA_INITIAL_MODE, initialMode.trim());
                    }
                    if (preferredPartnerJson != null && !preferredPartnerJson.trim().isEmpty()) {
                        intent.putExtra(LiveStreamActivity.EXTRA_PARTNER_JSON, preferredPartnerJson);
                    }
                    if (userId != null && !userId.trim().isEmpty()) {
                        intent.putExtra(LiveStreamActivity.EXTRA_USER_ID, userId.trim());
                    }
                    if (accessToken != null && !accessToken.trim().isEmpty()) {
                        intent.putExtra(LiveStreamActivity.EXTRA_ACCESS_TOKEN, accessToken.trim());
                    }
                    if (refreshToken != null && !refreshToken.trim().isEmpty()) {
                        intent.putExtra(LiveStreamActivity.EXTRA_REFRESH_TOKEN, refreshToken.trim());
                    }
                    if (displayName != null && !displayName.trim().isEmpty()) {
                        intent.putExtra(LiveStreamActivity.EXTRA_DISPLAY_NAME, displayName.trim());
                    }
                    if (username != null && !username.trim().isEmpty()) {
                        intent.putExtra(LiveStreamActivity.EXTRA_USERNAME, username.trim());
                    }
                    startActivityForResult(intent, NATIVE_LIVE_ACTIVITY_REQUEST);
                } catch (Exception e) {
                    Log.e("BanterLoreLive", "Failed to open native LiveStreamActivity (host)", e);
                    Toast.makeText(MainActivity.this, "Could not open livestream screen.", Toast.LENGTH_SHORT).show();
                }
            });
        }

        @JavascriptInterface
        public void openNativeLiveViewer(String streamJson) {
            openNativeLiveViewerWithOrigin(streamJson, "");
        }

        @JavascriptInterface
        public void openNativeLiveViewerWithOrigin(String streamJson, String origin) {
            if (streamJson == null || streamJson.trim().isEmpty()) return;
            final String cleanOrigin = origin != null ? origin.trim().toLowerCase(java.util.Locale.ROOT) : "";
            runOnUiThread(() -> {
                try {
                    deactivateNativeLiveBroadcast();
                    pendingLiveReturnOrigin = cleanOrigin;
                    if (webView != null) {
                        webView.evaluateJavascript("(function(){try{window.dispatchEvent(new Event('banterlore-live-opened'));window.dispatchEvent(new Event('banterlore-pause-all'));}catch(e){}})();", null);
                    }
                    isWatchingLiveStream = false;
                    Intent intent = new Intent(MainActivity.this, LiveStreamActivity.class);
                    intent.putExtra(LiveStreamActivity.EXTRA_ROLE, LiveStreamActivity.ROLE_VIEWER);
                    intent.putExtra(LiveStreamActivity.EXTRA_STREAM_JSON, streamJson);
                    startActivityForResult(intent, NATIVE_LIVE_ACTIVITY_REQUEST);
                } catch (Exception e) {
                    Log.e("BanterLoreLive", "Failed to open native LiveStreamActivity (viewer)", e);
                    Toast.makeText(MainActivity.this, "Could not open livestream viewer.", Toast.LENGTH_SHORT).show();
                }
            });
        }

        private void dispatchAiResultToWeb(String requestId, boolean ok, String payloadJson) {
            runOnUiThread(() -> {
                if (webView == null) return;
                try {
                    String safeId = JSONObject.quote(requestId == null ? "" : requestId);
                    String safePayload = JSONObject.quote(payloadJson == null ? "{}" : payloadJson);
                    String js = "(function(){try{if(window.__banterLoreOnNativeAiResult){window.__banterLoreOnNativeAiResult("
                            + safeId + "," + (ok ? "true" : "false") + "," + safePayload + ");}}catch(e){}})();";
                    webView.evaluateJavascript(js, null);
                } catch (Throwable ignored) {}
            });
        }

        private boolean requireAdminAiAccess(String requestId) {
            boolean allowed = false;
            try {
                allowed = new com.banterlore.app.admin.SupabaseAdminRepository(MainActivity.this)
                        .verifyAdminAccessBlocking();
            } catch (Throwable error) {
                Log.w("BanterLoreAI", "Could not verify native admin access", error);
            }
            if (!allowed) {
                dispatchAiResultToWeb(
                        requestId,
                        false,
                        "{\"error\":\"Administrator privileges required.\"}"
                );
            }
            return allowed;
        }

        @JavascriptInterface
        public boolean isNativeAiAvailable() {
            return true;
        }

        @JavascriptInterface
        public void aiModerateContent(String requestId, String mediaUrl, String base64Frame, String caption, String contentType) {
            BanterLoreAiEngine.moderateContentAsync(
                    requestId == null ? "" : requestId,
                    mediaUrl,
                    base64Frame,
                    caption,
                    contentType,
                    (rid, ok, payload) -> {
                        dispatchAiResultToWeb(rid, ok, payload);
                        return kotlin.Unit.INSTANCE;
                    }
            );
        }

        @JavascriptInterface
        public void aiAnalyzeAdminTool(String requestId, String toolName, String summaryJson, String adminQuestion) {
            if (!requireAdminAiAccess(requestId)) return;
            BanterLoreAiEngine.analyzeAdminToolAsync(
                    requestId == null ? "" : requestId,
                    toolName == null ? "Admin Center" : toolName,
                    summaryJson == null ? "{}" : summaryJson,
                    adminQuestion,
                    (rid, ok, payload) -> {
                        dispatchAiResultToWeb(rid, ok, payload);
                        return kotlin.Unit.INSTANCE;
                    }
            );
        }

        @JavascriptInterface
        public void aiAdminChat(String requestId, String historyJson, String userMessage, String liveContextJson) {
            if (!requireAdminAiAccess(requestId)) return;
            BanterLoreAiEngine.adminChatAsync(
                    requestId == null ? "" : requestId,
                    historyJson,
                    userMessage == null ? "" : userMessage,
                    liveContextJson,
                    (rid, ok, payload) -> {
                        dispatchAiResultToWeb(rid, ok, payload);
                        return kotlin.Unit.INSTANCE;
                    }
            );
        }

        @JavascriptInterface
        public String getFeedSessionSeed() {
            com.banterlore.app.feed.FeedRotationManager.init(MainActivity.this);
            return String.valueOf(com.banterlore.app.feed.FeedRotationManager.getSessionSeed());
        }

        @JavascriptInterface
        public String rotateFeedSessionSeed() {
            com.banterlore.app.feed.FeedRotationManager.init(MainActivity.this);
            return String.valueOf(com.banterlore.app.feed.FeedRotationManager.rotateSessionSeed());
        }

        @JavascriptInterface
        public String getSeenItemsJson(String itemType) {
            return com.banterlore.app.feed.FeedRotationManager.getSeenSnapshotJson(MainActivity.this, itemType);
        }

        @JavascriptInterface
        public void markItemSeen(String itemType, String itemId, boolean immediate) {
            com.banterlore.app.feed.FeedRotationManager.markSeen(MainActivity.this, itemType, itemId, immediate);
        }

        @JavascriptInterface
        public void markSeenBatchJson(String json) {
            com.banterlore.app.feed.FeedRotationManager.markSeenBatchJson(MainActivity.this, json);
        }

        @JavascriptInterface
        public void flushSeenItems() {
            com.banterlore.app.feed.FeedRotationManager.flushSyncAsync(MainActivity.this);
        }

        @JavascriptInterface
        public String getLastFirstPostId() {
            return com.banterlore.app.feed.FeedRotationManager.getLastFirstPostId(MainActivity.this);
        }

        @JavascriptInterface
        public void setLastFirstPostId(String itemId) {
            com.banterlore.app.feed.FeedRotationManager.setLastFirstPostId(MainActivity.this, itemId);
        }

        @JavascriptInterface
        public void requestUnreadBadgeSync() {
            syncUnreadBadgesAsync();
        }

        @JavascriptInterface
        public String getWebBundleSignature() {
            return activeWebBundleSignature != null ? activeWebBundleSignature : "";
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
            headers.put("Access-Control-Allow-Origin", "https://appassets.androidplatform.net");
            headers.put("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
            headers.put("Access-Control-Allow-Headers", "*");
            headers.put("Cache-Control", "no-store, no-cache, must-revalidate");
            headers.put("Pragma", "no-cache");
            headers.put("Expires", "0");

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

    /** CORS-free proxy strictly allowlisted to official Apple/iTunes preview audio & artwork CDNs for R2 mirroring. */
    private static final class ItunesMediaProxyHandler implements WebViewAssetLoader.PathHandler {
        private static final int MAX_BYTES = 12 * 1024 * 1024;

        private static boolean isAllowedAppleHost(@Nullable String host) {
            if (host == null || host.isEmpty()) return false;
            String h = host.toLowerCase(java.util.Locale.US);
            return h.equals("audio-ssl.itunes.apple.com")
                    || h.equals("itunes.apple.com")
                    || h.endsWith(".mzstatic.com")
                    || h.equals("mzstatic.com");
        }

        @Override
        public WebResourceResponse handle(String path) {
            Map<String, String> headers = new HashMap<>();
            headers.put("Access-Control-Allow-Origin", "*");
            headers.put("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
            headers.put("Access-Control-Allow-Headers", "*");
            headers.put("Cache-Control", "no-store");

            try {
                String clean = path == null ? "" : path.trim();
                int q = clean.indexOf('?');
                if (q >= 0) clean = clean.substring(0, q);
                while (clean.startsWith("/")) clean = clean.substring(1);
                if (clean.isEmpty()) {
                    return new WebResourceResponse("text/plain", "UTF-8", 400, "Bad Request", headers, new ByteArrayInputStream(new byte[0]));
                }
                byte[] decoded = android.util.Base64.decode(clean, android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP);
                String targetUrl = new String(decoded, StandardCharsets.UTF_8).trim();
                Uri parsed = Uri.parse(targetUrl);
                if (!"https".equalsIgnoreCase(parsed.getScheme()) || !isAllowedAppleHost(parsed.getHost())) {
                    return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", headers, new ByteArrayInputStream(new byte[0]));
                }

                String currentUrl = targetUrl;
                java.net.HttpURLConnection conn = null;
                int status = 0;
                for (int hop = 0; hop < 4; hop++) {
                    Uri hopUri = Uri.parse(currentUrl);
                    if (!"https".equalsIgnoreCase(hopUri.getScheme()) || !isAllowedAppleHost(hopUri.getHost())) {
                        return new WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", headers, new ByteArrayInputStream(new byte[0]));
                    }
                    conn = (java.net.HttpURLConnection) new java.net.URL(currentUrl).openConnection();
                    conn.setInstanceFollowRedirects(false);
                    conn.setConnectTimeout(12000);
                    conn.setReadTimeout(20000);
                    conn.setRequestMethod("GET");
                    conn.setRequestProperty("User-Agent", "BanterLoreAndroid/1.0");
                    status = conn.getResponseCode();
                    if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                        String loc = conn.getHeaderField("Location");
                        conn.disconnect();
                        if (loc == null || loc.trim().isEmpty()) {
                            return new WebResourceResponse("text/plain", "UTF-8", 502, "Bad Redirect", headers, new ByteArrayInputStream(new byte[0]));
                        }
                        currentUrl = new java.net.URL(new java.net.URL(currentUrl), loc.trim()).toString();
                        continue;
                    }
                    break;
                }
                if (conn == null || status < 200 || status >= 300) {
                    if (conn != null) conn.disconnect();
                    return new WebResourceResponse("text/plain", "UTF-8", status > 0 ? status : 502, "Upstream Error", headers, new ByteArrayInputStream(new byte[0]));
                }
                String rawMime = conn.getContentType();
                String mime = "application/octet-stream";
                if (rawMime != null && !rawMime.isEmpty()) {
                    int semi = rawMime.indexOf(';');
                    mime = (semi >= 0 ? rawMime.substring(0, semi) : rawMime).trim();
                } else if (targetUrl.toLowerCase(java.util.Locale.US).contains(".m4a")) {
                    mime = "audio/mp4";
                } else if (targetUrl.toLowerCase(java.util.Locale.US).contains(".jpg") || targetUrl.toLowerCase(java.util.Locale.US).contains(".jpeg")) {
                    mime = "image/jpeg";
                }
                java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
                try (InputStream in = conn.getInputStream()) {
                    byte[] buf = new byte[32768];
                    int read;
                    int total = 0;
                    while ((read = in.read(buf)) > 0) {
                        total += read;
                        if (total > MAX_BYTES) {
                            conn.disconnect();
                            return new WebResourceResponse("text/plain", "UTF-8", 413, "Payload Too Large", headers, new ByteArrayInputStream(new byte[0]));
                        }
                        baos.write(buf, 0, read);
                    }
                } finally {
                    conn.disconnect();
                }
                byte[] bytes = baos.toByteArray();
                headers.put("Content-Length", String.valueOf(bytes.length));
                return new WebResourceResponse(mime, null, 200, "OK", headers, new ByteArrayInputStream(bytes));
            } catch (Exception e) {
                return new WebResourceResponse("text/plain", "UTF-8", 500, "Error", headers, new ByteArrayInputStream(new byte[0]));
            }
        }
    }

    private static String normalizeUploadCacheKey(String remoteUrl) {
        if (remoteUrl == null || remoteUrl.trim().isEmpty()) return null;
        String clean = remoteUrl.trim();
        int q = clean.indexOf('?');
        if (q >= 0) clean = clean.substring(0, q);
        int h = clean.indexOf('#');
        if (h >= 0) clean = clean.substring(0, h);
        int marker = clean.indexOf("/user-posts/");
        String keyPart = marker >= 0 ? clean.substring(marker + "/user-posts/".length()) : clean;
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(keyPart.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 16 && i < digest.length; i++) {
                sb.append(String.format(java.util.Locale.US, "%02x", digest[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(Math.abs(keyPart.hashCode()));
        }
    }

    private static File getUploadedMediaCacheTarget(Context context, String remoteUrl, String sourceFileName) {
        String key = normalizeUploadCacheKey(remoteUrl);
        if (key == null) return null;
        String ext = ".mp4";
        String candidate = (sourceFileName != null && !sourceFileName.isEmpty()) ? sourceFileName : remoteUrl;
        if (candidate != null) {
            int q = candidate.indexOf('?');
            if (q >= 0) candidate = candidate.substring(0, q);
            String lower = candidate.toLowerCase(java.util.Locale.US);
            if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) ext = ".jpg";
            else if (lower.endsWith(".webp")) ext = ".webp";
            else if (lower.endsWith(".png")) ext = ".png";
            else if (lower.endsWith(".webm")) ext = ".webm";
            else if (lower.endsWith(".mov")) ext = ".mov";
            else if (lower.endsWith(".mp4")) ext = ".mp4";
        }
        File cacheDir = new File(context.getCacheDir(), "uploaded_media_cache");
        return new File(cacheDir, key + ext);
    }

    public static void cacheUploadedMediaFile(Context context, String remoteUrl, File srcFile) {
        if (context == null || remoteUrl == null || remoteUrl.trim().isEmpty() || srcFile == null || !srcFile.isFile() || srcFile.length() <= 0L) {
            return;
        }
        try {
            File dstFile = getUploadedMediaCacheTarget(context, remoteUrl.trim(), srcFile.getName());
            if (dstFile == null) return;
            File parent = dstFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            if (dstFile.exists() && dstFile.length() == srcFile.length()) return;
            try (java.io.InputStream in = new java.io.FileInputStream(srcFile);
                 java.io.OutputStream out = new java.io.FileOutputStream(dstFile)) {
                byte[] buf = new byte[64 * 1024];
                int read;
                while ((read = in.read(buf)) > 0) {
                    out.write(buf, 0, read);
                }
                out.flush();
            }
            com.banterlore.app.cache.BanterLoreWebMediaProxy.warmUploadedImageFromFile(context, remoteUrl.trim(), dstFile);
        } catch (Exception ignored) {}
    }

    private static File getUploadedMediaCacheFile(Context context, String remoteUrl) {
        String key = normalizeUploadCacheKey(remoteUrl);
        if (key == null) return null;
        File cacheDir = new File(context.getCacheDir(), "uploaded_media_cache");
        if (!cacheDir.isDirectory()) return null;
        String[] exts = new String[]{".mp4", ".jpg", ".webp", ".png", ".webm", ".mov"};
        for (String ext : exts) {
            File f = new File(cacheDir, key + ext);
            if (f.isFile() && f.length() > 0L) {
                return f;
            }
        }
        return null;
    }
}

