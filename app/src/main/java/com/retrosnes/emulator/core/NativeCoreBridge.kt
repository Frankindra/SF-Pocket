package com.retrosnes.emulator.core

import java.nio.ByteBuffer

object NativeCoreBridge {
    init {
        System.loadLibrary("sf-emu-jni")
    }

    external fun initCore(): Boolean
    external fun unloadCore()
    external fun destroyHwGlResources()
    external fun setSystemDir(dir: String)
    external fun setCore(coreLibPath: String?): Boolean
    external fun loadRom(romBytes: ByteArray, filename: String = "game.rom", systemName: String = "snes"): Boolean
    external fun loadRomFile(filePath: String, filename: String = "game.rom", systemName: String = "snes"): Boolean
    external fun stepFrame(pad1Mask: Int, pad2Mask: Int, pad3Mask: Int = 0, pad4Mask: Int = 0)
    external fun setAnalogStick(port: Int, x: Float, y: Float)
    external fun setRightAnalogStick(port: Int, x: Float, y: Float)
    external fun getVideoFrame(directBuffer: ByteBuffer)
    external fun stepFrameSkipVideo(skipAudio: Boolean)
    external fun setFastForwardActive(active: Boolean)
    /** HW render (N64 GLideN64): out = [texId, w, h, fboW, fboH, bottomLeftOrigin]. False si el core es por software. */
    external fun getHwFrameInfo(outInfo: IntArray): Boolean
    external fun notifyGlContextCreated()
    external fun getVideoWidth(): Int
    external fun getVideoHeight(): Int
    external fun getAudioSampleRate(): Int
    external fun getCoreFps(): Double
    external fun pullAudio(outBuffer: ShortArray, maxSamples: Int): Int
    external fun saveState(slot: Int): Boolean
    external fun loadState(slot: Int): Boolean
    external fun resetCore()
    external fun cheatReset()
    external fun cheatSet(index: Int, enabled: Boolean, code: String)
    external fun getRomTitle(): String
    external fun getRomCRC32(): Long
    external fun isRomLoaded(): Boolean
    external fun getFramePixels(outPixels: IntArray): Boolean
    external fun runHeadlessFrames(frameCount: Int, pad1Mask: Int): Boolean
    external fun hasVisualContent(): Boolean

    // Battery / SRAM natural saves & State persistence
    external fun saveSRAM(path: String): Boolean
    external fun loadSRAM(path: String): Boolean
    external fun setSramSavePath(path: String)
    external fun setNdsSavePath(path: String)
    external fun checkAndClearSramDirty(): Int
    external fun saveStateFile(path: String): Boolean
    external fun loadStateFile(path: String): Boolean

    // Cable Link local (GB Gambatte TCP 56400 / GBA mGBA Splitscreen 2P-4P / NDS melonDS MP RAM Bridge)
    external fun startLinkSession(
        p2CoreLibPath: String,
        p2RomBytes: ByteArray,
        filename: String = "game_p2.rom",
        systemName: String = "gb",
        p1SavePath: String = "",
        p2SavePath: String = "",
        p3SavePath: String = "",
        p4SavePath: String = ""
    ): Boolean
    external fun stopLinkSession(): Boolean
    external fun isLinkActive(): Boolean
    external fun setActiveScreen(screenIndex: Int) // 0 = Player 1, 1 = Player 2
    external fun getActiveScreen(): Int
    external fun setLinkPlayerCount(count: Int) // 2 o 4 jugadores
    external fun getLinkPlayerCount(): Int
    external fun setQuadScreenFocusedPlayer(playerIndex: Int) // -1 = Quad 2x2 view, 0..3 = Px full
    external fun getQuadScreenFocusedPlayer(): Int
    external fun setIsLandscape(isLandscape: Boolean)
    external fun setLinkFocusedPlayer(playerIndex: Int) // 0 = P1, 1 = P2, 2 = P3, 3 = P4
    external fun getLinkFocusedPlayer(): Int
    external fun saveP2SRAM(path: String): Boolean
    external fun loadP2SRAM(path: String): Boolean
    external fun saveP3SRAM(path: String): Boolean
    external fun loadP3SRAM(path: String): Boolean
    external fun saveP4SRAM(path: String): Boolean
    external fun loadP4SRAM(path: String): Boolean
    external fun getSecondaryVideoFrame(directBuffer: java.nio.Buffer)
    external fun getSecondaryVideoWidth(): Int
    external fun getSecondaryVideoHeight(): Int
    external fun setLinkEmulationPaused(paused: Boolean)

