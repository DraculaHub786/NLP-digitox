I'm in **Explore Mode** — a codebase investigation mode. I can analyse code and produce documentation, but I can't create/push a branch or implement changes here. To do the git work (`deduction` branch) and the four fixes, switch to **Act Mode** using the mode selector at the bottom of the chat — your exploration findings will carry over as context.

Full report saved to `project_info__1.md` in the project root. Below is the same content.

---

# NLP digitox — Codebase Overview & Root-Cause Atlas

*`c:\Users\afjal\Documents\Final destination\NLP-digitox` — package `com.nlp.digitox`, Dart package `nlp_digitox`, version 1.3.0+130.*

## Summary

NLP Digitox is an Android-first "digital detox / wellbeing" app built from **two codebases in one repo**:

1. **A Flutter/Dart app** (`lib/`) — UI, Riverpod state, Drift (SQLite) persistence, Firebase (Auth / Firestore / RTDB), AI features (Groq + Gemini sentiment, chatbot, nudge generation) and the leaderboard.
2. **A large native Kotlin layer** (`android/app/src/main/java/com/nlp/digitox/`) — everything that must work with no Flutter engine attached: foreground tracker service, `AccessibilityService` content blocker, `VpnService` internet blocker, notification listener, focus-session service, keep-alive alarms, the accessibility-grant self-heal logic, and the "Digitox Buddy" notification engine.

Feature set: screen-time tracking, per-app/per-group time and launch limits, VPN internet blocking, reels/shorts + NSFW-site blocking via accessibility, focus sessions (incl. shared sessions and focus groups), a points leaderboard whose weekly/monthly resets are done by **external n8n workflows**, PDF wellbeing reports, mood check-ins, an AI chatbot, and a scheduled funny/encouraging notification persona called **Digitox Buddy** (that is the "reminder memes" feature).

The single most important architectural fact: **Flutter is the control plane, Kotlin is the enforcement plane.** Nothing on the enforcement path is allowed to depend on the Flutter isolate being alive — which explains most of the code's unusual shapes.

## Architecture

Layered + event-driven, with an explicit **method-channel boundary** and a second, implicit channel through **shared preferences**.

```
Flutter UI (Riverpod, Drift DAO)
        │  MethodChannelService.instance.*
        ▼
FgMethodCallHandler.kt  ──  bootstraps services, pushes settings
        │  starts/binds
        ▼
Kotlin services
  ├─ DigitoxTrackerService        (foreground: restrictions, overlay, reminders)
  ├─ DigitoxAccessibilityService  (shorts/browser blocking + TamperGuard)
  ├─ DigitoxVpnService            (internet blocking)
  ├─ DigitoxNotificationListenerService (batching)
  ├─ FocusSessionService / EmergencyPauseService
  └─ KeepAliveHelper              (AlarmManager + WorkManager watchdog)

Native ⇄ Dart also via SharedPreferences ("UniquePrefs"):
  Dart → native : updateWellBeingSettings, updateAppRestrictions, saveNudgeConfig, saveNudgeBank
  native → Dart : shorts screen time, unlock count, nudge feedback tallies
  native → native: OnSharedPreferenceChangeListener (DigitoxAccessibilityService.refreshServiceConfig)
```

`SharedPrefsHelper` is the de-facto IPC bus; `Wellbeing.kt`, `AppRestriction.kt`, `RestrictionGroup.kt`, `NotificationSettings.kt`, `FocusSession.kt`, `BedtimeSchedule.kt` are wire models mirrored under `lib/models/`.

**Stack** — Dart `>=3.1.0 <4.0.0`, Riverpod 2.5, Drift 2.18 + drift_flutter, fl_chart, lottie, pdf + printing, just_audio, qr_flutter, share_plus, local_auth; Firebase (core, auth, cloud_firestore, database, google_sign_in); Android minSdk 26, Java 17, core-library desugaring, Kotlin 2.x / AGP 8.x; 30+ `.arb` locales with `generate: true`. AI keys come from `--dart-define-from-file=.env` (`.env` is deliberately not a bundled asset).

