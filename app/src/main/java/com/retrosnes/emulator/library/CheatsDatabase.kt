package com.retrosnes.emulator.library

import com.retrosnes.emulator.ui.AppLanguageManager

data class PresetCheat(
    private val titleRaw: String,
    private val descriptionRaw: String,
    val code: String,
    private val categoryRaw: String = "General",
    private val titleEs: String = titleRaw,
    private val descriptionEs: String = descriptionRaw,
    private val categoryEs: String = categoryRaw
) {
    val title: String
        get() = AppLanguageManager.tr(titleRaw, titleEs)
    val description: String
        get() = AppLanguageManager.tr(descriptionRaw, descriptionEs)
    val category: String
        get() = AppLanguageManager.tr(categoryRaw, categoryEs)
}

data class GameCheatsPreset(
    val gameTitleKeyword: String,
    val console: ConsoleType,
    val gameDisplayName: String,
    val cheats: List<PresetCheat>
)

private fun biCheat(
    titleEn: String, titleEs: String,
    descEn: String, descEs: String,
    code: String,
    catEn: String, catEs: String
) = PresetCheat(titleEn, descEn, code, catEn, titleEs, descEs, catEs)

object CheatsDatabase {

    val catalog = listOf(
        // =========================================================================
        // ============================ NINTENDO 64 ================================
        // =========================================================================
        GameCheatsPreset("mario 64", ConsoleType.N64, "Super Mario 64", listOf(
            biCheat("100 Lives", "100 Vidas", "Infinite lives locked at 100", "Vidas infinitas fijadas en 100", "8133B17E 0064", "Lives", "Vidas"),
            biCheat("Max / Infinite Health", "Salud Máxima / Infinita", "Energy always at 100%", "Energía siempre al 100%", "8133B176 0800", "Health", "Salud"),
            biCheat("120 Stars", "120 Estrellas", "Unlocks all 120 stars", "Desbloquea todas las 120 estrellas", "8133B218 0078", "Progress", "Progreso"),
            biCheat("Moon Jump (Zero Gravity)", "Salto Lunar (Gravedad Cero)", "Huge floating jumps", "Saltos flotantes gigantescos", "8133B1BC 4220", "Ability", "Habilidad"),
            biCheat("100 Coins", "100 Monedas", "Infinite coins for the star", "Monedas infinitas para la estrella", "8133B17C 0064", "Items", "Ítems")
        )),

        GameCheatsPreset("kart 64", ConsoleType.N64, "Mario Kart 64", listOf(
            biCheat("Permanent Turbo (Mushroom)", "Turbo Permanente (Champiñón)", "Supersonic acceleration and speed", "Aceleración y velocidad supersónica", "800DC57B 0003", "Turbo", "Turbo"),
            biCheat("Unlock All Cups & Gold", "Desbloquear Copas y Oro", "All gold trophies won", "Todos los trofeos de oro ganados", "800DC568 0004", "Progress", "Progreso")
        )),

        GameCheatsPreset("ocarina", ConsoleType.N64, "The Legend of Zelda: Ocarina of Time", listOf(
            biCheat("Infinite Health", "Salud Infinita", "Hearts always full", "Corazones siempre al máximo", "8011A600 0140", "Health", "Salud"),
            biCheat("Infinite Magic", "Magia Infinita", "Unlimited green magic meter", "Barra de magia verde inagotable", "8011A603 0060", "Magic", "Magia"),
            biCheat("Max 500 Rupees", "500 Rupias Máximas", "Rupee wallet at max capacity", "Bolsa de rupias al límite", "8011A604 01F4", "Economy", "Economía")
        )),

        GameCheatsPreset("majora", ConsoleType.N64, "The Legend of Zelda: Majora's Mask", listOf(
            biCheat("Infinite Health", "Salud Infinita", "Hearts always full", "Corazones siempre llenos", "801EF690 0140", "Health", "Salud"),
            biCheat("Freeze Time", "Detener el Tiempo", "3-day clock stops advancing", "El reloj de los 3 días no avanza", "801EF67C 0000", "Time", "Tiempo"),
            biCheat("500 Rupees", "500 Rupias", "Rupee wallet at maximum", "Bolsa de rupias al máximo", "801EF694 01F4", "Economy", "Economía")
        )),

        GameCheatsPreset("smash", ConsoleType.N64, "Super Smash Bros 64", listOf(
            biCheat("Infinite Stocks P1", "Vidas Infinitas P1", "5 stocks that never drop", "5 vidas que nunca disminuyen", "800A4930 0005", "Lives", "Vidas"),
            biCheat("Unlock All Characters", "Desbloquear Personajes", "Luigi, Ness, Captain Falcon & Jigglypuff", "Luigi, Ness, Captain Falcon y Jigglypuff", "800A49E4 000F", "Progress", "Progreso")
        )),

        GameCheatsPreset("banjo", ConsoleType.N64, "Banjo-Kazooie", listOf(
            biCheat("Infinite Health", "Salud Infinita", "Honeycombs always full", "Panales de vida al máximo", "80385F97 0008", "Health", "Salud"),
            biCheat("Red & Gold Feathers (100)", "Plumas Rojas y Doradas (100)", "Infinite flight and invulnerability", "Vuelo e invulnerabilidad infinita", "80385F8C 0064", "Items", "Ítems")
        )),

        GameCheatsPreset("goldeneye", ConsoleType.N64, "GoldenEye 007", listOf(
            biCheat("Infinite Health 007", "Salud Infinita 007", "Impenetrable armor and health", "Blindaje y chaleco impenetrables", "8002A8C0 0001", "Health", "Salud"),
            biCheat("Infinite Ammo", "Munición Infinita", "Fire without reloading", "Disparos sin recargar", "8002A8C4 0001", "Combat", "Combate")
        )),

        // =========================================================================
        // ============================= PLAYSTATION 1 =============================
        // =========================================================================
        GameCheatsPreset("crash", ConsoleType.PSX, "Crash Bandicoot Series", listOf(
            biCheat("99 Infinite Lives", "99 Vidas Infinitas", "Lives always locked at 99", "Vidas siempre al máximo de 99", "8006C7E0 0063", "Lives", "Vidas"),
            biCheat("Golden Aku Aku Mask", "Máscara Aku Aku Dorada", "Permanent invulnerability", "Invulnerabilidad permanente", "8006C7E4 0002", "Power", "Poder")
        )),

        GameCheatsPreset("spyro", ConsoleType.PSX, "Spyro the Dragon", listOf(
            biCheat("99 Infinite Lives", "99 Vidas Infinitas", "Unlimited lives", "Vidas ilimitadas", "80075844 0063", "Lives", "Vidas")
        )),

        GameCheatsPreset("castlevania", ConsoleType.PSX, "Castlevania: Symphony of the Night", listOf(
            biCheat("Infinite HP (Alucard)", "Salud HP Infinita (Alucard)", "HP always at 999", "Vida siempre en 999", "80097BA0 03E7", "Health", "Salud"),
            biCheat("Infinite MP", "Maná MP Infinito", "MP always at 999", "Magia siempre en 999", "80097BA4 03E7", "Magic", "Magia"),
            biCheat("Max Gold ($999,999)", "Oro Máximo ($999,999)", "Unlimited money at the Librarian shop", "Dinero ilimitado en la tienda del bibliotecario", "80097C08 FFFF", "Economy", "Economía")
        )),

        GameCheatsPreset("tekken", ConsoleType.PSX, "Tekken 3", listOf(
            biCheat("Infinite Health P1", "Salud Infinita P1", "Max health never decreases in combat", "Vida máxima que no baja en combate", "800A9E74 0082", "Combat", "Combate"),
            biCheat("Unlock All Fighters", "Desbloquear Todos los Luchadores", "Full roster unlocked", "Roster completo desbloqueado", "800A9E90 FFFF", "Progress", "Progreso")
        )),

        GameCheatsPreset("resident", ConsoleType.PSX, "Resident Evil 2 / 3", listOf(
            biCheat("Infinite Health", "Salud Infinita", "Status always Fine / 100% health", "Estado SIEMPRE en Fine / Salud al 100%", "800C7E58 00C8", "Health", "Salud"),
            biCheat("Infinite Ammo", "Munición Infinita", "Weapons locked at 255 rounds", "Armas con 255 balas sin fin", "800C7E80 00FF", "Weapons", "Armas")
        )),

        // =========================================================================
        // =========================== NINTENDO DS =================================
        // =========================================================================
        GameCheatsPreset("heartgold", ConsoleType.NDS, "Pokemon HeartGold / SoulSilver", listOf(
            biCheat("999x Master Balls in Bag", "999x Master Balls en Bolsa", "Press L+R in-game and open the Bag", "Presiona L+R en el juego y abre la mochila", "94000130 FCFF0000 62111880 00000000 B2111880 00000000 D5000000 03E70001 C0000000 00000000 D6000000 00000D14 D2000000 00000000", "Items", "Objetos"),
            biCheat("999x Rare Candies in Bag", "999x Caramelos Raros en Bolsa", "Press L+R in-game and open the Bag", "Presiona L+R en el juego y abre la mochila", "94000130 FCFF0000 62111880 00000000 B2111880 00000000 D5000000 03E70032 C0000000 00000000 D6000000 00000D18 D2000000 00000000", "Items", "Objetos"),
            biCheat("Max Money ($999,999)", "Dinero Máximo ($999,999)", "Press L+R in-game", "Presiona L+R en el juego", "94000130 FCFF0000 62111880 00000000 B2111880 00000000 00000088 000F423F D2000000 00000000", "Economy", "Economía"),
            biCheat("Azure Flute Event (Arceus)", "Evento Flauta Azur (Arceus)", "Press L+R and talk to the Mart deliveryman", "Presiona L+R y habla con el repartidor en la Tienda", "94000130 FCFF0000 B2111880 00000000 00000074 00000001 D2000000 00000000", "Events", "Eventos"),
            biCheat("Walk Through Walls", "Traspasar Paredes (Walk Through Walls)", "Hold B while walking", "Mantén presionado el botón B mientras caminas", "94000130 FFD70000 1205F410 00000200 D2000000 00000000 94000130 FFD50000 1205F410 00001C1B D2000000 00000000", "Exploration", "Exploración")
        )),

        GameCheatsPreset("soulsilver", ConsoleType.NDS, "Pokemon SoulSilver", listOf(
            biCheat("999x Master Balls in Bag", "999x Master Balls en Bolsa", "Press L+R in-game and open the Bag", "Presiona L+R en el juego y abre la mochila", "94000130 FCFF0000 62111880 00000000 B2111880 00000000 D5000000 03E70001 C0000000 00000000 D6000000 00000D14 D2000000 00000000", "Items", "Objetos"),
            biCheat("999x Rare Candies in Bag", "999x Caramelos Raros en Bolsa", "Press L+R in-game and open the Bag", "Presiona L+R en el juego y abre la mochila", "94000130 FCFF0000 62111880 00000000 B2111880 00000000 D5000000 03E70032 C0000000 00000000 D6000000 00000D18 D2000000 00000000", "Items", "Objetos"),
            biCheat("Max Money ($999,999)", "Dinero Máximo ($999,999)", "Press L+R in-game", "Presiona L+R en el juego", "94000130 FCFF0000 62111880 00000000 B2111880 00000000 00000088 000F423F D2000000 00000000", "Economy", "Economía"),
            biCheat("Walk Through Walls", "Traspasar Paredes (Walk Through Walls)", "Hold B while walking", "Mantén presionado el botón B mientras caminas", "94000130 FFD70000 1205F410 00000200 D2000000 00000000 94000130 FFD50000 1205F410 00001C1B D2000000 00000000", "Exploration", "Exploración")
        )),

        GameCheatsPreset("platino", ConsoleType.NDS, "Pokemon Platinum / Diamond / Pearl", listOf(
            biCheat("999x Master Balls in Bag", "999x Master Balls en Bolsa", "Press L+R in-game and open the Bag", "Presiona L+R en partida y abre la mochila", "94000130 FCFF0000 62101140 00000000 B2101140 00000000 D5000000 03E70001 C0000000 00000000 D6000000 00000644 D2000000 00000000", "Items", "Objetos"),
            biCheat("999x Rare Candies", "999x Caramelos Raros", "Press L+R in-game and open the Bag", "Presiona L+R en partida y abre la mochila", "94000130 FCFF0000 62101140 00000000 B2101140 00000000 D5000000 03E70032 C0000000 00000000 D6000000 00000648 D2000000 00000000", "Items", "Objetos"),
            biCheat("Max Money ($999,999)", "Dinero Máximo ($999,999)", "Press L+R in-game", "Presiona L+R en partida", "94000130 FCFF0000 62101140 00000000 B2101140 00000000 00000088 000F423F D2000000 00000000", "Economy", "Economía"),
            biCheat("Oak's Letter Event (Shaymin)", "Evento Carta del Prof. Oak (Shaymin)", "Press L+R and enter a Pokémon Mart", "Presiona L+R y entra a la Tienda Pokémon", "94000130 FCFF0000 B2101140 00000000 00000078 00000001 D2000000 00000000", "Events", "Eventos"),
            biCheat("Member Card Event (Darkrai)", "Evento Carné Socio (Darkrai)", "Press L+R and enter a Pokémon Mart", "Presiona L+R y entra a la Tienda Pokémon", "94000130 FCFF0000 B2101140 00000000 0000007C 00000001 D2000000 00000000", "Events", "Eventos")
        )),

        GameCheatsPreset("blanco", ConsoleType.NDS, "Pokemon Black / White (1 & 2)", listOf(
            biCheat("999x Master Balls in Bag", "999x Master Balls en Bolsa", "Press L+R in-game", "Presiona L+R en el juego", "94000130 FCFF0000 B2000024 00000000 D5000000 03E70001 C0000000 00000000 D6000000 00018598 D2000000 00000000", "Items", "Objetos"),
            biCheat("999x Rare Candies", "999x Caramelos Raros", "Press L+R in-game", "Presiona L+R en el juego", "94000130 FCFF0000 B2000024 00000000 D5000000 03E70032 C0000000 00000000 D6000000 0001859C D2000000 00000000", "Items", "Objetos"),
            biCheat("Max Money ($999,999)", "Dinero Máximo ($999,999)", "Press L+R in-game", "Presiona L+R en el juego", "94000130 FCFF0000 B2000024 00000000 00018558 000F423F D2000000 00000000", "Economy", "Economía"),
            biCheat("Liberty Pass (Victini)", "Ticket Libertad (Victini)", "Press L+R and talk to the deliveryman", "Presiona L+R y habla con el repartidor en el centro", "94000130 FCFF0000 B2000024 00000000 00018500 00000001 D2000000 00000000", "Events", "Eventos")
        )),

        GameCheatsPreset("new super mario", ConsoleType.NDS, "New Super Mario Bros DS", listOf(
            biCheat("99 Infinite Lives", "99 Vidas Infinitas", "Lives locked at max", "Vidas fijadas al máximo", "020CA910 00000063", "Lives", "Vidas"),
            biCheat("Always Mega Mario", "Mario Siempre Gigante (Mega Champiñón)", "Indestructible screen-sized Mario", "Mario indestructible de tamaño de pantalla", "020CA92C 00000005", "Power", "Poder"),
            biCheat("99 Infinite Coins", "99 Monedas Infinitas", "Coins always at 99", "Monedas siempre en 99", "020CA914 00000063", "Items", "Ítems")
        )),

        GameCheatsPreset("mario kart ds", ConsoleType.NDS, "Mario Kart DS", listOf(
            biCheat("Infinite Bananas", "Plátanos Infinitos", "Drop unlimited bananas", "Soltar plátanos sin límite", "02165038 00000001", "Items", "Ítems")
        )),

        // =========================================================================
        // ========================= GAME BOY ADVANCE ==============================
        // =========================================================================
        GameCheatsPreset("esmeralda", ConsoleType.GBA, "Pokemon Emerald", listOf(
            biCheat("Infinite Master Balls in PC", "Master Balls Infinitas en PC", "Withdraw from the Pokémon Center PC", "Retirar desde el PC del Centro Pokémon", "02025A94 000103E7", "Items", "Objetos"),
            biCheat("Infinite Rare Candies in PC", "Caramelos Raros Infinitos en PC", "Withdraw from the Pokémon Center PC", "Retirar desde el PC del Centro Pokémon", "02025A96 004403E7", "Items", "Objetos"),
            biCheat("Max Money ($999,999)", "Dinero Máximo ($999,999)", "Funds at maximum", "Dinero al límite", "02025924 000F423F", "Economy", "Economía"),
            biCheat("MysticTicket (Lugia & Ho-Oh)", "Ticket Místico (Lugia y Ho-Oh)", "Unlocks the boat to Navel Rock", "Habilita el barco hacia Roca Ombligo", "02025A98 01130001", "Events", "Eventos"),
            biCheat("AuroraTicket (Deoxys)", "Ticket Aurora (Deoxys)", "Unlocks the boat to Birth Island", "Habilita el barco hacia Isla Origen", "02025A9A 01140001", "Events", "Eventos"),
            biCheat("Old Sea Map (Mew)", "Mapa Viejo (Mew)", "Unlocks the boat to Faraway Island", "Habilita el barco hacia Isla Suprema", "02025A9C 01780001", "Events", "Eventos"),
            biCheat("Walk Through Walls", "Traspasar Paredes (Walk Through Walls)", "Walk through trees, walls and water", "Atravesar árboles, paredes y agua", "02036F6C 00000001", "Exploration", "Exploración")
        )),

        GameCheatsPreset("rojo fuego", ConsoleType.GBA, "Pokemon FireRed / LeafGreen", listOf(
            biCheat("Infinite Master Balls in PC", "Master Balls Infinitas en PC", "Withdraw from the Pokémon Center PC", "Retirar desde el PC del Centro Pokémon", "02025840 000103E7", "Items", "Objetos"),
            biCheat("Infinite Rare Candies in PC", "Caramelos Raros Infinitos en PC", "Withdraw from the Pokémon Center PC", "Retirar desde el PC del Centro Pokémon", "02025842 004403E7", "Items", "Objetos"),
            biCheat("Max Money ($999,999)", "Dinero Máximo ($999,999)", "Funds at maximum", "Fondos al límite", "02024EAC 000F423F", "Economy", "Economía"),
            biCheat("MysticTicket (Lugia & Ho-Oh)", "Ticket Místico (Lugia y Ho-Oh)", "Allows sailing to Navel Rock", "Permite navegar a Roca Ombligo", "02025844 01130001", "Events", "Eventos"),
            biCheat("AuroraTicket (Deoxys)", "Ticket Aurora (Deoxys)", "Allows sailing to Birth Island", "Permite navegar a Isla Origen", "02025846 01140001", "Events", "Eventos"),
            biCheat("Sevii Pass (Sevii Islands)", "Ori-Ticket (Islas Sete)", "Allows sailing to all 7 islands", "Permite navegar a las 7 islas", "02025848 01720001", "Events", "Eventos"),
            biCheat("Walk Through Walls", "Traspasar Paredes (Walk Through Walls)", "Walk freely across the map", "Caminar libremente por el mapa", "020370BC 00000001", "Exploration", "Exploración")
        )),

        GameCheatsPreset("minish", ConsoleType.GBA, "The Legend of Zelda: The Minish Cap", listOf(
            biCheat("Infinite Health (Link)", "Salud Infinita Link", "Hearts always full", "Corazones siempre al máximo", "02002AEA 0050", "Health", "Salud"),
            biCheat("Max 999 Rupees", "999 Rupias Máximas", "Rupee wallet full", "Bolsa de rupias llena", "02002AE8 03E7", "Economy", "Economía")
        )),

        GameCheatsPreset("metroid fusion", ConsoleType.GBA, "Metroid Fusion", listOf(
            biCheat("Infinite Energy (Samus)", "Energía Infinita (Samus)", "Energy tanks never drop", "Tanques de vida que no bajan", "03001550 03E7", "Health", "Salud"),
            biCheat("Infinite Missiles", "Misiles Infinitos", "Missile ammo at max", "Munición de misiles al máximo", "03001554 03E7", "Weapons", "Armas")
        )),

        GameCheatsPreset("aria of sorrow", ConsoleType.GBA, "Castlevania: Aria of Sorrow", listOf(
            biCheat("Infinite HP (Soma)", "Salud HP Infinita (Soma)", "HP always at max", "Puntos de vida al máximo", "020000BC 03E7", "Health", "Salud"),
            biCheat("Infinite MP", "Maná MP Infinito", "Unlimited magic points", "Puntos de magia inagotables", "020000BE 03E7", "Magic", "Magia"),
            biCheat("Max Gold ($999,999)", "Oro Máximo ($999,999)", "Infinite gold at Hammer's shop", "Dinero infinito con Hammer", "020000D0 000F423F", "Economy", "Economía")
        )),

        // =========================================================================
        // ========================== GAME BOY / COLOR =============================
        // =========================================================================
        GameCheatsPreset("pokemon rojo", ConsoleType.GB, "Pokemon Red / Blue / Yellow", listOf(
            biCheat("Infinite Master Balls (Slot 1)", "Master Balls Infinitas (Objeto 1)", "99 Master Balls in bag slot 1", "99 Master Balls en la primera ranura de la mochila", "01011ED3\n01631FD3", "Items", "Objetos"),
            biCheat("Infinite Rare Candies (Slot 1)", "Caramelos Raros Infinitos (Objeto 1)", "99 Rare Candies in bag slot 1", "99 Caramelos Raros en la primera ranura", "01281ED3\n01631FD3", "Items", "Objetos"),
            biCheat("Infinite Money ($999,999)", "Dinero Infinito ($999,999)", "Funds at maximum", "Monedas al máximo", "019946D3\n019947D3\n019948D3", "Economy", "Economía"),
            biCheat("One-Hit KO", "Derrotar de 1 Golpe", "Opponents faint from any attack", "Los rivales caen con cualquier ataque", "0100E5CF", "Combat", "Combate"),
            biCheat("Walk Through Walls", "Traspasar Paredes", "Pass through collisions", "Atravesar colisiones", "010156CE", "Exploration", "Exploración")
        )),

        GameCheatsPreset("pokemon oro", ConsoleType.GB, "Pokemon Gold / Silver / Crystal", listOf(
            biCheat("Infinite Master Balls (Slot 1)", "Master Balls Infinitas (Ranura 1)", "99 Master Balls in bag", "99 Master Balls en la mochila", "0101E2D8\n0163E3D8", "Items", "Objetos"),
            biCheat("Infinite Rare Candies (Slot 1)", "Caramelos Raros Infinitos (Ranura 1)", "99 Rare Candies in bag", "99 Caramelos Raros en la mochila", "0120E2D8\n0163E3D8", "Items", "Objetos"),
            biCheat("Infinite Money ($999,999)", "Dinero Infinito ($999,999)", "Funds at maximum", "Fondos al límite", "010F4CD8\n01424DD8\n013F4ED8", "Economy", "Economía"),
            biCheat("Walk Through Walls", "Traspasar Paredes", "Walk freely through walls and cliffs", "Caminar libremente por paredes y montañas", "0108A3CE", "Exploration", "Exploración")
        )),

        GameCheatsPreset("link's awakening", ConsoleType.GB, "The Legend of Zelda: Link's Awakening", listOf(
            biCheat("Infinite Health", "Salud Infinita", "Hearts never decrease", "Corazones llenos que no bajan", "01405EDB", "Health", "Salud"),
            biCheat("Max 999 Rupees", "999 Rupias Máximas", "Rupees at bag capacity", "Rupias al límite de la bolsa", "01034EDB\n01E74FDB", "Economy", "Economía")
        )),

        GameCheatsPreset("mario land", ConsoleType.GB, "Super Mario Land (1 & 2)", listOf(
            biCheat("99 Infinite Lives", "99 Vidas Infinitas", "Lives locked at 99", "Vidas fijadas en 99", "0163DADA", "Lives", "Vidas"),
            biCheat("Invincible Mario", "Mario Invencible", "Total immunity against enemies", "Inmunidad total frente a enemigos", "010214D1", "Power", "Poder")
        )),

        // =========================================================================
        // ============================== SUPER NINTENDO ===========================
        // =========================================================================
        GameCheatsPreset("super mario world", ConsoleType.SNES, "Super Mario World", listOf(
            biCheat("99 Infinite Lives", "99 Vidas Infinitas", "Lives always at 99", "Vidas siempre en 99", "7E0DBE63", "Lives", "Vidas"),
            biCheat("Blue Yoshi & Permanent Cape", "Yoshi Azul y Capa Permanente", "Fly and stomp with winged Blue Yoshi", "Volar y pisar con Yoshi azul alado", "7E001902", "Power", "Poder"),
            biCheat("Infinite Time", "Tiempo Infinito", "Timer never runs out", "El reloj nunca se agota", "7E0F3109", "Time", "Tiempo")
        )),

        GameCheatsPreset("donkey kong country", ConsoleType.SNES, "Donkey Kong Country Series", listOf(
            biCheat("Infinite Lives", "Vidas Infinitas", "Lives always at maximum", "Vidas siempre al máximo", "7E057563", "Lives", "Vidas"),
            biCheat("99 Infinite Bananas", "99 Bananas Infinitas", "Infinite bananas for extra lives", "Bananas infinitas para sumar vidas", "7E057363", "Items", "Ítems")
        )),

        GameCheatsPreset("past", ConsoleType.SNES, "The Legend of Zelda: A Link to the Past", listOf(
            biCheat("Infinite Health (Link)", "Salud Infinita Link", "Hearts always full", "Corazones siempre llenos", "7EF36D50", "Health", "Salud"),
            biCheat("Infinite Magic", "Magia Infinita", "Green meter never depletes", "Barra verde que no se gasta", "7EF36E80", "Magic", "Magia"),
            biCheat("999 Rupees", "999 Rupias", "Rupee bag at maximum", "Bolsa de rupias al máximo", "7EF360E7", "Economy", "Economía")
        )),

        GameCheatsPreset("chrono", ConsoleType.SNES, "Chrono Trigger", listOf(
            biCheat("Infinite HP (Party)", "Salud HP Infinita (Equipo)", "Unlimited hit points", "Puntos de golpe ilimitados", "7E5E04E7", "Health", "Salud"),
            biCheat("Infinite MP", "Maná MP Infinito", "Unlimited magic points", "Magia sin límite", "7E5E0663", "Magic", "Magia"),
            biCheat("Max Gold", "Oro Máximo", "Infinite money for weapons and items", "Dinero infinito para armas y objetos", "7E5E007F", "Economy", "Economía")
        )),

        GameCheatsPreset("mega man x", ConsoleType.SNES, "Mega Man X Series", listOf(
            biCheat("Infinite Health (X)", "Salud Infinita X", "Full indestructible health bar", "Barra de vida llena indestructible", "7E0BCF20", "Health", "Salud"),
            biCheat("9 Infinite Lives", "9 Vidas Infinitas", "Lives locked at 9", "Vidas fijadas en 9", "7E1F8009", "Lives", "Vidas")
        )),

        GameCheatsPreset("super metroid", ConsoleType.SNES, "Super Metroid", listOf(
            biCheat("Infinite Energy (Samus)", "Energía Infinita (Samus)", "Unlimited energy tanks", "Tanques de energía inagotables", "7E09C2E7", "Health", "Salud"),
            biCheat("Infinite Super Missiles", "Super Misiles Infinitos", "Maximum ammo", "Munición máxima", "7E09C6E7", "Weapons", "Armas")
        )),

        // =========================================================================
        // ============================ SEGA GENESIS ===============================
        // =========================================================================
        GameCheatsPreset("sonic", ConsoleType.GENESIS, "Sonic the Hedgehog (1, 2, 3)", listOf(
            biCheat("Infinite Lives", "Vidas Infinitas", "Lives always locked at 9", "Vidas siempre fijadas en 9", "FFFE12:09", "Lives", "Vidas"),
            biCheat("999 Infinite Rings", "999 Anillos Infinitos", "Rings do not drop when hit", "Anillos que no disminuyen al recibir daño", "FFFE20:03E7", "Protection", "Protección"),
            biCheat("Permanent Super Sonic", "Súper Sonic Permanente", "Golden form at max speed", "Transformación dorada con velocidad máxima", "FFFFD8:01", "Power", "Poder"),
            biCheat("Frozen Timer (0:00)", "Tiempo en Cero (0:00)", "Stage timer never advances", "El cronómetro nunca avanza", "FFFE24:00", "Time", "Tiempo")
        )),

        GameCheatsPreset("streets of rage", ConsoleType.GENESIS, "Streets of Rage (1, 2, 3)", listOf(
            biCheat("Infinite Lives P1", "Vidas Infinitas P1", "9 reserve lives", "9 vidas de reserva", "FFEF82:09", "Lives", "Vidas"),
            biCheat("Infinite Health P1", "Salud Infinita P1", "Unlimited health bar", "Barra de energía inagotable", "FFEF84:64", "Health", "Salud")
        )),

        GameCheatsPreset("golden axe", ConsoleType.GENESIS, "Golden Axe", listOf(
            biCheat("Infinite Health", "Salud Infinita", "Health bar never drops", "Barra de vida que no baja", "FFA026:60", "Health", "Salud"),
            biCheat("Max Magic Potions", "Pociones Mágicas Máximas", "Max magic for titanic attacks", "Magia al límite para ataques titánicos", "FFA028:06", "Magic", "Magia")
        )),

        // =========================================================================
        // =============================== NES =====================================
        // =========================================================================
        GameCheatsPreset("super mario bros", ConsoleType.NES, "Super Mario Bros (1, 2, 3)", listOf(
            biCheat("Infinite Lives", "Vidas Infinitas", "Unlimited lives", "Vidas ilimitadas", "075A:09", "Lives", "Vidas"),
            biCheat("Permanent Fire Mario", "Mario Flor Permanente", "Always shoot fireballs", "Siempre con bolas de fuego", "0756:02", "Power", "Poder"),
            biCheat("Infinite Time", "Tiempo Infinito", "Timer never runs out", "El tiempo no se agota", "07F8:09", "Time", "Tiempo")
        )),

        GameCheatsPreset("zelda", ConsoleType.NES, "The Legend of Zelda (NES)", listOf(
            biCheat("Infinite Hearts", "Corazones Infinitos", "Max health never decreases", "Salud máxima que no disminuye", "066F:50", "Health", "Salud"),
            biCheat("255 Rupees", "255 Rupias", "Full rupee bag", "Bolsa llena de rupias", "066D:FF", "Economy", "Economía"),
            biCheat("Infinite Bombs", "Bombas Infinitas", "Maximum ammo", "Munición máxima", "0670:08", "Weapons", "Armas")
        )),

        GameCheatsPreset("contra", ConsoleType.NES, "Contra / Super C", listOf(
            biCheat("30 Infinite Lives", "30 Vidas Infinitas", "Permanent Konami code", "El código Konami permanente", "0032:1E", "Lives", "Vidas"),
            biCheat("Spread Gun", "Disparo Expansivo (Spread Gun)", "Strongest weapon in the game", "El arma más poderosa del juego", "00AA:01", "Weapons", "Armas")
        )),

        GameCheatsPreset("mega man 2", ConsoleType.NES, "Mega Man 2", listOf(
            biCheat("Infinite Health (Mega Man)", "Salud Infinita Mega Man", "Energy always at 100%", "Energía siempre al 100%", "06C0:1C", "Health", "Salud"),
            biCheat("Infinite Boss Weapon Energy", "Energía Infinita en Armas de Jefes", "Unlimited special weapon ammo", "Disparos especiales sin límite", "06C1:1C", "Weapons", "Armas")
        ))
    )

    fun getPresetsForGame(context: android.content.Context, console: ConsoleType, gameTitle: String): List<PresetCheat> {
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
