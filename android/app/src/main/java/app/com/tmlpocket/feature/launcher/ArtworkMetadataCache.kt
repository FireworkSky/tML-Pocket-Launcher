package app.com.tmlpocket.feature.launcher

import java.io.File

/** Caches file-derived metadata until the primary or companion file stamp changes. */
internal class ArtworkMetadataCache<T : Any> {
    private data class Stamp(val exists: Boolean, val modified: Long, val length: Long)

    private class Entry<T>(val file: Stamp, val spec: Stamp?, val value: T)

    private val entries = HashMap<Boolean, Entry<T>>()

    private fun stamp(file: File?): Stamp {
        if (file == null || !file.isFile) return Stamp(false, 0L, 0L)
        return Stamp(true, file.lastModified(), file.length())
    }

    fun getOrLoad(background: Boolean, file: File, specFile: File? = null, load: () -> T): T {
        val fileStamp = stamp(file)
        val specStamp = specFile?.let(::stamp)
        synchronized(this) {
            entries[background]?.takeIf { it.file == fileStamp && it.spec == specStamp }?.let {
                return it.value
            }
        }
        val loaded = load()
        synchronized(this) {
            entries[background] = Entry(fileStamp, specStamp, loaded)
        }
        return loaded
    }

    fun put(background: Boolean, file: File, specFile: File? = null, value: T) {
        val entry = Entry(stamp(file), specFile?.let(::stamp), value)
        synchronized(this) {
            entries[background] = entry
        }
    }

    fun invalidate(background: Boolean? = null) {
        synchronized(this) {
            if (background == null) entries.clear() else entries.remove(background)
        }
    }
}
