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
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.banterlore.app.R
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability

/**
 * Manages Google Play In-App Updates and prompts the user with a custom
 * BanterLore-branded dialog when a new version is available on Google Play.
 */
object PlayStoreUpdateManager {
    private const val TAG = "PlayStoreUpdate"
    const val PLAY_UPDATE_REQUEST_CODE = 9012

    private var appUpdateManager: AppUpdateManager? = null
    private var installStateUpdatedListener: InstallStateUpdatedListener? = null
    private var hasPromptedThisSession = false
    private var lastCheckElapsedMs = 0L
    private const val CHECK_COOLDOWN_MS = 60_000L

    private fun dp(context: Context, value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            context.resources.displayMetrics
        ).toInt()
    }

    /**
     * Checks Google Play for any available update.
     */
    fun checkForUpdates(activity: Activity) {
        try {
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastCheckElapsedMs > 0L && now - lastCheckElapsedMs < CHECK_COOLDOWN_MS) {
                return
            }
            lastCheckElapsedMs = now
            val manager = appUpdateManager ?: AppUpdateManagerFactory.create(activity.applicationContext).also {
                appUpdateManager = it
            }

            if (installStateUpdatedListener == null) {
                installStateUpdatedListener = InstallStateUpdatedListener { state ->
                    if (state.installStatus() == InstallStatus.DOWNLOADED) {
                        showCompleteUpdatePrompt(activity, manager)
                    }
                }
                manager.registerListener(installStateUpdatedListener!!)
            }

            manager.appUpdateInfo.addOnSuccessListener { appUpdateInfo: AppUpdateInfo ->
                val availability = appUpdateInfo.updateAvailability()
                Log.d(TAG, "Play Store Update Availability: $availability, availableVersionCode: ${appUpdateInfo.availableVersionCode()}")

                if (availability == UpdateAvailability.UPDATE_AVAILABLE && !hasPromptedThisSession) {
                    hasPromptedThisSession = true
                    showUpdateAvailableDialog(activity, manager, appUpdateInfo)
                }
            }.addOnFailureListener { exception ->
                Log.d(TAG, "Play update check info: ${exception.message}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error checking Play Store updates: ${e.message}")
        }
    }

    /**
     * Shows a richly styled BanterLore update dialog with the BanterLore logo and feature highlights.
     */
    private fun showUpdateAvailableDialog(
        activity: Activity,
        manager: AppUpdateManager,
        appUpdateInfo: AppUpdateInfo
    ) {
        if (activity.isFinishing || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && activity.isDestroyed)) {
            return
        }

        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.setCancelable(true)

        val rootCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(activity, 24), dp(activity, 26), dp(activity, 24), dp(activity, 20))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(activity, 22).toFloat()
                setStroke(dp(activity, 1), Color.parseColor("#E5E7EB"))
            }
        }

        // Logo Container
        val logoContainer = LinearLayout(activity).apply {
            gravity = Gravity.CENTER
            val size = dp(activity, 70)
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                bottomMargin = dp(activity, 14)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#F3F4F6"))
                setStroke(dp(activity, 1), Color.parseColor("#E5E7EB"))
            }
        }
        val logoImage = ImageView(activity).apply {
            val imgSize = dp(activity, 46)
            layoutParams = LinearLayout.LayoutParams(imgSize, imgSize)
            setImageResource(R.drawable.banterlore_logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "BanterLore Logo"
        }
        logoContainer.addView(logoImage)
        rootCard.addView(logoContainer)

        // Pill Badge: "UPDATE AVAILABLE"
        val badgeView = TextView(activity).apply {
            text = "UPDATE AVAILABLE"
            setTextColor(Color.parseColor("#111827"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            letterSpacing = 0.08f
            setPadding(dp(activity, 12), dp(activity, 4), dp(activity, 12), dp(activity, 4))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 50).toFloat()
                setColor(Color.parseColor("#F3F4F6"))
                setStroke(dp(activity, 1), Color.parseColor("#E5E7EB"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(activity, 12)
            }
        }
        rootCard.addView(badgeView)

        // Title
        val titleView = TextView(activity).apply {
            text = "New BanterLore Update"
            setTextColor(Color.parseColor("#111827"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(activity, 8)
            }
        }
        rootCard.addView(titleView)

        // Subtitle description
        val messageView = TextView(activity).apply {
            text = "A newer version of BanterLore is available on Google Play with improvements and fixes:"
            setTextColor(Color.parseColor("#374151"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.CENTER
            setLineSpacing(dp(activity, 3).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(activity, 16)
            }
        }
        rootCard.addView(messageView)

        // Feature Highlights Box
        val featuresBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 12))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 14).toFloat()
                setColor(Color.parseColor("#F9FAFB"))
                setStroke(dp(activity, 1), Color.parseColor("#E5E7EB"))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(activity, 20)
            }
        }

        val features = listOf(
            "•  Native HD Livestreams, Rooms & Together multi-guest",
            "•  Multi-photo posts, words & improved camera studio",
            "•  Faster chats, smoother playback & reliability fixes"
        )
        features.forEachIndexed { idx, feat ->
            val featRow = TextView(activity).apply {
                text = feat
                setTextColor(Color.parseColor("#1F2937"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx < features.lastIndex) bottomMargin = dp(activity, 7)
                }
            }
            featuresBox.addView(featRow)
        }
        rootCard.addView(featuresBox)

        // Primary CTA Button: Update Now
        val updateBtn = TextView(activity).apply {
            text = "Update on Google Play"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(activity, 48)
            setPadding(dp(activity, 18), dp(activity, 14), dp(activity, 18), dp(activity, 14))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#111827"))
                cornerRadius = dp(activity, 14).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(activity, 10)
            }
            setOnClickListener {
                dialog.dismiss()
                var startedInAppFlow = false
                try {
                    if (appUpdateInfo.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)) {
                        manager.startUpdateFlowForResult(
                            appUpdateInfo,
                            AppUpdateType.FLEXIBLE,
                            activity,
                            PLAY_UPDATE_REQUEST_CODE
                        )
                        startedInAppFlow = true
                    } else if (appUpdateInfo.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)) {
                        manager.startUpdateFlowForResult(
                            appUpdateInfo,
                            AppUpdateType.IMMEDIATE,
                            activity,
                            PLAY_UPDATE_REQUEST_CODE
                        )
                        startedInAppFlow = true
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to start Play in-app flow, falling back to Play Store link: ${e.message}")
                }

                if (!startedInAppFlow) {
                    openPlayStorePage(activity)
                }
            }
        }
        rootCard.addView(updateBtn)

        // Secondary Button: Later
        val laterBtn = TextView(activity).apply {
            text = "Maybe Later"
            setTextColor(Color.parseColor("#4B5563"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            minHeight = dp(activity, 48)
            setPadding(dp(activity, 16), dp(activity, 10), dp(activity, 16), dp(activity, 6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                dialog.dismiss()
            }
        }
        rootCard.addView(laterBtn)

        dialog.setContentView(rootCard)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val width = (activity.resources.displayMetrics.widthPixels * 0.88f).toInt()
            setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }

    /**
     * Prompts the user to complete the installation after a background download completes.
     */
    private fun showCompleteUpdatePrompt(activity: Activity, manager: AppUpdateManager) {
        if (activity.isFinishing || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && activity.isDestroyed)) return
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val rootCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(activity, 24), dp(activity, 24), dp(activity, 24), dp(activity, 20))
            background = GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = dp(activity, 22).toFloat()
                setStroke(dp(activity, 1), Color.parseColor("#E5E7EB"))
            }
        }
        val logoImage = ImageView(activity).apply {
            val imgSize = dp(activity, 46)
            layoutParams = LinearLayout.LayoutParams(imgSize, imgSize).apply {
                bottomMargin = dp(activity, 12)
            }
            setImageResource(R.drawable.banterlore_logo)
            contentDescription = "BanterLore Logo"
        }
        rootCard.addView(logoImage)

        val titleView = TextView(activity).apply {
            text = "Update Ready to Install"
            setTextColor(Color.parseColor("#111827"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 8) }
        }
        rootCard.addView(titleView)

        val msgView = TextView(activity).apply {
            text = "The latest BanterLore update has finished downloading. Restart now to install."
            setTextColor(Color.parseColor("#374151"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            gravity = Gravity.CENTER
            setLineSpacing(dp(activity, 3).toFloat(), 1f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(activity, 18) }
        }
        rootCard.addView(msgView)

        val restartBtn = TextView(activity).apply {
            text = "Restart & Install"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER
            minHeight = dp(activity, 48)
            setPadding(dp(activity, 18), dp(activity, 13), dp(activity, 18), dp(activity, 13))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#111827"))
                cornerRadius = dp(activity, 14).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                dialog.dismiss()
                manager.completeUpdate()
            }
        }
        rootCard.addView(restartBtn)

        dialog.setContentView(rootCard)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            val width = (activity.resources.displayMetrics.widthPixels * 0.86f).toInt()
            setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }

    /**
     * Directly opens the BanterLore listing on the Google Play Store app or browser.
     */
    fun openPlayStorePage(context: Context) {
        val packageName = context.packageName
        try {
            val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
            context.startActivity(marketIntent)
        } catch (e: Exception) {
            val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$packageName")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(webIntent)
        }
    }

    /**
     * Clean up listeners when activity is destroyed.
     */
    fun unregister(activity: Activity) {
        try {
            installStateUpdatedListener?.let {
                appUpdateManager?.unregisterListener(it)
            }
        } catch (e: Exception) {
            // ignore
        } finally {
            installStateUpdatedListener = null
        }
    }
}
