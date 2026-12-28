package com.retrosnes.emulator.input

import android.graphics.Color
import com.retrosnes.emulator.library.ConsoleType
import com.retrosnes.emulator.ui.AppLanguageManager

enum class CrystalPalette(
    val suffix: String,
    val labelEn: String,
    val labelEs: String,
    val shellPrimaryHex: String,
    val shellSecondaryHex: String,
    val pcbSubstrateHex: String,
    val pcbTraceHex: String,
    val rimGlowHex: String
) {
    PURPLE("crystal_purple", "Atomic Purple", "Atomic Purple", "#742BF7", "#3A108A", "#20084D", "#9D5CFF", "#B985FF"),
    GLACIER("crystal_glacier", "Glacier Translucent", "Glacier Translúcido", "#7BA3CC", "#466991", "#1E3552", "#A8CFF5", "#D4EAFF"),
    RED("crystal_red", "Crystal Red", "Cristal Rojo", "#E51C24", "#7A080E", "#450307", "#FF6369", "#FF8A8E"),
    GREEN("crystal_green", "Crystal Green", "Cristal Verde", "#24A828", "#0E4D12", "#072B09", "#5CE660", "#85F288"),
    BLUE("crystal_blue", "Crystal Blue", "Cristal Azul", "#0E62FF", "#062B7A", "#031745", "#549BFF", "#82B8FF"),
    SMOKE("crystal_smoke", "Crystal Smoke", "Cristal Humo", "#434854", "#1E2128", "#101216", "#7A8294", "#9BA3B5"),
    YELLOW("crystal_yellow", "Crystal Yellow", "Cristal Amarillo", "#EAB308", "#785304", "#422B02", "#FDE047", "#FEF08A"),
    ORANGE("crystal_orange", "Crystal Orange", "Cristal Naranja", "#F97316", "#853308", "#4A1A03", "#FDBA74", "#FED7AA"),
    PINK("crystal_pink", "Crystal Pink", "Cristal Rosa", "#EC4899", "#7D174A", "#470928", "#F472B6", "#FBCFE8");

    val label: String
        get() = AppLanguageManager.tr(labelEn, labelEs)
}

/**
 * Temas visuales unificados para las 10 consolas.
 * Cada consola dispone de sus carcasas clásicas auténticas + las 9 ediciones Cristal con PCB.
 * Compatible con skins personalizadas y stickers.
 */
