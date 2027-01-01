package app.com.tmlpocket.feature.mods

import app.com.tmlpocket.feature.installation.domain.ArchiveZip
import app.com.tmlpocket.feature.installation.domain.ArchiveZipLimits
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import org.json.JSONArray
import org.json.JSONObject

internal data class TexturePackListing(val entries: JSONArray, val icons: Map<String, ByteArray>)

/** Manages Terraria resource pack files in one instance. The game controls pack selection and order. */
internal class DownloadedTextures(private val userData: File) {
    private data class Inspection(val manifest: JSONObject?, val icon: ByteArray?)

    private fun directory(archived: Boolean): File {
        val dir = File(userData, if (archived) "ResourcePacks.inactive" else "ResourcePacks")
        require(!Files.isSymbolicLink(dir.toPath())) { "The resource pack folder is a symbolic link." }
        return dir
    }

    private fun candidate(file: File): Boolean = !file.name.startsWith('.') &&
        !Files.isSymbolicLink(file.toPath()) && if (file.isDirectory) {
            Files.isRegularFile(File(file, "pack.json").toPath(), NOFOLLOW_LINKS)
        } else file.isFile && file.extension.equals("zip", true)

    private fun inspect(file: File): Inspection {
        if (file.isDirectory) {
            val manifest = runCatching {
                BoundedJson.parseObject(
                    BoundedJson.readBytes(File(file, "pack.json"), MAX_MANIFEST_BYTES),
                    MAX_MANIFEST_BYTES,
                )
            }.getOrNull()
            val icon = runCatching {
                BoundedJson.readBytes(File(file, "icon.png"), MAX_ICON_BYTES)
            }.getOrNull()
            return Inspection(manifest, icon)
        }
        return try {
            val limits = ArchiveZipLimits(
                maxArchiveBytes = MAX_ARCHIVE_SIZE,
                maxTotalBytes = MAX_ARCHIVE_SIZE,
                maxFileBytes = MAX_ARCHIVE_SIZE,
                maxEntries = MAX_ENTRIES,
                maxNameBytes = 1024,
                maxDepth = 64,
                maxReadBytes = MAX_MANIFEST_BYTES + MAX_ICON_BYTES,
            )
            val entries = ArchiveZip.readEntries(file, listOf("pack.json", "icon.png"), limits)
            val manifestBytes = entries.getOrNull(0)?.takeIf { it.size in 1..MAX_MANIFEST_BYTES }
            val manifest = manifestBytes?.let { bytes ->
                runCatching { BoundedJson.parseObject(bytes, MAX_MANIFEST_BYTES) }.getOrNull()
            }
            Inspection(manifest, entries.getOrNull(1)?.takeIf { it.size in 1..MAX_ICON_BYTES })
        } catch (_: Exception) {
            Inspection(null, null)
        }
    }

    private fun diskSize(file: File): Long {
        if (!file.isDirectory) return file.length()
        return Files.walk(file.toPath()).use { paths ->
            paths.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.mapToLong { Files.size(it) }.sum()
        }
    }

    fun list(): JSONArray = listWithIcons().entries

    fun listWithIcons(): TexturePackListing {
        val result = JSONArray()
        val icons = linkedMapOf<String, ByteArray>()
        for (archived in listOf(false, true)) {
            val directory = directory(archived)
            if (!directory.exists()) continue
            val entries = checkNotNull(directory.listFiles()) { "Could not read the resource pack folder." }
            for (file in entries.filter(::candidate).sortedBy { it.name.lowercase() }) {
                val inspection = inspect(file)
                val info = inspection.manifest
                val version = info?.optJSONObject("Version")
                val row = JSONObject().put("file", file.name).put("archived", archived)
                    .put("workshopId", WorkshopContentInstaller.installedResourceId(file).orEmpty())
                    .put("title", info?.optString("Name").orEmpty().ifBlank { file.name })
                    .put("author", info?.optString("Author").orEmpty())
                    .put("size", runCatching { diskSize(file) }.getOrNull() ?: JSONObject.NULL)
                    .put("description", info?.optString("Description").orEmpty())
                    .put("version", version?.let { "${it.optInt("major")}.${it.optInt("minor")}" }.orEmpty())
                    .put("valid", info != null)
                inspection.icon?.let { bytes ->
                    val key = "${if (archived) 1 else 0}:${file.name}"
                    icons[key] = bytes
                    row.put("iconKey", key)
                }
                result.put(row)
            }
        }
        return TexturePackListing(result, icons)
    }

