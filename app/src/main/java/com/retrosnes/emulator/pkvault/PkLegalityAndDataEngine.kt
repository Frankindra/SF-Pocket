package com.retrosnes.emulator.pkvault

import android.content.Context
import android.net.Uri
import android.util.Log
import com.retrosnes.emulator.library.CartridgeManager
import com.retrosnes.emulator.library.ConsoleType
import java.io.File
import java.util.zip.ZipInputStream

/**
 * PkLegalityAndDataEngine:
 * Motor de extracción dinámica desde la ROM del usuario (0 bytes con copyright pre-empaquetados)
 * + Detector de Legalidad, Legitimidad y Compatibilidad Intergeneracional (Gen 1, Gen 2 y Gen 3).
 *
 * Extrae en caliente desde cualquier ROM GBA del usuario:
 *  - gMoveNames (nombres de los 354 ataques en el idioma de la ROM)
 *  - gBattleMoves (tipo elemental, potencia, precisión y PP de cada ataque)
 *  - gBaseStats (tipos, estadísticas base, ratio de género, habilidades y crecimiento de las 386 especies)
 *  - gLevelUpLearnsets (ataques por nivel exacto de cada especie)
 *  - gTMHMLearnsets (máscara de 58 bits de MTs 01..50 y MOs 01..08 por especie)
 *  - gEvolutionTable (árbol evolutivo y nivel mínimo legal de evolución por especie)
 */
object PkLegalityAndDataEngine {

    private const val TAG = "PkLegalityEngine"

    enum class SemaphoreStatus {
        LEGITIMATE_ORIGINAL, // Verde: Original de partida y 100% legal
        LEGAL_EDITED,        // Azul/Cian: Editado en PK-Vault pero 100% legal en reglas del juego
        WARNING,             // Amarillo: Legal con advertencia (evolución/nivel o pérdida al transferir)
        ILLEGAL              // Rojo: Ilegal (ataque imposible para la especie, nivel imposible, etc.)
    }

    enum class MoveLegalityStatus {
        LEGAL_NATURAL,       // Verde: Aprendido por nivel (o pre-evolución) al nivel actual
        LEGAL_TM_HM,         // Verde: Aprendido legalmente por MT / MO / Tutor
        WARNING_HIGH_LEVEL,  // Amarillo: Lo aprende la especie pero a un nivel mayor al actual
        WARNING_GEN_LOSS,    // Amarillo: Legal pero se borrará si se transfiere al cartucho actual (Gen 1/2)
        ILLEGAL              // Rojo: Esta especie no puede aprender este ataque
    }

    data class MoveInfo(
        val id: Int,
        val name: String,
        val typeId: Int,
        val power: Int,
        val accuracy: Int,
        val pp: Int
    )

    data class SpeciesRomData(
        val nationalDex: Int,
        val type1: Int,
        val type2: Int,
        val catchRate: Int,
        val levelUpMoves: List<Pair<Int, Int>>, // Pair(level, moveId)
        val tmHmMoves: Set<Int>,                // Move IDs aprendibles por MT/MO
        val preEvolutionDex: Int,               // 0 si es etapa base
        val minEvolutionLevel: Int              // Nivel mínimo legal por evolución
    )

    data class LegalityReport(
        val status: SemaphoreStatus,
        val title: String,
        val details: List<String>,
        val transferWarnings: List<String>,
        val moveStatuses: IntArray // 4 elementos con MoveLegalityStatus.ordinal para move1..move4
    )

    // Los 58 IDs oficiales de ataques correspondientes a TM01..TM50 y HM01..HM08 en Gen 3
    private val GEN3_TM_HM_MOVE_IDS = intArrayOf(
        // TM01..TM50
        264, 337, 352, 347, 46, 92, 258, 339, 331, 237,
        241, 269, 58, 59, 63, 113, 182, 240, 202, 219,
        218, 76, 231, 85, 87, 89, 216, 91, 94, 247,
        280, 104, 115, 351, 53, 188, 201, 126, 317, 332,
        259, 263, 290, 156, 213, 168, 211, 285, 289, 315,
        // HM01..HM08
        15, 19, 57, 70, 148, 249, 127, 291
    )

    // Movimientos de Tutor universales en Gen 3 (Sustituto, Mimético, Aguante, Contoneo, Sonámbulo, Doble Filo, etc.)
    private val UNIVERSAL_TUTOR_MOVES = setOf(
        36, 38, 102, 118, 153, 156, 164, 173, 189, 196, 203, 207, 214, 244
    )

    private val NATURE_NAMES_ES = arrayOf(
        "Fuerte (Neutra)", "Huraña (+Atk -Def)", "Audaz (+Atk -Spd)", "Firme (+Atk -SpA)", "Pícara (+Atk -SpD)",
        "Osada (+Def -Atk)", "Dócil (Neutra)", "Plácida (+Def -Spd)", "Agitada (+Def -SpA)", "Floja (+Def -SpD)",
        "Miedosa (+Spd -Atk)", "Activa (+Spd -Def)", "Seria (Neutra)", "Alegre (+Spd -SpA)", "Ingenua (+Spd -SpD)",
        "Modesta (+SpA -Atk)", "Afable (+SpA -Def)", "Mansa (+SpA -Spd)", "Tímida (Neutra)", "Alocada (+SpA -SpD)",
        "Serena (+SpD -Atk)", "Amable (+SpD -Def)", "Grosera (+SpD -Spd)", "Cauta (+SpD -SpA)", "Rara (Neutra)"
    )

    private val NATURE_NAMES_EN = arrayOf(
        "Hardy (Neutral)", "Lonely (+Atk -Def)", "Brave (+Atk -Spd)", "Adamant (+Atk -SpA)", "Naughty (+Atk -SpD)",
        "Bold (+Def -Atk)", "Docile (Neutral)", "Relaxed (+Def -Spd)", "Impish (+Def -SpA)", "Lax (+Def -SpD)",
        "Timid (+Spd -Atk)", "Hasty (+Spd -Def)", "Serious (Neutral)", "Jolly (+Spd -SpA)", "Naive (+Spd -SpD)",
        "Modest (+SpA -Atk)", "Mild (+SpA -Def)", "Quiet (+SpA -Spd)", "Bashful (Neutral)", "Rash (+SpA -SpD)",
        "Calm (+SpD -Atk)", "Gentle (+SpD -Def)", "Sassy (+SpD -Spd)", "Careful (+SpD -SpA)", "Quirky (Neutral)"
    )

    val NATURE_NAMES: Array<String>
        get() = if (com.retrosnes.emulator.ui.AppLanguageManager.isSpanishActive()) NATURE_NAMES_ES else NATURE_NAMES_EN

    private val POKEBALL_NAMES_ES = linkedMapOf(
        1 to "Master Ball",
        2 to "Ultra Ball",
        3 to "Super Ball",
        4 to "Poké Ball",
        5 to "Safari Ball",
        6 to "Malla Ball (Gen 3)",
        7 to "Buceo Ball (Gen 3)",
        8 to "Nido Ball (Gen 3)",
        9 to "Acopio Ball (Gen 3)",
        10 to "Turno Ball (Gen 3)",
        11 to "Lujo Ball (Gen 3)",
        12 to "Honor Ball (Gen 3)",
        13 to "Ocaso Ball (Gen 4)",
        14 to "Sana Ball (Gen 4)",
        15 to "Veloz Ball (Gen 4)",
        16 to "Gloria Ball (Gen 4)",
        17 to "Rapid Ball (HGSS)",
        18 to "Nivel Ball (HGSS)",
        19 to "Cebo Ball (HGSS)",
        20 to "Peso Ball (HGSS)",
        21 to "Amor Ball (HGSS)",
        22 to "Amigo Ball (HGSS)",
        23 to "Luna Ball (HGSS)",
        24 to "Competi Ball (HGSS)",
        25 to "Ensueño Ball (Gen 5)",
        26 to "Ente Ball (Gen 7)"
    )

    private val POKEBALL_NAMES_EN = linkedMapOf(
        1 to "Master Ball",
        2 to "Ultra Ball",
        3 to "Great Ball",
        4 to "Poké Ball",
        5 to "Safari Ball",
        6 to "Net Ball (Gen 3)",
        7 to "Dive Ball (Gen 3)",
        8 to "Nest Ball (Gen 3)",
        9 to "Repeat Ball (Gen 3)",
        10 to "Timer Ball (Gen 3)",
        11 to "Luxury Ball (Gen 3)",
        12 to "Premier Ball (Gen 3)",
        13 to "Dusk Ball (Gen 4)",
        14 to "Heal Ball (Gen 4)",
        15 to "Quick Ball (Gen 4)",
        16 to "Cherish Ball (Gen 4)",
        17 to "Fast Ball (HGSS)",
        18 to "Level Ball (HGSS)",
        19 to "Lure Ball (HGSS)",
        20 to "Heavy Ball (HGSS)",
        21 to "Love Ball (HGSS)",
        22 to "Friend Ball (HGSS)",
        23 to "Moon Ball (HGSS)",
        24 to "Sport Ball (HGSS)",
        25 to "Dream Ball (Gen 5)",
        26 to "Beast Ball (Gen 7)"
    )

    val POKEBALL_NAMES: LinkedHashMap<Int, String>
        get() = if (com.retrosnes.emulator.ui.AppLanguageManager.isSpanishActive()) POKEBALL_NAMES_ES else POKEBALL_NAMES_EN

    fun maxLegalBallForGen(gen: Int): Int = when (gen) {
        1, 2 -> 5
        3 -> 12
        4 -> 24
        5, 6 -> 25
        7 -> 26
        else -> 12
    }

    fun maxLegalBallForSaveGen(saveGen: PkSaveEngine.SaveGeneration): Int = when (saveGen) {
        PkSaveEngine.SaveGeneration.GEN1,
        PkSaveEngine.SaveGeneration.GEN2 -> 5
        PkSaveEngine.SaveGeneration.GEN3 -> 12
        PkSaveEngine.SaveGeneration.GEN4_DP,
        PkSaveEngine.SaveGeneration.GEN4_PT -> 16
        PkSaveEngine.SaveGeneration.GEN4_HGSS -> 24
        PkSaveEngine.SaveGeneration.GEN5_BW,
        PkSaveEngine.SaveGeneration.GEN5_B2W2,
        PkSaveEngine.SaveGeneration.GEN6_XY,
        PkSaveEngine.SaveGeneration.GEN6_ORAS -> 25
        PkSaveEngine.SaveGeneration.GEN7_SM,
        PkSaveEngine.SaveGeneration.GEN7_USUM -> 26
        else -> 26
    }

    fun minDebutGenForSpecies(nationalDex: Int): Int = when {
        nationalDex <= 151 -> 1
        nationalDex <= 251 -> 2
        nationalDex <= 386 -> 3
        nationalDex <= 493 -> 4
        nationalDex <= 649 -> 5
        nationalDex <= 721 -> 6
        else -> 7
    }

    // -----------------------------------------------------------------------------------------
    // TABLAS DE GÉNERO OFICIAL POR ESPECIE (GEN 1 - GEN 7)
    // -----------------------------------------------------------------------------------------
    val GENDERLESS_SPECIES: Set<Int> = setOf(
        81, 82, 100, 101, 120, 121, 132, 137, 144, 145, 146, 150, 151,
        201, 233, 243, 244, 245, 249, 250, 251,
        292, 337, 338, 343, 344, 374, 375, 376, 377, 378, 379, 382, 383, 384, 385, 386,
        436, 437, 462, 474, 479, 480, 481, 482, 483, 484, 486, 487, 489, 490, 491, 492, 493,
        494, 599, 600, 601, 615, 622, 623, 638, 639, 640, 643, 644, 646, 647, 648, 649,
        703, 716, 717, 718, 719, 720, 721,
        772, 773, 774, 781, 785, 786, 787, 788, 789, 790, 791, 792, 793, 794, 795, 796, 797, 798, 799, 800, 801, 802, 803, 804, 805, 806, 807
    )

    val FEMALE_ONLY_SPECIES: Set<Int> = setOf(
        29, 30, 31, 113, 115, 124,
        238, 241, 242,
        314, 380,
        413, 416, 440, 478, 488,
        548, 549, 629, 630,
        669, 670, 671,
        758, 761, 762, 763
    )

    val MALE_ONLY_SPECIES: Set<Int> = setOf(
        32, 33, 34, 106, 107, 128,
        236, 237,
        313, 381,
        414, 475,
        538, 539, 627, 628, 641, 642, 645,
        766
    )

    fun getAllowedGendersForSpecies(nationalDex: Int): List<Int> = when (nationalDex) {
        in GENDERLESS_SPECIES -> listOf(2)
        in FEMALE_ONLY_SPECIES -> listOf(1)
        in MALE_ONLY_SPECIES -> listOf(0)
        else -> listOf(0, 1)
    }

    fun sanitizeGenderForSpecies(nationalDex: Int, requestedGender: Int): Int {
        val allowed = getAllowedGendersForSpecies(nationalDex)
        if (requestedGender in allowed) return requestedGender
        return allowed.first()
    }

    fun defaultLanguageForLocale(): Int {
        val lang = java.util.Locale.getDefault().language.lowercase()
        return when {
            lang.startsWith("es") -> 7
            lang.startsWith("fr") -> 3
            lang.startsWith("it") -> 4
            lang.startsWith("de") -> 5
            lang.startsWith("ja") -> 1
            lang.startsWith("ko") -> 8
            else -> 2
        }
    }

    val LANGUAGE_NAMES: LinkedHashMap<Int, String> = linkedMapOf(
        7 to "ESP (Español)",
        2 to "ENG (English)",
        1 to "JPN (日本語)",
        3 to "FRA (Français)",
        5 to "DEU (Deutsch)",
        4 to "ITA (Italiano)",
        8 to "KOR (한국어)"
    )

    private val GEN2_KEY_ITEMS: Set<Int> = setOf(
        5, 6, 7, 52, 55, 56, 57, 67, 68, 69, 74, 115,
        127, 128, 129, 130, 131, 132, 133, 134, 135, 136, 137,
        175, 176, 177, 178, 180, 181, 182, 183, 184
    )

    /**
     * Exact sub-version item legality check (blocks Key Items, Mail, Griseous Orb in D/P,
     * ORAS Mega Stones in X/Y, and USUM Z-Crystals in S/M).
     */
    fun isItemLegalForSaveGen(itemId: Int, targetSaveGen: PkSaveEngine.SaveGeneration): Boolean {
        if (itemId == 0) return true
        if (itemId < 0) return false
        return when (targetSaveGen) {
            PkSaveEngine.SaveGeneration.GEN1 -> false
            PkSaveEngine.SaveGeneration.GEN2 -> itemId in 1..255 && itemId !in GEN2_KEY_ITEMS
            PkSaveEngine.SaveGeneration.GEN3 -> {
                if (itemId !in 1..348) return false
                if (itemId in 121..132) return false // Mail
                if (itemId in 259..288) return false // Gen 3 Key Items
                true
            }
            PkSaveEngine.SaveGeneration.GEN4_DP -> {
                if (itemId !in 1..427) return false
                if (itemId == 112) return false      // Griseous Orb did NOT exist in Diamond/Pearl!
                if (itemId in 137..148) return false // Mail
                true
            }
            PkSaveEngine.SaveGeneration.GEN4_PT -> {
                if (itemId !in 1..427) return false
                if (itemId in 137..148) return false
                true
            }
            PkSaveEngine.SaveGeneration.GEN4_HGSS -> {
                if (itemId in 137..148) return false
                itemId in 1..427 || itemId in 492..499 // includes Apricorn Balls
            }
            PkSaveEngine.SaveGeneration.GEN5_BW -> {
                if (itemId !in 1..626) return false
                if (itemId in 137..148 || itemId in 428..491 || itemId in 500..536 || itemId in 616..626) return false
                true
            }
            PkSaveEngine.SaveGeneration.GEN5_B2W2 -> {
                if (itemId !in 1..638) return false
                if (itemId in 137..148 || itemId in 428..491 || itemId in 500..536 || itemId in 616..638) return false
                true
            }
            PkSaveEngine.SaveGeneration.GEN6_XY -> {
                if (itemId !in 1..717) return false
                if (itemId in 137..148 || itemId in 428..491 || itemId in 500..536 || itemId in 616..638 || itemId in 689..717) return false
                true
            }
            PkSaveEngine.SaveGeneration.GEN6_ORAS -> {
                if (itemId !in 1..775) return false
                if (itemId in 137..148 || itemId in 428..491 || itemId in 500..533 || itemId == 536 || itemId in 616..638 || itemId in 689..751 || itemId in 771..775) return false
                true
            }
            PkSaveEngine.SaveGeneration.GEN7_SM -> {
                if (itemId !in 1..920) return false
                if (itemId in 137..148 || itemId in 428..491 || itemId in 500..533 || itemId == 536 || itemId in 616..638 || itemId in 689..751 || itemId in 847..903) return false
                true
            }
            PkSaveEngine.SaveGeneration.GEN7_USUM -> {
                if (itemId !in 1..959) return false
                if (itemId in 137..148 || itemId in 428..491 || itemId in 500..533 || itemId == 536 || itemId in 616..638 || itemId in 689..751 || itemId in 847..903) return false
                true
            }
            PkSaveEngine.SaveGeneration.UNKNOWN -> true
        }
    }

