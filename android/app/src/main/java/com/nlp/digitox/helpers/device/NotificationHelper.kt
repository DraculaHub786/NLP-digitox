
package com.nlp.digitox.helpers.device

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service.NOTIFICATION_SERVICE
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import com.nlp.digitox.AppConstants
import com.nlp.digitox.R
import com.nlp.digitox.enums.DndWakeLock
import com.nlp.digitox.helpers.storage.SharedPrefsHelper
import com.nlp.digitox.services.accessibility.DigitoxAccessibilityService
import com.nlp.digitox.utils.AppUtils
import com.nlp.digitox.utils.ThreadUtils.runOnMainThread

/**
 * NotificationHelper provides utility methods for managing notification channels and permissions
 * in an Android application.
 * It includes functionalities to register notification channels and request notification permissions.
 */
object NotificationHelper {
    private const val TAG = "Digitox.NotificationHelper"

    // Channel ids delegate to [NotificationChannels], which owns the versioned
    // ids and the sound. Keeping these names means no call site had to change
    // when the ids were re-versioned — see NotificationChannels.SCHEMA.
    const val CRITICAL_CHANNEL_ID: String = NotificationChannels.CRITICAL
    const val FOCUS_CHANNEL_ID: String = NotificationChannels.FOCUS
    const val BEDTIME_CHANNEL_ID: String = NotificationChannels.BEDTIME
    const val NOTIFICATION_BATCHING_CHANNEL_ID: String = NotificationChannels.BATCHING
    private const val SERVICE_CHANNEL_ID: String = NotificationChannels.SERVICE
    const val USAGE_REMINDERS_CHANNEL_ID: String = NotificationChannels.USAGE_REMINDERS

    /** Reused by [updateFgNotification] to rewrite the tracker notification. */
    private const val ACCESSIBILITY_LOST_NOTIFICATION_ID = 302
    private const val OVERLAY_DENIED_NOTIFICATION_ID = 301

    /**
     * `Settings.ACTION_ACCESSIBILITY_DETAILS_SETTINGS`, spelled out.
     *
     * The constant is missing from several compile SDKs even though the action
     * string itself has been stable since API 26 — which is this app's minSdk.
     */
    private const val ACTION_ACCESSIBILITY_DETAILS =
        "android.settings.ACCESSIBILITY_DETAILS_SETTINGS"

    /**
     * Creates every channel the app uses.
     *
     * Delegates to [NotificationChannels.registerAll] so the sound is applied
     * by one code path. Before this, only the Dart `scheduled_reminders_v4`
     * channel carried the app's own sound; everything created here fell through
     * to the system default, and channel ids were unversioned — so a fixed
     * sound could never reach a device that had already created the channel.
     */
    fun registerNotificationChannels(context: Context) {
        NotificationChannels.registerAll(context)
    }

    /**
     * Builds and returns a notification for a foreground service with the specified content.
     *
     * @param context The application context used to access system services.
     * @param content The content text of the notification.
     * @return A Notification object representing the foreground service notification.
     */
    fun buildFgServiceNotification(context: Context, content: String?): Notification {
        return NotificationCompat.Builder(context, SERVICE_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setOngoing(true)
            .setAutoCancel(true)
            .setContentTitle(context.getString(R.string.service_running_notification_title))
            .setContentIntent(AppUtils.getPendingIntentForDigitoxUri(context))
            .setContentText(content)
            .build()
    }

    /**
     * Displays a notification that prompts the user to enable overlay permission.
     */
    fun pushAskOverlayPermissionNotification(
        context: Context,
    ) {
        val notificationManager =
            context.getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        val permissionIntent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)

        permissionIntent.setData("package:${context.packageName}".toUri())
        val pendingIntent = PendingIntent.getActivity(
            context.applicationContext,
            0,
            permissionIntent,
            PendingIntent.FLAG_IMMUTABLE
        )

        val msg = context.getString(R.string.overlay_permission_denied_notification_info)
        notificationManager.notify(
            OVERLAY_DENIED_NOTIFICATION_ID,
            NotificationCompat.Builder(
                context,
                CRITICAL_CHANNEL_ID
            )
                .setSmallIcon(R.mipmap.ic_launcher)
                .setAutoCancel(true)
                .setContentTitle(context.getString(R.string.overlay_permission_denied_notification_title))
                .setContentText(msg)
                .setContentIntent(pendingIntent)
                .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
                .addAction(
                    0, // No icon = text-only button
                    "Allow",
                    pendingIntent
                )
                .build()
        )
    }

