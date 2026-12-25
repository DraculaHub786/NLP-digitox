package com.nlp.digitox.nudge

import android.content.Context
import android.util.Log
import com.nlp.digitox.helpers.storage.SharedPrefsHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * One nudge as generated ahead of time by the LLM and stored on the device.
 *
 * The text may contain live tokens — `{pct}`, `{minutes}`, `{goalHours}`,
 * `{topApp}`, `{shortsMin}` — which [fill] substitutes at send time, so a bank
 * generated this morning still reports tonight's numbers.
 */
data class NudgeLine(
    val id: String,
    val trigger: NudgeTrigger,
    val tone: NudgeTone,
    val title: String,
    val body: String,
    val memeTop: String,
    val memeBottom: String,
    val template: String?,
)

/** Everything the engine needs to decide *whether* and *how* to nudge. */
data class NudgeConfig(
    /** On by default — mirrors `NudgeBuddySettings.enabled` on the Dart side. */
    val enabled: Boolean = true,
    val roastLevel: Int = 1,
    val maxPerDay: Int = DEFAULT_MAX_PER_DAY,
    val memes: Boolean = true,
    val quietStartMin: Int = -1,
    val quietEndMin: Int = -1,
    val goalSec: Int = 0,
    /**
     * Latest mood score in `[-1, 1]`, or null when mood tracking is off or
     * nothing was ever recorded.
     *
     * Only a *refinement*: the primary sentiment is derived on-device from
     * screen usage (see [UsageSentiment]), so a user who never does a mood
     * check-in still gets a tone that matches their day.
     */
    val sentiment: Double? = null,
    /** Consecutive days finished under goal; feeds the streak triggers. */
    val streakDays: Int = 0,
) {
    companion object {
        const val DEFAULT_MAX_PER_DAY = 20
        const val HARD_MAX_PER_DAY = 20

        /** Roast levels, matching the Dart enum order. */
        const val LEVEL_OFF = 0
        const val LEVEL_GENTLE = 1
        const val LEVEL_PLAYFUL = 2
        const val LEVEL_SAVAGE = 3

        fun fromJson(raw: String): NudgeConfig = runCatching {
            val json = JSONObject(raw)
            NudgeConfig(
                enabled = json.optBoolean("enabled", true),
                roastLevel = json.optInt("level", LEVEL_GENTLE)
                    .coerceIn(LEVEL_OFF, LEVEL_SAVAGE),
                maxPerDay = json.optInt("maxPerDay", DEFAULT_MAX_PER_DAY)
                    .coerceIn(0, HARD_MAX_PER_DAY),
                memes = json.optBoolean("memes", true),
                quietStartMin = json.optInt("quietStartMin", -1),
                quietEndMin = json.optInt("quietEndMin", -1),
                goalSec = json.optInt("goalSec", 0).coerceAtLeast(0),
                sentiment = if (json.has("sentiment") && !json.isNull("sentiment")) {
                    json.optDouble("sentiment").takeUnless { it.isNaN() }
                } else {
                    null
                },
                streakDays = json.optInt("streakDays", 0).coerceAtLeast(0),
            )
        }.getOrElse { NudgeConfig() }
    }

    /**
     * Whether [epochMs] falls inside the user's quiet hours.
     *
     * A window whose start is *after* its end wraps past midnight — 22:30–07:00
     * is the normal shape here, not an error — so the wrap case is handled
     * explicitly instead of assuming start < end.
     */
    fun isQuiet(epochMs: Long): Boolean {
        if (quietStartMin < 0 || quietEndMin < 0) return false
        if (quietStartMin == quietEndMin) return false

        val cal = Calendar.getInstance().apply { timeInMillis = epochMs }
        val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)

        return if (quietStartMin < quietEndMin) {
            nowMin in quietStartMin until quietEndMin
        } else {
            nowMin >= quietStartMin || nowMin < quietEndMin
        }
    }
}

/**
 * Per-day delivery bookkeeping, reset the first time the engine runs on a new
 * calendar day.
 *
 * Kept separate from [NudgeConfig] because it changes on every send, and the
 * "each trigger at most once a day" guarantee depends on it surviving process
 * death.
 */
data class NudgeState(
    val dayKey: String = "",
    val sentToday: Int = 0,
    val lastSentAt: Long = 0L,
    val firedTriggers: Set<String> = emptySet(),
    val recentLineIds: List<String> = emptyList(),
    val snoozedUntil: Long = 0L,
) {
    companion object {
        /** How many past line ids to remember, so the same joke does not repeat. */
        private const val RECENT_LIMIT = 40

        fun fromJson(raw: String, expectedDayKey: String): NudgeState = runCatching {
            val json = JSONObject(raw)
            val storedDay = json.optString("day", "")
            // A different day means everything resets — that is the whole point
            // of storing the key rather than counting sends forever.
            if (storedDay != expectedDayKey) return NudgeState(dayKey = expectedDayKey)

            NudgeState(
                dayKey = storedDay,
                sentToday = json.optInt("sent", 0),
                lastSentAt = json.optLong("lastSentAt", 0L),
                firedTriggers = json.optJSONArray("fired")?.let { array ->
                    (0 until array.length()).mapNotNull { array.optString(it) }.toSet()
                } ?: emptySet(),
                recentLineIds = json.optJSONArray("recent")?.let { array ->
                    (0 until array.length()).mapNotNull { array.optString(it) }
                } ?: emptyList(),
                snoozedUntil = json.optLong("snoozedUntil", 0L),
            )
        }.getOrElse { NudgeState(dayKey = expectedDayKey) }

        fun rememberLine(existing: List<String>, id: String): List<String> =
            (listOf(id) + existing.filter { it != id }).take(RECENT_LIMIT)
    }

    fun toJson(): String = JSONObject().apply {
        put("day", dayKey)
        put("sent", sentToday)
        put("lastSentAt", lastSentAt)
        put("fired", JSONArray(firedTriggers.toList()))
        put("recent", JSONArray(recentLineIds))
        put("snoozedUntil", snoozedUntil)
    }.toString()
}

