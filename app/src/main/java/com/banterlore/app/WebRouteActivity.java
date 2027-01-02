package com.banterlore.app;

import android.annotation.SuppressLint;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.browser.customtabs.CustomTabsIntent;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.webkit.WebSettingsCompat;
import androidx.webkit.WebViewAssetLoader;
import androidx.webkit.WebViewFeature;

import com.banterlore.app.chat.NativeChatActivity;
import com.banterlore.app.notifications.NativeNotificationsActivity;
import com.banterlore.app.search.NativeSearchActivity;
import com.banterlore.app.upload.SupabaseClient;
import com.banterlore.app.utils.BanterThemePrefs;
import com.banterlore.app.utils.FontScaleHelper;

import org.json.JSONObject;

import java.util.Locale;

/**
 * Lightweight standalone Activity hosting an isolated WebView layered directly above
 * calling native screens (such as NativeSearchActivity).
 *
 * Launching this Activity instead of redirecting back to singleTask MainActivity:
 *  - Keeps Search alive underneath with its exact query, results, active tab, and scroll offset.
 *  - Loads the requested route directly on frame 1 behind an opaque loading curtain so the Feed
 *    or a previously viewed profile never flashes.
 *  - Steps back internally for deeper routes and cleanly finishes() back to Search when popping
 *    past the entry route or completing Sign In.
 */
public class WebRouteActivity extends AppCompatActivity {

    public static final String EXTRA_ROUTE = "web_route_path";
    private static final String TAG = "BanterLoreRoute";
    private static final String APP_ORIGIN = "https://appassets.androidplatform.net";

    private WebView webView;
    private View loadingCurtain;
    private FrameLayout rootLayout;
    private String entryRoute = "/";
    private String entryPath = "/";
    private boolean curtainDismissed = false;
    private boolean backHandled = false;
    private long lastBackPressMs = 0L;
    private OnBackInvokedCallback backInvokedCallback;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable curtainTimeoutRunnable = this::dismissLoadingCurtain;

    public static void open(Context context, String route) {
        if (context == null || route == null || route.trim().isEmpty()) return;
        String clean = route.trim();
        if (!clean.startsWith("/")) clean = "/" + clean;
        // Groups are native. Routing them into the bundled web screen is
        // where discover/my-groups got lost, so intercept every group
        // route shape here as well as in MainActivity.
        Intent nativeIntent = nativeGroupIntent(context, clean);
        if (nativeIntent != null) {
            context.startActivity(nativeIntent);
            return;
        }
        Intent intent = new Intent(context, WebRouteActivity.class);
        intent.putExtra(EXTRA_ROUTE, clean);
        context.startActivity(intent);
    }

