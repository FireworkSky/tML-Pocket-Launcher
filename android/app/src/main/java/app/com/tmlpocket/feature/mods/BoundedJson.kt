package app.com.tmlpocket.feature.mods

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.PushbackReader
import java.io.SequenceInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import org.json.JSONArray
import org.json.JSONObject

/** Bounded reads and a streaming parser for small untrusted launcher JSON inputs. */
internal object BoundedJson {
    fun readBytes(file: File, maxBytes: Long, allowEmpty: Boolean = false): ByteArray {
        require(maxBytes in 0..Int.MAX_VALUE)
        val path = file.toPath()
        val attrs = try {
            Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: Exception) {
            throw IllegalArgumentException("File is missing: ${file.name}")
        }
        require(attrs.isRegularFile && !attrs.isSymbolicLink) { "Not a regular file: ${file.name}" }
        val min = if (allowEmpty) 0L else 1L
        require(attrs.size() in min..maxBytes) { "The file is too large." }
        val output = ByteArray(minOf(attrs.size() + 1, maxBytes + 1).toInt())
        var size = 0
        Files.newInputStream(path, READ, NOFOLLOW_LINKS).use { input ->
            while (size < output.size) {
                val count = input.read(output, size, output.size - size)
                if (count < 0) break
                size += count
            }
            if (size > maxBytes || input.read() >= 0) {
                throw IllegalArgumentException("The file is too large.")
            }
        }
        return output.copyOf(size)
    }

    fun readUtf8(file: File, maxBytes: Long, stripBom: Boolean = false): String {
        val text = String(readBytes(file, maxBytes, allowEmpty = true), Charsets.UTF_8)
        return if (stripBom) text.removePrefix("\uFEFF") else text
    }

    fun parseObject(bytes: ByteArray, maxBytes: Long): JSONObject {
        require(bytes.size <= maxBytes) { "The JSON file is too large." }
        return JSONObject(String(bytes, Charsets.UTF_8).removePrefix("\uFEFF"))
    }

    fun parseObject(file: File, maxBytes: Long): JSONObject =
        parseObject(readBytes(file, maxBytes, allowEmpty = true), maxBytes)

    fun parseArray(file: File, maxBytes: Long): JSONArray {
        val bytes = readBytes(file, maxBytes, allowEmpty = true)
        return JSONArray(String(bytes, Charsets.UTF_8).removePrefix("\uFEFF"))
    }

    /** Parse a mod pack without retaining arbitrary JSON object graphs in memory. */
    fun parsePack(file: File, maxBytes: Long, defaultName: String): Pair<String, List<String>> {
        require(file.length() in 1..maxBytes) { "The mod pack file is too large." }
        val path = file.toPath()
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(attrs.isRegularFile && !attrs.isSymbolicLink) { "The mod pack is not a regular file." }
        require(attrs.size() in 1..maxBytes) { "The mod pack file is too large." }
        val bounded = BoundedInputStream(Files.newInputStream(path, READ, NOFOLLOW_LINKS), maxBytes)
        bounded.use { input ->
            val prefix = ByteArray(4)
            var prefixSize = 0
            while (prefixSize < prefix.size) {
                val count = input.read(prefix, prefixSize, prefix.size - prefixSize)
                if (count < 0) break
                prefixSize += count
            }
            val charset = when {
                prefixSize >= 2 && prefix[0] == 0xff.toByte() && prefix[1] == 0xfe.toByte() -> Charsets.UTF_16LE
                prefixSize >= 2 && prefix[0] == 0xfe.toByte() && prefix[1] == 0xff.toByte() -> Charsets.UTF_16BE
                else -> Charsets.UTF_8
            }
            val combined = SequenceInputStream(ByteArrayInputStream(prefix, 0, prefixSize), input)
            val decoded = PushbackReader(InputStreamReader(combined, charset), 1)
            val first = decoded.read()
            if (first >= 0 && first != 0xFEFF) decoded.unread(first)
            val reader = JsonReader(decoded)
            reader.strictness = Strictness.STRICT
            val budget = intArrayOf(100_000)
            try {
                val result = when (reader.peek()) {
                    JsonToken.BEGIN_ARRAY -> defaultName to readStringArray(reader, budget)
                    JsonToken.BEGIN_OBJECT -> readPackObject(reader, budget)
                    else -> error("Choose a JSON file containing a mod list.")
                }
                require(reader.peek() == JsonToken.END_DOCUMENT) { "Unexpected content after the mod pack JSON." }
                return result
            } catch (failure: IllegalArgumentException) {
                throw failure
            } catch (failure: RuntimeException) {
                throw IllegalArgumentException(failure.message ?: "Invalid mod pack JSON.", failure)
            } catch (failure: java.io.IOException) {
                throw IllegalArgumentException(failure.message ?: "Invalid mod pack JSON.", failure)
            }
        }
    }

    private fun readPackObject(reader: JsonReader, budget: IntArray): Pair<String, List<String>> {
        var name: String? = null
        var mods: List<String>? = null
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            when (key) {
                "name" -> {
                    require(reader.peek() == JsonToken.STRING) { "The mod pack has no name." }
                    name = reader.nextString()
                }
                "mods" -> {
                    require(reader.peek() == JsonToken.BEGIN_ARRAY) { "The mod pack is missing its mods list." }
                    mods = readStringArray(reader, budget)
                }
                else -> skipValue(reader, 1, budget)
            }
        }
        reader.endObject()
        val resolvedName = name ?: error("The mod pack has no name.")
        val resolvedMods = mods ?: error("The mod pack is missing its mods list.")
        return resolvedName to resolvedMods
    }

    private fun readStringArray(reader: JsonReader, budget: IntArray): List<String> {
        val values = ArrayList<String>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(reader.peek() == JsonToken.STRING) {
                "Mod list entry ${values.size + 1} must be an internal mod name"
            }
            require(values.size < 4096) { "Invalid mod pack name or list" }
            val value = reader.nextString()
            require(value.length <= 4096) { "Invalid mod name" }
            values.add(value)
        }
        reader.endArray()
        return values
    }

    private fun skipValue(reader: JsonReader, depth: Int, budget: IntArray) {
        require(depth <= 32 && --budget[0] >= 0) { "The mod pack JSON is too deeply nested." }
        when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                reader.beginObject()
                while (reader.hasNext()) {
                    reader.nextName()
                    skipValue(reader, depth + 1, budget)
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                while (reader.hasNext()) skipValue(reader, depth + 1, budget)
                reader.endArray()
            }
            JsonToken.END_DOCUMENT -> error("Incomplete mod pack JSON.")
            else -> reader.skipValue()
        }
    }

    private class BoundedInputStream(input: InputStream, private val maxBytes: Long) : FilterInputStream(input) {
        private var count = 0L

        private fun advance(read: Int): Int {
            if (read > 0) {
                count += read
                if (count > maxBytes) throw IllegalArgumentException("The mod pack file is too large.")
            }
            return read
        }

        override fun read(): Int = advance(super.read())

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            advance(super.read(buffer, offset, length))
    }
}
