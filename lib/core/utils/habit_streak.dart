import 'package:nlp_digitox/models/habit_model.dart';

/// Single source of truth for habit streaks (both per-habit and overall daily).
///
/// Why this exists:
///  * `HabitsNotifier.toggleHabit` previously appended `today` without
///    deduplicating and broke on `difference == 0`, locking streaks at `1`.
///  * Comparing local `DateTime.difference().inDays` broke across DST 23h days.
///  * `completedToday` could stay stale on a new day if `habitsProvider` loaded
///    before `ProductivityResetService` finished resetting.
///  * Unchecking today wiped the entire streak to `0` instead of keeping the
///    active streak through yesterday.
abstract final class HabitStreak {
  static const int defaultResetHour = 4;

  /// Effective scoring calendar day (UTC date-only) using the 4 AM reset boundary
  /// shared with `ProductivityResetService`, `ScreenTimePenaltyService`, and
  /// `LeaderboardService`.
  static DateTime effectiveDay(
    DateTime dt, {
    int resetHour = defaultResetHour,
  }) =>
      dt.hour < resetHour
          ? DateTime.utc(dt.year, dt.month, dt.day - 1)
          : DateTime.utc(dt.year, dt.month, dt.day);

  /// Normalizes any completion timestamps to unique, sorted UTC calendar days
  /// so `difference().inDays` is always an exact integer number of days.
  static List<DateTime> normalizeDates(Iterable<DateTime> dates) {
    final unique = <DateTime>{
      for (final d in dates) DateTime.utc(d.year, d.month, d.day),
    };
    return unique.toList()..sort();
  }

  /// Whether [completedDates] contains the effective scoring day for [now].
  static bool isCompletedToday({
    required Iterable<DateTime> completedDates,
    DateTime? now,
    int resetHour = defaultResetHour,
  }) {
    final today = effectiveDay(now ?? DateTime.now(), resetHour: resetHour);
    return normalizeDates(completedDates).contains(today);
  }

  /// Active consecutive-day streak ending today (if completed) or yesterday
  /// (if still pending today). Returns `0` if the latest completion is strictly
  /// before yesterday.
  static int currentStreak({
    required Iterable<DateTime> completedDates,
    DateTime? now,
    int resetHour = defaultResetHour,
  }) {
    final normalized = normalizeDates(completedDates);
    if (normalized.isEmpty) return 0;

    final today = effectiveDay(now ?? DateTime.now(), resetHour: resetHour);
    final yesterday = today.subtract(const Duration(days: 1));
    if (normalized.last.isBefore(yesterday)) return 0;

    var streak = 1;
    for (var i = normalized.length - 2; i >= 0; i--) {
      if (normalized[i + 1].difference(normalized[i]).inDays == 1) {
        streak++;
      } else {
        break;
      }
    }
    return streak;
  }

  /// Overall daily habit streak: consecutive days ending today or yesterday on
  /// which at least one habit was completed.
  static int dailyStreak({
    required Iterable<HabitModel> habits,
    DateTime? now,
    int resetHour = defaultResetHour,
  }) =>
      currentStreak(
        completedDates: [for (final h in habits) ...h.completedDates],
        now: now,
        resetHour: resetHour,
      );

  /// Reconciles a stored [HabitModel] against the current effective scoring day
  /// so stale `completedToday` flags and broken/missed-day streaks never linger.
  static HabitModel reconcile(
    HabitModel habit, {
    DateTime? now,
    int resetHour = defaultResetHour,
  }) {
    final at = now ?? DateTime.now();
    final normalized = normalizeDates(habit.completedDates);
    final completedToday = isCompletedToday(
      completedDates: normalized,
      now: at,
      resetHour: resetHour,
    );
    final streak = currentStreak(
      completedDates: normalized,
      now: at,
      resetHour: resetHour,
    );
    return habit.copyWith(
      completedToday: completedToday,
      completedDates: normalized.map((d) => DateTime(d.year, d.month, d.day)).toList(),
      streak: streak,
    );
  }
}
