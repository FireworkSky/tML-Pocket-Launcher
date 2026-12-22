package app.com.tmlpocket.feature.launcher.ui

import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkshopPackTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun rejectsInvalidBundleBeforeWritingAndKeepsTheSource() {
        val source = temporary.newFile("incomplete.zip")
        ZipOutputStream(source.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("../not-a-model"))
            zip.write(1)
            zip.closeEntry()
        }
        val slot = File(temporary.root, "inactive")
        assertThrows(IOException::class.java) { WorkshopPack.copy(source, slot) { error("Unexpected progress") } }
        assertTrue(source.exists())
        assertFalse(slot.exists())
        assertFalse(File(temporary.root, "not-a-model").exists())
        assertNull(WorkshopPack.installed(slot))
    }

    @Test fun expandedGlossaryAcceptsFutureColumnsAndWholeTitleAliases() {
        val file = File(temporary.root, WorkshopTermPack.FILE)
        assertNull(WorkshopTermPack.load(temporary.root))
        file.writeText("fr\ten\tde\nRetour\tReturn\tRückkehr\tFargo's Souls: Returnal\n")
        val terms = WorkshopTermPack.load(temporary.root)!!
        assertEquals("Retour", terms.lookup("FARGO’S SOULS: Returnal", "fr"))
        assertEquals("Return", terms.lookup("Rückkehr", "en"))
        assertEquals("Rückkehr", terms.lookup("Retour", "de"))
        assertNull(terms.lookup("Return", "pt"))
        assertNull(terms.lookup("Return DLC", "de"))
        file.appendText("Autre\tOther\tAndere\tReturn\n")
        assertThrows(IOException::class.java) { WorkshopTermPack.load(temporary.root) }
        file.writeText("en\tfr\n+5%\t-5%\n")
        assertThrows(IOException::class.java) { WorkshopTermPack.load(temporary.root) }
    }

    @Test fun grammarResourcesPreserveTheModelPromptAndNumbers() {
        val hint = WorkshopTerms.prompt("Health bar", true, "")
        assertTrue(hint.endsWith("\n\n"))
        assertTrue(hint.contains(WorkshopLexicon.get("terms.healthBar")))
        assertEquals(WorkshopLexicon.get("terraria.fables"), WorkshopTerraria.normalize("Calamity Fables", "Calamity Fables"))
        assertNull(WorkshopWords.checked("+5% damage", "-5%" + WorkshopLexicon.get("terraria.damage"), "zh", false))
    }
}
