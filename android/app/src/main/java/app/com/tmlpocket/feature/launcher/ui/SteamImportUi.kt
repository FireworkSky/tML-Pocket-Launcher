package app.com.tmlpocket.feature.launcher.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Owns the Steam sign-in, download and import confirmation flow without retaining Activity state. */
internal class SteamImportState(private val scope: CoroutineScope) {
    var open by mutableStateOf(false)
    var status by mutableStateOf<JSONObject?>(null)
    var connectionError by mutableStateOf("")
    var username by mutableStateOf("")
    var password by mutableStateOf("")
    var code by mutableStateOf("")
    var pending by mutableStateOf(false)
    var failure by mutableStateOf("")
    var downloading by mutableStateOf(false)
    var importing by mutableStateOf(false)
    var pendingArchive by mutableStateOf("")
    var imported by mutableStateOf(false)
    var operationError by mutableStateOf("")
    var loginMethod by mutableStateOf("password")
    private var autoStarted = false
    private var commandJob: Job? = null

    private val steam get() = status?.optJSONObject("steam")
    val phase get() = steam?.optString("phase") ?: "loading"
    val owned get() = steam?.optBoolean("owned") == true
    val account get() = steam?.optString("account").orEmpty()
    val message get() = steam?.optString("message").orEmpty()
    val qrChallenge get() = steam?.optString("qrChallenge").orEmpty()
    val canReconnect get() = steam?.optBoolean("canReconnect") == true
    val busy get() = downloading || importing
    val waitingForCode get() = phase == "device" || phase == "email"

    fun open(ui: LauncherUi) {
        if (open) return
        commandJob?.cancel()
        open = true
        status = null
        connectionError = ""
        username = ""
        password = ""
        code = ""
        pending = false
        failure = ""
        downloading = false
        importing = false
        pendingArchive = ""
        imported = false
        operationError = ""
        loginMethod = "password"
        autoStarted = false
    }

    fun close() {
        if (busy) return
        open = false
        status = null
        connectionError = ""
        username = ""
        password = ""
        code = ""
        pending = false
        failure = ""
        operationError = ""
        pendingArchive = ""
        loginMethod = "password"
        commandJob?.cancel()
        commandJob = null
    }

    fun clearSensitive() {
        password = ""
        code = ""
    }

    fun applyStatus(ui: LauncherUi, result: JSONObject) {
        status = result
        connectionError = ""
        when (phase) {
            "qr" -> if (loginMethod != "qr") loginMethod = "qr"
            "signedOut", "error", "disconnected" -> if (loginMethod != "password") loginMethod = "password"
        }
        if (open && !busy && !ui.state.optBoolean("busy") && !ui.state.optBoolean("gameRunning") &&
            pendingArchive.isEmpty() && !imported && operationError.isEmpty() &&
            phase == "ready" && owned && !autoStarted
        ) {
            autoStarted = true
            startDownload(ui)
        }
    }

    fun statusFailed(error: Exception) {
        connectionError = error.message.orEmpty()
    }

    fun submitLogin(ui: LauncherUi) {
        if (pending || username.isBlank() || password.isEmpty()) return
        val args = params("username" to username.trim(), "password" to password)
        password = ""
        failure = ""
        pending = true
        runCommand(ui, "store.steam.login", args) { pending = false }
    }

    fun submitCode(ui: LauncherUi) {
        if (pending || !waitingForCode || code.isBlank()) return
        val args = params("code" to code.trim())
        code = ""
        failure = ""
        pending = true
        runCommand(ui, "store.steam.guard", args) { pending = false }
    }

    fun startQrLogin(ui: LauncherUi) {
        if (pending) return
        clearSensitive()
        failure = ""
        loginMethod = "qr"
        pending = true
        runCommand(ui, "store.steam.qr", JSONObject()) { pending = false }
    }

    fun reconnect(ui: LauncherUi) {
        if (pending) return
        failure = ""
        pending = true
        runCommand(ui, "store.steam.reconnect", JSONObject()) { pending = false }
    }

    fun logout(ui: LauncherUi) {
        clearSensitive()
        failure = ""
        operationError = ""
        loginMethod = "password"
        autoStarted = false
        pending = true
        runCommand(ui, "store.steam.logout", JSONObject(), resetStatus = true) { pending = false }
    }

