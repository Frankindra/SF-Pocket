package com.retrosnes.emulator.pkvault

import android.util.Log
import com.retrosnes.emulator.library.ConsoleType
import java.io.File
import kotlin.random.Random

/**
 * PkSaveEngine: Motor binario para lectura, escritura, checksums y conversión intergeneracional
 * de partidas guardadas (.sav) de Pokémon Generación 1 (GB), Generación 2 (GB/GBC) y Generación 3 (GBA).
 */
object PkSaveEngine {

    private const val TAG = "PkSaveEngine"
    private const val GEN3_SECTOR_SIGNATURE = 0x08012025L

    // -----------------------------------------------------------------------------------------
    // 1. TABLAS Y CONSTANTES DE ESPECIES (GEN 1 <-> NATIONAL DEX <-> GEN 3)
    // -----------------------------------------------------------------------------------------

    // Arreglo universal de nombres de especies (National Dex 1 a 386)
    val NATIONAL_DEX_NAMES = arrayOf(
        "???",
        "Bulbasaur", "Ivysaur", "Venusaur", "Charmander", "Charmeleon", "Charizard",
        "Squirtle", "Wartortle", "Blastoise", "Caterpie", "Metapod", "Butterfree",
        "Weedle", "Kakuna", "Beedrill", "Pidgey", "Pidgeotto", "Pidgeot",
        "Rattata", "Raticate", "Spearow", "Fearow", "Ekans", "Arbok",
        "Pikachu", "Raichu", "Sandshrew", "Sandslash", "Nidoran F", "Nidorina",
        "Nidoqueen", "Nidoran M", "Nidorino", "Nidoking", "Clefairy", "Clefable",
        "Vulpix", "Ninetales", "Jigglypuff", "Wigglytuff", "Zubat", "Golbat",
        "Oddish", "Gloom", "Vileplume", "Paras", "Parasect", "Venonat",
        "Venomoth", "Diglett", "Dugtrio", "Meowth", "Persian", "Psyduck",
        "Golduck", "Mankey", "Primeape", "Growlithe", "Arcanine", "Poliwag",
        "Poliwhirl", "Poliwrath", "Abra", "Kadabra", "Alakazam", "Machop",
        "Machoke", "Machamp", "Bellsprout", "Weepinbell", "Victreebel", "Tentacool",
        "Tentacruel", "Geodude", "Graveler", "Golem", "Ponyta", "Rapidash",
        "Slowpoke", "Slowbro", "Magnemite", "Magneton", "Farfetch'd", "Doduo",
        "Dodrio", "Seel", "Dewgong", "Grimer", "Muk", "Shellder",
        "Cloyster", "Gastly", "Haunter", "Gengar", "Onix", "Drowzee",
        "Hypno", "Krabby", "Kingler", "Voltorb", "Electrode", "Exeggcute",
        "Exeggutor", "Cubone", "Marowak", "Hitmonlee", "Hitmonchan", "Lickitung",
        "Koffing", "Weezing", "Rhyhorn", "Rhydon", "Chansey", "Tangela",
        "Kangaskhan", "Horsea", "Seadra", "Goldeen", "Seaking", "Staryu",
        "Starmie", "Mr. Mime", "Scyther", "Jynx", "Electabuzz", "Magmar",
        "Pinsir", "Tauros", "Magikarp", "Gyarados", "Lapras", "Ditto",
        "Eevee", "Vaporeon", "Jolteon", "Flareon", "Porygon", "Omanyte",
        "Omastar", "Kabuto", "Kabutops", "Aerodactyl", "Snorlax", "Articuno",
        "Zapdos", "Moltres", "Dratini", "Dragonair", "Dragonite", "Mewtwo", "Mew",
        // Gen 2 (152 - 251)
        "Chikorita", "Bayleef", "Meganium", "Cyndaquil", "Quilava", "Typhlosion",
        "Totodile", "Croconaw", "Feraligatr", "Sentret", "Furret", "Hoothoot",
        "Noctowl", "Ledyba", "Ledian", "Spinarak", "Ariados", "Crobat",
        "Chinchou", "Lanturn", "Pichu", "Cleffa", "Igglybuff", "Togepi",
        "Togetic", "Natu", "Xatu", "Mareep", "Flaaffy", "Ampharos",
        "Bellossom", "Marill", "Azumarill", "Sudowoodo", "Politoed", "Hoppip",
        "Skiploom", "Jumpluff", "Aipom", "Sunkern", "Sunflora", "Yanma",
        "Wooper", "Quagsire", "Espeon", "Umbreon", "Murkrow", "Slowking",
        "Misdreavus", "Unown", "Wobbuffet", "Girafarig", "Pineco", "Forretress",
        "Dunsparce", "Gligar", "Steelix", "Snubbull", "Granbull", "Qwilfish",
        "Scizor", "Shuckle", "Heracross", "Sneasel", "Teddiursa", "Ursaring",
        "Slugma", "Magcargo", "Swinub", "Piloswine", "Corsola", "Remoraid",
        "Octillery", "Delibird", "Mantine", "Skarmory", "Houndour", "Houndoom",
        "Kingdra", "Phanpy", "Donphan", "Porygon2", "Stantler", "Smeargle",
        "Tyrogue", "Hitmontop", "Smoochum", "Elekid", "Magby", "Miltank",
        "Blissey", "Raikou", "Entei", "Suicune", "Larvitar", "Pupitar",
        "Tyranitar", "Lugia", "Ho-Oh", "Celebi",
        // Gen 3 (252 - 386)
        "Treecko", "Grovyle", "Sceptile", "Torchic", "Combusken", "Blaziken",
        "Mudkip", "Marshtomp", "Swampert", "Poochyena", "Mightyena", "Zigzagoon",
        "Linoone", "Wurmple", "Silcoon", "Beautifly", "Cascoon", "Dustox",
        "Lotad", "Lombre", "Ludicolo", "Seedot", "Nuzleaf", "Shiftry",
        "Taillow", "Swellow", "Wingull", "Pelipper", "Ralts", "Kirlia",
        "Gardevoir", "Surskit", "Masquerain", "Shroomish", "Breloom", "Slakoth",
        "Vigoroth", "Slaking", "Nincada", "Ninjask", "Shedinja", "Whismur",
        "Loudred", "Exploud", "Makuhita", "Hariyama", "Azurill", "Nosepass",
        "Skitty", "Delcatty", "Sableye", "Mawile", "Aron", "Lairon",
        "Aggron", "Meditite", "Medicham", "Electrike", "Manectric", "Plusle",
        "Minun", "Volbeat", "Illumise", "Roselia", "Gulpin", "Swalot",
        "Carvanha", "Sharpedo", "Wailmer", "Wailord", "Numel", "Camerupt",
        "Torkoal", "Spoink", "Grumpig", "Spinda", "Trapinch", "Vibrava",
        "Flygon", "Cacnea", "Cacturne", "Swablu", "Altaria", "Zangoose",
        "Seviper", "Lunatone", "Solrock", "Barboach", "Whiscash", "Corphish",
        "Crawdaunt", "Baltoy", "Claydol", "Lileep", "Cradily", "Anorith",
        "Armaldo", "Feebas", "Milotic", "Castform", "Kecleon", "Shuppet",
        "Banette", "Duskull", "Dusclops", "Tropius", "Chimecho", "Absol",
        "Wynaut", "Snorunt", "Glalie", "Spheal", "Sealeo", "Walrein",
        "Clamperl", "Huntail", "Gorebyss", "Relicanth", "Luvdisc", "Bagon",
        "Shelgon", "Salamence", "Beldum", "Metang", "Metagross", "Regirock",
        "Regice", "Registeel", "Latias", "Latios", "Kyogre", "Groudon",
        "Rayquaza", "Jirachi", "Deoxys",
        // Gen 4 (387 - 493)
        "Turtwig", "Grotle", "Torterra", "Chimchar", "Monferno", "Infernape",
        "Piplup", "Prinplup", "Empoleon", "Starly", "Staravia", "Staraptor",
        "Bidoof", "Bibarel", "Kricketot", "Kricketune", "Shinx", "Luxio",
        "Luxray", "Budew", "Roserade", "Cranidos", "Rampardos", "Shieldon",
        "Bastiodon", "Burmy", "Wormadam", "Mothim", "Combee", "Vespiquen",
        "Pachirisu", "Buizel", "Floatzel", "Cherubi", "Cherrim", "Shellos",
        "Gastrodon", "Ambipom", "Drifloon", "Drifblim", "Buneary", "Lopunny",
        "Mismagius", "Honchkrow", "Glameow", "Purugly", "Chingling", "Stunky",
        "Skuntank", "Bronzor", "Bronzong", "Bonsly", "Mime Jr.", "Happiny",
        "Chatot", "Spiritomb", "Gible", "Gabite", "Garchomp", "Munchlax",
        "Riolu", "Lucario", "Hippopotas", "Hippowdon", "Skorupi", "Drapion",
        "Croagunk", "Toxicroak", "Carnivine", "Finneon", "Lumineon", "Mantyke",
        "Snover", "Abomasnow", "Weavile", "Magnezone", "Lickilicky", "Rhyperior",
        "Tangrowth", "Electivire", "Magmortar", "Togekiss", "Yanmega", "Leafeon",
        "Glaceon", "Gliscor", "Mamoswine", "Porygon-Z", "Gallade", "Probopass",
        "Dusknoir", "Froslass", "Rotom", "Uxie", "Mesprit", "Azelf",
        "Dialga", "Palkia", "Heatran", "Regigigas", "Giratina", "Cresselia",
        "Phione", "Manaphy", "Darkrai", "Shaymin", "Arceus",
        // Gen 5 (494 - 649)
        "Victini", "Snivy", "Servine", "Serperior", "Tepig", "Pignite",
        "Emboar", "Oshawott", "Dewott", "Samurott", "Patrat", "Watchog",
        "Lillipup", "Herdier", "Stoutland", "Purrloin", "Liepard", "Pansage",
        "Simisage", "Pansear", "Simisear", "Panpour", "Simipour", "Munna",
        "Musharna", "Pidove", "Tranquill", "Unfezant", "Blitzle", "Zebstrika",
        "Roggenrola", "Boldore", "Gigalith", "Woobat", "Swoobat", "Drilbur",
        "Excadrill", "Audino", "Timburr", "Gurdurr", "Conkeldurr", "Tympole",
        "Palpitoad", "Seismitoad", "Throh", "Sawk", "Sewaddle", "Swadloon",
        "Leavanny", "Venipede", "Whirlipede", "Scolipede", "Cottonee", "Whimsicott",
        "Petilil", "Lilligant", "Basculin", "Sandile", "Krokorok", "Krookodile",
        "Darumaka", "Darmanitan", "Maractus", "Dwebble", "Crustle", "Scraggy",
        "Scrafty", "Sigilyph", "Yamask", "Cofagrigus", "Tirtouga", "Carracosta",
        "Archen", "Archeops", "Trubbish", "Garbodor", "Zorua", "Zoroark",
        "Minccino", "Cinccino", "Gothita", "Gothorita", "Gothitelle", "Solosis",
        "Duosion", "Reuniclus", "Ducklett", "Swanna", "Vanillite", "Vanillish",
        "Vanilluxe", "Deerling", "Sawsbuck", "Emolga", "Karrablast", "Escavalier",
        "Foongus", "Amoonguss", "Frillish", "Jellicent", "Alomomola", "Joltik",
        "Galvantula", "Ferroseed", "Ferrothorn", "Klink", "Klang", "Klinklang",
        "Tynamo", "Eelektrik", "Eelektross", "Elgyem", "Beheeyem", "Litwick",
        "Lampent", "Chandelure", "Axew", "Fraxure", "Haxorus", "Cubchoo",
        "Beartic", "Cryogonal", "Shelmet", "Accelgor", "Stunfisk", "Mienfoo",
        "Mienshao", "Druddigon", "Golett", "Golurk", "Pawniard", "Bisharp",
        "Bouffalant", "Rufflet", "Braviary", "Vullaby", "Mandibuzz", "Heatmor",
        "Durant", "Deino", "Zweilous", "Hydreigon", "Larvesta", "Volcarona",
        "Cobalion", "Terrakion", "Virizion", "Tornadus", "Thundurus", "Reshiram",
        "Zekrom", "Landorus", "Kyurem", "Keldeo", "Meloetta", "Genesect",
        // Gen 6 (650 - 721)
        "Chespin", "Quilladin", "Chesnaught", "Fennekin", "Braixen", "Delphox",
        "Froakie", "Frogadier", "Greninja", "Bunnelby", "Diggersby", "Fletchling",
        "Fletchinder", "Talonflame", "Scatterbug", "Spewpa", "Vivillon", "Litleo",
        "Pyroar", "Flabébé", "Floette", "Florges", "Skiddo", "Gogoat",
        "Pancham", "Pangoro", "Furfrou", "Espurr", "Meowstic", "Honedge",
        "Doublade", "Aegislash", "Spritzee", "Aromatisse", "Swirlix", "Slurpuff",
        "Inkay", "Malamar", "Binacle", "Barbaracle", "Skrelp", "Dragalge",
        "Clauncher", "Clawitzer", "Helioptile", "Heliolisk", "Tyrunt", "Tyrantrum",
        "Amaura", "Aurorus", "Sylveon", "Hawlucha", "Dedenne", "Carbink",
        "Goomy", "Sliggoo", "Goodra", "Klefki", "Phantump", "Trevenant",
        "Pumpkaboo", "Gourgeist", "Bergmite", "Avalugg", "Noibat", "Noivern",
        "Xerneas", "Yveltal", "Zygarde", "Diancie", "Hoopa", "Volcanion",
        // Gen 7 (722 - 807)
        "Rowlet", "Dartrix", "Decidueye", "Litten", "Torracat", "Incineroar",
        "Popplio", "Brionne", "Primarina", "Pikipek", "Trumbeak", "Toucannon",
        "Yungoos", "Gumshoos", "Grubbin", "Charjabug", "Vikavolt", "Crabrawler",
        "Crabominable", "Oricorio", "Cutiefly", "Ribombee", "Rockruff", "Lycanroc",
        "Wishiwashi", "Mareanie", "Toxapex", "Mudbray", "Mudsdale", "Dewpider",
        "Araquanid", "Fomantis", "Lurantis", "Morelull", "Shiinotic", "Salandit",
        "Salazzle", "Stufful", "Bewear", "Bounsweet", "Steenee", "Tsareena",
        "Comfey", "Oranguru", "Passimian", "Wimpod", "Golisopod", "Sandygast",
        "Palossand", "Pyukumuku", "Type: Null", "Silvally", "Minior", "Komala",
        "Turtonator", "Togedemaru", "Mimikyu", "Bruxish", "Drampa", "Dhelmise",
        "Jangmo-o", "Hakamo-o", "Kommo-o", "Tapu Koko", "Tapu Lele", "Tapu Bulu",
        "Tapu Fini", "Cosmog", "Cosmoem", "Solgaleo", "Lunala", "Nihilego",
        "Buzzwole", "Pheromosa", "Xurkitree", "Celesteela", "Kartana", "Guzzlord",
        "Necrozma", "Magearna", "Marshadow", "Poipole", "Naganadel", "Stakataka",
        "Blacephalon", "Zeraora"
    )

    fun getSpeciesName(nationalDex: Int): String {
        return NATIONAL_DEX_NAMES.getOrNull(nationalDex) ?: "???"
    }

    /**
     * Tabla oficial de índices internos de Generación 1 (0x00 a 0xBF) -> National Dex (1 a 151).
     * Verificada 1:1 contra la ROM de Pokémon Red/Blue/Yellow (0x7B = 123 -> #10 Caterpie,
     * 0x8F = 143 -> #110 Weezing, 0x54 = 84 -> #25 Pikachu).
     */
    val GEN1_INTERNAL_TO_NATIONAL = intArrayOf(
        /* 0x00 */   0, 112, 115,  32,  35,  21, 100,  34,  80,   2, 103, 108, 102,  88,  94,  29,
        /* 0x10 */  31, 104, 111, 131,  59, 151, 130,  90,  72,  92, 123, 120,   9, 127, 114,   0,
        /* 0x20 */   0,  58,  95,  22,  16,  79,  64,  75, 113,  67, 122, 106, 107,  24,  47,  54,
        /* 0x30 */  96,  76,   0, 126,   0, 125,  82, 109,   0,  56,  86,  50, 128,   0,   0,   0,
        /* 0x40 */  83,  48, 149,   0,   0,   0,  84,  60, 124, 146, 144, 145, 132,  52,  98,   0,
        /* 0x50 */   0,   0,  37,  38,  25,  26,   0,   0, 147, 148, 140, 141, 116, 117,   0,   0,
        /* 0x60 */  27,  28, 138, 139,  39,  40, 133, 136, 135, 134,  66,  41,  23,  46,  61,  62,
        /* 0x70 */  13,  14,  15,   0,  85,  57,  51,  49,  87,   0,   0,  10,  11,  12,  68,   0,
        /* 0x80 */  55,  97,  42, 150, 143, 129,   0,   0,  89,   0,  99,  91,   0, 101,  36, 110,
        /* 0x90 */  53, 105,   0,  93,  63,  65,  17,  18, 121,   1,   3,  73,   0, 118, 119,   0,
        /* 0xA0 */   0,   0,   0,  77,  78,  19,  20,  33,  30,  74, 137, 142,   0,  81,   0,   0,
        /* 0xB0 */   4,   7,   5,   8,   6,   0,   0,   0,   0,  43,  44,  45,  69,  70,  71,   0
    )

