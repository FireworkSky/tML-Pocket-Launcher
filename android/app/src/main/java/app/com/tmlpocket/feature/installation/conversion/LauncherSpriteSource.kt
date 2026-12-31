package app.com.tmlpocket.feature.installation.conversion

import java.io.File
import java.security.MessageDigest
import org.json.JSONObject

/** Decode installed PC and PE artwork for the Rust texture atlas. No save files are read here. */
internal object LauncherSpriteSource {
    /** Resolve the immutable PE texture cache for this install, if previously prepared by the game. */
    fun textureCache(content: File?, noBackupFilesDir: File): File? {
        val root = content?.parentFile ?: return null
        return try {
            val report = JSONObject(boundedFile(File(root, "conversion-report.json"), 512 * 1024).toString(Charsets.UTF_8))
            val key = listOf("texture_cache_schema", "texture_profile", "source_apk").joinToString("\n") { report.getString(it) }
            val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
            File(noBackupFilesDir, "pe-textures/$hash").takeIf { File(it, "ready.json").isFile }
        } catch (_: Exception) { null }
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

    private fun boundedFile(file: File, max: Int): ByteArray {
        val path = file.toPath()
        require(java.nio.file.Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        val size = java.nio.file.Files.size(path).also { require(it in 1..max.toLong()) }
        return ByteArray(size.toInt()).also { bytes ->
            java.io.DataInputStream(java.nio.file.Files.newInputStream(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)).use {
                it.readFully(bytes)
            }
        }
    }

    private const val MAX_RAW = 4 * 1024 * 1024 + 12
}
