package app.com.tmlpocket.feature.mods

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ModTextTranslationTest {
    @Test fun preservesMarkupWhitespaceFormattingAndIdentifiers() = runBlocking {
        val requests = mutableListOf<String>()
        val translator = ModTextTranslation { input ->
            requests.addAll(input)
            input.map { it.uppercase() }
        }
        val source = "  [c/FF00AA:power] [i:42] {0} %1\$s 15%\r\n[code]var x=2[/code] Mods.Test.Key https://example.org\n"
        assertEquals(listOf(source.replace("power", "POWER")), translator.translate(listOf(source)))
        assertEquals(listOf("power"), requests)
    }

    @Test fun batchesDistinctInputsInOrderAndReusesCache() = runBlocking {
        val batches = mutableListOf<List<String>>()
        val translator = ModTextTranslation { input -> batches.add(input.toList()); input.map { it.uppercase() } }
        val titles = ('a'..'z').map { "title $it" }
        assertEquals((titles + titles).map { it.uppercase() }, translator.translate(titles + titles))
        assertEquals(listOf(24, 2), batches.map { it.size })
        assertEquals(titles.reversed().map { it.uppercase() }, translator.translate(titles.reversed()))
        assertEquals(2, batches.size)
    }

    @Test fun rejectsUnexpectedMarkupFromTheModel() = runBlocking {
        val translator = ModTextTranslation { listOf("[i:10]") }
        assertEquals(listOf("A title"), translator.translate(listOf("A title")))
    }

    @Test fun rejectsPartialResponsesAndRetries() = runBlocking {
        var calls = 0
        val translator = ModTextTranslation { input ->
            calls++
            if (calls == 1) emptyList() else input
        }
        assertTrue(runCatching { translator.translate(listOf("example")) }.isFailure)
        assertEquals(listOf("example"), translator.translate(listOf("example")))
        assertEquals(2, calls)
    }
}
