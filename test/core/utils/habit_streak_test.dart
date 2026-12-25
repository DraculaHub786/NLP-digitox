import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:nlp_digitox/core/utils/habit_streak.dart';
import 'package:nlp_digitox/models/habit_model.dart';

HabitModel _habit(String id, List<DateTime> dates, {int streak = 0, bool done = false}) {
  return HabitModel(
    id: id,
    name: 'Habit $id',
    icon: Icons.check,
    color: Colors.green,
    createdAt: DateTime(2026, 12, 1),
    completedDates: dates,
    streak: streak,
    completedToday: done,
  );
}

void main() {
  group('HabitStreak.currentStreak', () {
    test('counts consecutive days accurately including 2+ days', () {
      final now = DateTime(2026, 12, 24, 18, 0);
      expect(
        HabitStreak.currentStreak(
          completedDates: [
            DateTime(2026, 12, 22),
            DateTime(2026, 12, 23),
            DateTime(2026, 12, 24),
          ],
          now: now,
        ),
        3,
      );
    });

    test('deduplicates same-day entries instead of breaking at 1', () {
      final now = DateTime(2026, 12, 24, 12, 0);
      expect(
        HabitStreak.currentStreak(
          completedDates: [
            DateTime(2026, 12, 22),
            DateTime(2026, 12, 23, 8, 0),
            DateTime(2026, 12, 23, 23, 30),
            DateTime(2026, 12, 24, 9, 0),
            DateTime(2026, 12, 24, 11, 0),
          ],
          now: now,
        ),
        3,
      );
    });

    test('preserves streak through yesterday before today is checked', () {
      final now = DateTime(2026, 12, 24, 9, 0);
      expect(
        HabitStreak.currentStreak(
          completedDates: [
            DateTime(2026, 12, 22),
            DateTime(2026, 12, 23),
          ],
          now: now,
        ),
        2,
      );
    });

    test('resets to 0 only when latest completion is before yesterday', () {
      final now = DateTime(2026, 12, 24, 10, 0);
      expect(
        HabitStreak.currentStreak(
          completedDates: [DateTime(2026, 12, 21), DateTime(2026, 12, 22)],
          now: now,
        ),
        0,
      );
    });

    test('uses 4 AM effective day boundary consistently', () {
      // 2:00 AM on Dec 24 still belongs to Dec 23 scoring day.
      final lateNight = DateTime(2026, 12, 24, 2, 0);
      expect(
        HabitStreak.isCompletedToday(
          completedDates: [DateTime(2026, 12, 23)],
          now: lateNight,
        ),
        isTrue,
      );
      expect(
        HabitStreak.currentStreak(
          completedDates: [DateTime(2026, 12, 22), DateTime(2026, 12, 23)],
          now: lateNight,
        ),
        2,
      );
    });
  });

  group('HabitStreak.dailyStreak', () {
    test('counts consecutive days across any completed habit', () {
      final now = DateTime(2026, 12, 24, 19, 0);
      final h1 = _habit('1', [DateTime(2026, 12, 22), DateTime(2026, 12, 24)]);
      final h2 = _habit('2', [DateTime(2026, 12, 23)]);
      expect(HabitStreak.dailyStreak(habits: [h1, h2], now: now), 3);
    });
  });

  group('HabitStreak.reconcile', () {
    test('clears stale completedToday on new day while keeping streak', () {
      final stale = _habit(
        '1',
        [DateTime(2026, 12, 22), DateTime(2026, 12, 23)],
        streak: 1,
        done: true,
      );
      final fixed = HabitStreak.reconcile(
        stale,
        now: DateTime(2026, 12, 24, 8, 0),
      );
      expect(fixed.completedToday, isFalse);
      expect(fixed.streak, 2);
    });
  });
}
