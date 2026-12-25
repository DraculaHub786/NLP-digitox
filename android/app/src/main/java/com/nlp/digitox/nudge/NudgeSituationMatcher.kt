package com.nlp.digitox.nudge

/**
 * Lightweight on-device NLP situation & timing matcher that pairs each nudge
 * moment with the exact best Bollywood-style meme sticker and dialogue.
 *
 * Instead of picking a flat line by trigger alone, every card declares its
 * ideal situation (trigger, time-of-day bucket, app category, usage ratio
 * window, minimum streak, and safe tone). At delivery time, [pick] classifies
 * the active app into a category, scores every safe card against live context,
 * and avoids recently sent cards so consecutive nudges feel sharp and varied.
 */
object NudgeSituationMatcher {

    enum class TimeBucket(val label: String) {
        MORNING("morning"),
        AFTERNOON("afternoon"),
        EVENING("evening"),
        LATE_NIGHT("late night");

        companion object {
            fun fromHour(hour: Int): TimeBucket = when (hour) {
                in 5..11 -> MORNING
                in 12..16 -> AFTERNOON
                in 17..20 -> EVENING
                else -> LATE_NIGHT
            }
        }
    }

    enum class AppCategory(val label: String) {
        SOCIAL("social media"),
        VIDEO("videos"),
        GAMING("gaming"),
        MESSAGING("chat"),
        BROWSER("browsing"),
        GENERAL("phone");

        companion object {
            private val socialTokens = setOf(
                "instagram", "insta", "facebook", "fb", "reddit", "snapchat",
                "threads", "twitter", "tiktok", "pinterest", "linkedin",
                "sharechat", "moj", "josh", "social",
            )
            private val videoTokens = setOf(
                "youtube", "netflix", "prime", "hotstar", "disney", "twitch",
                "vimeo", "mxplayer", "zee5", "sonyliv", "jiocinema", "reels",
                "shorts", "video", "stream",
            )
            private val gamingTokens = setOf(
                "game", "gaming", "pubg", "bgmi", "freefire", "cod", "valorant",
                "roblox", "minecraft", "clash", "candy", "ludo", "chess",
                "genshin", "subway", "fortnite", "brawl", "royale",
            )
            private val messagingTokens = setOf(
                "whatsapp", "telegram", "discord", "signal", "messenger",
                "wechat", "messages", "sms", "slack", "teams", "chat",
            )
            private val browserTokens = setOf(
                "chrome", "browser", "firefox", "brave", "edge", "opera", "safari",
            )

            private val splitRegex = Regex("[^a-z0-9]+")

            /** Classifies an app using tokenized label + package-name NLP matching. */
            fun classify(label: String, packageName: String = ""): AppCategory {
                val combined = "${label.lowercase()} ${packageName.lowercase()}"
                val tokens = combined.split(splitRegex).filter { it.isNotBlank() }.toSet()

                return when {
                    "free fire" in combined || "call of duty" in combined ||
                        tokens.any { it in gamingTokens } -> GAMING
                    tokens.any { it in socialTokens } ||
                        (label.trim().equals("x", ignoreCase = true)) -> SOCIAL
                    tokens.any { it in videoTokens } -> VIDEO
                    tokens.any { it in messagingTokens } -> MESSAGING
                    tokens.any { it in browserTokens } -> BROWSER
                    else -> GENERAL
                }
            }
        }
    }

    /** Context snapshot scored against the meme deck. */
    data class ContextSignal(
        val trigger: NudgeTrigger,
        val tone: NudgeTone,
        val hour: Int,
        val ratio: Double,
        val topAppLabel: String,
        val topAppPackage: String = "",
        val shortsMinutes: Int = 0,
        val streakDays: Int = 0,
        val points: Int = 0,
        val recentLineIds: List<String> = emptyList(),
    ) {
        val timeBucket: TimeBucket get() = TimeBucket.fromHour(hour)
        val appCategory: AppCategory get() = AppCategory.classify(topAppLabel, topAppPackage)
    }

