# Master plan: AI Analysis detail screens, data units, Wellbeing Report and Achievements errors

Checked against a fresh clone of `DraculaHub786/NLP-digitox`, branch `profilepic` @ `219ffa7` (Oct 12, 2026). Your six screenshots were read as evidence.

**Limits of this plan:** I read the code but could not run the app, Flutter, or Firebase. The Dart below is **not compiled**; run `flutter analyze` and `flutter test` after each task. Where a cause could not be proven from code alone it is marked **needs your check**, with the check.

No n8n change is needed for any of these tasks. (Badges depend on n8n having written `userId` on the badge documents; that is already covered in `TODO_N8N_FIXES.md`.)

---

## 0. Findings at a glance

| # | Your problem | Root cause | Confidence |
|---|---|---|---|
| 1 | Tips are cut off; you want detail screens for tips and sentiment | Tips render with `maxLines: 2` plus ellipsis inside a fixed 220 px card. The providers return only a bare `Map<String,double>` and `List<String>`, so no breakdown data reaches the UI. When either provider errors, the card shows an endless spinner instead of an error | Verified in code |
| 2 | Mobile data in MB, WiFi in GB | The same value (stored in **KB**) is formatted by **three different formulas**: glance (`/1024` as MB, `/1024/1024` as GB), statistics (same, different decimals and spacing) and `ExtInt.toData()` (KB/MB/GB, switches at 1024 MB). Mobile is hard-wired to MB and WiFi to GB | Verified in code |
| 3 | Wellbeing Report: "query requires an index" | `MonthlyWellbeingReportService.getAllReports` runs `orderBy(FieldPath.documentId, descending: true)` on `users/{uid}/monthly_wellbeing_reports`. A descending document-id order needs an index that does not exist. The UI text in your screenshot is the raw exception from `monthly_report_section.dart:102` | Query verified; index requirement matches the error you saw |
| 4 | Achievements: `permission-denied` on badges | The repo already has the matching rule (`allow list ... resource.data.userId == uid`) and the matching query (`where('userId', isEqualTo: uid)`). Because the rule is judged on the query's filter, not on stored documents, missing fields cannot cause this. The most likely cause is that **the rules in the repo were never published to Firebase** | Likely. **Needs your check** (Task 4) |
| 5 | Background card (screenshot 6) | "How the process last ended: stop com.nlp.digitox due to installPackage…" means the app was last stopped by a **reinstall** (a development install). This confirms that reinstalling from the IDE clears Accessibility and is not a bug. Cosmetic: the label and value are truncated | Verified from screenshot |

---

## Task 1: AI Analysis detail screens (P0)

### 1.1 Design
- Tap the **Sentiment** card -> `SentimentBreakdownScreen`. Tap the **Tips** card -> `AiTipsScreen`.
- "Real time" means: the screens watch the same live providers as the dashboard (usage updates flow in), show **"Updated 4 min ago"**, support **pull-to-refresh**, and show whether the numbers came from **AI** or from the **on-device estimate**.
- Both screens reuse `aiSentimentProvider` and `aiRecommendationsProvider`, so opening a screen does not trigger another AI call. Only the refresh action does.

### 1.2 What the Sentiment screen shows
1. The five scores as bars (Positive, Neutral, Negative, Anxious, Focused) with the dominant mood highlighted.
2. **What shaped today's score** (inputs): screen time vs goal (and the ratio), habit streak, habits completed today, tasks completed today. These are exactly the inputs `computeBaseSentiment` and the AI prompt use.
3. **Why this mood** in plain words, derived from the same rules as `computeBaseSentiment` (under goal boosts Positive/Focused; over 150% of goal boosts Anxious/Negative; streak of 3 or more and completed habits/tasks boost Positive/Focused).
4. A **7-day trend** from `SentimentPersistenceService.loadHistory()` and the existing `computeTrend()` headline.
5. A source chip: **AI analysis** or **Estimate (AI unavailable: reason)**, plus the last-updated time.

### 1.3 What the Tips screen shows
- Every tip in **full text** (no ellipsis), as numbered cards.
- A source chip and "Updated X ago".
- "Not helpful" action per tip (`SentimentPersistenceService.recordTipFeedback(tip, false)`; the app already stores this to steer future prompts, but nothing in the UI calls it today). Hide a tip locally after it is marked.
- A "Why these tips" line with the same inputs as above.

### 1.4 Code changes