    private fun runCommand(
        ui: LauncherUi,
        method: String,
        args: JSONObject,
        resetStatus: Boolean = false,
        done: () -> Unit,
    ) {
        commandJob?.cancel()
        commandJob = scope.launch {
            try {
                if (resetStatus) status = null
                ui.request(method, args)
                val latest = ui.request("store.status") as? JSONObject
                if (latest != null && open) applyStatus(ui, latest)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = error.message.orEmpty()
                if (method == "store.steam.qr") loginMethod = "password"
            } finally {
                done()
            }
        }
    }

    fun startDownload(ui: LauncherUi) {
        if (downloading || importing || pendingArchive.isNotEmpty()) return
        operationError = ""
        downloading = true
        commandJob = scope.launch {
            try {
                val result = ui.request("store.steam.download", JSONObject()) as? JSONObject
                    ?: error("The download did not finish. Try again.")
                val archive = result.optString("archive")
                if (archive.isBlank()) error("The download did not finish. Try again.")
                pendingArchive = archive
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                operationError = error.message?.takeIf { it.isNotBlank() }
                    ?: "The download did not finish. Try again."
            } finally {
                downloading = false
            }
        }
    }

    fun cancelDownload(ui: LauncherUi) {
        if (!downloading && !importing) return
        val operation = if (importing) "steam.import" else "store.steam.download"
        ui.action("cancel", params("operation" to operation))
    }

    fun startImport(ui: LauncherUi) {
        val archive = pendingArchive
        if (importing || downloading || archive.isBlank()) return
        pendingArchive = ""
        operationError = ""
        importing = true
        commandJob = scope.launch {
            try {
                ui.request("steam.import", params("path" to archive))
                imported = true
                ui.notify("Steam assets imported", "Tasks")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                operationError = error.message?.takeIf { it.isNotBlank() }
                    ?: "The download did not finish. Try again."
                runCatching { ui.request("steam.discard", params("path" to archive)) }
            } finally {
                importing = false
            }
        }
    }

    fun decline(ui: LauncherUi) {
        val archive = pendingArchive
        pendingArchive = ""
        operationError = ""
        close()
        if (archive.isNotBlank()) {
            scope.launch { runCatching { ui.request("steam.discard", params("path" to archive)) } }
        }
        ui.notify("Steam assets were not imported.")
    }
}

@Composable
internal fun SteamImportDialog(ui: LauncherUi, state: SteamImportState) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(ui, state, state.open) {
        if (!state.open) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive && state.open) {
                try {
                    val result = ui.request("store.status") as? JSONObject
                    if (result != null && state.open) state.applyStatus(ui, result)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (state.open) state.statusFailed(error)
                }
                delay(
                    when (state.phase) {
                        "connecting", "authenticating", "reconnecting", "qr",
                        "email", "device", "confirmation" -> 700L
                        else -> 1_200L
                    }
                )
            }
        }
    }
    if (!state.open) return
    val title = when {
        state.imported -> "Steam assets imported"
        state.importing -> "Importing Steam assets…"
        state.downloading -> "Downloading Steam Terraria…"
        state.pendingArchive.isNotEmpty() -> "Import Steam assets?"
        else -> "Import from Steam"
    }
    StoreDialog(
        ui = ui,
        title = ui.t(title),
        close = {
            if (!state.busy) {
                if (state.pendingArchive.isNotEmpty()) state.decline(ui) else state.close()
            }
        },
    ) {
        when {
            state.imported -> {
                Text(ui.t("Steam assets imported"), style = MaterialTheme.typography.titleMedium)
                Text(ui.t("The Steam edition is now available in Games."))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    StoreAction(onClick = { state.close() }, primary = true) {
                        Text(ui.t("Done"))
                    }
                }
            }
            state.importing -> {
                SteamOperationProgress(
                    ui = ui,
                    operation = "steam.import",
                    fallback = "Importing Steam assets…",
                    onCancel = { state.cancelDownload(ui) },
                )
            }
            state.downloading -> {
                SteamOperationProgress(
                    ui = ui,
                    operation = "store.steam.download",
                    fallback = "Downloading Steam Terraria…",
                    onCancel = { state.cancelDownload(ui) },
                )
            }
            state.pendingArchive.isNotEmpty() -> {
                Text(ui.t("Terraria game assets were downloaded from Steam. Import them now?"))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    StoreAction(onClick = { state.decline(ui) }) {
                        Text(ui.t("Not now"))
                    }
                    Spacer(Modifier.width(8.dp))
                    StoreAction(onClick = { state.startImport(ui) }, primary = true) {
                        Text(ui.t("Import assets"))
                    }
                }
            }
            state.operationError.isNotBlank() -> {
                Text(ui.t(state.operationError), color = MaterialTheme.colorScheme.error)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    StoreAction(onClick = { state.close() }) {
                        Text(ui.t("Close"))
                    }
                    Spacer(Modifier.width(8.dp))
                    StoreAction(
                        onClick = { state.startDownload(ui) },
                        enabled = !ui.state.optBoolean("busy"),
                        primary = true,
                    ) {
                        Text(ui.t("Retry download"))
                    }
                }
            }
            else -> {
                SteamAccountContent(ui, state)
            }
        }
    }
}