    fun mapOrSanitizeItemForSaveGen(
        itemId: Int,
        sourceGen: Int,
        targetSaveGen: PkSaveEngine.SaveGeneration
    ): Int {
        if (itemId <= 0 || targetSaveGen == PkSaveEngine.SaveGeneration.GEN1) return 0
        val mapped = mapOrSanitizeItemForTargetGen(itemId, sourceGen, targetSaveGen.generationNumber)
        return if (isItemLegalForSaveGen(mapped, targetSaveGen)) mapped else 0
    }

    private val ITEM_NAME_ES_TO_EN: Map<String, String> = mapOf(
        "Ninguno" to "None",
        "Poción" to "Potion",
        "Restaurar Todo" to "Full Restore",
        "Máx. Poción" to "Max Potion",
        "Revivir" to "Revive",
        "Caramelo Raro" to "Rare Candy",
        "Baya Zreza (Cura Parálisis)" to "Cheri Berry (Cures Paralysis)",
        "Baya Atania (Despierta)" to "Chesto Berry (Cures Sleep)",
        "Baya Meloc (Cura Veneno)" to "Pecha Berry (Cures Poison)",
        "Baya Safre (Cura Quemadura)" to "Rawst Berry (Cures Burn)",
        "Baya Perasi (Descongela)" to "Aspear Berry (Cures Freeze)",
        "Baya Zanama (Restaura 10 PP)" to "Leppa Berry (Restores 10 PP)",
        "Baya Aranja (Restaura 10 PS)" to "Oran Berry (Restores 10 HP)",
        "Baya Caquic (Cura Confusión)" to "Persim Berry (Cures Confusion)",
        "Baya Ziuela (Cura Todo Estado)" to "Lum Berry (Cures Any Status)",
        "Baya Zidra (Restaura 30 PS)" to "Sitrus Berry (Restores 30 HP)",
        "Baya Zidra (Restaura PS)" to "Sitrus Berry (Restores HP)",
        "Baya Lichi (+Ataque)" to "Liechi Berry (+Attack)",
        "Baya Gonlan (+Defensa)" to "Ganlon Berry (+Defense)",
        "Baya Aslac (+Velocidad)" to "Salac Berry (+Speed)",
        "Baya Yapati (+At. Esp.)" to "Petaya Berry (+Sp. Atk)",
        "Baya Aricoc (+Def. Esp.)" to "Apicot Berry (+Sp. Def)",
        "Baya (Restaura 10 PS)" to "Berry (Restores 10 HP)",
        "Baya Dorada (Restaura 30 PS)" to "Gold Berry (Restores 30 HP)",
        "AntiparaBaya" to "PRZCureBerry",
        "QuemaduraBaya" to "Burnt Berry",
        "HieloBaya" to "Ice Berry",
        "MentaBaya" to "Mint Berry",
        "AmargaBaya" to "Bitter Berry",
        "MilagroBaya" to "MiracleBerry",
        "MisterioBaya (PP)" to "MysteryBerry (PP)",
        "Polvo Brillo" to "Bright Powder",
        "Hierba Blanca" to "White Herb",
        "Vestidura" to "Macho Brace",
        "Repartir Exp." to "Exp. Share",
        "Garra Rápida" to "Quick Claw",
        "Campana Alivio" to "Soothe Bell",
        "Hierba Mental" to "Mental Herb",
        "Cinta Elegida" to "Choice Band",
        "Roca del Rey" to "King's Rock",
        "Polvo Plata" to "Silver Powder",
        "Moneda Amuleto" to "Amulet Coin",
        "Rocío Bondad" to "Soul Dew",
        "Bola Humo" to "Smoke Ball",
        "Piedra Eterna" to "Everstone",
        "Cinta Focus" to "Focus Band",
        "Huevo Suerte" to "Lucky Egg",
        "Periscopio" to "Scope Lens",
        "Revest. Metálico" to "Metal Coat",
        "Restos (Leftovers)" to "Leftovers",
        "Escama Dragón" to "Dragon Scale",
        "Bola Luminosa" to "Light Ball",
        "Arena Fina" to "Soft Sand",
        "PiedraSuave" to "Soft Sand",
        "Piedra Dura" to "Hard Stone",
        "Semilla Milagro" to "Miracle Seed",
        "Gafas de Sol" to "Black Glasses",
        "Cinturón Negro" to "Black Belt",
        "Imán" to "Magnet",
        "Agua Mística" to "Mystic Water",
        "Pico Afilado" to "Sharp Beak",
        "Flecha Venenosa" to "Poison Barb",
        "Antiderretir" to "Never-Melt Ice",
        "Hechizo" to "Spell Tag",
        "Cuchara Torcida" to "Twisted Spoon",
        "Carbón" to "Charcoal",
        "Colmillo Dragón" to "Dragon Fang",
        "Pañuelo Seda" to "Silk Scarf",
        "Rosa Mística / Pañuelo" to "Pink Bow",
        "Mejora (Up-Grade)" to "Up-Grade",
        "Campana Concha" to "Shell Bell",
        "Vidasfera (Gen 4)" to "Life Orb (Gen 4)",
        "Banda Focus (Gen 4)" to "Focus Sash (Gen 4)",
        "Pañuelo Elegido (Gen 4)" to "Choice Scarf (Gen 4)",
        "Gafas Elegidas (Gen 4)" to "Choice Specs (Gen 4)",
        "Mineral Evol. (Gen 5)" to "Eviolite (Gen 5)",
        "Casco Dentado (Gen 5)" to "Rocky Helmet (Gen 5)",
        "Globo Helio (Gen 5)" to "Air Balloon (Gen 5)",
        "Lazo Destino" to "Destiny Knot",
        "Seguro Debilidad (Gen 6)" to "Weakness Policy (Gen 6)",
        "Chaleco Asalto (Gen 6)" to "Assault Vest (Gen 6)",
        "Gafa Protectora (Gen 6)" to "Safety Goggles (Gen 6)",
        "Gengarita (Mega)" to "Gengarite (Mega)",
        "Gardevoirita (Mega)" to "Gardevoirite (Mega)",
        "Ampharosita (Mega)" to "Ampharosite (Mega)",
        "Venusaurita (Mega)" to "Venusaurite (Mega)",
        "Charizardita X (Mega)" to "Charizardite X (Mega)",
        "Blastoisita (Mega)" to "Blastoisite (Mega)",
        "Mewtwoita X (Mega)" to "Mewtwonite X (Mega)",
        "Mewtwoita Y (Mega)" to "Mewtwonite Y (Mega)",
        "Blazikenita (Mega)" to "Blazikenite (Mega)",
        "Tyranitarita (Mega)" to "Tyranitarite (Mega)",
        "Scizorita (Mega)" to "Scizorite (Mega)",
        "Lucarita (Mega)" to "Lucarionite (Mega)",
        "Gyaradosita (Mega)" to "Gyaradosite (Mega)",
        "Charizardita Y (Mega)" to "Charizardite Y (Mega)",
        "Alakazamita (Mega)" to "Alakazite (Mega)",
        "Garchompita (Mega)" to "Garchompite (Mega)",
        "Swampertita (Mega)" to "Swampertite (Mega)",
        "Sceptilita (Mega)" to "Sceptilite (Mega)",
        "Metagrossita (Mega)" to "Metagrossite (Mega)",
        "Salamencita (Mega)" to "Salamencite (Mega)",
        "Normastal Z (Gen 7)" to "Normalium Z (Gen 7)",
        "Pirostal Z (Gen 7)" to "Firium Z (Gen 7)",
        "Hidrostal Z (Gen 7)" to "Waterium Z (Gen 7)",
        "Electrostal Z (Gen 7)" to "Electrium Z (Gen 7)",
        "Fitostal Z (Gen 7)" to "Grassium Z (Gen 7)",
        "Criostal Z (Gen 7)" to "Icium Z (Gen 7)",
        "Lizastal Z (Gen 7)" to "Fightinium Z (Gen 7)",
        "Toxistal Z (Gen 7)" to "Poisonium Z (Gen 7)",
        "Geostal Z (Gen 7)" to "Groundium Z (Gen 7)",
        "Aerostal Z (Gen 7)" to "Flyinium Z (Gen 7)",
        "Psicostal Z (Gen 7)" to "Psychium Z (Gen 7)",
        "Insectostal Z (Gen 7)" to "Buginium Z (Gen 7)",
        "Litostal Z (Gen 7)" to "Rockium Z (Gen 7)",
        "Espectrostal Z (Gen 7)" to "Ghostium Z (Gen 7)",
        "Dracostal Z (Gen 7)" to "Dragonium Z (Gen 7)",
        "Nictostal Z (Gen 7)" to "Darkinium Z (Gen 7)",
        "Metalostal Z (Gen 7)" to "Steelium Z (Gen 7)",
        "Feeristal Z (Gen 7)" to "Fairium Z (Gen 7)"
    )

    private fun localizeItemName(esName: String): String =
        if (com.retrosnes.emulator.ui.AppLanguageManager.isSpanishActive()) esName else (ITEM_NAME_ES_TO_EN[esName] ?: esName)

    fun getSelectableItemsForSaveGen(saveGen: PkSaveEngine.SaveGeneration): Map<Int, String> {
        val base = when (saveGen) {
            PkSaveEngine.SaveGeneration.GEN1 -> mapOf(0 to "Ninguno")
            PkSaveEngine.SaveGeneration.GEN2 -> HOLD_ITEMS_GEN2
            PkSaveEngine.SaveGeneration.GEN3 -> HOLD_ITEMS_GEN3
            PkSaveEngine.SaveGeneration.GEN4_DP,
            PkSaveEngine.SaveGeneration.GEN4_PT,
            PkSaveEngine.SaveGeneration.GEN4_HGSS,
            PkSaveEngine.SaveGeneration.GEN5_BW,
            PkSaveEngine.SaveGeneration.GEN5_B2W2 -> HOLD_ITEMS_GEN4_5
            PkSaveEngine.SaveGeneration.GEN6_XY,
            PkSaveEngine.SaveGeneration.GEN6_ORAS -> HOLD_ITEMS_GEN6
            PkSaveEngine.SaveGeneration.GEN7_SM,
            PkSaveEngine.SaveGeneration.GEN7_USUM -> HOLD_ITEMS_GEN7
            PkSaveEngine.SaveGeneration.UNKNOWN -> HOLD_ITEMS_GEN7
        }
        return base.filterKeys { isItemLegalForSaveGen(it, saveGen) }
            .mapValues { (_, v) -> localizeItemName(v) }
    }

    // Objetos equipables comunes (IDs de Gen 3 y Gen 2)
    val HOLD_ITEMS_GEN3 = linkedMapOf(
        0 to "Ninguno",
        13 to "Poción",
        19 to "Restaurar Todo",
        20 to "Máx. Poción",
        25 to "Revivir",
        44 to "Caramelo Raro",
        133 to "Baya Zreza (Cura Parálisis)",
        134 to "Baya Atania (Despierta)",
        135 to "Baya Meloc (Cura Veneno)",
        136 to "Baya Safre (Cura Quemadura)",
        137 to "Baya Perasi (Descongela)",
        138 to "Baya Zanama (Restaura 10 PP)",
        139 to "Baya Aranja (Restaura 10 PS)",
        140 to "Baya Caquic (Cura Confusión)",
        141 to "Baya Ziuela (Cura Todo Estado)",
        142 to "Baya Zidra (Restaura 30 PS)",
        168 to "Baya Lichi (+Ataque)",
        169 to "Baya Gonlan (+Defensa)",
        170 to "Baya Aslac (+Velocidad)",
        171 to "Baya Yapati (+At. Esp.)",
        172 to "Baya Aricoc (+Def. Esp.)",
        179 to "Polvo Brillo",
        180 to "Hierba Blanca",
        181 to "Vestidura",
        182 to "Repartir Exp.",
        183 to "Garra Rápida",
        184 to "Campana Alivio",
        185 to "Hierba Mental",
        186 to "Cinta Elegida",
        187 to "Roca del Rey",
        188 to "Polvo Plata",
        189 to "Moneda Amuleto",
        191 to "Rocío Bondad",
        194 to "Bola Humo",
        195 to "Piedra Eterna",
        196 to "Cinta Focus",
        197 to "Huevo Suerte",
        198 to "Periscopio",
        199 to "Revest. Metálico",
        200 to "Restos (Leftovers)",
        201 to "Escama Dragón",
        202 to "Bola Luminosa",
        203 to "Arena Fina",
        204 to "Piedra Dura",
        205 to "Semilla Milagro",
        206 to "Gafas de Sol",
        207 to "Cinturón Negro",
        208 to "Imán",
        209 to "Agua Mística",
        210 to "Pico Afilado",
        211 to "Flecha Venenosa",
        212 to "Antiderretir",
        213 to "Hechizo",
        214 to "Cuchara Torcida",
        215 to "Carbón",
        216 to "Colmillo Dragón",
        217 to "Pañuelo Seda",
        218 to "Mejora (Up-Grade)",
        219 to "Campana Concha"
    )

    val HOLD_ITEMS_GEN2 = linkedMapOf(
        0 to "Ninguno",
        3 to "Polvo Brillo",
        18 to "Poción",
        30 to "Huevo Suerte",
        53 to "Baya (Restaura 10 PS)",
        54 to "Baya Dorada (Restaura 30 PS)",
        60 to "AntiparaBaya",
        61 to "QuemaduraBaya",
        62 to "HieloBaya",
        63 to "MentaBaya",
        64 to "AmargaBaya",
        65 to "MilagroBaya",
        66 to "Restos (Leftovers)",
        70 to "MisterioBaya (PP)",
        71 to "Escama Dragón",
        73 to "Garra Rápida",
        75 to "PiedraSuave",
        76 to "Pico Afilado",
        77 to "Flecha Venenosa",
        78 to "Roca del Rey",
        79 to "Polvo Plata",
        81 to "Moneda Amuleto",
        88 to "Agua Mística",
        89 to "Cuchara Torcida",
        91 to "Cinturón Negro",
        96 to "Imán",
        98 to "Antiderretir",
        99 to "Hechizo",
        102 to "Gafas de Sol",
        104 to "Rosa Mística / Pañuelo",
        106 to "Piedra Dura",
        108 to "Semilla Milagro",
        112 to "Piedra Eterna",
        114 to "Cinta Focus",
        138 to "Carbón",
        142 to "Revest. Metálico",
        143 to "Colmillo Dragón",
        150 to "Mejora (Up-Grade)"
    )

