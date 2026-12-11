package app.com.tmlpocket.feature.installation

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject

/** Standalone entry point. Compile with the repository sources and an Android-compatible runtime. */
fun main() {
    val root = Files.createTempDirectory("game-save-slots-test-").toFile()
    try {
        val data = File(root, "userdata")
        val slotsRoot = File(root, "slots")
        val legacy = SaveBackupRepository(data, File(root, "legacy"))
        fun slots() = GameSaveSlots(data, slotsRoot)
        fun entries(): Map<String, JSONObject> {
            val array = slots().list().getJSONArray("slots")
            return (0 until array.length()).map { array.getJSONObject(it) }.associateBy { it.getString("slot") }
        }
        fun id(slot: String) = entries().getValue(slot).getString("id")
        fun zipCount() = slotsRoot.listFiles()!!.count { it.extension == "zip" }
        fun fails(action: () -> Unit) = check(runCatching(action).isFailure)

        check(entries().isEmpty())
        val player = File(data, "Players/nested/Player.tplr")
        val world = File(data, "Worlds/World.twld")
        player.parentFile!!.mkdirs()
        world.parentFile!!.mkdirs()
        player.writeText("player A")
        world.writeText("world A")
        val legacyId = legacy.create().getString("id")
        // An upgraded installation can restore both old automatic slots, even if automatic
        // backups were enabled in its v1 index. Manual operations must preserve those slots.
        SaveBackupRepository(data, slotsRoot).withSlots {
            val oldSlots = org.json.JSONArray()
            for ((slot, reason) in listOf("auto1" to "enter", "auto2" to "exit")) {
                oldSlots.put(create().put("slot", slot).put("reason", reason))
            }
            commit(JSONObject().put("version", 1).put("enabled", true).put("nextAuto", "auto2").put("slots", oldSlots))
        }
        val bad = File(data, "Players/invalid:name")
        slots().create("manual1", "")
        val manual = id("manual1")
        bad.writeText("invalid")
        fails { slots().create("manual1", manual) }
        check(zipCount() == 3 && id("manual1") == manual)
        check(bad.delete())
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val tasks = (1..2).map {
                pool.submit(Callable {
                    start.await()
                    runCatching { slots().create("manual1", manual) }.isSuccess
                })
            }
            start.countDown()
            check(tasks.count { it.get() } == 1)
        } finally {
            pool.shutdownNow()
        }
        fails { slots().delete("manual1", manual) }
        fails { slots().restore("manual1", manual) }
        slots().create("manual2", "")
        check(entries().size == 4 && zipCount() == 4)
        check(legacy.archive(legacyId).isFile && legacy.list().length() == 1)

        val payload = "external player data".toByteArray()
        val validZip = ByteArrayOutputStream().also { buffer ->
            ZipOutputStream(buffer).use { zip ->
                zip.putNextEntry(ZipEntry("Players/imported.tplr").apply {
                    method = ZipEntry.STORED
                    size = payload.size.toLong()
                    compressedSize = size
                    crc = CRC32().apply { update(payload) }.value
                })
                zip.write(payload)
                zip.closeEntry()
            }
        }.toByteArray()
        val oldManual = id("manual2")
        slots().importArchive("manual2", oldManual, validZip.inputStream())
        val imported = id("manual2")
        check(imported != oldManual && entries().getValue("manual2").getString("reason") == "import")
        val autoOne = id("auto1")
        val autoTwo = id("auto2")
        for ((slot, expected) in listOf("manual2" to oldManual, "auto1" to autoOne)) {
            val untouched = validZip.inputStream()
            fails { slots().importArchive(slot, expected, untouched) }
            check(untouched.available() == validZip.size)
        }
        // Change just the STORED payload, keeping the ZIP directory and its declared CRC intact.
        val payloadOffset = (0..validZip.size - payload.size).first { start ->
            payload.indices.all { validZip[start + it] == payload[it] }
        }
        val brokenZip = validZip.clone().also { it[payloadOffset] = (it[payloadOffset] + 1).toByte() }
        fails { slots().importArchive("manual2", imported, brokenZip.inputStream()) }
        check(id("manual2") == imported && zipCount() == 4 && slotsRoot.listFiles()!!.none { it.extension == "tmp" })
        slots().restore("manual2", imported)
        check(File(data, "Players/imported.tplr").readBytes().contentEquals(payload))
        check(!player.exists() && !world.exists())
        check(id("auto1") == autoOne && id("auto2") == autoTwo)
        slots().restore("auto2", autoTwo)

        // Simulate death after ZIP publication but before the atomic index switch.
        val orphan = File(slotsRoot, "slot-${UUID.randomUUID()}.zip")
        val storedId = id("manual1")
        val stored = File(slotsRoot, "slot-$storedId.zip")
        stored.copyTo(orphan)
        File(slotsRoot, "slots.json.tmp").writeText("partial")
        check(id("manual1") == storedId && zipCount() == 4 && !orphan.exists())

        player.writeText("live player")
        world.writeText("live world")
        stored.writeText("broken archive")
        fails { slots().restore("manual1", storedId) }
        check(player.readText() == "live player" && world.readText() == "live world")
        check(id("manual1") == storedId && zipCount() == 4)
        check(!File(data, ".save-backup-restore").exists())
        println("GameSaveSlots regression checks passed")
    } finally {
        root.deleteRecursively()
    }
}
