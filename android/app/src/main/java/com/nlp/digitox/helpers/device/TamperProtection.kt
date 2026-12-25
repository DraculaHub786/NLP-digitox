package com.nlp.digitox.helpers.device

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.util.Log
import com.nlp.digitox.helpers.storage.SharedPrefsHelper
import com.nlp.digitox.receivers.DeviceAdminReceiver

/**
 * Tamper protection, without the app ever being a Device Administrator.
 *
 * The old design activated a [DeviceAdminReceiver] purely as an on/off flag —
 * its only policy was `force-lock`, and `lockNow()` was never called. That flag
 * is not free: banking and RASP SDKs enumerate
 * `DevicePolicyManager.getActiveAdmins()` and treat any non-MDM entry as a risk
 * signal, so the app was being flagged by payment apps for a permission that
 * did nothing.
 *
 * The flag is still wanted (it gates the Settings-screen guard), so it lives
 * here as a plain preference, and enforcement moves to
 * [com.nlp.digitox.services.accessibility.TamperGuard], which runs inside the
 * accessibility service the app already depends on.
 *
 * An app can remove its own admin role silently but **cannot** re-add it
 * without a user dialog, so "admin only while no payment app is open" is not
 * possible — dropping the role entirely is the only fix.
 */
object TamperProtection {
    private const val TAG = "Digitox.TamperProtection"

    /**
     * Whether tamper protection is on.
     *
     * Lives in the `UniquePrefs` box, which is the box the accessibility
     * service already listens on — so toggling it takes effect immediately
     * rather than on the next service start.
     */
    const val PREF_KEY_ENABLED: String = "tamperProtectionEnabled"

    /**
     * One-time marker: the legacy Device Admin role has been migrated away.
     *
     * Separate from [PREF_KEY_ENABLED] because the migration must run exactly
     * once, while the flag itself can be toggled freely afterwards.
     */
    private const val PREF_KEY_LEGACY_ADMIN_MIGRATED: String = "tamperLegacyAdminMigrated"

    fun isEnabled(context: Context): Boolean =
        SharedPrefsHelper.getBoolean(context, PREF_KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) =
        SharedPrefsHelper.putBoolean(context, PREF_KEY_ENABLED, enabled)

    /**
     * Drops the legacy Device Admin role for anyone who still has it, keeping
     * tamper protection on.
     *
     * Order matters: the preference is set **before** the role is removed, so
     * there is never an unprotected window in which the user's settings are
     * enforced by nothing. Idempotent, cheap, and safe from any process.
     *
     * Call sites — all of them, so an update is picked up even if the user
     * never opens the app again:
     *  - [com.nlp.digitox.receivers.DeviceBootReceiver] (`MY_PACKAGE_REPLACED`)
     *  - `MainActivity.onCreate`
     *  - `DigitoxAccessibilityService.onServiceConnected`
     */
    fun migrateLegacyAdmin(context: Context) {
        if (SharedPrefsHelper.getBoolean(context, PREF_KEY_LEGACY_ADMIN_MIGRATED, false)) return

        try {
            val devicePolicyManager =
                context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = ComponentName(context, DeviceAdminReceiver::class.java)

            if (devicePolicyManager.isDeviceOwnerApp(context.packageName)) {
                // Managed Mode: never remove ownership or touch active admin.
                setEnabled(context, true)
                SharedPrefsHelper.putBoolean(context, PREF_KEY_LEGACY_ADMIN_MIGRATED, true)
                Log.i(TAG, "migrateLegacyAdmin: Device Owner active, skipping removal")
                return
            }

            if (devicePolicyManager.isAdminActive(admin)) {
                // Keep the protection, drop the role.
                setEnabled(context, true)
                devicePolicyManager.removeActiveAdmin(admin)
                Log.i(TAG, "migrateLegacyAdmin: Device Admin removed, protection kept")
            }

            SharedPrefsHelper.putBoolean(context, PREF_KEY_LEGACY_ADMIN_MIGRATED, true)
        } catch (e: Exception) {
            // Leave the marker unset so the next launch retries, and record it
            // so the failure is visible instead of silently repeating forever.
            Log.e(TAG, "migrateLegacyAdmin: failed", e)
            SharedPrefsHelper.insertCrashLogToPrefs(context, e)
        }
    }
}
