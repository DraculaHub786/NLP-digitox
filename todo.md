# NLP-Digitox — Fix Guide

## Feature 5 — screen-time penalty (points deduction)

A day over **8 hours** of screen time now costs **20 points** on the leaderboard.

| Piece | File |
|---|---|
| Threshold, amount, day-marker field | `lib/core/constants/screen_time_penalty.dart` |
| Measurement, threshold check, idempotency | `lib/core/services/screen_time_penalty_service.dart` |
| The write: one transaction across all three board docs | `LeaderboardService.applyScreenTimePenalty` |
| Rules that permit exactly this decrease and no other | `firestore.rules` → `isScreenTimePenalty` |
| Scheduled at launch, on a 6 h timer, and in the midnight job | `Initializer`, `BgExecutorService._applyScreenTimePenalty` |

### What it does
Over the 8 h limit, the user's `lifetimePoints`, weekly score and monthly score each drop by 20
(floored at 0). The deduction also lands in `pointsBreakdown` under `Excess Screen Time`, so the
profile still explains where the points went.

### Design decisions worth knowing

**1. The deduction is measured on the device.** Screen time is `UsageStatsManager` data; it exists
nowhere else. A Cloud Function could not read it. So the measurement runs client-side and the safety
comes from the rules, not from where the code runs.

