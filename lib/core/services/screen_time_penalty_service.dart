import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:nlp_digitox/core/constants/screen_time_penalty.dart';
import 'package:nlp_digitox/core/services/drift_db_service.dart';
import 'package:nlp_digitox/core/services/firebase_auth_service.dart';
import 'package:nlp_digitox/core/services/leaderboard_service.dart';
import 'package:nlp_digitox/core/services/method_channel_service.dart';
import 'package:shared_preferences/shared_preferences.dart';

/// Applies the daily screen-time penalty to the leaderboard.
///
/// ## Why this runs on the device, not in a Cloud Function
///
/// Screen time is `UsageStatsManager` data. It exists **only on the phone** —
/// there is no Firestore document holding "how long this user was on their
/// phone today", and inventing one would mean trusting the client's claim
/// anyway. So the measurement has to happen here; the safety comes from
/// `firestore.rules` bounding what this write may do, not from where it runs.
/// See `LeaderboardService.applyScreenTimePenalty` for that rule.
///
/// ## The one-day catch-up, and why it exists
///
/// A scoring day runs 04:00 → 04:00 (the same boundary the streak uses). That
/// makes "check today" insufficient on its own: a user who only crosses the
/// limit at 01:00 never gets checked again by a today-only check, because the
/// clock has rolled to the next scoring day and the window is empty. Before
/// this was handled, a late-night binge was simply never penalised.
///
/// So every run first settles the *previous* scoring day over its now-closed
/// window (it is fully measurable, so the number is exact), then looks at the
/// current partial day. Only the immediately preceding day is revisited: it is
/// the one that can legitimately still be unsettled, it costs one extra query,
/// and it keeps the reconciliation bounded instead of replaying history.
///
/// ## When it runs
///
///  - App launch, via `Initializer`.
///  - A 6-hour monitor, matching the leaderboard's own streak timer.
///  - The midnight background isolate, where the day's usage is already read.
///
/// All three are idempotent: the day marker in Firestore means at most one
/// deduction per scoring day, whatever fires and however often.
abstract final class ScreenTimePenaltyService {
  /// How often [startMonitor] re-checks while the app is open.
  static const Duration monitorInterval = Duration(minutes: 30);

  static Timer? _monitor;

  /// Re-check the limit on a timer for as long as this process lives.
  ///
  /// Needed because a user can launch the app in the morning (under the limit)
  /// and stay on the phone past the threshold — the launch-time check has
  /// already passed by then.
  static void startMonitor() {
    _monitor?.cancel();
    _monitor = Timer.periodic(monitorInterval, (_) => evaluate());
    debugPrint('ScreenTimePenaltyService: monitor started (30m interval)');
  }

  static void stopMonitor() {
    _monitor?.cancel();
    _monitor = null;
  }

  /// Reads the user's configured daily screen-time goal from Drift (set under
  /// Settings -> AI Analysis), falling back to [ScreenTimePenalty.thresholdSeconds]
  /// if unset or unavailable.
  static Future<int> _loadThresholdSeconds(int? overrideSeconds) async {
    if (overrideSeconds != null && overrideSeconds > 0) return overrideSeconds;
    try {
      final wellbeing = await DriftDbService.instance.driftDb.uniqueRecordsDao
          .loadWellBeingSettings();
      if (wellbeing.dailyScreenTimeGoalSec > 0) {
        return wellbeing.dailyScreenTimeGoalSec;
      }
    } catch (e) {
      debugPrint(
        'ScreenTimePenaltyService._loadThresholdSeconds fallback: $e',
      );
    }
    return ScreenTimePenalty.thresholdSeconds;
  }

  /// Settle the previous scoring day, then check the current one.
  ///
  /// Returns the outcome of the *current* day's check, since that is the one a
  /// caller is usually asking about. The catch-up's own result is folded in:
  /// if it deducted and today was already settled, the result is
  /// [PenaltyOutcome.applied].
  static Future<PenaltyOutcome> evaluate({
    DateTime? now,
    int? thresholdSecondsOverride,
  }) async {
    try {
      if (FirebaseAuthService.instance.userId == null) {
        return PenaltyOutcome.skippedNoUser;
      }

      final at = now ?? DateTime.now();
      final prefs = await SharedPreferences.getInstance();
      final thresholdSeconds =
          await _loadThresholdSeconds(thresholdSecondsOverride);

      final todayStart = effectiveDayStart(at);
      final todayKey = dayKeyFor(at);

      // --- 1. The closed previous day -------------------------------------
      //
      // Skipped when the stored marker is already at or past that day, which
      // is the common case and costs nothing.
      final previousStart = todayStart.subtract(const Duration(days: 1));
      final previousKey = _keyOfDayStart(previousStart);
      final storedDay = prefs.getString(ScreenTimePenalty.prefsDayKey);
      // Settled means "the stored marker is at or past this day", not merely
      // equal to it — see `ScreenTimePenalty.isSettled`.
      final previousSettled = ScreenTimePenalty.isSettled(storedDay, previousKey);

      if (!previousSettled) {
        final settled = await _settleDay(
          prefs: prefs,
          dayKey: previousKey,
          windowStart: previousStart,
          windowEnd: todayStart,
          thresholdSeconds: thresholdSeconds,
        );
        if (settled == PenaltyOutcome.failed) return PenaltyOutcome.failed;
      }

      // --- 2. The current, still-open day ---------------------------------
      //
      // Measured from the 04:00 boundary to *now*, which is why this one can
      // only ever be a lower bound on the finished day. That is fine: firing
      // as soon as the limit is crossed is the point, and the marker prevents
      // a second deduction when the same day is re-checked later.
      if (ScreenTimePenalty.isSettled(
        prefs.getString(ScreenTimePenalty.prefsDayKey),
        todayKey,
      )) {
        return PenaltyOutcome.skippedAlreadyApplied;
      }
      return _settleDay(
        prefs: prefs,
        dayKey: todayKey,
        windowStart: todayStart,
        windowEnd: at,
        thresholdSeconds: thresholdSeconds,
      );
    } catch (e) {
      debugPrint('ScreenTimePenaltyService.evaluate: $e');
      return PenaltyOutcome.failed;
    }
  }

