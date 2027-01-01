package app.com.tmlpocket.feature.mods

import app.com.tmlpocket.feature.releases.LauncherRelease
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import org.json.JSONArray
import org.json.JSONObject

/**
 * Fetches mod releases, downloads `.tmod` / `.zip` assets, checks opt-in updates,
 * and imports `ModSources/` repositories directly from GitHub without Steam Workshop.
 */
internal object GitHubModReleases {
    internal const val MAX_ASSET_DOWNLOAD_BYTES = 512L * 1024L * 1024L
    internal const val MAX_SOURCE_ARCHIVE_BYTES = 256L * 1024L * 1024L
    private const val MAX_ARCHIVE_ENTRIES = 20_000
    private const val PER_PAGE = 30
    private const val MAX_CACHE_ENTRIES = 64

    private val ownerRegex = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})$")
    private val repoRegex = Regex("^[A-Za-z0-9._-]{1,100}$")
    private val projectNameRegex = Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")

    internal data class RepoRef(
        val owner: String,
        val repo: String,
        val pinnedTag: String = "",
        val pinnedBranch: String = "",
    ) {
        val fullName: String get() = "$owner/$repo"
        val htmlUrl: String get() = "https://github.com/$owner/$repo"
    }

    private data class CachedPage(
        val etag: String,
        val payload: String,
        val hasMore: Boolean,
    )

    private val etagCache = ConcurrentHashMap<String, CachedPage>()

    internal fun downloadAcceptHeader(host: String?, apiAssetBinary: Boolean = false): String =
        when {
            host?.trim().equals("api.github.com", ignoreCase = true) && apiAssetBinary -> "application/octet-stream"
            host?.trim().equals("api.github.com", ignoreCase = true) -> "application/vnd.github+json"
            else -> "*/*"
        }

    internal fun isLoaderCompatible(candidate: String, active: String?): Boolean {
        val activeClean = active?.trim().orEmpty()
        if (activeClean.isEmpty()) return true
        fun parsed(value: String?): Long? {
            val numeric = value?.trim()?.removePrefix("tModLoader ")?.removePrefix("v") ?: return null
            if (!numeric.matches(Regex("[0-9]{1,4}(?:\\.[0-9]{1,4}){1,3}"))) return null
            return versionKey(numeric)
        }
        fun stream(v: Long) = when {
            v < versionKey("0.12") -> 1
            v < versionKey("2022.10") -> 2
            v < versionKey("2023.3.85") -> 0
            else -> 3
        }
        val built = parsed(candidate) ?: return false
        val target = parsed(activeClean) ?: return true
        return stream(target) != 0 && stream(built) == stream(target) && built <= target
    }

    internal fun isAllowedDownloadHost(host: String?): Boolean {
        val lower = host?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return LauncherRelease.isAllowedGitHubHost(lower) ||
            lower == "codeload.github.com" ||
            lower == "release-assets.githubusercontent.com"
    }

    /** Returns null if `raw` does not look like a GitHub URL or `owner/repo` slug. */
    fun tryParseRepository(raw: String): RepoRef? = runCatching { parseRepository(raw) }.getOrNull()

    /**
     * Parses `owner/repo`, `https://github.com/owner/repo`, `/releases/tag/<tag>`,
     * `/releases/download/<tag>/<file>`, or `/tree/<branch>`.
     */
    fun parseRepository(raw: String): RepoRef {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "Enter a GitHub repository URL or owner/repo." }

        val segments: List<String> = if ("://" in trimmed || trimmed.startsWith("github.com/", ignoreCase = true) || trimmed.startsWith("www.github.com/", ignoreCase = true)) {
            val normalized = if ("://" in trimmed) trimmed else "https://$trimmed"
            val uri = runCatching { URI(normalized) }.getOrElse {
                throw IllegalArgumentException("Invalid GitHub repository URL.")
            }
            val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
            require(scheme == "https" || scheme == "http") { "Invalid GitHub repository URL." }
            val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
            require(host == "github.com" || host == "www.github.com") { "Enter a github.com repository URL or owner/repo." }
            uri.rawPath.orEmpty().split('/').filter(String::isNotBlank)
        } else {
            require(!trimmed.contains(' ') && !trimmed.contains('\\')) { "Enter a GitHub repository URL or owner/repo." }
            val clean = trimmed.substringBefore('?').substringBefore('#').trim('/')
            clean.split('/').filter(String::isNotBlank)
        }

        require(segments.size >= 2) { "Enter a GitHub repository URL or owner/repo." }
        val owner = decodeSegment(segments[0])
        val repo = decodeSegment(segments[1]).removeSuffix(".git")
        require(ownerRegex.matches(owner)) { "Invalid GitHub repository owner." }
        require(repo != "." && repo != ".." && repoRegex.matches(repo)) { "Invalid GitHub repository name." }

        var pinnedTag = ""
        var pinnedBranch = ""
        if (segments.size >= 4 && segments[2].equals("releases", ignoreCase = true) && segments[3].equals("tag", ignoreCase = true)) {
            pinnedTag = segments.drop(4).joinToString("/") { decodeSegment(it) }.trim()
        } else if (segments.size >= 5 && segments[2].equals("releases", ignoreCase = true) && segments[3].equals("download", ignoreCase = true)) {
            pinnedTag = decodeSegment(segments[4]).trim()
        } else if (segments.size >= 4 && segments[2].equals("tree", ignoreCase = true)) {
            pinnedBranch = segments.drop(3).joinToString("/") { decodeSegment(it) }.trim()
        }
        return RepoRef(owner = owner, repo = repo, pinnedTag = pinnedTag, pinnedBranch = pinnedBranch)
    }

    private fun decodeSegment(segment: String): String =
        runCatching { URLDecoder.decode(segment, Charsets.UTF_8.name()) }.getOrDefault(segment)

    fun fetchReleases(
        rawOrOwnerRepo: String,
        page: Int = 1,
        forceRefresh: Boolean = false,
        token: String? = null,
        cancelled: () -> Boolean = { false },
    ): JSONObject {
        val ref = parseRepository(rawOrOwnerRepo)
        val safePage = page.coerceIn(1, 20)
        val authFlag = if (token.isNullOrBlank()) "anon" else "auth"
        val apiUrl = "https://api.github.com/repos/${ref.owner}/${ref.repo}/releases?per_page=$PER_PAGE&page=$safePage"
        val cacheKey = "${ref.owner.lowercase(Locale.ROOT)}/${ref.repo.lowercase(Locale.ROOT)}:$safePage:$authFlag"
        val cached = if (forceRefresh) null else etagCache[cacheKey]

        val (rawArray, hasMore) = fetchJsonArray(apiUrl, cacheKey, cached, token, cancelled)
        val parsedReleases = parseReleasesArray(rawArray, ref)

        // If the user pasted a specific /releases/tag/<tag> link that isn't on page 1, fetch that tag directly.
        if (safePage == 1 && ref.pinnedTag.isNotEmpty() &&
            parsedReleases.none { it.optString("tag").equals(ref.pinnedTag, ignoreCase = true) }
        ) {
            val encodedTag = URLEncoder.encode(ref.pinnedTag, Charsets.UTF_8.name()).replace("+", "%20")
            val tagUrl = "https://api.github.com/repos/${ref.owner}/${ref.repo}/releases/tags/$encodedTag"
            runCatching {
                val single = fetchJsonObject(tagUrl, token, cancelled)
                parseReleaseItem(single, ref)?.let { pinnedItem ->
                    parsedReleases.add(0, pinnedItem)
                }
            }
        }

        val outReleases = JSONArray()
        parsedReleases.forEach(outReleases::put)
        return JSONObject()
            .put("owner", ref.owner)
            .put("repo", ref.repo)
            .put("repository", ref.fullName)
            .put("htmlUrl", ref.htmlUrl)
            .put("pinnedTag", ref.pinnedTag)
            .put("page", safePage)
            .put("hasMore", hasMore)
            .put("releases", outReleases)
    }

    internal fun parseReleasesArray(raw: JSONArray, ref: RepoRef): MutableList<JSONObject> {
        val list = mutableListOf<JSONObject>()
        for (i in 0 until raw.length()) {
            val item = raw.optJSONObject(i) ?: continue
            parseReleaseItem(item, ref)?.let(list::add)
        }
        return list
    }

    internal fun parseReleaseItem(item: JSONObject, ref: RepoRef): JSONObject? {
        if (item.optBoolean("draft")) return null
        val tag = item.optString("tag_name").trim()
        if (tag.isEmpty()) return null
        val assets = JSONArray()
        val rawAssets = item.optJSONArray("assets")
        if (rawAssets != null) {
            for (i in 0 until rawAssets.length()) {
                val asset = rawAssets.optJSONObject(i) ?: continue
                val name = asset.optString("name").trim()
                val dlUrl = asset.optString("browser_download_url").trim()
                val isTmod = name.endsWith(".tmod", ignoreCase = true)
                val isZip = name.endsWith(".zip", ignoreCase = true)
                if (!isTmod && !isZip) continue
                if (!dlUrl.startsWith("https://", ignoreCase = true)) continue
                val host = runCatching { URL(dlUrl).host }.getOrNull()
                if (!isAllowedDownloadHost(host)) continue
                assets.put(
                    JSONObject()
                        .put("id", asset.optLong("id"))
                        .put("name", name)
                        .put("size", asset.optLong("size", -1L))
                        .put("downloadUrl", dlUrl)
                        .put("isZip", isZip),
                )
            }
        }
        val title = item.optString("name").trim().ifBlank { tag }
        val htmlUrl = item.optString("html_url").trim().ifBlank { "${ref.htmlUrl}/releases/tag/$tag" }
        return JSONObject()
            .put("id", item.optLong("id"))
            .put("tag", tag)
            .put("name", title)
            .put("body", item.optString("body").orEmpty())
            .put("publishedAt", item.optString("published_at").orEmpty())
            .put("prerelease", item.optBoolean("prerelease"))
            .put("htmlUrl", htmlUrl)
            .put("assets", assets)
    }

    /**
     * Checks for opt-in updates across GitHub-linked mods, deduplicating API calls by repository.
     */
    fun checkModUpdates(
        mods: JSONArray,
        token: String? = null,
        cancelled: () -> Boolean = { false },
    ): JSONObject {
        val result = JSONObject()
        val byRepo = linkedMapOf<String, MutableList<JSONObject>>()
        for (i in 0 until mods.length()) {
            val mod = mods.optJSONObject(i) ?: continue
            val repo = mod.optString("repo").trim()
            if (repo.isEmpty()) continue
            byRepo.getOrPut(repo.lowercase(Locale.ROOT)) { mutableListOf() }.add(mod)
        }
        for ((_, group) in byRepo) {
            if (cancelled()) throw InterruptedIOException("Cancelled")
            val repoName = group.first().optString("repo").trim()
            val fetched = runCatching { fetchReleases(repoName, page = 1, forceRefresh = false, token = token, cancelled = cancelled) }
            if (fetched.isFailure) {
                group.forEach { mod ->
                    result.put(
                        mod.getString("id"),
                        JSONObject()
                            .put("status", "failed")
                            .put("source", "github")
                            .put("repo", repoName),
                    )
                }
                continue
            }
            val releases = fetched.getOrThrow().optJSONArray("releases") ?: JSONArray()
            for (mod in group) {
                val modId = mod.getString("id")
                val installedTag = mod.optString("tag").trim()
                val installedAsset = mod.optString("asset").trim()
                val match = matchLatestReleaseForMod(repoName, modId, installedTag, installedAsset, releases)
                result.put(modId, match)
            }
        }
        return result
    }

    internal fun matchLatestReleaseForMod(
        repo: String,
        modId: String,
        installedTag: String,
        installedAsset: String,
        releases: JSONArray,
    ): JSONObject {
        val list = (0 until releases.length()).mapNotNull { releases.optJSONObject(it) }
        val installedRelease = list.firstOrNull { it.optString("tag").equals(installedTag, ignoreCase = true) }
        val installedIsPrerelease = installedRelease?.optBoolean("prerelease") == true

        fun selectAsset(release: JSONObject): JSONObject? {
            val assets = release.optJSONArray("assets") ?: return null
            val all = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
            val tmods = all.filter { !it.optBoolean("isZip") }
            val pool = tmods.ifEmpty { all }
            if (pool.isEmpty()) return null
            if (installedAsset.isNotBlank()) {
                pool.firstOrNull { it.optString("name").equals(installedAsset, ignoreCase = true) }?.let { return it }
            }
            pool.firstOrNull { it.optString("name").equals("$modId.tmod", ignoreCase = true) }?.let { return it }
            pool.firstOrNull { it.optString("name").startsWith(modId, ignoreCase = true) }?.let { return it }
            return pool.singleOrNull()
        }

        // Prefer the newest stable release with an installable asset; allow pre-releases if the installed tag is a pre-release or no stable release exists.
        val candidate = list.firstOrNull { rel ->
            (!rel.optBoolean("prerelease") || installedIsPrerelease) && selectAsset(rel) != null
        } ?: list.firstOrNull { rel -> selectAsset(rel) != null }

        if (candidate == null) {
            return JSONObject()
                .put("status", "unmatched")
                .put("source", "github")
                .put("repo", repo)
        }
        val asset = selectAsset(candidate)!!
        val latestTag = candidate.optString("tag")
        val hasUpdate = installedTag.isNotEmpty() && !latestTag.equals(installedTag, ignoreCase = true)
        return JSONObject()
            .put("status", "checked")
            .put("source", "github")
            .put("bound", true)
            .put("repo", repo)
            .put("tag", latestTag)
            .put("version", latestTag)
            .put("assetId", asset.optLong("id", 0L))
            .put("assetName", asset.optString("name"))
            .put("downloadUrl", asset.optString("downloadUrl"))
            .put("assetSize", asset.optLong("size", -1L))
            .put("prerelease", candidate.optBoolean("prerelease"))
            .put("update", hasUpdate)
    }

    fun resolveLatestAssetForMod(
        rawRepo: String,
        modId: String,
        token: String? = null,
        cancelled: () -> Boolean = { false },
    ): JSONObject? {
        val fetched = fetchReleases(rawRepo, page = 1, forceRefresh = false, token = token, cancelled = cancelled)
        val repo = fetched.optString("repository")
        val releases = fetched.optJSONArray("releases") ?: return null
        val match = matchLatestReleaseForMod(repo, modId, "", "", releases)
        if (match.optString("status") != "checked") return null
        return JSONObject()
            .put("repo", repo)
            .put("tag", match.optString("tag"))
            .put("assetId", match.optLong("assetId", 0L))
            .put("assetName", match.optString("assetName"))
            .put("downloadUrl", match.optString("downloadUrl"))
            .put("assetSize", match.optLong("assetSize", -1L))
            .put("expectedMod", modId)
    }

    fun downloadAsset(
        url: String,
        destFile: File,
        expectedBytes: Long = -1L,
        repo: String = "",
        assetId: Long = 0L,
        token: String? = null,
        cancelled: () -> Boolean = { false },
        progress: (doneBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): File {
        val useApiAsset = !token.isNullOrBlank() && assetId > 0L && repo.isNotBlank()
        val effectiveUrl = if (useApiAsset) {
            val ref = parseRepository(repo)
            "https://api.github.com/repos/${ref.owner}/${ref.repo}/releases/assets/$assetId"
        } else {
            url
        }
        return downloadFile(
            url = effectiveUrl,
            destFile = destFile,
            expectedBytes = expectedBytes,
            maxBytes = MAX_ASSET_DOWNLOAD_BYTES,
            token = token,
            apiAssetBinary = useApiAsset,
            cancelled = cancelled,
            progress = progress,
        )
    }

    /**
     * Extracts a `.tmod` from a downloaded release asset (either raw `.tmod` or `.zip` containing `.tmod`).
     * Caller owns and deletes the returned temp file.
     */
    fun extractTmodFromPayload(
        payload: File,
        userData: File,
        expectedMod: String? = null,
        loaderVersion: String? = null,
    ): File {
        require(payload.isFile && payload.length() in 1..MAX_ASSET_DOWNLOAD_BYTES) {
            "The downloaded GitHub release asset is empty or too large."
        }
        val staged = File(userData, ".github-mod-${UUID.randomUUID()}.tmp")
        val extractDir = File(userData, ".github-extract-${UUID.randomUUID()}")
        try {
            val sourceTmod = if (isZip(payload)) {
                safeExtractZip(payload, extractDir, MAX_ASSET_DOWNLOAD_BYTES)
                selectTmodFromDirectory(extractDir, expectedMod, loaderVersion)
            } else {
                payload
            }
            Files.copy(sourceTmod.toPath(), staged.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return staged
        } catch (t: Throwable) {
            staged.delete()
            throw t
        } finally {
            extractDir.deleteRecursively()
        }
    }

    private fun selectTmodFromDirectory(directory: File, expectedMod: String?, loaderVersion: String?): File {
        val candidates = directory.walkTopDown()
            .filter { it.isFile && !Files.isSymbolicLink(it.toPath()) && it.extension.equals("tmod", ignoreCase = true) }
            .mapNotNull { file -> runCatching { TmodReader.read(file) to file }.getOrNull() }
            .toList()
        require(candidates.isNotEmpty()) { "The downloaded archive contains no readable .tmod files." }
        val filtered = if (!expectedMod.isNullOrBlank()) {
            candidates.filter { it.first.name.equals(expectedMod, ignoreCase = true) }.also {
                require(it.isNotEmpty()) { "The downloaded archive does not contain $expectedMod." }
            }
        } else {
            require(candidates.map { it.first.name.lowercase(Locale.ROOT) }.distinct().size == 1) {
                "The downloaded archive contains multiple different mods. Pick a single .tmod asset instead."
            }
            candidates
        }
        val ordered = filtered.sortedByDescending { versionKey(it.first.loaderVersion) }
        val active = loaderVersion?.takeIf { it.isNotBlank() }?.let(::versionKey)
        if (active == null) return ordered.first().second
        return ordered.firstOrNull { versionKey(it.first.loaderVersion) <= active }?.second
            ?: ordered.first().second
    }

    /**
     * Downloads a GitHub repository archive ZIP and locates the folder containing `build.txt`
     * for importing directly into `ModSources/`.
     */
    fun downloadSourceArchive(
        rawOrOwnerRepo: String,
        stagingRoot: File,
        token: String? = null,
        cancelled: () -> Boolean = { false },
    ): Pair<String, File> {
        val ref = parseRepository(rawOrOwnerRepo)
        val gitRef = ref.pinnedBranch.ifBlank { ref.pinnedTag }
        val zipUrl = if (gitRef.isNotBlank()) {
            val encoded = gitRef.split('/').joinToString("/") { URLEncoder.encode(it, Charsets.UTF_8.name()).replace("+", "%20") }
            "https://api.github.com/repos/${ref.owner}/${ref.repo}/zipball/$encoded"
        } else {
            "https://api.github.com/repos/${ref.owner}/${ref.repo}/zipball"
        }
        check(stagingRoot.isDirectory || stagingRoot.mkdirs()) { "Could not create source staging directory." }
        val archive = File(stagingRoot, "source.zip")
        val extracted = File(stagingRoot, "extracted")
        downloadFile(
            url = zipUrl,
            destFile = archive,
            expectedBytes = -1L,
            maxBytes = MAX_SOURCE_ARCHIVE_BYTES,
            token = token,
            apiAssetBinary = false,
            cancelled = cancelled,
        )
        safeExtractZip(archive, extracted, MAX_SOURCE_ARCHIVE_BYTES)
        archive.delete()

        val roots = extracted.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith('.') }
        val repoRoot = if (roots.size == 1) roots.single() else extracted

        val projectDir = when {
            File(repoRoot, "build.txt").isFile -> repoRoot
            else -> {
                val nested = repoRoot.listFiles().orEmpty()
                    .filter { it.isDirectory && !it.name.startsWith('.') && File(it, "build.txt").isFile }
                require(nested.size == 1) {
                    if (nested.isEmpty()) "This GitHub repository does not contain a build.txt mod project."
                    else "This repository contains multiple mod folders with build.txt. Import a single mod folder locally."
                }
                nested.single()
            }
        }

        val rawName = if (projectDir == repoRoot) ref.repo else projectDir.name
        val projectName = sanitizeProjectName(rawName)
        return projectName to projectDir
    }

    internal fun sanitizeProjectName(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[^A-Za-z0-9_]"), "_").trim('_')
        val prefixed = when {
            cleaned.isEmpty() -> "GitHubMod"
            cleaned.first().isDigit() -> "Mod_$cleaned"
            else -> cleaned
        }
        val candidate = prefixed.take(64)
        require(projectNameRegex.matches(candidate)) { "Could not determine a valid mod project name." }
        return candidate
    }

    private fun fetchJsonArray(
        url: String,
        cacheKey: String,
        cached: CachedPage?,
        token: String?,
        cancelled: () -> Boolean,
    ): Pair<JSONArray, Boolean> {
        if (cancelled()) throw InterruptedIOException("Cancelled")
        val conn = openGitHubConnection(url, "application/vnd.github+json", token)
        if (cached != null && cached.etag.isNotBlank()) {
            conn.setRequestProperty("If-None-Match", cached.etag)
        }
        try {
            val code = conn.responseCode
            if (code == 304 && cached != null) {
                return JSONArray(cached.payload) to cached.hasMore
            }
            checkGitHubStatus(code, conn)
            val body = LauncherRelease.readBoundedUtf8(conn.inputStream, LauncherRelease.MAX_API_RESPONSE_BYTES)
            val linkHeader = conn.getHeaderField("Link").orEmpty()
            val hasMore = linkHeader.contains("rel=\"next\"")
            val etag = conn.getHeaderField("ETag").orEmpty()
            if (etag.isNotBlank()) {
                if (etagCache.size >= MAX_CACHE_ENTRIES) etagCache.clear()
                etagCache[cacheKey] = CachedPage(etag, body, hasMore)
            }
            return JSONArray(body) to hasMore
        } finally {
            conn.disconnect()
        }
    }

    private fun fetchJsonObject(url: String, token: String?, cancelled: () -> Boolean): JSONObject {
        if (cancelled()) throw InterruptedIOException("Cancelled")
        val conn = openGitHubConnection(url, "application/vnd.github+json", token)
        try {
            checkGitHubStatus(conn.responseCode, conn)
            return JSONObject(LauncherRelease.readBoundedUtf8(conn.inputStream, LauncherRelease.MAX_API_RESPONSE_BYTES))
        } finally {
            conn.disconnect()
        }
    }

    private fun openGitHubConnection(url: String, accept: String, token: String? = null): HttpURLConnection {
        val parsed = URL(url)
        require(parsed.protocol.equals("https", ignoreCase = true)) { "Only HTTPS GitHub URLs are supported." }
        require(isAllowedDownloadHost(parsed.host)) { "Disallowed GitHub host." }
        return (parsed.openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "tML-Pocket-Launcher")
            setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            if (!token.isNullOrBlank() && parsed.host.equals("api.github.com", ignoreCase = true)) {
                setRequestProperty("Authorization", "Bearer $token")
            }
        }
    }

    private fun checkGitHubStatus(code: Int, conn: HttpURLConnection) {
        if (code == 200) return
        val remaining = conn.getHeaderField("X-RateLimit-Remaining")
        when {
            code == 404 -> throw IOException("GitHub repository or release not found (or repository is private).")
            code == 429 || (code == 403 && remaining == "0") ->
                throw IOException("GitHub API rate limit reached (60 requests/hour). Wait a few minutes or import the .tmod locally.")
            code == 403 -> throw IOException("GitHub denied access (HTTP 403). The repository may be private or rate-limited.")
            else -> throw IOException("GitHub HTTP $code")
        }
    }

    private fun downloadFile(
        url: String,
        destFile: File,
        expectedBytes: Long,
        maxBytes: Long,
        token: String? = null,
        apiAssetBinary: Boolean = false,
        cancelled: () -> Boolean,
        progress: (doneBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): File {
        require(url.startsWith("https://", ignoreCase = true)) { "Invalid GitHub download URL." }
        require(isAllowedDownloadHost(URL(url).host)) { "Disallowed GitHub download host." }
        require(expectedBytes <= maxBytes) { "GitHub download exceeds size limit." }
        val parent = destFile.parentFile ?: error("Missing download directory.")
        check(parent.isDirectory || parent.mkdirs()) { "Could not create download directory." }
        val partFile = File(parent, "${destFile.name}.${UUID.randomUUID()}.part")

        var currentUrl = url
        var conn: HttpURLConnection? = null
        try {
            var redirects = 0
            while (true) {
                if (cancelled()) throw InterruptedIOException("Cancelled")
                val parsed = URL(currentUrl)
                require(parsed.protocol.equals("https", ignoreCase = true)) { "Insecure redirect." }
                require(isAllowedDownloadHost(parsed.host)) { "Disallowed redirect host." }
                val next = (parsed.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 12_000
                    readTimeout = 25_000
                    instanceFollowRedirects = false
                    val isApiHost = parsed.host.equals("api.github.com", ignoreCase = true)
                    setRequestProperty("User-Agent", "tML-Pocket-Launcher")
                    setRequestProperty("Accept", downloadAcceptHeader(parsed.host, apiAssetBinary))
                    if (isApiHost) {
                        setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                        if (!token.isNullOrBlank()) {
                            setRequestProperty("Authorization", "Bearer $token")
                        }
                    }
                    setRequestProperty("Accept-Encoding", "identity")
                }
                val code = next.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val loc = next.getHeaderField("Location").orEmpty()
                    next.disconnect()
                    require(loc.isNotBlank() && redirects < 8) { "Too many redirects." }
                    val resolved = URL(parsed, loc).toString()
                    require(resolved.startsWith("https://", ignoreCase = true)) { "Insecure redirect." }
                    require(isAllowedDownloadHost(URL(resolved).host)) { "Disallowed redirect host." }
                    currentUrl = resolved
                    redirects++
                    continue
                }
                checkGitHubStatus(code, next)
                conn = next
                break
            }

            val activeConn = checkNotNull(conn)
            val total = activeConn.contentLengthLong
            val effectiveTotal = if (total > 0L) total else expectedBytes
            if (effectiveTotal > maxBytes) throw IOException("GitHub download exceeds size limit.")

            var done = 0L
            var lastEmitNs = 0L
            val buf = ByteArray(32 * 1024)
            activeConn.inputStream.use { input ->
                FileOutputStream(partFile).use { output ->
                    while (true) {
                        if (cancelled()) throw InterruptedIOException("Cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        done += n
                        if (done > maxBytes) throw IOException("GitHub download exceeds size limit.")
                        output.write(buf, 0, n)
                        val now = System.nanoTime()
                        if (now - lastEmitNs >= 80_000_000L) {
                            lastEmitNs = now
                            progress(done, effectiveTotal)
                        }
                    }
                    output.flush()
                }
            }
            if (cancelled()) throw InterruptedIOException("Cancelled")
            if (total > 0L) check(done == total) { "Downloaded file size mismatch. Please retry." }
            progress(done, if (effectiveTotal > 0L) effectiveTotal else done)
            Files.move(partFile.toPath(), destFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return destFile
        } catch (t: Throwable) {
            partFile.delete()
            throw t
        } finally {
            conn?.disconnect()
        }
    }

    private fun isZip(file: File): Boolean = file.inputStream().use { input ->
        input.read() == 0x50 && input.read() == 0x4b
    }

    internal fun safeExtractZip(archive: File, destination: File, maxTotalBytes: Long) {
        check(destination.isDirectory || destination.mkdirs()) { "Could not create extraction directory." }
        val canonicalRoot = destination.canonicalFile.toPath()
        var total = 0L
        val seen = mutableSetOf<String>()
        ZipFile(archive).use { zip ->
            require(zip.size() in 1..MAX_ARCHIVE_ENTRIES) { "Invalid number of entries in the GitHub archive." }
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val normalized = entry.name.replace('\\', '/')
                require(!normalized.startsWith('/') && !Regex("^[A-Za-z]:").containsMatchIn(normalized)) {
                    "The GitHub archive contains an absolute path."
                }
                val pieces = normalized.split('/').filter(String::isNotEmpty)
                require(pieces.isNotEmpty() && pieces.none { it == "." || it == ".." || '\u0000' in it }) {
                    "The GitHub archive contains an unsafe path."
                }
                val relative = pieces.joinToString("/")
                require(seen.add(relative.lowercase(Locale.ROOT))) { "The GitHub archive contains a duplicate path." }
                val target = File(destination, relative).canonicalFile
                require(target.toPath().startsWith(canonicalRoot)) { "Archive path escapes extraction directory." }
                if (entry.isDirectory) {
                    check(target.isDirectory || target.mkdirs()) { "Could not create directory." }
                    continue
                }
                val declaredSize = entry.size
                require(declaredSize in -1L..maxTotalBytes) { "The extracted archive exceeds the size limit." }
                check(target.parentFile?.isDirectory == true || target.parentFile?.mkdirs() == true) {
                    "Could not create directory."
                }
                var written = 0L
                zip.getInputStream(entry).use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(32 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            written += count
                            total += count
                            require(total <= maxTotalBytes && written <= maxTotalBytes) {
                                "The extracted archive exceeds the size limit."
                            }
                            output.write(buffer, 0, count)
                        }
                    }
                }
                require(declaredSize < 0L || written == declaredSize) { "Archive file length mismatch." }
            }
        }
    }

    internal fun versionKey(value: String): Long =
        value.removePrefix("v").split('.').let { parts ->
            (0..3).fold(0L) { version, index ->
                version * 10_000 + (parts.getOrNull(index)?.toIntOrNull()?.coerceIn(0, 9_999) ?: 0)
            }
        }
}
