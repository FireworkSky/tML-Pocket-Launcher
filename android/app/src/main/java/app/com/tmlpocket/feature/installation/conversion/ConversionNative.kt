package app.com.tmlpocket.feature.installation.conversion

import app.com.tmlpocket.core.platform.loadNativeLibrary
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.convertNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.decodeImageNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.decodeRawImageNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.encodePngNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.extractZipEntryNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.loadSpriteNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.peArtIndexNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.prepareTouchRecipesNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.prepareWorkspaceNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.textureCacheDirNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.textureCacheReadyNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.touchGameDirMissingNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.touchRecipeNamesNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.touchRecipeOpsNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.touchRecipeSizeNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.touchWriteRawNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.verifyTextureIndexNative
import app.com.tmlpocket.feature.installation.MobileTerrariaConverter.writeUiTexturesNative
import app.com.tmlpocket.feature.installation.platform.MobileTerrariaPackage
import java.io.File
import java.nio.ByteBuffer
import org.json.JSONArray
import org.json.JSONObject

/** Lazy loader and typed wrappers around the PE conversion JNI entry points. */
internal object ConversionNative {
    const val ZIP_NOT_FOUND = 0
    const val ZIP_EXTRACTED = 1
    const val ZIP_CANCELLED = 2

    class Pixels(val width: Int, val height: Int, val argb: IntArray)

    @Volatile private var loaded = false

    @Synchronized
    private fun ensureLoaded() {
        if (!loaded) {
            loadNativeLibrary("terraria_converter")
            loaded = true
        }
    }

    fun convert(
        workspace: String,
        output: String,
        progress: MobileTerrariaPackage.Progress,
        mode: Int,
    ): String {
        ensureLoaded()
        return convertNative(workspace, output, progress, mode)
    }

    fun loadSprite(
        content: File?,
        cache: File?,
        name: String,
        maxWidth: Int,
        maxRows: Int,
        stripWorldFrame: Boolean,
    ): Pixels? {
        ensureLoaded()
        val size = IntArray(2)
        val pixels = loadSpriteNative(
            content?.absolutePath, cache?.absolutePath, name, maxWidth, maxRows, stripWorldFrame, size,
        ) ?: return null
        return pixels(size, pixels)
    }

    fun decodeRawImage(
        file: File,
        maxWidth: Int,
        maxHeight: Int,
        maxPixels: Int,
        maxFileBytes: Int,
        stripWorldFrame: Boolean = false,
    ): Pixels? {
        ensureLoaded()
        val size = IntArray(2)
        val pixels = decodeRawImageNative(
            file.absolutePath, maxWidth, maxHeight, maxPixels, maxFileBytes, stripWorldFrame, size,
        ) ?: return null
        return pixels(size, pixels)
    }

    /** Decode PNG/WebP/JPEG via Android's native AImageDecoder without allocating a Bitmap; null means caller fallback. */
    fun decodeImage(
        file: File? = null,
        bytes: ByteArray? = null,
        maxWidth: Int,
        maxHeight: Int,
        maxPixels: Int,
        maxBytes: Int,
        downsample: Boolean,
    ): Pixels? {
        if ((file == null && bytes == null) || (file != null && bytes != null)) return null
        ensureLoaded()
        val size = IntArray(2)
        val pixels = runCatching {
            decodeImageNative(
                file?.absolutePath, bytes, maxWidth, maxHeight, maxPixels, maxBytes, downsample, size,
            )
        }.getOrNull() ?: return null
        return pixels(size, pixels)
    }

    class WorkspaceSummary(
        val controlSprites: List<String>,
        val tmlTextures: List<String>,
        val generatedUiTextures: List<String>,
        val generatedRequests: String,
    )

    fun prepareWorkspace(
        workspace: File,
        layoutTsv: ByteArray,
        inventoryJson: ByteArray,
        controlSpritesJson: ByteArray,
    ): WorkspaceSummary {
        ensureLoaded()
        val json = JSONObject(prepareWorkspaceNative(workspace.absolutePath, layoutTsv, inventoryJson, controlSpritesJson))
        return WorkspaceSummary(
            json.getJSONArray("controlSprites").strings(),
            json.getJSONArray("tmlTextures").strings(),
            json.getJSONArray("generatedUiTextures").strings(),
            json.getString("generatedRequests"),
        )
    }