**(a) `lib/core/services/ai_sentiment_service.dart`**: record where the last result came from (plain fields, no Riverpod, so no provider-modification rules):
```dart
enum AiSource { ai, cached, estimate }

// inside class AISentimentService:
  AiSource lastSentimentSource = AiSource.estimate;
  AiSource lastTipsSource = AiSource.estimate;
  DateTime? lastSentimentAt;
  DateTime? lastTipsAt;
  Object? lastSentimentError;
  Object? lastTipsError;
```

**(b) `lib/providers/ai_providers.dart`**: set those fields (three places in the sentiment provider, two in the tips provider) and expose the private helpers.
```dart
// aiSentimentProvider
//  - screenTimeGoal == null branch:     svc.lastSentimentSource = AiSource.estimate; svc.lastSentimentError = null; svc.lastSentimentAt = DateTime.now();
//  - cache-fresh branch (before return history.last.sentiments):  svc.lastSentimentSource = AiSource.cached;
//  - after a successful analyzeSentiment():  svc.lastSentimentSource = AiSource.ai; svc.lastSentimentError = null; svc.lastSentimentAt = DateTime.now();
//  - in the catch block:  svc.lastSentimentSource = AiSource.estimate; svc.lastSentimentError = e; svc.lastSentimentAt = DateTime.now();
// aiRecommendationsProvider: same with lastTipsSource / lastTipsError / lastTipsAt
// where svc = AISentimentService.instance
```
Add these public wrappers at the bottom of the file (the originals stay private so nothing else changes):
```dart
Future<int> loadCompletedHabitsToday() => _getCompletedHabitsToday();
Future<int> loadCompletedTasksToday() => _getCompletedTasksToday();
Future<int> loadCurrentStreak() => _getCurrentStreak();
Future<int?> loadScreenTimeGoalSeconds() => _loadScreenTimeGoalSeconds();
```
Also change `aiRecommendationsProvider` from `FutureProvider.autoDispose` to a plain `FutureProvider` (like the sentiment one): today the AI tips call is repeated every time the dashboard is rebuilt after being disposed, and opening the new detail screen would risk the same.

**(c) New `lib/providers/ai_analysis_detail_provider.dart`**
```dart
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:nlp_digitox/core/services/ai_sentiment_service.dart';
import 'package:nlp_digitox/core/services/sentiment_persistence_service.dart';
import 'package:nlp_digitox/core/utils/date_time_utils.dart';
import 'package:nlp_digitox/models/ai_analysis_models.dart';
import 'package:nlp_digitox/models/usage_model.dart';
import 'package:nlp_digitox/providers/ai_providers.dart';
import 'package:nlp_digitox/providers/usage/weekly_device_usage_provider.dart';
import 'package:nlp_digitox/core/extensions/ext_date_time.dart';

class SentimentInputs {
  const SentimentInputs({
    required this.screenTimeSec,
    required this.goalSec,
    required this.streakDays,
    required this.habitsCompleted,
    required this.tasksCompleted,
  });

  final int screenTimeSec;
  final int goalSec;           // 0 = no goal set
  final int streakDays;
  final int habitsCompleted;
  final int tasksCompleted;

  double get screenTimeHours => screenTimeSec / 3600;
  bool get hasGoal => goalSec > 0;
  double get ratio => hasGoal ? screenTimeSec / goalSec : 0;
}

class AnalysisMeta {
  const AnalysisMeta({required this.source, required this.updatedAt, this.failure});
  final AiSource source;
  final DateTime? updatedAt;
  final AiFailure? failure;   // why the estimate was used, when it was
}

/// Live inputs. Re-evaluates when today's usage changes.
final sentimentInputsProvider =
    FutureProvider.autoDispose<SentimentInputs>((ref) async {
  final usage = ref.watch(
    weeklyDeviceUsageProvider(dateToday.weekRange)
        .select((v) => v[dateToday] ?? const UsageModel()),
  );
  return SentimentInputs(
    screenTimeSec: usage.screenTime,
    goalSec: await loadScreenTimeGoalSeconds() ?? 0,
    streakDays: await loadCurrentStreak(),
    habitsCompleted: await loadCompletedHabitsToday(),
    tasksCompleted: await loadCompletedTasksToday(),
  );
});

final sentimentMetaProvider = Provider.autoDispose<AnalysisMeta>((ref) {
  ref.watch(aiSentimentProvider); // rebuild when a new result lands
  final s = AISentimentService.instance;
  return AnalysisMeta(
    source: s.lastSentimentSource,
    updatedAt: s.lastSentimentAt,
    failure: s.lastSentimentError == null ? null : classifyAiFailure(s.lastSentimentError!),
  );
});

final tipsMetaProvider = Provider.autoDispose<AnalysisMeta>((ref) {
  ref.watch(aiRecommendationsProvider);
  final s = AISentimentService.instance;
  return AnalysisMeta(
    source: s.lastTipsSource,
    updatedAt: s.lastTipsAt,
    failure: s.lastTipsError == null ? null : classifyAiFailure(s.lastTipsError!),
  );
});

final sentimentHistoryProvider =
    FutureProvider.autoDispose<List<SentimentSnapshot>>(
  (ref) => SentimentPersistenceService.instance.loadHistory(),
);

final sentimentTrendProvider = FutureProvider.autoDispose<SentimentTrend>(
  (ref) => SentimentPersistenceService.instance.computeTrend(),
);

/// Cooldown so a refresh button cannot hammer the AI API.
DateTime? _lastManualRefresh;
bool refreshAiAnalysis(WidgetRef ref, {Duration cooldown = const Duration(seconds: 30)}) {
  final now = DateTime.now();
  if (_lastManualRefresh != null && now.difference(_lastManualRefresh!) < cooldown) {
    return false;
  }
  _lastManualRefresh = now;
  AISentimentService.instance.clearSentimentCache();
  SentimentPersistenceService.instance.invalidateCache(); // see note below
  ref.invalidate(aiSentimentProvider);
  ref.invalidate(aiRecommendationsProvider);
  ref.invalidate(sentimentInputsProvider);
  return true;
}
```
Note on the cache: `aiSentimentProvider` returns the stored result if `isCacheFresh()` (1 hour). The dashboard's existing refresh icon only clears the in-memory cache and invalidates the provider, so within the hour it re-reads the stored snapshot and shows no change. Add to `SentimentPersistenceService`:
```dart
  /// Forces the next analysis to call the AI again.
  Future<void> invalidateCache() async {
    final prefs = await SharedPreferences.getInstance();
    await prefs.remove(_lastAnalysisKey);
  }
```
and `await` it in `refreshAiAnalysis` (make that function `Future<bool>`). The dashboard's refresh button should call `refreshAiAnalysis` too.

