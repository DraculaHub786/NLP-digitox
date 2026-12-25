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
    /** Human-readable time of day (`morning`, `afternoon`, `evening`, `late night`). */
    val timeOfDay: String = "",
    /** NLP-classified top app category (`social media`, `videos`, `gaming`, `chat`, `browsing`, `phone`). */
    val appCategory: String = "phone",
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
        .replace("{timeOfDay}", n.timeOfDay.ifBlank { "today" })
        .replace("{appCategory}", n.appCategory.ifBlank { "phone" })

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

    private const val TEMPLATE_BABURAO = "baburao_warning.png"
    private const val TEMPLATE_COMEBACK = "comeback_villain.png"
    private const val TEMPLATE_ALL_IS_WELL = "all_is_well.png"
    private const val TEMPLATE_PANIC = "panic_clock.png"
    private const val TEMPLATE_SHORTS = "shorts_shock.png"
    private const val TEMPLATE_CELEBRATE = "celebrate_boss.png"

    private val lines: Map<Pair<NudgeTrigger, NudgeTone>, List<FallbackLine>> = mapOf(
        (NudgeTrigger.MORNING to NudgeTone.PLAYFUL) to listOf(
            FallbackLine(
                title = "Uth ja, focus mode on!",
                body = "Fresh {timeOfDay}, phone fully charged. Spend this hour on real life, not reels.",
                top = "AAL IZZ WELL MORNING",
                bottom = "aaj scroll kam, kaam zyada",
                template = TEMPLATE_ALL_IS_WELL,
            ),
            FallbackLine(
                title = "Rise and shine",
                body = "Good {timeOfDay}! Your screen goal is {goalHours} h — let's protect it like a hero.",
                top = "DAY 1 OF NOT SCROLLING",
                bottom = "sounds fake but ok",
                template = TEMPLATE_ALL_IS_WELL,
            ),
        ),
        (NudgeTrigger.MORNING to NudgeTone.COMPANION) to listOf(
            FallbackLine(
                title = "Good {timeOfDay}",
                body = "Aal izz well! I'm keeping an eye on your {goalHours} h goal so you can stay present.",
                top = "AAL IZZ WELL",
                bottom = "one calm hour at a time",
                template = TEMPLATE_ALL_IS_WELL,
            ),
        ),
        (NudgeTrigger.MORNING to NudgeTone.CELEBRATE) to listOf(
            FallbackLine(
                title = "Hero entry",
                body = "Fresh {timeOfDay}, fresh energy. Go own the day before the feed does!",
                top = "UP AND AT 'EM",
                bottom = "main character morning",
                template = TEMPLATE_CELEBRATE,
            ),
        ),
        (NudgeTrigger.USAGE_50 to NudgeTone.PLAYFUL) to listOf(
            FallbackLine(
                title = "{pct}% already used!",
                body = "{pct}% already used and it's only {timeOfDay}. Take a short rest from {topApp}!",
                top = "{pct}% USED • IT'S ONLY {timeOfDay}",
                bottom = "aal izz well, thoda break le",
                template = TEMPLATE_ALL_IS_WELL,
            ),
            FallbackLine(
                title = "Halfway in {timeOfDay}",
                body = "{minutes} min down — {pct}% gone and {topApp} is warming up. Slow down champ!",
                top = "HALFWAY IN {timeOfDay}",
                bottom = "picture abhi baaki hai",
                template = TEMPLATE_ALL_IS_WELL,
            ),
        ),
        (NudgeTrigger.USAGE_50 to NudgeTone.COMPANION) to listOf(
            FallbackLine(
                title = "{pct}% used this {timeOfDay}",
                body = "{minutes} min so far. Still time to breathe and save the rest of your {timeOfDay}.",
                top = "AAL IZZ WELL",
                bottom = "take a quick screen break",
                template = TEMPLATE_ALL_IS_WELL,
            ),
        ),
        (NudgeTrigger.USAGE_50 to NudgeTone.CELEBRATE) to listOf(
            FallbackLine(
                title = "Nicely paced",
                body = "Only {pct}% used this {timeOfDay}. Smooth control — keep cruising!",
                top = "STEADY PACE • {pct}%",
                bottom = "boss level focus",
                template = TEMPLATE_CELEBRATE,
            ),
        ),
        (NudgeTrigger.USAGE_80 to NudgeTone.PLAYFUL) to listOf(
            FallbackLine(
                title = "Arey {pct}% gone!",
                body = "{pct}% already used and it's only {timeOfDay}. Give your phone a rest before -20 pts!",
                top = "AREY {pct}% GONE ALREADY?",
                bottom = "only {timeOfDay} • rest le le",
                template = TEMPLATE_PANIC,
            ),
            FallbackLine(
                title = "{pct}% used on {topApp}",
                body = "Last stretch! Rest now this {timeOfDay} or your 100% goal penalty kicks in.",
                top = "{pct}% OF GOAL USED",
                bottom = "{topApp} ko bye bol de",
                template = TEMPLATE_PANIC,
            ),
        ),
        (NudgeTrigger.USAGE_80 to NudgeTone.ROAST) to listOf(
            FallbackLine(
                title = "Danger zone: {pct}%",
                body = "{pct}% gone by {timeOfDay}, mostly {topApp}! Keep going and -20 pts are waiting.",
                top = "AREY KEHNA KYA CHAHTE HO",
                bottom = "{pct}% gone before dinner",
                template = TEMPLATE_PANIC,
            ),
        ),
        (NudgeTrigger.USAGE_80 to NudgeTone.COMPANION) to listOf(
            FallbackLine(
                title = "Almost at 100%",
                body = "{pct}% used this {timeOfDay}. A quick break now keeps your goal and points safe.",
                top = "NEARLY 100%",
                bottom = "gentle pause saves the day",
                template = TEMPLATE_ALL_IS_WELL,
            ),
        ),
        (NudgeTrigger.USAGE_100 to NudgeTone.PLAYFUL) to listOf(
            FallbackLine(
                title = "Oops! 100% goal reached",
                body = "100% of your {goalHours} h goal reached! Give your device a rest or -20 pts deducted.",
                top = "100% GOAL REACHED",
                bottom = "warna -20 points kat jayenge",
                template = TEMPLATE_BABURAO,
            ),
        ),
        (NudgeTrigger.USAGE_100 to NudgeTone.ROAST) to listOf(
            FallbackLine(
                title = "100% done — phone rakh!",
                body = "Oops! 100% goal reached ({minutes} min). Keep scrolling and -20 points go bye-bye!",
                top = "100% GOAL REACHED",
                bottom = "phone rakh warna -20 pts",
                template = TEMPLATE_BABURAO,
            ),
        ),
        (NudgeTrigger.USAGE_100 to NudgeTone.COMPANION) to listOf(
            FallbackLine(
                title = "100% goal reached",
                body = "You hit your {goalHours} h limit for today. Take a real break to protect your points.",
                top = "100% LIMIT HIT",
                bottom = "give your eyes a rest",
                template = TEMPLATE_BABURAO,
            ),
        ),
        (NudgeTrigger.USAGE_130 to NudgeTone.ROAST) to listOf(
            FallbackLine(
                title = "Tera game bajana padega!",
                body = "100% passed on {topApp}! -20 points deducted. Give your phone a rest right now!",
                top = "TERA TOH GAME BAJANA PADEGA",
                bottom = "-20 POINTS • PHONE RAKH DE",
                template = TEMPLATE_BABURAO,
            ),
            FallbackLine(
                title = "Game over: -20 points",
                body = "Over 100% ({minutes} min today). Babu Bhaiya says lock the screen now!",
                top = "YEH KYA KAR DIYA RE BABA",
                bottom = "-20 POINTS DEDUCTED",
                template = TEMPLATE_BABURAO,
            ),
        ),
        (NudgeTrigger.USAGE_130 to NudgeTone.PLAYFUL) to listOf(
            FallbackLine(
                title = "Tera game bajana padega!",
                body = "100% passed ({minutes} min). -20 points deducted — time to rest your eyes!",
                top = "TERA TOH GAME BAJANA PADEGA",
                bottom = "-20 POINTS • REST TIME",
                template = TEMPLATE_BABURAO,
            ),
        ),
        (NudgeTrigger.USAGE_130 to NudgeTone.COMPANION) to listOf(
            FallbackLine(
                title = "100% limit passed",
                body = "{minutes} min today (-20 points deducted). No stress — reset tomorrow morning.",
                top = "OVER 100% GOAL",
                bottom = "-20 pts • fresh start tomorrow",
                template = TEMPLATE_BABURAO,
            ),
        ),
        (NudgeTrigger.SHORTS_BINGE to NudgeTone.ROAST) to listOf(
            FallbackLine(
                title = "Shorts ne time double khaya",
                body = "{shortsMin} min of shorts! Reel scroll band kar, focus wapas la.",
                top = "25 DIN MEIN DOUBLE NAHI",
                bottom = "shorts ne {shortsMin} min khaya",
                template = TEMPLATE_SHORTS,
            ),
        ),
        (NudgeTrigger.SHORTS_BINGE to NudgeTone.PLAYFUL) to listOf(
            FallbackLine(
                title = "Shorts alert: {shortsMin} min",
                body = "{shortsMin} min of shorts this {timeOfDay}. Stretch kar le mere dost!",
                top = "{shortsMin} MIN OF SHORTS",
                bottom = "algorithm ko break do",
                template = TEMPLATE_SHORTS,
            ),
        ),
        (NudgeTrigger.EVENING_TASK_WIN to NudgeTone.CELEBRATE) to listOf(
            FallbackLine(
                title = "Takk se wapas aa gaya!",
                body = "Maut ko chhu ke takk se wapas! Finished your task this {timeOfDay} (+{points} pts).",
                top = "MAUT KO CHHU KE",
                bottom = "takk se wapas • +{points} pts",
                template = TEMPLATE_COMEBACK,
            ),
            FallbackLine(
                title = "Late comeback hero!",
                body = "Maut ko chhu ke takk se wapas aa gaya! +{points} pts locked in this {timeOfDay}.",
                top = "CLUTCH {timeOfDay} COMEBACK",
                bottom = "takk se wapas • +{points} pts",
                template = TEMPLATE_COMEBACK,
            ),
        ),
        (NudgeTrigger.EVENING_TASK_WIN to NudgeTone.COMPANION) to listOf(
            FallbackLine(
                title = "What a comeback!",
                body = "Finished strong this {timeOfDay} and earned +{points} pts. Proud of you!",
                top = "CLUTCH COMEBACK",
                bottom = "+{points} points earned",
                template = TEMPLATE_COMEBACK,
            ),
        ),
        (NudgeTrigger.EVENING_WIN to NudgeTone.CELEBRATE) to listOf(
            FallbackLine(
                title = "Mogambo khush hua!",
                body = "Under your {goalHours} h goal this {timeOfDay} ({minutes} min). True hero day!",
                top = "MOGAMBO KHUSH HUA",
                bottom = "under goal • asli hero",
                template = TEMPLATE_CELEBRATE,
            ),
            FallbackLine(
                title = "Day won like a boss",
                body = "{minutes} min total and goal still intact. Enjoy your {timeOfDay} guilt-free!",
                top = "UNDER THE GOAL",
                bottom = "{timeOfDay} unlocked",
                template = TEMPLATE_CELEBRATE,
            ),
        ),
        (NudgeTrigger.STREAK_MILESTONE to NudgeTone.CELEBRATE) to listOf(
            FallbackLine(
                title = "{streak}-day streak boss!",
                body = "{streak} days under your goal. Taareef karni padegi — unstoppable!",
                top = "{streak} DAY STREAK",
                bottom = "certified legend",
                template = TEMPLATE_CELEBRATE,
            ),
        ),
        (NudgeTrigger.STREAK_AT_RISK to NudgeTone.PLAYFUL) to listOf(
            FallbackLine(
                title = "Utha le re baba, streak!",
                body = "Your {streak}-day streak is on the line this {timeOfDay}. One small win saves it!",
                top = "STREAK KHATRE MEIN HAI",
                bottom = "ek win bachayega {streak} days",
                template = TEMPLATE_PANIC,
            ),
        ),
        (NudgeTrigger.POINTS_EARNED to NudgeTone.CELEBRATE) to listOf(
            FallbackLine(
                title = "Mogambo khush hua!",
                body = "+{points} points added to the board. Stack them up like a pro!",
                top = "+{points} POINTS",
                bottom = "mogambo khush hua",
                template = TEMPLATE_CELEBRATE,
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
