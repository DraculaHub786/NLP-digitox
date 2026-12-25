
import 'package:nlp_digitox/core/extensions/ext_date_time.dart';
import 'package:nlp_digitox/core/utils/data_size_format.dart';

extension ExtInt on int {
  /// Converts KB to MB
  int get mb => this ~/ 1024;

  /// Converts KB to GB
  double get gb => this / 1048576;

  /// Converts Seconds to Minutes
  int get inMinutes => this ~/ 60;

  /// Converts Seconds to Hours
  double get inHours => this / 3600;

  /// Generates the data-usage string from a value in KBs, e.g. `45.5 MB`,
  /// `250 MB`, `1.25 GB`.
  ///
  /// Delegates to [formatDataKbText] so every screen (glance card, statistics
  /// tab, per-app tiles) follows one unit rule. Previously this had a KB/MB/GB
  /// tier of its own that switched at 1024 MB and printed two decimals for GB,
  /// which disagreed with both the glance card and the statistics tab.
  String toData() => formatDataKbText(this);

  /// Generates progress/downfall percentage from current value and previous value
  int toDiffPercentage(int previous) {
    return previous > 0 ? ((this - previous) / previous * 100).round() : 0;
  }

  /// Returns [DateTime] object by creating it through fromMillisecondsSinceEpoch() constructor
  DateTime get msToDateTime => DateTime.fromMillisecondsSinceEpoch(this);

  /// Returns [DateTime] object while resetting time related fields by creating it through fromMillisecondsSinceEpoch() constructor
  DateTime get msToDateOnly =>
      DateTime.fromMillisecondsSinceEpoch(this).dateOnly;
}
