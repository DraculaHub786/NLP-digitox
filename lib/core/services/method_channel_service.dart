import 'dart:async';
import 'dart:convert';

import 'package:drift/drift.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/services.dart';
import 'package:nlp_digitox/config/api_keys.dart';
import 'package:nlp_digitox/core/database/app_database.dart';
import 'package:nlp_digitox/models/usage_model.dart';
import 'package:nlp_digitox/models/app_info.dart';
import 'package:nlp_digitox/models/device_info_model.dart';

/// This class handles the Flutter method channel and is responsible for invoking native Android Java code.
///
/// It provides methods for communication between the Flutter and native Android parts of the application.
class MethodChannelService {
  /// Singleton instance of the MethodChannelService.
  static final MethodChannelService instance = MethodChannelService._();

  /// Private constructor for enforcing the singleton pattern.
  MethodChannelService._();

  /// The method channel object used for communication.
  final MethodChannel _methodChannel = const MethodChannel(
    'com.nlp.digitox.methodchannel.fg',
  );

  /// Flag indicating if the app is restarted by itself (after importing database).
  bool get isSelfRestart => _isSelfRestart;
  bool _isSelfRestart = false;

  /// [DeviceInfoModel] containing information about this device on which app is running
  DeviceInfoModel get deviceInfo => _deviceInfo;
  late DeviceInfoModel _deviceInfo;

  /// Initializes the method channel by setting a handler for incoming method calls from the native side.
  Future<void> init() async {
    _methodChannel.setMethodCallHandler(
      (call) async {
        if (call.method == "updateSelfStartStatus") {
          _isSelfRestart = call.arguments as bool? ?? false;
        }
      },
    );

    /// Load information about the device
    _deviceInfo = await MethodChannelService.instance.getDeviceInfo();

    /// Seed client-safe keys from Android BuildConfig (which reads root `.env`
    /// at build time) so plain `flutter run` works with zero extra flags.
    await loadClientConfig();
  }

  /// Fetches client-safe BuildConfig keys from native (best-effort).
  Future<void> loadClientConfig() async {
    try {
      final raw = await _methodChannel
          .invokeMapMethod<String, String>('getClientConfig');
      if (raw != null && raw.isNotEmpty) {
        ApiKeys.setNativeDefaults(raw);
      }
    } catch (e) {
      debugPrint('MethodChannelService.loadClientConfig skipped: $e');
    }
  }

  // ===========================================================================================
  // ==================================== SETUP ================================================
  // ===========================================================================================

  /// Update locale on the native side
  Future<bool> updateLocale({required String languageCode}) async =>
      await _methodChannel.invokeMethod('updateLocale', languageCode);

  /// Update excluded apps for widget purpose
  Future<bool> updateExcludedApps(List<String> excludedApps) async =>
      await _methodChannel.invokeMethod(
        'updateExcludedApps',
        jsonEncode(excludedApps),
      );

  /// Gets the map of device info and create and returns [DeviceInfoModel] .
  Future<DeviceInfoModel> getDeviceInfo() async => DeviceInfoModel.fromMap(
      await _methodChannel.invokeMapMethod('getDeviceInfo') ?? {});

  /// Gets the launch counts of apps mapped to their package name.
  Future<Map<String, int>> getAppsLaunchCount() async =>
      await _methodChannel.invokeMapMethod<String, int>('getAppsLaunchCount') ??
      {};

  /// Gets the total short screen time for the device in milliseconds.
  ///
  /// This method retrieves the total screen time spent on short-form video apps
  /// and converts it to seconds before returning the value.
  Future<int> getShortsScreenTimeSec() async {
    int time = await _methodChannel.invokeMethod('getShortsScreenTimeMs');
    return time ~/ 1000;
  }

  /// Gets the number of times the device has been unlocked today.
  Future<int> getDeviceUnlockCount() async {
    final count = await _methodChannel.invokeMethod('getDeviceUnlockCount');
    return (count as int?) ?? 0;
  }

