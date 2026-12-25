package com.nlp.digitox.receivers

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import com.nlp.digitox.generics.ServiceBinder
import com.nlp.digitox.helpers.AlarmTasksSchedulingHelper
import com.nlp.digitox.helpers.KeepAliveHelper
import com.nlp.digitox.helpers.device.DeviceOwnerHardening
import com.nlp.digitox.helpers.device.NotificationHelper
import com.nlp.digitox.helpers.device.PackageSuspender
import com.nlp.digitox.helpers.device.TamperProtection
import com.nlp.digitox.helpers.storage.SharedPrefsHelper
import com.nlp.digitox.services.accessibility.AccessibilityHealer
import com.nlp.digitox.services.tracking.DigitoxTrackerService
import com.nlp.digitox.services.vpn.DigitoxVpnService
import com.nlp.digitox.workers.FlutterBgExecutionWorker
import com.nlp.digitox.workers.FlutterBgExecutionWorker.Companion.FLUTTER_TASK_ID

/**
 * BroadcastReceiver that listens for device boot, OEM quick-boot, and package
 * replacement events to restore protection, self-heal accessibility, reconcile
 * Managed Mode suspensions, and restart required services/alarms.
 *
 * Every step runs inside its own [runStep] guard so a single failure (for
 * example, Android 12+ refusing a background foreground-service start) never
 * aborts the watchdog alarm, accessibility heal, suspension reconciliation, or
 * expedited WorkManager fallback.
 */
class DeviceBootReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "Digitox.DeviceBootReceiver"
        private const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
        private const val ACTION_HTC_QUICKBOOT_POWERON = "com.htc.intent.action.QUICKBOOT_POWERON"

        private val SUPPORTED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            ACTION_QUICKBOOT_POWERON,
            ACTION_HTC_QUICKBOOT_POWERON,
        )
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action !in SUPPORTED_ACTIONS) return

        val appContext = context.applicationContext
        Log.d(TAG, "onReceive: action=$action — restoring services and protection")

        // 1. Drop legacy Device Admin on normal installs (no-op when Device Owner).
        runStep(appContext, "migrateLegacyAdmin") {
            TamperProtection.migrateLegacyAdmin(appContext)
        }

        // 2. Re-apply Managed Mode OS policies when provisioned as Device Owner.
        runStep(appContext, "applyDeviceOwnerHardening") {
            DeviceOwnerHardening.applyIfDeviceOwner(appContext)
        }

        // 3. Self-heal Accessibility immediately (works even if tracker FGS start is deferred).
        runStep(appContext, "healAccessibility") {
            AccessibilityHealer.healIfLost(appContext)
        }

        // 4. Register channels before starting foreground services.
        runStep(appContext, "registerNotificationChannels") {
            NotificationHelper.registerNotificationChannels(appContext)
        }

        // 5. Reschedule midnight reset task.
        runStep(appContext, "scheduleMidnightReset") {
            AlarmTasksSchedulingHelper.scheduleMidnightResetTask(appContext, false)
        }

        // 6. Reconcile Managed Mode OS-suspended packages against persisted restrictions.
        runStep(appContext, "reconcileSuspensions") {
            PackageSuspender.reconcileOnBoot(appContext)
        }

        // 7. Start tracker foreground service (isolated so an FGS denial never skips steps 8-10).
        runStep(appContext, "startTrackerService") {
            val trackerIntent = Intent(appContext, DigitoxTrackerService::class.java)
                .setAction(ServiceBinder.ACTION_START_DIGITOX_SERVICE)
            ContextCompat.startForegroundService(appContext, trackerIntent)
            Log.d(TAG, "onReceive: DigitoxTrackerService started")
        }

        // 8. Start VPN foreground service immediately if internet blocking is configured.
        runStep(appContext, "startVpnService") {
            val blockedApps = SharedPrefsHelper.getSetInternetBlockedApps(appContext, null)
            if (blockedApps.isNotEmpty()) {
                val vpnIntent = Intent(appContext, DigitoxVpnService::class.java)
                    .setAction(ServiceBinder.ACTION_START_DIGITOX_SERVICE)
                ContextCompat.startForegroundService(appContext, vpnIntent)
                Log.d(TAG, "onReceive: DigitoxVpnService started")
            }
        }

        // 9. Always arm the periodic keep-alive alarm and WorkManager chain.
        runStep(appContext, "scheduleKeepAlive") {
            KeepAliveHelper.scheduleKeepAlive(appContext)
        }

        // 10. Always queue the expedited Flutter boot worker (also acts as FGS fallback).
        runStep(appContext, "enqueueBootWorker") {
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                TAG,
                ExistingWorkPolicy.KEEP,
                OneTimeWorkRequest
                    .Builder(FlutterBgExecutionWorker::class.java)
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .setInputData(
                        Data.Builder()
                            .putString(FLUTTER_TASK_ID, "onBootOrAppUpdate")
                            .build(),
                    )
                    .build(),
            )
        }
    }

    private fun runStep(context: Context, name: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            SharedPrefsHelper.insertCrashLogToPrefs(context, e)
            Log.e(TAG, "onReceive: step '$name' failed", e)
        }
    }
}