    // Tabla anterior con desfase (usada únicamente para auto-reparar criaturas ya depositadas en la BD con el bug previo)
    private val LEGACY_BUGGY_GEN1_TO_NATIONAL = intArrayOf(
        0,   112, 115,  32,  35,  21, 100,  34,  80,   2, 103, 108, 102,  88,  94,  29,
        31,  104, 111, 131,  59, 151, 130,  90,  72,  92, 123, 120,   9,  73,  58,  95,
        22,   16,  79,  64,  75, 113,  67, 122, 106, 107,  24,  47,  54,  96,  76,   0,
        126,   0, 125,  82, 109,   0,  56,  86,  50, 128,   0,   0,   0,  83,  48, 149,
        0,     0,   0,  84,  60, 124, 146, 144, 145, 132,  52,  98,   0,   0,   0,  37,
        38,   25,  26,   0,   0, 147, 148, 140, 141, 116, 117,   0,   0,  27,  28, 138,
        139,  39,  40, 133, 136, 135, 134,  66,  41,  23,  46,  61,  62,   0,   0,   0,
        0,    42,  49,  87, 101,  89,   0,  99,  91,   0, 105, 110,  53,  81,  74,  20,
        19,   57,  68,   0,  93,   4,   7,  11,  70, 118, 119,   0,   0,   0,   0,   1,
        3,    65,  17,  18, 121,   5,   8,  12,   0,  69,  10,  14,  13,  15,   0,  85,
        55,   97,  43,  44,  45,  51,  77,  78,  30,  33, 114,   0,   0,  71,  63,  75,
        127,  67, 129,   0,   0,   0, 126,   0, 125,   0,   0,   0,   0,   0,   0, 150
    )

    // Mapeo inverso National Dex (1..151) -> Gen 1 Internal ID
    val NATIONAL_TO_GEN1_INTERNAL = IntArray(152).apply {
        for (i in 1 until GEN1_INTERNAL_TO_NATIONAL.size) {
            val nat = GEN1_INTERNAL_TO_NATIONAL[i]
            if (nat in 1..151 && this[nat] == 0) {
                this[nat] = i
            }
        }
    }

    /**
     * Tabla oficial de índices internos de Generación 3 para Hoenn (277..411) -> National Dex (252..386).
     * En el motor GBA, a partir de 301 (Nincada #290) el orden interno NO es lineal respecto al National Dex
     * (por ejemplo: 308 -> #327 Spinda, 358 -> #314 Illumise, 411 -> #358 Chimecho).
     */
    private val GEN3_HOENN_INTERNAL_TO_NATIONAL = intArrayOf(
        /* 277..286 */ 252, 253, 254, 255, 256, 257, 258, 259, 260, 261,
        /* 287..296 */ 262, 263, 264, 265, 266, 267, 268, 269, 270, 271,
        /* 297..306 */ 272, 273, 274, 275, 290, 291, 292, 276, 277, 285,
        /* 307..316 */ 286, 327, 278, 279, 283, 284, 320, 321, 300, 301,
        /* 317..326 */ 352, 343, 344, 299, 324, 302, 339, 340, 370, 341,
        /* 327..336 */ 342, 349, 350, 318, 319, 328, 329, 330, 296, 297,
        /* 337..346 */ 309, 310, 322, 323, 363, 364, 365, 331, 332, 361,
        /* 347..356 */ 362, 337, 338, 298, 325, 326, 311, 312, 303, 307,
        /* 357..366 */ 308, 333, 334, 360, 355, 356, 315, 287, 288, 289,
        /* 367..376 */ 316, 317, 357, 293, 294, 295, 366, 367, 368, 359,
        /* 377..386 */ 353, 354, 336, 335, 369, 304, 305, 306, 351, 313,
        /* 387..396 */ 314, 345, 346, 347, 348, 280, 281, 282, 371, 372,
        /* 397..406 */ 373, 374, 375, 376, 377, 378, 379, 382, 383, 384,
        /* 407..411 */ 380, 381, 385, 386, 358
    )

    private val NATIONAL_TO_GEN3_INTERNAL = IntArray(387).apply {
        for (dex in 1..251) {
            this[dex] = dex
        }
        for (i in GEN3_HOENN_INTERNAL_TO_NATIONAL.indices) {
            val internalId = 277 + i
            val natDex = GEN3_HOENN_INTERNAL_TO_NATIONAL[i]
            if (natDex in 252..386) {
                this[natDex] = internalId
            }
        }
    }

    fun gen3InternalToNational(internalId: Int): Int {
        return when (internalId) {
            in 1..251 -> internalId
            in 277..411 -> GEN3_HOENN_INTERNAL_TO_NATIONAL[internalId - 277]
            else -> 0
        }
    }

    fun nationalToGen3Internal(nationalDex: Int): Int {
        return if (nationalDex in 1..386) NATIONAL_TO_GEN3_INTERNAL[nationalDex] else 0
    }

    /**
     * Comprueba si un nombre de entrenador es un placeholder genérico ("TRAINER", "ENTREN.", etc.)
     * dejado por versiones previas.
     */
    fun isGenericPlaceholderTrainerName(name: String): Boolean {
        val clean = name.trim().uppercase()
        return clean.isEmpty() ||
                clean == "?" ||
                clean == "???" ||
                clean == "TRAINER" ||
                clean == "ENTREN." ||
                clean == "ENTRENADOR"
    }

    /**
     * Auto-repara criaturas que fueron leídas con tablas desfasadas anteriores
     * (tanto Gen 1 #110 -> #10 como Hoenn Gen 3 con fórmula lineal internalId - 25)
     * o que conservaron el OT genérico "TRAINER".
     */
    fun repairLegacyCorruptedMonster(mon: UniversalMonster, fallbackTrainerName: String? = null): Boolean {
        var modified = false

        // 1. Si tiene rawGen3Bytes, verificar la especie real dentro del bloque encriptado de 80 bytes
        val raw = mon.rawGen3Bytes
        if (raw != null && raw.size == 80) {
            val pid = readLE32(raw, 0)
            val otid = readLE32(raw, 4)
            val key = (pid xor otid).toInt()
            val orderIdx = ((pid and 0xFFFFFFFFL) % 24).toInt()
            val blockOrder = BLOCK_ORDERS[orderIdx]
            val growthPos = blockOrder.indexOf(0)
            val growthWord = readLE32(raw, 32 + (growthPos * 12)).toInt() xor key
            val internalSpecies = growthWord and 0xFFFF
            val trueDexFromRaw = gen3InternalToNational(internalSpecies)
            if (trueDexFromRaw in 1..386 && mon.nationalDex != trueDexFromRaw) {
                val oldDefaultName = getSpeciesName(mon.nationalDex).uppercase()
                mon.nationalDex = trueDexFromRaw
                if (mon.nickname.uppercase() == oldDefaultName || mon.nickname.isBlank()) {
                    mon.nickname = getSpeciesName(trueDexFromRaw).uppercase()
                }
                modified = true
            }
        }

        // 2. Reparar criaturas Gen 1 cuyo apodo es el nombre oficial de especie pero su nationalDex quedó desfasado
        val cleanNick = mon.nickname.trim().uppercase()
        if (cleanNick.isNotEmpty()) {
            for (trueDex in 1..151) {
                val expectedName = NATIONAL_DEX_NAMES[trueDex].uppercase()
                val matchesName = cleanNick == expectedName ||
                        (trueDex == 29 && (cleanNick == "NIDORAN♀" || cleanNick == "NIDORAN F")) ||
                        (trueDex == 32 && (cleanNick == "NIDORAN♂" || cleanNick == "NIDORAN M")) ||
                        (trueDex == 83 && cleanNick == "FARFETCHD") ||
                        (trueDex == 122 && (cleanNick == "MR.MIME" || cleanNick == "MR MIME"))

                if (matchesName && mon.nationalDex != trueDex) {
                    val gen1Internal = NATIONAL_TO_GEN1_INTERNAL[trueDex]
                    val oldWrongDex = LEGACY_BUGGY_GEN1_TO_NATIONAL.getOrElse(gen1Internal) { 0 }
                    if (mon.nationalDex == oldWrongDex || (mon.nationalDex == 110 && trueDex == 10)) {
                        Log.i(TAG, "Auto-reparando especie desfasada: ${mon.nickname} (#${mon.nationalDex} -> #$trueDex)")
                        mon.nationalDex = trueDex
                        mon.rawGen3Bytes = null
                        modified = true
                        break
                    }
                }
            }
        }

        // 3. Reparar OT Name si quedó con el placeholder "TRAINER" de la versión anterior
        if (!fallbackTrainerName.isNullOrBlank() &&
            !isGenericPlaceholderTrainerName(fallbackTrainerName) &&
            isGenericPlaceholderTrainerName(mon.otName)
        ) {
            mon.otName = fallbackTrainerName
            mon.rawGen3Bytes = null
            modified = true
        }

        return modified
    }

    // -----------------------------------------------------------------------------------------
    // 2. CODIFICACIÓN DE CARACTERES RETRO (GEN 1/2 Y GEN 3)
    // -----------------------------------------------------------------------------------------

    object RetroCharset {
        // Gen 1 / Gen 2 Occidental (Inglés, Español, Francés, Alemán, Italiano)
        fun decodeGen12String(bytes: ByteArray, offset: Int, maxLen: Int, fallbackPlayerName: String = ""): String {
            val sb = StringBuilder()
            for (i in 0 until maxLen) {
                if (offset + i >= bytes.size) break
                val b = bytes[offset + i].toInt() and 0xFF
                if (b == 0x50 || b == 0x00) break // Terminador estándar Gen 1/2
                if (b == 0x52 || b == 0x5D) {
                    // 0x52 = <PLAYER>, 0x5D = "TRAINER" / "ENTREN."
                    if (fallbackPlayerName.isNotBlank()) return fallbackPlayerName
                    break
                }
                val c = when (b) {
                    in 0x80..0x99 -> ('A'.code + (b - 0x80)).toChar()
                    in 0xA0..0xB9 -> ('a'.code + (b - 0xA0)).toChar()
                    in 0xF6..0xFF -> ('0'.code + (b - 0xF6)).toChar()
                    0x7F -> ' '
                    0x9A -> '('
                    0x9B -> ')'
                    0x9C -> ':'
                    0x9D -> ';'
                    0x9E -> '['
                    0x9F -> ']'
                    0xBA -> 'é'
                    0xBC -> 'é'
                    0xBF -> 'Á'
                    0xC6 -> 'È'
                    0xC7 -> 'É'
                    0xC9 -> 'Í'
                    0xCA -> 'Ñ'
                    0xCC -> 'Ó'
                    0xCE -> 'Ú'
                    0xCF -> 'á'
                    0xD1 -> 'í'
                    0xD2 -> 'ñ'
                    0xD4 -> 'ó'
                    0xD5 -> 'ú'
                    0xE0 -> '\''
                    0xE1 -> 'P'
                    0xE2 -> 'M'
                    0xE3 -> '-'
                    0xE6 -> '?'
                    0xE7 -> '!'
                    0xE8, 0xF2 -> '.'
                    0xEF -> '♂'
                    0xF3 -> '/'
                    0xF4 -> ','
                    0xF5 -> '♀'
                    else -> null
                }
                if (c != null) sb.append(c)
            }
            return sb.toString().trim()
        }

        fun encodeGen12String(str: String, maxLen: Int): ByteArray {
            val out = ByteArray(maxLen) { 0x50.toByte() }
            val clean = str.trim()
            val len = minOf(clean.length, maxLen - 1)
            for (i in 0 until len) {
                val c = clean[i]
                val b = when (c) {
                    in 'A'..'Z' -> 0x80 + (c - 'A')
                    in 'a'..'z' -> 0xA0 + (c - 'a')
                    in '0'..'9' -> 0xF6 + (c - '0')
                    ' ' -> 0x7F
                    '(' -> 0x9A
                    ')' -> 0x9B
                    ':' -> 0x9C
                    ';' -> 0x9D
                    '\'' -> 0xE0
                    '-' -> 0xE3
                    '?' -> 0xE6
                    '!' -> 0xE7
                    '.' -> 0xE8
                    '/' -> 0xF3
                    ',' -> 0xF4
                    '♂' -> 0xEF
                    '♀' -> 0xF5
                    'é', 'É' -> 0xBA
                    'á', 'Á' -> 0x80
                    'í', 'Í' -> 0x88
                    'ó', 'Ó' -> 0x8E
                    'ú', 'Ú' -> 0x94
                    'ñ', 'Ñ' -> 0x8D
                    else -> 0x7F
                }
                out[i] = b.toByte()
            }
            if (len < maxLen) {
                out[len] = 0x50.toByte()
            }
            return out
        }

        // Gen 3 Occidental (GBA)
        fun decodeGen3String(bytes: ByteArray, offset: Int, maxLen: Int): String {
            val sb = StringBuilder()
            for (i in 0 until maxLen) {
                if (offset + i >= bytes.size) break
                val b = bytes[offset + i].toInt() and 0xFF
                if (b == 0xFF) break // Terminador estándar Gen 3
                val c = when (b) {
                    0x00 -> ' '
                    in 0xBB..0xD4 -> ('A'.code + (b - 0xBB)).toChar()
                    in 0xD5..0xEE -> ('a'.code + (b - 0xD5)).toChar()
                    in 0xA1..0xAA -> ('0'.code + (b - 0xA1)).toChar()
                    0xAB -> '!'
                    0xAC -> '?'
                    0xAD -> '.'
                    0xAE -> '-'
                    0xB4 -> '\''
                    0xB5 -> '♂'
                    0xB6 -> '♀'
                    0xB8 -> ','
                    0xBA -> '/'
                    // Tabla Europea Gen 3 (Español, Francés, Alemán, Italiano)
                    0x01 -> 'À'
                    0x02, 0x04 -> 'Á'
                    0x05 -> 'È'
                    0x06, 0x08 -> 'É'
                    0x0A, 0x0C -> 'Í'
                    0x0E -> 'Ò'
                    0x0F, 0x11 -> 'Ó'
                    0x10 -> 'Œ'
                    0x13 -> 'Ù'
                    0x14, 0x16 -> 'Ú'
                    0x15 -> 'Û'
                    0x17 -> 'á'
                    0x1A -> 'è'
                    0x1B, 0x5B -> 'é'
                    0x1F -> 'í'
                    0x22 -> 'ñ'
                    0x23 -> 'ò'
                    0x24 -> 'ó'
                    0x28 -> 'ù'
                    0x29 -> 'ú'
                    0x2B -> 'ü'
                    0x5E, 0x6E -> 'Ñ'
                    0x5F, 0x6F -> 'ñ'
                    else -> null
                }
                if (c != null) sb.append(c)
            }
            return sb.toString().trim()
        }

        fun encodeGen3String(str: String, maxLen: Int): ByteArray {
            val out = ByteArray(maxLen) { 0xFF.toByte() }
            val clean = str.trim()
            val len = minOf(clean.length, maxLen)
            for (i in 0 until len) {
                val c = clean[i]
                val b = when (c) {
                    ' ' -> 0x00
                    in 'A'..'Z' -> 0xBB + (c - 'A')
                    in 'a'..'z' -> 0xD5 + (c - 'a')
                    in '0'..'9' -> 0xA1 + (c - '0')
                    '!' -> 0xAB
                    '?' -> 0xAC
                    '.' -> 0xAD
                    '-' -> 0xAE
                    '\'' -> 0xB4
                    '♂' -> 0xB5
                    '♀' -> 0xB6
                    ',' -> 0xB8
                    '/' -> 0xBA
                    'é', 'É' -> 0x1B
                    'á', 'Á' -> 0xBB
                    'í', 'Í' -> 0xBB + ('I' - 'A')
                    'ó', 'Ó' -> 0xBB + ('O' - 'A')
                    'ú', 'Ú' -> 0xBB + ('U' - 'A')
                    'ñ', 'Ñ' -> 0xBB + ('N' - 'A')
                    else -> 0x00
                }
                out[i] = b.toByte()
            }
            if (len < maxLen) {
                out[len] = 0xFF.toByte()
            }
            return out
        }
    }

    // -----------------------------------------------------------------------------------------
    // 3. DETECCIÓN DE GENERACIÓN Y METADATOS DE CAJA / ENTRENADOR
    // -----------------------------------------------------------------------------------------