  /// Gets all the stored native crash logs and clears them afterward.
  Future<List<CrashLogsTableCompanion>> getNativeCrashLogs() async {
    List<CrashLogsTableCompanion> crashLogs = [];

    try {
      String jsonString =
          await _methodChannel.invokeMethod('getNativeCrashLogs');

      List<dynamic> logMapsList = jsonDecode(jsonString);

      for (var item in logMapsList) {
        if (item is Map) {
          final logMap = Map<String, dynamic>.from(item);
          final log = CrashLogsTableCompanion(
            appVersion: Value(logMap['appVersion'] as String),
            timeStamp: Value(
              DateTime.fromMillisecondsSinceEpoch(logMap['timeStamp'] as int),
            ),
            error: Value((logMap['error'] as String).trim()),
            stackTrace: Value((logMap['stackTrace'] as String).trim()),
          );

          crashLogs.add(log);
        }
      }
    } catch (e) {
      debugPrint("MethodChannelService.getNativeCrashLogs() Error: $e");
    }

    return crashLogs;
  }

  /// Clears all the crash logs on the native side.
  Future<bool> clearNativeCrashLogs() async =>
      await _methodChannel.invokeMethod('clearNativeCrashLogs');

  /// Retrieves a list of all launchable apps installed on the user's device.
  Future<List<AppInfo>> fetchDeviceAppsInfo() async {
    try {
      List<Map> result =
          await _methodChannel.invokeListMethod<Map>('getDeviceAppsInfo') ?? [];
      return result.map((e) => AppInfo.fromMap(e)).toList();
    } catch (e) {
      debugPrint("MethodChannelService.fetchDeviceAppsInfo() Error: $e");
    }
    return [];
  }

  /// Loads Map of [String] package name and the respective [UsageModel] for the given interval
  ///
  /// The result map contains one [UsageModel] per app
  Future<Map<String, UsageModel>> fetchAppsUsageForInterval({
    required DateTime start,
    required DateTime end,
  }) async {
    Map<String, UsageModel> usagesMap = {};
    try {
      List<Map> results = await _methodChannel
              .invokeListMethod<Map>('getAppsUsageForInterval', {
            "startDateTime": start.millisecondsSinceEpoch,
            "endDateTime": end.millisecondsSinceEpoch,
          }) ??
          [];

      for (var map in results) {
        usagesMap[map["packageName"] as String] = UsageModel.fromMap(map);
      }
    } catch (e) {
      debugPrint("MethodChannelService.fetchAppsUsageForInterval() Error: $e");
    }
    return usagesMap;
  }

  // ===========================================================================================
  // ==================================== SERVICES =============================================
  // ===========================================================================================

  /// Safe method to update app restrictions list in the TRACKER service.
  ///
  /// This method push the updated list to the service if it is already running
  /// otherwise only start service if list is not empty
  Future<void> updateAppRestrictions(
    List<AppRestriction> appRestrictions,
  ) async =>
      _methodChannel.invokeMethod(
        'updateAppRestrictions',
        jsonEncode(appRestrictions),
      );

  /// Safe method to update restriction groups list in the TRACKER service.
  ///
  /// This method push the updated list to the service if it is already running
  /// otherwise only start service if list is not empty
  Future<void> updateRestrictionsGroups(
    List<RestrictionGroup> restrictionGroups,
  ) async =>
      _methodChannel.invokeMethod(
        'updateRestrictionsGroups',
        jsonEncode(restrictionGroups),
      );

  /// Safe method to update internet blocked apps in the VPN service.
  ///
  /// This method push the updated list to the service if it is already running
  /// otherwise only start service if list is not empty
  Future<void> updateInternetBlockedApps(List<String> blockedApps) async =>
      _methodChannel.invokeMethod(
        'updateInternetBlockedApps',
        jsonEncode(blockedApps),
      );

  /// Safe method to update settings in Notification Listener service if provided.
  /// Also Updates the notification batching schedule if provided.
  ///
  /// This method push the updated settings to the service if it is already running
  /// otherwise try to bind to service if needed
  Future<void> updateNotificationSettings(
    NotificationSettings settings,
  ) async =>
      _methodChannel.invokeMethod(
        'updateNotificationSettings',
        jsonEncode(settings),
      );

