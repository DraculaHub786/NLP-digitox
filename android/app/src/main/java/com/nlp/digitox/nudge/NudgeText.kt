package com.nlp.digitox.nudge

import kotlin.math.roundToInt

/**
 * A nudge with its live numbers already substituted, ready to be posted.
 *
 * Kept as a separate type from [NudgeLine] so the notification builder cannot
 * accidentally post a raw `{pct}` to the user: filling is a required step.
 */
data class FilledNudge(
    val lineId: String,
    val title: String,
    val body: String,
    val memeTop: String,
    val memeBottom: String,
    val template: String?,
)

/** Live numbers from the device, substituted into a stored line at send time. */
data class NudgeNumbers(
    val pctOfGoal: Int,
    val usedMinutes: Int,
    val goalHours: Double,
    val topAppLabel: String,
    val shortsMinutes: Int,
    /** Points just earned, for [NudgeTrigger.POINTS_EARNED]; 0 otherwise. */
    val points: Int = 0,
    /** Streak length in days, for the streak triggers; 0 otherwise. */
    val streakDays: Int = 0,
)

/**
 * Substitutes the live tokens a generated line is allowed to contain.
 *
 * The bank is written hours earlier by an LLM, so anything numeric in it is a
 * placeholder rather than a fact. Filling here — from numbers read at this
 * instant — is what stops a morning bank from claiming "you're at 40 %" at
 * midnight.
 */
object NudgeText {
    fun fill(line: NudgeLine, numbers: NudgeNumbers): FilledNudge = FilledNudge(
        lineId = line.id,
        title = substitute(line.title, numbers),
        body = substitute(line.body, numbers),
        memeTop = substitute(line.memeTop, numbers),
        memeBottom = substitute(line.memeBottom, numbers),
        template = line.template,
    )

    private fun substitute(text: String, n: NudgeNumbers): String = text
        .replace("{pct}", n.pctOfGoal.toString())
        .replace("{minutes}", n.usedMinutes.toString())
        .replace("{goalHours}", formatHours(n.goalHours))
        .replace("{topApp}", n.topAppLabel)
        .replace("{shortsMin}", n.shortsMinutes.toString())
        .replace("{points}", n.points.toString())
        .replace("{streak}", n.streakDays.toString())

    /**
     * `2` for a whole number, `2.5` otherwise — "2.0 h" reads like a machine
     * wrote it, and the goal is often set on the half hour.
     */
    private fun formatHours(hours: Double): String {
        val rounded = (hours * 10).roundToInt() / 10.0
        return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString()
    }
}

/**
 * The last line of defence before a notification is posted.
 *
 * Three filters already ran before this point — the prompt rules, the Dart
 * validator, and the store's shape checks — but a message shown on a lock
 * screen is not a place to trust that an earlier stage was correct. This is
 * deliberately cheap and blunt: length caps so nothing can overflow the
 * notification, and a term blocklist covering self-harm, body image, slurs and
 * links, which no wellbeing nudge should ever contain.
 *
 * A rejected line is dropped rather than sanitised: silently blanking a word
 * would change what the LLM wrote, and there is always another line in the bank.
 */
object NudgeSafety {
    private const val MAX_TITLE = 60
    private const val MAX_BODY = 160
    private const val MAX_MEME = 60

    /**
     * Deliberately narrow: these are terms that are never acceptable in a
     * nudge, not a profanity filter. Over-blocking would leave the user with
     * silence, which is a worse outcome than a mildly cheeky message.
     */
    private val banned = Regex(
        "suicid|kill yourself|self[- ]?harm|\\bdie\\b|death|overdose|anorex|bulimi" +
            "|\\bfat\\b|ugly|worthless|depress|https?://|www\\.|#\\w",
        RegexOption.IGNORE_CASE,
    )

