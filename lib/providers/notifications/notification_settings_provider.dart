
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
    await MethodChannelService.instance.updateNotificationSettings(state);
    
    // Initialize scheduler and update all schedules
    await _schedulerService.initialize();
    await _schedulerService.updateAllSchedules(state.schedules);

    /// Listen to provider and save changes to Isar database and platform service
    addListener(
      fireImmediately: false,
      (state) {
        _dao.saveNotificationSettings(state);
        MethodChannelService.instance.updateNotificationSettings(state);
      },
    );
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
