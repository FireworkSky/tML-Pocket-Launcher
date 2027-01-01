package app.com.tmlpocket.feature.installation.conversion

import app.com.tmlpocket.core.platform.loadNativeLibrary
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.convertNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.decodeImageNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.decodeRawImageNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.extractZipEntryNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.loadSpriteNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.verifyTextureIndexNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.writeXnbRgbaNative
import app.com.tmlpocket.feature.installation.platform.MobileTerrariaPackage
import java.io.File

/** Lazy loader and typed wrappers around the PE conversion JNI entry points. */
internal object ConversionNative {
    const val ZIP_NOT_FOUND = 0
    const val ZIP_EXTRACTED = 1
    const val ZIP_CANCELLED = 2

    class Pixels(val width: Int, val height: Int, val argb: IntArray)

    @Volatile private var loaded = false

    @Synchronized
    private fun ensureLoaded() {
        if (!loaded) {
            loadNativeLibrary("terraria_converter")
            loaded = true
        }
    }

    fun convert(
        workspace: String,
        output: String,
        progress: MobileTerrariaPackage.Progress,
        mode: Int,
    ): String {
        ensureLoaded()
        return convertNative(workspace, output, progress, mode)
    }

    fun loadSprite(
        content: File?,
        cache: File?,
        name: String,
        maxWidth: Int,
        maxRows: Int,
        stripWorldFrame: Boolean,
    ): Pixels? {
        ensureLoaded()
        val size = IntArray(2)
        val pixels = loadSpriteNative(
            content?.absolutePath, cache?.absolutePath, name, maxWidth, maxRows, stripWorldFrame, size,
        ) ?: return null
        return pixels(size, pixels)
    }

    fun decodeRawImage(
        file: File,
        maxWidth: Int,
        maxHeight: Int,
        maxPixels: Int,
        maxFileBytes: Int,
        stripWorldFrame: Boolean = false,
    ): Pixels? {
        ensureLoaded()
        val size = IntArray(2)
        val pixels = decodeRawImageNative(
            file.absolutePath, maxWidth, maxHeight, maxPixels, maxFileBytes, stripWorldFrame, size,
        ) ?: return null
        return pixels(size, pixels)
    }

    /** Decode PNG/WebP/JPEG via Android's native AImageDecoder without allocating a Bitmap; null means caller fallback. */
    fun decodeImage(
        file: File? = null,
        bytes: ByteArray? = null,
        maxWidth: Int,
        maxHeight: Int,
        maxPixels: Int,
        maxBytes: Int,
        downsample: Boolean,
    ): Pixels? {
        if ((file == null && bytes == null) || (file != null && bytes != null)) return null
        ensureLoaded()
        val size = IntArray(2)
        val pixels = runCatching {
            decodeImageNative(
                file?.absolutePath, bytes, maxWidth, maxHeight, maxPixels, maxBytes, downsample, size,
            )
        }.getOrNull() ?: return null
        return pixels(size, pixels)
    }

    fun writeXnbRgba(file: File, width: Int, height: Int, argb: IntArray) {
        ensureLoaded()
        file.parentFile?.mkdirs()
        writeXnbRgbaNative(file.absolutePath, width, height, argb)
    }

    fun verifyTextureIndex(workspace: File, index: File, pack: File) {
        ensureLoaded()
        verifyTextureIndexNative(workspace.absolutePath, index.absolutePath, pack.absolutePath)
    }

    fun extractZipEntry(
        archive: File,
        entryName: String,
        destination: File,
        maxBytes: Long,
        current: Int,
        total: Int,
        progress: MobileTerrariaPackage.Progress,
    ): Int {
        ensureLoaded()
        return extractZipEntryNative(
            archive.absolutePath, entryName, destination.absolutePath, maxBytes, current, total, progress,
        )
    }

    private fun pixels(size: IntArray, argb: IntArray): Pixels? {
        val width = size[0]
        val height = size[1]
        if (width <= 0 || height <= 0 || width.toLong() * height.toLong() != argb.size.toLong()) return null
        return Pixels(width, height, argb)
    }
}
