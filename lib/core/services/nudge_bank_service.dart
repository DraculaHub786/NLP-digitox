import 'dart:convert';

import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;
import 'package:nlp_digitox/config/api_keys.dart';
import 'package:nlp_digitox/core/services/method_channel_service.dart';

/// The moments Digitox Buddy may speak.
///
/// The `wire` value is the contract with `NudgeTrigger.kt`; neither side may
/// rename one without the other.
enum NudgeTrigger {
  morning('MORNING'),
  usage50('USAGE_50'),
  usage80('USAGE_80'),
  usage100('USAGE_100'),
  usage130('USAGE_130'),
  shortsBinge('SHORTS_BINGE'),
  eveningWin('EVENING_WIN'),

  /// A habit or task was completed in the evening (17:00+) — comeback win.
  eveningTaskWin('EVENING_TASK_WIN'),

  /// Active phone or shorts usage late at night (22:00–04:00).
  lateNightScroll('LATE_NIGHT_SCROLL'),

  /// Points were just awarded. Event-driven, fired from `ProductivityPointsService`.
  pointsEarned('POINTS_EARNED'),

  /// A streak milestone was reached.
  streakMilestone('STREAK_MILESTONE'),

  /// A real streak is about to break because today is nearly over and empty.
  streakAtRisk('STREAK_AT_RISK');

  const NudgeTrigger(this.wire);

  final String wire;
}

/// The delivery voices. Mirrors `NudgeTone.kt`.
enum NudgeTone {
  companion('companion'),
  playful('playful'),
  roast('roast'),
  celebrate('celebrate');

  const NudgeTone(this.wire);

  final String wire;
}

/// Roast levels, matching the native `NudgeConfig.LEVEL_*` constants.
abstract final class NudgeLevel {
  static const int off = 0;
  static const int gentle = 1;
  static const int playful = 2;
  static const int savage = 3;
}

/// Everything the bank generator knows about the user.
///
/// Deliberately coarse: labels and numbers only. Chat text is never included —
/// a notification generator has no business reading conversations.
@immutable
class NudgeInputs {
  const NudgeInputs({
    required this.goalSec,
    required this.roastLevel,
    required this.maxPerDay,
    required this.quietStartMin,
    required this.quietEndMin,
    required this.enabled,
    required this.memes,
    required this.moodAllowed,
    this.dailyScore,
    this.moodScore,
    this.usageScore,
    this.persona,
    this.moodLabel,
    this.yesterdayRatio,
    this.streakDays = 0,
    this.topApps = const [],
  });

  final int goalSec;
  final int roastLevel;
  final int maxPerDay;

  /// Minutes past midnight; `-1` when quiet hours are off.
  final int quietStartMin;
  final int quietEndMin;

  final bool enabled;
  final bool memes;

  /// Privacy gate: when mood tracking is off, no mood signal is used at all.
  final bool moodAllowed;

  /// Latest daily chat sentiment in `[-1, 1]`, or null when never scored.
  final double? dailyScore;

  /// Latest mood check-in in `[-1, 1]`, or null when never recorded.
  final double? moodScore;

  /// Sentiment derived **from screen usage** in `[-1, 1]`, or null when the
  /// daily goal is unset.
  ///
  /// This is the primary signal: it needs no privacy toggle, it exists on every
  /// install, and it is what the product is actually about. It mirrors the
  /// native `UsageSentiment` formula so the prompt and the tone rules agree.
  final double? usageScore;

  final String? persona;
  final String? moodLabel;

  /// Yesterday's screen time as a fraction of the goal — context, not a trigger.
  final double? yesterdayRatio;

  /// Consecutive days finished under goal.
  final int streakDays;

  /// App labels only, never package names.
  final List<String> topApps;

  /// Blended sentiment in `[-1, 1]` — usage first, mood as a refinement.
  ///
  /// Usage dominates because it is always present and is the signal the product
  /// is about; chat mood refines it because it knows things usage cannot. With
  /// no mood (tracking off, or nothing recorded) usage stands alone — which is
  /// the fix for "the tone never changed unless I did a mood check-in, and I
  /// never did".
  ///
  /// The mood half keeps its own 60/40 split: the daily score comes from a whole
  /// day of the user's own words, a check-in is a single tap.
  double? get sentiment {
    final mood = moodAllowed ? _blendedMood : null;
    final usage = usageScore;

    if (usage == null) return mood;
    if (mood == null) return usage;
    return (0.6 * usage) + (0.4 * mood);
  }

