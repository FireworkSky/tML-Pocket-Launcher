package app.com.tmlpocket.feature.launcher.ui

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class SteamEditionButtonTest {
    @Test fun activeSteamAssetsDisableTheImportAction() {
        val installed = JSONObject().put("source", "steam").put("active", true)
        assertEquals("Using Steam assets" to false, steamEditionPrimary(installed, "steam"))
    }

    @Test fun inactiveOrMissingSteamAssetsAllowImporting() {
        assertEquals("Import from Steam" to true, steamEditionPrimary(null, "gog"))
        val inactive = JSONObject().put("source", "steam").put("active", false)
        assertEquals("Import from Steam" to true, steamEditionPrimary(inactive, "gog"))
    }
}
