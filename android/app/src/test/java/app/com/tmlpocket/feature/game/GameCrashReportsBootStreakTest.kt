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
        assertEquals(2, GameCrashReports.failedBootStreak(root))
    }

    @Test fun `first frame breaks the streak`() {
        val root = tmp.newFolder("game-crashes")
        session(root, started = 1, failed = true)
        session(root, started = 2, failed = false, firstFrame = true)
        assertEquals(0, GameCrashReports.failedBootStreak(root))
    }

    @Test fun `normal exit breaks the streak`() {
        val root = tmp.newFolder("game-crashes")
        session(root, started = 1, failed = true)
        session(root, started = 2, failed = false, normalExit = true)
        assertEquals(0, GameCrashReports.failedBootStreak(root))
    }

    @Test fun `user exit breaks the streak`() {
        val root = tmp.newFolder("game-crashes")
        session(root, started = 1, failed = true)
        session(root, started = 2, failed = false, userExit = true)
        assertEquals(0, GameCrashReports.failedBootStreak(root))
    }

    @Test fun `session without report log is skipped not counted`() {
        val root = tmp.newFolder("game-crashes")
        session(root, started = 1, failed = true)
        session(root, started = 2, failed = true)
        session(root, started = 3, failed = false)
        assertEquals(2, GameCrashReports.failedBootStreak(root))
    }

    @Test fun `empty or missing directory returns zero`() {
        assertEquals(0, GameCrashReports.failedBootStreak(File(tmp.root, "nope")))
        assertEquals(0, GameCrashReports.failedBootStreak(tmp.newFolder("empty")))
    }

    @Test fun `non session directories are ignored`() {
        val root = tmp.newFolder("game-crashes")
        File(root, "not-a-session").mkdirs()
        assertEquals(0, GameCrashReports.failedBootStreak(root))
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
        File(dir, "stage").writeText("content [E-040]")
        if (failed) File(dir, "report.log").writeText("SIGABRT")
        if (firstFrame) File(dir, "first-frame").writeText("presented")
        if (normalExit) File(dir, "normal-exit").writeText("")
        if (userExit) File(dir, "user-exit").writeText("")
    }
}
