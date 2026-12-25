package com.nlp.digitox.services.accessibility

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.nlp.digitox.R
import com.nlp.digitox.helpers.device.PermissionsHelper

/**
 * Notices the accessibility grant disappearing **as it happens**.
 *
 * `ENABLED_ACCESSIBILITY_SERVICES` is a `Settings.Secure` row, so a
 * `ContentObserver` reports every change to it within milliseconds. That is the
 * difference between repairing/warning the moment an OEM cleaner removes the
 * grant and noticing it up to ten minutes later (the old alarm-driven check).
 *
 * ### Who caused the loss?
 *
 * A loss that arrives through this observer used to be *assumed* to be the
 * user's own doing — "the process was alive, so it cannot have been a
 * force-stop". That assumption is false on OEM builds: their battery/cleaner
 * services revoke the grant while the app is still running, so the old code
 * recorded a user action, disarmed [AccessibilityHealer] for ever, and left the
 * user to re-grant by hand every few minutes.
 *
 * Instead we now ask the only witness that can tell the two apart — the
 * foreground app. If the Settings app is in front, the user really did flip the
 * switch; if not, the system/OEM did, and the grant is silently restored.
 * Either way the loss is **repaired** before anything is reported (see
 * [AccessibilityLossNotifier.healOrReport]); the classification only affects
 * diagnostics ([AccessibilityHealer.markUserDisabled]) because healing is
 * unconditional now.
 *
 * Lives inside the already-running foreground tracker service, so registering it
 * costs no extra process.
 */
class AccessibilityGrantObserver(
    private val context: Context,
    handler: Handler = Handler(Looper.getMainLooper()),
) : ContentObserver(handler) {

    private val grantUri: Uri =
        Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)

    private var registered = false

    fun register() {
        if (registered) return
        runCatching {
            context.contentResolver.registerContentObserver(grantUri, false, this)
            registered = true
            Log.d(TAG, "register: watching the accessibility grant")
        }.onFailure {
            Log.w(TAG, "register: could not watch the grant (non-fatal)", it)
        }
    }

    fun unregister() {
        if (!registered) return
        runCatching { context.contentResolver.unregisterContentObserver(this) }
        registered = false
    }

    override fun onChange(selfChange: Boolean) = evaluate()

    /**
     * A change was observed while this process was alive.
     *
     * Classifies the loss (user vs system) for diagnostics, then heals or
     * reports. The heal is not conditional on the classification.
     */
    fun evaluate() {
        if (PermissionsHelper.isAccessibilityServiceEnabled(context)) {
            markHealthy()
            return
        }

        if (isUserInitiatedLoss()) {
            // They really did flip the switch — record it, then put it back
            // anyway if we are allowed to (the "always granted" contract).
            AccessibilityHealer.markUserDisabled(context)
        }

        AccessibilityLossNotifier.healOrReport(context)
    }

    /**
     * Startup check — deliberately **not** [evaluate].
     *
     * On a cold start we did not observe anything; if the grant is missing it is
     * because the process was killed (a force-stop or an OEM cleaner), which is
     * exactly the involuntary case [AccessibilityHealer] exists to repair.
     */
    fun onProcessStart() {
        if (PermissionsHelper.isAccessibilityServiceEnabled(context)) {
            markHealthy()
            return
        }

        // Not `markUserDisabled`: we did not see this happen.
        AccessibilityLossNotifier.healOrReport(context)
    }

    private fun markHealthy() {
        AccessibilityHealer.markGrantHealthy(context)
        AccessibilityLossNotifier.clear(
            context,
            context.getString(R.string.app_blocker_running_notification_info),
        )
    }

    /**
     * True when the Settings app was the last thing in front, i.e. the user was
     * on the accessibility screen when the grant vanished.
     *
     * Usage access is the only public way to see the foreground package from a
     * `ContentObserver`; when it is unavailable (or the query throws) the answer
     * is `false`, which biases towards healing — the outcome the user asked for.
     */
    private fun isUserInitiatedLoss(): Boolean = runCatching {
        val usageStats =
            context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
                ?: return false

        val now = System.currentTimeMillis()
        val events = usageStats.queryEvents(now - FOREGROUND_LOOKBACK_MS, now)
        val event = UsageEvents.Event()
        var lastForegroundPackage: String? = null

        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            // ACTIVITY_RESUMED is the API 29 name for the old
            // MOVE_TO_FOREGROUND and shares its value, so this single check
            // covers API 26-28 events too. Referencing the deprecated constant
            // as well only produced a compiler warning.
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) {
                lastForegroundPackage = event.packageName
            }
        }

        lastForegroundPackage?.let(::isSettingsPackage) == true
    }.onFailure {
        Log.w(TAG, "isUserInitiatedLoss: usage query failed, treating loss as system-initiated", it)
    }.getOrDefault(false)

    private fun isSettingsPackage(packageName: String): Boolean =
        packageName == SETTINGS_PACKAGE || packageName.endsWith(".settings")

    private companion object {
        const val TAG = "Digitox.AccessibilityGrantObserver"

        /** How far back the foreground check looks — the observer fires within ms. */
        const val FOREGROUND_LOOKBACK_MS: Long = 15_000L

        const val SETTINGS_PACKAGE: String = "com.android.settings"
    }
}
