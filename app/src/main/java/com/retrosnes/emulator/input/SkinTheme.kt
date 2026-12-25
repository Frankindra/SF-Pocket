package com.retrosnes.emulator.input

import android.graphics.Color
import com.retrosnes.emulator.library.ConsoleType

enum class CrystalPalette(
    val suffix: String,
    val label: String,
    val shellPrimaryHex: String,
    val shellSecondaryHex: String,
    val pcbSubstrateHex: String,
    val pcbTraceHex: String,
    val rimGlowHex: String
) {
    PURPLE("crystal_purple", "Atomic Purple", "#742BF7", "#3A108A", "#20084D", "#9D5CFF", "#B985FF"),
    GLACIER("crystal_glacier", "Glacier Translúcido", "#7BA3CC", "#466991", "#1E3552", "#A8CFF5", "#D4EAFF"),
    RED("crystal_red", "Cristal Rojo", "#E51C24", "#7A080E", "#450307", "#FF6369", "#FF8A8E"),
    GREEN("crystal_green", "Cristal Verde", "#24A828", "#0E4D12", "#072B09", "#5CE660", "#85F288"),
    BLUE("crystal_blue", "Cristal Azul", "#0E62FF", "#062B7A", "#031745", "#549BFF", "#82B8FF"),
    SMOKE("crystal_smoke", "Cristal Humo", "#434854", "#1E2128", "#101216", "#7A8294", "#9BA3B5"),
    YELLOW("crystal_yellow", "Cristal Amarillo", "#EAB308", "#785304", "#422B02", "#FDE047", "#FEF08A"),
    ORANGE("crystal_orange", "Cristal Naranja", "#F97316", "#853308", "#4A1A03", "#FDBA74", "#FED7AA"),
    PINK("crystal_pink", "Cristal Rosa", "#EC4899", "#7D174A", "#470928", "#F472B6", "#FBCFE8")
}

/**
 * Temas visuales unificados para las 8 consolas.
 * Cada consola dispone de sus carcasas clásicas auténticas + las 9 ediciones Cristal con PCB.
 * Compatible con skins personalizadas y stickers.
 */