  /// Updates the well-being settings for the foreground service.
  ///
  /// This method takes a [Wellbeing] object and sends it to the native side
  Future<void> updateWellBeingSettings(Wellbeing wellBeingSettings) async =>
      _methodChannel.invokeMethod(
        'updateWellBeingSettings',
        jsonEncode(
          {
            "allowedShortsTimeSec": wellBeingSettings.allowedShortsTimeSec,
            "dailyScreenTimeGoalSec": wellBeingSettings.dailyScreenTimeGoalSec,
            "blockNsfwSites": wellBeingSettings.blockNsfwSites,
            "blockedFeatures":
                wellBeingSettings.blockedFeatures.map((e) => e.name).toList(),
            "blockedWebsites": wellBeingSettings.blockedWebsites,
            "nsfwWebsites": wellBeingSettings.nsfwWebsites,
          },
        ),
      );

  /// Updates the bedtime schedule.
  ///
  /// This method takes a [BedtimeSchedule] object and sends it to the native side
  Future<bool> updateBedtimeSchedule(BedtimeSchedule bedtimeSettings) async =>
      await _methodChannel.invokeMethod(
        'updateBedtimeSchedule',
        jsonEncode(bedtimeSettings),
      );

  /// Uses an emergency pass and pause the tracking service.
  ///
  /// This method sends a request to the native side to use an emergency pass.
  Future<bool> activeEmergencyPause() async =>
      await _methodChannel.invokeMethod('activeEmergencyPause');

  /// Start new focus session or only updates the list of distracting apps if already running.
  ///
  /// This method sends a request to the native side to start focus session.
  Future<void> updateFocusSession({
    required FocusSession session,
    required FocusProfile profile,
  }) async =>
      await _methodChannel.invokeMethod(
        'updateFocusSession',
        jsonEncode({
          'startTimeMsEpoch': session.startDateTime.millisecondsSinceEpoch,
          'durationSeconds': session.durationSecs,
          'toggleDnd': profile.shouldStartDnd,
          'distractingApps': profile.distractingApps,
        }),
      );

  /// Giveup or Finish running focus session with success or failure.
  ///
  /// This method sends a request to the native side to stop already running focus session.
  Future<bool> giveUpOrFinishFocusSession({
    required bool isTheSessionSuccessful,
  }) async =>
      await _methodChannel.invokeMethod(
        'giveUpOrFinishFocusSession',
        isTheSessionSuccessful,
      );

  // ===========================================================================================
  // ==================================== PERMISSIONS ==========================================
  // ===========================================================================================
  /// Checks if the accessibility permission is granted and optionally asks for it.
  ///
  /// This method returns `true` if the permission is granted Otherwise, it returns `false`.
  Future<bool> getAndAskAccessibilityPermission(
          {bool askPermissionToo = false}) async =>
      await _methodChannel.invokeMethod(
        'getAndAskAccessibilityPermission',
        askPermissionToo,
      );

  /// Checks if the usage access permission is granted and optionally asks for it.
  ///
  /// Returns `true` if the permission is granted Otherwise, returns `false`.
  Future<bool> getAndAskUsageAccessPermission(
          {bool askPermissionToo = false}) async =>
      await _methodChannel.invokeMethod(
        'getAndAskUsageAccessPermission',
        askPermissionToo,
      );

  /// Checks if the display overlay permission is granted and optionally asks for it.
  ///
  /// Returns `true` if the permission is granted Otherwise, returns `false`.
  Future<bool> getAndAskDisplayOverlayPermission(
          {bool askPermissionToo = false}) async =>
      await _methodChannel.invokeMethod(
        'getAndAskDisplayOverlayPermission',
        askPermissionToo,
      );

  /// Checks if the set exact alarm permission is granted and optionally asks for it.
  ///
  /// Returns `true` if the permission is granted Otherwise, returns `false`.
  Future<bool> getAndAskExactAlarmPermission(
          {bool askPermissionToo = false}) async =>
      await _methodChannel.invokeMethod(
        'getAndAskExactAlarmPermission',
        askPermissionToo,
      );

  /// Checks if the VPN permission is granted and optionally asks for it.
  ///
  /// This method returns `true` if the permission is granted Otherwise, it returns `false`.
  Future<bool> getAndAskVpnPermission({bool askPermissionToo = false}) async =>
      await _methodChannel.invokeMethod(
        'getAndAskVpnPermission',
        askPermissionToo,
      );

