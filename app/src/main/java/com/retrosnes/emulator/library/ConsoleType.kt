package com.retrosnes.emulator.library

import com.retrosnes.emulator.R
import com.retrosnes.emulator.gl.ShaderType
import com.retrosnes.emulator.ui.AppLanguageManager

enum class ConsoleType(
    val id: String,
    val displayName: String,
    private val subtitleEn: String,
    private val subtitleEs: String,
    val coreLibName: String,
    val extensions: List<String>,
    val defaultAspect: Float,
    val defaultWidth: Int,
    val defaultHeight: Int,
    val defaultSampleRate: Int,
    val consoleDrawable: Int,
    val cartridgeDefaultDrawable: Int,
    val cartridgeChromaDrawable: Int,
    val cartridgeGoldDefaultDrawable: Int,
    val cartridgeGoldChromaDrawable: Int,
    val chromaCoords: FloatArray // [left, top, right, bottom]
) {
    SNES(
        id = "snes",
        displayName = "SNES",
        subtitleEn = "16-bit Classic (Built-in Snes9x)",
        subtitleEs = "16-bit Clásico (Snes9x integrado)",
        coreLibName = "builtin",
        extensions = listOf(".sfc", ".smc", ".fig", ".swc", ".bs", ".st", ".078", ".snes"),
        defaultAspect = 4f / 3f,
        defaultWidth = 256,
        defaultHeight = 224,
        defaultSampleRate = 32000,
        consoleDrawable = R.drawable.console_snes,
        cartridgeDefaultDrawable = R.drawable.cartucho_default,
        cartridgeChromaDrawable = R.drawable.cartucho_croma,
        cartridgeGoldDefaultDrawable = R.drawable.cartridge_snes_gold_default,
        cartridgeGoldChromaDrawable = R.drawable.cartridge_snes_gold_chroma,
        chromaCoords = floatArrayOf(0.2716f, 0.0279f, 0.6275f, 0.3575f)
    ),
    NES(
        id = "nes",
        displayName = "NES",
        subtitleEn = "8-bit Classic (FCEUmm)",
        subtitleEs = "8-bit Clásico (FCEUmm)",
        coreLibName = "fceumm_libretro_android.so",
        extensions = listOf(".nes", ".fds", ".unf", ".unif", ".fam"),
        defaultAspect = 4f / 3f,
        defaultWidth = 256,
        defaultHeight = 240,
        defaultSampleRate = 44100,
        consoleDrawable = R.drawable.console_nes,
        cartridgeDefaultDrawable = R.drawable.cartridge_nes_default,
        cartridgeChromaDrawable = R.drawable.cartridge_nes_chroma,
        cartridgeGoldDefaultDrawable = R.drawable.cartridge_nes_gold_default,
        cartridgeGoldChromaDrawable = R.drawable.cartridge_nes_gold_chroma,
        chromaCoords = floatArrayOf(0.4286f, 0.0990f, 0.8550f, 0.6835f)
    ),
    GB(
        id = "gb",
        displayName = "GB / GBC",
        subtitleEn = "GB • GBC • Link Cable (Gambatte)",
        subtitleEs = "GB • GBC • Cable Link (Gambatte)",
        coreLibName = "gambatte_libretro_android.so",
        extensions = listOf(".gb", ".gbc", ".cgb", ".sgb", ".dmg"),
        defaultAspect = 160f / 144f,
        defaultWidth = 160,
        defaultHeight = 144,
        defaultSampleRate = 44100,
        consoleDrawable = R.drawable.console_gb,
        cartridgeDefaultDrawable = R.drawable.cartridge_gb_default,
        cartridgeChromaDrawable = R.drawable.cartridge_gb_chroma,
        cartridgeGoldDefaultDrawable = R.drawable.cartridge_gb_gold_default,
        cartridgeGoldChromaDrawable = R.drawable.cartridge_gb_gold_chroma,
        chromaCoords = floatArrayOf(0.2121f, 0.3044f, 0.7879f, 0.8406f)
    ),
    GBA(
        id = "gba",
        displayName = "GBA",
        subtitleEn = "32-bit Handheld • 4P Link (mGBA)",
        subtitleEs = "Portátil 32-bit • Link 4P (mGBA)",
        coreLibName = "mgba_libretro_android.so",
        extensions = listOf(".gba", ".agb", ".gbz"),
        defaultAspect = 240f / 160f,
        defaultWidth = 240,
        defaultHeight = 160,
        defaultSampleRate = 44100,
        consoleDrawable = R.drawable.console_gba,
        cartridgeDefaultDrawable = R.drawable.cartridge_gba_default,
        cartridgeChromaDrawable = R.drawable.cartridge_gba_chroma,
        cartridgeGoldDefaultDrawable = R.drawable.cartridge_gba_gold_default,
        cartridgeGoldChromaDrawable = R.drawable.cartridge_gba_gold_chroma,
        chromaCoords = floatArrayOf(0.1465f, 0.2423f, 0.8535f, 0.8466f)
    ),
    GENESIS(
        id = "genesis",
        displayName = "Genesis",
        subtitleEn = "16-bit Mega Drive (Genesis Plus GX)",
        subtitleEs = "16-bit Mega Drive (Genesis Plus GX)",
        coreLibName = "genesis_plus_gx_libretro_android.so",
        extensions = listOf(".md", ".gen", ".smd", ".68k"),
        defaultAspect = 4f / 3f,
        defaultWidth = 320,
        defaultHeight = 224,
        defaultSampleRate = 44100,
        consoleDrawable = R.drawable.console_genesis,
        cartridgeDefaultDrawable = R.drawable.cartridge_genesis_default,
        cartridgeChromaDrawable = R.drawable.cartridge_genesis_chroma,
        cartridgeGoldDefaultDrawable = R.drawable.cartridge_genesis_gold_default,
        cartridgeGoldChromaDrawable = R.drawable.cartridge_genesis_gold_chroma,
        chromaCoords = floatArrayOf(0.1464f, 0.1601f, 0.8536f, 0.7725f)
    ),
    PSX(
        id = "psx",
        displayName = "PSX",
        subtitleEn = "PlayStation 32-bit (PCSX-ReARMed)",
        subtitleEs = "PlayStation 32-bit (PCSX-ReARMed)",
        coreLibName = "pcsx_rearmed_libretro_android.so",
        extensions = listOf(".bin", ".chd", ".img", ".mdf", ".psx", ".cue"),
        defaultAspect = 4f / 3f,
        defaultWidth = 320,
        defaultHeight = 240,
        defaultSampleRate = 44100,
        consoleDrawable = R.drawable.console_psx,
        cartridgeDefaultDrawable = R.drawable.cartridge_psx_default,
        cartridgeChromaDrawable = R.drawable.cartridge_psx_chroma,
        cartridgeGoldDefaultDrawable = R.drawable.cartridge_psx_gold_default,
        cartridgeGoldChromaDrawable = R.drawable.cartridge_psx_gold_chroma,
        chromaCoords = floatArrayOf(0.0479f, 0.2648f, 0.9521f, 0.9521f)
    ),
    N64(
        id = "n64",
        displayName = "N64",
        subtitleEn = "64-bit 3D • 4P (Mupen64Plus-Next)",
        subtitleEs = "64-bit 3D • 4P (Mupen64Plus-Next)",
        coreLibName = "mupen64plus_next_gles3_libretro_android.so",
        extensions = listOf(".z64", ".n64", ".v64"),
        defaultAspect = 4f / 3f,
        defaultWidth = 320,
        defaultHeight = 240,
        defaultSampleRate = 44100,
        consoleDrawable = R.drawable.console_n64,
        cartridgeDefaultDrawable = R.drawable.cartridge_n64_default,
        cartridgeChromaDrawable = R.drawable.cartridge_n64_chroma,
        cartridgeGoldDefaultDrawable = R.drawable.cartridge_n64_gold_default,
        cartridgeGoldChromaDrawable = R.drawable.cartridge_n64_gold_chroma,
        chromaCoords = floatArrayOf(0.3015f, 0.1881f, 0.6985f, 0.6537f)
    ),
    NDS(
        id = "nds",
        displayName = "NDS",
        subtitleEn = "Dual Screen • Wi-Fi (melonDS)",
        subtitleEs = "Doble Pantalla • Wi-Fi (melonDS)",
        coreLibName = "melonds_libretro_android.so",
        extensions = listOf(".nds", ".ds"),
        defaultAspect = 256f / 384f,
        defaultWidth = 256,
        defaultHeight = 384,
        defaultSampleRate = 44100,
        consoleDrawable = R.drawable.console_nds,
        cartridgeDefaultDrawable = R.drawable.cartridge_nds_default,
        cartridgeChromaDrawable = R.drawable.cartridge_nds_chroma,
        cartridgeGoldDefaultDrawable = R.drawable.cartridge_nds_gold_default,
        cartridgeGoldChromaDrawable = R.drawable.cartridge_nds_gold_chroma,
        chromaCoords = floatArrayOf(0.0911f, 0.2127f, 0.9089f, 0.8355f)
    ),
    PSP(
        id = "psp",
        displayName = "PSP",
        subtitleEn = "16:9 3D Handheld (PPSSPP)",
        subtitleEs = "Portátil 16:9 3D (PPSSPP)",
        coreLibName = "ppsspp_libretro_android.so",
        extensions = listOf(".iso", ".cso", ".pbp"),
        defaultAspect = 480f / 272f,
        defaultWidth = 480,
        defaultHeight = 272,
        defaultSampleRate = 44100,
        consoleDrawable = R.drawable.console_psp,
        cartridgeDefaultDrawable = R.drawable.cartridge_psp_default,
        cartridgeChromaDrawable = R.drawable.cartridge_psp_chroma,
        cartridgeGoldDefaultDrawable = R.drawable.cartridge_psp_gold_default,
        cartridgeGoldChromaDrawable = R.drawable.cartridge_psp_gold_chroma,
        chromaCoords = floatArrayOf(0.1641f, 0.2852f, 0.8359f, 0.6582f)
    ),
    N3DS(
        id = "3ds",
        displayName = "3DS",
        subtitleEn = "3D Dual Screen (Azahar RF)",
        subtitleEs = "Doble Pantalla 3D (Azahar RF)",
        coreLibName = "citra-android",
        extensions = listOf(
            ".3ds", ".cci", ".cxi", ".app", ".3dsx",
            ".zcci", ".zcxi", ".z3dsx", ".bcci", ".bcxi",
            ".cia", ".zcia", ".bcia", ".elf", ".axf"
        ),
        defaultAspect = 400f / 480f,
        defaultWidth = 400,
        defaultHeight = 480,
        defaultSampleRate = 32728,
        consoleDrawable = R.drawable.console_3ds,
        cartridgeDefaultDrawable = R.drawable.cartridge_3ds_default,
        cartridgeChromaDrawable = R.drawable.cartridge_3ds_chroma,
        cartridgeGoldDefaultDrawable = R.drawable.cartridge_3ds_gold_default,
        cartridgeGoldChromaDrawable = R.drawable.cartridge_3ds_gold_chroma,
        chromaCoords = floatArrayOf(0.2031f, 0.1992f, 0.7676f, 0.7910f)
    );

    val subtitle: String
        get() = AppLanguageManager.tr(subtitleEn, subtitleEs)

    val defaultShader: ShaderType
        get() = ShaderType.DEFAULT

    companion object {
        fun fromExtension(pathOrName: String): ConsoleType {
            val lower = pathOrName.lowercase().trim()
            for (type in entries) {
                if (type.extensions.any { lower.endsWith(it) }) return type
            }
            return SNES
        }

        fun fromId(id: String?): ConsoleType {
            if (id == "gbc") return GB
            return entries.firstOrNull { it.id == id } ?: SNES
        }
    }
}
