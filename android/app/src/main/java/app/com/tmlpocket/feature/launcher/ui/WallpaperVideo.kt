package app.com.tmlpocket.feature.launcher.ui

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.webkit.WebResourceResponse
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.UUID

/** Only the selected document is copied. The private copy is a seekable same-origin resource. */
internal class WallpaperVideo(private val context: Context) {
    private val directory = File(context.noBackupFilesDir, "wallpaper")
    private val selected = context.getSharedPreferences("wallpaper-video", Context.MODE_PRIVATE)

    fun importDocument(uri: Uri) {
        require(uri.scheme == "content")
        directory.mkdirs()
        val next = File(directory, UUID.randomUUID().toString())
        try {
            requireNotNull(context.contentResolver.openInputStream(uri)).use { input ->
                next.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= 512L * 1024 * 1024) { "请选择 512 MB 以内的视频。" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            require(next.length() > 0) { "视频文件为空，请重新选择。" }
            val extractor = MediaExtractor()
            val hasVideoTrack = try {
                next.inputStream().use { stream ->
                    extractor.setDataSource(stream.fd, 0, next.length())
                    (0 until extractor.trackCount).any { track ->
                        extractor.getTrackFormat(track).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
                    }
                }
            } finally { extractor.release() }
            require(hasVideoTrack) { "未识别到视频轨道，请选择本地视频。" }
            val metadata = MediaMetadataRetriever()
            val detected = try {
                runCatching {
                    next.inputStream().use { stream ->
                        metadata.setDataSource(stream.fd, 0, next.length())
                        metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
                    }
                }.getOrNull()
            } finally { metadata.release() }
            val mime = listOf(detected, context.contentResolver.getType(uri)).firstOrNull {
                it != null && it.startsWith("video/") && it != "video/*"
            } ?: "application/octet-stream"
            synchronized(lock) {
                val old = selected.getString("file", null)
                check(selected.edit().putString("file", next.name).putString("mime", mime).commit())
                old?.let { File(directory, it).delete() }
            }
        } catch (error: Exception) {
            next.delete()
            throw error
        }
    }

    fun currentFile(): File? = synchronized(lock) {
        selected.getString("file", null)?.let { File(directory, it) }?.takeIf { it.isFile && it.length() > 0 }
    }

    fun remove() = synchronized(lock) {
        val old = selected.getString("file", null)
        check(selected.edit().clear().commit())
        old?.let { File(directory, it).delete() }
        true
    }

    fun serve(range: String?): WebResourceResponse = synchronized(lock) {
        val name = selected.getString("file", null)
        val file = name?.let { runCatching { RandomAccessFile(File(directory, it), "r") }.getOrNull() }
            ?: return@synchronized empty(404, "Not Found")
        try {
            val length = file.length()
            val slice = if (range == null) 0L until length else byteRange(range, length)
            if (slice == null || slice.isEmpty()) {
                file.close()
                return@synchronized empty(416, "Range Not Satisfiable", mapOf("Content-Range" to "bytes */$length"))
            }
            val count = slice.last - slice.first + 1
            val headers = mutableMapOf("Accept-Ranges" to "bytes", "Cache-Control" to "no-store", "Content-Length" to count.toString())
            if (range != null) headers["Content-Range"] = "bytes ${slice.first}-${slice.last}/$length"
            file.seek(slice.first)
            val stream = object : InputStream() {
                var remaining = count
                override fun read(): Int = if (remaining <= 0) -1 else file.read().also { if (it >= 0) remaining-- }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (len == 0) return 0
                    if (remaining <= 0) return -1
                    return file.read(b, off, minOf(len.toLong(), remaining).toInt()).also { if (it > 0) remaining -= it }
                }
                override fun available(): Int = remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                override fun skip(n: Long): Long {
                    val count = n.coerceIn(0, remaining)
                    file.seek(file.filePointer + count)
                    remaining -= count
                    return count
                }
                override fun close() = file.close()
            }
            WebResourceResponse(selected.getString("mime", "video/mp4"), null,
                if (range == null) 200 else 206, if (range == null) "OK" else "Partial Content", headers, stream)
        } catch (_: Exception) {
            file.close()
            empty(500, "Read Error")
        }
    }

    private fun byteRange(header: String, length: Long): LongRange? {
        val match = Regex("bytes=(\\d*)-(\\d*)", RegexOption.IGNORE_CASE).matchEntire(header.trim()) ?: return null
        val (start, end) = match.destructured
        if (start.isEmpty()) {
            val suffix = end.toLongOrNull() ?: return null
            return (length - suffix).coerceAtLeast(0) until length
        }
        val first = start.toLongOrNull() ?: return null
        val last = if (end.isEmpty()) length - 1 else end.toLongOrNull() ?: return null
        return first..minOf(last, length - 1)
    }

    private fun empty(code: Int, reason: String, headers: Map<String, String> = emptyMap()) =
        WebResourceResponse("text/plain", "UTF-8", code, reason, headers, ByteArray(0).inputStream())

    companion object { private val lock = Any() }
}