    fun ok(nudge: FilledNudge): Boolean {
        if (nudge.title.isBlank() || nudge.body.isBlank()) return false
        if (nudge.title.length > MAX_TITLE) return false
        if (nudge.body.length > MAX_BODY) return false
        if (nudge.memeTop.length > MAX_MEME || nudge.memeBottom.length > MAX_MEME) return false

        // A leftover token means the bank had one we do not know how to fill.
        if (Regex("\\{\\w+\\}")
                .containsMatchIn("${nudge.title} ${nudge.body} ${nudge.memeTop} ${nudge.memeBottom}")
        ) {
            return false
        }

        return !banned.containsMatchIn("${nudge.title} ${nudge.body} ${nudge.memeTop}")
    }
}

/**
 * Hand-written lines used when there is no generated bank yet.
 *
 * This is **the offline Buddy**: a brand-new install, a device with no Groq key
 * configured, or an install where the last LLM call failed all still need a
 * Buddy that is funny and encouraging rather than one that is silently mute
 * until the next successful generation.
 *
 * Every line carries its own meme captions and a template name, because the
 * thing users actually asked for is the *meme* reminder: an earlier version had
 * empty captions here, and `MemeRenderer` (correctly) refuses to draw a meme
 * with no text, so the picture never appeared in exactly the situation where it
 * mattered most. Template names are resolved against the files actually bundled
 * in `android/app/src/main/assets/memes/`; `MemeRenderer.render` falls back to
 * the first available template if a name is ever missing.
 *
 * Lines are varied per day (see [compose]) so the same morning does not get the
 * same joke twice.
 */
object NudgeFallback {

    /** One hand-written line, with its meme dress-up. */
    private class FallbackLine(
        val title: String,
        val body: String,
        val top: String,
        val bottom: String,
        val template: String,
    )

    private const val TEMPLATE_COUCH = "couch.png"
    private const val TEMPLATE_LATE_NIGHT = "late_night.png"

    // Only the two templates above ship in `assets/memes/` today. The commute /
    // desk lines reuse the couch picture rather than naming a file that is not
    // there: `MemeRenderer` silently falls back to the first template on a miss,
    // which is fine for the user but hides the gap. Dropping `commute.png` /
    // `desk.png` into the assets folder later is all these need.
    private const val TEMPLATE_COMMUTE = TEMPLATE_COUCH
    private const val TEMPLATE_DESK = TEMPLATE_COUCH

