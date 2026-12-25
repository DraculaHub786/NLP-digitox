import 'package:flutter_test/flutter_test.dart';
import 'package:nlp_digitox/core/utils/schedule_time_utils.dart';
import 'package:timezone/data/latest_all.dart' as tzdata;
import 'package:timezone/timezone.dart' as tz;

void main() {
  setUpAll(() {
    tzdata.initializeTimeZones();
    tz.setLocalLocation(tz.getLocation('Asia/Kolkata'));
  });

  tz.TZDateTime at(int hour, int minute, [int second = 0]) =>
      tz.TZDateTime(tz.local, 2026, 3, 10, hour, minute, second);

  group('nextDailyOccurrence', () {
    test('a time still ahead today fires today', () {
      final next =
          nextDailyOccurrence(now: at(9, 0), hour: 21, minute: 30);

      expect(next, at(21, 30));
    });

    test('a time that passed earlier today fires tomorrow', () {
      final next =
          nextDailyOccurrence(now: at(21, 45), hour: 9, minute: 0);

      expect(next, tz.TZDateTime(tz.local, 2026, 3, 11, 9, 0));
    });

    test('the minute that is already running fires immediately, not tomorrow',
        () {
      // This is what the "+" FAB produces: TimeOfDayAdapter.now().
      final now = at(21, 6, 42);
      final next = nextDailyOccurrence(now: now, hour: 21, minute: 6);

      expect(next.difference(now), immediateReminderDelay);
      expect(next.day, now.day);
    });

    test('exactly on the minute fires immediately', () {
      final now = at(21, 6, 0);
      final next = nextDailyOccurrence(now: now, hour: 21, minute: 6);

      expect(next.difference(now), immediateReminderDelay);
    });

    test('one minute after still fires tomorrow', () {
      final now = at(21, 7, 0);
      final next = nextDailyOccurrence(now: now, hour: 21, minute: 6);

      expect(next, tz.TZDateTime(tz.local, 2026, 3, 11, 21, 6));
    });

    test('midnight wrap rolls to the next day', () {
      final next =
          nextDailyOccurrence(now: at(23, 59), hour: 0, minute: 0);

      expect(next, tz.TZDateTime(tz.local, 2026, 3, 11, 0, 0));
    });
  });
}
