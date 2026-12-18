# NLP digitox — Codebase Overview & Root-Cause Atlas

*Exploration report for `c:\Users\afjal\Documents\Final destination\NLP-digitox` (package `com.nlp.digitox`, Dart package `nlp_digitox`, version 1.3.0+130).*

---

## Summary

NLP Digitox is an Android-first "digital detox / wellbeing" app. It is two codebases in one repository:

1. **A Flutter/Dart app** (`lib/`) that owns the UI, Riverpod state, local SQLite (Drift) persistence, Firebase (Auth, Firestore, RTDB), the AI features (Groq/Gemini sentiment analysis, chatbot, nudge message generation) and the leaderboard.
2. **A large native Kotlin layer** (`android/app/src/main/java/com/nlp/digitox/`) that owns everything that must work with no Flutter engine attached: the foreground tracker service, the `AccessibilityService` content blocker, a `VpnService` internet blocker, notification listener, focus-session service, keep-alive alarms, the accessibility-grant self-heal logic, and the "Digitox Buddy" notification engine.

Feature set: screen-time tracking, per-app / per-group time limits and launch limits, internet blocking via VPN, reels/shorts and NSFW-website blocking via accessibility, focus sessions (including shared sessions with friends and focus groups), a points leaderboard with weekly/monthly resets performed by **external n8n workflows**, wellbeing reports (PDF), mood check-ins, an AI chatbot, and a scheduled/funny notification persona called **Digitox Buddy** (this is the "reminder memes" feature).

The single most important architectural fact: **Flutter is the control plane, Kotlin is the enforcement plane.** Nothing on the enforcement path (blocking, tracking, nudge delivery, grant healing) is allowed to depend on the Flutter isolate being alive. That constraint explains most of the code's unusual shapes.

---

## Architecture

### Pattern

Layered + event-driven, with an explicit **method-channel boundary** and an unusual second channel through **shared preferences**.

```
Flutter UI (Riverpod providers, Drift DAO)
        │  MethodChannelService.instance.*   (method channel)
        ▼
FgMethodCallHandler.kt  ──  ensures services run, pushes settings
        │  starts/binds
        ▼
Kotlin services
  ├─ DigitoxTrackerService  (foreground; restrictions, overlay, reminders)
  ├─ DigitoxAccessibilityService (content blocking + TamperGuard)
  ├─ DigitoxVpnService (internet blocking)
  ├─ DigitoxNotificationListenerService (notification batching)
  ├─ FocusSessionService / EmergencyPauseService
  └─ KeepAliveHelper (AlarmManager + WorkManager watchdog)

Native  ⇄  Dart  also communicate through SharedPreferences ("UniquePrefs"):
  • Dart → native:  updateWellBeingSettings, updateAppRestrictions, saveNudgeConfig, saveNudgeBank
  • native → Dart:  shorts screen time, device unlock count, nudge feedback tallies
  • native → native: SharedPreferences.OnSharedPreferenceChangeListener is how
    DigitoxAccessibilityService notices a config change (see refreshServiceConfig)
```

`SharedPrefsHelper` (`helpers/storage/SharedPrefsHelper.kt`) is the de-facto IPC bus and its schema; `Wellbeing.kt`, `AppRestriction.kt`, `RestrictionGroup.kt`, `NotificationSettings.kt`, `FocusSession.kt`, `BedtimeSchedule.kt` are the wire models mirrored in `lib/models/*`.

### Stack

- **Flutter / Dart** — `sdk >=3.1.0 <4.0.0`; Riverpod 2.5, Drift 2.18 + `drift_flutter`, `fl_chart`, `flutter_animate`, `lottie`, `pdf` + `printing`, `just_audio`, `qr_flutter`, `share_plus`, `local_auth`.
- **Firebase** — `firebase_core`, `firebase_auth`, `cloud_firestore`, `firebase_database`, `google_sign_in`; rules in `firestore.rules`, `database.rules.json`, `storage.rules`.
- **AI** — `http` to Groq (`api.groq.com`, `openai/gpt-oss-20b` for the nudge bank) and Gemini; keys injected at build time with `--dart-define-from-file=.env` (`lib/config/api_keys.dart`, `lib/config/env_loader.dart`). `.env` is deliberately **not** a bundled asset.
- **Android** — Kotlin 2.x, AGP 8.x, `compileSdk = flutter.compileSdkVersion`, `minSdk = 26`, `targetSdk = flutter.targetSdkVersion`, Java 17, core-library desugaring, `androidx.work:work-runtime`.
- **Localisation** — 30+ `.arb` files under `lib/l10n/`, `l10n.yaml`, `generate: true`.

### How execution starts

1. `lib/main.dart` → `DigitoxApp` (`lib/digitox_app.dart`) → `Initializer.initializeServicesAndSchedule()` (`lib/initializer.dart`).
   - `Initializer` runs a `Future.wait` of settings syncs (restrictions, groups, bedtime, wellbeing, notification settings, `SessionService.init()`, notification services), then a **sequential** leaderboard chain (`checkAndResetStreakIfNeeded` → `evaluateAndUpdateStreak` → `markActive` → `startDailyStreakEvaluation`), then `ScreenTimePenaltyService.evaluate()` + `startMonitor()`.
2. `MainActivity.kt` constructs `FgMethodCallHandler`, whose `init` block calls `ensureAllServicesRunning()` — starts/binds tracker + VPN services, binds notification/focus services, arms `KeepAliveHelper.scheduleKeepAlive()`, and re-pushes all settings to native (`restoreAllSettingsOnReconnect`).
3. `DigitoxTrackerService.onCreate()` starts the foreground notification, arms the watchdog, starts `TrackerHeartbeat` (5-minute ticker that also calls `NudgeEngine.evaluate`), and registers `AccessibilityGrantObserver`.