  /// Mood alone, or null when tracking is off or nothing was recorded.
  double? get _blendedMood {
    final daily = dailyScore;
    final mood = moodScore;
    if (daily == null) return mood;
    if (mood == null) return daily;
    return (0.6 * daily) + (0.4 * mood);
  }

  /// Coarse word for the prompt, matching `UsageSentiment.label` natively.
  static String labelFor(double? score) {
    if (score == null) return 'unknown';
    if (score <= -0.25) return 'struggling';
    if (score < 0.2) return 'strained';
    if (score < 0.6) return 'steady';
    return 'thriving';
  }
}

/// Generates and stores the message bank Digitox Buddy fires from.
///
/// The architecture is "generate ahead, fire natively":
///
///  * **Here (Dart, app open):** ask the LLM for a bank covering every trigger
///    and an appropriate tone, validate it hard, persist it on the device.
///  * **Native (no Flutter engine):** pick a line, fill live numbers, post.
///
/// The split exists because a nudge must appear in under a second, offline, from
/// a service with no engine attached — so nothing on the delivery path may touch
/// the network. It also means an LLM outage degrades to a stale bank rather than
/// to a notification that never arrives.
class NudgeBankService {
  NudgeBankService._();

  static final NudgeBankService instance = NudgeBankService._();

  /// How stale a bank may get before a refresh is attempted.
  ///
  /// Twelve hours means roughly two generations a day: enough to keep
  /// yesterday's context out of the copy, cheap enough not to hammer the API.
  static const Duration _maxAge = Duration(hours: 12);

  /// A bank smaller than this counts as a failed generation and is discarded.
  static const int _minAcceptableItems = 8;

  /// Tokens the native side can fill. Anything else is rejected, so a raw
  /// `{placeholder}` can never reach the user.
  static const Set<String> _allowedTokens = {
    '{pct}',
    '{minutes}',
    '{goalHours}',
    '{topApp}',
    '{shortsMin}',
    '{points}',
    '{streak}',
    '{timeOfDay}',
    '{appCategory}',
  };

  /// Terms that must never appear in a wellbeing nudge.
  ///
  /// Duplicated deliberately in `NudgeSafety.kt`: each side may run without the
  /// other having validated, and a lock-screen message is not a place to trust
  /// that an earlier stage was correct.
  static final RegExp _banned = RegExp(
    r'(suicid|kill yourself|self[- ]?harm|\bdie\b|death|overdose|anorex|bulimi'
    r'|\bfat\b|ugly|stupid|idiot|worthless|depress|https?:|www\.|#\w)',
    caseSensitive: false,
  );

  static final RegExp _anyToken = RegExp(r'\{\w+\}');

  /// Pushes the delivery config and, when the bank is stale or [force] is set,
  /// regenerates it.
  ///
  /// The config is always pushed — it is a handful of numbers, and the native
  /// side needs the *live* goal and mood, which change independently of the
  /// bank. Only the expensive part is conditional.
  Future<void> sync(NudgeInputs inputs, {bool force = false}) async {
    try {
      await MethodChannelService.instance.saveNudgeConfig(
        jsonEncode({
          'enabled': inputs.enabled,
          'level': inputs.roastLevel,
          'maxPerDay': inputs.maxPerDay,
          'memes': inputs.memes,
          'quietStartMin': inputs.quietStartMin,
          'quietEndMin': inputs.quietEndMin,
          'goalSec': inputs.goalSec,
          'sentiment': inputs.sentiment,
          'streakDays': inputs.streakDays,
        }),
      );

      if (!inputs.enabled || inputs.goalSec <= 0) return;
      if (!force && !await _isStale()) return;

      await _generate(inputs);
    } catch (error) {
      // A failed refresh must never surface to the user: the stored bank keeps
      // working, and the native fallback composer covers a first run.
      debugPrint('NudgeBankService.sync: $error');
    }
  }

