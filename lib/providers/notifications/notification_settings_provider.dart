
import 'package:flutter/foundation.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:nlp_digitox/core/database/adapters/time_of_day_adapter.dart';
import 'package:nlp_digitox/core/database/app_database.dart';
import 'package:nlp_digitox/core/database/daos/unique_records_dao.dart';
import 'package:nlp_digitox/core/enums/recap_type.dart';
import 'package:nlp_digitox/core/services/drift_db_service.dart';
import 'package:nlp_digitox/core/services/method_channel_service.dart';
import 'package:nlp_digitox/core/services/notification_scheduler_service.dart';
import 'package:nlp_digitox/core/utils/default_models_utils.dart';
import 'package:nlp_digitox/models/notification_schedule.dart';

/// A Riverpod state notifier provider that manages [NotificationSettings] related settings.
final notificationSettingsProvider =
    StateNotifierProvider<NotificationSettingsNotifier, NotificationSettings>(
  (ref) => NotificationSettingsNotifier(),
);

/// This class manages the state of [NotificationConfig]settings.
class NotificationSettingsNotifier extends StateNotifier<NotificationSettings> {
  late UniqueRecordsDao _dao;
  final _schedulerService = NotificationSchedulerService.instance;

  NotificationSettingsNotifier() : super(defaultNotificationSettingsModel) {
    _ready = _init();
  }

  /// Completes once the saved settings are loaded and the scheduler is primed.
  ///
  /// Every mutation awaits this. `_init` used to be fire-and-forget, so a
  /// schedule created while it was still loading was appended to the *default*
  /// schedule list and then silently overwritten by the DB value a moment
  /// later: the new schedule never reached the notification scheduler, so its
  /// alarm simply never fired.
  late final Future<void> _ready;

  /// Initializes the well-being settings by loading them from the database and setting up a listener to save changes.
  Future<void> _init() async {
    _dao = DriftDbService.instance.driftDb.uniqueRecordsDao;
    state = await _dao.loadNotificationSettings();

    /// Listen to provider and save changes to the database and platform
    /// service. Registered BEFORE any scheduler/plugin work: those can throw
    /// (e.g. a device that refuses notification permission), and when they did
    /// the listener was never attached, so nothing the user changed was ever
    /// persisted again.
    addListener(
      fireImmediately: false,
      (state) {
        _dao.saveNotificationSettings(state);
        MethodChannelService.instance.updateNotificationSettings(state);
      },
    );

    await MethodChannelService.instance.updateNotificationSettings(state);

    // Initialize scheduler and update all schedules. Kept in a try/catch so a
    // scheduler failure never leaves `_ready` failed — every mutation awaits
    // it, and a failed `_ready` would make the schedule list unusable.
    try {
      await _schedulerService.initialize();
      await _schedulerService.updateAllSchedules(state.schedules);
    } catch (e) {
      debugPrint('NotificationSettingsNotifier: scheduler init failed: $e');
    }
  }

  /// Set recap type
  void setRecapType(RecapType recap) =>
      state = state.copyWith(recapType: recap);

  /// Toggle store all notifications
  void toggleStoreNonBatched() =>
      state = state.copyWith(storeNonBatchedToo: !state.storeNonBatchedToo);

  /// Changes the default notification history weeks.
  void changeNotificationHistoryWeeks(int weeks) =>
      state = state.copyWith(notificationHistoryWeeks: weeks);

  /// Batch or UnBatch app from notification schedule
  void batchUnBatchApp(String appPackage, bool shouldBatch) async =>
      state = state.copyWith(
        batchedApps: shouldBatch
            ? [...state.batchedApps, appPackage]
            : [...state.batchedApps.where((e) => e != appPackage)],
      );

  Future<void> createNewSchedule(
    String scheduleName, [
    TimeOfDayAdapter? time,
    bool? isActive,
  ]) async {
    await _ready;

    final newSchedule = NotificationSchedule(
      label: scheduleName,
      time: time ?? TimeOfDayAdapter.now(),
      // Default to ON for schedules created through explicit user action
      // (the "+" FAB). The 4 starter schedules seeded on first install
      // (Morning/Afternoon/Evening/Night, see defaultNotificationSettingsModel)
      // intentionally stay OFF until reviewed — but a schedule the user just
      // took the extra step to name and create is expected to actually be
      // armed, not silently inactive with no indication in the creation flow.
      isActive: isActive ?? true,
    );

    /// Update state
    final updatedSchedules = state.schedules.toList()
      ..add(newSchedule)
      ..sort((a, b) => a.time.compareTo(b.time));
    
    state = state.copyWith(schedules: updatedSchedules);
    
    // Update scheduled notifications
    await _schedulerService.updateAllSchedules(updatedSchedules);
  }

  Future<void> updateSchedule(
    NotificationSchedule updatedSchedule,
    int index,
  ) async {
    await _ready;

    final updatedSchedules = state.schedules.toList()
      ..removeAt(index)
      ..add(updatedSchedule)
      ..sort((a, b) => a.time.compareTo(b.time));
    
    state = state.copyWith(schedules: updatedSchedules);
    
    // Update scheduled notifications
    await _schedulerService.updateAllSchedules(updatedSchedules);
  }

  Future<void> removeSchedule(int index) async {
    await _ready;

    final updatedSchedules = state.schedules.toList()
      ..removeAt(index)
      ..sort((a, b) => a.time.compareTo(b.time));
    
    state = state.copyWith(schedules: updatedSchedules);
    
    // Update scheduled notifications
    await _schedulerService.updateAllSchedules(updatedSchedules);
  }
}
