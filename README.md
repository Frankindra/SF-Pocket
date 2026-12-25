# SF-Pocket

> **v0.0.3 (Alpha)** — Third public alpha release. **40% smaller APK (~20.2 MB)**, genuine `1x / 2x / 4x` Fast-Forward, ARM64 NEON SIMD video conversion, and full `1:1` multi-aspect alignment.

Independent multi-system retro handheld emulator for Android, built with **Jetpack Compose (Obsidian & Crystal)** UI, tactile skins with **Crystal** color palettes, and responsive layouts for **portrait, square (1:1), and landscape** screens.

## Download

Get the latest APK from **[Releases](https://github.com/Frankindra/SF-Pocket/releases)**:
- File: `SF-Pocket-v0.0.3-alpha.apk` (`~20.2 MB`)
- Requirements: **Android 7.0+ (API 24)**, **64-bit (`arm64-v8a`)**

## Supported Systems

Powered by open-source Libretro cores:
- **SNES** — Snes9x
- **NES** — FCEUmm
- **GB / GBC** — Gambatte (Link Cable) + mGBA (Rumble, Thermal Printer, MBC7 Tilt & Camera)
- **GBA** — mGBA
- **Sega Genesis / Mega Drive** — Genesis Plus GX
- **PlayStation (PSX)** — PCSX-ReARMed
- **Nintendo 64 (N64)** — Mupen64Plus-Next (GLES3 / GLES2 fallback)
- **Nintendo DS (NDS)** — melonDS

## Key Features

- **Unified Library & Favorites:** All 8 consoles in one grid with dynamic **Favorites** tab, golden cartridge frames, hybrid cover scraping (online thumbnails with offline fallback), and home-screen cartridge shortcuts.
- **Obsidian & Crystal Skins:** Classic and Crystal translucent skins per console with automatic portrait, 1:1, and landscape adaptation and cutout-safe headers.
- **Multiplayer:** Local Cable Link (GB / GBA / NDS) and Wi-Fi rooms with 4-digit PIN (no hotspot QR workarounds).
- **Peripherals:** NES Zapper, SNES Mouse, GB Palette/RTC/Rumble/Printer/Tilt (mutually exclusive Printer & Rumble), GBA Solar & Tilt sensors, NDS Microphone & Firmware Language, and **N64 Controller Pak** (`Auto`, `Rumble Pak`, `Controller Pak`, `Transfer Pak` mounting real GB/GBC `.sav` files with RTC-safe sync; built-in 4 MB Expansion Pak).
- **PK-Vault:** Local Pokémon bank & legality lab supporting **Gen 1–5** (GB / GBC / GBA / NDS).
- **RetroAchievements:** On-demand local cache with optional RA account login.
- **Pocket Buddy (`:pocketbuddy`):** Independent silent virtual companion module with 20 original species, progression, monochrome accessories, and two touch mini-games.
- **Genuine Fast-Forward (`1x / 2x / 4x`) & Performance:** Multi-step frame pacing across all 8 consoles (60/90/120 Hz) with skipped video/audio copy on intermediate frames, ARM64 NEON SIMD `RGB565`/`XRGB8888` conversion, Zero-GC touch overlay, R8 minification, resource shrinking, lossless/high-quality WebP assets, and low-latency Wi-Fi Netplay.
- **Cheats:** Built-in offline cheats vault support plus custom cheats.
- **Localization:** English base (`values/strings.xml`) + Spanish (`values-es/strings.xml`), switchable in-app (`Auto`, `English`, `Español`).

## Building from Source

Prerequisites:
- JDK 17 or JDK 21 (`JAVA_HOME` configured)
- Android SDK (`compileSdk 35`)
- Android NDK `26.1.10909125` & CMake `3.22.1`

Clone and build:

```bash
git clone https://github.com/Frankindra/SF-Pocket.git
cd SF-Pocket
./gradlew :app:testDebugUnitTest :pocketbuddy:assembleRelease :app:assembleRelease
```

On Windows PowerShell:

```powershell
.\gradlew.bat :app:testDebugUnitTest :pocketbuddy:assembleRelease :app:assembleRelease
```

Output APK: `app/build/outputs/apk/release/SF-Pocket.apk`

## Acknowledgments

- Created and designed by **FrankCreaTuImagen** (`Frankindra`).
- Thanks to the **Libretro** team and every core author/maintainer listed above.
- Thanks to the **RetroAchievements** community and **libretro-thumbnails** contributors.

## License & Legal

This project is released under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE).

SF-Pocket does **not** include any game ROMs, BIOS files, or copyrighted assets. All trademarks, system names, and logos belong to their respective owners.
