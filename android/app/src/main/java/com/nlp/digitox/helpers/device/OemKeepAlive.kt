package com.nlp.digitox.helpers.device

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.nlp.digitox.helpers.storage.SharedPrefsHelper
import java.util.Locale

/**
 * Opens the manufacturer-specific "auto-start / background activity" screen.
 *
 * These are not part of the public Android SDK — the components below are
 * best-effort deep links into the OEM Settings apps. Deliberately *advisory*:
 * nothing here gates onboarding or the dashboard, it only gives the user one tap
 * to the switch their OEM hid.
 *
 * Keeping the tracker alive is a known-hard problem on Android; the honest
 * framing is "make the switch easy to find", not "survive a force-stop".
 */
object OemKeepAlive {
    private const val TAG = "Digitox.OemKeepAlive"

    /**
     * One OEM family's candidate entry points.
     *
     * A *list* per brand, because these components get renamed between ROM
     * versions. The previous single-branch-per-brand `when` meant one rename on
     * one ROM shipped "no OEM screen" with nowhere to add a fallback.
     */
    private data class Target(val brands: Set<String>, val components: List<ComponentName>)

    private val targets = listOf(
        Target(
            setOf("xiaomi", "redmi", "poco"),
            listOf(
                ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity",
                ),
            ),
        ),
        Target(
            setOf("oppo", "realme", "oneplus"),
            listOf(
                ComponentName(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.permission.startup.StartupAppListActivity",
                ),
            ),
        ),
        Target(
            setOf("vivo", "iqoo"),
            listOf(
                ComponentName(
                    "com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
                ),
            ),
        ),
        Target(
            setOf("samsung"),
            listOf(
                ComponentName(
                    "com.samsung.android.lool",
                    "com.samsung.android.sm.ui.battery.BatteryActivity",
                ),
            ),
        ),
        Target(
            setOf("huawei", "honor"),
            listOf(
                ComponentName(
                    "com.huawei.systemmanager",
                    "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
                ),
            ),
        ),
    )

    /**
     * Whether an OEM-specific screen actually exists on this device.
     *
     * Resolved rather than attempted: launching a missing activity throws inside
     * a tap handler, where the user only sees nothing happen. The UI needs to
     * know *before* it offers the button, or show OEM guidance instead.
     */
    fun hasScreen(context: Context): Boolean = candidates(context).isNotEmpty()

    private fun candidates(context: Context): List<Intent> {
        val manufacturer = Build.MANUFACTURER.lowercase(Locale.ROOT)
        return targets
            .filter { target -> target.brands.any { manufacturer.contains(it) } }
            .flatMap { it.components }
            .map { component ->
                Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            .filter { intent -> intent.resolveActivity(context.packageManager) != null }
    }

    /**
     * Opens the OEM background/auto-start settings screen.
     *
     * @return true when an OEM-specific screen was opened, false when we fell
     *         back to the generic app-details page or nothing could be opened —
     *         so the caller can show OEM guidance instead of claiming success.
     */
    fun openBackgroundSettings(context: Context): Boolean {
        candidates(context).firstOrNull()?.let { intent ->
            return runCatching {
                context.startActivity(intent)
                Log.d(TAG, "Opened OEM background settings for ${Build.MANUFACTURER}")
                true
            }.onFailure {
                Log.w(TAG, "OEM background screen refused to launch", it)
                SharedPrefsHelper.insertCrashLogToPrefs(context, it)
            }.getOrDefault(false)
        }

        // Fallback: the app's own details page, where battery restrictions live
        // on stock Android.
        return runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            false
        }.onFailure { Log.e(TAG, "Could not open app details settings either", it) }
            .getOrDefault(false)
    }
}
