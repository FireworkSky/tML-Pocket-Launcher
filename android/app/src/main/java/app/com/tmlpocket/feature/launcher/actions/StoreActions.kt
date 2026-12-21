package app.com.tmlpocket.feature.launcher.actions

import app.com.tmlpocket.feature.launcher.ui.LauncherUi
import app.com.tmlpocket.feature.launcher.ui.RustStoreState
import app.com.tmlpocket.feature.launcher.ui.params
import org.json.JSONObject

internal fun handleStoreAction(action: String, ui: LauncherUi, rustStore: RustStoreState): Boolean {
    when {
        action == "steam.login" -> rustStore.submitSteam(ui, guard = false)
        action == "steam.guard" -> rustStore.submitSteam(ui, guard = true)
        action == "steam.reconnect" -> rustStore.runSteamCommand(ui, "store.steam.reconnect")
        action == "steam.logout" -> rustStore.runSteamCommand(ui, "store.steam.logout")
        action == "steam.probe" -> rustStore.runSteamCommand(ui, "store.steam.probe")
        action == "steam.toggleDiag" -> rustStore.steamDiagOpen = !rustStore.steamDiagOpen
        action == "steam.cloudImport" -> rustStore.overlaySteamCloudImport = true
        action == "steam.refreshDetails" -> rustStore.loadSteamDetails(ui, force = true)
        action == "steam.downloadTerraria" -> {
            val name = rustStore.steamDetails?.optString("name")?.ifBlank { "Terraria" } ?: "Terraria"
            ui.storeDownloads?.enqueue("store.steam.download", JSONObject(), name, "Steam · Linux game assets")
            ui.navigate("downloads")
        }
        action.startsWith("gog.panel:") -> if (ui.page == "gog") {
            val p = action.removePrefix("gog.panel:").split(':').mapNotNull(String::toIntOrNull)
            if (p.size == 4 && p[2] > p[0] && p[3] > p[1]) {
                rustStore.gogPanel = android.graphics.Rect(p[0], p[1], p[2], p[3])
            }
        }
        action == "gog.authorize" -> rustStore.initGogAccount(ui)
        action == "gog.logout" -> rustStore.logoutGog(ui)
        action.startsWith("gog.selectInstaller:") -> rustStore.gogSelectedInstallerId = action.removePrefix("gog.selectInstaller:")
        action == "gog.refreshInstallers" -> rustStore.loadGogInstallers(ui)
        action == "gog.download" -> if (rustStore.gogSelectedInstallerId.isNotBlank()) {
            ui.storeDownloads?.enqueue(
                "store.gog.download",
                params("id" to rustStore.gogSelectedInstallerId),
                "Terraria",
                "GOG · Linux game assets",
            )
            ui.navigate("downloads")
        }
        else -> return false
    }
    return true
}
