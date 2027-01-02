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
 * Shared Paystack checkout routing for MainActivity and WebRouteActivity.
 *
 * Two different checkout shapes reach the app, and they need opposite
 * handling:
 *
 * 1. Hosted checkout (a real authorization_url from the server, opened via
 *    the bridge, a main-frame navigation, or the native badge screen):
 *    Chrome Custom Tab in the same task, so taps are real Chrome taps and
 *    Back returns to the untouched page. No NEW_TASK / NO_HISTORY /
 *    CLEAR_TOP, and a 1.5 s launch dedupe because bridge + intercept can
 *    both fire for one tap.
 *
 * 2. Inline PaystackPop checkout (the bundled web Buy Coins / Subscribe /
 *    shop flows still call PaystackPop.setup(...).openIframe()): inline.js
 *    appends a full-screen iframe with src
 *    https://checkout.paystack.com/popup to <body> and hands it the
 *    transaction (key, amount, reference, callback) by postMessage. That
 *    iframe must stay in the WebView: the /popup URL on its own carries no
 *    transaction, so hijacking it into a Custom Tab strands the user on a
 *    payment page that can never complete, and the JS callback that credits
 *    coins / activates the subscription would never fire.
 *
 *    The dead-tap bug on that payment-method page is the Radix modal
 *    dialog the checkout was opened from (Buy Coins): Radix sets
 *    pointer-events:none on <body> and re-enables it only inside the
 *    dialog content. The Paystack iframes are appended to <body>, outside
 *    the dialog, so they inherit pointer-events:none: the page renders on
 *    top (inline.js uses a huge z-index) but every tap falls through it.
 *    Pressing phone Back dispatched Escape, closed the Radix dialog,
 *    restored body pointer-events, and only then did the same page accept
 *    taps. The earlier "intercept the subframe in shouldOverrideUrlLoading"
 *    defence never fired, because Android does not call
 *    shouldOverrideUrlLoading for iframe loads at all.
 *
 *    Fix: {@link #installTouchUnlock(WebView)} injects a small observer
 *    that re-enables pointer-events (and focus) on the Paystack iframes
 *    only, leaving the dialog's lock in place for everything else. The
 *    dialog, the checkout flow and the crediting callback are unchanged;
 *    taps work immediately, with no Back press needed.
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

    /**
     * Pointer-events/focus unlock for the inline PaystackPop iframes.
     * Idempotent per page: reinstalling just rescans. The observer is
     * coalesced so feed style mutations cannot make it spin, and it only
     * ever touches Paystack's own frames (the checkout iframe, identified
     * by name/src, and its same-origin background loader iframe, which
     * contains #app-loader).
     */
    public static final String TOUCH_UNLOCK_JS =
            "(function(){try{" +
            "if(window.__blPaystackTouchUnlockInstalled){" +
            "if(window.__blPaystackTouchUnlockScan)window.__blPaystackTouchUnlockScan();return;}" +
            "window.__blPaystackTouchUnlockInstalled=true;" +
            "function isPaystackFrame(f){try{" +
            "var src=(f.getAttribute('src')||'').toLowerCase();" +
            "var name=(f.getAttribute('name')||'').toLowerCase();" +
            "if(name.indexOf('paystack-checkout-')===0)return true;" +
            "if(src.indexOf('://checkout.paystack.com/')>=0" +
            "||src.indexOf('://checkout.paystack.co/')>=0)return true;" +
            "var d=f.contentDocument;" +
            "if(d&&d.getElementById&&d.getElementById('app-loader'))return true;" +
            "}catch(e){}return false;}" +
            "function scan(){try{" +
            "document.querySelectorAll('iframe').forEach(function(f){" +
            "if(!isPaystackFrame(f))return;" +
            // Radix modal lock: body{pointer-events:none}, re-enabled only
            // inside the dialog. Paystack frames sit outside it, so they
            // inherit none and taps fall through the visible page.
            "if(f.style.pointerEvents!=='auto')" +
            "f.style.setProperty('pointer-events','auto','important');" +
            "var cs=window.getComputedStyle(f);" +
            "var visible=cs.display!=='none'&&cs.visibility!=='hidden';" +
            "if(visible&&f.dataset.blPaystackFocused!=='1'){" +
            "f.dataset.blPaystackFocused='1';" +
            "try{f.focus({preventScroll:true});}catch(e){try{f.focus();}catch(e2){}}}" +
            "if(!visible&&f.dataset.blPaystackFocused==='1')" +
            "delete f.dataset.blPaystackFocused;" +
            "});" +
            "}catch(e){}}" +
            "window.__blPaystackTouchUnlockScan=scan;" +
            "scan();" +
            "var scheduled=false;" +
            "var mo=new MutationObserver(function(){" +
            "if(scheduled)return;scheduled=true;" +
            "setTimeout(function(){scheduled=false;scan();},60);});" +
            "mo.observe(document.documentElement,{childList:true,subtree:true," +
            "attributes:true,attributeFilter:['style','src','name','class']});" +
            "}catch(e){}})()";

    /** Install (or rescan) the inline-checkout touch unlock on a WebView. */
    public static void installTouchUnlock(@Nullable WebView webView) {
        if (webView == null) return;
        try {
            webView.evaluateJavascript(TOUCH_UNLOCK_JS, null);
        } catch (Exception ignored) {}
    }

    /**
     * True for the inline PaystackPop iframe document request. Unlike
     * shouldOverrideUrlLoading, shouldInterceptRequest is called for
     * subframe loads, so callers can use this to (re)install the touch
     * unlock the moment checkout starts, even if the page-finished
     * injection was missed. The request itself is left to load normally:
     * return null from shouldInterceptRequest.
     */
    public static boolean isInlineCheckoutSubframe(@Nullable WebResourceRequest request) {
        if (request == null || request.isForMainFrame()) return false;
        Uri uri = request.getUrl();
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme())
                || !isPaystackHost(uri.getHost())) {
            return false;
        }
        String path = uri.getPath() != null ? uri.getPath() : "";
        return path.equals("/popup") || path.startsWith("/popup/")
                || path.equals("/embed") || path.startsWith("/embed/");
    }

    /**
     * Call at the top of WebRouteActivity's shouldOverrideUrlLoading.
     * Returns true when the navigation was handled (Custom Tab launched);
     * false means "not a hosted Paystack navigation, continue with
     * existing routing". Subframe (inline iframe) navigations are never
     * hijacked: see the class doc.
     */
    public static boolean interceptNavigation(Activity activity, WebView view,
                                              @Nullable WebResourceRequest request) {
        if (activity == null || request == null) return false;
        if (!request.isForMainFrame()) {
            // Inline PaystackPop iframe: keep it in the WebView (its
            // transaction arrives by postMessage) and make sure its taps
            // are not swallowed by the opening dialog's pointer lock.
            if (isInlineCheckoutSubframe(request)) {
                installTouchUnlock(view);
            }
            return false;
        }
        Uri uri = request.getUrl();
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme())
                || !isPaystackHost(uri.getHost())) {
            return false;
        }
        open(activity, uri);
        return true;
    }

    /** Bridge / popup / native entry point: same Custom Tab, same dedupe. */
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
