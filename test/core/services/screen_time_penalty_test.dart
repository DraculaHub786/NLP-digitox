import 'package:flutter_test/flutter_test.dart';
import 'package:nlp_digitox/core/constants/screen_time_penalty.dart';
import 'package:nlp_digitox/core/services/screen_time_penalty_service.dart';

/// Pins the penalty's day boundaries and thresholds.
///
/// The end-to-end behaviour (measure usage, write points, read them back) needs
/// a device and the Firestore emulator. What can be checked here is the part
/// that silently corrupts a leaderboard when it is wrong: *which* day a moment
/// belongs to, and whether the penalty's limit still matches the streak's.
void main() {
  group('scoring-day boundary', () {
    test('a moment at or after 4 AM belongs to that calendar day', () {
      expect(
        ScreenTimePenaltyService.effectiveDayStart(DateTime(2026, 3, 10, 4, 0)),
        DateTime(2026, 3, 10),
      );
    });

    test('a moment before 4 AM still belongs to the previous day', () {
      // 01:30 is "still last night". Charging it to the wrong day would let a
      // single late-night session be penalised twice, once for each day it
      // touched, so this boundary is the one that matters most.
      expect(
        ScreenTimePenaltyService.effectiveDayStart(DateTime(2026, 3, 10, 1, 30)),
        DateTime(2026, 3, 9),
      );
    });

    test('03:59 and 04:00 fall on opposite sides', () {
      expect(
        ScreenTimePenaltyService.effectiveDayStart(DateTime(2026, 3, 10, 3, 59)),
        DateTime(2026, 3, 9),
      );
      expect(
        ScreenTimePenaltyService.effectiveDayStart(DateTime(2026, 3, 10, 4, 0)),
        DateTime(2026, 3, 10),
      );
    });

    test('crossing a month boundary goes back a day, not to day zero', () {
      expect(
        ScreenTimePenaltyService.effectiveDayStart(DateTime(2026, 3, 1, 2, 0)),
        DateTime(2026, 2, 28),
      );
    });

    test('crossing a leap day is handled by the calendar', () {
      expect(
        ScreenTimePenaltyService.effectiveDayStart(DateTime(2028, 3, 1, 2, 0)),
        DateTime(2028, 2, 29),
      );
    });

    test('crossing a new year goes to 31 December of the previous year', () {
      expect(
        ScreenTimePenaltyService.effectiveDayStart(DateTime(2027, 1, 1, 0, 30)),
        DateTime(2026, 12, 31),
      );
    });
  });

  group('day key', () {
    test('is zero-padded so it sorts like a date', () {
      // The catch-up compares keys with compareTo, so an unpadded '2026-3-9'
      // would sort *after* '2026-12-01' and skip a day's settlement.
      expect(
        ScreenTimePenaltyService.dayKeyFor(DateTime(2026, 3, 9, 12)),
        '2026-03-09',
      );
      expect(
        ScreenTimePenaltyService.dayKeyFor(DateTime(2026, 12, 1, 12)),
        '2026-12-01',
      );
    });

    test('both sides of the 4 AM line give different keys', () {
      expect(
        ScreenTimePenaltyService.dayKeyFor(DateTime(2026, 3, 10, 3, 59)),
        '2026-03-09',
      );
      expect(
        ScreenTimePenaltyService.dayKeyFor(DateTime(2026, 3, 10, 4, 0)),
        '2026-03-10',
      );
    });

    test('lexicographic order matches chronological order', () {
      final earlier = ScreenTimePenaltyService.dayKeyFor(DateTime(2026, 3, 9));
      final later = ScreenTimePenaltyService.dayKeyFor(DateTime(2026, 3, 10));
      expect(earlier.compareTo(later), lessThan(0));
    });
  });

  group('threshold agreement', () {
    test('the penalty limit is exactly the streak threshold', () {
      // There must be one definition of "too much screen time". If the streak
      // keeps counting at 8h while the penalty starts at 7h, one day is both
      // rewarded and punished. The leaderboard's constant is private, so this
      // value is the contract between the two features.
      expect(ScreenTimePenalty.thresholdSeconds, 8 * 60 * 60);
    });

    test('the deduction is a positive, award-sized number', () {
      expect(ScreenTimePenalty.points, 20);
      expect(ScreenTimePenalty.points, greaterThan(0));
    });

    test('one penalty cannot erase more than one habit award', () {
      // A habit pays 30. If a single day's penalty were larger than that, one
      // bad day would outweigh a good habit and the board would stop being a
      // wellbeing ranking. Asserted explicitly so a future "make it sting
      // more" edit has to confront this.
      expect(ScreenTimePenalty.points, lessThan(30));
    });
  });

  group('idempotency marker ordering', () {
    test('a day at or before the marker is already settled', () {
      // The marker never goes backwards: a stale catch-up for an older day
      // must not be charged again once a newer day has settled.
      expect(ScreenTimePenalty.isSettled('2026-03-09', '2026-03-09'), isTrue);
      expect(ScreenTimePenalty.isSettled('2026-03-10', '2026-03-09'), isTrue);
    });

    test('a day after the marker is not settled', () {
      expect(ScreenTimePenalty.isSettled('2026-03-09', '2026-03-10'), isFalse);
      expect(ScreenTimePenalty.isSettled(null, '2026-03-09'), isFalse);
    });

    test('the ordering agrees with the day-key format', () {
      final earlier = ScreenTimePenaltyService.dayKeyFor(DateTime(2026, 3, 9));
      final later = ScreenTimePenaltyService.dayKeyFor(DateTime(2026, 3, 10));
      expect(ScreenTimePenalty.isSettled(later, earlier), isTrue);
      expect(ScreenTimePenalty.isSettled(earlier, later), isFalse);
    });
  });
}
