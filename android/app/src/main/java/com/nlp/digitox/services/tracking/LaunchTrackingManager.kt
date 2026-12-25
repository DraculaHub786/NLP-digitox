package com.nlp.digitox.services.tracking

import android.app.KeyguardManager
import android.app.Service.USAGE_STATS_SERVICE
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.PowerManager
import android.util.Log
import androidx.annotation.WorkerThread
import com.nlp.digitox.receivers.AccessibilityReceiver
import com.nlp.digitox.receivers.DeviceLockUnlockReceiver
import com.nlp.digitox.services.accessibility.DigitoxAccessibilityService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Tracks the foreground app 24/7 while the device is unlocked and enforces
 * restrictions through [onNewAppLaunched].
 *
 * Uses **Accessibility** as the primary event source when
 * [DigitoxAccessibilityService.isConnected] is true, and automatically falls
 * back to **UsageStatsManager** polling ([TIMER_RATE]) whenever it is not.
 *
 * Key invariants that keep tracking alive continuously:
 *  - Uses `DigitoxAccessibilityService.isConnected` (never
 *    `Utils.isServiceRunning`, which can report an unbound zombie service).
 *  - When Accessibility connects, only the polling task is stopped — the
 *    active blocking overlay and pending reminders are NEVER dismissed.
 *  - `findLaunchedApp()` is synchronized and catches all Throwables so a
 *    transient `SecurityException` or race condition can never permanently kill
 *    the `ScheduledExecutorService` loop.
 *  - `activeApps` is deduplicated and read LIFO (`lastOrNull()`) so rapid app
 *    switches or duplicate `ACTIVITY_RESUMED` events never pin tracking on an
 *    older backgrounded app.
 *  - [ensureTrackingActive] can be called safely from heartbeats and service
 *    restarts to recover from any missed broadcast or unbind event.
 */