  /// True when no bank exists, or the stored one is older than [_maxAge].
  Future<bool> _isStale() async {
    final ageMs = await MethodChannelService.instance.nudgeBankAgeMs();
    if (ageMs < 0) return true;
    return ageMs > _maxAge.inMilliseconds;
  }

  /// Asks the LLM for a bank, validates it, and stores it only when enough lines
  /// survived. One retry: a malformed JSON reply is common enough to be worth a
  /// second attempt and cheap enough not to loop on.
  Future<void> _generate(NudgeInputs inputs) async {
    final templates = await MethodChannelService.instance.getMemeTemplates();
    final tones = tonesFor(inputs.sentiment, inputs.roastLevel);
    final prompt = _buildPrompt(inputs, tones, templates);
    final reactionHint = await _reactionHint();

    for (var attempt = 0; attempt < 2; attempt++) {
      final raw = await _callModel('$prompt$reactionHint');
      if (raw == null || raw.isEmpty) continue;

      final items = validate(
        raw,
        allowedTones: tones.toSet(),
        allowedTemplates: templates.toSet(),
      );
      if (items.length < _minAcceptableItems) continue;

      await MethodChannelService.instance.saveNudgeBank(
        jsonEncode({
          'generatedAt': DateTime.now().millisecondsSinceEpoch,
          'items': items,
        }),
      );
      return;
    }

    debugPrint(
      'NudgeBankService._generate: kept the previous bank after two failed '
      'attempts',
    );
  }

  /// One sentence telling the model which tones this user actually responds to.
  ///
  /// The whole personalisation loop lives here: only aggregate tallies leave the
  /// device, and only as an adjective. No message text, nothing about the user.
  Future<String> _reactionHint() async {
    try {
      final decoded = jsonDecode(
        await MethodChannelService.instance.getNudgeReactions(),
      );
      if (decoded is! Map) return '';

      final liked = <String>[];
      final dismissed = <String>[];

      for (final entry in decoded.entries) {
        final value = entry.value;
        if (value is! Map) continue;
        final tone = '${entry.key}';
        final up = (value['liked'] as num?)?.toInt() ?? 0;
        final down = (value['dismissed'] as num?)?.toInt() ?? 0;
        if (up >= 3 && up > down) liked.add(tone);
        if (down >= 3 && down > up) dismissed.add(tone);
      }

      if (liked.isEmpty && dismissed.isEmpty) return '';

      final parts = <String>[
        if (liked.isNotEmpty) 'this user reacts well to ${liked.join(' and ')}',
        if (dismissed.isNotEmpty)
          'this user tends to dismiss ${dismissed.join(' and ')}',
      ];
      return '\nFEEDBACK: ${parts.join('; ')}. Lean into the first.';
    } catch (_) {
      return '';
    }
  }

  /// The tones this user may receive.
  ///
  /// Mirrors `ToneSelector.kt` so the model is never asked for a tone that could
  /// not be delivered:
  ///  * low mood means companion only — no playfulness beyond warmth;
  ///  * roast is only requested when the user opted into it.
  ///
  /// Exposed for the unit tests that pin the low-mood rule.
  @visibleForTesting
  static List<NudgeTone> tonesFor(double? sentiment, int roastLevel) {
    if (sentiment != null && sentiment <= -0.25) {
      return const [NudgeTone.companion];
    }

    return [
      NudgeTone.playful,
      if (roastLevel >= NudgeLevel.playful) NudgeTone.roast,
      NudgeTone.celebrate,
    ];
  }

