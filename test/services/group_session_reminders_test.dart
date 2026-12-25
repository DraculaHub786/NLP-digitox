// Copyright (c) 2026 NLP digitox

import 'package:flutter_test/flutter_test.dart';
import 'package:nlp_digitox/core/constants/group_limits.dart';
import 'package:nlp_digitox/core/services/session_notifications.dart';
import 'package:nlp_digitox/models/focus_group.dart';
import 'package:nlp_digitox/models/group_schedule_entry.dart';

void main() {
  final now = DateTime(2026, 3, 10, 12);
  final group = FocusGroup(
    id: 'g1',
    name: 'Study group',
    ownerId: 'u1',
    createdAt: now,
  );

  GroupScheduleEntry entryAt(DateTime startsAt) => GroupScheduleEntry(
        id: 'e1',
        title: 'Deep work',
        startsAt: startsAt,
        createdBy: 'u1',
        createdAt: now,
      );

  test('a session inside the lead window still produces a reminder', () {
    // The sheet allows a start as early as `minScheduleLead` (5 min), which
    // is inside the 10-minute reminder lead. The fire time must be clamped to
    // "now", not dropped — dropping left the user with no reminder at all.
    final reminders = SessionNotificationsService.selectReminders(
      groups: [group],
      schedulesByGroup: {
        'g1': [entryAt(now.add(const Duration(minutes: 5)))],
      },
      now: now,
    );

    expect(reminders, hasLength(1));
    expect(
      reminders.single.fireAt,
      now.add(SessionNotificationsService.immediateReminderGrace),
    );
  });

  test('a session ahead of the lead keeps startsAt minus the lead', () {
    final startsAt = now.add(const Duration(hours: 2));

    final reminders = SessionNotificationsService.selectReminders(
      groups: [group],
      schedulesByGroup: {
        'g1': [entryAt(startsAt)],
      },
      now: now,
    );

    expect(reminders.single.fireAt, startsAt.subtract(GroupLimits.reminderLead));
  });

  test('a session that already started is dropped', () {
    final reminders = SessionNotificationsService.selectReminders(
      groups: [group],
      schedulesByGroup: {
        'g1': [entryAt(now.subtract(const Duration(minutes: 1)))],
      },
      now: now,
    );

    expect(reminders, isEmpty);
  });
}
