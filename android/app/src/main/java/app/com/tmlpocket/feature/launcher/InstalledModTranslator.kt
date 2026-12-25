package app.com.tmlpocket.feature.launcher

import android.content.Context
import app.com.tmlpocket.feature.files.FileBrowserAccess
import app.com.tmlpocket.feature.installation.domain.TranslationExtensionStore
import app.com.tmlpocket.feature.mods.ModTextTranslation
import app.com.tmlpocket.feature.mods.TranslationScope
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class TranslationState(
    val installed: Boolean = false, val enabled: Boolean = false, val revision: Long = 0,
    val workshopTitles: Map<String, String> = emptyMap(),
) {
    fun activeFor(language: String) = installed && enabled && language == "zh"
}

internal class InstalledModTranslator private constructor(private val context: Context) {
    val state = MutableStateFlow(TranslationState())
    private val gate = Mutex()
    private val cleanup = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = TranslationExtensionStore(File(context.filesDir, "mod-translation"))
    private val database by lazy { TranslationDatabase(context) }
    val foreground = MutableStateFlow(false)
    @Volatile private var worker: ModTranslationWorker? = null
    private var pipeline: ModTextTranslation? = null
    private var resumed = false
    private var playing = false

    fun setForeground(value: Boolean) {
        resumed = value
        updateActivity()
    }

    fun setPlaying(value: Boolean) {
        playing = value
        updateActivity()
    }

    private fun updateActivity() {
        val active = resumed && !playing
        if (active == foreground.value) return
        foreground.value = active
        if (!active) {
            worker?.close()
            cleanup.launch {
                gate.withLock {
                    if (!foreground.value && pipeline != null) {
                        pipeline = null
                        worker = null
                        database.close()
                    }
                }
            }
        }
    }

    suspend fun initialize() = gate.withLock {
        if (state.value.revision == 0L) withContext(Dispatchers.IO) {
            store.recover()
            publish()
        }
    }

    suspend fun install(files: JSONArray) = update {
        val job = currentCoroutineContext()
        val archive = FileBrowserAccess(context).repository().selection("translation", files).single()
        archive.inputStream().use { stream -> store.install(stream) { job.ensureActive() } }
    }
    suspend fun remove() = update {
        store.remove()
        database.clearAutomatic()
    }
    suspend fun enable(value: Boolean) = update { store.enable(value) }
    suspend fun clear() = update { database.clearAutomatic() }
    suspend fun correct(source: String, target: String) = update { database.correct(source.trim(), target.trim()) }
    suspend fun correctWorkshop(workshopId: String, scene: String, source: String, target: String) = update {
        database.correct(source, target.trim(), TranslationScope(scene, workshopId = workshopId))
    }
    suspend fun export(): String = gate.withLock {
        withContext(Dispatchers.IO) {
            database.corrections().joinToString("\n") { (en, zh, owner, scene) ->
                val row = JSONObject().put("source", en).put("target", zh).put("origin", "user")
                if (owner.isNotEmpty()) row.put("workshopId", owner.removePrefix("workshop:")).put("scene", scene)
                row.toString()
            }
        }
    }

    private suspend fun update(operation: suspend () -> Unit) = gate.withLock {
        try {
            withContext(Dispatchers.IO) { operation() }
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                worker?.close()
                worker = null
                pipeline = null
                withContext(Dispatchers.IO) { publish() }
            }
        }
    }

    private fun publish() {
        val enabled = store.enabled
        state.value = TranslationState(store.installed.isDirectory, enabled, state.value.revision + 1,
            if (enabled) database.workshopTitles() else emptyMap())
    }

    suspend fun translate(
        revision: Long, texts: List<String>, scope: TranslationScope, preview: (Map<String, String>) -> Unit,
    ): Map<String, String> = gate.withLock {
        if (!foreground.value || !state.value.enabled || state.value.revision != revision) return@withLock emptyMap()
        withContext(Dispatchers.IO) {
            val active = pipeline ?: newPipeline().also { pipeline = it }
            texts.zip(active.translate(texts, scope) { immediate ->
                withContext(Dispatchers.Main.immediate) {
                    if (foreground.value && state.value.revision == revision) preview(immediate)
                }
            }).toMap()
        }
    }

    private fun newPipeline(): ModTextTranslation {
        val metadata = JSONObject(File(store.installed, "manifest.json").readText())
        val packaged = metadata.getInt("formatVersion") == 2
        val hashes = metadata.getJSONObject("sha256")
        val shared = hashes.keys().asSequence().filterNot { it.startsWith("dictionaries/scope-") ||
            it == "dictionaries/profiles.tsv" || it.startsWith("licenses/") }
        val stamp = shared.sorted().joinToString(":") { hashes.getString(it) }
        val index = File(store.installed, "dictionaries/profiles.tsv")
        val profiles = if (index.isFile) index.readLines().filter(String::isNotBlank).associate {
            it.substringBefore('\t') to it.substringAfter('\t')
        } else emptyMap()
        val revisions = buildMap {
            for ((key, owner) in profiles) {
                if (key.startsWith("bucket:")) continue
                val name = if (key.startsWith("id:")) "workshop:${key.substringAfter(':')}" else key.substringAfter(':')
                val bucket = profiles.getValue("bucket:$owner")
                put(name, owner + ":" + hashes.getString("dictionaries/scope-$bucket.tsv"))
            }
        }
        database.activate("offline-6:$stamp", revisions)
        val engine = ModTranslationWorker(context, store.installed, packaged) { foreground.value }
        worker = engine
        val legacy = if (packaged) emptyMap() else TranslationExtensionStore.readTerms(store.installed)
        return ModTextTranslation(legacy, database, engine)
    }

    companion object {
        @Volatile private var instance: InstalledModTranslator? = null
        fun get(context: Context): InstalledModTranslator = instance ?: synchronized(this) {
            instance ?: InstalledModTranslator(context.applicationContext).also { instance = it }
        }
    }
}
