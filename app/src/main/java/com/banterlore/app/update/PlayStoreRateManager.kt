package com.banterlore.app.update

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.banterlore.app.R
import java.lang.ref.WeakReference

/**
 * Strictly per-device "Rate Us on Google Play" manager.
 *
 * Tracks app usage count and rating status in device-local SharedPreferences
 * (independent of user accounts). After the user has opened and used BanterLore
 * a few times without rating on this device, gently prompts them and takes them
 * directly to the Google Play Store rating section.
 */
object PlayStoreRateManager {
    private const val TAG = "PlayStoreRate"
    private const val PREFS_NAME = "banterlore_device_rate_prefs"
    private const val KEY_DEVICE_HAS_RATED = "device_has_rated"
    private const val KEY_DEVICE_OPEN_COUNT = "device_app_open_count"
    private const val KEY_LAST_PROMPT_OPEN = "device_last_prompt_open"
    private const val KEY_LAST_PROMPT_MS = "device_last_prompt_ms"

    private const val MIN_OPENS_BEFORE_FIRST_PROMPT = 4
    private const val REPROMPT_OPEN_INTERVAL = 5
    private const val REPROMPT_COOLDOWN_MS = 3L * 24L * 60L * 60L * 1000L // 3 days
    private const val SHOW_DELAY_MS = 12_000L // Wait 12s after launch so splash & feed settle

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingRunnable: Runnable? = null
    private var promptedThisSession = false
    private var activeDialogRef: WeakReference<Dialog>? = null

    private fun dp(context: Context, value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }

    /**
     * Returns true if this device has already rated (or tapped "Already Rated").
     */
    fun hasDeviceRated(context: Context): Boolean {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean(KEY_DEVICE_HAS_RATED, false)
    }

