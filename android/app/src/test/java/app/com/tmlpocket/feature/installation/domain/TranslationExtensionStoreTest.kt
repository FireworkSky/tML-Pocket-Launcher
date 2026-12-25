package app.com.tmlpocket.feature.installation.domain

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TranslationExtensionStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val localized = requireNotNull(javaClass.getResourceAsStream("/i18n/workshop-review-zh.tsv"))
        .bufferedReader().useLines { lines -> lines.associate { it.substringBefore('\t') to it.substringAfter('\t') } }
    private val root by lazy { temp.newFolder() }
    private val payload = (TranslationExtensionStore.required - "manifest.json").associateWith {
        if (it.endsWith(".tsv")) "source\ttarget\n" else it
    }
    private fun digest(value: String) = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    private val store by lazy { TranslationExtensionStore(root, payload.filterKeys { it.startsWith("engine/") }.mapValues { digest(it.value) }) }

    private fun zip(
        extra: Map<String, String> = emptyMap(), badHash: Boolean = false, formatVersion: Int = 1,
    ): ByteArray {
        val model = TranslationExtensionStore.MODEL
        val content = payload.toMutableMap()
        if (formatVersion == 2) {
            content[TranslationExtensionStore.POLICY] = "policy-code"
            content["dictionaries/mod-translation-zh.tsv"] = "item\t${localized.getValue("item")}\n"
            content["dictionaries/workshop-translation-zh.tsv"] = "boss\tBoss\n"
        }
        val hashes = content.mapValues { if (badHash) "wrong" else digest(it.value) }
        val metadata = JSONObject().put("formatVersion", formatVersion).put("id", "mozilla-en-zh-v2.2")
            .put("version", "2.2").put("sourceLanguage", "en").put("targetLanguage", "zh-Hans")
            .put("model", model + "model.enzh.intgemm.alphas.bin").put("shortlist", model + "lex.50.50.enzh.s2t.bin")
            .put("vocabs", JSONArray(listOf(model + "srcvocab.enzh.spm", model + "trgvocab.enzh.spm")))
            .put("worker", "engine/translator-worker.js").put("glossary", "dictionaries/terms.tsv").put("termCount", 1)
            .put("sha256", JSONObject(hashes))
        if (formatVersion == 2) metadata.put("policy", TranslationExtensionStore.POLICY)
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { out ->
            (content + extra + ("manifest.json" to metadata.toString())).forEach { (path, value) ->
                out.putNextEntry(ZipEntry(path))
                out.write(value.toByteArray())
                out.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    @Test fun installsDisabledAndPreservesSelectionOnReplacementAndRestart() {
        store.install(zip().inputStream())
        assertFalse(store.enabled)
        store.enable(true)
        store.install(zip().inputStream())
        assertTrue(store.installed.renameTo(File(root, "previous")))
        store.recover()
        assertTrue(store.enabled)
        store.remove()
        assertFalse(store.installed.exists())
        store.install(zip().inputStream())
        assertFalse(store.enabled)
    }

    @Test fun rejectedUpdateLeavesActiveModelIntact() {
        store.install(zip().inputStream())
        store.enable(true)
        val attacks = listOf(zip(mapOf("../outside" to "invalid")), zip(mapOf("engine/offline.js" to "untrusted")), zip(badHash = true), byteArrayOf(1, 2, 3))
        for (bytes in attacks) {
            assertTrue(runCatching { store.install(bytes.inputStream()) }.isFailure)
            assertTrue(store.enabled)
            assertEquals(mapOf("source" to "target"), TranslationExtensionStore.readTerms(store.installed))
        }
        assertTrue(runCatching { store.install(zip().inputStream()) { error("Cancelled") } }.isFailure)
        assertTrue(store.enabled)
    }

    @Test fun importsReleasePackageWhenSupplied() {
        val configured = System.getenv("TML_TRANSLATION_TEST_ZIP")?.takeIf { it.isNotBlank() }
        val archive = configured?.let(::File) ?: generateSequence(File(System.getProperty("user.dir")).absoluteFile) {
            it.parentFile
        }.map { File(it, "Terraria-AutoTranslate-en-zh-v2.2.zip") }.firstOrNull { it.isFile }
        org.junit.Assume.assumeNotNull(archive)
        val release = TranslationExtensionStore(root)
        requireNotNull(archive).inputStream().use { release.install(it) }
        assertFalse(release.enabled)
        release.enable(true)
        assertTrue(release.enabled)
        assertTrue(TranslationExtensionStore.readTerms(release.installed).containsKey("melee damage"))
        if (archive.name.contains("Offline-v6")) {
            val profiles = File(release.installed, "dictionaries/profiles.tsv").readLines()
            assertTrue("id:3806357873\tfancyhealthbar" in profiles)
            assertTrue("id:3270649420\tdbt" in profiles)
            assertTrue(File(release.installed, "dictionaries").listFiles()!!.any { it.name.startsWith("scope-") })
        }
        if (archive.name.contains("Offline-v4")) {
            assertTrue(File(release.installed, TranslationExtensionStore.POLICY).length() > 0)
            assertTrue(File(release.installed, "dictionaries/workshop-translation-zh.tsv").length() > 0)
        }
        release.remove()
        assertFalse(release.installed.exists())
    }

    @Test fun ruleTableRejectsDuplicateKeysMalformedRowsAndBlankLines() {
        assertTrue(runCatching { TranslationExtensionStore.validateRuleTableText("boss\tBoss\nboss\t${localized.getValue("boss")}\n") }.isFailure)
        assertTrue(runCatching { TranslationExtensionStore.validateRuleTableText("boss\tBoss\textra\n") }.isFailure)
        assertTrue(runCatching { TranslationExtensionStore.validateRuleTableText("boss\tBoss\n\n") }.isFailure)
        TranslationExtensionStore.validateRuleTableText("boss\tBoss\nghost bar\t${localized.getValue("ghost")}\n")
    }

    @Test fun formatTwoRejectsAnUntrustedPolicyDigest() {
        val untrusted = TranslationExtensionStore(temp.newFolder())
        assertTrue(runCatching { untrusted.install(zip(formatVersion = 2).inputStream()) }.isFailure)
        assertFalse(untrusted.installed.exists())
    }

    @Test fun selfDeclaredEngineHashCannotAuthorizeExecutableCode() {
        val untrusted = TranslationExtensionStore(root)
        assertTrue(runCatching { untrusted.install(zip().inputStream()) }.isFailure)
        assertFalse(untrusted.installed.exists())
    }
}