**(d) New helper `lib/core/utils/sentiment_explainer.dart`** (pure, easy to test): returns the list of "what shaped it" lines from `SentimentInputs`:
```dart
List<String> explainSentiment({
  required double screenTimeHours,
  required double goalHours,   // 0 when unset
  required int streakDays,
  required int habitsCompleted,
  required int tasksCompleted,
}) {
  final lines = <String>[];
  if (goalHours <= 0) {
    lines.add('No daily screen-time goal is set, so the app compares against a 1-hour reference. Set a goal in Wellbeing settings for sharper results.');
  } else {
    final pct = (screenTimeHours / goalHours * 100).round();
    if (pct < 100) {
      lines.add('Screen time is $pct% of your goal: this lifts Positive and Focused.');
    } else if (pct < 150) {
      lines.add('Screen time is $pct% of your goal: this leans Neutral.');
    } else {
      lines.add('Screen time is $pct% of your goal: this raises Anxious and Negative.');
    }
  }
  if (streakDays >= 3) lines.add('A $streakDays-day habit streak lifts Positive and Focused.');
  if (habitsCompleted > 0) lines.add('$habitsCompleted habit${habitsCompleted == 1 ? '' : 's'} completed today lift Positive and Focused.');
  if (tasksCompleted > 0) lines.add('$tasksCompleted task${tasksCompleted == 1 ? '' : 's'} completed today lift Positive and Focused.');
  if (lines.length == 1) lines.add('Complete a habit or task to move the scores.');
  return lines;
}
```
(These thresholds mirror `computeBaseSentiment` at ratio < 1.0, 1.0 to 1.5, and 1.5 or more. When the AI produced the numbers it also saw recent chat messages, themes and mood check-ins, so label this block **"Inputs used"** and show the source chip, rather than claiming it is the exact formula.)