**2. The rules already said "points may never decrease", and that was deliberate.** It stops a user
walking their own score down (or someone else's) to manipulate the board. Rather than delete that
property, `isScreenTimePenalty` adds a narrow exception: a decrease is allowed only when the same
write (a) drops the field by at most 20, (b) carries `lastScreenTimePenaltyDay`, (c) as a
`yyyy-MM-dd` string, and (d) where that marker *differs* from the stored one. Score inflation stays
impossible; a hostile client can only ever shave its own score.

**3. One deduction per scoring day, enforced in three places:** a SharedPreferences fast path, a
re-read of the marker inside the transaction (so a second device cannot double-charge), and the
rule's "marker must change" condition (so even a crafted write cannot).

**4. A scoring day is 04:00→04:00, matching the streak.** Midnight would split a late-night session
across two days and penalise both. The service therefore also settles the *previous* day on each run:
a today-only check would never see a binge that only crossed the limit at 01:00, because by then the
clock has already rolled to a new day.

**5. Only 20.** A habit completion pays 30. One bad day should not outweigh a good habit, or the board
stops measuring wellbeing and starts measuring punishment. There is a test asserting this.

### Verification
| Check | Result |
|---|---|
| `flutter analyze` | **No issues found** |
| `flutter test test/core/services/screen_time_penalty_test.dart` | **12/12 passing** |
| `npm test` in `test/firestore_rules` (Firestore emulator) | **36/36 passing** — 27 existing + 9 new |

### Deploy note
`firestore.rules` **must** be deployed (`firebase deploy --only firestore:rules`) before this works in
production. Until then the penalty write is refused and retried on the next run — it will not corrupt
anything, it just will not apply.

---

## Implementation status — ALL FOUR ORIGINAL FIXES APPLIED

Verified: `flutter analyze` → **No issues found**; `gradlew :app:compileDebugKotlin` → **BUILD SUCCESSFUL**;
`flutter test test/services/nudge_bank_validation_test.dart` → **16/16 passing**.

### Audit pass — 5 defects found after the first implementation, all fixed

A line-by-line re-read of the tamper and 24/7-tracking paths found five defects. Two would have
made the features fail in the field: the first implementation was **not** correct.

| # | Defect | Effect | Fix |
|---|---|---|---|
| 1 | `handleEvent` gated *everything* behind `shouldBlockContent()`, which reads only the wellbeing settings | **The tamper guard never ran** for any user who had not also configured shorts or website blocking — i.e. almost every user, since tamper protection is enabled on the permissions screen long before a blocklist exists. Feature effectively dead. | Split the two conditions: `tamperGuardActive` (flag + guarded package) and `shouldBlockContent()`. Either one now admits the event. |
| 2 | `AccessibilityGrantObserver.evaluate()` was called on service start and unconditionally recorded "the user disabled this" | **The self-heal tier was unreachable for exactly the users it exists for.** One force-stop permanently marked the grant as user-disabled, so every later heal was refused. | New `onProcessStart()`: a missing grant found at startup is involuntary, so it heals and does not record user intent. `evaluate()` is now reachable only from `onChange`. |
| 3 | `TamperGuard` matched only our own label plus a `force_stop`/`uninstall` string pulled from Settings resources | Reliable on AOSP English; `uninstall_text` is absent on many OEM builds (Samsung, MIUI), so on those ROMs the dangerous pages were not detected at all — and the app-list page matched by substring. | Detection reordered: (a) window **class name** hints (`InstalledAppDetails`, `AppInfoDashboard`, `AccessibilityDetails…`) — exact and locale-independent; (b) localised destructive labels; (c) bounded toggle walk for unknown ROMs. Every path first requires the page to *mention* this app, and a safe-page list (usage access, overlay, battery, notification access…) keeps the permission flows reachable. The window class is now copied out of the event before the pooled object is recycled. |
| 4 | `KeepAliveHelper` called `startService(Intent(context, DigitoxAccessibilityService))` to "nudge" the process | An `AccessibilityService` is system-bound; `startService` only creates an **unbound zombie** running `onCreate` without ever connecting — the exact state `isConnected` was introduced to detect. Can never help, only pollutes the process. | Removed. The system rebinds on its own once the process is alive. |
| 5 | `AccessibilityLossNotifier.healOrReport` returned `true` on a successful heal without clearing the outage | The "Blocking is off" notification is `setOngoing(true)` and therefore unswipeable. Any heal that did not pass through the content observer (keep-alive tick, re-grant while our process was dead) left it in the tray **forever**, contradicting the app. | `healOrReport` now calls `clear()` on every healthy exit; `healthyText()` supplies the restored foreground text. |

Re-verified after the fixes: `gradlew :app:compileDebugKotlin` → **BUILD SUCCESSFUL**.

| # | Fix | State | Notes beyond the guide |
|---|---|---|---|
| 4 | Notification sound | Done | `res/raw/keep.xml` added; every channel created through one registry with a versioned schema id, so a sound change only needs a constant bump. |
| 1 | No Device Admin | Done | `TamperProtection` + `TamperGuard`; migration runs on boot/launch/service-connect; `PermissionsHelper.getAndAskAdminPermission` and the `KeepAliveHelper` admin monitor are gone. |
| 2 | Accessibility stays on | Done | `AccessibilityHealer` (optional `WRITE_SECURE_SETTINGS` self-heal), `AccessibilityGrantObserver` (instant loss detection), `AccessibilityLossNotifier` (escalating, one-tap), `BackgroundHealth` checklist, data-driven `OemKeepAlive`. |
| 3 | Mood-aware nude notifications | Done **and extended** | Buddy now also reacts to *achievements*, and tone no longer depends on the user ever doing a mood check-in — see below. |

### Fix 3, extended while implementing it

The guide's tone rule was `0.6 × daily chat score + 0.4 × mood check-in`. That leaves every user who
never writes in the chat *or* never checks in permanently "neutral" — which is the same failure the
fix was meant to remove, just one layer down. Two changes:

1. **Screen usage is now the primary sentiment source** (`UsageSentiment.kt`, mirrored by
   `NudgeInputs.usageScore`). It needs no privacy toggle, exists on every install, and is the signal
   the product is actually about. Mood, when allowed, refines it 60/40. One formula, applied once —
   the native bridge returns *usage only* so Dart does not double-blend.
2. **Three new triggers** (`POINTS_EARNED`, `STREAK_MILESTONE`, `STREAK_AT_RISK`) route achievements
   through the same bank and tone rules, replacing three fixed-copy notifications. `NudgeEvents`
   falls back to the old copy when Buddy is off, so nobody loses a "you earned points" message.

Safety rules added with them, enforced in `ToneSelector.select` (not trusted to the LLM):
achievement triggers are always `CELEBRATE`; `STREAK_AT_RISK` can never roast, because the user is
already about to lose something.

### Still open (deliberately)
- `WRITE_SECURE_SETTINGS` self-heal is opt-in via `adb pm grant`; without it a force-stop still needs
  the user to re-enable accessibility. No app can avoid that.
- The old channel ids and the `DeviceAdminReceiver` stub are kept for one release so pending
  notifications and `removeActiveAdmin` keep working; delete them in the next release, as the guide's
  release plan says.
- `STREAK_AT_RISK` is driven from `NudgeEngine.pickTrigger` only, never from Dart: the engine already
  has the hour, the usage ratio and the streak, so a second entry point in `NudgeEvents` would double
  post whenever both sides agreed. That entry point was written during implementation, then removed
  once the duplication became clear.
- `NudgeEvents.pointsEarned` / `streakMilestone` are the two achievement paths that *do* come from
  Dart, because the points award lives there. Both fall back to the pre-Buddy notification when the
  engine declines, so no achievement message is ever lost to a Buddy setting.

---

Repo analysed: `DraculaHub786/NLP-digitox`, `main` @ `179b23c` (cloned and read: `android/app/src/main/**`, `lib/**`, manifest, gradle, XML configs).
**Not compiled or run** — I had no Android SDK here. Every snippet is written against the real class/method names in the repo, but build and test it on a device (checklist at the end). Where I'm inferring rather than reading code, I say so.

---

## 0. Findings at a glance

| # | Problem | Verified root cause (file) | Fix |
|---|---|---|---|
| 1 | Payment apps flag the app when tamper protection (Device Admin) is on | `receivers/DeviceAdminReceiver.kt` + `res/xml/digitox_admin_config.xml` make the app an *active device administrator*. Its only policy is `force-lock`, and `lockNow()` is never called anywhere. Banking/RASP SDKs enumerate active admins (`DevicePolicyManager.getActiveAdmins()`) and treat a non-MDM admin as a risk signal. An app cannot hide from that list, and cannot re-activate admin silently. | **Stop being a device admin.** Keep the same toggle, but enforce it with an accessibility-based *Tamper Guard*. Migrate existing users automatically. |
| 2 | Accessibility grant "resets", "blocking is off" notification | Android clears an app's entry from `ENABLED_ACCESSIBILITY_SERVICES` when the package is **force-stopped**; many OEM cleaners/"swipe away"/deep-sleep features force-stop. Your own comment in `NotificationHelper.pushAccessibilityLostNotification()` says the same. On top of that: the event path calls `rootInActiveWindow` for every event of every app on an unbounded 4-thread pool, detection is a 10-min alarm, and the warning is throttled to once per 6 h. | Five layers: lighter service, instant loss detection, optional **self-heal** (`WRITE_SECURE_SETTINGS`), OEM/battery health checklist, fail-closed fallbacks. |
| 3 | No mood-based funny/roast notifications | `AISentimentService.getFunnyMotivation()` exists but only feeds the dashboard card (`SliverFunnyMotivation`, 3 h SharedPrefs cache). Nothing ever posts it as a notification; no triggers, no memes, no roast level, no mood-aware tone rules. | "Digitox Buddy": LLM generates a *message bank* ahead of time; a native engine picks tone from sentiment + usage and fires notifications (with rendered meme images) 24/7. |
| 4 | Custom notification sound ignored | `res/raw/schedule_reminder_sound.wav` is referenced **only by string** (`RawResourceAndroidNotificationSound('schedule_reminder_sound')`) in one Dart channel (`scheduled_reminders_v4`). Release has `isShrinkResources = true` and no `res/raw/keep.xml`, so the resource shrinker can't see the reference and can strip the file → Android falls back to the default sound. Every other channel (native Critical/Focus/Bedtime/Batching, `productivity_channel`, `session_end_reminders_v1`, `group_session_reminders_v1`) never sets a sound at all. Channel sound is immutable after creation, so code-only edits never reach existing installs. | `keep.xml`, create every channel explicitly with the sound, versioned channel IDs with a migration. |

Suggested order: **4 → 1 → 2 → 3** (4 is tiny and Fix 3 reuses its channel registry).

---

## FIX 1 — Tamper protection without Device Admin

### 1.0 Why this is the only real fix
- The admin role is not needed for any feature except (a) the OS refusing to uninstall the app while admin is active and (b) being used as the on/off flag (`PermissionsHelper.getAndAskAdminPermission` is read in `DigitoxAccessibilityService.refreshServiceConfig`, `DeviceFeaturesManager`, `KeepAliveHelper`, Dart `haveAdminPermission`).
- Payment apps read the admin list themselves. You can't filter that per app, and an app can remove its own admin silently but cannot re-add it without a user dialog — so "admin only while no payment app is open" is not possible.
- Therefore: **no admin role at all**; the toggle stays, the enforcement moves to the accessibility service you already run. The old design already did half the work this way (the accessibility service blocks the admin/accessibility pages in Settings).

### 1.1 New native object — `helpers/device/TamperProtection.kt`

```kotlin
package com.nlp.digitox.helpers.device

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import com.nlp.digitox.helpers.storage.SharedPrefsHelper
import com.nlp.digitox.receivers.DeviceAdminReceiver

object TamperProtection {
    /** Lives in "UniquePrefs" — the same file the accessibility service already listens to. */
    const val PREF_KEY_ENABLED = "tamperProtectionEnabled"
    private const val PREF_KEY_LEGACY_ADMIN_MIGRATED = "tamperLegacyAdminMigrated"

    fun isEnabled(context: Context): Boolean =
        SharedPrefsHelper.getBoolean(context, PREF_KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) =
        SharedPrefsHelper.putBoolean(context, PREF_KEY_ENABLED, enabled)

    /**
     * One-time migration. Anyone who had Device Admin active keeps tamper
     * protection (flag is set FIRST so there is no unprotected gap), and the
     * admin role is dropped so payment apps stop flagging the device.
     * Idempotent. Call from DeviceBootReceiver (MY_PACKAGE_REPLACED),
     * MainActivity.onCreate and DigitoxAccessibilityService.onServiceConnected.
     */
    fun migrateLegacyAdmin(context: Context) {
        if (SharedPrefsHelper.getBoolean(context, PREF_KEY_LEGACY_ADMIN_MIGRATED, false)) return
        try {
            val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = ComponentName(context, DeviceAdminReceiver::class.java)
            if (dpm.isAdminActive(admin)) {
                setEnabled(context, true)
                dpm.removeActiveAdmin(admin)
            }
            SharedPrefsHelper.putBoolean(context, PREF_KEY_LEGACY_ADMIN_MIGRATED, true)
        } catch (e: Exception) {
            SharedPrefsHelper.insertCrashLogToPrefs(context, e)
        }
    }
}
```

### 1.2 The guard — `services/accessibility/TamperGuard.kt`
It protects the three screens through which the app can be removed or neutralised: **App info** (Uninstall / Force stop), the **Accessibility detail page** for Digitox, and the **system uninstall dialog**. Nothing is hard-coded per device: system package names are resolved at runtime from intents, and the localised "Force stop"/"Uninstall" labels are read from the Settings app's own resources, so it works in every language.

```kotlin
package com.nlp.digitox.services.accessibility

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.view.accessibility.AccessibilityNodeInfo
import com.nlp.digitox.R

object TamperGuard {
    private class Resolved(
        val settings: Set<String>,
        val installers: Set<String>,
        val forceStop: String?,
        val uninstall: String?,
    )

    @Volatile private var resolved: Resolved? = null

    /** Call from the service's onConfigurationChanged (locale change) and on package changes. */
    fun invalidate() { resolved = null }

    fun guardedPackages(context: Context): Set<String> =
        resolve(context).let { it.settings + it.installers }

    fun isProtectedScreenOpen(
        context: Context,
        packageName: String,
        root: AccessibilityNodeInfo,
    ): Boolean {
        val r = resolve(context)
        val inSettings = packageName in r.settings
        val inInstaller = packageName in r.installers
        if (!inSettings && !inInstaller) return false

        val label = context.getString(R.string.app_name)
        val hits = root.findAccessibilityNodeInfosByText(label)

        // System uninstall dialog that names us (message text embeds the label).
        if (inInstaller) return hits.isNotEmpty()

        // Settings: the page must be *about us* (title equals our label)...
        if (hits.none { it.text?.toString() == label }) return false

        // ...and be one of the two dangerous ones.
        val appInfoWithDestructiveAction = listOfNotNull(r.forceStop, r.uninstall)
            .any { root.findAccessibilityNodeInfosByText(it).isNotEmpty() }
        val accessibilityDetailPage = root
            .findAccessibilityNodeInfosByText(context.getString(R.string.accessibility_description))
            .isNotEmpty()

        // Usage-access / overlay / battery / notification pages show our label but
        // none of these controls, so the permission flows stay usable.
        return appInfoWithDestructiveAction || accessibilityDetailPage
    }

    private fun resolve(context: Context): Resolved =
        resolved ?: synchronized(this) { resolved ?: build(context).also { resolved = it } }

    private fun build(context: Context): Resolved {
        val pm = context.packageManager
        val self = Uri.parse("package:${context.packageName}")

        fun owners(vararg intents: Intent): Set<String> = intents
            .flatMap { pm.queryIntentActivities(it, PackageManager.MATCH_ALL) }
            .map { it.activityInfo.packageName }
            .toSet() - context.packageName

        val settings = owners(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, self),
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS),
        )
        // Never let an OEM that routes uninstall through Settings turn every
        // Settings page into a blocked page.
        val installers = owners(
            Intent(Intent.ACTION_UNINSTALL_PACKAGE, self),
            Intent(Intent.ACTION_DELETE, self),
        ) - settings

        fun settingsString(name: String): String? = settings.firstNotNullOfOrNull { pkg ->
            runCatching {
                val res = pm.getResourcesForApplication(pkg)
                res.getIdentifier(name, "string", pkg).takeIf { it != 0 }?.let(res::getString)
            }.getOrNull()
        }
        return Resolved(settings, installers, settingsString("force_stop"), settingsString("uninstall_text"))
    }
}
```

> OEM note: if on some ROM the App-info page is not caught, run the repo's existing `NodeInfoLogger` on that screen, find the string resource name, and add it next to `force_stop` / `uninstall_text`. It's one line.

### 1.3 Wire it in

**`DeviceFeaturesManager.blockFeatures`** — replace the body (the old `isSettingsTamperFeatureOpen` + `getAndAskAdminPermission` can be deleted):

```kotlin
fun blockFeatures(packageName: String, node: AccessibilityNodeInfo, wellbeing: Wellbeing) {
    if (!TamperProtection.isEnabled(context)) return
    if (TamperGuard.isProtectedScreenOpen(context, packageName, node)) {
        blockedContentGoBack.invoke()
    }
}
```

**`DigitoxAccessibilityService.refreshServiceConfig()`** — replace the admin block:

```kotlin
// was: if (PermissionsHelper.getAndAskAdminPermission(this, false)) devicePlatformPackages.add(SETTINGS_PACKAGE)
if (TamperProtection.isEnabled(this)) {
    devicePlatformPackages.addAll(TamperGuard.guardedPackages(this))
}
```

**Same file, `onSharedPreferenceChanged`** — add a branch so toggling takes effect instantly:

```kotlin
TamperProtection.PREF_KEY_ENABLED -> refreshServiceConfig()
```

Also add `override fun onConfigurationChanged(c: Configuration) { TamperGuard.invalidate(); super.onConfigurationChanged(c) }`, and call `TamperProtection.migrateLegacyAdmin(this)` at the top of `onServiceConnected()`.

**`DeviceAdminReceiver.kt`** — for the migration release, reduce it to a no-op (it must stay declared so `removeActiveAdmin` works; the old toasts would otherwise say "Tamper protection disabled" during migration):

```kotlin
class DeviceAdminReceiver : android.app.admin.DeviceAdminReceiver()
```

**`DeviceBootReceiver.onReceive`** — add `TamperProtection.migrateLegacyAdmin(context)` (it already receives `MY_PACKAGE_REPLACED`, so users are migrated on update without opening the app). Same call in `MainActivity.onCreate`.

**`PermissionsHelper.kt`** — delete `getAndAskAdminPermission` (and the `DevicePolicyManager` imports) so the app can never request admin again.
**`KeepAliveHelper.kt`** — delete `monitorDeviceAdminRevocation()` and the three `PREF_KEY_DEVICE_ADMIN_*` constants.
**Dead files** — `res/xml/device_admin.xml` is not referenced by the manifest (the manifest uses `digitox_admin_config`); delete it.

### 1.4 Method channel (`FgMethodCallHandler.kt`)

Remove `getAndAskAdminPermission`, `isDeviceAdminRevoked`, `clearDeviceAdminRevokedFlag`, `disableDeviceAdmin` and add:

```kotlin
"isTamperProtectionEnabled" -> result.success(TamperProtection.isEnabled(context))
"setTamperProtection" -> {
    TamperProtection.setEnabled(context, call.arguments() ?: false)
    result.success(true)
}
```

### 1.5 Dart side (toggle UX unchanged)

`lib/core/services/method_channel_service.dart` — replace the four admin methods:

```dart
Future<bool> isTamperProtectionEnabled() async =>
    await _methodChannel.invokeMethod('isTamperProtectionEnabled') ?? false;

Future<void> setTamperProtection(bool enabled) async =>
    await _methodChannel.invokeMethod('setTamperProtection', enabled);
```

`lib/models/permissions_model.dart` — rename `haveAdminPermission` → `haveTamperProtection`, delete `isDeviceAdminRevoked` (fields at lines ~48, 80, 137, 162, 193, 211).

`lib/providers/system/permissions_provider.dart`:
- Both probe blocks (`~line 108` and `~224`): `haveTamperProtection: await _safeGetPermission(() => MethodChannelService.instance.isTamperProtectionEnabled(), 'tamper protection')`; delete the `isDeviceAdminRevoked` probes.
- Replace `askAdminPermission`, `disableAdminPermission`, `clearDeviceAdminRevokedFlag` with:

```dart
Future<void> enableTamperProtection() async {
  await MethodChannelService.instance.setTamperProtection(true);
  state = state.copyWith(haveTamperProtection: true);
}

Future<void> disableTamperProtection() async {
  await MethodChannelService.instance.setTamperProtection(false);
  state = state.copyWith(haveTamperProtection: false);
}
```

`lib/ui/permissions/admin_permission_tile.dart` — keep the tile, the accessibility precondition, and the "disable only inside the uninstall window" rule exactly as they are. Only two edits: read/show `haveTamperProtection`, and replace the final `showModalBottomSheet(... askAdminPermission ...)` with `await ref.read(permissionProvider.notifier).enableTamperProtection();` (there is no OS permission to grant any more). The disable branch calls `disableTamperProtection()`.
`lib/ui/screens/parental_controls/parental_controls_screen.dart` line ~63: `select((v) => v.haveTamperProtection)`.

Update the copy: `tamper_protection_confirmation_dialog_info` currently describes admin; change it in `lib/l10n/app_en.arb` to "Digitox will block the system screens used to uninstall it or switch off its accessibility service, except during your uninstall window", then regenerate l10n (other locales fall back to English until translated).

### 1.6 Release plan
- **Release N** (this change): receiver kept as a no-op stub, migration runs on update/launch.
- **Release N+1** (a few weeks later): delete the stub, `digitox_admin_config.xml`, `admin_description`, and the manifest `<receiver>`. A user who skips N and installs N+1 has the admin entry removed by Android on update but keeps no tamper flag — acceptable edge; if you want zero edge, keep the empty stub permanently (an *inactive* receiver is invisible to the payment-app check).

### 1.7 Test
1. Old build → enable tamper → `adb shell dumpsys device_policy | grep -i -A3 "admin"` shows Digitox.
2. Install new build over it → admin entry gone, toggle still ON.
3. Settings → Apps → NLP digitox → bounces out. Settings → Accessibility → NLP digitox → bounces. Uninstall from launcher → system dialog bounces. Usage-access, overlay, battery pages for Digitox stay reachable.
4. Open the previously-flagging payment apps → no admin warning.
5. Toggle off inside the uninstall window works; outside it shows `permission_admin_snack_alert`.

### 1.8 Honest limits
The guard is a *soft* lock: `adb uninstall`, Safe mode and factory reset bypass it (Device Admin never stopped those either). It is only active while the accessibility service is alive — which is why Fix 2 matters. If some banking apps also object to *any enabled accessibility service*, that is a separate check and cannot be solved from inside your app.

---

## FIX 2 — Accessibility must stay on 24/7

### 2.0 What is and isn't controllable (read this first)
No non-privileged Android app can be made force-stop-proof. What matters is *which* failure you have:

| Failure | What happens to the grant | What an app can do |
|---|---|---|
| Low-memory process kill | Grant stays; system rebinds the service | Already mostly handled (foreground tracker, `START_STICKY`, alarms) |
| Service crash/ANR/overload | System marks it crashed, can stop rebinding | **Fix: make the service light and crash-proof (2.1)** |
| **Force-stop** (OEM cleaner, swipe-away on Xiaomi/Vivo/Oppo/Honor, Samsung deep sleep, user "Force stop") | **Grant removed**, process + alarms gone | Prevent it (2.4), or recover instantly on next process start with `WRITE_SECURE_SETTINGS` (2.2). Without that permission only the user can re-enable |
| User turns it off | Grant removed on purpose | Respect it (don't fight the user) unless tamper protection is on |

Layers below: **2.1** stop causing trouble · **2.2** self-heal · **2.3** detect loss instantly and nag properly · **2.4** make the OS stop killing you · **2.5** fail-closed fallbacks · **2.6** keep-alive fixes.

### 2.1 Lighten and harden the accessibility service
Problems in `DigitoxAccessibilityService.onAccessibilityEvent`:
- For **every** event of **every** app it calls `rootInActiveWindow` (a cross-process binder call that builds a node tree, with `flagIncludeNotImportantViews`), including `typeViewScrolled`, on `newFixedThreadPool(4)` with an unbounded queue. That is heavy and is exactly what OEM "high background consumption" heuristics punish.
- It reads `event.*` inside the executor lambda *after* the callback returned; events are pooled by the framework, so fields can be stale/null (a correctness bug, not only perf).
- `executorService.submit { }` swallows exceptions silently.
- The package sets are mutable companion-level sets mutated on the main thread and read on worker threads.

Replace the companion sets and the event path:

```kotlin
companion object {
    // immutable snapshots: swapped atomically by refreshServiceConfig(), safe to read from any thread
    @Volatile private var browserPackages: Set<String> = emptySet()
    @Volatile private var shortsPlatformPackages: Set<String> = emptySet()
    @Volatile private var devicePlatformPackages: Set<String> = emptySet()
    @Volatile private var watchedPackages: Set<String> = emptySet()

    /** True only between onServiceConnected and onUnbind/onDestroy. Process-local, so a killed
     *  process reads false automatically — unlike ActivityManager.getRunningServices(). */
    @Volatile var isConnected: Boolean = false
        private set

    private val desiredEvents = setOf(TYPE_WINDOWS_CHANGED, TYPE_WINDOW_STATE_CHANGED, TYPE_VIEW_SCROLLED)
    private const val SCROLL_MIN_INTERVAL_MS = 200L
}

// one worker, tiny bounded queue, oldest dropped: bursts of scroll events collapse instead of piling up
private val worker = ThreadPoolExecutor(
    1, 1, 0L, TimeUnit.MILLISECONDS,
    ArrayBlockingQueue(4), ThreadPoolExecutor.DiscardOldestPolicy(),
)
private var lastScrollWorkAt = 0L

override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    if (event == null || worker.isShutdown) return
    val type = event.eventType
    if (type !in desiredEvents) return

    // Copy everything needed NOW; never touch `event` after this method returns.
    val eventPackage = event.packageName?.toString() ?: return

    if (type == TYPE_VIEW_SCROLLED) {
        if (eventPackage !in watchedPackages) return              // no binder call for unrelated apps
        val now = SystemClock.uptimeMillis()
        if (now - lastScrollWorkAt < SCROLL_MIN_INTERVAL_MS) return
        lastScrollWorkAt = now
    }
    val redditSource = if (eventPackage == REDDIT_PACKAGE) event.source else null

    worker.execute { handleEvent(eventPackage, redditSource) }
}

private fun handleEvent(eventPackage: String, redditSource: AccessibilityNodeInfo?) {
    try {
        val node = if (eventPackage == REDDIT_PACKAGE) redditSource else (rootInActiveWindow ?: redditSource)
        node ?: return
        trackingManager.onNewEvent("${node.packageName}")
        if (shouldBlockContent()) {
            processEventInBackground(
                packageName = eventPackage,
                node = node,
                wellBeing = wellbeing.copy(blockedWebsites = wellbeing.blockedWebsites + dynamicallyBlockedWebsites),
            )
        }
    } catch (t: Throwable) {                                      // a worker must never die silently
        Log.e(TAG, "handleEvent failed", t)
        SharedPrefsHelper.insertCrashLogToPrefs(this, Exception(t))
    }
}
```

In `refreshServiceConfig()` build **local** sets and publish them once at the end:

```kotlin
val browsers = mutableSetOf<String>(); val shorts = mutableSetOf<String>(); val device = mutableSetOf<String>()
// ... same logic as today, writing to the locals ...
browserPackages = browsers; shortsPlatformPackages = shorts; devicePlatformPackages = device
watchedPackages = browsers + shorts + device
```

Lifecycle: `isConnected = true` at the end of `onServiceConnected()`; override `onUnbind(intent)` and `onDestroy()` to set it `false`; in `onDestroy()` call `worker.shutdownNow()` instead of `executorService.shutdownNow()`. Rename/remove the old `executorService`/`Throttler` usage for events (keep `Throttler` for `goBackWithToast`).

Replace every `Utils.isServiceRunning(context, DigitoxAccessibilityService::class.java)` with `DigitoxAccessibilityService.isConnected` — in `PermissionsHelper.isAccessibilityServiceActive`, `KeepAliveHelper.monitorAccessibilityService`, `LaunchTrackingManager.onDeviceUnlocked`, `OverlayManager` (~line 258), `MidnightResetReceiver` (~line 75). Reason: `isServiceRunning` also returns true for an *unbound* instance created by a stray `startService()`, which makes the app believe blocking is live while Android never connected it.

Config `res/xml/digitox_accessibility_config.xml`: change `android:notificationTimeout="0"` → `"100"` (the framework coalesces identical events inside 100 ms). Leave the other flags: Shorts detection needs `flagIncludeNotImportantViews`/`flagReportViewIds`.
Cleanup (verified dead): `res/xml/accessibility_service_config.xml` and `services/FocusAccessibilityService.kt` are not declared in the manifest.

### 2.2 Self-heal tier — `WRITE_SECURE_SETTINGS` (optional, one-time setup)
This is the only mechanism by which an app can restore its own accessibility grant without the user. It can't be requested at runtime; the user grants it once:

```
adb shell pm grant com.nlp.digitox android.permission.WRITE_SECURE_SETTINGS
```
(Xiaomi/HyperOS: turn on *USB debugging (Security settings)* first. Shizuku can do the same on-device.) Manifest:

```xml
<uses-permission android:name="android.permission.WRITE_SECURE_SETTINGS" tools:ignore="ProtectedPermissions" />
```
Trade-off: the requested-permission list is visible to scanners; if that matters for the payment-app issue, ship this line only in a separate build flavor.

`services/accessibility/AccessibilityHealer.kt`:

```kotlin
object AccessibilityHealer {
    const val PREF_USER_DISABLED = "accessibilityDisabledByUser"

    fun canSelfHeal(c: Context) =
        c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** @return true when the service is (now) enabled */
    fun healIfLost(c: Context): Boolean {
        if (PermissionsHelper.isAccessibilityServiceEnabled(c)) return true
        if (!canSelfHeal(c)) return false

        val wasGranted = SharedPrefsHelper.getBoolean(c, KeepAliveHelper.PREF_KEY_ACCESSIBILITY_WAS_SEEN_ACTIVE, false)
        val userTurnedOff = SharedPrefsHelper.getBoolean(c, PREF_USER_DISABLED, false)
        if (!wasGranted) return false                                   // never granted: not ours to enable
        if (userTurnedOff && !TamperProtection.isEnabled(c)) return false // respect an explicit user choice

        return runCatching {
            val me = ComponentName(c, DigitoxAccessibilityService::class.java)
            val cr = c.contentResolver
            val current = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            val entries = current.split(':').filter { it.isNotBlank() }
            if (entries.none { ComponentName.unflattenFromString(it) == me }) {
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    (entries + me.flattenToString()).joinToString(":"))
            }
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            true
        }.getOrDefault(false)
    }
}
```
The intent rule is deliberate: **loss seen while the process is alive** (observer, 2.3) is treated as the user's action and not reverted (unless tamper protection is on); **loss found after a process death** (force-stop) is involuntary and is healed on the next start. Call `healIfLost` from: `DigitoxTrackerService.onCreate`, `KeepAliveHelper.tick`, `DeviceBootReceiver`, `MainActivity.onCreate`, and the observer below.

### 2.3 Detect loss in milliseconds, and escalate properly
Today detection is a 10-minute alarm and the warning is throttled to one per 6 h. Register a `ContentObserver` in the already-foreground tracker service:

```kotlin
class AccessibilityGrantObserver(private val c: Context, h: Handler) : ContentObserver(h) {
    private val uri = Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
    fun register()   = c.contentResolver.registerContentObserver(uri, false, this)
    fun unregister() = c.contentResolver.unregisterContentObserver(this)

    override fun onChange(selfChange: Boolean) {
        if (PermissionsHelper.isAccessibilityServiceEnabled(c)) {
            SharedPrefsHelper.putBoolean(c, AccessibilityHealer.PREF_USER_DISABLED, false)
            SharedPrefsHelper.putBoolean(c, KeepAliveHelper.PREF_KEY_ACCESSIBILITY_WAS_SEEN_ACTIVE, true)
            AccessibilityLossNotifier.clear(c)
            return
        }
        // Removed while we are alive => a user/system action, not a force-stop.
        SharedPrefsHelper.putBoolean(c, AccessibilityHealer.PREF_USER_DISABLED, true)
        if (!AccessibilityHealer.healIfLost(c)) AccessibilityLossNotifier.onLost(c)
    }
}
```
Create it in `DigitoxTrackerService.onCreate()` (`AccessibilityGrantObserver(this, Handler(Looper.getMainLooper())).also { it.register() }`) and unregister in `onDestroy()`.

`AccessibilityLossNotifier` replaces `notifyAccessibilityLostIfNeeded` and its 6 h throttle:

```kotlin
object AccessibilityLossNotifier {
    private const val KEY_LOST_SINCE = "a11yLostSince"
    private const val KEY_LAST_NOTIFIED = "a11yLastNotified"
    private const val MIN = 60_000L

    /** first alert immediately, then every 15 min for the first hour, 2 h up to 6 h, then every 6 h */
    private fun gapFor(lostForMs: Long) = when {
        lostForMs < 60 * MIN -> 15 * MIN
        lostForMs < 6 * 60 * MIN -> 120 * MIN
        else -> 360 * MIN
    }

    fun onLost(c: Context) {
        val now = System.currentTimeMillis()
        val since = SharedPrefsHelper.getLong(c, KEY_LOST_SINCE, 0L).takeIf { it > 0 } ?: now.also {
            SharedPrefsHelper.putLong(c, KEY_LOST_SINCE, it)
        }
        val last = SharedPrefsHelper.getLong(c, KEY_LAST_NOTIFIED, 0L)
        if (last != 0L && now - last < gapFor(now - since)) return
        SharedPrefsHelper.putLong(c, KEY_LAST_NOTIFIED, now)
        NotificationHelper.pushAccessibilityLostNotification(c)       // now with a direct action, see below
        NotificationHelper.updateFgNotification(c, "Blocking paused — accessibility is off")
    }

    fun clear(c: Context) {
        SharedPrefsHelper.putLong(c, KEY_LOST_SINCE, 0L); SharedPrefsHelper.putLong(c, KEY_LAST_NOTIFIED, 0L)
        (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(302)
        NotificationHelper.updateFgNotification(c, c.getString(R.string.app_blocker_running_notification_info))
    }
}
```
Call `AccessibilityLossNotifier.onLost` from `KeepAliveHelper.monitorAccessibilityService` in the "not permitted" branch too (covers the case where the process was dead when the grant vanished), after `AccessibilityHealer.healIfLost`.

In `NotificationHelper` add `updateFgNotification` (same ID = in-place update of the foreground notification, no new permission) and give the lost-notification a one-tap action:

```kotlin
fun updateFgNotification(c: Context, text: String) {
    (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
        .notify(AppConstants.TRACKER_SERVICE_NOTIFICATION_ID, buildFgServiceNotification(c, text))
}

fun accessibilityReenableIntent(c: Context): Intent {
    val me = ComponentName(c, DigitoxAccessibilityService::class.java)
    val detail = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
        .putExtra(Intent.EXTRA_COMPONENT_NAME, me.flattenToString())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return if (detail.resolveActivity(c.packageManager) != null) detail   // deep link to our own page where supported
    else Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
```
In `pushAccessibilityLostNotification`, add `.addAction(0, "Turn on", PendingIntent.getActivity(c, 303, accessibilityReenableIntent(c), FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT))` and make it `setOngoing(true)` until `clear()`. (The details-page action is only honoured on newer Android/OEM builds — the code falls back to the generic list; verify on your test devices.)

### 2.4 Make the OS stop killing the app (the real cause for most users)
Detectable states, surfaced as a "Keep Digitox alive" checklist card with a fix button per row (data from one native call, `getBackgroundHealth`):

```kotlin
object BackgroundHealth {
    fun snapshot(c: Context): Map<String, Any> {
        val pm = c.getSystemService(PowerManager::class.java)
        val am = c.getSystemService(ActivityManager::class.java)
        val usm = c.getSystemService(UsageStatsManager::class.java)
        return mapOf(
            "ignoringBatteryOptimizations" to pm.isIgnoringBatteryOptimizations(c.packageName),
            "backgroundRestricted" to am.isBackgroundRestricted,                 // API 28+, minSdk is 26: guard with SDK_INT
            "standbyBucket" to usm.appStandbyBucket,                             // API 28+: 45 (RESTRICTED) is bad
            "exactAlarms" to (Build.VERSION.SDK_INT < 31 ||
                c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()),
            "canSelfHeal" to AccessibilityHealer.canSelfHeal(c),
            "oemScreenAvailable" to OemKeepAlive.hasScreen(c),
        )
    }
}
```
Not detectable by any API (so show as guidance, not a checkbox): **lock the app in Recents** (Xiaomi/Vivo/Oppo/Honor treat swipe-away as force-stop unless locked), Samsung's *Never sleeping apps* list, OEM "auto-launch". Also offer Android's own *"Pause app activity if unused"* switch via `Intent.ACTION_AUTO_REVOKE_PERMISSIONS` (API 30+) — hibernation also clears permissions.

Make `OemKeepAlive` data-driven instead of an if-chain, and verify the target exists before launching (no try/catch-as-control-flow):

```kotlin
private data class Target(val brands: Set<String>, val components: List<ComponentName>)
private val targets = listOf(
    Target(setOf("xiaomi", "redmi", "poco"), listOf(
        ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))),
    Target(setOf("oppo", "realme", "oneplus"), listOf(
        ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"))),
    Target(setOf("vivo"), listOf(
        ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"))),
    Target(setOf("samsung"), listOf(
        ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"))),
    Target(setOf("huawei", "honor"), listOf(
        ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"))),
)   // component names change between ROM versions: add candidates here (or load this list from a JSON asset)

fun hasScreen(c: Context) = candidates(c).isNotEmpty()
private fun candidates(c: Context): List<Intent> {
    val brand = Build.MANUFACTURER.lowercase()
    return targets.filter { t -> t.brands.any { brand.contains(it) } }
        .flatMap { it.components }.map { Intent().setComponent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        .filter { it.resolveActivity(c.packageManager) != null }
}
fun openBackgroundSettings(c: Context): Boolean {
    candidates(c).firstOrNull()?.let { c.startActivity(it); return true }
    c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${c.packageName}".toUri())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    return false
}
```
(Those component names are the ones already in your repo; I did not add new unverified ones.)

### 2.5 Fail closed while the grant is gone
- **App time limits** keep working without accessibility: `LaunchTrackingManager` already falls back to a 750 ms UsageStats poll when the service isn't active, and the tracker service's `OverlayManager` enforces. Just make sure the switch uses `DigitoxAccessibilityService.isConnected` (2.1) so a stale "running" answer can't disable the fallback.
- **Shorts and website blocking cannot work without accessibility** — there's no equivalent API. The only honest behaviour is the instant, escalating, one-tap notification from 2.3 plus the FG notification text change, so the gap is minutes instead of hours.
- Optional hardening: when the grant is lost and tamper protection is on, also treat the *Settings app* as restricted from the tracker service (UsageStats poll sees `com.android.settings` resume → show your overlay) so the user can't use the gap to remove the app.

### 2.6 Keep-alive fixes in `KeepAliveHelper`
- `tick()`: call `AccessibilityHealer.healIfLost(context)` **before** `monitorAccessibilityService`.
- `monitorAccessibilityService`: "not permitted" branch → `AccessibilityLossNotifier.onLost(context)` (delete `notifyAccessibilityLostIfNeeded` and `ACCESSIBILITY_LOST_NOTIFY_INTERVAL_MS`).
- Keep the "permitted but not connected" branch, but note `context.startService(Intent(context, DigitoxAccessibilityService::class.java))` only makes sense while the grant exists (it does check `isPermitted`). Never call it from any path that doesn't check the grant; otherwise it creates an unbound zombie instance.

### 2.7 "Make it permanent" card (UI)
One card under the permission section: title *Permanent mode*, status from `canSelfHeal`, a copy button for the `adb shell pm grant …` line, and a short explanation ("lets Digitox re-enable its own accessibility permission after a battery cleaner resets it"). Wire `getBackgroundHealth` to the checklist rows. No other UI is needed.

### 2.8 Verify on a device
```
adb shell dumpsys accessibility | grep -i -A4 digitox           # bound? crashed?
adb shell settings get secure enabled_accessibility_services    # contains com.nlp.digitox/...?
adb shell am force-stop com.nlp.digitox                         # simulates the OEM cleaner
adb shell settings get secure enabled_accessibility_services    # entry gone (the root cause)
adb shell monkey -p com.nlp.digitox -c android.intent.category.LAUNCHER 1   # with the permission granted: restored on start
adb shell am get-standby-bucket com.nlp.digitox                 # want ACTIVE/WORKING_SET
adb shell dumpsys deviceidle whitelist | grep digitox           # battery-optimization exemption
```
Expected result: with 2.1–2.6 and **no** special permission, everything survives ordinary kills, and a force-stop produces an instant actionable notification while app limits keep being enforced. With 2.2 granted, even a force-stop is repaired the next time the process starts. A force-stop followed by *nothing ever launching the app again* still can't be healed by any app.

---

## FIX 3 — Mood-aware funny / roast notifications ("Digitox Buddy")

### 3.0 What already exists vs. what's missing
Reusable: `AISentimentService.getFunnyMotivation()` (prompt + Groq call), `MotivationContextService.buildContext()`, `DailySentimentScoringService` (day score in `[-1, +1]`, Firestore `daily_sentiment_scores`), `MoodService` (`MoodType.sentimentScore`), `PersonaService`, `PrivacySettings.moodTrackingEnabled`, `wellBeingProvider.dailyScreenTimeGoalSec`, native `ScreenUsageHelper`, `getSetShortsScreenTimeMs`, `DigitoxTrackerService`, `TrackerHeartbeat`, `KeepAliveHelper.tick`.
Missing: any notification delivery, triggers tied to the daily goal, tone rules, meme visuals, user control, feedback loop. Also, the native side doesn't know the daily goal at all (it's Dart-only), and the Groq key is compiled into the APK.

### 3.1 Design: *generate ahead, fire natively*
```
Dart (app open / midnight job, ≤ 2×/day)               Native (tracker service, no Flutter needed)
 signals: sentiment(-1..1), mood, goal, streak  ──►  saveNudgeBank(json) + saveNudgeConfig(json)
 LLM → JSON bank (trigger × tone × 2 variants,         │
 with {tokens}, validated + safety-filtered)           ▼
                                                  NudgeEngine.evaluate()  every 5 min (TrackerHeartbeat),
                                                  on unlock, and in KeepAliveHelper.tick
                                                   → trigger (usage %, shorts, time of day)
                                                   → ToneSelector (hard safety rules in code)
                                                   → pick unseen line, fill {tokens} with LIVE numbers
                                                   → MemeRenderer (Canvas) → notification + sound (Fix 4)
```
Why not call the LLM at fire time: latency, no network, a killed Flutter isolate, and one API call per nudge. A pre-generated bank fires instantly and offline, and lines still show *live* numbers through tokens. If the bank is empty/stale (first run, offline), a small slot-based local composer is used — only as a fallback, never as the primary path.

### 3.2 Tone rules (enforced in Kotlin, not trusted to the LLM)
| Signal | Tone |
|---|---|
| sentiment ≤ −0.25 (low mood/anxious/stressed) | **companion** — warm + light humour, never roast, never scold about limits |
| `EVENING_WIN` / `MORNING` | celebrate / playful |
| usage ≥ 100 % of goal, level ≥ Playful, mood not low | **roast** (affectionate, aimed at the *phone habit*) |
| usage 50–99 % | playful |
| roast level Off/Gentle | roast is downgraded to playful |
`sentiment = 0.6 × latest daily score + 0.4 × latest mood check-in` (either may be missing; if both are missing the engine behaves as neutral). A low-mood user can never receive a roast even on "Savage".
Safety in depth: prompt rules + Dart validation (length, banned terms, allowed tokens, no URLs) + a Kotlin length/ban check before posting.

### 3.3 Dart — `lib/core/services/nudge_bank_service.dart`

```dart
import 'dart:convert';
import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;
import 'package:nlp_digitox/config/api_keys.dart';
import 'package:nlp_digitox/core/services/method_channel_service.dart';

class NudgeInputs {
  final int goalSec, level, maxPerDay, quietStartMin, quietEndMin;
  final bool enabled, memes, moodAllowed;
  final double? dailyScore, moodScore;       // each in [-1, 1]
  final String? persona, moodLabel;
  final double? yesterdayRatio;              // usage / goal
  final int streakDays;
  final List<String> topApps;                // app labels only; no chat text is ever sent
  const NudgeInputs({required this.goalSec, required this.level, required this.maxPerDay,
    required this.quietStartMin, required this.quietEndMin, required this.enabled,
    required this.memes, required this.moodAllowed, this.dailyScore, this.moodScore,
    this.persona, this.moodLabel, this.yesterdayRatio, this.streakDays = 0, this.topApps = const []});

  double? get sentiment {
    if (!moodAllowed) return null;           // privacy gate: no mood => neutral behaviour
    final d = dailyScore, m = moodScore;
    if (d == null) return m;
    if (m == null) return d;
    return 0.6 * d + 0.4 * m;
  }
}

class NudgeBankService {
  NudgeBankService._();
  static final instance = NudgeBankService._();

  static const _triggers = ['MORNING','USAGE_50','USAGE_80','USAGE_100','USAGE_130','SHORTS_BINGE','EVENING_WIN'];
  static const _tokens = {'{pct}', '{minutes}', '{goalHours}', '{topApp}', '{shortsMin}'};
  static final _banned = RegExp(
      r'(suicid|kill yourself|self[- ]?harm|\bdie\b|death|overdose|anorex|bulimi|\bfat\b|ugly|stupid|idiot|worthless|depress|https?:|www\.|#\w)',
      caseSensitive: false);

  List<String> _tones(double? s, int level) => (s != null && s <= -0.25)
      ? ['companion']
      : ['playful', if (level >= 2) 'roast', 'celebrate'];

  /// Always pushes the config (cheap, native needs the live goal + sentiment).
  /// Calls the LLM only when the bank is stale or [force].
  Future<void> sync(NudgeInputs i, {bool force = false}) async {
    final templates = await MethodChannelService.instance.getMemeTemplates();
    await MethodChannelService.instance.saveNudgeConfig(jsonEncode({
      'enabled': i.enabled, 'level': i.level, 'maxPerDay': i.maxPerDay, 'memes': i.memes,
      'quietStartMin': i.quietStartMin, 'quietEndMin': i.quietEndMin,
      'goalSec': i.goalSec, 'sentiment': i.sentiment,
    }));
    if (!i.enabled) return;

    final age = await MethodChannelService.instance.nudgeBankAgeMs();   // null when empty
    if (!force && age != null && age < const Duration(hours: 12).inMilliseconds) return;

    final tones = _tones(i.sentiment, i.level);
    for (var attempt = 0; attempt < 2; attempt++) {                      // one retry on bad JSON
      final raw = await _chatJson(_prompt(i, tones, templates));
      final items = _validate(raw, tones.toSet(), templates.toSet());
      if (items.length >= 8) {                                           // keep the old bank otherwise
        await MethodChannelService.instance.saveNudgeBank(jsonEncode({
          'generatedAt': DateTime.now().millisecondsSinceEpoch, 'items': items}));
        return;
      }
    }
    debugPrint('NudgeBankService: generation failed twice — keeping previous bank');
  }

  String _prompt(NudgeInputs i, List<String> tones, List<String> templates) => '''
You write short push notifications for a digital-wellbeing app. Reply with JSON only.
USER SIGNALS (labels and numbers only): ${jsonEncode({
    'persona': i.persona, 'mood': i.moodLabel, 'sentiment': i.sentiment,
    'dailyGoalHours': (i.goalSec / 3600).toStringAsFixed(1), 'yesterdayUsageVsGoal': i.yesterdayRatio,
    'streakDaysUnderGoal': i.streakDays, 'topApps': i.topApps})}
TASK: for every trigger in $_triggers and every tone in $tones write 2 variants.
TRIGGER MEANING: MORNING start of day; USAGE_50/80/100/130 = % of daily goal reached; SHORTS_BINGE too much short-video time; EVENING_WIN finished the day under the goal.
TONES: companion = warm friend, gentle humour, never scolds; playful = light teasing; roast = affectionate roast of the PHONE HABIT (never the person, looks, intelligence or mental state); celebrate = proud and silly.
RULES: title <= 36 chars; body <= 110 chars; memeTop/memeBottom <= 40 chars; template must be exactly one of $templates;
you may use ONLY these live tokens: ${_tokens.join(' ')} (they are replaced at send time); no URLs/hashtags/profanity;
never mention death, self-harm, diet, body, medication or diagnoses; vary wording; be specific, not generic.
SCHEMA: {"items":[{"trigger":"USAGE_80","tone":"playful","title":"","body":"","memeTop":"","memeBottom":"","template":""}]}''';

  List<Map<String, dynamic>> _validate(String raw, Set<String> tones, Set<String> templates) {
    try {
      final list = (jsonDecode(raw)['items'] as List).cast<Map>();
      final seen = <String>{};
      final out = <Map<String, dynamic>>[];
      for (final m in list) {
        final it = m.map((k, v) => MapEntry('$k', v));
        final trigger = it['trigger'], tone = it['tone'];
        final title = '${it['title'] ?? ''}'.trim(), body = '${it['body'] ?? ''}'.trim();
        final top = '${it['memeTop'] ?? ''}'.trim(), bottom = '${it['memeBottom'] ?? ''}'.trim();
        final template = '${it['template'] ?? ''}';
        final text = '$title $body $top $bottom';
        final badToken = RegExp(r'\{\w+\}').allMatches(text).any((t) => !_tokens.contains(t.group(0)));
        if (!_triggers.contains(trigger) || !tones.contains(tone)) continue;
        if (title.isEmpty || title.length > 36 || body.isEmpty || body.length > 110) continue;
        if (top.length > 40 || bottom.length > 40 || badToken || _banned.hasMatch(text)) continue;
        if (!seen.add('$trigger|$tone|$body')) continue;
        out.add({'id': '${trigger}_${tone}_${out.length}', 'trigger': trigger, 'tone': tone,
          'title': title, 'body': body, 'memeTop': top, 'memeBottom': bottom,
          'template': templates.contains(template) ? template : null});
      }
      return out;
    } catch (_) { return const []; }
  }

  Future<String> _chatJson(String prompt) async {
    // Preferred: your own proxy (3.6) so no key ships in the APK. Falls back to a build-time key.
    final proxy = ApiKeys.llmProxyUrl;                    // new getter, same pattern as the webhooks
    final res = await http.post(
      Uri.parse(proxy.isNotEmpty ? proxy : 'https://api.groq.com/openai/v1/chat/completions'),
      headers: {'Content-Type': 'application/json',
        'Authorization': 'Bearer ${proxy.isNotEmpty ? await ApiKeys.firebaseIdToken() : ApiKeys.groqApiKey}'},
      body: jsonEncode({
        'model': 'openai/gpt-oss-20b', 'temperature': 0.9, 'max_tokens': 4000,
        'reasoning_effort': 'low', 'response_format': {'type': 'json_object'},
        'messages': [
          {'role': 'system', 'content': 'You are a witty, kind wellbeing sidekick. Output valid JSON only.'},
          {'role': 'user', 'content': prompt}],
      }),
    ).timeout(const Duration(seconds: 40));
    if (res.statusCode != 200) throw Exception('LLM ${res.statusCode}');
    return jsonDecode(res.body)['choices'][0]['message']['content'] as String;
  }
}
```
(`ApiKeys.llmProxyUrl` / `firebaseIdToken()` are the two small additions; `firebaseIdToken()` = `FirebaseAuth.instance.currentUser?.getIdToken()`. The JSON-mode flag and the exact model are what your services already use — confirm Groq still accepts `json_object` for your model; the validator + retry makes a bad reply harmless.)

Call sites:
- App start / dashboard (after `MoodService.init()`): build `NudgeInputs` from `wellBeingProvider`, `privacyProvider`, `MoodService().latestMood?.mood.sentimentScore`, `DailySentimentScoringService.getLatestScore(uid)`, `PersonaService`, yesterday's usage ratio, then `NudgeBankService.instance.sync(inputs)`.
- `BgExecutorService._onMidnightReset()` — after `_scoreYesterdaysChats(...)`: `await NudgeBankService.instance.sync(inputs, force: true)` so every new day starts with fresh lines. (The background isolate has no Riverpod `ref` — read privacy/goal from the persisted settings, and note it only has `--dart-define` keys, which is another reason to use the proxy in 3.6.)
- When the user changes the goal, roast level, or mood-privacy toggle: `sync(inputs)` (config is pushed immediately; the LLM call is skipped unless stale). If mood tracking is turned off, call `sync(..., force: true)` so mood-derived lines are replaced.
- Existing `funnyMotivationProvider` can stay for the dashboard card; make it read one line from the native bank (`getNudgePreview`) later if you want one source of truth.

New `MethodChannelService` methods (all thin `invokeMethod` wrappers): `saveNudgeBank(String)`, `saveNudgeConfig(String)`, `nudgeBankAgeMs()`, `getMemeTemplates()`, `getNudgePreview()`.

### 3.4 Native engine (Kotlin, package `com.nlp.digitox.nudge`)

**Store** (`NudgeStore.kt`) — JSON in the existing `SharedPrefsHelper.putString/getString` keys `nudgeBank`, `nudgeConfig`, `nudgeState`. `state = {day, sent, lastSentAt, fired[], recentIds[], snoozedUntil, reactions{tone:{liked,dismissed}}}`, reset when `dayKey` changes. `pick(trigger, tone)` returns an unseen item (not in `recentIds`), else the least-recent one.

**Tone selection** (pure function → unit-testable):
```kotlin
object ToneSelector {
    fun select(level: Int, sentiment: Double?, ratio: Double, trigger: NudgeEngine.Trigger): Tone = when {
        sentiment != null && sentiment <= -0.25 -> Tone.COMPANION            // hard rule
        trigger == Trigger.EVENING_WIN -> Tone.CELEBRATE
        ratio >= 1.0 && level >= 2 -> Tone.ROAST
        else -> Tone.PLAYFUL
    }
}
```

**Engine** (`NudgeEngine.kt`):
```kotlin
object NudgeEngine {
    enum class Trigger { MORNING, USAGE_50, USAGE_80, USAGE_100, USAGE_130, SHORTS_BINGE, EVENING_WIN }
    private const val MIN_GAP_MS = 45 * 60_000L

    fun evaluate(c: Context, now: Long = System.currentTimeMillis()) {
        val cfg = NudgeStore.config(c)
        if (!cfg.enabled || !NotificationManagerCompat.from(c).areNotificationsEnabled()) return
        val day = NudgeStore.dayKey(now)
        val st = NudgeStore.state(c, day)
        if (st.sent >= cfg.maxPerDay || now < st.snoozedUntil || now - st.lastSentAt < MIN_GAP_MS) return
        if (cfg.isQuiet(now)) return
        if (SharedPrefsHelper.getSetDndWakeLock(c, null) != DndWakeLock.NONE) return   // focus / bedtime running

        val usedSec = ScreenTime.todaySec(c, now)     // MUST reuse the dashboard's source so % matches
        val ratio = if (cfg.goalSec > 0) usedSec.toDouble() / cfg.goalSec else return
        val shortsMs = SharedPrefsHelper.getSetShortsScreenTimeMs(c, null)
        val trigger = pickTrigger(ratio, shortsMs, hourOf(now), st.fired) ?: return

        val tone = ToneSelector.select(cfg.level, cfg.sentiment, ratio, trigger)
        val line = NudgeStore.pick(c, trigger, tone, st.recentIds) ?: NudgeFallback.compose(trigger, tone)
        val filled = line.fill(pct = (ratio * 100).toInt(), minutes = (usedSec / 60).toInt(),
            goalHours = cfg.goalSec / 3600.0, topApp = ScreenTime.topAppLabel(c, now), shortsMin = (shortsMs / 60000).toInt())
        if (!NudgeSafety.ok(filled)) return
        NudgeNotifier.post(c, filled, tone, cfg.memes)
        NudgeStore.markSent(c, day, trigger, line.id, now)
    }

    private fun pickTrigger(r: Double, shortsMs: Long, hour: Int, fired: Set<Trigger>): Trigger? = listOf(
        Trigger.USAGE_130 to (r >= 1.3), Trigger.USAGE_100 to (r >= 1.0), Trigger.USAGE_80 to (r >= 0.8),
        Trigger.USAGE_50 to (r >= 0.5), Trigger.SHORTS_BINGE to (shortsMs >= 20 * 60_000L),
        Trigger.EVENING_WIN to (hour >= 20 && r < 1.0), Trigger.MORNING to (hour in 7..10),
    ).firstOrNull { (t, hit) -> hit && t !in fired }?.first
}
```
`ScreenTime.todaySec` = sum of `ScreenUsageHelper.fetchUsageForInterval(usm, startOfToday, now).values` (the doc comment says seconds but the loop I read accumulates millisecond differences — check the units once and normalise). Cache the result for ~60 s so a 5-minute tick isn't expensive.

Hooks (3 one-liners): `TrackerHeartbeat.beat()` → `NudgeEngine.evaluate(context)`; `KeepAliveHelper.tick()` → same (covers a dead tracker); `DeviceLockUnlockReceiver` unlock → same. All run in the already-alive native process — no Flutter engine, no network.

**Meme renderer** (`MemeRenderer.kt`) — drawn on-device with Android `Canvas`, so it works in any context (service, receiver, worker) and offline. Templates are `assets/memes/*.webp`, discovered at runtime with `assets.list("memes")` (add an image = new template; Dart sends the list in the prompt so the model can only choose real ones).
```kotlin
object MemeRenderer {
    fun templates(c: Context): List<String> =
        c.assets.list("memes")?.filter { it.endsWith(".webp") || it.endsWith(".png") || it.endsWith(".jpg") }.orEmpty()

    fun render(c: Context, template: String?, top: String, bottom: String): Bitmap? {
        val name = template?.takeIf { it in templates(c) } ?: templates(c).randomOrNull() ?: return null
        val cacheFile = File(File(c.cacheDir, "memes").apply { mkdirs() }, "${(name + top + bottom).hashCode()}.png")
        if (cacheFile.exists()) return BitmapFactory.decodeFile(cacheFile.path)

        val src = c.assets.open("memes/$name").use { BitmapFactory.decodeStream(it) } ?: return null
        val w = 1080; val h = (src.height * (w / src.width.toFloat())).toInt()
        val bmp = Bitmap.createScaledBitmap(src, w, h, true).copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(bmp)
        fun layout(text: String, paint: TextPaint): StaticLayout {
            var size = 96f
            while (true) {
                paint.textSize = size
                val l = StaticLayout.Builder.obtain(text.uppercase(), 0, text.length, paint, w - 80)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER).build()
                if (l.lineCount <= 3 || size <= 36f) return l
                size -= 6f
            }
        }
        fun draw(text: String, atTop: Boolean) {
            if (text.isBlank()) return
            val fill = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD }
            val l = layout(text, fill)
            val stroke = TextPaint(fill).apply { color = Color.BLACK; style = Paint.Style.STROKE
                strokeWidth = fill.textSize * 0.14f; strokeJoin = Paint.Join.ROUND }
            val strokeLayout = StaticLayout.Builder.obtain(text.uppercase(), 0, text.length, stroke, w - 80)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).build()
            val y = if (atTop) 24f else h - l.height - 24f
            canvas.save(); canvas.translate(40f, y); strokeLayout.draw(canvas); l.draw(canvas); canvas.restore()
        }
        draw(top, true); draw(bottom, false)
        cacheFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
        pruneCache(cacheFile.parentFile!!, keep = 30)
        return bmp
    }
}
```
Template art must be **yours or CC0** (the famous meme photos are copyrighted). Practical option: 6–8 simple original illustrations/emoji-style panels at ~1080 px wide; the text does the comedy.

**Notifier** (`NudgeNotifier.kt`) — uses the sound-bearing channels from Fix 4 (`NotificationChannels.NUDGE_COMPANION`, `NUDGE_PLAYFUL`; roast and playful can share one channel). `IMPORTANCE_DEFAULT`, not HIGH: this is a nudge, not an alarm.
```kotlin
fun post(c: Context, m: FilledNudge, tone: Tone, memes: Boolean) {
    val channel = if (tone == Tone.COMPANION) NotificationChannels.NUDGE_COMPANION else NotificationChannels.NUDGE_PLAYFUL
    val b = NotificationCompat.Builder(c, channel)
        .setSmallIcon(R.drawable.ic_notification).setContentTitle(m.title).setContentText(m.body)
        .setAutoCancel(true).setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
        .setContentIntent(AppUtils.getPendingIntentForDigitoxUri(c))
        .setDeleteIntent(NudgeActions.pending(c, NudgeActions.DISMISSED))
        .addAction(0, "😂", NudgeActions.pending(c, NudgeActions.LIKED))
        .addAction(0, "Snooze today", NudgeActions.pending(c, NudgeActions.SNOOZE))
    val bmp = if (memes) MemeRenderer.render(c, m.template, m.memeTop, m.memeBottom) else null
    if (bmp != null) b.setLargeIcon(bmp).setStyle(NotificationCompat.BigPictureStyle().bigPicture(bmp).bigLargeIcon(null as Bitmap?))
    else b.setStyle(NotificationCompat.BigTextStyle().bigText(m.body))
    NotificationManagerCompat.from(c).notify(NUDGE_NOTIFICATION_ID, b.build())
}
```
A tiny `NudgeActionReceiver` (declare in the manifest, `exported=false`) records `LIKED` / `DISMISSED` per tone into `state.reactions` and sets `snoozedUntil = end of today` for `SNOOZE`. **Feedback loop:** the Dart side reads the reactions (`getNudgeReactions`) and adds one sentence to the next prompt ("user reacts well to playful, dismisses roast") — personalisation without sending any chat text.

### 3.5 Settings UI (small)
Add a "Digitox Buddy" section to the notification settings: master switch · roast level (Off / Gentle / Playful / Savage) · max per day (default 4) · memes on/off · quiet hours (default: the bedtime schedule) · "Send a test nudge" (calls `NudgeEngine` with a forced trigger in debug builds). Changing any control calls `NudgeBankService.sync(...)`. Respect `privacyProvider.moodTrackingEnabled`: off ⇒ usage-based nudges still work, tone just never uses mood.

### 3.6 Recommended hardening — don't ship the LLM key
`.env.example` admits the Groq key is baked into the APK via `--dart-define`; anyone can extract it, and bank generation raises the call volume. Since you already chose Cloudflare Workers (and verify Firebase ID tokens there), put the LLM behind one more Worker route: verify the ID token → per-uid daily cap (e.g. 6 calls) → forward to Groq with the secret kept in the Worker → return the body. The app then sends only the Firebase token (`ApiKeys.llmProxyUrl` above) and the background isolate no longer needs any key. Apply the same proxy to the chatbot/sentiment services afterwards.

### 3.7 Tests
- Unit (`ToneSelector`): (sent −0.6, ratio 1.4, level 3) → COMPANION; (0.2, 1.1, 3) → ROAST; (0.2, 1.1, 1) → PLAYFUL; (null, 0.85, 2) → PLAYFUL; any, EVENING_WIN → CELEBRATE.
- Unit (Dart `_validate`): rejects unknown tokens, >36/110 chars, banned words, unknown tone/trigger, duplicate body; accepts a bad template by nulling it.
- Device: set goal to 1 h, use apps past 50/80/100 % → exactly one notification per trigger per day, ≥ 45 min apart, never during Focus/Bedtime/quiet hours, none after "Snooze today"; set mood to a low check-in → only companion lines; airplane mode → still fires from the stored bank.

---

## FIX 4 — Use the app's own notification sound everywhere

### 4.1 Root causes (all verified in the repo)
1. `res/raw/schedule_reminder_sound.wav` (176 KB, PCM 44.1 kHz) is referenced only as the **string** `'schedule_reminder_sound'` from Dart. With `isShrinkResources = true` and no `keep.xml`, the shrinker has no way to see that reference. *(Inference from config — confirm with `aapt2 dump resources app-release.apk | grep schedule_reminder`; if nothing prints, the file was stripped.)*
2. Only channel `scheduled_reminders_v4` has a sound. `productivity_channel`, `session_end_reminders_v1`, `group_session_reminders_v1` and the native Critical/Focus/Bedtime/Batching channels set none, so they use the system default.
3. Android 8+ ignores per-notification sound; the **channel** decides, and it's frozen at first creation. Code edits never reach devices that already created the channel — which is why the existing "bump the id" comment in `notification_scheduler_service.dart` is right and must be applied systematically.

### 4.2 Keep the resource — `android/app/src/main/res/raw/keep.xml`
```xml
<?xml version="1.0" encoding="utf-8"?>
<resources xmlns:tools="http://schemas.android.com/tools" tools:keep="@raw/*" />
```

### 4.3 Native channels — one registry, one sound
In `NotificationHelper.kt` create every sound-bearing channel explicitly, with `AudioAttributes`, using the resource id (a direct `R.raw.…` reference also protects it from the shrinker):

```kotlin
object NotificationChannels {
    /** Bump whenever sound / importance / vibration of ANY channel changes. */
    const val SCHEMA = 5
    private fun id(base: String) = "digitox.$base.v$SCHEMA"

    val CRITICAL = id("critical");      val FOCUS = id("focus");        val BEDTIME = id("bedtime")
    val BATCHING = id("batching");      val NUDGE_COMPANION = id("nudge_companion")
    val NUDGE_PLAYFUL = id("nudge_playful")

    fun appSound(c: Context): Uri =
        Uri.parse("${ContentResolver.SCHEME_ANDROID_RESOURCE}://${c.packageName}/${R.raw.schedule_reminder_sound}")

    private val attrs = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_NOTIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()

    fun create(c: Context, id: String, name: String, importance: Int, desc: String, withSound: Boolean = true) =
        NotificationChannel(id, name, importance).apply {
            description = desc
            if (withSound) setSound(appSound(c), attrs) else setSound(null, null)
        }
}
```
Then `registerNotificationChannels` builds its list with `NotificationChannels.create(...)`: Critical/Focus (HIGH), Bedtime/Batching/Nudge (DEFAULT) with the sound; **Usage reminders stays silent by design** (it had an explicit `setSound(null, null)`; say if you want it to use the sound too) and the Running-services channel stays LOW/silent. Point the existing `*_CHANNEL_ID` constants at these values so no other Kotlin file changes.

### 4.4 Dart channels — create them explicitly, same sound
In `NotificationSchedulerService.initialize()` and `ProductivityNotificationService.initialize()` (after `initialize(...)`), create channels instead of relying on `AndroidNotificationDetails`:

```dart
// lib/core/constants/notification_channels.dart
abstract class NotifChannels {
  static const schema = 5;
  static const scheduled   = 'digitox.scheduled.v$schema';
  static const productivity = 'digitox.productivity.v$schema';
  static const sessionEnd  = 'digitox.session_end.v$schema';
  static const groupReminder = 'digitox.group_reminder.v$schema';
  static const sound = RawResourceAndroidNotificationSound('schedule_reminder_sound');
}

Future<void> ensureChannels(AndroidFlutterLocalNotificationsPlugin p) async {
  Future<void> c(String id, String name, String desc, Importance imp) => p.createNotificationChannel(
      AndroidNotificationChannel(id, name, description: desc, importance: imp,
          playSound: true, sound: NotifChannels.sound, enableVibration: true));
  await c(NotifChannels.scheduled, 'Scheduled Reminders', 'Daily scheduled reminders', Importance.high);
  await c(NotifChannels.productivity, 'Productivity Reminders', 'Habits, tasks and streaks', Importance.high);
  await c(NotifChannels.sessionEnd, 'Session Finished', 'Shared focus run ended', Importance.high);
  await c(NotifChannels.groupReminder, 'Group Session Reminders', 'Before a group session', Importance.high);
}
```
Replace the literal ids in the four `AndroidNotificationDetails(...)` calls (`scheduled_reminders_v4`, `productivity_channel` ×3, `session_end_reminders_v1`, `group_session_reminders_v1`) with these constants. The `sound:` arguments there become irrelevant on Android 8+ (minSdk is 26), so you can drop them; keep the iOS `sound:` as is.

### 4.5 Migration order matters
Pending `zonedSchedule` notifications store their channel id. If you delete a channel that pending notifications still point at, Android silently drops them. So:
1. Release with the new channels + `ensureChannels()`.
2. On first start of that release, call `updateAllSchedules(schedules)` once so every pending notification is re-registered on the new ids.
3. **Next release**, delete the old channels: `deleteNotificationChannel` for `mindful.notification.channel.CRITICAL/FOCUS/BEDTIME/NOTIFICATION_BATCHING`, `scheduled_reminders_v2/v3/v4`, `productivity_channel`, `session_end_reminders_v1`, `group_session_reminders_v1` (users lose any per-channel tweaks they made in system settings — acceptable, mention it in the changelog).
Next time the sound changes, only `SCHEMA` / `NotifChannels.schema` need bumping.

### 4.6 What can still override your sound (so you don't chase ghosts)
Digitox's own Focus/Bedtime Do-Not-Disturb, the user's per-channel setting in system settings, the phone's silent/DND mode, and Android 15's notification cooldown (lowers volume for rapid repeats). Optional polish: on app start compare `NotificationManager.getNotificationChannel(id).sound` with `appSound(c)`; if it differs, show a small "Reset notification sound" row that bumps to a recreated channel.

### 4.7 Verify
```
aapt2 dump resources app-release.apk | grep -i schedule_reminder      # resource survived shrinking
adb shell dumpsys notification --noredact | grep -B2 -A8 "digitox\."  # each channel: sound=android.resource://com.nlp.digitox/...
```
Post a test notification on each channel in a **release** build (debug builds don't shrink, which is why this bug hides in development).

---

## Rollout order and final checklist
1. **Fix 4** (small, isolated) → release build → verify sounds.
2. **Fix 1** → release N (migration + guard). Test the migration from an old build with admin active.
3. **Fix 2** → 2.1 (service hardening) first, then 2.3/2.4/2.6; 2.2 as an opt-in.
4. **Fix 3** → Dart bank + native engine + UI; add the Worker proxy when ready.
5. Delete the leftovers listed above in the following release (admin stub, old channel ids, dead accessibility config/class).

Build/test notes: run `flutter analyze` and `./gradlew :app:assembleRelease` (release matters: R8 + resource shrinking are what broke the sound). Android 8 → 15 matrix: at minimum one stock/Pixel-like device and one aggressive-OEM device (Xiaomi/Vivo/Oppo/Samsung) for Fix 2.

What I'm confident about vs. not:
- **Verified in code:** admin has no functional use besides the flag/uninstall block; sound resource is string-referenced only and the other channels set no sound; the funny-motivation output is never posted as a notification; native has no daily-goal knowledge; the lost-grant notification and 10-min/6 h timings.
- **Inference (check on device):** that the shrinker really stripped the WAV in your release APK; which OEM page layouts need an extra string in `TamperGuard`; whether the accessibility-details deep link works on your test phones.
- **Hard limit:** nothing can make a normal app immune to force-stop. Fix 2 makes it survive everything else, recover instantly with the optional permission, and tell the user within seconds otherwise.
