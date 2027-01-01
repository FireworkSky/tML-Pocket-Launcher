package app.com.tmlpocket.feature.renderers

import android.content.Context
import android.os.Build
import app.com.tmlpocket.feature.installation.domain.ArchiveZip
import app.com.tmlpocket.feature.installation.domain.ArchiveZipLimits
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.json.JSONObject

internal class ImportedVulkanDrivers(context: Context) {
    private val root = File(context.noBackupFilesDir, "vulkan-drivers")

    data class Driver(val id: String, val name: String, val library: File)

    companion object {
        const val MAX_BYTES = 256L * 1024 * 1024
        private val idPattern = Regex("custom-[0-9a-f]{64}")
        internal val libraryPattern = Regex("[A-Za-z0-9_][A-Za-z0-9_.+@-]{0,159}\\.so(?:\\.[0-9]+)*")
    }

    fun find(id: String): Driver? {
        if (!idPattern.matches(id)) return null
        val directory = File(root, id)
        return runCatching {
            val meta = JSONObject(File(directory, "meta.json").readText())
            val libraryName = meta.getString("libraryName")
            require(libraryPattern.matches(libraryName))
            val library = File(directory, libraryName)
            check(library.isFile)
            val name = listOf(meta.getString("name"), meta.optString("driverVersion")).filter { it.isNotBlank() }.joinToString(" · ")
            Driver(id, name, library)
        }.getOrNull()
    }

    fun list(): List<Driver> = root.list().orEmpty().mapNotNull(::find).sortedBy { it.name }

    fun delete(id: String): Boolean {
        if (!idPattern.matches(id)) return false
        val directory = File(root, id)
        return directory.isDirectory && directory.deleteRecursively()
    }

    fun install(archive: File, cancelled: () -> Boolean): Driver {
        require(archive.length() in 1..MAX_BYTES) { "Driver package is empty or exceeds 256 MiB" }
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        archive.inputStream().use { input ->
            while (true) {
                if (cancelled()) throw InterruptedIOException("Cancelled")
                val count = input.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
            }
        }
        val id = "custom-" + hash.digest().joinToString("") { "%02x".format(it) }
        find(id)?.let { return it }
        check(root.isDirectory || root.mkdirs())
        val stage = Files.createTempDirectory(root.toPath(), ".import-").toFile()
        val rawDir = Files.createTempDirectory(root.toPath(), ".unpack-").toFile()
        try {
            val limits = ArchiveZipLimits(
                maxArchiveBytes = MAX_BYTES,
                maxTotalBytes = MAX_BYTES,
                maxFileBytes = MAX_BYTES,
                maxEntries = 512,
                maxNameBytes = 1024,
                maxDepth = 32,
            )
            val entries = try {
                val listed = ArchiveZip.list(archive, limits)
                require(listed.size in 2..512) { "Invalid Vulkan driver package" }
                ArchiveZip.extract(
                    archive = archive,
                    destination = rawDir,
                    limits = limits,
                    cancelled = { cancelled() || Thread.currentThread().isInterrupted },
                )
                listed
            } catch (failure: CancellationException) {
                throw InterruptedIOException("Cancelled")
            } catch (failure: IOException) {
                throw IllegalArgumentException(failure.message ?: "Invalid Vulkan driver package", failure)
            }
            var remaining = MAX_BYTES
            for (entry in entries) {
                if (cancelled()) throw InterruptedIOException("Cancelled")
                val name = entry.name
                if (entry.directory || (name != "meta.json" && !libraryPattern.matches(name))) continue
                val limit = if (name == "meta.json") minOf(remaining, 64 * 1024L) else remaining
                require(entry.size in 1..limit) { "Invalid Vulkan driver package" }
                val dest = File(stage, name)
                require(dest.parentFile == stage && dest.createNewFile()) { "Invalid Vulkan driver package" }
                var copied = 0L
                val sourceFile = File(rawDir, name)
                require(sourceFile.isFile) { "Invalid Vulkan driver package" }
                sourceFile.inputStream().use { input ->
                    dest.outputStream().use { output ->
                        while (true) {
                            if (cancelled()) throw InterruptedIOException("Cancelled")
                            val count = input.read(buffer)
                            if (count < 0) break
                            copied += count
                            require(copied <= entry.size && copied <= remaining) { "Invalid Vulkan driver package" }
                            output.write(buffer, 0, count)
                        }
                    }
                }
                require(copied == entry.size) { "Invalid Vulkan driver package" }
                if (name != "meta.json") {
                    val header = ByteArray(20)
                    require(copied >= 64) { "The driver must contain ARM64 shared libraries" }
                    DataInputStream(dest.inputStream()).use { it.readFully(header) }
                    require(header.copyOfRange(0, 6).contentEquals(byteArrayOf(127, 69, 76, 70, 2, 1)) &&
                        header[16] == 3.toByte() && header[17] == 0.toByte() &&
                        header[18] == 183.toByte() && header[19] == 0.toByte()) { "The driver must contain ARM64 shared libraries" }
                }
                check(dest.setReadOnly())
                remaining -= copied
            }
            val metaFile = File(stage, "meta.json")
            require(metaFile.isFile && metaFile.length() in 1..65536) {
                "The driver ZIP must contain a valid meta.json at its root"
            }
            val meta = JSONObject(metaFile.readText())
            require(meta.optInt("schemaVersion", 1) == 1 && meta.optString("name").isNotBlank()) { "Invalid Vulkan driver package" }
            require(meta.optInt("minApi", 0) <= Build.VERSION.SDK_INT) { "This driver requires a newer Android version" }
            val library = meta.optString("libraryName")
            require(libraryPattern.matches(library) && File(stage, library).isFile) { "The library named in the driver manifest is missing or invalid" }
            if (cancelled()) throw InterruptedIOException("Cancelled")
            val installed = File(root, id)
            if (installed.exists() && find(id) == null) installed.deleteRecursively()
            check(stage.renameTo(installed) || find(id) != null) { "Could not save the driver package" }
            return checkNotNull(find(id))
        } finally {
            if (rawDir.exists()) rawDir.deleteRecursively()
            if (stage.exists()) stage.deleteRecursively()
        }
    }
}