    /**
     * Warns that the Accessibility grant has been lost.
     *
     * Android removes a service from `ENABLED_ACCESSIBILITY_SERVICES` whenever
     * the app is force-stopped (and some OEM battery managers do the same), and
     * nothing in the app can put it back — only the user can. Blocking and app
     * usage tracking are dead until they do, so this is a Critical-channel
     * notification that opens the app, where the dashboard card offers the
     * one-tap re-enable.
     */
    fun pushAccessibilityLostNotification(context: Context) {
        val notificationManager =
            context.getSystemService(NOTIFICATION_SERVICE) as NotificationManager

        val msg =
            "Digitox has lost its Accessibility permission, so website and " +
                "short-form blocking is off. Tap to turn it back on."

        notificationManager.notify(
            ACCESSIBILITY_LOST_NOTIFICATION_ID,
            NotificationCompat.Builder(context, CRITICAL_CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                // Ongoing until the grant is back: swiping this away would
                // otherwise erase the only visible sign that blocking is off.
                .setOngoing(true)
                .setAutoCancel(false)
                .setContentTitle("Blocking is off")
                .setContentText(msg)
                .setContentIntent(AppUtils.getPendingIntentForDigitoxUri(context))
                .setStyle(NotificationCompat.BigTextStyle().bigText(msg))
                .addAction(
                    0,
                    "Turn on",
                    PendingIntent.getActivity(
                        context.applicationContext,
                        ACCESSIBILITY_LOST_NOTIFICATION_ID,
                        accessibilityReenableIntent(context),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
                .build(),
        )
    }

    /**
     * Intent landing on Digitox's own Accessibility detail page where the
     * platform supports that deep link, falling back to the accessibility list.
     *
     * The deep link only exists on newer builds/OEMs, so it is resolved rather
     * than assumed: launching an activity that is not there throws inside a
     * notification action, where nothing can surface the failure to the user.
     */
    fun accessibilityReenableIntent(context: Context): Intent {
        val component = ComponentName(context, DigitoxAccessibilityService::class.java)
        val details = Intent(ACTION_ACCESSIBILITY_DETAILS)
            .putExtra(Intent.EXTRA_COMPONENT_NAME, component.flattenToString())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        return if (details.resolveActivity(context.packageManager) != null) {
            details
        } else {
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    /**
     * Rewrites the persistent foreground notification in place — same id, so no
     * duplicate entry and no extra permission — letting the tray say "blocking
     * paused" instead of claiming everything is fine.
     */
    fun updateFgNotification(context: Context, text: String) {
        runCatching {
            val manager =
                context.getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(
                AppConstants.TRACKER_SERVICE_NOTIFICATION_ID,
                buildFgServiceNotification(context, text),
            )
        }.onFailure { Log.w(TAG, "updateFgNotification: failed (non-fatal)", it) }
    }

    /** Dismisses the "blocking is off" warning once the grant is back. */
    fun cancelAccessibilityLostNotification(context: Context) {
        runCatching {
            val manager =
                context.getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(ACCESSIBILITY_LOST_NOTIFICATION_ID)
        }
    }

    /**
     * Toggles the Do Not Disturb (DND) mode on or off based on the provided flag.
     *
     * @param context     The application context used to access system services.
     * @param featureLock     The feature which is requesting to toggle dnd.
     * @param shouldStart If true, enables DND mode; if false, disables it.
     */
    fun toggleDnd(
        context: Context,
        featureLock: DndWakeLock,
        shouldStart: Boolean,
    ) {
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        // Check if permission for DND mode is granted
        if (notificationManager.isNotificationPolicyAccessGranted) {
            if (shouldStart) {

                /// Return if dnd lock is not free
                val currentLock = SharedPrefsHelper.getSetDndWakeLock(context, null)
                if (currentLock != DndWakeLock.NONE && currentLock != featureLock) {
                    showDndLockToast(context, currentLock)
                    return
                }

                /// Otherwise start DND
                notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                SharedPrefsHelper.getSetDndWakeLock(context, featureLock)
                Log.d(TAG, "toggleDnd: DND mode started by $featureLock")
            } else {
                /// Return if dnd is being utilized by another feature but requested by another feature
                val currentLock = SharedPrefsHelper.getSetDndWakeLock(context, null)
                if (currentLock != featureLock) {
                    showDndLockToast(context, currentLock)
                    return
                }

                notificationManager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
                SharedPrefsHelper.getSetDndWakeLock(context, DndWakeLock.NONE)
                Log.d(TAG, "toggleDnd: DND mode stopped by $featureLock")
            }
        } else {
            Log.d(TAG, "toggleDnd: Do not have permission to modify DND mode")
        }
    }


    private fun showDndLockToast(
        context: Context,
        currentLock: DndWakeLock,
    ) {
        val feature = when (currentLock) {
            DndWakeLock.FOCUS_MODE -> context.getString(R.string.app_paused_restriction_focus_mode)
            DndWakeLock.BEDTIME_MODE -> context.getString(R.string.app_paused_restriction_bedtime_mode)
            else -> ""
        }

        if (feature.isNotEmpty()) {
            runOnMainThread {
                Toast.makeText(
                    context,
                    context.getString(R.string.toast_dnd_utilized_by_feature, feature),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
