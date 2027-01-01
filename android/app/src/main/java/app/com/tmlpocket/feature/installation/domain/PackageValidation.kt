package app.com.tmlpocket.feature.installation.domain

import java.io.File
import java.io.IOException

internal data class PackageLayout(
    val root: File, val content: File, val version: String, val fromSteamLibrary: Boolean = false,
)

internal data class PackageTreeEntry(val path: String, val directory: Boolean, val size: Long)

internal sealed interface PackageTreeScanResult {
    data class Ok(val entries: List<PackageTreeEntry>) : PackageTreeScanResult
    data class Failure(val message: String) : PackageTreeScanResult
}

internal interface PackageTreeScanner {
    fun scan(root: File): PackageTreeScanResult?
}

internal object PackageTreeScannerRegistry {
    @Volatile var instance: PackageTreeScanner? = null
}

internal fun validatePackage(
    kind: PackageKind, directory: File, inputs: PackageStatusCache.Inputs? = null,
    cancelled: () -> Boolean = { false }, scanner: PackageTreeScanner? = null,
    validateFiles: ((List<File>) -> Unit)? = null,
): PackageLayout {
    if (!directory.isDirectory) throw IOException("Package directory is missing")
    val activeScanner = scanner ?: PackageTreeScannerRegistry.instance
    if (inputs == null && validateFiles == null && activeScanner != null) {
        checkCancelled(cancelled)
        when (val scan = activeScanner.scan(directory)) {
            null -> Unit
            is PackageTreeScanResult.Failure -> throw IOException(scan.message)
            is PackageTreeScanResult.Ok -> {
                val layout = validateScannedPackage(kind, directory, scan.entries)
                checkCancelled(cancelled)
                return layout
            }
        }
    }
    // Metadata and archive contents cannot nominate paths outside the package.
    val files =
        directory
            .walkTopDown()
            .onEnter {
                rejectLink(it)
                inputs?.watch(it)
                true
            }
            .onFail { _, error -> throw error }
            .asSequence()
            .onEachIndexed { index, _ ->
                if (index % 128 == 0) checkCancelled(cancelled)
                if (validateFiles != null && index >= 100_000) throw IOException("Oversized installation")
            }
            .toList()
    files.forEach { rejectLink(it) }
    validateFiles?.invoke(files)
    inputs?.watchPackageFiles(files)
    if (kind != PackageKind.TMODLOADER) {
        val contents =
            files.filter { it.isDirectory && it.name == "Content" && validContent(it, inputs) }
        val content =
            when {
                contents.size == 1 -> contents.single()
                contents.isEmpty() && validContent(directory, inputs) -> directory
                else ->
                    throw IOException(
                        "Terraria ZIP must contain one Content directory with Images resources"
                    )
            }
        val root = if (content == directory) directory else requireNotNull(content.parentFile)
        if (kind == PackageKind.MOBILE_TERRARIA) {
            val report = readJson(requiredFile(root, "conversion-report.json"))
            check(report.optBoolean("complete") && report.getJSONArray("missing").length() == 0 &&
                report.getInt("required_files") == files.count { it.isFile && it.toPath().startsWith(content.toPath()) }) {
                "Terraria PE asset conversion is incomplete."
            }
            for (name in listOf("Wave Bank.xwb", "Sound Bank.xsb", "TerrariaMusic.xgs")) requiredFile(content, name)
        }
        return PackageLayout(root, content, PackageVersionReader.terraria(root, files))
    }

    val assemblies =
        files.filter { it.isFile && it.name == "tModLoader.dll" && it.length() > 0 }
    if (assemblies.size != 1)
        throw IOException("ZIP must contain one modern tModLoader.dll installation")
    val root = requireNotNull(assemblies.single().parentFile)
    val deps = readJson(requiredFile(root, "tModLoader.deps.json"))
    val runtime =
        readJson(requiredFile(root, "tModLoader.runtimeconfig.json"))
            .getJSONObject("runtimeOptions")
    val frameworks = buildList {
        runtime.optJSONObject("framework")?.let { add(it) }
        runtime.optJSONArray("frameworks")?.let { array ->
            for (index in 0 until array.length()) add(array.getJSONObject(index))
        }
    }
    if (
        frameworks.none {
            it.optString("name") == "Microsoft.NETCore.App" &&
                (it.optString("version").substringBefore('.').toIntOrNull() ?: 0) >= 6
        }
    )
        throw IOException(
            "tModLoader requires a modern Microsoft.NETCore.App runtime configuration"
        )

    val targetName = deps.getJSONObject("runtimeTarget").getString("name")
    val target = deps.getJSONObject("targets").getJSONObject(targetName)
    val libraries = deps.getJSONObject("libraries")
    val libraryFiles =
        files
            .filter {
                it.isFile &&
                    it.length() > 0 &&
                    it.toPath().startsWith(File(root, "Libraries").toPath())
            }
            .groupBy { it.name }
    var foundFna = false
    var detectedVersion = "Imported tModLoader"
    for (library in target.keys()) {
        if (library.startsWith("tModLoader/", ignoreCase = true)) {
            detectedVersion = library.substringAfter('/')
        }
        val entry = target.getJSONObject(library)
        val assets = entry.optJSONObject("runtime") ?: continue
        for (asset in assets.keys()) {
            if (!asset.endsWith(".dll", ignoreCase = true)) continue
            val libraryPath = libraries.optJSONObject(library)?.optString("path").orEmpty()
            val candidates =
                listOf(
                    asset,
                    "Libraries/$asset",
                    "$libraryPath/$asset",
                    "Libraries/$libraryPath/$asset",
                    "Libraries/$library/$asset",
                )
            val resolved =
                candidates
                    .asSequence()
                    .mapNotNull { safeAsset(root, it) }
                    .firstOrNull { it.isFile && it.length() > 0 }
                    // tML relocates flat project/reference assets into Libraries/Name/Version.
                    // FNA.Reference and FNA may both describe the same shipped FNA.dll.
                    ?: (if (
                        !asset.contains('/') && !asset.contains('\\') && !asset.contains(':')
                    )
                        libraryFiles[asset]?.singleOrNull()
                    else null)
                    ?: throw IOException("tModLoader managed dependency is missing: $asset")
            if (resolved.name.equals("FNA.dll", ignoreCase = true)) foundFna = true
        }
    }
    // Some releases ship FNA outside the runtime asset list.
    if (!foundFna)
        foundFna =
            files.any {
                it.isFile &&
                    it.name == "FNA.dll" &&
                    it.length() > 0 &&
                    (it.parentFile == root ||
                        it.toPath().startsWith(File(root, "Libraries/FNA").toPath()))
            }
    if (!foundFna) throw IOException("tModLoader managed FNA.dll is missing")
    val content = File(root, "Content")
    val resource = content.walkTopDown().firstOrNull { it.isFile && it.length() > 0 }
    if (!content.isDirectory || resource == null) {
        throw IOException("tModLoader Content resources are missing")
    }
    inputs?.watch(resource)
    return PackageLayout(root, content, PackageVersionReader.tml(assemblies.single(), detectedVersion))
}