**Startup** — `main.dart` → `DigitoxApp` → `Initializer.initializeServicesAndSchedule()` (parallel settings syncs → sequential leaderboard chain → `ScreenTimePenaltyService.evaluate()` + `startMonitor()`), then `MainActivity` → `FgMethodCallHandler.init` → `ensureAllServicesRunning()` → `DigitoxTrackerService.onCreate()` (foreground notification, `KeepAliveHelper.scheduleKeepAlive`, `TrackerHeartbeat.start()`, `AccessibilityHealer.healIfLost()`, `AccessibilityGrantObserver.register()` + `onProcessStart()`).

## Directory Structure

```
NLP-digitox/
├── lib/                                   — Flutter (control plane)
│   ├── main.dart / digitox_app.dart       — entry, shell
│   ├── initializer.dart                   — startup reconciliation
│   ├── config/                            — api_keys, env_loader, themes, routes, design tokens
│   ├── core/{constants,database,services,utils,enums,extensions}
│   ├── features/                          — focus_session, shared_sessions, groups, soft_lock, mood, motivation, intent, onboarding
│   ├── models/ providers/ ui/ l10n/       — wire models, Riverpod, screens, 30+ .arb
├── android/
│   ├── build.gradle + build.gradle.kts    — BOTH present (issue 1)
│   ├── settings.gradle + settings.gradle.kts — BOTH present, different AGP/Kotlin versions
│   ├── gradle.properties                  — daemon off, Jetifier on, tree-shake-icons off
│   ├── gradle/wrapper/…                   — Gradle 8.14.2-all
│   └── app/
│       ├── build.gradle.kts               — release: minify + shrink + debugSymbolLevel full
│       └── src/main/
│           ├── AndroidManifest.xml        — services, receivers, WRITE_SECURE_SETTINGS, deep links
│           ├── assets/memes/couch.png     — the ONLY meme template
│           ├── assets/nsfw/
│           ├── res/xml/digitox_accessibility_config.xml
│           └── java/com/nlp/digitox/
│               ├── MainActivity.kt, FgMethodCallHandler.kt
│               ├── nudge/                 — NudgeEngine, Store, Text, Notifier, MemeRenderer, Trigger, UsageSentiment
│               ├── services/accessibility/ — DigitoxAccessibilityService, TamperGuard, AccessibilityHealer,
│               │                            AccessibilityGrantObserver, AccessibilityLossNotifier, BrowserManager, DeviceFeaturesManager
│               ├── services/tracking/     — DigitoxTrackerService, TrackerHeartbeat, RestrictionManager, LaunchTrackingManager
│               ├── services/{vpn,timer,notification}/
│               ├── helpers/               — KeepAliveHelper, SharedPrefsHelper, device/{PermissionsHelper, TamperProtection,
│               │                            BackgroundHealth, OemKeepAlive, NotificationHelper, NotificationChannels, TrackingHealth}
│               ├── workers/ receivers/
├── test/                                  — unit/widget, test/rules, test/firestore_rules, test/nlp_eval
├── functions/index.js
├── backend/n8n/                           — weekly/monthly reset + session cleanup workflows
├── web_join/ scripts/ tools/ docs/ design/
└── *.md at root                           — several stale status docs (IMPLEMENTATION_*.md, ALL_6_TASKS_COMPLETED.md, todo.md)
```

## Key Abstractions

**`DigitoxAccessibilityService`** (`services/accessibility/`) — content blocking + tamper guard; only `TYPE_WINDOWS_CHANGED | TYPE_WINDOW_STATE_CHANGED | TYPE_VIEW_SCROLLED`; `isConnected` is `@Volatile` process-local, true only between `onServiceConnected` and `onUnbind`/`onDestroy`; `refreshServiceConfig()` publishes immutable package snapshots atomically; events dispatched to 1 thread / 4-slot queue / `DiscardOldestPolicy`.

**`DigitoxTrackerService`** (`services/tracking/`) — foreground (`specialUse`, `stopWithTask=false`), owns `RestrictionManager`, `OverlayManager`, `ReminderManager`, `LaunchTrackingManager`, `TrackerHeartbeat`, `AccessibilityGrantObserver`; restarts itself in `onDestroy()`, arms 2 s restart in `onTaskRemoved()`.

