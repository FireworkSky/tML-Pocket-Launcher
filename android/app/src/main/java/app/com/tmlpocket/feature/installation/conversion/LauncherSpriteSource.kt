package app.com.tmlpocket.feature.installation.conversion

import java.io.File

/** Decode installed PC and PE artwork for the Rust texture atlas. No save files are read here. */
internal object LauncherSpriteSource {
    /** Resolve the immutable PE texture cache for this install, if previously prepared by the game. */
    fun textureCache(content: File?, noBackupFilesDir: File): File? {
        val root = content?.parentFile ?: return null
        return ConversionNative.textureCacheDir(File(root, "conversion-report.json"), noBackupFilesDir)
    }

    internal class Textures(val content: File?, val cache: File?) {
        fun load(
            name: String,
            maxWidth: Int,
            maxHeight: Int,
            stripWorldFrame: Boolean = false,
        ): ConversionNative.Pixels? =
            ConversionNative.loadSprite(content, cache, name, maxWidth, maxHeight, stripWorldFrame)

        fun rawImage(file: File): ConversionNative.Pixels? =
            ConversionNative.decodeRawImage(
                file, 1024, 2048, 1_048_576, MAX_RAW, stripWorldFrame = false,
            )
    }

    private const val MAX_RAW = 4 * 1024 * 1024 + 12
}
