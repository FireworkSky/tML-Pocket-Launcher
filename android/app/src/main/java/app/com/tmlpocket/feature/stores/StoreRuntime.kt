package app.com.tmlpocket.feature.stores

import android.content.Context
import android.os.SystemClock
import app.com.tmlpocket.R
import app.com.tmlpocket.core.config.DotnetRuntime
import app.com.tmlpocket.core.platform.NativeCoreClr
import app.com.tmlpocket.core.platform.NativeStoreIpc
import app.com.tmlpocket.core.platform.loadNativeLibrary
import app.com.tmlpocket.core.runtime.AssetBootstrap
import app.com.tmlpocket.core.runtime.GameRuntime
import app.com.tmlpocket.feature.settings.LauncherSettings
import java.io.File
import java.io.IOException
import java.util.UUID
import org.json.JSONObject

/** One managed host in the launcher process; SDL/CoreCLR game uses the :game process. */
internal object StoreRuntime {
    private val secret = UUID.randomUUID().toString() + UUID.randomUUID().toString()
    private var endpoint: String? = null
    private var startedRuntime: DotnetRuntime? = null
    @Volatile private var failure: String? = null

    @Synchronized
    private fun ensureStarted(context: Context): String {
        endpoint?.let { return it }
        val storeRuntime = AssetBootstrap.requireComponentRuntime(context)
        startedRuntime?.let { previous ->
            if (previous == storeRuntime) failure?.let { throw IOException(it) }
            throw IOException(LauncherSettings(context).localizedContext().getString(R.string.component_runtime_restart))
        }
        val endpointFile = File(context.filesDir, "stores.sock")
        val ready = File(endpointFile.absolutePath + ".ready")
        java.nio.file.Files.deleteIfExists(ready.toPath())
        startedRuntime = storeRuntime
        Thread(
                {
                    try {
                        val (runtime, launcher) = AssetBootstrap.prepareLauncher(context, storeRuntime)
                        loadNativeLibrary("main")
                        GameRuntime.loadAndroidCryptoProvider(runtime.absolutePath, storeRuntime)
                        for ((name, value) in
                            mapOf(
                                "HOME" to context.filesDir.absolutePath,
                                "TMPDIR" to context.cacheDir.absolutePath,
                                "DOTNET_SYSTEM_GLOBALIZATION_INVARIANT" to "1",
                                // tML initializes GameCulture for offline world and item metadata.
                                "DOTNET_SYSTEM_GLOBALIZATION_PREDEFINED_CULTURES_ONLY" to "0",
                            )) {
                            check(NativeCoreClr.nativeSetEnv(name, value) == 0)
                        }
                        val root = File(context.cacheDir, "store-downloads").apply { mkdirs() }
                        val result =
                            NativeCoreClr.nativeLaunch(
                                File(launcher, "Stores/MobileLauncher.Stores.dll").absolutePath,
                                arrayOf(root.absolutePath, secret, endpointFile.absolutePath),
                                runtime.absolutePath,
                            )
                        failure = GameRuntime.componentFailure(context, storeRuntime, result) {
                            "Store runtime exited ($result): $it"
                        }
                    } catch (error: Throwable) {
                        failure = "Store runtime failed to start: ${error.message}"
                    }
                },
                "managed-stores",
            )
            .apply {
                isDaemon = true
                start()
            }
        val deadline = SystemClock.elapsedRealtime() + 90_000
        while (SystemClock.elapsedRealtime() < deadline) {
            failure?.let { throw IOException(it) }
            if (ready.exists()) {
                ready.delete()
                return endpointFile.absolutePath.also { endpoint = it }
            }
            Thread.sleep(80)
        }
        throw IOException("The store runtime timed out during startup. Reopen the launcher.")
    }

    fun request(
        context: Context,
        method: String,
        params: JSONObject = JSONObject(),
        cancelled: () -> Boolean = { false },
        progress: (String, Int) -> Unit = { _, _ -> },
    ): Any {
        val endpointPath = ensureStarted(context.applicationContext)
        val transferId = if (method in TRANSFER_METHODS) UUID.randomUUID().toString() else null
        if (cancelled()) throw java.io.InterruptedIOException("Operation canceled.")
        val onProgress = progress
        val isCancelled = cancelled
        return NativeStoreIpc.request(
            endpoint = endpointPath,
            secret = secret,
            method = method,
            transferId = transferId,
            params = params.toString(),
            callbacks = object : NativeStoreIpc.Callbacks {
                override fun cancelled(): Boolean = isCancelled()
                override fun progress(message: String, progress: Int) {
                    onProgress(message, progress)
                }
            },
        )
    }

    private val TRANSFER_METHODS = setOf("steam.download", "gog.download", "workshop.download", "gog.import")
}
