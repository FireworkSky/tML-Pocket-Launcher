package app.com.tmlpocket.feature.launcher

import android.app.Application
import android.os.Process
import app.com.tmlpocket.core.platform.NativeArchive
import app.com.tmlpocket.core.platform.NativeLaunchVerify
import app.com.tmlpocket.core.platform.PackageTreeResult
import app.com.tmlpocket.feature.installation.domain.ArchiveZipBackend
import app.com.tmlpocket.feature.installation.domain.ArchiveZipEntry
import app.com.tmlpocket.feature.installation.domain.ArchiveZipLimits
import app.com.tmlpocket.feature.installation.domain.ArchiveZipRegistry
import app.com.tmlpocket.feature.installation.domain.ArchiveZipSummary
import app.com.tmlpocket.feature.installation.domain.PackageTreeEntry
import app.com.tmlpocket.feature.installation.domain.PackageTreeScanResult
import app.com.tmlpocket.feature.installation.domain.PackageTreeScanner
import app.com.tmlpocket.feature.installation.domain.PackageTreeScannerRegistry
import java.io.File
import java.io.IOException

class LauncherApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        PackageTreeScannerRegistry.instance = object : PackageTreeScanner {
            override fun scan(root: File): PackageTreeScanResult? {
                val result = NativeLaunchVerify.scanTree(root) ?: return null
                return when (result) {
                    is PackageTreeResult.Failure -> PackageTreeScanResult.Failure(result.message)
                    is PackageTreeResult.Ok -> PackageTreeScanResult.Ok(
                        result.entries.map { PackageTreeEntry(it.path, it.directory, it.size) }
                    )
                }
            }
        }
        ArchiveZipRegistry.instance = object : ArchiveZipBackend {
            override fun list(
                archive: File,
                limits: ArchiveZipLimits,
                cancelled: () -> Boolean,
            ): List<ArchiveZipEntry> {
                if (cancelled()) throw java.util.concurrent.CancellationException("Operation canceled.")
                val entries = NativeArchive.listEntries(
                    archive,
                    limits.maxArchiveBytes,
                    limits.maxTotalBytes,
                    limits.maxFileBytes,
                    limits.maxEntries,
                    limits.maxNameBytes,
                    limits.maxDepth,
                ) ?: throw IOException("The archive service is unavailable.")
                return entries.map {
                    ArchiveZipEntry(it.name, it.directory, it.size, it.compressedSize, it.crc, it.method)
                }
            }

            override fun readEntries(
                archive: File,
                names: List<String>,
                limits: ArchiveZipLimits,
            ): List<ByteArray?> = NativeArchive.readEntries(
                archive,
                names,
                limits.maxArchiveBytes,
                limits.maxTotalBytes,
                limits.maxFileBytes,
                limits.maxReadBytes,
            ) ?: throw IOException("The archive service is unavailable.")

            override fun extract(
                archive: File,
                destination: File?,
                prefix: String?,
                saveOnly: Boolean,
                syncFiles: Boolean,
                limits: ArchiveZipLimits,
                cancelled: () -> Boolean,
                progress: (String, Int, Int) -> Unit,
            ): ArchiveZipSummary {
                val summary = NativeArchive.extract(
                    archive,
                    destination,
                    prefix,
                    saveOnly,
                    syncFiles,
                    limits.maxArchiveBytes,
                    limits.maxTotalBytes,
                    limits.maxFileBytes,
                    limits.maxEntries,
                    limits.maxNameBytes,
                    limits.maxDepth,
                    cancelled,
                ) { stage, current, total -> progress(stage, current, total) }
                    ?: throw IOException("The archive service is unavailable.")
                return ArchiveZipSummary(summary.entries, summary.files, summary.bytes)
            }

            override fun writeFiles(
                destination: File,
                files: List<Pair<String, File>>,
                sync: Boolean,
                compress: Boolean,
                limits: ArchiveZipLimits,
                cancelled: () -> Boolean,
                progress: (String, Int, Int) -> Unit,
            ): ArchiveZipSummary {
                val summary = NativeArchive.writeFiles(
                    destination,
                    files,
                    sync,
                    compress,
                    limits.maxTotalBytes,
                    limits.maxEntries,
                    limits.maxNameBytes,
                    limits.maxDepth,
                    cancelled,
                ) { stage, current, total -> progress(stage, current, total) }
                    ?: throw IOException("The archive writer is unavailable.")
                return ArchiveZipSummary(summary.entries, summary.files, summary.bytes)
            }

            override fun writeTree(
                sourceRoot: File,
                destination: File,
                roots: List<String>,
                sync: Boolean,
                limits: ArchiveZipLimits,
                cancelled: () -> Boolean,
                progress: (String, Int, Int) -> Unit,
            ): ArchiveZipSummary {
                val summary = NativeArchive.writeTree(
                    sourceRoot,
                    destination,
                    roots,
                    sync,
                    limits.maxTotalBytes,
                    limits.maxEntries,
                    limits.maxNameBytes,
                    limits.maxDepth,
                    cancelled,
                ) { stage, current, total -> progress(stage, current, total) }
                    ?: throw IOException("The archive service is unavailable.")
                return ArchiveZipSummary(summary.entries, summary.files, summary.bytes)
            }
        }
        val process = if (android.os.Build.VERSION.SDK_INT >= 28) getProcessName()
            else java.io.File("/proc/self/cmdline").inputStream().bufferedReader().use { it.readText().substringBefore('\u0000') }
        if (process != packageName) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                runCatching { LauncherDiagnostics.record(this, thread, error) }
            } finally {
                if (previous != null) previous.uncaughtException(thread, error)
                else Process.killProcess(Process.myPid())
            }
        }
    }
}
