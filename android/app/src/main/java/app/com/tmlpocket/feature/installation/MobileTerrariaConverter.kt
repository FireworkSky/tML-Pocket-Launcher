package app.com.tmlpocket.feature.installation

import app.com.tmlpocket.feature.installation.platform.MobileTerrariaPackage

/** Keep this class and method names aligned with mobile-terraria/jni.cpp and the R8 keep rules. */
internal object MobileTerrariaConverter {
    external fun convertNative(
        workspace: String,
        output: String,
        progress: MobileTerrariaPackage.Progress,
        mode: Int,
    ): String

    external fun loadSpriteNative(
        content: String?,
        cache: String?,
        name: String,
        maxWidth: Int,
        maxRows: Int,
        stripWorldFrame: Boolean,
        outSize: IntArray,
    ): IntArray?

    external fun decodeRawImageNative(
        path: String,
        maxWidth: Int,
        maxHeight: Int,
        maxPixels: Int,
        maxFileBytes: Int,
        stripWorldFrame: Boolean,
        outSize: IntArray,
    ): IntArray?

    external fun decodeImageNative(
        path: String?,
        bytes: ByteArray?,
        maxWidth: Int,
        maxHeight: Int,
        maxPixels: Int,
        maxBytes: Int,
        downsample: Boolean,
        outSize: IntArray,
    ): IntArray?

    external fun writeXnbRgbaNative(path: String, width: Int, height: Int, argb: IntArray)

    external fun verifyTextureIndexNative(workspace: String, index: String, pack: String)

    external fun extractZipEntryNative(
        archive: String,
        entry: String,
        destination: String,
        maxBytes: Long,
        current: Int,
        total: Int,
        progress: MobileTerrariaPackage.Progress,
    ): Int
}
