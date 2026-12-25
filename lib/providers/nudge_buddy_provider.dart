import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:nlp_digitox/core/services/daily_sentiment_scoring_service.dart';
import 'package:nlp_digitox/core/services/firebase_auth_service.dart';
import 'package:nlp_digitox/core/services/method_channel_service.dart';
import 'package:nlp_digitox/core/services/nudge_bank_service.dart';
import 'package:nlp_digitox/core/services/productivity_points_service.dart';
import 'package:nlp_digitox/features/mood/models.dart';
import 'package:nlp_digitox/features/mood/mood_service.dart';
import 'package:nlp_digitox/models/nudge_buddy_settings_model.dart';
import 'package:nlp_digitox/providers/privacy_provider.dart';
import 'package:nlp_digitox/providers/restrictions/wellbeing_provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

/// Digitox Buddy settings, persisted in `SharedPreferences`.
///
/// Kept out of drift deliberately: the settings card is the only reader, nothing
/// joins on these values, and a table would cost a schema migration for a
/// preference set that is still changing shape.
final nudgeBuddyProvider =
    StateNotifierProvider<NudgeBuddyNotifier, NudgeBuddySettings>(
  (ref) => NudgeBuddyNotifier(ref),
);

class NudgeBuddyNotifier extends StateNotifier<NudgeBuddySettings> {
  NudgeBuddyNotifier(this._ref) : super(const NudgeBuddySettings()) {
    _load();
  }

  final Ref _ref;

  static const _keyEnabled = 'nudgeBuddy.enabled';
  static const _keyRoastLevel = 'nudgeBuddy.roastLevel';
  static const _keyMaxPerDay = 'nudgeBuddy.maxPerDay';
  static const _keyMemes = 'nudgeBuddy.memes';
  static const _keyQuietStart = 'nudgeBuddy.quietStartMin';
  static const _keyQuietEnd = 'nudgeBuddy.quietEndMin';

  Future<void> _load() async {
    final prefs = await SharedPreferences.getInstance();
    state = NudgeBuddySettings(
      // Buddy is on out of the box (see NudgeBuddySettings.enabled); a stored
      // `false` is an explicit user choice and is respected.
      enabled: prefs.getBool(_keyEnabled) ?? true,
      roastLevel:
          prefs.getInt(_keyRoastLevel) ?? NudgeBuddySettings.roastGentle,
      // Always use the 20/day situation-based cap instead of legacy 4/6 limits.
      maxPerDay: NudgeBuddySettings.hardMaxPerDay,
      memes: prefs.getBool(_keyMemes) ?? true,
      quietStartMin: prefs.getInt(_keyQuietStart) ?? -1,
      quietEndMin: prefs.getInt(_keyQuietEnd) ?? -1,
    );

    // Push what is already stored, so the native engine never runs against
    // defaults after a reinstall-with-restore or a crash mid-write.
    await _persist(state, forceBank: false);
  }

  Future<void> setEnabled(bool enabled) =>
      _apply(state.copyWith(enabled: enabled), forceBank: enabled);

  /// Changing the roast level changes which tones may exist in the bank, so the
  /// bank is regenerated rather than merely reconfigured.
  Future<void> setRoastLevel(int level) =>
      _apply(state.copyWith(roastLevel: level), forceBank: true);

  Future<void> setMaxPerDay(int max) => _apply(
        state.copyWith(
          maxPerDay: max.clamp(0, NudgeBuddySettings.hardMaxPerDay),
        ),
        forceBank: false,
      );

  Future<void> setMemes(bool memes) =>
      _apply(state.copyWith(memes: memes), forceBank: false);

  Future<void> setQuietHours({int? startMin, int? endMin}) => _apply(
        state.copyWith(quietStartMin: startMin, quietEndMin: endMin),
        forceBank: false,
      );

  Future<void> clearQuietHours() =>
      _apply(state.copyWith(clearQuietHours: true), forceBank: false);

