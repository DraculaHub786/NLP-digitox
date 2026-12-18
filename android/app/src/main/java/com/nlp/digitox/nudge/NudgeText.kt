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
 * Substitutes the five live tokens a generated line is allowed to contain.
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
 * This is a **fallback, not the feature**: it exists so a brand-new install, or
 * one where the LLM call failed, still gets a Buddy that speaks rather than one
 * that is silently mute until the next successful generation. The lines are
 * plain and unpersonalised on purpose — the warmth is supposed to come from the
 * generated bank, so no one should be tempted to treat this as the product.
 */
object NudgeFallback {
    private val lines: Map<Pair<NudgeTrigger, NudgeTone>, List<Pair<String, String>>> = mapOf(
        (NudgeTrigger.MORNING to NudgeTone.PLAYFUL) to listOf(
            "New day, same phone" to "You've got {goalHours} h before the scroll gremlins win. Go.",
        ),
        (NudgeTrigger.MORNING to NudgeTone.COMPANION) to listOf(
            "Morning" to "Whatever today looks like, I'm keeping an eye on the clock for you.",
        ),
        (NudgeTrigger.USAGE_50 to NudgeTone.PLAYFUL) to listOf(
            "Halfway" to "Half your screen time is gone. {minutes} minutes. I'm just saying.",
        ),
        (NudgeTrigger.USAGE_50 to NudgeTone.COMPANION) to listOf(
            "Halfway there" to "{minutes} minutes so far. Still a whole evening left for yourself.",
        ),
        (NudgeTrigger.USAGE_80 to NudgeTone.PLAYFUL) to listOf(
            "Getting close" to "{pct}% of your goal, mostly in {topApp}. Tread carefully.",
        ),
        (NudgeTrigger.USAGE_80 to NudgeTone.ROAST) to listOf(
            "Careful now" to "{pct}% gone and {topApp} is doing numbers. Bold strategy.",
        ),
        (NudgeTrigger.USAGE_100 to NudgeTone.PLAYFUL) to listOf(
            "Goal reached" to "That's your {goalHours} h. Everything past here is a choice.",
        ),
        (NudgeTrigger.USAGE_100 to NudgeTone.ROAST) to listOf(
            "Goal: reached" to "{minutes} minutes in. Your thumb is in better shape than my plan.",
        ),
        (NudgeTrigger.USAGE_130 to NudgeTone.ROAST) to listOf(
            "Well past it" to "{pct}% of the goal. {topApp} is basically your second home now.",
        ),
        (NudgeTrigger.USAGE_130 to NudgeTone.COMPANION) to listOf(
            "Past your goal" to "{minutes} minutes today. No judgement — just checking in.",
        ),
        (NudgeTrigger.SHORTS_BINGE to NudgeTone.ROAST) to listOf(
            "Shorts again" to "{shortsMin} minutes of short videos. The algorithm is winning.",
        ),
        (NudgeTrigger.SHORTS_BINGE to NudgeTone.PLAYFUL) to listOf(
            "Shorts break" to "{shortsMin} minutes of shorts today. Maybe stretch?",
        ),
        (NudgeTrigger.EVENING_WIN to NudgeTone.CELEBRATE) to listOf(
            "You did it" to "Under your goal for the day. Quietly impressive.",
        ),
    )

    fun compose(trigger: NudgeTrigger, tone: NudgeTone): NudgeLine {
        val entry = lines[(trigger to tone)]
            ?: lines.entries.firstOrNull { it.key.second == tone }?.value
            ?: lines.values.first()

        val (title, body) = entry.first()
        return NudgeLine(
            id = "fallback_${trigger.wire}_${tone.wire}",
            trigger = trigger,
            tone = tone,
            title = title,
            body = body,
            memeTop = "",
            memeBottom = "",
            template = null,
        )
    }
}
