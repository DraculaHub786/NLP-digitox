package com.nlp.digitox.nudge

import android.app.usage.UsageStatsManager
import android.content.Context
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.nlp.digitox.enums.DndWakeLock
import com.nlp.digitox.helpers.device.NotificationChannels
import com.nlp.digitox.helpers.storage.SharedPrefsHelper
import com.nlp.digitox.helpers.usages.ScreenUsageHelper
import java.util.Calendar

/**
 * Decides whether a nudge should fire right now, and fires one.
 *
 * Called from the already-running tracker process (heartbeat, keep-alive tick,
 * device unlock) and from [notifyEvent] for one-off achievements — never from
 * Flutter. The whole point of generating the bank ahead of time is that delivery
 * needs no engine, no network and no user interaction.
 *
 * The guard order below is the design, and each check exists because skipping it
 * produces a specific, annoying bug:
 *
 *  1. Disabled, or the OS will not show notifications — nothing to do.
 *  2. Already at today's cap, snoozed, or inside the 45-minute gap — the spacing
 *     the settings screen promises.
 *  3. Quiet hours — the user asked not to be spoken to.
 *  4. A focus session or bedtime routine is running. DND is on *because of this
 *     app*, so posting here would contradict the product's own promise.
 *  5. No daily goal — the goal-relative triggers have no ratio, so they are
 *     skipped, but the goal-independent ones (morning, shorts binge, streak)
 *     still fire.
 */
object NudgeEngine {
    private const val TAG = "Digitox.NudgeEngine"

    /** Minimum spacing between any two *scheduled* nudges, whatever the trigger. */
    private const val MIN_GAP_MS = 45 * 60 * 1000L

    /** A 5-minute heartbeat must not re-walk the whole day's usage events. */
    private const val USAGE_CACHE_MS = 60 * 1000L

    /** Streak lengths worth celebrating. Beyond a year it is just noise. */
    private val MILESTONE_DAYS = setOf(3, 7, 14, 30, 60, 100, 180, 365)

    private var cachedUsageAt = 0L
    private var cachedUsageSec = 0L
    private var cachedTopApp = "your phone"
    private var cachedTopPkg = ""

    /**
     * Evaluates the current state and posts at most one scheduled nudge.
     *
     * @param forcedTrigger test/preview hook: fire this trigger now, bypassing
     *        the per-day "already fired" rule but keeping every safety guard.
     * @return true when a notification was actually posted.
     */
    fun evaluate(
        context: Context,
        now: Long = System.currentTimeMillis(),
        forcedTrigger: NudgeTrigger? = null,
    ): Boolean {
        val config = NudgeStore.config(context)

        if (!config.enabled && forcedTrigger == null) return false
        if (!notificationsAllowed(context)) return false
        if (forcedTrigger == null && config.isQuiet(now)) return false
        if (SharedPrefsHelper.getSetDndWakeLock(context, null) != DndWakeLock.NONE) return false

        val dayKey = NudgeStore.dayKey(now)
        val state = NudgeStore.state(context, dayKey)

        if (forcedTrigger == null) {
            if (state.sentToday >= config.maxPerDay) return false
            if (now < state.snoozedUntil) return false
            if (state.lastSentAt > 0L && now - state.lastSentAt < MIN_GAP_MS) return false
        }

        val usage = readUsage(context, now)
        val shortsMs = SharedPrefsHelper.getSetShortsScreenTimeMs(context, null)

        // A daily goal gives us a ratio; without one the goal-relative triggers
        // simply never fire (`pickTrigger` gates them on `hasGoal`) but the
        // goal-independent ones — MORNING, SHORTS_BINGE, STREAK_MILESTONE — still
        // do. Refusing to nudge at all when no goal was set is why the Buddy
        // stayed silent for anyone who had not configured one.
        val hasGoal = config.goalSec > 0 && usage != null
        val ratio = if (hasGoal) usage!!.totalSec.toDouble() / config.goalSec else 0.0

        val trigger = forcedTrigger
            ?: pickTrigger(
                ratio = ratio,
                hasGoal = hasGoal,
                shortsMs = shortsMs,
                hour = hourOf(now),
                streakDays = config.streakDays,
                fired = state.firedTriggers,
            )
            ?: return false

        return post(
            context = context,
            config = config,
            state = state,
            trigger = trigger,
            ratio = ratio,
            usedMinutes = (usage?.totalSec ?: 0L).div(60L).toInt(),
            topAppLabel = usage?.topAppLabel ?: "your phone",
            topAppPackage = usage?.topAppPackage ?: "",
            shortsMinutes = (shortsMs / 60_000L).toInt(),
            points = 0,
            streakDays = config.streakDays,
            now = now,
            markFired = forcedTrigger == null,
        )
    }

