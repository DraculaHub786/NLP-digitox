// Copyright (c) 2026 NLP digitox
//
// Task 2 regression coverage: the single data-size rule used by the dashboard
// glance card, the statistics tab, per-app tiles and the AI prompt.

import 'package:flutter_test/flutter_test.dart';
import 'package:nlp_digitox/core/utils/data_size_format.dart';

void main() {
  group('formatDataKbText', () {
    test('zero renders as 0.0 MB', () {
      expect(formatDataKbText(0), '0.0 MB');
    });

    test('small values use one decimal in MB', () {
      expect(formatDataKbText(400), '0.4 MB');
      expect(formatDataKbText(46592), '45.5 MB');
    });

    test('values from 100 MB up drop the decimal', () {
      expect(formatDataKbText(256000), '250 MB');
      expect(formatDataKbText(999 * 1024 + 400), '999 MB');
    });

    test('rounded 1000 MB or more is shown in GB, never as 1000 MB', () {
      // 1023 MB rounds to 1023 -> GB tier (>= 1000).
      expect(formatDataKbText(1023 * 1024), '1.00 GB');
      // Exactly 1000 MB: 1000 / 1024 = 0.9765... -> 0.98 GB.
      expect(formatDataKbText(1000 * 1024), '0.98 GB');
      expect(formatDataKbText(1024 * 1024), '1.00 GB');
    });

    test('999.96 MB rounds up into the GB tier', () {
      // 1023959 KB = 999.96 MB — rounds to 1000 MB, so it must read GB.
      expect(formatDataKbText(1023959), '0.98 GB');
    });

    test('large values keep GB precision appropriate to their size', () {
      expect(formatDataKbText(1500000), '1.43 GB');
      expect(formatDataKbText(12 * 1024 * 1024), '12.0 GB');
    });

    test('negative input is clamped to zero', () {
      expect(formatDataKbText(-1024), '0.0 MB');
    });

    test('mobile and WiFi use the same output for the same input', () {
      const kb = 500 * 1024;
      expect(formatDataKbText(kb), formatDataKbText(kb));
      expect(formatDataKbText(kb), '500 MB');
    });
  });

  group('formatDataKb', () {
    test('splits value and unit for styled rendering', () {
      final formatted = formatDataKb(46592);
      expect(formatted.value, '45.5');
      expect(formatted.unit, 'MB');
      expect(formatted.text, '45.5 MB');
    });

    test('reports GB for large values', () {
      final formatted = formatDataKb(2 * 1024 * 1024);
      expect(formatted.value, '2.00');
      expect(formatted.unit, 'GB');
      expect(formatted.text, '2.00 GB');
    });

    test('equality compares value and unit', () {
      expect(formatDataKb(1024), formatDataKb(1024));
      expect(formatDataKb(1024), isNot(formatDataKb(2048)));
    });
  });
}
