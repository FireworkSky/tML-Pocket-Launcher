package app.com.tmlpocket.feature.installation.conversion

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeImageDecodeInstrumentedTest {
    private val target = InstrumentationRegistry.getInstrumentation().targetContext
    private val token = UUID.randomUUID().toString().take(10)
    private val root = File(target.cacheDir.canonicalFile, "native-image-decode-$token")

    @After fun cleanup() {
        root.deleteRecursively()
        assertTrue(!root.exists())
    }

    private fun samplePng(width: Int, height: Int): Pair<File, IntArray> {
        val argb = IntArray(width * height) { index ->
            val x = index % width
            val y = index / width
            val a = if ((x + y) % 3 == 0) 255 else if (x % 5 == 0) 0 else 200
            val r = (x * 7) and 0xff
            val g = (y * 11) and 0xff
            val b = ((x + y) * 3) and 0xff
            (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        val bmp = Bitmap.createBitmap(argb, width, height, Bitmap.Config.ARGB_8888)
        val file = File(root, "icon-$width-$height.png").apply { parentFile?.mkdirs() }
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        // Read back via Bitmap.getPixels because PNG re-encoding may slightly premultiply low-alpha channels.
        val decoded = android.graphics.BitmapFactory.decodeFile(file.absolutePath)
        val expected = IntArray(width * height)
        decoded.getPixels(expected, 0, width, 0, 0, width, height)
        decoded.recycle()
        bmp.recycle()
        return file to expected
    }

    @Test fun nativeDecodeMatchesBitmapPixelsAndFallsBackOnInvalidInputs() {
        val (file, expected) = samplePng(64, 32)
        val pixels = ConversionNative.decodeImage(
            file = file, maxWidth = 1024, maxHeight = 2048, maxPixels = 2_097_152,
            maxBytes = 16 * 1024 * 1024, downsample = false,
        )
        assertNotNull("Native AImageDecoder should decode PNG on API ${android.os.Build.VERSION.SDK_INT}", pixels)
        assertEquals(64, pixels!!.width)
        assertEquals(32, pixels.height)
        assertArrayEquals(expected, pixels.argb)

        // Byte array decode produces identical pixels.
        val fromBytes = ConversionNative.decodeImage(
            bytes = file.readBytes(), maxWidth = 1024, maxHeight = 2048, maxPixels = 2_097_152,
            maxBytes = 16 * 1024 * 1024, downsample = false,
        )
        assertNotNull(fromBytes)
        assertArrayEquals(expected, fromBytes!!.argb)

        // Oversized bounds rejected without allocating full pixel buffer.
        assertNull(ConversionNative.decodeImage(
            file = file, maxWidth = 32, maxHeight = 2048, maxPixels = 2_097_152,
            maxBytes = 16 * 1024 * 1024, downsample = false,
        ))
        assertNull(ConversionNative.decodeImage(
            bytes = file.readBytes(), maxWidth = 1024, maxHeight = 2048, maxPixels = 2_097_152,
            maxBytes = (file.length() - 1).toInt(), downsample = false,
        ))

        // Downsample scales proportionally and fits inside requested box.
        val big = samplePng(400, 200).first
        val scaled = ConversionNative.decodeImage(
            file = big, maxWidth = 100, maxHeight = 100, maxPixels = 1_000_000,
            maxBytes = 16 * 1024 * 1024, downsample = true,
        )
        assertNotNull(scaled)
        assertEquals(100, scaled!!.width)
        assertEquals(50, scaled.height)

        // Symlink input rejected by O_NOFOLLOW in native decoder.
        val link = File(root, "linked.png")
        Files.createSymbolicLink(link.toPath(), file.toPath())
        assertNull(ConversionNative.decodeImage(
            file = link, maxWidth = 1024, maxHeight = 2048, maxPixels = 2_097_152,
            maxBytes = 16 * 1024 * 1024, downsample = false,
        ))

        // Corrupt and non-image bytes return null instead of crashing.
        val corrupt = File(root, "corrupt.png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 1, 2, 3)) }
        assertNull(ConversionNative.decodeImage(
            file = corrupt, maxWidth = 1024, maxHeight = 2048, maxPixels = 2_097_152,
            maxBytes = 16 * 1024 * 1024, downsample = false,
        ))

        // WebP decode works via native AImageDecoder.
        val webpBmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).also { Canvas(it).drawColor(Color.CYAN) }
        val webp = File(root, "icon.webp")
        webp.outputStream().use { webpBmp.compress(Bitmap.CompressFormat.WEBP, 100, it) }
        webpBmp.recycle()
        val webpDecoded = ConversionNative.decodeImage(
            file = webp, maxWidth = 128, maxHeight = 128, maxPixels = 16_384,
            maxBytes = 1024 * 1024, downsample = false,
        )
        assertNotNull(webpDecoded)
        assertEquals(32, webpDecoded!!.width)
    }
}