**(e) New `lib/ui/screens/ai/sentiment_breakdown_screen.dart`** (use the same `ScaffoldShell` pattern as `chat_screen.dart` and `wellbeing_report_screen.dart`):
```dart
class SentimentBreakdownScreen extends ConsumerWidget {
  const SentimentBreakdownScreen({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final scheme = Theme.of(context).colorScheme;
    final sentiment = ref.watch(aiSentimentProvider);
    final inputs = ref.watch(sentimentInputsProvider);
    final meta = ref.watch(sentimentMetaProvider);
    final trend = ref.watch(sentimentTrendProvider);

    return ScaffoldShell(
      canGoBack: true,
      items: [
        NavbarItem(
          icon: FluentIcons.brain_circuit_20_regular,
          filledIcon: FluentIcons.brain_circuit_20_filled,
          titleText: 'Sentiment',
          actions: [
            IconButton(
              icon: const Icon(FluentIcons.arrow_clockwise_20_regular),
              onPressed: () async {
                final ok = await refreshAiAnalysis(ref);
                if (!ok && context.mounted) {
                  ScaffoldMessenger.of(context).showSnackBar(
                    const SnackBar(content: Text('Just refreshed. Try again in a moment.')),
                  );
                }
              },
            ),
          ],
          sliverBody: sentiment.when(
            loading: () => const SliverFillRemaining(
                child: Center(child: CircularProgressIndicator())),
            error: (e, _) => SliverFillRemaining(child: _RetryView(onRetry: () => refreshAiAnalysis(ref))),
            data: (scores) => SliverList.list(children: [
              _SourceChip(meta: meta),                          // AI / Estimate + "Updated 4 min ago"
              _ScoreBars(scores: scores, scheme: scheme),       // 5 bars, dominant highlighted
              inputs.maybeWhen(
                data: (i) => _InputsCard(inputs: i),            // explainSentiment(...) lines + the 4 input numbers
                orElse: () => const SizedBox.shrink(),
              ),
              trend.maybeWhen(
                data: (t) => _TrendCard(trend: t),              // t.headline + 7-day mini bars from t.history
                orElse: () => const SizedBox.shrink(),
              ),
            ]),
          ),
        ),
      ],
    );
  }
}
```
Build the private widgets with `SurfaceCard`. Reuse the icon and colour mapping from `sliver_ai_analysis.dart` (move it into a small shared `sentimentStyle(String label)` function in a new `lib/ui/screens/ai/sentiment_style.dart` so the card and the screen cannot drift). `_SourceChip` text: `meta.source == AiSource.ai` -> "AI analysis"; `cached` -> "AI analysis (cached)"; `estimate` -> "Estimate: ${meta.failure?.message ?? 'AI not used'}".

**(f) New `lib/ui/screens/ai/ai_tips_screen.dart`**
```dart
class AiTipsScreen extends ConsumerStatefulWidget {
  const AiTipsScreen({super.key});
  @override
  ConsumerState<AiTipsScreen> createState() => _AiTipsScreenState();
}

class _AiTipsScreenState extends ConsumerState<AiTipsScreen> {
  final _hidden = <String>{};

  @override
  Widget build(BuildContext context) {
    final tips = ref.watch(aiRecommendationsProvider);
    final meta = ref.watch(tipsMetaProvider);
    return ScaffoldShell(
      canGoBack: true,
      items: [
        NavbarItem(
          icon: FluentIcons.lightbulb_20_regular,
          filledIcon: FluentIcons.lightbulb_20_filled,
          titleText: 'Tips',
          actions: [ /* same refresh IconButton as the sentiment screen */ ],
          sliverBody: tips.when(
            loading: () => const SliverFillRemaining(child: Center(child: CircularProgressIndicator())),
            error: (e, _) => SliverFillRemaining(child: _RetryView(onRetry: () => refreshAiAnalysis(ref))),
            data: (list) {
              final visible = list.where((t) => !_hidden.contains(t)).toList();
              return SliverList.list(children: [
                _SourceChip(meta: meta),
                for (var i = 0; i < visible.length; i++)
                  SurfaceCard(
                    padding: const EdgeInsets.all(16),
                    child: Row(crossAxisAlignment: CrossAxisAlignment.start, children: [
                      CircleAvatar(radius: 12, child: Text('${i + 1}')),
                      const SizedBox(width: 12),
                      Expanded(child: StyledText(visible[i], fontSize: 14)),   // no maxLines: full text
                      IconButton(
                        tooltip: 'Not helpful',
                        icon: const Icon(FluentIcons.thumb_dislike_20_regular),
                        onPressed: () async {
                          await SentimentPersistenceService.instance.recordTipFeedback(visible[i], false);
                          setState(() => _hidden.add(visible[i]));
                        },
                      ),
                    ]),
                  ),
              ]);
            },
          ),
        ),
      ],
    );
  }
}
```
Share `_SourceChip` and `_RetryView` from a small `ai_screen_widgets.dart` file.