  String _buildPrompt(
    NudgeInputs inputs,
    List<NudgeTone> tones,
    List<String> templates,
  ) {
    final triggerList = NudgeTrigger.values.map((t) => t.wire).join(', ');
    final toneList = tones.map((t) => t.wire).join(', ');
    final signals = jsonEncode({
      'persona': inputs.persona,
      'mood': inputs.moodLabel,
      // The blended score and its word, so the copy can match the day without
      // the model having to interpret a bare number.
      'sentiment': inputs.sentiment,
      'sentimentLabel': NudgeInputs.labelFor(inputs.sentiment),
      'usageSentiment': inputs.usageScore,
      'dailyGoalHours': (inputs.goalSec / 3600).toStringAsFixed(1),
      'yesterdayUsageVsGoal': inputs.yesterdayRatio,
      'streakDaysUnderGoal': inputs.streakDays,
      'topApps': inputs.topApps,
    });

    final memeRule = templates.isEmpty
        ? '- Omit memeTemplate entirely; no images are available.'
        : '- memeTemplate must be exactly one of: ${templates.join(', ')}';

    return '''
You write very short push notifications for a digital-wellbeing app. Reply with JSON only, no prose.

USER SIGNALS (labels and numbers only, no message content): $signals

TASK: for every trigger in [$triggerList] and every tone in [$toneList], write exactly 2 variants.

TRIGGER MEANING:
MORNING = start of day.
USAGE_50 / USAGE_80 = under 100% of daily goal already used (ALWAYS mention "{timeOfDay}" smartly, e.g. "{pct}% already used and it's only {timeOfDay} — take a rest").
USAGE_100 = exactly 100% goal reached (warn: give your device a rest or -20 points will be deducted).
USAGE_130 = past 100% goal (NEVER write numbers above 100%; say "100% passed" and note -20 points deducted with playful desi Bollywood meme humour like Hera Pheri style "tera toh game bajana padega").
SHORTS_BINGE = a lot of short-video time.
EVENING_WIN = the day finished under the goal.
EVENING_TASK_WIN = the user finished a task or habit after evening (17:00+) — dramatic comeback energy (e.g. "maut ko chhu ke takk se wapas aa gaya! +{points} pts").
LATE_NIGHT_SCROLL = active phone/video usage between 22:00 and 04:00 (pair with sleepy_owl.png: "so ja bhai").
POINTS_EARNED = the user just earned {points} leaderboard points for a good habit. Congratulate them and tie it to the streak or goal if it helps.
STREAK_MILESTONE = they reached a {streak}-day streak. Big it up.
STREAK_AT_RISK = they have a {streak}-day streak and the day is almost gone with little to show. Encourage them to save it — kind, never guilt-tripping.

MEME STYLE: Mix witty English with fun, safe Hinglish Bollywood meme energy matching the exact bundled templates: baburao_warning.png (100%/penalty), paresh_facepalm.png (repeated overuse/streak risk), raju_broke.png (quota empty), comeback_villain.png (EVENING_TASK_WIN), all_is_well.png (morning/50% calm), chatur_confused.png (chat/browser 50%), panic_clock.png (80%/streak risk), majnu_drama.png (social media), virus_timer.png (gaming), shorts_shock.png (shorts/reels binge), pushpa_swag.png (focus determination), sleepy_owl.png (LATE_NIGHT_SCROLL), munna_hug.png (low-mood support), circuit_support.png (friendly companion), chai_break.png (peaceful break), don_unstoppable.png (7+ day streak), happy_dance.png (under-goal win/small streak), celebrate_boss.png (POINTS_EARNED/EVENING_WIN).

SENTIMENT: "usageSentiment" and "sentiment" run from -1 to +1 and are derived from screen usage, refined by mood. Below -0.25 means the person is having a hard day: be warm, never tease.

TONES:
companion = warm friend, gentle humour, never scolds, never jokes about the user's feelings.
playful = light teasing about the phone habit.
roast = affectionate roast of the PHONE HABIT, never of the person, their body, their intelligence or their mental state.
celebrate = proud and a little silly.

RULES:
- title <= 36 characters, body <= 110 characters, memeTop and memeBottom <= 40 characters each.
- You may use ONLY these tokens, replaced with live numbers at send time: ${_allowedTokens.join(', ')}.
- No URLs, hashtags, emoji spam or profanity.
- Never mention death, self-harm, dieting, bodies, medication or diagnoses.
- Vary the wording between the two variants; be specific, not generic.
$memeRule

SCHEMA: {"items":[{"trigger":"USAGE_80","tone":"playful","title":"","body":"","memeTop":"","memeBottom":"","memeTemplate":""}]}
''';
  }

