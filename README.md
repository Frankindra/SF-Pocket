# SF-Pocket

> **v0.0.7 (Alpha)** — Seventh public alpha release fixing the **3DS Software Keyboard** (`Dual`/`Triple` button mapping & inline validation for *Zelda: Majora's Mask 3D* and other titles), adding universal clean-room **3DS Personal Mii auto-injection** (`CFL_DB.dat` bound to each device's `consoleId`/`MAC` with a lightweight **Mii Profile** editor in the 3DS Quick Menu for *Super Mario Maker for Nintendo 3DS*, *Mario Kart 7*, and more), and building on **v0.0.6's sub-50 MB APK**, unified temp resume savestates, N64/PSX/3DS fixes, internal resolution scaling up to 3x, RetroAchievements fixes, and discrete GitHub Releases update notification.

Independent multi-system retro handheld emulator for Android, built with **Jetpack Compose (Obsidian & Crystal)** UI, tactile skins with **Crystal** color palettes, and responsive layouts for **portrait, square (1:1), and landscape** screens.

![SF-Pocket Showcase](docs/sf-pocket-showcase.jpg)

## Download

Get the latest APK from **[Releases](https://github.com/Frankindra/SF-Pocket/releases)**:
- File: `SF-Pocket-v0.0.7-alpha.apk` (`~41.8 MiB` / `43.83 MB`)
- Requirements: **Android 7.0+ (API 24)**, **64-bit (`arm64-v8a`)** (3DS with embedded Turnip Adreno Vulkan driver recommended on **Android 10+ / API 29+**)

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

Output APK: `app/build/outputs/apk/release/SF-Pocket.apk`

## Acknowledgments

- Created and designed by **FrankCreaTuImagen** (`Frankindra`).
- Thanks to the **Libretro** team, **PPSSPP**, **Azahar / Azahar RF**, **Freedreno / Turnip**, and every core author/maintainer listed above.
- Thanks to the **RetroAchievements** community and **libretro-thumbnails** contributors.

## License & Legal

This project is released under the **GNU General Public License v3.0 (GPL-3.0)** — see [LICENSE](LICENSE).

SF-Pocket does **not** include any game ROMs, BIOS files, or copyrighted assets. All trademarks, system names, and logos belong to their respective owners.
