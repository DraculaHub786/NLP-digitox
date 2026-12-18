package com.nlp.digitox.nudge

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.Log
import java.io.File

/**
 * Draws the "top text / bottom text over a picture" meme attached to a nudge.
 *
 * Drawn with `android.graphics` rather than a widget or the Flutter renderer on
 * purpose: a nudge fires from the tracker service, a broadcast receiver or a
 * worker, all of which can run with no Activity and no Flutter engine attached.
 * A Canvas works in every one of those contexts, and it works offline.
 *
 * Templates are plain files under `assets/memes/`, discovered at runtime. Adding
 * a picture is therefore a drop-in: no code change and no regeneration step. The
 * Dart side is told this list so the model can only ever name a template that
 * actually exists on the device.
 *
 * Rendered bitmaps are cached on disk, because the same template plus the same
 * two lines recurs across a bank and re-decoding a 1080 px image on the
 * notification path would be wasteful.
 */
object MemeRenderer {
    private const val TAG = "Digitox.MemeRenderer"

    /** Wide enough to look sharp expanded, small enough to cache cheaply. */
    private const val TARGET_WIDTH = 1080

    private const val MAX_LINES = 3
    private const val START_TEXT_SIZE = 96f
    private const val MIN_TEXT_SIZE = 40f
    private const val TEXT_STEP = 6f
    private const val MARGIN = 40f
    private const val EDGE_INSET = 24f
    private const val STROKE_FRACTION = 0.14f

    /** Keeps the cache bounded; a long-lived install must not grow it forever. */
    private const val MAX_CACHED_FILES = 30

    private const val ASSET_DIR = "memes"
    private const val CACHE_QUALITY = 90

    private val supportedExtensions = listOf(".webp", ".png", ".jpg", ".jpeg")

    /**
     * Template file names available on this device, e.g. `[couch.webp, office.png]`.
     *
     * Returned sorted so the prompt the LLM sees is stable between calls — a
     * shuffling list would make two generations differ for no reason.
     */
    fun templates(context: Context): List<String> = runCatching {
        context.assets.list(ASSET_DIR)
            .orEmpty()
            .filter { name -> supportedExtensions.any { name.endsWith(it, ignoreCase = true) } }
            .sorted()
    }.onFailure { Log.w(TAG, "templates: asset listing failed (non-fatal)", it) }
        .getOrDefault(emptyList())

    /**
     * Renders [top] and [bottom] onto [template], falling back to the first
     * available template when the requested one is missing.
     *
     * @return the rendered bitmap, or null when no template exists or the render
     *         failed. The caller posts text-only in that case: the words are the
     *         nudge, the picture is garnish.
     */
    fun render(context: Context, template: String?, top: String, bottom: String): Bitmap? {
        val available = templates(context)
        if (available.isEmpty()) return null

        val name = template
            ?.takeIf { requested -> available.any { it.equals(requested, ignoreCase = true) } }
            ?: available.first()

        val topText = top.trim().uppercase()
        val bottomText = bottom.trim().uppercase()
        if (topText.isEmpty() && bottomText.isEmpty()) return null

        return runCatching {
            val cacheFile = cacheFileFor(context, name, topText, bottomText)
            if (cacheFile.exists()) {
                val cached = BitmapFactory.decodeFile(cacheFile.path)
                if (cached != null) return cached
            }

            val source = decode(context, name) ?: return null
            val bitmap = draw(source, topText, bottomText) ?: return null
            writeCache(cacheFile, bitmap)
            prune(cacheFile.parentFile)
            bitmap
        }.onFailure { Log.w(TAG, "render: failed (non-fatal)", it) }
            .getOrNull()
    }

    private fun decode(context: Context, name: String): Bitmap? = runCatching {
        context.assets.open("$ASSET_DIR/$name").use { stream -> BitmapFactory.decodeStream(stream) }
    }.onFailure { Log.w(TAG, "decode: cannot read $name", it) }
        .getOrNull()

    /** Scales to [TARGET_WIDTH] and paints the two captions. */
    private fun draw(source: Bitmap, top: String, bottom: String): Bitmap? {
        if (source.width <= 0 || source.height <= 0) return null

        val scaledHeight = (source.height * (TARGET_WIDTH / source.width.toFloat())).toInt()
            .coerceAtLeast(1)

        val scaled = Bitmap.createScaledBitmap(source, TARGET_WIDTH, scaledHeight, true)
        val bitmap = scaled.copy(Bitmap.Config.ARGB_8888, true) ?: return null

        val canvas = Canvas(bitmap)
        val maxTextWidth = TARGET_WIDTH - (MARGIN * 2).toInt()

        drawCaption(canvas, top, atTop = true, maxTextWidth, bitmap.height)
        drawCaption(canvas, bottom, atTop = false, maxTextWidth, bitmap.height)

        return bitmap
    }

    /**
     * One caption: white fill over a black outline, so it stays readable
     * whatever colours the template uses.
     *
     * The text shrinks until it fits [MAX_LINES] rather than clipping — a caption
     * cut off mid-sentence is worse than slightly smaller text.
     */
    private fun drawCaption(
        canvas: Canvas,
        text: String,
        atTop: Boolean,
        maxTextWidth: Int,
        imageHeight: Int,
    ) {
        if (text.isEmpty()) return

        val fill = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
            textSize = START_TEXT_SIZE
        }

        var layout = buildLayout(text, fill, maxTextWidth)
        var size = START_TEXT_SIZE
        while (layout.lineCount > MAX_LINES && size > MIN_TEXT_SIZE) {
            size -= TEXT_STEP
            fill.textSize = size
            layout = buildLayout(text, fill, maxTextWidth)
        }

        val stroke = TextPaint(fill).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeWidth = fill.textSize * STROKE_FRACTION
            strokeJoin = Paint.Join.ROUND
        }
        val strokeLayout = buildLayout(text, stroke, maxTextWidth)

        val y = if (atTop) {
            EDGE_INSET
        } else {
            (imageHeight - layout.height - EDGE_INSET).coerceAtLeast(EDGE_INSET)
        }

        canvas.save()
        canvas.translate(MARGIN, y)
        strokeLayout.draw(canvas)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun buildLayout(text: String, paint: TextPaint, width: Int): StaticLayout =
        StaticLayout.Builder
            .obtain(text, 0, text.length, paint, width)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setIncludePad(false)
            .build()

    private fun cacheFileFor(
        context: Context,
        templateName: String,
        top: String,
        bottom: String,
    ): File {
        val dir = File(context.cacheDir, ASSET_DIR).apply { mkdirs() }
        val key = "$templateName|$top|$bottom".hashCode()
        return File(dir, "$key.png")
    }

    private fun writeCache(file: File, bitmap: Bitmap) {
        runCatching {
            file.outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, CACHE_QUALITY, out)
            }
        }.onFailure { Log.w(TAG, "writeCache: failed (non-fatal)", it) }
    }

    /** Drops the oldest files once the cache passes [MAX_CACHED_FILES]. */
    private fun prune(dir: File?) {
        runCatching {
            val files = dir?.listFiles() ?: return
            if (files.size <= MAX_CACHED_FILES) return
            files.sortedBy { it.lastModified() }
                .take(files.size - MAX_CACHED_FILES)
                .forEach { it.delete() }
        }.onFailure { Log.w(TAG, "prune: failed (non-fatal)", it) }
    }
}
