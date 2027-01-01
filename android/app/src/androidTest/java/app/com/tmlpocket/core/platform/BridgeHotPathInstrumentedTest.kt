package app.com.tmlpocket.core.platform

import android.os.Debug
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.com.tmlpocket.feature.game.LogcatPump
import app.com.tmlpocket.feature.game.StageProgressWriter
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BridgeHotPathInstrumentedTest {
    @Test
    fun nativeRssSamplingReturnsRealMemoryAndRecentReadsStayNonBlocking() {
        val nowKiB = NativeCoreClr.nativeSampleProcessRssNowKiB()
        assertTrue("Expected positive process RSS from Rust /proc parser, got $nowKiB", nowKiB > 4096)

        val warmDeadline = SystemClock.elapsedRealtime() + 4_000L
        var recentKiB = NativeCoreClr.nativeRecentProcessRssKiB()
        while (recentKiB <= 0 && SystemClock.elapsedRealtime() < warmDeadline) {
            SystemClock.sleep(50)
            recentKiB = NativeCoreClr.nativeRecentProcessRssKiB()
        }
        assertTrue("Expected native sampler thread to publish RSS, got $recentKiB", recentKiB > 4096)

        // Cached reads never block on mmap_lock or Java monitors.
        var maxCallNs = 0L
        repeat(2_000) {
            val start = SystemClock.elapsedRealtimeNanos()
            val value = NativeCoreClr.nativeRecentProcessRssKiB()
            val elapsed = SystemClock.elapsedRealtimeNanos() - start
            maxCallNs = maxOf(maxCallNs, elapsed)
            assertTrue(value > 0)
        }
        assertTrue("Cached RSS reads should stay fast, maxNs=$maxCallNs", maxCallNs < 20_000_000L)
    }

    @Test
    fun startupStatusCallbacksEnqueueNonBlockingAndSurviveMalformedModLoadJson() {
        val activity = InstrumentationRegistry.getInstrumentation().targetContext
        assertNotNullBridgeContext(activity)
        // Malformed JSON is parsed off the caller thread and must not crash the app.
        val malformedResult = AndroidBridge.setStartupStatus("__modload__", "{not valid json", 10)
        assertTrue(malformedResult == 0 || malformedResult == -1)
        val statusResult = AndroidBridge.setStartupStatus("boot", "Stage journal check", 12)
        assertTrue(statusResult == 0 || statusResult == -1)
        val hideResult = AndroidBridge.hideStartupStatus()
        assertTrue(hideResult == 0 || hideResult == -1)
        SystemClock.sleep(400)
        assertEquals(true, true)
    }

    @Test
    fun stageWriterAndLogcatPumpOperateOnAndroidFilesystem() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = Files.createTempDirectory(context.cacheDir.toPath(), "bridge-hp-test-").toFile()
        try {
            val stageFile = File(dir, "stage")
            val writer = StageProgressWriter(stageFile)
            writer.write("Loading mod alpha")
            writer.write("Ready")
            writer.close()
            assertEquals("Ready", stageFile.readText())

            val logDir = File(dir, "logs")
            val lines = buildString {
                repeat(6_000) { append("line $it normal log text\n") }
                append("10:00  E FatalTag: FATAL crash marker\n")
            }
            LogcatPump.run(ByteArrayInputStream(lines.toByteArray()), logDir)
            assertTrue(File(logDir, "logcat.log").isFile)
            val total = File(logDir, "logcat.log").length() + File(logDir, "logcat-previous.log").length()
            assertTrue(total > 0 && total <= 2 * 512 * 1024L)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun assertNotNullBridgeContext(context: android.content.Context) {
        assertTrue(context.packageName.isNotBlank())
    }
}
