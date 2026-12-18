import 'package:timezone/timezone.dart' as tz;

/// How long to wait before firing a reminder whose minute is already running.
///
/// `flutter_local_notifications` requires a future timestamp, and scheduling
/// for exactly `now` races the OS alarm registration.
const Duration immediateReminderDelay = Duration(seconds: 5);

/// Returns the next occurrence of the daily time [hour]:[minute] after [now].
///
/// Three cases, in order:
///  * the time is still ahead today        → fire at that time today;
///  * its minute is already running, i.e.  → fire in [immediateReminderDelay].
///    [now] is inside `[todayAt, todayAt + 1 minute)`. The old code compared
///    `todayAt` against `now` with seconds attached, treating the running
///    minute as "passed" and rolling the reminder to tomorrow — which is why
///    a schedule created by the "+" FAB (whose default time is `now`) produced
///    nothing at all for 24 hours;
///  * the time has genuinely passed today  → fire at that time tomorrow.
///
/// A repeating daily reminder (`DateTimeComponents.time`) only needs the first
/// occurrence to be right; the platform repeats it at this hour/minute.
tz.TZDateTime nextDailyOccurrence({
  required tz.TZDateTime now,
  required int hour,
  required int minute,
}) {
  final todayAt =
      tz.TZDateTime(tz.local, now.year, now.month, now.day, hour, minute);

  if (todayAt.isAfter(now)) return todayAt;
  if (now.isBefore(todayAt.add(const Duration(minutes: 1)))) {
    return now.add(immediateReminderDelay);
  }
  return todayAt.add(const Duration(days: 1));
}