    /**
     * Marks this device as having rated so the prompt will never be shown again on this device.
     */
    fun markDeviceRated(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_DEVICE_HAS_RATED, true)
            .apply()
    }

    /**
     * Call once per cold app launch (MainActivity.onCreate).
     * Increments the per-device launch counter and schedules a gentle rating prompt
     * once the user has used the app a few times and has not yet rated on this device.
     */
    fun onAppLaunched(activity: Activity, isBusyProvider: () -> Boolean) {
        try {
            val prefs = activity.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_DEVICE_HAS_RATED, false)) {
                return
            }

            val nextCount = prefs.getInt(KEY_DEVICE_OPEN_COUNT, 0) + 1
            prefs.edit().putInt(KEY_DEVICE_OPEN_COUNT, nextCount).apply()

            if (promptedThisSession) return
            if (nextCount < MIN_OPENS_BEFORE_FIRST_PROMPT) return

            val lastPromptOpen = prefs.getInt(KEY_LAST_PROMPT_OPEN, 0)
            val lastPromptMs = prefs.getLong(KEY_LAST_PROMPT_MS, 0L)
            val nowMs = System.currentTimeMillis()

            if (lastPromptOpen > 0) {
                val enoughOpens = (nextCount - lastPromptOpen) >= REPROMPT_OPEN_INTERVAL
                val enoughTime = (nowMs - lastPromptMs) >= REPROMPT_COOLDOWN_MS
                if (!enoughOpens || !enoughTime) {
                    return
                }
            }

            cancelPendingPrompt()
            val actRef = WeakReference(activity)
            val runnable = Runnable {
                val act = actRef.get() ?: return@Runnable
                if (act.isFinishing || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && act.isDestroyed)) {
                    return@Runnable
                }
                if (hasDeviceRated(act) || promptedThisSession) return@Runnable
                if (isBusyProvider()) return@Runnable

                promptedThisSession = true
                prefs.edit()
                    .putInt(KEY_LAST_PROMPT_OPEN, nextCount)
                    .putLong(KEY_LAST_PROMPT_MS, System.currentTimeMillis())
                    .apply()
                showRateUsDialog(act)
            }
            pendingRunnable = runnable
            mainHandler.postDelayed(runnable, SHOW_DELAY_MS)
        } catch (e: Exception) {
            Log.w(TAG, "onAppLaunched notice: ${e.message}")
        }
    }

    fun cancelPendingPrompt() {
        pendingRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRunnable = null
        try {
            activeDialogRef?.get()?.let { d -> if (d.isShowing) d.dismiss() }
        } catch (_: Exception) {}
        activeDialogRef = null
    }

    /**
     * Takes the user directly to BanterLore's Google Play Store rating section
     * and records that this device has rated.
     */
    fun openPlayStoreRating(context: Context) {
        markDeviceRated(context)
        val packageName = context.packageName
        // 1. Try opening directly inside the Google Play Store app at the reviews/rating place
        try {
            val playIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("market://details?id=$packageName&showAllReviews=true")
            ).apply {
                setPackage("com.android.vending")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            context.startActivity(playIntent)
            return
        } catch (_: Exception) {
            // Fall through to generic market URI
        }

        // 2. Fallback: generic market URI
        try {
            val marketIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("market://details?id=$packageName")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            context.startActivity(marketIntent)
            return
        } catch (_: Exception) {
            // Fall through to Play Store web page
        }

        // 3. Browser fallback directly to Play Store listing reviews section
        try {
            val webIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://play.google.com/store/apps/details?id=$packageName&showAllReviews=true")
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(webIntent)
        } catch (e: Exception) {
            Log.w(TAG, "Could not open Play Store rating page: ${e.message}")
        }
    }

    /**
     * Shows a BanterLore-branded "Rate Us" dialog that takes the user straight to Google Play.
     */
    fun showRateUsDialog(activity: Activity) {
        if (activity.isFinishing || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && activity.isDestroyed)) {
            return
        }
        try {
            activeDialogRef?.get()?.let { if (it.isShowing) it.dismiss() }
        } catch (_: Exception) {}

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)

        val rootCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(activity, 24), dp(activity, 26), dp(activity, 24), dp(activity, 20))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.parseColor("#1A1A24"), Color.parseColor("#101017"))
            ).apply {
                cornerRadius = dp(activity, 26).toFloat()
                setStroke(dp(activity, 1), Color.parseColor("#35FF2E54"))
            }
        }

        // BanterLore Logo Halo
        val logoContainer = LinearLayout(activity).apply {
            gravity = Gravity.CENTER
            val size = dp(activity, 72)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                bottomMargin = dp(activity, 14)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#1FFF2E54"))
                setStroke(dp(activity, 2), Color.parseColor("#66FF2E54"))
            }
        }
        val logoImage = ImageView(activity).apply {
            val imgSize = dp(activity, 48)
            layoutParams = LinearLayout.LayoutParams(imgSize, imgSize)
            setImageResource(R.drawable.banterlore_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "BanterLore Logo"
        }
        logoContainer.addView(logoImage)
        rootCard.addView(logoContainer)

        // 5 Golden Interactive Stars (tapping any star goes straight to Play Store rating)
        val starsRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(activity, 12)
            }
            setOnClickListener {
                dialog.dismiss()
                openPlayStoreRating(activity)
            }
        }
        for (i in 1..5) {
            val star = TextView(activity).apply {
                text = "★"
                setTextColor(Color.parseColor("#FBBF24"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
                setPadding(dp(activity, 4), 0, dp(activity, 4), 0)
            }
            starsRow.addView(star)
        }
        rootCard.addView(starsRow)

        // Title
        val titleView = TextView(activity).apply {
            text = "Enjoying BanterLore?"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(activity, 8)
            }
        }
        rootCard.addView(titleView)

        // Subtitle
        val messageView = TextView(activity).apply {
            text = "If you're loving BanterLore, please take a quick moment to rate us on Google Play. Your review helps our community grow!"
            setTextColor(Color.parseColor("#B8B8C7"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.CENTER
            setLineSpacing(dp(activity, 3).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(activity, 20)
            }
        }
        rootCard.addView(messageView)

        // Primary CTA Button: Rate on Google Play
        val rateBtn = TextView(activity).apply {
            text = "RATE ON GOOGLE PLAY"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
            letterSpacing = 0.05f
            gravity = Gravity.CENTER
            minHeight = dp(activity, 48)
            setPadding(dp(activity, 18), dp(activity, 14), dp(activity, 18), dp(activity, 14))
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#FE2C55"), Color.parseColor("#FF5838"))
            ).apply {
                cornerRadius = dp(activity, 16).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(activity, 10)
            }
            setOnClickListener {
                dialog.dismiss()
                openPlayStoreRating(activity)
            }
        }
        rootCard.addView(rateBtn)

        // Secondary Row: Maybe Later | Already Rated
        val secondaryRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val laterBtn = TextView(activity).apply {
            text = "Maybe Later"
            setTextColor(Color.parseColor("#9A9AA8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            minHeight = dp(activity, 48)
            setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 6))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                dialog.dismiss()
            }
        }

        val alreadyBtn = TextView(activity).apply {
            text = "Already Rated"
            setTextColor(Color.parseColor("#9A9AA8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            minHeight = dp(activity, 48)
            setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 6))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                markDeviceRated(activity)
                dialog.dismiss()
            }
        }

        secondaryRow.addView(laterBtn)
        secondaryRow.addView(alreadyBtn)
        rootCard.addView(secondaryRow)

        dialog.setContentView(rootCard)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val width = (activity.resources.displayMetrics.widthPixels * 0.88f).toInt()
            setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        activeDialogRef = WeakReference(dialog)
        dialog.show()
    }
}
