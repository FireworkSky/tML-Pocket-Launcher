package app.com.tmlpocket.feature.installation.domain

import java.io.File
import java.io.IOException
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Host-JVM fallback used by unit tests when the Rust archive backend is unavailable. */
internal object JvmArchiveZip : ArchiveZipBackend {
    private val RESERVED = setOf("CON", "PRN", "AUX", "NUL") +
        (1..9).flatMap { listOf("COM$it", "LPT$it") }

    override fun list(
        archive: File,
        limits: ArchiveZipLimits,
        cancelled: () -> Boolean,
    ): List<ArchiveZipEntry> {
        ArchiveZip.checkCancelled(cancelled)
        validateArchive(archive, limits, cancelled)
        ZipFile(archive).use { zip ->
            val entries = zip.entries().toList()
            return validateEntries(entries, limits, cancelled, enforceTotal = true)
        }
    }

    override fun readEntries(
        archive: File,
        names: List<String>,
        limits: ArchiveZipLimits,
    ): List<ByteArray?> {
        require(names.size <= 64) { "Too many requested archive entries." }
        validateArchive(archive, limits) { false }
        ZipFile(archive).use { zip ->
            val entries = validateEntries(zip.entries().toList(), limits, { false }, enforceTotal = true)
            val byName = entries.associateBy { it.name }
            var total = 0L
            return names.map { name ->
                require(name.isNotEmpty() && '\n' !in name && '\u0000' !in name) { "Invalid archive entry name." }
                val info = byName[name]?.takeUnless { it.directory } ?: return@map null
                val matches = entries.count { !it.directory && it.name == name }
                if (matches > 1) throw IOException("Duplicate ZIP path: $name")
                total += info.size
                if (total > limits.maxReadBytes) throw IOException("ZIP entries exceed the size limit.")
                val entry = zip.getEntry(name) ?: return@map null
                val size = info.size
                if (size < 0 || size > minOf(limits.maxReadBytes, Int.MAX_VALUE.toLong())) {
                    throw IOException("ZIP entry exceeds its size limit.")
                }
                val data = ByteArray(size.toInt())
                val crc = CRC32()
                var offset = 0
                zip.getInputStream(entry).use { input ->
                    while (offset < data.size) {
                        val count = input.read(data, offset, data.size - offset)
                        if (count < 0) break
                        crc.update(data, offset, count)
                        offset += count
                    }
                    if (input.read() >= 0) throw IOException("ZIP entry exceeds its declared size.")
                }
                if (offset != data.size || crc.value != (info.crc and 0xffffffffL)) {
                    throw IOException("ZIP entry checksum mismatch.")
                }
                data
            }
        }
    }

