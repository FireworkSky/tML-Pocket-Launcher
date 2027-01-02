package app.com.tmlpocket.feature.game

import java.io.File
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

internal object CrashDiagnostics {
    private val processHeader = Regex("""^-{3,} pid (\d+) at .*""")
    private val threadHeader = Regex("""^"([^"]+)".*""")
    private val threadtime = Regex("""^\S+\s+\S+\s+(\d+)\s+\d+\s+([VDIWEFA])\s+([^:]+?)\s*:\s?(.*)$""")
    private val important = Regex("fatal|stack overflow|unhandled exception|accessviolationexception|timed out|no focused window", RegexOption.IGNORE_CASE)

    fun anrThreads(trace: File, pid: Int): String {
        val threadNames = listOf("main", "SDLActivity", "Main Thread", "SDLThread", "RenderThread")
        val stacks = linkedMapOf<String, StringBuilder>()
        var target = true // Some devices omit the process delimiter.
        var current: StringBuilder? = null
        trace.bufferedReader().useLines { lines ->
            for (line in lines) {
                when {
                    line.startsWith("----- pid ") -> {
                        target = processHeader.matchEntire(line)?.groupValues?.get(1)?.toIntOrNull() == pid
                        current = null
                    }
                    line.startsWith("----- end ") -> { target = false; current = null }
                    !target -> continue
                    line.startsWith('"') -> {
                        val name = threadHeader.matchEntire(line)?.groupValues?.get(1).orEmpty()
                        current = if (name in threadNames &&
                            name !in stacks) StringBuilder().also { stacks[name] = it } else null
                        current?.appendLine(line.take(500))
                    }
                    line.isBlank() -> current = null
                    line.startsWith("  ") -> current?.let { if (it.length < 5000) it.appendLine(line.take(600)) }
                }
            }
        }
        return threadNames
            .mapNotNull { stacks[it]?.toString()?.trimEnd() }.joinToString("\n\n")
            .ifBlank { "No main or render thread stack for this process in the system trace." }
    }

    val sessionPattern = Regex("[a-f0-9-]{36}")

    // Read only finalized, immutable metadata after collection. A missing report or an
    // ambiguous start time cannot establish consecutive failures.
    fun failedBootStreak(directory: File, limit: Int = 4): Int {
        val sessions = directory.listFiles { file ->
            file.isDirectory && sessionPattern.matches(file.name)
        } ?: return 0
        val ordered = sessions.map { folder ->
            val started = try {
                metadata(File(folder, "session.json").readText()).optLong("started")
            } catch (_: IOException) {
                return 0
            }
            if (started <= 0) return 0
            started to folder
        }.groupBy({ it.first }, { it.second }).toSortedMap(reverseOrder())

        var streak = 0
        for (group in ordered.values) {
            if (group.any { folder ->
                    !File(folder, "report.log").isFile || File(folder, "first-frame").exists() ||
                        File(folder, "normal-exit").exists() || File(folder, "user-exit").exists()
                }) break
            streak += group.size
            if (streak >= limit) return limit.coerceAtLeast(0)
        }
        return streak
    }

    fun metadata(text: String): JSONObject = try {
        if (text.isBlank()) JSONObject() else JSONObject(text)
    } catch (_: JSONException) {
        JSONObject()
    }

    fun startTime(session: JSONObject, process: JSONObject, now: Long): Long? =
        session.optLong("started").takeIf { it in 1L..now }
            ?: process.optLong("started").takeIf { it in 1L..now }

    // A log can rotate between checking its path and opening or reading it.
    fun readLog(file: File, consume: (Sequence<String>) -> Unit) {
        try {
            if (file.isFile) file.useLines(block = consume)
        } catch (_: IOException) {
            // Keep the lines already collected and continue with the next file.
        } catch (_: SecurityException) {
            // Optional evidence may be inaccessible.
        }
    }

    fun processLog(files: List<File>): String {
        val errors = ArrayDeque<String>()
        val recent = ArrayDeque<String>()
        for (file in files) readLog(file) { lines ->
            for (line in lines) {
                val entry = line.take(1200)
                if ("error]" in entry || "[stderr]" in entry || important.containsMatchIn(entry)) {
                    if (errors.size == 32) errors.removeFirst()
                    errors.addLast(entry)
                }
                if (recent.size == 32) recent.removeFirst()
                recent.addLast(entry)
            }
        }
        return (errors.joinToString("\n").takeLast(10000) + "\n" +
            recent.filterNot { it in errors }.joinToString("\n").takeLast(6000)).trim()
    }

    fun gameLog(files: List<File>, pid: Int): String {
        val latest = ArrayDeque<String>()
        val failures = ArrayDeque<String>()
        for (file in files) readLog(file) { lines ->
            for (line in lines) {
                val match = threadtime.matchEntire(line) ?: continue
                val (_, process, level, tag, message) = match.groupValues
                if (process.toIntOrNull() != pid) continue
                val entry = line.take(900)
                if (tag in setOf("DOTNET", "AndroidRuntime", "libc") && level in listOf("E", "F", "A") ||
                    important.containsMatchIn(message)) {
                    if (failures.size < 48) failures.addLast(entry)
                }
                if (tag in setOf("tMLPocketCoreClr", "tMLPocketStatus", "SDL", "DOTNET", "FNA3D", "app_process64", "AndroidRuntime") ||
                    level in listOf("E", "F", "A")) {
                    if ("fna-touch: polls=" in message) continue
                    if (latest.size == 40) latest.removeFirst()
                    latest.addLast(entry)
                }
            }
        }
        return buildString {
            if (failures.isNotEmpty()) appendLine(failures.joinToString("\n").take(10000))
            append(latest.filterNot { it in failures }.joinToString("\n").takeLast(11000))
        }.trim().ifEmpty { "No diagnostic logs captured for the game process." }
    }
}