    enum class SaveGeneration(
        val generationNumber: Int,
        val maxBoxes: Int,
        val slotsPerBox: Int,
        val maxNationalDex: Int,
        val isNds: Boolean,
        val displayName: String,
        val maxMoveId: Int = 0,
        val maxAbilityId: Int = 0,
        val maxItemId: Int = 0,
        val maxBallId: Int = 4
    ) {
        GEN1(1, 12, 20, 151, false, "Gen 1 (RB/Y)", maxMoveId = 165, maxAbilityId = 0, maxItemId = 0, maxBallId = 4),
        GEN2(2, 14, 20, 251, false, "Gen 2 (G/S/C)", maxMoveId = 251, maxAbilityId = 0, maxItemId = 255, maxBallId = 4),
        GEN3(3, 14, 30, 386, false, "Gen 3 (R/S/E/FR/LG)", maxMoveId = 354, maxAbilityId = 77, maxItemId = 376, maxBallId = 12),
        GEN4_DP(4, 18, 30, 493, true, "Gen 4 (D/P)", maxMoveId = 467, maxAbilityId = 123, maxItemId = 464, maxBallId = 16),
        GEN4_PT(4, 18, 30, 493, true, "Gen 4 (Platino)", maxMoveId = 467, maxAbilityId = 123, maxItemId = 467, maxBallId = 16),
        GEN4_HGSS(4, 18, 30, 493, true, "Gen 4 (HG/SS)", maxMoveId = 467, maxAbilityId = 123, maxItemId = 536, maxBallId = 24),
        GEN5_BW(5, 24, 30, 649, true, "Gen 5 (B/N)", maxMoveId = 559, maxAbilityId = 164, maxItemId = 626, maxBallId = 25),
        GEN5_B2W2(5, 24, 30, 649, true, "Gen 5 (B2/N2)", maxMoveId = 559, maxAbilityId = 164, maxItemId = 638, maxBallId = 25),
        GEN6_XY(6, 31, 30, 721, true, "Gen 6 (X/Y)", maxMoveId = 617, maxAbilityId = 188, maxItemId = 717, maxBallId = 25),
        GEN6_ORAS(6, 31, 30, 721, true, "Gen 6 (OR/AS)", maxMoveId = 621, maxAbilityId = 191, maxItemId = 775, maxBallId = 25),
        GEN7_SM(7, 32, 30, 802, true, "Gen 7 (S/M)", maxMoveId = 719, maxAbilityId = 232, maxItemId = 920, maxBallId = 26),
        GEN7_USUM(7, 32, 30, 807, true, "Gen 7 (US/UM)", maxMoveId = 728, maxAbilityId = 233, maxItemId = 959, maxBallId = 26),
        UNKNOWN(0, 14, 30, 0, false, "Desconocida", maxMoveId = 0, maxAbilityId = 0, maxItemId = 0, maxBallId = 0)
    }

    private val ALOLAN_BASE_SPECIES = setOf(
        19, 20, 26, 27, 28, 37, 38, 50, 51, 52, 53, 74, 75, 76, 88, 89, 103, 105
    )

    /**
     * Normalizes species formId so a Pokémon transferred into an earlier generation or sub-version
     * never carries an unsupported form that could freeze/crash box rendering.
     */
    fun sanitizeFormForGeneration(species: Int, formId: Int, targetGen: SaveGeneration): Int {
        if (formId <= 0) return 0
        if (targetGen.generationNumber <= 3) {
            return if (targetGen == SaveGeneration.GEN2 && species == 201) formId.coerceIn(0, 25) else 0
        }
        return when (targetGen) {
            SaveGeneration.GEN4_DP -> {
                when (species) {
                    172, 479, 487, 492 -> 0
                    201 -> formId.coerceIn(0, 27)
                    351 -> formId.coerceIn(0, 3)
                    386 -> formId.coerceIn(0, 3)
                    412, 413 -> formId.coerceIn(0, 2)
                    422, 423 -> formId.coerceIn(0, 1)
                    493 -> formId.coerceIn(0, 16)
                    else -> 0
                }
            }
            SaveGeneration.GEN4_PT -> {
                when (species) {
                    172 -> 0
                    201 -> formId.coerceIn(0, 27)
                    351, 386 -> formId.coerceIn(0, 3)
                    412, 413 -> formId.coerceIn(0, 2)
                    422, 423, 487, 492 -> formId.coerceIn(0, 1)
                    479 -> formId.coerceIn(0, 5)
                    493 -> formId.coerceIn(0, 16)
                    else -> 0
                }
            }
            SaveGeneration.GEN4_HGSS -> {
                when (species) {
                    172 -> formId.coerceIn(0, 1)
                    201 -> formId.coerceIn(0, 27)
                    351, 386 -> formId.coerceIn(0, 3)
                    412, 413 -> formId.coerceIn(0, 2)
                    422, 423, 487, 492 -> formId.coerceIn(0, 1)
                    479 -> formId.coerceIn(0, 5)
                    493 -> formId.coerceIn(0, 16)
                    else -> 0
                }
            }
            SaveGeneration.GEN5_BW -> {
                when (species) {
                    172, 641, 642, 645, 646, 647 -> 0
                    201 -> formId.coerceIn(0, 27)
                    351, 386 -> formId.coerceIn(0, 3)
                    412, 413 -> formId.coerceIn(0, 2)
                    422, 423, 487, 492, 550, 555, 648 -> formId.coerceIn(0, 1)
                    479 -> formId.coerceIn(0, 5)
                    493 -> formId.coerceIn(0, 16)
                    585, 586 -> formId.coerceIn(0, 3)
                    649 -> formId.coerceIn(0, 4)
                    else -> 0
                }
            }
            SaveGeneration.GEN5_B2W2 -> {
                when (species) {
                    172 -> 0
                    201 -> formId.coerceIn(0, 27)
                    351, 386 -> formId.coerceIn(0, 3)
                    412, 413, 646 -> formId.coerceIn(0, 2)
                    422, 423, 487, 492, 550, 555, 641, 642, 645, 647, 648 -> formId.coerceIn(0, 1)
                    479 -> formId.coerceIn(0, 5)
                    493 -> formId.coerceIn(0, 16)
                    585, 586 -> formId.coerceIn(0, 3)
                    649 -> formId.coerceIn(0, 4)
                    else -> 0
                }
            }
            SaveGeneration.GEN6_XY -> {
                if (species in ALOLAN_BASE_SPECIES) return 0
                when (species) {
                    25, 172, 720 -> 0
                    666 -> formId.coerceIn(0, 19)
                    676 -> formId.coerceIn(0, 9)
                    678, 681 -> formId.coerceIn(0, 1)
                    710, 711 -> formId.coerceIn(0, 3)
                    493 -> formId.coerceIn(0, 17)
                    646 -> formId.coerceIn(0, 2)
                    641, 642, 645, 647, 648, 487, 492, 550, 555, 422, 423 -> formId.coerceIn(0, 1)
                    479 -> formId.coerceIn(0, 5)
                    351, 386, 585, 586 -> formId.coerceIn(0, 3)
                    412, 413 -> formId.coerceIn(0, 2)
                    201 -> formId.coerceIn(0, 27)
                    649 -> formId.coerceIn(0, 4)
                    else -> if (formId in 1..1) formId else 0
                }
            }
            SaveGeneration.GEN6_ORAS -> {
                if (species in ALOLAN_BASE_SPECIES) return 0
                when (species) {
                    25 -> formId.coerceIn(0, 6)
                    720 -> formId.coerceIn(0, 1)
                    172 -> 0
                    666 -> formId.coerceIn(0, 19)
                    676 -> formId.coerceIn(0, 9)
                    678, 681 -> formId.coerceIn(0, 1)
                    710, 711 -> formId.coerceIn(0, 3)
                    493 -> formId.coerceIn(0, 17)
                    646 -> formId.coerceIn(0, 2)
                    641, 642, 645, 647, 648, 487, 492, 550, 555, 422, 423 -> formId.coerceIn(0, 1)
                    479 -> formId.coerceIn(0, 5)
                    351, 386, 585, 586 -> formId.coerceIn(0, 3)
                    412, 413 -> formId.coerceIn(0, 2)
                    201 -> formId.coerceIn(0, 27)
                    649 -> formId.coerceIn(0, 4)
                    else -> if (formId in 1..1) formId else 0
                }
            }
            SaveGeneration.GEN7_SM -> {
                when (species) {
                    25 -> if (formId in 1..6) formId else 0 // Cap Pikachu 1..6 only (no Partner Cap 7 or Cosplay)
                    744, 800 -> 0 // Own Tempo Rockruff & fused Necrozma are USUM-only
                    745 -> if (formId >= 2) 0 else formId // Dusk Lycanroc is USUM-only
                    105 -> if (formId >= 2) 0 else formId // Totem Marowak is USUM-only
                    738, 743, 752, 777, 784 -> 0 // USUM-only Totem forms
                    else -> formId.coerceIn(0, 27)
                }
            }
            SaveGeneration.GEN7_USUM -> {
                when (species) {
                    25 -> formId.coerceIn(0, 7)
                    744 -> formId.coerceIn(0, 1)
                    745 -> formId.coerceIn(0, 2)
                    800 -> formId.coerceIn(0, 3)
                    else -> formId.coerceIn(0, 27)
                }
            }
            else -> 0
        }
    }

    /**
     * Ensures abilityId is never 0 (in Gen 3+) and never exceeds the target sub-version's maxAbilityId.
     */
    fun sanitizeAbilityForGeneration(abilityId: Int, targetGen: SaveGeneration): Int {
        if (targetGen.maxAbilityId <= 0) return 0
        return if (abilityId in 1..targetGen.maxAbilityId) abilityId else 1
    }

    private val MAINLINE_GB_EXACT_TITLES = setOf(
        "POKEMON RED",
        "POKEMON BLUE",
        "POKEMON GREEN",
        "POKEMON YELLOW",
        "POKEMON_GLD",
        "POKEMON_SLV",
        "PM_CRYSTAL",
        "POKEMON GOLD",
        "POKEMON SILV",
        "POKEMON CRYS"
    )
    private val MAINLINE_GBA_CODE_PREFIXES = setOf("AXV", "AXP", "BPE", "BPR", "BPG")
    private val MAINLINE_NDS_CODE_PREFIXES = setOf("ADA", "APA", "CPU", "IPK", "IPG", "IRB", "IRA", "IRE", "IRD")

    /**
     * Authoritative ROM-header detection for mainline PK-Vault compatible games.
     * Completely immune to renamed files, region tags, or spin-offs (Pinball, TCG, Mystery Dungeon, Ranger).
     * For 3DS, use Pk3dsIconExtractor.readProgramIdFromUriOrFile + Pk3dsSaveEngine.POKEMON_TITLE_IDS.
     */
    fun isMainlinePokemonRomHeader(console: ConsoleType, headerBytes: ByteArray): Boolean {
        return when (console) {
            ConsoleType.GB -> {
                if (headerBytes.size < 0x144) return false
                val sb = StringBuilder(15)
                for (i in 0x134..0x142) {
                    val b = headerBytes[i].toInt() and 0xFF
                    if (b == 0 || b < 0x20) break
                    if (b in 0x20..0x7E) sb.append(b.toChar())
                }
                val title = sb.toString().trim().uppercase()
                if (title.isEmpty()) return false
                if (title.contains("PINBALL") || title.contains("CARD") || title.contains("TCG") || title.contains("PUZZLE")) {
                    return false
                }
                title in MAINLINE_GB_EXACT_TITLES ||
                    title.startsWith("POKEMON_GLD") ||
                    title.startsWith("POKEMON_SLV") ||
                    title.startsWith("PM_CRYSTAL") ||
                    title.startsWith("POKEMON RED") ||
                    title.startsWith("POKEMON BLUE") ||
                    title.startsWith("POKEMON GREEN") ||
                    title.startsWith("POKEMON YELLOW")
            }
            ConsoleType.GBA -> {
                if (headerBytes.size < 0xB3) return false
                if ((headerBytes[0xB2].toInt() and 0xFF) != 0x96) return false
                val codePrefix = String(headerBytes, 0xAC, 3, Charsets.US_ASCII).uppercase()
                codePrefix in MAINLINE_GBA_CODE_PREFIXES
            }
            ConsoleType.NDS -> {
                if (headerBytes.size < 0x10) return false
                val codePrefix = String(headerBytes, 0x0C, 3, Charsets.US_ASCII).uppercase()
                codePrefix in MAINLINE_NDS_CODE_PREFIXES
            }
            ConsoleType.N3DS -> false
            else -> false
        }
    }

    internal fun detectGenerationFromBytes(bytes: ByteArray): SaveGeneration {
        return when (bytes.size) {
            32768, 32768 + 44, 32768 + 48, 65536 -> {
                when {
                    isGen2Save(bytes) -> SaveGeneration.GEN2
                    isGen1Save(bytes) -> SaveGeneration.GEN1
                    else -> SaveGeneration.UNKNOWN
                }
            }
            in 131072..(131072 + 64) -> {
                if (isGen3Save(bytes)) SaveGeneration.GEN3 else SaveGeneration.UNKNOWN
            }
            Pk3dsSaveEngine.SIZE_XY,
            Pk3dsSaveEngine.SIZE_ORAS,
            Pk3dsSaveEngine.SIZE_SM,
            Pk3dsSaveEngine.SIZE_USUM -> Pk3dsSaveEngine.detect3dsGeneration(bytes)
            else -> {
                if (bytes.size >= 524288) {
                    PkNdsSaveEngine.detectNdsGeneration(bytes)
                } else {
                    SaveGeneration.UNKNOWN
                }
            }
        }
    }

    fun detectGeneration(saveFile: File): SaveGeneration {
        if (!saveFile.exists()) return SaveGeneration.UNKNOWN
        val len = saveFile.length()
        return when (len) {
            Pk3dsSaveEngine.SIZE_XY.toLong(),
            Pk3dsSaveEngine.SIZE_ORAS.toLong(),
            Pk3dsSaveEngine.SIZE_SM.toLong(),
            Pk3dsSaveEngine.SIZE_USUM.toLong() -> {
                val bytes = ByteArray(len.toInt())
                saveFile.inputStream().use { it.read(bytes) }
                Pk3dsSaveEngine.detect3dsGeneration(bytes, saveFile)
            }
            32768L, 32768L + 44L, 32768L + 48L, 65536L,
            in 131072L..(131072L + 64L),
            524288L -> {
                val bytes = ByteArray(len.toInt())
                saveFile.inputStream().use { it.read(bytes) }
                detectGenerationFromBytes(bytes)
            }
            else -> {
                if (len > 524288L) {
                    val bytes = ByteArray(524288)
                    saveFile.inputStream().use { it.read(bytes) }
                    PkNdsSaveEngine.detectNdsGeneration(bytes)
                } else {
                    SaveGeneration.UNKNOWN
                }
            }
        }
    }

    private fun isGen1Save(bytes: ByteArray): Boolean {
        if (bytes.size < 0x3595) return false
        val nameFirst = bytes[0x2598].toInt() and 0xFF
        if (nameFirst == 0x00 || nameFirst == 0xFF) return false

        // International Gen 1 (EN/ES/FR/DE/IT)
        var sum = 0
        for (i in 0x2598..0x3522) {
            sum = (sum + (bytes[i].toInt() and 0xFF)) and 0xFF
        }
        val expected = sum.inv() and 0xFF
        if (expected == (bytes[0x3523].toInt() and 0xFF) &&
            (bytes[0x2F2C].toInt() and 0xFF) in 0..6 &&
            (bytes[0x30C0].toInt() and 0xFF) in 0..20
        ) {
            return true
        }

        // Japanese Gen 1
        var sumJp = 0
        for (i in 0x2598..0x3593) {
            sumJp = (sumJp + (bytes[i].toInt() and 0xFF)) and 0xFF
        }
        val expectedJp = sumJp.inv() and 0xFF
        return expectedJp == (bytes[0x3594].toInt() and 0xFF) &&
            (bytes[0x2ED5].toInt() and 0xFF) in 0..6
    }

    private fun isGen2Save(bytes: ByteArray): Boolean {
        if (bytes.size < 0x2D6B) return false
        var sum = 0
        for (i in 0x2009..0x2D68) {
            sum = (sum + (bytes[i].toInt() and 0xFF)) and 0xFFFF
        }
        val storedChk = (bytes[0x2D69].toInt() and 0xFF) or ((bytes[0x2D6A].toInt() and 0xFF) shl 8)
        if (sum == storedChk && sum != 0) return true
        if (bytes.size >= 0x7E6F) {
            val storedChk2 = (bytes[0x7E6D].toInt() and 0xFF) or ((bytes[0x7E6E].toInt() and 0xFF) shl 8)
            if (sum == storedChk2 && sum != 0) return true
        }

        var sumCrystal = 0
        for (i in 0x2009..0x2B82) {
            sumCrystal = (sumCrystal + (bytes[i].toInt() and 0xFF)) and 0xFFFF
        }
        val storedCrystalChk = (bytes[0x2D0D].toInt() and 0xFF) or ((bytes[0x2D0E].toInt() and 0xFF) shl 8)
        if (sumCrystal == storedCrystalChk && sumCrystal != 0) return true
        val storedCrystalChk2 = (bytes[0x1F0D].toInt() and 0xFF) or ((bytes[0x1F0E].toInt() and 0xFF) shl 8)
        if (sumCrystal == storedCrystalChk2 && sumCrystal != 0) return true

        // Japanese G/S checksum (0x2009..0x2C8B -> 0x2D0D)
        var sumJpGs = 0
        for (i in 0x2009..0x2C8B) {
            sumJpGs = (sumJpGs + (bytes[i].toInt() and 0xFF)) and 0xFFFF
        }
        if (sumJpGs == storedCrystalChk && sumJpGs != 0) return true

        return false
    }

    private fun isGen3Save(bytes: ByteArray): Boolean {
        return getBlockSaveIndex(bytes, 0) >= 0L || getBlockSaveIndex(bytes, 14 * 4096) >= 0L
    }