    /**
     * Fires one nudge for a specific event just reported by the UI layer — points
     * earned, or a streak milestone.
     *
     * Separate from [evaluate] because these carry their own numbers and must not
     * be blocked by "no daily goal set": earning 20 points deserves a reply
     * whether or not a screen-time goal was configured. Cap, snooze, quiet hours
     * and DND still apply.
     *
     * @return true when a notification was posted.
     */
    fun notifyEvent(
        context: Context,
        trigger: NudgeTrigger,
        points: Int = 0,
        streakDays: Int = 0,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        val config = NudgeStore.config(context)
        if (!config.enabled) return false
        if (!notificationsAllowed(context)) return false
        if (config.isQuiet(now)) return false
        if (SharedPrefsHelper.getSetDndWakeLock(context, null) != DndWakeLock.NONE) return false

        val dayKey = NudgeStore.dayKey(now)
        val state = NudgeStore.state(context, dayKey)

        if (state.sentToday >= config.maxPerDay) return false
        if (now < state.snoozedUntil) return false
        // Deliberately no MIN_GAP_MS: this is a reply to something the user just
        // did, and staying silent for 44 minutes reads as being ignored.

        val usage = readUsage(context, now)
        val ratio = if (config.goalSec > 0 && usage != null) {
            usage.totalSec.toDouble() / config.goalSec
        } else {
            0.0
        }
        val shortsMs = SharedPrefsHelper.getSetShortsScreenTimeMs(context, null)

        return post(
            context = context,
            config = config,
            state = state,
            trigger = trigger,
            ratio = ratio,
            usedMinutes = (usage?.totalSec ?: 0L).div(60L).toInt(),
            topAppLabel = usage?.topAppLabel ?: "your phone",
            topAppPackage = usage?.topAppPackage ?: "",
            shortsMinutes = (shortsMs / 60_000L).toInt(),
            points = points,
            streakDays = streakDays.coerceAtLeast(config.streakDays),
            now = now,
            markFired = false,
        )
    }

