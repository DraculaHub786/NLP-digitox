package com.nlp.digitox.helpers.device

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Log
import com.nlp.digitox.helpers.storage.SharedPrefsHelper
import com.nlp.digitox.receivers.DeviceAdminReceiver
import com.nlp.digitox.utils.JsonUtils
import org.json.JSONArray
import org.json.JSONObject

/**
 * System-level app suspension for Managed Mode (Device Owner).
 *
 * When a device is provisioned as Device Owner, [DevicePolicyManager.setPackagesSuspended]
 * enforces exhausted app/group limits *inside the Android OS* — suspended apps
 * cannot launch, their notifications are hidden, and they stay paused even if
 * this app's process is killed.
 *
 * On normal (non-Device-Owner) installs, every method here is an immediate
 * no-op so Basic/Self-Healing modes keep using the existing overlay blocker.
 *
 * Digitox tracks the exact set of packages *it* suspended in `UniquePrefs` so
 * it never accidentally unsuspends a package suspended by another admin/policy.
 */
object PackageSuspender {
    private const val TAG = "Digitox.PackageSuspender"
    private const val PREF_KEY_SUSPENDED_PACKAGES = "suspendedPackagesByDigitox"

    private fun dpm(context: Context): DevicePolicyManager? =
        context.applicationContext.getSystemService(Context.DEVICE_POLICY_SERVICE) as? DevicePolicyManager

    private fun admin(context: Context): ComponentName =
        ComponentName(context.applicationContext, DeviceAdminReceiver::class.java)

    /** Packages currently recorded as suspended by Digitox. */
    fun trackedPackages(context: Context): Set<String> =
        JsonUtils.parseStringSet(
            SharedPrefsHelper.getString(context, PREF_KEY_SUSPENDED_PACKAGES, "[]"),
        )

    private fun saveTrackedPackages(context: Context, packages: Set<String>) {
        SharedPrefsHelper.putString(
            context,
            PREF_KEY_SUSPENDED_PACKAGES,
            JSONArray(packages.sorted()).toString(),
        )
    }

    /**
     * Suspends [packages] if running as Device Owner.
     *
     * @return packages that failed to suspend (empty when not Device Owner or
     * when all requested packages suspended cleanly).
     */
    fun suspendPackages(context: Context, packages: Set<String>): Set<String> {
        val appContext = context.applicationContext
        if (packages.isEmpty() || !DeviceOwnerHardening.isDeviceOwner(appContext)) {
            return emptySet()
        }
        val manager = dpm(appContext) ?: return packages

        // Never suspend ourselves.
        val targets = packages.filter { it.isNotBlank() && it != appContext.packageName }
        if (targets.isEmpty()) return emptySet()

        return runCatching {
            val failed = manager.setPackagesSuspended(
                admin(appContext),
                targets.toTypedArray(),
                true,
            ).toSet()
            val succeeded = targets.toSet() - failed
            if (succeeded.isNotEmpty()) {
                saveTrackedPackages(appContext, trackedPackages(appContext) + succeeded)
                Log.i(TAG, "suspendPackages: suspended $succeeded")
            }
            if (failed.isNotEmpty()) {
                Log.w(TAG, "suspendPackages: OS refused to suspend $failed")
            }
            failed
        }.onFailure {
            Log.e(TAG, "suspendPackages: failed for $targets", it)
            SharedPrefsHelper.insertCrashLogToPrefs(appContext, it)
        }.getOrDefault(targets.toSet())
    }

    /** Unsuspends [packages] if running as Device Owner and removes them from tracking. */
    fun unsuspendPackages(context: Context, packages: Set<String>) {
        val appContext = context.applicationContext
        if (packages.isEmpty() || !DeviceOwnerHardening.isDeviceOwner(appContext)) return
        val manager = dpm(appContext) ?: return

        val targets = packages.filter { it.isNotBlank() && it != appContext.packageName }
        if (targets.isEmpty()) return

        runCatching {
            val failed = manager.setPackagesSuspended(
                admin(appContext),
                targets.toTypedArray(),
                false,
            ).toSet()
            val succeeded = targets.toSet() - failed
            if (succeeded.isNotEmpty()) {
                saveTrackedPackages(appContext, trackedPackages(appContext) - succeeded)
                Log.i(TAG, "unsuspendPackages: unsuspended $succeeded")
            }
            if (failed.isNotEmpty()) {
                Log.w(TAG, "unsuspendPackages: OS refused to unsuspend $failed")
            }
        }.onFailure {
            Log.e(TAG, "unsuspendPackages: failed for $targets", it)
            SharedPrefsHelper.insertCrashLogToPrefs(appContext, it)
        }
    }

    /** Unsuspends every package currently tracked by Digitox (midnight reset / release). */
    fun unsuspendAll(context: Context) {
        val appContext = context.applicationContext
        val tracked = trackedPackages(appContext)
        if (tracked.isEmpty()) return
        unsuspendPackages(appContext, tracked)
    }

    /**
     * Aligns OS suspension state with [expectedSuspended]:
     *  - unsuspends stale packages (fixes a missed midnight reset),
     *  - re-suspends missing packages (fixes a reboot or external unsuspend).
     */
    fun reconcile(context: Context, expectedSuspended: Set<String>) {
        val appContext = context.applicationContext
        if (!DeviceOwnerHardening.isDeviceOwner(appContext)) return

        val tracked = trackedPackages(appContext)
        val normalizedExpected = expectedSuspended
            .filter { it.isNotBlank() && it != appContext.packageName }
            .toSet()

        val stale = tracked - normalizedExpected
        if (stale.isNotEmpty()) {
            Log.i(TAG, "reconcile: unsuspending stale packages $stale")
            unsuspendPackages(appContext, stale)
        }

        val pm = appContext.packageManager
        val missing = normalizedExpected.filter { pkg ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { !pm.isPackageSuspended(pkg) }.getOrDefault(pkg !in tracked)
            } else {
                pkg !in tracked
            }
        }.toSet()

        if (missing.isNotEmpty()) {
            Log.i(TAG, "reconcile: re-suspending missing packages $missing")
            suspendPackages(appContext, missing)
        }
    }

    /**
     * Computes expected suspended apps from persisted restriction runtime state
     * and reconciles OS state. Called on boot and keep-alive ticks.
     */
    fun reconcileOnBoot(context: Context) {
        val appContext = context.applicationContext
        if (!DeviceOwnerHardening.isDeviceOwner(appContext)) return

        val expected = runCatching {
            val root = JSONObject(
                SharedPrefsHelper.getSetRestrictionRuntimeState(appContext, null),
            )
            val result = mutableSetOf<String>()

            root.optJSONObject("restrictedApps")?.let { apps ->
                apps.keys().forEach { result.add(it) }
            }

            val restrictedGroups = root.optJSONObject("restrictedGroups")
            if (restrictedGroups != null && restrictedGroups.length() > 0) {
                val groups = SharedPrefsHelper.getSetRestrictionGroups(appContext, null)
                restrictedGroups.keys().forEach { key ->
                    key.toIntOrNull()?.let { id ->
                        groups[id]?.distractingApps?.let { result.addAll(it) }
                    }
                }
            }
            result
        }.onFailure {
            Log.w(TAG, "reconcileOnBoot: failed to read runtime state", it)
        }.getOrDefault(emptySet())

        reconcile(appContext, expected)
    }
}
