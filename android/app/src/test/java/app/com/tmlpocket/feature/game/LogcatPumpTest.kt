package app.com.tmlpocket.feature.game

import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LogcatPumpTest {
    @get:Rule val temporary = TemporaryFolder()

    private class ChunkedInputStream(private val chunks: List<ByteArray>) : InputStream() {
        private var chunkIndex = 0
        private var offset = 0

        override fun read(): Int {
            if (chunkIndex >= chunks.size) return -1
            val value = chunks[chunkIndex][offset++].toInt() and 0xff
            if (offset >= chunks[chunkIndex].size) {
                chunkIndex++
                offset = 0
            }
            return value
        }

        override fun read(buffer: ByteArray, off: Int, length: Int): Int {
            if (chunkIndex >= chunks.size) return -1
            val available = chunks[chunkIndex].size - offset
            val toCopy = minOf(length, available)
            System.arraycopy(chunks[chunkIndex], offset, buffer, off, toCopy)
            offset += toCopy
            if (offset >= chunks[chunkIndex].size) {
                chunkIndex++
                offset = 0
            }
            return toCopy
        }
    }

    private class TrackingOutputStream : OutputStream() {
        val bytes = java.io.ByteArrayOutputStream()
        var flushCount = 0

        override fun write(b: Int) {
            bytes.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            bytes.write(b, off, len)
        }

        override fun flush() {
            flushCount++
        }

        override fun close() = Unit
    }

    @Test
    fun chunkedInputPreservesLinesCrLfAndTrailingPartial() {
        val expected = "alpha\nbeta\n\ngamma-tail\n"
        for (chunkSize in listOf(1, 2, 3, 7, 64)) {
            val raw = "alpha\r\nbeta\n\ngamma-tail".toByteArray(Charsets.UTF_8)
            val chunks = raw.asList().chunked(chunkSize) { part ->
                ByteArray(part.size) { i -> part[i] }
            }
            val folder = temporary.newFolder("chunk-$chunkSize")
            LogcatPump.run(ChunkedInputStream(chunks), folder)
            assertEquals("chunkSize=$chunkSize", expected, File(folder, "logcat.log").readText())
        }
    }

    @Test
    fun urgentLinesFlushImmediatelyAndIntervalFlushesLater() {
        val folder = temporary.newFolder("flush")
        val outputs = mutableListOf<TrackingOutputStream>()
        val opener: (File) -> OutputStream = { file ->
            TrackingOutputStream().let { tracking ->
                val real = file.outputStream().buffered(8192)
                outputs.add(tracking)
                object : OutputStream() {
                    override fun write(b: Int) { tracking.write(b); real.write(b) }
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        tracking.write(b, off, len); real.write(b, off, len)
                    }
                    override fun flush() { tracking.flush(); real.flush() }
                    override fun close() { tracking.close(); real.close() }
                }
            }
        }

        var now = 0L
        var flushesAfterPlainInitial = -1
        var flushesAfterIntervalLine = -1
        var flushesBeforeUrgent = -1
        val chunks = listOf(
            "plain line one\nplain line two\n".toByteArray(),
            "plain line three\n".toByteArray(),
            "plain line four\n".toByteArray(),
            "08-01 12:00:00  10  20 E Tag: FATAL detail\n".toByteArray(),
        )
        val scriptedInput = object : InputStream() {
            private var index = 0
            override fun read(): Int {
                val b = read(oneByte, 0, 1)
                return if (b < 0) -1 else b
            }
            private val oneByte = ByteArray(1)
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (index >= chunks.size) return -1
                val flushesSoFar = outputs.sumOf { it.flushCount }
                when (index) {
                    1 -> flushesAfterPlainInitial = flushesSoFar
                    2 -> flushesAfterIntervalLine = flushesSoFar
                    3 -> flushesBeforeUrgent = flushesSoFar
                }
                val chunk = chunks[index]
                if (index == 1) now = 1_000_000_001L
                index++
                System.arraycopy(chunk, 0, b, off, chunk.size)
                return chunk.size
            }
        }
        LogcatPump.run(
            scriptedInput, folder,
            flushBytes = 4096, flushIntervalNanos = 1_000_000_000L,
            monotonicNanos = { now }, outputOpener = opener,
        )
        assertEquals(0, flushesAfterPlainInitial)
        assertEquals(1, flushesAfterIntervalLine)
        assertEquals(1, flushesBeforeUrgent)
        // Interval flush (1) + urgent line flush (1) + final close flush (1) = 3 total flushes.
        assertEquals(3, outputs.sumOf { it.flushCount })
        val text = File(folder, "logcat.log").readText()
        assertEquals("plain line one\nplain line two\nplain line three\nplain line four\n08-01 12:00:00  10  20 E Tag: FATAL detail\n", text)
    }

    @Test
    fun oversizedLinesAreTruncatedAndRotationKeepsOnlyTwoBoundedFiles() {
        val folder = temporary.newFolder("rotate")
        val payload = buildString {
            repeat(30) { line ->
                append("line-$line-").append("x".repeat(200)).append('\n')
            }
        }.toByteArray(Charsets.UTF_8)
        LogcatPump.run(
            ByteArrayInputStream(payload), folder,
            maxFileBytes = 256, maxLineBytes = 64,
        )
        val files = folder.listFiles().orEmpty().sortedBy { it.name }
        assertEquals(listOf("logcat-previous.log", "logcat.log"), files.map { it.name })
        for (file in files) {
            assertTrue("file exceeds cap: ${file.length()}", file.length() <= 256)
            for (line in file.readLines()) {
                assertTrue(line.length <= 64)
            }
        }
        assertTrue(File(folder, "logcat.log").readLines().last().startsWith("line-29-"))
    }
}