**(g) `lib/config/navigation/app_routes.dart`**: add next to `chatPath` (line ~54) and its map entry (line ~122):
```dart
  static const String sentimentBreakdownPath = '/ai/sentiment';
  static const String aiTipsPath = '/ai/tips';
  // in the routes map:
  sentimentBreakdownPath: (context) => const SentimentBreakdownScreen(),
  aiTipsPath: (context) => const AiTipsScreen(),
```

**(h) `lib/ui/screens/home/dashboard/sliver_ai_analysis.dart`**
- Sentiment `SurfaceCard`: add `onTap: () => Navigator.of(context).pushNamed(AppRoutes.sentimentBreakdownPath),` and a small `chevron_right` in the header row so it is clear the card is tappable. The existing refresh `InkWell` stays; its `onTap` swallows the tap, so it does not open the screen.
- Tips `SurfaceCard`: add `onTap: () => Navigator.of(context).pushNamed(AppRoutes.aiTipsPath),` and the same chevron.
- Tips list: show **at most 3** tips and keep `maxLines: 3` (cut lines are now acceptable because the full text is one tap away). Add a final line "See all tips" when `recommendations.length > 3`. Replace the nested `ListView.builder` (scrolling inside a fixed card) with a plain `Column` of the first 3, wrapped in `Expanded` plus `ClipRect`.
- **Error state:** replace the `error: (_, __) => _buildLoadingState(...)` branches with a small card ("Couldn't load your analysis. Tap to retry"), so a failed analysis no longer looks like an endless spinner.

### 1.5 Tests
- `test/core/utils/sentiment_explainer_test.dart`: ratio bands (80%, 120%, 180%), no goal set, streak, habits, tasks.
- `test/providers/ai_analysis_detail_provider_test.dart`: `refreshAiAnalysis` respects the cooldown (returns false inside 30 s); `AnalysisMeta` reflects `AiSource.estimate` with a failure.
- Widget test: the tips screen shows a long tip without an ellipsis (find the full string); "Not helpful" removes the tip.

### 1.6 Acceptance
Tapping Sentiment or Tips opens the new screen; a 200-character tip is fully visible; the source chip shows AI or Estimate; pull to refresh or the refresh button reloads (and is rate-limited); a failing analysis shows a retry card on the dashboard instead of a spinner.

---

## Task 2: One unit rule for mobile and WiFi data (P0)

### 2.1 Facts
Usage is stored in **KB**. The current display code:

| Place | File | Mobile | WiFi |
|---|---|---|---|
| Dashboard "Glance" | `modern_glance_cards.dart` 203, 208 | `/1024` -> "x.x MB" | `/1024/1024` -> "x.x GB" |
| Statistics tab | `tab_statistics.dart` 174, 186 | `/1024` -> "xMB" | `/1024/1024` -> "x.xGB" |
| Per-app and sliver cards | `ExtInt.toData()` in `ext_int.dart` (used by `sliver_usage_cards.dart`, `application_tile.dart`) | KB, MB or GB, switching at 1024 MB, two decimals for GB | same |

### 2.2 Rule
- Convert KB to MB (`/1024`).
- If the **rounded** MB value is below 1000: show **MB**. If it is 1000 or more: show **GB** (`MB / 1024`).
- Mobile and WiFi use the same function.
- Decimals: MB with one decimal below 100 MB (`0.4 MB`, `45.5 MB`), none from 100 to 999 (`250 MB`); GB with two decimals below 10 GB (`1.25 GB`), one decimal from 10 GB.
- Decide on the **rounded** value, so 999.96 MB becomes `1.00 GB`, never a 4-digit `1000 MB`.
- One cosmetic effect of switching at 1000 (as requested) while converting with 1024: 1000 MB shows as `0.98 GB`. If you prefer a seamless jump, set `kGbSwitchMb = 1024` (then the value jumps to `1.00 GB`). It is one constant.

### 2.3 Code

