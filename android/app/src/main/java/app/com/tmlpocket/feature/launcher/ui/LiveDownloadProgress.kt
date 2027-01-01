package app.com.tmlpocket.feature.launcher.ui

import java.io.ByteArrayOutputStream

internal data class LiveDownloadUpdate(
    val kind: Int,
    val id: Long = 0L,
    val key: String = "",
    val progress: Int,
    val label: String = "",
    val message: String = "",
)

/** Compact little-endian batch consumed by `nativeSetDownloadProgress` on the render thread. */
internal object LiveDownloadProgressPacket {
    const val KIND_DOWNLOAD_TASK = 0
    const val KIND_CATALOG_RELEASE = 1
    const val KIND_WORKSHOP_ITEM = 2

    fun encode(updates: List<LiveDownloadUpdate>): ByteArray {
        val out = ByteArrayOutputStream(256)
        fun u32(value: Int) {
            out.write(value and 0xff)
            out.write((value ushr 8) and 0xff)
            out.write((value ushr 16) and 0xff)
            out.write((value ushr 24) and 0xff)
        }
        fun str(value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            u32(bytes.size)
            out.write(bytes)
        }
        u32(updates.size)
        for (item in updates) {
            out.write(item.kind and 0xff)
            if (item.kind == KIND_DOWNLOAD_TASK) {
                for (shift in 0..56 step 8) out.write(((item.id ushr shift) and 0xffL).toInt())
            } else {
                str(item.key)
            }
            u32(item.progress)
            str(item.label)
            str(item.message)
        }
        return out.toByteArray()
    }

    fun build(
        tasks: List<StoreTask>,
        activeInstance: String,
        downloadingText: String,
        liveTask: (Long) -> org.json.JSONObject?,
    ): ByteArray {
        val updates = ArrayList<LiveDownloadUpdate>()
        for (task in tasks) {
            if (task.status != "running" || task.instance != activeInstance) continue
            val live = liveTask(task.id)
            val pct = live?.optInt("progress", -1)?.takeIf { it >= 0 } ?: task.savedProgress
            when (task.method) {
                "download" -> {
                    val id = task.args.optString("id")
                    if (id.isNotEmpty()) {
                        val label = if (pct >= 0) "${pct.coerceAtMost(100)}%" else downloadingText
                        updates.add(
                            LiveDownloadUpdate(
                                kind = KIND_CATALOG_RELEASE,
                                key = id,
                                progress = pct.coerceIn(-1, 100),
                                label = label,
                            ),
                        )
                    }
                }
                "workshop.download" -> {
                    val id = task.args.optString("id")
                    if (task.args.has("id") && id.isNotEmpty()) {
                        val label = if (pct >= 0) "$pct%" else downloadingText
                        updates.add(
                            LiveDownloadUpdate(
                                kind = KIND_WORKSHOP_ITEM,
                                key = id,
                                progress = pct.coerceIn(-1, 100),
                                label = label,
                            ),
                        )
                    }
                }
            }
        }
        for (task in tasks) {
            if (task.status != "running") continue
            val current = liveTask(task.id) ?: continue
            val pct = current.optInt("progress", -1).takeIf { it >= 0 } ?: task.savedProgress
            val msg = current.optString("message").takeIf { it.isNotBlank() } ?: task.message
            updates.add(
                LiveDownloadUpdate(
                    kind = KIND_DOWNLOAD_TASK,
                    id = task.id,
                    progress = pct.coerceIn(-1, 100),
                    message = msg,
                ),
            )
        }
        return encode(updates)
    }
}
