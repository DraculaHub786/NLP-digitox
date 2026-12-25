import 'package:flutter/foundation.dart';
import 'package:nlp_digitox/core/services/method_channel_service.dart';
import 'package:nlp_digitox/core/services/nudge_bank_service.dart';
import 'package:nlp_digitox/core/services/productivity_notification_service.dart';

/// Routes achievement moments through Digitox Buddy, with the old fixed-copy
/// notification as the fallback.
///
/// Why this exists rather than calling the channel directly: Buddy is a
/// *preference*. A user who never enabled it must still be told they earned
/// points — that notification predates Buddy and is not optional. So every
/// achievement goes:
///
///  1. Ask the native engine to post a generated line (`fireNudgeEvent`).
///  2. If it declines — Buddy off, daily cap reached, quiet hours, DND, or no
///     bank yet — fall back to [ProductivityNotificationService], which has no
///     guards of its own.
///
/// The engine returning false is a normal outcome, not an error, so nothing here
/// throws into the caller's path: a habit completion must never fail because a
/// notification could not be styled.
abstract final class NudgeEvents {
  /// Points were just awarded. [points] is quoted in the message.
  static Future<void> pointsEarned({
    required int points,
    required String category,
  }) async {
    final delivered = await _tryFire(
      NudgeTrigger.pointsEarned,
      points: points,
    );
    if (delivered) return;

    await ProductivityNotificationService.instance
        .sendPointsEarnedNotification(points: points, category: category);
  }

  /// A habit or task was completed in the evening (17:00+) — gets the
  /// dramatic comeback meme notification with [points] earned.
  static Future<void> eveningTaskWin({
    required int points,
    required String category,
  }) async {
    final delivered = await _tryFire(
      NudgeTrigger.eveningTaskWin,
      points: points,
    );
    if (delivered) return;

    await ProductivityNotificationService.instance
        .sendPointsEarnedNotification(points: points, category: category);
  }

  /// A habit or screen-time streak reached a milestone.
  static Future<void> streakMilestone({
    required int streakDays,
    required String habitName,
  }) async {
    final delivered = await _tryFire(
      NudgeTrigger.streakMilestone,
      streakDays: streakDays,
    );
    if (delivered) return;

    await ProductivityNotificationService.instance
        .sendStreakMilestoneNotification(
      habitName: habitName,
      streak: streakDays,
    );
  }

  // There is deliberately no `streakAtRisk` here. That trigger fires from
  // NudgeEngine.pickTrigger(), which already knows the hour, the day's usage
  // ratio and the stored streak — pushing it from Dart as well would post the
  // same warning twice on any tick where both sides agree. It also has no
  // fallback copy, so there is nothing for this class to usefully own.

  /// Returns true when the native engine actually posted something.
  static Future<bool> _tryFire(
    NudgeTrigger trigger, {
    int points = 0,
    int streakDays = 0,
  }) async {
    try {
      return await MethodChannelService.instance.fireNudgeEvent(
        triggerWire: trigger.wire,
        points: points,
        streakDays: streakDays,
      );
    } catch (error) {
      // A missing channel implementation (iOS, unit tests) must degrade to the
      // fallback rather than break the achievement that triggered it.
      debugPrint('NudgeEvents._tryFire(${trigger.wire}): $error');
      return false;
    }
  }
}