    private val lines: Map<Pair<NudgeTrigger, NudgeTone>, List<FallbackLine>> = mapOf(
        (NudgeTrigger.MORNING to NudgeTone.PLAYFUL) to listOf(
            FallbackLine(
                title = "New day, same thumb",
                body = "Fresh battery, fresh start. Spend the first hour on something that isn't a feed.",
                top = "DAY 1 OF NOT SCROLLING",
                bottom = "sounds fake but ok",
                template = TEMPLATE_DESK,
            ),
            FallbackLine(
                title = "Rise and shine",
                body = "Morning. The phone had all night to charge - did you?",
                top = "GOOD MORNING",
                bottom = "phone: fully charged. you: 14%",
                template = TEMPLATE_LATE_NIGHT,
            ),
        ),
        (NudgeTrigger.MORNING to NudgeTone.COMPANION) to listOf(
            FallbackLine(
                title = "Morning",
                body = "Whatever today looks like, I'm keeping an eye on the clock for you.",
                top = "MORNING",
                bottom = "one notification at a time",
                template = TEMPLATE_DESK,
            ),
        ),
        (NudgeTrigger.MORNING to NudgeTone.CELEBRATE) to listOf(
            FallbackLine(
                title = "You're up",
                body = "Day's already going your way. Let's keep it that way.",
                top = "UP AND AT 'EM",
                bottom = "early bird energy",
                template = TEMPLATE_DESK,
            ),
        ),
        (NudgeTrigger.USAGE_50 to NudgeTone.PLAYFUL) to listOf(
            FallbackLine(
                title = "Halfway",
                body = "Half your screen time is gone. {minutes} minutes. I'm just saying.",
                top = "HALFWAY THROUGH THE GOAL",
                bottom = "and it's not even lunch",
                template = TEMPLATE_COUCH,
            ),
            FallbackLine(
                title = "Halfway already",
                body = "{minutes} min down. The second half is where the scroll gets ambitious.",
                top = "50% OF GOAL",
                bottom = "we're fine. we're fine.",
                template = TEMPLATE_COMMUTE,
            ),
        ),
        (NudgeTrigger.USAGE_50 to NudgeTone.COMPANION) to listOf(
            FallbackLine(
                title = "Halfway there",
                body = "{minutes} minutes so far. Still a whole evening left for yourself.",
                top = "HALFWAY",
                bottom = "the day is still yours",
                template = TEMPLATE_COUCH,
            ),
        ),
        (NudgeTrigger.USAGE_50 to NudgeTone.CELEBRATE) to listOf(
            FallbackLine(
                title = "Nicely paced",
                body = "Half the goal spent by this point. Your future self approves.",
                top = "HALFWAY AND CRUISING",
                bottom = "unbothered. moisturized",
                template = TEMPLATE_DESK,
            ),
        ),
        (NudgeTrigger.USAGE_80 to NudgeTone.PLAYFUL) to listOf(
            FallbackLine(
                title = "Getting close",
                body = "{pct}% of your goal, mostly in {topApp}. Tread carefully.",
                top = "80% OF THE GOAL GONE",
                bottom = "tread carefully",
                template = TEMPLATE_COMMUTE,
            ),
            FallbackLine(
                title = "80% club",
                body = "You've used {pct}% of the goal. The last {minutes} minutes are the dangerous ones.",
                top = "80% OF GOAL",
                bottom = "{topApp} is calling again",
                template = TEMPLATE_COUCH,
            ),
        ),
        (NudgeTrigger.USAGE_80 to NudgeTone.ROAST) to listOf(
            FallbackLine(
                title = "Careful now",
                body = "{pct}% gone and {topApp} is doing numbers. Bold strategy.",
                top = "80% OF GOAL",
                bottom = "bold strategy, cotton",
                template = TEMPLATE_COUCH,
            ),
        ),
        (NudgeTrigger.USAGE_80 to NudgeTone.COMPANION) to listOf(
            FallbackLine(
                title = "Nearly there",
                body = "{pct}% of your goal used. Still time to coast gently to the finish.",
                top = "CLOSE TO THE GOAL",
                bottom = "gently does it",
                template = TEMPLATE_DESK,
            ),
        ),
        (NudgeTrigger.USAGE_100 to NudgeTone.PLAYFUL) to listOf(
            FallbackLine(
                title = "Goal reached",
                body = "That's your {goalHours} h. Everything past here is a choice.",
                top = "GOAL REACHED",
                bottom = "everything from here is a choice",
                template = TEMPLATE_LATE_NIGHT,
            ),
        ),
        (NudgeTrigger.USAGE_100 to NudgeTone.ROAST) to listOf(
            FallbackLine(
                title = "Goal: reached",
                body = "{minutes} minutes in. Your thumb is in better shape than my plan.",
                top = "DAILY GOAL? DONE.",
                bottom = "your thumb deserves a medal",
                template = TEMPLATE_COUCH,
            ),
        ),
        (NudgeTrigger.USAGE_100 to NudgeTone.COMPANION) to listOf(
            FallbackLine(
                title = "That's the goal",
                body = "{minutes} minutes today - right on budget. Anything more is yours to choose.",
                top = "GOAL REACHED",
                bottom = "no judgement, just checking in",
                template = TEMPLATE_COUCH,
            ),
        ),
        (NudgeTrigger.USAGE_130 to NudgeTone.ROAST) to listOf(
            FallbackLine(
                title = "Well past it",
                body = "{pct}% of the goal. {topApp} is basically your second home now.",
                top = "130% OF THE GOAL",
                bottom = "{topApp} has a spare key",
                template = TEMPLATE_LATE_NIGHT,
            ),
            FallbackLine(
                title = "Over budget",
                body = "{minutes} minutes. The screen is winning, and it isn't even trying.",
                top = "WELL PAST THE GOAL",
                bottom = "screen 1 - you 0",
                template = TEMPLATE_COUCH,
            ),
        ),
        (NudgeTrigger.USAGE_130 to NudgeTone.COMPANION) to listOf(
            FallbackLine(
                title = "Past your goal",
                body = "{minutes} minutes today. No judgement - just checking in.",
                top = "OVER THE GOAL",
                bottom = "tomorrow's a new day",
                template = TEMPLATE_COUCH,
            ),
        ),
        (NudgeTrigger.SHORTS_BINGE to NudgeTone.ROAST) to listOf(
            FallbackLine(
                title = "Shorts again",
                body = "{shortsMin} minutes of short videos. The algorithm is winning.",
                top = "SHORTS: {shortsMin} MIN",
                bottom = "the algorithm sends its regards",
                template = TEMPLATE_COMMUTE,
            ),
        ),
        (NudgeTrigger.SHORTS_BINGE to NudgeTone.PLAYFUL) to listOf(
            FallbackLine(
                title = "Shorts break",
                body = "{shortsMin} minutes of shorts today. Maybe stretch?",
                top = "{shortsMin} MIN OF SHORTS",
                bottom = "maybe stretch?",
                template = TEMPLATE_COMMUTE,
            ),
        ),
        (NudgeTrigger.EVENING_WIN to NudgeTone.CELEBRATE) to listOf(
            FallbackLine(
                title = "You did it",
                body = "Under your goal for the day. Quietly impressive.",
                top = "UNDER THE GOAL",
                bottom = "quietly impressive",
                template = TEMPLATE_LATE_NIGHT,
            ),
            FallbackLine(
                title = "Day won",
                body = "{minutes} minutes total and the goal still standing. Go enjoy your evening.",
                top = "UNDER THE GOAL",
                bottom = "evening, unlocked",
                template = TEMPLATE_COUCH,
            ),
        ),
        (NudgeTrigger.STREAK_MILESTONE to NudgeTone.CELEBRATE) to listOf(
            FallbackLine(
                title = "{streak} days strong",
                body = "{streak} days under your goal. That's not luck, that's a habit.",
                top = "{streak} DAY STREAK",
                bottom = "certified habit",
                template = TEMPLATE_DESK,
            ),
        ),
        (NudgeTrigger.STREAK_AT_RISK to NudgeTone.PLAYFUL) to listOf(
            FallbackLine(
                title = "{streak} days on the line",
                body = "Your {streak}-day streak is nearly out of time. One small win saves it.",
                top = "STREAK ALERT",
                bottom = "{streak} days need you",
                template = TEMPLATE_COMMUTE,
            ),
        ),
        (NudgeTrigger.POINTS_EARNED to NudgeTone.CELEBRATE) to listOf(
            FallbackLine(
                title = "+{points} points",
                body = "That's +{points} on the board. Stack them up.",
                top = "+{points} POINTS",
                bottom = "stack it up",
                template = TEMPLATE_DESK,
            ),
        ),
    )

    /** One line per (trigger, tone), rotated by the calendar day. */
    fun compose(trigger: NudgeTrigger, tone: NudgeTone): NudgeLine {
        val candidates = lines[(trigger to tone)]
            ?: lines[(trigger to NudgeTone.PLAYFUL)]
            ?: lines.entries.firstOrNull { it.key.second == tone }?.value
            ?: lines.values.first()

        val dayIndex = (System.currentTimeMillis() / DAY_MS).toInt()
        val picked = candidates[Math.floorMod(dayIndex, candidates.size)]

        return NudgeLine(
            id = "fallback_${trigger.wire}_${tone.wire}_${Math.floorMod(dayIndex, candidates.size)}",
            trigger = trigger,
            tone = tone,
            title = picked.title,
            body = picked.body,
            memeTop = picked.top,
            memeBottom = picked.bottom,
            template = picked.template,
        )
    }

    private const val DAY_MS: Long = 24 * 60 * 60 * 1000L
}
