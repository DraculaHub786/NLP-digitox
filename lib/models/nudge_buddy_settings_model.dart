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
    this.enabled = false,
    this.roastLevel = roastGentle,
    this.maxPerDay = defaultMaxPerDay,
    this.memes = true,
    this.quietStartMin = -1,
    this.quietEndMin = -1,
  });

  /// Off by default. A companion that starts talking to you uninvited is not a
  /// companion — the user turns this on.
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

  static const int defaultMaxPerDay = 4;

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
