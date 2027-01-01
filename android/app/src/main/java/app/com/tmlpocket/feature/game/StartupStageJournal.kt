package app.com.tmlpocket.feature.game

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Reusable non-fsync writer for the best-effort `stage` breadcrumb.
 * Page cache survives process death (crash/kill), which is the failure mode the stage file reports;
 * avoiding AtomicFile fsync+rename on every progress write removes repeated flash flushes while
 * critical markers (session.json, process.json, exit/exception markers) keep AtomicFile durability.
 */
internal class StageProgressWriter(private val file: File) {
    private var randomAccess: RandomAccessFile? = null
    private var channel: FileChannel? = null

    @Synchronized
    fun write(detail: String) {
        val text = if (detail.length > 2000) detail.substring(0, 2000) else detail
        val bytes = text.toByteArray(Charsets.UTF_8)
        var ch = channel
        if (ch == null || !ch.isOpen) {
            file.parentFile?.mkdirs()
            val raf = RandomAccessFile(file, "rw")
            randomAccess = raf
            ch = raf.channel
            channel = ch
        }
        ch.truncate(0)
        ch.position(0L)
        val wrapped = ByteBuffer.wrap(bytes)
        while (wrapped.hasRemaining()) ch.write(wrapped)
    }

    @Synchronized
    fun close() {
        runCatching { randomAccess?.close() }
        channel = null
        randomAccess = null
    }
}

/** Latest-only progress for one game process. Critical markers still flush synchronously. */
internal class StartupStageJournal(
    val session: String,
    private val onClose: () -> Unit = {},
    private val write: (String) -> Unit,
) {
    private val worker = ScheduledThreadPoolExecutor(1) { task ->
        Thread(task, "GameStageWriter").apply { isDaemon = true }
    }.apply {
        setKeepAliveTime(5, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
        setExecuteExistingDelayedTasksAfterShutdownPolicy(false)
    }

    private val ioLock = Any()
    private val closeLock = Any()
    private var latest: String? = null
    private var saved: String? = null
    private var scheduled = false
    private var nextWrite = System.nanoTime()
    @Volatile private var closeHookCalled = false

    @Synchronized
    fun record(detail: String) {
        if (worker.isShutdown) return
        val value = detail.take(2000)
        if (latest == value && saved == value) return
        latest = value
        if (scheduled) return
        // If scheduling fails, keep the latest detail available for the next flush.
        scheduled = runCatching {
            worker.schedule({ drain(fromWorker = true, closing = false) }, nextWrite - System.nanoTime(), TimeUnit.NANOSECONDS)
        }.isSuccess
    }

    fun flush() = drain(fromWorker = false, closing = false)

    fun close() {
        drain(fromWorker = false, closing = true)
        synchronized(closeLock) {
            if (!closeHookCalled) {
                closeHookCalled = true
                runCatching { onClose() }
            }
        }
    }

    // Take the snapshot only after acquiring the I/O lock. A delayed worker can never
    // overwrite a newer flush, and progress producers never wait for a disk write.
    private fun drain(fromWorker: Boolean, closing: Boolean): Unit = synchronized(ioLock) {
        val value = synchronized(this) {
            if (worker.isShutdown) return
            if (closing) worker.shutdown()
            if (fromWorker) scheduled = false
            val detail = latest ?: return
            if (saved == detail) return
            nextWrite = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(200)
            detail
        }
        // Keep failed writes retryable without blocking the failure or exit marker.
        if (runCatching { write(value) }.isSuccess) synchronized(this) { saved = value }
    }
}