  /// Validates the model's reply and returns only the lines safe to store.
  ///
  /// This is what makes the feature trustworthy: everything the LLM produces is
  /// treated as untrusted input. Length caps keep the copy inside the
  /// notification layout, the token allow-list stops an unknown placeholder from
  /// reaching the user, and the term list screens out content that has no place
  /// in a wellbeing app. A bad template name is nulled rather than dropping the
  /// line — the words still work without a picture.
  @visibleForTesting
  static List<Map<String, dynamic>> validate(
    String rawJson, {
    required Set<NudgeTone> allowedTones,
    required Set<String> allowedTemplates,
  }) {
    final List<Map<String, dynamic>> result = [];

    try {
      final decoded = jsonDecode(rawJson);
      if (decoded is! Map || decoded['items'] is! List) return result;

      final seenBodies = <String>{};
      final allowedTriggerWires = NudgeTrigger.values.map((t) => t.wire).toSet();
      final allowedToneWires = allowedTones.map((t) => t.wire).toSet();

      for (final entry in (decoded['items'] as List)) {
        if (entry is! Map) continue;

        final trigger = '${entry['trigger'] ?? ''}'.trim().toUpperCase();
        final tone = '${entry['tone'] ?? ''}'.trim().toLowerCase();
        final title = '${entry['title'] ?? ''}'.trim();
        final body = '${entry['body'] ?? ''}'.trim();
        final memeTop = '${entry['memeTop'] ?? ''}'.trim();
        final memeBottom = '${entry['memeBottom'] ?? ''}'.trim();
        final template = '${entry['memeTemplate'] ?? ''}'.trim();

        if (!allowedTriggerWires.contains(trigger)) continue;
        if (!allowedToneWires.contains(tone)) continue;

        if (title.isEmpty || title.length > 36) continue;
        if (body.isEmpty || body.length > 110) continue;
        if (memeTop.length > 40 || memeBottom.length > 40) continue;

        final combined = '$title $body $memeTop $memeBottom';

        final hasUnknownToken = _anyToken
            .allMatches(combined)
            .any((match) => !_allowedTokens.contains(match.group(0)));
        if (hasUnknownToken) continue;

        if (_banned.hasMatch(combined)) continue;
        if (!seenBodies.add(body.toLowerCase())) continue;

        result.add({
          'id': '${trigger}_${tone}_${result.length}',
          'trigger': trigger,
          'tone': tone,
          'title': title,
          'body': body,
          'memeTop': memeTop,
          'memeBottom': memeBottom,
          // The native reader expects `template` (see NudgeStore.allLines).
          'template': allowedTemplates.contains(template) ? template : null,
        });
      }
    } catch (error) {
      debugPrint('NudgeBankService.validate: unparseable reply - $error');
      return const [];
    }

    return result;
  }

  /// Calls the model and returns the raw JSON string it produced.
  ///
  /// Returns null on any failure instead of throwing: the caller's contract is
  /// "keep the old bank", which is a perfectly valid outcome.
  Future<String?> _callModel(String prompt) async {
    final apiKey = ApiKeys.groqApiKey;
    if (apiKey.isEmpty) {
      debugPrint('NudgeBankService._callModel: no Groq key configured');
      return null;
    }

    try {
      final response = await http
          .post(
            Uri.parse('https://api.groq.com/openai/v1/chat/completions'),
            headers: {
              'Content-Type': 'application/json',
              'Authorization': 'Bearer $apiKey',
            },
            body: jsonEncode({
              'model': 'openai/gpt-oss-20b',
              'temperature': 0.9,
              'max_tokens': 4000,
              'reasoning_effort': 'low',
              'response_format': {'type': 'json_object'},
              'messages': [
                {
                  'role': 'system',
                  'content':
                      'You are a witty, kind wellbeing sidekick. Output valid '
                          'JSON only, matching the requested schema exactly.',
                },
                {'role': 'user', 'content': prompt},
              ],
            }),
          )
          .timeout(const Duration(seconds: 40));

      if (response.statusCode != 200) {
        debugPrint('NudgeBankService._callModel: HTTP ${response.statusCode}');
        return null;
      }

      final decoded = jsonDecode(response.body);
      return decoded['choices'][0]['message']['content'] as String?;
    } catch (error) {
      debugPrint('NudgeBankService._callModel: $error');
      return null;
    }
  }
}
