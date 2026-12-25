package app.com.tmlpocket.feature.launcher.ui

import app.com.tmlpocket.feature.mods.TranslationScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import org.json.JSONObject

internal fun JSONObject.workshopTitleId(lib: RustLibraryState) =
    libraryString("workshopId").ifBlank { lib.modsMatches[optString("id")]?.optString("id").orEmpty() }

@Composable
internal fun rememberRustPageTranslations(
    ui: LauncherUi,
    lib: RustLibraryState,
    store: RustStoreState,
    titles: Map<String, String>,
): TranslationResult {
    val inputs by remember(ui, lib, store, titles) {
        derivedStateOf {
            val visibleTitles = mutableMapOf<String, String>()
            fun name(id: String, raw: String): String {
                val corrected = titles[id] ?: return raw
                visibleTitles[id] = corrected
                return ""
            }
            val sources = when (ui.page) {
                "mods", "workshop", "workshop-resources" -> RustStorePacker.visibleWorkshop(ui, store).flatMap {
                    RustStorePacker.workshopTexts(it, name(it.optString("id"), it.optString("title")))
                }
                "manage" -> RustUiBridge.visibleMods(ui, lib).map { name(it.workshopTitleId(lib), it.optString("title")) }
                "textures" -> RustUiBridge.visibleTextures(lib).flatMap {
                    listOf(it.optString("title"), it.libraryString("description"))
                }
                "downloads" -> ui.storeDownloads?.tasks.orEmpty()
                    .filter { it.method == "workshop.download" }.map { name(it.args.optString("id"), it.name) }
                else -> emptyList()
            }
            sources.filter(String::isNotBlank).distinct() to visibleTitles
        }
    }
    return rememberTranslationResult(ui, inputs.first, TranslationScope(ui.page)).copy(titles = inputs.second)
}
