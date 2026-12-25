package com.nlp.digitox.services.accessibility

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import com.nlp.digitox.R

/**
 * The accessibility-based replacement for Device Admin tamper protection.
 *
 * It guards the three screens through which this app can be removed or
 * neutralised:
 *
 *  - **App info** for Digitox, which hosts *Force stop* and *Uninstall*.
 *  - **Accessibility detail** for Digitox, where the service can be switched off.
 *  - **The system uninstall dialog**, which names the app.
 *
 * Three rules keep this portable:
 *
 *  - Nothing is hard-coded per ROM. The packages that own those screens are
 *    resolved at runtime from the intents themselves (see [resolve]).
 *  - **Primary signal: the window class name.** `AppInfoDashboardActivity`,
 *    `InstalledAppDetails`, `AccessibilityDetailsSettingsFragment` and friends
 *    are stable across locales and are exactly what distinguishes the dangerous
 *    pages from the safe ones (usage access, overlay, battery all host a toggle
 *    and all show the app name, but none can uninstall or disable us).
 *  - **Secondary signal: the localised "Force stop"/"Uninstall" labels**, read
 *    from the Settings app's own resources, for ROMs with custom class names.
 *
 * Every path first requires the page to actually *mention* this app, so a list
 * of all installed apps — which also contains our label — can never match.
 */
object TamperGuard {
    private const val TAG = "Digitox.TamperGuard"

    /**
     * Window/activity class names that mean "this screen can destroy the app".
     *
     * Matched case-insensitively as substrings, because OEMs wrap the AOSP
     * activities in their own packages (e.g.
     * `com.miui.securitycenter.AppInfoDashboardActivity`).
     */
    private val APP_INFO_CLASS_HINTS = listOf(
        "InstalledAppDetails",
        "AppInfoDashboard",
        "AppInfoActivity",
        "ApplicationDetails",
        "AppDetail",
    )

    private val ACCESSIBILITY_DETAIL_CLASS_HINTS = listOf(
        "AccessibilityDetails",
        "AccessibilityServiceDetails",
        "AccessibilitySettings",
    )

    /**
     * Class names of Settings pages that show our label *and* a toggle but must
     * stay reachable — these are the permission flows the user legitimately
     * needs. Checked before the generic toggle heuristic below so that granting
     * usage access or overlay access is never blocked.
     */
    private val SAFE_CLASS_HINTS = listOf(
        "UsageAccess",
        "DrawOverlay",
        "OverlayDetails",
        "SystemAlertWindow",
        "HighPower",
        "Battery",
        "NotificationAccess",
        "NotificationListener",
        "NotificationAssistant",
        "VrListener",
        "PictureInPicture",
        "WriteSettings",
        "ManageExternalSources",
    )

    /**
     * String resource names in the platform Settings app that mean "this screen
     * can destroy the app". Best-effort by design: a ROM that renames them just
     * loses that one extra signal, it does not crash.
     */
    private val FORCE_STOP_RES_NAMES = listOf("force_stop", "force_stop_app")
    private val UNINSTALL_RES_NAMES = listOf("uninstall_text", "uninstall", "menu_uninstall")

    /** Everything resolved for the current configuration, or null when stale. */
    @Volatile
    private var resolved: Resolved? = null

    private class Resolved(
        /** Packages that host "App info" and the accessibility list. */
        val settings: Set<String>,
        /** Packages that host the uninstall flow (often the launcher/installer). */
        val installers: Set<String>,
        /** Localised "Force stop"/"Uninstall" labels, when the ROM exposes them. */
        val destructiveLabels: Set<String>,
    )

    /**
     * Invalidates the cached resolution.
     *
     * Call on locale change (`onConfigurationChanged`) and when packages change,
     * because a newly installed launcher can take over the uninstall flow.
     */
    fun invalidate() {
        resolved = null
    }

    /**
     * Packages the accessibility service should treat as guarded.
     *
     * Feeds `devicePlatformPackages` when
     * [com.nlp.digitox.helpers.device.TamperProtection] is on, so events from
     * these packages reach [isProtectedScreenOpen].
     */
    fun guardedPackages(context: Context): Set<String> {
        val r = resolve(context)
        return r.settings + r.installers
    }