  /// Checks if the ignore battery optimization permission is granted and optionally asks for it.
  ///
  /// Returns `true` if the permission is granted Otherwise, returns `false`.
  Future<bool> getAndAskIgnoreBatteryOptimizationPermission(
          {bool askPermissionToo = false}) async =>
      await _methodChannel.invokeMethod(
        'getAndAskIgnoreBatteryOptimizationPermission',
        askPermissionToo,
      );

  /// Checks if the notification permission is granted and optionally asks for it.
  ///
  /// This method returns `true` if the permission is granted Otherwise, it returns `false`.
  Future<bool> getAndAskNotificationPermission(
          {bool askPermissionToo = false}) async =>
      await _methodChannel.invokeMethod(
        'getAndAskNotificationPermission',
        askPermissionToo,
      );

  /// Checks if the Do Not Disturb (DND) permission is granted and optionally asks for it.
  ///
  /// Returns `true` if the permission is granted Otherwise, returns `false`.
  Future<bool> getAndAskDndPermission({bool askPermissionToo = false}) async =>
      await _methodChannel.invokeMethod(
        'getAndAskDndPermission',
        askPermissionToo,
      );

  /// Checks if the Notification Access permission is granted and optionally asks for it.
  ///
  /// Returns `true` if the permission is granted Otherwise, returns `false`.
  Future<bool> getAndAskNotificationAccessPermission(
          {bool askPermissionToo = false}) async =>
      await _methodChannel.invokeMethod(
        'getAndAskNotificationAccessPermission',
        askPermissionToo,
      );

  /// Whether tamper protection is switched on.
  ///
  /// There is no OS permission behind this any more — the role of Device Admin
  /// was replaced by a preference plus an accessibility screen guard, because
  /// holding the admin role made banking apps flag the device as risky. The
  /// toggle still means the same thing to the user.
  Future<bool> isTamperProtectionEnabled() async =>
      await _methodChannel.invokeMethod('isTamperProtectionEnabled') ?? false;

  /// Turns tamper protection on or off.
  ///
  /// When [enabled] is true the accessibility service starts guarding the
  /// app-info, accessibility-detail and uninstall screens; the caller is
  /// responsible for having checked that accessibility is actually granted
  /// first, since the guard lives inside that service.
  Future<void> setTamperProtection(bool enabled) async =>
      await _methodChannel.invokeMethod('setTamperProtection', enabled);

  // ===========================================================================================
  // ========================== ACCESSIBILITY SERVICE STATUS ===================================
  // ===========================================================================================

  /// Checks whether the accessibility service *process* is currently running/alive.
  /// Unlike [getAndAskAccessibilityPermission], this returns runtime liveness:
  /// `true` = service process is active, `false` = killed by OEM.
  Future<bool> isAccessibilityServiceActive() async =>
      await _methodChannel.invokeMethod('isAccessibilityServiceActive') ?? false;

  /// Raw diagnostic snapshot of the background-tracking inputs: the OS
  /// accessibility-services string beside the component name we expect, the
  /// battery/exact-alarm state, and how the process last ended.
  ///
  /// Used to answer "why did the permission page come back" on a real device —
  /// it reports the unprocessed strings so a matcher bug can be told apart from
  /// Android having genuinely cleared the grant.
  Future<Map<String, dynamic>> getBackgroundDiagnostics() async {
    final result = await _methodChannel
        .invokeMapMethod<String, dynamic>('getBackgroundDiagnostics');
    return result ?? const {};
  }

  /// The recorded background-tracking gaps as a JSON array string, newest
  /// first. Each entry is `{"from": <ms>, "to": <ms>, "durationMs": <ms>}`.
  ///
  /// Used to qualify Accessibility-based metrics with "tracking was off for
  /// 2 h 31 m today" rather than silently under-reporting. Usage totals are
  /// unaffected — they come from `UsageStatsManager`, which Android keeps.
  Future<String> getTrackingGapsJson() async =>
      await _methodChannel.invokeMethod('getTrackingGaps') ?? '[]';

  /// Epoch millis of the most recent keep-alive heartbeat, or 0 if none yet.
  Future<int> getLastHeartbeatAt() async =>
      await _methodChannel.invokeMethod('getLastHeartbeatAt') ?? 0;

