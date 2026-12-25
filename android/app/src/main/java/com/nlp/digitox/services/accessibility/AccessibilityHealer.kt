package com.nlp.digitox.services.accessibility

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log
import com.nlp.digitox.helpers.KeepAliveHelper
import com.nlp.digitox.helpers.device.PermissionsHelper
import com.nlp.digitox.helpers.storage.SharedPrefsHelper

/**
 * Self-heal tier: restores this app's own accessibility grant after Android (or
 * an OEM cleaner) removes it on a force-stop / memory pressure.
 *
 * Android clears an app's entry from `ENABLED_ACCESSIBILITY_SERVICES` whenever
 * the process is force-stopped or the OEM "cleaner" reclaims it, and only the
 * user — or a holder of `WRITE_SECURE_SETTINGS` — can put it back. That
 * permission cannot be requested at runtime; the user grants it once:
 *
 * ```
 * adb shell pm grant com.nlp.digitox android.permission.WRITE_SECURE_SETTINGS
 * ```
 *
 * Without it the class is inert and the app falls back to the instant warning
 * in [AccessibilityLossNotifier] — which is why healing has always been an
 * *upgrade*, never a requirement.
 *
 * ## Healing is unconditional (the "always granted" contract)
 *
 * The previous implementation refused to heal whenever a loss had been
 * observed while our process was alive, on the theory that "the user must have
 * done it". That theory is wrong on OEM builds: the battery/cleaner service
 * revokes the grant *while the app is running*, which set the
 * `accessibilityDisabledByUser` flag and then made [healIfLost] return false
 * for ever — the exact "permission turns itself off every few minutes and has
 * to be re-granted by hand" symptom.
 *
 * Now the flag is diagnostic only (it records that the Settings screen was in
 * front when the loss was noticed — see
 * [AccessibilityGrantObserver.isUserInitiatedLoss]) and never gates healing:
 * if the grant was ever held and we have the permission to write it back, we
 * write it back, whatever the cause. Tamper protection keeps working exactly
 * as before.
 *
 * ### The only refusal left
 *
 * A grant that has **never** been seen active is not healed: enabling an
 * accessibility service for a user who never asked for it would be the app
 * deciding for them (and would break the onboarding flow).
 */
object AccessibilityHealer {
    private const val TAG = "Digitox.AccessibilityHealer"

    /** Set when a loss was attributed to the user (Settings was in front). Diagnostic. */
    const val PREF_USER_DISABLED: String = "accessibilityDisabledByUser"

    /** Timestamp of the last restore attempt, used to collapse rapid retries. */
    private const val PREF_LAST_HEAL_AT: String = "accessibilityLastHealAtMs"

    /** Minimum gap between two restore writes (the observer fires more than once). */
    private const val MIN_HEAL_GAP_MS: Long = 2_000L

    /**
     * Whether this install is allowed to repair its own grant.
     *
     * Cheap enough to call on every keep-alive tick and every heartbeat: a
     * permission check is a local lookup, not a binder round trip.
     */
    fun canSelfHeal(context: Context): Boolean = runCatching {
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** True when the grant has been held at least once on this install. */
    fun wasEverGranted(context: Context): Boolean = SharedPrefsHelper.getBoolean(
        context,
        KeepAliveHelper.PREF_KEY_ACCESSIBILITY_WAS_SEEN_ACTIVE,
        false,
    )

    /**
     * Re-enables the service when the grant is gone and it is ours to restore.
     *
     * @return true when the service is (now) enabled.
     */
    fun healIfLost(context: Context): Boolean {
        if (PermissionsHelper.isAccessibilityServiceEnabled(context)) return true
        if (!canSelfHeal(context)) return false
        // Never granted: enabling it would be the app deciding for the user.
        if (!wasEverGranted(context)) return false
        if (throttled(context)) return false

        return writeGrant(context)
    }

    /**
     * Writes our component back into `ENABLED_ACCESSIBILITY_SERVICES` and
     * flips `ACCESSIBILITY_ENABLED` to 1.
     *
     * `AccessibilityManagerService` watches that `Settings.Secure` row, so the
     * write is what makes the system re-bind the service — no `startService()`
     * call (which would only create an unbound zombie, see
     * `KeepAliveHelper.monitorAccessibilityService`).
     */
    private fun writeGrant(context: Context): Boolean {
        SharedPrefsHelper.putLong(context, PREF_LAST_HEAL_AT, System.currentTimeMillis())

        val healed = runCatching {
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

            // Read it back: a write can be accepted and still be ignored by a
            // reluctant OEM settings provider, and a false "healed" would
            // suppress the outage warning the user needs to see.
            PermissionsHelper.isAccessibilityServiceEnabled(context)
        }.onFailure {
            Log.w(TAG, "healIfLost: refused by the system", it)
        }.getOrDefault(false)

        if (healed) {
            // The grant is back. The diagnostic flag no longer describes reality.
            clearUserDisabled(context)
            Log.i(TAG, "healIfLost: restored the accessibility grant")
        }
        return healed
    }

    /** Collapses the burst of observer callbacks a single restore write provokes. */
    private fun throttled(context: Context): Boolean {
        val last = SharedPrefsHelper.getLong(context, PREF_LAST_HEAL_AT, 0L)
        if (last <= 0L) return false
        val elapsed = System.currentTimeMillis() - last
        return elapsed in 0 until MIN_HEAL_GAP_MS
    }

    /** Records that a live observer saw the grant go away (diagnostics only). */
    fun markUserDisabled(context: Context) =
        SharedPrefsHelper.putBoolean(context, PREF_USER_DISABLED, true)

    /** Drops the diagnostic flag. */
    fun clearUserDisabled(context: Context) =
        SharedPrefsHelper.putBoolean(context, PREF_USER_DISABLED, false)

    /** Records that the grant is present and healthy again. */
    fun markGrantHealthy(context: Context) {
        clearUserDisabled(context)
        SharedPrefsHelper.putBoolean(
            context,
            KeepAliveHelper.PREF_KEY_ACCESSIBILITY_WAS_SEEN_ACTIVE,
            true,
        )
    }
}