class LaunchTrackingManager(
    private val context: Context,
    private val onNewAppLaunched: (packageName: String) -> Unit,
    private val dismissOverlay: () -> Unit,
    private val cancelReminders: () -> Unit,
) {
    companion object {
        private const val TAG = "Digitox.LaunchTrackingManager"

        // Interval for fallback UsageStats polling in milliseconds.
        private const val TIMER_RATE: Long = 750

        // Lookback window used to recover the currently open app after a process restart.
        private const val RECOVERY_LOOKBACK_MS: Long = 6 * 60 * 60 * 1000
    }

    private val stateLock = Any()
    private val executorService: ScheduledExecutorService = Executors.newScheduledThreadPool(2)
    private val lockUnlockReceiver = DeviceLockUnlockReceiver { isUnlocked ->
        if (isUnlocked) onDeviceUnlocked() else onDeviceLocked()
    }
    private val accessibilityReceiver = AccessibilityReceiver(
        onNewAppLaunched = { executorService.submit { invokeNewAppLaunched(it) } },
        onServiceStatusChanged = { isActive ->
            if (isActive) {
                // Accessibility took over: stop ONLY fallback polling.
                // Never call onDeviceLocked() here — that would dismiss the
                // active blocking overlay and cancel pending timers while the
                // user is inside a blocked app!
                isManualTrackingOn = false
                stopManualPolling()
                Log.d(TAG, "Accessibility active — stopped fallback polling (overlay preserved)")
            } else {
                // Accessibility dropped: immediately resume fallback polling if unlocked.
                isManualTrackingOn = true
                if (isDeviceInteractiveAndUnlocked()) {
                    startManualPolling()
                    executorService.submit { findLaunchedApp(RECOVERY_LOOKBACK_MS) }
                }
                Log.d(TAG, "Accessibility inactive — resumed fallback polling")
            }
        },
    )

    @Volatile
    private var periodicTaskHandle: ScheduledFuture<*>? = null

    private var usageStatsManager: UsageStatsManager? = null

    @Volatile
    private var isManualTrackingOn: Boolean = true

    @Volatile
    private var isTrackingPaused: Boolean = false

    private var lastUsageQueryTimestamp = System.currentTimeMillis()

    @Volatile
    private var lastLaunchedApp = ""

    // Deduplicated LIFO list: most recently resumed app is always at the end.
    private val activeApps = ArrayList<String>()

    init {
        lockUnlockReceiver.register(context)
        accessibilityReceiver.register(context)

        // Start tracking immediately if the device is currently unlocked, or
        // wait for the unlock broadcast if the screen is off / locked.
        if (isDeviceInteractiveAndUnlocked()) {
            onDeviceUnlocked()
        } else {
            Log.d(TAG, "init: device currently locked/off — waiting for unlock")
        }
    }

    private fun isDeviceInteractiveAndUnlocked(): Boolean = runCatching {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        val interactive = pm?.isInteractive ?: true
        val locked = km?.isKeyguardLocked ?: false
        interactive && !locked
    }.getOrDefault(true)

    @WorkerThread
    private fun onDeviceUnlocked() {
        isManualTrackingOn = !DigitoxAccessibilityService.isConnected
        if (isManualTrackingOn) {
            startManualPolling()
        } else {
            stopManualPolling()
        }

        Log.d(TAG, "onDeviceUnlocked: Usage tracking started (isManual=$isManualTrackingOn)")

        if (lastLaunchedApp.isEmpty()) {
            executorService.submit { findLaunchedApp(RECOVERY_LOOKBACK_MS) }
        } else {
            executorService.submit { invokeNewAppLaunched(lastLaunchedApp) }
        }
    }

    @WorkerThread
    private fun onDeviceLocked() {
        stopManualPolling()

        // Cancel reminders and remove overlay when the screen actually turns off.
        cancelReminders.invoke()
        dismissOverlay.invoke()
        Log.d(TAG, "onDeviceLocked: Usage tracking stopped")
    }

    private fun startManualPolling() {
        synchronized(stateLock) {
            if (executorService.isShutdown) return
            periodicTaskHandle?.cancel(false)
            periodicTaskHandle = executorService.scheduleWithFixedDelay(
                { findLaunchedApp() },
                TIMER_RATE,
                TIMER_RATE,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun stopManualPolling() {
        synchronized(stateLock) {
            periodicTaskHandle?.cancel(false)
            periodicTaskHandle = null
        }
    }

    /**
     * Self-healing liveness check called from `DigitoxTrackerService.onStartCommand`
     * and `TrackerHeartbeat`.
     *
     * Guarantees that fallback UsageStats polling is running whenever
     * [DigitoxAccessibilityService.isConnected] is false and the device is
     * unlocked — even if a disconnect/unbind broadcast was missed.
     */
    fun ensureTrackingActive() {
        val accessibilityConnected = DigitoxAccessibilityService.isConnected
        isManualTrackingOn = !accessibilityConnected

        if (accessibilityConnected) {
            stopManualPolling()
            return
        }

        if (!isDeviceInteractiveAndUnlocked()) return

        val needsStart = synchronized(stateLock) {
            val handle = periodicTaskHandle
            handle == null || handle.isCancelled || handle.isDone
        }

        if (needsStart) {
            Log.w(TAG, "ensureTrackingActive: fallback polling was stopped — restarting")
            startManualPolling()
            if (!executorService.isShutdown) {
                executorService.submit { findLaunchedApp(RECOVERY_LOOKBACK_MS) }
            }
        }
    }

    /**
     * Detects which app is currently in the foreground using UsageStatsManager.
     *
     * Wrapped in `try/catch (Throwable)` because `ScheduledExecutorService`
     * permanently halts a repeating task if any uncaught exception escapes.
     *
     * @param msInPastFromLastCheck past millis from the last check
     */
    @WorkerThread
    private fun findLaunchedApp(msInPastFromLastCheck: Long = 0L) {
        try {
            val candidate: String? = synchronized(stateLock) {
                if (usageStatsManager == null) {
                    usageStatsManager =
                        context.getSystemService(USAGE_STATS_SERVICE) as? UsageStatsManager
                }

                val timeNow = System.currentTimeMillis()
                val start = lastUsageQueryTimestamp - msInPastFromLastCheck
                if (start >= timeNow) return@synchronized null
                lastUsageQueryTimestamp = timeNow

                val usageEvents = usageStatsManager?.queryEvents(start, timeNow)
                usageEvents?.let { events ->
                    val currentEvent = UsageEvents.Event()
                    while (events.hasNextEvent()) {
                        events.getNextEvent(currentEvent)
                        val packageName = currentEvent.packageName ?: continue
                        when (currentEvent.eventType) {
                            UsageEvents.Event.ACTIVITY_RESUMED -> {
                                // Deduplicate and move to the end so lastOrNull()
                                // always reflects the most recently resumed app.
                                activeApps.removeAll { it == packageName }
                                activeApps.add(packageName)
                            }

                            UsageEvents.Event.ACTIVITY_PAUSED,
                            UsageEvents.Event.ACTIVITY_STOPPED,
                            -> activeApps.removeAll { it == packageName }

                            else -> {}
                        }
                    }
                }

                activeApps.lastOrNull()
            }

            if (candidate != null && candidate != lastLaunchedApp) {
                invokeNewAppLaunched(candidate)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "findLaunchedApp: failed (polling kept alive)", t)
        }
    }

    /**
     * Invokes [onNewAppLaunched] when a new app is launched and tracking is not paused.
     */
    private fun invokeNewAppLaunched(packageName: String) {
        lastLaunchedApp = packageName
        if (isTrackingPaused || packageName.isEmpty()) return

        onNewAppLaunched.invoke(packageName)
    }

    fun reInvokeLastLaunchEvent() = invokeNewAppLaunched(lastLaunchedApp)

    /**
     * Pauses or resumes app launch tracking.
     *
     * @param shouldPause True to pause tracking, false to resume.
     */
    fun pauseResumeTracking(shouldPause: Boolean) {
        isTrackingPaused = shouldPause
        if (!shouldPause) invokeNewAppLaunched(lastLaunchedApp)
    }

    /**
     * Detects if any app was opened in the last 6 hours and is still active.
     * Shows overlay if that app is marked as a distracting bedtime app.
     */
    fun detectActiveAppForBedtime() {
        if (!executorService.isShutdown) {
            executorService.submit { findLaunchedApp(RECOVERY_LOOKBACK_MS) }
        }
    }

    fun dispose() {
        lockUnlockReceiver.unRegister(context)
        accessibilityReceiver.unRegister(context)

        stopManualPolling()
        executorService.shutdownNow()

        cancelReminders.invoke()
        dismissOverlay.invoke()
    }
}
