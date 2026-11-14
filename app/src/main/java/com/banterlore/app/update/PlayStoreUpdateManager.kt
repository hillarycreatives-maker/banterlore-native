package com.banterlore.app.update

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import android.widget.Toast
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability

/**
 * Manages Google Play In-App Updates and prompts the user when a new version
 * is available on the Play Store, taking them directly to the store page or
 * initiating the in-app update flow.
 */
object PlayStoreUpdateManager {
    private const val TAG = "PlayStoreUpdate"
    const val PLAY_UPDATE_REQUEST_CODE = 9012

    private var appUpdateManager: AppUpdateManager? = null
    private var installStateUpdatedListener: InstallStateUpdatedListener? = null
    private var hasPromptedThisSession = false

    /**
     * Checks Google Play for any available update.
     */
    fun checkForUpdates(activity: Activity) {
        try {
            val manager = appUpdateManager ?: AppUpdateManagerFactory.create(activity).also {
                appUpdateManager = it
            }

            // Register listener for flexible download completion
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
     * Shows a polished dialog notifying the user about the new update on Google Play.
     */
    private fun showUpdateAvailableDialog(
        activity: Activity,
        manager: AppUpdateManager,
        appUpdateInfo: AppUpdateInfo
    ) {
        if (activity.isFinishing || (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && activity.isDestroyed)) {
            return
        }

        AlertDialog.Builder(activity)
            .setTitle("Update Available on Google Play")
            .setMessage("A new version of BanterLore is available! Update now to experience new Facebook-style photo posts, livestream picture-in-picture mode, and performance improvements.")
            .setPositiveButton("Update on Play Store") { dialog, _ ->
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
            .setNegativeButton("Later") { dialog, _ ->
                dialog.dismiss()
            }
            .setCancelable(true)
            .show()
    }

    /**
     * Prompts the user to complete the installation after a background download completes.
     */
    private fun showCompleteUpdatePrompt(activity: Activity, manager: AppUpdateManager) {
        if (activity.isFinishing) return
        AlertDialog.Builder(activity)
            .setTitle("Update Downloaded")
            .setMessage("The update for BanterLore has been downloaded. Restart the app now to finish installing.")
            .setPositiveButton("Restart & Install") { _, _ ->
                manager.completeUpdate()
            }
            .setNegativeButton("Later", null)
            .show()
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
            // Fallback to web browser if Play Store app is not installed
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
