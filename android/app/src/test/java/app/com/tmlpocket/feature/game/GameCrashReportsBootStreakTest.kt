package app.com.tmlpocket.feature.game

import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GameCrashReportsBootStreakTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `two consecutive failed reports count as streak 2`() {
        val root = tmp.newFolder("game-crashes")
        session(root, started = 1, failed = true)
        session(root, started = 2, failed = true)
        assertEquals(2, CrashDiagnostics.failedBootStreak(root))
    }

    @Test fun `first frame breaks the streak`() {
        val root = tmp.newFolder("game-crashes")
        session(root, started = 1, failed = true)
        session(root, started = 2, failed = false, firstFrame = true)
        assertEquals(0, CrashDiagnostics.failedBootStreak(root))
    }

    @Test fun `normal exit breaks the streak`() {
        val root = tmp.newFolder("game-crashes")
        session(root, started = 1, failed = true)
        session(root, started = 2, failed = false, normalExit = true)
        assertEquals(0, CrashDiagnostics.failedBootStreak(root))
    }

    @Test fun `user exit breaks the streak`() {
        val root = tmp.newFolder("game-crashes")
        session(root, started = 1, failed = true)
        session(root, started = 2, failed = false, userExit = true)
        assertEquals(0, CrashDiagnostics.failedBootStreak(root))
    }

    @Test fun `session without report log breaks the streak`() {
        val root = tmp.newFolder("game-crashes")
        session(root, started = 1, failed = true)
        session(root, started = 2, failed = true)
        session(root, started = 3, failed = false)
        assertEquals(0, CrashDiagnostics.failedBootStreak(root))
    }

    @Test fun unknownSessionSeparatesFailuresEvenWhenCreatedOutOfOrder() {
        val root = tmp.newFolder("game-crashes")
        session(root, started = 3, failed = true)
        session(root, started = 1, failed = true)
        session(root, started = 2, failed = false)
        root.listFiles()!!.forEach { it.setLastModified(10000) }
        assertEquals(1, CrashDiagnostics.failedBootStreak(root))
    }

    @Test fun simultaneousSuccessPreventsAnAmbiguousStreak() {
        val root = tmp.newFolder("game-crashes")
        session(root, started = 1, failed = true)
        session(root, started = 1, failed = false, firstFrame = true)
        assertEquals(0, CrashDiagnostics.failedBootStreak(root))
    }

    @Test fun truncatedMetadataCannotEstablishAStreak() {
        val root = tmp.newFolder("game-crashes")
        repeat(2) { session(root, started = 1, failed = true) }
        assertEquals(2, CrashDiagnostics.failedBootStreak(root))
        assertEquals(1, CrashDiagnostics.failedBootStreak(root, limit = 1))
        File(root.listFiles()!!.first(), "session.json").writeText("{")
        assertEquals(0, CrashDiagnostics.failedBootStreak(root))
    }

    @Test fun `empty or missing directory returns zero`() {
        assertEquals(0, CrashDiagnostics.failedBootStreak(File(tmp.root, "nope")))
        assertEquals(0, CrashDiagnostics.failedBootStreak(tmp.newFolder("empty")))
    }

    @Test fun `non session directories are ignored`() {
        val root = tmp.newFolder("game-crashes")
        File(root, "not-a-session").mkdirs()
        assertEquals(0, CrashDiagnostics.failedBootStreak(root))
    }

    private fun session(
        root: File,
        started: Long,
        failed: Boolean,
        firstFrame: Boolean = false,
        normalExit: Boolean = false,
        userExit: Boolean = false,
    ) {
        val dir = File(root, UUID.randomUUID().toString()).apply { mkdirs() }
        File(dir, "session.json").writeText("""{"started":$started}""")
        File(dir, "process.json").writeText("""{"pid":1,"started":$started}""")
        File(dir, "stage").writeText("[E-040] content")
        if (failed) File(dir, "report.log").writeText("SIGABRT")
        if (firstFrame) File(dir, "first-frame").writeText("presented")
        if (normalExit) File(dir, "normal-exit").writeText("")
        if (userExit) File(dir, "user-exit").writeText("")
    }
}
