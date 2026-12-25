// Copyright (c) 2026 NLP digitox
//
// Turns the raw `ApplicationExitInfo` reason recorded by the native tracker
// into plain words for the background-health card.
//
// The raw values are Android's own strings (`USER_REQUESTED`,
// `REASON_...`/`signaled`, and the "stop <pkg> due to installPackage" text the
// platform writes when an app is replaced). They were printed verbatim, so the
// card showed `stop com.nlp.digitox due to installPackage` — accurate but not
// something a user can act on.

/// Maps a raw exit reason to a short, human sentence.
///
/// Returns `Not recorded` for null/empty input and passes anything it does not
/// recognise through unchanged, so an unseen reason is still visible rather
/// than silently swallowed.
String friendlyExitReason(String? raw) {
  if (raw == null || raw.trim().isEmpty) return 'Not recorded';
  final reason = raw.toLowerCase();

  if (reason.contains('installpackage')) {
    return 'App was reinstalled or updated';
  }
  if (reason.startsWith('user_requested')) {
    return 'Force-stopped by you or the system';
  }
  if (reason.startsWith('signaled')) {
    return 'Closed by the system or battery manager';
  }
  if (reason.startsWith('low_memory')) {
    return 'Closed to free memory';
  }
  if (reason.startsWith('crash')) {
    return 'App crashed';
  }
  if (reason.startsWith('anr')) {
    return 'Stopped after becoming unresponsive';
  }
  if (reason.startsWith('freezer')) {
    return 'Frozen by the system';
  }
  if (reason.startsWith('other')) {
    return 'Stopped for an unclear reason';
  }
  return raw;
}
