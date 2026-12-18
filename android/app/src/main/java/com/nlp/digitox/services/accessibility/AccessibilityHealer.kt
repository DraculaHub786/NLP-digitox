package com.nlp.digitox.services.accessibility

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import com.nlp.digitox.helpers.KeepAliveHelper
import com.nlp.digitox.helpers.device.PermissionsHelper
import com.nlp.digitox.helpers.device.TamperProtection
import com.nlp.digitox.helpers.storage.SharedPrefsHelper

/**
 * Self-heal tier: restores this app's own accessibility grant after Android (or
 * an OEM cleaner) removes it on a force-stop.
 *
 * Android clears an app's entry from `ENABLED_ACCESSIBILITY_SERVICES` whenever
 * the process is force-stopped, and only the user — or a holder of
 * `WRITE_SECURE_SETTINGS` — can put it back. That permission cannot be requested
 * at runtime; the user grants it once over adb:
 *
 * ```
 * adb shell pm grant com.nlp.digitox android.permission.WRITE_SECURE_SETTINGS
 * ```
 *
 * Without it the class is inert and the app falls back to the instant,
 * escalating warning in [AccessibilityLossNotifier] — which is why healing is an
 * *upgrade*, never a requirement.
 *
 * ### The intent rule (deliberate, not incidental)
 *
 *  - A loss observed **while the process is alive** is treated as the user's own
 *    action, and is not reverted unless tamper protection is on. Fighting the
 *    user over their own switch is not a feature.
 *  - A loss **discovered on a fresh start** (the process died, so nothing
 *    observed the change) is involuntary — a force-stop or an OEM cleaner — and
 *    is healed.
 */
object AccessibilityHealer {
    private const val TAG = "Digitox.AccessibilityHealer"

    /** Set when a live observer saw the grant disappear — i.e. a user action. */
    const val PREF_USER_DISABLED: String = "accessibilityDisabledByUser"

    /**
     * Whether this install is allowed to repair its own grant.
     *
     * Cheap enough to call on every keep-alive tick (a permission check is a
     * local lookup, not a binder round trip).
     */
    fun canSelfHeal(context: Context): Boolean = runCatching {
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /**
     * Re-enables the service when the grant is gone and it is ours to restore.
     *
     * @return true when the service is (now) enabled.
     */
    fun healIfLost(context: Context): Boolean {
        if (PermissionsHelper.isAccessibilityServiceEnabled(context)) return true
        if (!canSelfHeal(context)) return false

        val wasSeenActive = SharedPrefsHelper.getBoolean(
            context,
            KeepAliveHelper.PREF_KEY_ACCESSIBILITY_WAS_SEEN_ACTIVE,
            false,
        )
        // Never granted: enabling it would be the app deciding for the user.
        if (!wasSeenActive) return false

        val userTurnedItOff =
            SharedPrefsHelper.getBoolean(context, PREF_USER_DISABLED, false)
        // An explicit user choice is respected — unless tamper protection is on,
        // in which case keeping the guard alive is the entire point.
        if (userTurnedItOff && !TamperProtection.isEnabled(context)) return false

        return runCatching {
            val me = ComponentName(context, DigitoxAccessibilityService::class.java)
            val resolver = context.contentResolver

            val current = Settings.Secure.getString(
                resolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()

            val entries = current.split(':').filter { it.isNotBlank() }
            val alreadyListed = entries.any {
                ComponentName.unflattenFromString(it) == me
            }

            if (!alreadyListed) {
                Settings.Secure.putString(
                    resolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    (entries + me.flattenToString()).joinToString(":"),
                )
            }
            Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)

            Log.i(TAG, "healIfLost: restored the accessibility grant")
            true
        }.onFailure {
            Log.w(TAG, "healIfLost: refused by the system", it)
        }.getOrDefault(false)
    }

    /** Records that a live observer saw the grant go away (a user action). */
    fun markUserDisabled(context: Context) =
        SharedPrefsHelper.putBoolean(context, PREF_USER_DISABLED, true)

    /** Records that the grant is present and healthy again. */
    fun markGrantHealthy(context: Context) {
        SharedPrefsHelper.putBoolean(context, PREF_USER_DISABLED, false)
        SharedPrefsHelper.putBoolean(
            context,
            KeepAliveHelper.PREF_KEY_ACCESSIBILITY_WAS_SEEN_ACTIVE,
            true,
        )
    }
}
