package app.com.tmlpocket.feature.launcher.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationResultTest {
    @Test fun viewToggleKeepsTheSourceAndReusesResults() {
        val translations = mapOf("Source" to "Target")
        val result = TranslationResult(translations)
        assertEquals("Show original", result.label(false))
        assertEquals("Target", result.display(false)["Source"])
        assertEquals("Show translation", result.label(true))
        assertTrue(result.display(true).isEmpty())
        assertEquals(translations, result.display(false))
    }

    @Test fun correctedNamesAreScopedAndDoNotReplaceDescriptionText() {
        val result = TranslationResult(mapOf("Slimes+" to "Description"), titles = mapOf("42" to "My title"))
        assertEquals("My title", result.title("42", "Slimes+"))
        assertEquals("Description", result.display(false)["Slimes+"])
        assertEquals("Description", result.title("43", "Slimes+"))
        assertEquals("Show original", result.copy(values = emptyMap()).label(false))
        assertEquals("Slimes+", TranslationResult().title("42", "Slimes+"))
    }

    @Test fun detailButtonsFollowTheSwitchAndKeepTheToggleSlotWhilePending() {
        val name = TranslationResult(titles = mapOf("42" to "My title"))
        fun controls(enabled: Boolean, pending: Boolean, original: Boolean = false, overview: Boolean = true) =
            detailTranslationControls(enabled, true, overview, original, name, TranslationResult(pending = pending), TranslationResult())
        assertEquals(DetailTranslationControls(), controls(false, true))
        assertEquals(DetailTranslationControls(), controls(false, false))
        assertEquals(DetailTranslationControls(true, "Translating…", false), controls(true, true))
        assertEquals(DetailTranslationControls(true, "Show original", true), controls(true, false))
        assertEquals(DetailTranslationControls(true, "Show translation", true), controls(true, false, original = true))
        assertEquals(DetailTranslationControls(false, "Show original", true), controls(true, false, overview = false))
    }

    @Test fun pendingDoesNotReplaceBodyAndEmptyHasNoButton() {
        val pending = TranslationResult(pending = true)
        assertEquals("Translating…", pending.label(false))
        assertTrue(pending.display(false).isEmpty())
        assertEquals("", TranslationResult().label(false))
        assertEquals("", TranslationResult().label(true))
    }
}