    /**
     * Chooses the tone, fills a line, posts it and records the send.
     *
     * Shared by both entry points so the safety rules cannot drift between a
     * scheduled nudge and an event one.
     */
    private fun post(
        context: Context,
        config: NudgeConfig,
        state: NudgeState,
        trigger: NudgeTrigger,
        ratio: Double,
        usedMinutes: Int,
        topAppLabel: String,
        topAppPackage: String = "",
        shortsMinutes: Int,
        points: Int,
        streakDays: Int,
        now: Long,
        markFired: Boolean,
    ): Boolean {
        // Primary sentiment comes from screen usage, which is always available;
        // the mood check-in, when the user allows it, only refines it. This is
        // the change that makes the funny/roast tone follow the actual day
        // instead of only ever reacting to chat mood.
        val usageSentiment = UsageSentiment.score(
            usageRatio = ratio,
            shortsMinutes = shortsMinutes,
            streakDays = streakDays,
        )
        val sentiment = blend(usageSentiment, config.sentiment)

        val selected = ToneSelector.select(
            roastLevel = config.roastLevel,
            sentiment = sentiment,
            usageRatio = ratio,
            trigger = trigger,
        )
        // "Roast off" means no jokes at the user's expense. Downgrade rather than
        // skip, so the nudge they asked for still arrives.
        val tone = if (selected == NudgeTone.ROAST &&
            config.roastLevel < NudgeConfig.LEVEL_PLAYFUL
        ) {
            NudgeTone.PLAYFUL
        } else {
            selected
        }

        val hour = hourOf(now)
        val signal = NudgeSituationMatcher.ContextSignal(
            trigger = trigger,
            tone = tone,
            hour = hour,
            ratio = ratio,
            topAppLabel = topAppLabel,
            topAppPackage = topAppPackage,
            shortsMinutes = shortsMinutes,
            streakDays = streakDays,
            points = points,
            recentLineIds = state.recentLineIds,
        )

        // Prefer the exact NLP-matched Bollywood meme card from our 18-sticker
        // deck when available; fall back to the LLM bank for fresh custom copy
        // that matches the exact trigger + tone and wasn't shown recently.
        val llmLine = NudgeStore.pick(context, trigger, tone, state.recentLineIds)
            ?.takeIf { it.trigger == trigger && it.tone == tone && it.id !in state.recentLineIds }
        val line = llmLine ?: NudgeSituationMatcher.pick(signal)

        val numbers = NudgeNumbers(
            pctOfGoal = (ratio * 100).toInt().coerceIn(0, 100),
            usedMinutes = usedMinutes,
            goalHours = config.goalSec / 3600.0,
            topAppLabel = topAppLabel,
            shortsMinutes = shortsMinutes,
            points = points,
            streakDays = streakDays,
            timeOfDay = signal.timeBucket.label,
            appCategory = signal.appCategory.label,
        )

        val filled = NudgeText.fill(line, numbers)
        if (!NudgeSafety.ok(filled)) {
            // Do not post garbage, and do not mark the trigger as fired: the next
            // tick may pick a different line that passes the filter.
            Log.w(TAG, "post: line rejected by safety filter, trigger=${trigger.wire}")
            return false
        }

        NudgeNotifier.post(context, filled, tone, config.memes)

        NudgeStore.saveState(
            context,
            state.copy(
                sentToday = state.sentToday + 1,
                lastSentAt = now,
                firedTriggers = if (markFired) {
                    state.firedTriggers + trigger.wire
                } else {
                    state.firedTriggers
                },
                recentLineIds = NudgeState.rememberLine(state.recentLineIds, line.id),
            ),
        )
        return true
    }

    /**
     * Blends the two sentiment sources.
     *
     * Usage dominates because it is always present and is the signal this product
     * is about; mood refines it because it knows things usage cannot. With no
     * mood recorded, usage stands alone — which is the fix for "the tone never
     * changed unless I did a mood check-in".
     */
    private fun blend(usage: Double?, mood: Double?): Double? = when {
        usage == null -> mood
        mood == null -> usage
        else -> (0.6 * usage) + (0.4 * mood)
    }

    /** Silences Buddy for the rest of today. Used by the notification's Snooze action. */
    fun snoozeToday(context: Context, now: Long = System.currentTimeMillis()) {
        val state = NudgeStore.state(context, NudgeStore.dayKey(now))
        val endOfDay = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
            set(Calendar.MILLISECOND, 999)
        }.timeInMillis