    private data class MemeCard(
        val id: String,
        val triggers: Set<NudgeTrigger>,
        val tones: Set<NudgeTone>,
        val times: Set<TimeBucket> = emptySet(),
        val categories: Set<AppCategory> = emptySet(),
        val minRatio: Double = 0.0,
        val maxRatio: Double = 99.0,
        val minStreak: Int = 0,
        val title: String,
        val body: String,
        val top: String,
        val bottom: String,
        val template: String,
    )

    // 18 distinct custom Bollywood-inspired meme stickers mapped to 24+
    // situational & time-aware lines covering every trigger, mood, time of day
    // and app category.
    private val deck: List<MemeCard> = listOf(
        // 1. Morning — calm 3 Idiots "Aal izz well"
        MemeCard(
            id = "morning_all_is_well",
            triggers = setOf(NudgeTrigger.MORNING),
            tones = setOf(NudgeTone.PLAYFUL, NudgeTone.COMPANION),
            times = setOf(TimeBucket.MORNING),
            title = "Uth ja, focus mode on!",
            body = "Fresh {timeOfDay}, phone 100% charged. Spend the first hour on real life, not {appCategory}.",
            top = "AAL IZZ WELL MORNING",
            bottom = "aaj scroll kam, kaam zyada",
            template = "all_is_well.png",
        ),
        // 2. Morning — peaceful chai start
        MemeCard(
            id = "morning_chai_break",
            triggers = setOf(NudgeTrigger.MORNING),
            tones = setOf(NudgeTone.COMPANION, NudgeTone.CELEBRATE),
            times = setOf(TimeBucket.MORNING),
            title = "Chai pe charcha, phone pe nahi",
            body = "Good {timeOfDay}! Enjoy your cup first — your {goalHours} h budget stays fresh.",
            top = "CHAI FIRST, SCROLL LATER",
            bottom = "best {timeOfDay} start",
            template = "chai_break.png",
        ),
        // 3. Morning — hero entry celebrate
        MemeCard(
            id = "morning_hero_celebrate",
            triggers = setOf(NudgeTrigger.MORNING),
            tones = setOf(NudgeTone.CELEBRATE),
            times = setOf(TimeBucket.MORNING),
            title = "Hero entry unlocked!",
            body = "Great {timeOfDay} energy! Protect your {goalHours} h goal like a boss today.",
            top = "MAIN CHARACTER MORNING",
            bottom = "focus full power",
            template = "celebrate_boss.png",
        ),
        // 4. 50% used early in day — 3 Idiots calm check
        MemeCard(
            id = "usage50_all_is_well",
            triggers = setOf(NudgeTrigger.USAGE_50),
            tones = setOf(NudgeTone.PLAYFUL, NudgeTone.COMPANION),
            times = setOf(TimeBucket.MORNING, TimeBucket.AFTERNOON),
            maxRatio = 0.79,
            title = "{pct}% already used!",
            body = "{pct}% already used and it's only {timeOfDay}. Take a short rest from {topApp}!",
            top = "{pct}% USED • ONLY {timeOfDay}",
            bottom = "aal izz well, thoda break le",
            template = "all_is_well.png",
        ),
        // 5. 50% used on chat/messaging — Chatur confused
        MemeCard(
            id = "usage50_chatur_chat",
            triggers = setOf(NudgeTrigger.USAGE_50),
            tones = setOf(NudgeTone.PLAYFUL, NudgeTone.ROAST),
            categories = setOf(AppCategory.MESSAGING, AppCategory.BROWSER),
            title = "Arey kehna kya chahte ho?",
            body = "{pct}% gone this {timeOfDay} on {topApp} ({minutes} min)! Thoda pause le le.",
            top = "AREY KEHNA KYA CHAHTE HO",
            bottom = "{pct}% used in {timeOfDay}",
            template = "chatur_confused.png",
        ),
        // 6. 50% used on afternoon — peaceful chai break
        MemeCard(
            id = "usage50_chai_afternoon",
            triggers = setOf(NudgeTrigger.USAGE_50),
            tones = setOf(NudgeTone.COMPANION, NudgeTone.PLAYFUL),
            times = setOf(TimeBucket.AFTERNOON, TimeBucket.EVENING),
            title = "Chai break ka time hai",
            body = "{pct}% used this {timeOfDay} ({minutes} min). Stretch, sip chai, rest your eyes.",
            top = "CHAI BREAK TIME • {pct}%",
            bottom = "phone ko rest de de",
            template = "chai_break.png",
        ),
        // 7. 50% well paced celebrate
        MemeCard(
            id = "usage50_steady_celebrate",
            triggers = setOf(NudgeTrigger.USAGE_50),
            tones = setOf(NudgeTone.CELEBRATE),
            maxRatio = 0.79,
            title = "Nicely paced!",
            body = "Only {pct}% used by {timeOfDay}. Smooth discipline — keep cruising!",
            top = "STEADY PACE • {pct}%",
            bottom = "boss level control",
            template = "celebrate_boss.png",
        ),
        // 8. 80% warning — 3 Idiots panic clock
        MemeCard(
            id = "usage80_panic_clock",
            triggers = setOf(NudgeTrigger.USAGE_80),
            tones = setOf(NudgeTone.PLAYFUL, NudgeTone.ROAST),
            times = setOf(TimeBucket.MORNING, TimeBucket.AFTERNOON, TimeBucket.EVENING),
            minRatio = 0.8,
            maxRatio = 0.99,
            title = "Arey {pct}% gone already?",
            body = "{pct}% used and it's only {timeOfDay}! Rest now or 100% penalty (-20 pts) hits.",
            top = "AREY {pct}% GONE ALREADY?",
            bottom = "only {timeOfDay} • rest le le",
            template = "panic_clock.png",
        ),
        // 9. 80% social media drama — Majnu "Miracle!"
        MemeCard(
            id = "usage80_majnu_social",
            triggers = setOf(NudgeTrigger.USAGE_80, NudgeTrigger.USAGE_50),
            tones = setOf(NudgeTone.PLAYFUL, NudgeTone.ROAST),
            categories = setOf(AppCategory.SOCIAL),
            title = "Miracle! Miracle on {topApp}!",
            body = "{pct}% gone on {appCategory} this {timeOfDay} ({minutes} min)! Feed band kar de!",
            top = "MIRACLE! {topApp} ALERT",
            bottom = "{pct}% gone • feed ko bye",
            template = "majnu_drama.png",
        ),
        // 10. 80% gaming — Virus timer
        MemeCard(
            id = "usage80_virus_gaming",
            triggers = setOf(NudgeTrigger.USAGE_80, NudgeTrigger.USAGE_50, NudgeTrigger.USAGE_100),
            tones = setOf(NudgeTone.PLAYFUL, NudgeTone.ROAST),
            categories = setOf(AppCategory.GAMING),
            title = "Life is a race — game pause!",
            body = "{minutes} min on {topApp} ({pct}% used in {timeOfDay}). Match over, break start!",
            top = "LIFE IS A RACE, NOT {topApp}",
            bottom = "{pct}% used • pause kar de",
            template = "virus_timer.png",
        ),
        // 11. 80% determined pushback — Pushpa swag
        MemeCard(
            id = "usage80_pushpa_focus",
            triggers = setOf(NudgeTrigger.USAGE_80),
            tones = setOf(NudgeTone.PLAYFUL, NudgeTone.COMPANION),
            title = "Jhukega nahi main!",
            body = "{pct}% used this {timeOfDay}. Tell {topApp} 'not today' and save your points!",
            top = "JHUKEGA NAHI FOCUS",
            bottom = "{topApp} ko bol bye",
            template = "pushpa_swag.png",
        ),
        // 12. 100% reached — Baburao warning (penalty alert)
        MemeCard(
            id = "usage100_baburao_warning",
            triggers = setOf(NudgeTrigger.USAGE_100),
            tones = setOf(NudgeTone.PLAYFUL, NudgeTone.ROAST),
            minRatio = 1.0,
            title = "Oops! 100% goal reached",
            body = "100% of your {goalHours} h goal reached! Rest now or -20 points will be deducted.",
            top = "100% GOAL REACHED",
            bottom = "warna -20 points kat jayenge",
            template = "baburao_warning.png",
        ),
        // 13. 100% reached — Raju empty battery/time
        MemeCard(
            id = "usage100_raju_empty",
            triggers = setOf(NudgeTrigger.USAGE_100),
            tones = setOf(NudgeTone.COMPANION, NudgeTone.PLAYFUL),
            minRatio = 1.0,
            title = "100% quota khatam!",
            body = "{minutes} min today — time budget empty! Give your device a rest to keep points safe.",
            top = "TIME BUDGET: 0% LEFT",
            bottom = "give your eyes a rest",
            template = "raju_broke.png",
        ),
        // 14. Over 100% — Baburao iconic penalty line
        MemeCard(
            id = "usage130_baburao_penalty",
            triggers = setOf(NudgeTrigger.USAGE_130),
            tones = setOf(NudgeTone.ROAST, NudgeTone.PLAYFUL),
            minRatio = 1.0,
            title = "Tera game bajana padega!",
            body = "100% passed on {topApp}! -20 points deducted. Give your phone a rest right now!",
            top = "TERA TOH GAME BAJANA PADEGA",
            bottom = "-20 POINTS • PHONE RAKH DE",
            template = "baburao_warning.png",
        ),
        // 15. Over 100% exasperated — Paresh "Utha le re baba!"
        MemeCard(
            id = "usage130_paresh_overuse",
            triggers = setOf(NudgeTrigger.USAGE_130),
            tones = setOf(NudgeTone.ROAST, NudgeTone.PLAYFUL),
            times = setOf(TimeBucket.EVENING, TimeBucket.LATE_NIGHT),
            minRatio = 1.15,
            title = "Utha le re baba! -20 pts",
            body = "Over 100% ({minutes} min by {timeOfDay})! -20 points gone. Lock the screen bhai!",
            top = "UTHA LE RE BABA",
            bottom = "-20 POINTS DEDUCTED",
            template = "paresh_facepalm.png",
        ),
        // 16. Shorts / video binge — Hera Pheri facepalm shock
        MemeCard(
            id = "shorts_shock_reels",
            triggers = setOf(NudgeTrigger.SHORTS_BINGE),
            tones = setOf(NudgeTone.ROAST, NudgeTone.PLAYFUL),
            categories = setOf(AppCategory.VIDEO, AppCategory.SOCIAL),
            title = "Shorts ne time double khaya",
            body = "{shortsMin} min of shorts this {timeOfDay}! Reel scroll band kar, focus wapas la.",
            top = "25 DIN MEIN DOUBLE NAHI",
            bottom = "shorts ne {shortsMin} min khaya",
            template = "shorts_shock.png",
        ),
        // 17. Late-night scroll — sleepy owl (21:00–04:00)
        MemeCard(
            id = "late_night_sleepy_owl",
            triggers = setOf(NudgeTrigger.LATE_NIGHT_SCROLL, NudgeTrigger.USAGE_80, NudgeTrigger.USAGE_100, NudgeTrigger.USAGE_130),
            tones = setOf(NudgeTone.PLAYFUL, NudgeTone.COMPANION, NudgeTone.ROAST),
            times = setOf(TimeBucket.LATE_NIGHT),
            title = "So ja bhai, {timeOfDay} hai!",
            body = "{topApp} kal bhi rahega ({minutes} min today). Eyes band kar, recharge ho ja!",
            top = "SO JA BHAI • {timeOfDay}",
            bottom = "kal subah uthna bhi hai",
            template = "sleepy_owl.png",
        ),
        // 18. Evening task/habit completion — Kick dramatic comeback
        MemeCard(
            id = "evening_task_comeback",
            triggers = setOf(NudgeTrigger.EVENING_TASK_WIN),
            tones = setOf(NudgeTone.CELEBRATE, NudgeTone.PLAYFUL),
            times = setOf(TimeBucket.EVENING, TimeBucket.LATE_NIGHT),
            title = "Takk se wapas aa gaya!",
            body = "Maut ko chhu ke takk se wapas! Finished your task this {timeOfDay} (+{points} pts).",
            top = "MAUT KO CHHU KE",
            bottom = "takk se wapas • +{points} pts",
            template = "comeback_villain.png",
        ),
        // 19. Evening win under goal — Mogambo boss celebration
        MemeCard(
            id = "evening_win_mogambo",
            triggers = setOf(NudgeTrigger.EVENING_WIN),
            tones = setOf(NudgeTone.CELEBRATE),
            times = setOf(TimeBucket.EVENING, TimeBucket.LATE_NIGHT),
            minRatio = 0.5,
            maxRatio = 0.99,
            title = "Mogambo khush hua!",
            body = "Under your {goalHours} h goal this {timeOfDay} ({minutes} min). True hero day!",
            top = "MOGAMBO KHUSH HUA",
            bottom = "under goal • asli hero",
            template = "celebrate_boss.png",
        ),
        // 20. Evening win crushed under 50% — Happy dance party
        MemeCard(
            id = "evening_win_happy_dance",
            triggers = setOf(NudgeTrigger.EVENING_WIN),
            tones = setOf(NudgeTone.CELEBRATE),
            times = setOf(TimeBucket.EVENING, TimeBucket.LATE_NIGHT),
            maxRatio = 0.49,
            title = "Aaj toh party banti hai!",
            body = "Only {pct}% used by {timeOfDay}! You crushed today's goal like a legend.",
            top = "AAJ TOH PARTY BANTI HAI",
            bottom = "only {pct}% used today",
            template = "happy_dance.png",
        ),
        // 21. Points earned — swag celebrate
        MemeCard(
            id = "points_mogambo_celebrate",
            triggers = setOf(NudgeTrigger.POINTS_EARNED),
            tones = setOf(NudgeTone.CELEBRATE),
            title = "Mogambo khush hua!",
            body = "+{points} points on the board this {timeOfDay}. Stack them up like a pro!",
            top = "+{points} POINTS EARNED",
            bottom = "mogambo khush hua",
            template = "celebrate_boss.png",
        ),
        // 22. Big streak milestone (7+ days) — Don unstoppable
        MemeCard(
            id = "streak_don_unstoppable",
            triggers = setOf(NudgeTrigger.STREAK_MILESTONE),
            tones = setOf(NudgeTone.CELEBRATE),
            minStreak = 7,
            title = "{streak} days — unstoppable!",
            body = "Is streak ko todna mushkil hi nahi, namumkin hai! Keep dominating.",
            top = "{streak} DAY STREAK",
            bottom = "rokna namumkin hai",
            template = "don_unstoppable.png",
        ),
        // 23. Small streak milestone (3–6 days) — Happy dance
        MemeCard(
            id = "streak_small_dance",
            triggers = setOf(NudgeTrigger.STREAK_MILESTONE),
            tones = setOf(NudgeTone.CELEBRATE),
            title = "{streak}-day streak! Boom!",
            body = "{streak} days strong — taareef karni padegi! Momentum built.",
            top = "{streak} DAY STREAK",
            bottom = "party shuru ho gayi",
            template = "happy_dance.png",
        ),
        // 24. Streak at risk — panic clock
        MemeCard(
            id = "streak_risk_panic",
            triggers = setOf(NudgeTrigger.STREAK_AT_RISK),
            tones = setOf(NudgeTone.PLAYFUL),
            times = setOf(TimeBucket.EVENING, TimeBucket.LATE_NIGHT),
            title = "Utha le re baba, streak!",
            body = "Your {streak}-day streak needs one small win this {timeOfDay}. You got this!",
            top = "STREAK KHATRE MEIN HAI",
            bottom = "ek win bachayega {streak} days",
            template = "panic_clock.png",
        ),
        // 25. Low-mood / companion — Munna "Jaadu ki jhappi"
        MemeCard(
            id = "companion_munna_hug",
            triggers = setOf(
                NudgeTrigger.USAGE_100,
                NudgeTrigger.USAGE_130,
                NudgeTrigger.SHORTS_BINGE,
                NudgeTrigger.STREAK_AT_RISK,
            ),
            tones = setOf(NudgeTone.COMPANION),
            title = "Jaadu ki jhappi!",
            body = "Rough {timeOfDay}? Zero guilt — put the phone aside and rest. Fresh start tomorrow.",
            top = "JAADU KI JHAPPI",
            bottom = "fresh start tomorrow",
            template = "munna_hug.png",
        ),
        // 26. Low-mood / companion — Circuit loyal friend
        MemeCard(
            id = "companion_circuit_support",
            triggers = setOf(
                NudgeTrigger.MORNING,
                NudgeTrigger.USAGE_50,
                NudgeTrigger.USAGE_80,
                NudgeTrigger.EVENING_TASK_WIN,
                NudgeTrigger.POINTS_EARNED,
                NudgeTrigger.LATE_NIGHT_SCROLL,
            ),
            tones = setOf(NudgeTone.COMPANION),
            title = "Apun hai na, tension mat le!",
            body = "One step at a time this {timeOfDay}. You're doing better than you think!",
            top = "APUN HAI NA",
            bottom = "slow and steady win",
            template = "circuit_support.png",
        ),
    )