    /**
     * Obtiene el índice de la caja actualmente activa en la partida guardada (0-based).
     */
    fun getActiveBoxIndex(saveBytes: ByteArray, gen: SaveGeneration): Int {
        return when (gen) {
            SaveGeneration.GEN1 -> {
                if (saveBytes.size > 0x284C) {
                    (saveBytes[0x284C].toInt() and 0x7F).coerceIn(0, 11)
                } else 0
            }
            SaveGeneration.GEN2 -> {
                val curBoxOff = if (isCrystalSave(saveBytes)) 0x2700 else 0x2724
                if (saveBytes.size > curBoxOff) {
                    (saveBytes[curBoxOff].toInt() and 0xFF).coerceIn(0, 13)
                } else 0
            }
            SaveGeneration.GEN3 -> {
                val pcBuffer = extractGen3PcBuffer(saveBytes)
                (pcBuffer[0].toInt() and 0xFF).coerceIn(0, 13)
            }
            SaveGeneration.GEN4_DP,
            SaveGeneration.GEN4_PT,
            SaveGeneration.GEN4_HGSS,
            SaveGeneration.GEN5_BW,
            SaveGeneration.GEN5_B2W2 -> PkNdsSaveEngine.getActiveBoxIndex(saveBytes, gen)
            SaveGeneration.GEN6_XY,
            SaveGeneration.GEN6_ORAS,
            SaveGeneration.GEN7_SM,
            SaveGeneration.GEN7_USUM -> Pk3dsSaveEngine.getActiveBoxIndex(saveBytes, gen)
            else -> 0
        }
    }

    /**
     * Devuelve el nombre personalizado de la caja en el juego (ej. "KANTO" o "NACIONAL" en Rojo Fuego).
     */
    fun getBoxName(saveBytes: ByteArray, gen: SaveGeneration, boxIndex: Int): String {
        return when (gen) {
            SaveGeneration.GEN3 -> {
                val pcBuffer = extractGen3PcBuffer(saveBytes)
                val nameOffset = 0x8344 + (boxIndex.coerceIn(0, 13) * 9)
                if (nameOffset + 9 <= pcBuffer.size) {
                    RetroCharset.decodeGen3String(pcBuffer, nameOffset, 9)
                } else ""
            }
            SaveGeneration.GEN4_DP,
            SaveGeneration.GEN4_PT,
            SaveGeneration.GEN4_HGSS,
            SaveGeneration.GEN5_BW,
            SaveGeneration.GEN5_B2W2 -> PkNdsSaveEngine.getBoxName(saveBytes, gen, boxIndex)
            SaveGeneration.GEN6_XY,
            SaveGeneration.GEN6_ORAS,
            SaveGeneration.GEN7_SM,
            SaveGeneration.GEN7_USUM -> Pk3dsSaveEngine.getBoxName(saveBytes, gen, boxIndex)
            else -> ""
        }
    }

    /**
     * Obtiene el nombre del entrenador de Pokémon Rojo/Azul/Amarillo:
     * 1. Lee sPlayerName en 0x2598 (11 bytes).
     * 2. Si estuviera vacío o con un código de control, busca en los nombres de OT del equipo activo (0x303C).
     */
    fun getGen1PlayerName(saveBytes: ByteArray): String {
        if (saveBytes.size >= 0x25A3) {
            val primary = RetroCharset.decodeGen12String(saveBytes, 0x2598, 11)
            if (!isGenericPlaceholderTrainerName(primary)) {
                return primary
            }
        }
        // Respaldo: leer OT del primer Pokémon del equipo en 0x2F2C (6 OT names en 0x2F2C + 272 = 0x303C)
        if (saveBytes.size >= 0x307E) {
            val partyCount = (saveBytes[0x2F2C].toInt() and 0xFF).coerceIn(0, 6)
            for (i in 0 until partyCount) {
                val partyOt = RetroCharset.decodeGen12String(saveBytes, 0x303C + (i * 11), 11)
                if (!isGenericPlaceholderTrainerName(partyOt)) {
                    return partyOt
                }
            }
        }
        return "ASH"
    }

    fun getGen1PlayerId(saveBytes: ByteArray): Int {
        if (saveBytes.size < 0x2607) return 12345
        val id = ((saveBytes[0x2605].toInt() and 0xFF) shl 8) or (saveBytes[0x2606].toInt() and 0xFF)
        if (id != 0) return id
        // Respaldo: leer OT ID del primer Pokémon del equipo en 0x2F2C + 8 + 12 = 0x2F40
        if (saveBytes.size >= 0x2F42 && (saveBytes[0x2F2C].toInt() and 0xFF) in 1..6) {
            val partyId = ((saveBytes[0x2F40].toInt() and 0xFF) shl 8) or (saveBytes[0x2F41].toInt() and 0xFF)
            if (partyId != 0) return partyId
        }
        return 12345
    }

    fun getGen2PlayerName(saveBytes: ByteArray): String {
        if (saveBytes.size >= 0x2016) {
            val primary = RetroCharset.decodeGen12String(saveBytes, 0x200B, 11)
            if (!isGenericPlaceholderTrainerName(primary)) {
                return primary
            }
        }
        return "GOLD"
    }

    fun getGen2PlayerId(saveBytes: ByteArray): Int {
        if (saveBytes.size >= 0x200B) {
            val id = ((saveBytes[0x2009].toInt() and 0xFF) shl 8) or (saveBytes[0x200A].toInt() and 0xFF)
            if (id != 0) return id
        }
        return 12345
    }

    fun getGen3PlayerName(saveBytes: ByteArray): String {
        val blockOffset = getActiveGen3BlockStart(saveBytes)
        for (sec in 0..13) {
            val off = blockOffset + (sec * 4096)
            if (off + 4096 <= saveBytes.size && readLE16(saveBytes, off + 0x0FF4) == 0) {
                return RetroCharset.decodeGen3String(saveBytes, off, 7).ifBlank { "RED" }
            }
        }
        return "RED"
    }

    fun getGen3PlayerId(saveBytes: ByteArray): Int {
        val blockOffset = getActiveGen3BlockStart(saveBytes)
        for (sec in 0..13) {
            val off = blockOffset + (sec * 4096)
            if (off + 4096 <= saveBytes.size && readLE16(saveBytes, off + 0x0FF4) == 0) {
                return readLE16(saveBytes, off + 0x000A)
            }
        }
        return 12345
    }

    fun getGen3PlayerSid(saveBytes: ByteArray): Int {
        val blockOffset = getActiveGen3BlockStart(saveBytes)
        for (sec in 0..13) {
            val off = blockOffset + (sec * 4096)
            if (off + 4096 <= saveBytes.size && readLE16(saveBytes, off + 0x0FF4) == 0) {
                return readLE16(saveBytes, off + 0x000C)
            }
        }
        return 0
    }

    fun getGen3PlayerGender(saveBytes: ByteArray): Int {
        val blockOffset = getActiveGen3BlockStart(saveBytes)
        for (sec in 0..13) {
            val off = blockOffset + (sec * 4096)
            if (off + 4096 <= saveBytes.size && readLE16(saveBytes, off + 0x0FF4) == 0) {
                return saveBytes[off + 0x0008].toInt() and 0x01
            }
        }
        return 0
    }

    /**
     * Comprueba si la Pokédex Nacional está desbloqueada en una partida de Gen 3 (GBA).
     * Revisa las banderas mágicas en la Sección 0 (Trainer Info):
     * - Rubí/Zafiro/Esmeralda: 0x0019 == 0xDA y 0x001A == 0x01
     * - Rojo Fuego/Verde Hoja: 0x001B == 0xB9
     */
    fun hasGen3NationalDexUnlocked(saveBytes: ByteArray): Boolean {
        if (saveBytes.size < 114688) return true
        val blockOffset = getActiveGen3BlockStart(saveBytes)
        for (sec in 0..13) {
            val off = blockOffset + (sec * 4096)
            if (off + 4096 <= saveBytes.size && readLE16(saveBytes, off + 0x0FF4) == 0) {
                val b19 = saveBytes[off + 0x0019].toInt() and 0xFF
                val b1A = saveBytes[off + 0x001A].toInt() and 0xFF
                val b1B = saveBytes[off + 0x001B].toInt() and 0xFF
                if ((b19 == 0xDA && b1A == 0x01) || b1B == 0xB9) {
                    return true
                }
                return false
            }
        }
        return true
    }

    // -----------------------------------------------------------------------------------------
    // 4. MOTOR GEN 1 (Rojo, Azul, Amarillo)
    // -----------------------------------------------------------------------------------------

    private const val GEN1_ACTIVE_BOX_OFFSET = 0x30C0
    private const val GEN1_BOX_SIZE = 1122

    fun readGen1Box(saveBytes: ByteArray, boxIndex: Int): List<UniversalMonster?> {
        val result = MutableList<UniversalMonster?>(30) { null }
        val idx = boxIndex.coerceIn(0, 11)
        val activeBox = getActiveBoxIndex(saveBytes, SaveGeneration.GEN1)
        val hasChangedBoxes = if (saveBytes.size > 0x284C) (saveBytes[0x284C].toInt() and 0x80) != 0 else false

        val boxOffset = if (idx == activeBox) {
            GEN1_ACTIVE_BOX_OFFSET
        } else {
            val bankOff = getGen1BankBoxOffset(idx)
            if (!hasChangedBoxes && !isValidGen1BoxHeader(saveBytes, bankOff)) {
                return result
            }
            bankOff
        }

        if (boxOffset + GEN1_BOX_SIZE > saveBytes.size) return result

        val count = saveBytes[boxOffset].toInt() and 0xFF
        if (count == 0 || count > 20) return result
        val validCount = minOf(count, 20)

        val monStructsOffset = boxOffset + 22
        val otNamesOffset = monStructsOffset + (20 * 33)
        val nicknamesOffset = otNamesOffset + (20 * 11)

        val fallbackOtName = getGen1PlayerName(saveBytes)
        val fallbackOtId = getGen1PlayerId(saveBytes)

        for (i in 0 until validCount) {
            val structOff = monStructsOffset + (i * 33)
            val otOff = otNamesOffset + (i * 11)
            val nickOff = nicknamesOffset + (i * 11)

            var internalId = saveBytes[structOff].toInt() and 0xFF
            if (internalId == 0 || internalId >= GEN1_INTERNAL_TO_NATIONAL.size) {
                internalId = saveBytes[boxOffset + 1 + i].toInt() and 0xFF
            }
            val nationalDex = if (internalId in 1 until GEN1_INTERNAL_TO_NATIONAL.size) {
                GEN1_INTERNAL_TO_NATIONAL[internalId]
            } else 0
            if (nationalDex == 0) continue

            val level = (saveBytes[structOff + 3].toInt() and 0xFF).let { if (it in 1..100) it else 5 }
            val m1 = saveBytes[structOff + 8].toInt() and 0xFF
            val m2 = saveBytes[structOff + 9].toInt() and 0xFF
            val m3 = saveBytes[structOff + 10].toInt() and 0xFF
            val m4 = saveBytes[structOff + 11].toInt() and 0xFF

            val rawOtId = ((saveBytes[structOff + 12].toInt() and 0xFF) shl 8) or (saveBytes[structOff + 13].toInt() and 0xFF)
            val otId = if (rawOtId != 0) rawOtId else fallbackOtId

            val exp = ((saveBytes[structOff + 14].toInt() and 0xFF) shl 16) or
                    ((saveBytes[structOff + 15].toInt() and 0xFF) shl 8) or
                    (saveBytes[structOff + 16].toInt() and 0xFF)

            val dvByte1 = saveBytes[structOff + 27].toInt() and 0xFF
            val dvByte2 = saveBytes[structOff + 28].toInt() and 0xFF
            val dvAtk = (dvByte1 ushr 4) and 0x0F
            val dvDef = dvByte1 and 0x0F
            val dvSpd = (dvByte2 ushr 4) and 0x0F
            val dvSpc = dvByte2 and 0x0F
            val dvHp = (((dvAtk and 1) shl 3) or ((dvDef and 1) shl 2) or ((dvSpd and 1) shl 1) or (dvSpc and 1))

            val ivHp = minOf(31, dvHp * 2 + 1)
            val ivAtk = minOf(31, dvAtk * 2 + 1)
            val ivDef = minOf(31, dvDef * 2 + 1)
            val ivSpd = minOf(31, dvSpd * 2 + 1)
            val ivSpa = minOf(31, dvSpc * 2 + 1)
            val ivSpdDef = minOf(31, dvSpc * 2 + 1)

            val isShiny = (dvDef == 10 && dvSpd == 10 && dvSpc == 10 && ((dvAtk and 2) == 2))

            val decodedOt = RetroCharset.decodeGen12String(saveBytes, otOff, 11, fallbackOtName)
            // Si la criatura tenía escrito "TRAINER" por una transferencia previa con el bug antiguo,
            // restaurar automáticamente el nombre real del entrenador del cartucho de Pokémon Amarillo.
            val otName = if (!isGenericPlaceholderTrainerName(decodedOt)) decodedOt else fallbackOtName

            val decodedNick = RetroCharset.decodeGen12String(saveBytes, nickOff, 11, "")
            val nickname = if (decodedNick.isNotBlank() && decodedNick != "?") {
                decodedNick
            } else {
                getSpeciesName(nationalDex).uppercase()
            }

            result[i] = UniversalMonster(
                nationalDex = nationalDex,
                nickname = nickname,
                level = level,
                exp = if (exp > 0) exp else getExpForLevel(nationalDex, level),
                move1 = m1,
                move2 = m2,
                move3 = m3,
                move4 = m4,
                ivHp = ivHp,
                ivAtk = ivAtk,
                ivDef = ivDef,
                ivSpd = ivSpd,
                ivSpa = ivSpa,
                ivSpdDef = ivSpdDef,
                isShiny = isShiny,
                otName = otName,
                otId = otId,
                sourceGen = 1
            )
        }
        return result
    }

    private fun isValidGen1BoxHeader(saveBytes: ByteArray, boxOffset: Int): Boolean {
        if (boxOffset + GEN1_BOX_SIZE > saveBytes.size) return false
        val count = saveBytes[boxOffset].toInt() and 0xFF
        if (count > 20) return false
        val terminator = saveBytes[boxOffset + 1 + count].toInt() and 0xFF
        return terminator == 0xFF
    }

    fun writeGen1Box(saveBytes: ByteArray, boxIndex: Int, monsters: List<UniversalMonster?>) {
        val idx = boxIndex.coerceIn(0, 11)
        val activeBox = getActiveBoxIndex(saveBytes, SaveGeneration.GEN1)
        val bankBoxOffset = getGen1BankBoxOffset(idx)

        if (idx == activeBox) {
            writeGen1BoxAtOffset(saveBytes, GEN1_ACTIVE_BOX_OFFSET, monsters)
            if (bankBoxOffset + GEN1_BOX_SIZE <= saveBytes.size) {
                System.arraycopy(saveBytes, GEN1_ACTIVE_BOX_OFFSET, saveBytes, bankBoxOffset, GEN1_BOX_SIZE)
            }
        } else {
            ensureGen1BanksInitialized(saveBytes, activeBox)
            writeGen1BoxAtOffset(saveBytes, bankBoxOffset, monsters)
        }

        recalculateGen1Checksums(saveBytes)
    }

    private fun ensureGen1BanksInitialized(saveBytes: ByteArray, activeBox: Int) {
        if (saveBytes.size < 0x8000) return
        val hasChangedBoxes = (saveBytes[0x284C].toInt() and 0x80) != 0
        if (!hasChangedBoxes) {
            for (b in 0..11) {
                val off = getGen1BankBoxOffset(b)
                if (b == activeBox) {
                    System.arraycopy(saveBytes, GEN1_ACTIVE_BOX_OFFSET, saveBytes, off, GEN1_BOX_SIZE)
                } else if (!isValidGen1BoxHeader(saveBytes, off)) {
                    writeGen1BoxAtOffset(saveBytes, off, emptyList())
                }
            }
            saveBytes[0x284C] = (activeBox or 0x80).toByte()
        }
    }

