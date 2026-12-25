import 'package:flutter/foundation.dart';

/// The user-facing settings for Digitox Buddy.
///
/// Stored in `SharedPreferences` rather than the drift database on purpose: this
/// is a small, self-contained preference set that the settings card reads and
/// writes directly, and adding a table would mean a schema migration for a
/// feature that is still finding its shape. If it grows server-synced fields it
/// should move to drift with them.
@immutable
class NudgeBuddySettings {
  const NudgeBuddySettings({
    this.enabled = true,
    this.roastLevel = roastGentle,
    this.maxPerDay = defaultMaxPerDay,
    this.memes = true,
    this.quietStartMin = -1,
    this.quietEndMin = -1,
  });

  /// On by default.
  ///
  /// It used to default to off, on the theory that an uninvited companion is
  /// not a companion. In practice that meant the funny/encouraging reminders
  /// (and their memes) were never seen at all unless the user went looking
  /// through Settings. Buddy is now part of the app out of the box; the
  /// master switch below still turns it off, and quiet hours / the daily cap
  /// keep it from becoming noise.
  final bool enabled;

  /// 0 off, 1 gentle, 2 playful, 3 savage. Mirrors the native constants.
  final int roastLevel;

  final int maxPerDay;

  final bool memes;

  /// Quiet hours in minutes past midnight, or `-1` when unset.
  final int quietStartMin;
  final int quietEndMin;

  static const int roastOff = 0;
  static const int roastGentle = 1;
  static const int roastPlayful = 2;
  static const int roastSavage = 3;

  /// Situation-based nudges run automatically with a hard safety cap of 20/day.
  static const int defaultMaxPerDay = 20;
  static const int hardMaxPerDay = 20;

  bool get hasQuietHours => quietStartMin >= 0 && quietEndMin >= 0;

  /// `8:30` style label for a minutes-past-midnight value.
  static String formatMinuteOfDay(int minutes) {
    final hour = (minutes ~/ 60) % 24;
    final minute = minutes % 60;
    return '${hour.toString().padLeft(2, '0')}:${minute.toString().padLeft(2, '0')}';
  }

  NudgeBuddySettings copyWith({
    bool? enabled,
    int? roastLevel,
    int? maxPerDay,
    bool? memes,
    int? quietStartMin,
    int? quietEndMin,
    bool clearQuietHours = false,
  }) =>
      NudgeBuddySettings(
        enabled: enabled ?? this.enabled,
        roastLevel: roastLevel ?? this.roastLevel,
        maxPerDay: maxPerDay ?? this.maxPerDay,
        memes: memes ?? this.memes,
        quietStartMin: clearQuietHours ? -1 : (quietStartMin ?? this.quietStartMin),
        quietEndMin: clearQuietHours ? -1 : (quietEndMin ?? this.quietEndMin),
      );
}
