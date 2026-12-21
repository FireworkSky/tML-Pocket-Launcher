package app.com.tmlpocket.feature.settings

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class LauncherLanguageTest {
    @Test
    fun englishIsTheDefaultEvenOnAChineseDevice() {
        val prefs = JSONObject()
        assertEquals("en", prefs.resolvedLanguage("zh"))
        for (choice in listOf("", "unknown", "en")) {
            assertEquals("en", prefs.put("language", choice).resolvedLanguage("zh"))
        }
    }

    @Test
    fun explicitLanguageAndSystemChoicesArePreserved() {
        val prefs = JSONObject().put("language", "system")
        assertEquals("zh", prefs.resolvedLanguage("zh-CN"))
        assertEquals("en", prefs.resolvedLanguage("de"))
        for (choice in listOf("zh-CN", "ru", "es", "pt")) {
            assertEquals(choice.substringBefore('-'), prefs.put("language", choice).resolvedLanguage("en"))
        }
    }
}
