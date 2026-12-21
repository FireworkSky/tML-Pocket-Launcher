package app.com.tmlpocket.feature.installation.domain

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SaveBackupRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun backupAndRestoreFlushDirectoriesWithoutReplacingUnrelatedUserData() {
        val data = temporary.newFolder("data")
        val backups = temporary.newFolder("backups")
        val player = File(data, "Players/Player.plr").apply { parentFile!!.mkdirs(); writeText("original") }
        val other = File(data, "preferences.json").apply { writeText("unchanged") }
        val flushed = mutableSetOf<File>()
        val repository = SaveBackupRepository(data, backups) { directory ->
            assertTrue(Files.isDirectory(directory))
            flushed.add(directory.toFile().canonicalFile)
        }
        val id = repository.create().getString("id")
        assertTrue(backups.canonicalFile in flushed)
        player.writeText("newer")
        repository.restore(id)
        assertEquals("original", player.readText())
        assertEquals("unchanged", other.readText())
        assertTrue(data.canonicalFile in flushed)
    }

    @Test fun directorySyncFailureIsReportedAndPreservesLiveSaves() {
        val data = temporary.newFolder("data")
        val player = File(data, "Players/Player.plr").apply { parentFile!!.mkdirs(); writeText("original") }
        val failure = IOException("simulated sync failure")
        val repository = SaveBackupRepository(data, temporary.newFolder("backups")) { throw failure }
        val error = assertThrows(IllegalStateException::class.java) { repository.create() }
        assertSame(failure, error.cause)
        assertEquals("original", player.readText())
    }
}
