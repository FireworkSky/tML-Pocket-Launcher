package app.com.tmlpocket.feature.installation.domain

import java.io.File
import org.json.JSONObject

internal data class MobilePackage(val packageName: String, val version: String, val fingerprint: String)

/** File and metadata checks shared by installation and PE conversion. */
internal object MobileContent {
    const val CACHE_SCHEMA = "rawimg-lz4-1"
    private val assetPath = Regex("""(?:Images|Sounds|Fonts)/(?:[\w. -]+/)*[\w. -]+\.xnb""")
    private val shaders = listOf("PixelShader.xnb", "ScreenShader.xnb", "TileShader.xnb")
    const val CONTROL_ART_DIRECTORY = "mobile-controls"
    const val CONTROL_ART_REVISION = "1"
    private data class CachedReport(val path: String, val modified: Long, val size: Long, val value: JSONObject)
    @Volatile private var cachedReport: CachedReport? = null

    private fun report(file: File): JSONObject? {
        if (!file.isFile) return null
        val path = file.absolutePath
        val modified = file.lastModified()
        val size = file.length()
        cachedReport?.takeIf { it.path == path && it.modified == modified && it.size == size }?.let {
            return it.value
        }
        val value = runCatching {
            JSONObject(String(readBoundedFile(file, 16L * 1024 * 1024), Charsets.UTF_8))
        }.getOrNull() ?: return null
        cachedReport = CachedReport(path, modified, size, value)
        return value
    }

    fun convertedControlArt(terrariaRoot: File): File? {
        val art = File(terrariaRoot, CONTROL_ART_DIRECTORY)
        val revision = File(art, "revision")
        val marker = runCatching {
            String(readBoundedFile(revision, 64), Charsets.UTF_8).trim()
        }.getOrNull()
        return art.takeIf { marker == CONTROL_ART_REVISION }
    }

    fun conversionReport(terrariaRoot: File): JSONObject? =
        report(File(terrariaRoot, "conversion-report.json"))

    fun excluded(root: File): Set<String> {
        val parent = root.parentFile ?: return emptySet()
        val data = report(File(parent, "conversion-report.json")) ?: return emptySet()
        // Older converters wrote PC drawings into the import. Ignore those in place.
        return buildSet {
            for (key in listOf("drawn_control_sprites", "missing_control_sprites")) {
                val names = data.optJSONArray(key) ?: continue
                for (i in 0 until names.length()) add(names.getString(i))
            }
        }
    }

    fun hasTmlTextures(terrariaRoot: File, tmlContent: File): Boolean {
        if (shaders.any { !hasTexture(tmlContent, it) }) return false
        val report = conversionReport(terrariaRoot) ?: return false
        val textures = report.optJSONArray("tml_textures") ?: return true
        return (0 until textures.length()).all { index ->
            val name = textures.getString(index)
            checkPath(name, "Images/")
            hasTexture(tmlContent, name)
        }
    }

    fun hasTexture(content: File, name: String): Boolean =
        File(content, name).let { it.isFile && it.length() > 10 }

    fun checkPath(name: String, prefix: String) {
        require(name.startsWith(prefix) && assetPath.matches(name) &&
            name.split('/').none { it == "." || it == ".." }) { "Invalid asset path: $name" }
    }

    fun matchesProfile(report: JSONObject, fingerprint: String, digest: () -> String): Boolean =
        report.optString("source_apk") == fingerprint &&
            report.optString("texture_cache_schema") == CACHE_SCHEMA &&
            report.optString("texture_profile") == digest()
}