/**
 * Everything Digitox Buddy persists, in the app's existing `UniquePrefs` box.
 *
 * Why the bank lives on the device rather than being fetched at send time: a
 * nudge has to appear in under a second, offline, from a foreground service
 * with no Flutter engine attached. Generating a message bank ahead of time is
 * what makes that possible; [NudgeEngine] then only reads.
 */
object NudgeStore {
    private const val TAG = "Digitox.NudgeStore"

    private const val KEY_BANK = "nudgeBank"
    private const val KEY_BANK_AT = "nudgeBankGeneratedAt"
    private const val KEY_CONFIG = "nudgeConfig"
    private const val KEY_STATE = "nudgeState"

    /** Returns null when no bank has ever been generated. */
    fun generatedAt(context: Context): Long? =
        SharedPrefsHelper.getLong(context, KEY_BANK_AT, 0L).takeIf { it > 0L }

    fun saveBank(context: Context, raw: String, generatedAt: Long) {
        SharedPrefsHelper.putString(context, KEY_BANK, raw)
        SharedPrefsHelper.putLong(context, KEY_BANK_AT, generatedAt)
    }

    fun config(context: Context): NudgeConfig =
        NudgeConfig.fromJson(SharedPrefsHelper.getString(context, KEY_CONFIG, "{}"))

    fun saveConfig(context: Context, raw: String) {
        SharedPrefsHelper.putString(context, KEY_CONFIG, raw)
    }

    /** Updates just `goalSec` inside the persisted nudge config without clobbering other settings. */
    fun updateGoalSec(context: Context, goalSec: Int) {
        if (goalSec <= 0) return
        val existing = runCatching {
            JSONObject(SharedPrefsHelper.getString(context, KEY_CONFIG, "{}"))
        }.getOrElse { JSONObject() }
        existing.put("goalSec", goalSec)
        SharedPrefsHelper.putString(context, KEY_CONFIG, existing.toString())
    }

    fun state(context: Context, dayKey: String): NudgeState =
        NudgeState.fromJson(SharedPrefsHelper.getString(context, KEY_STATE, "{}"), dayKey)

    fun saveState(context: Context, state: NudgeState) {
        SharedPrefsHelper.putString(context, KEY_STATE, state.toJson())
    }

    /** `yyyy-MM-dd` in the device's own time zone — the user's day, not UTC's. */
    fun dayKey(epochMs: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = epochMs }
        return "%04d-%02d-%02d".format(
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH),
        )
    }

    /**
     * Picks the best unused line for [trigger] in [tone], falling back to any
     * unused line in that tone, then to the least-recently-used one.
     *
     * Returned lines are marked recent by the caller ([NudgeEngine]) so a burst
     * of same-day nudges cannot repeat a joke, while a small bank still keeps
     * working rather than going silent.
     */
    fun pick(
        context: Context,
        trigger: NudgeTrigger,
        tone: NudgeTone,
        recentIds: List<String>,
    ): NudgeLine? {
        val all = allLines(context)
        if (all.isEmpty()) return null

        val recents = recentIds.toSet()
        val unused = all.filter { it.id !in recents }

        // 1. Exact trigger + tone, unseen.
        unused.firstOrNull { it.trigger == trigger && it.tone == tone }?.let { return it }
        // 2. Any unseen line in this tone — the tone is what the safety rules chose.
        unused.firstOrNull { it.tone == tone }?.let { return it }
        // 3. Exact trigger in any tone, unseen.
        unused.firstOrNull { it.trigger == trigger }?.let { return it }
        // 4. Everything has been used: reuse whatever fits the tone.
        return all.firstOrNull { it.tone == tone } ?: all.first()
    }

    private fun allLines(context: Context): List<NudgeLine> = runCatching {
        val raw = SharedPrefsHelper.getString(context, KEY_BANK, "")
        if (raw.isBlank()) return emptyList()

        val array = JSONObject(raw).optJSONArray("items") ?: return emptyList()
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val trigger = NudgeTrigger.fromWire(item.optString("trigger"))
                ?: return@mapNotNull null
            val tone = NudgeTone.fromWire(item.optString("tone"))
                ?: return@mapNotNull null
            val title = item.optString("title").trim()
            val body = item.optString("body").trim()
            if (title.isEmpty() || body.isEmpty()) return@mapNotNull null

            NudgeLine(
                id = item.optString("id").ifBlank { "${trigger.wire}_${tone.wire}_$index" },
                trigger = trigger,
                tone = tone,
                title = title,
                body = body,
                memeTop = item.optString("memeTop").trim(),
                memeBottom = item.optString("memeBottom").trim(),
                template = item.optString("template").takeIf { it.isNotBlank() },
            )
        }
    }.onFailure { Log.w(TAG, "allLines: unreadable bank (non-fatal)", it) }
        .getOrDefault(emptyList())
}