    /**
     * Whether the currently focused screen is one of the protected ones.
     *
     * @param packageName Package that produced the accessibility event.
     * @param root The active window's node tree.
     * @param windowClass The event's `className` — for
     *   `TYPE_WINDOW_STATE_CHANGED` this is the Activity that came to the front,
     *   which is the single most reliable way to tell the pages apart.
     */
    fun isProtectedScreenOpen(
        context: Context,
        packageName: String,
        root: AccessibilityNodeInfo,
        windowClass: String?,
    ): Boolean {
        val r = resolve(context)
        val inSettings = packageName in r.settings
        val inInstaller = packageName in r.installers
        if (!inSettings && !inInstaller) return false

        val labels = appLabels(context)

        // Both branches below require the page to be *about us*. Without this,
        // the "all apps" list would match on our own label.
        val mentionsApp = labels.any { label ->
            root.findAccessibilityNodeInfosByText(label).isNotEmpty()
        }
        if (!mentionsApp) return false

        // The system uninstall dialog embeds our name in its message; there is
        // no separate title to match, so the presence of the label is the signal.
        if (inInstaller) return true

        val cls = windowClass.orEmpty()

        // 1. Class-based — exact and language-independent.
        if (APP_INFO_CLASS_HINTS.any { cls.contains(it, ignoreCase = true) }) return true
        if (ACCESSIBILITY_DETAIL_CLASS_HINTS.any { cls.contains(it, ignoreCase = true) }) return true

        // 2. A localised destructive control on a page about us. Covers OEMs
        //    whose class names we do not recognise.
        if (r.destructiveLabels.any { label ->
                root.findAccessibilityNodeInfosByText(label).isNotEmpty()
            }
        ) {
            return true
        }

        // 3. Last resort: a toggle on a page about us whose class we do not
        //    recognise, and which is not one of the safe permission pages.
        //    This is what keeps the accessibility detail page blocked on a ROM
        //    that renamed its activity.
        val isKnownSafePage = SAFE_CLASS_HINTS.any { cls.contains(it, ignoreCase = true) }
        if (isKnownSafePage) return false

        val titleIsApp = labels.any { label ->
            root.findAccessibilityNodeInfosByText(label).any { it.text?.toString() == label }
        }
        return titleIsApp && hasToggle(root)
    }

    /** True when the page exposes an on/off switch. */
    private fun hasToggle(root: AccessibilityNodeInfo): Boolean {
        if (root.className?.toString()?.contains("Switch", ignoreCase = true) == true) return true

        // Depth-first, bounded: a Settings page is a handful of levels deep, and
        // an unbounded walk over a hostile tree could stall the worker thread.
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var visited = 0
        while (stack.isNotEmpty() && visited < 400) {
            val node = stack.removeLast()
            visited++
            if (node.className?.toString()?.contains("Switch", ignoreCase = true) == true) return true
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let(stack::addLast)
            }
        }
        return false
    }

    /**
     * Names this app can appear under. `app_name` is the canonical one; the
     * resolved label is added in case a build/flavour overrides it.
     */
    private fun appLabels(context: Context): Set<String> = buildSet {
        runCatching { context.getString(R.string.app_name) }.getOrNull()
            ?.takeIf { it.isNotBlank() }?.let(::add)
        runCatching {
            val info = context.packageManager.getApplicationInfo(context.packageName, 0)
            context.packageManager.getApplicationLabel(info).toString()
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let(::add)
    }

    private fun resolve(context: Context): Resolved =
        resolved ?: synchronized(this) { resolved ?: build(context).also { resolved = it } }

    /**
     * Resolves which packages own the dangerous screens, via the intents
     * themselves rather than a hard-coded list.
     *
     * The installer set subtracts the settings set on purpose: some OEMs route
     * uninstall through the Settings app, and letting that overlap would turn
     * every Settings page into a blocked page.
     */
    private fun build(context: Context): Resolved {
        val pm = context.packageManager
        val self = Uri.parse("package:${context.packageName}")

        fun owners(vararg intents: Intent): Set<String> = intents
            .flatMap { intent ->
                pm.queryIntentActivities(
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PackageManager.MATCH_ALL,
                )
            }
            .mapNotNull { it.activityInfo?.packageName }
            .filter { it != context.packageName }
            .toSet()

        val settings = owners(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, self),
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
        )
        val installers = owners(
            Intent(Intent.ACTION_UNINSTALL_PACKAGE, self),
            Intent(Intent.ACTION_DELETE, self),
        ) - settings

        val destructiveLabels = settings
            .flatMap { pkg -> stringResources(pm, pkg, FORCE_STOP_RES_NAMES + UNINSTALL_RES_NAMES) }
            .toSet()

        return Resolved(
            settings = settings,
            installers = installers,
            destructiveLabels = destructiveLabels,
        )
    }

    /**
     * Reads the named string resources out of another app's resources.
     *
     * Wrapped because a third-party package can deny resource access at any
     * time; a missing label only weakens one signal, it must never crash the
     * accessibility service.
     */
    private fun stringResources(
        pm: PackageManager,
        packageName: String,
        names: List<String>,
    ): List<String> = names.mapNotNull { name ->
        runCatching {
            val res = pm.getResourcesForApplication(packageName)
            val id = res.getIdentifier(name, "string", packageName)
            if (id == 0) null else res.getString(id)
        }.getOrNull()
    }
}
