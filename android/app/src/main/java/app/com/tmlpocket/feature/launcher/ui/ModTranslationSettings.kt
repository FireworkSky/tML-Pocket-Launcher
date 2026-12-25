package app.com.tmlpocket.feature.launcher.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.OutlinedTextField
import app.com.tmlpocket.feature.mods.TranslationScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import app.com.tmlpocket.feature.launcher.InstalledModTranslator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch

private enum class TranslationOverlay { Import, Delete, Edit, Clear }

/** Keep the service alive when the native settings page yields to a themed overlay. */
@Composable
internal fun TranslationPackageHost(ui: LauncherUi, cfg: RustSettingsState) {
    val service = InstalledModTranslator.get(LocalContext.current)
    val state by service.state.collectAsState()
    val scope = rememberCoroutineScope()
    var overlay by rememberSaveable { mutableStateOf<TranslationOverlay?>(null) }
    SideEffect {
        cfg.translationPackage = state
        cfg.overlayTranslation = overlay != null
    }
    fun runOperation(action: suspend () -> Unit) {
        if (cfg.translationBusy) return
        cfg.translationBusy = true
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ui.notify(ui.t("Translation package unavailable"))
            } finally {
                cfg.translationBusy = false
            }
        }
    }
    val context = LocalContext.current
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) runOperation {
            val content = service.export()
            withContext(Dispatchers.IO) {
                checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(content) }
            }
            ui.notify(ui.t("Corrections exported"))
        }
    }
    val playing = ui.launching || ui.state.optBoolean("gameRunning")
    SideEffect { service.setPlaying(playing) }
    LaunchedEffect(service) { runOperation { service.initialize() } }
    LaunchedEffect(cfg.translationAction) {
        val action = cfg.translationAction
        if (action.isEmpty()) return@LaunchedEffect
        cfg.translationAction = ""
        if (overlay != null || cfg.translationBusy) return@LaunchedEffect
        when (action) {
            "translation.import" -> overlay = TranslationOverlay.Import
            "translation.delete" -> if (state.installed) overlay = TranslationOverlay.Delete
            "translation.edit" -> if (state.installed) overlay = TranslationOverlay.Edit
            "translation.clear" -> if (state.installed) overlay = TranslationOverlay.Clear
            "translation.export" -> if (state.installed) runOperation {
                if (service.export().isEmpty()) ui.notify(ui.t("No saved corrections"))
                else export.launch("translations.jsonl")
            }
            "translation.on", "translation.off" -> if (state.installed) runOperation { service.enable(action == "translation.on") }
        }
    }
    val dismiss = { overlay = null }
    when (overlay) {
        TranslationOverlay.Import -> LibraryFilePicker(ui, "translation", dismiss) { files, _ ->
            check(!cfg.translationBusy) { "Processing…" }
            cfg.translationBusy = true
            try {
                service.install(files)
                ui.notify(ui.t("Translation package imported"))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // The picker translates this key and stays open for a different selection.
                throw IllegalStateException("Could not import the translation package. Check the ZIP file and try again.", failure)
            } finally {
                cfg.translationBusy = false
            }
        }
        TranslationOverlay.Edit -> {
            var source by rememberSaveable { mutableStateOf("") }
            var target by rememberSaveable { mutableStateOf("") }
            LauncherAlertDialog(
                onDismissRequest = dismiss,
                title = { Text(ui.t("Correct a translation")) },
                text = {
                    Column {
                        Text(ui.t("Exact text on all pages. Leave the translation blank to remove a correction."))
                        OutlinedTextField(source, { source = it.take(1024) }, label = { Text(ui.t("Original English")) })
                        OutlinedTextField(target, { target = it.take(2048) }, label = { Text(ui.t("Chinese translation")) })
                    }
                },
                confirmButton = {
                    Button(enabled = !cfg.translationBusy && source.isNotBlank(), onClick = {
                        runOperation {
                            try {
                                service.correct(source, target)
                                dismiss()
                            } catch (_: IllegalArgumentException) {
                                ui.notify(ui.t("Check the English text, numbers and formatting."))
                            }
                        }
                    }) { Text(ui.t(if (target.isBlank()) "Delete" else "Save")) }
                },
            )
        }
        TranslationOverlay.Clear -> LauncherAlertDialog(
            onDismissRequest = dismiss,
            title = { Text(ui.t("Clear cached translations? Your corrections will be kept.")) },
            confirmButton = {
                Button(onClick = { dismiss(); runOperation { service.clear() } }) { Text(ui.t("Delete")) }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text(ui.t("Cancel")) } },
        )
        TranslationOverlay.Delete -> LauncherAlertDialog(
            onDismissRequest = dismiss,
            title = { Text(ui.t("Remove installed translation package?")) },
            confirmButton = {
                Button(enabled = state.installed && !cfg.translationBusy, onClick = {
                    dismiss()
                    runOperation { service.remove() }
                }) { Text(ui.t("Delete")) }
            },
            dismissButton = { TextButton(onClick = dismiss) { Text(ui.t("Cancel")) } },
        )
        null -> Unit
    }
}

internal data class TranslationResult(
    val values: Map<String, String> = emptyMap(), val pending: Boolean = false,
    val titles: Map<String, String> = emptyMap(),
) {
    val hasTranslation get() = values.isNotEmpty() || titles.isNotEmpty()
    fun title(id: String, raw: String) = titles[id] ?: values[raw] ?: raw
    fun label(original: Boolean): String = when {
        pending -> "Translating…"
        !hasTranslation -> ""
        original -> "Show translation"
        else -> "Show original"
    }
    fun display(original: Boolean): Map<String, String> = if (original) emptyMap() else values
}

@Composable
internal fun rememberTranslationResult(
    ui: LauncherUi, texts: List<String>, context: TranslationScope = TranslationScope(),
): TranslationResult {
    if (ui.language != "zh" || texts.isEmpty() || ui.launching || ui.state.optBoolean("gameRunning")) return TranslationResult()
    val service = InstalledModTranslator.get(LocalContext.current)
    val state by service.state.collectAsState()
    val foreground by service.foreground.collectAsState()
    if (!foreground || !state.activeFor(ui.language)) return TranslationResult()
    val source = remember(texts) { texts.distinct().filter { s -> s.any { it in 'A'..'Z' || it in 'a'..'z' } } }
    if (source.isEmpty()) return TranslationResult()
    return key(state.revision, context, source) {
        val result by produceState(TranslationResult(pending = true)) {
            val ready = mutableMapOf<String, String>()
            try {
                val batches = source.chunked(24)
                batches.forEachIndexed { i, batch ->
                    val translated = service.translate(state.revision, batch, context) { immediate ->
                        ready.putAll(immediate)
                        value = TranslationResult(ready.toMap(), pending = true)
                    }
                    ready.putAll(translated.filter { (a, b) -> a != b })
                    value = TranslationResult(ready.toMap(), pending = i < batches.lastIndex)
                }
            } catch (_: TimeoutCancellationException) {
                value = value.copy(pending = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                value = value.copy(pending = false)
            }
        }
        result
    }
}

@Composable
internal fun rememberModTranslations(ui: LauncherUi, texts: List<String>): Map<String, String> =
    rememberTranslationResult(ui, texts).values
