package com.nlp.digitox.services.tracking

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.annotation.WorkerThread
import com.nlp.digitox.AppConstants
import com.nlp.digitox.R
import com.nlp.digitox.generics.ServiceBinder
import com.nlp.digitox.helpers.KeepAliveHelper
import com.nlp.digitox.helpers.device.NotificationHelper
import com.nlp.digitox.helpers.storage.SharedPrefsHelper
import com.nlp.digitox.services.accessibility.AccessibilityGrantObserver
import com.nlp.digitox.services.accessibility.AccessibilityHealer

class DigitoxTrackerService : Service() {
    companion object {
        private const val TAG = "Digitox.DigitoxTrackerService"
    }

    private val mBinder = ServiceBinder(this@DigitoxTrackerService)
    private var isFgRunning = false

    private lateinit var overlayManager: OverlayManager
    private lateinit var reminderManager: ReminderManager

    private lateinit var restrictionManager: RestrictionManager
    val getRestrictionManager get() = restrictionManager

    private lateinit var launchTrackingManager: LaunchTrackingManager
    val getLaunchTrackingManager get() = launchTrackingManager

    private lateinit var heartbeat: TrackerHeartbeat
    private lateinit var grantObserver: AccessibilityGrantObserver

    override fun onCreate() {
        overlayManager = OverlayManager(this)
        reminderManager = ReminderManager(overlayManager, ::onNewAppLaunch)
        restrictionManager = RestrictionManager(this)
        launchTrackingManager = LaunchTrackingManager(
            context = this,
            onNewAppLaunched = ::onNewAppLaunch,
            dismissOverlay = { overlayManager.dismissSheetOverlay() },
            cancelReminders = { reminderManager.cancelReminders() },
        )
        super.onCreate()
        restoreRestrictionsFromPrefs()

        // Arm the watchdog from the service itself, not only from the activity:
        // the activity used to be the sole caller, so a user who never opened
        // the app again after a restore/reboot had no alarm guarding this
        // service at all.
        KeepAliveHelper.scheduleKeepAlive(this)

        // Prove the tracking process is alive on its own clock. The watchdog
        // alarm above is deferred by Doze and dropped outright by some OEMs, so
        // on its own it makes the heartbeat report outages that are really just
        // late alarms. This ticker keeps the heartbeat honest while the service
        // is running — see [TrackerHeartbeat] and [TrackingHealth].
        heartbeat = TrackerHeartbeat(this) {
            launchTrackingManager.ensureTrackingActive()
        }
        heartbeat.start()

        // Watch the accessibility grant instead of polling it. A ContentObserver
        // fires within milliseconds of the row changing, which makes the
        // "blocking is off" warning immediate rather than up to ten minutes
        // late — and it is the only place able to tell a deliberate disable
        // from a force-stop, since a force-stop takes this observer down with
        // the process.
        AccessibilityHealer.healIfLost(this)
        grantObserver = AccessibilityGrantObserver(this)
        grantObserver.register()
        // onProcessStart, not evaluate: we just started, so we observed nothing.
        // A missing grant here is involuntary (force-stop or an OEM cleaner),
        // which is exactly the case the self-heal tier exists for. Calling
        // evaluate() would record it as a user action and disarm the heal.
        grantObserver.onProcessStart()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isFgRunning) {
            startFgService()
        }
        restoreRestrictionsFromPrefs()
        launchTrackingManager.ensureTrackingActive()
        Log.d(TAG, "onStartCommand: TRACKER service command received, staying alive (startId=$startId)")
        return START_STICKY
    }

    private fun startFgService() {
        if (isFgRunning) return
        try {
            val notification = NotificationHelper.buildFgServiceNotification(
                this,
                getString(R.string.app_blocker_running_notification_info)
            )
            startForeground(AppConstants.TRACKER_SERVICE_NOTIFICATION_ID, notification)
            isFgRunning = true
            Log.d(TAG, "startFgService: TRACKER service started successfully as persistent foreground service")
        } catch (e: Exception) {
            Log.e(TAG, "startFgService: Failed to start TRACKER service", e)
            SharedPrefsHelper.insertCrashLogToPrefs(this, e)
        }
    }

    fun onMidnightReset() {
        restrictionManager.resetCache()
        overlayManager.dismissSheetOverlay()
        val reminderAwaiting = reminderManager.cancelReminders()

        // Means app is active but timer is not over and now it is reset so re-launch same event again
        if (reminderAwaiting) launchTrackingManager.reInvokeLastLaunchEvent()
    }


    @WorkerThread
    private fun onNewAppLaunch(packageName: String) {
        try {
            reminderManager.cancelReminders()
            overlayManager.dismissSheetOverlay()

            /// check current restrictions
            val currentOrFutureState = restrictionManager.isAppRestricted(packageName)
            Log.d(TAG, "onNewAppLaunch: $packageName's evaluated state => $currentOrFutureState")

            currentOrFutureState?.let {
                /// Already restricted
                if (it.timeLeftMillis <= 0L) {
                    overlayManager.showSheetOverlay(
                        packageName = packageName,
                        restrictionState = it,
                    )
                }
                /// Under limit but will be exhausted in some time
                else {
                    reminderManager.scheduleReminders(
                        packageName = packageName,
                        state = it,
                    )
                }
            }
        } catch (e: Exception) {
            SharedPrefsHelper.insertCrashLogToPrefs(this, e)
            Log.e(TAG, "onNewAppLaunch: Failed to process new app launch event", e)
        }
    }

    private fun restoreRestrictionsFromPrefs() {
        val appRestrictions = SharedPrefsHelper.getSetAppRestrictions(this, null)
        val restrictionGroups = SharedPrefsHelper.getSetRestrictionGroups(this, null)
        if (appRestrictions.isNotEmpty() || restrictionGroups.isNotEmpty()) {
            restrictionManager.updateRestrictions(appRestrictions, restrictionGroups)
        }
    }

    /**
     * Called when the user swipes the app out of recents.
     *
     * Android kills the whole process in that case, and `onDestroy()` is *not*
     * invoked — so the self-restart in [onDestroy] never runs and tracking
     * silently stops until the next periodic watchdog tick. An AlarmManager
     * alarm outlives the process, so we arm one here to come straight back.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.w(TAG, "onTaskRemoved: task removed from recents - arming immediate restart")
        KeepAliveHelper.scheduleImmediateRestart(this)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        // Stop beating first: a heartbeat written by a process that is on its
        // way out would hide the very gap this teardown opens.
        heartbeat.stop()
        if (::grantObserver.isInitialized) grantObserver.unregister()

        Log.d(TAG, "onDestroy: TRACKER service destroyed - re-launching immediately")
        // Use startForegroundService for Android 12+ compatibility (it's a foreground service)
        try {
            val restartIntent = Intent(this, DigitoxTrackerService::class.java)
                .setAction(ServiceBinder.ACTION_START_DIGITOX_SERVICE)
                .putExtra("isRestart", true)
            startForegroundService(restartIntent)
        } catch (e: Exception) {
            Log.w(TAG, "onDestroy: startForegroundService failed, fallback to startService", e)
            try {
                val restartIntent = Intent(this, DigitoxTrackerService::class.java)
                    .setAction(ServiceBinder.ACTION_START_DIGITOX_SERVICE)
                startService(restartIntent)
            } catch (e2: Exception) {
                SharedPrefsHelper.insertCrashLogToPrefs(this, e2)
            }
        }
        super.onDestroy()
    }


    override fun onBind(intent: Intent): IBinder? {
        return if (intent.action == ServiceBinder.ACTION_BIND_TO_DIGITOX) mBinder else null
    }
}
