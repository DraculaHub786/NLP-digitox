/// Constants for the daily screen-time penalty.
///
/// Digitox awards points for habits, tasks, streaks and staying under budget.
/// This is the other half of that contract: a day that runs past
/// [thresholdSeconds] costs the user [points] from their leaderboard score.
///
/// Why a penalty at all: the board ranks *digital wellbeing*, but it only
/// rewarded the upside. A user could bank a week of habit points and then spend
/// two days at eleven hours of screen time without their standing moving. The
/// deduction makes the score answer the question the board claims to answer.
///
/// Why these numbers: [thresholdSeconds] is the same eight hours
/// `LeaderboardService` already uses to decide whether a streak continues, so
/// the app has **one** definition of "too much screen time" rather than two
/// that can drift apart. `screen_time_penalty_test.dart` pins the two together.
/// [points] is a little under one habit completion (30): enough to be felt at
/// the top of the board, not enough to erase a productive day.
abstract final class ScreenTimePenalty {
  /// The daily screen-time limit, in seconds, above which the penalty applies.
  ///
  /// Deliberately identical to `LeaderboardService._screenTimeStreakThresholdSec`.
  static const int thresholdSeconds = 8 * 60 * 60;

  /// How many points a day over [thresholdSeconds] costs.
  static const int points = 20;

  /// The `pointsBreakdown` key the deduction accumulates under.
  ///
  /// One shared key keeps the breakdown readable ("Excess Screen Time: -60")
  /// instead of growing a new entry every day. The value may go negative — the
  /// breakdown is a ledger of every adjustment, not just awards.
  static const String breakdownCategory = 'Excess Screen Time';

  /// The Firestore field that makes the deduction idempotent.
  ///
  /// Holds the `yyyy-MM-dd` of the last day the penalty was applied. It exists
  /// for two reasons:
  ///  - the client checks it before writing, so a repeated check (the app
  ///    reconciles every few minutes) cannot deduct twice;
  ///  - `firestore.rules` *requires this field to change* before it accepts any
  ///    decrease, which is what keeps "points may only grow" intact for every
  ///    write that is not this penalty.
  static const String dayField = 'lastScreenTimePenaltyDay';

  /// Whether [day] has already been settled, given the stored [lastDay].
  ///
  /// **Ordered, not equality.** `yyyy-MM-dd` sorts lexicographically, and the
  /// marker must never go backwards: a stale catch-up for an earlier day (the
  /// one-day reconciliation running after a newer day was already penalised)
  /// must not be charged a second time. With `lastDay == day` as the only test
  /// the marker could be set back to the older date and the same day deducted
  /// twice, so "settled" now means "the marker is at or past this day".
  static bool isSettled(String? lastDay, String day) =>
      lastDay != null && lastDay.compareTo(day) >= 0;

  /// The SharedPreferences key mirroring [dayField] on the device.
  ///
  /// The fast path: without it, every check would cost a Firestore read just to
  /// learn that today was already handled.
  static const String prefsDayKey = 'screen_time_penalty_day';
}
