package app.com.tmlpocket.feature.launcher.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.*
import app.com.tmlpocket.core.localization.LauncherStrings
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.*

/** UI state lives on the main thread. Only the single worker owns the native model. */
internal object WorkshopTranslation {
    private lateinit var app: Context
    private val prefs get() = app.getSharedPreferences("workshop-translation", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { task -> Thread(task, "Workshop-translation") }.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var model: WorkshopModel? = null
    private var history: WorkshopHistory? = null // worker only; tied to activeDir
    private var dataReady by mutableStateOf(false)
    private var loadingData = false
    private fun loadData() {
        if (!auto || dataReady || loadingData || changingPack) return
        loadingData = true
        val dir = activeDir
        scope.launch {
            val lex = withContext(worker) {
                runCatching { WorkshopGlossary.load(dir) }.getOrElse {
                    Log.w("WorkshopTranslation", "Could not read optional glossary", it)
                    WorkshopGlossary()
                }
            }
            loadingData = false
            if (dir == activeDir && auto) {
                WorkshopGlossary.current = lex
                dataReady = true
                segments.evictAll()
                revision++
            } else loadData()
        }
    }
    private lateinit var activeDir: File
    private var target by mutableStateOf("zh")
    private val messages by lazy { LauncherStrings(app.resources) }
    private fun label(key: String) = messages.translate(target, key)
    private var running = false
    private var foreground = false
    @Volatile private var generation = 0L
    private data class Request(val lang: String, val source: String, val title: Boolean, val context: String)
    private val pending = linkedSetOf<Request>()
    private data class Segment(val source: String, val translate: Boolean)
    private val segments = LruCache<String, List<Segment>>(2048)
    private val summaries = LruCache<String, String>(512)
    // Keep model-free labels independent of the inference queue, even on large lists.
    private val labels = LruCache<String, String>(2048)
    private val cache = object : LruCache<Request, String>(4 * 1024 * 1024) {
        override fun sizeOf(key: Request, value: String) = 160 + 2 * (key.source.length + key.context.length + value.length)
    }
    private var auto by mutableStateOf(false)
    val enabled get() = auto
    private var installedPack by mutableStateOf<WorkshopPack?>(null)
    val ready get() = installedPack != null
    val variant get() = installedPack?.name.orEmpty()
    var importing by mutableStateOf(false)
        private set
    var deleting by mutableStateOf(false)
        private set
    val changingPack get() = importing || deleting
    private var statusKey by mutableStateOf("Not imported")
    private var progress by mutableIntStateOf(0)
    private var kept by mutableStateOf(false)
    val status: String get() = label(statusKey) + when {
        kept -> " · " + label("Previous pack kept")
        statusKey == "Importing pack" -> " · $progress%"
        else -> ""
    }
    var revision by mutableIntStateOf(0)
        private set
    private var original by mutableStateOf(false)
    private var busy by mutableStateOf(false)
    private var hasText by mutableStateOf(false)
    private var page = ""
    private val pump = Runnable { process() }
    private val release = Runnable { scope.launch(worker) { closeModel() } }
    private val refresh = Runnable { revision++ }

    fun followLanguage(language: String) {
        val next = when (val code = language.substringBefore('-').lowercase()) {
            "zh", "ru", "es", "pt" -> code
            else -> "en" // same fallback as LauncherStrings
        }
        if (next == target) return
        target = next
        segments.evictAll()
        clearPage()
    }

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        val slotB = prefs.getBoolean("hySlotB", false)
        activeDir = folder(slotB)
        installedPack = WorkshopPack.installed(activeDir)
        dataReady = ready && !File(activeDir, WorkshopGlossary.FILE).exists()
        auto = ready && prefs.getBoolean("hyAuto", false)
        if (ready) statusKey = "Imported"
        scope.launch(worker) {
            WorkshopPack.removeLegacy(app.noBackupFilesDir)
            folder(!slotB).deleteRecursively()
        }
        loadData()
    }
    private fun folder(b: Boolean) = File(app.noBackupFilesDir, if (b) "hy-mt-b" else "hy-mt-a")
    private fun closeModel() {
        runCatching { model?.close() }
        model = null
    }

    private fun showError() {
        android.widget.Toast.makeText(app, status, android.widget.Toast.LENGTH_LONG).show()
    }