  /// Measure [windowStart]–[windowEnd] and deduct for [dayKey] if over budget.
  ///
  /// Writes the marker to SharedPreferences only when a deduction actually
  /// landed, so a refused write (stale rules, offline) is retried next run
  /// rather than being remembered as done.
  static Future<PenaltyOutcome> _settleDay({
    required SharedPreferences prefs,
    required String dayKey,
    required DateTime windowStart,
    required DateTime windowEnd,
    required int thresholdSeconds,
  }) async {
    final seconds = await _measureSeconds(windowStart, windowEnd);
    if (seconds == null) {
      return PenaltyOutcome.skippedNoUsageData;
    }
    if (seconds <= thresholdSeconds) {
      return PenaltyOutcome.underThreshold;
    }

    final applied = await LeaderboardService.instance.applyScreenTimePenalty(
      day: dayKey,
      screenTimeSeconds: seconds,
    );
    if (!applied) {
      return PenaltyOutcome.notApplied;
    }

    final existing = prefs.getString(ScreenTimePenalty.prefsDayKey);
    // The local marker is monotonic too: an older day settling after a newer
    // one must not drag it backwards, or today's fast-path check would fire
    // again.
    if (!ScreenTimePenalty.isSettled(existing, dayKey)) {
      await prefs.setString(ScreenTimePenalty.prefsDayKey, dayKey);
    }
    debugPrint(
      'ScreenTimePenaltyService: ${seconds ~/ 60} min on $dayKey '
      '-> -${ScreenTimePenalty.points} points',
    );
    return PenaltyOutcome.applied;
  }

  /// Total screen time across [start]–[end] in seconds, or null when it cannot
  /// be measured (no usage-access permission, or the query threw).
  static Future<int?> _measureSeconds(DateTime start, DateTime end) async {
    try {
      final usage = await MethodChannelService.instance
          .fetchAppsUsageForInterval(start: start, end: end);

      var total = 0;
      for (final app in usage.values) {
        total += app.screenTime;
      }
      return total;
    } catch (e) {
      debugPrint('ScreenTimePenaltyService._measureSeconds: $e');
      return null;
    }
  }

  /// Start of the scoring day that [at] falls in.
  ///
  /// 4 AM, matching `LeaderboardService.evaluateAndUpdateStreak` and the points
  /// services, so a session after midnight counts toward the day the user was
  /// awake for. Exposed so the test can pin it to the leaderboard's boundary.
  static DateTime effectiveDayStart(DateTime at) => at.hour < 4
      ? DateTime(at.year, at.month, at.day - 1)
      : DateTime(at.year, at.month, at.day);

  /// `yyyy-MM-dd` for the scoring day containing [at].
  static String dayKeyFor(DateTime at) => _keyOfDayStart(effectiveDayStart(at));

  /// `yyyy-MM-dd` for a value that is already a day start.
  ///
  /// This string is the idempotency key written to Firestore and to
  /// SharedPreferences, so the format must never change without a migration —
  /// a different format would look like a new day and deduct again.
  static String _keyOfDayStart(DateTime dayStart) {
    final month = dayStart.month.toString().padLeft(2, '0');
    final day = dayStart.day.toString().padLeft(2, '0');
    return '${dayStart.year}-$month-$day';
  }
}

/// Why a check did or did not deduct.
///
/// Returned rather than swallowed because "under the limit" and "usage access
/// missing" look identical in a log but mean very different things when a user
/// reports that their score did or did not move.
enum PenaltyOutcome {
  /// The user was under the limit. Nothing happened.
  underThreshold,

  /// Points were deducted.
  applied,

  /// That day's deduction was already made.
  skippedAlreadyApplied,

  /// Nobody is signed in, so there is no board to adjust.
  skippedNoUser,

  /// Usage-access permission is missing or the query failed.
  skippedNoUsageData,

  /// The write was refused — stale rules, or another device won the race.
  notApplied,

  /// An unexpected error. The next check retries.
  failed,
}
