package app.com.tmlpocket.feature.installation.conversion

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.com.tmlpocket.R
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeConversionPipelineInstrumentedTest {
    @Test
    fun uiTexturesWriteValidXnbWithExpectedBossBarAndProgressPixels() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "native-ui-tex-").toFile()
        try {
            val progress = ConversionNative.Pixels(64, 64, IntArray(64 * 64) { 0xff336699.toInt() })
            val requests = listOf(
                Triple("Images/UI/UI_BossBar.xnb", 516, 348),
                Triple("Images/UI/Workshop/InProgress.xnb", 96, 96),
                Triple("Images/UI/Bestiary/Biome_Hallow.xnb", 64, 64),
                Triple("Images/UI/Bestiary/Slot_Back.xnb", 48, 48),
                Triple("Images/UI/VK_Shift.xnb", 48, 48),
                Triple("Images/UI/Bestiary/Slot_Overlay.xnb", 48, 48),
            )
            val tsv = requests.joinToString("") { "${it.first}\t${it.second}\t${it.third}\n" }
            ConversionNative.writeUiTextures(root, tsv, progress)
            val content = File(root, "Content")
            for ((path, w, h) in requests) {
                val out = File(content, path)
                assertTrue("Missing $path", out.isFile && out.length() > 32)
                val decoded = ConversionNative.loadSprite(content, null, path.removeSuffix(".xnb"), 1024, 1024, false)
                assertNotNull("Failed to decode $path", decoded)
                assertEquals(w, decoded!!.width)
                assertEquals(h, decoded.height)
            }
            val boss = ConversionNative.loadSprite(content, null, "Images/UI/UI_BossBar", 1024, 1024, false)!!
            // Matches MobileBossBarPalette.Prepare expectations (opaque RGB exact after XNB roundtrip).
            assertEquals(0xC95C71, boss.argb[145 * boss.width + 32] and 0xffffff)
            assertEquals(0x6FD7BD, boss.argb[319 * boss.width + 32] and 0xffffff)
            val inProgress = ConversionNative.loadSprite(content, null, "Images/UI/Workshop/InProgress", 256, 256, false)!!
            assertEquals(0x336699, inProgress.argb[inProgress.width * 48 + 48] and 0xffffff)

            assertTrue(
                runCatching {
                    ConversionNative.writeUiTextures(root, "Images/UI/NotARule.xnb\t32\t32\n", progress)
                }.isFailure,
            )
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun touchCacheVerificationAndAtomicRawWritesHandleSubdirectoriesAndCorruption() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        TouchDrawings.load(context) // Registers the native recipe set for "drawn-touch-v1".
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "native-touch-cache-").toFile()
        try {
            val names = ConversionNative.touchGameDirMissing("drawn-touch-v1", root)
            assertEquals(360, names.size)
            assertFalse(File(root, ".prepared").exists())

            val first = names[0]
            val header = ConversionNative.touchRecipeSize("drawn-touch-v1", first)!!
            val w = header[0].toInt()
            val h = header[1].toInt()
            val buffer = ByteBuffer.allocateDirect(w * h * 4)
            val raw = ByteArray(w * h * 4)
            for (i in 0 until w * h) {
                raw[i * 4] = 10
                raw[i * 4 + 1] = 20
                raw[i * 4 + 2] = 30
                raw[i * 4 + 3] = 255.toByte()
            }
            buffer.put(raw).flip()
            buffer.clear()
            val destination = File(root, "$first.rawimg")
            ConversionNative.touchWriteRaw(destination, w, h, buffer)
            assertTrue(destination.isFile)
            assertEquals((12 + w * h * 4).toLong(), destination.length())
            val bytes = destination.readBytes()
            val headerInt = ByteBuffer.wrap(bytes, 0, 12).order(ByteOrder.LITTLE_ENDIAN).int
            assertEquals(1, headerInt)
            assertEquals(359, ConversionNative.touchGameDirMissing("drawn-touch-v1", root).size)

            // Truncating a published file makes native verification report it missing again.
            destination.writeBytes(ByteArray(20))
            assertEquals(360, ConversionNative.touchGameDirMissing("drawn-touch-v1", root).size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun touchPngDataUrlsDecodeWithSkiaAndAreCached() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val drawings = TouchDrawings.load(context)
        val name = "MobileControls/JoystickPad"
        assertTrue(drawings.has(name))
        assertFalse(drawings.has("Does/NotExist"))
        val expected = drawings.render(name)
        val expectedW = expected.width
        val expectedH = expected.height
        expected.recycle()

        val url1 = drawings.pngDataUrl(name)
        assertNotNull(url1)
        assertTrue(url1!!.startsWith("data:image/png;base64,"))
        val decoded = BitmapFactory.decodeByteArray(
            Base64.decode(url1.substringAfter(','), Base64.NO_WRAP), 0,
            Base64.decode(url1.substringAfter(','), Base64.NO_WRAP).size,
        )
        assertNotNull(decoded)
        assertEquals(expectedW, decoded!!.width)
        assertEquals(expectedH, decoded.height)
        decoded.recycle()
        assertEquals(url1, drawings.pngDataUrl(name))
        assertEquals(null, drawings.pngDataUrl("Does/NotExist"))
    }

    @Test
    fun prepareWorkspaceAndTextureCacheHelpersRunNatively() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "native-workspace-").toFile()
        try {
            val layout = context.resources.openRawResource(R.raw.pe_texture_layout).use { it.readBytes() }
            val inv = context.resources.openRawResource(R.raw.pe_conversion_inventory).use { it.readBytes() }
            val cs = context.assets.open("mobile-controls/control-sprites.json").use { it.readBytes() }
            val summary = ConversionNative.prepareWorkspace(root, layout, inv, cs)
            assertEquals(282, summary.controlSprites.size)
            assertEquals(63, summary.generatedUiTextures.size)
            assertEquals(63, summary.generatedRequests.trim().lines().size)
            assertTrue(File(root, "inventory.tsv").length() > 100)
            assertTrue(File(root, "control-recipes").length() > 1000)

            val installRoot = File(root, "pe")
            assertTrue(installRoot.mkdirs())
            val report = File(installRoot, "conversion-report.json")
            report.writeText("""{"texture_cache_schema":"rawimg-lz4-1","texture_profile":"p","source_apk":"apk"}""")
            val noBackup = File(root, "no_backup")
            assertEquals(null, ConversionNative.textureCacheDir(report, noBackup))

            val sha = java.security.MessageDigest.getInstance("SHA-256")
                .digest("rawimg-lz4-1\np\napk".toByteArray())
                .joinToString("") { "%02x".format(it) }
            val cacheDir = File(noBackup, "pe-textures/$sha")
            assertTrue(cacheDir.mkdirs())
            val indexBytes = "index-content".toByteArray()
            File(cacheDir, "textures.bin").writeBytes(ByteArray(123))
            File(cacheDir, "textures.tsv").writeBytes(indexBytes)
            val indexSha = java.security.MessageDigest.getInstance("SHA-256").digest(indexBytes)
                .joinToString("") { "%02x".format(it) }
            File(cacheDir, "ready.json").writeText("""{"bytes":123,"index":"$indexSha"}""")
            assertTrue(ConversionNative.textureCacheReady(cacheDir))
            assertEquals(cacheDir.absolutePath, ConversionNative.textureCacheDir(report, noBackup)?.absolutePath)
            File(cacheDir, "textures.bin").writeBytes(ByteArray(122))
            assertFalse(ConversionNative.textureCacheReady(cacheDir))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun peArtIndexAndControlPreviewResolveArtworkAndDecodablePngs() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "native-pe-art-").toFile()
        try {
            val mobileControls = File(root, "mobile-controls")
            assertTrue(File(mobileControls, "MobileMenu").mkdirs())
            File(mobileControls, "MobileMenu/Missing.rawimg").writeBytes(ByteArray(20))
            File(root, "conversion-report.json").writeText("""{"missing_control_sprites":["MobileHud/Hidden"]}""")
            val cs = """{"assets":{"MobileHud/Hidden":{},"MobileHud/MissingPanel":{}}}""".toByteArray()
            val aliases = """{"MobileHud/Alias":"MobileHud/Hidden"}""".toByteArray()
            val extras = context.assets.open("mobile-controls/pe-extras.json").use { it.readBytes() }
            TouchDrawings.peExtras(context).prepareGame(context)
            val index = ConversionNative.peArtIndex(mobileControls, mobileControls, cs, aliases, extras)
            assertNotNull(index["MobileHud/Hidden"])
            assertTrue(index["MobileHud/Hidden"]?.absolutePath != File(mobileControls, "MobileHud/Hidden.rawimg").absolutePath)
            assertEquals(index["MobileHud/Hidden"], index["MobileHud/Alias"])

            val pePreview = MobileControlArtPreview.read(context, mobileControls, "pe")
            assertEquals("pe", pePreview.getString("theme"))
            assertEquals("pe", MobileControlArtPreview.read(context, mobileControls, "pe").getString("theme"))

            val drawnPreview = MobileControlArtPreview.read(context, null, "calamity")
            assertEquals("calamity", drawnPreview.getString("theme"))
            assertTrue(drawnPreview.length() > 20)
            var checked = 0
            for (key in drawnPreview.keys()) {
                if (key == "theme") continue
                val url = drawnPreview.getString(key)
                if (!url.startsWith("data:image/png;base64,")) continue
                val png = Base64.decode(url.substringAfter(','), Base64.NO_WRAP)
                val bmp = BitmapFactory.decodeByteArray(png, 0, png.size)
                assertNotNull("Invalid PNG for $key", bmp)
                assertTrue(bmp!!.width > 0 && bmp.height > 0)
                bmp.recycle()
                checked++
                if (checked >= 5) break
            }
            assertTrue("Expected at least 5 drawn preview images", checked >= 5)
        } finally {
            root.deleteRecursively()
        }
    }
}