    private fun writeGen1BoxAtOffset(saveBytes: ByteArray, boxOffset: Int, monsters: List<UniversalMonster?>) {
        if (boxOffset + GEN1_BOX_SIZE > saveBytes.size) return
        val validMons = monsters.filterNotNull().take(20)
        val count = validMons.size

        saveBytes[boxOffset] = count.toByte()

        for (i in 0 until 21) {
            saveBytes[boxOffset + 1 + i] = 0xFF.toByte()
        }
        for (i in 0 until count) {
            val natDex = validMons[i].nationalDex
            val intId = if (natDex in 1..151) NATIONAL_TO_GEN1_INTERNAL[natDex] else 0
            saveBytes[boxOffset + 1 + i] = intId.toByte()
        }
        saveBytes[boxOffset + 1 + count] = 0xFF.toByte()

        val monStructsOffset = boxOffset + 22
        val otNamesOffset = monStructsOffset + (20 * 33)
        val nicknamesOffset = otNamesOffset + (20 * 11)

        for (i in 0 until (20 * 33)) saveBytes[monStructsOffset + i] = 0
        for (i in 0 until (20 * 11)) saveBytes[otNamesOffset + i] = 0x50.toByte()
        for (i in 0 until (20 * 11)) saveBytes[nicknamesOffset + i] = 0x50.toByte()

        val fallbackOtName = getGen1PlayerName(saveBytes)
        val fallbackOtId = getGen1PlayerId(saveBytes)

        for (i in 0 until count) {
            val mon = validMons[i]
            val structOff = monStructsOffset + (i * 33)
            val otOff = otNamesOffset + (i * 11)
            val nickOff = nicknamesOffset + (i * 11)

            val natDex = mon.nationalDex.coerceIn(1, 151)
            val intId = NATIONAL_TO_GEN1_INTERNAL[natDex]
            saveBytes[structOff] = intId.toByte()

            val lvl = mon.level.coerceIn(1, 100)
            val approxHp = ((lvl * 2) + 20).coerceIn(15, 250)
            saveBytes[structOff + 1] = ((approxHp ushr 8) and 0xFF).toByte()
            saveBytes[structOff + 2] = (approxHp and 0xFF).toByte()
            saveBytes[structOff + 3] = lvl.toByte()
            saveBytes[structOff + 4] = 0

            saveBytes[structOff + 5] = 0
            saveBytes[structOff + 6] = 0
            saveBytes[structOff + 7] = 45.toByte()

            val m1 = sanitizeMoveGen1(mon.move1).let { if (it == 0) 33 else it }
            val m2 = sanitizeMoveGen1(mon.move2)
            val m3 = sanitizeMoveGen1(mon.move3)
            val m4 = sanitizeMoveGen1(mon.move4)
            saveBytes[structOff + 8] = m1.toByte()
            saveBytes[structOff + 9] = m2.toByte()
            saveBytes[structOff + 10] = m3.toByte()
            saveBytes[structOff + 11] = m4.toByte()

            val otId = if (mon.otId != 0) mon.otId else fallbackOtId
            saveBytes[structOff + 12] = ((otId ushr 8) and 0xFF).toByte()
            saveBytes[structOff + 13] = (otId and 0xFF).toByte()

            val exp = if (mon.exp > 0 && estimateLevelFromExp(natDex, mon.exp) == lvl) {
                mon.exp
            } else {
                getExpForLevel(natDex, lvl)
            }
            saveBytes[structOff + 14] = ((exp ushr 16) and 0xFF).toByte()
            saveBytes[structOff + 15] = ((exp ushr 8) and 0xFF).toByte()
            saveBytes[structOff + 16] = (exp and 0xFF).toByte()

            val dvAtk = if (mon.isShiny) 10 else (mon.ivAtk / 2) and 0x0F
            val dvDef = if (mon.isShiny) 10 else (mon.ivDef / 2) and 0x0F
            val dvSpd = if (mon.isShiny) 10 else (mon.ivSpd / 2) and 0x0F
            val dvSpc = if (mon.isShiny) 10 else (mon.ivSpa / 2) and 0x0F
            saveBytes[structOff + 27] = (((dvAtk and 0x0F) shl 4) or (dvDef and 0x0F)).toByte()
            saveBytes[structOff + 28] = (((dvSpd and 0x0F) shl 4) or (dvSpc and 0x0F)).toByte()

            saveBytes[structOff + 29] = 35
            saveBytes[structOff + 30] = if (m2 != 0) 30 else 0
            saveBytes[structOff + 31] = if (m3 != 0) 30 else 0
            saveBytes[structOff + 32] = if (m4 != 0) 30 else 0

            val otStr = if (!isGenericPlaceholderTrainerName(mon.otName)) mon.otName else fallbackOtName
            val otEncoded = RetroCharset.encodeGen12String(otStr, 11)
            System.arraycopy(otEncoded, 0, saveBytes, otOff, 11)

            val nickStr = mon.nickname.ifBlank { getSpeciesName(natDex).uppercase() }
            val nickEncoded = RetroCharset.encodeGen12String(nickStr, 11)
            System.arraycopy(nickEncoded, 0, saveBytes, nickOff, 11)
        }
    }

    private fun getGen1BankBoxOffset(boxIndex: Int): Int {
        val idx = boxIndex.coerceIn(0, 11)
        return if (idx < 6) {
            0x4000 + (idx * GEN1_BOX_SIZE)
        } else {
            0x6000 + ((idx - 6) * GEN1_BOX_SIZE)
        }
    }

    private fun sanitizeMoveGen1(move: Int): Int {
        return if (move in 1..165) move else 0
    }

    fun recalculateGen1Checksums(saveBytes: ByteArray) {
        if (saveBytes.size < 0x3524) return
        var sum = 0
        for (i in 0x2598..0x3522) {
            sum = (sum + (saveBytes[i].toInt() and 0xFF)) and 0xFF
        }
        val mainChecksum = (sum.inv() and 0xFF).toByte()
        saveBytes[0x3523] = mainChecksum

        if (saveBytes.size >= 0x8000) {
            var sumBank2 = 0
            for (b in 0 until 6) {
                val boxStart = 0x4000 + (b * GEN1_BOX_SIZE)
                var boxSum = 0
                for (i in 0 until GEN1_BOX_SIZE) {
                    val v = saveBytes[boxStart + i].toInt() and 0xFF
                    boxSum = (boxSum + v) and 0xFF
                    sumBank2 = (sumBank2 + v) and 0xFF
                }
                saveBytes[0x5A4D + b] = (boxSum.inv() and 0xFF).toByte()
            }
            saveBytes[0x5A4C] = (sumBank2.inv() and 0xFF).toByte()

            var sumBank3 = 0
            for (b in 0 until 6) {
                val boxStart = 0x6000 + (b * GEN1_BOX_SIZE)
                var boxSum = 0
                for (i in 0 until GEN1_BOX_SIZE) {
                    val v = saveBytes[boxStart + i].toInt() and 0xFF
                    boxSum = (boxSum + v) and 0xFF
                    sumBank3 = (sumBank3 + v) and 0xFF
                }
                saveBytes[0x7A4D + b] = (boxSum.inv() and 0xFF).toByte()
            }
            saveBytes[0x7A4C] = (sumBank3.inv() and 0xFF).toByte()
        }
        Log.d(TAG, "Recalculated Gen 1 checksums. Main: 0x${Integer.toHexString(mainChecksum.toInt() and 0xFF)}")
    }

    // -----------------------------------------------------------------------------------------
    // 5. MOTOR GEN 2 (Oro, Plata, Cristal)
    // -----------------------------------------------------------------------------------------

    private const val GEN2_BOX_SIZE = 1102

    private fun getGen2ActiveBoxOffset(saveBytes: ByteArray): Int {
        return if (isCrystalSave(saveBytes)) 0x2D10 else 0x2D6C
    }

    fun readGen2Box(saveBytes: ByteArray, boxIndex: Int): List<UniversalMonster?> {
        val result = MutableList<UniversalMonster?>(30) { null }
        val idx = boxIndex.coerceIn(0, 13)
        val activeBox = getActiveBoxIndex(saveBytes, SaveGeneration.GEN2)
        val bankOffset = getGen2BoxOffset(idx)
        val activeOffset = getGen2ActiveBoxOffset(saveBytes)
        // Prefer main bank box (matches PKHeX SAV2 behavior); fall back to sBox if bank slot looks empty
        val boxOffset = if (bankOffset + GEN2_BOX_SIZE <= saveBytes.size &&
            (saveBytes[bankOffset].toInt() and 0xFF) in 1..20
        ) {
            bankOffset
        } else if (idx == activeBox && activeOffset + GEN2_BOX_SIZE <= saveBytes.size) {
            activeOffset
        } else {
            bankOffset
        }
        if (boxOffset + GEN2_BOX_SIZE > saveBytes.size) return result

        val count = saveBytes[boxOffset].toInt() and 0xFF
        if (count == 0 || count > 20) return result
        val validCount = minOf(count, 20)

        val monStructsOffset = boxOffset + 22
        val otNamesOffset = monStructsOffset + (20 * 32)
        val nicknamesOffset = otNamesOffset + (20 * 11)

        for (i in 0 until validCount) {
            val structOff = monStructsOffset + (i * 32)
            val otOff = otNamesOffset + (i * 11)
            val nickOff = nicknamesOffset + (i * 11)

            val species = saveBytes[structOff].toInt() and 0xFF
            if (species !in 1..251) continue

            val heldItem = saveBytes[structOff + 1].toInt() and 0xFF
            val m1 = saveBytes[structOff + 2].toInt() and 0xFF
            val m2 = saveBytes[structOff + 3].toInt() and 0xFF
            val m3 = saveBytes[structOff + 4].toInt() and 0xFF
            val m4 = saveBytes[structOff + 5].toInt() and 0xFF

            val otId = ((saveBytes[structOff + 6].toInt() and 0xFF) shl 8) or (saveBytes[structOff + 7].toInt() and 0xFF)
            val exp = ((saveBytes[structOff + 8].toInt() and 0xFF) shl 16) or
                    ((saveBytes[structOff + 9].toInt() and 0xFF) shl 8) or
                    (saveBytes[structOff + 10].toInt() and 0xFF)

            val dvByte1 = saveBytes[structOff + 21].toInt() and 0xFF
            val dvByte2 = saveBytes[structOff + 22].toInt() and 0xFF
            val pokerus = saveBytes[structOff + 28].toInt() and 0xFF
            val dvAtk = (dvByte1 ushr 4) and 0x0F
            val dvDef = dvByte1 and 0x0F
            val dvSpd = (dvByte2 ushr 4) and 0x0F
            val dvSpc = dvByte2 and 0x0F
            val dvHp = (((dvAtk and 1) shl 3) or ((dvDef and 1) shl 2) or ((dvSpd and 1) shl 1) or (dvSpc and 1))

            val level = (saveBytes[structOff + 31].toInt() and 0xFF).let { if (it in 1..100) it else 5 }

            val ivHp = minOf(31, dvHp * 2 + 1)
            val ivAtk = minOf(31, dvAtk * 2 + 1)
            val ivDef = minOf(31, dvDef * 2 + 1)
            val ivSpd = minOf(31, dvSpd * 2 + 1)
            val ivSpa = minOf(31, dvSpc * 2 + 1)
            val ivSpdDef = minOf(31, dvSpc * 2 + 1)

            val isShiny = (dvDef == 10 && dvSpd == 10 && dvSpc == 10 && ((dvAtk and 2) == 2))

            val otName = RetroCharset.decodeGen12String(saveBytes, otOff, 11).ifBlank { "GOLD" }
            val nickname = RetroCharset.decodeGen12String(saveBytes, nickOff, 11).ifBlank {
                getSpeciesName(species).uppercase()
            }

            result[i] = UniversalMonster(
                nationalDex = species,
                nickname = nickname,
                level = level,
                exp = if (exp > 0) exp else getExpForLevel(species, level),
                move1 = m1,
                move2 = m2,
                move3 = m3,
                move4 = m4,
                ivHp = ivHp,
                ivAtk = ivAtk,
                ivDef = ivDef,
                ivSpd = ivSpd,
                ivSpa = ivSpa,
                ivSpdDef = ivSpdDef,
                isShiny = isShiny,
                otName = otName,
                otId = otId,
                sourceGen = 2,
                heldItem = heldItem,
                pokerus = pokerus
            )
        }
        return result
    }

    fun writeGen2Box(saveBytes: ByteArray, boxIndex: Int, monsters: List<UniversalMonster?>) {
        val idx = boxIndex.coerceIn(0, 13)
        val boxOffset = getGen2BoxOffset(idx)
        if (boxOffset + GEN2_BOX_SIZE > saveBytes.size) return
        val validMons = monsters.filterNotNull().take(20)
        val count = validMons.size

        saveBytes[boxOffset] = count.toByte()

        for (i in 0 until 21) {
            saveBytes[boxOffset + 1 + i] = 0xFF.toByte()
        }
        for (i in 0 until count) {
            saveBytes[boxOffset + 1 + i] = validMons[i].nationalDex.toByte()
        }
        saveBytes[boxOffset + 1 + count] = 0xFF.toByte()

        val monStructsOffset = boxOffset + 22
        val otNamesOffset = monStructsOffset + (20 * 32)
        val nicknamesOffset = otNamesOffset + (20 * 11)

        for (i in 0 until (20 * 32)) saveBytes[monStructsOffset + i] = 0
        for (i in 0 until (20 * 11)) saveBytes[otNamesOffset + i] = 0x50.toByte()
        for (i in 0 until (20 * 11)) saveBytes[nicknamesOffset + i] = 0x50.toByte()

        for (i in 0 until count) {
            val mon = validMons[i]
            val structOff = monStructsOffset + (i * 32)
            val otOff = otNamesOffset + (i * 11)
            val nickOff = nicknamesOffset + (i * 11)

            val natDex = mon.nationalDex.coerceIn(1, 251)
            val lvl = mon.level.coerceIn(1, 100)
            saveBytes[structOff] = natDex.toByte()
            saveBytes[structOff + 1] = (mon.heldItem.coerceIn(0, 255)).toByte()

            val m1 = sanitizeMoveGen2(mon.move1).let { if (it == 0) 33 else it }
            saveBytes[structOff + 2] = m1.toByte()
            saveBytes[structOff + 3] = sanitizeMoveGen2(mon.move2).toByte()
            saveBytes[structOff + 4] = sanitizeMoveGen2(mon.move3).toByte()
            saveBytes[structOff + 5] = sanitizeMoveGen2(mon.move4).toByte()

            saveBytes[structOff + 6] = ((mon.otId ushr 8) and 0xFF).toByte()
            saveBytes[structOff + 7] = (mon.otId and 0xFF).toByte()

            val exp = if (mon.exp > 0) mon.exp else getExpForLevel(natDex, lvl)
            saveBytes[structOff + 8] = ((exp ushr 16) and 0xFF).toByte()
            saveBytes[structOff + 9] = ((exp ushr 8) and 0xFF).toByte()
            saveBytes[structOff + 10] = (exp and 0xFF).toByte()

            val dvAtk = if (mon.isShiny) 10 else (mon.ivAtk / 2) and 0x0F
            val dvDef = if (mon.isShiny) 10 else (mon.ivDef / 2) and 0x0F
            val dvSpd = if (mon.isShiny) 10 else (mon.ivSpd / 2) and 0x0F
            val dvSpc = if (mon.isShiny) 10 else (mon.ivSpa / 2) and 0x0F
            saveBytes[structOff + 21] = (((dvAtk and 0x0F) shl 4) or (dvDef and 0x0F)).toByte()
            saveBytes[structOff + 22] = (((dvSpd and 0x0F) shl 4) or (dvSpc and 0x0F)).toByte()

            saveBytes[structOff + 23] = 35
            saveBytes[structOff + 24] = 30
            saveBytes[structOff + 25] = 30
            saveBytes[structOff + 26] = 30
            saveBytes[structOff + 27] = 70
            saveBytes[structOff + 28] = (mon.pokerus and 0xFF).toByte()
            saveBytes[structOff + 31] = lvl.toByte()

            val otEncoded = RetroCharset.encodeGen12String(mon.otName.ifBlank { "GOLD" }, 11)
            System.arraycopy(otEncoded, 0, saveBytes, otOff, 11)

            val nickEncoded = RetroCharset.encodeGen12String(mon.nickname.ifBlank { getSpeciesName(natDex).uppercase() }, 11)
            System.arraycopy(nickEncoded, 0, saveBytes, nickOff, 11)
        }

        // Mirror active box to sBox so the game immediately sees the updated box
        val activeBox = getActiveBoxIndex(saveBytes, SaveGeneration.GEN2)
        if (idx == activeBox) {
            val activeOffset = getGen2ActiveBoxOffset(saveBytes)
            if (activeOffset + GEN2_BOX_SIZE <= saveBytes.size) {
                System.arraycopy(saveBytes, boxOffset, saveBytes, activeOffset, GEN2_BOX_SIZE)
            }
        }

        recalculateGen2Checksums(saveBytes)
    }

    private fun getGen2BoxOffset(boxIndex: Int): Int {
        val idx = boxIndex.coerceIn(0, 13)
        return if (idx < 7) {
            0x4000 + (idx * GEN2_BOX_SIZE)
        } else {
            0x6000 + ((idx - 7) * GEN2_BOX_SIZE)
        }
    }

    private fun sanitizeMoveGen2(move: Int): Int {
        return if (move in 1..251) move else 0
    }

    private fun isCrystalSave(saveBytes: ByteArray): Boolean {
        if (saveBytes.size < 0x2D10) return false
        var sumCrystal = 0
        for (i in 0x2009..0x2B82) {
            sumCrystal = (sumCrystal + (saveBytes[i].toInt() and 0xFF)) and 0xFFFF
        }
        val storedCrystal = (saveBytes[0x2D0D].toInt() and 0xFF) or ((saveBytes[0x2D0E].toInt() and 0xFF) shl 8)
        if (sumCrystal != 0 && sumCrystal == storedCrystal) return true

        var sumGS = 0
        if (saveBytes.size >= 0x2D6B) {
            for (i in 0x2009..0x2D68) {
                sumGS = (sumGS + (saveBytes[i].toInt() and 0xFF)) and 0xFFFF
            }
            val storedGS = (saveBytes[0x2D69].toInt() and 0xFF) or ((saveBytes[0x2D6A].toInt() and 0xFF) shl 8)
            if (sumGS != 0 && sumGS == storedGS) return false
        }
        return false
    }