    fun importZip(input: File) {
        val info = try {
            val limits = ArchiveZipLimits(
                maxArchiveBytes = MAX_ARCHIVE_SIZE,
                maxTotalBytes = MAX_ARCHIVE_SIZE,
                maxFileBytes = MAX_ARCHIVE_SIZE,
                maxEntries = MAX_ENTRIES,
                maxNameBytes = 1024,
                maxDepth = 64,
                maxReadBytes = MAX_MANIFEST_BYTES,
            )
            val entries = ArchiveZip.readEntries(input, listOf("pack.json"), limits)
            val data = requireNotNull(entries.getOrNull(0)) { "The ZIP is missing pack.json at its root." }
            require(data.size in 1..MAX_MANIFEST_BYTES) { "Invalid resource pack manifest size." }
            BoundedJson.parseObject(data, MAX_MANIFEST_BYTES)
        } catch (failure: IOException) {
            throw IllegalArgumentException(failure.message ?: "Invalid resource pack.", failure)
        }
        val title = info.optString("Name").trim().filter { it.isLetterOrDigit() || it in " -_" }.take(64).ifBlank { "Texture pack" }
        val dir = directory(false)
        Files.createDirectories(dir.toPath())
        val target = File(dir, "$title.zip")
        require(!target.exists()) { "A resource pack with this name already exists." }
        val temp = File.createTempFile(".import-", ".tmp", dir)
        try {
            input.copyTo(temp, overwrite = true)
            Files.move(temp.toPath(), target.toPath())
        } finally { temp.delete() }
    }

    fun manage(name: String, archived: Boolean, action: String): Boolean {
        require(name.isNotEmpty() && name.none { it == '/' || it == '\\' || it == '\u0000' } && !name.startsWith('.')) { "Invalid resource pack file name." }
        val root = directory(archived)
        val source = File(root, name)
        require(source.canonicalFile.parentFile == root.canonicalFile && candidate(source)) { "Resource pack not found. Refresh the list." }
        when (action) {
            "archive", "restore" -> {
                require((action == "restore") == archived) { "The resource pack status has changed." }
                val destination = directory(!archived)
                Files.createDirectories(destination.toPath())
                val target = File(destination, name)
                require(!Files.exists(target.toPath(), NOFOLLOW_LINKS)) { "The destination folder already contains a resource pack with this name." }
                Files.move(source.toPath(), target.toPath())
            }
            "delete" -> Files.walkFileTree(source.toPath(), object : java.nio.file.SimpleFileVisitor<java.nio.file.Path>() {
                override fun visitFile(file: java.nio.file.Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                    Files.delete(file)
                    return java.nio.file.FileVisitResult.CONTINUE
                }
                override fun postVisitDirectory(dir: java.nio.file.Path, exc: java.io.IOException?): java.nio.file.FileVisitResult {
                    if (exc != null) throw exc
                    Files.delete(dir)
                    return java.nio.file.FileVisitResult.CONTINUE
                }
            })
            else -> throw IllegalArgumentException("Unsupported resource pack action.")
        }
        return true
    }

    private companion object {
        const val MAX_ARCHIVE_SIZE = 1024L * 1024 * 1024
        const val MAX_ENTRIES = 100_000
        const val MAX_MANIFEST_BYTES = 131_072L
        const val MAX_ICON_BYTES = 2L * 1024 * 1024
    }
}
