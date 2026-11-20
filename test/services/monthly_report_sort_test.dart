// Copyright (c) 2026 NLP digitox
//
// Task 3 regression coverage: monthly reports are ordered newest-first in Dart
// after a plain collection read, so the screen never depends on a descending
// document-id index (which Firestore does not create automatically and which
// produced the "query requires an index" failure).

import 'package:flutter_test/flutter_test.dart';
import 'package:nlp_digitox/core/services/monthly_wellbeing_report_service.dart';

MonthlyReport _report(String monthKey) => MonthlyReport(
      monthKey: monthKey,
      report: 'Report $monthKey',
      generatedAt: DateTime(2026, 10, 1),
      averageScore: 0.4,
    );

void main() {
  group('MonthlyWellbeingReportService.sortReportsNewestFirst', () {
    test('orders reports newest month first', () {
      final sorted = MonthlyWellbeingReportService.sortReportsNewestFirst([
        _report('2026-09'),
        _report('2025-12'),
        _report('2026-10'),
      ]);

      expect(
        sorted.map((r) => r.monthKey).toList(),
        ['2026-10', '2026-09', '2025-12'],
      );
    });

    test('does not mutate the input list', () {
      final input = [
        _report('2026-09'),
        _report('2026-10'),
      ];
      MonthlyWellbeingReportService.sortReportsNewestFirst(input);

      expect(input.map((r) => r.monthKey).toList(), ['2026-09', '2026-10']);
    });

    test('handles an empty list', () {
      expect(
        MonthlyWellbeingReportService.sortReportsNewestFirst(const []),
        isEmpty,
      );
    });

    test('handles a single report', () {
      final sorted =
          MonthlyWellbeingReportService.sortReportsNewestFirst([_report('2026-01')]);
      expect(sorted.single.monthKey, '2026-01');
    });

    test('sorts across a year boundary', () {
      final sorted = MonthlyWellbeingReportService.sortReportsNewestFirst([
        _report('2025-01'),
        _report('2026-02'),
        _report('2025-11'),
      ]);

      expect(
        sorted.map((r) => r.monthKey).toList(),
        ['2026-02', '2025-11', '2025-01'],
      );
    });
  });
}
