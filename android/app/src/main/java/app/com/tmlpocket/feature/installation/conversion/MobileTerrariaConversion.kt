package app.com.tmlpocket.feature.installation.conversion

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Looper
import android.system.Os
import android.system.OsConstants
import app.com.tmlpocket.R
import app.com.tmlpocket.feature.installation.domain.MobileContent
import app.com.tmlpocket.feature.installation.domain.MobileContent.CACHE_SCHEMA
import app.com.tmlpocket.feature.installation.platform.MobileConversionProfile.profileDigest
import app.com.tmlpocket.feature.installation.platform.MobileTerrariaPackage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CancellationException
import org.json.JSONArray
import org.json.JSONObject

internal object MobileTerrariaConversion {
    private const val INSTALL = 1
    private const val WARM_TEXTURES = 2
    private const val REIMPORT = "Select the Android edition again on the Games page to refresh its assets."

    @Synchronized
    fun convertInstalled(
        context: Context,
        destination: File,
        packageName: String,
        progress: MobileTerrariaPackage.Progress,
    ): JSONObject {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Run conversion on a worker thread" }
        val info = MobileTerrariaPackage.requireInstalled(context, packageName)
        val archives = MobileTerrariaPackage.archives(info)
        val parent = checkNotNull(destination.parentFile)
        val outputParent = parent.canonicalFile.toPath()
        val privateRoot = context.filesDir.canonicalFile.toPath()
        require(outputParent.startsWith(privateRoot)) {
            "Conversion output must be in the launcher storage directory"
        }
        check(parent.isDirectory || parent.mkdirs()) { "Could not create the conversion directory" }
        require(!destination.exists()) { "Conversion output already exists" }

        val workspace = Files.createTempDirectory(parent.toPath(), ".conversion-").toFile()
        try {
            check(workspace.usableSpace >= 2L * 1024 * 1024 * 1024) { "Conversion requires at least 2 GiB of free space." }
            val profileTextures = prepareProfileWorkspace(context, workspace)
            for ((id, name) in mapOf(R.raw.pe_music_settings to "TerrariaMusic.xgs", R.raw.pe_music_cues to "Sound Bank.xsb")) {
                context.resources.openRawResource(id).use { copyBounded(it, File(workspace, name), MAX_PROFILE_ENTRY) }
            }
            extractUnity(archives, workspace, listOf("data.unity3d", "resources.resource"), progress)
            val controlSprites = profileTextures.controlSprites
            val staged = File(workspace, "result")
            val report = JSONObject(ConversionNative.convert(workspace.absolutePath, staged.absolutePath, progress, INSTALL))
            check(report.getBoolean("complete"))
            val art = File(staged, MobileContent.CONTROL_ART_DIRECTORY)
            val missing = controlSprites.filter { !File(art, "$it.rawimg").isFile }
            check(report.getInt("control_sprites") == controlSprites.size - missing.size)
            // Keep the source extraction pristine. PE-only substitutes live in the app cache.
            report.put("missing_control_sprites", JSONArray(missing))
            ConversionNative.writeUiTextures(staged, profileTextures.generatedRequests, workshopProgress(context))
            report.put("tml_textures", JSONArray(profileTextures.tmlTextures))
            report.put("generated_ui_textures", JSONArray(profileTextures.generatedUiTextures))
            report.put("texture_cache_schema", CACHE_SCHEMA)
            report.put("texture_profile", profileDigest(context))
            report.put("source_apk", MobileTerrariaPackage.fingerprint(info))
            report.put("required_files", report.getInt("required_files") + profileTextures.generatedUiTextures.size)
            report.getJSONObject("converted").let { converted ->
                converted.put("Images", converted.optInt("Images") + profileTextures.generatedUiTextures.size)
            }
            File(staged, "conversion-report.json").writeText(report.toString())
            check(MobileTerrariaPackage.fingerprint(MobileTerrariaPackage.requireInstalled(context, packageName)) ==
                MobileTerrariaPackage.fingerprint(info)) { "The Android edition was updated during setup. Try again." }
            File(staged, "${MobileContent.CONTROL_ART_DIRECTORY}/revision")
                .writeText(MobileContent.CONTROL_ART_REVISION)
            check(progress.update("verify", 1, 1)) { "Mobile Terraria conversion cancelled" }
            Files.move(staged.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return report
        } finally {
            workspace.deleteRecursively()
        }
    }

    /** A committed directory is immutable and the native converter only writes into staging. */
    fun prepareTextureCache(context: Context, terrariaRoot: File, progress: MobileTerrariaPackage.Progress): File? {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Prepare textures on a worker thread" }
        val report = JSONObject(File(terrariaRoot, "conversion-report.json").readText())
        if (!report.has("texture_cache_schema")) {
            check(MobileContent.hasTexture(File(terrariaRoot, "Content"), "Images/Item_1.xnb")) { REIMPORT }
            return null
        }
        val profile = profileDigest(context)
        check(report.getString("texture_cache_schema") == CACHE_SCHEMA &&
            report.getString("texture_profile") == profile) { REIMPORT }
        val fingerprint = report.getString("source_apk")
        val packageName = fingerprint.substringBefore(':')
        fun source() = MobileTerrariaPackage.requireInstalled(context, packageName).also {
            check(MobileTerrariaPackage.fingerprint(it) == fingerprint) { REIMPORT }
        }
        val key = sha256("$CACHE_SCHEMA\n$profile\n$fingerprint".toByteArray())
        return withCacheLock(context) { cache ->
            val info = source()
            val destination = File(cache, key)
            // Only one PE edition can be installed at once. An interrupted staging directory
            // can also survive a process death immediately after publishing a complete pack.
            clearCacheDirectories(cache, keep = destination)
            if (cacheReady(destination)) {
                android.util.Log.i("TerrariaPE", "Reusing texture cache $key")
                return@withCacheLock destination
            }
            if (destination.exists()) check(destination.deleteRecursively())
            val workspace = Files.createTempDirectory(cache.toPath(), ".warm-").toFile()
            try {
                prepareProfileWorkspace(context, workspace)
                extractUnity(MobileTerrariaPackage.archives(info), workspace, listOf("data.unity3d"), progress)
                val staged = File(workspace, "result")
                val result = JSONObject(ConversionNative.convert(workspace.absolutePath, staged.absolutePath, progress, WARM_TEXTURES))
                check(result.getBoolean("complete")) { "Incomplete Terraria PE texture cache" }
                val pack = File(staged, "textures.bin")
                val index = File(staged, "textures.tsv")
                ConversionNative.verifyTextureIndex(workspace, index, pack)
                val stamp = File(staged, "ready.json")
                stamp.writeText(JSONObject().put("bytes", pack.length()).put("index", sha256(index.readBytes())).toString())
                listOf(pack, index, stamp, staged).forEach(::sync)
                source()
                Files.move(staged.toPath(), destination.toPath(), StandardCopyOption.ATOMIC_MOVE)
                sync(cache)
                android.util.Log.i("TerrariaPE", "Prepared texture cache $key")
                destination
            } finally {
                workspace.deleteRecursively()
            }
        }
    }

    fun clearTextureCache(context: Context) = withCacheLock(context) { clearCacheDirectories(it) }

    @Synchronized
    private fun <T> withCacheLock(context: Context, action: (File) -> T): T {
        val root = File(context.noBackupFilesDir, "pe-textures")
        check(root.isDirectory || root.mkdirs() || root.isDirectory)
        return RandomAccessFile(File(root, "lock"), "rw").use { file ->
            file.channel.lock().use { action(root) }
        }
    }

    private fun clearCacheDirectories(root: File, keep: File? = null) {
        root.listFiles().orEmpty().filter { it.isDirectory && it != keep }.forEach { check(it.deleteRecursively()) }
    }

    private fun sync(file: File) {
        val descriptor = Os.open(file.absolutePath, OsConstants.O_RDONLY, 0)
        try {
            Os.fsync(descriptor)
        } finally {
            Os.close(descriptor)
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun cacheReady(directory: File): Boolean =
        ConversionNative.textureCacheReady(directory)

    private fun extractUnity(
        archives: List<File>,
        workspace: File,
        names: List<String>,
        progress: MobileTerrariaPackage.Progress,
    ) {
        val pending = names.toMutableSet()
        for (archive in archives) {
            for ((index, name) in names.withIndex()) {
                if (name !in pending) continue
                when (ConversionNative.extractZipEntry(
                    archive, MobileTerrariaPackage.DATA + name, File(workspace, name),
                    MAX_UNITY_ENTRY, index, names.size, progress,
                )) {
                    ConversionNative.ZIP_EXTRACTED -> pending.remove(name)
                    ConversionNative.ZIP_NOT_FOUND -> Unit
                    ConversionNative.ZIP_CANCELLED ->
                        throw CancellationException("Android asset conversion canceled.")
                    else -> error("Unexpected ZIP extraction result.")
                }
            }
            if (pending.isEmpty()) break
        }
        check(pending.isEmpty()) { "The package is missing Unity assets." }
    }

    private fun prepareProfileWorkspace(context: Context, workspace: File): ConversionNative.WorkspaceSummary =
        ConversionNative.prepareWorkspace(
            workspace,
            readRawBounded(context, R.raw.pe_texture_layout, MAX_LAYOUT_BYTES),
            readRawBounded(context, R.raw.pe_conversion_inventory, MAX_PROFILE_JSON_BYTES),
            context.assets.open("mobile-controls/control-sprites.json").use { input ->
                readBounded(input, MAX_PROFILE_JSON_BYTES)
            },
        )

    private fun workshopProgress(context: Context): ConversionNative.Pixels {
        val bytes = readRawBounded(context, R.drawable.material_workshop_progress, MAX_PROFILE_JSON_BYTES)
        ConversionNative.decodeImage(
            bytes = bytes,
            maxWidth = 4096,
            maxHeight = 4096,
            maxPixels = 16_777_216,
            maxBytes = MAX_PROFILE_JSON_BYTES,
            downsample = false,
        )?.let { return it }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: error("Missing workshop progress artwork")
        try {
            val argb = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(argb, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return ConversionNative.Pixels(bitmap.width, bitmap.height, argb)
        } finally {
            bitmap.recycle()
        }
    }

    private fun readRawBounded(context: Context, id: Int, limit: Int): ByteArray =
        context.resources.openRawResource(id).use { input -> readBounded(input, limit) }

    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream(minOf(limit, 256 * 1024))
        val buffer = ByteArray(64 * 1024)
        var size = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            size += count
            check(size <= limit) { "The profile manifest exceeds the size limit." }
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun copyBounded(input: InputStream, file: File, limit: Long, progress: () -> Unit = {}) {
        file.parentFile?.mkdirs()
        file.outputStream().use { output ->
            val buffer = ByteArray(256 * 1024)
            var size = 0L
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                size += count
                check(size <= limit) { "The asset file exceeds the size limit." }
                progress()
                output.write(buffer, 0, count)
            }
        }
    }

    private const val MAX_UNITY_ENTRY = 1024L * 1024 * 1024
    private const val MAX_PROFILE_ENTRY = 64L * 1024 * 1024
    private const val MAX_PROFILE_JSON_BYTES = 16 * 1024 * 1024
    private const val MAX_LAYOUT_BYTES = 16 * 1024 * 1024
}