@Composable
private fun SteamOperationProgress(
    ui: LauncherUi,
    operation: String,
    fallback: String,
    onCancel: () -> Unit,
) {
    val active = ui.state.optBoolean("operationBusy") && ui.state.optString("operation") == operation
    val percent = if (active) ui.state.optInt("progress", -1) else -1
    val message = ui.state.optString("message")
        .takeIf { active && it.isNotBlank() && it != "Processing…" }
        ?: fallback
    if (percent in 0..100) {
        LinearProgressIndicator(
            progress = { percent / 100f },
            modifier = Modifier.fillMaxWidth(),
        )
    } else {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(ui.t(message), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (percent in 0..100) {
            Spacer(Modifier.width(8.dp))
            Text("$percent%", style = MaterialTheme.typography.labelLarge)
        }
    }
    if (operation == "store.steam.download") {
        Text(ui.t("Keep the launcher open until the download finishes."))
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        StoreAction(onClick = onCancel) {
            Text(ui.t(if (operation == "steam.import") "Cancel" else "Cancel download"))
        }
    }
}

@Composable
private fun SteamAccountContent(ui: LauncherUi, state: SteamImportState) {
    val phase = state.phase
    val waiting = state.pending || phase in setOf(
        "loading", "connecting", "authenticating", "reconnecting", "confirmation",
    )
    val error = state.failure.ifBlank {
        when {
            phase in setOf("error", "disconnected") -> state.message
            state.connectionError.isNotBlank() -> state.connectionError
            else -> ""
        }
    }
    val failedToConnect = phase == "loading" && !state.pending && error.isNotBlank()
    if (error.isNotBlank()) {
        Text(ui.t(error), color = MaterialTheme.colorScheme.error)
    }
    when {
        failedToConnect -> {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                StoreAction(onClick = { state.close() }) {
                    Text(ui.t("Close"))
                }
            }
        }
        phase == "qr" -> {
            SteamLoginMethodChoices(ui, state)
            Text(ui.t(state.message.ifBlank { "Scan the QR code with the Steam mobile app" }))
            val challenge = state.qrChallenge
            val bitmap = remember(challenge) { steamLoginQr(challenge) }
            if (bitmap != null) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(
                        bitmap,
                        ui.t("Steam sign-in QR code"),
                        Modifier.size(160.dp)
                            .background(Color.White, RoundedCornerShape(10.dp))
                            .padding(6.dp),
                        filterQuality = FilterQuality.None,
                    )
                }
            } else {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(ui.t("Generating Steam QR code…"))
            }
        }
        state.waitingForCode -> {
            Text(
                ui.t(
                    state.message.ifBlank {
                        if (phase == "email") "Check your email" else "Type your Steam Guard code"
                    }
                )
            )
            OutlinedTextField(
                value = state.code,
                onValueChange = { if (!state.pending) state.code = it.trim().take(10) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(ui.t("Steam Guard code")) },
                singleLine = true,
                enabled = !state.pending,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { state.submitCode(ui) }),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                StoreAction(onClick = { state.logout(ui) }, enabled = !state.pending) {
                    Text(ui.t("Cancel sign-in"))
                }
                Spacer(Modifier.width(8.dp))
                StoreAction(
                    onClick = { state.submitCode(ui) },
                    enabled = !state.pending && state.code.isNotBlank(),
                    primary = true,
                ) {
                    Text(ui.t("Submit code"))
                }
            }
        }
        waiting -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(
                ui.t(
                    state.message.ifBlank {
                        if (phase == "loading") "Checking Steam connection…" else "Connecting to Steam…"
                    }
                )
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                StoreAction(onClick = { state.logout(ui) }, enabled = !state.pending) {
                    Text(ui.t("Cancel sign-in"))
                }
            }
        }
        phase == "ready" && !state.owned -> {
            if (state.account.isNotBlank()) {
                Text("Steam · ${state.account}", style = MaterialTheme.typography.titleMedium)
            }
            Text(
                ui.t(
                    state.message.ifBlank {
                        "This account does not own Terraria. Switch to a Steam account that owns the game to use its assets."
                    }
                )
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                StoreAction(onClick = { state.close() }) {
                    Text(ui.t("Close"))
                }
                Spacer(Modifier.width(8.dp))
                StoreAction(onClick = { state.logout(ui) }, enabled = !state.pending, primary = true) {
                    Text(ui.t("Use another account"))
                }
            }
        }
        state.canReconnect -> {
            if (state.account.isNotBlank()) {
                Text("Steam · ${state.account}", style = MaterialTheme.typography.titleMedium)
            }
            if (state.message.isNotBlank()) Text(ui.t(state.message))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                StoreAction(onClick = { state.logout(ui) }, enabled = !state.pending) {
                    Text(ui.t("Use another account"))
                }
                Spacer(Modifier.width(8.dp))
                StoreAction(onClick = { state.reconnect(ui) }, enabled = !state.pending, primary = true) {
                    Text(ui.t("Reconnect to Steam"))
                }
            }
        }
        else -> {
            SteamLoginMethodChoices(ui, state)
            Text(ui.t("Sign in with your Steam account and password to verify Terraria ownership and download game assets."))
            OutlinedTextField(
                value = state.username,
                onValueChange = { if (!state.pending) state.username = it.take(128) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(ui.t("Steam account name")) },
                singleLine = true,
                enabled = !state.pending,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            )
            OutlinedTextField(
                value = state.password,
                onValueChange = { if (!state.pending) state.password = it.take(256) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(ui.t("Steam password")) },
                singleLine = true,
                enabled = !state.pending,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { state.submitLogin(ui) }),
            )
            Text(
                ui.t("Your password is never saved. Your session token is encrypted on this device."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                StoreAction(onClick = { state.close() }, enabled = !state.pending) {
                    Text(ui.t("Cancel"))
                }
                Spacer(Modifier.width(8.dp))
                StoreAction(
                    onClick = { state.submitLogin(ui) },
                    enabled = !state.pending && state.username.isNotBlank() && state.password.isNotEmpty(),
                    primary = true,
                ) {
                    Text(ui.t("Sign in to Steam"))
                }
            }
        }
    }
}

