package app.com.tmlpocket.feature.launcher

import java.io.BufferedInputStream
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.json.JSONObject
import org.w3c.dom.Element
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.tukaani.xz.XZInputStream

class LauncherStringsLocaleTest {
    private val sourceRoot = listOf(File("src/main"), File("app/src/main"), File("android/app/src/main"))
        .first { it.resolve("assets/launcher-strings.xz").isFile }

    private val catalog by lazy {
        val asset = sourceRoot.resolve("assets/launcher-strings.xz")
        XZInputStream(BufferedInputStream(asset.inputStream())).bufferedReader(Charsets.UTF_8).use {
            JSONObject(it.readText())
        }
    }

    @Test
    fun everyLauncherStringHasCompleteTranslationsAndMatchingPlaceholders() {
        val source = catalog.getJSONArray("k")
        val keys = (0 until source.length()).map(source::getString)
        assertTrue(keys.isNotEmpty() && keys.none(String::isBlank))
        assertEquals("Duplicate launcher keys", keys.size, keys.toSet().size)
        val fields = Regex("""\{[A-Za-z0-9_]+}""")
        fun placeholders(text: String) = fields.findAll(text).map { it.value }.sorted().toList()
        for (locale in listOf("en", "ru", "es", "pt")) {
            val translations = catalog.getJSONArray(locale)
            assertEquals(locale, keys.size, translations.length())
            keys.forEachIndexed { i, key ->
                val value = translations.getString(i)
                assertTrue("Empty $locale translation for $key", value.isNotBlank())
                assertEquals("$locale placeholders for $key", placeholders(key), placeholders(value))
            }
        }
    }

    @Test
    fun androidStringsHaveMatchingKeysAndFormatArguments() {
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        fun strings(directory: String): Map<String, String> {
            val nodes = parser.parse(sourceRoot.resolve("res/$directory/strings.xml")).getElementsByTagName("string")
            return buildMap {
                for (i in 0 until nodes.length) {
                    val node = nodes.item(i) as Element
                    if (node.getAttribute("translatable") == "false") continue
                    val key = node.getAttribute("name")
                    assertTrue("$directory empty $key", node.textContent.isNotBlank())
                    assertTrue("$directory duplicate $key", put(key, node.textContent) == null)
                }
            }
        }
        val args = Regex("""%(?:\d+\$)?[a-zA-Z]""")
        fun formats(text: String) = args.findAll(text.replace("%%", "")).map { it.value }.sorted().toList()
        val defaults = strings("values")
        for (locale in listOf("zh-rCN", "ru", "es", "pt")) {
            val local = strings("values-$locale")
            assertEquals(locale, defaults.keys, local.keys)
            for ((key, value) in local) {
                assertEquals("$locale $key", formats(defaults.getValue(key)), formats(value))
            }
        }
    }

    @Test
    fun performanceSettingsHaveTranslationsInAllSupportedLocales() {
        val root = catalog
        val keys = root.getJSONArray("k")
        val locales = listOf("en", "ru", "es", "pt")
        val indexByKey = buildMap {
            for (i in 0 until keys.length()) put(keys.getString(i), i)
        }
        for (locale in locales) {
            assertEquals(keys.length(), root.getJSONArray(locale).length())
        }
        for (source in REQUIRED_PERFORMANCE_STRINGS) {
            val index = indexByKey[source]
            assertTrue("Missing translation key: $source", index != null)
            for (locale in locales) {
                assertTrue(
                    "Missing $locale translation: $source",
                    root.getJSONArray(locale).optString(index!!).isNotBlank(),
                )
            }
        }
    }

    private companion object {
        val REQUIRED_PERFORMANCE_STRINGS = listOf(
            "性能模式",
            "高性能",
            "极致性能",
            "超极限性能",
            "自定义性能",
            "推荐模式：均衡模式",
            "CPU 调度",
            "ADPF 帧目标",
            "温控策略",
            ".NET 垃圾回收",
            "系统默认",
            "大核绑定",
            "大核 + 提权",
            "极限提权",
            "115% 宽松",
            "100% 标准",
            "92% 主动",
            "85% 激进",
            "78% 超极限",
            "关闭",
            "较早降负载",
            "常规步进",
            "延后降负载",
            "仅系统保护",
            "极限保护",
            "温和压缩",
            "低延迟",
            "大 Gen0",
            "最大 Gen0",
            "极限 Gen0",
            "控制游戏主线程的核心绑定与调度优先级。",
            "向系统电源管理器报告的帧耗时预算，比例越低越激进。",
            "控制设备升温时启动器侧触发降负载的阈值。",
            "调整 CoreCLR 托管堆压缩策略与 Gen0 内存预算。",
            "超极限性能会拉满 CPU 提权、ADPF 帧目标、GPU 高频与 GC 裕量，建议配合散热背夹使用。",
            "当前自定义性能包含极致/超极限激进项，设备可能更快发热并增加耗电。",
            "性能核绑定 + 主线程优先级提升（nice=-4）",
            "性能核绑定 + 主线程极限提权（nice=-6）",
            "超极限目标（78% 帧预算）",
            "超极限 Gen0 裕量 + 99% 高内存阈值",
        )
    }
}