    fun deletePack() {
        if (changingPack) return
        val pack = installedPack ?: return
        val dir = activeDir
        val wasEnabled = auto
        deleting = true
        auto = false
        kept = false
        statusKey = "Deleting…"
        clearPage()
        scope.launch {
            try {
                withContext(worker) {
                    closeModel()
                    // Only unlink the private copy, never the ZIP that the picker opened.
                    val file = pack.model(dir)
                    check(file.delete() || !file.exists())
                    history = null
                    dir.deleteRecursively() // private model slot, including glossary and both cache journals
                }
                WorkshopGlossary.current = WorkshopGlossary()
                dataReady = false
                installedPack = null
                cache.evictAll()
                labels.evictAll()
                segments.evictAll()
                prefs.edit().putBoolean("hyAuto", false).apply()
                statusKey = "Not imported"
            } catch (e: Exception) {
                Log.w("WorkshopTranslation", "Pack deletion failed", e)
                auto = wasEnabled
                statusKey = "Could not delete the pack. Try again."
                showError()
            } finally {
                deleting = false
                revision++
            }
        }
    }

    fun importPack(file: File) {
        if (changingPack) return
        importing = true
        kept = false
        statusKey = "Verifying pack…"
        clearPage()
        val old = activeDir
        val slotB = old == folder(false)
        val staging = folder(slotB)
        scope.launch {
            try {
                val imported = withContext(worker) {
                    closeModel()
                    staging.deleteRecursively()
                    val validated = WorkshopPack.copy(file, staging) { percent ->
                        main.post {
                            if (importing) {
                                progress = percent
                                statusKey = if (percent < 100) "Importing pack" else "Verifying pack…"
                            }
                        }
                    }
                    WorkshopModel(staging).use { probe ->
                        check(probe.infer("New weapons", "zh") { false }.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }) { "probe" }
                    }
                    val glossary = WorkshopGlossary.load(staging)
                    check(prefs.edit().putBoolean("hySlotB", slotB).putBoolean("hyAuto", auto).commit())
                    history = null
                    validated to glossary
                }
                activeDir = staging
                cache.evictAll()
                labels.evictAll()
                segments.evictAll()
                WorkshopGlossary.current = imported.second
                dataReady = true
                installedPack = imported.first
                statusKey = "Imported"
                scope.launch(worker) { old.deleteRecursively() }
            } catch (e: Throwable) {
                Log.w("WorkshopTranslation", "Import failed", e)
                scope.launch(worker) { staging.deleteRecursively() }
                kept = ready
                statusKey = when (if (e is LinkageError) "cpu" else e.message) {
                    "space" -> "Free up more space for the pack."
                    "cpu" -> "Offline translation is not supported on this device"
                    "size", "digest" -> "Select a valid translation pack ZIP file"
                    "model", "context", "probe" -> "Could not load pack. Free up memory and retry."
                    else -> "Import failed. Check file access and storage."
                }
                showError()
            } finally {
                importing = false
                revision++
            }
        }
    }

    fun setEnabled(value: Boolean) {
        if (changingPack || (value && !ready)) return
        auto = value
        prefs.edit().putBoolean("hyAuto", value).apply()
        kept = false
        if (ready) statusKey = "Imported"
        clearPage()
        if (!auto) release.run() else loadData()
    }
    fun setForeground(visible: Boolean) {
        foreground = visible
        clearPage()
        if (!visible) release.run()
    }
    fun enter(key: String) {
        if (page == key) return
        page = key
        clearPage()
    }
    private fun clearPage() {
        generation++
        pending.clear()
        busy = false
        original = false
        hasText = false
        revision++
        main.removeCallbacks(refresh)
    }
    val button: String get() = when {
        !auto || !hasText -> ""
        original -> label("Translation")
        busy -> label("Translating…")
        else -> label("Original")
    }
    val translating get() = busy && !original
    fun toggleOriginal() {
        if (!auto || translating) return
        original = !original
        revision++
    }

    fun text(originalText: String) = render(originalText, false, "")
    fun title(name: String, description: String = "") = render(name, true, description)
    fun listTitle(name: String, description: String): String {
        revision // the Rust list stays mounted underneath the Compose sheet
        return if (page.startsWith("detail:")) name else title(name, description)
    }
    fun description(text: String, topic: String) = render(text, false, topic)

    // Metadata is display-only. Never enqueue unknown tags or change the filter keys.
    fun tag(source: String): String {
        revision
        if (!auto || !dataReady || original || importing || !foreground || source.isBlank()) return source
        val key = source.removePrefix("#")
        val value = WorkshopGlossary.current.expandedLabel(key, target) ?: return source
        if (key != value) markText()
        return if (source.startsWith('#')) "#$value" else value
    }

    // Credits are display-only: never send unknown handles through sentence inference.
    fun credit(source: String): String {
        revision
        if (!auto || !dataReady || original || importing || !foreground || target != "zh" || source.isBlank()) return source
        val result = WorkshopCredits.localize(source)
        if (result != source) markText()
        return result
    }

    private fun markText() {
        if (!hasText && marked != generation) {
            val stamp = generation
            marked = stamp
            main.post { if (stamp == generation) { hasText = true; busy = pending.isNotEmpty() || running } }
        }
    }

    // Invoked inside Compose and read-only snapshotFlow; post snapshot writes instead of mutating inline.
    private fun render(originalText: String, title: Boolean, hint: String): String {
        revision
        if (!auto || !dataReady || original || importing || !foreground || originalText.isBlank()) return originalText
        val lang = target
        if (lang == "zh" && originalText.length <= 110 && !originalText.contains('\n')) {
            val bare = originalText.trim()
            val hit = labels.get(bare) ?: WorkshopGlossary.current.label(bare, lang).orEmpty().also { labels.put(bare, it) }
            if (hit.isNotEmpty()) {
                if (hit == bare) return originalText
                markText()
                return originalText.replaceFirst(bare, hit)
            }
        }
        val context = when {
            lang != "zh" || hint.isBlank() -> ""
            !title -> hint
            else -> hint.take(480).let { key ->
                summaries.get(key) ?: WorkshopTerms.summary(key).also { summaries.put(key, it) }
            }
        }
        val chunks = segments.get(originalText) ?: WorkshopWords.chunks(originalText).map {
            Segment(it, WorkshopWords.translatable(it, lang))
        }.also { segments.put(originalText, it) }
        if (chunks.none { it.translate }) return originalText
        markText()
        return chunks.joinToString("") { (part, translate) ->
            if (!translate) return@joinToString part
            val bare = part.trim()
            val request = Request(lang, bare, title, context)
            val translated = cache.get(request) ?: WorkshopGlossary.current.label(bare, lang)?.also { cache.put(request, it) }
            if (translated != null) return@joinToString part.replaceFirst(bare, translated)
            if (pending.size < 2048 && pending.add(request) && pending.size == 1 && !running) main.post(pump)
            part
        }
    }
    private var marked = -1L
    private fun process() {
        if (running || pending.isEmpty() || !foreground || !auto || importing) return
        running = true
        busy = true
        val stamp = generation
        val dir = activeDir
        val lang = target
        main.removeCallbacks(release)
        scope.launch {
            try {
                while (stamp == generation && pending.isNotEmpty()) {
                    val request = pending.firstOrNull { it.title } ?: pending.first()
                    val result = withContext(worker) {
                        if (stamp != generation) throw CancellationException()
                        val journal = history ?: WorkshopHistory(dir).also { history = it }
                        val key = WorkshopHistory.key(lang, request.title, request.context, request.source)
                        val translated = journal.get(key) ?: WorkshopWords.translate(request.source, lang, request.title, request.context) { phrase ->
                            if (stamp != generation) throw CancellationException()
                            val engine = model ?: WorkshopModel(dir).also { model = it }
                            engine.infer(phrase, lang, request.title, request.context) { stamp != generation }
                        }.also { value ->
                            if (stamp == generation && value != request.source) journal.put(key, value)
                        }
                        WorkshopGlossary.current.correct(lang, request.source, translated)
                    }
                    if (stamp != generation) break
                    cache.put(request, result)
                    pending.remove(request)
                    if (!main.hasCallbacksCompat()) main.postDelayed(refresh, 110)
                }
            } catch (_: CancellationException) {
                // A new page or language has its own queue and ignores stale results.
            } catch (e: Throwable) {
                Log.w("WorkshopTranslation", "Offline translation failed", e)
                if (stamp == generation) {
                    setEnabled(false)
                    statusKey = "Translation failed. Original restored."
                    android.widget.Toast.makeText(app, status, android.widget.Toast.LENGTH_LONG).show()
                }
            } finally {
                running = false
                busy = pending.isNotEmpty()
                main.removeCallbacks(refresh)
                revision++
                if (busy) main.post(pump) else main.postDelayed(release, 45_000)
            }
        }
    }
    private fun Handler.hasCallbacksCompat(): Boolean = android.os.Build.VERSION.SDK_INT >= 29 && hasCallbacks(refresh)
}
