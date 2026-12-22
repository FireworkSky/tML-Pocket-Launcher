package app.com.tmlpocket.feature.installation.platform

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedInstallResetTest {
    @get:Rule val folder = TemporaryFolder()
    private val shared get() = File(folder.root, "shared")
    private val privateRoot get() = File(folder.root, "private")

    private fun prepare(
        alreadyShared: Boolean = false,
        stopped: Boolean = true,
        packageName: String = "app.com.tmlpocket",
        cancelled: () -> Boolean = { false },
    ) {
        SharedGameMigration.prepare(privateRoot, shared, cancelled, alreadyShared, packageName) { stopped }
    }

    private fun write(root: File, name: String, contents: String = name) = File(root, name).apply {
        parentFile!!.mkdirs()
        writeText(contents)
    }

    @Test fun freshInstallRetainsOnlySavesAndModPackagesInEveryInstance() {
        prepare()
        val instances = GameInstances(shared)
        val custom = instances.create("Second", null, JSONObject().put("rendererPlugin", "custom")).getString("id")
        val kept = listOf("Players/A.plr", "Players/A.tplr", "Players/A/1.map", "Worlds/B.wld", "Worlds/B.twld", "Mods/Example.tmod")
        val removed = listOf(
            "MobileControls.json", "ModConfigs/MobileJoystick_MobileJoystickConfig.json", "config.json",
            "input profiles.json", "Mods/enabled.json", "Mods/Example/options.json", "ResourcePacks/a.zip",
            "ConfigBackups/old/config.json", "Logs/client.log", "PerfConfig.json", "mobile-control-texture-source.txt",
        )
        val roots = listOf(GameInstances.DEFAULT, custom).map { id ->
            instances.select(id)
            instances.userData().also { dir -> (kept + removed).forEach { write(dir, it, id + it) } }
        }
        write(shared, "backups/default/old.zip")
        val packages = listOf("games/old/data", "installed-packages.json", ".package-install-transaction.json")
        packages.forEach { write(shared, it) }
        prepare()
        assertTrue(SharedGameMigration.isManaged(shared.toPath()))
        assertFalse(File(shared, "backups").exists())
        packages.forEach { assertFalse(it, File(shared, it).exists()) }
        assertEquals(GameInstances.DEFAULT, instances.activeId())
        for ((index, id) in listOf(GameInstances.DEFAULT, custom).withIndex()) {
            instances.select(id)
            assertEquals(0, instances.preferences().length())
            assertEquals(roots[index], instances.userData())
            kept.forEach { assertEquals(id + it, File(roots[index], it).readText()) }
            removed.forEach { assertFalse(it, File(roots[index], it).exists()) }
        }
    }

    @Test fun updatesFirstMigrationAndFolderRecognitionKeepSettings() {
        write(privateRoot, "userdata/MobileControls.json")
        prepare()
        val profile = File(shared, "userdata/MobileControls.json")
        assertTrue(profile.isFile)
        prepare(alreadyShared = true, stopped = false)
        assertTrue(profile.isFile)
        Files.delete(shared.toPath().resolve(".tml-pocket-storage"))
        prepare()
        assertTrue(profile.isFile)
    }

    @Test fun runningGameAndCancellationLeaveProfilesAloneAndAllowRetry() {
        prepare()
        val profile = write(shared, "userdata/MobileControls.json", """{"EnableTouchInput":false}""")
        assertThrows(IllegalStateException::class.java) { prepare(stopped = false) }
        assertThrows(CancellationException::class.java) { prepare { true } }
        assertTrue(profile.exists())
        prepare()
        assertFalse(profile.exists())
        prepare()
        assertTrue(File(shared, "userdata/Mods").isDirectory)
    }

    @Test fun anotherBuildCannotResetTheOwnersSettings() {
        prepare()
        val profile = write(shared, "userdata/config.json")
        prepare(packageName = "app.com.tmlpocket.preview")
        assertTrue(profile.isFile)
        write(shared, ".tml-pocket-storage", "")
        prepare(packageName = "app.com.tmlpocket.preview")
        assertTrue(profile.isFile)
        prepare()
        assertFalse(profile.exists())
    }

    @Test fun unrecognizedMarkerDoesNotAuthorizeCleanup() {
        prepare()
        val profile = write(shared, "userdata/config.json")
        write(shared, ".tml-pocket-storage", "unknown")
        prepare()
        assertTrue(profile.isFile)
    }

    @Test fun cancellationDuringRecoveryDoesNotRemoveSettingsAndCanBeRetried() {
        prepare()
        GameInstances(shared).create("Second", null, JSONObject())
        val profile = write(shared, "userdata/config.json")
        var polls = 0
        assertThrows(CancellationException::class.java) { prepare { ++polls == 3 } }
        assertTrue(profile.exists())
        prepare()
        assertFalse(profile.exists())
    }

    @Test fun invalidSaveRootStopsCleanupBeforeAnyInstanceIsChanged() {
        prepare()
        val profile = write(shared, "userdata/config.json")
        val instances = GameInstances(shared)
        instances.select(instances.create("Second", null, JSONObject()).getString("id"))
        write(instances.userData(), "Players")
        assertThrows(IllegalArgumentException::class.java) { prepare() }
        assertTrue(profile.exists())
    }
}
