package app.com.tmlpocket.feature.installation.conversion

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

internal object MobileControlArtPreview {
    private val encodedFiles = ConcurrentHashMap<String, String>()
    private val templateLock = Any()
    @Volatile private var templatePaths: Map<String, String>? = null

    private fun basePaths(context: Context): Map<String, String> =
        templatePaths ?: synchronized(templateLock) {
            templatePaths ?: buildBasePaths(context).also { templatePaths = it }
        }

    private fun buildBasePaths(context: Context): Map<String, String> {
        val manifest = context.assets.open("mobile-controls/control-textures.json").bufferedReader().use {
            JSONObject(it.readText())
        }
        val paths = LinkedHashMap<String, String>()
        val textures = manifest.getJSONObject("textures")
        for (id in textures.keys()) {
            paths[id] = textures.getJSONObject(id).getString("file").replaceAfterLast('.', "rawimg")
        }
        val mappings = manifest.getJSONObject("mappings")
        for (name in mappings.keys()) {
            paths[name] = paths.getValue(mappings.getString(name))
        }
        val inventoryTextures = context.assets.open("mobile-controls/inventory-materials.json").bufferedReader().use {
            JSONArray(it.readText())
        }
        for (index in 0 until inventoryTextures.length()) {
            val name = inventoryTextures.getString(index)
            val path = "MobileInventory/$name"
            paths[path] = "$path.rawimg"
        }
        for (id in listOf(28, 110, 2349)) paths["Items/Item_$id"] = "Items/Item_$id.rawimg"
        return paths
    }

    fun read(context: Context, root: File?, source: String): JSONObject {
        val result = JSONObject()
        val pe = root?.let { PeInterfaceArt.resolve(context, it) }
        val paths = basePaths(context).toMutableMap()
        // PE supplies complete buttons. Drawn themes put these glyphs on a separate plate.
        for (name in listOf("ZoomPair", "QuickPotions")) {
            if (pe != null) paths[name] = "MobileControls/$name.rawimg"
            else paths["ControlInsets/$name"] = "ControlInsets/$name.rawimg"
        }
        if (pe == null) for (name in listOf("Hub", "Dial", "Divider"))
            paths["Radial/$name"] = "Radial/$name.rawimg"
        val drawings by lazy { TouchDrawings.forSource(context, source) }
        result.put("theme", if (pe != null) "pe" else source)
        val images = paths.values.toSet().associateWith { path ->
            val name = path.removeSuffix(".rawimg")
            if (pe != null) pe[name]?.let { encodePngCached(it) }
            else drawings.pngDataUrl(name)
        }
        for ((name, path) in paths) images[path]?.let { result.put(name, it) }
        return result
    }

    private fun encodePngCached(file: File): String {
        val length = file.length()
        val modified = file.lastModified()
        val key = "${file.absolutePath}:$length:$modified"
        return encodedFiles[key] ?: run {
            if (encodedFiles.size > 512) encodedFiles.clear()
            val image = ConversionNative.decodeRawImage(
                file, 4096, 4096, 4_000_000, 16 * 1024 * 1024,
            ) ?: error("Invalid mobile control texture")
            TouchDrawings.pngDataUrl(ConversionNative.encodePng(image)).also { encodedFiles[key] = it }
        }
    }
}
