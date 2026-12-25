package com.nlp.digitox.helpers.device

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.UserManager
import android.util.Log
import com.nlp.digitox.helpers.storage.SharedPrefsHelper
import com.nlp.digitox.receivers.DeviceAdminReceiver
import com.nlp.digitox.services.accessibility.AccessibilityHealer

/**
 * Optional Managed Mode (Device Owner) hardening.
 *
 * On normal/Play installs, this app deliberately avoids holding active Device
 * Admin (see [TamperProtection]) so banking/payment apps do not flag the device.
 * On a sideloaded, dedicated, or parental-managed device provisioned with:
 *
 * ```
 * adb shell dpm set-device-owner com.nlp.digitox/.receivers.DeviceAdminReceiver
 * ```
 *
 * (which requires a device with no user accounts added yet, or QR provisioning),
 * Android grants OS-level controls that eliminate the force-stop, uninstall,
 * safe-mode, and app-timer loopholes:
 *
 *  - [DevicePolicyManager.setUninstallBlocked] blocks uninstall.
 *  - [DevicePolicyManager.setUserControlDisabledPackages] (API 30+) greys out
 *    Force Stop and Clear Data so the accessibility grant cannot be wiped.
 *  - [DevicePolicyManager.setPermittedAccessibilityServices] limits enabled
 *    accessibility services to this app (plus system services).
 *  - [UserManager.DISALLOW_SAFE_BOOT], [DISALLOW_FACTORY_RESET], and
 *    [DISALLOW_ADD_USER] close OS-level bypass paths.
 *  - [PackageSuspender] moves exhausted app timers into the system so blocked
 *    apps stay paused even if our process is killed.
 *
 * NOTE: `DevicePolicyManager.setPermissionGrantState` only supports runtime
 * (dangerous) permissions on stock Android, NOT `WRITE_SECURE_SETTINGS`. To
 * auto-re-enable Accessibility after a crash or update even in Managed Mode,
 * grant `WRITE_SECURE_SETTINGS` once during provisioning:
 *
 * ```
 * adb shell pm grant com.nlp.digitox android.permission.WRITE_SECURE_SETTINGS
 * ```
 */
object DeviceOwnerHardening {
    private const val TAG = "Digitox.DeviceOwner"

    private fun dpm(context: Context): DevicePolicyManager? =
        context.applicationContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager

    private fun admin(context: Context): ComponentName =
        ComponentName(context.applicationContext, DeviceAdminReceiver::class.java)

    /** True only when this app is actively provisioned as the device's Device Owner. */
    fun isDeviceOwner(context: Context): Boolean = runCatching {
        dpm(context)?.isDeviceOwnerApp(context.packageName) == true
    }.getOrDefault(false)

    /**
     * Applies OS-level anti-bypass policies when running as Device Owner.
     *
     * Safe to call on every boot, package replace, and receiver callback: it is
     * an immediate no-op on normal (non-Device-Owner) installs.
     *
     * [lockDebugging] defaults to `false` so provisioning/development workflows
     * do not accidentally lock out ADB before setup is finished.
     */
    fun applyIfDeviceOwner(
        context: Context,
        lockDebugging: Boolean = false,
    ): Boolean {
        val appContext = context.applicationContext
        val manager = dpm(appContext) ?: return false
        val pkg = appContext.packageName
        if (!runCatching { manager.isDeviceOwnerApp(pkg) }.getOrDefault(false)) {
            return false
        }

        val component = admin(appContext)
        var allOk = true

        // Keep tamper protection flag aligned with Managed Mode.
        TamperProtection.setEnabled(appContext, true)

        runPolicy("setUninstallBlocked") {
            manager.setUninstallBlocked(component, pkg, true)
        }.also { if (!it) allOk = false }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runPolicy("setUserControlDisabledPackages") {
                manager.setUserControlDisabledPackages(component, listOf(pkg))
            }.also { if (!it) allOk = false }
        }

        runPolicy("setPermittedAccessibilityServices") {
            manager.setPermittedAccessibilityServices(component, listOf(pkg))
        }.also { if (!it) allOk = false }

        runPolicy("DISALLOW_SAFE_BOOT") {
            manager.addUserRestriction(component, UserManager.DISALLOW_SAFE_BOOT)
        }.also { if (!it) allOk = false }

        runPolicy("DISALLOW_FACTORY_RESET") {
            manager.addUserRestriction(component, UserManager.DISALLOW_FACTORY_RESET)
        }.also { if (!it) allOk = false }

        runPolicy("DISALLOW_ADD_USER") {
            manager.addUserRestriction(component, UserManager.DISALLOW_ADD_USER)
        }.also { if (!it) allOk = false }

        if (lockDebugging) {
            runPolicy("DISALLOW_DEBUGGING_FEATURES") {
                manager.addUserRestriction(component, UserManager.DISALLOW_DEBUGGING_FEATURES)
            }.also { if (!it) allOk = false }
        }