  /// One snapshot of the switches that decide whether Android keeps this app
  /// alive: battery-optimisation exemption, background restriction, standby
  /// bucket, exact alarms, the optional self-heal grant and OEM screen support.
  ///
  /// A missing key (or a `null` value) means the platform could not answer —
  /// render that as "unknown", never as "off".
  Future<Map<String, dynamic>> getBackgroundHealth() async {
    final result = await _methodChannel
        .invokeMapMethod<String, dynamic>('getBackgroundHealth');
    return result ?? const {};
  }

  /// Attempts to restore the accessibility grant immediately.
  ///
  /// Only succeeds when the one-time `WRITE_SECURE_SETTINGS` grant is present;
  /// returns false otherwise, in which case the user must re-enable it by hand.
  Future<bool> healAccessibilityGrant() async =>
      await _methodChannel.invokeMethod('healAccessibilityGrant') ?? false;

  /// Whether this app is actively provisioned as the device's Device Owner
  /// (Managed Mode).
  Future<bool> isDeviceOwner() async =>
      await _methodChannel.invokeMethod('isDeviceOwner') ?? false;

  /// Re-applies Managed Mode OS hardening (uninstall block, force-stop block,
  /// permitted accessibility services, safe-boot/reset/add-user restrictions).
  /// Safe no-op returning false when not Device Owner.
  Future<bool> applyDeviceOwnerHardening({bool lockDebugging = false}) async =>
      await _methodChannel.invokeMethod('applyDeviceOwnerHardening', {
        'lockDebugging': lockDebugging,
      }) ??
      false;

  /// Releases all Managed Mode restrictions, unsuspends apps suspended by
  /// Digitox, and relinquishes Device Owner ownership.
  Future<bool> releaseDeviceOwner() async =>
      await _methodChannel.invokeMethod('releaseDeviceOwner') ?? false;

  /// Sets system-wide Private DNS host filtering (API 29+) in Managed Mode.
  /// Pass null/empty to revert to default opportunistic DNS.
  Future<bool> setPrivateDnsFilter(String? host) async =>
      await _methodChannel.invokeMethod('setPrivateDnsFilter', {'host': host}) ??
      false;

  /// Opens the OEM-specific "background / auto-start" settings screen when the
  /// manufacturer has one. Returns false when there is nothing OEM-specific to
  /// open, so the caller can fall back to the app's own settings page.
  Future<bool> openOemBackgroundSettings() async =>
      await _methodChannel.invokeMethod('openOemBackgroundSettings') ?? false;

  /// Checks whether the accessibility service is in the "paused" state — i.e.
  /// permission is granted but the service process was found dead on the last
  /// keep-alive heartbeat. Flutter UI uses this to show a lightweight reconnect
  /// nudge instead of a full re-permission prompt.
  Future<bool> isAccessibilityServicePaused() async =>
      await _methodChannel.invokeMethod('isAccessibilityServicePaused') ?? false;

  /// Clears the "paused" flag on the native side (called when user taps "resume"
  /// or the service is confirmed active again).
  Future<void> clearAccessibilityServicePausedFlag() async =>
      await _methodChannel.invokeMethod('clearAccessibilityServicePausedFlag');

  // ===========================================================================================
  // ============================== EXTERNAL ACTIVITIES ========================================
  // ===========================================================================================

  /// Opens the device's Do Not Disturb (DND) settings.
  Future<bool> openDeviceDndSettings() async =>
      await _methodChannel.invokeMethod('openDeviceDndSettings');

  /// Opens the device specific settings to whitelist the app.
  Future<bool> openAutoStartSettings() async =>
      await _methodChannel.invokeMethod('openAutoStartSettings');

  /// Opens an app with the specified package name.
  Future<bool> openAppWithPackage(String appPackage) async =>
      await _methodChannel.invokeMethod('openAppWithPackage', appPackage);

  /// Opens an app with notification thread.
  Future<bool> openAppWithNotificationThread(Notification notification) async =>
      await _methodChannel.invokeMethod(
        'openAppWithNotificationThread',
        jsonEncode(notification),
      );

