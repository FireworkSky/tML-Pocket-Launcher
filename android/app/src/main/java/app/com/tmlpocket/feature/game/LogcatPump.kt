package app.com.tmlpocket.feature.game

import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * Byte-oriented logcat sink with fixed reusable buffers.
 * Avoids allocating a String and ByteArray for every log line while preserving bounded rotation,
 * line truncation, urgent-line flushes, and the 512 KiB file cap. Pure JVM for host unit testing.
 */
internal object LogcatPump {
    internal const val DEFAULT_MAX_FILE_BYTES = 512 * 1024
    internal const val DEFAULT_MAX_LINE_BYTES = 16_000
    internal const val DEFAULT_FLUSH_BYTES = 4096
    internal const val DEFAULT_FLUSH_INTERVAL_NANOS = 1_000_000_000L

    private val URGENT_FATAL = byteArrayOf('F'.code.toByte(), 'A'.code.toByte(), 'T'.code.toByte(), 'A'.code.toByte(), 'L'.code.toByte())
    private val URGENT_ERROR = byteArrayOf(' '.code.toByte(), 'E'.code.toByte(), ' '.code.toByte())
    private val URGENT_FATAL_SHORT = byteArrayOf(' '.code.toByte(), 'F'.code.toByte(), ' '.code.toByte())

    private fun containsMarker(data: ByteArray, length: Int, marker: ByteArray): Boolean {
        if (length < marker.size) return false
        val last = length - marker.size
        for (i in 0..last) {
            if (data[i] != marker[0]) continue
            var matched = true
            for (j in 1 until marker.size) {
                if (data[i + j] != marker[j]) {
                    matched = false
                    break
                }
            }
            if (matched) return true
        }
        return false
    }

    fun run(
        input: InputStream,
        folder: File,
        maxFileBytes: Int = DEFAULT_MAX_FILE_BYTES,
        maxLineBytes: Int = DEFAULT_MAX_LINE_BYTES,
        flushBytes: Int = DEFAULT_FLUSH_BYTES,
        flushIntervalNanos: Long = DEFAULT_FLUSH_INTERVAL_NANOS,
        monotonicNanos: () -> Long = { System.nanoTime() },
        outputOpener: (File) -> OutputStream = { file -> file.outputStream().buffered(8192) },
    ) {
        require(maxFileBytes > 0 && maxLineBytes > 0 && flushBytes > 0 && flushIntervalNanos > 0) {
            "Invalid logcat pump limits"
        }
        folder.mkdirs()
        val session = Session(
            folder, maxFileBytes, maxLineBytes, flushBytes, flushIntervalNanos, monotonicNanos, outputOpener,
        )
        try {
            session.pump(input)
        } finally {
            session.closeQuietly()
        }
    }

    private class Session(
        private val folder: File,
        private val maxFileBytes: Int,
        private val maxLineBytes: Int,
        private val flushBytes: Int,
        private val flushIntervalNanos: Long,
        private val monotonicNanos: () -> Long,
        private val outputOpener: (File) -> OutputStream,
    ) {
        private val lineBuffer = ByteArray(maxLineBytes)
        private val readBuffer = ByteArray(32 * 1024)
        private var lineLength = 0
        private var lineSawBytes = false
        private var file = File(folder, "logcat.log")
        private var output: OutputStream = outputOpener(file)
        private var size = 0
        private var pendingFlushBytes = 0
        private var lastFlushNanos = monotonicNanos()

        fun pump(input: InputStream) {
            while (true) {
                val count = input.read(readBuffer)
                if (count < 0) break
                if (count == 0) continue
                var segmentStart = 0
                for (index in 0 until count) {
                    if (readBuffer[index] != '\n'.code.toByte() && index != count - 1) continue
                    val atNewline = readBuffer[index] == '\n'.code.toByte()
                    val segmentEnd = if (atNewline) index else index + 1
                    appendSegment(readBuffer, segmentStart, segmentEnd - segmentStart)
                    if (atNewline) {
                        emitLine(trimTrailingCr = true)
                        segmentStart = index + 1
                    }
                }
            }
            if (lineLength > 0 || lineSawBytes) {
                emitLine(trimTrailingCr = true)
            }
        }

        private fun appendSegment(source: ByteArray, offset: Int, length: Int) {
            if (length <= 0) return
            lineSawBytes = true
            val room = maxLineBytes - lineLength
            if (room <= 0) return
            val toCopy = minOf(room, length)
            System.arraycopy(source, offset, lineBuffer, lineLength, toCopy)
            lineLength += toCopy
        }

        private fun emitLine(trimTrailingCr: Boolean) {
            var effectiveLength = lineLength
            if (trimTrailingCr && effectiveLength > 0 && lineBuffer[effectiveLength - 1] == '\r'.code.toByte()) {
                effectiveLength--
            }
            val bytesWritten = effectiveLength + 1
            if (size + bytesWritten > maxFileBytes && size > 0) {
                rotate()
            }
            output.write(lineBuffer, 0, effectiveLength)
            output.write('\n'.code)
            size += bytesWritten
            pendingFlushBytes += bytesWritten
            lineLength = 0
            lineSawBytes = false

            val now = monotonicNanos()
            val urgent = containsMarker(lineBuffer, effectiveLength, URGENT_FATAL) ||
                containsMarker(lineBuffer, effectiveLength, URGENT_ERROR) ||
                containsMarker(lineBuffer, effectiveLength, URGENT_FATAL_SHORT)
            if (urgent || pendingFlushBytes >= flushBytes || now - lastFlushNanos >= flushIntervalNanos) {
                output.flush()
                pendingFlushBytes = 0
                lastFlushNanos = now
            }
        }

        private fun rotate() {
            runCatching { output.flush() }
            output.close()
            val previous = File(folder, "logcat-previous.log")
            previous.delete()
            check(file.renameTo(previous)) { "Could not rotate logcat.log" }
            file = File(folder, "logcat.log")
            output = outputOpener(file)
            size = 0
            pendingFlushBytes = 0
            lastFlushNanos = monotonicNanos()
        }

        fun closeQuietly() {
            runCatching { output.flush() }
            runCatching { output.close() }
        }
    }
}
