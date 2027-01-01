package app.com.tmlpocket.feature.installation.domain

import java.io.File
import java.util.concurrent.CancellationException

internal data class ArchiveZipLimits(
    val maxArchiveBytes: Long = 8L shl 30,
    val maxTotalBytes: Long = 16L shl 30,
    val maxFileBytes: Long = 2L shl 30,
    val maxEntries: Int = 100_000,
    val maxNameBytes: Int = 1024,
    val maxDepth: Int = 64,
    val maxReadBytes: Long = maxTotalBytes,
)

internal data class ArchiveZipEntry(
    val name: String,
    val directory: Boolean,
    val size: Long,
    val compressedSize: Long,
    val crc: Long,
    val method: Int,
)

internal data class ArchiveZipSummary(
    val entries: Long,
    val files: Long,
    val bytes: Long,
)

/** Bounded ZIP backend. Android registers the Rust implementation at process startup. */
internal interface ArchiveZipBackend {
    fun list(
        archive: File,
        limits: ArchiveZipLimits,
        cancelled: () -> Boolean,
    ): List<ArchiveZipEntry>

    fun readEntries(
        archive: File,
        names: List<String>,
        limits: ArchiveZipLimits,
    ): List<ByteArray?>

    fun extract(
        archive: File,
        destination: File?,
        prefix: String?,
        saveOnly: Boolean,
        syncFiles: Boolean,
        limits: ArchiveZipLimits,
        cancelled: () -> Boolean,
        progress: (String, Int, Int) -> Unit,
    ): ArchiveZipSummary

    fun writeTree(
        sourceRoot: File,
        destination: File,
        roots: List<String>,
        sync: Boolean,
        limits: ArchiveZipLimits,
        cancelled: () -> Boolean,
        progress: (String, Int, Int) -> Unit,
    ): ArchiveZipSummary

    fun writeFiles(
        destination: File,
        files: List<Pair<String, File>>,
        sync: Boolean,
        compress: Boolean,
        limits: ArchiveZipLimits,
        cancelled: () -> Boolean,
        progress: (String, Int, Int) -> Unit,
    ): ArchiveZipSummary
}

internal object ArchiveZipRegistry {
    @Volatile var instance: ArchiveZipBackend? = null
}

internal object ArchiveZip {
    private val backend: ArchiveZipBackend get() = ArchiveZipRegistry.instance ?: JvmArchiveZip

    fun list(
        archive: File,
        limits: ArchiveZipLimits = ArchiveZipLimits(),
        cancelled: () -> Boolean = { false },
    ): List<ArchiveZipEntry> = backend.list(archive, limits, cancelled)

    fun readEntries(
        archive: File,
        names: List<String>,
        limits: ArchiveZipLimits = ArchiveZipLimits(),
    ): List<ByteArray?> = backend.readEntries(archive, names, limits)

    fun extract(
        archive: File,
        destination: File?,
        prefix: String? = null,
        saveOnly: Boolean = false,
        syncFiles: Boolean = false,
        limits: ArchiveZipLimits = ArchiveZipLimits(),
        cancelled: () -> Boolean = { false },
        progress: (String, Int, Int) -> Unit = { _, _, _ -> },
    ): ArchiveZipSummary = backend.extract(
        archive, destination, prefix, saveOnly, syncFiles, limits, cancelled, progress,
    )

    fun writeTree(
        sourceRoot: File,
        destination: File,
        roots: List<String>,
        sync: Boolean,
        limits: ArchiveZipLimits = ArchiveZipLimits(),
        cancelled: () -> Boolean = { false },
        progress: (String, Int, Int) -> Unit = { _, _, _ -> },
    ): ArchiveZipSummary = backend.writeTree(
        sourceRoot, destination, roots, sync, limits, cancelled, progress,
    )

    fun writeFiles(
        destination: File,
        files: List<Pair<String, File>>,
        sync: Boolean,
        compress: Boolean,
        limits: ArchiveZipLimits = ArchiveZipLimits(),
        cancelled: () -> Boolean = { false },
        progress: (String, Int, Int) -> Unit = { _, _, _ -> },
    ): ArchiveZipSummary = backend.writeFiles(
        destination, files, sync, compress, limits, cancelled, progress,
    )

    internal fun checkCancelled(cancelled: () -> Boolean) {
        if (cancelled() || Thread.currentThread().isInterrupted) {
            throw CancellationException("Operation canceled.")
        }
    }
}
