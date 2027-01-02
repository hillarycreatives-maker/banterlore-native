package com.banterlore.app.announcement

import android.app.Activity
import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.WebView
import com.banterlore.app.R
import com.banterlore.app.dashboard.NativeDashboardActivity
import com.banterlore.app.upload.SupabaseClient
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.text.NumberFormat
import java.util.Currency
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * One-time announcement: monthly/permanent verification badge purchase +
 * Invite & Win monthly Top 5 referral rewards (KSh 50,000 in total,
 * shown in the user's currency at
 * the same value via server exchange-rate config; fail-closed fallback
 * "KSh 50,000").
 *
 * Versioned [ANNOUNCEMENT_KEY]: shows once per user (server flag in
 * announcement_seen) and per device (local flag below). Go to dashboard,
 * Later, and dismiss all mark it seen, so later app updates never reshow
 * this announcement. Authenticated + onboarding-complete only, and never
 * over auth/onboarding/payment routes in the WebView.
 */
object AnnouncementPopup {
    const val ANNOUNCEMENT_KEY = "badge_invite_2027_01_v1"
    const val TITLE = "Hello, welcome to what's new"
    private const val TAG = "AnnouncementPopup"
    private const val PREFS = "banterlore_announcement"
    private const val MAIN_ACTIVITY = "com.banterlore.app.MainActivity"
    private const val CHECK_INTERVAL_MS = 12_000L
    private const val SERVER_RECHECK_MS = 30_000L

    // Lazy so pure helpers (body/isExcludedPath/rewardText) can run in JVM
    // unit tests without initializing Android Handler/Looper.
    private val handler: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val executor by lazy { Executors.newSingleThreadExecutor() }
    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    @Volatile private var installed = false
    @Volatile private var done = false
    @Volatile private var showing = false
    @Volatile private var checking = false
    @Volatile private var lastServerCheckMs = 0L
    private var resumedActivity: Activity? = null
    private var pendingCheck: Runnable? = null

    fun body(rewardText: String): String =
        "You can now purchase a monthly or permanent verification badge to show that your account is verified.\n\n" +
            "You can also take part in Invite & Win, our monthly referral-rewards leaderboard with $rewardText in rewards for the Top 5. " +
            "Invite at least 5 counted friends in a month to qualify; the Top 5 by counted invites earn KSh 18,000, 13,000, 9,000, 5,000 and 5,000, credited to their monetization balance.\n\n" +
            "Find both in your creator dashboard."

    /** Never interrupt auth, onboarding, or payment/checkout flows. */
    fun isExcludedPath(path: String?, query: String?): Boolean {
        val p = (path ?: "/").lowercase(Locale.US)
        val prefixes = listOf(
            "/auth", "/phone-login", "/onboarding", "/buy-coins", "/wallet",
            "/donation", "/badge", "/join", "/delete-account", "/account/delete",
        )
        if (prefixes.any { p == it || p.startsWith("$it/") }) return true
        val q = (query ?: "").lowercase(Locale.US)
        return q.contains("badge_payment") || q.contains("checkout") ||
            q.contains("paystack") || q.contains("payment_callback")
    }

    /** Fail-closed total-rewards text: any bad conversion falls back to KSh 50,000. */
    fun rewardText(currencyCode: String?, rewardLocal: Double?, conversionAvailable: Boolean): String {
        val fallback = "KSh 50,000"
        val currency = (currencyCode ?: "KES").uppercase(Locale.US)
        if (currency == "KES") return fallback
        if (!conversionAvailable || rewardLocal == null || rewardLocal.isNaN() || rewardLocal <= 0.0) {
            return fallback
        }
        return try {
            val format = NumberFormat.getCurrencyInstance(Locale.getDefault())
            format.currency = Currency.getInstance(currency)
            format.maximumFractionDigits = if (rewardLocal >= 100) 0 else 2
            "${format.format(rewardLocal)} ($fallback)"
        } catch (_: Exception) {
            fallback
        }
    }