  /// Opens the app settings for the specified app package.
  Future<bool> openAppSettingsForPackage(String appPackage) async =>
      await _methodChannel.invokeMethod(
        'openAppSettingsForPackage',
        appPackage,
      );

  // ===========================================================================================
  // ==================================== UTILS ================================================
  // ===========================================================================================

  /// Pop animates and close the app
  Future<bool> restartApp() async =>
      await _methodChannel.invokeMethod('restartApp');

  /// Parses the host name from a given URL string.
  ///
  /// This method sends the URL to the native side and retrieves the parsed host name.
  Future<String> parseHostFromUrl(String url) async =>
      await _methodChannel.invokeMethod('parseHostFromUrl', url);

  /// Launches a specified URL in the user's preferred web browser.
  ///
  /// This method takes the URL string and sends it to the native side for launching in the browser.
  Future<bool> launchUrl(String siteUrl) async =>
      await _methodChannel.invokeMethod('launchUrl', siteUrl);

  /// Prompts the user to add Quick Focus Tile to the status bar
  Future<bool> promptForQuickTile() async =>
      await _methodChannel.invokeMethod('promptForQuickTile');

  // ===========================================================================================
  // ============================== DIGITOX BUDDY (nudges) =====================================
  // ===========================================================================================
  //
  // The LLM writes a bank of lines ahead of time, here in Dart, while the app is
  // open. The native engine fires them later from the tracker process with no
  // Flutter engine attached — which is why nothing on this surface generates a
  // message: delivery must never need the network.

  /// Stores a generated bank. Shape: `{"items":[{"id","trigger","tone",...}]}`.
  Future<void> saveNudgeBank(String jsonBank) async =>
      _methodChannel.invokeMethod('saveNudgeBank', jsonBank);

  /// Stores the delivery settings the native engine needs: goal, roast level,
  /// quiet hours, daily cap, memes and the current mood score.
  Future<void> saveNudgeConfig(String jsonConfig) async =>
      _methodChannel.invokeMethod('saveNudgeConfig', jsonConfig);

  /// Age of the stored bank in milliseconds, or a negative value when none has
  /// ever been generated. Used to decide whether a refresh is due.
  Future<int> nudgeBankAgeMs() async =>
      await _methodChannel.invokeMethod('nudgeBankAgeMs') ?? -1;

  /// Filenames of meme images actually bundled, so a prompt can only offer real
  /// templates. Empty when the build ships no art.
  Future<List<String>> getMemeTemplates() async =>
      await _methodChannel.invokeListMethod<String>('getMemeTemplates') ?? const [];

  /// Fires one nudge immediately, for the settings screen's test button.
  /// Returns false when a guard (quiet hours, cap, DND, no goal) blocked it.
  Future<bool> sendTestNudge() async =>
      await _methodChannel.invokeMethod('sendTestNudge') ?? false;

  /// Per-tone `{"liked": n, "dismissed": n}` tallies, used to steer the next prompt.
  Future<String> getNudgeReactions() async =>
      await _methodChannel.invokeMethod('getNudgeReactions') ?? '{}';

  /// Fires a nudge for an achievement the app just recorded.
  ///
  /// [triggerWire] is the `NudgeTrigger.wire` value (`POINTS_EARNED`,
  /// `STREAK_MILESTONE`, `STREAK_AT_RISK`). Returns true when a notification
  /// was actually posted — false means a guard blocked it (cap, quiet hours,
  /// DND, Buddy switched off), which is a normal outcome, not an error.
  Future<bool> fireNudgeEvent({
    required String triggerWire,
    int points = 0,
    int streakDays = 0,
  }) async =>
      await _methodChannel.invokeMethod('fireNudgeEvent', {
        'trigger': triggerWire,
        'points': points,
        'streakDays': streakDays,
      }) ??
      false;

  /// Sentiment in `[-1, 1]` derived **only from screen usage**, or null when it
  /// cannot be derived (no goal, or no usage access).
  ///
  /// Usage-only on purpose: [NudgeInputs.sentiment] applies the same 60/40
  /// usage/mood blend the engine uses, so a blended value here would be blended
  /// twice and quietly over-weight mood. One formula, applied once.
  Future<double?> currentUsageSentiment() async =>
      await _methodChannel.invokeMethod<double>('currentUsageSentiment');
}