**New `lib/core/utils/data_size_format.dart`**
```dart
/// Usage figures are stored in kilobytes.
const int kGbSwitchMb = 1000;

class FormattedData {
  const FormattedData(this.value, this.unit);
  final String value;
  final String unit;
  String get text => '$value $unit';
}

FormattedData formatDataKb(int kb) {
  final mb = (kb < 0 ? 0 : kb) / 1024;
  final mbRounded = mb < 100 ? (mb * 10).round() / 10 : mb.roundToDouble();
  if (mbRounded < kGbSwitchMb) {
    return FormattedData(
      mb < 100 ? mbRounded.toStringAsFixed(1) : mbRounded.toStringAsFixed(0),
      'MB',
    );
  }
  final gb = mb / 1024;
  return FormattedData(gb < 10 ? gb.toStringAsFixed(2) : gb.toStringAsFixed(1), 'GB');
}

String formatDataKbText(int kb) => formatDataKb(kb).text;
```

**`lib/core/extensions/ext_int.dart`**: make `toData()` delegate so every screen follows the same rule:
```dart
  /// Generates data usage string from data in KBs, e.g. 45.5 MB, 250 MB, 1.25 GB.
  String toData() => formatDataKbText(this);
```
(add `import 'package:nlp_digitox/core/utils/data_size_format.dart';`). One visible effect: per-app tiles below 1 MB now show `0.4 MB` instead of `356 KB`. If you want to keep a KB tier for per-app rows only, keep a separate `toDataWithKb()`.

**`modern_glance_cards.dart`** (lines 203 and 208):
```dart
              value: formatDataKbText(mobileData),
...
              value: formatDataKbText(wifiData),
```
**`tab_statistics.dart`** (lines 174 and 186):
```dart
                value: formatDataKbText(usage.mobileData),
...
                value: formatDataKbText(usage.wifiData),
```
Check that the longest string (`10.5 GB`, `999 MB`) fits the three-card row in `tab_statistics.dart`; the cards already use `isCompact`, so use `FittedBox(fit: BoxFit.scaleDown)` around the value text if it wraps on 360 dp devices.

Also update `ai_sentiment_service.dart` lines 307-308: the AI prompt says `(x / 1024).toStringAsFixed(1) MB` for both; switch to `formatDataKbText(todayUsage.mobileData)` and `formatDataKbText(todayUsage.wifiData)` so the model and the user see the same numbers.

### 2.4 Tests: `test/core/utils/data_size_format_test.dart`

| Input (KB) | Expected |
|---|---|
| 0 | `0.0 MB` |
| 400 | `0.4 MB` |
| 46592 | `45.5 MB` |
| 256000 | `250 MB` |
| 999 * 1024 + 400 (999.4 MB) | `999 MB` |
| 1023 * 1024 | `1.00 GB` (at or above 1000 MB, so it is never shown as MB) |
| 1000 * 1024 | `0.98 GB` |
| 1024 * 1024 | `1.00 GB` |
| 1,500,000 | `1.43 GB` |
| 12 * 1024 * 1024 | `12.0 GB` |
| 1 KB below the switch (999.96 MB) | `0.98 GB`, never `1000 MB` |

### 2.5 Acceptance
Glance and Statistics show the same format for mobile and WiFi; a value of 1000 MB or more always reads in GB; no value ever shows a 4-digit MB number.

---

## Task 3: Wellbeing Report "query requires an index" (P0)

### 3.1 Cause
`MonthlyReport` loading calls `getAllReports(uid)` (`monthly_report_section.dart:77`), which runs:
```dart
.collection('users').doc(userId).collection('monthly_wellbeing_reports')
.orderBy(FieldPath.documentId, descending: true)
```
Ordering a collection by document id **descending** needs an index that is not created automatically. The error text is displayed raw (`_error = 'Could not load your monthly reports.\n$e'`, line 102).

The same pattern exists in `DailySentimentScoringService.getLatestScore` (`daily_sentiment_scoring_service.dart:324`, `orderBy(FieldPath.documentId, descending: true).limit(1)`). It has no caller today, but it would fail the same way.

### 3.2 Fix A (recommended): no index needed, works immediately for every user
There is one document per month, so reading them all and sorting in Dart is cheap and does not depend on a deployed index.