**`AccessibilityHealer` / `AccessibilityGrantObserver` / `AccessibilityLossNotifier`** — detect grant loss, attempt repair, escalate. `canSelfHeal()` = `WRITE_SECURE_SETTINGS` granted; `healIfLost()` rewrites `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES`; observer `evaluate()` (live) vs `onProcessStart()` (cold start); escalation gaps 15 min → 2 h → 6 h.

**`KeepAliveHelper` + `KeepAliveWorker` + `TrackerHeartbeat` + `TrackingHealth`** — three redundant liveness paths (10-min self-rescheduling exact alarm, 2 s restart alarm, WorkManager chain) sharing `tick()`; heartbeat every 5 min from the service itself.

**`NudgeEngine` (+ `NudgeStore`, `NudgeText`, `NudgeNotifier`, `MemeRenderer`, `NudgeTrigger`, `UsageSentiment`)** — Buddy engine. Guards in order: enabled → notifications allowed → quiet hours → app-owned DND → daily cap → snooze → 45-min gap (scheduled only) → daily goal exists (scheduled only). Triggers: MORNING, USAGE_50/80/100/130, SHORTS_BINGE, EVENING_WIN, POINTS_EARNED, STREAK_MILESTONE, STREAK_AT_RISK. Tones: COMPANION, PLAYFUL, ROAST, CELEBRATE. `ToneSelector`: low mood (≤ −0.25) → COMPANION always; achievements → CELEBRATE; STREAK_AT_RISK → PLAYFUL; ROAST only when ratio ≥ 1.0 and roastLevel ≥ 2. Meme templates discovered at runtime from `assets/memes/` (currently one file).

**`NudgeBankService` + `NudgeBuddyProvider`** — Dart half: builds the Groq prompt from coarse signals only (usage sentiment, mood if allowed, goal, streak, app labels), validates hard (caps, token allow-list, banned terms, dedupe, ≥8 items), pushes bank + config to native.

**`LeaderboardService` + `ScreenTimePenaltyService`** — three collections (`leaderboard`, `weekly_leaderboard`, `monthly_leaderboard`); `addPoints` returns bool (3-doc transaction); `applyScreenTimePenalty` is a 3-doc transaction with an in-transaction idempotency check on `lastScreenTimePenaltyDay`; penalty day boundary 04:00.

**`FgMethodCallHandler`** — the entire Dart↔native API in one `when`. Buddy methods all present: `saveNudgeBank`, `saveNudgeConfig`, `nudgeBankAgeMs`, `getMemeTemplates`, `sendTestNudge`, `getNudgeReactions`, `fireNudgeEvent`, `currentUsageSentiment`.

## Data Flow

**Cold start** — `Initializer` syncs Drift settings to native in parallel; sequential leaderboard chain; `ScreenTimePenaltyService.evaluate()` + 6 h monitor; `FgMethodCallHandler` starts services; tracker service arms keep-alive, heartbeat, grant observer.

**App launch → block/remind** — foreground package → `TrackingManager.onNewEvent` → `DigitoxTrackerService.onNewAppLaunch` → `RestrictionManager.isAppRestricted` → overlay (block) or `ReminderManager`; in parallel the accessibility worker checks `watchedPackages` and calls `BrowserManager` / `ShortsPlatformManager` / `DeviceFeaturesManager`.

**Buddy** — Dart (app open): `NudgeBuddyNotifier._persist` → `NudgeBankService.sync` → `saveNudgeConfig` → if bank stale → Groq → `validate()` → `saveNudgeBank`. Native (no Flutter): `TrackerHeartbeat.beat()` every 5 min → `NudgeEngine.evaluate()` → guards → `readUsage` (60 s cache) → `pickTrigger` → `post()` (sentiment → tone → pick/fallback → `NudgeText.fill` → `NudgeSafety.ok`) → `NudgeNotifier.post` (+ optional `MemeRenderer.render`) → channel `.nudge_companion.v5` / `.nudge_playful.v5` with Like / Snooze actions.

**Penalty** — launch / 6 h monitor / midnight → `evaluate()` → settle previous day (catch-up) → today → `_measureSeconds` → if > 8 h → `applyScreenTimePenalty` transaction (re-read marker, clamp 0–20, write lifetime + existing period docs, breakdown entry, prefs marker).

## Non-Obvious Behaviours & Design Decisions