---

## Directory Structure

```
NLP-digitox/
├── lib/                                   — Flutter app (control plane)
│   ├── main.dart / digitox_app.dart       — entry, app shell, providers
│   ├── initializer.dart                   — startup reconciliation
│   ├── config/                            — api_keys, env_loader, themes, routes, design tokens
│   ├── core/
│   │   ├── constants/                     — screen_time_penalty.dart, notification_channels.dart, session_limits.dart
│   │   ├── database/                      — Drift: app_database.dart, tables/, daos/, migrations/, schemas/
│   │   ├── services/                      — service layer (see Module Reference)
│   │   └── utils/                         — date/time, formatting, firestore value utils
│   ├── features/                          — focus_session, shared_sessions, groups, soft_lock, mood, motivation, intent, onboarding
│   ├── models/                            — Dart mirrors of wire models (nudge_buddy_settings_model, …)
│   ├── providers/                         — Riverpod providers (nudge_buddy_provider, restrictions, session…)
│   ├── ui/                                — screens, dialogs, common widgets, permissions
│   └── l10n/                              — 30+ .arb locale files
├── android/
│   ├── build.gradle  +  build.gradle.kts  — BOTH present (see issue 1)
│   ├── settings.gradle + settings.gradle.kts — BOTH present, DIFFERENT AGP/Kotlin versions
│   ├── gradle.properties                  — daemon disabled, Jetifier on, tree-shake-icons off
│   ├── gradle/wrapper/gradle-wrapper.properties — Gradle 8.14.2-all
│   └── app/
│       ├── build.gradle.kts               — release: minify + shrinkResources + ndk debugSymbolLevel full
│       └── src/main/
│           ├── AndroidManifest.xml        — services, receivers, WRITE_SECURE_SETTINGS, deep links
│           ├── assets/memes/couch.png     — the ONLY meme template
│           ├── assets/nsfw/               — NSFW blocklist data
│           ├── res/xml/digitox_accessibility_config.xml
│           └── java/com/nlp/digitox/
│               ├── MainActivity.kt, FgMethodCallHandler.kt
│               ├── nudge/                 — NudgeEngine, NudgeStore, NudgeText, NudgeNotifier, MemeRenderer, NudgeTrigger, UsageSentiment
│               ├── services/
│               │   ├── accessibility/     — DigitoxAccessibilityService, TamperGuard, AccessibilityHealer,
│               │   │                        AccessibilityGrantObserver, AccessibilityLossNotifier, BrowserManager, DeviceFeaturesManager
│               │   ├── tracking/          — DigitoxTrackerService, TrackerHeartbeat, RestrictionManager, LaunchTrackingManager
│               │   ├── vpn/               — DigitoxVpnService
│               │   ├── timer/             — FocusSessionService, EmergencyPauseService
│               │   └── notification/      — DigitoxNotificationListenerService
│               ├── helpers/               — KeepAliveHelper, SharedPrefsHelper, AlarmTasksSchedulingHelper,
│               │                            device/{PermissionsHelper, TamperProtection, BackgroundHealth, OemKeepAlive,
│               │                                    NotificationHelper, NotificationChannels, TrackingHealth}
│               ├── workers/               — KeepAliveWorker, FlutterBgExecutionWorker
│               └── receivers/             — DeviceBootReceiver, DeviceAdminReceiver, alarm receivers
├── test/                                  — unit/widget tests, rules tests (test/rules, test/firestore_rules), test/nlp_eval
├── functions/index.js                     — Cloud Functions
├── backend/n8n/                           — external workflows (weekly/monthly leaderboard resets, session cleanup)
├── web_join/                              — static invite landing page + assetlinks
├── scripts/, tools/                       — ops scripts (rule probing, seeding, blocklist updates)
├── docs/, design/                         — design docs + audit notes
└── *.md at root                           — status docs, some stale (IMPLEMENTATION_*.md, ALL_6_TASKS_COMPLETED.md, todo.md)
```

---

## Key Abstractions

### `DigitoxAccessibilityService`
- **File**: `android/.../services/accessibility/DigitoxAccessibilityService.kt`
- **Responsibility**: content blocking (reels/shorts, blocked/NSFW sites) plus the Settings-screen tamper guard. Subscribes only to `TYPE_WINDOWS_CHANGED | TYPE_WINDOW_STATE_CHANGED | TYPE_VIEW_SCROLLED`.
- **Interface**: `isConnected` (companion `@Volatile`, true only between `onServiceConnected` and `onUnbind`/`onDestroy`); `refreshServiceConfig()` rebuilds immutable package snapshots (`browserPackages`, `shortsPlatformPackages`, `devicePlatformPackages`, `watchedPackages`); `onAccessibilityEvent` copies `packageName`/`className` out of the pooled event *before* dispatching to a 1-thread `ThreadPoolExecutor` with a 4-slot queue and `DiscardOldestPolicy`.
- **Lifecycle**: bound by the system only while the grant exists; killed with the process. `TamperProtection.migrateLegacyAdmin()` runs in `onServiceConnected`.

### `DigitoxTrackerService`
- **File**: `android/.../services/tracking/DigitoxTrackerService.kt`
- **Responsibility**: long-lived foreground service (`specialUse`, `stopWithTask=false`). Owns `RestrictionManager`, `OverlayManager` (blocking sheet + emergency pause), `ReminderManager`, `LaunchTrackingManager`, `TrackerHeartbeat`, `AccessibilityGrantObserver`.
- **Interface**: `onNewAppLaunch(packageName)` decides block-now vs schedule-reminder; `onMidnightReset()`; restarts itself in `onDestroy()`; arms an immediate restart in `onTaskRemoved()`.

