package app.com.tmlpocket.feature.launcher.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.com.tmlpocket.R
import app.com.tmlpocket.feature.installation.*
import java.io.File
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SaveManagerPage(ui: LauncherUi, kind: SaveKind) {
    val id = ui.state.optString("activeInstance")
    val instance = ui.state.optJSONArray("instances").objects().firstOrNull { it.optString("id") == id }
    val directory = instance?.optString("directory").orEmpty()
    if (directory.isBlank()) {
        Text(ui.t("无法读取当前实例。"), color = MaterialTheme.colorScheme.error)
        return
    }
    key(kind, id, directory) {
        InstanceSaveList(ui, kind, File(directory), instance?.optString("name").orEmpty(), instance?.libraryString("versionId")?.ifBlank { null })
    }
}

private data class SaveListing(val entries: List<SaveEntry>, val content: File?, val cache: File?)

@Composable
private fun InstanceSaveList(ui: LauncherUi, kind: SaveKind, userData: File, instanceName: String, versionId: String?) {
    val context = LocalContext.current.applicationContext
    val storage = remember(context) { GameStorage(context) }
    val repository = remember(context) { SaveRepository(context, storage) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val player = kind == SaveKind.PLAYER
    var revision by remember { mutableIntStateOf(0) }
    var listing by remember { mutableStateOf<SaveListing?>(null) }
    var loadError by remember { mutableStateOf("") }
    var feedback by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var confirmation by remember { mutableStateOf(emptyList<SaveEntry>()) }
    var operation by remember { mutableStateOf("") }
    var pickerTarget by rememberSaveable { mutableStateOf<String?>(null) }
    val instanceChanged = "当前实例已更改，请重新选择存档。"

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) revision++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(revision, versionId, operation) {
        if (operation.isNotEmpty()) return@LaunchedEffect
        listing = null
        loadError = ""
        selected = emptySet()
        confirmation = emptyList()
        try {
            listing = withContext(Dispatchers.IO) {
                check(storage.userData() == userData) { instanceChanged }
                val entries = repository.list(kind)
                val folder = File(userData.canonicalFile, kind.folder)
                check(entries.all { it.file.parentFile == folder }) { instanceChanged }
                val content = GamePackageInstaller(storage.packageRoot).installation(versionId)?.contentRoot
                check(storage.userData() == userData) { instanceChanged }
                SaveListing(entries, content, SavePreviewReader.textureCache(content, context.noBackupFilesDir))
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (failure: Exception) { loadError = failure.localizedMessage ?: ui.t("操作失败，请刷新后重试。") }
    }

    fun mutate(label: String, action: () -> Int) {
        if (operation.isNotEmpty()) return
        if (ui.state.optBoolean("busy") || ui.state.optBoolean("gameRunning")) {
            feedback = ui.t("请等待当前任务或游戏结束后重试。")
            return
        }
        operation = label
        feedback = ""
        scope.launch {
            try {
                val count = withContext(Dispatchers.IO) { action() }
                val result = if (label == "正在导入…") "已导入存档数" else "已删除存档数"
                feedback = "${ui.t(result)} · $count"
            } catch (cancel: CancellationException) { throw cancel }
            catch (failure: Exception) { feedback = ui.t(failure.localizedMessage ?: "操作失败，请刷新后重试。") }
            finally {
                operation = ""
                revision++
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val target = pickerTarget
        pickerTarget = null
        if (uris.isNotEmpty() && target == userData.absolutePath) {
            mutate("正在导入…") { repository.importFiles(kind, uris, File(target)) }
        }
    }
    val idle = operation.isEmpty() && pickerTarget == null
    val editable = idle && listing != null && !ui.state.optBoolean("busy") && !ui.state.optBoolean("gameRunning")
    val entries = listing?.entries.orEmpty()
    LibraryList {
        item {
            LibraryCard("${ui.t("当前实例")} · ${if (instanceName == "默认实例") ui.t(instanceName) else instanceName}",
                if (player) ".plr · .tplr" else ".wld · .twld") {
                LibraryActions {
                    IconButton(enabled = editable, onClick = {
                        if (pickerTarget == null && operation.isEmpty()) {
                            pickerTarget = userData.absolutePath
                            try { picker.launch(arrayOf("*/*")) }
                            catch (failure: Exception) {
                                pickerTarget = null
                                feedback = ui.t(failure.localizedMessage ?: "操作失败，请刷新后重试。")
                            }
                        }
                    }) { Icon(painterResource(R.drawable.launcher_plus), ui.t("导入")) }
                    IconButton(enabled = editable && selected.isNotEmpty(), onClick = {
                        confirmation = entries.filter { it.fileName in selected }
                    }) { Icon(painterResource(R.drawable.launcher_trash), "${ui.t("删除")} (${selected.size})") }
                    LibraryButton(ui.t("刷新"), idle) { revision++ }
                    if (entries.isNotEmpty()) {
                        val all = selected.size == entries.size
                        LibraryButton(ui.t(if (all) "取消全选" else "全选当前列表"), editable) {
                            selected = if (all) emptySet() else entries.mapTo(mutableSetOf()) { it.fileName }
                        }
                    }
                }
                when {
                    operation.isNotEmpty() -> CatalogLoading(ui.t(operation))
                    pickerTarget != null -> Text(ui.t("选择文件"))
                    loadError.isNotBlank() -> Text(ui.t(loadError), color = MaterialTheme.colorScheme.error)
                    listing == null -> CatalogLoading(ui.t("正在读取存档…"))
                    entries.isEmpty() -> Text(ui.t(if (player) "当前实例没有角色存档。" else "当前实例没有世界存档。"))
                    else -> Text("${ui.t(if (player) "角色" else "世界")} · ${entries.size}")
                }
                if (feedback.isNotEmpty()) Text(feedback)
            }
        }
        items(entries, key = { it.fileName }) { entry ->
            SaveRow(ui, entry, listing?.content, listing?.cache, revision, entry.fileName in selected, editable) { checked ->
                selected = if (checked) selected + entry.fileName else selected - entry.fileName
            }
        }
    }
    if (confirmation.isNotEmpty()) {
        LauncherAlertDialog(onDismissRequest = { confirmation = emptyList() },
            title = { Text("${ui.t("确认删除")} (${confirmation.size})") },
            text = { Text(ui.t("将永久删除以下存档及其关联文件。") + "\n\n" + confirmation.joinToString("\n") { it.fileName }) },
            dismissButton = { TextButton(onClick = { confirmation = emptyList() }) { Text(ui.t("取消")) } },
            confirmButton = { Button(enabled = editable, onClick = {
                val targets = confirmation
                confirmation = emptyList()
                if (targets.isNotEmpty()) mutate("正在删除…") {
                    repository.deleteConfirmed(targets)
                    targets.size
                }
            }) { Text(ui.t("删除")) } })
    }
}

@Composable
private fun SaveRow(ui: LauncherUi, entry: SaveEntry, content: File?, cache: File?, revision: Int, checked: Boolean, enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit) {
    var preview by remember(entry.file, entry.modified, entry.size, content, revision) { mutableStateOf<SavePreview?>(null) }
    LaunchedEffect(entry.file, entry.modified, entry.size, content, revision) {
        try { preview = withContext(Dispatchers.IO) { SavePreviewReader.read(entry.file, content, cache) } }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { /* Keep the file name and type-specific icon for unreadable previews. */ }
    }
    val name = preview?.name?.takeIf { it.isNotBlank() } ?: entry.name
    val bitmap = preview?.icon
    val player = entry.kind == SaveKind.PLAYER
    val detail = remember(entry.fileName, entry.size, entry.modified) {
        "${entry.fileName} · ${librarySize(entry.size)} · ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(entry.modified))}"
    }
    Box(Modifier.toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onCheckedChange)) {
        LibraryCard(name, detail, icon = {
            if (bitmap == null) {
                Icon(painterResource(if (player) R.drawable.launcher_user else R.drawable.launcher_wallpaper),
                    ui.t(if (player) "默认角色图标" else "默认世界图标"), Modifier.size(40.dp))
            } else {
                Image(bitmap.asImageBitmap(), ui.t(if (player) "角色预览" else "世界预览"), Modifier.size(40.dp))
            }
        }, headerAction = {
            Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
        })
    }
}