    fun recalculateGen2Checksums(saveBytes: ByteArray) {
        if (saveBytes.size < 0x2D10) return
        if (isCrystalSave(saveBytes)) {
            var sum = 0
            for (i in 0x2009..0x2B82) {
                sum = (sum + (saveBytes[i].toInt() and 0xFF)) and 0xFFFF
            }
            saveBytes[0x2D0D] = (sum and 0xFF).toByte()
            saveBytes[0x2D0E] = ((sum ushr 8) and 0xFF).toByte()
            saveBytes[0x1F0D] = (sum and 0xFF).toByte()
            saveBytes[0x1F0E] = ((sum ushr 8) and 0xFF).toByte()
            // Sync international Crystal backup block (matches PKHeX SAV2.GetFinalData)
            System.arraycopy(saveBytes, 0x2009, saveBytes, 0x1209, 0xB7A)
            runCatching { Log.d(TAG, "Recalculated Gen 2 (Crystal) checksums: 0x${Integer.toHexString(sum)}") }
        } else if (saveBytes.size >= 0x2D6B) {
            var sum = 0
            for (i in 0x2009..0x2D68) {
                sum = (sum + (saveBytes[i].toInt() and 0xFF)) and 0xFFFF
            }
            saveBytes[0x2D69] = (sum and 0xFF).toByte()
            saveBytes[0x2D6A] = ((sum ushr 8) and 0xFF).toByte()
            if (saveBytes.size >= 0x7E6F) {
                saveBytes[0x7E6D] = (sum and 0xFF).toByte()
                saveBytes[0x7E6E] = ((sum ushr 8) and 0xFF).toByte()
                // Sync international Gold/Silver backup segments (matches PKHeX SAV2.GetFinalData)
                System.arraycopy(saveBytes, 0x2009, saveBytes, 0x15C7, 0x222F - 0x2009)
                System.arraycopy(saveBytes, 0x222F, saveBytes, 0x3D69, 0x23D9 - 0x222F)
                System.arraycopy(saveBytes, 0x23D9, saveBytes, 0x0C6B, 0x2856 - 0x23D9)
                System.arraycopy(saveBytes, 0x2856, saveBytes, 0x7E39, 0x288A - 0x2856)
                System.arraycopy(saveBytes, 0x288A, saveBytes, 0x10E8, 0x2D69 - 0x288A)
            }
            runCatching { Log.d(TAG, "Recalculated Gen 2 (Gold/Silver) checksums: 0x${Integer.toHexString(sum)}") }
        }
    }

    /**
     * Full save integrity verification across Gen 1-7 before committing any write to disk.
     */
    fun verifySaveIntegrity(saveBytes: ByteArray, gen: SaveGeneration): Boolean {
        return when (gen) {
            SaveGeneration.GEN1 -> {
                if (saveBytes.size < 0x3524) return false
                var sum = 0
                for (i in 0x2598..0x3522) sum = (sum + (saveBytes[i].toInt() and 0xFF)) and 0xFF
                if ((sum.inv() and 0xFF) != (saveBytes[0x3523].toInt() and 0xFF)) return false
                if (saveBytes.size >= 0x8000) {
                    var sumB2 = 0
                    for (b in 0 until 6) {
                        val s = 0x4000 + b * GEN1_BOX_SIZE
                        for (i in 0 until GEN1_BOX_SIZE) sumB2 = (sumB2 + (saveBytes[s + i].toInt() and 0xFF)) and 0xFF
                    }
                    if ((sumB2.inv() and 0xFF) != (saveBytes[0x5A4C].toInt() and 0xFF)) return false
                    var sumB3 = 0
                    for (b in 0 until 6) {
                        val s = 0x6000 + b * GEN1_BOX_SIZE
                        for (i in 0 until GEN1_BOX_SIZE) sumB3 = (sumB3 + (saveBytes[s + i].toInt() and 0xFF)) and 0xFF
                    }
                    if ((sumB3.inv() and 0xFF) != (saveBytes[0x7A4C].toInt() and 0xFF)) return false
                }
                true
            }
            SaveGeneration.GEN2 -> isGen2Save(saveBytes)
            SaveGeneration.GEN3 -> {
                if (saveBytes.size < 114688) return false
                val active = getActiveGen3BlockStart(saveBytes)
                var verified = 0
                for (sec in 0..13) {
                    val off = active + sec * 4096
                    val secId = readLE16(saveBytes, off + 0x0FF4)
                    val sig = readLE32(saveBytes, off + 0x0FF8)
                    if (sig == GEN3_SECTOR_SIGNATURE && secId in 5..13) {
                        val stored = readLE16(saveBytes, off + 0x0FF6)
                        val calc = calculateGen3SectorChecksum(saveBytes, off, secId)
                        if (stored != calc) return false
                        verified++
                    }
                }
                verified >= 9
            }
            SaveGeneration.GEN4_DP,
            SaveGeneration.GEN4_PT,
            SaveGeneration.GEN4_HGSS,
            SaveGeneration.GEN5_BW,
            SaveGeneration.GEN5_B2W2 -> PkNdsSaveEngine.verifyNdsSaveIntegrity(saveBytes, gen)
            SaveGeneration.GEN6_XY,
            SaveGeneration.GEN6_ORAS,
            SaveGeneration.GEN7_SM,
            SaveGeneration.GEN7_USUM -> Pk3dsSaveEngine.verify3dsSaveIntegrity(saveBytes, gen)
            SaveGeneration.UNKNOWN -> false
        }
    }

    /**
     * Actualiza de forma segura el Nombre de Entrenador principal del cartucho y recalcula los checksums.
     */
    fun updateCartridgeTrainerName(saveBytes: ByteArray, gen: SaveGeneration, oldName: String, newName: String): Boolean {
        val maxLen = if (gen.generationNumber >= 6) 12 else 7
        val cleanNew = if (gen.generationNumber >= 6) newName.trim().take(maxLen) else newName.trim().uppercase().take(maxLen)
        if (cleanNew.isEmpty()) return false
        return when (gen) {
            SaveGeneration.GEN1 -> {
                if (saveBytes.size < 0x3524) return false
                val encoded11 = RetroCharset.encodeGen12String(cleanNew, 11)
                System.arraycopy(encoded11, 0, saveBytes, 0x2598, 11)
                // Actualizar OT de los Pokémon del equipo que tenían el nombre anterior
                val partyCount = (saveBytes[0x2F2C].toInt() and 0xFF).coerceIn(0, 6)
                for (i in 0 until partyCount) {
                    val partyOtOff = 0x303C + (i * 11)
                    if (partyOtOff + 11 <= saveBytes.size) {
                        val curPartyOt = RetroCharset.decodeGen12String(saveBytes, partyOtOff, 11).trim()
                        if (curPartyOt.equals(oldName.trim(), ignoreCase = true) || isGenericPlaceholderTrainerName(curPartyOt)) {
                            System.arraycopy(encoded11, 0, saveBytes, partyOtOff, 11)
                        }
                    }
                }
                recalculateGen1Checksums(saveBytes)
                true
            }
            SaveGeneration.GEN2 -> {
                if (saveBytes.size < 0x2D10) return false
                val curSavedName = RetroCharset.decodeGen12String(saveBytes, 0x200B, 11).trim()
                if (curSavedName.equals(oldName.trim(), ignoreCase = true) || curSavedName.isNotEmpty()) {
                    val encoded11 = RetroCharset.encodeGen12String(cleanNew, 11)
                    System.arraycopy(encoded11, 0, saveBytes, 0x200B, 11)
                    recalculateGen2Checksums(saveBytes)
                    true
                } else {
                    false
                }
            }
            SaveGeneration.GEN3 -> {
                if (saveBytes.size < 114688) return false
                val encoded8 = RetroCharset.encodeGen3String(cleanNew, 8)
                var updatedAny = false
                for (blockStart in intArrayOf(0, 14 * 4096)) {
                    if (getBlockSaveIndex(saveBytes, blockStart) < 0L) continue
                    for (sec in 0..13) {
                        val off = blockStart + (sec * 4096)
                        val secId = readLE16(saveBytes, off + 0x0FF4)
                        val sig = readLE32(saveBytes, off + 0x0FF8)
                        if (secId == 0 && sig == GEN3_SECTOR_SIGNATURE) {
                            System.arraycopy(encoded8, 0, saveBytes, off, 8)
                            val chk = calculateGen3SectorChecksum(saveBytes, off, getGen3SectionChecksumLength(0))
                            writeLE16(saveBytes, off + 0x0FF6, chk)
                            updatedAny = true
                        }
                    }
                }
                updatedAny
            }
            SaveGeneration.GEN4_DP,
            SaveGeneration.GEN4_PT,
            SaveGeneration.GEN4_HGSS,
            SaveGeneration.GEN5_BW,
            SaveGeneration.GEN5_B2W2 -> PkNdsSaveEngine.updatePlayerName(saveBytes, gen, cleanNew)
            SaveGeneration.GEN6_XY,
            SaveGeneration.GEN6_ORAS,
            SaveGeneration.GEN7_SM,
            SaveGeneration.GEN7_USUM -> Pk3dsSaveEngine.updatePlayerName(saveBytes, gen, cleanNew)
            else -> false
        }
    }

    /**
     * Determina si el cartucho tiene soporte de Reloj en Tiempo Real (RTC):
     * - Gen 2 (Oro, Plata, Cristal): Sí (MBC3 Hardware RTC)
     * - Gen 3 (Rubí, Zafiro, Esmeralda): Sí (GBA GPIO RTC)
     * - Gen 1 (Rojo, Azul, Amarillo, Verde) y Gen 3 Kanto (Rojo Fuego, Verde Hoja): No tienen RTC.
     */
    fun isRtcCompatibleCartridge(gen: SaveGeneration, title: String, saveBytes: ByteArray? = null): Boolean {
        val t = title.lowercase()
        return when (gen) {
            SaveGeneration.GEN2 -> true
            SaveGeneration.GEN3 -> {
                val isFrLgByTitle = t.contains("rojo fuego") || t.contains("verde hoja") ||
                        t.contains("firered") || t.contains("fire red") ||
                        t.contains("leafgreen") || t.contains("leaf green")
                if (isFrLgByTitle) return false
                val isRseByTitle = t.contains("rub") || t.contains("zafiro") || t.contains("sapphire") ||
                        t.contains("esmeralda") || t.contains("emerald")
                if (isRseByTitle) return true
                // Fallback de inspección binaria en Sector 0 (+0xAC gameCode: 0=R/S, 1=FR/LG, >1=Emerald)
                if (saveBytes != null && saveBytes.size >= 114688) {
                    val activeBlock = getActiveGen3BlockStart(saveBytes)
                    for (sec in 0..13) {
                        val off = activeBlock + (sec * 4096)
                        val secId = readLE16(saveBytes, off + 0x0FF4)
                        val sig = readLE32(saveBytes, off + 0x0FF8)
                        if (secId == 0 && sig == GEN3_SECTOR_SIGNATURE) {
                            val gameCode = readLE32(saveBytes, off + 0x00AC)
                            return gameCode != 1L
                        }
                    }
                }
                false
            }
            else -> false
        }
    }

    /**
     * Activa la bandera oficial sRTCStatusFlags (0x0C60 bit 7 en SRAM Bank 0 sin checksum)
     * en Oro, Plata y Cristal por si el usuario desea que el juego pida confirmar la hora al iniciar.
     */
    fun enableGen2InGameClockResetPrompt(saveBytes: ByteArray) {
        if (saveBytes.size > 0x0C60) {
            saveBytes[0x0C60] = ((saveBytes[0x0C60].toInt() and 0xFF) or 0x80).toByte()
        }
    }

    /**
     * Sincroniza de forma segura el reloj local (localTimeOffset en Sector 0 +0x98..0x9C) de
     * Pokémon Rubí, Zafiro y Esmeralda con la hora deseada y recalcula el checksum del Sector 0.
     */
    fun syncGen3RtcClock(saveBytes: ByteArray, targetHour: Int, targetMinute: Int, targetSecond: Int): Boolean {
        if (saveBytes.size < 114688) return false
        val cal = java.util.Calendar.getInstance()
        val nowH = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val nowM = cal.get(java.util.Calendar.MINUTE)
        val nowS = cal.get(java.util.Calendar.SECOND)

        val targetTotalSec = (targetHour.coerceIn(0, 23) * 3600) + (targetMinute.coerceIn(0, 59) * 60) + targetSecond.coerceIn(0, 59)
        val nowTotalSec = (nowH * 3600) + (nowM * 60) + nowS
        var diffSec = (targetTotalSec - nowTotalSec) % 86400
        if (diffSec < 0) diffSec += 86400

        val offHours = (diffSec / 3600).toByte()
        val offMinutes = ((diffSec % 3600) / 60).toByte()
        val offSeconds = (diffSec % 60).toByte()

        var updated = false
        for (blockStart in intArrayOf(0, 14 * 4096)) {
            if (getBlockSaveIndex(saveBytes, blockStart) < 0L) continue
            for (sec in 0..13) {
                val off = blockStart + (sec * 4096)
                val secId = readLE16(saveBytes, off + 0x0FF4)
                val sig = readLE32(saveBytes, off + 0x0FF8)
                if (secId == 0 && sig == GEN3_SECTOR_SIGNATURE) {
                    // localTimeOffset (+0x0098: days int16, +0x009A: hours, +0x009B: minutes, +0x009C: seconds)
                    val localDays = readLE16(saveBytes, off + 0x0098).toShort().toInt()
                    saveBytes[off + 0x009A] = offHours
                    saveBytes[off + 0x009B] = offMinutes
                    saveBytes[off + 0x009C] = offSeconds

                    // Clamp lastBerryTreeUpdate (+0x00A0..0x00A4) so it is never ahead of localTimeOffset
                    // (prevents Berry Glitch if fast-forward had pushed berry timestamps into the future)
                    val berryDays = readLE16(saveBytes, off + 0x00A0).toShort().toInt()
                    if (berryDays > localDays) {
                        writeLE16(saveBytes, off + 0x00A0, localDays and 0xFFFF)
                        saveBytes[off + 0x00A2] = offHours
                        saveBytes[off + 0x00A3] = offMinutes
                        saveBytes[off + 0x00A4] = offSeconds
                    }

                    val chk = calculateGen3SectorChecksum(saveBytes, off, getGen3SectionChecksumLength(0))
                    writeLE16(saveBytes, off + 0x0FF6, chk)
                    updated = true
                }
            }
        }
        return updated
    }

    // -----------------------------------------------------------------------------------------
    // 6. MOTOR GEN 3 (Rubí, Zafiro, Esmeralda, Rojo Fuego, Verde Hoja - GBA 128 KB Flash)
    // -----------------------------------------------------------------------------------------

    private val BLOCK_ORDERS = arrayOf(
        intArrayOf(0, 1, 2, 3), //  0: GAEM
        intArrayOf(0, 1, 3, 2), //  1: GAME
        intArrayOf(0, 2, 1, 3), //  2: GEAM
        intArrayOf(0, 2, 3, 1), //  3: GEMA
        intArrayOf(0, 3, 1, 2), //  4: GMAE
        intArrayOf(0, 3, 2, 1), //  5: GMEA
        intArrayOf(1, 0, 2, 3), //  6: AGEM
        intArrayOf(1, 0, 3, 2), //  7: AGME
        intArrayOf(1, 2, 0, 3), //  8: AEGM
        intArrayOf(1, 2, 3, 0), //  9: AEMG
        intArrayOf(1, 3, 0, 2), // 10: AMGE
        intArrayOf(1, 3, 2, 0), // 11: AMEG
        intArrayOf(2, 0, 1, 3), // 12: EGAM
        intArrayOf(2, 0, 3, 1), // 13: EGMA
        intArrayOf(2, 1, 0, 3), // 14: EAGM
        intArrayOf(2, 1, 3, 0), // 15: EAMG
        intArrayOf(2, 3, 0, 1), // 16: EMGA
        intArrayOf(2, 3, 1, 0), // 17: EMAG
        intArrayOf(3, 0, 1, 2), // 18: MGAE
        intArrayOf(3, 0, 2, 1), // 19: MGEA
        intArrayOf(3, 1, 0, 2), // 20: MAGE
        intArrayOf(3, 1, 2, 0), // 21: MAEG
        intArrayOf(3, 2, 0, 1), // 22: MEGA
        intArrayOf(3, 2, 1, 0)  // 23: MEAG
    )

    private fun getGen3SectionChecksumLength(secId: Int): Int {
        return when (secId) {
            0 -> 3884
            1, 2, 3 -> 3968
            4 -> 3848
            in 5..12 -> 3968
            13 -> 2000
            else -> 3968
        }
    }

    fun getActiveGen3BlockStart(saveBytes: ByteArray): Int {
        if (saveBytes.size < 114688) return 0
        val idxA = getBlockSaveIndex(saveBytes, 0)
        val idxB = getBlockSaveIndex(saveBytes, 14 * 4096)
        return when {
            idxA < 0L && idxB >= 0L -> 14 * 4096
            idxB < 0L && idxA >= 0L -> 0
            idxB >= idxA -> 14 * 4096
            else -> 0
        }
    }

    private fun getBlockSaveIndex(saveBytes: ByteArray, blockOffset: Int): Long {
        if (blockOffset + (14 * 4096) > saveBytes.size) return -1L
        var validSectors = 0
        var lastSectorSaveIndex = -1L

        for (sec in 0..13) {
            val off = blockOffset + (sec * 4096)
            val sig = readLE32(saveBytes, off + 0x0FF8)
            val secId = readLE16(saveBytes, off + 0x0FF4)
            val idx = readLE32(saveBytes, off + 0x0FFC)
            if (sig == GEN3_SECTOR_SIGNATURE && secId in 0..13 && idx != 0xFFFFFFFFL) {
                validSectors++
                lastSectorSaveIndex = idx
            }
        }
        return if (validSectors >= 9) lastSectorSaveIndex else -1L
    }

    fun extractGen3PcBuffer(saveBytes: ByteArray): ByteArray {
        val blockOffset = getActiveGen3BlockStart(saveBytes)
        val pcBuffer = ByteArray(33744)

        val sectorOffsets = IntArray(14) { -1 }
        for (sec in 0..13) {
            val off = blockOffset + (sec * 4096)
            if (off + 4096 > saveBytes.size) break
            val secId = readLE16(saveBytes, off + 0x0FF4)
            if (secId in 0..13) {
                sectorOffsets[secId] = off
            }
        }

        var destPos = 0
        for (secId in 5..13) {
            val srcOff = sectorOffsets[secId]
            val len = if (secId == 13) 2000 else 3968
            if (srcOff != -1 && srcOff + len <= saveBytes.size) {
                System.arraycopy(saveBytes, srcOff, pcBuffer, destPos, len)
            }
            destPos += len
        }
        return pcBuffer
    }

