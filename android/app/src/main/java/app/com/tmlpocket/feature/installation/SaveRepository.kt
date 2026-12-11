package app.com.tmlpocket.feature.installation

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File

/** All operations perform disk I/O. Keep launch and instance selection disabled during a mutation. */
internal class SaveRepository(context: Context, private val storage: GameStorage = GameStorage(context)) {
    private val app = context.applicationContext

    fun list(kind: SaveKind): List<SaveEntry> = SaveFiles(storage.userData()).list(kind)

    fun importFiles(kind: SaveKind, uris: List<Uri>, expectedUserData: File): Int {
        val data = storage.userData()
        check(data == expectedUserData) { "当前游戏实例已更改，请重新选择文件。" }
        require(uris.size in 1..1024) { "请选择 1–1024 个存档文件。" }
        val resolver = app.contentResolver
        val documents = uris.map { uri ->
            require(uri.scheme == "content") { "请选择系统文件选择器中的文档。" }
            val (name, size) = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                require(cursor.moveToFirst()) { "无法读取所选文档的信息。" }
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                val name = cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME))
                require(!name.isNullOrBlank()) { "文档缺少文件名。" }
                name to if (index < 0 || cursor.isNull(index)) null else cursor.getLong(index).takeIf { it >= 0 }
            } ?: error("无法读取所选文档的信息。")
            SaveDocument(name, size) { resolver.openInputStream(uri) ?: error("无法打开所选文档。") }
        }
        return mutate(data) { files, ready -> files.importFiles(kind, documents, ready) }
    }

    fun deleteConfirmed(entries: List<SaveEntry>) = mutate(storage.userData()) { files, ready ->
        files.deleteConfirmed(entries, ready)
    }

    private fun <T> mutate(data: File, action: (SaveFiles, () -> Unit) -> T): T {
        val ready = {
            val processes = app.getSystemService(ActivityManager::class.java)?.runningAppProcesses
            check(processes != null && processes.none {
                it.processName == "${app.packageName}:game" || it.processName == "${app.packageName}:server"
            }) { "请先关闭游戏和服务器，再修改存档。" }
            check(storage.userData() == data) { "当前游戏实例已更改，请刷新后重试。" }
        }
        ready()
        val backups = SaveBackupRepository(data, File(storage.root(), "backups/${storage.instances().activeId()}"))
        return backups.withSaveAccess { path -> runCatching { ready(); action(SaveFiles(path.toFile()), ready) } }.getOrThrow()
    }
}
