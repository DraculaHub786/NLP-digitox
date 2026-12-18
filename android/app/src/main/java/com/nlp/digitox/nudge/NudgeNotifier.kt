package com.nlp.digitox.nudge

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.nlp.digitox.R
import com.nlp.digitox.helpers.device.NotificationChannels
import com.nlp.digitox.helpers.storage.SharedPrefsHelper
import com.nlp.digitox.utils.AppUtils
import org.json.JSONObject

/**
 * Posts one Digitox Buddy nudge.
 *
 * Two deliberate choices:
 *
 *  - **Channel by tone.** A companion message on a low-mood day must not arrive
 *    on the channel the user muted because the roasts got annoying. Splitting
 *    them lets the user silence the jokes without silencing the support.
 *  - **`IMPORTANCE_DEFAULT`, never HIGH.** This is a friendly nudge, not an
 *    alarm. Pushing a heads-up at the user mid-task would make the app the
 *    distraction it exists to reduce.
 */
object NudgeNotifier {
    private const val TAG = "Digitox.NudgeNotifier"

    private const val NUDGE_NOTIFICATION_ID = 310

    fun post(
        context: Context,
        nudge: FilledNudge,
        tone: NudgeTone,
        withMeme: Boolean,
    ) {
        val channel = NudgeEngine.channelIdFor(tone)

        val openApp = AppUtils.getPendingIntentForDigitoxUri(context)
        val dismiss = NudgeActionReceiver.pending(context, NudgeActionReceiver.ACTION_DISMISSED, tone)
        val like = NudgeActionReceiver.pending(context, NudgeActionReceiver.ACTION_LIKED, tone)
        val snooze = NudgeActionReceiver.pending(context, NudgeActionReceiver.ACTION_SNOOZE, tone)

        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(nudge.title)
            .setContentText(nudge.body)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setContentIntent(openApp)
            .setDeleteIntent(dismiss)
            .addAction(0, "Like", like)
            .addAction(0, "Snooze today", snooze)

        // The meme is garnish: if rendering fails the words still go out, because
        // the text is the nudge and the picture is decoration.
        val bitmap: Bitmap? = if (withMeme) {
            runCatching {
                MemeRenderer.render(context, nudge.template, nudge.memeTop, nudge.memeBottom)
            }.onFailure { Log.w(TAG, "post: meme render failed (non-fatal)", it) }
                .getOrNull()
        } else {
            null
        }

        if (bitmap != null) {
            builder.setLargeIcon(bitmap).setStyle(pictureStyle(bitmap))
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(nudge.body))
        }

        runCatching {
            NotificationManagerCompat.from(context).notify(NUDGE_NOTIFICATION_ID, builder.build())
        }.onFailure { Log.w(TAG, "post: notify failed (non-fatal)", it) }
    }

    /**
     * Expanded-notification style for a rendered meme.
     *
     * Extracted so the overloaded `bigPicture`/`bigLargeIcon` pairs (Bitmap vs
     * Icon) resolve against one explicitly typed receiver instead of being
     * re-inferred at the call site, where the compiler cannot pick a branch.
     */
    private fun pictureStyle(bitmap: Bitmap): NotificationCompat.BigPictureStyle =
        NotificationCompat.BigPictureStyle()
            .bigPicture(bitmap)
            .bigLargeIcon(null as Bitmap?)

    /**
     * True when the channels Buddy posts on exist.
     *
     * They are created on app start by [com.nlp.digitox.helpers.device.NotificationChannels.registerAll];
     * posting to a channel id that was never created is silently dropped on
     * Android 8+, so the settings screen checks this before offering a test nudge.
     */
    fun channelsPresent(context: Context): Boolean = runCatching {
        val manager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.getNotificationChannel(NotificationChannels.NUDGE_PLAYFUL) != null
    }.getOrDefault(false)
}

/**
 * Handles the two actions on a nudge.
 *
 * `exported=false` in the manifest: only this app's own `PendingIntent`s can
 * reach it, so a third party cannot forge "the user loved that roast" feedback.
 */
class NudgeActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_LIKED = "com.nlp.digitox.nudge.LIKED"
        const val ACTION_DISMISSED = "com.nlp.digitox.nudge.DISMISSED"
        const val ACTION_SNOOZE = "com.nlp.digitox.nudge.SNOOZE"

        private const val EXTRA_TONE = "tone"

        /**
         * Builds the `PendingIntent` for one action.
         *
         * The request code mixes action and tone so two nudges of different tones
         * do not share — and therefore overwrite — each other's extras before
         * either is tapped.
         */
        fun pending(context: Context, action: String, tone: NudgeTone): PendingIntent {
            val intent = Intent(context, NudgeActionReceiver::class.java).apply {
                this.action = action
                putExtra(EXTRA_TONE, tone.wire)
            }
            val requestCode = (action.hashCode() * 31) + tone.ordinal

            return PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        val tone = NudgeTone.fromWire(intent.getStringExtra(EXTRA_TONE))

        when (intent.action) {
            ACTION_SNOOZE -> NudgeEngine.snoozeToday(context)
            ACTION_LIKED -> NudgeFeedback.record(context, tone, liked = true)
            ACTION_DISMISSED -> NudgeFeedback.record(context, tone, liked = false)
        }
    }
}

/**
 * Records which tones land well, so the next generated bank can be steered.
 *
 * Only tallies are kept — never the message text, never anything about the user.
 * The Dart side reads these counts and appends one sentence to the next prompt
 * ("the user reacts well to playful, dismisses roast"); that is the entire
 * personalisation loop.
 */
object NudgeFeedback {
    private const val PREFIX = "nudgeReaction_"

    /** Capped so a long-lived install cannot accumulate a number that skews the prompt forever. */
    private const val MAX_COUNT = 999L

    fun record(context: Context, tone: NudgeTone?, liked: Boolean) {
        if (tone == null) return
        val key = PREFIX + (if (liked) "liked_" else "dismissed_") + tone.wire
        val current = SharedPrefsHelper.getLong(context, key, 0L)
        SharedPrefsHelper.putLong(context, key, (current + 1L).coerceAtMost(MAX_COUNT))
    }

    /** `{"playful":{"liked":3,"dismissed":0}, …}` — read by the Dart bank service. */
    fun snapshotJson(context: Context): String {
        val root = JSONObject()
        NudgeTone.entries.forEach { tone ->
            root.put(
                tone.wire,
                JSONObject()
                    .put("liked", SharedPrefsHelper.getLong(context, PREFIX + "liked_" + tone.wire, 0L))
                    .put(
                        "dismissed",
                        SharedPrefsHelper.getLong(context, PREFIX + "dismissed_" + tone.wire, 0L),
                    ),
            )
        }
        return root.toString()
    }
}
