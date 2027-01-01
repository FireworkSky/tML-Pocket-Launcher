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

    external fun writeUiTexturesNative(
        outputDir: String,
        requestsTsv: String,
        progressWidth: Int,
        progressHeight: Int,
        progressArgb: IntArray?,
    )

    external fun prepareTouchRecipesNative(sourceKey: String, recipeJson: ByteArray): String

    external fun touchRecipeNamesNative(sourceKey: String): Array<String>

    external fun touchRecipeSizeNative(sourceKey: String, name: String): FloatArray?

    external fun touchRecipeOpsNative(sourceKey: String, name: String): ByteArray?

    external fun touchGameDirMissingNative(sourceKey: String, rootDir: String): Array<String>

    external fun touchWriteRawNative(destination: String, width: Int, height: Int, pixels: java.nio.ByteBuffer)

    external fun encodePngNative(width: Int, height: Int, argb: IntArray): ByteArray

    external fun prepareWorkspaceNative(
        workspace: String,
        layoutTsv: ByteArray,
        inventoryJson: ByteArray,
        controlSpritesJson: ByteArray,
    ): String

    external fun textureCacheDirNative(reportPath: String, noBackupDir: String): String?

    external fun textureCacheReadyNative(directory: String): Boolean

    external fun peArtIndexNative(
        rootDir: String,
        extraRootDir: String,
        controlSpritesJson: ByteArray,
        aliasesJson: ByteArray,
        peExtrasJson: ByteArray,
    ): String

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
