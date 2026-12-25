package app.com.tmlpocket.feature.installation.domain

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.json.JSONObject

/** All callers share one store rooted in private application storage. */
internal class TranslationExtensionStore(
    private val root: File,
    private val trustedEngine: Map<String, String> = enginePins,
) {
    val installed = File(root, "current")
    private val backup = File(root, "previous")
    private val stage = File(root, "staging")
    private val archive = File(root, "input.zip")
    private val enabledFlag = File(root, "enabled")

    @Synchronized fun recover() {
        check(root.mkdirs() || root.isDirectory)
        if (!installed.exists() && backup.exists()) check(backup.renameTo(installed))
        if (!installed.exists()) enabledFlag.delete()
        listOf(stage, backup, archive, File(root, "removed")).forEach { check(it.deleteRecursively()) }
    }

    val enabled get() = installed.isDirectory && enabledFlag.isFile

    @Synchronized fun enable(value: Boolean) {
        require(installed.isDirectory)
        if (value) check(enabledFlag.createNewFile() || enabledFlag.isFile)
        else check(!enabledFlag.exists() || enabledFlag.delete())
    }

    @Synchronized fun remove() {
        recover()
        if (!installed.exists()) return
        val removed = File(root, "removed")
        check(installed.renameTo(removed))
        enabledFlag.delete()
        check(removed.deleteRecursively())
    }

    @Synchronized fun install(source: InputStream, checkCancelled: () -> Unit = {}) {
        recover()
        try {
            archive.outputStream().use { copy(source, it, LIMIT, checkCancelled) }
            val count = ZipDirectory.inspect(archive, archive.length(), LIMIT, 128, checkCancelled)
            check(stage.mkdir())
            ZipFile(archive).use { zip ->
                require(count == zip.size())
                val seen = mutableSetOf<String>()
                val hashes = mutableMapOf<String, String>()
                var remaining = LIMIT
                for (entry in zip.entries()) {
                    checkCancelled()
                    val path = if (entry.isDirectory) entry.name.removeSuffix("/") else entry.name
                    require(path.length in 1..256 && path.split('/').all { segment.matches(it) && it != ".." && it != "." })
                    require(seen.add(path))
                    if (entry.isDirectory) continue
                    require(path in allowed || path.startsWith("licenses/"))
                    val file = File(stage, path)
                    check(file.parentFile!!.mkdirs() || file.parentFile!!.isDirectory)
                    val limit = when {
                        path == POLICY || path == "manifest.json" || path.endsWith("records.json") -> 256L * 1024
                        path.endsWith(".tsv") || path.startsWith("licenses/") -> 4L * 1024 * 1024
                        else -> LIMIT
                    }
                    require(entry.size in 1..minOf(remaining, limit))
                    val digest = MessageDigest.getInstance("SHA-256")
                    val size = zip.getInputStream(entry).use { input ->
                        file.outputStream().use { out ->
                            java.security.DigestOutputStream(out, digest).use { copy(input, it, entry.size, checkCancelled) }
                        }
                    }
                    require(size == entry.size)
                    remaining -= size
                    hashes[path] = digest.digest().joinToString("") { "%02x".format(it) }
                }
                require(hashes.keys.containsAll(required))
                validate(JSONObject(File(stage, "manifest.json").readText()), hashes)
            }
            checkCancelled()
            if (installed.exists()) check(installed.renameTo(backup))
            if (!stage.renameTo(installed)) {
                if (backup.exists()) check(backup.renameTo(installed))
                error("Cannot activate the translation extension")
            }
            backup.deleteRecursively()
        } finally {
            archive.delete()
            stage.deleteRecursively()
        }
    }

    private fun copy(input: InputStream, output: OutputStream, max: Long, checkCancelled: () -> Unit): Long {
        val buffer = ByteArray(65536)
        var size = 0L
        while (true) {
            checkCancelled()
            val read = input.read(buffer)
            if (read < 0) return size
            size += read
            require(size <= max) { "Translation package exceeds the size limit" }
            output.write(buffer, 0, read)
        }
    }

    private fun validateRuleTable(file: File) {
        validateRuleTableText(file.readText())
    }

    private fun validate(manifest: JSONObject, hashes: Map<String, String>) {
        val version = manifest.getInt("formatVersion")
        val shards = hashes.keys.intersect(profileFiles)
        if (hashes[POLICY] == PROFILE_POLICY) {
            require(version == 2 && PROFILES in shards)
            val index = File(stage, PROFILES).readText()
            validateRuleTableText(index)
            val profiles = index.lineSequence().filter { it.isNotEmpty() }.associate {
                it.substringBefore('\t') to it.substringAfter('\t').trimEnd('\r')
            }
            val owners = profiles.keys.filter { it.startsWith("bucket:") }.map { it.substringAfter(':') }.toSet()
            require(owners.isNotEmpty() && owners.size == manifest.getInt("scopeCount"))
            require(profiles.all { (key, value) ->
                val name = key.substringAfter(':')
                profileName.matches(name) && when (key.substringBefore(':')) {
                    "bucket" -> "dictionaries/scope-$value.tsv" in shards
                    "id" -> name.all { it in '0'..'9' } && value in owners
                    "mod" -> value in owners
                    else -> false
                }
            })
            val seen = mutableSetOf<String>()
            var count = 0
            for (path in shards - PROFILES) {
                val content = File(stage, path).readText()
                validateRuleTableText(content)
                for (line in content.lineSequence().filter { it.isNotEmpty() }) {
                    val key = line.substringBefore('\t')
                    val owner = key.substringBefore(':')
                    require(':' in key && key.substringAfter(':').isNotBlank() && owner in owners)
                    require(path == "dictionaries/scope-${profiles["bucket:$owner"]}.tsv")
                    seen.add(owner)
                    count++
                }
            }
            require(seen == owners && count == manifest.getInt("scopeTerms"))
        } else require(shards.isEmpty())
        require(version == 1 || version == 2)
        if (version == 2) {
            require(manifest.getString("policy") == POLICY && hashes[POLICY] in POLICY_DIGESTS)
            require(hashes.keys.containsAll(extension))
            for (name in extension - POLICY) validateRuleTable(File(stage, name))
        } else require(hashes.keys.none { it in extension })
        require(manifest.getString("id") == "mozilla-en-zh-v2.2" &&
            manifest.getString("version") == "2.2" && manifest.getString("sourceLanguage") == "en" &&
            manifest.getString("targetLanguage") == "zh-Hans")
        require(manifest.getString("glossary") == "dictionaries/terms.tsv" &&
            manifest.getString("worker") == "engine/translator-worker.js" &&
            manifest.getString("model") == MODEL + "model.enzh.intgemm.alphas.bin" &&
            manifest.getString("shortlist") == MODEL + "lex.50.50.enzh.s2t.bin")
        val vocabs = manifest.getJSONArray("vocabs")
        require(vocabs.length() == 2 && vocabs.getString(0) == MODEL + "srcvocab.enzh.spm" &&
            vocabs.getString(1) == MODEL + "trgvocab.enzh.spm")
        val declared = manifest.getJSONObject("sha256")
        val payload = hashes - "manifest.json"
        require(declared.length() == payload.size && payload.all { (key, hash) -> declared.has(key) && declared.getString(key) == hash })
        val terms = readTerms(stage)
        require(terms.isNotEmpty() && terms.size == manifest.getInt("termCount"))
        for ((path, hash) in trustedEngine) require(hashes[path] == hash) { "Unsupported translation engine" }
    }

    companion object {
        private const val LIMIT = 192L * 1024 * 1024
        private val segment = Regex("[A-Za-z0-9._-]+")
        const val MODEL = "models/Mozilla-v2.2/"
        val required = setOf("manifest.json", "dictionaries/terms.tsv", "engine/translator-worker.js",
            "engine/bergamot-translator-worker.js", "engine/bergamot-translator-worker.wasm",
            MODEL + "records.json", MODEL + "model.enzh.intgemm.alphas.bin", MODEL + "lex.50.50.enzh.s2t.bin",
            MODEL + "srcvocab.enzh.spm", MODEL + "trgvocab.enzh.spm")
        const val POLICY = "engine/offline.js"
        private const val PROFILE_POLICY = "5ab6d506c9dff1107d4a2d42d27b5ef3b9803cc91f815757a2b859f4ae5b7a4a"
        private const val PROFILES = "dictionaries/profiles.tsv"
        private val profileName = Regex("[a-z0-9_]{1,64}")
        private val profileFiles = (0 until 48).map { "dictionaries/scope-${it.toString(16).padStart(2, '0')}.tsv" }.toSet() + PROFILES
        private val POLICY_DIGESTS = setOf(
            PROFILE_POLICY,
            "c2f5ef6a21a2b53760b05b1b96a604bf111a7e0a651d03f10da3d328a96a36bc",
            "bb08c43db9990e7976f3ec46ea25aa111be4eca8d0869e4bc6edcc9970c20a1f",
        )
        private val extension = setOf(POLICY, "dictionaries/mod-translation-zh.tsv", "dictionaries/workshop-translation-zh.tsv")
        val allowed = required + extension + profileFiles
        internal fun validateRuleTableText(content: String) {
            val keys = mutableSetOf<String>()
            val lines = content.lineSequence().map { it.removeSuffix("\r") }.toList()
            val rows = if (lines.lastOrNull().isNullOrEmpty()) lines.dropLast(1) else lines
            rows.forEach { line ->
                val fields = line.split('\t')
                require(fields.size == 2 && fields.all { it.isNotBlank() && it.length <= 512 })
                require(keys.size < 8192 && keys.add(fields[0]))
            }
            require(keys.isNotEmpty())
        }

        fun readTerms(directory: File): Map<String, String> = File(directory, "dictionaries/terms.tsv").useLines { lines ->
            buildMap {
                lines.forEach { row ->
                    val fields = row.split('\t')
                    require(size < 65536 && fields.size == 2 && fields.all { it.isNotBlank() && it.length <= 512 })
                    require(put(fields[0], fields[1]) == null)
                }
            }
        }

        private val enginePins = mapOf(
            "engine/translator-worker.js" to "90257af9ee0758983501bdce77ca7ec168cd7360d4689298c20a81b0251d6b62",
            "engine/bergamot-translator-worker.js" to "748b2418418a2ffc6e70721aeb10098d8e6fb589ea156b91f4ae8bc3490d8f7a",
            "engine/bergamot-translator-worker.wasm" to "95a2b58dd6773bf1b3f345d71f9149928b9f75f4ec9c9064c0b3e42c298671b2",
            MODEL + "model.enzh.intgemm.alphas.bin" to "4e5accc141373565ddc8fa1565bceaa8d0c3482a82cab8131c719ebcc6c2157c",
            MODEL + "srcvocab.enzh.spm" to "bd9b65504acc6d9726dd281f7defc2adb7c2c22d0688fe2f84697de25197c8c5",
            MODEL + "trgvocab.enzh.spm" to "aded6993c36e440284d11cec3f6b8aef9c0e43188a772d80be342a713adf223d",
            MODEL + "lex.50.50.enzh.s2t.bin" to "4a5e5827788060f1d718a8132b69440929387514a045796e9b77f935db68c055",
        )
    }
}
