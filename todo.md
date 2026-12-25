# NLP-Digitox — task.md

Based on `main` @ `179b23c` (Merge PR #12, profilepic). I read the code for every
item below. Items I could not verify without a device or the live Firebase
project are marked **VERIFY**.

Priority order: **P0** accessibility can't be bypassed → **P1** real sentiment
analysis → **P2** adaptive meme notifications (they consume P1's output) →
**P3** carry-over checks (shared sessions, PDF report).

---

## 0. Read this first: "hardcode the permanent accessibility grant"

This cannot be done inside the APK. Android only lets the *user* (Settings) or a
privileged caller write `Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES`. No
constant, manifest flag or build config changes that. What *is* possible, in
increasing strength:

| Tier | What the parent does once | What the app can then do | Child can undo it by |
|---|---|---|---|
| Today | Toggles accessibility in Settings | Nothing. Posts a "please re-enable" notification (`KeepAliveHelper.notifyAccessibilityLostIfNeeded`) | Ignoring the notification, force-stopping the app |
| **A** | Runs `adb shell pm grant com.nlp.digitox android.permission.WRITE_SECURE_SETTINGS` once | Re-enables its own accessibility service the instant it's removed, no user action | Force-stop/clear data (grant survives, but process is dead until restarted), revoking the permission with ADB |
| **B** (recommended) | Provisions the app as **Device Owner** (`dpm set-device-owner` or QR provisioning on a fresh/reset device) | Everything in A, plus blocks force-stop/clear-data and uninstall, restricts which accessibility services can exist, locks down safe-mode/factory-reset/debugging | Factory reset is blocked by policy; removing the device owner needs the parent's action |

The existing `DeviceAdminReceiver` is plain Device Admin (`force-lock` policy
only). It does **not** protect against force-stop, which is what wipes the
accessibility grant (the repo's own `KeepAliveHelper` doc says so). Tier B is the
only real fix for a child who actively tries to evade; Tier A alone is a big
improvement for accidental/OEM loss.

Store-policy note: Google Play restricts both the Accessibility API and Device
Owner/DPC apps to specific declared use cases. Parental control is an allowed
Accessibility use, but needs the prominent-disclosure + declaration form. Device
Owner provisioning is realistically a sideloaded / managed-device path, not a
normal Play install. Decide the distribution model before building Tier B.

---

## 0.1 Scope update (final-year project: students + parents, Android only)

Both the student and the parent are users, so sentiment (§2) and meme
notifications (§3) run per role. Distribution is sideloaded/demo, not Play
Store, so Device Owner (Tier B) is realistic: use a spare phone or an emulator
with no Google account, provision with `dpm set-device-owner`, and document it
as "Managed mode" vs "Basic mode" in your report.

### How Digital Wellbeing / Family Link app timers survive being killed

They don't use accessibility. They are system components and call
`PackageManager.setDistractingPackageRestrictions` / package suspension, which
needs the signature-level `SUSPEND_APPS` permission. A normal app can't hold it.
The enforcement then lives **in the system**, so nothing of yours has to stay
alive for an already-suspended app to stay blocked.

The nearest legitimate third-party equivalent is **Device Owner +
`DevicePolicyManager.setPackagesSuspended()`** (API 24+, device/profile owner
only; some apps such as the launcher, dialer and installer cannot be
suspended). A suspended app cannot launch, its notifications are hidden, and the
system shows its own "app paused" dialog. This is the "best and up-to-date
method" for the **app-timer** part, and it's what I recommend you use.

| Requirement | Mechanism in Managed mode | Survives your app being killed? |
|---|---|---|
| App blocked after timer | `setPackagesSuspended(admin, [pkg], true)` when the limit is hit; unsuspend at midnight reset | Yes — suspension is stored by the system, fails closed if your app dies |
| Websites blocked | (a) `setGlobalPrivateDnsModeSpecifiedHost` (API 29+) pointing at a filtering DNS; (b) Chrome managed config `URLBlocklist` through `setApplicationRestrictions(admin, "com.android.chrome", …)` | Yes — both are system/browser policy. **VERIFY** each on your device |
| Reels/Shorts after timer | Cannot be suspended per feature. Either suspend the whole app at the limit, or keep the accessibility detector (self-healed by Tier A/B) for finer control | Suspend: yes. Accessibility detector: only as long as the service lives |
| App can't be force-stopped/uninstalled | `setUserControlDisabledPackages`, `setUninstallBlocked` (§1.3) | Yes |

Remaining job for your own code: *measuring* usage and deciding when a limit is
hit (UsageStats polling in `DigitoxTrackerService`). That still needs a running
process, but a kill now only delays the block, it can't undo one that was already
applied. In Basic mode (no Device Owner) none of the system-enforced rows are
available; you are back to accessibility + overlay + Tier A.

Tasks:
- [ ] `helpers/device/PackageSuspender.kt` wrapping `setPackagesSuspended`
  (check the returned array of packages that failed to suspend; surface them).
- [ ] Hook it into `RestrictionManager` where an app/group becomes restricted
  (the same five places used for the dynamic website blocklist) and into
  `resetCache()` for the midnight unsuspend.
- [ ] Self-heal for the unsuspend side: on every boot/keep-alive tick, compare
  the persisted restriction state with the actual suspended set so a missed
  midnight alarm can't leave an app blocked for days.
- [ ] Website blocking: choose DNS or Chrome-policy (or both), implement, and
  state in the report which browsers are covered.
- [ ] Provisioning screen + a clear "Basic vs Managed protection" indicator.

---

## 1. P0 — Accessibility must not drop, and must not be bypassable

### 1.1 Find out *why* it's lost every few minutes (do this before coding)

Two different causes need two different fixes, and the current code can't tell
them apart for you:

- **The grant is removed from settings** (force-stop by an OEM cleaner, or the
  user toggling it) → needs Tier A/B.
- **The service process is killed but the grant stays** → needs restart logic
  (`KeepAliveHelper` already tries this every 10 min, which is far too slow for
  "every few minutes").

Tasks:
- [ ] On the failing device, reproduce, then run immediately:
  ```
  adb shell settings get secure enabled_accessibility_services
  adb shell dumpsys accessibility | findstr /i "digitox"
  adb shell dumpsys activity exit-info com.nlp.digitox
  adb logcat -d | findstr /i "Digitox.KeepAlive Digitox.TrackerService ActivityManager.*digitox"
  ```
- [ ] Call the existing `PermissionsHelper.backgroundDiagnostics()` (already
  exposed over the method channel) and capture `enabled_services_raw`,
  `last_exit_reason`, `ignoring_battery_optimizations`. `USER_REQUESTED` /
  `SIGNALED` exit reasons = force-stop.
- [ ] Record the device make/OEM + Android version in the issue. Xiaomi, Oppo,
  Vivo, Realme and Samsung each have extra background-kill lists that the
  standard battery-optimization exemption doesn't cover.
- **Acceptance:** one line stating "grant removed" or "process killed", with the
  log evidence.

### 1.2 Tier A — self-healing re-enable (needs `WRITE_SECURE_SETTINGS`)

- [ ] Declare `<uses-permission android:name="android.permission.WRITE_SECURE_SETTINGS"
  tools:ignore="ProtectedPermissions"/>` in `AndroidManifest.xml` (only takes
  effect once granted via ADB/Device Owner).
- [ ] New `helpers/device/AccessibilitySelfHeal.kt`:
  ```kotlin
  object AccessibilitySelfHeal {
      private const val TAG = "Digitox.A11ySelfHeal"

      fun canSelfHeal(ctx: Context) =
          ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
              PackageManager.PERMISSION_GRANTED

      /** Idempotent. Returns true if our service is (now) in the enabled list. */
      fun ensureEnabled(ctx: Context): Boolean {
          if (!canSelfHeal(ctx)) return false
          val me = ComponentName(ctx, DigitoxAccessibilityService::class.java)
          val cr = ctx.contentResolver
          val current = Settings.Secure.getString(
              cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
          ).orEmpty()
          val parts = current.split(':').filter { it.isNotBlank() }
          val already = parts.any { ComponentName.unflattenFromString(it) == me }
          return runCatching {
              if (!already) {
                  Settings.Secure.putString(
                      cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                      (parts + me.flattenToString()).joinToString(":")
                  )
              }
              Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
              true
          }.onFailure { Log.w(TAG, "ensureEnabled failed", it) }.getOrDefault(false)
      }
  }
  ```
- [ ] **Instant** re-enable, not 10-minute polling: register a `ContentObserver`
  on `Settings.Secure.getUriFor(ENABLED_ACCESSIBILITY_SERVICES)` inside
  `DigitoxTrackerService` (foreground service, already `stopWithTask=false`).
  On change → `AccessibilitySelfHeal.ensureEnabled()` (debounce ~500 ms so you
  don't fight the OS mid-write).
- [ ] Also call `ensureEnabled()` from: `KeepAliveHelper.tick()`,
  `DeviceBootReceiver`, `onTaskRemoved()` restart path, and
  `MY_PACKAGE_REPLACED`.
- [ ] In `KeepAliveHelper.monitorAccessibilityService()`: when not permitted,
  try `ensureEnabled()` **first**; only fall back to
  `notifyAccessibilityLostIfNeeded()` if it returns false.
- [ ] Tighten the watchdog: lower `KEEP_ALIVE_INTERVAL_MS` is not the fix (Doze
  clamps it). The ContentObserver is the fix; keep the 10-min alarm as the
  safety net for the process-dead case.
- [ ] Onboarding screen for the parent: shows the exact `adb` command with the
  app's package name pre-filled, a "Check status" button (calls
  `canSelfHeal`), and a clear "Protection level: Basic / Self-healing /
  Device Owner" indicator.
- **Acceptance:** with the permission granted, turn accessibility off in
  Settings → it is back on within ~1 s, with no notification and no user input.

### 1.3 Tier B — Device Owner hardening (the real anti-bypass)

- [ ] Keep `receivers/DeviceAdminReceiver` (already declared; component is
  `com.nlp.digitox/.receivers.DeviceAdminReceiver`). Provisioning command:
  `adb shell dpm set-device-owner com.nlp.digitox/.receivers.DeviceAdminReceiver`
  — this fails if the device has user accounts added; do it on a fresh/factory
  reset device, or use QR-code provisioning. Document this for the parent.
- [ ] New `helpers/device/DeviceOwnerHardening.kt`, run from
  `DeviceAdminReceiver.onEnabled` and each boot:
  ```kotlin
  fun apply(ctx: Context) {
      val dpm = ctx.getSystemService(DevicePolicyManager::class.java)
      val admin = ComponentName(ctx, DeviceAdminReceiver::class.java)
      val pkg = ctx.packageName
      if (!dpm.isDeviceOwnerApp(pkg)) return

      dpm.setUninstallBlocked(admin, pkg, true)
      // Blocks Force stop + Clear data for our package (API 30+). This is the
      // call that stops the child from wiping the accessibility grant.
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
          dpm.setUserControlDisabledPackages(admin, listOf(pkg))
      // Only our accessibility service (plus system ones) can exist.
      dpm.setPermittedAccessibilityServices(admin, listOf(pkg))
      // Self-grant WRITE_SECURE_SETTINGS so Tier A needs no ADB step. VERIFY on
      // a test device: some Android versions only allow runtime permissions here.
      dpm.setPermissionGrantState(
          admin, pkg, Manifest.permission.WRITE_SECURE_SETTINGS,
          DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
      )
      dpm.addUserRestriction(admin, UserManager.DISALLOW_SAFE_BOOT)
      dpm.addUserRestriction(admin, UserManager.DISALLOW_FACTORY_RESET)
      dpm.addUserRestriction(admin, UserManager.DISALLOW_ADD_USER)
      // Add DISALLOW_DEBUGGING_FEATURES LAST, after provisioning is finished:
      // it also blocks the adb you used to set this up.
  }
  ```
- [ ] Parent-controlled release: an "Unprotect device" action (PIN-gated) that
  calls `clearDeviceOwnerApp()`. Without this a parent can't ever uninstall.
- **Acceptance (on a test device, one run each):** Force stop is greyed out;
  Uninstall is greyed out; enabling a different accessibility service is
  refused; reboot to safe mode is unavailable.

### 1.4 Close the settings-screen loophole (works at every tier)

- [ ] In `DigitoxAccessibilityService`, detect the Accessibility / App-info /
  Device-admin / Developer-options screens for our package (window class/title
  match from `com.android.settings`) and `performGlobalAction(GLOBAL_ACTION_BACK)`
  unless the parent PIN was entered in the last N minutes. Use the existing
  `ACTION_TAMPER_PROTECTION_CHANGED` flag so it's tied to tamper protection.
- [ ] Parent PIN/biometric gate, stored hashed (PBKDF2), required to: turn off
  tamper protection, change limits, release device owner.

### 1.5 Keep enforcing while accessibility is briefly down

Right now blocking of reels/websites stops entirely when the service is gone.

- [ ] Verify what `LaunchTrackingManager` (usage-stats polling, already used as
  the "manual tracking" fallback) can still enforce with accessibility off:
  app-level limits yes; in-app reels and browser URLs no.
- [ ] Add real domain filtering to `DigitoxVpnService`. It currently blocks whole
  **apps** (allow-listed into a no-op tunnel), it does not inspect DNS. A local
  DNS-sinkhole VPN would keep website blocking alive without accessibility.
  This is a sizeable task: scope it separately.
- [ ] Remote alert: when accessibility is lost for more than X minutes, write a
  flag to Firestore and notify the **parent's** device (FCM / existing n8n
  mail workflow), instead of only notifying the child's own phone.
- [ ] Heartbeat to Firestore every tick (`TrackingHealth.markHeartbeat` already
  exists locally) so the parent can see "last seen protected at …".

### 1.6 Remove the weak path

- [ ] Keep `pushAccessibilityLostNotification` only as the last-resort fallback
  for devices where neither Tier A nor B is set up, and label that state "Basic
  protection (can be bypassed)" in the UI so nobody assumes more than they have.

---

## 2. P1 — Real sentiment analysis

### Current state (from the code)
- `ai_sentiment_service.dart`: Groq `openai/gpt-oss-20b`, JSON-parsed output,
  fed by usage metrics + `SentimentMoodBridge` (manual mood check-ins) + chat
  themes extracted by keyword/topic frequency.
- `daily_sentiment_scoring_service.dart`: scores each day's **chat messages**
  from −1..+1 with the same model, stores a 30-day window in Firestore.
- Weak points: (a) a score exists only on days the user chatted, (b) one
  cloud LLM is the only classifier, no offline path, (c) there's no measured
  accuracy, so "real" is unproven, (d) behaviour signals (night usage,
  unlock spikes, doom-scrolling streaks) aren't part of the score.

### Tasks
- [ ] **Define "real" with a test.** Build a labelled evaluation set (a few
  hundred short messages, mixed English/Hinglish if that's your audience,
  labelled by two people) in `test/nlp/`. Report accuracy/macro-F1 and a
  confusion matrix for: current Groq path, the keyword fallback, and the new
  model. The repo already has an NLP evaluation report; extend that harness
  rather than starting over. Ship nothing as "real sentiment" without a number.
- [ ] **Add an on-device classifier** (small multilingual sentiment model via
  TFLite/ONNX, or a lexicon+negation model as a stopgap) so analysis works
  offline and without sending raw text to a server. LLM becomes the second
  opinion for ambiguous/low-confidence cases. Model choice is a decision to
  make with the eval set, not by assumption.
- [ ] **Fuse behavioural signals** into one `WellbeingScore` (chat sentiment +
  mood check-ins + late-night screen time + unlock frequency + goal
  adherence), with the weights documented in code and tuned on real data.
  `SentimentMoodBridge` already defines a usage > mood > chat priority; keep
  that as the starting point.
- [ ] **Score every day, not only chat days:** if there is no chat, derive the
  score from behaviour + mood and mark `confidence: low`.
- [ ] **Privacy:** explicit opt-in before any chat text leaves the device;
  send aggregates/redacted text to the LLM; delete-my-data path. This is more
  important if the user is a child.
- [ ] **Safety:** if sustained very-negative scores appear, show supportive
  resources and (for a child profile) a parent summary, not raw chats.
- **Acceptance:** eval harness runs in CI; on-device model meets an agreed
  macro-F1 threshold; airplane-mode analysis works.

---

## 3. P2 — Adaptive, meme-based notifications

There is no meme feature in the code today (searched `lib/` and `android/`).
Existing notification pieces: `notification_scheduler_service.dart` (scheduled
reminders), `productivity_notification_service.dart` (streak/points/incomplete),
native `NotificationHelper.kt` (limit/bedtime pushes).

### Design
1. **Signals** (all already available): per-app usage vs limit, time of day,
   unlocks, bedtime proximity, streak state, and the `WellbeingScore` from §2.
2. **Meme catalog** in Firestore `meme_catalog/{id}`:
   `{imageUrl, caption, tags[], tone: playful|firm|supportive, trigger:
   limit_80|limit_hit|late_night|streak_risk|streak_won|doomscroll, minSeverity,
   active}`. Images are cached locally on first fetch, never hot-linked at
   notification time.
3. **Selection engine** `meme_notification_engine.dart`: rules pick the trigger
   and tone (e.g. low wellbeing score → `supportive`, never `firm`); within a
   trigger, choose by a simple multi-armed bandit on past engagement.
4. **Delivery:** `BigPictureStyle` notification. Native
   `NotificationHelper.kt` must be able to show it too, because limit-hit
   events fire when the Flutter engine may be down.
5. **Fatigue + safety guards:** max N per day, quiet hours, respect DND, no
   notifications during an active focus session, cooldown per trigger.
6. **Feedback loop:** record `shown / tapped / dismissed / app_closed_within_60s`
   to Firestore; that is the bandit's reward signal.

### Tasks
- [ ] Add the catalog schema + `firestore.rules` read-only for signed-in users
  (writes admin-only) and extend `test/firestore_rules/`.
- [ ] Implement the engine as a pure Dart class with unit tests (inputs:
  signals; output: chosen meme + reason). Test the guards explicitly.
- [ ] Add BigPicture rendering in `notification_scheduler_service.dart` and a
  Kotlin twin in `NotificationHelper.kt` for native-triggered limit events.
- [ ] Engagement logging + a `meme_stats` rollup for tuning.
- [ ] **Content & licensing:** use memes you own or have licensed (or
  AI-generated originals). Do not scrape popular meme images, since copyright
  and takedown risk lands on the app. Add a moderation step; for child
  profiles keep the catalog PG and avoid body-shaming/guilt tones.
- [ ] Settings: toggle, frequency slider, tone preference, "mute for today".
- **Acceptance:** at 80% of a limit the user gets a meme matching their tone
  and state; no more than the daily cap; engagement events appear in Firestore.

---

## 4. P3 — Carry-over items from earlier chats (re-check on latest `main`)

`main` has moved a lot since I analysed these (shared sessions now use
lobby/code/state rules; the PDF is now a two-page layout with per-period
`enoughData` flags). I did **not** reproduce the old failures on this commit,
so treat them as unverified rather than fixed.

- [ ] **Shared session "Create does nothing":** on a device, create a session
  with name + description, capture `adb logcat | findstr /i "SessionService
  firebase_database"`. If you see `Permission denied`, the deployed RTDB rules
  don't match `database.rules.json` (the same deploy gap that broke the
  leaderboard, per `todo.md`). Run `firebase deploy --only database`, then
  `npm --prefix test/rules test`. If there's no error at all, check
  `createSessionProvider` state handling in `sessions_list_screen.dart`.
- [ ] **PDF report:** confirm page 1 = overall stats + top apps + usage graph and
  page 2 = weekly/monthly (empty-but-downloadable when data is thin) by
  downloading on a device; check `Save wellbeing report` actually opens the
  system save dialog on Android (the code uses `FilePicker.saveFile` with a
  `Printing.sharePdf` fallback).

---

## 3.1 Model-driven meme choice, per role (student and parent)

For the "NLP/model picks the meme" requirement, retrieve rather than generate:
- [ ] Embed every catalog caption/tag set once with a small sentence-embedding
  model (on-device or at upload time) and store the vectors.
- [ ] Build a short text description of the user's *current state* from §2
  (e.g. "student, stressed, 80% of Instagram limit used, 11 pm") and embed it.
- [ ] Rank memes by cosine similarity, filter by tone/role/safety rules, then let
  the bandit (§3 step 3) pick among the top few so it keeps learning.
- [ ] Role-aware tone: students get playful nudges; parents get summary-style
  messages about their child's trend. A parent never sees the student's raw
  chat text, only the score and trend.
- [ ] For the report: compare "random meme", "rule-based" and "embedding +
  bandit" on tap-through and on-time app closing. That is your measurable result.

---

## Open questions for you
1. Which phone (make/Android version) loses accessibility? That decides how
   much of §1.1 is OEM-specific.
2. Can you dedicate a spare phone or emulator for Managed mode (Device Owner)?
   If not, the project is limited to Basic mode plus Tier A.
3. Will the student's chat text be sent to a cloud LLM, or must sentiment stay
   fully on-device? That changes §2.