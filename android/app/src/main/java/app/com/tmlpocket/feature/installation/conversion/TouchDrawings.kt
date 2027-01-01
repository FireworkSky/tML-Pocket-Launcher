package app.com.tmlpocket.feature.installation.conversion

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.Base64
import androidx.core.graphics.PathParser
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

/**
 * Renders the launcher's own geometric drawings. Recipe JSON parsing, pixel-palette expansion,
 * cache verification and raw image publication run natively; Skia still rasterizes SVG paths so
 * control artwork stays pixel-identical.
 */
internal class TouchDrawings private constructor(
    private val sourceKey: String,
    private val names: Array<String>,
    private val revision: String,
    private val cache: String,
) {
    companion object {
        @Volatile private var instance: TouchDrawings? = null
        @Volatile private var peExtrasInstance: TouchDrawings? = null
        private val themedInstances = ConcurrentHashMap<String, TouchDrawings>()

        fun load(context: Context): TouchDrawings = instance ?: synchronized(this) {
            instance ?: read(context, "launcher/touch-drawings.json", "drawn-touch-v1").also { instance = it }
        }

        fun peExtras(context: Context): TouchDrawings =
            peExtrasInstance ?: synchronized(this) {
                peExtrasInstance ?: read(context, "mobile-controls/pe-extras.json", "pe-touch-v1")
                    .also { peExtrasInstance = it }
            }

        fun forSource(context: Context, source: String): TouchDrawings = when (source) {
            "calamity", "fargo" -> themedInstances.getOrPut(source) {
                read(context, "launcher/$source-drawings.json", "$source-touch-v1")
            }
            else -> load(context)
        }

        private fun read(context: Context, path: String, cache: String): TouchDrawings {
            val bytes = context.assets.open(path).use { it.readBytes() }
            val revision = ConversionNative.prepareTouchRecipes(cache, bytes)
            val names = ConversionNative.touchRecipeNames(cache)
            return TouchDrawings(cache, names, revision, cache)
        }

        fun pngDataUrl(png: ByteArray): String =
            "data:image/png;base64," + Base64.encodeToString(png, Base64.NO_WRAP)
    }

    private val nameSet: Set<String> = names.toSet()
    private val previewPng = ConcurrentHashMap<String, String>()

    fun has(name: String): Boolean = name in nameSet

    fun render(name: String): Bitmap {
        require(name in nameSet) { "Missing drawing recipe: $name" }
        val header = ConversionNative.touchRecipeSize(sourceKey, name)
            ?: error("Missing drawing recipe: $name")
        val width = header[0].toInt()
        val height = header[1].toInt()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val ops = ConversionNative.touchRecipeOps(sourceKey, name) ?: error("Missing drawing ops: $name")
        val canvas = Canvas(bitmap)
        canvas.scale(width / header[2], height / header[3])
        draw(canvas, ByteBuffer.wrap(ops).order(ByteOrder.LITTLE_ENDIAN), header[2], header[3])
        return bitmap
    }

    /** Cached PNG data URL used by control art previews. */
    fun pngDataUrl(name: String): String? {
        if (name !in nameSet) return null
        return previewPng.getOrPut(name) {
            val bitmap = render(name)
            try {
                val argb = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(argb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                pngDataUrl(ConversionNative.encodePng(bitmap.width, bitmap.height, argb))
            } finally {
                bitmap.recycle()
            }
        }
    }

    fun prepareGame(context: Context): File {
        val root = File(context.cacheDir, "$cache/$revision")
        var missing = ConversionNative.touchGameDirMissing(sourceKey, root)
        if (missing.isNotEmpty()) {
            var maxBytes = 4
            for (name in missing) {
                val size = ConversionNative.touchRecipeSize(sourceKey, name) ?: continue
                maxBytes = maxOf(maxBytes, size[0].toInt() * size[1].toInt() * 4)
            }
            // Reuse one direct buffer; Android 9's Bitmap_copyPixelsToBuffer must not run on heap buffers.
            val buffer = ByteBuffer.allocateDirect(maxBytes)
            for (name in missing) {
                val size = ConversionNative.touchRecipeSize(sourceKey, name) ?: continue
                val width = size[0].toInt()
                val height = size[1].toInt()
                buffer.clear()
                val bitmap = render(name)
                try {
                    bitmap.copyPixelsToBuffer(buffer) // Premultiplied RGBA bytes, as consumed by rawimg.
                } finally {
                    bitmap.recycle()
                }
                buffer.clear()
                ConversionNative.touchWriteRaw(File(root, "$name.rawimg"), width, height, buffer)
            }
            missing = ConversionNative.touchGameDirMissing(sourceKey, root)
            check(missing.isEmpty()) { "Could not prepare touch drawings: ${missing.joinToString()}" }
        }
        return root
    }

    private fun draw(canvas: Canvas, ops: ByteBuffer, viewportW: Float, viewportH: Float) {
        val count = ops.int
        require(count >= 0) { "Invalid touch drawing op count" }
        val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val tilePaint = Paint().apply { isFilterBitmap = false }
        repeat(count) {
            when (ops.get().toInt() and 0xff) {
                1 -> {
                    val w = ops.int
                    val h = ops.int
                    require(w > 0 && h > 0 && ops.remaining() >= w.toLong() * h * 4) { "Invalid pixel op" }
                    val rgba = IntArray(w * h)
                    val view = ops.slice().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
                    view.get(rgba)
                    ops.position(ops.position() + w * h * 4)
                    val tile = Bitmap.createBitmap(rgba, w, h, Bitmap.Config.ARGB_8888)
                    try {
                        canvas.drawBitmap(tile, null, RectF(0f, 0f, viewportW, viewportH), tilePaint)
                    } finally {
                        tile.recycle()
                    }
                }
                2 -> {
                    val length = ops.int
                    require(length >= 0 && ops.remaining() >= length) { "Invalid SVG path op" }
                    val bytes = ByteArray(length)
                    ops.get(bytes)
                    val path = PathParser.createPathFromPathData(String(bytes, Charsets.UTF_8))
                    val flags = ops.int
                    if (flags and 1 != 0) {
                        brush.style = Paint.Style.FILL
                        brush.color = ops.int
                        canvas.drawPath(path, brush)
                    }
                    if (flags and 2 != 0) {
                        brush.style = Paint.Style.STROKE
                        brush.color = ops.int
                        brush.strokeWidth = ops.float
                        canvas.drawPath(path, brush)
                    }
                }
                else -> throw IllegalArgumentException("Unknown touch drawing op tag")
            }
        }
    }
}
