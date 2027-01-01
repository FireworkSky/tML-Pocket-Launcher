package app.com.tmlpocket.feature.mods

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubModReleasesTest {

    @Test
    fun usesGitHubJsonAcceptHeaderForApiZipballRequests() {
        assertEquals("application/vnd.github+json", GitHubModReleases.downloadAcceptHeader("api.github.com"))
        assertEquals("application/octet-stream", GitHubModReleases.downloadAcceptHeader("api.github.com", apiAssetBinary = true))
        assertEquals("*/*", GitHubModReleases.downloadAcceptHeader("codeload.github.com"))
        assertEquals("*/*", GitHubModReleases.downloadAcceptHeader("github.com"))
        assertEquals("*/*", GitHubModReleases.downloadAcceptHeader("objects.githubusercontent.com"))
    }

    @Test
    fun validatesTmodLoaderBranchCompatibility() {
        assertTrue(GitHubModReleases.isLoaderCompatible("2026.9.3.1", "2026.10.3.1"))
        assertTrue(GitHubModReleases.isLoaderCompatible("2026.10.3.1", "2026.10.3.1"))
        assertFalse(GitHubModReleases.isLoaderCompatible("2027.1.0.0", "2026.10.3.1"))
        assertFalse(GitHubModReleases.isLoaderCompatible("0.11.8.9", "2026.10.3.1"))
        assertTrue(GitHubModReleases.isLoaderCompatible("2026.10.3.1", ""))
    }

    @Test
    fun parsesSlugAndReleaseUrls() {
        val slug = GitHubModReleases.parseRepository("KinglessCrown/UltraOptimizer")
        assertEquals("KinglessCrown", slug.owner)
        assertEquals("UltraOptimizer", slug.repo)
        assertEquals("", slug.pinnedTag)

        val full = GitHubModReleases.parseRepository("https://github.com/KinglessCrown/UltraOptimizer.git")
        assertEquals("KinglessCrown/UltraOptimizer", full.fullName)

        val tagUrl = GitHubModReleases.parseRepository("https://github.com/KinglessCrown/UltraOptimizer/releases/tag/v5.0.4")
        assertEquals("KinglessCrown/UltraOptimizer", tagUrl.fullName)
        assertEquals("v5.0.4", tagUrl.pinnedTag)

        val dlUrl = GitHubModReleases.parseRepository("https://github.com/KinglessCrown/UltraOptimizer/releases/download/v5.0.4/UltraOptimizer.tmod")
        assertEquals("v5.0.4", dlUrl.pinnedTag)

        val branchUrl = GitHubModReleases.parseRepository("https://github.com/KinglessCrown/UltraOptimizer/tree/dev")
        assertEquals("dev", branchUrl.pinnedBranch)

        assertNull(GitHubModReleases.tryParseRepository("https://evil.example.com/a/b"))
        assertNull(GitHubModReleases.tryParseRepository("not-a-repo"))
        assertNull(GitHubModReleases.tryParseRepository("owner/.."))
    }

    @Test
    fun filtersOnlyAllowedTmodAndZipReleaseAssets() {
        val ref = GitHubModReleases.RepoRef("Owner", "MyMod")
        val raw = JSONArray().put(
            JSONObject()
                .put("id", 10L)
                .put("tag_name", "v1.2.0")
                .put("name", "Release 1.2.0")
                .put("draft", false)
                .put("prerelease", false)
                .put("assets", JSONArray()
                    .put(JSONObject().put("id", 1L).put("name", "MyMod.tmod").put("size", 1234L)
                        .put("browser_download_url", "https://github.com/Owner/MyMod/releases/download/v1.2.0/MyMod.tmod"))
                    .put(JSONObject().put("id", 2L).put("name", "MyMod.zip").put("size", 2345L)
                        .put("browser_download_url", "https://objects.githubusercontent.com/MyMod.zip"))
                    .put(JSONObject().put("id", 3L).put("name", "checksums.txt").put("size", 100L)
                        .put("browser_download_url", "https://github.com/Owner/MyMod/releases/download/v1.2.0/checksums.txt"))
                    .put(JSONObject().put("id", 4L).put("name", "Evil.tmod").put("size", 99L)
                        .put("browser_download_url", "https://evil.example.com/Evil.tmod"))),
        ).put(
            JSONObject().put("id", 11L).put("tag_name", "v1.3.0-draft").put("draft", true),
        )

        val parsed = GitHubModReleases.parseReleasesArray(raw, ref)
        assertEquals(1, parsed.size)
        val assets = parsed.single().getJSONArray("assets")
        assertEquals(2, assets.length())
        assertEquals("MyMod.tmod", assets.getJSONObject(0).getString("name"))
        assertFalse(assets.getJSONObject(0).getBoolean("isZip"))
        assertEquals("MyMod.zip", assets.getJSONObject(1).getString("name"))
        assertTrue(assets.getJSONObject(1).getBoolean("isZip"))
    }

    @Test
    fun rejectsZipSlipDuringExtraction() {
        val dir = Files.createTempDirectory("gh-zipslip-").toFile()
        try {
            val badZip = File(dir, "bad.zip")
            ZipOutputStream(badZip.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("../escape.tmod"))
                zos.write("bad".toByteArray())
                zos.closeEntry()
            }
            val res = runCatching { GitHubModReleases.safeExtractZip(badZip, File(dir, "out"), 1024 * 1024) }
            assertTrue(res.isFailure)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun modRepositoryTracksGitHubSourceAcrossUpgradeDowngradeAndDelete() {
        val dir = Files.createTempDirectory("gh-modrepo-").toFile()
        try {
            val userData = File(dir, "userdata")
            val sources = File(dir, "sources")
            val repo = ModRepository(userData, File(dir, "index.json"), sources)

            val v1 = createTestTmod(File(dir, "v1.tmod"), "SampleMod", "1.0.0")
            val installedName = repo.installGitHubFile(v1, "Owner/SampleMod", "v1.0.0", "SampleMod.tmod")
            assertEquals("SampleMod", installedName)
            repo.setEnabled(setOf("SampleMod"), true)

            val listed1 = repo.list().getJSONObject(0)
            assertTrue(listed1.getBoolean("enabled"))
            assertTrue(listed1.isNull("workshopId"))
            val gh1 = listed1.optJSONObject("github")
            assertNotNull(gh1)
            assertEquals("Owner/SampleMod", gh1!!.getString("repo"))
            assertEquals("v1.0.0", gh1.getString("tag"))

            // Switch to older version via GitHub keeps enabled state and updates tag
            val v09 = createTestTmod(File(dir, "v09.tmod"), "SampleMod", "0.9.0")
            repo.installGitHubFile(v09, "Owner/SampleMod", "v0.9.0", "SampleMod.tmod")
            val listed2 = repo.list().getJSONObject(0)
            assertTrue(listed2.getBoolean("enabled"))
            assertEquals("0.9.0", listed2.getString("version"))
            assertEquals("v0.9.0", listed2.getJSONObject("github").getString("tag"))

            // Auto-update defaults to true and can be toggled
            assertTrue(listed2.getJSONObject("github").getBoolean("autoUpdate"))
            assertFalse(repo.setGitHubAutoUpdate("SampleMod", false))
            assertFalse(repo.list().getJSONObject(0).getJSONObject("github").getBoolean("autoUpdate"))

            // Saving a pack records GitHub repo mappings automatically
            val savedPack = repo.savePack("MyPack", listOf("SampleMod"))
            assertEquals("Owner/SampleMod", savedPack.getJSONObject("github").getString("SampleMod"))

            // Local import overwrites and clears GitHub binding; linkGitHubSource re-links it
            val local = createTestTmod(File(dir, "local.tmod"), "SampleMod", "1.1.0")
            repo.importFile(local)
            assertTrue(repo.list().getJSONObject(0).isNull("github"))

            repo.linkGitHubSource("SampleMod", "https://github.com/Owner/SampleMod")
            val relinked = repo.list().getJSONObject(0).getJSONObject("github")
            assertEquals("Owner/SampleMod", relinked.getString("repo"))
            assertTrue(relinked.getBoolean("autoUpdate"))

            repo.unlinkGitHubSource("SampleMod")
            assertTrue(repo.list().getJSONObject(0).isNull("github"))

            // Delete removes file cleanly
            repo.delete("SampleMod")
            assertEquals(0, repo.list().length())
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun createTestTmod(dest: File, name: String, version: String, loader: String = "2026.9.3.1"): File {
        fun write7BitString(out: DataOutputStream, text: String) {
            val bytes = text.toByteArray(Charsets.UTF_8)
            var len = bytes.size
            while (len >= 0x80) {
                out.writeByte((len and 0x7F) or 0x80)
                len = len ushr 7
            }
            out.writeByte(len)
            out.write(bytes)
        }
        fun writeIntLE(out: DataOutputStream, value: Int) {
            out.writeInt(Integer.reverseBytes(value))
        }

        val infoBytes = ByteArrayOutputStream().also { baos ->
            DataOutputStream(baos).use { out ->
                write7BitString(out, "displayName"); write7BitString(out, name)
                write7BitString(out, "author"); write7BitString(out, "Tester")
                write7BitString(out, "description"); write7BitString(out, "Test mod")
                write7BitString(out, "")
            }
        }.toByteArray()

        val bodyBytes = ByteArrayOutputStream().also { baos ->
            DataOutputStream(baos).use { out ->
                write7BitString(out, name)
                write7BitString(out, version)
                writeIntLE(out, 1) // 1 entry: Info
                write7BitString(out, "Info")
                writeIntLE(out, infoBytes.size)
                writeIntLE(out, infoBytes.size)
                out.write(infoBytes)
            }
        }.toByteArray()

        val sha1 = MessageDigest.getInstance("SHA-1").digest(bodyBytes)
        dest.parentFile?.mkdirs()
        DataOutputStream(dest.outputStream()).use { out ->
            out.writeBytes("TMOD")
            write7BitString(out, loader)
            out.write(sha1)
            out.write(ByteArray(256))
            writeIntLE(out, bodyBytes.size)
            out.write(bodyBytes)
        }
        return dest
    }
}