    /** Total curated Bollywood meme cards available offline. */
    val deckSize: Int get() = deck.size

    /**
     * Picks the highest-scoring meme card for [signal], strictly respecting
     * tone safety and penalizing recently shown card IDs.
     */
    fun pick(signal: ContextSignal): NudgeLine {
        val tonePool = deck.filter { signal.tone in it.tones }
            .ifEmpty { deck.filter { NudgeTone.COMPANION in it.tones } }
            .ifEmpty { deck }

        val recentSet = signal.recentLineIds.toSet()
        val timeBucket = signal.timeBucket
        val appCategory = signal.appCategory

        // Deterministic tie-breaker offset that rotates naturally as history grows
        val rotationSeed = ((System.currentTimeMillis() / DAY_MS).toInt() +
            signal.recentLineIds.size).coerceAtLeast(0)

        val scored = tonePool.mapIndexed { index, card ->
            var score = 0
            if (signal.trigger in card.triggers) score += 60
            if (card.times.isNotEmpty() && timeBucket in card.times) score += 20
            if (card.categories.isNotEmpty() && appCategory in card.categories) score += 25
            if (signal.ratio in card.minRatio..card.maxRatio) score += 15
            if (card.minStreak > 0 && signal.streakDays >= card.minStreak) score += 12
            if (card.minStreak > 0 && signal.streakDays < card.minStreak) score -= 20
            if (card.id in recentSet) score -= 50
            // Slight nudge for exact trigger + tone match on a rotated candidate
            val tie = Math.floorMod(index + rotationSeed, tonePool.size)
            Triple(score, -tie, card)
        }

        val best = scored.maxWithOrNull(compareBy({ it.first }, { it.second }))!!.third

        return NudgeLine(
            id = best.id,
            trigger = signal.trigger,
            tone = signal.tone,
            title = best.title,
            body = best.body,
            memeTop = best.top,
            memeBottom = best.bottom,
            template = best.template,
        )
    }

    private const val DAY_MS: Long = 24 * 60 * 60 * 1000L
}
