package com.nlp.digitox.nudge

/**
 * The moments Digitox Buddy is allowed to speak.
 *
 * Each trigger fires at most once per day (tracked in [NudgeStore.state]), and
 * they are evaluated newest-severity-first: a user who crosses 130 % of their
 * goal gets the 130 % line, not the 50 % one they missed while the process was
 * dead.
 */
enum class NudgeTrigger(val wire: String) {
    /** Start of day, 07:00–10:00. */
    MORNING("MORNING"),

    /** Half the daily screen-time goal used up. */
    USAGE_50("USAGE_50"),

    /** 80 % of the goal — the "last stretch" nudge. */
    USAGE_80("USAGE_80"),

    /** Goal reached. */
    USAGE_100("USAGE_100"),

    /** Well past the goal. */
    USAGE_130("USAGE_130"),

    /** Short-form video time crossed [SHORTS_BINGE_THRESHOLD_MS]. */
    SHORTS_BINGE("SHORTS_BINGE"),

    /** After 20:00 with the day finished under goal. */
    EVENING_WIN("EVENING_WIN"),

    /** Completed a habit or task in the evening (17:00+) — dramatic comeback win. */
    EVENING_TASK_WIN("EVENING_TASK_WIN"),

    /** Active phone/shorts usage late at night (22:00–04:00). */
    LATE_NIGHT_SCROLL("LATE_NIGHT_SCROLL"),

    /**
     * The user just earned leaderboard points.
     *
     * Event-driven rather than schedule-driven: posted the moment Dart awards
     * the points, so it reuses the same generated bank and the same tone rules
     * as every other nudge instead of the flat "points earned" copy it replaced.
     * Always celebrated — praise cannot misfire.
     */
    POINTS_EARNED("POINTS_EARNED"),

    /** A habit or screen-time streak milestone was reached (7, 30, 100 days...). */
    STREAK_MILESTONE("STREAK_MILESTONE"),

    /**
     * The streak is about to break: one exists, the day is nearly over and
     * nothing has been completed. The one nudge allowed to nag, because it is
     * about to cost the user something they already built.
     */
    STREAK_AT_RISK("STREAK_AT_RISK");

    companion object {
        /** Twenty minutes of shorts in a day is a binge worth commenting on. */
        const val SHORTS_BINGE_THRESHOLD_MS: Long = 20 * 60 * 1000L

        fun fromWire(value: String?): NudgeTrigger? =
            entries.firstOrNull { it.wire == value?.trim()?.uppercase() }
    }
}

/** Delivery voice for one nudge. The wire value is what Dart sends in the bank. */
enum class NudgeTone(val wire: String) {
    /** Warm friend. Never roasts, never scolds about limits. */
    COMPANION("companion"),

    /** Light teasing about the phone habit. */
    PLAYFUL("playful"),

    /** Affectionate roast of the habit — never the person. */
    ROAST("roast"),

    /** Proud and silly, for finishing a day under the goal. */
    CELEBRATE("celebrate");

    companion object {
        fun fromWire(value: String?): NudgeTone? =
            entries.firstOrNull { it.wire == value?.trim()?.lowercase() }
    }
}

/**
 * Picks the tone for one nudge from the user's mood and usage.
 *
 * Deliberately a pure function with no Android types: this is the rule set that
 * decides whether a struggling user can be roasted, so it is the part that most
 * needs a unit test (`test/services/nudge_tone_selector_test.dart` pins the
 * cases below).
 *
 * The ordering is a safety contract, not a preference:
 *
 *  1. **Low mood always wins.** At [LOW_MOOD_THRESHOLD] or below, nothing later
 *     in the chain can escalate the tone — a user who is anxious or stressed
 *     never gets mocked for their screen time, whatever their roast level says.
 *  2. **Every achievement trigger is celebrated** — points, a streak milestone,
 *     or finishing the day under goal. Praise cannot misfire, so it is checked
 *     before the roast branch and never downgraded by anything except rule 1.
 *  3. **A streak at risk is encouraged, never mocked.** The user is already
 *     about to lose something; a roast there would be kicking someone on the
 *     way down. It can only be companion or playful.
 *  4. Roast needs both over-goal usage *and* an explicit opt-in level. "Savage"
 *     on a low-mood day still lands on [NudgeTone.COMPANION] because rule 1 ran
 *     first.
 */
object ToneSelector {
    /** Mood at or below this never receives anything harsher than companion. */
    const val LOW_MOOD_THRESHOLD = -0.25

    /** Roast level at or above which roasting is allowed at all. */
    private const val ROAST_MIN_LEVEL = 2

    /** Triggers that are purely good news, whatever the usage numbers say. */
    private fun isAchievement(trigger: NudgeTrigger): Boolean = when (trigger) {
        NudgeTrigger.POINTS_EARNED,
        NudgeTrigger.STREAK_MILESTONE,
        NudgeTrigger.EVENING_WIN,
        NudgeTrigger.EVENING_TASK_WIN,
        -> true

        else -> false
    }

    fun select(
        roastLevel: Int,
        sentiment: Double?,
        usageRatio: Double,
        trigger: NudgeTrigger,
    ): NudgeTone = when {
        sentiment != null && sentiment <= LOW_MOOD_THRESHOLD -> NudgeTone.COMPANION
        isAchievement(trigger) -> NudgeTone.CELEBRATE
        // About to lose a streak: support, never roast.
        trigger == NudgeTrigger.STREAK_AT_RISK -> NudgeTone.PLAYFUL
        usageRatio >= 1.0 && roastLevel >= ROAST_MIN_LEVEL -> NudgeTone.ROAST
        else -> NudgeTone.PLAYFUL
    }
}
