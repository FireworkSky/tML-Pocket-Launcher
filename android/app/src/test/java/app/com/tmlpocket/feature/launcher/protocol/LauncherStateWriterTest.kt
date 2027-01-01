package app.com.tmlpocket.feature.launcher.protocol

import app.com.tmlpocket.core.localization.localeFixture
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class LauncherStateWriterTest {
    @Test fun runtimeDownloadMatchesRustFixture() {
        val expected = requireNotNull(javaClass.getResourceAsStream("/protocol/download-v15.hex"))
            .bufferedReader().use { it.readText() }.trim().split(Regex("\\s+")).map { it.toInt(16).toByte() }.toByteArray()
        val w = LauncherStateWriter()
        w.header(JSONObject().put("glassFlowColor0", "#123456"), 0x0102030405060708L, 1, true, 1, 0)
        w.str(localeFixture("download"))
        w.bool(true)
        w.u8(2)
        w.u8(0)
        listOf("", "", "", "Cancel", "Close", "").forEach(w::str)
        listOf(true, true, true, false, false).forEach(w::bool)
        w.u8(10)
        w.u8(11)
        w.i32(-1)
        w.download("Прогресс", ".NET 11", localeFixture("cancel"))
        assertArrayEquals(expected, w.toByteArray())
    }

    @Test fun rawAppendsCachedScreenPayloadBytes() {
        val w = LauncherStateWriter()
        w.bool(true)
        w.raw(byteArrayOf(3, 4, 5))
        w.u8(6)
        assertArrayEquals(byteArrayOf(1, 3, 4, 5, 6), w.toByteArray())
    }
}