    fun writeGen3PcBuffer(saveBytes: ByteArray, pcBuffer: ByteArray) {
        val activeBlockOffset = getActiveGen3BlockStart(saveBytes)
        writeGen3PcBufferToBlock(saveBytes, activeBlockOffset, pcBuffer)

        val backupBlockOffset = if (activeBlockOffset == 0) 14 * 4096 else 0
        if (getBlockSaveIndex(saveBytes, backupBlockOffset) >= 0L) {
            writeGen3PcBufferToBlock(saveBytes, backupBlockOffset, pcBuffer)
        }
    }

    private fun writeGen3PcBufferToBlock(saveBytes: ByteArray, blockOffset: Int, pcBuffer: ByteArray) {
        if (blockOffset + (14 * 4096) > saveBytes.size) return

        val sectorOffsets = IntArray(14) { -1 }
        var blockSaveIndex = 0L

        for (sec in 0..13) {
            val off = blockOffset + (sec * 4096)
            val secId = readLE16(saveBytes, off + 0x0FF4)
            val sig = readLE32(saveBytes, off + 0x0FF8)
            val idx = readLE32(saveBytes, off + 0x0FFC)
            if (secId in 0..13 && sig == GEN3_SECTOR_SIGNATURE) {
                sectorOffsets[secId] = off
                if (idx != 0xFFFFFFFFL && idx > blockSaveIndex) {
                    blockSaveIndex = idx
                }
            }
        }

        var srcPos = 0
        for (secId in 5..13) {
            var targetOff = sectorOffsets[secId]
            if (targetOff == -1) {
                targetOff = blockOffset + (secId * 4096)
            }
            val len = if (secId == 13) 2000 else 3968
            System.arraycopy(pcBuffer, srcPos, saveBytes, targetOff, len)
            srcPos += len

            writeLE16(saveBytes, targetOff + 0x0FF4, secId)
            writeLE32(saveBytes, targetOff + 0x0FF8, GEN3_SECTOR_SIGNATURE)
            writeLE32(saveBytes, targetOff + 0x0FFC, blockSaveIndex)

            val chk = calculateGen3SectorChecksum(saveBytes, targetOff, secId)
            writeLE16(saveBytes, targetOff + 0x0FF6, chk)
        }
    }

    private fun calculateGen3SectorChecksum(saveBytes: ByteArray, sectorOffset: Int, secId: Int): Int {
        val byteLen = getGen3SectionChecksumLength(secId)
        var sum = 0L
        for (i in 0 until byteLen step 4) {
            val word = readLE32(saveBytes, sectorOffset + i)
            sum = (sum + word) and 0xFFFFFFFFL
        }
        val folded = ((sum and 0xFFFFL) + ((sum ushr 16) and 0xFFFFL)) and 0xFFFFL
        return folded.toInt()
    }

    fun readGen3Box(saveBytes: ByteArray, boxIndex: Int): List<UniversalMonster?> {
        val result = MutableList<UniversalMonster?>(30) { null }
        val pcBuffer = extractGen3PcBuffer(saveBytes)
        val boxIdx = boxIndex.coerceIn(0, 13)
        val fallbackOtName = getGen3PlayerName(saveBytes)

        for (slot in 0 until 30) {
            val slotIndex = (boxIdx * 30) + slot
            val slotOffset = 4 + (slotIndex * 80)
            if (slotOffset + 80 > pcBuffer.size) break

            val mon = decryptGen3Slot(pcBuffer, slotOffset, fallbackOtName)
            if (mon != null) {
                repairLegacyCorruptedMonster(mon)
            }
            result[slot] = mon
        }
        return result
    }

    fun writeGen3Box(saveBytes: ByteArray, boxIndex: Int, monsters: List<UniversalMonster?>) {
        val pcBuffer = extractGen3PcBuffer(saveBytes)
        val boxIdx = boxIndex.coerceIn(0, 13)

        for (slot in 0 until 30) {
            val targetIndex = (boxIdx * 30) + slot
            val slotOffset = 4 + (targetIndex * 80)
            if (slotOffset + 80 > pcBuffer.size) break

            val monster = monsters.getOrNull(slot)
            if (monster == null) {
                for (i in 0 until 80) pcBuffer[slotOffset + i] = 0
            } else {
                val raw80 = encryptGen3Slot(monster)
                System.arraycopy(raw80, 0, pcBuffer, slotOffset, 80)
            }
        }

        writeGen3PcBuffer(saveBytes, pcBuffer)
    }

    fun writeGen3Slot(saveBytes: ByteArray, boxIndex: Int, slotIndex: Int, monster: UniversalMonster?) {
        val pcBuffer = extractGen3PcBuffer(saveBytes)
        val boxIdx = boxIndex.coerceIn(0, 13)
        val targetIndex = (boxIdx * 30) + slotIndex.coerceIn(0, 29)
        val slotOffset = 4 + (targetIndex * 80)

        if (monster == null) {
            for (i in 0 until 80) pcBuffer[slotOffset + i] = 0
        } else {
            val raw80 = encryptGen3Slot(monster)
            System.arraycopy(raw80, 0, pcBuffer, slotOffset, 80)
        }

        writeGen3PcBuffer(saveBytes, pcBuffer)
    }

    private fun decryptGen3Slot(buffer: ByteArray, offset: Int, fallbackOtName: String = "RED"): UniversalMonster? {
        val pid = readLE32(buffer, offset)
        val otid = readLE32(buffer, offset + 4)
        if (pid == 0L && otid == 0L) return null

        val nickname = RetroCharset.decodeGen3String(buffer, offset + 8, 10)
        val rawOt = RetroCharset.decodeGen3String(buffer, offset + 20, 7)
        val otName = if (!isGenericPlaceholderTrainerName(rawOt)) rawOt else fallbackOtName

        val key = pid xor otid
        val orderIdx = ((pid and 0xFFFFFFFFL) % 24).toInt()
        val blockOrder = BLOCK_ORDERS[orderIdx]

        val decBytes = ByteArray(48)
        for (i in 0 until 12) {
            val encryptedWord = readLE32(buffer, offset + 32 + (i * 4)).toInt()
            val w = encryptedWord xor key.toInt()
            decBytes[i * 4] = (w and 0xFF).toByte()
            decBytes[i * 4 + 1] = ((w ushr 8) and 0xFF).toByte()
            decBytes[i * 4 + 2] = ((w ushr 16) and 0xFF).toByte()
            decBytes[i * 4 + 3] = ((w ushr 24) and 0xFF).toByte()
        }

        var growthOff = -1
        var attacksOff = -1
        var evsOff = -1
        var miscOff = -1

        for (pos in 0..3) {
            when (blockOrder[pos]) {
                0 -> growthOff = pos * 12
                1 -> attacksOff = pos * 12
                2 -> evsOff = pos * 12
                3 -> miscOff = pos * 12
            }
        }

        val internalSpecies = readLE16(decBytes, growthOff)
        val nationalDex = gen3InternalToNational(internalSpecies)
        if (nationalDex !in 1..386) return null

        val heldItem = readLE16(decBytes, growthOff + 2)
        val exp = readLE32(decBytes, growthOff + 4).toInt()

        val m1 = readLE16(decBytes, attacksOff)
        val m2 = readLE16(decBytes, attacksOff + 2)
        val m3 = readLE16(decBytes, attacksOff + 4)
        val m4 = readLE16(decBytes, attacksOff + 6)

        val evHp = decBytes[evsOff].toInt() and 0xFF
        val evAtk = decBytes[evsOff + 1].toInt() and 0xFF
        val evDef = decBytes[evsOff + 2].toInt() and 0xFF
        val evSpd = decBytes[evsOff + 3].toInt() and 0xFF
        val evSpa = decBytes[evsOff + 4].toInt() and 0xFF
        val evSpdDef = decBytes[evsOff + 5].toInt() and 0xFF

        val originsInfo = readLE16(decBytes, miscOff + 2)
        val pokeBall = ((originsInfo ushr 11) and 0x0F).let { if (it in 1..12) it else 4 }
        val otGender = (originsInfo ushr 15) and 0x01
        val pokerus = decBytes[miscOff].toInt() and 0xFF
        val metLocation = decBytes[miscOff + 1].toInt() and 0xFF
        val language = buffer[offset + 18].toInt() and 0xFF
        val rawG3Gender = PkLegalityAndDataEngine.sanitizeGenderForSpecies(nationalDex, if ((pid and 0xFFL) < 127L) 1 else 0)

        val ivData = readLE32(decBytes, miscOff + 4).toInt()
        val ivHp = ivData and 0x1F
        val ivAtk = (ivData ushr 5) and 0x1F
        val ivDef = (ivData ushr 10) and 0x1F
        val ivSpd = (ivData ushr 15) and 0x1F
        val ivSpa = (ivData ushr 20) and 0x1F
        val ivSpdDef = (ivData ushr 25) and 0x1F

        val tid = otid.toInt() and 0xFFFF
        val sid = (otid ushr 16).toInt() and 0xFFFF
        val pidH = (pid ushr 16).toInt() and 0xFFFF
        val pidL = pid.toInt() and 0xFFFF
        val isShiny = ((tid xor sid xor pidH xor pidL) < 8)
        val nature = ((pid and 0xFFFFFFFFL) % 25L).toInt()

        val level = estimateLevelFromExp(nationalDex, exp)

        val rawCopy = ByteArray(80)
        System.arraycopy(buffer, offset, rawCopy, 0, 80)

        return UniversalMonster(
            nationalDex = nationalDex,
            nickname = nickname.ifBlank { getSpeciesName(nationalDex).uppercase() },
            level = level,
            exp = exp,
            move1 = m1,
            move2 = m2,
            move3 = m3,
            move4 = m4,
            ivHp = ivHp,
            ivAtk = ivAtk,
            ivDef = ivDef,
            ivSpd = ivSpd,
            ivSpa = ivSpa,
            ivSpdDef = ivSpdDef,
            isShiny = isShiny,
            otName = otName,
            otId = tid,
            sourceGen = 3,
            rawGen3Bytes = rawCopy,
            heldItem = heldItem,
            pokeBall = pokeBall,
            nature = nature,
            evHp = evHp,
            evAtk = evAtk,
            evDef = evDef,
            evSpd = evSpd,
            evSpa = evSpa,
            evSpdDef = evSpdDef,
            gender = rawG3Gender,
            pokerus = pokerus,
            language = language,
            otGender = otGender,
            metLocation = metLocation
        )
    }

    private fun encryptGen3Slot(mon: UniversalMonster): ByteArray {
        val raw = mon.rawGen3Bytes
        if (!mon.isEdited && raw != null && raw.size == 80 && isRawGen3SlotValidForMonster(raw, mon)) {
            return raw
        }

        val out = ByteArray(80)
        val tid = mon.otId and 0xFFFF
        val sid = (mon.otId ushr 16) and 0xFFFF
        val otid = (tid.toLong() and 0xFFFFL) or ((sid.toLong() and 0xFFFFL) shl 16)

        val desiredNature = mon.effectiveNature.coerceIn(0, 24)
        var pid = Random.nextLong(1L, 0x100000000L)
        if (mon.isShiny) {
            // Buscar un PID que sea simultáneamente Shiny para este OT y tenga la Naturaleza deseada (pid % 25 == desiredNature)
            var foundPid = -1L
            val baseH = Random.nextInt(1, 0xFFF0)
            for (step in 0 until 400) {
                val candH = (baseH + step) and 0xFFFF
                for (shinyXor in 0..7) {
                    val candL = (tid xor sid xor candH xor shinyXor) and 0xFFFF
                    val candPid = ((candH.toLong() and 0xFFFFL) shl 16) or (candL.toLong() and 0xFFFFL)
                    if (candPid != 0L && (candPid % 25L).toInt() == desiredNature) {
                        foundPid = candPid
                        break
                    }
                }
                if (foundPid != -1L) break
            }
            pid = if (foundPid != -1L) foundPid else {
                val pidH = Random.nextInt(1, 0x10000)
                val pidL = tid xor sid xor pidH xor Random.nextInt(8)
                ((pidH.toLong() and 0xFFFFL) shl 16) or (pidL.toLong() and 0xFFFFL)
            }
        } else {
            // Ajustar pid para que tenga la Naturaleza deseada y NO sea Shiny
            val rem = (pid % 25L).toInt()
            pid += ((desiredNature - rem + 25) % 25).toLong()
            val pidH = (pid ushr 16).toInt() and 0xFFFF
            val pidL = pid.toInt() and 0xFFFF
            if ((tid xor sid xor pidH xor pidL) < 8) {
                pid += 25L
            }
        }

        writeLE32(out, 0, pid)
        writeLE32(out, 4, otid)

        val cleanNick = mon.nickname.ifBlank { getSpeciesName(mon.nationalDex).uppercase() }
        val nickBytes = RetroCharset.encodeGen3String(cleanNick, 10)
        System.arraycopy(nickBytes, 0, out, 8, 10)

        out[18] = (if (mon.language in 1..8) mon.language else PkLegalityAndDataEngine.defaultLanguageForLocale()).toByte()
        out[19] = 0x02.toByte() // HAS_SPECIES_FLAG obligatorio en Gen 3

        val cleanOt = if (!isGenericPlaceholderTrainerName(mon.otName)) mon.otName else "RED"
        val otBytes = RetroCharset.encodeGen3String(cleanOt, 7)
        System.arraycopy(otBytes, 0, out, 20, 7)

        out[27] = 0
        out[30] = 0
        out[31] = 0

        val decBlocks = Array(4) { ByteArray(12) }

        // Bloque 0: Growth
        val internalSpecies = nationalToGen3Internal(mon.nationalDex)
        val lvl = mon.level.coerceIn(1, 100)
        val exp = if (mon.exp > 0 && estimateLevelFromExp(mon.nationalDex, mon.exp) == lvl) {
            mon.exp
        } else {
            getExpForLevel(mon.nationalDex, lvl)
        }
        writeLE16(decBlocks[0], 0, internalSpecies)
        writeLE16(decBlocks[0], 2, mon.heldItem.coerceIn(0, 376))
        writeLE32(decBlocks[0], 4, exp.toLong())
        decBlocks[0][8] = 0.toByte()
        decBlocks[0][9] = 70.toByte()

        // Bloque 1: Attacks
        val m1 = if (mon.move1 in 1..354) mon.move1 else 33
        val m2 = if (mon.move2 in 1..354) mon.move2 else 0
        val m3 = if (mon.move3 in 1..354) mon.move3 else 0
        val m4 = if (mon.move4 in 1..354) mon.move4 else 0
        writeLE16(decBlocks[1], 0, m1)
        writeLE16(decBlocks[1], 2, m2)
        writeLE16(decBlocks[1], 4, m3)
        writeLE16(decBlocks[1], 6, m4)
        decBlocks[1][8] = 35.toByte()
        decBlocks[1][9] = (if (m2 != 0) 30 else 0).toByte()
        decBlocks[1][10] = (if (m3 != 0) 30 else 0).toByte()
        decBlocks[1][11] = (if (m4 != 0) 30 else 0).toByte()

        // Bloque 2: EVs & Condition
        decBlocks[2][0] = mon.evHp.coerceIn(0, 255).toByte()
        decBlocks[2][1] = mon.evAtk.coerceIn(0, 255).toByte()
        decBlocks[2][2] = mon.evDef.coerceIn(0, 255).toByte()
        decBlocks[2][3] = mon.evSpd.coerceIn(0, 255).toByte()
        decBlocks[2][4] = mon.evSpa.coerceIn(0, 255).toByte()
        decBlocks[2][5] = mon.evSpdDef.coerceIn(0, 255).toByte()

        // Bloque 3: Misc
        decBlocks[3][0] = (mon.pokerus and 0xFF).toByte()
        decBlocks[3][1] = (if (mon.metLocation in 1..255) mon.metLocation else 88).toByte()
        val metLevel = lvl and 0x7F
        val gameOfOrigin = if (mon.originGame in 1..5) mon.originGame else 4
        val pokeBall = mon.pokeBall.coerceIn(1, 12)
        val originsInfo = metLevel or (gameOfOrigin shl 7) or (pokeBall shl 11) or ((mon.otGender and 0x01) shl 15)
        writeLE16(decBlocks[3], 2, originsInfo)

        val ivData = (mon.ivHp and 0x1F) or
                ((mon.ivAtk and 0x1F) shl 5) or
                ((mon.ivDef and 0x1F) shl 10) or
                ((mon.ivSpd and 0x1F) shl 15) or
                ((mon.ivSpa and 0x1F) shl 20) or
                ((mon.ivSpdDef and 0x1F) shl 25)
        writeLE32(decBlocks[3], 4, ivData.toLong() and 0xFFFFFFFFL)

        // Bit 31 (0x80000000L) es Obedience Flag obligatorio en Gen 3 para que Mew (#151) y Deoxys (#386) obedezcan
        val ribbons = if (mon.nationalDex == 151 || mon.nationalDex == 386) 0x80000000L else 0L
        writeLE32(decBlocks[3], 8, ribbons)

        val orderIdx = ((pid and 0xFFFFFFFFL) % 24).toInt()
        val blockOrder = BLOCK_ORDERS[orderIdx]
        val unencryptedData = ByteArray(48)

        for (pos in 0..3) {
            val blkType = blockOrder[pos]
            System.arraycopy(decBlocks[blkType], 0, unencryptedData, pos * 12, 12)
        }

        var dataChecksum = 0
        for (i in 0 until 48 step 2) {
            val s = (unencryptedData[i].toInt() and 0xFF) or ((unencryptedData[i + 1].toInt() and 0xFF) shl 8)
            dataChecksum = (dataChecksum + s) and 0xFFFF
        }
        writeLE16(out, 28, dataChecksum)

        val key = pid xor otid
        for (i in 0 until 12) {
            val word = (unencryptedData[i * 4].toLong() and 0xFFL) or
                    ((unencryptedData[i * 4 + 1].toLong() and 0xFFL) shl 8) or
                    ((unencryptedData[i * 4 + 2].toLong() and 0xFFL) shl 16) or
                    ((unencryptedData[i * 4 + 3].toLong() and 0xFFL) shl 24)
            val encWord = (word xor key) and 0xFFFFFFFFL
            writeLE32(out, 32 + (i * 4), encWord)
        }

        return out
    }

