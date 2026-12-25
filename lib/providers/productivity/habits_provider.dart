// Copyright (c) 2026 NLP digitox

import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:nlp_digitox/core/utils/habit_streak.dart';
import 'package:nlp_digitox/models/habit_model.dart';
import 'package:nlp_digitox/core/services/productivity_service.dart';
import 'package:nlp_digitox/core/services/productivity_points_service.dart';

class HabitsNotifier extends StateNotifier<AsyncValue<List<HabitModel>>> {
  HabitsNotifier() : super(const AsyncValue.loading()) {
    loadHabits();
  }

  final _service = ProductivityService.instance;
  final _pointsService = ProductivityPointsService.instance;

  Future<void> loadHabits() async {
    state = const AsyncValue.loading();
    try {
      final rawHabits = await _service.getHabits();
      final now = DateTime.now();
      var changed = false;
      final reconciled = <HabitModel>[];

      for (final habit in rawHabits) {
        final next = HabitStreak.reconcile(habit, now: now);
        if (next.completedToday != habit.completedToday ||
            next.streak != habit.streak ||
            next.completedDates.length != habit.completedDates.length) {
          changed = true;
        }
        reconciled.add(next);
      }

      if (changed) {
        await _service.saveHabits(reconciled);
      }
      state = AsyncValue.data(reconciled);
    } catch (e, stack) {
      state = AsyncValue.error(e, stack);
    }
  }

  Future<void> addHabit(HabitModel habit) async {
    final currentHabits = state.value ?? [];
    if (currentHabits.length >= 4) {
      throw Exception('Maximum 4 habits allowed');
    }
    await _service.addHabit(habit);
    await loadHabits();
  }

  Future<void> updateHabit(HabitModel habit) async {
    await _service.updateHabit(habit);
    await loadHabits();
  }

  Future<void> deleteHabit(String id) async {
    await _service.deleteHabit(id);
    await loadHabits();
  }

  Future<void> toggleHabit(String id) async {
    final habits = state.value;
    if (habits == null) return;

    final habitIndex = habits.indexWhere((h) => h.id == id);
    if (habitIndex == -1) return;

    final habit = habits[habitIndex];
    final now = DateTime.now();
    final todayUtc = HabitStreak.effectiveDay(now);
    final todayLocal = DateTime(todayUtc.year, todayUtc.month, todayUtc.day);

    final currentlyCompleted = HabitStreak.isCompletedToday(
      completedDates: habit.completedDates,
      now: now,
    );
    final isCompletedToday = !currentlyCompleted;

    // Normalize & deduplicate so duplicate entries or DST boundaries can never
    // trap the streak at 1.
    final updatedDates = HabitStreak.normalizeDates(habit.completedDates);
    if (isCompletedToday) {
      if (!updatedDates.contains(todayUtc)) {
        updatedDates.add(todayUtc);
      }
    } else {
      updatedDates.remove(todayUtc);
    }

    final newStreak = HabitStreak.currentStreak(
      completedDates: updatedDates,
      now: now,
    );

    final updatedHabit = habit.copyWith(
      completedToday: isCompletedToday,
      completedDates:
          updatedDates.map((d) => DateTime(d.year, d.month, d.day)).toList(),
      streak: newStreak,
      lastCompletedDate: isCompletedToday ? now : habit.lastCompletedDate,
      lastResetDate: todayLocal,
    );

    await updateHabit(updatedHabit);

    if (isCompletedToday) {
      await _pointsService.awardHabitCompletionPoints(
        habitId: habit.id,
        habitName: habit.name,
        showNotification: true,
      );
    }
  }
}

final habitsProvider =
    StateNotifierProvider<HabitsNotifier, AsyncValue<List<HabitModel>>>((ref) {
  return HabitsNotifier();
});