    override fun extract(
        archive: File,
        destination: File?,
        prefix: String?,
        saveOnly: Boolean,
        syncFiles: Boolean,
        limits: ArchiveZipLimits,
        cancelled: () -> Boolean,
        progress: (String, Int, Int) -> Unit,
    ): ArchiveZipSummary {
        ArchiveZip.checkCancelled(cancelled)
        validateArchive(archive, limits, cancelled)
        ZipFile(archive).use { zip ->
            val entries = validateEntries(zip.entries().toList(), limits, cancelled, enforceTotal = true)
            val prefixParts = prefix?.split('/')
            if (prefix != null) {
                if (prefix.isNotEmpty()) {
                    if (prefixParts!!.any { !safeSegment(it) }) throw IOException("Unsafe ZIP prefix.")
                }
            }
            val selected = entries.mapNotNull { entry ->
                val parts = entry.name.split('/')
                val relative = if (prefixParts != null) {
                    if (prefixParts.isEmpty() || prefixParts.size >= parts.size ||
                        prefixParts.indices.any { prefixParts[it] != parts[it] }
                    ) return@mapNotNull null
                    val rest = parts.drop(prefixParts.size)
                    if (rest[0] != "Players" && rest[0] != "Worlds") return@mapNotNull null
                    if (rest.size == 1 && !entry.directory) return@mapNotNull null
                    rest
                } else parts
                if (saveOnly && relative[0] != "Players" && relative[0] != "Worlds") return@mapNotNull null
                Triple(entry, relative, zip.getEntry(if (entry.directory) "${entry.name}/" else entry.name))
            }
            if (selected.isEmpty()) throw IOException("ZIP contains no selected entries.")
            val total = selected.sumOf { it.first.size }
            if (total > limits.maxTotalBytes) throw IOException("ZIP expands beyond the package size limit.")
            val root = destination?.let { ensureRoot(it) }
            var files = 0L
            var bytes = 0L
            for ((index, item) in selected.withIndex()) {
                ArchiveZip.checkCancelled(cancelled)
                val (info, parts) = item
                progress("Extracting ${info.name}", index, selected.size)
                if (info.directory) {
                    if (root != null) ensureDirectoryPath(root, parts, includeLast = false)
                    progress("Extracting ${info.name}", index + 1, selected.size)
                    continue
                }
                val data = if (root != null) {
                    ensureDirectoryPath(root, parts, includeLast = true)
                    val target = root.resolve(parts.joinToString("/"))
                    if (Files.exists(target, NOFOLLOW_LINKS)) {
                        throw IOException("ZIP destination contains a conflicting entry.")
                    }
                    val entry = item.third ?: throw IOException("ZIP entry is missing.")
                    val limit = info.size
                    var written = 0L
                    val crc = CRC32()
                    val buffer = ByteArray(64 * 1024)
                    try {
                        FileChannel.open(target, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { channel ->
                            zip.getInputStream(entry).use { input ->
                                while (true) {
                                    ArchiveZip.checkCancelled(cancelled)
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    written += count
                                    if (written > limit) throw IOException("ZIP exceeds its declared size.")
                                    crc.update(buffer, 0, count)
                                    var offset = 0
                                    while (offset < count) {
                                        offset += channel.write(java.nio.ByteBuffer.wrap(buffer, offset, count - offset))
                                    }
                                }
                            }
                            if (syncFiles) channel.force(true)
                        }
                        if (written != limit || crc.value != (info.crc and 0xffffffffL)) {
                            throw ZipException("ZIP entry checksum mismatch: ${info.name}")
                        }
                    } catch (failure: Throwable) {
                        Files.deleteIfExists(target)
                        throw failure
                    }
                    written
                } else {
                    val entry = item.third ?: throw IOException("ZIP entry is missing.")
                    var written = 0L
                    val crc = CRC32()
                    val buffer = ByteArray(64 * 1024)
                    zip.getInputStream(entry).use { input ->
                        while (true) {
                            ArchiveZip.checkCancelled(cancelled)
                            val count = input.read(buffer)
                            if (count < 0) break
                            written += count
                            if (written > info.size) throw IOException("ZIP exceeds its declared size.")
                            crc.update(buffer, 0, count)
                        }
                    }
                    if (written != info.size || crc.value != (info.crc and 0xffffffffL)) {
                        throw ZipException("ZIP entry checksum mismatch: ${info.name}")
                    }
                    written
                }
                files++
                bytes += data
                if (bytes > limits.maxTotalBytes) throw IOException("ZIP expands beyond the package size limit.")
                progress("Extracting ${info.name}", index + 1, selected.size)
            }
            return ArchiveZipSummary(selected.size.toLong(), files, bytes)
        }
    }

    override fun writeTree(
        sourceRoot: File,
        destination: File,
        roots: List<String>,
        sync: Boolean,
        limits: ArchiveZipLimits,
        cancelled: () -> Boolean,
        progress: (String, Int, Int) -> Unit,
    ): ArchiveZipSummary {
        if (roots.isEmpty() || roots.size > 16 || roots.any { !safeSegment(it) }) {
            throw IOException("Invalid archive roots.")
        }
        ArchiveZip.checkCancelled(cancelled)
        destination.parentFile?.let { Files.createDirectories(it.toPath()) }
        val seen = HashMap<String, Boolean>()
        val records = ArrayList<Pair<String, File>>()
        var bytes = 0L
        var files = 0L

        fun index(current: Path, relative: String, depth: Int): Boolean {
            ArchiveZip.checkCancelled(cancelled)
            if (depth > limits.maxDepth) throw IOException("The save folder contains too many nested folders.")
            val attrs = try {
                Files.readAttributes(current, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            } catch (missing: java.nio.file.NoSuchFileException) {
                return true
            }
            if (attrs.isSymbolicLink || !(attrs.isDirectory || attrs.isRegularFile)) {
                throw IOException("Save storage contains a link or special file.")
            }
            if (depth == 1 && !attrs.isDirectory) throw IOException("Players and Worlds must be directories.")
            val parts = relative.split('/')
            var original = ""
            for ((index, part) in parts.withIndex()) {
                if (!safeSegment(part)) throw IOException("Unsafe save path: $relative")
                original = if (original.isEmpty()) part else "$original/$part"
                val key = original.lowercase(Locale.ROOT)
                val directory = index < parts.lastIndex || attrs.isDirectory
                val previousType = seen.putIfAbsent(key, directory)
                if (previousType != null && previousType != directory) {
                    throw IOException("File and directory paths conflict in ZIP: $original")
                }
            }
            if (records.size >= limits.maxEntries) throw IOException("The save contains too many files and directories.")
            val size = if (attrs.isDirectory) 0L else attrs.size()
            if (size > limits.maxFileBytes) throw IOException("The save data exceeds the file size limit.")
            if (bytes + size > limits.maxTotalBytes) throw IOException("The save data exceeds 16 GiB.")
            if (!attrs.isDirectory) bytes += size
            progress("Backing up $relative", records.size, limits.maxEntries)
            records.add(relative to current.toFile())
            if (attrs.isDirectory) {
                val children = ArrayList<Path>()
                Files.list(current).use { stream ->
                    val iterator = stream.iterator()
                    while (iterator.hasNext()) children.add(iterator.next())
                }
                children.sortBy { it.fileName.toString() }
                for (child in children) {
                    val name = child.fileName.toString()
                    if (!safeSegment(name)) throw IOException("Unsafe save path: $name")
                    if (!index(child, "$relative/$name", depth + 1)) return false
                }
            }
            return true
        }

        for (root in roots) {
            val path = sourceRoot.toPath().resolve(root)
            if (!Files.exists(path, NOFOLLOW_LINKS)) continue
            if (!index(path, root, 1)) throw CancellationException("Operation canceled.")
        }
        if (records.isEmpty()) throw IOException("There are no save files to back up.")
        try {
            val channel = FileChannel.open(destination.toPath(), CREATE_NEW, WRITE, NOFOLLOW_LINKS)
            val zip = ZipOutputStream(Channels.newOutputStream(channel))
            try {
                for ((relative, file) in records) {
                    ArchiveZip.checkCancelled(cancelled)
                    val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                    val directory = attrs.isDirectory
                    val name = if (directory) "$relative/" else relative
                    val entry = ZipEntry(name).apply { time = 0L }
                    zip.putNextEntry(entry)
                    if (!directory) {
                        var copied = 0L
                        val buffer = ByteArray(64 * 1024)
                        Files.newInputStream(file.toPath(), java.nio.file.StandardOpenOption.READ, NOFOLLOW_LINKS).use { input ->
                            while (true) {
                                ArchiveZip.checkCancelled(cancelled)
                                val count = input.read(buffer)
                                if (count < 0) break
                                copied += count
                                if (copied > attrs.size()) {
                                    throw IOException("Save files changed during backup. Close the game and try again.")
                                }
                                zip.write(buffer, 0, count)
                            }
                        }
                        val after = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                        if (copied != attrs.size() || copied != after.size() || stamp(attrs) != stamp(after)) {
                            throw IOException("Save files changed during backup. Close the game and try again.")
                        }
                        files++
                    }
                    zip.closeEntry()
                }
                progress("Writing backup archive", records.size, records.size)
                ArchiveZip.checkCancelled(cancelled)
                zip.finish()
                zip.flush()
                if (sync) channel.force(true)
            } finally {
                runCatching { zip.close() }
                runCatching { channel.close() }
            }
        } catch (failure: Throwable) {
            Files.deleteIfExists(destination.toPath())
            throw failure
        }
        return ArchiveZipSummary(records.size.toLong(), files, bytes)
    }

    override fun writeFiles(
        destination: File,
        files: List<Pair<String, File>>,
        sync: Boolean,
        compress: Boolean,
        limits: ArchiveZipLimits,
        cancelled: () -> Boolean,
        progress: (String, Int, Int) -> Unit,
    ): ArchiveZipSummary {
        if (files.isEmpty() || files.size > limits.maxEntries) throw IOException("ZIP has an invalid entry count.")
        val explicit = HashSet<String>()
        var total = 0L
        for ((name, file) in files) {
            validateName(name, false, limits)
            if (!explicit.add(name.lowercase(Locale.ROOT))) throw IOException("Duplicate ZIP path: $name")
            val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (attrs.isSymbolicLink || !attrs.isRegularFile || attrs.size() > limits.maxFileBytes) {
                throw IOException("Invalid archive source file.")
            }
            total += attrs.size()
            if (total > limits.maxTotalBytes) throw IOException("Archive expands beyond the size limit.")
        }
        try {
            var bytes = 0L
            FileChannel.open(destination.toPath(), CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { channel ->
                ZipOutputStream(Channels.newOutputStream(channel)).use { zip ->
                    for ((index, pair) in files.withIndex()) {
                        ArchiveZip.checkCancelled(cancelled)
                        val (name, file) = pair
                        progress("Archiving $name", index, files.size)
                        val entry = ZipEntry(name).apply {
                            time = 0L
                            method = if (compress) ZipEntry.DEFLATED else ZipEntry.STORED
                            if (!compress) {
                                size = file.length()
                                val crcCalc = CRC32()
                                file.inputStream().use { stream ->
                                    val chunk = ByteArray(64 * 1024)
                                    while (true) {
                                        val n = stream.read(chunk)
                                        if (n < 0) break
                                        crcCalc.update(chunk, 0, n)
                                    }
                                }
                                crc = crcCalc.value
                            }
                        }
                        zip.putNextEntry(entry)
                        file.inputStream().use { input ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                ArchiveZip.checkCancelled(cancelled)
                                val count = input.read(buffer)
                                if (count < 0) break
                                zip.write(buffer, 0, count)
                            }
                        }
                        zip.closeEntry()
                        bytes += file.length()
                    }
                    progress("Writing archive", files.size, files.size)
                    zip.finish()
                    zip.flush()
                }
                if (sync) channel.force(true)
            }
            return ArchiveZipSummary(files.size.toLong(), files.size.toLong(), bytes)
        } catch (failure: Throwable) {
            Files.deleteIfExists(destination.toPath())
            throw failure
        }
    }

    private data class Stamp(val size: Long, val modified: Any?, val key: Any?)

    private fun stamp(attrs: BasicFileAttributes) = Stamp(attrs.size(), attrs.lastModifiedTime(), attrs.fileKey())

    private fun validateArchive(archive: File, limits: ArchiveZipLimits, cancelled: () -> Boolean) {
        val attrs = try {
            Files.readAttributes(archive.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: Exception) {
            throw IOException("Archive is missing.")
        }
        if (attrs.isSymbolicLink || !attrs.isRegularFile) throw IOException("Archive is not a regular file.")
        val length = attrs.size()
        if (length !in 22..limits.maxArchiveBytes) throw IOException("Invalid or oversized ZIP archive.")
        ZipFile(archive).use { zip ->
            var count = 0
            val iterator = zip.entries()
            while (iterator.hasMoreElements()) {
                ArchiveZip.checkCancelled(cancelled)
                iterator.nextElement()
                count++
                if (count > limits.maxEntries) throw IOException("ZIP has an invalid entry count.")
            }
            if (count < 1) throw IOException("ZIP has an invalid entry count.")
        }
    }

    private fun validateEntries(
        entries: List<ZipEntry>,
        limits: ArchiveZipLimits,
        cancelled: () -> Boolean,
        enforceTotal: Boolean,
    ): List<ArchiveZipEntry> {
        if (entries.isEmpty() || entries.size > limits.maxEntries) {
            throw IOException("ZIP has an invalid entry count.")
        }
        val explicit = HashSet<String>()
        val types = HashMap<String, Boolean>()
        val spellings = HashMap<String, String>()
        var total = 0L
        val result = ArrayList<ArchiveZipEntry>(entries.size)
        for (entry in entries) {
            ArchiveZip.checkCancelled(cancelled)
            val directory = entry.name.endsWith('/')
            val normalized = entry.name.removeSuffix("/")
            validateName(normalized, directory, limits)
            val key = normalized.lowercase(Locale.ROOT)
            if (!explicit.add(key)) throw IOException("Duplicate ZIP path: $normalized")
            val parts = normalized.split('/')
            var parent = ""
            for ((index, part) in parts.withIndex()) {
                parent = if (parent.isEmpty()) part else "$parent/$part"
                val componentKey = parent.lowercase(Locale.ROOT)
                val componentDirectory = index < parts.lastIndex || directory
                val oldSpelling = spellings.putIfAbsent(componentKey, parent)
                if (oldSpelling != null && oldSpelling != parent) {
                    throw IOException("ZIP contains conflicting case: $parent")
                }
                val previous = types.putIfAbsent(componentKey, componentDirectory)
                if (previous != null && previous != componentDirectory) {
                    throw IOException("File and directory paths conflict in ZIP: $parent")
                }
            }
            if (entry.method != ZipEntry.STORED && entry.method != ZipEntry.DEFLATED) {
                throw IOException("Unsupported ZIP compression method.")
            }
            val size = entry.size
            val compressed = entry.compressedSize
            if (size < 0 || compressed < 0 || size > limits.maxFileBytes || compressed > limits.maxFileBytes) {
                throw IOException("ZIP entry has an invalid size.")
            }
            if (directory && size != 0L) {
                throw IOException("A directory entry in the ZIP contains file data.")
            }
            if (enforceTotal) {
                total += size
                if (total > limits.maxTotalBytes) {
                    throw IOException("ZIP expands beyond the package size limit.")
                }
            }
            result.add(ArchiveZipEntry(normalized, directory, size, compressed, entry.crc, entry.method))
        }
        return result
    }

    private fun validateName(name: String, directory: Boolean, limits: ArchiveZipLimits) {
        if (name.isEmpty() || name.toByteArray(Charsets.UTF_8).size > limits.maxNameBytes ||
            name.startsWith('/') || '\\' in name || ':' in name
        ) throw IOException("Unsafe ZIP path.")
        val parts = name.split('/')
        if (parts.size !in 1..limits.maxDepth || parts.any { !safeSegment(it) }) {
            throw IOException("Unsafe ZIP path.")
        }
    }

    private fun safeSegment(segment: String): Boolean {
        if (segment.isEmpty() || segment == "." || segment == ".." ||
            segment.endsWith('.') || segment.endsWith(' ') ||
            segment.toByteArray(Charsets.UTF_8).size > 255
        ) return false
        if (segment.any { it.code < 32 || it.code == 127 || it in "<>\"|?*" }) return false
        return segment.substringBefore('.').uppercase(Locale.ROOT) !in RESERVED
    }

    private fun ensureRoot(destination: File): Path {
        val path = destination.toPath()
        if (Files.exists(path, NOFOLLOW_LINKS)) {
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (attrs.isSymbolicLink || !attrs.isDirectory) {
                throw IOException("ZIP destination is not a directory.")
            }
        } else {
            Files.createDirectories(path)
            val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (attrs.isSymbolicLink || !attrs.isDirectory) {
                throw IOException("ZIP destination is not a directory.")
            }
        }
        return path
    }

    private fun ensureDirectoryPath(root: Path, parts: List<String>, includeLast: Boolean) {
        val directories = if (includeLast) parts.dropLast(1) else parts
        var current = root
        for (part in directories) {
            current = current.resolve(part)
            if (Files.exists(current, NOFOLLOW_LINKS)) {
                val attrs = Files.readAttributes(current, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                if (attrs.isSymbolicLink || !attrs.isDirectory) {
                    throw IOException("ZIP destination contains a link or conflicting file.")
                }
            } else {
                Files.createDirectory(current)
            }
        }
    }
}
