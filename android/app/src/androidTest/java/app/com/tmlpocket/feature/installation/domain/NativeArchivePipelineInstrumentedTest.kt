package app.com.tmlpocket.feature.installation.domain

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.com.tmlpocket.core.platform.NativeArchive
import app.com.tmlpocket.feature.mods.DownloadedTextures
import app.com.tmlpocket.feature.mods.ModConfigRepository
import app.com.tmlpocket.feature.mods.ModRepository
import app.com.tmlpocket.feature.mods.TmodReader
import app.com.tmlpocket.feature.mods.WorkshopContentInstaller
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeArchivePipelineInstrumentedTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = UUID.randomUUID().toString().take(12)
    private val root = File(target.cacheDir.canonicalFile, "native-archive-it-$token")
    private lateinit var nativeBackend: ArchiveZipBackend
    private lateinit var counting: CountingBackend
    private val previousBackends = arrayListOf<ArchiveZipBackend?>()

    private class CountingBackend(private val delegate: ArchiveZipBackend) : ArchiveZipBackend {
        var lists = 0
        var reads = 0
        var extracts = 0
        var writes = 0
        var fileWrites = 0

        override fun list(archive: File, limits: ArchiveZipLimits, cancelled: () -> Boolean) =
            delegate.list(archive, limits, cancelled).also { lists++ }

        override fun readEntries(archive: File, names: List<String>, limits: ArchiveZipLimits) =
            delegate.readEntries(archive, names, limits).also { reads++ }

        override fun extract(
            archive: File, destination: File?, prefix: String?, saveOnly: Boolean, syncFiles: Boolean,
            limits: ArchiveZipLimits, cancelled: () -> Boolean, progress: (String, Int, Int) -> Unit,
        ) = delegate.extract(archive, destination, prefix, saveOnly, syncFiles, limits, cancelled, progress).also { extracts++ }

        override fun writeTree(
            sourceRoot: File, destination: File, roots: List<String>, sync: Boolean,
            limits: ArchiveZipLimits, cancelled: () -> Boolean, progress: (String, Int, Int) -> Unit,
        ) = delegate.writeTree(sourceRoot, destination, roots, sync, limits, cancelled, progress).also { writes++ }

        override fun writeFiles(
            destination: File, files: List<Pair<String, File>>, sync: Boolean, compress: Boolean,
            limits: ArchiveZipLimits, cancelled: () -> Boolean, progress: (String, Int, Int) -> Unit,
        ) = delegate.writeFiles(destination, files, sync, compress, limits, cancelled, progress).also { fileWrites++ }
    }

    @Before fun setUp() {
        assertTrue(root.mkdirs() || root.isDirectory)
        val registered = ArchiveZipRegistry.instance
        assertNotNull("LauncherApplication must register an archive backend", registered)
        previousBackends.add(ArchiveZipRegistry.instance)
        assertNotNull("libmain must be loaded in target process", NativeArchive.takeIf { it.isLoaded })
        nativeBackend = ArchiveZipRegistry.instance!!
        counting = CountingBackend(nativeBackend)
        ArchiveZipRegistry.instance = counting
    }

    @After fun tearDown() {
        ArchiveZipRegistry.instance = previousBackends.removeLastOrNull()
        check(root.canonicalFile.parentFile == target.cacheDir.canonicalFile &&
            root.canonicalFile == File(target.cacheDir.canonicalFile, "native-archive-it-$token").canonicalFile && root.name == "native-archive-it-$token") { "Refusing to clean unexpected folder" }
        root.deleteRecursively()
        assertFalse(root.exists())
    }

    // ------------------------------------------------------------------
    // ZIP fixtures and low-level byte builders
    // ------------------------------------------------------------------

    private class Spec(
        val name: String,
        val body: ByteArray = byteArrayOf(),
        val method: Int = 8,
        val directory: Boolean = false,
        val mode: Int = 0x81A4,
        val flags: Int = 0x0800,
        val lowAttr: Int = 0,
        val crcDelta: Int = 0,
        val sizeDelta: Int = 0,
        val zip64: Boolean = false,
        val rawName: ByteArray? = null,
        val noData: Boolean = false,
    )

    private fun ByteArrayBuilder.put16(value: Int) {
        write(value and 0xff)
        write((value ushr 8) and 0xff)
    }

    private fun ByteArrayBuilder.put32(value: Int) {
        write(value and 0xff)
        write((value ushr 8) and 0xff)
        write((value ushr 16) and 0xff)
        write((value ushr 24) and 0xff)
    }

    private fun ByteArrayBuilder.put64(value: Long) {
        for (shift in 0..56 step 8) write(((value ushr shift) and 0xffL).toInt())
    }

    private class ByteArrayBuilder {
        private val out = ByteArrayOutputStream()
        fun write(value: Int) = out.write(value)
        fun write(bytes: ByteArray) = out.write(bytes, 0, bytes.size)
        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private fun rawZip(
        specs: List<Spec>,
        comment: ByteArray = byteArrayOf(),
        zip64End: Boolean = false,
        truncateLast: Int = 0,
    ): ByteArray {
        val out = ByteArrayBuilder()
        val central = ByteArrayBuilder()
        for (spec in specs) {
            val nameBytes = spec.rawName ?: (spec.name + if (spec.directory && !spec.name.endsWith('/')) "/" else "").toByteArray(Charsets.UTF_8)
            val body = if (spec.noData) byteArrayOf() else spec.body
            val method = spec.method
            val (packed, crcActual) = when (method) {
                0 -> body to crc32Of(body)
                8 -> deflateRaw(body)
                else -> body to crc32Of(body)
            }
            val crc = (crcActual.toInt() + spec.crcDelta)
            val size = (body.size + spec.sizeDelta).toLong()
            val csize = (packed.size + spec.sizeDelta).toLong()
            val flags = spec.flags or (if (method == 8 && spec.flags and 8 == 0 && spec.crcDelta == 0) 0 else spec.flags and 8)
            val effectiveFlags = spec.flags
            val offset = out.toByteArray().size.toLong()
            val extra = if (spec.zip64) {
                val e = ByteArrayBuilder()
                e.put16(0x0001)
                e.put16(16)
                e.put64(size)
                e.put64(csize)
                e.toByteArray()
            } else byteArrayOf()
            out.put32(0x04034b50)
            out.put16(if (spec.zip64) 45 else 20)
            out.put16(effectiveFlags)
            out.put16(method)
            out.put16(0)
            out.put16(0)
            out.put32(if (effectiveFlags and 8 != 0) 0 else crc)
            out.put32(if (effectiveFlags and 8 != 0) 0 else if (spec.zip64) 0xffffffff.toInt() else csize.toInt())
            out.put32(if (effectiveFlags and 8 != 0) 0 else if (spec.zip64) 0xffffffff.toInt() else size.toInt())
            out.put16(nameBytes.size)
            out.put16(extra.size)
            out.write(nameBytes)
            out.write(extra)
            out.write(packed)
            if (effectiveFlags and 8 != 0) {
                out.put32(0x08074b50)
                out.put32(crc)
                out.put32(csize.toInt())
                out.put32(size.toInt())
            }

            central.put32(0x02014b50)
            central.put16(0x0314)
            central.put16(if (spec.zip64) 45 else 20)
            central.put16(effectiveFlags)
            central.put16(method)
            central.put16(0)
            central.put16(0)
            central.put32(crc)
            central.put32(if (spec.zip64) 0xffffffff.toInt() else csize.toInt())
            central.put32(if (spec.zip64) 0xffffffff.toInt() else size.toInt())
            central.put16(nameBytes.size)
            central.put16(extra.size)
            central.put16(0)
            central.put16(0)
            central.put16(0)
            central.put32((spec.mode shl 16) or spec.lowAttr or (if (spec.directory) 0x10 else 0))
            central.put32(offset.toInt())
            central.write(nameBytes)
            central.write(extra)
        }
        val localBytes = out.toByteArray()
        val centralBytes = central.toByteArray()
        val full = ByteArrayBuilder()
        full.write(localBytes)
        full.write(centralBytes)
        val cdOffset = localBytes.size
        val count = specs.size
        if (zip64End) {
            val z64offset = full.toByteArray().size.toLong()
            full.put32(0x06064b50)
            full.put64(44)
            full.put16(45)
            full.put16(45)
            full.put32(0)
            full.put32(0)
            full.put64(count.toLong())
            full.put64(count.toLong())
            full.put64(centralBytes.size.toLong())
            full.put64(cdOffset.toLong())
            full.put32(0x07064b50)
            full.put32(0)
            full.put64(z64offset)
            full.put32(1)
        }
        full.put32(0x06054b50)
        full.put16(0)
        full.put16(0)
        full.put16(if (zip64End) 0xffff else count)
        full.put16(if (zip64End) 0xffff else count)
        full.put32(if (zip64End) 0xffffffff.toInt() else centralBytes.size)
        full.put32(if (zip64End) 0xffffffff.toInt() else cdOffset)
        full.put16(comment.size)
        full.write(comment)
        val result = full.toByteArray()
        return if (truncateLast > 0) result.copyOf(result.size - truncateLast) else result
    }

    private fun crc32Of(data: ByteArray): Long {
        val crc = CRC32()
        crc.update(data)
        return crc.value
    }

    private fun deflateRaw(data: ByteArray): Pair<ByteArray, Long> {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        deflater.setInput(data)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (!deflater.finished()) {
            val count = deflater.deflate(buffer)
            out.write(buffer, 0, count)
        }
        deflater.end()
        return out.toByteArray() to crc32Of(data)
    }

    private fun javaZip(vararg entries: Pair<String, ByteArray>, deflated: Boolean = true): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            for ((name, body) in entries) {
                val entry = ZipEntry(name)
                entry.method = if (deflated) ZipEntry.DEFLATED else ZipEntry.STORED
                if (!deflated) {
                    entry.size = body.size.toLong()
                    entry.crc = crc32Of(body)
                }
                zip.putNextEntry(entry)
                zip.write(body)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun writeFile(relative: String, bytes: ByteArray): File =
        File(root, relative).apply { parentFile?.mkdirs(); writeBytes(bytes) }

    private fun expectFailure(block: () -> Unit): Throwable {
        val failure = runCatching { block() }.exceptionOrNull()
        assertNotNull("Expected operation to fail", failure)
        assertFalse("Unexpected test assertion inside operation: ${failure?.message}", failure is AssertionError)
        assertFalse("Unexpected linkage/JNI failure: $failure", failure is LinkageError)
        assertFalse("Unexpected Rust/JNI crash proxy: ${failure?.javaClass?.name}", failure?.javaClass?.simpleName?.contains("UnsatisfiedLink") == true)
        return failure!!
    }

    // ------------------------------------------------------------------
    // Tests
    // ------------------------------------------------------------------

    @Test fun nativeArchiveReadsStoredDeflatedDataDescriptorZip64AndComments() {
        assertTrue(NativeArchive.isLoaded)
        val stored = writeFile("stored.zip", rawZip(listOf(
            Spec("Players/a.plr", "stored-player".toByteArray(), method = 0),
            Spec("Worlds", method = 0, directory = true, mode = 0x41ED),
            Spec("Worlds/b.wld", "stored-world".toByteArray(), method = 0),
        ), comment = byteArrayOf(0x50, 0x4b, 0x05, 0x06, 1, 2, 3)))
        val listed = ArchiveZip.list(stored, ArchiveZipLimits(maxArchiveBytes = 1 shl 20, maxTotalBytes = 1 shl 20, maxFileBytes = 1 shl 20))
        assertEquals(3, listed.size)
        assertTrue(listed[1].directory)
        val data = ArchiveZip.readEntries(stored, listOf("Players/a.plr", "missing", "Worlds/b.wld"))
        assertEquals("stored-player", String(data[0]!!, Charsets.UTF_8))
        assertNull(data[1])
        assertEquals("stored-world", String(data[2]!!, Charsets.UTF_8))

        // Data descriptor flag (bit 3) with zero CRC/sizes in local header.
        val descriptor = writeFile("descriptor.zip", rawZip(listOf(
            Spec("Players/dd.plr", "descriptor-payload".repeat(200).toByteArray(), method = 8, flags = 0x0808),
        ), comment = byteArrayOf(0x50, 0x4b, 0x05, 0x06, 9, 9)))
        val out = File(root, "descriptor-out")
        val summary = ArchiveZip.extract(descriptor, out, limits = ArchiveZipLimits(maxArchiveBytes = 1 shl 20, maxTotalBytes = 1 shl 20, maxFileBytes = 1 shl 20))
        assertEquals(1, summary.files)
        assertEquals("descriptor-payload".repeat(200), File(out, "Players/dd.plr").readText())

        val zip64 = writeFile("zip64.zip", rawZip(listOf(
            Spec("Players/z64.plr", "zip64-content".toByteArray(), method = 8, zip64 = true),
        ), zip64End = true))
        assertEquals("zip64-content", String(ArchiveZip.readEntries(zip64, listOf("Players/z64.plr"))[0]!!, Charsets.UTF_8))
        assertEquals(1, ArchiveZip.list(zip64, ArchiveZipLimits(maxArchiveBytes = 1 shl 20)).size)
    }

    @Test fun nativeArchiveRejectsUnsafePathsLinksDuplicatesConflictsAndSpecialEntries() {
        val cases = mapOf(
            "traversal" to listOf(Spec("../escape.plr", byteArrayOf(1), method = 0)),
            "nested-traversal" to listOf(Spec("Players/../../escape.plr", byteArrayOf(1), method = 0)),
            "absolute" to listOf(Spec("/absolute.plr", byteArrayOf(1), method = 0)),
            "backslash" to listOf(Spec("Players\\bad.plr", byteArrayOf(1), method = 0)),
            "drive" to listOf(Spec("C:/drive.plr", byteArrayOf(1), method = 0)),
            "colon" to listOf(Spec("Players/a:b.plr", byteArrayOf(1), method = 0)),
            "dot-segment" to listOf(Spec("Players/./a.plr", byteArrayOf(1), method = 0)),
            "empty-segment" to listOf(Spec("Players//a.plr", byteArrayOf(1), method = 0)),
            "trailing-dot" to listOf(Spec("Players/a.plr.", byteArrayOf(1), method = 0)),
            "trailing-space" to listOf(Spec("Players/a .plr ", byteArrayOf(1), method = 0)),
            "device-name" to listOf(Spec("Players/CON.plr", byteArrayOf(1), method = 0)),
            "control-char" to listOf(Spec("Players/a\u0001.plr", byteArrayOf(1), method = 0)),
            "nul-in-name" to listOf(Spec("Players/a\u0000.plr", byteArrayOf(1), method = 0)),
            "invalid-utf8" to listOf(Spec("x", byteArrayOf(1), method = 0, rawName = byteArrayOf(0x50, 0xff.toByte(), 0xfe.toByte()))),
            "exact-duplicate" to listOf(
                Spec("Players/a.plr", byteArrayOf(1), method = 0),
                Spec("Players/a.plr", byteArrayOf(2), method = 0),
            ),
            "case-duplicate" to listOf(
                Spec("Players/a.plr", byteArrayOf(1), method = 0),
                Spec("players/A.PLR", byteArrayOf(2), method = 0),
            ),
            "dir-case-conflict" to listOf(
                Spec("Players/a.plr", byteArrayOf(1), method = 0),
                Spec("players/b.plr", byteArrayOf(2), method = 0),
            ),
            "file-dir-conflict" to listOf(
                Spec("Players/a.plr", byteArrayOf(1), method = 0),
                Spec("Players/a.plr/child.plr", byteArrayOf(2), method = 0),
            ),
            "symlink" to listOf(Spec("Players/link.plr", byteArrayOf(1), method = 0, mode = 0xA1FF)),
            "fifo" to listOf(Spec("Players/fifo", byteArrayOf(1), method = 0, mode = 0x11A4)),
            "reparse-point" to listOf(Spec("Players/reparse.plr", byteArrayOf(1), method = 0, lowAttr = 0x400)),
            "encrypted" to listOf(Spec("Players/enc.plr", byteArrayOf(1), method = 0, flags = 0x0801)),
            "unsupported-method" to listOf(Spec("Players/m14.plr", byteArrayOf(1), method = 14)),
            "dir-with-data" to listOf(Spec("Players/dir", byteArrayOf(1.toByte(), 2.toByte()), method = 0, directory = true)),
        )
        val limits = ArchiveZipLimits(maxArchiveBytes = 1 shl 20, maxTotalBytes = 1 shl 20, maxFileBytes = 1 shl 20)
        for ((label, specs) in cases) {
            val file = writeFile("bad-$label.zip", rawZip(specs))
            val failure = expectFailure { ArchiveZip.list(file, limits) }
            assertTrue("$label should be an IOException, got $failure", failure is IOException)
            val out = File(root, "bad-$label-out")
            expectFailure { ArchiveZip.extract(file, out, limits = limits) }
            assertFalse("$label created destination outside staging", File(root, "escape.plr").exists())
        }
        val limitsDepth = limits.copy(maxDepth = 2)
        val deep = writeFile("deep.zip", rawZip(listOf(Spec("Players/a/b/c.plr", byteArrayOf(1), method = 0))))
        expectFailure { ArchiveZip.list(deep, limitsDepth) }
        val limitsName = limits.copy(maxNameBytes = 5)
        val longName = writeFile("long-name.zip", rawZip(listOf(Spec("Players/longname.plr", byteArrayOf(1), method = 0))))
        expectFailure { ArchiveZip.list(longName, limitsName) }
    }

    @Test fun nativeArchiveRejectsTruncatedOversizedCrcAndInflationBombs() {
        val baseLimits = ArchiveZipLimits(maxArchiveBytes = 10L shl 20, maxTotalBytes = 10L shl 20, maxFileBytes = 10L shl 20)
        val valid = rawZip(listOf(Spec("Players/a.plr", "0123456789abcdef".repeat(64).toByteArray(), method = 8)))
        for (cut in listOf(1, 4, 18, 22, valid.size - 60, valid.size - 80)) {
            val truncated = writeFile("trunc-$cut.zip", valid.copyOf(valid.size - cut))
            expectFailure { ArchiveZip.list(truncated, baseLimits) }
            expectFailure { ArchiveZip.extract(truncated, File(root, "trunc-out-$cut"), limits = baseLimits) }
        }
        // Empty archive is rejected by bounded listing contract.
        val empty = writeFile("empty.zip", javaZip())
        expectFailure { ArchiveZip.list(empty, baseLimits) }

        // Payload CRC corruption without touching headers.
        val stored = rawZip(listOf(Spec("Players/s.plr", "hello-world-stored".toByteArray(), method = 0)))
        val offset = 30 + "Players/s.plr".length
        val corruptBody = stored.clone().also { it[offset] = (it[offset].toInt() xor 0x55).toByte() }
        val corruptFile = writeFile("crc-corrupt.zip", corruptBody)
        expectFailure { ArchiveZip.readEntries(corruptFile, listOf("Players/s.plr"), baseLimits) }
        expectFailure { ArchiveZip.extract(corruptFile, File(root, "crc-out"), limits = baseLimits) }

        // Central CRC mismatch vs local header (flags without bit 3).
        val localCrcMismatch = writeFile("local-crc.zip", rawZip(listOf(
            Spec("Players/c.plr", "data".toByteArray(), method = 0, crcDelta = 1),
        )))
        expectFailure { ArchiveZip.extract(localCrcMismatch, File(root, "lcrc-out"), limits = baseLimits) }

        // Bomb whose declared uncompressed size lies low (sizeDelta makes it smaller).
        val bigBody = ByteArray(2 * 1024 * 1024) { (it % 7).toByte() }
        val bomb = writeFile("bomb-low-declared.zip", rawZip(listOf(
            Spec("Players/bomb.plr", bigBody, method = 8, sizeDelta = -bigBody.size + 1024),
        )))
        val bombOut = File(root, "bomb-out")
        expectFailure { ArchiveZip.extract(bomb, bombOut, limits = baseLimits) }
        val written = bombOut.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        assertTrue("Inflation bomb wrote more than small declared limit: $written", written <= 4096)

        // Explicit size limits: per-file, total, archive, count.
        val normal = writeFile("limits.zip", rawZip(listOf(
            Spec("Players/a.plr", ByteArray(64) { 1 }, method = 0),
            Spec("Players/b.plr", ByteArray(64) { 2 }, method = 0),
        )))
        expectFailure { ArchiveZip.list(normal, baseLimits.copy(maxFileBytes = 32)) }
        expectFailure { ArchiveZip.list(normal, baseLimits.copy(maxTotalBytes = 100)) }
        expectFailure { ArchiveZip.list(normal, baseLimits.copy(maxArchiveBytes = 32)) }
        expectFailure { ArchiveZip.list(normal, baseLimits.copy(maxEntries = 1)) }
        assertTrue(expectFailure { ArchiveZip.list(normal, baseLimits.copy(maxArchiveBytes = 32)) } is IOException)
    }

    @Test fun cancellationDuringNativeExtractionAndArchiveWriteIsCooperative() {
        val archive = writeFile("many.zip", rawZip((0 until 40).map {
            Spec("Players/file$it.plr", ByteArray(32_768) { (it % 251).toByte() }, method = 0)
        }))
        val limits = ArchiveZipLimits(maxArchiveBytes = 32L shl 20, maxTotalBytes = 32L shl 20, maxFileBytes = 32L shl 20)
        assertThrows(CancellationException::class.java) {
            ArchiveZip.extract(archive, File(root, "cancel-pre"), limits = limits, cancelled = { true })
        }
        var ticks = 0
        assertThrows(CancellationException::class.java) {
            ArchiveZip.extract(
                archive, File(root, "cancel-mid"), limits = limits,
                cancelled = { ++ticks > 3 },
            )
        }
        assertTrue(ticks > 3)

        val source = File(root, "write-src")
        File(source, "Players").mkdirs()
        File(source, "Players/a.plr").writeText("player-data")
        val partial = File(root, "partial-backup.zip")
        assertThrows(CancellationException::class.java) {
            ArchiveZip.writeTree(source, partial, listOf("Players"), true, limits, cancelled = { true })
        }
        assertFalse("Cancelled write must remove partial archive", partial.exists())
    }

    @Test fun packageReaderImportsValidZipAndRollsBackCorruptionTraversalAndCancellation() {
        val filesDir = File(root, "pkg-files").apply { mkdirs() }
        val installer = GamePackageInstaller(filesDir)
        val good = writeFile("gog-good.zip", javaZip(
            "Content/Images/Player.xnb" to "genuine-image".toByteArray(),
            "Content/Images/" to byteArrayOf(),
            "launcher-package.json" to """{"format":1,"appId":105600,"version":"1.4.4.9"}""".toByteArray(),
        ))
        installer.importPackage(PackageKind.TERRARIA_GOG, good)
        val image = File(filesDir, "games/terraria-gog/Content/Images/Player.xnb")
        assertEquals("genuine-image", image.readText())
        assertEquals("1.4.4.9", installer.packageStatus(PackageKind.TERRARIA_GOG))
        assertTrue("Package imports must use native extract", counting.extracts >= 1)

        val badArchives = listOf(
            "traversal" to rawZip(listOf(
                Spec("Content/Images/Player.xnb", "bad".toByteArray(), method = 0),
                Spec("../escape.xnb", byteArrayOf(1), method = 0),
            )),
            "symlink" to rawZip(listOf(
                Spec("Content/Images/Player.xnb", "bad".toByteArray(), method = 0),
                Spec("Content/Images/link", byteArrayOf(1), method = 0, mode = 0xA1FF),
            )),
            "duplicate" to rawZip(listOf(
                Spec("Content/Images/Player.xnb", "one".toByteArray(), method = 0),
                Spec("content/images/player.xnb", "two".toByteArray(), method = 0),
            )),
            "crc-bad" to rawZip(listOf(Spec("Content/Images/Player.xnb", "x".toByteArray(), method = 0, crcDelta = 7))),
        )
        for ((name, bytes) in badArchives) {
            val badFile = writeFile("pkg-bad-$name.zip", bytes)
            expectFailure { installer.importPackage(PackageKind.TERRARIA_GOG, badFile) }
            assertEquals("genuine-image", image.readText())
            assertFalse(File(filesDir, "outside.xnb").exists())
        }
        expectFailure {
            installer.importPackage(PackageKind.TERRARIA_GOG, writeFile("pkg-trunc.zip", good.readBytes().let { it.copyOf(it.size - 30) }))
        }
        assertEquals("genuine-image", image.readText())
        assertFalse("Journal must not exist after failures", File(filesDir, ".package-install-transaction.json").exists())
        val leftovers = File(filesDir, "games").listFiles().orEmpty().filter { it.name.startsWith(".import-") || it.name.startsWith(".backup-") }
        assertTrue("Leftover staging/backup dirs: $leftovers", leftovers.isEmpty())

        // Cancel mid-extraction: previous installation stays intact.
        var progressTicks = 0
        val bigZip = writeFile("gog-big.zip", javaZip(*Array(20) { i ->
            "Content/Images/Texture$i.xnb" to ByteArray(128 * 1024) { (it + i).toByte() }
        }))
        assertThrows(CancellationException::class.java) {
            installer.importPackage(PackageKind.TERRARIA_GOG, bigZip, cancelled = { ++progressTicks > 2 })
        }
        assertEquals("genuine-image", image.readText())
        val leftoversAfterCancel = File(filesDir, "games").listFiles().orEmpty().filter { it.name.startsWith(".import-") }
        assertTrue("Cancelled import must clean staging: $leftoversAfterCancel", leftoversAfterCancel.isEmpty())
    }

    @Test fun saveBackupNativeRoundTripWrappedMergeRollbackAndRecovery() {
        val data = File(root, "saves/live").apply { mkdirs() }
        val backups = File(root, "saves/backups").apply { mkdirs() }
        fun write(rel: String, text: String) = File(data, rel).apply { parentFile?.mkdirs(); writeText(text) }
        fun read(rel: String) = File(data, rel).readText()
        write("Players/One.plr", "player-v1")
        write("Players/One.tplr", "tplr-v1")
        write("Players/One.plr.bak", "bak-v1")
        write("Worlds/World.wld", "world-v1")
        write("Worlds/World.twld", "twld-v1")
        write("preferences.json", "user-prefs")
        write("Mods/example.tmod", "mod-binary")
        val repo = SaveBackupRepository(data, backups) { directory -> assertTrue(Files.isDirectory(directory)) }

        val created = repo.create()
        val id = created.getString("id")
        assertEquals(5, listOf("Players/One.plr", "Players/One.tplr", "Players/One.plr.bak", "Worlds/World.wld", "Worlds/World.twld").count { File(data, it).isFile })
        assertTrue("Save backup create must use native writeTree", counting.writes >= 1)

        val exported = ByteArrayOutputStream()
        repo.exportCurrent(exported)
        val exportedBytes = exported.toByteArray()
        assertTrue(exportedBytes.isNotEmpty())
        val exportedDir = File(root, "saves/export-dir").apply { mkdirs() }
        val exportedFile = repo.exportToDirectory(exportedDir)
        assertTrue(exportedFile.isFile && exportedFile.length() > 22L)

        // Modify and restore; unrelated data is preserved.
        write("Players/One.plr", "mutated-player")
        File(data, "Players/One.tplr").delete()
        write("Worlds/New.wld", "brand-new-world")
        repo.restore(id)
        assertEquals("player-v1", read("Players/One.plr"))
        assertEquals("tplr-v1", read("Players/One.tplr"))
        assertFalse(File(data, "Worlds/New.wld").exists())
        assertEquals("user-prefs", read("preferences.json"))
        assertEquals("mod-binary", read("Mods/example.tmod"))

        val baselineExtracts = counting.extracts
        val wrapped = javaZip(
            "game/save/Players/Two.plr" to "imported-two".toByteArray(),
            "game/save/Players/Two.tplr" to "imported-two-tplr".toByteArray(),
            "game/save/Mods/ignore.txt" to "ignored".toByteArray(),
            "__MACOSX/Players/junk.plr" to "junk".toByteArray(),
            "README.txt" to "readme".toByteArray(),
        )
        assertEquals(2, repo.importCurrent(wrapped.inputStream()))
        assertEquals("imported-two", read("Players/Two.plr"))
        assertEquals("imported-two-tplr", read("Players/Two.tplr"))
        assertFalse(File(data, "Players/junk.plr").exists())
        assertFalse(File(data, "README.txt").exists())
        assertTrue("Import must extract via native backend", counting.extracts > baselineExtracts)

        // Rejections must leave live saves untouched and no transaction folder.
        val beforeRejects = listOf("Players/One.plr", "Players/Two.plr", "Worlds/World.wld").associateWith { read(it) }
        val rejected = listOf(
            javaZip("Players/../escape.plr" to "x".toByteArray()),
            javaZip("Players/bad:name.plr" to "x".toByteArray()),
            javaZip("A/Players/a.plr" to "x".toByteArray(), "B/Players/b.plr" to "y".toByteArray()),
            javaZip("Worlds/World.twld/nested" to "x".toByteArray()),
            rawZip(listOf(Spec("Players/sym.plr", byteArrayOf(1), method = 0, mode = 0xA1FF))),
            javaZip("Players/One.tplr" to "sidecar-without-primary".toByteArray()),
        )
        for (bytes in rejected) {
            expectFailure { repo.importCurrent(bytes.inputStream()) }
            for ((path, content) in beforeRejects) assertEquals(content, read(path))
            assertFalse(File(data, ".save-backup-restore").exists())
        }

        // Cancellation after first live tree switch rolls back both trees.
        assertThrows(CancellationException::class.java) {
            repo.importCurrent(wrapped.inputStream()) {
                File(data, ".save-backup-restore/previous/Players").isDirectory
            }
        }
        for ((path, content) in beforeRejects) assertEquals(content, read(path))
        assertFalse(File(data, ".save-backup-restore").exists())

        // Simulated process exit during commit recovers to original pair via write-ahead journal.
        class SimulatedDeath : Error()
        val restartData = File(root, "saves/restart-live").apply { mkdirs() }
        val restartBackups = File(root, "saves/restart-backups").apply { mkdirs() }
        var crashed = false
        assertThrows(SimulatedDeath::class.java) {
            SaveBackupRepository(data, backups) { path ->
                val transaction = File(data, ".save-backup-restore")
                val swapped = File(data, "Players/One.plr").let { it.isFile && it.readText() == "replaced" }
                if (!crashed && path == data.toPath() && File(transaction, "journal").isFile && swapped &&
                    File(transaction, "previous/Players/One.plr").isFile && !File(transaction, "committed").exists()) {
                    crashed = true
                    data.copyRecursively(restartData, overwrite = true)
                    throw SimulatedDeath()
                }
            }.importCurrent(javaZip("Players/CrashNew.plr" to "crash".toByteArray(), "Players/One.plr" to "replaced".toByteArray()).inputStream())
        }
        assertTrue("Expected simulated crash point", crashed)
        assertTrue("In-process rollback already cleaned live transaction", !File(data, ".save-backup-restore").exists())
        assertTrue("Restart copy must preserve uncommitted transaction", File(restartData, ".save-backup-restore").exists())
        assertEquals("replaced", File(restartData, "Players/One.plr").readText())
        assertEquals("world-v1", File(restartData, "Worlds/World.wld").readText())
        SaveBackupRepository(restartData, restartBackups) { }.recover()
        assertFalse(File(restartData, ".save-backup-restore").exists())
        assertFalse(File(data, ".save-backup-restore").exists())
        assertEquals("player-v1", read("Players/One.plr"))
        assertFalse(File(restartData, "Players/CrashNew.plr").exists())
        assertEquals("player-v1", File(restartData, "Players/One.plr").readText())
        assertEquals("world-v1", File(restartData, "Worlds/World.wld").readText())
        assertFalse(File(data, "Players/CrashNew.plr").exists())
        assertEquals("user-prefs", read("preferences.json"))

        // Symlink inside live save tree blocks backup creation without publishing a partial archive.
        val link = File(data, "Players/linked.plr")
        try {
            Files.createSymbolicLink(link.toPath(), File(data, "preferences.json").toPath())
            val countBefore = backups.listFiles().orEmpty().count { it.name.endsWith(".zip") }
            expectFailure { repo.create() }
            assertEquals(countBefore, backups.listFiles().orEmpty().count { it.name.endsWith(".zip") })
            assertFalse(backups.listFiles().orEmpty().any { it.name.endsWith(".tmp") })
        } finally {
            link.delete()
        }

        // CRC-corrupted private archive fails validation and never enters backups.
        val validArchive = repo.archive(id)
        val bytes = validArchive.readBytes()
        val payload = "player-v1".toByteArray()
        val idx = (0..bytes.size - payload.size).first { i -> payload.indices.all { bytes[i + it] == payload[it] } }
        bytes[idx] = (bytes[idx].toInt() xor 0x7f).toByte()
        val corrupted = writeFile("corrupted-private.zip", bytes)
        expectFailure { repo.importArchive(corrupted) }
    }

    @Test fun resourcePackInspectionAndImportUseNativeArchive() {
        val userData = File(root, "textures-userdata").apply { mkdirs() }
        val icon = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) + ByteArray(256) { (it % 31).toByte() }
        val manifest = """{"Name":"Native Pack","Author":"Tester","Description":"Resource pack description","Version":{"major":2,"minor":3}}""".toByteArray()
        val zipFile = File(userData, "ResourcePacks/Native Pack [99].zip").apply { parentFile?.mkdirs() }
        zipFile.writeBytes(javaZip(
            "pack.json" to manifest,
            "icon.png" to icon,
            "assets/textures/block.txt" to ByteArray(4096) { (it % 19).toByte() },
            "assets/" to byteArrayOf(),
        ))
        val textures = DownloadedTextures(userData)
        val listing = textures.listWithIcons()
        assertEquals(1, listing.entries.length())
        val row = listing.entries.getJSONObject(0)
        assertTrue(row.getBoolean("valid"))
        assertEquals("Native Pack", row.getString("title"))
        assertEquals("Tester", row.getString("author"))
        assertEquals("2.3", row.getString("version"))
        assertEquals("99", row.getString("workshopId"))
        assertFalse(row.has("icon"))
        assertArrayEquals(icon, listing.icons.getValue(row.getString("iconKey")))
        assertTrue("Texture inspection must use native readEntries", counting.reads >= 1)

        // Import a fresh valid ZIP.
        val toImport = writeFile("to-import.zip", javaZip("pack.json" to """{"Name":"Imported Pack!"}""".toByteArray(), "icon.png" to icon))
        textures.importZip(toImport)
        assertTrue(File(userData, "ResourcePacks/Imported Pack.zip").isFile)
        assertEquals(2, textures.list().length())

        // Malicious or invalid ZIPs rejected and never published.
        val invalid = mapOf(
            "no-manifest" to javaZip("icon.png" to icon),
            "traversal" to rawZip(listOf(
                Spec("pack.json", manifest, method = 0),
                Spec("../outside.txt", byteArrayOf(1), method = 0),
            )),
            "duplicate-manifest" to rawZip(listOf(
                Spec("pack.json", manifest, method = 0),
                Spec("PACK.JSON", manifest, method = 0),
            )),
            "symlink" to rawZip(listOf(
                Spec("pack.json", manifest, method = 0),
                Spec("link", byteArrayOf(1), method = 0, mode = 0xA1FF),
            )),
            "bad-crc" to rawZip(listOf(Spec("pack.json", manifest, method = 0, crcDelta = 1))),
            "oversized-manifest" to rawZip(listOf(Spec("pack.json", ByteArray(140_000) { 'a'.code.toByte() }, method = 8))),
        )
        for ((name, bytes) in invalid) {
            val input = writeFile("tex-$name.zip", bytes)
            expectFailure { textures.importZip(input) }
            assertFalse(File(userData, "outside.txt").exists())
            assertEquals("Importing $name must not create target ZIP", 2, File(userData, "ResourcePacks").listFiles().orEmpty().count { it.name.endsWith(".zip") })
        }
    }

    @Test fun workshopInstallerUsesNativeExtractionAndAtomicCommit() {
        val userData = File(root, "ws-userdata").apply { mkdirs() }
        val sources = File(root, "ws-sources").apply { mkdirs() }
        val repo = ModRepository(userData, File(root, "ws-index.json"), sources)
        val savesData = File(root, "ws-saves").apply { mkdirs() }
        val saves = SaveBackupRepository(savesData, File(root, "ws-backups")) { }
        val installer = WorkshopContentInstaller(userData, { repo }, saves::importWorkshopWorld)

        val wrapper = "pack-folder/"
        val modZip = writeFile("ws-mods.zip", rawZip(listOf(
            Spec("${wrapper}legacy/Example.tmod", minimalTmod("Example", "1.0", loader = "2025.10"), method = 8),
            Spec("${wrapper}current/Example.tmod", minimalTmod("Example", "2.0", loader = "2026.10"), method = 8),
            Spec("${wrapper}current/Extra/Notes.txt", "notes".toByteArray(), method = 8),
        )))
        val name = installer.install(WorkshopContentInstaller.TML_APP_ID, "42", "Example", modZip, "2026.10", expectedMod = "Example", expectedVersion = null)
        assertEquals("Example", name)
        assertEquals("2.0", TmodReader.read(File(userData, "Mods/Example.tmod")).version)
        assertTrue(File(sources, "Example.tmod").isFile)
        assertEquals(0, userData.listFiles().orEmpty().count { it.name.startsWith(".workshop-") })

        // Resource pack workshop item: commit atomically and preserve previous on failure.
        val resourceZip = writeFile("ws-res.zip", javaZip(
            "workshop.json" to """{"ContentType":"ResourcePack"}""".toByteArray(),
            "pack.json" to """{"Name":"WS Resource"}""".toByteArray(),
            "icon.png" to byteArrayOf(1, 2, 3),
        ))
        installer.install(WorkshopContentInstaller.TERRARIA_APP_ID, "777", "My Pack", resourceZip)
        val installedRes = File(userData, "ResourcePacks/My Pack [777]")
        assertTrue(File(installedRes, "pack.json").isFile)

        val badRes = writeFile("ws-bad-res.zip", rawZip(listOf(
            Spec("workshop.json", """{"ContentType":"ResourcePack"}""".toByteArray(), method = 0),
            Spec("../evil.txt", "bad".toByteArray(), method = 0),
        )))
        expectFailure { installer.install(WorkshopContentInstaller.TERRARIA_APP_ID, "777", "My Pack", badRes) }
        assertTrue(File(installedRes, "pack.json").isFile)
        assertFalse(File(userData, "evil.txt").exists())
        assertEquals(0, userData.listFiles().orEmpty().count { it.name.startsWith(".workshop-") })

        // World item and mismatched sidecar rollback.
        val worldZip = writeFile("ws-world.zip", javaZip(
            "workshop.json" to """{"ContentType":"World"}""".toByteArray(),
            "world.wld" to "world-bytes".toByteArray(),
            "world.twld" to "sidecar-bytes".toByteArray(),
        ))
        installer.install(WorkshopContentInstaller.TERRARIA_APP_ID, "888", "WS World", worldZip)
        val worlds = File(savesData, "Worlds").listFiles().orEmpty().filter { it.name.endsWith(".wld") }
        assertEquals(1, worlds.size)
        assertTrue(worlds.single().name.endsWith(" [888].wld"))
        val mismatch = writeFile("ws-mismatch.zip", javaZip(
            "workshop.json" to """{"ContentType":"World"}""".toByteArray(),
            "world.wld" to "w2".toByteArray(),
            "different.twld" to "s2".toByteArray(),
        ))
        expectFailure { installer.install(WorkshopContentInstaller.TERRARIA_APP_ID, "888", "WS World 2", mismatch) }
        assertEquals(1, File(savesData, "Worlds").listFiles().orEmpty().count { it.name.endsWith(".wld") })
        assertTrue("Workshop extraction must call native ArchiveZip.extract", counting.extracts >= 3)
    }

    @Test fun translationPackageValidationAndExportUseNativeArchive() {
        val storeRoot = File(root, "translation-store")
        val payload = linkedMapOf<String, ByteArray>()
        val spec = TranslationTrust.models.getValue("es")
        payload[spec.weights] = "weights-es".toByteArray()
        payload[spec.shortlist] = "shortlist-es".toByteArray()
        spec.vocabs.forEachIndexed { index, path -> payload[path] = "vocab-es-$index".toByteArray() }
        payload[spec.records] = JSONArray(listOf(
            Triple(spec.weights.removePrefix(spec.root), "model", payload.getValue(spec.weights)),
            Triple(spec.shortlist.removePrefix(spec.root), "lex", payload.getValue(spec.shortlist)),
        ).map { (name, kind, bytes) ->
            JSONObject()
                .put("hash", sha256Hex(bytes))
                .put("name", name)
                .put("version", spec.version)
                .put("fileType", kind)
                .put("fromLang", "en")
                .put("toLang", "es")
                .put("attachment", JSONObject().put("hash", sha256Hex(bytes)).put("size", bytes.size).put("filename", name))
        }).toString().toByteArray()
        // Build full records for every vocab.
        val vocabRecords = JSONArray()
        for ((name, kind) in listOf(spec.weights.removePrefix(spec.root) to "model", spec.shortlist.removePrefix(spec.root) to "lex") +
            spec.vocabs.mapIndexed { i, p -> p.removePrefix(spec.root) to if (spec.vocabs.size == 1) "vocab" else if (i == 0) "srcvocab" else "trgvocab" }
        ) {
            val key = spec.root + name
            val bytes = payload.getValue(key)
            vocabRecords.put(JSONObject().put("hash", sha256Hex(bytes)).put("name", name).put("version", spec.version)
                .put("fileType", kind).put("fromLang", "en").put("toLang", "es")
                .put("attachment", JSONObject().put("hash", sha256Hex(bytes)).put("size", bytes.size).put("filename", name)))
        }
        payload[spec.records] = vocabRecords.toString().toByteArray()
        payload["corrections/translations.jsonl"] = byteArrayOf()
        payload["licenses/MPL-2.0"] = "license".toByteArray()
        payload["dictionaries/terms.tsv"] = "hola\thello\n".toByteArray()
        val pins = mapOf("es" to payload.filterKeys { it in spec.payload && it != spec.records }.mapValues { sha256Hex(it.value) })
        val store = TranslationExtensionStore(storeRoot, pins)

        fun buildZip(extra: Map<String, ByteArray> = emptyMap(), manifestOverride: JSONObject? = null): ByteArray {
            val all = payload + extra
            val manifest = manifestOverride ?: JSONObject()
                .put("type", "tml-offline-translation").put("formatVersion", 3).put("name", "Spanish")
                .put("sourceLanguage", "en").put("targetLanguage", "es").put("runtime", "bergamot-v1")
                .put("model", JSONObject().put("weights", spec.weights).put("shortlist", spec.shortlist)
                    .put("vocabs", JSONArray(spec.vocabs)).put("records", spec.records))
                .put("policy", JSONObject().put("kind", "standard"))
                .put("dictionaries", JSONArray(listOf("dictionaries/terms.tsv")))
                .put("corrections", "corrections/translations.jsonl")
                .put("termCount", 1)
                .put("sha256", JSONObject(all.mapValues { sha256Hex(it.value) }))
            return javaZip(*(all + ("manifest.json" to manifest.toString().toByteArray())).entries.map { it.key to it.value }.toTypedArray())
        }

        val pack = store.prepare(buildZip().inputStream())
        assertEquals("es", pack.language)
        assertTrue("Translation package extraction must use native ArchiveZip.extract", counting.extracts >= 1)
        val exported = File(root, "translation-export.zip")
        store.export(pack, File(pack.directory, "corrections/translations.jsonl"), exported)
        assertTrue(exported.isFile)
        assertTrue("Translation export must use native writeFiles", counting.fileWrites >= 1)
        // Independent standard java.util.zip reader must read native deflate entries with valid CRC.
        java.util.zip.ZipFile(exported).use { stdZip ->
            assertTrue(stdZip.size() >= 8)
            val e = stdZip.getEntry("manifest.json")
            assertNotNull(e)
            val text = stdZip.getInputStream(e).bufferedReader().use { it.readText() }
            assertTrue(JSONObject(text).getString("targetLanguage") == "es")
        }
        assertEquals(pack.fingerprint, TranslationExtensionStore(File(root, "translation-store-2"), pins).prepare(exported.inputStream()).fingerprint)

        val baselineExtracts = counting.extracts
        for (bad in listOf(
            javaZip("manifest.json" to ByteArray(300_000) { 'a'.code.toByte() }),
            rawZip(listOf(
                Spec("manifest.json", """{"a":1}""".toByteArray(), method = 0),
                Spec("../evil", byteArrayOf(1), method = 0),
            )),
            rawZip(listOf(
                Spec("manifest.json", """{"a":1}""".toByteArray(), method = 0),
                Spec("MANIFEST.JSON", """{"a":1}""".toByteArray(), method = 0),
            )),
        )) {
            expectFailure { store.prepare(bad.inputStream()) }
        }
        assertTrue("Pre-scan limits must reject before native extraction", counting.extracts == baselineExtracts)
        assertFalse(File(root, "translation-store/staging").exists())
    }

    @Test fun modPackStreamingJsonAndConfigReadsAreBounded() {
        val userData = File(root, "mods-userdata").apply { mkdirs() }
        val mods = ModRepository(userData, File(root, "mods-index.json"), File(root, "mods-sources"))
        val dir = File(root, "packs-json").apply { mkdirs() }
        fun file(name: String, bytes: ByteArray) = File(dir, name).apply { writeBytes(bytes) }

        val p1 = mods.importPack(file("array.json", """["ModA","ModB"]""".toByteArray()), "My Pack")
        assertEquals("My Pack", p1.getString("name"))
        assertEquals(2, p1.getJSONArray("mods").length())
        val p2 = mods.importPack(file("utf8-bom.json", byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) +
            """{"name":"BomPack","mods":["ModC"],"extra":{"deep":[1,true,null,{"k":"v"}]}}""".toByteArray()), "Default")
        assertEquals("BomPack", p2.getString("name"))
        val p3 = mods.importPack(file("utf16le.json", byteArrayOf(0xff.toByte(), 0xfe.toByte()) +
            """{"name":"Utf16","mods":["ModD"]}""".toByteArray(Charsets.UTF_16LE)), "Default")
        assertEquals("Utf16", p3.getString("name"))
        val p4 = mods.importPack(file("utf16be.json", byteArrayOf(0xfe.toByte(), 0xff.toByte()) +
            """{"name":"Utf16BE","mods":["ModE"]}""".toByteArray(Charsets.UTF_16BE)), "Default")
        assertEquals("Utf16BE", p4.getString("name"))
        assertEquals(4, mods.packs().length())

        val badInputs = listOf(
            """[] []""".toByteArray(),
            """[123]""".toByteArray(),
            """{"name":"X"}""".toByteArray(),
            """{"mods":[]}""".toByteArray(),
            """{"name":"   ","mods":[]}""".toByteArray(),
            """{"name":"${"n".repeat(81)}","mods":[]}""".toByteArray(),
            """{"name":"BadName","mods":["../escape"]}""".toByteArray(),
            """{"name":"TooMany","mods":[${(0..4096).joinToString(",") { "\"Mod$it\"" }}]}""".toByteArray(),
            """{"name":"Deep","mods":[${"[".repeat(40)}${"]".repeat(40)}]}""".toByteArray(),
            """{"name":"Unclosed","mods":["ModA"""".toByteArray(),
        )
        for ((index, bytes) in badInputs.withIndex()) {
            val f = file("bad-$index.json", bytes)
            expectFailure { mods.importPack(f, "Pack") }
        }
        assertEquals("Invalid imports must not mutate saved packs", 4, mods.packs().length())

        // Sparse 16 MiB + 1 file rejected immediately without full allocation.
        val sparse = file("sparse.json", byteArrayOf(1))
        RandomAccessFile(sparse, "rw").use { it.setLength(ModRepository.MAX_PACK_BYTES + 1) }
        assertThrows(IllegalArgumentException::class.java) { mods.importPack(sparse, "Sparse") }

        // Mod config limit enforced by bounded reader.
        val configDir = File(userData, "ModConfigs").apply { mkdirs() }
        File(configDir, "Big.json").writeText("{\"k\":\"" + "x".repeat(2 * 1024 * 1024) + "\"}")
        expectFailure { ModConfigRepository.read(userData, "Big.json") }
        File(configDir, "Ok.json").writeText("{\"k\":1}")
        assertTrue(ModConfigRepository.read(userData, "Ok.json").getBoolean("valid"))

        // Oversized launcher-package.json is ignored by PackageVersionReader.
        val pkgRoot = File(root, "version-root").apply { mkdirs() }
        File(pkgRoot, "launcher-package.json").writeText("{\"format\":1,\"appId\":105600,\"version\":\"1.4.4.9\",\"pad\":\"" + "p".repeat(25_000) + "\"}")
        assertEquals(PackageVersionReader.UNKNOWN_TERRARIA, PackageVersionReader.terraria(pkgRoot, emptyList()))
    }

    private fun sha256Hex(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun minimalTmod(name: String, version: String, loader: String = "2026.10"): ByteArray {
        fun ByteArrayOutputStream.number(n: Int) = repeat(4) { write(n ushr (8 * it)) }
        fun ByteArrayOutputStream.text(s: String) {
            val bytes = s.toByteArray()
            write(bytes.size)
            write(bytes)
        }
        val body = ByteArrayOutputStream().apply {
            text(name)
            text(version)
            number(1)
            text("Info")
            number(1)
            number(1)
            write(0)
        }.toByteArray()
        return ByteArrayOutputStream().apply {
            write("TMOD".toByteArray())
            text(loader)
            write(java.security.MessageDigest.getInstance("SHA-1").digest(body))
            write(ByteArray(256))
            number(body.size)
            write(body)
        }.toByteArray()
    }

}
