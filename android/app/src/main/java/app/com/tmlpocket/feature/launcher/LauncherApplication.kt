package app.com.tmlpocket.feature.launcher

import android.app.Application
import android.os.Process
import app.com.tmlpocket.core.platform.NativeLaunchVerify
import app.com.tmlpocket.core.platform.PackageTreeResult
import app.com.tmlpocket.feature.installation.domain.PackageTreeEntry
import app.com.tmlpocket.feature.installation.domain.PackageTreeScanResult
import app.com.tmlpocket.feature.installation.domain.PackageTreeScanner
import app.com.tmlpocket.feature.installation.domain.PackageTreeScannerRegistry
import java.io.File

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
