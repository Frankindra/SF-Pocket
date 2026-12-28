package com.retrosnes.emulator.ui

import com.retrosnes.emulator.gl.AspectRatio
import com.retrosnes.emulator.gl.ShaderType
import com.retrosnes.emulator.input.CrystalPalette
import com.retrosnes.emulator.input.SkinTheme
import com.retrosnes.emulator.library.CheatsDatabase
import com.retrosnes.emulator.library.ConsoleType
import com.retrosnes.emulator.library.PlaytimeManager
import com.retrosnes.emulator.pkvault.PkLegalityAndDataEngine
import com.retrosnes.emulator.pkvault.PkSaveEngine
import com.superfrank.pocketbuddy.PocketBuddyLocale
import com.superfrank.pocketbuddy.TamaSpriteCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class LocalizationRegressionTest {

    private val forbiddenSpanishTokens = listOf(
        "Clásico", "Pantalla", "Retrícula", "Suavizado", "Translúcido", "Cristal ",
        "Sin jugar", "Salud", "Economía", "Ninguno", "Fuerte", "Ensueño", "Bóveda",
        "Huraña", "Pícara", "Osada", "Dócil", "Plácida", "Agitada", "Floja",
        "Miedosa", "Tímida", "Alocada", "Objetos", "Vidas", "Poder", "Magia",
        "Tiempo", "Combate", "Armas", "Exploración", "Eventos", "Progreso",
        "Poción", "Baya ", "Garra ", "Revest.", "Carbón", "Colmillo", "Pañuelo",
        "Portátil", "Doble Pantalla", "integrado"
    )

    private fun readStringKeys(xmlFile: File): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xmlFile)
        val nodes = doc.getElementsByTagName("string")
        val map = LinkedHashMap<String, String>()
        for (i in 0 until nodes.length) {
            val node = nodes.item(i)
            val name = node.attributes?.getNamedItem("name")?.nodeValue ?: continue
            map[name] = node.textContent ?: ""
        }
        return map
    }

    @Test
    fun xmlResourcesHaveExactParityAndCleanEnglishBase() {
        val candidates = listOf(File("src/main/res"), File("app/src/main/res"))
        val resDir = candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src/main/res from ${File(".").absolutePath}")

        val en = readStringKeys(File(resDir, "values/strings.xml"))
        val es = readStringKeys(File(resDir, "values-es/strings.xml"))

        assertEquals("Missing keys in EN: ${es.keys - en.keys}", emptySet<String>(), es.keys - en.keys)
        assertEquals("Missing keys in ES: ${en.keys - es.keys}", emptySet<String>(), en.keys - es.keys)

        val spanishChars = Regex("[áéíóúñÁÉÍÓÚÑ¡¿]")
        for ((key, value) in en) {
            val sanitized = value
                .replace("Pokémon", "")
                .replace("Poké", "")
                .replace("Español", "")
            assertFalse("EN string '$key' contains Spanish chars: '$value'", spanishChars.containsMatchIn(sanitized))
        }
    }

    @Test
    fun englishModeHasNoSpanishUiLabels() {
        AppLanguageManager.testOverrideSpanish = false
        PocketBuddyLocale.isSpanishOverride = false
        try {
            val allEnglishStrings = mutableListOf<Pair<String, String>>()
            ShaderType.entries.forEach { allEnglishStrings.add("ShaderType.${it.name}" to it.displayName) }
            AspectRatio.entries.forEach { allEnglishStrings.add("AspectRatio.${it.name}" to it.displayName) }
            CrystalPalette.entries.forEach { allEnglishStrings.add("CrystalPalette.${it.name}" to it.label) }
            ConsoleType.entries.forEach { allEnglishStrings.add("ConsoleType.${it.id}" to it.subtitle) }
            // Verify SkinTheme English names directly from source (SkinTheme constructor calls Android Color.parseColor)
            val skinCandidates = listOf(
                File("src/main/java/com/retrosnes/emulator/input/SkinTheme.kt"),
                File("app/src/main/java/com/retrosnes/emulator/input/SkinTheme.kt")
            )
            val skinFile = skinCandidates.first { it.isFile }
            val skinRegex = Regex("""SkinTheme\("([^"]+)",\s*ConsoleType\.\w+,\s*"([^"]+)"""")
            skinRegex.findAll(skinFile.readText()).forEach { m ->
                allEnglishStrings.add("SkinTheme.${m.groupValues[1]}" to m.groupValues[2])
            }
            allEnglishStrings.add("PlaytimeManager(0)" to PlaytimeManager.formatPlaytime(0L))
            CheatsDatabase.catalog.forEach { game ->
                game.cheats.forEach { c ->
                    allEnglishStrings.add("Cheat.${game.gameDisplayName}.title" to c.title)
                    allEnglishStrings.add("Cheat.${game.gameDisplayName}.desc" to c.description)
                    allEnglishStrings.add("Cheat.${game.gameDisplayName}.cat" to c.category)
                }
            }
            PkLegalityAndDataEngine.NATURE_NAMES.forEachIndexed { idx, name ->
                allEnglishStrings.add("Nature[$idx]" to name)
            }
            PkLegalityAndDataEngine.POKEBALL_NAMES.forEach { (id, name) ->
                allEnglishStrings.add("Ball[$id]" to name)
            }
            for (gen in listOf(
                PkSaveEngine.SaveGeneration.GEN1,
                PkSaveEngine.SaveGeneration.GEN2,
                PkSaveEngine.SaveGeneration.GEN3,
                PkSaveEngine.SaveGeneration.GEN4_HGSS,
                PkSaveEngine.SaveGeneration.GEN6_ORAS,
                PkSaveEngine.SaveGeneration.GEN7_USUM
            )) {
                PkLegalityAndDataEngine.getSelectableItemsForSaveGen(gen).forEach { (id, name) ->
                    allEnglishStrings.add("Item.${gen.name}[$id]" to name)
                }
            }
            TamaSpriteCatalog.MENU_LABELS_6.forEachIndexed { idx, label ->
                allEnglishStrings.add("PocketBuddy.MENU[$idx]" to label)
            }

            for ((src, text) in allEnglishStrings) {
                for (bad in forbiddenSpanishTokens) {
                    assertFalse(
                        "Spanish token '$bad' leaked in EN mode at $src = '$text'",
                        text.contains(bad, ignoreCase = false)
                    )
                }
            }
        } finally {
            AppLanguageManager.testOverrideSpanish = null
            PocketBuddyLocale.isSpanishOverride = null
        }
    }

    @Test
    fun spanishModeReturnsSpanishTranslations() {
        AppLanguageManager.testOverrideSpanish = true
        PocketBuddyLocale.isSpanishOverride = true
        try {
            assertEquals("Pantalla Completa", AspectRatio.STRETCHED.displayName)
            assertEquals("LCD Retrícula", ShaderType.LCD_GRID.displayName)
            assertEquals("Sin jugar", PlaytimeManager.formatPlaytime(0L))
            assertEquals("Fuerte (Neutra)", PkLegalityAndDataEngine.NATURE_NAMES[0])
            assertEquals("Ensueño Ball (Gen 5)", PkLegalityAndDataEngine.POKEBALL_NAMES[25])
            assertEquals("CURAR", TamaSpriteCatalog.MENU_LABELS_6[2])
            assertTrue(CrystalPalette.RED.label.contains("Cristal"))
            assertTrue(ConsoleType.SNES.subtitle.contains("Clásico"))
        } finally {
            AppLanguageManager.testOverrideSpanish = null
            PocketBuddyLocale.isSpanishOverride = null
        }
    }
}