**`monthly_wellbeing_report_service.dart`** (`getAllReports`):
```dart
  Future<List<MonthlyReport>> getAllReports(String userId) async {
    final snapshot = await FirebaseFirestore.instance
        .collection('users')
        .doc(userId)
        .collection(_reportsCollection)
        .get();                                   // default order, no index needed
    final reports = snapshot.docs.map((doc) {
      final data = doc.data();
      return MonthlyReport(
        monthKey: doc.id,
        report: data['report'] as String? ?? '',
        generatedAt: (data['generatedAt'] as Timestamp?)?.toDate() ?? DateTime.now(),
        averageScore: (data['averageScore'] as num?)?.toDouble() ?? 0.0,
      );
    }).toList();
    return sortReportsNewestFirst(reports);
  }

  /// `yyyy-MM` keys sort correctly as strings.
  @visibleForTesting
  static List<MonthlyReport> sortReportsNewestFirst(List<MonthlyReport> reports) =>
      [...reports]..sort((a, b) => b.monthKey.compareTo(a.monthKey));
```
**`daily_sentiment_scoring_service.dart`** (`getLatestScore`): use the history query that already works:
```dart
  Future<double?> getLatestScore(String userId) async {
    final history = await get30DayHistory(userId);   // ascending by day, no index needed
    return history.isEmpty ? null : history.last.score;
  }
```
Both queries now use only automatic single-field indexes, so there is nothing to deploy.

### 3.3 Fix B (alternative, if you prefer the query as written)
Open the link in the error message while signed in as a project editor and click **Create index**, then wait until its status is *Enabled*. Afterwards export it into the repo so a fresh project or emulator does not lose it: `firebase firestore:indexes > firestore.indexes.json`. Until it is built, the screen keeps failing. Fix A is simpler and has no waiting.

### 3.4 Friendlier error text (`monthly_report_section.dart`, line 102 and line 126)
```dart
        debugPrint('Monthly reports load failed: $e');
        _error = 'We couldn\'t load your reports right now. Check your connection and try again.';
```
(keep the raw exception in the log only, so users never see console URLs).

### 3.5 Housekeeping
`firestore.indexes.json` currently contains only a `badges` index (`type`, `awardedAt`). No query in the app uses it any more (badges are queried by `userId` only). Leave it or remove it; it does no harm.

### 3.6 Tests
- `test/services/monthly_report_sort_test.dart`: `sortReportsNewestFirst` orders `2026-10`, `2026-09`, `2025-12` correctly and does not mutate its input.
- Manual: open Wellbeing Report; the Monthly AI Report card shows the newest report or the "no data yet" state, never the index message.

### 3.7 Acceptance
No `failed-precondition` text anywhere; the monthly card loads or shows a plain-language empty state.

---

## Task 4: Achievements `permission-denied` (P0)

### 4.1 What the repo already has
- `achievements_screen.dart` (lines 236 and 476) and `badge_celebration_service.dart` (line 27) query `collection('badges').where('userId', isEqualTo: uid)`.
- `firestore.rules` (line 269) allows `get` by id pattern and `list` when `resource.data.userId == request.auth.uid`.
- For a list query, Firestore checks the **query's filter** against the rule. A `where('userId' == uid)` query satisfies it whatever the stored documents contain. So a `permission-denied` from this query means the rule in the repo is **not the rule Firebase is running**.

### 4.2 The check and the fix (**needs your check**)
1. In Firebase console -> Firestore Database -> **Rules**: look at the published rules and their timestamp. If the `match /badges/{badgeId}` block has no `allow list` line, the repo rules were never deployed.
2. Deploy:
```
firebase use digital-detox-app-01
firebase deploy --only firestore:rules
```
Run it from the repo root (it reads `firestore.rules` through `firebase.json`). If the CLI reports a rules compile error, fix it first: an erroring deploy leaves the old rules live, which would explain the symptom. (I counted balanced braces and parentheses in the file but cannot compile it here.)
3. Reopen Achievements. The carousel should load or show "No badges yet".

### 4.3 If it is still denied after the console shows the new rules
- **Not signed in as the expected user:** log `FirebaseAuth.instance.currentUser?.uid` and compare it with the `userId` on the badge documents. The screen falls back from `currentUser?.userId` to the Firebase uid; if the first is a different identifier (for example a custom id), the query filters on the wrong value. Use the Firebase uid for this query.
- **App Check enforcement:** in Firebase console -> App Check, if Firestore enforcement is on and the debug build has no valid token, every read is denied. Register the debug token or turn enforcement off while testing.
- **Wrong project:** the error link in your screenshots points at `digital-detox-app-01`; confirm the app build's `google-services.json` is for the same project you deployed to.

### 4.4 If the error clears but the carousel is empty
That is a data problem, not a rules problem. Open one badge document in Firestore (`badges/{uid}_weekly_{weekId}`) and check it has the string field `userId`, plus `period`, `cycleLabel`, `title`, `imageUrl`, `earnedAt`. If fields are missing, run the one-off backfill from `TODO_N8N_FIXES.md` (section 2).

