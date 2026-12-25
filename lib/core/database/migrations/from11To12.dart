// ignore_for_file: file_names

import 'package:drift/drift.dart';
import 'package:nlp_digitox/core/database/schemas/schema_versions.dart';
import 'package:nlp_digitox/core/utils/db_utils.dart';

/// Renames the legacy `mindful_settings_table` to `nlp_digitox_settings_table`.
///
/// Historical schemas v1–v11 keep the old physical table name so upgrades from
/// any earlier version run cleanly through this step.
Future<void> from11To12(Migrator m, Schema12 schema) async => await runSafe(
      "Migration(11 to 12)",
      () async {
        final legacyTable = await m.database
            .customSelect(
              "SELECT name FROM sqlite_master "
              "WHERE type = 'table' AND name = 'mindful_settings_table'",
            )
            .getSingleOrNull();

        final newTable = await m.database
            .customSelect(
              "SELECT name FROM sqlite_master "
              "WHERE type = 'table' AND name = 'nlp_digitox_settings_table'",
            )
            .getSingleOrNull();

        if (legacyTable != null && newTable == null) {
          await m.database.customStatement(
            'ALTER TABLE mindful_settings_table '
            'RENAME TO nlp_digitox_settings_table',
          );
        } else if (legacyTable == null && newTable == null) {
          await m.createTable(schema.nlpDigitoxSettingsTable);
        }
      },
    );