data class SkinTheme(
    val id: String,
    val consoleType: ConsoleType,
    val displayName: String,
    val primaryColor: String,
    val secondaryColor: String,
    val buttonAColor: String,
    val buttonBColor: String,
    val buttonXColor: String = "#388E3C",
    val buttonYColor: String = "#FBC02D",
    val crystalPalette: CrystalPalette? = null
) {
    val primaryColorInt: Int = Color.parseColor(primaryColor)
    val secondaryColorInt: Int = Color.parseColor(secondaryColor)
    val buttonAColorInt: Int = Color.parseColor(buttonAColor)
    val buttonBColorInt: Int = Color.parseColor(buttonBColor)
    val buttonXColorInt: Int = Color.parseColor(buttonXColor)
    val buttonYColorInt: Int = Color.parseColor(buttonYColor)

    val isCrystalSkin: Boolean
        get() = crystalPalette != null

    val isNdsClassic: Boolean
        get() = consoleType == ConsoleType.NDS && !isCrystalSkin && id == "nds_classic"

    val isFsSkin: Boolean
        get() = id.endsWith("_fs")

    companion object {
        private fun crystalSkinsFor(
            console: ConsoleType,
            prefix: String,
            btnA: String,
            btnB: String,
            btnX: String = "#388E3C",
            btnY: String = "#FBC02D"
        ): List<SkinTheme> = CrystalPalette.entries.map { pal ->
            SkinTheme(
                id = "${prefix}_${pal.suffix}",
                consoleType = console,
                displayName = "${console.displayName} ${pal.label}",
                primaryColor = pal.shellPrimaryHex,
                secondaryColor = pal.shellSecondaryHex,
                buttonAColor = btnA,
                buttonBColor = btnB,
                buttonXColor = btnX,
                buttonYColor = btnY,
                crystalPalette = pal
            )
        }

        // Referencias rápidas usadas como defaults
        val SUPER_FAMICOM = SkinTheme("snes_famicom", ConsoleType.SNES, "Clásico Original (4 Colores)", "#C8C9CE", "#8E909B", "#D32F2F", "#F5B800", "#1976D2", "#2E8B57")
        val SNES_USA = SkinTheme("snes_usa", ConsoleType.SNES, "Clásico Original (Lila Cóncavo)", "#C8C9CE", "#9698A4", "#4E2378", "#4E2378", "#9585CA", "#9585CA")
        val NES_CLASSIC = SkinTheme("nes_classic", ConsoleType.NES, "NES Clásico", "#CECFD4", "#8A8D96", "#D62828", "#D62828")
        val GB_DMG = SkinTheme("gb_dmg", ConsoleType.GB, "GB Clásico (DMG)", "#C6C1BD", "#8D8683", "#8E1B4E", "#8E1B4E")
        val GB_POCKET = SkinTheme("gb_pocket", ConsoleType.GB, "GB Pocket (Plata)", "#AEB4BE", "#7A808A", "#2C303A", "#2C303A")
        val GB_CLASSIC_GREEN = SkinTheme("gb_classic_green", ConsoleType.GB, "GBC (Verde Kiwi)", "#A2F000", "#6EA600", "#2C303A", "#2C303A")
        val GB_CLASSIC_TEAL = SkinTheme("gb_classic_teal", ConsoleType.GB, "GBC (Turquesa)", "#0C9FCA", "#076B8A", "#2C303A", "#2C303A")
        val GBA_INDIGO = SkinTheme("gba_indigo", ConsoleType.GBA, "GBA Indigo Clásico", "#4E4082", "#312659", "#BCC2CE", "#BCC2CE")
        val GBA_GLACIER = SkinTheme("gba_glacier", ConsoleType.GBA, "GBA Glacier Translúcido", CrystalPalette.GLACIER.shellPrimaryHex, CrystalPalette.GLACIER.shellSecondaryHex, "#BCC2CE", "#BCC2CE", crystalPalette = CrystalPalette.GLACIER)
        val GBA_CLASSIC_TEAL = SkinTheme("gba_classic_teal", ConsoleType.GBA, "GBA Turquesa Metalizado", "#0C9FCA", "#076B8A", "#BCC2CE", "#BCC2CE")
        val GENESIS_CLASSIC = SkinTheme("genesis_classic", ConsoleType.GENESIS, "Genesis Clásico", "#24262C", "#131418", "#353944", "#353944", "#353944", "#353944")
        val PSX_CLASSIC = SkinTheme("psx_classic", ConsoleType.PSX, "PlayStation Gris Clásico", "#C2C4C9", "#8E919A", "#E53935", "#2E7D32", "#1E88E5", "#EC407A")
        val PSX_DARK = SkinTheme("psx_dark", ConsoleType.PSX, "PlayStation Negro Mate", "#26282E", "#121318", "#E53935", "#2E7D32", "#1E88E5", "#EC407A")
        val N64_CLASSIC = SkinTheme("n64_classic", ConsoleType.N64, "N64 Gris Clásico", "#A9ADB5", "#72767F", "#1D4ED8", "#15803D", "#EAB308", "#EAB308")
        val NDS_CLASSIC = SkinTheme("nds_classic", ConsoleType.NDS, "NDS Lite Blanco", "#E2E5EA", "#B8BDC7", "#EAECEF", "#EAECEF", "#EAECEF", "#EAECEF")
        val NDS_BLACK = SkinTheme("nds_black", ConsoleType.NDS, "NDS Lite Negro", "#282B33", "#15171C", "#2C303A", "#2C303A", "#2C303A", "#2C303A")

        val entries: List<SkinTheme> by lazy {
            buildList {
                // 1. SNES (2 clásicos + 9 cristales)
                add(SUPER_FAMICOM)
                add(SNES_USA)
                addAll(crystalSkinsFor(ConsoleType.SNES, "snes", "#D32F2F", "#F5B800", "#1976D2", "#2E8B57"))

                // 2. NES (1 clásico + 9 cristales)
                add(NES_CLASSIC)
                addAll(crystalSkinsFor(ConsoleType.NES, "nes", "#D62828", "#D62828"))

                // 3. GB / GBC (4 clásicos + 9 cristales)
                add(GB_DMG)
                add(GB_POCKET)
                add(GB_CLASSIC_GREEN)
                add(GB_CLASSIC_TEAL)
                addAll(crystalSkinsFor(ConsoleType.GB, "gb", "#2C303A", "#2C303A"))

                // 4. GBA (Indigo, Turquesa + 9 cristales con Glacier incluido)
                add(GBA_INDIGO)
                add(GBA_CLASSIC_TEAL)
                addAll(crystalSkinsFor(ConsoleType.GBA, "gba", "#BCC2CE", "#BCC2CE"))

                // 5. Genesis (1 clásico + 9 cristales)
                add(GENESIS_CLASSIC)
                addAll(crystalSkinsFor(ConsoleType.GENESIS, "genesis", "#353944", "#353944", "#353944", "#353944"))

                // 6. PSX (2 clásicos + 9 cristales)
                add(PSX_CLASSIC)
                add(PSX_DARK)
                addAll(crystalSkinsFor(ConsoleType.PSX, "psx", "#E53935", "#2E7D32", "#1E88E5", "#EC407A"))

                // 7. N64 (1 clásico + 9 cristales)
                add(N64_CLASSIC)
                addAll(crystalSkinsFor(ConsoleType.N64, "n64", "#1D4ED8", "#15803D", "#EAB308", "#EAB308"))

                // 8. NDS (2 clásicos + 9 cristales)
                add(NDS_CLASSIC)
                add(NDS_BLACK)
                addAll(crystalSkinsFor(ConsoleType.NDS, "nds", "#3B3E47", "#3B3E47", "#3B3E47", "#3B3E47"))
            }
        }

        fun values(): Array<SkinTheme> = entries.toTypedArray()

        fun getThemesForConsole(console: ConsoleType): List<SkinTheme> {
            return entries.filter { it.consoleType == console }
        }

        fun getDefaultTheme(console: ConsoleType): SkinTheme {
            return getThemesForConsole(console).first()
        }

        fun fromId(id: String?, console: ConsoleType): SkinTheme {
            if (id.isNullOrBlank()) return getDefaultTheme(console)
            entries.firstOrNull { it.id == id && it.consoleType == console }?.let { return it }

            return when (id) {
                "gb_color", "atomic_purple" ->
                    entries.firstOrNull { it.consoleType == console && it.crystalPalette == CrystalPalette.PURPLE }
                "glacier" ->
                    entries.firstOrNull { it.consoleType == console && it.crystalPalette == CrystalPalette.GLACIER }
                "gba_sp" ->
                    entries.firstOrNull { it.consoleType == console && it.crystalPalette == CrystalPalette.SMOKE }
                "psx_classic" -> PSX_CLASSIC
                "n64_classic" -> N64_CLASSIC
                "nds_classic" -> NDS_CLASSIC
                else -> null
            } ?: getDefaultTheme(console)
        }
    }
}