  /// Sends one nudge right now, for the card's test button.
  ///
  /// Returns false when a guard blocked it — most often because the daily goal
  /// is unset or notification permission was never granted.
  Future<bool> sendTestNudge() async {
    try {
      return await MethodChannelService.instance.sendTestNudge();
    } catch (error) {
      debugPrint('NudgeBuddyNotifier.sendTestNudge: $error');
      return false;
    }
  }

  Future<void> _apply(NudgeBuddySettings next, {required bool forceBank}) async {
    state = next;
    await _persist(next, forceBank: forceBank);
  }

  /// Writes the settings, pushes the native config, and (when needed) requests
  /// a fresh bank.
  ///
  /// Every failure is swallowed after a log: a toggle must never throw into the
  /// widget tree, and a failed refresh leaves the previous bank intact.
  Future<void> _persist(
    NudgeBuddySettings settings, {
    required bool forceBank,
  }) async {
    try {
      final prefs = await SharedPreferences.getInstance();
      await prefs.setBool(_keyEnabled, settings.enabled);
      await prefs.setInt(_keyRoastLevel, settings.roastLevel);
      await prefs.setInt(_keyMaxPerDay, settings.maxPerDay);
      await prefs.setBool(_keyMemes, settings.memes);
      await prefs.setInt(_keyQuietStart, settings.quietStartMin);
      await prefs.setInt(_keyQuietEnd, settings.quietEndMin);

      await NudgeBankService.instance.sync(
        await _buildInputs(settings),
        force: forceBank,
      );
    } catch (error) {
      debugPrint('NudgeBuddyNotifier._persist: $error');
    }
  }

  /// Assembles the signal set the generator is allowed to see.
  ///
  /// Note what is *not* here: no chat text, no package names, no identifiers.
  /// Mood is included only while the user has left mood tracking on, and the
  /// native engine enforces the same gate on the tone it may choose.
  Future<NudgeInputs> _buildInputs(NudgeBuddySettings settings) async {
    final wellbeing = _ref.read(wellBeingProvider);
    final privacy = _ref.read(privacyProvider);
    final moodAllowed = privacy.moodTrackingEnabled;

    double? moodScore;
    String? moodLabel;
    if (moodAllowed) {
      final latest = MoodService().latestMood;
      if (latest != null) {
        moodScore = latest.mood.sentimentScore;
        moodLabel = latest.mood.displayName;
      }
    }

    double? dailyScore;
    if (moodAllowed) {
      try {
        final uid = FirebaseAuthService.instance.userId;
        if (uid != null && uid.isNotEmpty) {
          dailyScore =
              await DailySentimentScoringService.instance.getLatestScore(uid);
        }
      } catch (error) {
        debugPrint('NudgeBuddyNotifier: daily score unavailable - $error');
      }
    }

    // Usage-derived sentiment is always available and is what makes the tone
    // follow the actual day. It is a reading of screen time, not of mood, so it
    // is collected regardless of the mood-tracking toggle.
    double? usageScore;
    try {
      usageScore = await MethodChannelService.instance.currentUsageSentiment();
    } catch (error) {
      debugPrint('NudgeBuddyNotifier: usage sentiment unavailable - $error');
    }

    int streakDays = 0;
    try {
      streakDays =
          await ProductivityPointsService.instance.getScreenTimeStreak();
    } catch (error) {
      debugPrint('NudgeBuddyNotifier: streak unavailable - $error');
    }

    return NudgeInputs(
      goalSec: wellbeing.dailyScreenTimeGoalSec,
      roastLevel: settings.roastLevel,
      maxPerDay: settings.maxPerDay,
      quietStartMin: settings.quietStartMin,
      quietEndMin: settings.quietEndMin,
      enabled: settings.enabled,
      memes: settings.memes,
      moodAllowed: moodAllowed,
      dailyScore: dailyScore,
      moodScore: moodScore,
      usageScore: usageScore,
      moodLabel: moodLabel,
      streakDays: streakDays,
    );
  }
}
