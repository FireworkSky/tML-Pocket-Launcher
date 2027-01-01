package app.com.tmlpocket.core.platform

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

internal data class NativeArchiveEntry(
    val name: String,
    val directory: Boolean,
    val size: Long,
    val compressedSize: Long,
    val crc: Long,
    val method: Int,
)

internal data class NativeArchiveSummary(
    val entries: Long,
    val files: Long,
    val bytes: Long,
)

/** JNI bridge to the bounded native ZIP reader and save archive writer. */
internal object NativeArchive {
    val isLoaded: Boolean = runCatching {
        try {
            System.loadLibrary("main")
        } catch (error: UnsatisfiedLinkError) {
            if (error.message?.contains("dl_unwind_find_exidx") != true) throw error
            System.loadLibrary("tml_arm_unwind")
            System.loadLibrary("main")
        }
        true
    }.getOrDefault(false)

    fun interface Progress {
        fun update(stage: String, current: Int, total: Int): Boolean
    }

    private external fun nativeZipList(
        path: String,
        maxArchive: Long,
        maxTotal: Long,
        maxFile: Long,
        maxEntries: Int,
        maxName: Int,
        maxDepth: Int,
    ): ByteArray?

    private external fun nativeZipReadEntries(
        path: String,
        names: Array<String>,
        maxArchive: Long,
        maxTotal: Long,
        maxFile: Long,
        maxRead: Long,
    ): ByteArray?

    private external fun nativeZipExtract(
        archive: String,
        destination: String?,
        prefix: String?,
        saveOnly: Boolean,
        syncFiles: Boolean,
        maxArchive: Long,
        maxTotal: Long,
        maxFile: Long,
        maxEntries: Int,
        maxName: Int,
        maxDepth: Int,
        progress: Progress?,
    ): ByteArray?

    private external fun nativeZipWriteFiles(
        destination: String,
        paths: Array<String>,
        names: Array<String>,
        sync: Boolean,
        compress: Boolean,
        maxTotal: Long,
        maxEntries: Int,
        maxName: Int,
        maxDepth: Int,
        progress: Progress?,
    ): ByteArray?

    private external fun nativeZipWriteTree(
        sourceRoot: String,
        destination: String,
        roots: Array<String>,
        sync: Boolean,
        maxTotal: Long,
        maxEntries: Int,
        maxName: Int,
        maxDepth: Int,
        progress: Progress?,
    ): ByteArray?

    fun listEntries(
        archive: File,
        maxArchive: Long = 8L shl 30,
        maxTotal: Long = 16L shl 30,
        maxFile: Long = 2L shl 30,
        maxEntries: Int = 100_000,
        maxName: Int = 1024,
        maxDepth: Int = 64,
    ): List<NativeArchiveEntry>? {
        if (!isLoaded) return null
        val bytes = nativeZipList(
            archive.absolutePath, maxArchive, maxTotal, maxFile, maxEntries, maxName, maxDepth,
        ) ?: throw IOException("The archive reader is unavailable.")
        val reader = Response(bytes)
        if (reader.status() != 0) throw IOException(reader.error())
        val count = reader.int().coerceIn(0, maxEntries)
        return List(count) {
            NativeArchiveEntry(
                name = reader.string(),
                directory = reader.byte() != 0,
                size = reader.long(),
                compressedSize = reader.long(),
                crc = reader.int().toLong() and 0xffffffffL,
                method = reader.short(),
            )
        }
    }

    fun readEntries(
        archive: File,
        names: List<String>,
        maxArchive: Long = 8L shl 30,
        maxTotal: Long = 16L shl 30,
        maxFile: Long = 2L shl 30,
        maxRead: Long = 4L shl 20,
    ): List<ByteArray?>? {
        if (!isLoaded) return null
        require(names.size <= 64) { "Too many requested archive entries." }
        val bytes = nativeZipReadEntries(
            archive.absolutePath, names.toTypedArray(), maxArchive, maxTotal, maxFile, maxRead,
        ) ?: throw IOException("The archive reader is unavailable.")
        val reader = Response(bytes)
        if (reader.status() != 0) throw IOException(reader.error())
        val count = reader.int()
        require(count in 0..names.size) { "Invalid archive response." }
        return List(count) {
            if (reader.byte() == 1) reader.bytes(reader.long(), maxRead) else null
        }
    }