        // Best-effort heal in case WRITE_SECURE_SETTINGS was already granted.
        AccessibilityHealer.healIfLost(appContext)
        Log.i(TAG, "applyIfDeviceOwner: applied (allOk=$allOk, lockDebugging=$lockDebugging)")
        return allOk
    }

    /**
     * Configures system-wide Private DNS filtering (API 29+) when Device Owner.
     * Passing a null/blank [host] reverts to opportunistic (default) mode.
     *
     * Because this is enforced by the OS network stack, it covers all browsers
     * and survives app process kills.
     */
    fun setPrivateDnsFilter(context: Context, host: String?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val appContext = context.applicationContext
        val manager = dpm(appContext) ?: return false
        if (!isDeviceOwner(appContext)) return false
        val component = admin(appContext)

        return runCatching {
            val result = if (host.isNullOrBlank()) {
                manager.setGlobalPrivateDnsModeOpportunistic(component)
            } else {
                manager.setGlobalPrivateDnsModeSpecifiedHost(component, host.trim())
            }
            val ok = result == DevicePolicyManager.PRIVATE_DNS_SET_NO_ERROR
            if (!ok) Log.w(TAG, "setPrivateDnsFilter: OS returned code $result")
            ok
        }.onFailure {
            Log.e(TAG, "setPrivateDnsFilter: failed", it)
            SharedPrefsHelper.insertCrashLogToPrefs(appContext, it)
        }.getOrDefault(false)
    }

    /**
     * Releases all Managed Mode restrictions and relinquishes Device Owner so
     * the app can be uninstalled cleanly.
     *
     * Unsuspends every app suspended by Digitox *first*, so no user app is
     * left permanently paused after management ends.
     */
    @Suppress("DEPRECATION")
    fun release(context: Context): Boolean {
        val appContext = context.applicationContext
        val manager = dpm(appContext) ?: return false
        val pkg = appContext.packageName
        if (!isDeviceOwner(appContext)) return false

        val component = admin(appContext)

        // Restore suspended apps and Private DNS before clearing ownership.
        runPolicy("unsuspendAll") { PackageSuspender.unsuspendAll(appContext) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runPolicy("resetPrivateDns") {
                manager.setGlobalPrivateDnsModeOpportunistic(component)
            }
        }
        runPolicy("clearDebugRestriction") {
            manager.clearUserRestriction(component, UserManager.DISALLOW_DEBUGGING_FEATURES)
        }
        runPolicy("clearAddUserRestriction") {
            manager.clearUserRestriction(component, UserManager.DISALLOW_ADD_USER)
        }
        runPolicy("clearFactoryResetRestriction") {
            manager.clearUserRestriction(component, UserManager.DISALLOW_FACTORY_RESET)
        }
        runPolicy("clearSafeBootRestriction") {
            manager.clearUserRestriction(component, UserManager.DISALLOW_SAFE_BOOT)
        }
        runPolicy("clearPermittedAccessibilityServices") {
            manager.setPermittedAccessibilityServices(component, null)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runPolicy("clearUserControlDisabledPackages") {
                manager.setUserControlDisabledPackages(component, emptyList())
            }
        }
        runPolicy("clearUninstallBlocked") {
            manager.setUninstallBlocked(component, pkg, false)
        }

        return runCatching {
            manager.clearDeviceOwnerApp(pkg)
            Log.i(TAG, "release: Device Owner cleared")
            true
        }.onFailure {
            Log.e(TAG, "release: clearDeviceOwnerApp failed", it)
            SharedPrefsHelper.insertCrashLogToPrefs(appContext, it)
        }.getOrDefault(false)
    }

    /** Current Managed Mode fields for [BackgroundHealth.snapshot]. */
    fun status(context: Context): Map<String, Any?> {
        val appContext = context.applicationContext
        val manager = dpm(appContext)
        val pkg = appContext.packageName
        val owner = isDeviceOwner(appContext)
        val component = admin(appContext)

        val uninstallBlocked = if (owner && manager != null) {
            runCatching { manager.isUninstallBlocked(component, pkg) }.getOrNull()
        } else {
            false
        }

        val userControlDisabled = if (owner && manager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                manager.getUserControlDisabledPackages(component).contains(pkg)
            }.getOrNull()
        } else {
            false
        }

        val privateDnsHost = if (owner && manager != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { manager.getGlobalPrivateDnsHost(component) }.getOrNull()
        } else {
            null
        }

        return mapOf(
            "isDeviceOwner" to owner,
            "uninstallBlocked" to uninstallBlocked,
            "userControlDisabled" to userControlDisabled,
            "privateDnsHost" to privateDnsHost,
            "suspendedCount" to PackageSuspender.trackedPackages(appContext).size,
        )
    }

    private fun runPolicy(name: String, block: () -> Unit): Boolean =
        runCatching {
            block()
            true
        }.onFailure {
            Log.w(TAG, "applyIfDeviceOwner: $name failed", it)
        }.getOrDefault(false)
}