    // Objetos equipables comunes de NDS (Gen 4 y Gen 5 comparten IDs 1..536)
    val HOLD_ITEMS_GEN4_5 = linkedMapOf(
        0 to "Ninguno",
        17 to "Poción",
        23 to "Restaurar Todo",
        24 to "Máx. Poción",
        28 to "Revivir",
        50 to "Caramelo Raro",
        149 to "Baya Zreza (Cura Parálisis)",
        150 to "Baya Atania (Despierta)",
        151 to "Baya Meloc (Cura Veneno)",
        152 to "Baya Safre (Cura Quemadura)",
        153 to "Baya Perasi (Descongela)",
        154 to "Baya Zanama (Restaura 10 PP)",
        155 to "Baya Aranja (Restaura 10 PS)",
        156 to "Baya Caquic (Cura Confusión)",
        157 to "Baya Ziuela (Cura Todo Estado)",
        158 to "Baya Zidra (Restaura PS)",
        213 to "Polvo Brillo",
        214 to "Hierba Blanca",
        216 to "Repartir Exp.",
        217 to "Garra Rápida",
        218 to "Campana Alivio",
        220 to "Cinta Elegida",
        221 to "Roca del Rey",
        222 to "Polvo Plata",
        223 to "Moneda Amuleto",
        228 to "Bola Humo",
        229 to "Piedra Eterna",
        230 to "Cinta Focus",
        231 to "Huevo Suerte",
        232 to "Periscopio",
        233 to "Revest. Metálico",
        234 to "Restos (Leftovers)",
        235 to "Escama Dragón",
        236 to "Bola Luminosa",
        237 to "Arena Fina",
        238 to "Piedra Dura",
        239 to "Semilla Milagro",
        240 to "Gafas de Sol",
        241 to "Cinturón Negro",
        242 to "Imán",
        243 to "Agua Mística",
        244 to "Pico Afilado",
        245 to "Flecha Venenosa",
        246 to "Antiderretir",
        247 to "Hechizo",
        248 to "Cuchara Torcida",
        249 to "Carbón",
        250 to "Colmillo Dragón",
        251 to "Pañuelo Seda",
        252 to "Mejora (Up-Grade)",
        253 to "Campana Concha",
        270 to "Vidasfera (Gen 4)",
        275 to "Banda Focus (Gen 4)",
        287 to "Pañuelo Elegido (Gen 4)",
        297 to "Gafas Elegidas (Gen 4)",
        538 to "Mineral Evol. (Gen 5)",
        540 to "Casco Dentado (Gen 5)",
        541 to "Globo Helio (Gen 5)"
    )

    // Tabla de equivalencias canónicas (Gen 2, Gen 3, Gen 4/5) para contextualizar objetos entre generaciones
    private val CROSS_GEN_ITEM_EQUIVALENCES: List<Triple<Int, Int, Int>> = listOf(
        Triple(18, 13, 17),   // Poción
        Triple(3, 179, 213),  // Polvo Brillo
        Triple(30, 197, 231), // Huevo Suerte
        Triple(53, 139, 155), // Baya / Baya Aranja
        Triple(54, 142, 158), // Baya Dorada / Baya Zidra
        Triple(60, 133, 149), // Baya Zreza
        Triple(61, 136, 152), // Baya Safre
        Triple(62, 137, 153), // Baya Perasi
        Triple(63, 134, 150), // Baya Atania
        Triple(64, 135, 151), // Baya Meloc
        Triple(65, 141, 157), // Baya Ziuela
        Triple(66, 200, 234), // Restos (Leftovers)
        Triple(70, 138, 154), // Baya Zanama
        Triple(71, 201, 235), // Escama Dragón
        Triple(73, 183, 217), // Garra Rápida
        Triple(76, 210, 244), // Pico Afilado
        Triple(77, 211, 245), // Flecha Venenosa
        Triple(78, 187, 221), // Roca del Rey
        Triple(79, 188, 222), // Polvo Plata
        Triple(81, 189, 223), // Moneda Amuleto
        Triple(88, 209, 243), // Agua Mística
        Triple(89, 214, 248), // Cuchara Torcida
        Triple(91, 207, 241), // Cinturón Negro
        Triple(96, 208, 242), // Imán
        Triple(98, 212, 246), // Antiderretir
        Triple(99, 213, 247), // Hechizo
        Triple(102, 206, 240), // Gafas de Sol
        Triple(106, 204, 238), // Piedra Dura
        Triple(108, 205, 239), // Semilla Milagro
        Triple(112, 195, 229), // Piedra Eterna
        Triple(114, 196, 230), // Cinta Focus
        Triple(138, 215, 249), // Carbón
        Triple(142, 199, 233), // Revest. Metálico
        Triple(143, 216, 250), // Colmillo Dragón
        Triple(150, 218, 252), // Mejora (Up-Grade)
        Triple(0, 19, 23),     // Restaurar Todo
        Triple(0, 20, 24),     // Máx. Poción
        Triple(0, 25, 28),     // Revivir
        Triple(0, 44, 50),     // Caramelo Raro
        Triple(0, 140, 156),   // Baya Caquic
        Triple(0, 180, 214),   // Hierba Blanca
        Triple(0, 182, 216),   // Repartir Exp.
        Triple(0, 184, 218),   // Campana Alivio
        Triple(0, 186, 220),   // Cinta Elegida
        Triple(0, 194, 228),   // Bola Humo
        Triple(0, 198, 232),   // Periscopio
        Triple(0, 202, 236),   // Bola Luminosa
        Triple(0, 203, 237),   // Arena Fina
        Triple(0, 217, 251),   // Pañuelo Seda
        Triple(0, 219, 253)    // Campana Concha
    )

    // Verified directly against Pokémon Ultra Moon GameText (a/0/3/2[40] & a/0/3/6[40]).
    val HOLD_ITEMS_GEN6: LinkedHashMap<Int, String> = LinkedHashMap<Int, String>(HOLD_ITEMS_GEN4_5).apply {
        put(280, "Lazo Destino")
        put(639, "Seguro Debilidad (Gen 6)")
        put(640, "Chaleco Asalto (Gen 6)")
        put(650, "Gafa Protectora (Gen 6)")
        put(656, "Gengarita (Mega)")
        put(657, "Gardevoirita (Mega)")
        put(658, "Ampharosita (Mega)")
        put(659, "Venusaurita (Mega)")
        put(660, "Charizardita X (Mega)")
        put(661, "Blastoisita (Mega)")
        put(662, "Mewtwoita X (Mega)")
        put(663, "Mewtwoita Y (Mega)")
        put(664, "Blazikenita (Mega)")
        put(669, "Tyranitarita (Mega)")
        put(670, "Scizorita (Mega)")
        put(673, "Lucarita (Mega)")
        put(676, "Gyaradosita (Mega)")
        put(678, "Charizardita Y (Mega)")
        put(679, "Alakazamita (Mega)")
        put(683, "Garchompita (Mega)")
        put(752, "Swampertita (Mega)")
        put(753, "Sceptilita (Mega)")
        put(758, "Metagrossita (Mega)")
        put(769, "Salamencita (Mega)")
    }

    val HOLD_ITEMS_GEN7: LinkedHashMap<Int, String> = LinkedHashMap<Int, String>(HOLD_ITEMS_GEN6).apply {
        put(776, "Normastal Z (Gen 7)")
        put(777, "Pirostal Z (Gen 7)")
        put(778, "Hidrostal Z (Gen 7)")
        put(779, "Electrostal Z (Gen 7)")
        put(780, "Fitostal Z (Gen 7)")
        put(781, "Criostal Z (Gen 7)")
        put(782, "Lizastal Z (Gen 7)")
        put(783, "Toxistal Z (Gen 7)")
        put(784, "Geostal Z (Gen 7)")
        put(785, "Aerostal Z (Gen 7)")
        put(786, "Psicostal Z (Gen 7)")
        put(787, "Insectostal Z (Gen 7)")
        put(788, "Litostal Z (Gen 7)")
        put(789, "Espectrostal Z (Gen 7)")
        put(790, "Dracostal Z (Gen 7)")
        put(791, "Nictostal Z (Gen 7)")
        put(792, "Metalostal Z (Gen 7)")
        put(793, "Feeristal Z (Gen 7)")
    }

    val HOLD_ITEMS_GEN6_7: LinkedHashMap<Int, String>
        get() = HOLD_ITEMS_GEN7

    @Volatile
    private var rom3dsMoveNames: Map<Int, String> = emptyMap()

    @Volatile
    private var rom3dsItemNames: Map<Int, String> = emptyMap()

    @Volatile
    private var rom3dsTextLoaded = false

    fun getItemName(itemId: Int, gen: Int): String {
        if (itemId <= 0) return com.retrosnes.emulator.ui.AppLanguageManager.tr("None", "Ninguno")
        if (gen in 4..7) {
            val maxItemForGen = when (gen) {
                4 -> 536
                5 -> 638
                6 -> 775
                else -> 959
            }
            if (itemId in 1..maxItemForGen) {
                rom3dsItemNames[itemId]?.let { return it }
            }
        }
        val map = when (gen) {
            2 -> HOLD_ITEMS_GEN2
            3 -> HOLD_ITEMS_GEN3
            4, 5 -> HOLD_ITEMS_GEN4_5
            6 -> HOLD_ITEMS_GEN6
            7 -> HOLD_ITEMS_GEN7
            else -> HOLD_ITEMS_GEN3
        }
        val raw = map[itemId] ?: return com.retrosnes.emulator.ui.AppLanguageManager.tr("Item #$itemId", "Objeto #$itemId")
        return localizeItemName(raw)
    }

    fun convertHeldItemBetweenGens(itemId: Int, sourceGen: Int, targetGen: Int): Int =
        mapOrSanitizeItemForTargetGen(itemId, sourceGen, targetGen)

    /**
     * Convierte o limpia un objeto equipado al cambiar entre generaciones (Gen 1..7).
     * Evita escribir IDs de tablas incompatibles o exclusivos de generaciones posteriores.
     */
    fun mapOrSanitizeItemForTargetGen(itemId: Int, sourceGen: Int, targetGen: Int): Int {
        if (itemId <= 0 || targetGen <= 1) return 0
        val srcGen = sourceGen.coerceIn(1, 7)
        val dstGen = targetGen.coerceIn(1, 7)
        if (srcGen == dstGen) {
            return when (dstGen) {
                2 -> if (itemId in 1..255) itemId else 0
                3 -> if (itemId in 1..376) itemId else 0
                4 -> if (itemId in 1..536) itemId else 0
                5 -> if (itemId in 1..638) itemId else 0
                6 -> if (itemId in 1..775) itemId else 0
                7 -> if (itemId in 1..959) itemId else 0
                else -> 0
            }
        }
        if (srcGen in 4..7 && dstGen in 4..7) {
            // Gen 4..7 share item ID space (expanding ceilings per generation)
            val maxDst = when (dstGen) {
                4 -> 536
                5 -> 638
                6 -> 775
                else -> 959
            }
            return if (itemId in 1..maxDst) itemId else 0
        }
        // Tablas incompatibles: Gen 2 <-> Gen 3 <-> Gen 4..7
        for ((g2, g3, g45) in CROSS_GEN_ITEM_EQUIVALENCES) {
            val matchesSource = when (srcGen) {
                2 -> g2 > 0 && g2 == itemId
                3 -> g3 > 0 && g3 == itemId
                4, 5, 6, 7 -> g45 > 0 && g45 == itemId
                else -> false
            }
            if (matchesSource) {
                return when (dstGen) {
                    2 -> g2
                    3 -> g3
                    4 -> if (g45 in 1..536) g45 else 0
                    5 -> if (g45 in 1..638) g45 else 0
                    6 -> if (g45 in 1..775) g45 else 0
                    7 -> if (g45 in 1..959) g45 else 0
                    else -> 0
                }
            }
        }
        return 0
    }

    // Nombres de tipos en Gen 3 (índices oficiales de ROM GBA)
    private val TYPE_NAMES_ES = arrayOf(
        "NORMAL", "LUCHA", "VOLADOR", "VENENO", "TIERRA", "ROCA", "BICHO", "FANTASMA", "ACERO",
        "???", "FUEGO", "AGUA", "PLANTA", "ELÉCTRICO", "PSÍQUICO", "HIELO", "DRAGÓN", "SINIESTRO"
    )

    fun getTypeName(typeId: Int): String = TYPE_NAMES_ES.getOrElse(typeId) { "NORMAL" }

    @Volatile
    private var tablesExtracted = false

    @Volatile
    private var extractionInProgress = false

    private val moveInfoMap = HashMap<Int, MoveInfo>(360)
    private val speciesDataMap = HashMap<Int, SpeciesRomData>(400)

    @Volatile
    private var loadedActiveGbaUri: String? = null

    fun ensureFallbackTablesReady() {
        initFallbackTables()
    }

    /**
     * Carga tablas/textos ÚNICAMENTE desde la ROM actualmente abierta (cero escaneo de biblioteca).
     */
    fun ensureLoadedForActiveGame(
        context: Context,
        console: ConsoleType?,
        romUri: Uri?,
        romTitle: String?,
        onComplete: (() -> Unit)? = null
    ) {
        initFallbackTables()
        if (console == null || romUri == null) {
            if (onComplete != null) {
                android.os.Handler(android.os.Looper.getMainLooper()).post { onComplete.invoke() }
            }
            return
        }
        val uriStr = romUri.toString()
        val needsGba = console == ConsoleType.GBA && (!tablesExtracted || loadedActiveGbaUri != uriStr)
        val needs3ds = console == ConsoleType.N3DS && !rom3dsTextLoaded
        if (!needsGba && !needs3ds) {
            if (onComplete != null) {
                android.os.Handler(android.os.Looper.getMainLooper()).post { onComplete.invoke() }
            }
            return
        }
        if (extractionInProgress) return
        extractionInProgress = true
        val appContext = context.applicationContext
        Thread({
            try {
                if (needsGba) {
                    val raw = readUriBytes(appContext, romUri)
                    if (raw != null) {
                        val rom = unpackIfZip(raw)
                        if (rom.size >= 0x400000 && (rom[0xB2].toInt() and 0xFF) == 0x96) {
                            if (extractAllTablesFromGbaRom(rom)) {
                                tablesExtracted = true
                                loadedActiveGbaUri = uriStr
                                Log.i(TAG, "Tablas GBA extraídas del juego activo (${romTitle ?: "GBA"}).")
                            }
                        }
                    }
                }
                if (needs3ds) {
                    val preferEs = java.util.Locale.getDefault().language.equals("es", ignoreCase = true)
                    val cachedCia = com.retrosnes.emulator.core.AzaharRfEngine.getCachedCiaAppPath(appContext, romUri)
                    val catalog = Pk3dsIconExtractor.extractGameTextFromUriOrFile(appContext, romUri, cachedCia, preferEs)
                    if (catalog != null && (catalog.moveNames.isNotEmpty() || catalog.itemNames.isNotEmpty())) {
                        if (catalog.moveNames.isNotEmpty()) rom3dsMoveNames = catalog.moveNames
                        if (catalog.itemNames.isNotEmpty()) rom3dsItemNames = catalog.itemNames
                        rom3dsTextLoaded = true
                        Log.i(TAG, "3DS GameText cargado del juego activo ($romTitle): moves=${catalog.moveNames.size}, items=${catalog.itemNames.size}")
                    }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Error extrayendo tablas desde juego activo: ${e.message}")
            } finally {
                extractionInProgress = false
                if (onComplete != null) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post { onComplete.invoke() }
                }
            }
        }, "PKVault-ActiveLegalityExtractor").start()
    }