### `AccessibilityHealer` / `AccessibilityGrantObserver` / `AccessibilityLossNotifier` (grant health trio)
- **Responsibility**: detect the accessibility grant disappearing, try to repair it, escalate an ongoing outage.
- **Interface**:
  - `AccessibilityHealer.canSelfHeal(ctx)` → `WRITE_SECURE_SETTINGS` granted? · `healIfLost(ctx)` → re-add our component to `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES` · `markUserDisabled(ctx)` / `markGrantHealthy(ctx)`.
  - `AccessibilityGrantObserver.register()/unregister()`, `evaluate()` (live change observed) vs `onProcessStart()` (cold start).
  - `AccessibilityLossNotifier.onLost()/clear()/healOrReport()/isReporting()`; escalation gaps 15 min (first hour) → 2 h → 6 h.
- **Lifecycle**: observer registered in `DigitoxTrackerService.onCreate()`, unregistered in `onDestroy`; also driven from `KeepAliveHelper.tick()` every 10 minutes and `FgMethodCallHandler.healAccessibilityGrant`.

### `KeepAliveHelper` (+ `KeepAliveWorker`, `TrackerHeartbeat`, `TrackingHealth`)
- **Responsibility**: three redundant liveness mechanisms — a self-rescheduling one-shot exact alarm every 10 min, a 2-second restart alarm from `onTaskRemoved`, and an independent WorkManager chain — all calling `tick()`: heartbeat, restart tracker, restart VPN, `AccessibilityHealer.healIfLost`, `monitorAccessibilityService`, `NudgeEngine.evaluate`.
- **Note**: `PREF_KEY_ACCESSIBILITY_WAS_SEEN_ACTIVE` (never cleared) separates "was granted then lost" from "never granted".

### `NudgeEngine` (+ `NudgeStore`, `NudgeText`, `NudgeNotifier`, `MemeRenderer`, `NudgeTrigger`, `UsageSentiment`)
- **Files**: `android/.../nudge/*.kt`
- **Responsibility**: the "Digitox Buddy" persona — decide whether/when to post, pick a line from a pre-generated bank, substitute live numbers, pick tone, optionally render a meme.
- **Interface**: `evaluate(context, now, forcedTrigger)`, `notifyEvent(context, trigger, points, streakDays)`, `snoozeToday()`, `usageSentiment()`, `channelIdFor(tone)`.
- **Guard order**: enabled → notifications allowed → quiet hours → app-owned DND active → daily cap → snooze → 45-min minimum gap (scheduled only) → daily goal exists (scheduled only).
- **Triggers**: `MORNING, USAGE_50, USAGE_80, USAGE_100, USAGE_130, SHORTS_BINGE, EVENING_WIN, POINTS_EARNED, STREAK_MILESTONE, STREAK_AT_RISK`. **Tones**: `COMPANION, PLAYFUL, ROAST, CELEBRATE`.
- **Tone safety** (`ToneSelector`): low mood (≤ −0.25) forces `COMPANION`; achievements force `CELEBRATE`; `STREAK_AT_RISK` forces `PLAYFUL`; `ROAST` only when `usageRatio >= 1.0 && roastLevel >= 2`, and `post` downgrades ROAST → PLAYFUL below level 2.
- **Storage**: prefs keys `nudgeBank`, `nudgeBankGeneratedAt`, `nudgeConfig`, `nudgeState` (per day: sent count, lastSentAt, firedTriggers, recentLineIds[40], snoozedUntil).
- **Meme** (`MemeRenderer`): templates discovered at runtime from `assets/memes/` (only `couch.png`), 1080 px canvas, white fill + black stroke uppercase captions, disk cache in `cacheDir/memes` capped at 30 files.

### `NudgeBankService` + `NudgeBuddyProvider`
- **Files**: `lib/core/services/nudge_bank_service.dart`, `lib/providers/nudge_buddy_provider.dart`, `lib/core/services/nudge_events.dart`, `lib/models/nudge_buddy_settings_model.dart`, UI `lib/ui/screens/settings/general/nudge_buddy_card.dart`
- **Responsibility**: Dart half — build the prompt from coarse signals (usage sentiment, mood if allowed, goal, streak, app labels only), call Groq, validate hard (length caps, token allow-list, banned terms, dedupe, ≥8 items), push bank + config to native.
- **Lifecycle**: `NudgeBuddyNotifier._load()` (when `nudgeBuddyProvider` is first read) and every settings change; bank stale after 12 h.

### `LeaderboardService` + `ScreenTimePenaltyService`
- **Files**: `lib/core/services/leaderboard_service.dart`, `lib/core/services/screen_time_penalty_service.dart`, `lib/core/constants/screen_time_penalty.dart`
- **Responsibility**: points across `leaderboard/{uid}` (lifetime), `weekly_leaderboard/{uid}`, `monthly_leaderboard/{uid}`; streak evaluation; the daily overuse deduction.
- **Interface**: `addPoints(points, category) → bool` (one transaction over 3 docs); `applyScreenTimePenalty(day, screenTimeSeconds) → bool` (one transaction, clamp at 0, idempotent via `lastScreenTimePenaltyDay`); `ScreenTimePenaltyService.evaluate({now})`, `startMonitor()` (6 h), `effectiveDayStart()` (04:00), `dayKeyFor()`.
- **Contract with rules**: `firestore.rules` → `isScreenTimePenalty(field)` permits a decrease only when the write carries a *new* `yyyy-MM-dd` marker and the drop ≤ 20.

