package com.nlp.digitox.nudge

import kotlin.math.min

/**
 * Derives a sentiment score in `[-1, +1]` from **screen usage**.
 *
 * Why this exists: the nudge engine's tone used to be driven only by chat mood,
 * so a user who never did a mood check-in — or who has mood tracking off — always
 * looked "neutral", and the funny/roast lines never adapted to how the day was
 * actually going. Screen usage is always available, needs no privacy toggle and
 * is the exact signal this product is about, so it becomes the primary sentiment
 * source. Chat mood, when present, refines it.
 *
 * The scale is symmetric by design:
 *
 * | Score | Label | Typical day |
 * |---|---|---|
 * | `+0.6 … +1.0` | thriving | well under goal, no binge |
 * | `+0.2 … +0.6` | steady | a normal day nearing half the goal |
 * | `-0.25 … +0.2` | strained | at or over goal |
 * | `-1.0 … -0.25` | struggling | well over goal, or a short-video binge |
 *
 * `-0.25` is deliberately the same threshold [ToneSelector.LOW_MOOD_THRESHOLD]
 * uses: crossing it means "this person is having a rough day", and the hard rule
 * then forbids roasting them whatever roast level they picked.
 *
 * A pure function with no Android types, so it is unit-testable and behaves
 * identically wherever it is called from.
 */
object UsageSentiment {
    /** Streak length at which the bonus saturates. */
    private const val STREAK_SATURATION_DAYS = 7.0

    /** Most a good streak may add. */
    private const val STREAK_BONUS = 0.2

    /** Most a short-video binge may subtract. */
    private const val SHORTS_PENALTY = 0.3

    /** Short-video minutes at which the penalty saturates. */
    private const val SHORTS_SATURATION_MIN = 60.0

    /**
     * @param usageRatio today's screen time divided by the daily goal, where
     *        `1.0` means the goal was exactly met. Values above 1 are normal.
     * @param shortsMinutes today's short-form video time.
     * @param streakDays consecutive days finished under the goal.
     * @return a score in `[-1, 1]`, or null when there is no usable ratio —
     *         inventing one would make the chosen tone lie.
     */
    fun score(
        usageRatio: Double,
        shortsMinutes: Int = 0,
        streakDays: Int = 0,
    ): Double? {
        if (!usageRatio.isFinite() || usageRatio < 0.0) return null

        // 0 % of goal => +1, 100 % of goal => -1, linear in between. The dominant
        // term on purpose: everything else only shades the result.
        val usage = 1.0 - (2.0 * usageRatio)

        val shorts = shortsMinutes.coerceAtLeast(0).toDouble()
        val shortsPenalty = SHORTS_PENALTY * min(shorts / SHORTS_SATURATION_MIN, 1.0)

        val streak = streakDays.coerceAtLeast(0).toDouble()
        val streakBonus = STREAK_BONUS * min(streak / STREAK_SATURATION_DAYS, 1.0)

        return (usage - shortsPenalty + streakBonus).coerceIn(-1.0, 1.0)
    }

    /**
     * Coarse label for the prompt, so the model is told how the day is going in
     * words as well as numbers. Never shown to the user as-is.
     */
    fun label(score: Double?): String = when {
        score == null -> "unknown"
        score <= -0.25 -> "struggling"
        score < 0.2 -> "strained"
        score < 0.6 -> "steady"
        else -> "thriving"
    }
}
