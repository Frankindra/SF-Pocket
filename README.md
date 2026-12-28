# SF-Pocket

> **v0.0.9 (Alpha)** — Ninth public alpha release delivering **instant, freeze-free PK-Vault** (no main-thread SAF calls; sprites & GameText extracted **only** from the active Pokémon game), **much faster `DocumentsContract` ROM scanning** (preserving all supported formats while skipping unnecessary folders/files), **lightweight external save mirroring** in `saves/` (3DS title saves, PSP, & PK-Vault DB without `/extdata/` spam), **async audio resampling (DRC + anti-pop)**, N64/3DS shader stability, complete **EN / ES** localization, **permanent Release signing**, and **64-bit / 32-bit** split APKs (both `< 50 MB`).

Independent multi-system retro handheld emulator for Android, built with **Jetpack Compose (Obsidian & Crystal)** UI, tactile skins with **Crystal** color palettes, and responsive layouts for **portrait, square (1:1), and landscape** screens.

![SF-Pocket Showcase](docs/sf-pocket-showcase.jpg)

## Download

Get the latest APKs from **[Releases](https://github.com/Frankindra/SF-Pocket/releases)**:
- **64-bit (`arm64-v8a` — Recommended):** `SF-Pocket-v0.0.9-alpha-arm64.apk` (`~41.96 MB`, all 10 systems including **Nintendo 3DS** with embedded Turnip Adreno Vulkan driver on Android 10+ / API 29+)
- **32-bit (`armeabi-v7a`):** `SF-Pocket-v0.0.9-alpha-arm32.apk` (`~25.30 MB`, 9 systems — **does not include Nintendo 3DS**)
- Requirements: **Android 7.0+ (API 24)**. *(Note: upgrading from `v0.0.7` or older requires a one-time uninstall because `v0.0.8+` uses permanent Release signing; updates from `v0.0.8` onward install directly on top.)*

## Supported Systems

Powered by open-source Libretro cores and Azahar RF:
- **SNES** — Snes9x
- **NES** — FCEUmm
- **GB / GBC** — Gambatte (Link Cable) + mGBA (Rumble, Thermal Printer, MBC7 Tilt & Camera)
- **GBA** — mGBA
- **Sega Genesis / Mega Drive** — Genesis Plus GX
- **PlayStation (PSX)** — PCSX-ReARMed
- **Nintendo 64 (N64)** — Mupen64Plus-Next (GLES3 / GLES2 fallback)
- **Nintendo DS (NDS)** — melonDS
- **PlayStation Portable (PSP)** — PPSSPP (libretro)
- **Nintendo 3DS (3DS)** — Azahar RF (embedded Turnip Adreno Vulkan driver, up to 3x internal resolution, region/language controls, `SF-EMU` default profile)

## Key Features

- **Unified Library & Favorites:** All 10 consoles in one grid with Library-first startup, floating Resume Play button, dynamic console tabs (hides consoles with 0 ROMs), Top-6 Recent Games pinned in the All tab, right-side A–Z fast-jump bar, dynamic **Favorites** tab, golden cartridge frames, redesigned **PSP UMD** cartridges, automatic embedded icon extraction for NDS / 3DS / PSP plus hybrid online/offline cover scraping, home-screen cartridge shortcuts, and **save-state slot mini-thumbnails & timestamps** (3 slots per game).
- **Obsidian & Crystal Skins:** Classic and Crystal translucent skins across all 10 consoles (including New 3DS C-Stick and decoupled D-Pad/analog on PSP & 3DS) with portrait, 1:1, and landscape adaptation, live 3DS screen rotation & swapchain rebuild, and cutout-safe headers.
- **Multiplayer:** Local Cable Link (GB / GBA / NDS) and Wi-Fi rooms with 4-digit PIN (omitted from single-player PSP/3DS menus).
- **Peripherals:** NES Zapper, SNES Mouse, GB Palette/RTC/Rumble/Printer/Tilt (mutually exclusive Printer & Rumble), GBA Solar & Tilt sensors, NDS Microphone & Firmware Language, and **N64 Controller Pak** (`Auto`, `Rumble Pak`, `Controller Pak`, `Transfer Pak` mounting real GB/GBC `.sav` files with RTC-safe sync; built-in 4 MB Expansion Pak).
- **PK-Vault:** Zero-corruption local Pokémon bank & legality lab verified across **Gen 1–7 (Yellow → Ultra Moon, up to #807 Zeraora)** on GB / GBC / GBA / NDS / 3DS (`.cci`, `.3ds`, `.zcci`, `.cia`). Includes pure-Kotlin **3DS `MemeCrypto` V1** signing, surgical single-slot writes, pre-write RAM verification, automatic `.bak` backups with one-tap Restore, safe game auto-restart after edits, exact per-sub-version species/move/ability/item caps, full metadata editor (Gender, Pokérus, Origin, Met Date), per-game **NDS (`melonDS`)** save routing with safe legacy migration, live zero-copyright ROM icon extraction (`BCLIM`/`BFLIM`, Seekable `Z3DS`, ExeFS `.code` species table), dynamic ES/EN move & item GameText extraction, exact 807-species EXP curves, and strict ROM-header & save-signature detection.
- **RetroAchievements:** On-demand local cache with optional RA account login.
- **Pocket Buddy (`:pocketbuddy`):** Independent silent virtual companion module with 20 original species, progression, monochrome accessories, and two touch mini-games.
- **Genuine Fast-Forward (`1x / 2x / 4x`) & Performance:** Multi-step frame pacing across all supported consoles (60/90/120 Hz) with skipped video/audio copy on intermediate frames, ARM64 NEON SIMD `RGB565`/`XRGB8888` conversion, Zero-GC touch overlay, R8 minification, resource shrinking, lossless/high-quality WebP assets, and low-latency Wi-Fi Netplay.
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

Output APKs: `app/build/outputs/apk/release/SF-Pocket-arm64.apk` and `app/build/outputs/apk/release/SF-Pocket-arm32.apk`

## Acknowledgments

- Created and designed by **FrankCreaTuImagen** (`Frankindra`).
- Thanks to the **Libretro** team, **PPSSPP**, **Azahar / Azahar RF**, **Freedreno / Turnip**, and every core author/maintainer listed above.
- Thanks to the **RetroAchievements** community and **libretro-thumbnails** contributors.

## License & Legal

This project is released under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE).

SF-Pocket does **not** include any game ROMs, BIOS files, or copyrighted assets. All trademarks, system names, and logos belong to their respective owners.
