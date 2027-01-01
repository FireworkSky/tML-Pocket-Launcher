package app.com.tmlpocket.feature.renderers

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImportedVulkanDriversInstrumentedTest {
    @Test
    fun validDriverZipInstallsCleanlyWithoutStagingLeftoversAndRejectsInvalidPackages() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(context.noBackupFilesDir, "vulkan-drivers")
        val rootExisted = root.isDirectory
        val beforeEntries = root.list()?.toSet().orEmpty()
        val scratch = Files.createTempDirectory(context.cacheDir.toPath(), "vulkan-driver-test-").toFile()
        try {
            val soName = "libvulkan_tmlpocket_test.so"
            val fakeSo = ByteArray(128)
            val magic = byteArrayOf(127, 69, 76, 70, 2, 1)
            System.arraycopy(magic, 0, fakeSo, 0, magic.size)
            fakeSo[16] = 3
            fakeSo[17] = 0
            fakeSo[18] = 183.toByte()
            fakeSo[19] = 0
            val meta = JSONObject()
                .put("schemaVersion", 1)
                .put("name", "TMLPocket Test Driver")
                .put("libraryName", soName)
                .toString().toByteArray()

            val zip = File(scratch, "driver.zip")
            ZipOutputStream(zip.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("meta.json")); out.write(meta); out.closeEntry()
                out.putNextEntry(ZipEntry(soName)); out.write(fakeSo); out.closeEntry()
                out.putNextEntry(ZipEntry("README.txt")); out.write("notes".toByteArray()); out.closeEntry()
            }

            val drivers = ImportedVulkanDrivers(context)
            val installed = drivers.install(zip) { false }
            try {
                assertTrue(installed.id.startsWith("custom-"))
                assertEquals(installed, drivers.find(installed.id))
                val installedDir = File(root, installed.id)
                val contents = installedDir.list()?.sorted()?.toList().orEmpty()
                assertEquals(listOf("meta.json", soName).sorted(), contents)
                assertTrue(drivers.list().any { it.id == installed.id })
            } finally {
                drivers.delete(installed.id)
            }
            assertFalse(File(root, installed.id).exists())
            assertEquals(beforeEntries, root.list()?.toSet().orEmpty())

            // Invalid ELF header is rejected and cleans up all temporary staging directories.
            fakeSo[0] = 0
            val badZip = File(scratch, "bad-driver.zip")
            ZipOutputStream(badZip.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("meta.json")); out.write(meta); out.closeEntry()
                out.putNextEntry(ZipEntry(soName)); out.write(fakeSo); out.closeEntry()
            }
            assertTrue(runCatching { drivers.install(badZip) { false } }.isFailure)
            assertEquals(beforeEntries, root.list()?.toSet().orEmpty())

            // Zip-slip traversal entry is rejected by native archive validation.
            val traversalZip = File(scratch, "traversal-driver.zip")
            ZipOutputStream(traversalZip.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("meta.json")); out.write(meta); out.closeEntry()
                out.putNextEntry(ZipEntry("../evil.so")); out.write(fakeSo); out.closeEntry()
            }
            assertTrue(runCatching { drivers.install(traversalZip) { false } }.isFailure)
            assertEquals(beforeEntries, root.list()?.toSet().orEmpty())
        } finally {
            scratch.deleteRecursively()
            if (!rootExisted && root.isDirectory && root.list().isNullOrEmpty()) root.delete()
        }
    }
}
