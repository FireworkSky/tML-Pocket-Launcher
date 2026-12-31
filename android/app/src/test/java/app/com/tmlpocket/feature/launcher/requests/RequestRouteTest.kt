package app.com.tmlpocket.feature.launcher.requests

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestRouteTest {
    @Test fun readsUseTheirOwnWorkersAndControlRequestsRemainAvailable() {
        for ((name, expected) in mapOf(
            "mods.configs.schema" to RequestRoute.CATALOG,
            "workshop.query" to RequestRoute.CATALOG,
            "mods.configs.read" to RequestRoute.FILES,
            "controls.packs.preview" to RequestRoute.FILES,
            "store.status" to RequestRoute.DETAILS,
            "cancel" to RequestRoute.SESSION,
            "retry" to RequestRoute.SESSION,
            "settings.save" to RequestRoute.SETTINGS,
            "settings.importPreset" to RequestRoute.SETTINGS,
            "settings.exportPreset" to RequestRoute.SETTINGS,
            "renderers.download" to RequestRoute.RENDERERS,
            "store.gog.download" to RequestRoute.DOWNLOAD,
            "workshop.download" to RequestRoute.DOWNLOAD,
            "steam.discard" to RequestRoute.FILES,
        )) {
            assertEquals(name, expected, requestRoute(name))
            assertFalse(name, requiresStoppedGame(name))
        }
    }

    @Test fun deckPreflightAndGameLaunchShareTheStoppedGameBoundary() {
        for (name in listOf("store.deck.prepare", "store.deck.manage", "store.deck.check", "launch.check")) {
            assertEquals(name, RequestRoute.SERIALIZED, requestRoute(name))
            assertTrue(name, requiresStoppedGame(name))
        }
    }

    @Test fun steamDownloadAndImportShareTheStoppedGameBoundary() {
        for (name in listOf("store.steam.download", "steam.import")) {
            assertEquals(name, RequestRoute.SERIALIZED, requestRoute(name))
            assertTrue(name, requiresStoppedGame(name))
        }
        for (name in listOf("store.steam.login", "store.steam.qr", "store.steam.guard", "store.steam.logout")) {
            assertEquals(name, RequestRoute.SERIALIZED, requestRoute(name))
            assertFalse(name, requiresStoppedGame(name))
        }
    }

    @Test fun storageChangesCannotBypassTheStoppedGameCheck() {
        for (name in listOf(
            "backups.restore", "backups.exportCurrent", "instances.delete", "saves.manage", "gameConfig.reset",
            "versions.uninstall", "terraria.mobile.convert", "mods.delete", "mods.enable", "packs.apply",
            "controls.packs.import", "controls.packs.delete", "storage.enable", "patches.toggle",
        )) {
            assertEquals(name, RequestRoute.SERIALIZED, requestRoute(name))
            assertTrue(name, requiresStoppedGame(name))
        }
        assertEquals(RequestRoute.SERIALIZED, requestRoute("mods.configs.save"))
        assertEquals(RequestRoute.SERIALIZED, requestRoute("unknown"))
    }
}
