package app.com.tmlpocket.feature.renderers

import java.io.File
import java.security.MessageDigest
import org.json.JSONObject

data class RendererPluginOption(
    val identity: String,
    val packageName: String,
    val packageVersionName: String?,
    val rendererId: String,
    val displayName: String,
    val description: String,
    val backend: RendererBackend,
)

data class RendererPluginCatalog(
    val options: List<RendererPluginOption>,
    val diagnostics: List<String>,
)

class RendererPluginRepository(
    private val source: RendererPluginPackageSource,
    private val stager: RendererPluginAssetStager,
    private val sdkInt: Int,
    private val supportedAbis: List<String>,
) {
    private val plugins = linkedMapOf<String, RendererPlugin>()

    fun discover(): RendererPluginCatalog {
        val diagnostics = mutableListOf<String>()
        val discovered = linkedMapOf<String, RendererPlugin>()
        source.queryInstalled().forEach { installed ->
            runCatching {
                val descriptor = installed.openAsset(AndroidRendererPluginPackageSource.DESCRIPTOR_ASSET)
                    .bufferedReader().use { JSONObject(it.readText()) }
                RendererPluginDescriptorParser.parse(
                    installed.packageName, installed.versionName, installed.versionCode, descriptor,
                )
            }.onSuccess { parsed ->
                diagnostics += parsed.diagnostics.map { "${installed.packageName}: $it" }
                parsed.plugins.forEach { plugin ->
                    when {
                        plugin.minAndroidApi > sdkInt -> diagnostics += "${plugin.identity}: Android API is too old"
                        plugin.abis.none { it in supportedAbis } -> diagnostics += "${plugin.identity}: ABI is unsupported"
                        discovered.containsKey(plugin.identity) -> diagnostics += "${plugin.identity}: duplicate identity"
                        else -> {
                            val selected = selectForDeviceAbi(plugin)
                            if (selected == null) {
                                diagnostics += "${plugin.identity}: library assets do not match device ABI"
                            } else {
                                val verification = verifyAssets(selected, installed.openAsset)
                                if (verification.isSuccess) discovered[selected.identity] = selected
                                else diagnostics += "${selected.identity}: asset verification failed: ${verification.exceptionOrNull()?.message}"
                            }
                        }
                    }
                }
            }.onFailure { diagnostics += "${installed.packageName}: ${it.message ?: "cannot read descriptor"}" }
        }
        plugins.clear()
        plugins.putAll(discovered)
        val options = discovered.values.map {
            RendererPluginOption(it.identity, it.packageName, it.packageVersionName, it.rendererId, it.displayName, it.description, it.backend)
        }
        return RendererPluginCatalog(options, diagnostics)
    }

    fun stage(identity: String): StagedRenderer {
        val separator = identity.indexOf(':')
        require(separator > 0 && separator < identity.lastIndex) { "Invalid renderer plugin identity '$identity'" }
        val packageName = identity.substring(0, separator)
        val installed = source.queryInstalled().firstOrNull { it.packageName == packageName }
            ?: error("Renderer package '$packageName' is not installed")
        val descriptor = installed.openAsset(AndroidRendererPluginPackageSource.DESCRIPTOR_ASSET)
            .bufferedReader().use { JSONObject(it.readText()) }
        val fresh = RendererPluginDescriptorParser.parse(installed.packageName, installed.versionName, installed.versionCode, descriptor)
            .plugins.firstOrNull { it.identity == identity } ?: error("Renderer plugin '$identity' is not declared")
        require(fresh.minAndroidApi <= sdkInt && fresh.abis.any { it in supportedAbis }) {
            "Renderer plugin '$identity' is no longer compatible with this device"
        }
        val selected = selectForDeviceAbi(fresh)
            ?: throw IllegalArgumentException("Renderer plugin '$identity' has no libraries for this device ABI")
        return stager.stage(selected, installed.openAsset)
    }

    private fun selectForDeviceAbi(plugin: RendererPlugin): RendererPlugin? {
        for (abi in supportedAbis) {
            if (abi !in plugin.abis) continue
            val matched = plugin.libraries.filter { abi in it.assetPath.split('/') }
            if (matched.size == plugin.backend.requiredLibraries.size &&
                matched.map { it.fileName }.toSet() == plugin.backend.requiredLibraries) {
                return plugin.copy(abis = setOf(abi), libraries = matched)
            }
        }
        if (plugin.abis.size == 1 && plugin.abis.single() in supportedAbis &&
            plugin.libraries.none { lib -> lib.assetPath.split('/').any { it in RendererPluginDescriptorParser.abiAllowlist } } &&
            plugin.libraries.size == plugin.backend.requiredLibraries.size &&
            plugin.libraries.map { it.fileName }.toSet() == plugin.backend.requiredLibraries) {
            return plugin
        }
        return null
    }

    companion object {
        fun processAbis(): List<String> =
            (if (android.os.Process.is64Bit()) android.os.Build.SUPPORTED_64_BIT_ABIS
            else android.os.Build.SUPPORTED_32_BIT_ABIS)
                .toList()
                .ifEmpty { android.os.Build.SUPPORTED_ABIS.toList() }
    }

    private fun verifyAssets(plugin: RendererPlugin, openAsset: (String) -> java.io.InputStream): Result<Unit> = runCatching {
        val buffer = ByteArray(64 * 1024)
        val hexDigits = "0123456789abcdef".toCharArray()
        plugin.libraries.forEach { library ->
            val digest = MessageDigest.getInstance("SHA-256")
            openAsset(library.assetPath).use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            val raw = digest.digest()
            val hex = CharArray(raw.size * 2)
            for (i in raw.indices) {
                val v = raw[i].toInt() and 0xff
                hex[i * 2] = hexDigits[v ushr 4]
                hex[i * 2 + 1] = hexDigits[v and 0x0f]
            }
            val actual = String(hex)
            require(actual == library.sha256) { "SHA-256 mismatch for ${library.fileName}" }
        }
    }
}
