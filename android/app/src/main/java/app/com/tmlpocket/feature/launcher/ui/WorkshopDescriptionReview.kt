package app.com.tmlpocket.feature.launcher.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.com.tmlpocket.feature.launcher.InstalledModTranslator
import app.com.tmlpocket.feature.mods.TranslationScope
import app.com.tmlpocket.feature.mods.WorkshopReview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class DetailTranslationControls(
    val showCorrection: Boolean = false, val viewLabel: String = "", val canToggle: Boolean = false,
)

internal fun detailTranslationControls(
    enabled: Boolean, workshop: Boolean, overview: Boolean, original: Boolean,
    title: TranslationResult, body: TranslationResult, config: TranslationResult,
): DetailTranslationControls {
    if (!enabled) return DetailTranslationControls()
    val correct = workshop && overview
    val pending = title.pending || body.pending || config.pending
    val available = title.hasTranslation || body.hasTranslation || config.hasTranslation
    val label = when {
        pending -> "Translating…"
        !available && !correct -> ""
        original -> "Show translation"
        else -> "Show original"
    }
    return DetailTranslationControls(correct, label, available && !pending)
}

private data class ReviewSelection(val source: String, val isTitle: Boolean = false)

/** Only description passages are segmented; an item name is always edited as a whole. */
@Composable
internal fun WorkshopTranslationEditor(
    ui: LauncherUi,
    scope: TranslationScope,
    title: String,
    translatedTitle: String,
    description: String,
    onClose: () -> Unit,
    onSaved: () -> Unit,
) {
    val passages by produceState<List<String>?>(null, description) {
        value = withContext(Dispatchers.Default) { WorkshopReview.segments(description).distinct() }
    }
    val list = rememberLazyListState()
    var selection by remember { mutableStateOf<ReviewSelection?>(null) }
    val saving = remember { mutableStateOf(false) }
    fun back() {
        if (saving.value) return
        if (selection == null) onClose() else selection = null
    }
    LauncherPopup(onDismissRequest = ::back) {
        val source = selection
        if (source == null) {
            Column(Modifier.fillMaxWidth().padding(14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(ui.t("Correct a translation"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = onClose) { Text(ui.t("Cancel")) }
                }
                val rows = passages.orEmpty()
                LazyColumn(Modifier.weight(1f, fill = false), state = list) {
                    item {
                        Column(Modifier.fillMaxWidth().clickable { selection = ReviewSelection(title, isTitle = true) }
                            .padding(vertical = 10.dp)) {
                            Text(ui.t("Mod name"), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                            Text(title, fontSize = 13.sp)
                            if (translatedTitle != title) Text(translatedTitle, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                        }
                        HorizontalDivider()
                        Text(ui.t("Mod description"), Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelLarge)
                        when {
                            passages == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                            rows.isEmpty() -> Text(ui.t("No editable passages"), fontSize = 12.sp)
                            else -> Text(ui.t("Select an original passage"), fontSize = 12.sp)
                        }
                    }
                    items(rows.size) { index ->
                        Text(
                            rows[index],
                            Modifier.fillMaxWidth().clickable { selection = ReviewSelection(rows[index]) }.padding(vertical = 12.dp),
                            fontSize = 13.sp, lineHeight = 18.sp,
                        )
                        HorizontalDivider()
                    }
                }
            }
        } else {
            key(source) {
                PassageEditor(ui, scope, source, translatedTitle, saving, ::back, onSaved)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PassageEditor(
    ui: LauncherUi,
    scope: TranslationScope,
    selection: ReviewSelection,
    translatedTitle: String,
    savingState: MutableState<Boolean>,
    back: () -> Unit,
    onSaved: () -> Unit,
) {
    var saving by savingState
    val service = InstalledModTranslator.get(LocalContext.current)
    val jobs = rememberCoroutineScope()
    val (source, isTitle) = selection
    val preview = if (isTitle) null else rememberTranslationResult(ui, listOf(source), scope)
    // A late preview must never overwrite typing, including a deliberately cleared field.
    var draft by remember { mutableStateOf<String?>(null) }
    val target = draft ?: if (isTitle) translatedTitle else preview?.values?.get(source).orEmpty()
    var error by remember { mutableStateOf("") }
    var resetting by remember { mutableStateOf(false) }
    fun submit(value: String) {
        if (saving) return
        saving = true
        error = ""
        jobs.launch {
            try {
                service.correctWorkshop(scope.workshopId, if (isTitle) "title" else scope.scene, source, value)
                onSaved()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IllegalArgumentException) {
                error = ui.t("Check the English text, numbers and formatting.")
            } catch (_: Exception) {
                error = ui.t("Could not update this correction. Try again.")
            } finally {
                saving = false
            }
        }
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(8.dp)) {
        Text(ui.t(if (isTitle) "Mod name" else "Original English"), style = MaterialTheme.typography.labelLarge)
        SelectionContainer { Text(source, style = MaterialTheme.typography.bodyMedium) }
        Text(ui.t(if (isTitle) "Only the translated name of this Workshop item will change. Keep all numbers."
            else "Applies only to matching text in this Workshop overview. Keep all numbers and symbols."),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(
            value = target,
            onValueChange = { draft = it; error = "" },
            enabled = !saving,
            label = { Text(ui.t("Chinese translation")) },
            placeholder = { if (preview?.pending == true) Text(ui.t("Translating…")) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = isTitle,
            maxLines = if (isTitle) 1 else 5,
        )
        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)) {
            TextButton(enabled = !saving, onClick = { resetting = true }) { Text(ui.t("Reset correction")) }
            TextButton(enabled = !saving, onClick = back) { Text(ui.t("Cancel")) }
            Button(enabled = !saving && target.isNotBlank(), onClick = { submit(target.trim()) }) { Text(ui.t("Save")) }
        }
    }
    if (resetting) {
        LauncherAlertDialog(
            onDismissRequest = { resetting = false },
            title = { Text(ui.t(if (isTitle) "Remove the name correction?" else "Remove this passage's correction?")) },
            dismissButton = { TextButton(onClick = { resetting = false }) { Text(ui.t("Cancel")) } },
            confirmButton = {
                Button(enabled = !saving, onClick = { resetting = false; submit("") }) { Text(ui.t("Reset correction")) }
            },
        )
    }
}