    private fun localKey(userId: String) = "seen:$ANNOUNCEMENT_KEY:$userId"

    fun install(app: Application) {
        if (installed) return
        installed = true
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (activity.javaClass.name != MAIN_ACTIVITY) return
                resumedActivity = activity
                scheduleCheck(2_500L)
            }

            override fun onActivityPaused(activity: Activity) {
                if (resumedActivity === activity) {
                    resumedActivity = null
                    pendingCheck?.let { handler.removeCallbacks(it) }
                    pendingCheck = null
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    private fun scheduleCheck(delayMs: Long) {
        if (done || showing) return
        pendingCheck?.let { handler.removeCallbacks(it) }
        val runnable = Runnable { check() }
        pendingCheck = runnable
        handler.postDelayed(runnable, delayMs)
    }

    private fun currentWebPath(activity: Activity): Pair<String?, String?> {
        return try {
            val url = activity.findViewById<WebView>(R.id.webView)?.url
            if (url.isNullOrBlank()) null to null
            else Uri.parse(url).let { it.path to it.query }
        } catch (_: Exception) {
            null to null
        }
    }

    private fun check() {
        val activity = resumedActivity ?: return
        if (done || showing || checking || activity.isFinishing || activity.isDestroyed) return
        try { SupabaseClient.init(activity) } catch (_: Throwable) {}
        val userId = SupabaseClient.currentUserId
        val token = SupabaseClient.currentUserToken
        if (userId.isNullOrBlank() || token.isNullOrBlank()) {
            scheduleCheck(CHECK_INTERVAL_MS) // fresh install: wait for sign-in
            return
        }
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(localKey(userId), false)) {
            done = true
            return
        }
        val (path, query) = currentWebPath(activity)
        if (isExcludedPath(path, query)) {
            scheduleCheck(CHECK_INTERVAL_MS)
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastServerCheckMs < SERVER_RECHECK_MS) {
            scheduleCheck(CHECK_INTERVAL_MS)
            return
        }
        lastServerCheckMs = now
        checking = true
        executor.execute {
            val state = rpc(activity, "get_announcement_state",
                JSONObject().put("p_announcement_key", ANNOUNCEMENT_KEY), token)
            handler.post {
                checking = false
                if (state == null) {
                    scheduleCheck(CHECK_INTERVAL_MS) // fail-closed: retry later
                    return@post
                }
                if (state.optBoolean("seen", false)) {
                    prefs.edit().putBoolean(localKey(userId), true).apply()
                    done = true
                    return@post
                }
                if (!state.optBoolean("onboarding_completed", false)) {
                    scheduleCheck(CHECK_INTERVAL_MS)
                    return@post
                }
                val current = resumedActivity
                if (current == null || current.isFinishing || current.isDestroyed) {
                    scheduleCheck(CHECK_INTERVAL_MS)
                    return@post
                }
                val (p2, q2) = currentWebPath(current)
                if (isExcludedPath(p2, q2)) {
                    scheduleCheck(CHECK_INTERVAL_MS)
                    return@post
                }
                showUnlessWebModalOpen(current, userId, state)
            }
        }
    }

    /**
     * The path check above cannot see a checkout opened as a dialog over
     * an allowed route (Buy Coins over /menu, Subscribe over a profile):
     * the announcement must never land on top of an open web dialog or a
     * visible Paystack checkout iframe, where it would swallow the taps
     * meant for the payment page until dismissed. Ask the page, and
     * retry later instead of showing.
     */
    private fun showUnlessWebModalOpen(activity: Activity, userId: String, state: JSONObject) {
        val webView = try {
            activity.findViewById<WebView>(R.id.webView)
        } catch (_: Exception) {
            null
        }
        if (webView == null) {
            show(activity, userId, state)
            return
        }
        val js = "(function(){try{" +
            "if(document.querySelector('[role=\"dialog\"][data-state=\"open\"]," +
            "[data-radix-portal] [data-state=\"open\"]'))return true;" +
            "var frames=document.querySelectorAll('iframe');" +
            "for(var i=0;i<frames.length;i++){var f=frames[i];" +
            "var name=(f.getAttribute('name')||'').toLowerCase();" +
            "var src=(f.getAttribute('src')||'').toLowerCase();" +
            "if(name.indexOf('paystack-checkout-')===0" +
            "||src.indexOf('://checkout.paystack.com/')>=0" +
            "||src.indexOf('://checkout.paystack.co/')>=0){" +
            "var cs=window.getComputedStyle(f);" +
            "if(cs.display!=='none'&&cs.visibility!=='hidden')return true;}}" +
            "return false;}catch(e){return false;}})()"
        try {
            webView.evaluateJavascript(js) { result ->
                val current = resumedActivity
                if (current == null || current.isFinishing || current.isDestroyed) {
                    scheduleCheck(CHECK_INTERVAL_MS)
                } else if (result == "true") {
                    scheduleCheck(CHECK_INTERVAL_MS)
                } else {
                    show(current, userId, state)
                }
            }
        } catch (_: Exception) {
            show(activity, userId, state)
        }
    }

    private fun show(activity: Activity, userId: String, state: JSONObject) {
        if (showing || done) return
        showing = true
        // Total monthly Top 5 referral rewards. The server may send
        // reward_local; prize_local is the legacy key for the same total.
        val reward = rewardText(
            state.optString("currency_code", "KES"),
            when {
                !state.isNull("reward_local") -> state.optDouble("reward_local")
                !state.isNull("prize_local") -> state.optDouble("prize_local")
                else -> null
            },
            state.optBoolean("conversion_available", false),
        )
        MaterialAlertDialogBuilder(activity)
            .setTitle(TITLE)
            .setMessage(body(reward))
            .setPositiveButton("Go to dashboard") { _, _ ->
                markSeen(activity, userId, "go")
                try {
                    activity.startActivity(NativeDashboardActivity.createIntent(activity))
                } catch (t: Throwable) {
                    Log.w(TAG, "open dashboard: ${t.message}")
                }
            }
            .setNegativeButton("Later") { _, _ -> markSeen(activity, userId, "later") }
            .setOnCancelListener { markSeen(activity, userId, "dismiss") }
            .setOnDismissListener { showing = false }
            .show()
    }

    private fun markSeen(activity: Activity, userId: String, action: String) {
        done = true
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(localKey(userId), true).apply()
        val token = SupabaseClient.currentUserToken ?: return
        executor.execute {
            rpc(activity, "mark_announcement_seen", JSONObject()
                .put("p_announcement_key", ANNOUNCEMENT_KEY)
                .put("p_action", action)
                .put("p_platform", "android"), token)
        }
    }

    private fun rpc(context: Context, name: String, payload: JSONObject, token: String): JSONObject? {
        fun call(bearer: String): Pair<Int, String> {
            val request = Request.Builder()
                .url("${SupabaseClient.SUPABASE_URL}/rest/v1/rpc/$name")
                .header("apikey", SupabaseClient.ANON_KEY)
                .header("Authorization", "Bearer $bearer")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()
            http.newCall(request).execute().use { response ->
                return response.code to (response.body?.string() ?: "")
            }
        }
        return try {
            var (code, bodyText) = call(token)
            if (code == 401) {
                val refreshed = try {
                    SupabaseClient.refreshAccessTokenBlocking(context, false)
                } catch (_: Throwable) { null }
                if (!refreshed.isNullOrBlank() && refreshed != token) {
                    val retry = call(refreshed)
                    code = retry.first; bodyText = retry.second
                }
            }
            if (code in 200..299 && bodyText.isNotBlank()) JSONObject(bodyText) else null
        } catch (t: Throwable) {
            Log.w(TAG, "rpc $name failed: ${t.message}")
            null
        }
    }
}
