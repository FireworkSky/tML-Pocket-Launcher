package app.com.tmlpocket.feature.installation.conversion

import android.content.Context
import java.io.File

/** The launcher preview and the game consume the same PE-only file index. */
internal object PeInterfaceArt {
    @Volatile private var controlSpritesJson: ByteArray? = null
    @Volatile private var aliasesJson: ByteArray? = null
    @Volatile private var extrasJson: ByteArray? = null

    private fun assetBytes(context: Context, path: String, cached: ByteArray?): ByteArray =
        cached ?: context.assets.open(path).use { it.readBytes() }

    fun resolve(context: Context, root: File): Map<String, File> {
        val cs = assetBytes(context, "mobile-controls/control-sprites.json", controlSpritesJson)
            .also { controlSpritesJson = it }
        val aliases = assetBytes(context, "mobile-controls/asset-aliases.json", aliasesJson)
            .also { aliasesJson = it }
        val extras = assetBytes(context, "mobile-controls/pe-extras.json", extrasJson)
            .also { extrasJson = it }
        val extrasRoot = TouchDrawings.peExtras(context).prepareGame(context)
        return ConversionNative.peArtIndex(root, extrasRoot, cs, aliases, extras)
    }
}
