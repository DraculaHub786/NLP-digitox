package com.nlp.digitox.services.accessibility

import android.content.Context
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.nlp.digitox.helpers.device.TamperProtection
import com.nlp.digitox.helpers.storage.SharedPrefsHelper

/**
 * Enforces "device feature" blocking — currently the tamper-protection guard.
 *
 * This used to key off Device Admin, which is exactly what made payment apps
 * flag the device. The enforcement now belongs entirely to [TamperGuard], which
 * identifies the dangerous screens by their own content and window class
 * instead of by a permission the app had to hold.
 */
class DeviceFeaturesManager(
    private val context: Context,
    private val blockedContentGoBack: () -> Unit,
) {

    /**
     * Applies the tamper guard to the current screen, if tamper protection is on.
     *
     * Called from the accessibility service's worker thread for events coming
     * from any guarded package.
     *
     * Deliberately takes no wellbeing settings: the guard must work whether or
     * not the user configured content blocking. See the comment in
     * [DigitoxAccessibilityService.handleEvent].
     *
     * @param packageName The package that produced the event.
     * @param node The active window's node tree.
     * @param windowClass The event's `className`; for a window-state change this
     *   is the Activity now in front, and is what lets the guard tell the
     *   dangerous Settings pages apart from the safe permission pages.
     */
    fun blockFeatures(
        packageName: String,
        node: AccessibilityNodeInfo,
        windowClass: String?,
    ) {
        if (!TamperProtection.isEnabled(context)) return

        try {
            if (TamperGuard.isProtectedScreenOpen(context, packageName, node, windowClass)) {
                blockedContentGoBack.invoke()
            }
        } catch (e: Exception) {
            // A guard that throws must not take the service down with it: the
            // fallback is "this screen was not blocked", which is the same state
            // the user had before tamper protection existed.
            Log.e(TAG, "blockFeatures: tamper guard failed", e)
            SharedPrefsHelper.insertCrashLogToPrefs(context, e)
        }
    }

    private companion object {
        const val TAG = "Digitox.DeviceFeaturesManager"
    }
}