    private static Intent nativeGroupIntent(Context context, String clean) {
        try {
            if (clean.contains("force_web=1")) return null;
            Uri u = Uri.parse("https://banterlore.app" + clean);
            String path = u.getPath() != null ? u.getPath() : "";
            if ("/messages/settings/groups".equals(path) || "/settings/groups".equals(path)) {
                return NativeChatActivity.createGroupSettingsIntent(context);
            }
            if (path.startsWith("/groups/invite/") || path.startsWith("/groups/join/")) {
                String prefix = path.startsWith("/groups/invite/") ? "/groups/invite/" : "/groups/join/";
                String code = path.substring(prefix.length()).split("/")[0].trim();
                return code.isEmpty() ? null
                        : NativeChatActivity.createGroupInviteIntent(context, code);
            }
            if ("/messages".equals(path)) {
                String gid = u.getQueryParameter("group_id");
                String invite = u.getQueryParameter("group_invite");
                String code = u.getQueryParameter("code");
                String messageId = u.getQueryParameter("message");
                if (messageId == null) messageId = u.getQueryParameter("message_id");
                if (gid != null && !gid.trim().isEmpty()) {
                    return NativeChatActivity.createGroupThreadIntent(
                            context, gid.trim(), "", "", "", false, false, false, 1,
                            messageId != null ? messageId.trim() : "",
                            code != null ? code.trim() : "");
                }
                if (invite != null && !invite.trim().isEmpty()) {
                    if (code != null && !code.trim().isEmpty()) {
                        return NativeChatActivity.createGroupThreadIntent(
                                context, invite.trim(), "", "", "", false, false, false, 1,
                                "", code.trim());
                    }
                    return NativeChatActivity.createGroupInviteIntent(context, invite.trim());
                }
                if ("groups".equalsIgnoreCase(u.getQueryParameter("tab"))) {
                    String sub = u.getQueryParameter("subtab");
                    com.banterlore.app.chat.GroupSubTab subTab =
                            "private".equalsIgnoreCase(sub)
                                    ? com.banterlore.app.chat.GroupSubTab.PRIVATE
                                    : ("mine".equalsIgnoreCase(sub)
                                            ? com.banterlore.app.chat.GroupSubTab.MINE
                                            : com.banterlore.app.chat.GroupSubTab.PUBLIC);
                    return NativeChatActivity.createGroupsIntent(context, subTab);
                }
                return null;
            }
            if (path.equals("/messages/groups") || path.equals("/messages/group")) {
                return NativeChatActivity.createGroupsIntent(context);
            }
            if (path.startsWith("/messages/groups/") || path.startsWith("/messages/group/")) {
                String[] segs = path.split("/");
                String gid = segs.length >= 4 ? segs[3].trim() : "";
                if (gid.isEmpty()) return NativeChatActivity.createGroupsIntent(context);
                String messageId = u.getQueryParameter("message");
                if (messageId == null) messageId = u.getQueryParameter("message_id");
                String code = u.getQueryParameter("code");
                return NativeChatActivity.createGroupThreadIntent(
                        context, gid, "", "", "", false, false, false, 1,
                        messageId != null ? messageId.trim() : "",
                        code != null ? code.trim() : "");
            }
        } catch (Exception ignored) {}
        return null;
    }

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(FontScaleHelper.lockMediumFontScale(newBase));
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SupabaseClient.init(this);

        String rawRoute = getIntent() != null ? getIntent().getStringExtra(EXTRA_ROUTE) : "/";
        entryRoute = sanitizeRoute(rawRoute);
        entryPath = stripQueryAndHash(entryRoute);

        boolean isDark = BanterThemePrefs.INSTANCE.isDarkMode(this);
        int bgColor = isDark ? Color.parseColor("#0A0A0A") : Color.WHITE;

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        applySystemBars(isDark, bgColor);

        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(bgColor);

