package app.com.tmlpocket.core.platform

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal data class PackageTreeEntry(val path: String, val directory: Boolean, val size: Long)

internal sealed interface PackageTreeResult {
    data class Ok(val entries: List<PackageTreeEntry>) : PackageTreeResult
    data class Failure(val message: String) : PackageTreeResult
}

/** JNI bridge to `tml-perf-core` launch verification helpers. */
internal object NativeLaunchVerify {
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

    private external fun nativeSha256File(path: String): String?
    private external fun nativeSha256Bytes(data: ByteArray): String?
    private external fun nativeVerifyManifest(
        root: String,
        manifest: String,
        cryptoRelative: String?,
        packagedDigest: String?,
        requirePatchedCrypto: Boolean,
    ): String?
    private external fun nativeScanTree(root: String): ByteArray?

    fun sha256File(file: File): String? {
        if (!isLoaded) return null
        return runCatching { nativeSha256File(file.absolutePath) }.getOrNull()
    }

    fun sha256Bytes(data: ByteArray): String? {
        if (!isLoaded) return null
        return runCatching { nativeSha256Bytes(data) }.getOrNull()
    }

    fun verifyManifest(
        root: File,
        manifest: String,
        cryptoRelative: String? = null,
        packagedDigest: String? = null,
        requirePatchedCrypto: Boolean = false,
    ): String? {
        if (!isLoaded) return null
        return runCatching {
            nativeVerifyManifest(
                root.absolutePath,
                manifest,
                cryptoRelative,
                packagedDigest,
                requirePatchedCrypto,
            )
        }.getOrNull()
    }

    fun scanTree(root: File): PackageTreeResult? {
        if (!isLoaded) return null
        return runCatching {
            val bytes = nativeScanTree(root.absolutePath) ?: return@runCatching null
            if (bytes.size < 5) return@runCatching null
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val status = buffer.get().toInt() and 0xff
            val first = buffer.int
            if (status != 0) {
                if (first < 0 || first > buffer.remaining()) return@runCatching null
                val message = ByteArray(first)
                buffer.get(message)
                return@runCatching PackageTreeResult.Failure(String(message, Charsets.UTF_8))
            }
            val count = first
            if (count < 0) return@runCatching null
            val entries = ArrayList<PackageTreeEntry>(minOf(count, 4096))
            repeat(count) {
                if (buffer.remaining() < 13) return@runCatching null
                val kind = buffer.get().toInt() and 0xff
                val size = buffer.long
                val pathLength = buffer.int
                if (pathLength < 0 || pathLength > buffer.remaining()) return@runCatching null
                val pathBytes = ByteArray(pathLength)
                buffer.get(pathBytes)
                entries += PackageTreeEntry(String(pathBytes, Charsets.UTF_8), kind == 1, size)
            }
            PackageTreeResult.Ok(entries)
        }.getOrNull()
    }
}