    // Wireless Wi-Fi / Hotspot / P2P Multiplayer (GB NetSerial 56400, GBA SIO P2P, NDS Stream+Stylus)
    external fun setWirelessMode(enabled: Boolean)
    external fun isWirelessMode(): Boolean
    external fun pullAudioP2(outBuffer: ShortArray, maxSamples: Int): Int
    external fun reloadGbCoreForWireless(role: Int, hostIp: String = ""): Boolean
    external fun getGbWirelessRole(): Int

    // GBA Wireless P2P Link nativo (paquetes SIO sin streaming de video)
    external fun startGbaWirelessLink(
        splitscreenCorePath: String,
        role: Int,
        localSavePath: String,
        remoteSavePath: String = ""
    ): Boolean
    external fun stopGbaWirelessLink(): Boolean
    external fun getGbaWirelessRole(): Int
    external fun pullLocalGbaSioPacket(outPacket: ByteArray): Int
    external fun applyRemoteGbaSioPacket(packet: ByteArray, length: Int)

    // Game Boy Palette Control
    external fun cycleGBPalette(): Int
    external fun getCurrentGBPaletteName(): String

    // Periféricos y Sensores (NES Zapper, NDS Touch/Stylus, SNES Mouse, GB Rumble/Printer/RTC, GBA Solar/Tilt)
    external fun setLightgunState(x: Int, y: Int, trigger: Boolean)
    external fun setPointerState(x: Int, y: Int, pressed: Boolean)
    external fun setPointerStateForPlayer(player: Int, x: Int, y: Int, pressed: Boolean)
    external fun setNdsLanguage(language: String)
    external fun setPspResolution(factor: Int)
    external fun setPspAutoFrameskip(enabled: Boolean)
    external fun setPspLanguage(language: String)
    external fun setN64Resolution(factor: Int)
    external fun setPsxResolution(factor: Int)
    external fun zstdDecompress(src: ByteArray, dst: ByteArray): Int
    external fun setMouseState(dx: Int, dy: Int, left: Boolean, right: Boolean)
    external fun setMousePositionDelta(dx: Int, dy: Int)
    external fun setMouseButtonState(button: Int, isDown: Boolean)
    external fun setControllerPortDevice(port: Int, device: Int)
    external fun setSolarSensorLevel(level: Int)
    external fun getSolarSensorLevel(): Int
    external fun setAccelerometerData(x: Float, y: Float, z: Float)
    external fun setGbPrinterEnabled(enabled: Boolean)
    external fun setGbRumbleEnabled(enabled: Boolean)
    external fun setN64RumblePakEnabled(enabled: Boolean)
    external fun setN64PakMode(mode: Int)
    external fun setTransferPakGbRom(romPath: String?, savPath: String?): Boolean
    external fun isTransferPakActive(): Boolean
    external fun syncGbRtcClock(targetDayOfWeek: Int, targetHour: Int, targetMinute: Int, targetSecond: Int, savePath: String? = null): Boolean
    external fun hasPendingPrinterImage(): Boolean
    external fun pullPrinterImageDimensions(outDims: IntArray): Boolean
    external fun pullPrinterImagePixels(): IntArray?
    external fun pullRumbleStrength(): Int
    external fun getActiveRumbleStrength(): Int
    external fun setMpProfile(profile: Int)

    // RetroAchievements RAM Reading
    external fun getSystemRamSize(): Int
    external fun readSystemRamByte(address: Int): Int
    external fun readSystemRam(outBuffer: ByteArray, offset: Int, length: Int): Int

    // PlayStation / Libretro Disc Control (Cambio de Discos)
    external fun diskGetNumImages(): Int
    external fun diskGetImageIndex(): Int
    external fun diskGetEjectState(): Boolean
    external fun diskSetEjectState(ejected: Boolean): Boolean
    external fun diskSetImageIndex(index: Int): Boolean
    external fun diskAddImageIndex(path: String): Boolean
    external fun diskGetImageLabel(index: Int): String

    // Diorama 2.5D Layer Mask
    external fun setDioramaLayerMaskEnabled(enabled: Boolean)
}