data class SkinTheme(
    val id: String,
    val consoleType: ConsoleType,
    val displayNameEn: String,
    val primaryColor: String,
    val secondaryColor: String,
    val buttonAColor: String,
    val buttonBColor: String,
    val buttonXColor: String = "#388E3C",
    val buttonYColor: String = "#FBC02D",
    val crystalPalette: CrystalPalette? = null,
    val displayNameEs: String = displayNameEn
) {
    val displayName: String
        get() = AppLanguageManager.tr(displayNameEn, displayNameEs)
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
                displayNameEn = "${console.displayName} ${pal.labelEn}",
                primaryColor = pal.shellPrimaryHex,
                secondaryColor = pal.shellSecondaryHex,
                buttonAColor = btnA,
                buttonBColor = btnB,
                buttonXColor = btnX,
                buttonYColor = btnY,
                crystalPalette = pal,
                displayNameEs = "${console.displayName} ${pal.labelEs}"
            )
        }

        // Referencias rápidas usadas como defaults
        val SUPER_FAMICOM = SkinTheme("snes_famicom", ConsoleType.SNES, "Classic Original (4 Colors)", "#C8C9CE", "#8E909B", "#D32F2F", "#F5B800", "#1976D2", "#2E8B57", displayNameEs = "Clásico Original (4 Colores)")
        val SNES_USA = SkinTheme("snes_usa", ConsoleType.SNES, "Classic Original (Concave Purple)", "#C8C9CE", "#9698A4", "#4E2378", "#4E2378", "#9585CA", "#9585CA", displayNameEs = "Clásico Original (Lila Cóncavo)")
        val NES_CLASSIC = SkinTheme("nes_classic", ConsoleType.NES, "NES Classic", "#CECFD4", "#8A8D96", "#D62828", "#D62828", displayNameEs = "NES Clásico")
        val GB_DMG = SkinTheme("gb_dmg", ConsoleType.GB, "GB Classic (DMG)", "#C6C1BD", "#8D8683", "#8E1B4E", "#8E1B4E", displayNameEs = "GB Clásico (DMG)")
        val GB_POCKET = SkinTheme("gb_pocket", ConsoleType.GB, "GB Pocket (Silver)", "#AEB4BE", "#7A808A", "#2C303A", "#2C303A", displayNameEs = "GB Pocket (Plata)")
        val GB_CLASSIC_GREEN = SkinTheme("gb_classic_green", ConsoleType.GB, "GBC (Kiwi Green)", "#A2F000", "#6EA600", "#2C303A", "#2C303A", displayNameEs = "GBC (Verde Kiwi)")
        val GB_CLASSIC_TEAL = SkinTheme("gb_classic_teal", ConsoleType.GB, "GBC (Teal)", "#0C9FCA", "#076B8A", "#2C303A", "#2C303A", displayNameEs = "GBC (Turquesa)")
        val GBA_INDIGO = SkinTheme("gba_indigo", ConsoleType.GBA, "GBA Classic Indigo", "#4E4082", "#312659", "#BCC2CE", "#BCC2CE", displayNameEs = "GBA Indigo Clásico")
        val GBA_GLACIER = SkinTheme("gba_glacier", ConsoleType.GBA, "GBA Glacier Translucent", CrystalPalette.GLACIER.shellPrimaryHex, CrystalPalette.GLACIER.shellSecondaryHex, "#BCC2CE", "#BCC2CE", crystalPalette = CrystalPalette.GLACIER, displayNameEs = "GBA Glacier Translúcido")
        val GBA_CLASSIC_TEAL = SkinTheme("gba_classic_teal", ConsoleType.GBA, "GBA Metallic Teal", "#0C9FCA", "#076B8A", "#BCC2CE", "#BCC2CE", displayNameEs = "GBA Turquesa Metalizado")
        val GENESIS_CLASSIC = SkinTheme("genesis_classic", ConsoleType.GENESIS, "Genesis Classic", "#24262C", "#131418", "#353944", "#353944", "#353944", "#353944", displayNameEs = "Genesis Clásico")
        val PSX_CLASSIC = SkinTheme("psx_classic", ConsoleType.PSX, "PlayStation Classic Gray", "#C2C4C9", "#8E919A", "#E53935", "#2E7D32", "#1E88E5", "#EC407A", displayNameEs = "PlayStation Gris Clásico")
        val PSX_DARK = SkinTheme("psx_dark", ConsoleType.PSX, "PlayStation Matte Black", "#26282E", "#121318", "#E53935", "#2E7D32", "#1E88E5", "#EC407A", displayNameEs = "PlayStation Negro Mate")
        val N64_CLASSIC = SkinTheme("n64_classic", ConsoleType.N64, "N64 Classic Gray", "#A9ADB5", "#72767F", "#1D4ED8", "#15803D", "#EAB308", "#EAB308", displayNameEs = "N64 Gris Clásico")
        val NDS_CLASSIC = SkinTheme("nds_classic", ConsoleType.NDS, "NDS Lite White", "#E2E5EA", "#B8BDC7", "#EAECEF", "#EAECEF", "#EAECEF", "#EAECEF", displayNameEs = "NDS Lite Blanco")
        val NDS_BLACK = SkinTheme("nds_black", ConsoleType.NDS, "NDS Lite Black", "#282B33", "#15171C", "#2C303A", "#2C303A", "#2C303A", "#2C303A", displayNameEs = "NDS Lite Negro")
        val PSP_PIANO_BLACK = SkinTheme("psp_piano_black", ConsoleType.PSP, "PSP Piano Black", "#1C1F26", "#0D0F14", "#38BDF8", "#F43F5E", "#A78BFA", "#F472B6")
        val PSP_CERAMIC_WHITE = SkinTheme("psp_ceramic_white", ConsoleType.PSP, "PSP Ceramic White", "#E6E9EF", "#B9C0CC", "#38BDF8", "#F43F5E", "#A78BFA", "#F472B6")
        val PSP_RADIANT_RED = SkinTheme("psp_radiant_red", ConsoleType.PSP, "PSP Radiant Red", "#B91C1C", "#5C0B0B", "#FCA5A5", "#FCA5A5", "#E5E7EB", "#E5E7EB")
        val PSP_VIBRANT_BLUE = SkinTheme("psp_vibrant_blue", ConsoleType.PSP, "PSP Vibrant Blue", "#1D4ED8", "#0E2363", "#93C5FD", "#93C5FD", "#E5E7EB", "#E5E7EB")
        val N3DS_COSMO_BLACK = SkinTheme("3ds_cosmo_black", ConsoleType.N3DS, "3DS Cosmo Black", "#1E222B", "#0D1015", "#EF4444", "#FACC15", "#22C55E", "#3B82F6")
        val N3DS_AQUA_BLUE = SkinTheme("3ds_aqua_blue", ConsoleType.N3DS, "3DS Aqua Blue", "#0E9AA7", "#065C66", "#E2E8F0", "#E2E8F0", "#CBD5E1", "#CBD5E1")
        val N3DS_PEARL_WHITE = SkinTheme("3ds_pearl_white", ConsoleType.N3DS, "3DS Pearl White", "#E5E8EE", "#B8C0CE", "#374151", "#374151", "#374151", "#374151")
        val N3DS_SUPER_RETRO = SkinTheme("3ds_super_retro", ConsoleType.N3DS, "New 3DS Retro", "#2B2E38", "#171920", "#D32F2F", "#F5B800", "#1976D2", "#2E8B57")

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

                // 9. PSP (4 clásicos + 9 cristales)
                add(PSP_PIANO_BLACK)
                add(PSP_CERAMIC_WHITE)
                add(PSP_RADIANT_RED)
                add(PSP_VIBRANT_BLUE)
                addAll(crystalSkinsFor(ConsoleType.PSP, "psp", "#38BDF8", "#F43F5E", "#A78BFA", "#F472B6"))

                // 10. 3DS (4 clásicos + 9 cristales)
                add(N3DS_COSMO_BLACK)
                add(N3DS_AQUA_BLUE)
                add(N3DS_PEARL_WHITE)
                add(N3DS_SUPER_RETRO)
                addAll(crystalSkinsFor(ConsoleType.N3DS, "3ds", "#EF4444", "#FACC15", "#22C55E", "#3B82F6"))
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
                "psp_piano_black" -> PSP_PIANO_BLACK
                "3ds_cosmo_black" -> N3DS_COSMO_BLACK
                else -> null
            } ?: getDefaultTheme(console)
        }
    }
}
