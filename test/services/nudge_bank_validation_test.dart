import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:nlp_digitox/core/services/nudge_bank_service.dart';

/// Pins the three parts of Digitox Buddy that decide *what the user sees*, and
/// where a silent regression is worst:
///
///  * `NudgeInputs.sentiment` — the blend that drives tone selection. Getting
///    this wrong either over-weights mood (usage stops mattering, which was the
///    original bug) or ignores mood entirely.
///  * `NudgeBankService.tonesFor` — the low-mood safety rule. A regression here
///    means a struggling user gets roasted.
///  * `NudgeBankService.validate` — the gate between an LLM reply and a lock
///    screen. A regression here means a raw `{token}` or a banned term reaches
///    the user.
void main() {
  NudgeInputs inputs({
    double? usageScore,
    double? dailyScore,
    double? moodScore,
    bool moodAllowed = true,
    int streakDays = 0,
  }) =>
      NudgeInputs(
        goalSec: 7200,
        roastLevel: NudgeLevel.playful,
        maxPerDay: 4,
        quietStartMin: -1,
        quietEndMin: -1,
        enabled: true,
        memes: false,
        moodAllowed: moodAllowed,
        usageScore: usageScore,
        dailyScore: dailyScore,
        moodScore: moodScore,
        streakDays: streakDays,
      );

  group('NudgeInputs.sentiment', () {
    test('usage alone drives sentiment when no mood is recorded', () {
      // The original bug: mood tracking on but nothing ever recorded left the
      // tone permanently neutral. Usage must now stand on its own.
      expect(inputs(usageScore: 0.8).sentiment, closeTo(0.8, 1e-9));
      expect(inputs(usageScore: -0.6).sentiment, closeTo(-0.6, 1e-9));
    });

    test('usage outweighs mood 60/40', () {
      expect(
        inputs(usageScore: 1.0, moodScore: 0.0).sentiment,
        closeTo(0.6, 1e-9),
      );
    });

    test('mood tracking off ignores the mood score entirely', () {
      final result = inputs(
        usageScore: 0.5,
        dailyScore: -1.0,
        moodAllowed: false,
      ).sentiment;

      expect(result, closeTo(0.5, 1e-9));
    });

    test('mood alone is used when usage cannot be derived', () {
      expect(inputs(dailyScore: 0.5).sentiment, closeTo(0.5, 1e-9));
    });

    test('no signals at all yields null, never a fabricated neutral', () {
      expect(inputs().sentiment, isNull);
    });
  });

  group('NudgeInputs.labelFor', () {
    test('maps the score to the word the prompt uses', () {
      expect(NudgeInputs.labelFor(null), 'unknown');
      expect(NudgeInputs.labelFor(-0.3), 'struggling');
      expect(NudgeInputs.labelFor(-0.25), 'struggling');
      expect(NudgeInputs.labelFor(0.0), 'strained');
      expect(NudgeInputs.labelFor(0.4), 'steady');
      expect(NudgeInputs.labelFor(0.9), 'thriving');
    });
  });

  group('NudgeBankService.tonesFor', () {
    test('a low-mood user may only receive companion', () {
      expect(
        NudgeBankService.tonesFor(-0.6, NudgeLevel.savage),
        const [NudgeTone.companion],
      );
    });

    test('roast is offered only when the user opted in', () {
      expect(
        NudgeBankService.tonesFor(0.2, NudgeLevel.savage),
        contains(NudgeTone.roast),
      );
      expect(
        NudgeBankService.tonesFor(0.2, NudgeLevel.gentle),
        isNot(contains(NudgeTone.roast)),
      );
    });
  });

  group('NudgeBankService.validate', () {
    final allTones = NudgeTone.values.toSet();

    Map<String, String?> line({
      String trigger = 'USAGE_80',
      String tone = 'playful',
      String title = 'Careful now',
      String body = 'You are at {pct}% of your goal.',
      String memeTop = '',
      String memeBottom = '',
      String template = '',
    }) =>
        {
          'trigger': trigger,
          'tone': tone,
          'title': title,
          'body': body,
          'memeTop': memeTop,
          'memeBottom': memeBottom,
          'memeTemplate': template,
        };

    List<Map<String, dynamic>> run(
      List<Map<String, String?>> items, {
      Set<String> templates = const {},
    }) =>
        NudgeBankService.validate(
          jsonEncode({'items': items}),
          allowedTones: allTones,
          allowedTemplates: templates,
        );

    test('accepts a valid line and every fillable token', () {
      final kept = run([
        line(body: '{pct}% in {topApp}, {minutes} min of {shortsMin}.'),
        line(body: 'You earned {points} points. {streak}-day streak!'),
        line(
          trigger: 'USAGE_50',
          body: '{pct}% already used and it is only {timeOfDay}.',
        ),
        line(
          trigger: 'EVENING_TASK_WIN',
          tone: 'celebrate',
          title: 'Takk se wapas!',
          body: 'Maut ko chhu ke takk se wapas! +{points} pts.',
        ),
        line(
          trigger: 'LATE_NIGHT_SCROLL',
          tone: 'playful',
          title: 'So ja bhai!',
          body: '{topApp} ({appCategory}) can wait till morning, it is {timeOfDay}.',
        ),
      ]);

      expect(kept, hasLength(5));
    });

    test('rejects an unknown token so no placeholder reaches the user', () {
      expect(run([line(body: '{unknownThing} happened')]), isEmpty);
    });

    test('rejects over-length copy that would overflow the notification', () {
      expect(run([line(title: 'x' * 37)]), isEmpty);
      expect(run([line(body: 'x' * 111)]), isEmpty);
    });

    test('rejects banned terms', () {
      expect(run([line(body: 'check out https://example.com')]), isEmpty);
      expect(run([line(title: 'you are worthless')]), isEmpty);
    });

    test('rejects unknown triggers and tones', () {
      expect(run([line(trigger: 'NOT_A_TRIGGER')]), isEmpty);
      expect(run([line(tone: 'sarcastic')]), isEmpty);
    });

    test('accepts the new achievement triggers', () {
      // Distinct bodies on purpose: identical copy is de-duplicated (see the
      // next test), so reusing one body here would only exercise the dedupe.
      final kept = run([
        line(
          trigger: 'POINTS_EARNED',
          tone: 'celebrate',
          title: 'Nice one',
          body: 'That is {points} points in the bank.',
        ),
        line(
          trigger: 'STREAK_MILESTONE',
          tone: 'celebrate',
          title: '{streak} days',
          body: 'A {streak}-day streak. Look at you.',
        ),
        line(
          trigger: 'STREAK_AT_RISK',
          tone: 'playful',
          title: 'Save the streak',
          body: '{streak} days on the line. Ten minutes left.',
        ),
      ]);

      expect(kept, hasLength(3));
      expect(
        kept.map((item) => item['trigger']),
        containsAll(<String>[
          'POINTS_EARNED',
          'STREAK_MILESTONE',
          'STREAK_AT_RISK',
        ]),
      );
    });

    test('an unbundled meme template is nulled, not dropped', () {
      final kept = run([line(template: 'not-bundled.png')]);

      expect(kept, hasLength(1));
      expect(kept.single['template'], isNull);
    });

    test('drops duplicate bodies so the same joke cannot repeat', () {
      expect(run([line(), line()]), hasLength(1));
    });
  });
}
