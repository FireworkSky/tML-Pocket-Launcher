package app.com.tmlpocket.feature.installation.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class HexLowerTest {
    @Test
    fun matchesStandardHexFormattingForAllBytesAndLengths() {
        val allBytes = ByteArray(256) { it.toByte() }
        val expectedAll = allBytes.joinToString("") { "%02x".format(it) }
        assertEquals(expectedAll, allBytes.hexLower())
        assertEquals("", ByteArray(0).hexLower())
        for (length in 1..70) {
            val bytes = ByteArray(length) { ((it * 31 + length) % 256).toByte() }
            assertEquals(bytes.joinToString("") { "%02x".format(it) }, bytes.hexLower())
        }
    }
}