@Composable
private fun SteamLoginMethodChoices(ui: LauncherUi, state: SteamImportState) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StoreAction(
            onClick = { if (state.loginMethod != "password") state.logout(ui) },
            modifier = Modifier.weight(1f),
            enabled = !state.pending,
            primary = state.loginMethod == "password",
        ) {
            Text(ui.t("Password"))
        }
        StoreAction(
            onClick = { if (state.loginMethod != "qr") state.startQrLogin(ui) },
            modifier = Modifier.weight(1f),
            enabled = !state.pending,
            primary = state.loginMethod == "qr",
        ) {
            Text(ui.t("QR code"))
        }
    }
}

private fun steamLoginQr(code: String): ImageBitmap? {
    if (code.isBlank() || code.length > 230) return null
    return runCatching {
        val matrix = Encoder.encode(
            code,
            ErrorCorrectionLevel.L,
            mapOf(EncodeHintType.QR_MASK_PATTERN to 0),
        ).matrix
        val side = matrix.width + 8
        val pixels = IntArray(side * side) { android.graphics.Color.WHITE }
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix.get(x, y).toInt() == 1) {
                    pixels[(y + 4) * side + x + 4] = 0xff111111.toInt()
                }
            }
        }
        android.graphics.Bitmap.createBitmap(
            pixels,
            side,
            side,
            android.graphics.Bitmap.Config.ARGB_8888,
        ).asImageBitmap()
    }.getOrNull()
}
