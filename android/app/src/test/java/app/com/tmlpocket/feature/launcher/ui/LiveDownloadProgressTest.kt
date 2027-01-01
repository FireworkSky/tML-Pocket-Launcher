package app.com.tmlpocket.feature.launcher.ui

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveDownloadProgressTest {
    private class Reader(bytes: ByteArray) {
        private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun u8() = buffer.get().toInt() and 0xff
        fun i32() = buffer.int
        fun u64() = buffer.long
        fun str(): String {
            val n = i32()
            val b = ByteArray(n)
            buffer.get(b)
            return String(b, Charsets.UTF_8)
        }
        val remaining get() = buffer.remaining()
    }

    private fun task(id: Long, method: String, status: String, instance: String = "default", args: JSONObject, saved: Int = -1) =
        StoreTask(
            id = id, method = method, args = args, name = "task$id", source = "src",
            instance = instance, status = status, message = "saved-msg", savedProgress = saved,
        )

    @Test fun encodeProducesExactLittleEndianWireLayout() {
        val bytes = LiveDownloadProgressPacket.encode(
            listOf(
                LiveDownloadUpdate(kind = 0, id = 7L, progress = 42, message = "hi"),
                LiveDownloadUpdate(kind = 2, key = "99", progress = 5, label = "5%"),
            ),
        )
        val r = Reader(bytes)
        assertEquals(2, r.i32())
        assertEquals(0, r.u8())
        assertEquals(7L, r.u64())
        assertEquals(42, r.i32())
        assertEquals(0, r.i32()) // empty label
        assertEquals("hi", r.str())
        assertEquals(2, r.u8())
        assertEquals("99", r.str())
        assertEquals(5, r.i32())
        assertEquals("5%", r.str())
        assertEquals(0, r.i32()) // empty message
        assertEquals(0, r.remaining)
    }

    @Test fun buildStreamsOnlyMatchingLiveProgressWithBaselineFallback() {
        val tasks = listOf(
            task(1, "download", "running", args = JSONObject().put("id", "rel-1"), saved = 10),
            task(2, "download", "queued", args = JSONObject().put("id", "rel-queued"), saved = 0),
            task(3, "workshop.download", "running", args = JSONObject().put("id", "555"), saved = 20),
            task(4, "workshop.download", "running", args = JSONObject().put("expectedMod", "NoIdMod")),
            task(5, "download", "running", instance = "other-instance", args = JSONObject().put("id", "rel-other")),
        )
        val live = mapOf(
            1L to JSONObject().put("progress", 33),
            3L to JSONObject().put("progress", 61),
            5L to JSONObject().put("progress", 77),
        )
        val packet = LiveDownloadProgressPacket.build(tasks, "default", "Downloading", live::get)
        val r = Reader(packet)
        val count = r.i32()
        val records = mutableListOf<List<Any>>()
        repeat(count) {
            when (val kind = r.u8()) {
                0 -> records.add(listOf(kind, r.u64(), r.i32(), r.str(), r.str()))
                else -> records.add(listOf(kind, r.str(), r.i32(), r.str(), r.str()))
            }
        }
        assertEquals(0, r.remaining)
        // Catalog + workshop live labels first, then download task progress entries; queued excluded.
        assertEquals(5, count)
        assertEquals(listOf(1, "rel-1", 33, "33%", ""), records[0])
        assertEquals(listOf(2, "555", 61, "61%", ""), records[1])
        assertEquals(listOf(0, 1L, 33, "", "saved-msg"), records[2])
        assertEquals(listOf(0, 3L, 61, "", "saved-msg"), records[3])
        assertEquals(listOf(0, 5L, 77, "", "saved-msg"), records[4])

        // When live task progress is absent, savedProgress is used for catalog/workshop baseline.
        val noLive = LiveDownloadProgressPacket.build(tasks, "default", "Downloading") { null }
        val r2 = Reader(noLive)
        val n2 = r2.i32()
        val rec2 = mutableListOf<List<Any>>()
        repeat(n2) {
            val k = r2.u8()
            if (k == 0) rec2.add(listOf(k, r2.u64(), r2.i32(), r2.str(), r2.str()))
            else rec2.add(listOf(k, r2.str(), r2.i32(), r2.str(), r2.str()))
        }
        assertEquals(listOf(listOf(1, "rel-1", 10, "10%", ""), listOf(2, "555", 20, "20%", "")), rec2)
    }
}
