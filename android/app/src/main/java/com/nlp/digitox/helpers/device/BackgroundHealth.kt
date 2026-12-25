package com.nlp.digitox.helpers.device

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import com.nlp.digitox.services.accessibility.AccessibilityHealer

/**
 * One snapshot of everything that decides whether Android will let this app keep
 * running, so the "Keep Digitox alive" card can show *which* switch is off
 * instead of a generic warning.
 *
 * Every value here is a read of a system-service cache — cheap enough for a
 * settings screen to call on each build, which is the whole point: a checklist
 * the user can act on beats a scary paragraph.
 *
 * What is deliberately **not** here: anything no API exposes. Locking the app in
 * Recents (Xiaomi/Vivo/Oppo/Honor treat a swipe-away as a force-stop unless the
 * app is locked), Samsung's "Never sleeping apps" list and OEM auto-launch
 * managers are guidance text only — inventing a checkbox for them would be a
 * lie the user can act on and still fail.
 */
object BackgroundHealth {
    private const val TAG = "Digitox.BackgroundHealth"

    /** App Standby bucket value that means Android has effectively benched us. */
    private const val STANDBY_BUCKET_RESTRICTED = 45

    /**
     * Reads the current state.
     *
     * Keys are the wire names used by the method channel. A value is `null` when
     * the platform could not answer — the UI must render that as "unknown", not
     * as "off", or a permission-granted user would be told to grant it again.
     */
    fun snapshot(context: Context): Map<String, Any?> {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val usageStatsManager =
            context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager

        val ignoringBatteryOptimizations = runCatching {
            powerManager?.isIgnoringBatteryOptimizations(context.packageName)
        }.onFailure { Log.w(TAG, "battery-optimization lookup failed", it) }.getOrNull()

        // API 28+ reads; minSdk is 26, so the guard is real and not decorative.
        val backgroundRestricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { activityManager?.isBackgroundRestricted }.getOrNull()
        } else {
            null
        }

        val standbyBucket = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { usageStatsManager?.appStandbyBucket }.getOrNull()
        } else {
            null
        }

        val exactAlarms = runCatching {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) true
            else alarmManager?.canScheduleExactAlarms() ?: false
        }.onFailure { Log.w(TAG, "exact-alarm lookup failed", it) }.getOrNull()

        return mapOf(
            "ignoringBatteryOptimizations" to ignoringBatteryOptimizations,
            "backgroundRestricted" to backgroundRestricted,
            "standbyBucket" to standbyBucket,
            "standbyRestricted" to (standbyBucket == STANDBY_BUCKET_RESTRICTED),
            "exactAlarms" to exactAlarms,
            // Whether the optional one-time adb grant is in place. This is what
            // turns "nothing can survive a force-stop" into "this device can".
            "canSelfHeal" to AccessibilityHealer.canSelfHeal(context),
            "accessibilityEnabled" to PermissionsHelper.isAccessibilityServiceEnabled(context),
            "oemScreenAvailable" to OemKeepAlive.hasScreen(context),
            "manufacturer" to Build.MANUFACTURER,
            "sdkInt" to Build.VERSION.SDK_INT,
        ) + DeviceOwnerHardening.status(context)
    }
}
