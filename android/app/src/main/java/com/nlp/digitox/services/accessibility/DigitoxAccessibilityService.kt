package com.nlp.digitox.services.accessibility

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SCROLLED
import android.view.accessibility.AccessibilityEvent.TYPE_WINDOWS_CHANGED
import android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.nlp.digitox.AppConstants.FACEBOOK_PACKAGE
import com.nlp.digitox.AppConstants.INSTAGRAM_PACKAGE
import com.nlp.digitox.AppConstants.REDDIT_PACKAGE
import com.nlp.digitox.AppConstants.SNAPCHAT_PACKAGE
import com.nlp.digitox.AppConstants.THREADS_PACKAGE
import com.nlp.digitox.AppConstants.X_PACKAGE
import com.nlp.digitox.AppConstants.YOUTUBE_PACKAGE
import com.nlp.digitox.R
import com.nlp.digitox.enums.PlatformFeatures
import com.nlp.digitox.helpers.device.TamperProtection
import com.nlp.digitox.helpers.storage.SharedPrefsHelper
import com.nlp.digitox.models.Wellbeing
import com.nlp.digitox.receivers.DeviceAppsChangedReceiver
import com.nlp.digitox.utils.ThreadUtils
import com.nlp.digitox.utils.executors.Throttler
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * An AccessibilityService that monitors app usage and blocks access to specified content based on user settings.
 *
 * ### Why the event path looks the way it does
 *
 * The previous version, for **every** event of **every** app, called
 * `rootInActiveWindow` — a cross-process binder call that materialises a node
 * tree — on a four-thread pool with an unbounded queue, and read `event.*`
 * fields *inside* the worker lambda after the framework had already recycled
 * the pooled event. That was both expensive (exactly the "high background
 * consumption" signal OEM battery managers punish) and subtly incorrect (stale
 * or null fields), and `submit {}` swallowed any exception without a trace.
 *
 * Now:
 *  - only three event types are subscribed to, and a scroll from an app nobody
 *    watches returns before any binder call;
 *  - scrolls are rate-limited, so a burst collapses instead of queueing;
 *  - everything needed is copied out of the event **before** the method
 *    returns, and the work runs on one worker with a tiny bounded queue that
 *    discards the oldest item rather than growing without limit;
 *  - every failure is logged and crash-logged, never silently dropped;
 *  - the package sets are immutable snapshots swapped atomically, so the worker
 *    can read them without a lock and without seeing a half-built set.
 */
class DigitoxAccessibilityService : AccessibilityService(), OnSharedPreferenceChangeListener {
    companion object {
        private const val TAG = "Digitox.DigitoxAccessibilityService"

        const val ACTION_PERFORM_HOME_PRESS = "com.nlp.digitox.action.performHomePress"
        const val ACTION_MIDNIGHT_ACCESSIBILITY_RESET =
            "com.nlp.digitox.action.midnightAccessibilityReset"
        const val ACTION_TAMPER_PROTECTION_CHANGED =
            "com.nlp.digitox.action.tamperProtectionChanged"

        /**
         * True only between [onServiceConnected] and [onUnbind]/[onDestroy].
         *
         * Process-local on purpose. `ActivityManager.getRunningServices()` — what
         * `Utils.isServiceRunning` uses — also reports an *unbound* instance
         * created by a stray `startService()`, which made the app believe
         * blocking was live while Android had never connected the service. A
         * killed process reads this as false automatically, which is the truth.
         */
        @Volatile
        var isConnected: Boolean = false
            private set

        /** Events worth waking a worker for. */
        private val desiredEvents = setOf(
            TYPE_WINDOWS_CHANGED,
            TYPE_WINDOW_STATE_CHANGED,
            TYPE_VIEW_SCROLLED,
        )

        /**
         * Minimum gap between two scroll events for the same app.
         *
         * A flick produces dozens of them per second, and each one costs a
         * `rootInActiveWindow` round trip. 200 ms is far below what a human can
         * read on screen, so nothing observable is lost.
         */
        private const val SCROLL_MIN_INTERVAL_MS = 200L

        // Immutable snapshots, swapped atomically by refreshServiceConfig().
        @Volatile private var browserPackages: Set<String> = emptySet()
        @Volatile private var shortsPlatformPackages: Set<String> = emptySet()
        @Volatile private var devicePlatformPackages: Set<String> = emptySet()

        /** Union of the three sets: the cheap pre-filter in the event path. */
        @Volatile private var watchedPackages: Set<String> = emptySet()
    }

