// ignore_for_file: file_names

import 'package:drift/drift.dart';
import 'package:nlp_digitox/core/database/schemas/schema_versions.dart';
import 'package:nlp_digitox/core/utils/db_utils.dart';

/// Drops the removed `use_dynamic_colors` column from `nlp_digitox_settings_table`.
///
/// Guarded with `PRAGMA table_info` so re-running or opening an already-migrated
/// database is a safe no-op.
Future<void> from12To13(Migrator m, Schema13 schema) async => await runSafe(
      "Migration(12 to 13)",
      () async {
        final columns = await m.database
            .customSelect("PRAGMA table_info('nlp_digitox_settings_table')")
            .get();

        final hasColumn = columns.any(
          (row) => row.read<String>('name') == 'use_dynamic_colors',
        );

        if (hasColumn) {
          await m.database.customStatement(
            'ALTER TABLE nlp_digitox_settings_table '
            'DROP COLUMN use_dynamic_colors',
          );
        }
      },
    );
