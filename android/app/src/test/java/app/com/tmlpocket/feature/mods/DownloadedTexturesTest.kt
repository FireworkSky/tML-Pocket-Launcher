package app.com.tmlpocket.feature.mods

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadedTexturesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun workshopTitlesKeepDistinctIdsAcrossDirectoriesArchivesAndLooseFiles() {
        val root = temp.newFolder()
        val active = File(root, "ResourcePacks").apply { mkdir() }
        val inactive = File(root, "ResourcePacks.inactive").apply { mkdir() }
        val metadata = """{"Name":"Shared title"}"""
        for (name in listOf("Local", "One [42]")) {
            File(File(active, name).apply { mkdir() }, "pack.json").writeText(metadata)
        }
        ZipOutputStream(File(inactive, "Two [43].zip").outputStream()).use {
            it.putNextEntry(ZipEntry("pack.json"))
            it.write(metadata.toByteArray())
            it.closeEntry()
        }
        val rows = DownloadedTextures(root).list()
        assertEquals(listOf("", "42", "43"), (0 until rows.length()).map { rows.getJSONObject(it).getString("workshopId") })
        assertEquals(setOf("42", "43"), WorkshopContentInstaller.installedResourceIds(root, false))
    }

    @Test fun zipInspectionReturnsRawIconBytesAndValidatesArchives() {
        val root = temp.newFolder()
        val active = File(root, "ResourcePacks").apply { mkdir() }
        val icon = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 1, 2, 3)
        ZipOutputStream(File(active, "Pack.zip").outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("pack.json"))
            zip.write("""{"Name":"Zip Pack","Author":"Someone","Description":"Desc","Version":{"major":1,"minor":2}}""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("icon.png"))
            zip.write(icon)
            zip.closeEntry()
        }
        val listing = DownloadedTextures(root).listWithIcons()
        val row = listing.entries.getJSONObject(0)
        assertTrue(row.getBoolean("valid"))
        assertEquals("Zip Pack", row.getString("title"))
        assertArrayEquals(icon, listing.icons.getValue(row.getString("iconKey")))
        assertFalse(row.has("icon"))
        assertFalse(row.has("iconBytes"))

        val malicious = File(active, "Bad.zip")
        ZipOutputStream(malicious.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("pack.json"))
            zip.write("""{"Name":"Bad"}""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("../escape"))
            zip.write(byteArrayOf(1))
            zip.closeEntry()
        }
        val textures = DownloadedTextures(root)
        assertThrows(IllegalArgumentException::class.java) { textures.importZip(malicious) }
        val duplicate = temp.newFile()
        ZipOutputStream(duplicate.outputStream()).use { zip ->
            for (name in listOf("pack.json", "Pack.json")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write("""{"Name":"Duplicate"}""".toByteArray())
                zip.closeEntry()
            }
        }
        assertThrows(IllegalArgumentException::class.java) { textures.importZip(duplicate) }
    }
}