- SharedPreferences is a real IPC bus — `updateWellBeingSettings` only writes prefs because the accessibility service listens.
- `AccessibilityEvent` fields are pooled; everything is copied out before the worker runs.
- `isConnected` is process-local because `Utils.isServiceRunning()` also reports unbound zombies created by a stray `startService()`.
- Notification channel ids are versioned (`.v5`, `NotificationChannels.SCHEMA = 5`) because Android freezes channel sound/importance at creation; the Dart mirror in `lib/core/constants/notification_channels.dart` must be bumped together.
- Device Admin was deliberately removed (banking/RASP SDKs flag `getActiveAdmins()`); TamperProtection is a boolean pref enforced by `TamperGuard` inside the accessibility service, matching window classes first, then localised "Force stop"/"Uninstall" labels, then "toggle on a page about us that isn't a known-safe page".
- Points may never fall — except through the narrow `isScreenTimePenalty(field)` rule; weekly/monthly resets only ever come from n8n Admin SDK writes.
- `addPoints` returns `bool` because a rules denial used to look like success.
- `NudgeSafety` is duplicated on both sides deliberately; Kotlin's list is narrower ("over-blocking leaves silence").
- `NudgeStore.pick` never goes silent (4 fallback steps).
- Mood is a refinement; usage is the primary tone signal; `NudgeEngine.usageSentiment` returns the unblended number so the 60/40 blend isn't applied twice.
- Stale docs are a hazard: comments cite `test/services/screen_time_penalty_test.dart` and `test/services/nudge_tone_selector_test.dart` — neither exists.
- Two sets of Gradle files coexist and disagree on versions.

---

## The Four Problems — Root-Cause Findings

### 1. Build is very slow (Dart + Gradle + Kotlin)

I did not run a build (Explore Mode), so these are the configuration causes visible in the repo, ordered by expected impact.

**A. Gradle daemon disabled** — `android/gradle.properties`: `org.gradle.daemon=false`. Every build pays a cold JVM start, a full configuration phase, and loses Kotlin incremental state. Biggest single multiplier, one-line fix.

**B. Jetifier on** — `android/gradle.properties`: `android.enableJetifier=true`. Rewrites every third-party AAR's bytecode each build; everything here is AndroidX. Also missing `org.gradle.caching=true` and `org.gradle.configureondemand=true`.

**C. Two conflicting pairs of build files** — `android/settings.gradle` (Groovy: AGP 8.10.1, Kotlin 2.1.0) vs `android/settings.gradle.kts` (AGP 8.11.1, Kotlin 2.2.20); and `android/build.gradle` vs `android/build.gradle.kts` with different content (Groovy one has a `buildscript` block, `defaultMinSdkVersion = 24`, its own `subprojects { afterEvaluate … }`). Gradle reads only one per pair → the other is dead code and the version you think you build with may not be the one used.

**D. `subprojects { project.evaluationDependsOn(":app") }`** in both root build files — forces eager configuration of every subproject after `:app`, defeating configuration avoidance (fixed per-invocation cost with all Flutter plugin subprojects).

