package com.banterlore.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.util.Log;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;

import androidx.annotation.Nullable;

/**
 * Shared Paystack checkout routing for WebRouteActivity (workstream D gap).
 *
 * MainActivity already intercepts Paystack (paystack-fix2): main-frame and
 * inline-iframe checkout never load in the app WebView, because the
 * PaystackPop iframe under a Radix dialog lock swallows payment-method
 * taps and a main-frame load replaces the SPA. WebRouteActivity still
 * returned false for Paystack in its own shouldOverrideUrlLoading and had
 * a plain WebChromeClient (no onCreateWindow), so a location.href / iframe
 * / popup checkout there still landed in-WebView.
 *
 * This helper is the same convergence point, extracted so WebRouteActivity
 * needs only the three call sites in native/docs/WEBROUTEACTIVITY_PATCH.md.
 * Behaviour mirrors MainActivity.openPaystackCheckout exactly:
 *  - https + Paystack host only (paystack.com/.co and subdomains)
 *  - Chrome Custom Tab in the same task (Back returns to the untouched
 *    page; no NEW_TASK / NO_HISTORY / CLEAR_TOP)
 *  - 1.5 s launch dedupe (bridge + intercept can both fire for one tap)
 *  - ACTION_VIEW fallback without NEW_TASK
 *  - subframe loads intercepted only while the main frame is our own app,
 *    so Paystack's own internal frames are never hijacked
 */
public final class PaystackCheckout {

    private static final String TAG = "BanterLorePay";
    private static long lastLaunchMs = 0L;

    private PaystackCheckout() {}

    public static boolean isPaystackHost(@Nullable String host) {
        if (host == null) return false;
        String h = host.toLowerCase(java.util.Locale.US);
        return h.equals("paystack.com") || h.endsWith(".paystack.com")
                || h.equals("paystack.co") || h.endsWith(".paystack.co");
    }

    private static boolean isOwnAppHost(@Nullable String host) {
        if (host == null) return false;
        String h = host.toLowerCase(java.util.Locale.US);
        return h.equals("appassets.androidplatform.net")
                || h.equals("banterlore.app") || h.equals("www.banterlore.app");
    }

    /**
     * Call at the top of WebRouteActivity's shouldOverrideUrlLoading.
     * Returns true when the navigation was handled (Custom Tab launched);
     * false means "not Paystack, continue with existing routing".
     */
    public static boolean interceptNavigation(Activity activity, WebView view,
                                              @Nullable WebResourceRequest request) {
        if (activity == null || request == null) return false;
        Uri uri = request.getUrl();
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme())
                || !isPaystackHost(uri.getHost())) {
            return false;
        }
        if (!request.isForMainFrame()) {
            String mainUrl = null;
            try { mainUrl = view != null ? view.getUrl() : null; }
            catch (Exception ignored) {}
            String mainHost = mainUrl != null ? Uri.parse(mainUrl).getHost() : null;
            if (!isOwnAppHost(mainHost)) {
                return false; // Paystack's own internal frame: leave it.
            }
        }
        open(activity, uri);
        return true;
    }

    /** Bridge / popup entry point: same Custom Tab, same dedupe. */
    public static boolean open(Activity activity, @Nullable Uri uri) {
        if (activity == null || uri == null
                || !isPaystackHost(uri.getHost())
                || !"https".equalsIgnoreCase(uri.getScheme())) {
            return false;
        }
        long nowMs = SystemClock.elapsedRealtime();
        if (nowMs - lastLaunchMs < 1500L) {
            return true; // Duplicate fire for one tap; already launching.
        }
        lastLaunchMs = nowMs;
        activity.runOnUiThread(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) return;
            try {
                androidx.browser.customtabs.CustomTabsIntent cti =
                        new androidx.browser.customtabs.CustomTabsIntent.Builder()
                                .setShowTitle(true)
                                .build();
                cti.launchUrl(activity, uri);
            } catch (Exception ctErr) {
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                    intent.addCategory(Intent.CATEGORY_BROWSABLE);
                    activity.startActivity(intent);
                } catch (Exception fbErr) {
                    Log.e(TAG, "Unable to launch Paystack checkout", fbErr);
                }
            }
        });
        return true;
    }
}
