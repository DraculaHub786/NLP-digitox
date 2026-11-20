// Copyright (c) 2026 NLP digitox
//
// One unit rule for every data figure the app displays.
//
// Usage figures are stored in **kilobytes** everywhere (Drift `UsageModel`),
// but they used to be rendered by three different formulas: the dashboard
// glance card divided by 1024 and printed "MB" for mobile while dividing twice
// and printing "GB" for WiFi; the statistics tab used the same split with
// different decimal rules; and `ExtInt.toData()` had a third KB/MB/GB tier of
// its own. The result was the same number shown in two units on two screens.
//
// Everything now funnels through [formatDataKb] / [formatDataKbText].

/// MB value (rounded) at or above which the figure is shown in GB.
///
/// The switch is decided on the *rounded* MB value, so 999.96 MB reads as
/// `1.00 GB` and a four-digit `1000 MB` can never be rendered.
///
/// Note: figures are converted with the binary factor (1024), so switching at
/// 1000 means exactly 1000 MB prints as `0.98 GB`. Set this to 1024 for a
/// seamless jump instead.
const int kGbSwitchMb = 1000;

/// A formatted data figure split into its numeric [value] and [unit] so callers
/// can style the two parts differently (the glance cards print the unit
/// smaller).
class FormattedData {
  const FormattedData(this.value, this.unit);

  /// The numeric part, already rounded and stringified for display.
  final String value;

  /// `MB` or `GB`.
  final String unit;

  /// The figure as a single string, e.g. `45.5 MB`.
  String get text => '$value $unit';

  @override
  String toString() => text;

  @override
  bool operator ==(Object other) =>
      other is FormattedData && other.value == value && other.unit == unit;

  @override
  int get hashCode => Object.hash(value, unit);
}

/// Formats a kilobyte figure for display.
///
/// Rules (applied identically to mobile and WiFi data):
/// - convert KB to MB with the binary factor (1024);
/// - below [kGbSwitchMb] rounded megabytes, show MB, otherwise GB;
/// - MB: one decimal below 100 MB (`0.4 MB`, `45.5 MB`), none from 100 up
///   (`250 MB`, `999 MB`);
/// - GB: two decimals below 10 GB (`1.25 GB`), one decimal from 10 GB
///   (`12.0 GB`).
///
/// Negative input is clamped to zero so a corruption in the usage record cannot
/// print a negative figure in the UI.
FormattedData formatDataKb(int kb) {
  final mb = (kb < 0 ? 0 : kb) / 1024;

  // Rounded to the precision that will actually be shown, so the MB/GB choice
  // matches the digit the user reads.
  final mbRounded = mb < 100 ? (mb * 10).round() / 10 : mb.roundToDouble();

  if (mbRounded < kGbSwitchMb) {
    return FormattedData(
      mb < 100 ? mbRounded.toStringAsFixed(1) : mbRounded.toStringAsFixed(0),
      'MB',
    );
  }

  final gb = mb / 1024;
  return FormattedData(
    gb < 10 ? gb.toStringAsFixed(2) : gb.toStringAsFixed(1),
    'GB',
  );
}

/// [formatDataKb] rendered as `value unit`, e.g. `45.5 MB`.
String formatDataKbText(int kb) => formatDataKb(kb).text;