private fun validContent(directory: File, inputs: PackageStatusCache.Inputs?) =
    File(directory, "Images").let { images ->
        images.isDirectory &&
            images.walkTopDown().any {
                if (!it.isFile || !it.extension.equals("xnb", true)) return@any false
                inputs?.watch(it)
                it.length() > 0
            }
    }

private fun validateScannedPackage(
    kind: PackageKind,
    directory: File,
    entries: List<PackageTreeEntry>,
): PackageLayout {
    val files = entries.filter { !it.directory }
    val byPath = files.associateBy { it.path }
    val dirs = entries.filter { it.directory }.mapTo(hashSetOf()) { it.path }
    if (kind != PackageKind.TMODLOADER) {
        fun hasContentImage(contentPath: String): Boolean {
            val images = joinPath(contentPath, "Images")
            if (images !in dirs) return false
            val prefix = if (images.isEmpty()) "" else "$images/"
            return files.any {
                it.path.startsWith(prefix) &&
                    it.path.substringAfterLast('/').endsWith(".xnb", ignoreCase = true) &&
                    it.size > 0
            }
        }
        val contents = entries.mapNotNull { entry ->
            if (!entry.directory || entry.path.substringAfterLast('/') != "Content") return@mapNotNull null
            entry.path.takeIf(::hasContentImage)
        }
        val contentPath = when {
            contents.size == 1 -> contents.single()
            contents.isEmpty() && hasContentImage("") -> ""
            else -> throw IOException("Terraria ZIP must contain one Content directory with Images resources")
        }
        val rootPath = if (contentPath.isEmpty()) "" else contentPath.substringBeforeLast('/', "")
        val root = if (rootPath.isEmpty()) directory else File(directory, rootPath)
        val content = if (contentPath.isEmpty()) directory else File(directory, contentPath)
        if (kind == PackageKind.MOBILE_TERRARIA) {
            val report = readJson(requiredFile(root, "conversion-report.json"))
            val contentPrefix = if (contentPath.isEmpty()) "" else "$contentPath/"
            val actualFiles = files.count { it.path.startsWith(contentPrefix) }
            check(report.optBoolean("complete") && report.getJSONArray("missing").length() == 0 &&
                report.getInt("required_files") == actualFiles) {
                "Terraria PE asset conversion is incomplete."
            }
            for (name in listOf("Wave Bank.xwb", "Sound Bank.xsb", "TerrariaMusic.xgs")) {
                val path = joinPath(contentPath, name)
                val entry = byPath[path]
                if (entry == null || entry.size <= 0) {
                    throw IOException("tModLoader package is missing $name")
                }
            }
        }
        val versionFiles = files.filter {
            it.path.substringAfterLast('/') in setOf("Terraria.exe", "Terraria.dll", "TerrariaServer.exe", "gameinfo")
        }.map { File(directory, it.path) }
        return PackageLayout(root, content, PackageVersionReader.terraria(root, versionFiles))
    }

    val assemblies = files.filter { it.path.substringAfterLast('/') == "tModLoader.dll" && it.size > 0 }
    if (assemblies.size != 1) throw IOException("ZIP must contain one modern tModLoader.dll installation")
    val assembly = assemblies.single()
    val rootPath = assembly.path.substringBeforeLast('/', "")
    val root = if (rootPath.isEmpty()) directory else File(directory, rootPath)
    val deps = readJson(requiredFile(root, "tModLoader.deps.json"))
    val runtime = readJson(requiredFile(root, "tModLoader.runtimeconfig.json")).getJSONObject("runtimeOptions")
    val frameworks = buildList {
        runtime.optJSONObject("framework")?.let { add(it) }
        runtime.optJSONArray("frameworks")?.let { array ->
            for (index in 0 until array.length()) add(array.getJSONObject(index))
        }
    }
    if (frameworks.none {
            it.optString("name") == "Microsoft.NETCore.App" &&
                (it.optString("version").substringBefore('.').toIntOrNull() ?: 0) >= 6
        }) {
        throw IOException("tModLoader requires a modern Microsoft.NETCore.App runtime configuration")
    }
    val targetName = deps.getJSONObject("runtimeTarget").getString("name")
    val target = deps.getJSONObject("targets").getJSONObject(targetName)
    val libraries = deps.getJSONObject("libraries")
    val librariesPrefix = joinPath(rootPath, "Libraries") + "/"
    val libraryFiles = files
        .filter { it.path.startsWith(librariesPrefix) && it.size > 0 }
        .groupBy { it.path.substringAfterLast('/') }
    var foundFna = false
    var detectedVersion = "Imported tModLoader"
    for (library in target.keys()) {
        if (library.startsWith("tModLoader/", ignoreCase = true)) {
            detectedVersion = library.substringAfter('/')
        }
        val entry = target.getJSONObject(library)
        val assets = entry.optJSONObject("runtime") ?: continue
        for (asset in assets.keys()) {
            if (!asset.endsWith(".dll", ignoreCase = true)) continue
            val libraryPath = libraries.optJSONObject(library)?.optString("path").orEmpty()
            val candidates = listOf(
                asset,
                "Libraries/$asset",
                "$libraryPath/$asset",
                "Libraries/$libraryPath/$asset",
                "Libraries/$library/$asset",
            )
            var resolved: PackageTreeEntry? = null
            for (candidate in candidates) {
                val full = safeScannedPath(rootPath, candidate) ?: continue
                val found = byPath[full]
                if (found != null && found.size > 0) {
                    resolved = found
                    break
                }
            }
            if (resolved == null &&
                !asset.contains('/') && !asset.contains('\\') && !asset.contains(':')) {
                resolved = libraryFiles[asset]?.singleOrNull()
            }
            val actual = resolved ?: throw IOException("tModLoader managed dependency is missing: $asset")
            if (actual.path.substringAfterLast('/').equals("FNA.dll", ignoreCase = true)) foundFna = true
        }
    }
    if (!foundFna) {
        foundFna = files.any { entry ->
            entry.size > 0 && entry.path.substringAfterLast('/') == "FNA.dll" &&
                (entry.path.substringBeforeLast('/', "") == rootPath ||
                    entry.path.startsWith(joinPath(rootPath, "Libraries/FNA") + "/"))
        }
    }
    if (!foundFna) throw IOException("tModLoader managed FNA.dll is missing")
    val contentPath = joinPath(rootPath, "Content")
    val content = File(directory, contentPath)
    val contentPrefix = "$contentPath/"
    val hasResource = files.any { it.path.startsWith(contentPrefix) && it.size > 0 }
    if (contentPath !in dirs || !hasResource) {
        throw IOException("tModLoader Content resources are missing")
    }
    return PackageLayout(
        root,
        content,
        PackageVersionReader.tml(File(directory, assembly.path), detectedVersion),
    )
}

private fun joinPath(base: String, child: String): String =
    if (base.isEmpty()) child else "$base/$child"

private fun safeScannedPath(rootPath: String, path: String): String? {
    if (path.isBlank() || path.startsWith('/') || path.contains('\\') || path.contains(':')) return null
    val parts = path.split('/')
    if (parts.any { it == ".." }) return null
    val normalized = parts.filter { it.isNotEmpty() && it != "." }.joinToString("/")
    if (normalized.isEmpty()) return null
    return joinPath(rootPath, normalized)
}

private fun safeAsset(root: File, path: String): File? {
    if (path.isBlank() || path.startsWith('/') || path.contains('\\') || path.contains(':'))
        return null
    if (path.split('/').any { it == ".." }) return null
    return File(root, path).takeIf {
        it.canonicalFile.toPath().startsWith(root.canonicalFile.toPath())
    }
}

private fun requiredFile(root: File, name: String) =
    File(root, name).also {
        if (!it.isFile || it.length() == 0L)
            throw IOException("tModLoader package is missing $name")
    }
