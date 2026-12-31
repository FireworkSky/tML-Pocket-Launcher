package app.com.tmlpocket.feature.mods

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BoundedJsonTest {
    @get:Rule val temp = TemporaryFolder()

    private fun pack(bytes: ByteArray) = temp.newFile().apply { writeBytes(bytes) }

    @Test fun parsesArraysObjectsBomAndUnknownFields() {
        val array = pack("""["Example","Second"]""".toByteArray())
        assertEquals("Pack" to listOf("Example", "Second"), BoundedJson.parsePack(array, 1024, "Pack"))
        val objectPack = pack(
            """{"name":"Mine","mods":["Example"],"metadata":{"nested":[1,true,null,"x"]}}""".toByteArray(Charsets.UTF_8),
        )
        assertEquals("Mine" to listOf("Example"), BoundedJson.parsePack(objectPack, 1024, "Pack"))
        val bom = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) +
            """{"name":"Bom","mods":["Example"]}""".toByteArray()
        assertEquals("Bom" to listOf("Example"), BoundedJson.parsePack(pack(bom), 1024, "Pack"))
        val utf16 = byteArrayOf(0xff.toByte(), 0xfe.toByte()) +
            """["Example"]""".toByteArray(Charsets.UTF_16LE)
        assertEquals("Pack" to listOf("Example"), BoundedJson.parsePack(pack(utf16), 1024, "Pack"))
    }

    @Test fun rejectsTrailingDataNonStringEntriesDeepNestingAndOversizedInput() {
        for (text in listOf(
            "[] {}",
            "[1]",
            """{"name":"Pack","mods":[false]}""",
            """{"mods":["Example"]}""",
            """{"name":"Pack"}""",
            "[]" + "[".repeat(40) + "]".repeat(40),
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                BoundedJson.parsePack(pack(text.toByteArray()), 1024, "Pack")
            }
        }
        val oversized = pack("[]".toByteArray())
        assertThrows(IllegalArgumentException::class.java) {
            BoundedJson.parsePack(oversized, 1, "Pack")
        }
        val growing = pack("[\"Example\"]".toByteArray())
        assertThrows(IllegalArgumentException::class.java) {
            BoundedJson.parsePack(growing, 4, "Pack")
        }
    }
}