### `FgMethodCallHandler`
- **File**: `android/app/src/main/java/com/nlp/digitox/FgMethodCallHandler.kt`
- **Responsibility**: the entire Dart↔native surface as one `when (call.method)`: SYSTEM, SERVICES, PERMISSIONS, ACCESSIBILITY SERVICE STATUS, UTILS, DIGITOX BUDDY.
- **Buddy methods present**: `saveNudgeBank`, `saveNudgeConfig`, `nudgeBankAgeMs`, `getMemeTemplates`, `sendTestNudge`, `getNudgeReactions`, `fireNudgeEvent`, `currentUsageSentiment`.

### `DriftDbService` + `AppDatabase`
- **File**: `lib/core/database/app_database.dart` (+ `tables/`, `daos/`, `migrations/from3To4.dart … from10To11.dart`)
- **Responsibility**: local state that is not a preference — app restrictions, restriction groups, habits, notes, notification settings, bedtime, wellbeing. Schema snapshots in `lib/core/database/schemas/`.

---

## Data Flow

### A. Cold start
1. `main.dart` → `DigitoxApp` → `Initializer.initializeServicesAndSchedule()`.
2. Drift settings pushed to native in parallel (`updateAppRestrictions`, `updateRestrictionsGroups`, `updateBedtimeSchedule`, `updateWellBeingSettings`, `updateNotificationSettings`).
3. Sequential leaderboard chain: reset-if-needed → `evaluateAndUpdateStreak` (reads today's usage via method channel) → `markActive` → 6 h streak timer.
4. `ScreenTimePenaltyService.evaluate()` (previous scoring day catch-up, then today) + `startMonitor()`.
5. `MainActivity` → `FgMethodCallHandler.init` → `ensureAllServicesRunning()` → `DigitoxTrackerService.onCreate()`: foreground notification, `KeepAliveHelper.scheduleKeepAlive`, `TrackerHeartbeat.start()`, `AccessibilityHealer.healIfLost()`, `AccessibilityGrantObserver.register()` + `onProcessStart()`.

### B. App launch → block or remind
1. Foreground package change → `TrackingManager.onNewEvent` → `DigitoxTrackerService.onNewAppLaunch`.
2. `RestrictionManager.isAppRestricted(pkg)` → `RestrictionState(timeLeftMillis)`.
3. `timeLeftMillis <= 0` → `OverlayManager.showSheetOverlay`; else `ReminderManager.scheduleReminders`.
4. Independently, the accessibility worker checks `watchedPackages` and calls `BrowserManager` / `ShortsPlatformManager` / `DeviceFeaturesManager`.

### C. Digitox Buddy: generate ahead, fire natively
1. **Dart (app open)**: `NudgeBuddyNotifier._persist` → `NudgeBankService.sync(inputs)` → `saveNudgeConfig` (always) → if bank missing/stale → `_generate`: `getMemeTemplates`, `tonesFor`, `_buildPrompt`, `_reactionHint` (`getNudgeReactions`) → Groq → `validate()` → ≥8 items → `saveNudgeBank`.
2. **Native (no Flutter)**: `TrackerHeartbeat.beat()` every 5 min (and `KeepAliveHelper.tick`) → `NudgeEngine.evaluate()` → guards → `readUsage` (60 s cache) → `pickTrigger` → `post()` → `UsageSentiment` + mood blend → `ToneSelector.select` → `NudgeStore.pick` (else `NudgeFallback.compose`) → `NudgeText.fill` → `NudgeSafety.ok` → `NudgeNotifier.post` → optional `MemeRenderer.render` → notify on `digitox.nudge_companion.v5` / `digitox.nudge_playful.v5` with "Like" and "Snooze today" (`NudgeActionReceiver` → `NudgeFeedback`, `NudgeEngine.snoozeToday`).
3. **Event achievements**: `ProductivityPointsService` → `NudgeEvents.pointsEarned/streakMilestone` → `fireNudgeEvent` → `NudgeEngine.notifyEvent`; falls back to `ProductivityNotificationService` when native refuses.

### D. Overuse penalty
1. Launch / 6 h monitor / midnight isolate → `ScreenTimePenaltyService.evaluate()`.
2. Scoring day = 04:00 → 04:00. Previous day settled first (skipped when the prefs marker ≥ that day), then today.
3. `_measureSeconds(start, end)` → `fetchAppsUsageForInterval` → sum `app.screenTime`. `<= 28800 s` → `underThreshold`.
4. Else `LeaderboardService.applyScreenTimePenalty` → Firestore transaction: re-read 3 docs, abort if `lastScreenTimePenaltyDay == day`, clamp drops to ≤20 and ≥0, write lifetime + existing period docs with the new marker, add the `'Excess Screen Time'` breakdown entry, advance the prefs marker.

---

## Non-Obvious Behaviors & Design Decisions

- **SharedPreferences is a real IPC bus.** `DigitoxAccessibilityService` implements `OnSharedPreferenceChangeListener` and re-reads everything when `PREF_KEY_WELLBEING_SETTINGS`, `PREF_KEY_DYNAMIC_BLOCKED_WEBSITES` or `TamperProtection.PREF_KEY_ENABLED` changes — which is why `updateWellBeingSettings` only writes prefs.
- **`AccessibilityEvent` fields are pooled.** Everything is copied out of `event` before returning; the worker only gets strings (plus Reddit's `source` node). Reading `event` in the worker yields stale data.
- **`isConnected` is process-local by design.** `Utils.isServiceRunning()` also reports *unbound* zombies created by a stray `startService()`; `KeepAliveHelper.monitorAccessibilityService` deliberately does **not** call `startService()` on the AccessibilityService anymore.
- **Notification channel identity is versioned.** `NotificationChannels.SCHEMA = 5`; channel ids end in `.v5` because Android freezes channel sound/importance at creation. `lib/core/constants/notification_channels.dart` mirrors it.
- **Sound and the shrinker.** `NotificationChannels.appSound()` resolves `R.raw.schedule_reminder_sound` through a code reference, and `res/raw/keep.xml` pins it again because Dart references it by *string*.
- **Device Admin was removed on purpose.** `TamperProtection` is a boolean pref; enforcement is `TamperGuard` inside the accessibility service, matching window class first (`InstalledAppDetails`, `AppInfoDashboard`, `AccessibilityDetails…`), then localised "Force stop"/"Uninstall" labels, then "a toggle on a page about us that is not a known-safe page" (`SAFE_CLASS_HINTS` protects usage-access/overlay/battery pages). Banking/RASP SDKs enumerate `getActiveAdmins()`.
- **`TamperGuard` resolves packages at runtime** from the settings/uninstall intents; the installer set subtracts the settings set.
- **Points may never fall — except by the penalty.** `firestore.rules` restricts `affectedKeys()`, bounds growth ≤100/write, and allows a decrease only via `isScreenTimePenalty(field)`.
- **Weekly/monthly resets never come from the client** — only the n8n Admin-SDK workflows write 0.
- **A silent rules denial used to look like success**: `addPoints` now returns `bool` and callers must check it.
- **First-write seeding cap**: `create` rules bound `lifetimePoints <= 100`.
- **`NudgeSafety` duplicated on both sides on purpose**, Kotlin list deliberately narrower.
- **`NudgeStore.pick` never goes silent**: exact trigger+tone → any unseen in tone → exact trigger any tone → LRU in tone → first line.
- **Mood is a refinement, usage is the primary tone signal.** `UsageSentiment.score = clamp(1 - 2*ratio - shortsPenalty + streakBonus, -1, 1)`; Dart's `NudgeInputs.sentiment` uses the identical 60/40 blend, and `NudgeEngine.usageSentiment` returns the *unblended* number so it isn't blended twice.
- **Stale docs are a hazard here**: comments cite `test/services/screen_time_penalty_test.dart` and `test/services/nudge_tone_selector_test.dart` — neither exists in `test/services/`. Root-level `*_STATUS_FINAL.md` / `ALL_6_TASKS_COMPLETED.md` do not reflect the current tree.

---

## The Four Problems — Root-Cause Findings

### 1. The build is very slow (Dart + Gradle + Kotlin)

I did not run a build (Explore Mode), so these are the configuration causes visible in the repository, ordered by expected impact.

**A. The Gradle daemon is disabled.** `android/gradle.properties` → `org.gradle.daemon=false`. Every `flutter build` / `flutter run` pays a cold JVM start, a full configuration phase, and loses Kotlin incremental-compilation state between invocations. This is the largest single multiplier and a one-line change.

**B. Jetifier is on.** `android/gradle.properties` → `android.enableJetifier=true`. Jetifier rewrites the bytecode of every third-party AAR on every build. Every dependency in `pubspec.yaml` is AndroidX, so nothing here needs the support library. Also missing: `org.gradle.caching=true`, `org.gradle.configureondemand=true`.

**C. Two conflicting pairs of build files exist.**
- `android/settings.gradle` (Groovy) → AGP `8.10.1`, Kotlin `2.1.0`.
- `android/settings.gradle.kts` → AGP `8.11.1`, Kotlin `2.2.20`.
- `android/build.gradle` and `android/build.gradle.kts` both exist with different content (the Groovy one carries a `buildscript` block with `google-services:4.4.0`, a `defaultMinSdkVersion = 24` ext, and its own `subprojects { afterEvaluate … }`).
Gradle reads only one file per pair, so one pair is dead code and the version you think you are building with may not be the version being built.

**D. `subprojects { project.evaluationDependsOn(":app") }`** (in both root build files). Forces eager configuration of every subproject after `:app`, defeating configuration avoidance. With the Flutter plugin subprojects this is a fixed per-invocation cost.

**E. The release build does the most expensive work available** (`android/app/build.gradle.kts`, `release {}`):
- `ndk { debugSymbolLevel = "full" }` — extracts and packages full native debug symbols from every `.so`; slow and huge, and the CI Play upload does **not** upload debug symbols (the `debugSymbols:` line in `.github/workflows/build_and_deploy.yml` is commented out).
- `isMinifyEnabled = true` + `isShrinkResources = true` — R8 + resource shrink pass over 30+ locale resource sets.

**F. Icon tree-shaking disabled.** `tree-shake-icons=false` in `gradle.properties` and `--no-tree-shake-icons` in CI — forces the whole Material icon font into the bundle and skips the icon analysis pass. The comment says dynamic `IconData` is now replaced by the const `AppIcons` map (`lib/core/constants/app_icons.dart`), so this is probably no longer needed.

**G. 30+ locales.** `lib/l10n/` has ~32 `.arb` files with `generate: true` → gen_l10n runs every build; 32 locale resource sets are compiled and shrunk.

**H. Build-directory layout.** Both root build files relocate `buildDirectory` to the repo-root `build/` (`../../build` in `.kts`, `../build` in Groovy) — the same tree Flutter uses. Combined with `flutter clean` this commonly forces a full rebuild instead of an incremental one.

**I. Dependency weight.** Five Firebase plugins, Drift + `drift_dev` (build_runner codegen), `pdf` + `printing`, `lottie`, `just_audio`, `cached_network_image`, `image_picker`, `file_picker`, `local_auth`, `flutter_local_notifications`, `qr_flutter`, `share_plus`, `device_info_plus`, … each adding a Gradle subproject, manifest merge and DEX work. Wrapper is Gradle `8.14.2-all` (larger to unpack than `-bin`). `ndkVersion = "28.2.13676358"` is hard-pinned, so a missing NDK triggers a download/install attempt.

**Fix direction for Act Mode:** remove `org.gradle.daemon=false`, add `org.gradle.caching=true` + `org.gradle.vfs.watch=true`; drop Jetifier if the build succeeds without it; delete one of each duplicated build-file pair; remove `evaluationDependsOn(":app")`; set `debugSymbolLevel = "none"` for release unless symbols are actually uploaded; re-enable icon tree-shaking once the const map is confirmed.

### 2. The accessibility permission is lost after a few minutes and must be re-granted

Three separate causes, one of which is a genuine logic bug rather than an Android limitation.

**(a) The healer is disarmed by a misclassification bug.** `AccessibilityGrantObserver.evaluate()` (invoked from `ContentObserver.onChange`):

```kotlin
if (PermissionsHelper.isAccessibilityServiceEnabled(context)) { markHealthy(); return }
AccessibilityHealer.markUserDisabled(context)   // sets accessibilityDisabledByUser = true
AccessibilityLossNotifier.healOrReport(context)
```

and `AccessibilityHealer.healIfLost()` then refuses:

```kotlin
val userTurnedItOff = SharedPrefsHelper.getBoolean(context, PREF_USER_DISABLED, false)
if (userTurnedItOff && !TamperProtection.isEnabled(context)) return false
```

`markUserDisabled` is cleared only by `markGrantHealthy`, which only runs when the grant is observed present. So **any** loss observed while the process is alive — an OEM battery cleaner revoking it, the system recycling the accessibility service — is recorded as "the user turned it off" and permanently disables self-healing until the user manually re-grants. That is exactly the reported symptom. The doc comment ("a loss observed while the process is alive is treated as the user's own action, and is not reverted unless tamper protection is on") is the design decision that conflicts with the requirement.

**(b) Self-healing requires a permission that is not present.** `AccessibilityHealer.canSelfHeal()` checks `WRITE_SECURE_SETTINGS` — a `signature|privileged` permission an ordinary install does not have. It must be granted once via adb (`adb shell pm grant com.nlp.digitox android.permission.WRITE_SECURE_SETTINGS`) or Shizuku. Without it `healIfLost()` returns false immediately and the app's only response is `AccessibilityLossNotifier` (an ongoing notification with a one-tap fix). `BackgroundHealth.snapshot()` exposes `canSelfHeal` for the "Keep Digitox alive" card.

**(c) Nothing prevents the disable by default.** `TamperProtection.isEnabled()` defaults to `false`, and `TamperGuard` only runs when it is on (`tamperGuardActive = TamperProtection.isEnabled(this) && eventPackage in devicePlatformPackages`). TamperGuard is also deliberately conservative — it never blocks the "safe" permission pages (`SAFE_CLASS_HINTS`) and requires the page to mention this app's label.

**(d) Contributing factors that make the loss more frequent**
- `DigitoxTrackerService.onDestroy()` immediately calls `startForegroundService(...)` to restart itself, and `onTaskRemoved()` arms a 2-second restart alarm — a kill/restart loop is itself what OEM cleaners react to.
- Keep-alive tick every 10 minutes, heartbeat every 5 — between a loss and the next tick the app is blind.
- Battery-optimisation exemption and OEM autostart are advisory only (`OemKeepAlive` deep-links to the OEM screen).

**Honest constraint:** Android has no public API that makes an accessibility grant irrevocable. What is achievable: (i) stop classifying system-initiated loss as user intent so the self-heal tier actually runs; (ii) attempt healing immediately on loss, on service restart, on every heartbeat, and on boot — not only every 10 minutes; (iii) make the one-time `WRITE_SECURE_SETTINGS` grant discoverable (it is the only mechanism that can re-add the grant without user interaction); (iv) use `TamperProtection`/`TamperGuard` to intercept the Settings toggle for users who opt in to protection.

### 3. The reminder memes / funny encouraging notifications "aren't implemented"

They **are** implemented end to end — but the feature is dormant in a default install, and the meme half is effectively unreachable. Verified wiring:

- Native engine: `nudge/NudgeEngine.kt`, `NudgeStore.kt`, `NudgeText.kt`, `NudgeNotifier.kt`, `MemeRenderer.kt`, `NudgeTrigger.kt`, `UsageSentiment.kt`.
- Dart side: `lib/core/services/nudge_bank_service.dart`, `nudge_events.dart`, `lib/providers/nudge_buddy_provider.dart`, `lib/models/nudge_buddy_settings_model.dart`.
- Method channel: all eight Buddy methods exist in `FgMethodCallHandler.kt`.
- UI: `lib/ui/screens/settings/general/nudge_buddy_card.dart` (master switch, "How cheeky" 0–3, "Most per day", "Attach a meme", quiet hours, "Send a test nudge").
- Channels: `digitox.nudge_companion.v5` / `digitox.nudge_playful.v5` created by `NotificationChannels.registerAll`.

Why a user sees nothing:

1. **Opt-in, off by default.** `NudgeBuddySettings.enabled = false`; `NudgeStore.config` reads `enabled` with default `false`; `NudgeEngine.evaluate()` returns false immediately when `!config.enabled`. No default-on, no onboarding prompt.
2. **Scheduled nudges need a daily screen-time goal.** `evaluate()` returns false unless `config.goalSec > 0`.
3. **The language bank only exists if the app made a successful Groq call.** `NudgeBankService.sync()` is called only from `NudgeBuddyNotifier._persist` — i.e. when the Buddy provider is instantiated (settings screen) or a setting changes, and only while the app is open. `_callModel` needs `ApiKeys.groqApiKey`, which comes from `--dart-define-from-file=.env` (`.env` is deliberately not bundled). No key → `_callModel` returns null → no bank saved → `NudgeStore.pick` returns null → every nudge comes from `NudgeFallback.compose`.
4. **The fallback lines have no meme text.** `NudgeFallback.compose` sets `memeTop = ""`, `memeBottom = ""`, `template = null`. `MemeRenderer.render` returns null when both captions are empty, so `NudgeNotifier.post` silently posts a text-only `BigTextStyle` notification. **This is why the funny meme notifications never appear even when Buddy is on.** Memes only appear on LLM-generated lines that carry `memeTop`/`memeBottom`.
5. **One meme template only.** `android/app/src/main/assets/memes/` contains a single file: `couch.png`. `MemeRenderer.templates()` lists that folder and the prompt restricts `memeTemplate` to that list — so even a working bank can only use one picture.
6. **"Send a test nudge" forces `NudgeTrigger.MORNING`**, so it always shows the MORNING line (in the fallback table that is the plain "New day, same phone" text with no meme).
7. **Silent guards that suppress without telling the user**: notifications disabled (`areNotificationsEnabled`), quiet hours, app-owned DND active (`DndWakeLock != NONE` during focus/bedtime), daily cap (`maxPerDay`, default 4), snooze, 45-min gap (scheduled only), and missing usage-access permission (`readUsage` returns null → `evaluate` bails).
8. **Tone suppression**: usage sentiment ≤ −0.25 collapses the tone to `COMPANION`; `ROAST` is downgraded to `PLAYFUL` when `roastLevel < 2`.

So the work for #3 is not "build the feature": it is to make it discoverable (on by default or prompt during onboarding), ship an offline fallback set of funny lines **with meme captions**, add more meme templates, treat the Groq key as optional (richer offline bank when absent), and make the test button exercise the trigger/tone the user will actually receive.

### 4. Points deduction for overuse — is it implemented properly?

**It is implemented, and the idempotency model is sound.** What exists:

- `lib/core/constants/screen_time_penalty.dart`: `thresholdSeconds = 8h`, `points = 20`, `breakdownCategory = 'Excess Screen Time'`, `dayField = 'lastScreenTimePenaltyDay'`, `prefsDayKey`.
- `lib/core/services/screen_time_penalty_service.dart`: 04:00 scoring day; settles the **previous** closed day first (one-day catch-up), then today; 6-hour monitor; started from `Initializer` right after `markActive()`. `PenaltyOutcome` distinguishes under-threshold / applied / already-applied / no-user / no-usage-data / not-applied / failed.
- `LeaderboardService.applyScreenTimePenalty`: single Firestore transaction over `leaderboard/{uid}`, `weekly_leaderboard/{uid}`, `monthly_leaderboard/{uid}`; re-reads `lastScreenTimePenaltyDay` inside the transaction (so two devices cannot both deduct); clamps each drop with `clamp(0, 20)`; writes the marker on all three docs; adds the negative breakdown entry; only writes period docs that already exist; returns `bool`.
- `firestore.rules` → `isScreenTimePenalty(field)`: decrease ≤ 20 in one write, the same write must carry a `yyyy-MM-dd` marker, and the marker must *differ* from the stored one; applied to `lifetimePoints` and to `points` on weekly/monthly.

**Problems visible in the implementation:**

1. **The "one definition of too much screen time" claim is only half true.** The 8 h threshold is shared, but the two code paths measure **different windows**: `ScreenTimePenaltyService` uses `effectiveDayStart(at)` (04:00), while `LeaderboardService.evaluateAndUpdateStreak` builds its usage window as `DateTime(now.year, now.month, now.day)` — midnight — and uses 04:00 only for its "already evaluated" bookkeeping. The streak and the penalty can disagree about what "today" is.
2. **The tests the comments rely on do not exist.** `test/services/` has no `screen_time_penalty_test.dart` and no `nudge_tone_selector_test.dart`, although both are cited in source comments as the places that pin the invariants. There is zero automated coverage of the penalty path.
3. **The day marker is only compared for inequality, not ordering.** `isScreenTimePenalty` accepts any marker that differs from the stored one, and the transaction checks `appliedDay == day` only for equality — so an *older* date string would also be accepted (the rules comment discusses distinct day strings but not out-of-order ones). Requiring the new marker to be lexicographically greater closes it.
4. **The local fast-path marker is only advanced on success.** When all three balances are 0 the transaction returns `false` but still records the day in Firestore; `_settleDay` then does not advance the prefs marker, so `evaluate()` hits Firestore again every 6 hours for the rest of that day (harmless, but wasteful and logs `notApplied`).
5. **The penalty silently depends on usage-access permission.** `_measureSeconds` returns null when the query throws or permission is missing → `skippedNoUsageData` → no penalty ever. Combined with issue 2, the penalty is also a casualty of losing permissions.
6. **The penalty requires an existing lifetime doc** (`if (!lifetimeSnap.exists) return false`) — correct by design (no negative seed), but the day is then not marked and the check repeats.
7. **The deployed rules must actually contain `isScreenTimePenalty`.** If the live Firestore rules predate the feature, every penalty transaction is refused (all three writes roll back), `applyScreenTimePenalty` swallows the error and returns false, and the prefs marker is deliberately not advanced so it retries forever. There are `scripts/dump-live-rules.js` and `scripts/probe-live-leaderboard-rules.js` for exactly this check.
8. **Not a bug, a design choice:** the deduction is a flat 20 points once per qualifying day, not proportional to overuse, and "overuse" is a single threshold rather than a sliding scale.

---

## Module Reference

| File | Purpose |
|---|---|
| `lib/main.dart`, `lib/digitox_app.dart` | App entry, shell, provider scope |
| `lib/initializer.dart` | Parallel startup syncs + sequential leaderboard chain + penalty start |
| `lib/core/services/screen_time_penalty_service.dart` | Daily overuse deduction (prev-day catch-up + today, 6 h monitor) |
| `lib/core/constants/screen_time_penalty.dart` | Threshold 8 h, −20 points, marker field names |
| `lib/core/services/leaderboard_service.dart` | 3-collection points, streaks, `applyScreenTimePenalty` |
| `lib/core/services/nudge_bank_service.dart` | LLM bank generation, validation, Groq call |
| `lib/core/services/nudge_events.dart` | Routes achievements through Buddy, falls back to fixed-copy notifications |
| `lib/providers/nudge_buddy_provider.dart` | Buddy settings + signals fed to the bank generator |
| `lib/models/nudge_buddy_settings_model.dart` | Buddy settings model (enabled, roast level, cap, memes, quiet hours) |
| `lib/ui/screens/settings/general/nudge_buddy_card.dart` | Buddy settings UI + "send a test nudge" |
| `lib/core/services/method_channel_service.dart` | Typed Dart wrapper over the method channel |
| `android/.../FgMethodCallHandler.kt` | Entire Dart↔native API surface; service bootstrap |
| `android/.../nudge/NudgeEngine.kt` | Guard order, trigger picking, tone, post |
| `android/.../nudge/NudgeStore.kt` | Bank/config/state persistence, `pick()` |
| `android/.../nudge/NudgeText.kt` | Token substitution, `NudgeSafety`, `NudgeFallback` lines |
| `android/.../nudge/NudgeNotifier.kt` | Notification builder, meme attachment, action receiver, feedback tallies |
| `android/.../nudge/MemeRenderer.kt` | Canvas-rendered top/bottom-text meme from `assets/memes/` |
| `android/.../nudge/NudgeTrigger.kt` | Trigger/tone enums, `ToneSelector` safety rules |
| `android/.../nudge/UsageSentiment.kt` | Usage-derived sentiment formula |
| `android/.../services/accessibility/DigitoxAccessibilityService.kt` | Content blocking + tamper guard worker |
| `android/.../services/accessibility/AccessibilityHealer.kt` | `WRITE_SECURE_SETTINGS`-based self-heal |
| `android/.../services/accessibility/AccessibilityGrantObserver.kt` | ContentObserver on the grant row; user-vs-system classification |
| `android/.../services/accessibility/AccessibilityLossNotifier.kt` | Escalating outage notification |
| `android/.../services/accessibility/TamperGuard.kt` | Blocks App-info / Accessibility-detail / uninstall screens |
| `android/.../helpers/KeepAliveHelper.kt` | Alarm + WorkManager watchdog, shared `tick()` |
| `android/.../services/tracking/DigitoxTrackerService.kt` | Foreground tracker, restriction + overlay + reminders |
| `android/.../services/tracking/TrackerHeartbeat.kt` | 5-min heartbeat; also drives `NudgeEngine.evaluate` |
| `android/.../helpers/device/PermissionsHelper.kt` | Grant checks (AppOps-based usage access, accessibility row read) |
| `android/.../helpers/device/NotificationChannels.kt` | Single channel registry, schema v5 |
| `android/.../helpers/device/TamperProtection.kt` | Boolean flag replacing Device Admin |
| `android/.../helpers/device/BackgroundHealth.kt` | One-snapshot "is the OS going to kill us" checklist |
| `android/gradle.properties` | Daemon off, Jetifier on, tree-shake-icons off |
| `android/app/build.gradle.kts` | Release minify/shrink/debug symbols, signing, deps |
| `firestore.rules` | Points bounds + `isScreenTimePenalty`, groups, invites, badges |
| `functions/index.js` | Cloud Functions |
| `backend/n8n/*.json` | Weekly/monthly reset + session cleanup workflows |

---

## Suggested Reading Order

1. `android/gradle.properties` + `android/app/build.gradle.kts` + `android/settings.gradle.kts` — five minutes here explains most of the build time; note the duplicate `.gradle`/`.gradle.kts` pair.
2. `android/app/src/main/java/com/nlp/digitox/services/tracking/DigitoxTrackerService.kt` — the process that everything else hangs off; shows the heartbeat, the grant observer and the keep-alive wiring.
3. `android/app/src/main/java/com/nlp/digitox/services/accessibility/AccessibilityGrantObserver.kt` together with `AccessibilityHealer.kt` — the exact mechanism behind the "permission keeps turning off" complaint.
4. `android/app/src/main/java/com/nlp/digitox/nudge/NudgeEngine.kt` — read the guard list at the top, then `post()`; then `MemeRenderer.kt` and `lib/core/services/nudge_bank_service.dart` for the Dart half.
5. `lib/core/services/screen_time_penalty_service.dart` then `LeaderboardService.applyScreenTimePenalty` and `isScreenTimePenalty` in `firestore.rules` — the whole penalty contract in three files.
6. `android/app/src/main/java/com/nlp/digitox/FgMethodCallHandler.kt` — the complete catalogue of what Dart can ask native to do.
7. `lib/initializer.dart` — the startup order that ties the services together.
