// Copyright (c) 2026 NLP digitox

import 'package:flutter_local_notifications/flutter_local_notifications.dart';

/// The Dart half of the notification-channel registry.
///
/// Android 8+ decides a notification's sound from its **channel**, not from
/// the per-notification `playSound`/`sound` fields — and a channel's settings
/// are frozen the first time it is created. That combination is why the app's
/// own reminder sound (`res/raw/schedule_reminder_sound.wav`) only ever played
/// for the daily schedules: every other channel was created implicitly by the
/// plugin with no sound, and because the ids never changed, fixing the code
/// could never reach a device that had already created them.
///
/// Two invariants follow, and both are load-bearing:
///
///  1. Every channel this app posts on is created **explicitly**, here, with
///     the sound attached.
///  2. Every id carries [schema]. Bump [schema] when the sound / importance /
///     vibration of any channel changes, and existing installs get fresh
///     channels instead of inheriting the old, wrong ones.
///
/// The Kotlin side mirrors this in `NotificationChannels.kt`
/// (`SCHEMA`, `CRITICAL`, `SERVICE`, …). Bump the two together.
abstract final class NotifChannels {
  /// Channel-identity version. Must match `NotificationChannels.SCHEMA`.
  static const int schema = 5;

  /// Daily scheduled reminders (user-created, one per schedule).
  static const String scheduled = 'digitox.scheduled.v$schema';

  /// Habits / tasks / streaks / points.
  static const String productivity = 'digitox.productivity.v$schema';

  /// "Your shared focus run has ended."
  static const String sessionEnd = 'digitox.session_end.v$schema';

  /// Heads-up before a scheduled group session.
  static const String groupReminder = 'digitox.group_reminder.v$schema';

  /// The app's own sound, by **raw resource name** (no extension).
  ///
  /// Android resolves this against `res/raw`; the release shrinker cannot see
  /// a string reference, so `res/raw/keep.xml` pins the file. The Kotlin side
  /// also references it as `R.raw.schedule_reminder_sound`.
  static const RawResourceAndroidNotificationSound sound =
      RawResourceAndroidNotificationSound('schedule_reminder_sound');

  /// File name for the iOS bundle copy (iOS resolves by filename *with* the
  /// extension, unlike Android's raw resources).
  static const String iosSoundFile = 'schedule_reminder_sound.wav';

  /// Every channel this app owns, with the sound already attached.
  ///
  /// Returned as a list (rather than created here) so the two services that
  /// own a plugin instance — [NotificationSchedulerService] and
  /// [ProductivityNotificationService] — can each register them through their
  /// own instance, which is what `createNotificationChannel` requires.
  static List<AndroidNotificationChannel> all() => const [
        AndroidNotificationChannel(
          scheduled,
          'Scheduled Reminders',
          description: 'Daily reminders you scheduled yourself.',
          importance: Importance.high,
          playSound: true,
          sound: sound,
          enableVibration: true,
        ),
        AndroidNotificationChannel(
          productivity,
          'Productivity Reminders',
          description: 'Habits, tasks, streaks and points.',
          importance: Importance.high,
          playSound: true,
          sound: sound,
          enableVibration: true,
        ),
        AndroidNotificationChannel(
          sessionEnd,
          'Session Finished',
          description: 'Tells you when a shared focus run has ended.',
          importance: Importance.high,
          playSound: true,
          sound: sound,
          enableVibration: true,
        ),
        AndroidNotificationChannel(
          groupReminder,
          'Group Session Reminders',
          description: 'Heads-up before a scheduled group focus session.',
          importance: Importance.high,
          playSound: true,
          sound: sound,
          enableVibration: true,
        ),
      ];

  /// Creates every channel on [plugin], replacing any existing entry with the
  /// same id.
  ///
  /// Safe and cheap to call on every start: `createNotificationChannel` on an
  /// existing id only updates the name/description, and the ids carry [schema]
  /// precisely because the sound itself cannot be updated.
  static Future<void> ensureOn(
    AndroidFlutterLocalNotificationsPlugin plugin,
  ) async {
    for (final channel in all()) {
      await plugin.createNotificationChannel(channel);
    }
  }
}
