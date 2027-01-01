package app.com.tmlpocket.feature.installation.domain

import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackageValidationCompactTest {
    @get:Rule val temp = TemporaryFolder()

    private val scanner = object : PackageTreeScanner {
        override fun scan(root: File): PackageTreeScanResult? {
            val entries = root.walkTopDown().filter { it != root }.map { file ->
                val relative = file.relativeTo(root).invariantSeparatorsPath
                if (file.isDirectory) PackageTreeEntry(relative, true, 0)
                else PackageTreeEntry(relative, false, file.length())
            }.toList()
            return PackageTreeScanResult.Ok(entries)
        }
    }

    private fun tmlPackage(): File {
        val root = temp.newFolder("tml")
        File(root, "Libraries/Name/1").mkdirs()
        File(root, "Libraries/Name/1/Name.dll").writeText("library")
        File(root, "Content").mkdirs()
        File(root, "Content/asset").writeText("texture")
        File(root, "tModLoader.dll").writeText("assembly")
        File(root, "FNA.dll").writeText("FNA")
        File(root, "tModLoader.runtimeconfig.json").writeText(
            """{"runtimeOptions":{"framework":{"name":"Microsoft.NETCore.App","version":"10.0.0"}}}"""
        )
        File(root, "tModLoader.deps.json").writeText(
            """{"runtimeTarget":{"name":"net10.0"},"targets":{"net10.0":{"Name/1":{"runtime":{"Name.dll":{}}}}},"libraries":{}}"""
        )
        return root
    }

    @Test
    fun compactScannerMatchesKotlinValidationForDesktopAndMobilePackages() {
        val desktop = temp.newFolder("desktop")
        File(desktop, "Content/Images").mkdirs()
        File(desktop, "Content/Images/Player.xnb").writeText("texture")
        File(desktop, "launcher-package.json").writeText(
            """{"format":1,"appId":105600,"version":"1.4.4.9"}"""
        )
        val desktopLegacy = validatePackage(PackageKind.TERRARIA_GOG, desktop)
        val desktopCompact = validatePackage(PackageKind.TERRARIA_GOG, desktop, scanner = scanner)
        assertEquals(desktopLegacy, desktopCompact)

        val mobile = temp.newFolder("mobile")
        File(mobile, "Content/Images").mkdirs()
        for (name in listOf("Images/Player.xnb", "Wave Bank.xwb", "Sound Bank.xsb", "TerrariaMusic.xgs")) {
            File(File(mobile, "Content"), name).writeText("asset")
        }
        File(mobile, "conversion-report.json").writeText(
            JSONObject().put("complete", true).put("required_files", 4)
                .put("missing", org.json.JSONArray()).toString()
        )
        val mobileLegacy = validatePackage(PackageKind.MOBILE_TERRARIA, mobile)
        val mobileCompact = validatePackage(PackageKind.MOBILE_TERRARIA, mobile, scanner = scanner)
        assertEquals(mobileLegacy, mobileCompact)
    }

    @Test
    fun compactScannerRejectsMissingDependencyAndSymlinkFailures() {
        val root = tmlPackage()
        val baseline = validatePackage(PackageKind.TMODLOADER, root, scanner = scanner)
        assertEquals(PackageVersionReader.UNKNOWN_TML, baseline.version)
        File(root, "FNA.dll").delete()
        val failure = runCatching { validatePackage(PackageKind.TMODLOADER, root, scanner = scanner) }
        assertTrue(failure.isFailure)
        val symlinkScanner = object : PackageTreeScanner {
            override fun scan(root: File): PackageTreeScanResult =
                PackageTreeScanResult.Failure("Symbolic links are unsupported in package storage: ${root.path}/bad")
        }
        val rejected = runCatching { validatePackage(PackageKind.TMODLOADER, root, scanner = symlinkScanner) }
        assertTrue(rejected.isFailure)
    }
}