    /**
     * One worker, four slots, oldest dropped.
     *
     * Concurrency was never the point — the work is a handful of node lookups —
     * and an unbounded queue of binder calls is precisely how a burst becomes a
     * backlog that outlives the screen it was analysing.
     */
    private val worker = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(4),
        ThreadPoolExecutor.DiscardOldestPolicy(),
    )

    /** Still used for the toast/back gesture, which has its own 500 ms window. */
    private val throttler: Throttler = Throttler(500L)

    private val deviceAppsChangedReceiver: DeviceAppsChangedReceiver =
        DeviceAppsChangedReceiver(onAppsChanged = { refreshServiceConfig() })

    private lateinit var shortsPlatformManager: ShortsPlatformManager
    private lateinit var browserManager: BrowserManager
    private lateinit var deviceFeaturesManager: DeviceFeaturesManager
    private lateinit var trackingManager: TrackingManager

    private var wellbeing = Wellbeing()
    private var dynamicallyBlockedWebsites: Set<String> = emptySet()

    /** Main-thread only; the worker is rate-limited by a single writer anyway. */
    private var lastScrollWorkAt = 0L

    override fun onCreate() {
        super.onCreate()

        trackingManager = TrackingManager(context = this)
        deviceFeaturesManager = DeviceFeaturesManager(
            context = this,
            blockedContentGoBack = this::goBackWithToast,
        )
        shortsPlatformManager = ShortsPlatformManager(
            context = this,
            blockedContentGoBack = this::goBackWithToast,
        )
        browserManager = BrowserManager(
            context = this,
            shortsPlatformManager = shortsPlatformManager,
            blockedContentGoBack = this::goBackWithToast,
        )

        // Register shared prefs listener and load data
        SharedPrefsHelper.registerUnregisterListenerToListenablePrefs(this, true, this)
        val initialWellbeing = SharedPrefsHelper.getSetWellBeingSettings(this, null)
        dynamicallyBlockedWebsites =
            SharedPrefsHelper.getSetDynamicallyBlockedWebsites(this, null)
        wellbeing = initialWellbeing.copy(dynamicallyBlockedWebsites = dynamicallyBlockedWebsites)

        // Register listener for install and uninstall events
        deviceAppsChangedReceiver.register(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_MIDNIGHT_ACCESSIBILITY_RESET -> {
                shortsPlatformManager.resetShortsScreenTime()
                Log.d(TAG, "onStartCommand: Midnight reset completed")
            }

            ACTION_TAMPER_PROTECTION_CHANGED -> {
                Log.d(TAG, "onStartCommand: Tamper protection changed")
                refreshServiceConfig()
            }

            ACTION_PERFORM_HOME_PRESS -> {
                Log.d(TAG, "onStartCommand: Pressing home button")
                goBackWithToast(GLOBAL_ACTION_HOME)
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onServiceConnected() {
        // Any install that still holds the old Device Admin role loses it here,
        // keeping the tamper flag. Runs before the config refresh so the guard
        // is already governed by the new mechanism on the very first event.
        TamperProtection.migrateLegacyAdmin(this)

        refreshServiceConfig()
        trackingManager.stopManualTracking()
        isConnected = true
        Log.d(TAG, "onServiceConnected: Accessibility service started successfully")
        super.onServiceConnected()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || worker.isShutdown) return

        val type = event.eventType
        if (type !in desiredEvents) return

        // Copy everything needed NOW. The framework pools AccessibilityEvents:
        // touching `event` after this method returns yields stale or null fields.
        val eventPackage = event.packageName?.toString() ?: return

        if (type == TYPE_VIEW_SCROLLED) {
            // No binder call for apps nobody is watching.
            if (eventPackage !in watchedPackages) return
            val now = SystemClock.uptimeMillis()
            if (now - lastScrollWorkAt < SCROLL_MIN_INTERVAL_MS) return
            lastScrollWorkAt = now
        }

        val redditSource = if (eventPackage == REDDIT_PACKAGE) event.source else null

        // The window class is what distinguishes the dangerous Settings pages
        // (App info, Accessibility details) from the safe ones that merely show
        // the app name — usage access, overlay and battery all display our
        // label too. For TYPE_WINDOW_STATE_CHANGED the class is the Activity
        // that came to the front, which is the most reliable identifier
        // TamperGuard has. Copied out here for the same pooling reason as the
        // package name.
        val windowClass = event.className?.toString()

        try {
            worker.execute { handleEvent(eventPackage, redditSource, windowClass) }
        } catch (e: Exception) {
            // Only reachable if the pool was shut down between the checks above.
            Log.w(TAG, "onAccessibilityEvent: could not enqueue event", e)
        }
    }

    /**
     * Worker body: resolve the node tree once, then dispatch.
     *
     * Wrapped in a `catch (Throwable)` because a worker thread that dies takes
     * every future event with it, and the previous implementation swallowed
     * exceptions silently, so that failure mode was invisible.
     */
    private fun handleEvent(
        eventPackage: String,
        redditSource: AccessibilityNodeInfo?,
        windowClass: String?,
    ) {
        try {
            val node = if (eventPackage == REDDIT_PACKAGE) redditSource
            else rootInActiveWindow ?: redditSource

            node ?: return

            // Broadcast event
            trackingManager.onNewEvent("${node.packageName}")

            // Two independent reasons to do work here, and they are NOT the
            // same condition:
            //
            //  - tamper protection guards system screens and must work no
            //    matter what the user configured for content blocking;
            //  - content blocking (shorts, browsers, sites) depends on the
            //    wellbeing settings.
            //
            // Gating both behind `shouldBlockContent()` — which only reads the
            // wellbeing settings — meant the tamper guard never ran for a user
            // who had not also configured shorts or website blocking. That is
            // the common case: tamper protection is enabled on the permissions
            // screen, long before any blocklist exists.
            val tamperGuardActive =
                TamperProtection.isEnabled(this) && eventPackage in devicePlatformPackages

            if (!tamperGuardActive && !shouldBlockContent()) return

            processEventInBackground(
                packageName = eventPackage,
                node = node,
                wellBeing = wellbeing.copy(
                    blockedWebsites = wellbeing.blockedWebsites +
                        dynamicallyBlockedWebsites,
                ),
                windowClass = windowClass,
            )
        } catch (t: Throwable) {
            Log.e(TAG, "handleEvent: failed for $eventPackage", t)
            SharedPrefsHelper.insertCrashLogToPrefs(this, Exception(t))
        }
    }

    /**
     * Processes accessibility event in background thread instead of main thread.
     *
     * @param packageName The package name of the app generating the event.
     * @param node        The accessibility node representing the UI element currently in focus.
     */
    private fun processEventInBackground(
        packageName: String,
        node: AccessibilityNodeInfo,
        wellBeing: Wellbeing,
        windowClass: String?,
    ) {
        try {
            when (packageName) {
                in devicePlatformPackages ->
                    deviceFeaturesManager.blockFeatures(
                        packageName = packageName,
                        node = node,
                        windowClass = windowClass,
                    )

                in shortsPlatformPackages ->
                    shortsPlatformManager.blockDistraction(packageName, node, wellBeing)

                in browserPackages ->
                    browserManager.blockDistraction(packageName, node, wellBeing)
            }
        } catch (e: Exception) {
            Log.e(
                TAG,
                "processEventInBackground: Failed to process accessibility event in background",
                e,
            )
            SharedPrefsHelper.insertCrashLogToPrefs(this, e)
        }
    }

    /**
     * Determines whether content should be blocked based on the current settings.
     *
     * @return `true` if content should be blocked based on the current settings,
     * `false` otherwise.
     */
    private fun shouldBlockContent(): Boolean {
        return wellbeing.blockedFeatures.isNotEmpty() ||
            wellbeing.blockedWebsites.isNotEmpty() ||
            dynamicallyBlockedWebsites.isNotEmpty() ||
            wellbeing.nsfwWebsites.isNotEmpty() ||
            wellbeing.blockNsfwSites
    }

    /**
     * Performs the back action and shows a toast message indicating that the content is blocked.
     */
    private fun goBackWithToast(customAction: Int? = null) {
        throttler.submit {
            ThreadUtils.runOnMainThread {
                // Perform the back action (can be done on background thread)
                performGlobalAction(customAction ?: GLOBAL_ACTION_BACK)

                // Post Toast to main thread
                Toast.makeText(
                    this@DigitoxAccessibilityService,
                    getString(R.string.toast_blocked_content),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    /**
     * Rebuilds the watched-package snapshots.
     *
     * Built into **locals** and published once at the end: publishing as we go
     * would let a worker observe a half-filled set and skip a real block.
     */
    private fun refreshServiceConfig() {
        try {
            val browsers = mutableSetOf<String>()
            val shorts = mutableSetOf<String>()
            val device = mutableSetOf<String>()

            val pm = packageManager

            // Tamper protection used to be enforced by holding Device Admin.
            // It is now a flag plus TamperGuard, which needs its Settings and
            // installer packages in the watched set to receive their events.
            if (TamperProtection.isEnabled(this)) {
                device.addAll(TamperGuard.guardedPackages(this))
            }

            // Fetch installed browser packages
            val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse("http://www.google.com"))
            pm.queryIntentActivities(browserIntent, PackageManager.MATCH_ALL).forEach {
                browsers.add(it.activityInfo.packageName)
            }

            wellbeing.blockedFeatures.forEach { feature ->
                when (feature) {
                    // Instagram
                    PlatformFeatures.INSTAGRAM_REELS,
                    PlatformFeatures.INSTAGRAM_EXPLORE,
                    -> shorts.add(INSTAGRAM_PACKAGE)

                    // Snapchat
                    PlatformFeatures.SNAPCHAT_SPOTLIGHT,
                    PlatformFeatures.SNAPCHAT_DISCOVER,
                    -> shorts.add(SNAPCHAT_PACKAGE)

                    // Facebook
                    PlatformFeatures.FACEBOOK_REELS ->
                        shorts.add(FACEBOOK_PACKAGE)

                    // Reddit
                    PlatformFeatures.REDDIT_SHORTS ->
                        shorts.add(REDDIT_PACKAGE)

                    // Youtube
                    PlatformFeatures.YOUTUBE_SHORTS -> {
                        // Add official package
                        shorts.add(YOUTUBE_PACKAGE)

                        // Now add other unofficial clients
                        val ytIntent =
                            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com"))
                        pm.queryIntentActivities(ytIntent, PackageManager.MATCH_ALL)
                            .filterNot { browsers.contains(it.activityInfo.packageName) }
                            .forEach {
                                shorts.add(it.activityInfo.packageName)
                            }
                    }

                    // X (Twitter)
                    PlatformFeatures.X_VIDEOS ->
                        shorts.add(X_PACKAGE)

                    // Threads
                    PlatformFeatures.THREADS_REELS ->
                        shorts.add(THREADS_PACKAGE)
                }
            }

            // Load nsfw website domains if needed
            if (wellbeing.blockNsfwSites) BrowserManager.initializeNsfwDomains(this)
            else BrowserManager.clearNsfwDomains()

            // Publish atomically: readers see either the old set or the new one.
            browserPackages = browsers
            shortsPlatformPackages = shorts
            devicePlatformPackages = device
            watchedPackages = browsers + shorts + device

            Log.d(
                TAG,
                "refreshServiceConfig: Accessibility service config updated successfully: " +
                    "settings: $wellbeing | " +
                    "device platforms: $device | " +
                    "short platforms: $shorts | " +
                    "browsers: $browsers",
            )
        } catch (e: Exception) {
            Log.e(TAG, "refreshServiceConfig: Failed to refresh service info", e)
            SharedPrefsHelper.insertCrashLogToPrefs(this, e)
        }
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences, changedKey: String?) {
        changedKey?.let { key ->
            when (key) {
                SharedPrefsHelper.PREF_KEY_WELLBEING_SETTINGS -> {
                    Log.d(TAG, "OnSharedPrefsChanged: Key changed = $changedKey")
                    wellbeing = SharedPrefsHelper.getSetWellBeingSettings(this, null)
                        .copy(dynamicallyBlockedWebsites = dynamicallyBlockedWebsites)
                    refreshServiceConfig()
                }

                SharedPrefsHelper.PREF_KEY_DYNAMIC_BLOCKED_WEBSITES -> {
                    Log.d(TAG, "OnSharedPrefsChanged: Dynamic blocked websites changed")
                    dynamicallyBlockedWebsites =
                        SharedPrefsHelper.getSetDynamicallyBlockedWebsites(this, null)
                    wellbeing = wellbeing.copy(dynamicallyBlockedWebsites = dynamicallyBlockedWebsites)
                }

                // Toggling tamper protection must change the guarded package set
                // immediately, not on the next service restart.
                TamperProtection.PREF_KEY_ENABLED -> {
                    Log.d(TAG, "OnSharedPrefsChanged: Tamper protection toggled")
                    refreshServiceConfig()
                }
            }
        }
    }

    /**
     * Locale changes alter the localised labels the tamper guard matches on, so
     * the cached resolution has to be rebuilt.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        TamperGuard.invalidate()
        refreshServiceConfig()
        super.onConfigurationChanged(newConfig)
    }

    override fun onInterrupt() {
    }

    override fun onUnbind(intent: Intent?): Boolean {
        isConnected = false
        // Resume UsageStats fallback immediately when unbound without destroy,
        // otherwise BOTH Accessibility and manual polling would stop together.
        runCatching { trackingManager.startManualTracking() }
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        isConnected = false

        try {
            worker.shutdownNow()
            trackingManager.startManualTracking()

            // Unregister prefs listener and receiver
            deviceAppsChangedReceiver.unRegister(this)
            SharedPrefsHelper.registerUnregisterListenerToListenablePrefs(this, false, this)
        } catch (e: Exception) {
            Log.w(TAG, "onDestroy: cleanup failed (non-fatal)", e)
        }

        Log.d(TAG, "onDestroy: Accessibility service destroyed")
        super.onDestroy()
    }
}
