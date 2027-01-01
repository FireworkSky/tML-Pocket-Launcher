package app.com.tmlpocket.core.platform

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class NativeTmodMetadata(
    val name: String,
    val version: String,
    val loaderVersion: String,
    val title: String,
    val author: String,
    val description: String,
    val dependencies: List<String>,
    val optionalDependencies: List<String>,
    val side: Int,
    val size: Long,
)

internal data class NativeTmodIcon(
    val id: String,
    val mime: String,
    val bytes: ByteArray,
)

internal sealed interface NativeTmodIconResult {
    data class Found(val icon: NativeTmodIcon) : NativeTmodIconResult
    data object None : NativeTmodIconResult
}

/** JNI bridge to `tml-perf-core`'s TMOD reader. */
internal object NativeModArchive {
    val isLoaded: Boolean = runCatching {
        try {
            System.loadLibrary("main")
        } catch (error: UnsatisfiedLinkError) {
            if (error.message?.contains("dl_unwind_find_exidx") != true) throw error
            System.loadLibrary("tml_arm_unwind")
            System.loadLibrary("main")
        }
        true
    }.getOrDefault(false)

    private external fun nativeReadName(path: String): ByteArray?
    private external fun nativeReadMetadata(path: String, verifyHash: Boolean): ByteArray?
    private external fun nativeReadIcon(path: String, requested: String): ByteArray?

    fun readName(file: File): String? {
        if (!isLoaded) return null
        val data = nativeReadName(file.absolutePath) ?: return null
        val reader = Bytes(data)
        return when (val status = reader.byte()) {
            0 -> reader.string()
            1 -> throw IOException(reader.string())
            else -> throw IOException("Unexpected TMOD name response ($status).")
        }
    }

    fun readMetadata(file: File, verifyHash: Boolean): NativeTmodMetadata? {
        if (!isLoaded) return null
        val data = nativeReadMetadata(file.absolutePath, verifyHash) ?: return null
        val reader = Bytes(data)
        return when (val status = reader.byte()) {
            0 -> NativeTmodMetadata(
                name = reader.string(),
                version = reader.string(),
                loaderVersion = reader.string(),
                title = reader.string(),
                author = reader.string(),
                description = reader.string(),
                side = reader.byte(),
                size = reader.long(),
                dependencies = List(reader.int()) { reader.string() },
                optionalDependencies = List(reader.int()) { reader.string() },
            )
            1 -> throw IOException(reader.string())
            else -> throw IOException("Unexpected TMOD metadata response ($status).")
        }
    }

    fun readIcon(file: File, requested: Set<String>): NativeTmodIconResult? {
        if (!isLoaded || requested.isEmpty()) return null
        val data = nativeReadIcon(file.absolutePath, requested.joinToString("\n")) ?: return null
        val reader = Bytes(data)
        return when (val status = reader.byte()) {
            0 -> NativeTmodIconResult.Found(
                NativeTmodIcon(reader.string(), reader.string(), reader.bytes())
            )
            1 -> throw IOException(reader.string())
            2 -> NativeTmodIconResult.None
            else -> throw IOException("Unexpected TMOD icon response ($status).")
        }
    }

    private class Bytes(private val bytes: ByteArray) {
        private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        fun byte(): Int = buffer.get().toInt() and 0xff

        fun int(): Int {
            val value = buffer.int
            require(value in 0..1_000_000) { "Invalid TMOD response." }
            return value
        }

        fun long(): Long = buffer.long

        fun bytes(): ByteArray {
            val length = int()
            require(length <= buffer.remaining()) { "Invalid TMOD response." }
            val out = ByteArray(length)
            buffer.get(out)
            return out
        }

        fun string(): String = String(bytes(), Charsets.UTF_8)
    }
}
