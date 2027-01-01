package app.com.tmlpocket.feature.launcher

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

class ArtworkMetadataCacheTest {
    @Test fun reloadsWhenFileStampChangesAndOnInvalidation() {
        val dir = Files.createTempDirectory("artwork-cache-test").toFile()
        try {
            val file = File(dir, "artwork.bin").apply { writeText("one") }
            val spec = File(dir, "artwork.spec").apply { writeText("{}") }
            val cache = ArtworkMetadataCache<String>()
            var loads = 0
            fun load() = cache.getOrLoad(false, file, spec) {
                loads++
                "load-$loads-${file.readText()}-${spec.readText()}"
            }

            assertEquals("load-1-one-{}", load())
            assertEquals("load-1-one-{}", load())
            assertEquals(1, loads)

            file.writeText("two-longer")
            assertEquals("load-2-two-longer-{}", load())
            assertEquals(2, loads)

            spec.writeText("{\"scale\":2}")
            assertEquals("load-3-two-longer-{\"scale\":2}", load())
            assertEquals(3, loads)

            cache.invalidate(false)
            assertEquals("load-4-two-longer-{\"scale\":2}", load())
            assertEquals(4, loads)

            cache.put(false, file, spec, "manual")
            assertEquals("manual", load())
            assertEquals(4, loads)
        } finally {
            dir.deleteRecursively()
        }
    }
}
