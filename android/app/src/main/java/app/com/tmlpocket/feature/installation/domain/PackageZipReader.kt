package app.com.tmlpocket.feature.installation.domain

import java.io.File
import java.io.IOException
import java.util.zip.ZipException

/** Extracts game packages through the bounded native archive backend. */
internal enum class PackageZipReader {
    NATIVE;

    fun extract(
        archive: File,
        staging: File,
        cancelled: () -> Boolean,
        progress: (String, Int) -> Unit,
    ) {
        checkCancelled(cancelled)
        val limits = ArchiveZipLimits(
            maxArchiveBytes = MAX_ARCHIVE_BYTES,
            maxTotalBytes = MAX_EXTRACTED_BYTES,
            maxFileBytes = MAX_FILE_BYTES,
            maxEntries = MAX_ENTRIES,
            maxNameBytes = 1024,
            maxDepth = 64,
        )
        try {
            val entries = ArchiveZip.list(archive, limits) {
                checkCancelled(cancelled)
                false
            }
            val declaredTotal = entries.fold(0L) { total, entry ->
                if (entry.size < 0 || entry.size > MAX_FILE_BYTES) {
                    throw IOException("ZIP entry has an invalid size")
                }
                val next = total + entry.size
                if (next > MAX_EXTRACTED_BYTES) throw IOException("ZIP expands beyond the package size limit")
                next
            }
            if (staging.usableSpace < declaredTotal + SPACE_RESERVE) {
                throw IOException("Insufficient space to import package")
            }
            ArchiveZip.extract(
                archive = archive,
                destination = staging,
                prefix = null,
                saveOnly = false,
                syncFiles = false,
                limits = limits,
                cancelled = { cancelled() || Thread.currentThread().isInterrupted },
            ) { stage, current, total ->
                val percent = if (total <= 0) 0 else ((current.toLong() * 85) / total).toInt()
                progress(stage, percent.coerceIn(0, 85))
            }
        } catch (failure: IOException) {
            val message = failure.message.orEmpty()
            if (failure is ZipException || FORMAT_ERRORS.any { message.contains(it) }) {
                throw ZipException(message).also { it.initCause(failure) }
            }
            throw failure
        }
    }

    companion object {
        private const val MAX_ENTRIES = 100_000
        private const val MAX_ARCHIVE_BYTES = 8L * 1024 * 1024 * 1024
        private const val MAX_EXTRACTED_BYTES = 16L * 1024 * 1024 * 1024
        private const val MAX_FILE_BYTES = 2L * 1024 * 1024 * 1024
        private const val SPACE_RESERVE = 32L * 1024 * 1024
        private val FORMAT_ERRORS = listOf(
            "Invalid ZIP", "Invalid or oversized ZIP", "Truncated ZIP", "Inconsistent ZIP",
            "ZIP directory", "ZIP end", "ZIP entry checksum", "ZIP entry has an invalid size",
            "ZIP expands beyond", "ZIP exceeds", "ZIP has an invalid entry count",
            "Unsupported ZIP compression", "ZIP links", "encrypted entries",
        )
    }
}