    fun ensureLoaded(context: Context, preferredRomTitle: String? = null, onComplete: (() -> Unit)? = null) {
        if (tablesExtracted && rom3dsTextLoaded && preferredRomTitle.isNullOrBlank()) {
            onComplete?.invoke()
            return
        }
        initFallbackTables()
        if (extractionInProgress) return
        extractionInProgress = true
        val appContext = context.applicationContext
        Thread({
            try {
                if (!tablesExtracted || !preferredRomTitle.isNullOrBlank()) {
                    val romBytes = findMatchingOrAnyGbaRomBytes(appContext, preferredRomTitle)
                    if (romBytes != null) {
                        val ok = extractAllTablesFromGbaRom(romBytes)
                        if (ok) {
                            tablesExtracted = true
                            Log.i(TAG, "Tablas de ataques, stats, evoluciones y learnsets extraídas con éxito de la ROM (${preferredRomTitle ?: "auto"}).")
                        }
                    }
                }
                if (!rom3dsTextLoaded) {
                    val preferEs = java.util.Locale.getDefault().language.equals("es", ignoreCase = true)
                    val n3dsGames = CartridgeManager.getSavedGames(appContext)
                        .filter { it.console == ConsoleType.N3DS }
                        .sortedByDescending { g ->
                            val t = g.title.lowercase()
                            when {
                                t.contains("ultra") -> 4
                                t.contains("sun") || t.contains("moon") || t.contains("sol") || t.contains("luna") -> 3
                                t.contains("omega") || t.contains("alpha") || t.contains("rub") || t.contains("sapph") -> 2
                                t.contains("pokemon x") || t.contains("pokemon y") || t.contains("pokémon x") || t.contains("pokémon y") -> 1
                                else -> 0
                            }
                        }
                    for (g in n3dsGames) {
                        val uri = try { Uri.parse(g.uriString) } catch (_: Exception) { continue }
                        val cachedCia = com.retrosnes.emulator.core.AzaharRfEngine.getCachedCiaAppPath(appContext, uri)
                        val catalog = Pk3dsIconExtractor.extractGameTextFromUriOrFile(appContext, uri, cachedCia, preferEs)
                        if (catalog != null && (catalog.moveNames.isNotEmpty() || catalog.itemNames.isNotEmpty())) {
                            if (catalog.moveNames.isNotEmpty()) rom3dsMoveNames = catalog.moveNames
                            if (catalog.itemNames.isNotEmpty()) rom3dsItemNames = catalog.itemNames
                            rom3dsTextLoaded = true
                            Log.i(TAG, "3DS GameText loaded from ${g.title}: moves=${catalog.moveNames.size}, items=${catalog.itemNames.size}")
                            break
                        }
                    }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Error extrayendo tablas desde ROM: ${e.message}")
            } finally {
                extractionInProgress = false
                if (onComplete != null) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        onComplete.invoke()
                    }
                }
            }
        }, "PKVault-LegalityExtractor").start()
    }

    fun getMoveInfo(moveId: Int): MoveInfo {
        if (moveInfoMap.isEmpty()) initFallbackTables()
        if (moveId <= 0) return MoveInfo(0, com.retrosnes.emulator.ui.AppLanguageManager.tr("--- (Empty)", "--- (Vacío)"), 0, 0, 0, 0)
        val base = moveInfoMap[moveId]
        val rom3dsName = rom3dsMoveNames[moveId]
        if (base != null) {
            return if (!tablesExtracted && !rom3dsName.isNullOrBlank()) {
                base.copy(name = rom3dsName)
            } else {
                base
            }
        }
        return MoveInfo(
            moveId,
            rom3dsName ?: GEN4_5_MOVE_NAMES[moveId] ?: GEN6_7_MOVE_NAMES[moveId] ?: FALLBACK_MOVE_NAMES.getOrElse(moveId) { "MOV #$moveId" },
            estimateFallbackMoveType(moveId),
            50, 100, 20
        )
    }

    fun getAllMovesForGen(maxGen: Int): List<MoveInfo> {
        if (moveInfoMap.isEmpty()) initFallbackTables()
        val maxId = when (maxGen) {
            1 -> 165
            2 -> 251
            3 -> 354
            4 -> 467
            5 -> 559
            6 -> 621
            7 -> 728
            else -> 354
        }
        val list = ArrayList<MoveInfo>(maxId)
        for (id in 1..maxId) {
            list.add(getMoveInfo(id))
        }
        return list
    }

    /**
     * Evalúa si un movimiento específico es legal/legítimo para un Pokémon dado.
     */
    fun evaluateMoveForMonster(
        monster: UniversalMonster,
        moveId: Int,
        targetCartridgeGen: Int
    ): MoveLegalityStatus {
        if (moveId <= 0) return MoveLegalityStatus.LEGAL_NATURAL
        if (moveInfoMap.isEmpty()) initFallbackTables()

        val maxMoveForTarget = when (targetCartridgeGen) {
            1 -> 165
            2 -> 251
            3 -> 354
            4 -> 467
            5 -> 559
            6 -> 621
            7 -> 728
            else -> 354
        }

        if (moveId > 728) {
            return MoveLegalityStatus.ILLEGAL
        }

        // Las tablas de learnset extraídas en caliente cubren Gen 3 (1..386, movs 1..354).
        // Para especies/movimientos exclusivos de NDS/3DS (Gen 4..7) validamos compatibilidad
        // elemental cuando conocemos el tipo y el límite de generación de destino.
        if (monster.nationalDex > 386 || moveId > 354) {
            if (monster.nationalDex > 649 || moveId > 559) {
                return if (moveId > maxMoveForTarget) {
                    MoveLegalityStatus.WARNING_GEN_LOSS
                } else {
                    MoveLegalityStatus.LEGAL_NATURAL
                }
            }
            val moveType = moveInfoMap[moveId]?.typeId ?: estimateFallbackMoveType(moveId)
            val (t1, t2) = speciesDataMap[monster.nationalDex]?.let { Pair(it.type1, it.type2) }
                ?: estimateFallbackSpeciesTypes(monster.nationalDex)
            if (moveType != 0 && isElementallyIncompatible(t1, t2, moveType, monster.nationalDex)) {
                return MoveLegalityStatus.ILLEGAL
            }
            return if (moveId > maxMoveForTarget) {
                MoveLegalityStatus.WARNING_GEN_LOSS
            } else {
                MoveLegalityStatus.LEGAL_NATURAL
            }
        }

        val speciesData = speciesDataMap[monster.nationalDex]
        // En Smeargle (#235) o Mew (#151), cualquier ataque válido existe por Esquema (Sketch) / transformación
        if (monster.nationalDex == 235 || monster.nationalDex == 151) {
            return if (moveId > maxMoveForTarget) MoveLegalityStatus.WARNING_GEN_LOSS else MoveLegalityStatus.LEGAL_NATURAL
        }

        if (speciesData != null && (speciesData.levelUpMoves.isNotEmpty() || speciesData.tmHmMoves.isNotEmpty())) {
            // Revisar cadena evolutiva completa (especie actual + pre-evoluciones)
            var curDex = monster.nationalDex
            var foundAtLevel = -1
            var foundAsTmOrTutor = false
            var depth = 0
            while (curDex in 1..386 && depth < 3) {
                val sd = speciesDataMap[curDex] ?: break
                for ((lvl, mId) in sd.levelUpMoves) {
                    if (mId == moveId) {
                        if (foundAtLevel == -1 || lvl < foundAtLevel) {
                            foundAtLevel = lvl
                        }
                    }
                }
                if (sd.tmHmMoves.contains(moveId)) {
                    foundAsTmOrTutor = true
                }
                curDex = sd.preEvolutionDex
                depth++
            }

            if (UNIVERSAL_TUTOR_MOVES.contains(moveId) || moveId == 165 /* Forcejeo */) {
                foundAsTmOrTutor = true
            }

            // También verificar ataques de Huevo / Eventos compatibles por tipo elemental de la especie
            val moveInfo = getMoveInfo(moveId)
            val isSameTypeSpecialEggMove = (moveInfo.typeId == speciesData.type1 || moveInfo.typeId == speciesData.type2)

            if (foundAtLevel != -1) {
                if (moveId > maxMoveForTarget) return MoveLegalityStatus.WARNING_GEN_LOSS
                return if (foundAtLevel <= monster.level) {
                    MoveLegalityStatus.LEGAL_NATURAL
                } else {
                    MoveLegalityStatus.WARNING_HIGH_LEVEL
                }
            }
            if (foundAsTmOrTutor) {
                return if (moveId > maxMoveForTarget) MoveLegalityStatus.WARNING_GEN_LOSS else MoveLegalityStatus.LEGAL_TM_HM
            }

            // Si no está en su tabla de nivel ni en sus MTs/MOs:
            // Comprobar si es un ataque incompatible con la biología/tipo del Pokémon (ej. Charmander con Agua/Planta/Hielo/Psíquico)
            if (isElementallyIncompatible(speciesData.type1, speciesData.type2, moveInfo.typeId, monster.nationalDex)) {
                return MoveLegalityStatus.ILLEGAL
            }

            // Si coincide con su propio tipo o Normal, puede provenir de Movimiento Huevo / Tutor de evento:
            if (isSameTypeSpecialEggMove || moveInfo.typeId == 0) {
                return if (moveId > maxMoveForTarget) MoveLegalityStatus.WARNING_GEN_LOSS else MoveLegalityStatus.LEGAL_TM_HM
            }

            return MoveLegalityStatus.ILLEGAL
        }

        // Respaldo heurístico cuando no hay ROM GBA cargada aún
        val moveInfo = getMoveInfo(moveId)
        val (t1, t2) = estimateFallbackSpeciesTypes(monster.nationalDex)
        if (isElementallyIncompatible(t1, t2, moveInfo.typeId, monster.nationalDex)) {
            return MoveLegalityStatus.ILLEGAL
        }
        if (moveId > maxMoveForTarget) {
            return MoveLegalityStatus.WARNING_GEN_LOSS
        }
        return MoveLegalityStatus.LEGAL_NATURAL
    }

    /**
     * Evalúa la legalidad, legitimidad y compatibilidad de transferencia de un Pokémon completo.
     */
    fun inspectMonsterLegality(
        monster: UniversalMonster,
        targetSaveGen: PkSaveEngine.SaveGeneration,
        targetSaveBytes: ByteArray? = null
    ): LegalityReport {
        if (moveInfoMap.isEmpty()) initFallbackTables()

        val debutGen = minDebutGenForSpecies(monster.nationalDex)
        val isVaultOnlyInspection = (targetSaveGen == PkSaveEngine.SaveGeneration.UNKNOWN)
        val targetGenInt = when (targetSaveGen) {
            PkSaveEngine.SaveGeneration.GEN1 -> 1
            PkSaveEngine.SaveGeneration.GEN2 -> 2
            PkSaveEngine.SaveGeneration.GEN3 -> 3
            PkSaveEngine.SaveGeneration.GEN4_DP,
            PkSaveEngine.SaveGeneration.GEN4_PT,
            PkSaveEngine.SaveGeneration.GEN4_HGSS -> 4
            PkSaveEngine.SaveGeneration.GEN5_BW,
            PkSaveEngine.SaveGeneration.GEN5_B2W2 -> 5
            PkSaveEngine.SaveGeneration.GEN6_XY,
            PkSaveEngine.SaveGeneration.GEN6_ORAS -> 6
            PkSaveEngine.SaveGeneration.GEN7_SM,
            PkSaveEngine.SaveGeneration.GEN7_USUM -> 7
            PkSaveEngine.SaveGeneration.UNKNOWN -> maxOf(monster.sourceGen.coerceIn(1, 7), debutGen)
        }

        val illegalReasons = mutableListOf<String>()
        val warningReasons = mutableListOf<String>()
        val transferWarnings = mutableListOf<String>()

        // 0. Validar generación de origen vs debut de la especie y entrenador válido
        if (monster.sourceGen !in 1..7 || monster.sourceGen < debutGen) {
            illegalReasons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "${monster.speciesName} debuted in Gen $debutGen (recorded origin: Gen ${monster.sourceGen}).",
                "${monster.speciesName} debutó en Gen $debutGen (origen registrado: Gen ${monster.sourceGen})."
            ))
        }
        if (monster.otId !in 0..65535 || monster.otSid !in 0..65535) {
            illegalReasons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "Trainer ID out of official range 0..65535.",
                "ID de entrenador fuera del rango oficial 0..65535."
            ))
        }
        if (monster.otName.isBlank()) {
            warningReasons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "Missing Original Trainer (OT) name.",
                "El Pokémon no tiene nombre de Entrenador Original (OT)."
            ))
        }

        // 0b. Validar género biológico de la especie y fecha coherente (Gen 4-7)
        if (monster.gender >= 0) {
            val allowedGenders = getAllowedGendersForSpecies(monster.nationalDex)
            if (monster.gender !in allowedGenders) {
                val gName = when (monster.gender) {
                    0 -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Male", "Macho")
                    1 -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Female", "Hembra")
                    2 -> com.retrosnes.emulator.ui.AppLanguageManager.tr("Genderless", "Sin género")
                    else -> "?"
                }
                illegalReasons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                    "Invalid gender ($gName) for ${monster.speciesName}.",
                    "Género inválido ($gName) para ${monster.speciesName}."
                ))
            }
        }
        val effectiveCheckGen = if (isVaultOnlyInspection) monster.sourceGen else targetGenInt
        val hasRawModernBytes = monster.rawNdsBytes != null || monster.raw3dsBytes != null
        val hasPartialOrBadDate = (monster.metYear != 0 || monster.metMonth != 0 || monster.metDay != 0) &&
            (monster.metYear !in 2000..2099 || monster.metMonth !in 1..12 || monster.metDay !in 1..31)
        val hasZeroDateInRealSave = hasRawModernBytes && monster.metYear == 0 && monster.metMonth == 0 && monster.metDay == 0
        if (effectiveCheckGen >= 4 && (hasPartialOrBadDate || hasZeroDateInRealSave)) {
            warningReasons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "Incomplete met date (0-0-2000); use Auto-Legalize to set a valid date.",
                "Fecha de encuentro incompleta (0-0-2000); usa Auto-Legalizar para fijar fecha válida."
            ))
        }

        // 1. Validar nivel general (1..100) y nivel mínimo de evolución
        if (monster.level !in 1..100) {
            illegalReasons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "Level out of official range (${monster.level}).",
                "Nivel fuera del límite oficial (${monster.level})."
            ))
        }
        val minEvoLvl = getMinLegalLevelForSpecies(monster.nationalDex)
        if (monster.level < minEvoLvl) {
            illegalReasons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "${monster.speciesName} evolves at Lv. $minEvoLvl (current: Lv. ${monster.level}).",
                "${monster.speciesName} evoluciona al Nv. $minEvoLvl (actual: Nv. ${monster.level})."
            ))
        }

        // 2. Validar IVs (0..31) y EVs (0..252 en Gen 6-7, 0..255 en Gen 3-5, suma <= 510)
        val ivs = intArrayOf(monster.ivHp, monster.ivAtk, monster.ivDef, monster.ivSpd, monster.ivSpa, monster.ivSpdDef)
        if (ivs.any { it !in 0..31 }) {
            illegalReasons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "IV stats out of official range 0..31.",
                "Estadísticas IV fuera del rango oficial 0..31."
            ))
        }
        val evs = intArrayOf(monster.evHp, monster.evAtk, monster.evDef, monster.evSpd, monster.evSpa, monster.evSpdDef)
        val maxEvPerStat = if (targetGenInt >= 6) 252 else 255
        if (evs.any { it < 0 || it > maxEvPerStat }) {
            illegalReasons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "An EV exceeds the legal limit of $maxEvPerStat in Gen $targetGenInt.",
                "Un EV supera el límite legal de $maxEvPerStat en Gen $targetGenInt."
            ))
        }
        val totalEvs = evs.sum()
        if (totalEvs > 510) {
            illegalReasons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "Total EV sum ($totalEvs) exceeds the legal max of 510.",
                "Suma de EVs ($totalEvs) supera el máximo legal de 510."
            ))
        }

        // 3. Validar Poké Ball según generación de origen y destino
        val effectiveOriginGen = maxOf(monster.sourceGen.coerceIn(1, 7), debutGen)
        val maxOriginBall = maxLegalBallForGen(effectiveOriginGen)
        if (monster.pokeBall !in 1..maxOriginBall) {
            val ballName = POKEBALL_NAMES[monster.pokeBall] ?: "Ball #${monster.pokeBall}"
            illegalReasons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "$ballName did not exist in Gen $effectiveOriginGen.",
                "$ballName no existía en Gen $effectiveOriginGen."
            ))
        }
        val maxTargetBall = if (isVaultOnlyInspection) maxOriginBall else maxLegalBallForSaveGen(targetSaveGen)
        if (monster.pokeBall > maxTargetBall) {
            val ballName = POKEBALL_NAMES[monster.pokeBall] ?: "Ball #${monster.pokeBall}"
            transferWarnings.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "$ballName does not exist in Gen $targetGenInt and will convert to a standard Poké Ball.",
                "$ballName no existe en Gen $targetGenInt y se convertirá a Poké Ball estándar."
            ))
        }

        // 4. Validar los 4 ataques
        val moves = intArrayOf(monster.move1, monster.move2, monster.move3, monster.move4)
        val moveStatuses = IntArray(4)
        val nonZeroMoves = moves.filter { it > 0 }
        if (nonZeroMoves.isEmpty()) {
            illegalReasons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "This Pokémon knows no moves.",
                "El Pokémon no conoce ningún movimiento."
            ))
        }
        if (nonZeroMoves.size != nonZeroMoves.distinct().size) {
            illegalReasons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "Duplicate moves detected in slots.",
                "Tiene movimientos duplicados en sus ranuras."
            ))
        }

        for (i in 0..3) {
            val mId = moves[i]
            val st = evaluateMoveForMonster(monster, mId, targetGenInt)
            moveStatuses[i] = st.ordinal
            if (mId > 0) {
                val mName = getMoveInfo(mId).name
                if (!isVaultOnlyInspection && mId > targetSaveGen.maxMoveId) {
                    moveStatuses[i] = MoveLegalityStatus.WARNING_GEN_LOSS.ordinal
                    transferWarnings.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                        "Move $mName (#$mId) does not exist in ${targetSaveGen.displayName} and will be removed on transfer.",
                        "El ataque $mName (#$mId) no existe en ${targetSaveGen.displayName} y se retirará al transferir."
                    ))
                } else {
                    when (st) {
                        MoveLegalityStatus.ILLEGAL -> {
                            illegalReasons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                                "Illegal move: $mName (#$mId) cannot be learned by ${monster.speciesName}.",
                                "Movimiento ilegal: $mName (#$mId) no lo aprende ${monster.speciesName}."
                            ))
                        }
                        MoveLegalityStatus.WARNING_HIGH_LEVEL -> {
                            warningReasons.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                                "$mName (#$mId) is learned above Lv. ${monster.level}.",
                                "$mName (#$mId) se aprende a un nivel superior a Nv. ${monster.level}."
                            ))
                        }
                        MoveLegalityStatus.WARNING_GEN_LOSS -> {
                            transferWarnings.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                                "Move $mName (#$mId) does not exist in ${targetSaveGen.displayName} and will be removed if transferred.",
                                "El ataque $mName (#$mId) no existe en ${targetSaveGen.displayName} y se borrará si lo transfieres."
                            ))
                        }
                        else -> {}
                    }
                }
            }
        }

        // 5. Validar compatibilidad exacta con la edición destino (sub-versión)
        if (!isVaultOnlyInspection && monster.nationalDex > targetSaveGen.maxNationalDex) {
            transferWarnings.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "Species #${monster.nationalDex} (${monster.speciesName}) does not exist in ${targetSaveGen.displayName} (max #${targetSaveGen.maxNationalDex}).",
                "Especie #${monster.nationalDex} (${monster.speciesName}) no existe en ${targetSaveGen.displayName} (máx #${targetSaveGen.maxNationalDex})."
            ))
        }
        if (!isVaultOnlyInspection && monster.abilityId > 0 && targetSaveGen.maxAbilityId > 0 && monster.abilityId > targetSaveGen.maxAbilityId) {
            transferWarnings.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "Ability #${monster.abilityId} does not exist in ${targetSaveGen.displayName} and will be adjusted automatically.",
                "La habilidad #${monster.abilityId} no existe en ${targetSaveGen.displayName} y se ajustará automáticamente."
            ))
        }
        if (!isVaultOnlyInspection && monster.formId > 0) {
            val safeForm = PkSaveEngine.sanitizeFormForGeneration(monster.nationalDex, monster.formId, targetSaveGen)
            if (safeForm != monster.formId) {
                transferWarnings.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                    "Form #${monster.formId} does not exist in ${targetSaveGen.displayName} and will be normalized to base form.",
                    "La forma #${monster.formId} no existe en ${targetSaveGen.displayName} y se normalizará a forma base."
                ))
            }
        }

        if (monster.heldItem > 0) {
            val itemName = getItemName(monster.heldItem, monster.sourceGen.coerceIn(1, 7))
            if (targetGenInt == 1) {
                transferWarnings.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                    "Sending to Gen 1 will remove its held item ($itemName).",
                    "Al enviar a Gen 1 perderá su objeto equipado ($itemName)."
                ))
            } else {
                val effectiveSaveGenForItem = if (!isVaultOnlyInspection) targetSaveGen else when (monster.sourceGen) {
                    2 -> PkSaveEngine.SaveGeneration.GEN2
                    3 -> PkSaveEngine.SaveGeneration.GEN3
                    4 -> PkSaveEngine.SaveGeneration.GEN4_HGSS
                    5 -> PkSaveEngine.SaveGeneration.GEN5_B2W2
                    6 -> PkSaveEngine.SaveGeneration.GEN6_ORAS
                    7 -> PkSaveEngine.SaveGeneration.GEN7_USUM
                    else -> PkSaveEngine.SaveGeneration.GEN7_USUM
                }
                val mappedItem = mapOrSanitizeItemForSaveGen(monster.heldItem, monster.sourceGen, effectiveSaveGenForItem)
                if (mappedItem == 0) {
                    val label = if (!isVaultOnlyInspection) targetSaveGen.displayName else "Gen $targetGenInt"
                    transferWarnings.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                        "Held item $itemName does not exist or is incompatible with $label and will be removed on transfer.",
                        "El objeto $itemName no existe o es incompatible en $label y se retirará al transferir."
                    ))
                } else if (mappedItem != monster.heldItem) {
                    transferWarnings.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                        "Held item $itemName will be mapped to its Gen $targetGenInt equivalent ID.",
                        "El objeto $itemName se adaptará al ID equivalente de Gen $targetGenInt."
                    ))
                }
            }
        }

        if (targetGenInt == 3 && targetSaveBytes != null && monster.nationalDex > 151) {
            if (!PkSaveEngine.hasGen3NationalDexUnlocked(targetSaveBytes)) {
                transferWarnings.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                    "This GBA save does not have the National Dex unlocked yet (safe to save, but it won't evolve or show its entry until unlocked).",
                    "La partida GBA aún no tiene la Pokédex Nacional activa (no corrompe el guardado, pero no evolucionará ni mostrará entrada hasta obtenerla)."
                ))
            }
        }

        // Determinar estado del Semáforo
        val finalStatus = when {
            illegalReasons.isNotEmpty() -> SemaphoreStatus.ILLEGAL
            warningReasons.isNotEmpty() || transferWarnings.isNotEmpty() -> SemaphoreStatus.WARNING
            monster.isEdited -> SemaphoreStatus.LEGAL_EDITED
            else -> SemaphoreStatus.LEGITIMATE_ORIGINAL
        }

        val title = when (finalStatus) {
            SemaphoreStatus.LEGITIMATE_ORIGINAL -> com.retrosnes.emulator.ui.AppLanguageManager.tr("ORIGINAL LEGIT (100% Valid)", "LEGÍTIMO ORIGINAL (100% Válido)")
            SemaphoreStatus.LEGAL_EDITED -> com.retrosnes.emulator.ui.AppLanguageManager.tr("LEGAL (Edited within rules)", "LEGAL (Editado dentro de reglas)")
            SemaphoreStatus.WARNING -> com.retrosnes.emulator.ui.AppLanguageManager.tr("LEGAL WITH WARNING", "LEGAL CON ADVERTENCIA")
            SemaphoreStatus.ILLEGAL -> com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "ILLEGAL (${illegalReasons.size} issue${if (illegalReasons.size > 1) "s" else ""})",
                "ILEGAL (${illegalReasons.size} anomalía${if (illegalReasons.size > 1) "s" else ""})"
            )
        }

        val allDetails = mutableListOf<String>()
        allDetails.addAll(illegalReasons)
        allDetails.addAll(warningReasons)
        if (allDetails.isEmpty()) {
            allDetails.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "Species, level (Lv.${monster.level}), IVs, and moves follow official rules.",
                "Especie, nivel (Nv.${monster.level}), IVs y movimientos cumplen las reglas oficiales."
            ))
        }

        return LegalityReport(
            status = finalStatus,
            title = title,
            details = allDetails,
            transferWarnings = transferWarnings,
            moveStatuses = moveStatuses
        )
    }

    /**
     * Auto-ajusta cualquier anomalía ilegal en un Pokémon (nivel mínimo de evolución, EVs, Poké Ball
     * y reemplaza ataques ilegales por ataques legales aprendibles por esa especie a su nivel).
     */
    /**
     * Auto-ajusta cualquier anomalía ilegal en un Pokémon usando los límites exactos de la edición (sub-versión).
     */
    fun autoFixMonsterToLegal(monster: UniversalMonster, targetSaveGen: PkSaveEngine.SaveGeneration) {
        val genNum = if (targetSaveGen == PkSaveEngine.SaveGeneration.UNKNOWN) 0 else targetSaveGen.generationNumber
        autoFixMonsterToLegal(monster, genNum)
        val effSaveGen = if (targetSaveGen != PkSaveEngine.SaveGeneration.UNKNOWN) targetSaveGen else when (monster.sourceGen) {
            1 -> PkSaveEngine.SaveGeneration.GEN1
            2 -> PkSaveEngine.SaveGeneration.GEN2
            3 -> PkSaveEngine.SaveGeneration.GEN3
            4 -> PkSaveEngine.SaveGeneration.GEN4_HGSS
            5 -> PkSaveEngine.SaveGeneration.GEN5_B2W2
            6 -> PkSaveEngine.SaveGeneration.GEN6_ORAS
            else -> PkSaveEngine.SaveGeneration.GEN7_USUM
        }
        monster.heldItem = mapOrSanitizeItemForSaveGen(monster.heldItem, monster.sourceGen, effSaveGen)
        monster.abilityId = PkSaveEngine.sanitizeAbilityForGeneration(monster.abilityId, effSaveGen)
        monster.formId = PkSaveEngine.sanitizeFormForGeneration(monster.nationalDex, monster.formId, effSaveGen)
        monster.gender = sanitizeGenderForSpecies(monster.nationalDex, monster.gender)
        if (effSaveGen.generationNumber >= 4 &&
            (monster.metYear !in 2000..2099 || monster.metMonth !in 1..12 || monster.metDay !in 1..31)
        ) {
            val cal = java.util.Calendar.getInstance()
            monster.metYear = cal.get(java.util.Calendar.YEAR)
            monster.metMonth = cal.get(java.util.Calendar.MONTH) + 1
            monster.metDay = cal.get(java.util.Calendar.DAY_OF_MONTH)
        }
        if (monster.language <= 0) {
            monster.language = defaultLanguageForLocale()
        }
    }

    fun autoFixMonsterToLegal(monster: UniversalMonster, targetGen: Int = 0) {
        if (moveInfoMap.isEmpty()) initFallbackTables()

        val debutGen = minDebutGenForSpecies(monster.nationalDex)
        monster.sourceGen = monster.sourceGen.coerceIn(debutGen, 7)

        val clampedTargetGen = if (targetGen in 1..7) {
            targetGen
        } else {
            monster.sourceGen
        }

        val minLvl = getMinLegalLevelForSpecies(monster.nationalDex)
        if (monster.level < minLvl) {
            monster.level = minLvl
        }
        monster.level = monster.level.coerceIn(1, 100)
        monster.exp = PkSaveEngine.getExpForLevel(monster.nationalDex, monster.level)

        monster.otId = monster.otId.coerceIn(0, 65535)
        monster.otSid = monster.otSid.coerceIn(0, 65535)
        val maxNickLen = if (clampedTargetGen >= 6) 12 else 10
        val maxOtLen = if (clampedTargetGen >= 6) 12 else 7
        if (monster.nickname.isBlank()) {
            monster.nickname = PkSaveEngine.getSpeciesName(monster.nationalDex).uppercase().take(maxNickLen)
        } else {
            monster.nickname = monster.nickname.trim().take(maxNickLen)
        }
        if (monster.otName.isBlank()) {
            monster.otName = "SF-EMU"
        } else {
            monster.otName = monster.otName.trim().take(maxOtLen)
        }

        monster.ivHp = monster.ivHp.coerceIn(0, 31)
        monster.ivAtk = monster.ivAtk.coerceIn(0, 31)
        monster.ivDef = monster.ivDef.coerceIn(0, 31)
        monster.ivSpd = monster.ivSpd.coerceIn(0, 31)
        monster.ivSpa = monster.ivSpa.coerceIn(0, 31)
        monster.ivSpdDef = monster.ivSpdDef.coerceIn(0, 31)

        // Ajustar EVs al rango legal (0..252 en Gen 6-7, 0..255 en Gen 3-5, suma <= 510)
        val maxEvPerStat = if (clampedTargetGen >= 6) 252 else 255
        val evArr = intArrayOf(
            monster.evHp.coerceIn(0, maxEvPerStat),
            monster.evAtk.coerceIn(0, maxEvPerStat),
            monster.evDef.coerceIn(0, maxEvPerStat),
            monster.evSpd.coerceIn(0, maxEvPerStat),
            monster.evSpa.coerceIn(0, maxEvPerStat),
            monster.evSpdDef.coerceIn(0, maxEvPerStat)
        )
        var evTotal = evArr.sum()
        if (evTotal > 510) {
            val scale = 510.0 / evTotal.toDouble()
            for (i in evArr.indices) {
                evArr[i] = (evArr[i] * scale).toInt().coerceIn(0, maxEvPerStat)
            }
            evTotal = evArr.sum()
            var idx = 0
            while (evTotal > 510 && idx < evArr.size) {
                val excess = evTotal - 510
                val cut = minOf(evArr[idx], excess)
                evArr[idx] -= cut
                evTotal -= cut
                idx++
            }
        }
        monster.evHp = evArr[0]
        monster.evAtk = evArr[1]
        monster.evDef = evArr[2]
        monster.evSpd = evArr[3]
        monster.evSpa = evArr[4]
        monster.evSpdDef = evArr[5]

        val maxBall = minOf(
            maxLegalBallForGen(monster.sourceGen),
            maxLegalBallForGen(clampedTargetGen)
        )
        if (monster.pokeBall !in 1..maxBall) {
            monster.pokeBall = 4 // Poké Ball estándar
        }

        // Contextualizar objeto equipado para la generación destino
        monster.heldItem = mapOrSanitizeItemForTargetGen(monster.heldItem, monster.sourceGen, clampedTargetGen)
        monster.gender = sanitizeGenderForSpecies(monster.nationalDex, monster.gender)
        if (clampedTargetGen >= 4 &&
            (monster.metYear !in 2000..2099 || monster.metMonth !in 1..12 || monster.metDay !in 1..31)
        ) {
            val cal = java.util.Calendar.getInstance()
            monster.metYear = cal.get(java.util.Calendar.YEAR)
            monster.metMonth = cal.get(java.util.Calendar.MONTH) + 1
            monster.metDay = cal.get(java.util.Calendar.DAY_OF_MONTH)
        }
        if (monster.language <= 0) {
            monster.language = defaultLanguageForLocale()
        }

        val legalMoves = getRecommendedLegalMovesForSpecies(monster.nationalDex, monster.level, clampedTargetGen)
        val curMoves = intArrayOf(monster.move1, monster.move2, monster.move3, monster.move4)
        val used = mutableSetOf<Int>()

        for (i in 0..3) {
            val m = curMoves[i]
            val st = evaluateMoveForMonster(monster, m, clampedTargetGen)
            if (m <= 0 ||
                st == MoveLegalityStatus.ILLEGAL ||
                st == MoveLegalityStatus.WARNING_GEN_LOSS ||
                st == MoveLegalityStatus.WARNING_HIGH_LEVEL ||
                used.contains(m)
            ) {
                curMoves[i] = 0
            } else {
                used.add(m)
            }
        }

        for (i in 0..3) {
            if (curMoves[i] == 0) {
                val replacement = legalMoves.firstOrNull { !used.contains(it) } ?: 0
                if (replacement > 0) {
                    curMoves[i] = replacement
                    used.add(replacement)
                }
            }
        }

        // Compactar ranuras hacia la izquierda sin huecos intermedios
        val compacted = IntArray(4)
        var writeIdx = 0
        for (m in curMoves) {
            if (m > 0 && writeIdx < 4) {
                compacted[writeIdx++] = m
            }
        }
        if (compacted[0] == 0) {
            compacted[0] = legalMoves.firstOrNull() ?: 33
        }

        monster.move1 = compacted[0]
        monster.move2 = compacted[1]
        monster.move3 = compacted[2]
        monster.move4 = compacted[3]
        monster.isEdited = true
        monster.rawGen3Bytes = null
        monster.rawNdsBytes = null
        monster.raw3dsBytes = null
    }

    fun getRecommendedLegalMovesForSpecies(nationalDex: Int, level: Int, targetGen: Int = 3): List<Int> {
        val maxMove = when (targetGen) {
            1 -> 165
            2 -> 251
            3 -> 354
            4 -> 467
            5 -> 559
            6 -> 621
            7 -> 728
            else -> 354
        }
        val probeMon = UniversalMonster(
            nationalDex = nationalDex,
            level = level.coerceIn(1, 100),
            sourceGen = maxOf(targetGen.coerceIn(1, 7), minDebutGenForSpecies(nationalDex))
        )
        fun isStrictlyLegal(mId: Int): Boolean {
            if (mId !in 1..maxMove) return false
            val st = evaluateMoveForMonster(probeMon, mId, targetGen)
            return st == MoveLegalityStatus.LEGAL_NATURAL || st == MoveLegalityStatus.LEGAL_TM_HM
        }

        val sd = speciesDataMap[nationalDex]
        val out = mutableListOf<Int>()
        if (sd != null) {
            for ((lvl, mId) in sd.levelUpMoves.sortedByDescending { it.first }) {
                if (lvl <= level && isStrictlyLegal(mId) && !out.contains(mId)) {
                    out.add(mId)
                }
            }
            for (mId in sd.tmHmMoves) {
                if (isStrictlyLegal(mId) && !out.contains(mId)) {
                    out.add(mId)
                }
            }
        }
        if (out.size < 4) {
            val (t1, t2) = speciesDataMap[nationalDex]?.let { Pair(it.type1, it.type2) }
                ?: estimateFallbackSpeciesTypes(nationalDex)
            val typedCandidates = mutableListOf<Int>()
            fun addTypeMoves(t: Int) {
                when (t) {
                    10 -> typedCandidates.addAll(listOf(53, 52, 126)) // Fuego
                    11 -> typedCandidates.addAll(listOf(57, 55, 503)) // Agua
                    12 -> typedCandidates.addAll(listOf(75, 412, 76)) // Planta
                    13 -> typedCandidates.addAll(listOf(85, 84, 521)) // Eléctrico
                    15 -> typedCandidates.addAll(listOf(58, 59, 423)) // Hielo
                    1 -> typedCandidates.addAll(listOf(370, 280, 396)) // Lucha
                    3 -> typedCandidates.addAll(listOf(188, 92, 40))   // Veneno
                    4 -> typedCandidates.addAll(listOf(89, 414, 91))   // Tierra
                    2 -> typedCandidates.addAll(listOf(403, 19, 17))   // Volador
                    14 -> typedCandidates.addAll(listOf(94, 93, 247))  // Psíquico
                    6 -> typedCandidates.addAll(listOf(404, 41, 42))   // Bicho
                    5 -> typedCandidates.addAll(listOf(444, 157, 88))  // Roca
                    7 -> typedCandidates.addAll(listOf(247, 421, 101)) // Fantasma
                    16 -> typedCandidates.addAll(listOf(406, 337, 200)) // Dragón
                    8 -> typedCandidates.addAll(listOf(430, 418, 231)) // Acero
                    17 -> typedCandidates.addAll(listOf(399, 242, 44)) // Siniestro
                    else -> {}
                }
            }
            addTypeMoves(t1)
            if (t2 != t1) addTypeMoves(t2)
            typedCandidates.addAll(listOf(33, 98, 182, 164, 29))
            for (m in typedCandidates) {
                if (isStrictlyLegal(m) && !out.contains(m)) {
                    out.add(m)
                    if (out.size >= 4) break
                }
            }
            if (out.isEmpty()) out.add(33)
        }
        return out
    }

    fun getMinLegalLevelForSpecies(nationalDex: Int): Int {
        speciesDataMap[nationalDex]?.minEvolutionLevel?.let { if (it > 1) return it }
        return FALLBACK_MIN_EVO_LEVELS[nationalDex] ?: 2
    }

    fun getSpeciesTypes(nationalDex: Int): Pair<Int, Int> {
        speciesDataMap[nationalDex]?.let { return Pair(it.type1, it.type2) }
        return estimateFallbackSpeciesTypes(nationalDex)
    }

    private fun isElementallyIncompatible(spType1: Int, spType2: Int, moveType: Int, nationalDex: Int): Boolean {
        // Normal (0) lo aprenden prácticamente todas las especies
        if (moveType == 0 || moveType == spType1 || moveType == spType2) return false
        // Dragón/Legendarios/Normal puros polivalentes (Snorlax, Kangaskhan, Tauros, Clefable, Wigglytuff, Nidoqueen, Nidoking, Rhydon, Tyranitar, Aggron, etc.)
        val versatileSpecies = setOf(
            31, 34, 35, 36, 39, 40, 52, 53, 54, 55, 63, 64, 65, 79, 80, 92, 93, 94, 104, 105,
            108, 111, 112, 113, 115, 122, 124, 125, 126, 128, 130, 131, 132, 137, 142, 143,
            147, 148, 149, 150, 151, 199, 206, 210, 217, 233, 234, 235, 241, 242, 248, 249, 250, 251,
            288, 289, 294, 295, 300, 301, 306, 334, 351, 352, 359, 373, 376, 380, 381, 382, 383, 384, 385, 386
        )
        if (versatileSpecies.contains(nationalDex)) return false

        // Incompatibilidades elementales clásicas cuando no está en su learnset:
        // Ej: Tipo Fuego (10) no aprende ataques de Agua (11) ni Hielo (15)
        if ((spType1 == 10 || spType2 == 10) && (moveType == 11 || moveType == 15)) return true
        // Ej: Tipo Agua (11) sin Planta no aprende Fuego (10) ni Eléctrico (13) (salvo Gyarados/Lapras/Starmie/Lanturn)
        if ((spType1 == 11 && spType2 == 11) && (moveType == 10 || moveType == 12)) return true
        // Ej: Tipo Planta (12) no aprende Fuego (10) ni Agua (11) ni Hielo (15) (salvo Lotad/Lombre/Ludicolo)
        if ((spType1 == 12 || spType2 == 12) && spType1 != 11 && spType2 != 11 && (moveType == 10 || moveType == 11 || moveType == 15)) return true
        // Ej: Tipo Eléctrico (13) no aprende Agua (11), Fuego (10), Planta (12) ni Tierra (4)
        if ((spType1 == 13 && spType2 == 13) && (moveType == 10 || moveType == 11 || moveType == 12 || moveType == 4)) return true
        // Ej: Tipo Bicho (6) no aprende Fuego (10), Agua (11), Hielo (15) ni Eléctrico (13)
        if ((spType1 == 6) && (moveType == 10 || moveType == 11 || moveType == 15 || moveType == 13)) return true

        return false
    }

    // -----------------------------------------------------------------------------------------
    // EXTRACCIÓN BINARIA DESDE LA ROM DE GBA DEL USUARIO
    // -----------------------------------------------------------------------------------------

    private fun extractAllTablesFromGbaRom(rom: ByteArray): Boolean {
        val baseStatsOff = findBaseStatsOffset(rom)
        val battleMovesOff = findBattleMovesOffset(rom)
        val moveNamesOff = findMoveNamesOffset(rom)
        val learnsetsOff = findLevelUpLearnsetsOffset(rom)
        val tmHmOff = findTmHmLearnsetsOffset(rom)
        val evoOff = findEvolutionTableOffset(rom)

        Log.d(
            TAG,
            "ROM Offsets -> BaseStats:0x${Integer.toHexString(baseStatsOff)} " +
                "Moves:0x${Integer.toHexString(battleMovesOff)} " +
                "MoveNames:0x${Integer.toHexString(moveNamesOff)} " +
                "Learnsets:0x${Integer.toHexString(learnsetsOff)} " +
                "TMHM:0x${Integer.toHexString(tmHmOff)} " +
                "Evo:0x${Integer.toHexString(evoOff)}"
        )

        // 1. Extraer gBattleMoves + gMoveNames (1..354)
        for (moveId in 1..354) {
            val name = if (moveNamesOff != -1 && moveNamesOff + (moveId + 1) * 13 <= rom.size) {
                PkSaveEngine.RetroCharset.decodeGen3String(rom, moveNamesOff + (moveId * 13), 13)
                    .ifBlank { FALLBACK_MOVE_NAMES.getOrElse(moveId) { "MOV #$moveId" } }
            } else {
                FALLBACK_MOVE_NAMES.getOrElse(moveId) { "MOV #$moveId" }
            }

            if (battleMovesOff != -1 && battleMovesOff + (moveId + 1) * 12 <= rom.size) {
                val off = battleMovesOff + (moveId * 12)
                val power = rom[off + 1].toInt() and 0xFF
                val type = (rom[off + 2].toInt() and 0xFF).coerceIn(0, 17)
                val acc = rom[off + 3].toInt() and 0xFF
                val pp = rom[off + 4].toInt() and 0xFF
                moveInfoMap[moveId] = MoveInfo(moveId, name, type, power, acc, pp)
            } else {
                moveInfoMap[moveId] = MoveInfo(moveId, name, estimateFallbackMoveType(moveId), 50, 100, 20)
            }
        }

        // 2. Extraer Árbol de Evolución (preEvolutionDex y minEvolutionLevel por especie)
        val preEvoByNatDex = IntArray(387)
        val minLvlByNatDex = IntArray(387) { 1 }
        if (evoOff != -1) {
            for (internalSp in 1..411) {
                val parentNat = PkSaveEngine.gen3InternalToNational(internalSp)
                if (parentNat !in 1..386) continue
                val rowOff = evoOff + (internalSp * 40)
                if (rowOff + 40 > rom.size) break
                for (slot in 0 until 5) {
                    val sOff = rowOff + (slot * 8)
                    val method = readLE16(rom, sOff)
                    val param = readLE16(rom, sOff + 2)
                    val targetInternal = readLE16(rom, sOff + 4)
                    val targetNat = PkSaveEngine.gen3InternalToNational(targetInternal)
                    if (method != 0 && targetNat in 1..386) {
                        preEvoByNatDex[targetNat] = parentNat
                        // Métodos por nivel en Gen 3: 4, 8, 9, 10, 11, 12, 13, 14
                        if (method in listOf(4, 8, 9, 10, 11, 12, 13, 14) && param in 2..100) {
                            minLvlByNatDex[targetNat] = param
                        }
                    }
                }
            }
        }

        // 3. Extraer BaseStats, LevelUpLearnsets y TMHMLearnsets para las 386 especies
        for (natDex in 1..386) {
            val internalId = PkSaveEngine.nationalToGen3Internal(natDex)
            if (internalId <= 0) continue

            var type1 = 0
            var type2 = 0
            var catchRate = 45
            if (baseStatsOff != -1 && baseStatsOff + (internalId + 1) * 28 <= rom.size) {
                val bOff = baseStatsOff + (internalId * 28)
                type1 = (rom[bOff + 6].toInt() and 0xFF).coerceIn(0, 17)
                type2 = (rom[bOff + 7].toInt() and 0xFF).coerceIn(0, 17)
                catchRate = (rom[bOff + 8].toInt() and 0xFF).coerceIn(3, 255)
            } else {
                val est = estimateFallbackSpeciesTypes(natDex)
                type1 = est.first
                type2 = est.second
            }

            val lvlMoves = mutableListOf<Pair<Int, Int>>()
            if (learnsetsOff != -1 && learnsetsOff + (internalId + 1) * 4 <= rom.size) {
                val ptr = readLE32(rom, learnsetsOff + (internalId * 4))
                val lOff = (ptr - 0x08000000L).toInt()
                if ((ptr ushr 24) == 0x08L && lOff in 0 until (rom.size - 2)) {
                    var pos = lOff
                    var safety = 0
                    while (pos + 2 <= rom.size && safety < 40) {
                        val entry = readLE16(rom, pos)
                        if (entry == 0xFFFF) break
                        val moveId = entry and 0x1FF
                        val lvl = (entry ushr 9) and 0x7F
                        if (moveId in 1..354) {
                            lvlMoves.add(Pair(lvl, moveId))
                        }
                        pos += 2
                        safety++
                    }
                }
            }

            val tmSet = HashSet<Int>()
            if (tmHmOff != -1 && tmHmOff + (internalId + 1) * 8 <= rom.size) {
                val maskLo = readLE32(rom, tmHmOff + (internalId * 8))
                val maskHi = readLE32(rom, tmHmOff + (internalId * 8) + 4)
                val mask64 = (maskLo and 0xFFFFFFFFL) or ((maskHi and 0xFFFFFFFFL) shl 32)
                for (bit in GEN3_TM_HM_MOVE_IDS.indices) {
                    if (((mask64 ushr bit) and 1L) != 0L) {
                        tmSet.add(GEN3_TM_HM_MOVE_IDS[bit])
                    }
                }
            }

            val minLvl = if (minLvlByNatDex[natDex] > 1) {
                minLvlByNatDex[natDex]
            } else {
                FALLBACK_MIN_EVO_LEVELS[natDex] ?: 2
            }

            speciesDataMap[natDex] = SpeciesRomData(
                nationalDex = natDex,
                type1 = type1,
                type2 = type2,
                catchRate = catchRate,
                levelUpMoves = lvlMoves,
                tmHmMoves = tmSet,
                preEvolutionDex = preEvoByNatDex[natDex],
                minEvolutionLevel = minLvl
            )
        }

        return baseStatsOff != -1 || learnsetsOff != -1
    }

    // Localiza gBaseStats buscando la firma invariante de Bulbasaur (#1) y Charmander (#4)
    private fun findBaseStatsOffset(rom: ByteArray): Int {
        val limit = rom.size - (412 * 28)
        for (off in 0x100000 until limit step 4) {
            val b1 = off + 28 // Bulbasaur: 45, 49, 49, 45, 65, 65, 12 (Planta), 3 (Veneno), 45
            if (rom[b1].toInt() == 45 && rom[b1 + 1].toInt() == 49 &&
                rom[b1 + 2].toInt() == 49 && rom[b1 + 3].toInt() == 45 &&
                rom[b1 + 4].toInt() == 65 && rom[b1 + 5].toInt() == 65 &&
                rom[b1 + 6].toInt() == 12 && rom[b1 + 7].toInt() == 3
            ) {
                val b4 = off + (4 * 28) // Charmander: 39, 52, 43, 65, 60, 50, 10 (Fuego), 10 (Fuego)
                if (rom[b4].toInt() == 39 && rom[b4 + 1].toInt() == 52 &&
                    rom[b4 + 2].toInt() == 43 && rom[b4 + 3].toInt() == 65
                ) {
                    return off
                }
            }
        }
        return -1
    }

    // Localiza gBattleMoves buscando la firma de Pound (#1: 0, 40, 0, 100, 35) y Karate Chop (#2: *, 50, 1, 100, 25)
    private fun findBattleMovesOffset(rom: ByteArray): Int {
        val limit = rom.size - (355 * 12)
        for (off in 0x100000 until limit step 4) {
            val m1 = off + 12
            val m2 = off + 24
            if ((rom[m1 + 1].toInt() and 0xFF) == 40 &&
                (rom[m1 + 2].toInt() and 0xFF) == 0 &&
                (rom[m1 + 3].toInt() and 0xFF) == 100 &&
                (rom[m1 + 4].toInt() and 0xFF) == 35 &&
                (rom[m2 + 1].toInt() and 0xFF) == 50 &&
                (rom[m2 + 2].toInt() and 0xFF) == 1 &&
                (rom[m2 + 3].toInt() and 0xFF) == 100 &&
                (rom[m2 + 4].toInt() and 0xFF) == 25
            ) {
                return off
            }
        }
        return -1
    }

    // Localiza gMoveNames (355 entradas de 13 bytes terminadas en 0xFF)
    private fun findMoveNamesOffset(rom: ByteArray): Int {
        val limit = rom.size - (355 * 13)
        for (off in 0x100000 until limit step 4) {
            val b0 = rom[off].toInt() and 0xFF
            if (b0 != 0xAE && b0 != 0x00) continue
            if ((rom[off + 1].toInt() and 0xFF) != 0xFF && (rom[off + 6].toInt() and 0xFF) != 0xFF) continue

            var allValid = true
            for (m in 1..40) {
                val mOff = off + (m * 13)
                val first = rom[mOff].toInt() and 0xFF
                val isUpperLetter = (first in 0xBB..0xD4) || (first in 0x01..0x1F)
                if (!isUpperLetter) {
                    allValid = false
                    break
                }
                var hasTerm = false
                for (c in 2..12) {
                    if ((rom[mOff + c].toInt() and 0xFF) == 0xFF) {
                        hasTerm = true
                        break
                    }
                }
                if (!hasTerm) {
                    allValid = false
                    break
                }
            }
            if (allValid) return off
        }
        return -1
    }

    // Localiza gLevelUpLearnsets usando la frontera 252..276 + Bulbasaur (#1 empieza con 0x0221 = Lv.1 Tackle)
    private fun findLevelUpLearnsetsOffset(rom: ByteArray): Int {
        val limit = rom.size - (412 * 4)
        for (off in 0x100000 until limit step 4) {
            val p252 = readLE32(rom, off + (252 * 4))
            if ((p252 ushr 24) != 0x08L || (p252 and 1L) != 0L) continue
            if (p252 != readLE32(rom, off + (276 * 4)) ||
                p252 == readLE32(rom, off + (251 * 4)) ||
                p252 == readLE32(rom, off + (277 * 4))
            ) continue

            val p1 = readLE32(rom, off + 4) // Bulbasaur
            val p4 = readLE32(rom, off + 16) // Charmander
            val l1Off = (p1 - 0x08000000L).toInt()
            val l4Off = (p4 - 0x08000000L).toInt()
            if (l1Off in 0 until (rom.size - 4) && l4Off in 0 until (rom.size - 4)) {
                val w1 = readLE16(rom, l1Off)
                val w4 = readLE16(rom, l4Off)
                // Bulbasaur Lv.1 Tackle (33) -> (1 << 9) | 33 = 0x0221; Charmander Lv.1 Scratch (10) -> (1 << 9) | 10 = 0x020A
                if ((w1 and 0x1FF) == 33 && (w4 and 0x1FF) == 10) {
                    return off
                }
            }
        }
        return -1
    }

    // Localiza gTMHMLearnsets buscando a Mew (#151 = 0x03FFFFFFFFFFFFFFL) y los slots vacíos 252..276
    private fun findTmHmLearnsetsOffset(rom: ByteArray): Int {
        val limit = rom.size - (412 * 8)
        for (off in 0x100000 until limit step 4) {
            val mewOff = off + (151 * 8)
            if (readLE32(rom, mewOff) == 0xFFFFFFFFL && readLE32(rom, mewOff + 4) == 0x03FFFFFFL) {
                // Verificar que los slots reservados 252..260 sean 0
                if (readLE32(rom, off + (252 * 8)) == 0L && readLE32(rom, off + (255 * 8)) == 0L) {
                    return off
                }
            }
        }
        return -1
    }

    // Localiza gEvolutionTable (412 * 40 bytes) buscando Bulbasaur (1 -> Ivysaur 2 al Nv.16) y Charmander (4 -> Charmeleon 5 al Nv.16)
    private fun findEvolutionTableOffset(rom: ByteArray): Int {
        val limit = rom.size - (412 * 40)
        for (off in 0x100000 until limit step 4) {
            val e1 = off + 40
            val e4 = off + (4 * 40)
            if (readLE16(rom, e1) == 4 && readLE16(rom, e1 + 2) == 16 && readLE16(rom, e1 + 4) == 2 &&
                readLE16(rom, e4) == 4 && readLE16(rom, e4 + 2) == 16 && readLE16(rom, e4 + 4) == 5
            ) {
                return off
            }
        }
        return -1
    }

    private fun findMatchingOrAnyGbaRomBytes(context: Context, preferredRomTitle: String?): ByteArray? {
        val gbaGames = CartridgeManager.getSavedGames(context).filter { it.console == ConsoleType.GBA }
        val cleanPref = preferredRomTitle?.trim()?.lowercase()
        val games = gbaGames.sortedWith(
            compareByDescending<com.retrosnes.emulator.library.GameCartridge> {
                !cleanPref.isNullOrBlank() &&
                    (it.title.lowercase().contains(cleanPref) || cleanPref.contains(it.title.lowercase()))
            }
        )
        for (g in games) {
            val uri = try { Uri.parse(g.uriString) } catch (_: Exception) { continue }
            val raw = readUriBytes(context, uri) ?: continue
            val rom = unpackIfZip(raw)
            if (rom.size >= 0x400000 && (rom[0xB2].toInt() and 0xFF) == 0x96) {
                return rom
            }
        }
        return null
    }

    private fun readUriBytes(context: Context, uri: Uri): ByteArray? {
        val maxBytes = 40L * 1024L * 1024L
        return try {
            if (uri.scheme == "file" || uri.scheme.isNullOrEmpty()) {
                val f = uri.path?.let { File(it) }?.takeIf { it.exists() } ?: return null
                if (f.length() !in 1L..maxBytes) return null
                f.readBytes()
            } else {
                val size = context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
                if (size > maxBytes) return null
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun unpackIfZip(bytes: ByteArray): ByteArray {
        if (bytes.size > 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) {
            try {
                ZipInputStream(bytes.inputStream()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        if (entry.name.lowercase().endsWith(".gba")) {
                            return zis.readBytes()
                        }
                        entry = zis.nextEntry
                    }
                }
            } catch (_: Exception) {}
        }
        return bytes
    }

    private fun readLE16(data: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 2 > data.size) return 0
        return (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun readLE32(data: ByteArray, offset: Int): Long {
        if (offset < 0 || offset + 4 > data.size) return 0L
        return (data[offset].toLong() and 0xFFL) or
                ((data[offset + 1].toLong() and 0xFFL) shl 8) or
                ((data[offset + 2].toLong() and 0xFFL) shl 16) or
                ((data[offset + 3].toLong() and 0xFFL) shl 24)
    }

    // -----------------------------------------------------------------------------------------
    // TABLAS DE RESPALDO OFFLINE (Cuando aún no se ha abierto ninguna ROM de GBA)
    // -----------------------------------------------------------------------------------------

    private val FALLBACK_MIN_EVO_LEVELS = mapOf(
        2 to 16, 3 to 32, 5 to 16, 6 to 36, 8 to 16, 9 to 36, 11 to 7, 12 to 10, 14 to 7, 15 to 10,
        17 to 18, 18 to 36, 20 to 20, 22 to 20, 24 to 22, 28 to 22, 30 to 16, 33 to 16, 42 to 22,
        44 to 21, 47 to 24, 49 to 31, 51 to 26, 53 to 28, 55 to 33, 57 to 28, 61 to 25, 64 to 16,
        67 to 28, 70 to 21, 73 to 30, 75 to 25, 78 to 40, 80 to 37, 82 to 30, 85 to 31, 87 to 34,
        89 to 38, 93 to 25, 97 to 26, 99 to 28, 101 to 30, 105 to 28, 110 to 35, 112 to 42, 117 to 32,
        119 to 33, 130 to 20, 139 to 40, 141 to 40, 148 to 30, 149 to 55,
        153 to 16, 154 to 32, 156 to 14, 157 to 36, 159 to 18, 160 to 30, 162 to 15, 164 to 20,
        166 to 18, 168 to 22, 171 to 27, 178 to 25, 180 to 15, 181 to 30, 184 to 18, 188 to 18,
        189 to 27, 195 to 20, 205 to 31, 210 to 23, 217 to 30, 219 to 38, 221 to 33, 224 to 25,
        229 to 24, 232 to 25, 237 to 20, 247 to 30, 248 to 55,
        253 to 16, 254 to 36, 256 to 16, 257 to 36, 259 to 16, 260 to 36, 262 to 18, 264 to 20,
        266 to 7, 267 to 10, 268 to 7, 269 to 10, 271 to 14, 274 to 14, 277 to 22, 279 to 25,
        281 to 20, 282 to 30, 284 to 22, 286 to 23, 288 to 18, 289 to 36, 291 to 20, 292 to 20,
        294 to 20, 295 to 40, 297 to 24, 305 to 32, 306 to 42, 308 to 37, 310 to 26, 317 to 26,
        319 to 30, 321 to 40, 323 to 33, 326 to 32, 329 to 35, 330 to 45, 332 to 32, 334 to 35,
        340 to 30, 342 to 30, 344 to 36, 346 to 40, 348 to 40, 354 to 37, 356 to 37, 362 to 42,
        364 to 32, 365 to 44, 372 to 30, 373 to 50, 375 to 20, 376 to 45,
        // Gen 4 (Sinnoh)
        388 to 18, 389 to 32, 391 to 14, 392 to 36, 394 to 16, 395 to 36, 397 to 14, 398 to 34,
        400 to 15, 404 to 15, 405 to 30, 409 to 30, 411 to 30, 419 to 26, 426 to 28, 435 to 34,
        437 to 33, 444 to 24, 445 to 48, 450 to 34, 452 to 40, 454 to 37, 460 to 40,
        // Gen 5 (Teselia / Unova)
        496 to 17, 497 to 36, 499 to 17, 500 to 36, 502 to 17, 503 to 36, 505 to 20, 507 to 16,
        508 to 32, 510 to 20, 520 to 21, 521 to 32, 523 to 27, 525 to 25, 530 to 31, 533 to 25,
        536 to 25, 537 to 36, 541 to 20, 544 to 22, 545 to 30, 552 to 29, 553 to 40, 555 to 35,
        560 to 39, 563 to 34, 565 to 37, 567 to 37, 569 to 36, 571 to 30, 575 to 32, 576 to 41,
        578 to 32, 579 to 41, 581 to 35, 583 to 35, 584 to 47, 586 to 34, 591 to 39, 593 to 40,
        596 to 36, 598 to 40, 600 to 38, 601 to 49, 603 to 39, 608 to 41, 611 to 38, 612 to 48,
        614 to 37, 620 to 50, 623 to 43, 625 to 52, 628 to 54, 630 to 54, 634 to 50, 635 to 64,
        637 to 59,
        // Gen 6 (Kalos)
        651 to 16, 652 to 36, 654 to 16, 655 to 36, 657 to 16, 658 to 36, 660 to 20,
        662 to 17, 663 to 35, 665 to 9, 666 to 12, 668 to 35, 670 to 19, 673 to 32,
        675 to 32, 678 to 25, 680 to 35, 687 to 30, 689 to 39, 691 to 48, 693 to 37,
        697 to 39, 699 to 39, 705 to 40, 706 to 50, 713 to 37, 715 to 48,
        // Gen 7 (Alola)
        723 to 17, 724 to 34, 726 to 17, 727 to 34, 729 to 17, 730 to 34, 732 to 14,
        733 to 28, 735 to 20, 737 to 20, 745 to 25, 748 to 38, 750 to 30, 752 to 22,
        754 to 34, 756 to 24, 758 to 33, 760 to 27, 762 to 18, 768 to 30, 770 to 42,
        783 to 35, 784 to 45
    )

    private val GEN4_5_MOVE_NAMES = mapOf(
        355 to "Respiro",
        370 to "A Bocajarro",
        396 to "Esfera Aural",
        399 to "Pulso Umbrío",
        403 to "Tajo Aéreo",
        404 to "Tijera X",
        406 to "Pulso Dragón",
        412 to "Energibola",
        413 to "Pájaro Osado",
        414 to "Tierra Viva",
        416 to "Gigaimpacto",
        418 to "Puño Bala",
        421 to "Garra Umbría",
        422 to "Colmillo Rayo",
        423 to "Colmillo Hielo",
        424 to "Colmillo Ígneo",
        430 to "Foco Resplandor",
        434 to "Cometa Draco",
        437 to "Lluevehojas",
        438 to "Latigazo",
        444 to "Roca Afilada",
        446 to "Trampa Rocas",
        447 to "Hierba Lazo",
        459 to "Distorsión",
        460 to "Corte Vacío",
        503 to "Escaldar",
        506 to "Infortunio",
        512 to "Acróbata",
        521 to "Voltiocambio",
        524 to "Vaho Gélido",
        525 to "Cola Dragón",
        528 to "Voltio Cruel",
        529 to "Taladradora",
        532 to "Asta Drenaje",
        533 to "Espada Santa",
        534 to "Concha Filo",
        542 to "Vendaval",
        545 to "Bomba Ígnea",
        557 to "V de Fuego"
    )

    private val FALLBACK_MOVE_NAMES = arrayOf(
        "---",
        "Destructor", "Golpe Kárate", "Doble Bofetón", "Puño Cometa", "Megapuño", "Día de Pago", "Puño Fuego", "Puño Hielo", "Puño Trueno", "Arañazo",
        "Agarre", "Guillotina", "Viento Cortante", "Danza Espada", "Corte", "Tornado", "Ataque Ala", "Remolino", "Vuelo", "Atadura",
        "Atizar", "Látigo Cepa", "Pisotón", "Doble Patada", "Megapatada", "Patada Salto", "Patada Giro", "Ataque Arena", "Golpe Cabeza", "Cornada",
        "Ataque Furia", "Perforador", "Placaje", "Golpe Cuerpo", "Constricción", "Derribo", "Golpe", "Doble Filo", "Látigo", "Picotazo Ven.",
        "Doble Ataque", "Pin Misil", "Malicioso", "Mordisco", "Gruñido", "Rugido", "Canto", "Supersónico", "Bomba Sónica", "Anulación",
        "Ácido", "Ascuas", "Lanzallamas", "Neblina", "Pistola Agua", "Hidrobomba", "Surf", "Rayo Hielo", "Ventisca", "Psicorrayo",
        "Rayo Burbuja", "Rayo Aurora", "Hiperrayo", "Picotazo", "Pico Taladro", "Sumisión", "Patada Baja", "Contraataque", "Mov. Sísmico", "Fuerza",
        "Absorber", "Megaagotar", "Drenadoras", "Desarrollo", "Hoja Afilada", "Rayo Solar", "Polvo Veneno", "Paralizador", "Somnífero", "Danza Pétalo",
        "Disparo Demora", "Furia Dragón", "Giro Fuego", "Impactrueno", "Rayo", "Onda Trueno", "Trueno", "Lanzarrocas", "Terremoto", "Fisura",
        "Excavar", "Tóxico", "Confusión", "Psíquico", "Hipnosis", "Meditación", "Agilidad", "Ataque Rápido", "Furia", "Teletransporte",
        "Tinieblas", "Mimético", "Chirrido", "Doble Equipo", "Recuperación", "Fortaleza", "Reducción", "Pantalla Humo", "Rayo Confuso", "Refugio",
        "Rizo Defensa", "Barrera", "Pantalla Luz", "Niebla", "Reflejo", "Foco Energía", "Venganza", "Metrónomo", "Mov. Espejo", "Autodestrucción",
        "Bomba Huevo", "Lengüetazo", "Polución", "Residuos", "Hueso Palo", "Llamarada", "Cascada", "Tenaza", "Rapidez", "Cabezazo",
        "Clavo Cañón", "Restricción", "Amnesia", "Kinético", "Amortiguador", "Pat. S. Alta", "Deslumbrar", "Come Sueños", "Gas Venenoso", "Presa",
        "Chupavidas", "Beso Amoroso", "Ataque Aéreo", "Transformación", "Burbuja", "Puño Mareo", "Espora", "Destello", "Psicoonda", "Salpicadura",
        "Armadura Ácida", "Martillazo", "Explosión", "Golpes Furia", "Huesomerang", "Descanso", "Avalancha", "Hipercolmillo", "Afilar", "Conversión",
        "Triataque", "Superdiente", "Cuchillada", "Sustituto", "Forcejeo",
        // Gen 2 (166..251)
        "Esquema", "Triple Patada", "Ladrón", "Telaraña", "Telépata", "Pesadilla", "Rueda Fuego", "Ronquido", "Maldición", "Azote",
        "Conversión2", "Aerochorro", "Esporagodón", "Inversión", "Rencor", "Nieve Polvo", "Protección", "Ultrapuño", "Cara Susto", "Finta",
        "Beso Dulce", "Tambor", "Bomba Lodo", "Bofetón Lodo", "ulpocañón", "Púas", "Electrocañón", "Profecía", "Mismo Destino", "Canto Mortal",
        "Viento Hielo", "Detección", "Ataque Óseo", "Fijar Blanco", " Enfado", "Tormenta Arena", "Gigadrenado", "Aguante", "Encanto", "Desenrollar",
        "Falsotortazo", "Contoneo", "Batido", "Chispa", "Corte Furia", "Ala de Acero", "Mal de Ojo", "Atracción", "Sonámbulo", "Campana Cura",
        "Retribución", "Presente", "Frustración", "Velo Sagrado", "Divide Dolor", "Fuego Sagrado", "Magnitud", "Puñodinámico", "Megacuerno", "Dragoaliento",
        "Relevo", "Otra Vez", "Persecución", "Giro Rápido", "Dulce Aroma", "Cola Férrea", "Garra Metal", "Tiro Vital", "Sol Matinal", "Síntesis",
        "Luz Lunar", "Poder Oculto", "Tajo Cruzado", "Ciclón", "Danza Lluvia", "Día Soleado", "Triturar", "Manto Espejo", "Más Psique", "Veloc. Extrema",
        "Poder Pasado", "Bola Sombra", "Premonición", "Golpe Roca", "Torbellino", "Paliza",
        // Gen 3 (252..354)
        "Sorpresa", "Alboroto", "Reserva", "Escupir", "Tragar", "Onda Ígnea", "Granizo", "Tormento", "Camelo", "Fuego Fatuo",
        "Legado", "Imagen", "Puño Certero", "Estímulo", "Señuelo", "Adaptación", "Carga", "Mofa", "Refuerzo", "Truco",
        "Imitación", "Deseo", "Ayuda", "Arraigo", "Fuerza Bruta", "Capa Mágica", "Reciclaje", "Desquite", "Demolición", "Bostezo",
        "Desarme", "Esfuerzo", "Estallido", "Intercambio", "Cerca", "Alivio", "Rabia", "Robo", "Daño Secreto", "Buceo",
        "Empujón", "Camuflaje", "Ráfaga", "Resplandor", "Bola Neblina", "Danza Pluma", "Danza Caos", "Patada Ígnea", "Chapoteolodo", "Bola Hielo",
        "Brazo Pincho", "Relajo", "Vozarrón", "Colmillo Ven.", "Garra Brutal", "Anillo Ígneo", "Hidrocannon", "Puño Meteoro", "Impresionar", "Meteorobola",
        "Aromaterapia", "Llanto Falso", "Aire Afilado", "Sofoco", "Rastreo", "Tumba Rocas", "Viento Plata", "Eco Metálico", "Silbato", "Cosquillas",
        "Masa Cósmica", "Salpicar", "Doble Rayo", "Puño Sombra", "Paranormal", "Gancho Alto", "Bucle Arena", "Frío Polar", "Agua Lodosa", "Recurrente",
        "Golpe Aéreo", "Carámbano", "Def. Férrea", "Bloqueo", "Aullido", "Garra Dragón", "Planta Feroz", "Corpulencia", "Bote", "Disparo Lodo",
        "Cola Veneno", "Antojo", "Placaje Eléc", "Hoja Mágica", "Hidrochorro", "Paz Mental", "Hoja Aguda", "Danza Dragón", "Pedrada", "Onda Voltio",
        "Hidropulso", "Deseo Oculto", "Psicoataque"
    )

    private val GEN6_7_MOVE_NAMES = mapOf(
        560 to "Flying Press", 561 to "Mat Block", 562 to "Belch", 563 to "Rototiller",
        564 to "Sticky Web", 565 to "Fell Stinger", 566 to "Phantom Force", 567 to "Trick-or-Treat",
        568 to "Noble Roar", 569 to "Ion Deluge", 570 to "Parabolic Charge", 571 to "Forest's Curse",
        572 to "Petal Blizzard", 573 to "Freeze-Dry", 574 to "Disarming Voice", 575 to "Parting Shot",
        576 to "Topsy-Turvy", 577 to "Draining Kiss", 578 to "Crafty Shield", 579 to "Flower Shield",
        580 to "Grassy Terrain", 581 to "Misty Terrain", 582 to "Electrify", 583 to "Play Rough",
        584 to "Fairy Wind", 585 to "Moonblast", 586 to "Boomburst", 587 to "Fairy Lock",
        588 to "King's Shield", 589 to "Play Nice", 590 to "Confide", 591 to "Diamond Storm",
        592 to "Steam Eruption", 593 to "Hyperspace Hole", 594 to "Water Shuriken", 595 to "Mystical Fire",
        596 to "Spiky Shield", 597 to "Aromatic Mist", 598 to "Eerie Impulse", 599 to "Venom Drench",
        600 to "Powder", 601 to "Geomancy", 602 to "Magnetic Flux", 603 to "Happy Hour",
        604 to "Electric Terrain", 605 to "Dazzling Gleam", 606 to "Celebrate", 607 to "Hold Hands",
        608 to "Baby-Doll Eyes", 609 to "Nuzzle", 610 to "Hold Back", 611 to "Infestation",
        612 to "Power-Up Punch", 613 to "Oblivion Wing", 614 to "Thousand Arrows", 615 to "Thousand Waves",
        616 to "Land's Wrath", 617 to "Light of Ruin", 618 to "Origin Pulse", 619 to "Precipice Blades",
        620 to "Dragon Ascent", 621 to "Hyperspace Fury",
        660 to "First Impression", 661 to "Baneful Bunker", 662 to "Spirit Shackle", 663 to "Darkest Lariat",
        664 to "Sparkling Aria", 665 to "Ice Hammer", 666 to "Floral Healing", 667 to "High Horsepower",
        668 to "Strength Sap", 669 to "Solar Blade", 670 to "Leafage", 671 to "Spotlight",
        672 to "Toxic Thread", 673 to "Laser Focus", 674 to "Gear Up", 675 to "Throat Chop",
        676 to "Pollen Puff", 677 to "Anchor Shot", 678 to "Psychic Terrain", 679 to "Lunge",
        680 to "Fire Lash", 681 to "Power Trip", 682 to "Burn Up", 683 to "Speed Swap",
        684 to "Smart Strike", 685 to "Purify", 686 to "Revelation Dance", 687 to "Core Enforcer",
        688 to "Trop Kick", 689 to "Instruct", 690 to "Beak Blast", 691 to "Clanging Scales",
        692 to "Dragon Hammer", 693 to "Brutal Swing", 694 to "Aurora Veil", 704 to "Shell Trap",
        705 to "Fleur Cannon", 706 to "Psychic Fangs", 707 to "Stomping Tantrum", 708 to "Shadow Bone",
        709 to "Accelerock", 710 to "Liquidation", 711 to "Prismatic Laser", 712 to "Spectral Thief",
        713 to "Sunsteel Strike", 714 to "Moongeist Beam", 715 to "Tearful Look", 716 to "Zing Zap",
        717 to "Nature's Madness", 718 to "Multi-Attack", 720 to "Mind Blown", 721 to "Plasma Fists",
        722 to "Photon Geyser"
    )

    private fun initFallbackTables() {
        if (moveInfoMap.isNotEmpty()) return
        for (id in 1..354) {
            val name = FALLBACK_MOVE_NAMES.getOrElse(id) { "MOV #$id" }
            moveInfoMap[id] = MoveInfo(id, name, estimateFallbackMoveType(id), 60, 100, 20)
        }
    }

    private fun estimateFallbackMoveType(moveId: Int): Int {
        return when (moveId) {
            7, 52, 53, 83, 126, 172, 221, 241, 257, 261, 284, 299, 307, 315, 424, 545, 557, 595, 680, 682, 704, 720 -> 10 // Fuego
            8, 58, 59, 62, 114, 181, 196, 258, 301, 329, 333, 423, 524, 573, 665, 694 -> 15                     // Hielo
            9, 84, 85, 86, 87, 192, 209, 268, 344, 351, 422, 521, 528, 570, 598, 604, 609, 716, 721 -> 13       // Eléctrico
            22, 71, 72, 73, 75, 76, 79, 80, 147, 178, 202, 235, 275, 302, 331, 338, 345, 348, 412, 437, 438, 447, 532, 572, 580, 669, 670, 688 -> 12 // Planta
            55, 56, 57, 61, 110, 127, 128, 145, 152, 190, 240, 250, 291, 308, 323, 330, 346, 352, 503, 534, 592, 594, 618, 664, 710 -> 11 // Agua
            2, 24, 26, 27, 66, 67, 68, 69, 136, 167, 179, 183, 197, 233, 238, 249, 264, 276, 279, 280, 292, 327, 339, 370, 396, 533, 560, 612 -> 1 // Lucha
            40, 41, 51, 77, 92, 123, 124, 139, 151, 188, 305, 342, 562, 599, 661, 672 -> 3           // Veneno
            28, 89, 90, 91, 125, 155, 189, 191, 198, 222, 300, 328, 341, 414, 529, 614, 615, 616, 619, 667, 707 -> 4 // Tierra
            16, 17, 19, 64, 65, 119, 143, 177, 297, 314, 332, 340, 355, 403, 413, 512, 542, 613, 620, 690 -> 2 // Volador
            60, 93, 94, 95, 96, 97, 100, 112, 113, 115, 133, 134, 138, 149, 156, 243, 248, 271, 272, 277, 285, 295, 296, 322, 326, 347, 354, 593, 678, 683, 689, 706, 711, 722 -> 14 // Psíquico
            42, 81, 141, 169, 210, 224, 294, 318, 324, 404, 564, 565, 600, 611, 660, 676, 679 -> 6   // Bicho
            88, 157, 201, 205, 246, 317, 350, 444, 446, 591, 709 -> 5                                // Roca
            101, 109, 122, 171, 174, 180, 194, 212, 247, 262, 288, 310, 325, 421, 506, 566, 567, 662, 708, 712, 714 -> 7 // Fantasma
            82, 200, 225, 239, 337, 349, 406, 434, 459, 460, 525, 687, 691, 692 -> 16                // Dragón
            211, 231, 232, 309, 319, 334, 353, 418, 430, 588, 674, 677, 684, 713 -> 8                // Acero
            44, 168, 185, 228, 242, 251, 259, 260, 269, 282, 289, 313, 399, 575, 576, 621, 663, 675, 681, 693 -> 17 // Siniestro
            else -> 0                                                            // Normal
        }
    }

    private fun estimateFallbackSpeciesTypes(nationalDex: Int): Pair<Int, Int> {
        return when (nationalDex) {
            in 1..3, in 43..45, in 69..71, 315, 406, 407 -> Pair(12, 3)   // Planta / Veneno
            4, 5, 37, 38, 58, 59, 77, 78, 126, 136, in 155..157, 218, 240, 244, 255, 324, 390, 467, 498, in 513..514, 554, 555, 631 -> Pair(10, 10) // Fuego
            6, 146, 250, 391, 392, 499, 500 -> Pair(10, 2) // Fuego / Volador-Lucha
            in 7..9, 54, 55, 60, 61, 86, 90, in 98..99, in 116..119, 120, 129, 134, in 158..160, 183, 184, 186, 223, 224, 245, 258, 320, 321, 341, 349, 350, in 366..370, 382, in 393..394, 418, 419, 422, 456, 457, 489, 490, in 501..503, 515, 516, 535, 550, 594, 647 -> Pair(11, 11) // Agua
            25, 26, 100, 101, 125, 135, 172, in 179..181, 239, 243, in 309..312, 403, 404, 405, 417, 466, 479, 522, 523, 587, 602, 603, 604 -> Pair(13, 13) // Eléctrico
            in 10..11, 127, 165, 204, 265, 266, 268, 313, 314, 401, 402, 412, 413, 415, 416, 469, 540, 541, 542, 588, 589, 616, 617 -> Pair(6, 6) // Bicho
            in 13..15, 48, 49, 167, 168, 269, 451, 452, in 543..545 -> Pair(6, 3)      // Bicho / Veneno
            in 16..18, 21, 22, 83, 84, 85, 163, 164, 276, 277, 333, in 396..398, 441, in 519..521, 627, 628 -> Pair(0, 2) // Normal / Volador
            23, 24, 29, 30, 32, 33, 88, 89, 109, 110, 316, 317, 336, 453, 454, 568, 569 -> Pair(3, 3) // Veneno
            27, 28, 50, 51, 104, 105, 231, 232, 328, 383, 449, 450, 529, 530, 551, 552, 553, 618, 622, 623, 645 -> Pair(4, 4) // Tierra
            in 63..65, 96, 97, 122, 150, 151, 177, 196, in 201..202, in 280..282, 325, 326, 358, 360, 386, 433, 439, 475, in 480..482, 488, 494, 517, 518, 527, 528, 561, 574, 575, 576, 577, 578, 579, 605, 606, 648 -> Pair(14, 14) // Psíquico
            56, 57, in 66..68, 106, 107, 236, 237, 296, 297, 447, 448, in 532..534, 538, 539, 619, 620 -> Pair(1, 1) // Lucha
            in 74..76, 95, 111, 112, 246, 247, 408, 409, 410, 411, 464, 476, 524, 525, 526, 564, 565, 566, 567, 639 -> Pair(5, 4)     // Roca / Tierra
            in 92..94, 425, 426, 429, 442, 477, 487, 562, 563, 592, 593, 607, 608, 609 -> Pair(7, 7) // Fantasma
            147, 148, 371, 372, 443, 444, 445, 483, 484, 610, 611, 612, 621, 633, 634, 635, 643, 644, 646 -> Pair(16, 16) // Dragón
            149, 334, 373, 384 -> Pair(16, 2)                   // Dragón / Volador
            197, 261, 262, 359, 430, 461, 491, 509, 510, 559, 560, 570, 571, 624, 625, 629, 630 -> Pair(17, 17) // Siniestro
            387, 388, 389, 420, 421, 455, 470, 492, in 495..497, 511, 512, 546, 547, 548, 549, 556, 590, 591, 597, 598, 640 -> Pair(12, 12) // Planta
            395, 436, 437, 462, 479, 485, 599, 600, 601, 632, 638, 649 -> Pair(8, 8) // Acero
            459, 460, 471, 473, 478, 582, 583, 584, 613, 614, 615 -> Pair(15, 15) // Hielo
            486, 493, 504, 505, in 506..508, 531, 572, 573, 626 -> Pair(0, 0) // Normal
            636, 637 -> Pair(6, 10) // Bicho / Fuego
            641, 642 -> Pair(2, 2) // Volador / Eléctrico
            in 650..652, 672, 673, 708, 709, 710, 711, in 722..724, 753, 754, 755, 756, 761, 762, 763, 781, 787, 798 -> Pair(12, 12) // Planta Gen 6-7
            in 653..655, 662, 663, 667, 668, 721, in 725..727, 757, 758, 776, 806 -> Pair(10, 10) // Fuego Gen 6-7
            in 656..658, 690, 691, 692, 693, in 728..730, 746, 747, 748, 751, 752, 771, 779, 788 -> Pair(11, 11) // Agua Gen 6-7
            694, 695, 702, 737, 738, 777, 785, 796, 807 -> Pair(13, 13) // Eléctrico Gen 6-7
            769, 770, 778, 802 -> Pair(7, 7) // Fantasma Gen 7
            in 704..706, 718, 780, in 782..784 -> Pair(16, 16) // Dragón Gen 6-7
            in 679..681, 707, 797 -> Pair(8, 8) // Acero Gen 6-7
            717, 799 -> Pair(17, 17) // Siniestro Gen 6-7
            else -> Pair(0, 0)                                  // Normal
        }
    }
}
