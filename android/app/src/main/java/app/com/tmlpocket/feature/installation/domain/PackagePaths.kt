package app.com.tmlpocket.feature.installation.domain

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.CancellationException
import org.json.JSONObject

internal class PackagePaths(val filesDir: File) {
    val gamesDir
        get() = File(filesDir, "games")

    val stateFile
        get() = File(filesDir, "installed-packages.json")

    val journalFile
        get() = File(filesDir, ".package-install-transaction.json")

    fun packageDirectory(kind: PackageKind, versionId: String? = null): File {
        versionId?.let(TmlVersionCatalog::checkId)
        return File(
            gamesDir,
            when {
                kind == PackageKind.TERRARIA -> "terraria"
                kind == PackageKind.TERRARIA_STEAM -> "terraria-steam"
                kind == PackageKind.TERRARIA_GOG -> "terraria-gog"
                kind == PackageKind.MOBILE_TERRARIA -> "terraria-android"
                versionId == null || versionId == TmlVersionCatalog.LEGACY_ID -> "tmodloader"
                else -> "tmodloader-$versionId"
            },
        )
    }
}

private const val MAX_JSON_BYTES = 16L * 1024 * 1024

internal fun readBoundedFile(file: File, maxBytes: Long, allowEmpty: Boolean = false): ByteArray {
    if (maxBytes !in 0..Int.MAX_VALUE) throw IOException("Invalid read limit.")
    val attrs = try {
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    } catch (failure: Exception) {
        throw IOException("File is missing: ${file.name}", failure)
    }
    if (attrs.isSymbolicLink || !attrs.isRegularFile) throw IOException("Invalid file: ${file.name}")
    val minimum = if (allowEmpty) 0L else 1L
    if (attrs.size() !in minimum..maxBytes) throw IOException("File size is invalid or too large: ${file.name}")
    val bytes = ByteArray(minOf(attrs.size() + 1, maxBytes + 1).toInt())
    var size = 0
    Files.newInputStream(file.toPath(), READ, NOFOLLOW_LINKS).use { input ->
        while (size < bytes.size) {
            val count = input.read(bytes, size, bytes.size - size)
            if (count < 0) break
            size += count
        }
        if (size > maxBytes || input.read() >= 0) throw IOException("File size is invalid or too large: ${file.name}")
    }
    if (size < minimum) throw IOException("File size is invalid or too large: ${file.name}")
    return bytes.copyOf(size)
}

internal fun readJson(file: File): JSONObject {
    if (file.length() > MAX_JSON_BYTES)
        throw IOException("Package JSON is too large: ${file.name}")
    return try {
        JSONObject(String(readBoundedFile(file, MAX_JSON_BYTES), Charsets.UTF_8))
    } catch (failure: IOException) {
        if (failure.message.orEmpty().contains("too large")) {
            throw IOException("Package JSON is too large: ${file.name}", failure)
        }
        throw IOException("Invalid package JSON: ${file.name}", failure)
    } catch (failure: Exception) {
        throw IOException("Invalid package JSON: ${file.name}", failure)
    }
}

internal fun relative(base: File, file: File) =
    base.toPath().relativize(file.toPath()).toString().replace('\\', '/')

internal fun requireDirectory(file: File) {
    rejectLink(file)
    if (!file.isDirectory && !file.mkdirs())
        throw IOException("Cannot create package directory: $file")
}

internal fun rejectLink(file: File) {
    if (Files.isSymbolicLink(file.toPath()))
        throw IOException("Symbolic links are unsupported in package storage: $file")
}

internal fun checkCancelled(cancelled: () -> Boolean) {
    if (cancelled() || Thread.currentThread().isInterrupted)
        throw CancellationException("Package import cancelled")
}

private val HEX_DIGITS = "0123456789abcdef".toCharArray()

/** Lowercase hex without per-byte String.format Formatter allocations. */
internal fun ByteArray.hexLower(): String {
    val chars = CharArray(size * 2)
    for (index in indices) {
        val value = this[index].toInt() and 0xff
        chars[index * 2] = HEX_DIGITS[value ushr 4]
        chars[index * 2 + 1] = HEX_DIGITS[value and 0x0f]
    }
    return String(chars)
}