    private fun isRawGen3SlotValidForMonster(raw: ByteArray, mon: UniversalMonster): Boolean {
        if ((raw[19].toInt() and 0x02) == 0) return false
        val rawOt = RetroCharset.decodeGen3String(raw, 20, 7)
        if (isGenericPlaceholderTrainerName(rawOt)) return false

        val pid = readLE32(raw, 0)
        val otid = readLE32(raw, 4)
        val key = (pid xor otid).toInt()
        val orderIdx = ((pid and 0xFFFFFFFFL) % 24).toInt()
        val blockOrder = BLOCK_ORDERS[orderIdx]
        val growthPos = blockOrder.indexOf(0)
        val growthWord = readLE32(raw, 32 + (growthPos * 12)).toInt() xor key
        val internalSpecies = growthWord and 0xFFFF
        return gen3InternalToNational(internalSpecies) == mon.nationalDex
    }

    // -----------------------------------------------------------------------------------------
    // 7. CURVAS DE EXPERIENCIA EXACTAS (GEN 1 - GEN 3)
    // -----------------------------------------------------------------------------------------

    // Exact official EXP growth rate group for National Dex 1..807
    // (0=MediumFast, 1=Erratic, 2=Fluctuating, 3=MediumSlow, 4=Fast, 5=Slow)
    // Verified directly against Pokémon Ultra Moon personal table (a/0/1/7 @ +0x15).
    private const val GROWTH_RATES_1_807 =
        "33333333300000033300000000003333334400440033300000000000055333333333333553330000" +
        "00000000055333000000055000000055400000055000005555500000000005555555553333333333" +
        "00004444055044440033334403333433000003040000003044003530000554004555500005400000" +
        "54555555553333333333000000000333333330055500225551113332240443455500550012322552" +
        "20004443333311124400220011111103444454300033311154555555555555555533333333333300" +
        "33333331111000330000000422004344400000043055553355550051155530050004000350504005" +
        "55555555555355333333333003330000000044333003330000433333300333333000003333300000" +
        "00000000334433333300555000000000400003335550033355500000033000000555500555555555" +
        "55555555533333333300333000330000000000000000000000055000000000555540000000055555" +
        "53333333330000000000000004000000000000003334550000455350000055555555555555555555" +
        "5555555"

    private fun getGrowthRateGroup(natDex: Int): Int {
        return if (natDex in 1..GROWTH_RATES_1_807.length) {
            GROWTH_RATES_1_807[natDex - 1] - '0'
        } else {
            0
        }
    }

    fun getExpForLevel(natDex: Int, level: Int): Int {
        val n = level.coerceIn(1, 100)
        if (n == 1) return 0
        val nl = n.toLong()
        val n3 = nl * nl * nl
        return when (getGrowthRateGroup(natDex)) {
            1 -> when { // Erratic
                n < 50 -> (n3 * (100L - nl)) / 50L
                n < 68 -> (n3 * (150L - nl)) / 100L
                n < 98 -> (n3 * ((1911L - 10L * nl) / 3L)) / 500L
                else -> (n3 * (160L - nl)) / 100L
            }.toInt()
            2 -> when { // Fluctuating
                n < 15 -> (n3 * (((nl + 1L) / 3L) + 24L)) / 50L
                n < 36 -> (n3 * (nl + 14L)) / 50L
                else -> (n3 * ((nl / 2L) + 32L)) / 50L
            }.toInt()
            3 -> ((6L * n3) / 5L - (15L * nl * nl) + (100L * nl) - 140L).coerceAtLeast(1L).toInt() // Medium Slow
            4 -> ((4L * n3) / 5L).toInt() // Fast
            5 -> ((5L * n3) / 4L).toInt() // Slow
            else -> n3.toInt()            // Medium Fast
        }
    }

    internal fun estimateLevelFromExp(natDex: Int, exp: Int): Int {
        if (exp <= 0) return 1
        var bestLvl = 1
        for (lvl in 1..100) {
            if (exp >= getExpForLevel(natDex, lvl)) {
                bestLvl = lvl
            } else {
                break
            }
        }
        return bestLvl
    }

    // -----------------------------------------------------------------------------------------
    // 8. CONVERSIÓN Y REGLAS INTERGENERACIONALES
    // -----------------------------------------------------------------------------------------

    data class TransferResult(
        val success: Boolean,
        val monster: UniversalMonster? = null,
        val errorMessage: String? = null,
        val sanitizationNotes: List<String> = emptyList()
    )

    private fun compactMovesForGen(m1: Int, m2: Int, m3: Int, m4: Int, maxMoveId: Int, targetGen: Int): IntArray {
        val raw = intArrayOf(m1, m2, m3, m4)
        val out = IntArray(4)
        val seen = HashSet<Int>()
        var idx = 0
        for (m in raw) {
            val sanitized = when (targetGen) {
                1 -> sanitizeMoveGen1(m)
                2 -> sanitizeMoveGen2(m)
                else -> if (m in 1..maxMoveId) m else 0
            }
            if (sanitized > 0 && seen.add(sanitized) && idx < 4) {
                out[idx++] = sanitized
            }
        }
        if (out[0] == 0) {
            out[0] = 33 // Placaje por seguridad
        }
        return out
    }

    fun canTransferToGen(monster: UniversalMonster, targetGen: Int): TransferResult {
        val saveGen = when (targetGen) {
            1 -> SaveGeneration.GEN1
            2 -> SaveGeneration.GEN2
            3 -> SaveGeneration.GEN3
            4 -> SaveGeneration.GEN4_HGSS
            5 -> SaveGeneration.GEN5_B2W2
            6 -> SaveGeneration.GEN6_ORAS
            7 -> SaveGeneration.GEN7_USUM
            else -> SaveGeneration.UNKNOWN
        }
        return canTransferToGen(monster, saveGen)
    }

    fun canTransferToGen(monster: UniversalMonster, targetSaveGen: SaveGeneration): TransferResult {
        if (targetSaveGen == SaveGeneration.UNKNOWN || targetSaveGen.generationNumber !in 1..7) {
            return TransferResult(false, null, com.retrosnes.emulator.ui.AppLanguageManager.tr("Unknown target generation or invalid save file.", "Generación destino desconocida o partida no válida."))
        }
        repairLegacyCorruptedMonster(monster)

        val targetGen = targetSaveGen.generationNumber
        val notes = mutableListOf<String>()

        val maxDex = targetSaveGen.maxNationalDex
        if (monster.nationalDex !in 1..maxDex) {
            return TransferResult(
                false,
                null,
                com.retrosnes.emulator.ui.AppLanguageManager.tr(
                    "Cannot transfer to ${targetSaveGen.displayName}: Species #${monster.nationalDex} (${monster.displayName}) exceeds this edition's limit (#$maxDex).",
                    "No se puede transferir a ${targetSaveGen.displayName}: Especie #${monster.nationalDex} (${monster.displayName}) supera el límite (#$maxDex) de esta edición."
                )
            )
        }

        val maxMove = targetSaveGen.maxMoveId
        val rawMoves = intArrayOf(monster.move1, monster.move2, monster.move3, monster.move4)
        val moves = IntArray(4)
        var outIdx = 0
        for (m in rawMoves) {
            if (m > 0 && m > maxMove) {
                val mName = PkLegalityAndDataEngine.getMoveInfo(m).name
                notes.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                    "Move $mName (#$m) removed (does not exist in ${targetSaveGen.displayName}).",
                    "Ataque $mName (#$m) retirado (no existe en ${targetSaveGen.displayName})."
                ))
            } else if (m in 1..maxMove && !moves.contains(m) && outIdx < 4) {
                moves[outIdx++] = m
            }
        }
        if (moves[0] == 0) {
            val fallback = PkLegalityAndDataEngine.getRecommendedLegalMovesForSpecies(
                monster.nationalDex,
                monster.level.coerceIn(1, 100),
                targetGen
            ).firstOrNull { it in 1..maxMove } ?: 33
            moves[0] = fallback.coerceIn(1, maxMove)
            notes.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "Assigned ${PkLegalityAndDataEngine.getMoveInfo(moves[0]).name} as a safe base move.",
                "Se asignó ${PkLegalityAndDataEngine.getMoveInfo(moves[0]).name} como movimiento base seguro."
            ))
        }

        val mappedItem = if (targetGen == 1) {
            0
        } else {
            PkLegalityAndDataEngine.mapOrSanitizeItemForSaveGen(monster.heldItem, monster.sourceGen, targetSaveGen)
        }
        if (monster.heldItem > 0 && mappedItem == 0) {
            notes.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "Held item removed (incompatible with ${targetSaveGen.displayName}).",
                "Objeto equipado retirado (incompatible con ${targetSaveGen.displayName})."
            ))
        }

        val maxBall = targetSaveGen.maxBallId
        val safeBall = if (monster.pokeBall in 1..maxBall) monster.pokeBall else 4
        if (monster.pokeBall != safeBall) {
            notes.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "Poké Ball adjusted to standard Poké Ball (incompatible with ${targetSaveGen.displayName}).",
                "Poké Ball ajustada a Poké Ball estándar (incompatible con ${targetSaveGen.displayName})."
            ))
        }

        val safeAbility = sanitizeAbilityForGeneration(monster.abilityId, targetSaveGen)
        if (monster.abilityId > 0 && targetSaveGen.maxAbilityId > 0 && monster.abilityId > targetSaveGen.maxAbilityId) {
            notes.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "Ability #${monster.abilityId} does not exist in ${targetSaveGen.displayName}; adjusted to a valid one (#$safeAbility).",
                "Habilidad #${monster.abilityId} no existe en ${targetSaveGen.displayName}; se ajustó a una válida (#$safeAbility)."
            ))
        }

        val safeForm = sanitizeFormForGeneration(monster.nationalDex, monster.formId, targetSaveGen)
        if (monster.formId > 0 && safeForm != monster.formId) {
            notes.add(com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "Form #${monster.formId} does not exist in ${targetSaveGen.displayName}; normalized to base form (#$safeForm).",
                "Forma #${monster.formId} no existe en ${targetSaveGen.displayName}; se normalizó a forma base (#$safeForm)."
            ))
        }

        val safeGender = PkLegalityAndDataEngine.sanitizeGenderForSpecies(monster.nationalDex, monster.gender)
        val cal = java.util.Calendar.getInstance()
        val safeYear = if (targetGen >= 4 && monster.metYear !in 2000..2099) cal.get(java.util.Calendar.YEAR) else monster.metYear
        val safeMonth = if (targetGen >= 4 && monster.metMonth !in 1..12) cal.get(java.util.Calendar.MONTH) + 1 else monster.metMonth
        val safeDay = if (targetGen >= 4 && monster.metDay !in 1..31) cal.get(java.util.Calendar.DAY_OF_MONTH) else monster.metDay
        val sameGenFamily = monster.sourceGen == targetGen
        val safeOriginGame = if (sameGenFamily) monster.originGame else 0
        val safeMetLocation = if (sameGenFamily) monster.metLocation else 0

        val safeLevel = monster.level.coerceIn(1, 100)
        val minExp = getExpForLevel(monster.nationalDex, safeLevel)
        val maxExp = if (safeLevel >= 100) minExp else (getExpForLevel(monster.nationalDex, safeLevel + 1) - 1).coerceAtLeast(minExp)
        val safeExp = if (monster.exp in minExp..maxExp) monster.exp else minExp

        val maxEvPerStat = if (targetGen >= 6) 252 else 255
        val evs = intArrayOf(
            monster.evHp.coerceIn(0, maxEvPerStat),
            monster.evAtk.coerceIn(0, maxEvPerStat),
            monster.evDef.coerceIn(0, maxEvPerStat),
            monster.evSpd.coerceIn(0, maxEvPerStat),
            monster.evSpa.coerceIn(0, maxEvPerStat),
            monster.evSpdDef.coerceIn(0, maxEvPerStat)
        )
        var evSum = evs.sum()
        if (evSum > 510) {
            val scale = 510.0 / evSum.toDouble()
            for (i in evs.indices) evs[i] = (evs[i] * scale).toInt().coerceIn(0, maxEvPerStat)
            evSum = evs.sum()
            var idx = 0
            while (evSum > 510 && idx < evs.size) {
                val cut = minOf(evs[idx], evSum - 510)
                evs[idx] -= cut
                evSum -= cut
                idx++
            }
        }

        val maxNickLen = if (targetGen >= 6) 12 else 10
        val maxOtLen = if (targetGen >= 6) 12 else 7
        val safeNick = monster.nickname.ifBlank { getSpeciesName(monster.nationalDex).uppercase() }.trim().take(maxNickLen)
        val safeOt = monster.otName.ifBlank { "SF-EMU" }.trim().take(maxOtLen)
        val safeTid = monster.otId and 0xFFFF
        val safeSid = monster.otSid and 0xFFFF
        val safeNature = monster.effectiveNature.coerceIn(0, 24)

        val movesUnchanged = moves[0] == monster.move1 && moves[1] == monster.move2 &&
            moves[2] == monster.move3 && moves[3] == monster.move4
        val unchangedCore = movesUnchanged &&
            mappedItem == monster.heldItem &&
            safeBall == monster.pokeBall &&
            safeAbility == monster.abilityId &&
            safeForm == monster.formId &&
            safeLevel == monster.level &&
            safeExp == monster.exp &&
            evs[0] == monster.evHp && evs[1] == monster.evAtk && evs[2] == monster.evDef &&
            evs[3] == monster.evSpd && evs[4] == monster.evSpa && evs[5] == monster.evSpdDef &&
            safeNick == monster.nickname && safeOt == monster.otName

        val converted = monster.copy(
            nickname = safeNick,
            level = safeLevel,
            exp = safeExp,
            move1 = moves[0],
            move2 = moves[1],
            move3 = moves[2],
            move4 = moves[3],
            ivHp = monster.ivHp.coerceIn(0, 31),
            ivAtk = monster.ivAtk.coerceIn(0, 31),
            ivDef = monster.ivDef.coerceIn(0, 31),
            ivSpd = monster.ivSpd.coerceIn(0, 31),
            ivSpa = monster.ivSpa.coerceIn(0, 31),
            ivSpdDef = monster.ivSpdDef.coerceIn(0, 31),
            evHp = evs[0],
            evAtk = evs[1],
            evDef = evs[2],
            evSpd = evs[3],
            evSpa = evs[4],
            evSpdDef = evs[5],
            otName = safeOt,
            otId = safeTid,
            otSid = safeSid,
            abilityId = safeAbility,
            formId = safeForm,
            heldItem = mappedItem,
            pokeBall = safeBall,
            nature = safeNature,
            metYear = safeYear,
            metMonth = safeMonth,
            metDay = safeDay,
            gender = safeGender,
            originGame = safeOriginGame,
            metLocation = safeMetLocation,
            rawGen3Bytes = if (targetGen == 3 && monster.sourceGen == 3 && unchangedCore) monster.rawGen3Bytes else null,
            rawNdsBytes = if (targetGen in 4..5 && monster.sourceGen == targetGen && unchangedCore) monster.rawNdsBytes else null,
            raw3dsBytes = if (targetGen in 6..7 && monster.sourceGen == targetGen && unchangedCore) monster.raw3dsBytes else null
        )
        return TransferResult(true, converted, sanitizationNotes = notes)
    }

    // -----------------------------------------------------------------------------------------
    // 9. UTILIDADES BINARIAS LITTLE-ENDIAN
    // -----------------------------------------------------------------------------------------

    private fun readLE16(data: ByteArray, offset: Int): Int {
        if (offset < 0 || offset + 2 > data.size) return 0
        return (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)
    }

    private fun readLE32(data: ByteArray, offset: Int): Long {
        if (offset < 0 || offset + 4 > data.size) return 0L
        val b0 = data[offset].toLong() and 0xFFL
        val b1 = data[offset + 1].toLong() and 0xFFL
        val b2 = data[offset + 2].toLong() and 0xFFL
        val b3 = data[offset + 3].toLong() and 0xFFL
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    private fun writeLE16(data: ByteArray, offset: Int, value: Int) {
        if (offset < 0 || offset + 2 > data.size) return
        data[offset] = (value and 0xFF).toByte()
        data[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun writeLE32(data: ByteArray, offset: Int, value: Long) {
        if (offset < 0 || offset + 4 > data.size) return
        data[offset] = (value and 0xFFL).toByte()
        data[offset + 1] = ((value ushr 8) and 0xFFL).toByte()
        data[offset + 2] = ((value ushr 16) and 0xFFL).toByte()
        data[offset + 3] = ((value ushr 24) and 0xFFL).toByte()
    }
}