    fun writeUiTextures(output: File, requestsTsv: String, progress: Pixels?) {
        if (requestsTsv.isBlank()) return
        ensureLoaded()
        writeUiTexturesNative(
            output.absolutePath,
            requestsTsv,
            progress?.width ?: 0,
            progress?.height ?: 0,
            progress?.argb,
        )
    }

    fun prepareTouchRecipes(sourceKey: String, recipeJson: ByteArray): String {
        ensureLoaded()
        return prepareTouchRecipesNative(sourceKey, recipeJson)
    }

    fun touchRecipeNames(sourceKey: String): Array<String> {
        ensureLoaded()
        return touchRecipeNamesNative(sourceKey)
    }

    fun touchRecipeSize(sourceKey: String, name: String): FloatArray? {
        ensureLoaded()
        return touchRecipeSizeNative(sourceKey, name)
    }

    fun touchRecipeOps(sourceKey: String, name: String): ByteArray? {
        ensureLoaded()
        return touchRecipeOpsNative(sourceKey, name)
    }

    fun touchGameDirMissing(sourceKey: String, rootDir: File): Array<String> {
        ensureLoaded()
        return touchGameDirMissingNative(sourceKey, rootDir.absolutePath)
    }

    fun touchWriteRaw(destination: File, width: Int, height: Int, pixels: ByteBuffer) {
        ensureLoaded()
        touchWriteRawNative(destination.absolutePath, width, height, pixels)
    }

    fun encodePng(width: Int, height: Int, argb: IntArray): ByteArray {
        ensureLoaded()
        return encodePngNative(width, height, argb)
    }

    fun encodePng(image: Pixels): ByteArray = encodePng(image.width, image.height, image.argb)

    fun textureCacheDir(reportFile: File, noBackupDir: File): File? {
        ensureLoaded()
        return textureCacheDirNative(reportFile.absolutePath, noBackupDir.absolutePath)?.let(::File)
    }

    fun textureCacheReady(directory: File): Boolean {
        ensureLoaded()
        return textureCacheReadyNative(directory.absolutePath)
    }

    fun peArtIndex(
        rootDir: File,
        extraRootDir: File,
        controlSpritesJson: ByteArray,
        aliasesJson: ByteArray,
        peExtrasJson: ByteArray,
    ): LinkedHashMap<String, File> {
        ensureLoaded()
        val result = LinkedHashMap<String, File>()
        val tsv = peArtIndexNative(
            rootDir.absolutePath, extraRootDir.absolutePath, controlSpritesJson, aliasesJson, peExtrasJson,
        )
        for (line in tsv.split('\n')) {
            if (line.isEmpty()) continue
            val tab = line.indexOf('\t')
            if (tab <= 0) continue
            result[line.substring(0, tab)] = File(line.substring(tab + 1))
        }
        return result
    }

    private fun JSONArray.strings(): List<String> =
        List(length()) { index -> getString(index) }

    fun verifyTextureIndex(workspace: File, index: File, pack: File) {
        ensureLoaded()
        verifyTextureIndexNative(workspace.absolutePath, index.absolutePath, pack.absolutePath)
    }

    fun extractZipEntry(
        archive: File,
        entryName: String,
        destination: File,
        maxBytes: Long,
        current: Int,
        total: Int,
        progress: MobileTerrariaPackage.Progress,
    ): Int {
        ensureLoaded()
        return extractZipEntryNative(
            archive.absolutePath, entryName, destination.absolutePath, maxBytes, current, total, progress,
        )
    }

    private fun pixels(size: IntArray, argb: IntArray): Pixels? {
        val width = size[0]
        val height = size[1]
        if (width <= 0 || height <= 0 || width.toLong() * height.toLong() != argb.size.toLong()) return null
        return Pixels(width, height, argb)
    }
}
