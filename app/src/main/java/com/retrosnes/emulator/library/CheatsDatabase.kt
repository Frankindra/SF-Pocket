package com.retrosnes.emulator.library

data class PresetCheat(
    val title: String,
    val description: String,
    val code: String,
    val category: String = "General"
)

data class GameCheatsPreset(
    val gameTitleKeyword: String,
    val console: ConsoleType,
    val gameDisplayName: String,
    val cheats: List<PresetCheat>
)

object CheatsDatabase {

    val catalog = listOf(
        // =========================================================================
        // ============================ NINTENDO 64 ================================
        // =========================================================================
        GameCheatsPreset("mario 64", ConsoleType.N64, "Super Mario 64", listOf(
            PresetCheat("100 Vidas", "Vidas infinitas fijadas en 100", "8133B17E 0064", "Vidas"),
            PresetCheat("Salud Máxima / Infinita", "Energía siempre al 100%", "8133B176 0800", "Salud"),
            PresetCheat("120 Estrellas", "Desbloquea todas las 120 estrellas", "8133B218 0078", "Progreso"),
            PresetCheat("Salto Lunar (Gravedad Cero)", "Saltos flotantes gigantescos", "8133B1BC 4220", "Habilidad"),
            PresetCheat("100 Monedas", "Monedas infinitas para la estrella", "8133B17C 0064", "Ítems")
        )),

        GameCheatsPreset("kart 64", ConsoleType.N64, "Mario Kart 64", listOf(
            PresetCheat("Turbo Permanente (Champiñón)", "Aceleración y velocidad supersónica", "800DC57B 0003", "Turbo"),
            PresetCheat("Desbloquear Copas y Oro", "Todos los trofeos de oro ganados", "800DC568 0004", "Progreso")
        )),

        GameCheatsPreset("ocarina", ConsoleType.N64, "The Legend of Zelda: Ocarina of Time", listOf(
            PresetCheat("Salud Infinita", "Corazones siempre al máximo", "8011A600 0140", "Salud"),
            PresetCheat("Magia Infinita", "Barra de magia verde inagotable", "8011A603 0060", "Magia"),
            PresetCheat("500 Rupias Máximas", "Bolsa de rupias al límite", "8011A604 01F4", "Economía")
        )),

        GameCheatsPreset("majora", ConsoleType.N64, "The Legend of Zelda: Majora\'s Mask", listOf(
            PresetCheat("Salud Infinita", "Corazones siempre llenos", "801EF690 0140", "Salud"),
            PresetCheat("Detener el Tiempo", "El reloj de los 3 días no avanza", "801EF67C 0000", "Tiempo"),
            PresetCheat("500 Rupias", "Bolsa de rupias al máximo", "801EF694 01F4", "Economía")
        )),

        GameCheatsPreset("smash", ConsoleType.N64, "Super Smash Bros 64", listOf(
            PresetCheat("Vidas Infinitas P1", "5 vidas que nunca disminuyen", "800A4930 0005", "Vidas"),
            PresetCheat("Desbloquear Personajes", "Luigi, Ness, Captain Falcon y Jigglypuff", "800A49E4 000F", "Progreso")
        )),

        GameCheatsPreset("banjo", ConsoleType.N64, "Banjo-Kazooie", listOf(
            PresetCheat("Salud Infinita", "Panales de vida al máximo", "80385F97 0008", "Salud"),
            PresetCheat("Plumas Rojas y Doradas (100)", "Vuelo e invulnerabilidad infinita", "80385F8C 0064", "Ítems")
        )),

        GameCheatsPreset("goldeneye", ConsoleType.N64, "GoldenEye 007", listOf(
            PresetCheat("Salud Infinita 007", "Blindaje y chaleco impenetrables", "8002A8C0 0001", "Salud"),
            PresetCheat("Munición Infinita", "Disparos sin recargar", "8002A8C4 0001", "Combate")
        )),

        // =========================================================================
        // ============================= PLAYSTATION 1 =============================
        // =========================================================================
        GameCheatsPreset("crash", ConsoleType.PSX, "Crash Bandicoot Series", listOf(
            PresetCheat("99 Vidas Infinitas", "Vidas siempre al máximo de 99", "8006C7E0 0063", "Vidas"),
            PresetCheat("Máscara Aku Aku Dorada", "Invulnerabilidad permanente", "8006C7E4 0002", "Poder")
        )),

        GameCheatsPreset("spyro", ConsoleType.PSX, "Spyro the Dragon", listOf(
            PresetCheat("99 Vidas Infinitas", "Vidas ilimitadas", "80075844 0063", "Vidas")
        )),

        GameCheatsPreset("castlevania", ConsoleType.PSX, "Castlevania: Symphony of the Night", listOf(
            PresetCheat("Salud HP Infinita (Alucard)", "Vida siempre en 999", "80097BA0 03E7", "Salud"),
            PresetCheat("Maná MP Infinito", "Magia siempre en 999", "80097BA4 03E7", "Magia"),
            PresetCheat("Oro Máximo ($999,999)", "Dinero ilimitado en la tienda del bibliotecario", "80097C08 FFFF", "Economía")
        )),

        GameCheatsPreset("tekken", ConsoleType.PSX, "Tekken 3", listOf(
            PresetCheat("Salud Infinita P1", "Vida máxima que no baja en combate", "800A9E74 0082", "Combate"),
            PresetCheat("Desbloquear Todos los Luchadores", "Roster completo desbloqueado", "800A9E90 FFFF", "Progreso")
        )),

        GameCheatsPreset("resident", ConsoleType.PSX, "Resident Evil 2 / 3", listOf(
            PresetCheat("Salud Infinita", "Estado SIEMPRE en Fine / Salud al 100%", "800C7E58 00C8", "Salud"),
            PresetCheat("Munición Infinita", "Armas con 255 balas sin fin", "800C7E80 00FF", "Armas")
        )),

        // =========================================================================
        // =========================== NINTENDO DS =================================
        // =========================================================================
        GameCheatsPreset("heartgold", ConsoleType.NDS, "Pokemon HeartGold / SoulSilver", listOf(
            PresetCheat("999x Master Balls en Bolsa", "Presiona L+R en el juego y abre la mochila", "94000130 FCFF0000 62111880 00000000 B2111880 00000000 D5000000 03E70001 C0000000 00000000 D6000000 00000D14 D2000000 00000000", "Objetos"),
            PresetCheat("999x Caramelos Raros en Bolsa", "Presiona L+R en el juego y abre la mochila", "94000130 FCFF0000 62111880 00000000 B2111880 00000000 D5000000 03E70032 C0000000 00000000 D6000000 00000D18 D2000000 00000000", "Objetos"),
            PresetCheat("Dinero Máximo ($999,999)", "Presiona L+R en el juego", "94000130 FCFF0000 62111880 00000000 B2111880 00000000 00000088 000F423F D2000000 00000000", "Economía"),
            PresetCheat("Evento Flauta Azur (Arceus)", "Presiona L+R y habla con el repartidor en la Tienda", "94000130 FCFF0000 B2111880 00000000 00000074 00000001 D2000000 00000000", "Eventos"),
            PresetCheat("Traspasar Paredes (Walk Through Walls)", "Mantén presionado el botón B mientras caminas", "94000130 FFD70000 1205F410 00000200 D2000000 00000000 94000130 FFD50000 1205F410 00001C1B D2000000 00000000", "Exploración")
        )),

        GameCheatsPreset("soulsilver", ConsoleType.NDS, "Pokemon SoulSilver", listOf(
            PresetCheat("999x Master Balls en Bolsa", "Presiona L+R en el juego y abre la mochila", "94000130 FCFF0000 62111880 00000000 B2111880 00000000 D5000000 03E70001 C0000000 00000000 D6000000 00000D14 D2000000 00000000", "Objetos"),
            PresetCheat("999x Caramelos Raros en Bolsa", "Presiona L+R en el juego y abre la mochila", "94000130 FCFF0000 62111880 00000000 B2111880 00000000 D5000000 03E70032 C0000000 00000000 D6000000 00000D18 D2000000 00000000", "Objetos"),
            PresetCheat("Dinero Máximo ($999,999)", "Presiona L+R en el juego", "94000130 FCFF0000 62111880 00000000 B2111880 00000000 00000088 000F423F D2000000 00000000", "Economía"),
            PresetCheat("Traspasar Paredes (Walk Through Walls)", "Mantén presionado el botón B mientras caminas", "94000130 FFD70000 1205F410 00000200 D2000000 00000000 94000130 FFD50000 1205F410 00001C1B D2000000 00000000", "Exploración")
        )),

        GameCheatsPreset("platino", ConsoleType.NDS, "Pokemon Platino / Diamond / Pearl", listOf(
            PresetCheat("999x Master Balls en Bolsa", "Presiona L+R en partida y abre la mochila", "94000130 FCFF0000 62101140 00000000 B2101140 00000000 D5000000 03E70001 C0000000 00000000 D6000000 00000644 D2000000 00000000", "Objetos"),
            PresetCheat("999x Caramelos Raros", "Presiona L+R en partida y abre la mochila", "94000130 FCFF0000 62101140 00000000 B2101140 00000000 D5000000 03E70032 C0000000 00000000 D6000000 00000648 D2000000 00000000", "Objetos"),
            PresetCheat("Dinero Máximo ($999,999)", "Presiona L+R en partida", "94000130 FCFF0000 62101140 00000000 B2101140 00000000 00000088 000F423F D2000000 00000000", "Economía"),
            PresetCheat("Evento Carta del Prof. Oak (Shaymin)", "Presiona L+R y entra a la Tienda Pokémon", "94000130 FCFF0000 B2101140 00000000 00000078 00000001 D2000000 00000000", "Eventos"),
            PresetCheat("Evento Carné Socio (Darkrai)", "Presiona L+R y entra a la Tienda Pokémon", "94000130 FCFF0000 B2101140 00000000 0000007C 00000001 D2000000 00000000", "Eventos")
        )),

        GameCheatsPreset("blanco", ConsoleType.NDS, "Pokemon Blanco / Negro (1 y 2)", listOf(
            PresetCheat("999x Master Balls en Bolsa", "Presiona L+R en el juego", "94000130 FCFF0000 B2000024 00000000 D5000000 03E70001 C0000000 00000000 D6000000 00018598 D2000000 00000000", "Objetos"),
            PresetCheat("999x Caramelos Raros", "Presiona L+R en el juego", "94000130 FCFF0000 B2000024 00000000 D5000000 03E70032 C0000000 00000000 D6000000 0001859C D2000000 00000000", "Objetos"),
            PresetCheat("Dinero Máximo ($999,999)", "Presiona L+R en el juego", "94000130 FCFF0000 B2000024 00000000 00018558 000F423F D2000000 00000000", "Economía"),
            PresetCheat("Ticket Libertad (Victini)", "Presiona L+R y habla con el repartidor en el centro", "94000130 FCFF0000 B2000024 00000000 00018500 00000001 D2000000 00000000", "Eventos")
        )),

        GameCheatsPreset("new super mario", ConsoleType.NDS, "New Super Mario Bros DS", listOf(
            PresetCheat("99 Vidas Infinitas", "Vidas fijadas al máximo", "020CA910 00000063", "Vidas"),
            PresetCheat("Mario Siempre Gigante (Mega Champiñón)", "Mario indestructible de tamaño de pantalla", "020CA92C 00000005", "Poder"),
            PresetCheat("99 Monedas Infinitas", "Monedas siempre en 99", "020CA914 00000063", "Ítems")
        )),

        GameCheatsPreset("mario kart ds", ConsoleType.NDS, "Mario Kart DS", listOf(
            PresetCheat("Plátanos Infinitos", "Soltar plátanos sin límite", "02165038 00000001", "Ítems")
        )),

        // =========================================================================
        // ========================= GAME BOY ADVANCE ==============================
        // =========================================================================
        GameCheatsPreset("esmeralda", ConsoleType.GBA, "Pokemon Esmeralda", listOf(
            PresetCheat("Master Balls Infinitas en PC", "Retirar desde el PC del Centro Pokémon", "02025A94 000103E7", "Objetos"),
            PresetCheat("Caramelos Raros Infinitos en PC", "Retirar desde el PC del Centro Pokémon", "02025A96 004403E7", "Objetos"),
            PresetCheat("Dinero Máximo ($999,999)", "Dinero al límite", "02025924 000F423F", "Economía"),
            PresetCheat("Ticket Místico (Lugia y Ho-Oh)", "Habilita el barco hacia Roca Ombligo", "02025A98 01130001", "Eventos"),
            PresetCheat("Ticket Aurora (Deoxys)", "Habilita el barco hacia Isla Origen", "02025A9A 01140001", "Eventos"),
            PresetCheat("Mapa Viejo (Mew)", "Habilita el barco hacia Isla Suprema", "02025A9C 01780001", "Eventos"),
            PresetCheat("Traspasar Paredes (Walk Through Walls)", "Atravesar árboles, paredes y agua", "02036F6C 00000001", "Exploración")
        )),

        GameCheatsPreset("rojo fuego", ConsoleType.GBA, "Pokemon Rojo Fuego / Verde Hoja", listOf(
            PresetCheat("Master Balls Infinitas en PC", "Retirar desde el PC del Centro Pokémon", "02025840 000103E7", "Objetos"),
            PresetCheat("Caramelos Raros Infinitos en PC", "Retirar desde el PC del Centro Pokémon", "02025842 004403E7", "Objetos"),
            PresetCheat("Dinero Máximo ($999,999)", "Fondos al límite", "02024EAC 000F423F", "Economía"),
            PresetCheat("Ticket Místico (Lugia y Ho-Oh)", "Permite navegar a Roca Ombligo", "02025844 01130001", "Eventos"),
            PresetCheat("Ticket Aurora (Deoxys)", "Permite navegar a Isla Origen", "02025846 01140001", "Eventos"),
            PresetCheat("Ori-Ticket (Islas Sete)", "Permite navegar a las 7 islas", "02025848 01720001", "Eventos"),
            PresetCheat("Traspasar Paredes (Walk Through Walls)", "Caminar libremente por el mapa", "020370BC 00000001", "Exploración")
        )),

        GameCheatsPreset("minish", ConsoleType.GBA, "The Legend of Zelda: The Minish Cap", listOf(
            PresetCheat("Salud Infinita Link", "Corazones siempre al máximo", "02002AEA 0050", "Salud"),
            PresetCheat("999 Rupias Máximas", "Bolsa de rupias llena", "02002AE8 03E7", "Economía")
        )),

        GameCheatsPreset("metroid fusion", ConsoleType.GBA, "Metroid Fusion", listOf(
            PresetCheat("Energía Infinita (Samus)", "Tanques de vida que no bajan", "03001550 03E7", "Salud"),
            PresetCheat("Misiles Infinitos", "Munición de misiles al máximo", "03001554 03E7", "Armas")
        )),

        GameCheatsPreset("aria of sorrow", ConsoleType.GBA, "Castlevania: Aria of Sorrow", listOf(
            PresetCheat("Salud HP Infinita (Soma)", "Puntos de vida al máximo", "020000BC 03E7", "Salud"),
            PresetCheat("Maná MP Infinito", "Puntos de magia inagotables", "020000BE 03E7", "Magia"),
            PresetCheat("Oro Máximo ($999,999)", "Dinero infinito con Hammer", "020000D0 000F423F", "Economía")
        )),

        // =========================================================================
        // ========================== GAME BOY / COLOR =============================
        // =========================================================================
        GameCheatsPreset("pokemon rojo", ConsoleType.GB, "Pokemon Rojo / Azul / Amarillo", listOf(
            PresetCheat("Master Balls Infinitas (Objeto 1)", "99 Master Balls en la primera ranura de la mochila", "01011ED3\n01631FD3", "Objetos"),
            PresetCheat("Caramelos Raros Infinitos (Objeto 1)", "99 Caramelos Raros en la primera ranura", "01281ED3\n01631FD3", "Objetos"),
            PresetCheat("Dinero Infinito ($999,999)", "Monedas al máximo", "019946D3\n019947D3\n019948D3", "Economía"),
            PresetCheat("Derrotar de 1 Golpe", "Los rivales caen con cualquier ataque", "0100E5CF", "Combate"),
            PresetCheat("Traspasar Paredes", "Atravesar colisiones", "010156CE", "Exploración")
        )),

        GameCheatsPreset("pokemon oro", ConsoleType.GB, "Pokemon Oro / Plata / Cristal", listOf(
            PresetCheat("Master Balls Infinitas (Ranura 1)", "99 Master Balls en la mochila", "0101E2D8\n0163E3D8", "Objetos"),
            PresetCheat("Caramelos Raros Infinitos (Ranura 1)", "99 Caramelos Raros en la mochila", "0120E2D8\n0163E3D8", "Objetos"),
            PresetCheat("Dinero Infinito ($999,999)", "Fondos al límite", "010F4CD8\n01424DD8\n013F4ED8", "Economía"),
            PresetCheat("Traspasar Paredes", "Caminar libremente por paredes y montañas", "0108A3CE", "Exploración")
        )),

        GameCheatsPreset("link\'s awakening", ConsoleType.GB, "The Legend of Zelda: Link\'s Awakening", listOf(
            PresetCheat("Salud Infinita", "Corazones llenos que no bajan", "01405EDB", "Salud"),
            PresetCheat("999 Rupias Máximas", "Rupias al límite de la bolsa", "01034EDB\n01E74FDB", "Economía")
        )),

        GameCheatsPreset("mario land", ConsoleType.GB, "Super Mario Land (1 y 2)", listOf(
            PresetCheat("99 Vidas Infinitas", "Vidas fijadas en 99", "0163DADA", "Vidas"),
            PresetCheat("Mario Invencible", "Inmunidad total frente a enemigos", "010214D1", "Poder")
        )),

        // =========================================================================
        // ============================== SUPER NINTENDO ===========================
        // =========================================================================
        GameCheatsPreset("super mario world", ConsoleType.SNES, "Super Mario World", listOf(
            PresetCheat("99 Vidas Infinitas", "Vidas siempre en 99", "7E0DBE63", "Vidas"),
            PresetCheat("Yoshi Azul y Capa Permanente", "Volar y pisar con Yoshi azul alado", "7E001902", "Poder"),
            PresetCheat("Tiempo Infinito", "El reloj nunca se agota", "7E0F3109", "Tiempo")
        )),

        GameCheatsPreset("donkey kong country", ConsoleType.SNES, "Donkey Kong Country Series", listOf(
            PresetCheat("Vidas Infinitas", "Vidas siempre al máximo", "7E057563", "Vidas"),
            PresetCheat("99 Bananas Infinitas", "Bananas infinitas para sumar vidas", "7E057363", "Ítems")
        )),

        GameCheatsPreset("past", ConsoleType.SNES, "The Legend of Zelda: A Link to the Past", listOf(
            PresetCheat("Salud Infinita Link", "Corazones siempre llenos", "7EF36D50", "Salud"),
            PresetCheat("Magia Infinita", "Barra verde que no se gasta", "7EF36E80", "Magia"),
            PresetCheat("999 Rupias", "Bolsa de rupias al máximo", "7EF360E7", "Economía")
        )),

        GameCheatsPreset("chrono", ConsoleType.SNES, "Chrono Trigger", listOf(
            PresetCheat("Salud HP Infinita (Equipo)", "Puntos de golpe ilimitados", "7E5E04E7", "Salud"),
            PresetCheat("Maná MP Infinito", "Magia sin límite", "7E5E0663", "Magia"),
            PresetCheat("Oro Máximo", "Dinero infinito para armas y objetos", "7E5E007F", "Economía")
        )),

        GameCheatsPreset("mega man x", ConsoleType.SNES, "Mega Man X Series", listOf(
            PresetCheat("Salud Infinita X", "Barra de vida llena indestructible", "7E0BCF20", "Salud"),
            PresetCheat("9 Vidas Infinitas", "Vidas fijadas en 9", "7E1F8009", "Vidas")
        )),

        GameCheatsPreset("super metroid", ConsoleType.SNES, "Super Metroid", listOf(
            PresetCheat("Energía Infinita (Samus)", "Tanques de energía inagotables", "7E09C2E7", "Salud"),
            PresetCheat("Super Misiles Infinitos", "Munición máxima", "7E09C6E7", "Armas")
        )),

        // =========================================================================
        // ============================ SEGA GENESIS ===============================
        // =========================================================================
        GameCheatsPreset("sonic", ConsoleType.GENESIS, "Sonic the Hedgehog (1, 2, 3)", listOf(
            PresetCheat("Vidas Infinitas", "Vidas siempre fijadas en 9", "FFFE12:09", "Vidas"),
            PresetCheat("999 Anillos Infinitos", "Anillos que no disminuyen al recibir daño", "FFFE20:03E7", "Protección"),
            PresetCheat("Súper Sonic Permanente", "Transformación dorada con velocidad máxima", "FFFFD8:01", "Poder"),
            PresetCheat("Tiempo en Cero (0:00)", "El cronómetro nunca avanza", "FFFE24:00", "Tiempo")
        )),

        GameCheatsPreset("streets of rage", ConsoleType.GENESIS, "Streets of Rage (1, 2, 3)", listOf(
            PresetCheat("Vidas Infinitas P1", "9 vidas de reserva", "FFEF82:09", "Vidas"),
            PresetCheat("Salud Infinita P1", "Barra de energía inagotable", "FFEF84:64", "Salud")
        )),

        GameCheatsPreset("golden axe", ConsoleType.GENESIS, "Golden Axe", listOf(
            PresetCheat("Salud Infinita", "Barra de vida que no baja", "FFA026:60", "Salud"),
            PresetCheat("Pociones Mágicas Máximas", "Magia al límite para ataques titánicos", "FFA028:06", "Magia")
        )),

        // =========================================================================
        // =============================== NES =====================================
        // =========================================================================
        GameCheatsPreset("super mario bros", ConsoleType.NES, "Super Mario Bros (1, 2, 3)", listOf(
            PresetCheat("Vidas Infinitas", "Vidas ilimitadas", "075A:09", "Vidas"),
            PresetCheat("Mario Flor Permanente", "Siempre con bolas de fuego", "0756:02", "Poder"),
            PresetCheat("Tiempo Infinito", "El tiempo no se agota", "07F8:09", "Tiempo")
        )),

        GameCheatsPreset("zelda", ConsoleType.NES, "The Legend of Zelda (NES)", listOf(
            PresetCheat("Corazones Infinitos", "Salud máxima que no disminuye", "066F:50", "Salud"),
            PresetCheat("255 Rupias", "Bolsa llena de rupias", "066D:FF", "Economía"),
            PresetCheat("Bombas Infinitas", "Munición máxima", "0670:08", "Armas")
        )),

        GameCheatsPreset("contra", ConsoleType.NES, "Contra / Super C", listOf(
            PresetCheat("30 Vidas Infinitas", "El código Konami permanente", "0032:1E", "Vidas"),
            PresetCheat("Disparo Expansivo (Spread Gun)", "El arma más poderosa del juego", "00AA:01", "Armas")
        )),

        GameCheatsPreset("mega man 2", ConsoleType.NES, "Mega Man 2", listOf(
            PresetCheat("Salud Infinita Mega Man", "Energía siempre al 100%", "06C0:1C", "Salud"),
            PresetCheat("Energía Infinita en Armas de Jefes", "Disparos especiales sin límite", "06C1:1C", "Armas")
        ))
    )