**E. Release build does the most expensive work** (`android/app/build.gradle.kts`, `release {}`): `ndk { debugSymbolLevel = "full" }` (extracts and packages full native debug symbols; slow + huge, and the CI upload doesn't even upload debug symbols — that line is commented out) plus `isMinifyEnabled = true` + `isShrinkResources = true`.

**F. Icon tree-shaking disabled** — `tree-shake-icons=false` and `--no-tree-shake-icons` in CI; the comment says dynamic `IconData` is now replaced by the const `AppIcons` map, so it's likely no longer needed.

**G. 30+ locales** — ~32 `.arb` files with `generate: true`, all compiled and shrunk.

**H. Build-directory layout** — both root build files relocate `buildDirectory` to the repo-root `build/`, the same tree Flutter uses; with `flutter clean` this commonly forces full rebuilds.

**I. Dependency weight** — 5 Firebase plugins, Drift + drift_dev, pdf + printing, lottie, just_audio, cached_network_image, image_picker, file_picker, local_auth, flutter_local_notifications, qr_flutter, share_plus, device_info_plus…; Gradle wrapper `8.14.2-all`; `ndkVersion = "28.2.13676358"` hard-pinned (triggers a download if absent).

**Fix direction (Act Mode):** drop `org.gradle.daemon=false`, add `org.gradle.caching=true` + `org.gradle.vfs.watch=true`; try Jetifier off; delete one of each duplicated build-file pair; remove `evaluationDependsOn(":app")`; `debugSymbolLevel = "none"` for release unless symbols are uploaded; re-enable icon tree-shaking once the const map is confirmed.

### 2. Accessibility permission lost after a few minutes, must re-grant

Three causes — one is a genuine logic bug.

**A. The healer is disarmed by a misclassification bug.** `AccessibilityGrantObserver.evaluate()` (called from the `ContentObserver`):

```kotlin
if (PermissionsHelper.isAccessibilityServiceEnabled(context)) { markHealthy(); return }
AccessibilityHealer.markUserDisabled(context)   // accessibilityDisabledByUser = true
AccessibilityLossNotifier.healOrReport(context)
```

and `AccessibilityHealer.healIfLost()` then refuses:

```kotlin
val userTurnedItOff = SharedPrefsHelper.getBoolean(context, PREF_USER_DISABLED, false)
if (userTurnedItOff && !TamperProtection.isEnabled(context)) return false
```

`markUserDisabled` is cleared only by `markGrantHealthy`, which only runs when the grant is observed present. So **any** loss seen while the process is alive — OEM battery cleaner, system recycling the service — is recorded as "the user turned it off" and permanently disables self-healing until a manual re-grant. That is exactly your symptom. The doc comment ("a loss observed while the process is alive is treated as the user's own action…") is the design decision that conflicts with your requirement.

**B. Self-healing needs a permission that isn't there.** `canSelfHeal()` checks `WRITE_SECURE_SETTINGS`, which an ordinary install lacks — it must be granted once (`adb shell pm grant com.nlp.digitox android.permission.WRITE_SECURE_SETTINGS`) or via Shizuku. Without it `healIfLost()` returns false immediately; the only response is `AccessibilityLossNotifier` (ongoing notification with one-tap fix). `BackgroundHealth.snapshot()` reports `canSelfHeal`.

**C. Nothing prevents the disable by default.** `TamperProtection.isEnabled()` defaults to `false`, and `TamperGuard` only runs when it's on (`tamperGuardActive = TamperProtection.isEnabled(this) && eventPackage in devicePlatformPackages`). TamperGuard also deliberately never blocks the "safe" permission pages and requires the page to mention the app's label.

**D. Contributing factors** — `DigitoxTrackerService.onDestroy()` immediately restarts itself (and `onTaskRemoved` arms a 2 s restart) — a kill/restart loop is itself what OEM cleaners react to; keep-alive tick is 10 min and heartbeat 5 min (blind between a loss and the next tick); battery exemption and OEM autostart are advisory only.

**Honest constraint:** no Android API makes an accessibility grant irrevocable. Achievable: stop classifying system-initiated loss as user intent; heal on loss / on service restart / on every heartbeat / on boot rather than only every 10 min; make the one-time `WRITE_SECURE_SETTINGS` grant discoverable; use TamperProtection/TamperGuard to intercept the toggle for opted-in users.

### 3. The reminder memes / funny notifications "aren't implemented"

They **are** implemented end to end — but the feature is dormant by default and the meme half is effectively unreachable. Verified: engine (`nudge/*.kt`), Dart (`nudge_bank_service.dart`, `nudge_events.dart`, `nudge_buddy_provider.dart`, `nudge_buddy_settings_model.dart`), all 8 Buddy methods in `FgMethodCallHandler`, UI (`nudge_buddy_card.dart`), channels `.nudge_companion.v5` / `.nudge_playful.v5`.

Why nothing appears:

1. **Opt-in, off by default** — `NudgeBuddySettings.enabled = false`; `NudgeEngine.evaluate()` returns false when `!config.enabled`; no onboarding prompt.
2. **Scheduled nudges need a daily screen-time goal** — `evaluate()` returns false unless `config.goalSec > 0`.
3. **The bank only exists after a successful Groq call** — `NudgeBankService.sync()` is called only from `NudgeBuddyNotifier._persist` (provider instantiated / setting changed, app open); `_callModel` needs `ApiKeys.groqApiKey` from `--dart-define-from-file=.env`. No key → no bank → every nudge comes from `NudgeFallback`.
4. **The fallback lines carry no meme text** — `memeTop = ""`, `memeBottom = ""`, `template = null`; `MemeRenderer.render` returns null when both captions are empty, so the notification silently degrades to text-only `BigTextStyle`. **This is why the funny meme notifications never appear even with Buddy on.**
5. **One meme template only** — `assets/memes/` contains just `couch.png`; the prompt restricts `memeTemplate` to that list.
6. **"Send a test nudge" forces `NudgeTrigger.MORNING`** → always the plain MORNING line, no meme.
7. **Silent guards** — notifications off, quiet hours, app-owned DND (`DndWakeLock != NONE`), daily cap (default 4), snooze, 45-min gap, missing usage-access permission (`readUsage` null → bail).
8. **Tone suppression** — usage sentiment ≤ −0.25 → COMPANION; ROAST downgraded to PLAYFUL when roastLevel < 2.

So the work is: make it discoverable (default-on or onboarding prompt), ship offline funny lines **with meme captions**, add more meme templates, treat the Groq key as optional (richer offline bank), and make the test button exercise the trigger/tone the user actually gets.

### 4. Points deduction for overuse — implemented properly?

**Implemented, and the idempotency model is sound.** Present: 8 h threshold / −20 points constants; `ScreenTimePenaltyService` (04:00 scoring day, previous-day catch-up, then today; 6 h monitor; started from `Initializer` after `markActive()`; `PenaltyOutcome` enumeration); `LeaderboardService.applyScreenTimePenalty` (3-doc transaction, in-transaction `lastScreenTimePenaltyDay` check, `clamp(0, 20)`, breakdown `'Excess Screen Time'`, period docs written only if they exist, returns bool); `firestore.rules → isScreenTimePenalty(field)` (drop ≤ 20, marker `yyyy-MM-dd`, marker must differ).

Issues I found:

1. **"One definition of too much screen time" is only half true** — the 8 h threshold is shared, but the windows differ: `ScreenTimePenaltyService` uses `effectiveDayStart` (04:00) while `LeaderboardService.evaluateAndUpdateStreak` builds its usage window from `DateTime(y, m, d)` (midnight) and uses 04:00 only for "already evaluated" bookkeeping. Streak and penalty can disagree about "today".
2. **The tests the comments rely on don't exist** — no `test/services/screen_time_penalty_test.dart` and no `nudge_tone_selector_test.dart` in the repo; zero automated coverage of the penalty.
3. **The marker is only compared for inequality, not ordering** — `isScreenTimePenalty` and the transaction's `appliedDay == day` both accept any differing/older date string. Requiring a lexicographically greater marker would close it.
4. **Prefs marker only advances on success** — when all three balances are 0 the transaction returns false but records the day in Firestore; `_settleDay` doesn't advance prefs, so it re-checks Firestore every 6 h for the rest of the day (wasteful, logs `notApplied`).
5. **Silently depends on usage-access permission** — `_measureSeconds` returns null on missing permission → `skippedNoUsageData`; ties directly to issue 2.
6. **Requires an existing lifetime doc** (`if (!lifetimeSnap.exists) return false`) — correct by design, but the day isn't marked and the check repeats.
7. **Deployed rules must actually contain `isScreenTimePenalty`** — otherwise every penalty transaction is refused, the error is swallowed, and retries loop forever (`scripts/dump-live-rules.js`, `scripts/probe-live-leaderboard-rules.js` exist for this check).
8. **Not a bug, a design choice** — flat 20 points per qualifying day, single threshold, not proportional to overuse.

---

## Module Reference (highlights)

| File | Purpose |
|---|---|
| `lib/initializer.dart` | Startup syncs + leaderboard chain + penalty start |
| `lib/core/services/screen_time_penalty_service.dart` | Daily overuse deduction (catch-up + today, 6 h monitor) |
| `lib/core/constants/screen_time_penalty.dart` | Threshold 8 h, −20 points, marker field names |
| `lib/core/services/leaderboard_service.dart` | 3-collection points, streaks, `applyScreenTimePenalty` |
| `lib/core/services/nudge_bank_service.dart` | LLM bank generation, validation, Groq call |
| `lib/core/services/nudge_events.dart` | Routes achievements through Buddy with fallback |
| `lib/providers/nudge_buddy_provider.dart` | Buddy settings + signals for the bank generator |
| `lib/ui/screens/settings/general/nudge_buddy_card.dart` | Buddy settings UI + test nudge |
| `android/.../FgMethodCallHandler.kt` | Entire Dart↔native API + service bootstrap |
| `android/.../nudge/NudgeEngine.kt` | Guards, trigger picking, tone, post |
| `android/.../nudge/NudgeStore.kt` | Bank/config/state persistence, `pick()` |
| `android/.../nudge/NudgeText.kt` | Tokens, `NudgeSafety`, `NudgeFallback` |
| `android/.../nudge/NudgeNotifier.kt` | Notification builder, meme attach, actions, feedback |
| `android/.../nudge/MemeRenderer.kt` | Canvas meme renderer from `assets/memes/` |
| `android/.../nudge/NudgeTrigger.kt` | Trigger/tone enums + `ToneSelector` safety rules |
| `android/.../nudge/UsageSentiment.kt` | Usage-derived sentiment formula |
| `android/.../services/accessibility/DigitoxAccessibilityService.kt` | Content blocking + tamper guard worker |
| `android/.../services/accessibility/AccessibilityHealer.kt` | `WRITE_SECURE_SETTINGS` self-heal |
| `android/.../services/accessibility/AccessibilityGrantObserver.kt` | Grant ContentObserver + user-vs-system classification |
| `android/.../services/accessibility/AccessibilityLossNotifier.kt` | Escalating outage notification |
| `android/.../services/accessibility/TamperGuard.kt` | Blocks App-info / Accessibility-detail / uninstall screens |
| `android/.../helpers/KeepAliveHelper.kt` | Alarm + WorkManager watchdog, shared `tick()` |
| `android/.../services/tracking/DigitoxTrackerService.kt` | Foreground tracker: restrictions, overlay, reminders |
| `android/.../services/tracking/TrackerHeartbeat.kt` | 5-min heartbeat + drives `NudgeEngine.evaluate` |
| `android/.../helpers/device/PermissionsHelper.kt` | Grant checks (AppOps usage access, accessibility row) |
| `android/.../helpers/device/NotificationChannels.kt` | Single channel registry, schema v5 |
| `android/.../helpers/device/TamperProtection.kt` | Boolean flag replacing Device Admin |
| `android/gradle.properties` | Daemon off, Jetifier on, tree-shake-icons off |
| `android/app/build.gradle.kts` | Release minify/shrink/debug symbols, signing |
| `firestore.rules` | Points bounds + `isScreenTimePenalty`, groups, invites, badges |
| `backend/n8n/*.json` | Weekly/monthly reset + session cleanup workflows |

## Suggested Reading Order

1. `android/gradle.properties`, `android/app/build.gradle.kts`, `android/settings.gradle.kts` — explains most of the build time; note the duplicate `.gradle`/`.gradle.kts` pairs.
2. `services/tracking/DigitoxTrackerService.kt` — the process everything hangs off (heartbeat, grant observer, keep-alive).
3. `services/accessibility/AccessibilityGrantObserver.kt` + `AccessibilityHealer.kt` — the exact mechanism behind the permission-drop complaint.
4. `nudge/NudgeEngine.kt` (guard list, then `post()`), then `MemeRenderer.kt` and `lib/core/services/nudge_bank_service.dart`.
5. `lib/core/services/screen_time_penalty_service.dart` → `LeaderboardService.applyScreenTimePenalty` → `isScreenTimePenalty` in `firestore.rules`.
6. `FgMethodCallHandler.kt` — the complete catalogue of what Dart can ask native to do.
7. `lib/initializer.dart` — startup order that ties it together.

---

**Next step:** switch to **Act Mode** to (a) create/push the `deduction` branch and (b) apply the fixes. The four highest-value edits, in order: `android/gradle.properties` (daemon/jetifier/caching), the `AccessibilityGrantObserver.evaluate()` misclassification, a meme-captioned offline Buddy bank + more `assets/memes/` templates + default-on onboarding, and aligning the penalty/streak day window plus adding the missing penalty test.