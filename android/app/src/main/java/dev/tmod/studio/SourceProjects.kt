package dev.tmod.studio

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import app.com.tmlpocket.feature.installation.platform.GameStorage
import app.com.tmlpocket.feature.mods.GitHubModReleases
import app.com.tmlpocket.feature.mods.GitHubTokenStore
import java.io.File
import java.nio.file.Files

internal class SourceProjects(private val context: Context) {
    private val root = File(GameStorage(context).userData(), "ModSources")
    private val workspace = Workspace(context)
    private val githubPrefs = context.applicationContext.getSharedPreferences("studio-github-sources", Context.MODE_PRIVATE)

    private fun directory(): File {
        check(!Files.isSymbolicLink(root.toPath()) && (root.isDirectory || root.mkdirs())) { "Cannot access ModSources for this instance" }
        return root
    }

    fun list(): List<File> = requireNotNull(directory().listFiles()) { "Could not read the source folder" }
        .filter { !it.name.startsWith('.') && !Files.isSymbolicLink(it.toPath()) && File(it, "build.txt").isFile }
        .sortedBy { it.name.lowercase() }

    fun create(name: String) {
        require(name.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}"))) { "Start the name with a letter or underscore and use only letters, digits and underscores." }
        publish(name) { workspace.scaffold(it, name) }
    }

    fun import(uri: Uri) {
        val source = requireNotNull(DocumentFile.fromTreeUri(context, uri))
        require(source.findFile("build.txt")?.isFile == true) { "Select a source folder containing build.txt" }
        publish(requireNotNull(source.name)) { workspace.copyTree(source, it) }
    }

    fun importFromGitHub(urlOrRepo: String, cancelled: () -> Boolean = { false }): String {
        val repoFull = GitHubModReleases.parseRepository(urlOrRepo).fullName
        val token = GitHubTokenStore(context).readToken()
        val staging = Files.createTempDirectory(context.cacheDir.toPath(), "gh-source-").toFile()
        try {
            val (projectName, projectDir) = GitHubModReleases.downloadSourceArchive(urlOrRepo, staging, token = token, cancelled = cancelled)
            publish(projectName) { dest ->
                workspace.copyTree(DocumentFile.fromFile(projectDir), dest)
            }
            saveGitHubRepo(File(directory(), projectName), repoFull)
            return projectName
        } finally {
            staging.deleteRecursively()
        }
    }

    fun syncFromGitHub(existingDir: File, urlOrRepo: String, cancelled: () -> Boolean = { false }): String {
        val parent = directory()
        val target = existingDir.canonicalFile
        require(target.parentFile?.canonicalFile == parent.canonicalFile && target.isDirectory && !Files.isSymbolicLink(target.toPath())) {
            "Invalid source project folder."
        }
        val repoFull = GitHubModReleases.parseRepository(urlOrRepo).fullName
        val token = GitHubTokenStore(context).readToken()
        val staging = Files.createTempDirectory(context.cacheDir.toPath(), "gh-sync-").toFile()
        val temp = Files.createTempDirectory(parent.toPath(), ".sync-").toFile()
        val backup = File(parent, ".backup-${target.name}-${System.currentTimeMillis()}")
        try {
            val (_, projectDir) = GitHubModReleases.downloadSourceArchive(urlOrRepo, staging, token = token, cancelled = cancelled)
            workspace.copyTree(DocumentFile.fromFile(projectDir), DocumentFile.fromFile(temp))
            check(File(temp, "build.txt").isFile) { "Missing project build.txt" }
            Files.move(target.toPath(), backup.toPath())
            try {
                Files.move(temp.toPath(), target.toPath())
                backup.deleteRecursively()
            } catch (moveErr: Throwable) {
                if (!target.exists() && backup.exists()) {
                    runCatching { Files.move(backup.toPath(), target.toPath()) }
                }
                throw moveErr
            }
            saveGitHubRepo(target, repoFull)
            return target.name
        } finally {
            staging.deleteRecursively()
            temp.deleteRecursively()
        }
    }

    fun githubRepoFor(projectDir: File): String {
        val saved = githubPrefs.getString(repoKey(projectDir), "").orEmpty().trim()
        if (saved.isNotEmpty()) return saved
        return runCatching {
            val buildTxt = File(projectDir, "build.txt")
            if (!buildTxt.isFile || buildTxt.length() > 64 * 1024) return@runCatching ""
            buildTxt.useLines { lines ->
                lines.map { it.trim() }
                    .firstOrNull { it.startsWith("homepage", ignoreCase = true) && '=' in it }
                    ?.substringAfter('=')
                    ?.trim()
                    ?.takeIf { it.contains("github.com", ignoreCase = true) }
                    ?.let { GitHubModReleases.tryParseRepository(it)?.fullName }
                    .orEmpty()
            }
        }.getOrDefault("")
    }

    private fun saveGitHubRepo(projectDir: File, repoFull: String) {
        githubPrefs.edit().putString(repoKey(projectDir), repoFull).apply()
    }

    private fun repoKey(projectDir: File): String =
        runCatching { projectDir.canonicalPath }.getOrDefault(projectDir.absolutePath)

    private fun publish(name: String, fill: (DocumentFile) -> Unit) {
        require(name.isNotBlank() && !name.startsWith('.') && name.none { it == '/' || it == '\\' || it.code < 32 }) { "Invalid project folder name" }
        val parent = directory()
        val dest = File(parent, name)
        check(!dest.exists()) { "A project with that name already exists in this instance." }
        val temp = Files.createTempDirectory(parent.toPath(), ".import-").toFile()
        try {
            fill(DocumentFile.fromFile(temp))
            check(File(temp, "build.txt").isFile) { "Missing project build.txt" }
            Files.move(temp.toPath(), dest.toPath())
        } finally {
            temp.deleteRecursively()
        }
    }
}