    fun getPresetsForGame(context: android.content.Context, console: ConsoleType, gameTitle: String): List<PresetCheat> {
        // 1. Catálogo curado con prioridad alta (en español)
        val lower = gameTitle.lowercase()
        val directMatch = catalog.filter { it.console == console && (lower.contains(it.gameTitleKeyword) || it.gameTitleKeyword.contains(lower)) }
            .flatMap { it.cheats }
        if (directMatch.isNotEmpty()) return directMatch

        val words = lower.split(" ", "_", "-", ".", "(", ")").filter { it.length >= 3 }
        for (w in words) {
            val wordMatch = catalog.filter { it.console == console && (it.gameTitleKeyword.contains(w) || it.gameDisplayName.lowercase().contains(w)) }
                .flatMap { it.cheats }
            if (wordMatch.isNotEmpty()) return wordMatch
        }

        // 2. Base de datos oficial masiva de 17,611 juegos
        return CheatsVaultManager.getPresetsForGame(context, console, gameTitle)
    }

    fun searchPresets(context: android.content.Context, query: String, console: ConsoleType? = null): List<GameCheatsPreset> {
        val q = query.lowercase().trim()
        val curatedMatches = catalog.filter { preset ->
            (console == null || preset.console == console) &&
            (q.isBlank() || preset.gameDisplayName.lowercase().contains(q) ||
             preset.gameTitleKeyword.lowercase().contains(q) ||
             preset.cheats.any { it.title.lowercase().contains(q) || it.description.lowercase().contains(q) })
        }

        // Vault masivo
        val vaultMatches = CheatsVaultManager.searchPresets(context, query, console)
        val combined = mutableListOf<GameCheatsPreset>()
        combined.addAll(curatedMatches)
        for (vm in vaultMatches) {
            if (combined.none { it.gameDisplayName.equals(vm.gameDisplayName, ignoreCase = true) }) {
                combined.add(vm)
            }
        }
        return combined
    }
}