    fun extract(
        archive: File,
        destination: File?,
        prefix: String?,
        saveOnly: Boolean,
        syncFiles: Boolean,
        maxArchive: Long = 8L shl 30,
        maxTotal: Long = 16L shl 30,
        maxFile: Long = 2L shl 30,
        maxEntries: Int = 100_000,
        maxName: Int = 1024,
        maxDepth: Int = 64,
        cancelled: () -> Boolean = { false },
        progress: (String, Int, Int) -> Unit = { _, _, _ -> },
    ): NativeArchiveSummary? {
        if (!isLoaded) return null
        val callback = Progress { stage, current, total ->
            if (cancelled() || Thread.currentThread().isInterrupted) false
            else {
                progress(stage, current, total)
                true
            }
        }
        if (cancelled()) throw CancellationException("Package import cancelled")
        val bytes = nativeZipExtract(
            archive.absolutePath,
            destination?.absolutePath,
            prefix,
            saveOnly,
            syncFiles,
            maxArchive,
            maxTotal,
            maxFile,
            maxEntries,
            maxName,
            maxDepth,
            callback,
        ) ?: throw IOException("The archive reader is unavailable.")
        return parseAction(bytes)
    }

    fun writeTree(
        sourceRoot: File,
        destination: File,
        roots: List<String>,
        sync: Boolean,
        maxTotal: Long = 16L shl 30,
        maxEntries: Int = 100_000,
        maxName: Int = 1024,
        maxDepth: Int = 64,
        cancelled: () -> Boolean = { false },
        progress: (String, Int, Int) -> Unit = { _, _, _ -> },
    ): NativeArchiveSummary? {
        if (!isLoaded) return null
        val callback = Progress { stage, current, total ->
            if (cancelled() || Thread.currentThread().isInterrupted) false
            else {
                progress(stage, current, total)
                true
            }
        }
        if (cancelled()) throw CancellationException("Save operation canceled.")
        val bytes = nativeZipWriteTree(
            sourceRoot.absolutePath,
            destination.absolutePath,
            roots.toTypedArray(),
            sync,
            maxTotal,
            maxEntries,
            maxName,
            maxDepth,
            callback,
        ) ?: throw IOException("The archive writer is unavailable.")
        return parseAction(bytes)
    }

    fun writeFiles(
        destination: File,
        files: List<Pair<String, File>>,
        sync: Boolean,
        compress: Boolean,
        maxTotal: Long = 192L shl 20,
        maxEntries: Int = 10_000,
        maxName: Int = 1024,
        maxDepth: Int = 64,
        cancelled: () -> Boolean = { false },
        progress: (String, Int, Int) -> Unit = { _, _, _ -> },
    ): NativeArchiveSummary? {
        if (!isLoaded) return null
        if (files.isEmpty() || files.size > 4096 || files.size > maxEntries) {
            throw IOException("Invalid file count for archive.")
        }
        val callback = Progress { stage, current, total ->
            if (cancelled() || Thread.currentThread().isInterrupted) false
            else {
                progress(stage, current, total)
                true
            }
        }
        if (cancelled()) throw CancellationException("Operation canceled.")
        val bytes = nativeZipWriteFiles(
            destination.absolutePath,
            files.map { it.second.absolutePath }.toTypedArray(),
            files.map { it.first }.toTypedArray(),
            sync,
            compress,
            maxTotal,
            maxEntries,
            maxName,
            maxDepth,
            callback,
        ) ?: throw IOException("The archive writer is unavailable.")
        return parseAction(bytes)
    }

    private fun parseAction(bytes: ByteArray): NativeArchiveSummary {
        val reader = Response(bytes)
        return when (reader.status()) {
            0 -> NativeArchiveSummary(reader.long(), reader.long(), reader.long())
            1 -> throw CancellationException("Operation canceled.")
            else -> throw IOException(reader.error())
        }
    }

    private class Response(bytes: ByteArray) {
        private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        fun status(): Int = byte()

        fun byte(): Int {
            require(buffer.remaining() >= 1) { "Invalid archive response." }
            return buffer.get().toInt() and 0xff
        }

        fun short(): Int {
            require(buffer.remaining() >= 2) { "Invalid archive response." }
            return buffer.short.toInt() and 0xffff
        }

        fun int(): Int {
            require(buffer.remaining() >= 4) { "Invalid archive response." }
            return buffer.int
        }

        fun long(): Long {
            require(buffer.remaining() >= 8) { "Invalid archive response." }
            return buffer.long
        }

        fun bytes(length: Long, max: Long): ByteArray {
            require(length in 0..max && length <= buffer.remaining()) { "Invalid archive response." }
            val out = ByteArray(length.toInt())
            buffer.get(out)
            return out
        }

        fun string(): String {
            val length = int()
            require(length in 0..1_048_576 && length <= buffer.remaining()) { "Invalid archive response." }
            val out = ByteArray(length)
            buffer.get(out)
            return String(out, Charsets.UTF_8)
        }

        fun error(): String {
            if (buffer.remaining() < 4) return "Archive operation failed."
            return string()
        }
    }
}
