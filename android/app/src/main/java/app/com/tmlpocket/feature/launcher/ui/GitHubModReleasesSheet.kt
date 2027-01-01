package app.com.tmlpocket.feature.launcher.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.com.tmlpocket.feature.mods.GitHubModReleases
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class GitHubModOverlayTarget(
    val initialQuery: String = "",
    val installedModId: String = "",
    val installedTag: String = "",
    val installedVersion: String = "",
)

private const val PREFS_GITHUB_MODS = "github-mod-repos"
private const val KEY_RECENT_REPOS = "recent"
private const val MAX_RECENT_REPOS = 6

private fun loadRecentGitHubRepos(context: Context): List<String> = runCatching {
    val raw = context.getSharedPreferences(PREFS_GITHUB_MODS, Context.MODE_PRIVATE)
        .getString(KEY_RECENT_REPOS, "[]").orEmpty()
    JSONArray(raw).let { arr -> (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) } }
}.getOrDefault(emptyList())

private fun saveRecentGitHubRepo(context: Context, repo: String): List<String> {
    val existing = loadRecentGitHubRepos(context)
    val updated = (listOf(repo) + existing.filterNot { it.equals(repo, ignoreCase = true) }).take(MAX_RECENT_REPOS)
    context.getSharedPreferences(PREFS_GITHUB_MODS, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_RECENT_REPOS, JSONArray(updated).toString())
        .apply()
    return updated
}