### 4.5 Make the message friendlier (both `achievements_screen.dart` error branches, lines ~246 and ~490)
```dart
if (badgeSnapshot.hasError) {
  debugPrint('Badges load failed: ${badgeSnapshot.error}');
  return StyledText("Couldn't load your badges right now. Pull down to try again.");
}
```
### 4.6 Acceptance
Achievements shows your earned badges or "No badges yet"; no Firestore error text on screen; the app-wide badge celebration listener (same query) stops logging permission errors.

---

## Task 5: Background health card polish (P2)

From screenshot 6: the heartbeat works ("4 min ago"), and the exit reason confirms a **reinstall** (`stop com.nlp.digitox due to installPackage…`). That matches the earlier explanation: a development reinstall clears Accessibility, so test the permission loop with an installed release build.

In `background_health_card.dart` (~line 307) map the raw reason to plain words and let it wrap:
```dart
String friendlyExitReason(String? raw) {
  if (raw == null || raw.isEmpty) return 'Not recorded';
  final r = raw.toLowerCase();
  if (r.contains('installpackage')) return 'App was reinstalled or updated';
  if (r.startsWith('user_requested')) return 'Force-stopped by you or the system';
  if (r.startsWith('signaled')) return 'Closed by the system or battery manager';
  if (r.startsWith('low_memory')) return 'Closed to free memory';
  if (r.startsWith('crash')) return 'App crashed';
  return raw;
}
```
Use `value: friendlyExitReason(exitReason)`, and allow two lines for labels and values in `HealthActionRow` and the key-value rows (`maxLines: 2`, `softWrap: true`). The `Manufacturer background li…` label is truncated for the same reason. Add a unit test for the mapping.

---

## Files to change

| File | Task |
|---|---|
| `lib/core/services/ai_sentiment_service.dart` | 1 (source fields), 2 (prompt units) |
| `lib/providers/ai_providers.dart` | 1 |
| `lib/core/services/sentiment_persistence_service.dart` | 1 (`invalidateCache`) |
| `lib/providers/ai_analysis_detail_provider.dart` (new) | 1 |
| `lib/core/utils/sentiment_explainer.dart` (new) | 1 |
| `lib/ui/screens/ai/sentiment_breakdown_screen.dart`, `ai_tips_screen.dart`, `ai_screen_widgets.dart`, `sentiment_style.dart` (new) | 1 |
| `lib/config/navigation/app_routes.dart` | 1 |
| `lib/ui/screens/home/dashboard/sliver_ai_analysis.dart` | 1 |
| `lib/core/utils/data_size_format.dart` (new) | 2 |
| `lib/core/extensions/ext_int.dart` | 2 |
| `lib/ui/screens/home/dashboard/modern_glance_cards.dart` | 2 |
| `lib/ui/screens/home/statistics/tab_statistics.dart` | 2 |
| `lib/core/services/monthly_wellbeing_report_service.dart` | 3 |
| `lib/core/services/daily_sentiment_scoring_service.dart` | 3 |
| `lib/ui/screens/settings/export/monthly_report_section.dart` | 3 |
| `lib/ui/screens/achievements/achievements_screen.dart` | 4 |
| Firebase console / CLI: deploy `firestore.rules` | 4 |
| `lib/ui/screens/settings/general/background_health_card.dart`, `background_health_rows.dart` | 5 |
| `test/...` (new, listed per task) | 1 to 5 |

## Order of work

1. **Task 4** first (about 10 minutes, no code if the rules were simply not deployed): run the deploy and reopen Achievements.
2. **Task 3** (small, self-contained code change).
3. **Task 2** (new formatter, four call-site edits, tests).
4. **Task 1** (the largest): providers and meta first, then the two screens, then the dashboard taps and error state.
5. **Task 5** polish.
6. After each task: `flutter analyze`, `flutter test`, then check the screen on a device.

## Risks and what I could not verify

- Not compiled or run. Expect small fixes (imports, a helper name).
- Task 4's cause is the most probable, not proven: check the Rules tab before changing code.
- Task 3's descending document-id index requirement matches the error you saw, but I cannot see your Firebase indexes. Fix A removes the dependency either way.
- Task 1 changes a provider from `autoDispose` to a kept-alive provider; confirm nothing relies on the tips being re-fetched when the dashboard reopens (manual refresh covers it).
- The per-app tiles change from KB to MB for tiny values (Task 2); say if you want a KB tier kept there.