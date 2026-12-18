package com.nlp.digitox.helpers.device

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentResolver
import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import com.nlp.digitox.R

/**
 * The single source of truth for every notification channel the app creates.
 *
 * Why a registry instead of scattered `NotificationChannel(...)` blocks:
 *
 *  - **Sound.** On Android 8+ the *channel* decides the sound; a per-
 *    notification `setSound` is ignored. Only `scheduled_reminders_v4` ever set
 *    one, so the native Critical/Focus/Bedtime/Batching channels and the Dart
 *    productivity channel played the system default instead of the app's own
 *    reminder sound.
 *  - **Immutability.** A channel's sound, importance and vibration are frozen
 *    at creation. Editing this file changes nothing on a device that already
 *    created the old id, so every id carries [SCHEMA]. Bump [SCHEMA] whenever
 *    the sound / importance / vibration of *any* channel changes.
 *  - **Shrinker.** [appSound] resolves the raw resource through
 *    `R.raw.schedule_reminder_sound`, so it is a real code reference and the
 *    release resource shrinker cannot strip the WAV. `res/raw/keep.xml` pins it
 *    a second time for the Dart-only reference.
 *
 * The Dart half mirrors [SCHEMA] in `lib/core/constants/notification_channels.dart`.
 * Bump both together or the two sides disagree about which channel is current.
 */
object NotificationChannels {
    /**
     * Channel-identity version.
     *
     * 5 — every sound-bearing channel now plays the app's own reminder sound.
     */
    const val SCHEMA: Int = 5

    /** Tracker / VPN foreground services. Low and silent on purpose. */
    const val SERVICE: String = "digitox.service.v5"

    /** Warnings the user must not miss: accessibility lost, overlay denied. */
    const val CRITICAL: String = "digitox.critical.v5"

    /** Focus session start / finish. */
    const val FOCUS: String = "digitox.focus.v5"

    /** Bedtime routine reminders. */
    const val BEDTIME: String = "digitox.bedtime.v5"

    /** Batched notification digests. */
    const val BATCHING: String = "digitox.batching.v5"

    /**
     * Timed-app usage reminders. Deliberately silent: this fires repeatedly
     * while an app is in use, and a sound on every tick would be harassment
     * rather than a reminder.
     */
    const val USAGE_REMINDERS: String = "digitox.usage_reminders.v5"

    /** Digitox Buddy, warm / companion tone (used when mood is low). */
    const val NUDGE_COMPANION: String = "digitox.nudge_companion.v5"

    /** Digitox Buddy, playful / roast / celebrate tones. */
    const val NUDGE_PLAYFUL: String = "digitox.nudge_playful.v5"

    /**
     * `android.resource://<pkg>/<raw-id>` for the bundled reminder sound.
     *
     * Resolving through `R.raw.…` (rather than the string name the Dart side
     * uses) is what keeps the file alive through `isShrinkResources = true`.
     */
    fun appSound(context: Context): Uri = Uri.parse(
        "${ContentResolver.SCHEME_ANDROID_RESOURCE}://" +
            "${context.packageName}/${R.raw.schedule_reminder_sound}",
    )

    private val soundAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
    }

    /**
     * Builds one channel. Registers the sound unless [withSound] is false, in
     * which case the channel is explicitly silent — leaving `setSound` unset
     * inherits the system default, which is the bug being fixed.
     */
    fun build(
        context: Context,
        id: String,
        name: String,
        importance: Int,
        description: String,
        withSound: Boolean = true,
    ): NotificationChannel = NotificationChannel(id, name, importance).apply {
        this.description = description
        if (withSound) {
            setSound(appSound(context), soundAttributes)
            enableVibration(true)
        } else {
            setSound(null, null)
            enableVibration(false)
        }
    }

    /**
     * Creates every channel this build owns. Idempotent: re-creating an
     * existing channel updates its name / description but cannot change its
     * sound, which is exactly why the ids carry [SCHEMA].
     */
    fun registerAll(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return

        val channels = listOf(
            build(
                context,
                CRITICAL,
                "Critical alerts",
                NotificationManager.IMPORTANCE_HIGH,
                "Essential updates, including when blocking has stopped working.",
            ),
            build(
                context,
                FOCUS,
                "Focus sessions",
                NotificationManager.IMPORTANCE_HIGH,
                "Updates about running focus sessions.",
            ),
            build(
                context,
                BEDTIME,
                "Bedtime routine",
                NotificationManager.IMPORTANCE_DEFAULT,
                "Reminders for your bedtime wind-down.",
            ),
            build(
                context,
                BATCHING,
                "Notification digest",
                NotificationManager.IMPORTANCE_DEFAULT,
                "Summaries of the notifications you asked to batch.",
            ),
            build(
                context,
                NUDGE_COMPANION,
                "Buddy (gentle)",
                NotificationManager.IMPORTANCE_DEFAULT,
                "Warm, encouraging nudges from Digitox Buddy.",
            ),
            build(
                context,
                NUDGE_PLAYFUL,
                "Buddy (playful)",
                NotificationManager.IMPORTANCE_DEFAULT,
                "Playful nudges and affectionate roasts from Digitox Buddy.",
            ),
            // Silent by design — see the constant's doc comment.
            build(
                context,
                USAGE_REMINDERS,
                "Usage reminders",
                NotificationManager.IMPORTANCE_HIGH,
                "Heads-up when a timed app is nearly used up.",
                withSound = false,
            ),
            // Foreground-service housekeeping: never makes a sound.
            build(
                context,
                SERVICE,
                "Running services",
                NotificationManager.IMPORTANCE_LOW,
                "Required to keep blocking active. Safe to leave alone.",
                withSound = false,
            ),
        )

        val manager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannels(channels)
    }
}