@Composable
internal fun GitHubModReleasesSheet(
    ui: LauncherUi,
    target: GitHubModOverlayTarget,
    modIcons: Map<String, String> = emptyMap(),
    onToggleEnabled: ((String, Boolean) -> Unit)? = null,
    onClose: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val queue = LocalStoreDownloads.current
    val colors = MaterialTheme.colorScheme
    val skin = LocalLauncherSkin.current
    val isLiquid = skin == "liquid"
    val darkSurface = colors.surface.luminance() < 0.45f

    // 100% theme-derived shapes and colors (Liquid Glass, Terraria TML, Default/Forest in Dark & Light).
    val shape = MaterialTheme.shapes.small
    val pillShape = if (isLiquid) RoundedCornerShape(999.dp) else shape
    val innerShape = if (isLiquid) RoundedCornerShape(12.dp) else shape

    val accent = colors.primary
    val accentBg = colors.primaryContainer
    val onAccent = colors.onPrimary
    val textPrimary = colors.onSurface
    val textSecondary = colors.onSurfaceVariant
    val dividerColor = colors.outline.copy(alpha = if (isLiquid) 0.55f else 0.85f)

    var repoInput by rememberSaveable(target.initialQuery) { mutableStateOf(target.initialQuery) }
    var recentRepos by remember { mutableStateOf<List<String>>(emptyList()) }
    var includePrereleases by rememberSaveable { mutableStateOf(true) }
    var defaultAutoUpdate by rememberSaveable { mutableStateOf(true) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var loadedRepo by remember { mutableStateOf("") }
    var loadedHtmlUrl by remember { mutableStateOf("") }
    var pinnedTag by remember { mutableStateOf("") }
    var page by remember { mutableIntStateOf(1) }
    var hasMore by remember { mutableStateOf(false) }
    var releases by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    val expandedNotes = remember { mutableStateMapOf<String, Boolean>() }

    // Encrypted GitHub token state (Keystore)
    var tokenConfigured by remember { mutableStateOf(false) }
    var tokenPanelOpen by rememberSaveable { mutableStateOf(false) }
    var tokenDraft by remember { mutableStateOf("") }
    var tokenSaving by remember { mutableStateOf(false) }
    var autoUpdateBusy by remember { mutableStateOf(false) }

    // Load recent repos & token status off the first UI frame to keep popup opening instant.
    LaunchedEffect(Unit) {
        recentRepos = withContext(Dispatchers.IO) { loadRecentGitHubRepos(context) }
        runCatching {
            val status = ui.request("github.token.status") as? JSONObject
            tokenConfigured = status?.optBoolean("configured") == true
        }
    }

    val allInstalledMods = remember(ui.state) { ui.state.optJSONArray("mods").objects() }
    val liveInstalledMod = remember(allInstalledMods, target.installedModId, loadedRepo) {
        allInstalledMods.firstOrNull { mod ->
            val id = mod.optString("id")
            val ghRepo = mod.optJSONObject("github")?.optString("repo").orEmpty()
            (loadedRepo.isNotBlank() && ghRepo.equals(loadedRepo, ignoreCase = true)) ||
                (target.installedModId.isNotBlank() && id.equals(target.installedModId, ignoreCase = true))
        }
    }
    val liveModId = liveInstalledMod?.optString("id").orEmpty().ifBlank { target.installedModId }
    val liveModTitle = liveInstalledMod?.let {
        stripTerrariaAndBbCode(it.optString("title")).ifBlank { it.optString("id") }
    }.orEmpty().ifBlank { liveModId }
    val liveModEnabled = liveInstalledMod?.optBoolean("enabled") == true
    val liveGhObj = liveInstalledMod?.optJSONObject("github")
    val liveModTag = liveGhObj?.optString("tag").orEmpty()
        .ifBlank { if (loadedRepo.isBlank() || loadedRepo.equals(target.initialQuery, ignoreCase = true)) target.installedTag else "" }
    val liveModVersion = liveInstalledMod?.optString("version").orEmpty()
    val liveAutoUpdate = liveGhObj?.optBoolean("autoUpdate", true) ?: defaultAutoUpdate
    val canToggle = !ui.state.optBoolean("busy") &&
        liveInstalledMod != null &&
        !liveInstalledMod.optBoolean("builtin") &&
        liveInstalledMod.libraryString("error").isEmpty() &&
        onToggleEnabled != null

    fun fetch(query: String, nextPage: Int, force: Boolean = false) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            error = ui.t("Enter a GitHub repository URL or owner/repo.")
            return
        }
        val parsed = runCatching { GitHubModReleases.parseRepository(trimmed) }
        if (parsed.isFailure) {
            error = ui.t(parsed.exceptionOrNull()?.message ?: "Invalid GitHub repository URL.")
            return
        }
        scope.launch {
            loading = true
            error = ""
            try {
                val res = ui.request(
                    "github.releases",
                    params("repo" to trimmed, "page" to nextPage, "force" to force),
                ) as JSONObject
                val repoFull = res.optString("repository")
                loadedRepo = repoFull
                loadedHtmlUrl = res.optString("htmlUrl")
                if (nextPage == 1) {
                    pinnedTag = res.optString("pinnedTag")
                }
                val batch = res.optJSONArray("releases").objects()
                releases = (if (nextPage == 1) batch else releases + batch).distinctBy { it.optString("tag") }
                hasMore = res.optBoolean("hasMore")
                page = nextPage
                if (repoFull.isNotBlank()) {
                    recentRepos = withContext(Dispatchers.IO) { saveRecentGitHubRepo(context, repoFull) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = ui.t(e.message ?: "Failed to load GitHub releases.")
            } finally {
                loading = false
            }
        }
    }

    fun toggleAutoUpdate(next: Boolean) {
        if (liveInstalledMod != null && liveGhObj != null && liveModId.isNotBlank()) {
            if (autoUpdateBusy || ui.state.optBoolean("busy")) return
            autoUpdateBusy = true
            scope.launch {
                try {
                    ui.request("mods.githubAutoUpdate", params("id" to liveModId, "enabled" to next))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ui.notify(ui.t(e.message ?: "Could not update auto-update setting."))
                } finally {
                    autoUpdateBusy = false
                }
            }
        } else {
            defaultAutoUpdate = next
        }
    }

    LaunchedEffect(target.initialQuery) {
        if (target.initialQuery.isNotBlank()) {
            fetch(target.initialQuery, nextPage = 1, force = false)
        }
    }

    val visibleReleases = remember(releases, includePrereleases, pinnedTag) {
        releases.filter { rel ->
            includePrereleases ||
                !rel.optBoolean("prerelease") ||
                (pinnedTag.isNotEmpty() && rel.optString("tag").equals(pinnedTag, ignoreCase = true))
        }
    }
    val latestStableTag = remember(releases) {
        releases.firstOrNull { !it.optBoolean("prerelease") }?.optString("tag").orEmpty()
    }

    val controlsPane: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            // Repository input card
            GitHubSectionCard(
                shape = shape,
                darkSurface = darkSurface,
                highlighted = false,
            ) {
                Text(
                    ui.t("GitHub repository"),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textSecondary,
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = repoInput,
                        onValueChange = { repoInput = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        shape = innerShape,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = textPrimary,
                            fontSize = 13.sp,
                        ),
                        placeholder = {
                            Text(
                                "owner/repo",
                                fontSize = 13.sp,
                                color = textSecondary.copy(alpha = 0.72f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { fetch(repoInput, 1, force = false) }),
                    )
                    SheetActionButton(
                        label = ui.t(if (loading) "Loading…" else "Load"),
                        shape = pillShape,
                        highlighted = true,
                        enabled = !loading && repoInput.isNotBlank(),
                        onClick = { fetch(repoInput, 1, force = false) },
                    )
                }

                // Lightweight themed filter strip (zero nested GlassScene shaders)
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SheetActionButton(
                        label = ui.t("Pre-releases"),
                        shape = pillShape,
                        selected = includePrereleases,
                        onClick = { includePrereleases = !includePrereleases },
                    )
                    if (loadedRepo.isNotBlank()) {
                        SheetActionButton(
                            label = ui.t("Refresh"),
                            shape = pillShape,
                            enabled = !loading,
                            onClick = { fetch(loadedRepo, 1, force = true) },
                        )
                    }
                    SheetActionButton(
                        label = if (tokenConfigured) "${ui.t("GitHub token")} (${ui.t("Active")})" else ui.t("GitHub token"),
                        shape = pillShape,
                        selected = tokenPanelOpen || tokenConfigured,
                        onClick = { tokenPanelOpen = !tokenPanelOpen },
                    )
                }

                // Optional encrypted GitHub token drawer
                if (tokenPanelOpen) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .clip(innerShape)
                            .background(colors.background.copy(alpha = if (darkSurface) 0.45f else 0.72f), innerShape)
                            .border(1.dp, accent.copy(alpha = 0.55f), innerShape)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            ui.t("Stored encrypted in Android Keystore. Raises GitHub API limit to 5,000/hr and enables private repo releases."),
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            color = textSecondary,
                        )
                        OutlinedTextField(
                            value = tokenDraft,
                            onValueChange = { tokenDraft = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = innerShape,
                            visualTransformation = PasswordVisualTransformation(),
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = textPrimary, fontSize = 13.sp),
                            placeholder = {
                                Text(
                                    if (tokenConfigured) ui.t("Enter new token to replace") else "ghp_... / github_pat_...",
                                    fontSize = 12.sp,
                                    color = textSecondary.copy(alpha = 0.72f),
                                )
                            },
                        )
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        ) {
                            if (tokenConfigured) {
                                SheetActionButton(
                                    label = ui.t("Clear"),
                                    shape = pillShape,
                                    enabled = !tokenSaving,
                                    onClick = {
                                        if (tokenSaving) return@SheetActionButton
                                        tokenSaving = true
                                        scope.launch {
                                            try {
                                                val res = ui.request("github.token.save", params("token" to "")) as JSONObject
                                                tokenConfigured = res.optBoolean("configured")
                                                tokenDraft = ""
                                                tokenPanelOpen = false
                                                ui.notify(ui.t("GitHub token cleared"))
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (e: Exception) {
                                                ui.notify(ui.t(e.message ?: "Could not clear GitHub token."))
                                            } finally {
                                                tokenSaving = false
                                            }
                                        }
                                    },
                                )
                            }
                            SheetActionButton(
                                label = ui.t("Save"),
                                shape = pillShape,
                                highlighted = true,
                                enabled = !tokenSaving && tokenDraft.isNotBlank(),
                                onClick = {
                                    if (tokenSaving || tokenDraft.isBlank()) return@SheetActionButton
                                    tokenSaving = true
                                    scope.launch {
                                        try {
                                            val res = ui.request("github.token.save", params("token" to tokenDraft.trim())) as JSONObject
                                            tokenConfigured = res.optBoolean("configured")
                                            tokenDraft = ""
                                            tokenPanelOpen = false
                                            ui.notify(ui.t("GitHub token saved"))
                                            if (loadedRepo.isNotBlank()) fetch(loadedRepo, 1, force = true)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            ui.notify(ui.t(e.message ?: "Invalid GitHub token format."))
                                        } finally {
                                            tokenSaving = false
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }

            // Installed Mod Status + Enable/Disable + Auto-update Card
            GitHubSectionCard(
                shape = shape,
                darkSurface = darkSurface,
                highlighted = liveInstalledMod != null,
            ) {
                if (liveInstalledMod != null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val iconData = modIcons[liveModId].orEmpty()
                        Box(
                            Modifier
                                .size(40.dp)
                                .clip(innerShape)
                                .background(colors.background.copy(alpha = if (darkSurface) 0.55f else 0.85f))
                                .border(1.dp, accent.copy(alpha = 0.7f), innerShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (iconData.startsWith("data:image/")) {
                                LibraryThumbnail(iconData)
                            } else {
                                StoreIcon("mod", Modifier.size(20.dp), color = accent)
                            }
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                liveModTitle,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val verFormatted = if (liveModVersion.isNotEmpty()) {
                                if (liveModVersion.startsWith("v", ignoreCase = true)) liveModVersion else "v$liveModVersion"
                            } else ""
                            val showSeparateVer = verFormatted.isNotEmpty() && !verFormatted.equals(liveModTag, ignoreCase = true)
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (liveModTag.isNotEmpty()) {
                                    ReleaseTagBadge(liveModTag, accentBg, accent, accent.copy(alpha = 0.55f), pillShape)
                                }
                                if (showSeparateVer) {
                                    Text(verFormatted, fontSize = 12.sp, color = textSecondary)
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = dividerColor)

                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                ui.t(if (liveModEnabled) "Enabled" else "Inactive"),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = textPrimary,
                            )
                            Text(
                                ui.t("Toggle this mod on or off"),
                                fontSize = 11.5.sp,
                                color = textSecondary,
                            )
                        }
                        CompactModToggle(
                            checked = liveModEnabled,
                            enabled = canToggle,
                            onToggle = { onToggleEnabled?.invoke(liveModId, !liveModEnabled) },
                        )
                    }
                }

                // Auto-update switch (enabled by default)
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            ui.t("Auto-update"),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = textPrimary,
                        )
                        Text(
                            ui.t("Automatically download new GitHub releases when checking updates"),
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp,
                            color = textSecondary,
                        )
                    }
                    CompactModToggle(
                        checked = liveAutoUpdate,
                        enabled = !autoUpdateBusy && !ui.state.optBoolean("busy"),
                        onToggle = { toggleAutoUpdate(!liveAutoUpdate) },
                    )
                }
            }

            // Recent repos
            if (recentRepos.isNotEmpty()) {
                GitHubSectionCard(
                    shape = shape,
                    darkSurface = darkSurface,
                    highlighted = false,
                ) {
                    Text(
                        ui.t("Recent repositories"),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textSecondary,
                    )
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        recentRepos.forEach { recent ->
                            SheetActionButton(
                                label = recent,
                                shape = pillShape,
                                selected = recent.equals(loadedRepo, ignoreCase = true),
                                enabled = !loading,
                                onClick = {
                                    repoInput = recent
                                    fetch(recent, 1, force = false)
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    fun ReleaseCard(release: JSONObject) {
        val tag = release.optString("tag")
        val name = release.optString("name").ifBlank { tag }
        val published = release.optString("publishedAt").substringBefore('T')
        val prerelease = release.optBoolean("prerelease")
        val body = release.optString("body").trim()
        val assets = remember(release) { release.optJSONArray("assets").objects() }
        val isInstalledTag = liveModTag.isNotEmpty() && tag.equals(liveModTag, ignoreCase = true)
        val isPinned = pinnedTag.isNotEmpty() && tag.equals(pinnedTag, ignoreCase = true)
        val isLatest = latestStableTag.isNotEmpty() && tag == latestStableTag

        GitHubSectionCard(
            shape = shape,
            darkSurface = darkSurface,
            highlighted = isInstalledTag || isPinned,
            padding = 14.dp,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        name,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isInstalledTag) {
                        ReleaseTagBadge(
                            ui.t(if (liveModEnabled) "Active" else "Installed"),
                            accent,
                            onAccent,
                            accent,
                            pillShape,
                        )
                    } else if (isLatest) {
                        ReleaseTagBadge(ui.t("Latest"), accentBg, accent, accent.copy(alpha = 0.55f), pillShape)
                    }
                    if (prerelease) {
                        ReleaseTagBadge(
                            ui.t("Pre-release"),
                            if (darkSurface) Color(0xFF451A03) else Color(0xFFFEF3C7),
                            if (darkSurface) Color(0xFFFCD34D) else Color(0xFFB45309),
                            if (darkSurface) Color(0xFFF59E0B).copy(alpha = 0.5f) else Color(0xFFD97706).copy(alpha = 0.5f),
                            pillShape,
                        )
                    }
                }
                Text(
                    listOf(tag, published).filter(String::isNotBlank).joinToString(" · "),
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = textSecondary,
                )
            }

            if (body.isNotBlank()) {
                val expanded = expandedNotes[tag] == true
                Text(
                    body,
                    fontSize = 12.sp,
                    color = textSecondary,
                    lineHeight = 18.sp,
                    maxLines = if (expanded) 40 else 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (body.length > 160 || body.count { it == '\n' } >= 3) {
                    Text(
                        ui.t(if (expanded) "Hide notes" else "Show notes"),
                        Modifier.clickable { expandedNotes[tag] = !expanded },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                    )
                }
            }

            if (assets.isEmpty()) {
                Text(
                    ui.t("No .tmod or .zip release assets attached."),
                    fontSize = 12.sp,
                    color = textSecondary,
                )
            } else {
                HorizontalDivider(color = dividerColor)
                assets.forEach { asset ->
                    val assetId = asset.optLong("id", 0L)
                    val assetName = asset.optString("name")
                    val assetSize = asset.optLong("size", -1L)
                    val downloadUrl = asset.optString("downloadUrl")
                    val isZip = asset.optBoolean("isZip")
                    val dlParams = params(
                        "repo" to loadedRepo,
                        "tag" to tag,
                        "assetId" to assetId,
                        "assetName" to assetName,
                        "downloadUrl" to downloadUrl,
                        "assetSize" to assetSize,
                        "autoEnable" to true,
                        "autoUpdate" to liveAutoUpdate,
                    ).apply {
                        if (liveModId.isNotBlank()) put("expectedMod", liveModId)
                    }
                    val task = queue.matching("github.download", dlParams)
                    val live = task?.let { queue.liveTask(it.id) }
                    val pct = live?.optInt("progress", -1)?.takeIf { it >= 0 } ?: task?.savedProgress ?: -1

                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(innerShape)
                            .background(
                                colors.background.copy(alpha = if (darkSurface) 0.44f else 0.65f),
                                innerShape,
                            )
                            .border(1.dp, colors.outline.copy(alpha = 0.45f), innerShape)
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                assetName,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                listOf(
                                    if (isZip) "ZIP" else ".tmod",
                                    if (assetSize > 0L) librarySize(assetSize) else "",
                                ).filter(String::isNotBlank).joinToString(" · "),
                                fontSize = 11.5.sp,
                                color = textSecondary,
                            )
                        }
                        val actionLabel = when {
                            task != null && task.status == "running" -> if (pct >= 0) "$pct%" else ui.t("Downloading")
                            task != null && task.status == "queued" -> ui.t("Queued")
                            task != null && task.status == "paused" -> ui.t("Resume")
                            isInstalledTag -> ui.t("Reinstall")
                            else -> ui.t("Apply")
                        }
                        val busyTask = task != null && (task.status == "running" || task.status == "queued")
                        SheetActionButton(
                            label = actionLabel,
                            shape = pillShape,
                            highlighted = !isInstalledTag && !busyTask,
                            enabled = !busyTask,
                            horizontalPadding = 14.dp,
                            verticalPadding = 7.dp,
                            onClick = {
                                if (task != null && task.status == "paused") {
                                    queue.retry(task)
                                } else if (!busyTask) {
                                    val displayName = "${assetName.substringBeforeLast('.')} ($tag)"
                                    queue.enqueue(
                                        "github.download",
                                        dlParams,
                                        displayName,
                                        "GitHub · $loadedRepo",
                                        liveModId,
                                    )
                                    ui.notify("${ui.t("Added to the download queue")}：$displayName")
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    LauncherPopup(onClose, LauncherPopupKind.WideModal) {
        Column(Modifier.fillMaxSize().imePadding()) {
            // Header Bar
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(
                        colors.surface.copy(alpha = if (isLiquid) (if (darkSurface) 0.24f else 0.32f) else 1f),
                    )
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).padding(end = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ReleaseTagBadge("GitHub", accentBg, accent, accent.copy(alpha = 0.60f), pillShape)
                    Text(
                        ui.t(if (liveModId.isNotEmpty()) "Versions" else "Install mod from GitHub"),
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (loadedHtmlUrl.isNotBlank()) {
                        SheetActionButton(
                            label = "GitHub",
                            shape = pillShape,
                            onClick = { ui.open(loadedHtmlUrl) },
                        )
                    }
                    PackButton("×", accessibility = ui.t("Close"), click = onClose)
                }
            }

            HorizontalDivider(color = dividerColor)

            // Responsive Body: 2-pane split with LazyColumn in landscape, single LazyColumn in portrait
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val wide = maxWidth >= 600.dp
                if (wide) {
                    Row(Modifier.fillMaxSize()) {
                        Column(
                            Modifier
                                .weight(0.40f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState())
                                .padding(12.dp),
                        ) {
                            controlsPane()
                        }
                        VerticalDivider(color = dividerColor)
                        LazyColumn(
                            modifier = Modifier.weight(0.60f).fillMaxHeight(),
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (loading && releases.isEmpty()) {
                                item(key = "loading") {
                                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp, color = accent)
                                    }
                                }
                            }
                            if (error.isNotEmpty()) {
                                item(key = "error") {
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .clip(shape)
                                            .background(colors.errorContainer.copy(alpha = if (darkSurface) 0.55f else 0.85f), shape)
                                            .border(1.5.dp, colors.error, shape)
                                            .padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            error,
                                            fontSize = 13.sp,
                                            lineHeight = 18.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = colors.onErrorContainer,
                                        )
                                        SheetActionButton(
                                            label = ui.t("Retry"),
                                            shape = pillShape,
                                            enabled = !loading,
                                            onClick = { fetch(repoInput, 1, force = true) },
                                        )
                                    }
                                }
                            }
                            if (!loading && loadedRepo.isEmpty() && error.isEmpty()) {
                                item(key = "empty-hint") {
                                    GitHubSectionCard(shape = shape, darkSurface = darkSurface, highlighted = false) {
                                        Text(
                                            ui.t("Install mod from GitHub"),
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = textPrimary,
                                        )
                                        Text(
                                            ui.t("Enter a GitHub link to browse its mod releases. Works for mods not published on Steam Workshop, testing pre-releases, or rolling back to an older version."),
                                            fontSize = 12.5.sp,
                                            color = textSecondary,
                                            lineHeight = 19.sp,
                                        )
                                    }
                                }
                            } else if (!loading && loadedRepo.isNotEmpty() && visibleReleases.isEmpty() && error.isEmpty()) {
                                item(key = "no-releases") {
                                    GitHubSectionCard(shape = shape, darkSurface = darkSurface, highlighted = false) {
                                        Text(
                                            ui.t("No published releases found for {repo}. If this repository only contains mod source code, import it under Mods → Develop mods → Import from GitHub.")
                                                .replace("{repo}", loadedRepo),
                                            fontSize = 12.5.sp,
                                            color = textSecondary,
                                            lineHeight = 19.sp,
                                        )
                                    }
                                }
                            }
                            items(visibleReleases, key = { it.optString("tag") }) { release ->
                                ReleaseCard(release)
                            }
                            if (hasMore && !loading) {
                                item(key = "load-more") {
                                    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                                        SheetActionButton(
                                            label = ui.t("Load more"),
                                            shape = pillShape,
                                            onClick = { fetch(loadedRepo, page + 1, force = false) },
                                        )
                                    }
                                }
                            } else if (loading && releases.isNotEmpty()) {
                                item(key = "loading-more") {
                                    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = accent)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        item(key = "controls") { controlsPane() }
                        if (loading && releases.isEmpty()) {
                            item(key = "loading") {
                                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp, color = accent)
                                }
                            }
                        }
                        if (error.isNotEmpty()) {
                            item(key = "error") {
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(shape)
                                        .background(colors.errorContainer.copy(alpha = if (darkSurface) 0.55f else 0.85f), shape)
                                        .border(1.5.dp, colors.error, shape)
                                        .padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        error,
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.onErrorContainer,
                                    )
                                    SheetActionButton(
                                        label = ui.t("Retry"),
                                        shape = pillShape,
                                        enabled = !loading,
                                        onClick = { fetch(repoInput, 1, force = true) },
                                    )
                                }
                            }
                        }
                        if (!loading && loadedRepo.isEmpty() && error.isEmpty()) {
                            item(key = "empty-hint") {
                                GitHubSectionCard(shape = shape, darkSurface = darkSurface, highlighted = false) {
                                    Text(
                                        ui.t("Install mod from GitHub"),
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = textPrimary,
                                    )
                                    Text(
                                        ui.t("Enter a GitHub link to browse its mod releases. Works for mods not published on Steam Workshop, testing pre-releases, or rolling back to an older version."),
                                        fontSize = 12.5.sp,
                                        color = textSecondary,
                                        lineHeight = 19.sp,
                                    )
                                }
                            }
                        } else if (!loading && loadedRepo.isNotEmpty() && visibleReleases.isEmpty() && error.isEmpty()) {
                            item(key = "no-releases") {
                                GitHubSectionCard(shape = shape, darkSurface = darkSurface, highlighted = false) {
                                    Text(
                                        ui.t("No published releases found for {repo}. If this repository only contains mod source code, import it under Mods → Develop mods → Import from GitHub.")
                                            .replace("{repo}", loadedRepo),
                                        fontSize = 12.5.sp,
                                        color = textSecondary,
                                        lineHeight = 19.sp,
                                    )
                                }
                            }
                        }
                        items(visibleReleases, key = { it.optString("tag") }) { release ->
                            ReleaseCard(release)
                        }
                        if (hasMore && !loading) {
                            item(key = "load-more") {
                                Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                                    SheetActionButton(
                                        label = ui.t("Load more"),
                                        shape = pillShape,
                                        onClick = { fetch(loadedRepo, page + 1, force = false) },
                                    )
                                }
                            }
                        } else if (loading && releases.isNotEmpty()) {
                            item(key = "loading-more") {
                                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = accent)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GitHubSectionCard(
    shape: Shape,
    darkSurface: Boolean,
    highlighted: Boolean,
    padding: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val fillTint = if (highlighted) {
        colors.primaryContainer.copy(alpha = if (darkSurface) 0.52f else 0.72f)
    } else {
        colors.surfaceVariant.copy(alpha = if (darkSurface) 0.34f else 0.50f)
    }
    val borderCol = if (highlighted) colors.primary.copy(alpha = 0.85f) else colors.outline.copy(alpha = 0.70f)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(fillTint, shape)
            .border(if (highlighted) 1.5.dp else 1.dp, borderCol, shape)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(9.dp),
        content = content,
    )
}

@Composable
private fun SheetActionButton(
    label: String,
    shape: Shape,
    selected: Boolean = false,
    highlighted: Boolean = false,
    enabled: Boolean = true,
    horizontalPadding: Dp = 12.dp,
    verticalPadding: Dp = 6.dp,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val bg = when {
        highlighted -> colors.primary.copy(alpha = if (enabled) 1f else 0.45f)
        selected -> colors.primaryContainer
        else -> colors.surfaceVariant.copy(alpha = 0.42f)
    }
    val border = when {
        highlighted -> colors.primary
        selected -> colors.primary.copy(alpha = 0.85f)
        else -> colors.outline.copy(alpha = 0.75f)
    }
    val fg = when {
        highlighted -> colors.onPrimary
        selected -> colors.primary
        else -> colors.onSurface.copy(alpha = if (enabled) 1f else 0.5f)
    }
    Text(
        label,
        Modifier
            .clip(shape)
            .background(bg, shape)
            .border(1.dp, border, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        fontSize = 12.sp,
        fontWeight = if (highlighted || selected) FontWeight.SemiBold else FontWeight.Medium,
        color = fg,
        maxLines = 1,
    )
}

@Composable
private fun ReleaseTagBadge(
    label: String,
    background: Color,
    foreground: Color,
    borderColor: Color,
    shape: Shape,
) {
    Text(
        label,
        Modifier
            .clip(shape)
            .background(background, shape)
            .border(1.dp, borderColor, shape)
            .padding(horizontal = 8.dp, vertical = 2.dp),
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        color = foreground,
        maxLines = 1,
    )
}