        webView = new WebView(this);
        webView.setBackgroundColor(bgColor);
        webView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));

        ViewCompat.setOnApplyWindowInsetsListener(rootLayout, (v, insets) -> {
            Insets sys = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime());
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom);
            return insets;
        });

        rootLayout.addView(webView);
        loadingCurtain = buildLoadingCurtain(bgColor);
        rootLayout.addView(loadingCurtain);
        setContentView(rootLayout);

        registerPredictiveBackHandler();

        WebViewAssetLoader assetLoader = MainActivity.createSharedAssetLoader(this);
        WebViewClient sharedClient = MainActivity.createSharedBundleClient(assetLoader);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        settings.setAllowContentAccess(true);
        settings.setGeolocationEnabled(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setSupportZoom(false);
        settings.setTextZoom(FontScaleHelper.WEBVIEW_TEXT_ZOOM_PERCENT);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setUserAgentString(settings.getUserAgentString() + " BanterLoreAndroid/1.0");
        webView.setLayerType(View.LAYER_TYPE_NONE, null);

        if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK)) {
            WebSettingsCompat.setForceDark(settings, WebSettingsCompat.FORCE_DARK_OFF);
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY)) {
            WebSettingsCompat.setForceDarkStrategy(settings, WebSettingsCompat.DARK_STRATEGY_PREFER_WEB_THEME_OVER_USER_AGENT_DARKENING);
        }

        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true);

        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (PaystackCheckout.interceptNavigation(WebRouteActivity.this, view, request)) {
                    return true;
                }
                Uri uri = request != null ? request.getUrl() : null;
                if (uri != null) {
                    String scheme = uri.getScheme() != null ? uri.getScheme().toLowerCase(Locale.US) : "";
                    String host = uri.getHost() != null ? uri.getHost().toLowerCase(Locale.US) : "";
                    if ("javascript".equals(scheme) || "file".equals(scheme) || "data".equals(scheme)) {
                        return true;
                    }
                    if ("http".equals(scheme) || "https".equals(scheme)) {
                        if ("appassets.androidplatform.net".equals(host)) {
                            return false;
                        }
                    }
                }
                return sharedClient.shouldOverrideUrlLoading(view, request);
            }

            @Nullable
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                return sharedClient.shouldInterceptRequest(view, request);
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                super.onPageStarted(view, url, favicon);
                injectRouteBootstrap(view);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                injectRouteBootstrap(view);
                // Inline PaystackPop checkout opened from a dialog in this
                // route inherits the dialog's body pointer-events lock and
                // its payment-method taps fall through; unlock Paystack's
                // own frames only (see PaystackCheckout).
                PaystackCheckout.installTouchUnlock(view);
                pollUntilRouteMounted(0);
            }
        });

        webView.addJavascriptInterface(new RouteBridge(), "AndroidBridge");

        // Safety cap so a slow network request never traps the user on the spinner forever.
        mainHandler.postDelayed(curtainTimeoutRunnable, 3500L);
        webView.loadUrl(APP_ORIGIN + entryRoute);
    }

    private View buildLoadingCurtain(int bgColor) {
        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(bgColor);
        overlay.setClickable(true);
        overlay.setFocusable(true);
        overlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
        ));
        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminate(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            spinner.setIndeterminateTintList(
                    android.content.res.ColorStateList.valueOf(Color.parseColor("#E11D48"))
            );
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.gravity = Gravity.CENTER;
        overlay.addView(spinner, lp);
        return overlay;
    }

    private void injectRouteBootstrap(WebView view) {
        if (view == null) return;
        String safeEntryPath = JSONObject.quote(entryPath);
        String js = "(function(){try{" +
                "window.__banterLoreNativeReturnRoute=" + safeEntryPath + ";" +
                "if(" + safeEntryPath + "==='/auth'){try{sessionStorage.removeItem('banterlore_auth_return_to');}catch(e0){}}" +
                "try{sessionStorage.setItem('banterlore-route-stack',JSON.stringify(['/']));}catch(e1){}" +
                "}catch(e){}})();";
        view.evaluateJavascript(js, null);
    }

    private void pollUntilRouteMounted(int attempt) {
        if (curtainDismissed || isFinishing() || isDestroyed() || webView == null) return;
        if (attempt >= 18) {
            dismissLoadingCurtain();
            return;
        }
        webView.evaluateJavascript(
                "(function(){try{var r=document.getElementById('root');return !!(r&&r.children&&r.children.length>0&&document.body&&document.body.innerText&&document.body.innerText.trim().length>0);}catch(e){return true;}})()",
                val -> {
                    if ("true".equals(val)) {
                        mainHandler.postDelayed(this::dismissLoadingCurtain, 60L);
                    } else {
                        mainHandler.postDelayed(() -> pollUntilRouteMounted(attempt + 1), 80L);
                    }
                }
        );
    }

    private void dismissLoadingCurtain() {
        if (curtainDismissed || isFinishing() || isDestroyed()) return;
        curtainDismissed = true;
        mainHandler.removeCallbacks(curtainTimeoutRunnable);
        if (loadingCurtain == null) return;
        // Stop consuming touches immediately: if the fade is interrupted
        // (e.g. a Custom Tab opens over this screen mid-animation) the
        // curtain must never remain as an invisible clickable/focusable
        // layer over the page.
        loadingCurtain.setClickable(false);
        loadingCurtain.setFocusable(false);
        loadingCurtain.animate()
                .alpha(0f)
                .setDuration(140L)
                .withEndAction(() -> {
                    if (loadingCurtain != null) {
                        loadingCurtain.setVisibility(View.GONE);
                    }
                })
                .start();
    }

    private void applySystemBars(boolean isDark, int bgColor) {
        try {
            getWindow().setStatusBarColor(bgColor);
            getWindow().setNavigationBarColor(bgColor);
            WindowInsetsControllerCompat controller =
                    WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
            if (controller != null) {
                controller.setAppearanceLightStatusBars(!isDark);
                controller.setAppearanceLightNavigationBars(!isDark);
            }
        } catch (Exception ignored) {}
    }

    private void registerPredictiveBackHandler() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            backInvokedCallback = this::handleHardwareBackPress;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    backInvokedCallback
            );
        }
    }

    private boolean hideSoftKeyboardIfVisible() {
        try {
            View current = getCurrentFocus();
            if (current != null) {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null && imm.hideSoftInputFromWindow(current.getWindowToken(), 0)) {
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    private void handleHardwareBackPress() {
        long now = SystemClock.uptimeMillis();
        if (now - lastBackPressMs < 250L) return;
        lastBackPressMs = now;
        if (hideSoftKeyboardIfVisible()) return;
        if (webView == null) {
            finishCleanly();
            return;
        }
        String safeEntryPath = JSONObject.quote(entryPath);
        webView.evaluateJavascript(
                "(function(){try{" +
                        "if(typeof window.__banterLoreHandleHardwareBack==='function'){" +
                        "  var curP=String(window.location.pathname||'/').split('?')[0];" +
                        "  if(curP==='/'||curP===''||curP===" + safeEntryPath + "){" +
                        "    var modal=document.querySelector('[role=\"dialog\"], [data-radix-portal] [data-state=\"open\"], [data-banterlore-modal=\"true\"]');" +
                        "    if(modal){" +
                        "      var ev=new KeyboardEvent('keydown',{key:'Escape',bubbles:true,cancelable:true});" +
                        "      document.dispatchEvent(ev);window.dispatchEvent(ev);return 'handled';" +
                        "    }" +
                        "    return 'finish_route';" +
                        "  }" +
                        "  var res=window.__banterLoreHandleHardwareBack();" +
                        "  return res||'finish_route';" +
                        "}" +
                        "}catch(e){}" +
                        "return 'finish_route';" +
                        "})()",
                result -> {
                    String clean = result != null ? result.replace("\"", "") : "finish_route";
                    if ("handled".equals(clean) || "returned_native".equals(clean)) {
                        return;
                    }
                    // On any return/exit/finish_route signal, cleanly close THIS layered screen
                    // to reveal NativeSearchActivity underneath — never close the whole app!
                    finishCleanly();
                }
        );
    }

    private void finishCleanly() {
        if (backHandled || isFinishing()) return;
        backHandled = true;
        finish();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        handleHardwareBackPress();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
            // Foreground hook + restore of the pre-background mute/volume
            // snapshot (see WebViewMediaPause), then the existing
            // optimize-media-memory(false) call this activity always made.
            WebViewMediaPause.resumeFromBackground(webView, true);
        }
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            // Snapshot was-playing + muted/volume before the background
            // pause, so returning from a native screen / Paystack Custom
            // Tab restores the prior audio state instead of playing muted.
            // Must run while the WebView is still resumed (before onPause
            // below), same ordering as before. See WebViewMediaPause.
            WebViewMediaPause.pauseForBackground(webView);
            webView.onPause();
        }
        try {
            CookieManager.getInstance().flush();
        } catch (Exception ignored) {}
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backInvokedCallback != null) {
            try {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backInvokedCallback);
            } catch (Exception ignored) {}
        }
        if (webView != null) {
            try {
                webView.stopLoading();
                webView.setWebChromeClient(null);
                webView.setWebViewClient(new WebViewClient());
                webView.removeJavascriptInterface("AndroidBridge");
                ViewGroup parent = (ViewGroup) webView.getParent();
                if (parent != null) parent.removeView(webView);
                webView.destroy();
            } catch (Exception ignored) {}
            webView = null;
        }
        super.onDestroy();
    }

    private static String sanitizeRoute(@Nullable String raw) {
        if (raw == null) return "/";
        String clean = raw.trim();
        if (clean.isEmpty()) return "/";
        if (!clean.startsWith("/")) clean = "/" + clean;
        return clean;
    }

    private static String stripQueryAndHash(String route) {
        String clean = sanitizeRoute(route);
        int q = clean.indexOf('?');
        if (q >= 0) clean = clean.substring(0, q);
        int h = clean.indexOf('#');
        if (h >= 0) clean = clean.substring(0, h);
        return clean.isEmpty() ? "/" : clean;
    }

    private final class RouteBridge {

        @JavascriptInterface
        public boolean isAndroidApp() {
            return true;
        }

        @JavascriptInterface
        public boolean hasNativeReturnOrigin(String currentPath) {
            String cur = stripQueryAndHash(currentPath);
            return "/".equals(cur) || cur.equals(entryPath);
        }

        @JavascriptInterface
        public boolean returnToNativeOrigin() {
            runOnUiThread(WebRouteActivity.this::finishCleanly);
            return true;
        }

        @JavascriptInterface
        public String getNativeSessionJson() {
            return SupabaseClient.getNativeSessionJson(WebRouteActivity.this);
        }

        @JavascriptInterface
        public String getPersistedAuthItem(String key) {
            return SupabaseClient.getWebAuthBlob(WebRouteActivity.this, key != null ? key : "");
        }

        @JavascriptInterface
        public void setPersistedAuthItem(String key, String value) {
            if (key == null || key.trim().isEmpty() || value == null || value.trim().isEmpty()) return;
            SupabaseClient.saveWebAuthBlob(WebRouteActivity.this, key, value);
        }

        @JavascriptInterface
        public void removePersistedAuthItem(String key, boolean isExplicit) {
            SupabaseClient.removeWebAuthBlob(WebRouteActivity.this, key != null ? key : "", isExplicit);
        }

        @JavascriptInterface
        public void setUserSession(String userId, String accessToken, String email, String username, String displayName) {
            if (userId == null || userId.trim().isEmpty() || accessToken == null || accessToken.trim().isEmpty()) return;
            SupabaseClient.init(WebRouteActivity.this);
            String previousUid = SupabaseClient.getCurrentUserId();
            SupabaseClient.persistSession(WebRouteActivity.this, userId, accessToken, displayName, username);
            NotificationHelper.setCurrentAccountInfo(WebRouteActivity.this, userId, email, username);
            if (previousUid != null && !previousUid.trim().isEmpty()
                    && !previousUid.equals(userId)) {
                onAccountSwitched(userId);
            }
        }

        @JavascriptInterface
        public void setUserSessionWithRefresh(String userId, String accessToken, String refreshToken, String email, String username, String displayName) {
            if (userId == null || userId.trim().isEmpty() || accessToken == null || accessToken.trim().isEmpty()) return;
            SupabaseClient.init(WebRouteActivity.this);
            String previousUid = SupabaseClient.getCurrentUserId();
            SupabaseClient.persistSession(WebRouteActivity.this, userId, accessToken, displayName, username, refreshToken);
            NotificationHelper.setCurrentAccountInfo(WebRouteActivity.this, userId, email, username);
            if (previousUid != null && !previousUid.trim().isEmpty()
                    && !previousUid.equals(userId)) {
                onAccountSwitched(userId);
            }
        }

        // Feed seed/seen bridge: previously missing here, so a feed mounted
        // in a layered route never received the native fresh-session seed
        // and kept its restored first post.
        @JavascriptInterface
        public String getFeedSessionSeed() {
            com.banterlore.app.feed.FeedRotationManager.init(WebRouteActivity.this);
            return String.valueOf(com.banterlore.app.feed.FeedRotationManager.getSessionSeed());
        }

        @JavascriptInterface
        public String rotateFeedSessionSeed() {
            com.banterlore.app.feed.FeedRotationManager.init(WebRouteActivity.this);
            return String.valueOf(com.banterlore.app.feed.FeedRotationManager.rotateSessionSeed());
        }

        @JavascriptInterface
        public String getSeenItemsJson(String itemType) {
            return com.banterlore.app.feed.FeedRotationManager
                    .getSeenSnapshotJson(WebRouteActivity.this, itemType);
        }

        @JavascriptInterface
        public void markItemSeen(String itemType, String itemId, boolean immediate) {
            com.banterlore.app.feed.FeedRotationManager
                    .markSeen(WebRouteActivity.this, itemType, itemId, immediate);
        }

        @JavascriptInterface
        public String getLastFirstPostId() {
            return com.banterlore.app.feed.FeedRotationManager
                    .getLastFirstPostId(WebRouteActivity.this);
        }

        @JavascriptInterface
        public void setLastFirstPostId(String itemId) {
            com.banterlore.app.feed.FeedRotationManager
                    .setLastFirstPostId(WebRouteActivity.this, itemId);
        }

        @JavascriptInterface
        public void setSystemTheme(String theme) {
            final boolean isDark = "dark".equalsIgnoreCase(theme);
            final String resolved = isDark ? "dark" : "light";
            BanterThemePrefs.INSTANCE.setTheme(WebRouteActivity.this, resolved);
            runOnUiThread(() -> {
                int bg = isDark ? Color.parseColor("#0A0A0A") : Color.WHITE;
                if (rootLayout != null) rootLayout.setBackgroundColor(bg);
                applySystemBars(isDark, bg);
            });
        }

        @JavascriptInterface
        public void copyToClipboard(String text) {
            runOnUiThread(() -> {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null && text != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("BanterLore", text));
                        Toast.makeText(WebRouteActivity.this, "Copied to clipboard", Toast.LENGTH_SHORT).show();
                    }
                } catch (Exception ignored) {}
            });
        }

        @JavascriptInterface
        public void openExternalBrowser(String url) {
            if (url == null || url.trim().isEmpty()) return;
            runOnUiThread(() -> {
                try {
                    Uri parsed = Uri.parse(url.trim());
                    if (PaystackCheckout.open(WebRouteActivity.this, parsed)) return;
                    CustomTabsIntent cti = new CustomTabsIntent.Builder().setShowTitle(true).build();
                    cti.launchUrl(WebRouteActivity.this, parsed);
                } catch (Exception e) {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url.trim())));
                    } catch (Exception ignored) {
                        Log.w(TAG, "Unable to open external browser: " + e.getMessage());
                    }
                }
            });
        }

        @JavascriptInterface
        public void openNativeMessages() {
            runOnUiThread(() -> startActivity(NativeChatActivity.createInboxIntent(WebRouteActivity.this)));
        }

        @JavascriptInterface
        public void openNativeSearch() {
            runOnUiThread(WebRouteActivity.this::finishCleanly);
        }

        @JavascriptInterface
        public void openNativeSearch(String query) {
            runOnUiThread(() -> {
                if (query != null && !query.trim().isEmpty()) {
                    startActivity(NativeSearchActivity.createIntent(WebRouteActivity.this, query.trim()));
                } else {
                    finishCleanly();
                }
            });
        }

        @JavascriptInterface
        public void openNativeNotifications() {
            SupabaseClient.init(WebRouteActivity.this);
            String uid = SupabaseClient.getCurrentUserId();
            runOnUiThread(() -> startActivity(
                    NativeNotificationsActivity.createIntent(WebRouteActivity.this, null, uid)
            ));
        }

        @JavascriptInterface
        public void coldRestartForNewAccount() {
            onAccountSwitched();
            runOnUiThread(() -> {
                try {
                    com.banterlore.app.feed.FeedRotationManager.rotateSessionSeed();
                } catch (Exception ignored) {}
                Intent restart = new Intent(WebRouteActivity.this, MainActivity.class);
                restart.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                restart.putExtra("fresh_restart", true);
                startActivity(restart);
                overridePendingTransition(0, 0);
                finish();
            });
        }

        @JavascriptInterface
        public void onAccountSwitched() {
            onAccountSwitched("");
        }

        /**
         * Verified switch reset (see MainActivity): only reset/enter the
         * feed once persisted id + token subject match the account
         * switched to; otherwise retry briefly, then surface
         * banterlore:account-switch-mismatch. Previously this cleared a
         * few caches but never rotated the seed, invalidated the ranked
         * pool, rebound seen-history, or reset the feed.
         */
        @JavascriptInterface
        public void onAccountSwitched(String expectedUserId) {
            handleAccountSwitchedVerified(expectedUserId, 0);
        }

        private void handleAccountSwitchedVerified(String expectedUserId, int attempt) {
            String expected = expectedUserId != null ? expectedUserId.trim() : "";
            SupabaseClient.init(WebRouteActivity.this);
            String nativeUid = SupabaseClient.getCurrentUserId();
            String subject = SupabaseClient.extractJwtSub(SupabaseClient.getCurrentUserToken());
            com.banterlore.app.feed.FeedSessionPolicy.AccountSwitchVerdict verdict =
                    com.banterlore.app.feed.FeedSessionPolicy.INSTANCE
                            .accountSwitchVerdict(expected, nativeUid, subject);
            if (verdict == com.banterlore.app.feed.FeedSessionPolicy.AccountSwitchVerdict.MISMATCH
                    || (verdict == com.banterlore.app.feed.FeedSessionPolicy.AccountSwitchVerdict.UNVERIFIED
                        && !expected.isEmpty())) {
                if (attempt < 2) {
                    mainHandler.postDelayed(
                            () -> handleAccountSwitchedVerified(expected, attempt + 1), 600L);
                    return;
                }
                Log.w(TAG, "Account switch could not be verified; feed not entered");
                runOnUiThread(() -> {
                    if (webView != null) {
                        webView.evaluateJavascript(
                                "try{window.dispatchEvent(new CustomEvent('banterlore:account-switch-mismatch'));}catch(e){}",
                                null);
                    }
                });
                return;
            }
            try {
                com.banterlore.app.chat.ChatLocalStore.clearAllInMemoryCaches();
            } catch (Exception ignored) {}
            try {
                com.banterlore.app.recommendations.ContactRecommendationManager.INSTANCE.unregisterContactsObserver();
                com.banterlore.app.work.WorkUploadScheduler.cancelContactWatchWork(WebRouteActivity.this);
            } catch (Exception ignored) {}
            try {
                com.banterlore.app.NotificationHelper.clearTransientAccountState(WebRouteActivity.this);
            } catch (Exception ignored) {}
            SupabaseClient.clearProfileAndRotationCache(WebRouteActivity.this);
            try {
                com.banterlore.app.feed.SupabaseFeedRepository.invalidateCachedPool();
                com.banterlore.app.feed.FeedRotationManager.init(WebRouteActivity.this);
                com.banterlore.app.feed.FeedRotationManager.rotateSessionSeed();
                if (nativeUid != null && !nativeUid.trim().isEmpty()) {
                    com.banterlore.app.feed.FeedRotationManager
                            .pullCloudSeenAsync(WebRouteActivity.this, true);
                }
            } catch (Exception ignored) {}
            runOnUiThread(() -> {
                if (webView != null) {
                    webView.evaluateJavascript(
                            "(function(){try{" +
                                    "sessionStorage.removeItem('banterlore_feed_post_id');" +
                                    "sessionStorage.removeItem('banterlore_feed_index');" +
                                    "localStorage.removeItem('bl_seen_web_fallback_v1');" +
                                    "localStorage.removeItem('bl_last_first_post_id_v1');" +
                                    "if(window.__BL_UNIFIED_ROTATION&&typeof window.__BL_UNIFIED_ROTATION.rotateSeed==='function'){window.__BL_UNIFIED_ROTATION.rotateSeed();}" +
                                    "window.dispatchEvent(new CustomEvent('banterlore:reload-active-feed',{detail:{tab:window.__banterLoreActiveFeedTab||'home'}}));" +
                                    "}catch(e){}})()",
                            null);
                }
            });
        }

        @JavascriptInterface
        public void clearPendingAuthCallback() {
            // No-op in layered route window
        }

        @JavascriptInterface
        public void setWatchingLiveStream(boolean ignored) {}

        @JavascriptInterface
        public void preCacheImages(String ignored) {}

        @JavascriptInterface
        public void preCacheMedia(String ignored, long ignoredBytes) {}

        @JavascriptInterface
        public void prioritizeMediaUrl(String ignored) {}
    }
}
