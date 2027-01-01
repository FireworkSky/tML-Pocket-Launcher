package app.com.tmlpocket.feature.launcher.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RustSettingsStateTest {
    @Test fun logLinesKeepLast600AndTruncateEachLine() {
        val raw = (0 until 650).joinToString("\n") { index -> "line$index-" + "x".repeat(250) }
        val lines = prepareLogLines(raw)
        assertEquals(600, lines.size)
        assertTrue(lines.first().startsWith("line50-"))
        assertTrue(lines.last().startsWith("line649-"))
        assertTrue(lines.all { it.length == 240 })
        assertEquals(emptyList<String>(), prepareLogLines(""))
    }
}