        NudgeStore.saveState(context, state.copy(snoozedUntil = endOfDay))
    }

    /**
     * Highest applicable trigger that has not fired today.
     *
     * Ordered most-severe first on purpose: a user whose process was dead at
     * 50 % and who comes back at 130 % should get the 130 % line, not a stale
     * "halfway there" message.
     */
    private fun pickTrigger(
        ratio: Double,
        hasGoal: Boolean,
        shortsMs: Long,
        hour: Int,
        streakDays: Int,
        fired: Set<String>,
    ): NudgeTrigger? = listOf(
        // Trigger the penalty/roast follow-up once usage passes 115% of the
        // user's daily goal (displayed capped at 100%, never "130%").
        NudgeTrigger.USAGE_130 to (hasGoal && ratio >= 1.15),
        NudgeTrigger.USAGE_100 to (hasGoal && ratio >= 1.0),
        NudgeTrigger.USAGE_80 to (hasGoal && ratio >= 0.8),
        NudgeTrigger.USAGE_50 to (hasGoal && ratio >= 0.5),
        NudgeTrigger.SHORTS_BINGE to (shortsMs >= NudgeTrigger.SHORTS_BINGE_THRESHOLD_MS),
        NudgeTrigger.LATE_NIGHT_SCROLL to ((hour >= 22 || hour <= 4) && (ratio >= 0.4 || shortsMs >= 10 * 60 * 1000L)),
        // "Under goal" only means something when a goal actually exists.
        NudgeTrigger.EVENING_WIN to (hasGoal && hour >= 20 && ratio < 1.0),
        // Late in the day with a real streak and a heavy day: about to be lost.
        NudgeTrigger.STREAK_AT_RISK to (hour >= 18 && streakDays >= 2 && ratio >= 0.5),
        NudgeTrigger.STREAK_MILESTONE to (streakDays in MILESTONE_DAYS),
        NudgeTrigger.MORNING to (hour in 7..10),
    ).firstOrNull { (trigger, hit) -> hit && trigger.wire !in fired }?.first

    private data class Usage(
        val totalSec: Long,
        val topAppLabel: String,
        val topAppPackage: String = "",
    )

    /**
     * Today's total screen time and the app that ate the most of it.
     *
     * Cached for [USAGE_CACHE_MS] because the heartbeat asks every five minutes
     * and each query walks the whole day's `UsageEvents`.
     *
     * Returns null when there is nothing to report — no usage-access permission,
     * or no events yet today. The caller treats that as "cannot nudge", which is
     * right: a nudge quoting a made-up number is worse than silence.
     */
    private fun readUsage(context: Context, now: Long): Usage? {
        if (cachedUsageAt > 0L && now - cachedUsageAt < USAGE_CACHE_MS) {
            return Usage(cachedUsageSec, cachedTopApp, cachedTopPkg)
        }

        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager
            ?: return null

        val perApp = try {
            ScreenUsageHelper.fetchAppUsageTodayTillNow(manager)
        } catch (t: Throwable) {
            Log.w(TAG, "readUsage: usage query failed (non-fatal)", t)
            return null
        }
        if (perApp.isEmpty()) return null

        val totalSec = perApp.values.sum()
        val topPkg = perApp.maxByOrNull { it.value }?.key ?: ""
        val label = if (topPkg.isNotEmpty()) appLabel(context, topPkg) else "your phone"

        cachedUsageAt = now
        cachedUsageSec = totalSec
        cachedTopApp = label
        cachedTopPkg = topPkg
        return Usage(totalSec, label, topPkg)
    }

    /** Human-readable app name, or the package itself when it is no longer installed. */
    private fun appLabel(context: Context, packageName: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault(packageName)

    private fun hourOf(epochMs: Long): Int =
        Calendar.getInstance().apply { timeInMillis = epochMs }.get(Calendar.HOUR_OF_DAY)

    private fun notificationsAllowed(context: Context): Boolean = runCatching {
        NotificationManagerCompat.from(context).areNotificationsEnabled()
    }.getOrDefault(false)

    /** The channel a given tone posts on, so settings can deep-link to it. */
    fun channelIdFor(tone: NudgeTone): String =
        if (tone == NudgeTone.COMPANION) {
            NotificationChannels.NUDGE_COMPANION
        } else {
            NotificationChannels.NUDGE_PLAYFUL
        }

    /**
     * Sentiment derived **only from screen usage**, in `[-1, 1]`, or null when
     * it cannot be derived (no goal, no usage access, or no events yet).
     *
     * Deliberately not blended with mood: the Dart side applies the same
     * 60/40 usage/mood blend that [blend] does here, so returning a blended
     * number would make it blend twice and quietly over-weight mood. One
     * formula, applied once, on whichever side has the inputs.
     */
    fun usageSentiment(context: Context, now: Long = System.currentTimeMillis()): Double? {
        val config = NudgeStore.config(context)
        if (config.goalSec <= 0) return null

        val usage = readUsage(context, now) ?: return null
        val shortsMs = SharedPrefsHelper.getSetShortsScreenTimeMs(context, null)
        return UsageSentiment.score(
            usageRatio = usage.totalSec.toDouble() / config.goalSec,
            shortsMinutes = (shortsMs / 60_000L).toInt(),
            streakDays = config.streakDays,
        )
    }
}
