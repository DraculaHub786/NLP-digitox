package com.nlp.digitox.services.accessibility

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
 * difference between warning a user the moment a battery cleaner force-stops the
 * app and warning them up to ten minutes later (the old alarm-driven check).
 *
 * It is also the only place that can tell a *user-initiated* disable apart from
 * an involuntary one: a force-stop kills this observer along with the process,
 * so if it fires we know the change happened while we were alive.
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
     * The **only** entry point that may classify a missing grant as a user
     * action.
     *
     * A change to the row while this process is alive cannot be a force-stop —
     * a force-stop would have killed us before the row changed. So the user (or
     * the system acting for them) did it, and that intent is recorded before any
     * heal is attempted.
     */
    fun evaluate() {
        if (PermissionsHelper.isAccessibilityServiceEnabled(context)) {
            markHealthy()
            return
        }

        AccessibilityHealer.markUserDisabled(context)
        AccessibilityLossNotifier.healOrReport(context)
    }

    /**
     * Startup check — deliberately **not** [evaluate].
     *
     * On a cold start we did not observe anything; if the grant is missing it is
     * because the process was killed (a force-stop or an OEM cleaner), which is
     * exactly the involuntary case [AccessibilityHealer] exists to repair.
     * Marking it as a user action here — which the one-argument `evaluate()` used
     * to do — permanently disarmed the self-heal tier for every user who had
     * ever been force-stopped once, i.e. the only users it was built for.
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

    private companion object {
        const val TAG = "Digitox.AccessibilityGrantObserver"
    }
}
