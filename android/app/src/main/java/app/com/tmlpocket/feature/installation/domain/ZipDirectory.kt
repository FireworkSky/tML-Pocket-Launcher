package app.com.tmlpocket.feature.installation.domain

import java.io.File
import java.io.RandomAccessFile

internal object ZipDirectory {
    /** Bound and walk the central directory before ZipFile can allocate its entry table.
     * Also reject Unix links/special files and DOS reparse points, which ZipFile hides.
     * ZIP64 is needed for individual worlds/archives larger than 4 GiB.
     */
    fun inspect(archive: File, length: Long, maxBytes: Long, maxEntries: Int, checkCancelled: () -> Unit): Int {
        requireDirectory(length in 22..maxBytes) { "备份文件超过 16 GiB 或不完整。" }
        RandomAccessFile(archive, "r").use { input ->
            val tail = ByteArray(minOf(length, 65557L).toInt())
            input.seek(length - tail.size)
            input.readFully(tail)
            val end = (tail.size - 22 downTo 0).firstOrNull {
                uint(tail, it) == 0x06054b50L && it + 22 + ushort(tail, it + 20) == tail.size
            } ?: throw java.util.zip.ZipException("备份缺少 ZIP 结束记录。")
            val endOffset = length - tail.size + end
            requireDirectory(ushort(tail, end + 4) == 0 && ushort(tail, end + 6) == 0 &&
                ushort(tail, end + 8) == ushort(tail, end + 10)) { "不支持分卷 ZIP 备份。" }
            var count = ushort(tail, end + 10).toLong()
            var size = uint(tail, end + 12)
            var offset = uint(tail, end + 16)
            var directoryEnd = endOffset
            if (count == 65535L || size == 0xffffffffL || offset == 0xffffffffL) {
                requireDirectory(endOffset >= 20) { "备份缺少 ZIP64 定位记录。" }
                input.seek(endOffset - 20)
                val locator = ByteArray(20).also { input.readFully(it) }
                requireDirectory(uint(locator, 0) == 0x07064b50L && uint(locator, 4) == 0L && uint(locator, 16) == 1L) {
                    "备份的 ZIP64 定位记录无效。"
                }
                val zip64Offset = ulong(locator, 8)
                requireDirectory(zip64Offset in 0..(endOffset - 76)) { "备份的 ZIP64 位置无效。" }
                input.seek(zip64Offset)
                val header = ByteArray(56).also { input.readFully(it) }
                val recordSize = ulong(header, 4)
                requireDirectory(uint(header, 0) == 0x06064b50L && recordSize in 44..4096 &&
                    zip64Offset + 12 + recordSize == endOffset - 20 &&
                    uint(header, 16) == 0L && uint(header, 20) == 0L &&
                    ulong(header, 24) == ulong(header, 32)) { "备份的 ZIP64 结束记录无效。" }
                count = ulong(header, 32)
                size = ulong(header, 40)
                offset = ulong(header, 48)
                directoryEnd = zip64Offset
            }
            requireDirectory(count in 1..maxEntries.toLong() && size in 46..(32L * 1024 * 1024) &&
                offset >= 0 && offset <= directoryEnd && size == directoryEnd - offset) { "备份的目录信息超过限制或无效。" }
            input.seek(offset)
            val header = ByteArray(46)
            repeat(count.toInt()) {
                checkCancelled()
                requireDirectory(input.filePointer <= directoryEnd - header.size) { "备份的 ZIP 目录不完整。" }
                input.readFully(header)
                val mode = (uint(header, 38) ushr 16).toInt() and 0xf000
                requireDirectory(uint(header, 0) == 0x02014b50L && ushort(header, 34) == 0 &&
                    ushort(header, 8) and 1 == 0 && mode in listOf(0, 0x8000, 0x4000) &&
                    uint(header, 38) and 0x400L == 0L) { "备份包含链接、特殊文件、加密或分卷条目。" }
                val nameLength = ushort(header, 28)
                requireDirectory(nameLength in 1..1024) { "备份中的文件路径过长。" }
                val next = input.filePointer + nameLength + ushort(header, 30) + ushort(header, 32)
                requireDirectory(next <= directoryEnd) { "备份的目录信息不完整。" }
                input.seek(next)
            }
            requireDirectory(input.filePointer == directoryEnd) { "备份的 ZIP 目录记录不一致。" }
            return count.toInt()
        }
    }

    private inline fun requireDirectory(condition: Boolean, message: () -> String) {
        if (!condition) throw java.util.zip.ZipException(message())
    }

    fun ushort(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 255) or ((bytes[offset + 1].toInt() and 255) shl 8)

    fun uint(bytes: ByteArray, offset: Int): Long =
        ushort(bytes, offset).toLong() or (ushort(bytes, offset + 2).toLong() shl 16)

    fun ulong(bytes: ByteArray, offset: Int): Long =
        (uint(bytes, offset) or (uint(bytes, offset + 4) shl 32)).also {
            requireDirectory(it >= 0) { "备份的 ZIP64 数值超过限制。" }
        }
}
