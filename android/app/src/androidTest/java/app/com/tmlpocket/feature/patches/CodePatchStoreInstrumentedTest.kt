package app.com.tmlpocket.feature.patches

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CodePatchStoreInstrumentedTest {
    @Test
    fun zipPatchPackageImportsFromNativeArchiveAndRejectsTraversalAndDuplicateCase() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storeRoot = Files.createTempDirectory(context.cacheDir.toPath(), "code-patch-store-test-").toFile()
        val zipRoot = Files.createTempDirectory(context.cacheDir.toPath(), "code-patch-zips-").toFile()
        try {
            val store = CodePatchStore(storeRoot)
            val manifest = JSONObject()
                .put("format", 2)
                .put("apiVersion", 1)
                .put("id", "tmltestpatch")
                .put("name", "TML Test Patch")
                .put("version", "1.0.0")
                .put("scope", "game")
                .put("targetMod", "")
                .put("sources", JSONArray(listOf("Sources/Patch.cs")))
                .put(
                    "patches",
                    JSONArray().put(
                        JSONObject()
                            .put("id", "main")
                            .put("entryPoint", "Namespace.Class.Method")
                            .put("sources", JSONArray(listOf("Sources/Patch.cs"))),
                    ),
                )

            val goodZip = File(zipRoot, "good.zip")
            ZipOutputStream(goodZip.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("manifest.json")); out.write(manifest.toString().toByteArray()); out.closeEntry()
                out.putNextEntry(ZipEntry("Sources/")); out.closeEntry()
                out.putNextEntry(ZipEntry("Sources/Patch.cs")); out.write("class Patch {}\n".toByteArray()); out.closeEntry()
            }
            store.import(goodZip, "good.zip")
            val importedCount = store.list().size
            assertTrue(importedCount >= 1)
            val payloads = File(storeRoot, "payloads").listFiles().orEmpty()
            assertTrue("Expected imported payload directory", payloads.any { File(it, "Sources/Patch.cs").isFile })

            // Path traversal is rejected and stage directories are cleaned up.
            val traversalZip = File(zipRoot, "traversal.zip")
            ZipOutputStream(traversalZip.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("manifest.json")); out.write(manifest.toString().toByteArray()); out.closeEntry()
                out.putNextEntry(ZipEntry("../outside.cs")); out.write("bad".toByteArray()); out.closeEntry()
            }
            assertTrue(runCatching { store.import(traversalZip, "traversal.zip") }.isFailure)
            assertEquals(importedCount, store.list().size)

            // Duplicate entry names (case-insensitive) are rejected.
            val dupZip = File(zipRoot, "dup.zip")
            ZipOutputStream(dupZip.outputStream()).use { out ->
                out.putNextEntry(ZipEntry("manifest.json")); out.write(manifest.toString().toByteArray()); out.closeEntry()
                out.putNextEntry(ZipEntry("Sources/Patch.cs")); out.write("a".toByteArray()); out.closeEntry()
                out.putNextEntry(ZipEntry("sources/PATCH.cs")); out.write("b".toByteArray()); out.closeEntry()
            }
            assertTrue(runCatching { store.import(dupZip, "dup.zip") }.isFailure)
            assertEquals(importedCount, store.list().size)
            assertEquals(0, File(storeRoot, "payloads").listFiles().orEmpty().count { it.name.startsWith(".import-") })
        } finally {
            storeRoot.deleteRecursively()
            zipRoot.deleteRecursively()
        }
    }
}
