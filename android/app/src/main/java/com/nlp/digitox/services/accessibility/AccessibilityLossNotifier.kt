package com.nlp.digitox.services.accessibility

import android.content.Context
import android.util.Log
import com.nlp.digitox.R
import com.nlp.digitox.helpers.KeepAliveHelper
import com.nlp.digitox.helpers.device.NotificationHelper
import com.nlp.digitox.helpers.storage.SharedPrefsHelper

/**
 * Tells the user the moment blocking stops working, and keeps telling them.
 *
 * The previous implementation warned at most once every **six hours**, from a
 * ten-minute alarm — so in the worst case a user could lose a whole day of
 * blocking without ever being told. A throttle still belongs here (the warning
 * is an ongoing notification, so the point is not to spam), but the schedule is
 * front-loaded: the first alert is immediate, then every 15 minutes for the
 * first hour, every 2 hours up to six, and every 6 hours after that. An outage
 * that lasts minutes is noticed within minutes.
 *
 * The notification itself is ongoing and carries a one-tap re-enable action —
 * see [NotificationHelper.pushAccessibilityLostNotification].
 */
object AccessibilityLossNotifier {
    private const val TAG = "Digitox.AccessibilityLoss"

    private const val KEY_LOST_SINCE = "a11yLostSinceMs"
    private const val KEY_LAST_NOTIFIED = "a11yLastNotifiedMs"

    private const val MINUTE_MS = 60_000L
    private const val HOUR_MS = 60 * MINUTE_MS

    /**
     * Minimum gap between two alerts, widening as the outage drags on.
     *
     * Returns the gap that must elapse before the next alert is allowed, based
     * on how long the grant has already been missing.
     */
    private fun gapFor(lostForMs: Long): Long = when {
        lostForMs < HOUR_MS -> 15 * MINUTE_MS
        lostForMs < 6 * HOUR_MS -> 2 * HOUR_MS
        else -> 6 * HOUR_MS
    }

    /**
     * Records that the grant is gone and alerts the user if the current gap has
     * elapsed.
     *
     * Safe to call on every keep-alive tick and from the content observer: the
     * gap check makes repeated calls effectively free.
     */
    fun onLost(context: Context) {
        val now = System.currentTimeMillis()

        val lostSince = SharedPrefsHelper.getLong(context, KEY_LOST_SINCE, 0L)
            .takeIf { it > 0L }
            ?: now.also { SharedPrefsHelper.putLong(context, KEY_LOST_SINCE, it) }

        val lastNotified = SharedPrefsHelper.getLong(context, KEY_LAST_NOTIFIED, 0L)
        if (lastNotified != 0L && now - lastNotified < gapFor(now - lostSince)) return

        SharedPrefsHelper.putLong(context, KEY_LAST_NOTIFIED, now)

        runCatching { NotificationHelper.pushAccessibilityLostNotification(context) }
            .onFailure { Log.w(TAG, "onLost: notification failed (non-fatal)", it) }

        // The foreground notification is the always-visible surface; leaving it
        // saying "blocking active" would make the tray contradict itself.
        NotificationHelper.updateFgNotification(
            context,
            "Blocking paused — accessibility is off. Tap to fix.",
        )

        Log.w(TAG, "onLost: accessibility has been off for ${(now - lostSince) / MINUTE_MS}min")
    }

    /**
     * Clears the outage: dismisses the warning and puts the foreground
     * notification back to its healthy text.
     */
    fun clear(context: Context, healthyText: String) {
        val lostSince = SharedPrefsHelper.getLong(context, KEY_LOST_SINCE, 0L)
        val lastNotified = SharedPrefsHelper.getLong(context, KEY_LAST_NOTIFIED, 0L)

        // Nothing was ever reported — do not rewrite the FG text needlessly.
        if (lostSince == 0L && lastNotified == 0L) return

        SharedPrefsHelper.putLong(context, KEY_LOST_SINCE, 0L)
        SharedPrefsHelper.putLong(context, KEY_LAST_NOTIFIED, 0L)

        runCatching { NotificationHelper.cancelAccessibilityLostNotification(context) }
            .onFailure { Log.w(TAG, "clear: could not dismiss warning (non-fatal)", it) }

        NotificationHelper.updateFgNotification(context, healthyText)
        Log.d(TAG, "clear: accessibility is back, warning dismissed")
    }

    /** True when an outage is currently being reported. */
    fun isReporting(context: Context): Boolean =
        SharedPrefsHelper.getLong(context, KEY_LOST_SINCE, 0L) > 0L

    /** The foreground-notification text used when blocking is healthy again. */
    fun healthyText(context: Context): String =
        context.getString(R.string.app_blocker_running_notification_info)

    /**
     * Convenience wrapper for the keep-alive tick, the observer and the service
     * starts: heal first, and only escalate when healing is impossible.
     *
     * Clearing on success matters as much as reporting on failure. The warning
     * is `setOngoing(true)` so it cannot be swiped away — which means that when
     * the grant comes back on a path that never reaches the content observer (a
     * self-heal from the keep-alive tick, or a re-grant while our process was
     * dead), an un-cleared notification would sit in the tray forever telling
     * the user blocking is off when it is not. Every exit that ends healthy
     * dismisses it.
     *
     * @return true when the grant is (now) present.
     */
    fun healOrReport(context: Context): Boolean {
        if (AccessibilityHealer.healIfLost(context)) {
            clear(context, healthyText(context))
            return true
        }

        // Only warn if the grant was ever held. Otherwise this is a fresh
        // install that has not finished onboarding, not a regression.
        val wasEverActive = SharedPrefsHelper.getBoolean(
            context,
            KeepAliveHelper.PREF_KEY_ACCESSIBILITY_WAS_SEEN_ACTIVE,
            false,
        )
        if (wasEverActive) onLost(context)
        return false
    }
}
