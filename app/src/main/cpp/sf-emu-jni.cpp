#include <stdint.h>

extern "C" {
int sf_mp_send(int instance_id, const uint8_t* data, int len);
int sf_mp_recv(int instance_id, uint8_t* data, int wait_us);
void sf_mp_sync_slice();
void sf_mp_update_wifi_state(int instance_id, bool rx_active, uint16_t aid_mask, bool reply_armed);
bool sf_mp_can_peer_reply(int instance_id, uint16_t client_mask);
bool sf_mp_has_pending_packets(int instance_id);
bool sf_mp_is_link_active();
}

#include <jni.h>
#include <algorithm>
#include <string>
#include <vector>
#include <unordered_map>
#include <cstring>
#include <cstdint>
#include <atomic>
#include <mutex>
#include <condition_variable>
#include <thread>
#include <functional>
#include <chrono>
#include <future>
#include <unistd.h>
#include <dlfcn.h>
#include <sys/socket.h>
#include <sys/ioctl.h>
#include <sys/select.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <arpa/inet.h>
#include <netdb.h>
#include <fcntl.h>
#include <sys/prctl.h>
#include <csignal>
#include <setjmp.h>
#include <sched.h>
#include <errno.h>
#include <android/log.h>
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <malloc.h>
#if defined(__aarch64__)
#include <arm_neon.h>
#endif
extern "C" int mallopt(int param, int value) __attribute__((weak));
extern "C" {
void retro_cheat_reset(void);
void retro_cheat_set(unsigned index, bool enabled, const char *code);
}

#include "libretro.h"

#define TAG "SF-EMU-Core"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

extern "C" {
    int sf_mp_send(int instance_id, const uint8_t* data, int len);
    int sf_mp_recv(int instance_id, uint8_t* data, int wait_us);
    void sf_mp_sync_slice();
    void sf_mp_reset_queues();
    void sf_mp_set_link_active(bool active);
    bool sf_mp_is_link_active();
}

// ---------------------------------------------------------------------------
// Native Anti-Crash Shield (Intercepts SIGSEGV, SIGBUS, SIGFPE, SIGILL)
// Guarantees that no native core fault can ever close the application.
// ---------------------------------------------------------------------------
static thread_local sigjmp_buf s_crashJmpBuf;
static thread_local bool s_inSafeNativeCall = false;
static std::atomic<bool> s_crashShieldInstalled{false};
static std::atomic<int> s_lastCaughtSignal{0};
static struct sigaction s_oldSigSegv = {};
static struct sigaction s_oldSigBus  = {};
static struct sigaction s_oldSigFpe  = {};
static struct sigaction s_oldSigIll  = {};

static void nativeCrashSignalHandler(int sig, siginfo_t* info, void* ucontext) {
    if (s_inSafeNativeCall) {
        s_inSafeNativeCall = false;
        s_lastCaughtSignal.store(sig, std::memory_order_relaxed);
        siglongjmp(s_crashJmpBuf, sig);
    }
    struct sigaction* oldAct = nullptr;
    if (sig == SIGSEGV) oldAct = &s_oldSigSegv;
    else if (sig == SIGBUS) oldAct = &s_oldSigBus;
    else if (sig == SIGFPE) oldAct = &s_oldSigFpe;
    else if (sig == SIGILL) oldAct = &s_oldSigIll;

    if (oldAct && (oldAct->sa_flags & SA_SIGINFO) && oldAct->sa_sigaction) {
        oldAct->sa_sigaction(sig, info, ucontext);
    } else if (oldAct && oldAct->sa_handler != SIG_DFL && oldAct->sa_handler != SIG_IGN && oldAct->sa_handler != nullptr) {
        oldAct->sa_handler(sig);
    }
}

static void installCrashShield() {
    if (s_crashShieldInstalled.exchange(true)) return;
    typedef int (*fdsan_set_fn)(int);
    auto set_fdsan = (fdsan_set_fn)dlsym(RTLD_DEFAULT, "android_fdsan_set_error_level");
    if (set_fdsan) {
        set_fdsan(0 /* ANDROID_FDSAN_ERROR_LEVEL_DISABLED */);
    }
    struct sigaction sa = {};
    sa.sa_sigaction = nativeCrashSignalHandler;
    sigemptyset(&sa.sa_mask);
    sa.sa_flags = SA_SIGINFO | SA_NODEFER | SA_ONSTACK;
    sigaction(SIGSEGV, &sa, &s_oldSigSegv);
    sigaction(SIGBUS,  &sa, &s_oldSigBus);
    sigaction(SIGFPE,  &sa, &s_oldSigFpe);
    sigaction(SIGILL,  &sa, &s_oldSigIll);
}

#define SAFE_NATIVE_EXEC(code_block, on_fault_block) \
    do { \
        installCrashShield(); \
        int _caught_sig = sigsetjmp(s_crashJmpBuf, 1); \
        if (_caught_sig == 0) { \
            s_inSafeNativeCall = true; \
            { code_block } \
            s_inSafeNativeCall = false; \
        } else { \
            s_inSafeNativeCall = false; \
            LOGE("Native crash shield intercepted signal %d! Recovering safely without closing app.", _caught_sig); \
            { on_fault_block } \
        } \
    } while (0)

#define SAFE_CALL(...) \
    do { \
        installCrashShield(); \
        int _caught_sig = sigsetjmp(s_crashJmpBuf, 1); \
        if (_caught_sig == 0) { \
            s_inSafeNativeCall = true; \
            { __VA_ARGS__ } \
            s_inSafeNativeCall = false; \
        } else { \
            s_inSafeNativeCall = false; \
            LOGE("Native crash shield intercepted signal %d! Recovering safely without closing app.", _caught_sig); \
        } \
    } while (0)

static constexpr int MAX_CORE_WIDTH = 1536;
static constexpr int MAX_CORE_HEIGHT = 1024;

// Dynamic video dimensions & buffer
static uint32_t s_videoBuffer[MAX_CORE_WIDTH * MAX_CORE_HEIGHT];
static unsigned s_videoWidth = 256;
static unsigned s_videoHeight = 224;
static double s_sampleRate = 32000.0;
static std::atomic<double> s_coreFps{60.0};

static bool s_isRomLoaded = false;
static std::string s_romTitle = "SF-EMU Standby";
static uint32_t s_romCrc32 = 0;
static std::vector<uint8_t> s_romData;
static std::string s_loadedFilename;
static std::string s_loadedSystem;
static std::string s_ndsLanguage = "Spanish";
static std::atomic<int> s_pspResolutionFactor{1};
static std::atomic<bool> s_pspAutoFrameskip{false};
static std::atomic<int> s_n64ResolutionFactor{1};
static std::atomic<int> s_psxResolutionFactor{1};
static std::string s_pspLanguage = "automatic";
static std::atomic<unsigned> s_retroLanguageId{3};

// State management (in-memory slots)
static std::vector<uint8_t> s_saveStateSlots[10];

// Input bitmask & Analog sticks (N64 / PSX DualShock)
static std::atomic<int> s_currentPad1{0};
static std::atomic<int> s_currentPad2{0};
static std::atomic<int> s_currentPad3{0};
static std::atomic<int> s_currentPad4{0};

static std::atomic<int16_t> s_analogX[4]{{0}, {0}, {0}, {0}};
static std::atomic<int16_t> s_analogY[4]{{0}, {0}, {0}, {0}};
static std::atomic<int16_t> s_analogX_r[4]{{0}, {0}, {0}, {0}};
static std::atomic<int16_t> s_analogY_r[4]{{0}, {0}, {0}, {0}};

static std::atomic<int> s_linkPlayerCount{2};
static std::atomic<int> s_quadFocusedPlayer{-1}; // -1 = Quad 2x2 view, 0 = P1, 1 = P2, 2 = P3, 3 = P4
static std::atomic<int> s_linkFocusedPlayer{0}; // 0 = P1, 1 = P2, 2 = P3, 3 = P4
static std::atomic<bool> s_isLandscape{false};
static uint32_t s_gbaPlayerFrames[4][240 * 160] = {};

static inline int getPadForPort(unsigned port) {
    switch (port) {
        case 0: return s_currentPad1.load(std::memory_order_relaxed);
        case 1: return s_currentPad2.load(std::memory_order_relaxed);
        case 2: return s_currentPad3.load(std::memory_order_relaxed);
        case 3: return s_currentPad4.load(std::memory_order_relaxed);
        default: return 0;
    }
}

// File memory mapping for ROMs loaded via path
static void* s_mmapData = nullptr;
static size_t s_mmapSize = 0;

static void cleanupMmap() {
    if (s_mmapData) {
        munmap(s_mmapData, s_mmapSize);
        s_mmapData = nullptr;
        s_mmapSize = 0;
    }
}

// Dual-Instance Link Cable support (GB/GBA)
static uint32_t s_videoBufferP2[MAX_CORE_WIDTH * MAX_CORE_HEIGHT];
static unsigned s_videoWidthP2 = 160;
static unsigned s_videoHeightP2 = 144;
static std::vector<uint8_t> s_p2RomData;
static std::atomic<bool> s_isLinkActive{false};
static std::atomic<int> s_activeScreen{0}; // 0 = P1, 1 = P2
static std::atomic<bool> s_isWirelessMode{false};
static int s_ndsLinkFds[2] = {-1, -1};

// GB Wireless Netlink State (2 Teléfonos sobre red Wi-Fi sin streaming)
// 0 = Desactivado / Local Dual-Core
// 1 = Host / Servidor (Gambatte Network Server en puerto 56400)
// 2 = Cliente (Gambatte Network Client conectando a HostIP:56400)
static std::atomic<int> s_gbWirelessRole{0};
static std::string s_gbWirelessServerIp = "127.0.0.1";
static std::string s_gbWirelessServerIpDigits[12] = {
    "1", "2", "7", "0", "0", "0", "0", "0", "0", "0", "0", "1"
};

// Game Boy monochrome color palettes (ciclo interactivo al tocar la pantalla de juego)
static const char* s_gbPalettes[] = {
    "GB - DMG",
    "GB - Pocket",
    "GBC - Blue",
    "GBC - Brown",
    "GBC - Green",
    "GBC - Orange",
    "GBC - Pastel Mix",
    "GBC - Red",
    "GBC - Yellow"
};
static const char* s_mgbaGbPalettes[] = {
    "DMG Green",
    "GB Pocket",
    "GBC Blue \xE2\x86\x90",
    "GBC Brown \xE2\x86\x91",
    "GBC Green \xE2\x86\x92",
    "GBC Orange \xE2\x86\x93",
    "Grayscale",
    "GB Light",
    "GBC Yellow \xE2\x86\x93"
};
static constexpr int NUM_GB_PALETTES = sizeof(s_gbPalettes) / sizeof(s_gbPalettes[0]);
static std::atomic<int> s_currentGBPaletteIndex{0};

// Pixel format requested by active core
static enum retro_pixel_format s_pixelFormat = RETRO_PIXEL_FORMAT_RGB565;

// Audio Ring Buffer (Power of 2 for instant lock-free bitwise indexing)
static constexpr size_t AUDIO_BUFFER_SIZE = 65536;
static int16_t s_audioRingBuffer[AUDIO_BUFFER_SIZE];
static std::atomic<size_t> s_audioWriteHead{0};
static std::atomic<size_t> s_audioReadHead{0};
static int16_t s_audioRingBufferP2[AUDIO_BUFFER_SIZE];
static std::atomic<size_t> s_audioWriteHeadP2{0};
static std::atomic<size_t> s_audioReadHeadP2{0};
static std::atomic<bool> s_audioMuted{false};

// Estado de remuestreo asíncrono (DRC + estiramiento suave + rampa anti-pop)
// Consumido exclusivamente por SFEMU-AudioThread (reiniciado al descargar core).
static std::atomic<bool> s_audioSmootherResetReq{true};
static double s_audioFracPos = 0.0;
static double s_audioRateRatio = 1.0;
static int16_t s_audioLastL = 0;
static int16_t s_audioLastR = 0;
static bool s_audioWasUnderrun = true;
static int s_audioFadeInFrames = 0;
static int s_audioOverflowFadeFrames = 0;

static void resetAudioSmoother() {
    s_audioSmootherResetReq.store(true, std::memory_order_release);
}
static std::atomic<bool> s_skipVideoFrame{false};
static std::atomic<bool> s_skipAudioFrame{false};
static std::atomic<bool> s_fastForwardActive{false};

// Concurrency mutex
static std::mutex s_coreMutex;

// Button bitmasks (matching Libretro & Android layout)
static constexpr int SNES_B      = 0x8000;
static constexpr int SNES_Y      = 0x4000;
static constexpr int SNES_SELECT = 0x2000;
static constexpr int SNES_START  = 0x1000;
static constexpr int SNES_UP     = 0x0800;
static constexpr int SNES_DOWN   = 0x0400;
static constexpr int SNES_LEFT   = 0x0200;
static constexpr int SNES_RIGHT  = 0x0100;
static constexpr int SNES_A      = 0x0080;
static constexpr int SNES_X      = 0x0040;
static constexpr int SNES_L      = 0x0020;
static constexpr int SNES_R      = 0x0010;
static constexpr int SNES_L2     = 0x0008;
static constexpr int SNES_R2     = 0x0004;
static constexpr int SNES_L3     = 0x0002;
static constexpr int SNES_R3     = 0x0001;

// Dynamic Libretro function dispatch table
struct CoreDispatch {
    void* handle = nullptr;
    std::string loadedPath;

    void (*init)(void) = nullptr;
    void (*deinit)(void) = nullptr;
    void (*set_environment)(retro_environment_t) = nullptr;
    void (*set_video_refresh)(retro_video_refresh_t) = nullptr;
    void (*set_audio_sample)(retro_audio_sample_t) = nullptr;
    void (*set_audio_sample_batch)(retro_audio_sample_batch_t) = nullptr;
    void (*set_input_poll)(retro_input_poll_t) = nullptr;
    void (*set_input_state)(retro_input_state_t) = nullptr;
    void (*set_controller_port_device)(unsigned port, unsigned device) = nullptr;
    bool (*load_game)(const struct retro_game_info *game) = nullptr;
    bool (*load_game_special)(unsigned game_type, const struct retro_game_info *info, size_t num_info) = nullptr;
    void (*unload_game)(void) = nullptr;
    void (*run)(void) = nullptr;
    void (*reset)(void) = nullptr;
    size_t (*serialize_size)(void) = nullptr;
    bool (*serialize)(void *data, size_t size) = nullptr;
    bool (*unserialize)(const void *data, size_t size) = nullptr;
    void *(*get_memory_data)(unsigned id) = nullptr;
    size_t (*get_memory_size)(unsigned id) = nullptr;
    void (*get_system_av_info)(struct retro_system_av_info *info) = nullptr;
    void (*cheat_reset)(void) = nullptr;
    void (*cheat_set)(unsigned index, bool enabled, const char *code) = nullptr;
};

typedef bool (*sp_menu_active_fn)();
typedef bool (*sp_menu_take_confirmed_fn)();
static sp_menu_active_fn s_spMenuActive = nullptr;
static sp_menu_take_confirmed_fn s_spMenuTakeConfirmed = nullptr;

static CoreDispatch s_activeCore;
static CoreDispatch s_linkCore;
static std::atomic<bool> s_variableUpdated{false};
static std::atomic<bool> s_variableUpdatedP2{false};
static std::string s_savedOriginalCorePath;

static struct retro_disk_control_ext_callback s_diskControlExt = {};
static struct retro_disk_control_callback s_diskControl = {};
static bool s_hasDiskControlExt = false;
static bool s_hasDiskControl = false;

static void setAllVariablesUpdated() {
    s_variableUpdated.store(true, std::memory_order_release);
    s_variableUpdatedP2.store(true, std::memory_order_release);
}

static void* get_sp_manager_ptr();

// ---------------------------------------------------------------------------
// CRC32 helper
// ---------------------------------------------------------------------------

static uint32_t calculate_crc32(const uint8_t* data, size_t length) {
    uint32_t crc = 0xFFFFFFFF;
    for (size_t i = 0; i < length; ++i) {
        crc ^= data[i];
        for (int j = 0; j < 8; ++j) {
            crc = (crc >> 1) ^ (0xEDB88320 & (-(crc & 1)));
        }
    }
    return ~crc;
}

// SRAM Helper to detect if a buffer contains actual meaningful save data (not uniform 0x00 or 0xFF)
static bool isSramBufferNonEmpty(const uint8_t* data, size_t size) {
    if (!data || size == 0) return false;
    uint8_t first = data[0];
    for (size_t i = 1; i < size; ++i) {
        if (data[i] != first) {
            return true;
        }
    }
    return false;
}

#if defined(__aarch64__)
static const uintptr_t MGBA_RUN_OFFSET         = 0x153d94;
static const uintptr_t GOT_OFF_SP_LOAD         = 0x17ad28;
static const uintptr_t GOT_OFF_ANON_MAP        = 0x179900;
static const uintptr_t GOT_OFF_MEMCPY          = 0x179958;
static const uintptr_t GOT_OFF_VFILE_FROM_MEM  = 0x179df0;
static const uintptr_t MGBA_SP_OFFSET          = 0x18a1e0;
static const size_t    SP_PLAYER_STRIDE        = 0x138;
static const size_t    PLAYER_CORE_OFF         = 0x020;
static const size_t    PLAYER_DRIVER_OFF       = 0x040;
static const size_t    PLAYER_ID_OFF           = 0x10c;
static const size_t    PLAYER_ROMDATA_OFF      = 0x118;
static const size_t    PLAYER_ROMSIZE_OFF      = 0x120;
static const size_t    PLAYER_SAVEDATA_OFF     = 0x128;
#elif defined(__arm__)
static const uintptr_t MGBA_RUN_OFFSET         = 0x0cfa70;
static const uintptr_t GOT_OFF_SP_LOAD         = 0x0e80fc;
static const uintptr_t GOT_OFF_ANON_MAP        = 0x0e76ec;
static const uintptr_t GOT_OFF_MEMCPY          = 0x0e817c;
static const uintptr_t GOT_OFF_VFILE_FROM_MEM  = 0x0e7958;
static const uintptr_t MGBA_SP_OFFSET          = 0x0f3a48;
static const size_t    SP_PLAYER_STRIDE        = 0x0a8;
static const size_t    PLAYER_CORE_OFF         = 0x010;
static const size_t    PLAYER_DRIVER_OFF       = 0x020;
static const size_t    PLAYER_ID_OFF           = 0x090;
static const size_t    PLAYER_ROMDATA_OFF      = 0x098;
static const size_t    PLAYER_ROMSIZE_OFF      = 0x09c;
static const size_t    PLAYER_SAVEDATA_OFF     = 0x0a0;
#elif defined(__x86_64__)
static const uintptr_t MGBA_RUN_OFFSET         = 0x15dfb0;
static const uintptr_t GOT_OFF_SP_LOAD         = 0x184fe0;
static const uintptr_t GOT_OFF_ANON_MAP        = 0x183bb8;
static const uintptr_t GOT_OFF_MEMCPY          = 0x183c10;
static const uintptr_t GOT_OFF_VFILE_FROM_MEM  = 0x1840a8;
static const uintptr_t MGBA_SP_OFFSET          = 0x1931b8;
static const size_t    SP_PLAYER_STRIDE        = 0x138;
static const size_t    PLAYER_CORE_OFF         = 0x020;
static const size_t    PLAYER_DRIVER_OFF       = 0x040;
static const size_t    PLAYER_ID_OFF           = 0x10c;
static const size_t    PLAYER_ROMDATA_OFF      = 0x118;
static const size_t    PLAYER_ROMSIZE_OFF      = 0x120;
static const size_t    PLAYER_SAVEDATA_OFF     = 0x128;
#endif

struct GbaSaveInfo {
    uint8_t* data = nullptr;
    size_t size = 0;
};

static GbaSaveInfo getGbaCoreSaveInfo(int playerIndex) {
    GbaSaveInfo info;
    if (s_loadedSystem != "gba" || !s_activeCore.handle) return info;

    if (s_isLinkActive.load(std::memory_order_relaxed)) {
        void* sp = get_sp_manager_ptr();
        if (sp) {
            size_t off = (playerIndex * SP_PLAYER_STRIDE) + PLAYER_SAVEDATA_OFF;
            uint8_t* sd = *reinterpret_cast<uint8_t**>(static_cast<uint8_t*>(sp) + off);
            if (sd) {
                info.data = sd;
                info.size = 0x20000;
                return info;
            }
        }
    }

    if (playerIndex == 0 && s_activeCore.get_memory_data && s_activeCore.get_memory_size) {
        info.data = static_cast<uint8_t*>(s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM));
        info.size = s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM);
    }
    return info;
}

// SRAM Auto-Flush and Dirty-Tracking State with Debounce (Argon & Libretro best practices)
static std::string s_p1SavePath = "";
static std::string s_p2SavePath = "";
static uint32_t s_p1InitialChecksum = 0;
static uint32_t s_p1LastSavedChecksum = 0;
static uint32_t s_p1DebounceLastCrc = 0;
static uint64_t s_p1LastModifiedFrame = 0;
static bool s_p1SramDirty = false;
static bool s_p1HasSavedGame = false;
static bool s_p1LoadedFromDisk = false;

static uint32_t s_p2InitialChecksum = 0;
static uint32_t s_p2LastSavedChecksum = 0;
static uint32_t s_p2DebounceLastCrc = 0;
static uint64_t s_p2LastModifiedFrame = 0;
static bool s_p2SramDirty = false;
static bool s_p2HasSavedGame = false;
static bool s_p2LoadedFromDisk = false;

static std::string s_p3SavePath = "";
static uint32_t s_p3InitialChecksum = 0;
static uint32_t s_p3LastSavedChecksum = 0;
static uint32_t s_p3DebounceLastCrc = 0;
static uint64_t s_p3LastModifiedFrame = 0;
static bool s_p3SramDirty = false;
static bool s_p3HasSavedGame = false;
static bool s_p3LoadedFromDisk = false;

static std::string s_p4SavePath = "";
static uint32_t s_p4InitialChecksum = 0;
static uint32_t s_p4LastSavedChecksum = 0;
static uint32_t s_p4DebounceLastCrc = 0;
static uint64_t s_p4LastModifiedFrame = 0;
static bool s_p4SramDirty = false;
static bool s_p4HasSavedGame = false;
static bool s_p4LoadedFromDisk = false;

static void safeBackupFile(const std::string& path) {
    if (path.empty() || access(path.c_str(), F_OK) != 0) return;
    std::string bakPath = path + ".bak";
    FILE* src = fopen(path.c_str(), "rb");
    if (!src) return;
    fseek(src, 0, SEEK_END);
    long sz = ftell(src);
    fseek(src, 0, SEEK_SET);
    if (sz <= 0) {
        fclose(src);
        return;
    }
    std::vector<uint8_t> sample(sz > 4096 ? 4096 : sz);
    size_t rd = fread(sample.data(), 1, sample.size(), src);
    if (rd == 0 || !isSramBufferNonEmpty(sample.data(), rd)) {
        fclose(src);
        return;
    }
    fseek(src, 0, SEEK_SET);
    std::string tmpBak = bakPath + ".tmp";
    FILE* dst = fopen(tmpBak.c_str(), "wb");
    if (!dst) {
        fclose(src);
        return;
    }
    char buf[8192];
    size_t n;
    while ((n = fread(buf, 1, sizeof(buf), src)) > 0) {
        fwrite(buf, 1, n, dst);
    }
    fflush(dst);
    fsync(fileno(dst));
    fclose(dst);
    fclose(src);
    rename(tmpBak.c_str(), bakPath.c_str());
}
static int countGbaPokemonSectors(const uint8_t* data, size_t size) {
    if (!data || size < 4096) return 0;
    int count = 0;
    size_t sectors = size / 4096;
    if (sectors > 32) sectors = 32;
    for (size_t s = 0; s < sectors; ++s) {
        size_t footerOffset = s * 4096 + 0x0FF8;
        if (footerOffset + 4 <= size) {
            uint32_t magic = (uint32_t)data[footerOffset] |
                            ((uint32_t)data[footerOffset + 1] << 8) |
                            ((uint32_t)data[footerOffset + 2] << 16) |
                            ((uint32_t)data[footerOffset + 3] << 24);
            if (magic == 0x08012025) {
                count++;
            }
        }
    }
    return count;
}

static int countGbaPokemonSectorsInFile(const std::string& path) {
    if (path.empty() || access(path.c_str(), F_OK) != 0) return 0;
    FILE* f = fopen(path.c_str(), "rb");
    if (!f) return 0;
    fseek(f, 0, SEEK_END);
    long sz = ftell(f);
    fseek(f, 0, SEEK_SET);
    if (sz < 4096) {
        fclose(f);
        return 0;
    }
    std::vector<uint8_t> buf(sz > 131072 ? 131072 : sz);
    size_t rd = fread(buf.data(), 1, buf.size(), f);
    fclose(f);
    return countGbaPokemonSectors(buf.data(), rd);
}

static bool atomicSaveSramToFile(const std::string& path, const uint8_t* data, size_t size, bool isGba) {
    if (path.empty() || !data || size == 0) return false;

    // Safety shield for GBA Pokemon:
    // If the file already on disk has >= 14 valid sectors (meaning an active/completed game),
    // and the incoming memory buffer has < 14 valid sectors (title/intro or incomplete buffer),
    // REFUSE to overwrite the file on disk!
    if (isGba) {
        int existingSectors = countGbaPokemonSectorsInFile(path);
        int incomingSectors = countGbaPokemonSectors(data, size);
        if (existingSectors >= 14 && incomingSectors < 14) {
            LOGW("atomicSaveSramToFile: BLOCKED write to %s! Existing save has %d sectors, incoming buffer only has %d sectors. Preserving existing save!",
                 path.c_str(), existingSectors, incomingSectors);
            return false;
        }
    }

    std::string tmp = path + ".tmp";
    FILE* f = fopen(tmp.c_str(), "wb");
    if (!f) {
        LOGE("atomicSaveSramToFile: Failed to open temp file %s for writing", tmp.c_str());
        return false;
    }
    size_t written = fwrite(data, 1, size, f);
    fflush(f);
    fsync(fileno(f));
    fclose(f);

    if (written != size) {
        LOGE("atomicSaveSramToFile: Incomplete write to %s (%zu/%zu bytes)", tmp.c_str(), written, size);
        unlink(tmp.c_str());
        return false;
    }

    safeBackupFile(path);
    if (rename(tmp.c_str(), path.c_str()) != 0) {
        LOGE("atomicSaveSramToFile: Failed to rename %s to %s", tmp.c_str(), path.c_str());
        unlink(tmp.c_str());
        return false;
    }
    return true;
}


static uint64_t s_globalEmulationFrames = 0;
static bool s_p1PendingNdsLoad = false;
static std::string s_p1PendingNdsPath = "";

static bool isDonkeyKong64() {
    auto toLower = [](const std::string& s) {
        std::string res = s;
        for (char &c : res) c = ::tolower((unsigned char)c);
        return res;
    };
    std::string titleLower = toLower(s_romTitle);
    std::string fileLower = toLower(s_loadedFilename);
    if (titleLower.find("donkey kong 64") != std::string::npos ||
        titleLower.find("donkeykong64") != std::string::npos ||
        titleLower.find("dk64") != std::string::npos ||
        titleLower.find("dk 64") != std::string::npos ||
        fileLower.find("donkey kong 64") != std::string::npos ||
        fileLower.find("donkeykong64") != std::string::npos ||
        fileLower.find("dk64") != std::string::npos ||
        fileLower.find("dk 64") != std::string::npos) {
        return true;
    }
    if (s_romData.size() >= 0x40) {
        std::string hdr((const char*)s_romData.data() + 0x20, 20);
        std::string hdrLower = toLower(hdr);
        if (hdrLower.find("donkey kong 64") != std::string::npos ||
            hdrLower.find("donkeykong64") != std::string::npos) {
            return true;
        }
    }
    return false;
}

static void flushPendingSramToDisk() {
    if (!s_p1SavePath.empty() && s_p1SramDirty) {
        void* sram1 = (s_loadedSystem == "gba" && s_isLinkActive.load(std::memory_order_relaxed))
                ? getGbaCoreSaveInfo(0).data
                : ((s_activeCore.handle && s_activeCore.get_memory_data)
                    ? s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM) : ::retro_get_memory_data(RETRO_MEMORY_SAVE_RAM));
        size_t size1 = (s_loadedSystem == "gba" && s_isLinkActive.load(std::memory_order_relaxed))
                ? getGbaCoreSaveInfo(0).size
                : ((s_activeCore.handle && s_activeCore.get_memory_size)
                    ? s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM) : ::retro_get_memory_size(RETRO_MEMORY_SAVE_RAM));
        if (sram1 && size1 > 0 && isSramBufferNonEmpty((const uint8_t*)sram1, size1)) {
            if (atomicSaveSramToFile(s_p1SavePath, (const uint8_t*)sram1, size1, s_loadedSystem == "gba")) {
                s_p1LastSavedChecksum = calculate_crc32((const uint8_t*)sram1, size1);
                s_p1SramDirty = false;
                LOGI("Synchronous SRAM flush complete: safely saved %zu bytes to %s", size1, s_p1SavePath.c_str());
            }
        }
    }
}

// ---------------------------------------------------------------------------
// mgba_splitscreen Multi-ROM GOT Hooking Infrastructure
// Allows Player 1 to load ROM 1 and Player 2 to load distinct ROM 2 natively
// inside mgba_splitscreen from frame zero with no desync or white screens.
// ---------------------------------------------------------------------------



typedef int   (*sp_load_t)(void* sp, int num_players, const void* rom_data, size_t rom_size);
typedef void* (*anon_map_t)(size_t size);
typedef void* (*memcpy_t)(void* dst, const void* src, size_t n);
typedef void* (*vfile_from_mem_t)(void* data, size_t size);

static sp_load_t        s_real_sp_load        = nullptr;
static anon_map_t       s_real_anon_map       = nullptr;
static memcpy_t         s_real_memcpy         = nullptr;
static vfile_from_mem_t s_real_vfile_from_mem = nullptr;

static uintptr_t s_mgba_base = 0;
static bool s_in_sp_load = false;
static bool s_is_different_rom = false;
static void* s_current_sp = nullptr;
static void* s_p2RomAllocatedPtr = nullptr;
static bool s_p1SavePreloaded = false;
static bool s_p2SavePreloaded = false;
static bool s_p3SavePreloaded = false;
static bool s_p4SavePreloaded = false;
static size_t s_rom1_reported_size = 0;
static const void* s_rom1_reported_data = nullptr;

static void fixGbaRomHeaderInPlace(uint8_t* bytes, size_t size) {
    if (!bytes || size <= 0xBD) return;
    bytes[0xB2] = 0x96;
    uint8_t chk = 0;
    for (size_t k = 0xA0; k <= 0xBC; ++k) {
        chk = static_cast<uint8_t>(chk - bytes[k]);
    }
    chk = static_cast<uint8_t>(chk - 0x19);
    bytes[0xBD] = chk;
}

static void* get_sp_manager_ptr() {
    if (!s_activeCore.handle || !s_activeCore.run) return nullptr;
    if (s_mgba_base) {
        return (void*)(s_mgba_base + MGBA_SP_OFFSET);
    }
    Dl_info dlinfo;
    if (dladdr((void*)s_activeCore.run, &dlinfo) && dlinfo.dli_fbase) {
        return (uint8_t*)dlinfo.dli_fbase + MGBA_SP_OFFSET;
    }
    uint8_t* base = (uint8_t*)((uintptr_t)s_activeCore.run - MGBA_RUN_OFFSET);
    return base + MGBA_SP_OFFSET;
}

static bool write_got_slot(uintptr_t got_addr, void* new_fn, void** old_fn_out) {
    if (!got_addr) return false;
    size_t page_sz = sysconf(_SC_PAGESIZE);
    uintptr_t page_start = got_addr & ~(page_sz - 1);
    if (mprotect((void*)page_start, page_sz, PROT_READ | PROT_WRITE) != 0) {
        LOGE("mprotect RW failed for GOT slot 0x%lx: %s", (unsigned long)got_addr, strerror(errno));
        return false;
    }
    void** slot = (void**)got_addr;
    if (old_fn_out && !*old_fn_out) {
        *old_fn_out = *slot;
    }
    *slot = new_fn;
    return true;
}

static void* hooked_anon_map(size_t size) {
    if (s_in_sp_load && s_current_sp != nullptr && s_is_different_rom && !s_p2RomData.empty()) {
        uint8_t* p2 = static_cast<uint8_t*>(s_current_sp) + SP_PLAYER_STRIDE;
        int p2PlayerId = *reinterpret_cast<int*>(p2 + PLAYER_ID_OFF);
        void* p2RomDataPtr = *reinterpret_cast<void**>(p2 + PLAYER_ROMDATA_OFF);
        if (p2PlayerId == 1 && p2RomDataPtr == nullptr && s_p2RomAllocatedPtr == nullptr) {
            size_t allocSize = std::max(size, s_p2RomData.size());
            LOGI("inner hook: anonymousMemoryMap allocating %zu bytes (P2 ROM size=%zu) for Player 2 distinct ROM",
                 allocSize, s_p2RomData.size());
            s_p2RomAllocatedPtr = s_real_anon_map ? s_real_anon_map(allocSize) : malloc(allocSize);
            return s_p2RomAllocatedPtr;
        }
    }
    return s_real_anon_map ? s_real_anon_map(size) : malloc(size);
}

static void* hooked_memcpy(void* dst, const void* src, size_t n) {
    if (s_in_sp_load && s_is_different_rom && dst != nullptr && dst == s_p2RomAllocatedPtr && !s_p2RomData.empty()) {
        LOGI("inner hook: memcpy copying %zu bytes for Player 2 distinct ROM", s_p2RomData.size());
        memcpy(dst, s_p2RomData.data(), s_p2RomData.size());
        if (n > s_p2RomData.size()) {
            memset(static_cast<uint8_t*>(dst) + s_p2RomData.size(), 0xFF, n - s_p2RomData.size());
        }
        return dst;
    }
    return memcpy(dst, src, n);
}

static void* hooked_vfile_from_mem(void* data, size_t size) {
    if (s_in_sp_load && s_current_sp != nullptr && data != nullptr) {
        uint8_t* p1 = static_cast<uint8_t*>(s_current_sp);
        uint8_t* p2 = p1 + SP_PLAYER_STRIDE;
        void* saveData1 = *reinterpret_cast<void**>(p1 + PLAYER_SAVEDATA_OFF);
        void* saveData2 = *reinterpret_cast<void**>(p2 + PLAYER_SAVEDATA_OFF);
        void* saveData3 = *reinterpret_cast<void**>(p1 + 2 * SP_PLAYER_STRIDE + PLAYER_SAVEDATA_OFF);
        void* saveData4 = *reinterpret_cast<void**>(p1 + 3 * SP_PLAYER_STRIDE + PLAYER_SAVEDATA_OFF);

        if (size == 0x20000 && data == saveData1 && !s_p1SavePreloaded) {
            s_p1SavePreloaded = true;
            if (!s_p1SavePath.empty() && access(s_p1SavePath.c_str(), F_OK) == 0) {
                FILE* f1 = fopen(s_p1SavePath.c_str(), "rb");
                if (f1) {
                    memset(saveData1, 0xFF, 0x20000);
                    size_t r1 = fread(saveData1, 1, 0x20000, f1);
                    fclose(f1);
                    if (r1 > 0 && isSramBufferNonEmpty(static_cast<const uint8_t*>(saveData1), r1)) {
                        s_p1HasSavedGame = true;
                        s_p1LoadedFromDisk = true;
                        s_p1InitialChecksum = calculate_crc32(static_cast<const uint8_t*>(saveData1), 0x20000);
                        s_p1LastSavedChecksum = s_p1InitialChecksum;
                        s_p1DebounceLastCrc = s_p1InitialChecksum;
                        LOGI("hooked_vfile_from_mem: Preloaded P1 save before loadSave/reset from %s (%zu bytes)",
                             s_p1SavePath.c_str(), r1);
                    }
                }
            }
        } else if (size == 0x20000 && data == saveData2 && !s_p2SavePreloaded) {
            s_p2SavePreloaded = true;
            bool p2Loaded = false;
            if (!s_p2SavePath.empty() && access(s_p2SavePath.c_str(), F_OK) == 0) {
                FILE* f2 = fopen(s_p2SavePath.c_str(), "rb");
                if (f2) {
                    memset(saveData2, 0xFF, 0x20000);
                    size_t r2 = fread(saveData2, 1, 0x20000, f2);
                    fclose(f2);
                    if (r2 > 0 && isSramBufferNonEmpty(static_cast<const uint8_t*>(saveData2), r2)) {
                        s_p2HasSavedGame = true;
                        s_p2LoadedFromDisk = true;
                        p2Loaded = true;
                        s_p2InitialChecksum = calculate_crc32(static_cast<const uint8_t*>(saveData2), 0x20000);
                        s_p2LastSavedChecksum = s_p2InitialChecksum;
                        s_p2DebounceLastCrc = s_p2InitialChecksum;
                        LOGI("hooked_vfile_from_mem: Preloaded P2 save before loadSave/reset from %s (%zu bytes)",
                             s_p2SavePath.c_str(), r2);
                    }
                }
            }
            if (!p2Loaded) {
                memset(saveData2, 0xFF, 0x20000);
            }
        } else if (size == 0x20000 && data == saveData3 && !s_p3SavePreloaded) {
            s_p3SavePreloaded = true;
            bool p3Loaded = false;
            if (!s_p3SavePath.empty() && access(s_p3SavePath.c_str(), F_OK) == 0) {
                FILE* f3 = fopen(s_p3SavePath.c_str(), "rb");
                if (f3) {
                    memset(saveData3, 0xFF, 0x20000);
                    size_t r3 = fread(saveData3, 1, 0x20000, f3);
                    fclose(f3);
                    if (r3 > 0 && isSramBufferNonEmpty(static_cast<const uint8_t*>(saveData3), r3)) {
                        s_p3HasSavedGame = true;
                        s_p3LoadedFromDisk = true;
                        p3Loaded = true;
                        s_p3InitialChecksum = calculate_crc32(static_cast<const uint8_t*>(saveData3), 0x20000);
                        s_p3LastSavedChecksum = s_p3InitialChecksum;
                        s_p3DebounceLastCrc = s_p3InitialChecksum;
                        LOGI("hooked_vfile_from_mem: Preloaded P3 save before loadSave/reset from %s (%zu bytes)",
                             s_p3SavePath.c_str(), r3);
                    }
                }
            }
            if (!p3Loaded) {
                memset(saveData3, 0xFF, 0x20000);
            }
        } else if (size == 0x20000 && data == saveData4 && !s_p4SavePreloaded) {
            s_p4SavePreloaded = true;
            bool p4Loaded = false;
            if (!s_p4SavePath.empty() && access(s_p4SavePath.c_str(), F_OK) == 0) {
                FILE* f4 = fopen(s_p4SavePath.c_str(), "rb");
                if (f4) {
                    memset(saveData4, 0xFF, 0x20000);
                    size_t r4 = fread(saveData4, 1, 0x20000, f4);
                    fclose(f4);
                    if (r4 > 0 && isSramBufferNonEmpty(static_cast<const uint8_t*>(saveData4), r4)) {
                        s_p4HasSavedGame = true;
                        s_p4LoadedFromDisk = true;
                        p4Loaded = true;
                        s_p4InitialChecksum = calculate_crc32(static_cast<const uint8_t*>(saveData4), 0x20000);
                        s_p4LastSavedChecksum = s_p4InitialChecksum;
                        s_p4DebounceLastCrc = s_p4InitialChecksum;
                        LOGI("hooked_vfile_from_mem: Preloaded P4 save before loadSave/reset from %s (%zu bytes)",
                             s_p4SavePath.c_str(), r4);
                    }
                }
            }
            if (!p4Loaded) {
                memset(saveData4, 0xFF, 0x20000);
            }
        } else if (data == s_p2RomAllocatedPtr && s_p2RomAllocatedPtr != nullptr && s_is_different_rom && !s_p2RomData.empty()) {
            size_t actualP2Size = s_p2RomData.size();
            *reinterpret_cast<size_t*>(p2 + PLAYER_ROMSIZE_OFF) = actualP2Size;
            LOGI("inner hook: VFileFromMemory wrapping %zu bytes for Player 2 distinct ROM", actualP2Size);
            return s_real_vfile_from_mem ? s_real_vfile_from_mem(data, actualP2Size) : nullptr;
        }
    }
    return s_real_vfile_from_mem ? s_real_vfile_from_mem(data, size) : nullptr;
}

static void install_inner_hooks() {
    if (!s_mgba_base) return;
    s_p2RomAllocatedPtr = nullptr;
    s_p1SavePreloaded = false;
    s_p2SavePreloaded = false;
    s_p3SavePreloaded = false;
    s_p4SavePreloaded = false;
    write_got_slot(s_mgba_base + GOT_OFF_ANON_MAP, (void*)hooked_anon_map, (void**)&s_real_anon_map);
    write_got_slot(s_mgba_base + GOT_OFF_MEMCPY, (void*)hooked_memcpy, (void**)&s_real_memcpy);
    write_got_slot(s_mgba_base + GOT_OFF_VFILE_FROM_MEM, (void*)hooked_vfile_from_mem, (void**)&s_real_vfile_from_mem);
}

static void restore_inner_hooks() {
    if (!s_mgba_base) return;
    if (s_real_anon_map) {
        write_got_slot(s_mgba_base + GOT_OFF_ANON_MAP, (void*)s_real_anon_map, nullptr);
    }
    if (s_real_memcpy) {
        write_got_slot(s_mgba_base + GOT_OFF_MEMCPY, (void*)s_real_memcpy, nullptr);
    }
    if (s_real_vfile_from_mem) {
        write_got_slot(s_mgba_base + GOT_OFF_VFILE_FROM_MEM, (void*)s_real_vfile_from_mem, nullptr);
    }
}

static void clearCoreMemoryDescriptors();

static int hooked_sp_load(void* sp, int num_players, const void* rom_data, size_t rom_size) {
    clearCoreMemoryDescriptors();
    LOGI("hooked_sp_load invoked: num_players=%d, rom1_size=%zu, rom2_size=%zu",
         num_players, rom_size, s_p2RomData.size());
    if (num_players <= 1 || s_p2RomData.empty() || !s_real_sp_load) {
        return s_real_sp_load ? s_real_sp_load(sp, num_players, rom_data, rom_size) : 0;
    }

    bool isDifferent = (s_p2RomData.size() != rom_size) ||
                       (memcmp(s_p2RomData.data(), rom_data, s_p2RomData.size()) != 0);

    s_current_sp = sp;
    s_is_different_rom = isDifferent;
    s_rom1_reported_size = rom_size;
    s_rom1_reported_data = rom_data;
    s_in_sp_load = true;
    install_inner_hooks();

    int ret = s_real_sp_load(sp, num_players, rom_data, rom_size);

    restore_inner_hooks();
    s_in_sp_load = false;
    s_current_sp = nullptr;

    if (ret != 0) {
        if (isDifferent && !s_p2RomData.empty()) {
            uint8_t* p2 = (uint8_t*)sp + SP_PLAYER_STRIDE;
            *(size_t*)(p2 + PLAYER_ROMSIZE_OFF) = s_p2RomData.size();
        }
    }

    LOGI("hooked_sp_load finished successfully: ret=%d", ret);
    return ret;
}

static bool install_sp_load_hook() {
    if (!s_activeCore.handle || !s_activeCore.run) return false;
    Dl_info dlinfo;
    uintptr_t base = 0;
    if (dladdr((void*)s_activeCore.run, &dlinfo) && dlinfo.dli_fbase) {
        base = (uintptr_t)dlinfo.dli_fbase;
    } else {
        base = (uintptr_t)s_activeCore.run - MGBA_RUN_OFFSET;
    }
    s_mgba_base = base;
    LOGI("Installing sp_load GOT hook: mgba base = 0x%lx", (unsigned long)base);
    return write_got_slot(base + GOT_OFF_SP_LOAD, (void*)hooked_sp_load, (void**)&s_real_sp_load);
}

static std::atomic<int> s_dirtySramMask{0};

static void checkSramModifications() {
    static int s_checkCounter = 0;
    if (++s_checkCounter % 30 != 0) return; // Chequear periódicamente cada ~30 frames (~0.5 s)

    SAFE_NATIVE_EXEC({
        // 1. Check P1 SRAM
        void* sram1 = nullptr;
        size_t size1 = 0;
        if (s_loadedSystem == "gba" && s_isLinkActive.load(std::memory_order_relaxed)) {
            GbaSaveInfo p1Info = getGbaCoreSaveInfo(0);
            sram1 = p1Info.data;
            size1 = p1Info.size;
        } else {
            sram1 = (s_activeCore.handle && s_activeCore.get_memory_data)
                    ? s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM) : ::retro_get_memory_data(RETRO_MEMORY_SAVE_RAM);
            size1 = (s_activeCore.handle && s_activeCore.get_memory_size)
                    ? s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM) : ::retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);
        }

        if (sram1 && size1 > 0) {
            uint32_t crc1 = calculate_crc32((const uint8_t*)sram1, size1);
            if (s_p1InitialChecksum == 0) {
                s_p1InitialChecksum = crc1;
                s_p1LastSavedChecksum = crc1;
                s_p1DebounceLastCrc = crc1;
                s_p1HasSavedGame = isSramBufferNonEmpty((const uint8_t*)sram1, size1);
            } else if (crc1 != s_p1DebounceLastCrc) {
                // Buffer acaba de cambiar: actualizar frame de última modificación y marcar dirty
                s_p1DebounceLastCrc = crc1;
                s_p1LastModifiedFrame = s_globalEmulationFrames;
                s_p1SramDirty = true;
                if (isSramBufferNonEmpty((const uint8_t*)sram1, size1)) {
                    s_p1HasSavedGame = true;
                }
            } else if (s_p1SramDirty && (s_globalEmulationFrames - s_p1LastModifiedFrame >= 120)) {
                // Pasaron 120 frames (~2 segundos) estables sin modificaciones adicionales -> escritura atómica segura
                if (s_p1HasSavedGame && !s_p1SavePath.empty() && isSramBufferNonEmpty((const uint8_t*)sram1, size1)) {
                    std::string tmpPath = s_p1SavePath + ".tmp";
                    FILE* f1 = fopen(tmpPath.c_str(), "wb");
                    if (f1) {
                        fwrite(sram1, 1, size1, f1);
                        fflush(f1);
                        fsync(fileno(f1));
                        fclose(f1);
                        safeBackupFile(s_p1SavePath);
                        rename(tmpPath.c_str(), s_p1SavePath.c_str());
                        s_p1LastSavedChecksum = crc1;
                        s_p1SramDirty = false;
                        s_dirtySramMask.fetch_or(1, std::memory_order_release);
                        LOGI("Debounced SRAM flush complete: safely written %zu bytes to %s", size1, s_p1SavePath.c_str());
                    }
                } else {
                    s_p1SramDirty = false;
                }
            }
        }

        // 2. Check P2 SRAM si Cable Link está activo
        if (s_isLinkActive.load(std::memory_order_relaxed)) {
            void* sram2 = nullptr;
            size_t size2 = 0;
            if (s_loadedSystem == "gba") {
                GbaSaveInfo p2Info = getGbaCoreSaveInfo(1);
                sram2 = p2Info.data;
                size2 = p2Info.size;
            } else {
                sram2 = (s_linkCore.handle && s_linkCore.get_memory_data)
                        ? s_linkCore.get_memory_data(RETRO_MEMORY_SAVE_RAM) : nullptr;
                size2 = (s_linkCore.handle && s_linkCore.get_memory_size)
                        ? s_linkCore.get_memory_size(RETRO_MEMORY_SAVE_RAM) : 0;
            }

            if (sram2 && size2 > 0) {
                uint32_t crc2 = calculate_crc32((const uint8_t*)sram2, size2);
                if (s_p2InitialChecksum == 0) {
                    s_p2InitialChecksum = crc2;
                    s_p2LastSavedChecksum = crc2;
                    s_p2DebounceLastCrc = crc2;
                    s_p2HasSavedGame = isSramBufferNonEmpty((const uint8_t*)sram2, size2);
                } else if (crc2 != s_p2DebounceLastCrc) {
                    s_p2DebounceLastCrc = crc2;
                    s_p2LastModifiedFrame = s_globalEmulationFrames;
                    s_p2SramDirty = true;
                    if (isSramBufferNonEmpty((const uint8_t*)sram2, size2)) {
                        s_p2HasSavedGame = true;
                    }
                } else if (s_p2SramDirty && (s_globalEmulationFrames - s_p2LastModifiedFrame >= 120)) {
                    if (s_p2HasSavedGame && !s_p2SavePath.empty() && isSramBufferNonEmpty((const uint8_t*)sram2, size2)) {
                        std::string tmpPath2 = s_p2SavePath + ".tmp";
                        FILE* f2 = fopen(tmpPath2.c_str(), "wb");
                        if (f2) {
                            fwrite(sram2, 1, size2, f2);
                            fflush(f2);
                            fsync(fileno(f2));
                            fclose(f2);
                            safeBackupFile(s_p2SavePath);
                            rename(tmpPath2.c_str(), s_p2SavePath.c_str());
                            s_p2LastSavedChecksum = crc2;
                            s_p2SramDirty = false;
                            s_dirtySramMask.fetch_or(2, std::memory_order_release);
                            LOGI("Debounced P2 SRAM flush complete: safely written %zu bytes to %s", size2, s_p2SavePath.c_str());
                        }
                    } else {
                        s_p2SramDirty = false;
                    }
                }
            }

            // 3. Check P3 SRAM si Cable Link 4P está activo
            if (s_loadedSystem == "gba" && s_linkPlayerCount.load(std::memory_order_relaxed) == 4) {
                GbaSaveInfo p3Info = getGbaCoreSaveInfo(2);
                void* sram3 = p3Info.data;
                size_t size3 = p3Info.size;
                if (sram3 && size3 > 0) {
                    uint32_t crc3 = calculate_crc32((const uint8_t*)sram3, size3);
                    if (s_p3InitialChecksum == 0) {
                        s_p3InitialChecksum = crc3;
                        s_p3LastSavedChecksum = crc3;
                        s_p3DebounceLastCrc = crc3;
                        s_p3HasSavedGame = isSramBufferNonEmpty((const uint8_t*)sram3, size3);
                    } else if (crc3 != s_p3DebounceLastCrc) {
                        s_p3DebounceLastCrc = crc3;
                        s_p3LastModifiedFrame = s_globalEmulationFrames;
                        s_p3SramDirty = true;
                        if (isSramBufferNonEmpty((const uint8_t*)sram3, size3)) {
                            s_p3HasSavedGame = true;
                        }
                    } else if (s_p3SramDirty && (s_globalEmulationFrames - s_p3LastModifiedFrame >= 120)) {
                        if (s_p3HasSavedGame && !s_p3SavePath.empty() && isSramBufferNonEmpty((const uint8_t*)sram3, size3)) {
                            std::string tmpPath3 = s_p3SavePath + ".tmp";
                            FILE* f3 = fopen(tmpPath3.c_str(), "wb");
                            if (f3) {
                                fwrite(sram3, 1, size3, f3);
                                fflush(f3);
                                fsync(fileno(f3));
                                fclose(f3);
                                safeBackupFile(s_p3SavePath);
                                rename(tmpPath3.c_str(), s_p3SavePath.c_str());
                                s_p3LastSavedChecksum = crc3;
                                s_p3SramDirty = false;
                                s_dirtySramMask.fetch_or(4, std::memory_order_release);
                                LOGI("Debounced P3 SRAM flush complete: safely written %zu bytes to %s", size3, s_p3SavePath.c_str());
                            }
                        } else {
                            s_p3SramDirty = false;
                        }
                    }
                }

                // 4. Check P4 SRAM
                GbaSaveInfo p4Info = getGbaCoreSaveInfo(3);
                void* sram4 = p4Info.data;
                size_t size4 = p4Info.size;
                if (sram4 && size4 > 0) {
                    uint32_t crc4 = calculate_crc32((const uint8_t*)sram4, size4);
                    if (s_p4InitialChecksum == 0) {
                        s_p4InitialChecksum = crc4;
                        s_p4LastSavedChecksum = crc4;
                        s_p4DebounceLastCrc = crc4;
                        s_p4HasSavedGame = isSramBufferNonEmpty((const uint8_t*)sram4, size4);
                    } else if (crc4 != s_p4DebounceLastCrc) {
                        s_p4DebounceLastCrc = crc4;
                        s_p4LastModifiedFrame = s_globalEmulationFrames;
                        s_p4SramDirty = true;
                        if (isSramBufferNonEmpty((const uint8_t*)sram4, size4)) {
                            s_p4HasSavedGame = true;
                        }
                    } else if (s_p4SramDirty && (s_globalEmulationFrames - s_p4LastModifiedFrame >= 120)) {
                        if (s_p4HasSavedGame && !s_p4SavePath.empty() && isSramBufferNonEmpty((const uint8_t*)sram4, size4)) {
                            std::string tmpPath4 = s_p4SavePath + ".tmp";
                            FILE* f4 = fopen(tmpPath4.c_str(), "wb");
                            if (f4) {
                                fwrite(sram4, 1, size4, f4);
                                fflush(f4);
                                fsync(fileno(f4));
                                fclose(f4);
                                safeBackupFile(s_p4SavePath);
                                rename(tmpPath4.c_str(), s_p4SavePath.c_str());
                                s_p4LastSavedChecksum = crc4;
                                s_p4SramDirty = false;
                                s_dirtySramMask.fetch_or(8, std::memory_order_release);
                                LOGI("Debounced P4 SRAM flush complete: safely written %zu bytes to %s", size4, s_p4SavePath.c_str());
                            }
                        } else {
                            s_p4SramDirty = false;
                        }
                    }
                }
            }
        }
    }, {});
}

// ---------------------------------------------------------------------------
// Libretro Host Callbacks
// ---------------------------------------------------------------------------

static std::string s_systemDir = "/data/data/com.superfrank.emu/files";
static std::string s_pendingNdsSavePath = "";

struct CachedMemoryDescriptor {
    uint64_t flags;
    void *ptr;
    size_t offset;
    size_t start;
    size_t select;
    size_t disconnect;
    size_t len;
};

static std::vector<CachedMemoryDescriptor> s_cachedMemoryDescriptors;
static std::mutex s_mmapMutex;

static void clearCoreMemoryDescriptors() {
    std::lock_guard<std::mutex> lock(s_mmapMutex);
    s_cachedMemoryDescriptors.clear();
}

static void saveCoreMemoryDescriptors(const struct retro_memory_map *mmap) {
    if (!mmap || !mmap->descriptors || mmap->num_descriptors == 0) return;
    std::lock_guard<std::mutex> lock(s_mmapMutex);
    s_cachedMemoryDescriptors.clear();
    s_cachedMemoryDescriptors.reserve(mmap->num_descriptors);
    for (unsigned i = 0; i < mmap->num_descriptors; ++i) {
        const auto &d = mmap->descriptors[i];
        CachedMemoryDescriptor cd;
        cd.flags = d.flags;
        cd.ptr = d.ptr;
        cd.offset = d.offset;
        cd.start = d.start;
        cd.select = d.select;
        cd.disconnect = d.disconnect;
        cd.len = d.len;
        s_cachedMemoryDescriptors.push_back(cd);
    }
    LOGI("Cached %zu core memory map descriptors for RetroAchievements", s_cachedMemoryDescriptors.size());
}

// ---------------------------------------------------------------------------
// Peripherals & Sensors State
// ---------------------------------------------------------------------------
static std::atomic<int16_t> s_lightgunX{0};
static std::atomic<int16_t> s_lightgunY{0};
static std::atomic<int> s_lightgunTriggerFrames{0};

// NDS Touchscreen / Stylus Pointer state
static std::atomic<int16_t> s_pointerX{0};
static std::atomic<int16_t> s_pointerY{0};
static std::atomic<bool> s_pointerPressed{false};

// NDS Player 2 Touchscreen / Stylus Pointer state
static std::atomic<int16_t> s_p2PointerX{0};
static std::atomic<int16_t> s_p2PointerY{0};
static std::atomic<bool> s_p2PointerPressed{false};

static std::atomic<int16_t> s_mouseDeltaX{0};
static std::atomic<int16_t> s_mouseDeltaY{0};
static std::atomic<bool> s_mouseLeft{false};
static std::atomic<bool> s_mouseRight{false};

static std::atomic<int> s_solarSensorLevel{0};
static std::atomic<float> s_accelX{0.0f};
static std::atomic<float> s_accelY{0.0f};
static std::atomic<float> s_accelZ{9.80665f};

static std::atomic<uint16_t> s_pendingRumbleStrength{0};
// Independent per-channel Libretro rumble state (avoids WEAK=0 clobbering STRONG=65535)
static std::atomic<uint16_t> s_rumbleStrong{0};
static std::atomic<uint16_t> s_rumbleWeak{0};
static std::atomic<uint16_t> s_activeRumbleStrength{0};
static std::atomic<bool> s_n64Pak1Rumble{true};
static std::atomic<bool> s_dioramaLayerTaggingEnabled{false};

// N64 Transfer Pak (Game Boy / GBC): linked cartridge ROM & RAM paths
static std::mutex s_tpakMutex;
static std::string s_tpakRomPath;
static std::string s_tpakRamPath;
static std::atomic<bool> s_tpakActive{false};

// N64 Controller Slot 1: 0 = none, 1 = memory (Controller Pak), 2 = rumble (Rumble Pak), 3 = transfer (Transfer Pak)
static std::atomic<int> s_n64PakMode{2};

static const char* currentN64Pak1Value() {
    switch (s_n64PakMode.load(std::memory_order_relaxed)) {
        case 0: return "none";
        case 1: return "memory";
        case 3: return s_tpakActive.load(std::memory_order_relaxed) ? "transfer" : "rumble";
        default: return "rumble";
    }
}

static void syncTransferPakPathsToCore() {
    if (!s_activeCore.handle) return;
    auto **pRom = reinterpret_cast<char**>(dlsym(s_activeCore.handle, "retro_transferpak_rom_path"));
    auto **pRam = reinterpret_cast<char**>(dlsym(s_activeCore.handle, "retro_transferpak_ram_path"));
    std::lock_guard<std::mutex> lock(s_tpakMutex);
    if (pRom) {
        if (*pRom) {
            free(*pRom);
            *pRom = nullptr;
        }
        if (s_tpakActive.load(std::memory_order_relaxed) && !s_tpakRomPath.empty()) {
            *pRom = strdup(s_tpakRomPath.c_str());
            LOGI("Transfer Pak: GB ROM configured in core: %s", s_tpakRomPath.c_str());
        }
    }
    if (pRam) {
        if (*pRam) {
            free(*pRam);
            *pRam = nullptr;
        }
        if (s_tpakActive.load(std::memory_order_relaxed) && !s_tpakRamPath.empty()) {
            *pRam = strdup(s_tpakRamPath.c_str());
            LOGI("Transfer Pak: GB RAM configured in core: %s", s_tpakRamPath.c_str());
        }
    }
}

// Declared ahead of cb_set_rumble_state so GB/GBC rumble gating works immediately
static std::atomic<bool> s_gbRumbleEnabled{true};
static std::atomic<bool> s_gbPrinterEnabled{false};

static bool cb_set_rumble_state(unsigned port, enum retro_rumble_effect effect, uint16_t strength) {
    if (port != 0) return true; // Only player 1 vibrates the phone
    if ((s_loadedSystem == "gb" || s_loadedSystem == "gbc") &&
        !s_gbRumbleEnabled.load(std::memory_order_relaxed)) {
        s_rumbleStrong.store(0, std::memory_order_relaxed);
        s_rumbleWeak.store(0, std::memory_order_relaxed);
        s_activeRumbleStrength.store(0, std::memory_order_release);
        s_pendingRumbleStrength.store(0, std::memory_order_release);
        return true;
    }
    if (effect == RETRO_RUMBLE_STRONG) {
        s_rumbleStrong.store(strength, std::memory_order_relaxed);
    } else if (effect == RETRO_RUMBLE_WEAK) {
        s_rumbleWeak.store(strength, std::memory_order_relaxed);
    }
    uint16_t effective = std::max(
        s_rumbleStrong.load(std::memory_order_relaxed),
        s_rumbleWeak.load(std::memory_order_relaxed)
    );
    s_activeRumbleStrength.store(effective, std::memory_order_release);
    static std::atomic<bool> s_loggedFirstRumble{false};
    if (effective > 0 && !s_loggedFirstRumble.exchange(true)) {
        LOGI("Rumble: first core signal (port=%u effect=%d strength=%u effective=%u)",
             port, (int)effect, (unsigned)strength, (unsigned)effective);
    }
    if (effective > 0) {
        uint16_t cur = s_pendingRumbleStrength.load(std::memory_order_relaxed);
        if (effective > cur) {
            s_pendingRumbleStrength.store(effective, std::memory_order_release);
        }
    }
    return true;
}

// ===========================================================================
// GB / GBC Virtual Thermal Printer (mGBA GBSIO Hook - exact V3 protocol)
// ===========================================================================
static std::mutex s_printerMutex;
static int s_printerRxState = 0;
static uint8_t s_printerCmd = 0;
static uint8_t s_printerComp = 0;
static uint16_t s_printerDataLen = 0;
static uint16_t s_printerCalcChk = 0;
static uint8_t s_printerChkLo = 0;
static uint8_t s_printerStatus = 0x00;
static int s_printerBusyPollsRemaining = 0;
static std::vector<uint8_t> s_printerPayload;
static std::vector<uint8_t> s_printerTileBuffer;
static std::vector<uint32_t> s_printerAccumulatedPixels;
static std::vector<uint32_t> s_printerReadyPixels;
static int s_printerReadyWidth = 0;
static int s_printerReadyHeight = 0;
static uint64_t s_printerLastPrintFrame = 0;
static std::atomic<bool> s_hasPendingPrinterImage{false};
static std::atomic<bool> s_printerLoggedFirstSync{false};

static void flushPrinterAccumulatedLocked() {
    if (s_printerAccumulatedPixels.empty()) return;
    int rows = static_cast<int>(s_printerAccumulatedPixels.size() / 160);
    if (rows <= 0) {
        s_printerAccumulatedPixels.clear();
        return;
    }
    s_printerReadyPixels = s_printerAccumulatedPixels;
    s_printerReadyWidth = 160;
    s_printerReadyHeight = rows;
    s_printerAccumulatedPixels.clear();
    s_hasPendingPrinterImage.store(true, std::memory_order_release);
    LOGI("GB Thermal Printer: Rendered print ready (%dx%d pixels)", s_printerReadyWidth, s_printerReadyHeight);
}

static void checkGbPrinterAutoFlush() {
    if (!s_gbPrinterEnabled.load(std::memory_order_relaxed)) return;
    std::lock_guard<std::mutex> lock(s_printerMutex);
    if (!s_printerAccumulatedPixels.empty() &&
        s_globalEmulationFrames > s_printerLastPrintFrame + 90) {
        flushPrinterAccumulatedLocked();
    }
}

static uint8_t processGbPrinterByte(uint8_t tx) {
    std::lock_guard<std::mutex> lock(s_printerMutex);
    switch (s_printerRxState) {
        case 0: // SYNC_1 (0x88)
            if (tx == 0x88) {
                s_printerRxState = 1;
                if (!s_printerLoggedFirstSync.exchange(true)) {
                    LOGI("GB Printer: first SYNC byte (0x88) received via mGBA GBSIO");
                }
            }
            return 0x00;
        case 1: // SYNC_2 (0x33)
            if (tx == 0x33) {
                s_printerRxState = 2;
            } else if (tx != 0x88) {
                s_printerRxState = 0;
            }
            return 0x00;
        case 2: // CMD (0x01=INIT, 0x02=PRINT, 0x04=DATA, 0x0F=STATUS)
            s_printerCmd = tx;
            s_printerCalcChk = tx;
            s_printerRxState = 3;
            return 0x00;
        case 3: // COMPRESSION FLAG
            s_printerComp = tx;
            s_printerCalcChk = static_cast<uint16_t>(s_printerCalcChk + tx);
            s_printerRxState = 4;
            return 0x00;
        case 4: // LEN_LO
            s_printerDataLen = tx;
            s_printerCalcChk = static_cast<uint16_t>(s_printerCalcChk + tx);
            s_printerRxState = 5;
            return 0x00;
        case 5: // LEN_HI
            s_printerDataLen |= (static_cast<uint16_t>(tx) << 8);
            s_printerCalcChk = static_cast<uint16_t>(s_printerCalcChk + tx);
            s_printerPayload.clear();
            if (s_printerDataLen > 0 && s_printerDataLen <= 2048) {
                s_printerPayload.reserve(s_printerDataLen);
                s_printerRxState = 6;
            } else {
                s_printerDataLen = 0;
                s_printerRxState = 7;
            }
            return 0x00;
        case 6: // PAYLOAD BYTES
            s_printerPayload.push_back(tx);
            s_printerCalcChk = static_cast<uint16_t>(s_printerCalcChk + tx);
            if (s_printerPayload.size() >= s_printerDataLen) {
                s_printerRxState = 7;
            }
            return 0x00;
        case 7: // CHK_LO
            s_printerChkLo = tx;
            s_printerRxState = 8;
            return 0x00;
        case 8: // CHK_HI
            s_printerRxState = 9;
            return 0x00;
        case 9: { // ALIVE / DEVICE ID (0x81) & COMMAND EXECUTION
            if (s_printerCmd == 0x01) { // INIT
                s_printerTileBuffer.clear();
                s_printerStatus = 0x00;
                s_printerBusyPollsRemaining = 0;
            } else if (s_printerCmd == 0x04) { // DATA
                if (!s_printerPayload.empty()) {
                    if (s_printerComp == 0) {
                        s_printerTileBuffer.insert(s_printerTileBuffer.end(),
                                                   s_printerPayload.begin(),
                                                   s_printerPayload.end());
                    } else {
                        // RLE decompression
                        size_t i = 0;
                        while (i < s_printerPayload.size()) {
                            uint8_t tag = s_printerPayload[i++];
                            if (tag & 0x80) {
                                size_t runLen = static_cast<size_t>(tag & 0x7F) + 2;
                                if (i < s_printerPayload.size()) {
                                    uint8_t val = s_printerPayload[i++];
                                    s_printerTileBuffer.insert(s_printerTileBuffer.end(), runLen, val);
                                }
                            } else {
                                size_t litLen = static_cast<size_t>(tag & 0x7F) + 1;
                                for (size_t k = 0; k < litLen && i < s_printerPayload.size(); ++k) {
                                    s_printerTileBuffer.push_back(s_printerPayload[i++]);
                                }
                            }
                        }
                    }
                    s_printerStatus = 0x08; // Unprinted data ready in buffer
                } else if (!s_printerTileBuffer.empty()) {
                    s_printerStatus = 0x08; // EOF empty DATA packet: keep bit 3 set until PRINT
                }
            } else if (s_printerCmd == 0x02) { // PRINT
                uint8_t margins = (s_printerPayload.size() >= 2) ? s_printerPayload[1] : 0x03;
                uint8_t palByte = (s_printerPayload.size() >= 3) ? s_printerPayload[2] : 0xE4;
                if (palByte == 0x00) palByte = 0xE4;

                const uint32_t shadeLut[4] = {
                    0xFFFFFFFFu, // 0: White thermal paper
                    0xFFAAAAAAu, // 1: Light gray
                    0xFF555555u, // 2: Dark gray
                    0xFF111111u  // 3: Deep thermal black
                };

                size_t totalTiles = s_printerTileBuffer.size() / 16;
                size_t tileRows = (totalTiles + 19) / 20;
                if (tileRows > 0) {
                    size_t startPixelIdx = s_printerAccumulatedPixels.size();
                    s_printerAccumulatedPixels.resize(startPixelIdx + tileRows * 8 * 160, 0xFFFFFFFFu);
                    for (size_t tr = 0; tr < tileRows; ++tr) {
                        for (size_t tc = 0; tc < 20; ++tc) {
                            size_t tileIdx = tr * 20 + tc;
                            if (tileIdx >= totalTiles) break;
                            const uint8_t* tilePtr = s_printerTileBuffer.data() + tileIdx * 16;
                            for (size_t py = 0; py < 8; ++py) {
                                uint8_t lo = tilePtr[py * 2];
                                uint8_t hi = tilePtr[py * 2 + 1];
                                size_t rowOffset = startPixelIdx + (tr * 8 + py) * 160 + tc * 8;
                                for (size_t px = 0; px < 8; ++px) {
                                    int bit = 7 - static_cast<int>(px);
                                    int colorIdx = ((hi >> bit) & 1) << 1 | ((lo >> bit) & 1);
                                    int shade = (palByte >> (colorIdx * 2)) & 0x03;
                                    s_printerAccumulatedPixels[rowOffset + px] = shadeLut[shade];
                                }
                            }
                        }
                    }
                }
                s_printerTileBuffer.clear();
                s_printerLastPrintFrame = s_globalEmulationFrames;
                if ((margins & 0x0F) > 0 || s_printerAccumulatedPixels.size() >= 160 * 288) {
                    flushPrinterAccumulatedLocked();
                }
                s_printerStatus = 0x06;
                s_printerBusyPollsRemaining = 3;
            }
            s_printerRxState = 10;
            return 0x81;
        }
        case 10: { // STATUS BYTE
            uint8_t st = s_printerStatus;
            if (s_printerCmd == 0x0F) {
                if (s_printerBusyPollsRemaining > 0) {
                    s_printerBusyPollsRemaining--;
                    if (s_printerBusyPollsRemaining == 0) {
                        s_printerStatus = 0x04;
                    }
                } else if (s_printerStatus == 0x04) {
                    s_printerStatus = 0x00;
                }
            }
            s_printerRxState = 0;
            return st;
        }
        default:
            s_printerRxState = 0;
            return 0x00;
    }
}

struct GbPrinterSioDriverRaw {
    void* p;
    bool (*init)(GbPrinterSioDriverRaw* driver);
    void (*deinit)(GbPrinterSioDriverRaw* driver);
    void (*writeSB)(GbPrinterSioDriverRaw* driver, uint8_t value);
    uint8_t (*writeSC)(GbPrinterSioDriverRaw* driver, uint8_t value);
};

static uint8_t* s_gbPrinterGbPtr = nullptr;
static uint8_t* s_gbPrinterSioPtr = nullptr;
static void** s_gbPrinterDriverSlot = nullptr;
static uint8_t* s_gbPrinterPendingSB = nullptr;
static std::atomic<uint8_t> s_gbPrinterLastSB{0xFF};
static GbPrinterSioDriverRaw s_gbPrinterDriver = {};

static bool gb_printer_sio_init(GbPrinterSioDriverRaw* driver) { (void)driver; return true; }
static void gb_printer_sio_deinit(GbPrinterSioDriverRaw* driver) { (void)driver; }
static void gb_printer_sio_write_sb(GbPrinterSioDriverRaw* driver, uint8_t value) {
    (void)driver;
    s_gbPrinterLastSB.store(value, std::memory_order_release);
}
static uint8_t gb_printer_sio_write_sc(GbPrinterSioDriverRaw* driver, uint8_t value) {
    (void)driver;
    if (s_gbPrinterEnabled.load(std::memory_order_relaxed) &&
        !s_isLinkActive.load(std::memory_order_relaxed) &&
        s_gbWirelessRole.load(std::memory_order_relaxed) == 0) {
        if ((value & 0x81) == 0x81) {
            uint8_t tx = s_gbPrinterLastSB.load(std::memory_order_acquire);
            uint8_t reply = processGbPrinterByte(tx);
            if (s_gbPrinterPendingSB) {
                *s_gbPrinterPendingSB = reply;
            }
        }
    }
    return value;
}

static void detachGbPrinterSioDriver() {
    if (s_gbPrinterDriverSlot && *s_gbPrinterDriverSlot == &s_gbPrinterDriver) {
        *s_gbPrinterDriverSlot = nullptr;
    }
    s_gbPrinterGbPtr = nullptr;
    s_gbPrinterSioPtr = nullptr;
    s_gbPrinterDriverSlot = nullptr;
    s_gbPrinterPendingSB = nullptr;
}

static bool attachGbPrinterSioDriver(CoreDispatch& coreDisp) {
    detachGbPrinterSioDriver();
    if (!coreDisp.handle || !coreDisp.run) return false;

    Dl_info dlinfo = {};
    if (!dladdr(reinterpret_cast<void*>(coreDisp.run), &dlinfo) || !dlinfo.dli_fbase) {
        LOGE("attachGbPrinterSioDriver: dladdr failed");
        return false;
    }
    // Only hook mGBA core (skip Gambatte / other cores safely)
    if (dlinfo.dli_fname && strstr(dlinfo.dli_fname, "mgba") == nullptr) {
        LOGI("attachGbPrinterSioDriver: active core is not mGBA (%s), skipping hook", dlinfo.dli_fname);
        return false;
    }
    uintptr_t base = reinterpret_cast<uintptr_t>(dlinfo.dli_fbase);
    uint8_t* gb = nullptr;
    uint8_t* sio = nullptr;

#if defined(__aarch64__)
    // Primary fast-path for bundled arm64-v8a mgba_libretro_android.so (identical to V3)
    void* candidateCore = *reinterpret_cast<void**>(base + 0x2642d8);
    if (candidateCore) {
        uint8_t* candidateGb = *reinterpret_cast<uint8_t**>(static_cast<uint8_t*>(candidateCore) + sizeof(void*));
        if (candidateGb && *reinterpret_cast<void**>(candidateGb + 0x8b8) == candidateGb) {
            gb = candidateGb;
            sio = candidateGb + 0x8b8;
        }
    }
#endif

#if defined(__aarch64__)
    // Dynamic fallback scan using WRAM pointer match & self-referential sio->p == gb invariant
    // Guarded to arm64-v8a: 32-bit mgba_libretro_android.so has a smaller mapping than 0x280000.
    if (!gb && coreDisp.get_memory_data) {
        void* wramPtr = coreDisp.get_memory_data(RETRO_MEMORY_SYSTEM_RAM);
        if (wramPtr) {
            for (uintptr_t off = 0x150000; off < 0x280000; off += sizeof(void*)) {
                void* cCore = *reinterpret_cast<void**>(base + off);
                if (!cCore || (reinterpret_cast<uintptr_t>(cCore) & (sizeof(void*) - 1)) != 0) continue;
                uint8_t* cGb = *reinterpret_cast<uint8_t**>(static_cast<uint8_t*>(cCore) + sizeof(void*));
                if (!cGb || (reinterpret_cast<uintptr_t>(cGb) & (sizeof(void*) - 1)) != 0) continue;
                for (size_t wOff = 0x100; wOff <= 0x200; wOff += sizeof(void*)) {
                    if (*reinterpret_cast<void**>(cGb + wOff) == wramPtr) {
                        for (size_t sOff = 0x400; sOff <= 0xB00; sOff += sizeof(void*)) {
                            if (*reinterpret_cast<void**>(cGb + sOff) == cGb) {
                                gb = cGb;
                                sio = cGb + sOff;
                                break;
                            }
                        }
                        break;
                    }
                }
                if (gb && sio) break;
            }
        }
    }
#endif

    if (!gb || !sio) {
        LOGE("attachGbPrinterSioDriver: Could not locate struct GB / GBSIO in mGBA");
        return false;
    }

    s_gbPrinterGbPtr = gb;
    s_gbPrinterSioPtr = sio;
#if defined(__aarch64__) || defined(__x86_64__)
    s_gbPrinterDriverSlot = reinterpret_cast<void**>(sio + 0x30);
    s_gbPrinterPendingSB = sio + 0x44;
    s_gbPrinterLastSB.store(*(gb + 0x1b5), std::memory_order_relaxed);
#else
    s_gbPrinterDriverSlot = reinterpret_cast<void**>(sio + 0x1c);
    s_gbPrinterPendingSB = sio + 0x2c;
    s_gbPrinterLastSB.store(*(gb + 0x145), std::memory_order_relaxed);
#endif

    s_gbPrinterDriver.p = sio;
    s_gbPrinterDriver.init = gb_printer_sio_init;
    s_gbPrinterDriver.deinit = gb_printer_sio_deinit;
    s_gbPrinterDriver.writeSB = gb_printer_sio_write_sb;
    s_gbPrinterDriver.writeSC = gb_printer_sio_write_sc;

    *s_gbPrinterDriverSlot = &s_gbPrinterDriver;
    if (s_gbPrinterPendingSB) {
        *s_gbPrinterPendingSB = 0xFF;
    }
    LOGI("GB Printer: Hooked mGBA GBSIO at %p (GB=%p)", (void*)sio, (void*)gb);
    return true;
}

static bool cb_set_sensor_state(unsigned port, enum retro_sensor_action action, unsigned rate) {
    return true;
}

static float cb_get_sensor_input(unsigned port, unsigned id) {
    switch (id) {
        case RETRO_SENSOR_ACCELEROMETER_X:
            return s_accelX.load(std::memory_order_relaxed) / 9.80665f;
        case RETRO_SENSOR_ACCELEROMETER_Y:
            return s_accelY.load(std::memory_order_relaxed) / 9.80665f;
        case RETRO_SENSOR_ACCELEROMETER_Z:
            return s_accelZ.load(std::memory_order_relaxed) / 9.80665f;
        case RETRO_SENSOR_ILLUMINANCE: {
            int level = s_solarSensorLevel.load(std::memory_order_relaxed);
            static const float s_luxMap[11] = {
                0.0f, 300.0f, 700.0f, 1200.0f, 1800.0f,
                2500.0f, 4800.0f, 8500.0f, 14000.0f, 21000.0f, 29000.0f
            };
            if (level < 0) level = 0;
            if (level > 10) level = 10;
            return s_luxMap[level];
        }
        default:
            return 0.0f;
    }
}

static void cb_log(enum retro_log_level level, const char *fmt, ...) {
    va_list va;
    va_start(va, fmt);
    int androidLevel = ANDROID_LOG_INFO;
    switch (level) {
        case RETRO_LOG_DEBUG: androidLevel = ANDROID_LOG_DEBUG; break;
        case RETRO_LOG_INFO:  androidLevel = ANDROID_LOG_INFO;  break;
        case RETRO_LOG_WARN:  androidLevel = ANDROID_LOG_WARN;  break;
        case RETRO_LOG_ERROR: androidLevel = ANDROID_LOG_ERROR; break;
        default: break;
    }
    __android_log_vprint(androidLevel, TAG, fmt, va);
    va_end(va);
}

// ---------------------------------------------------------------------------
// Hardware Rendering (RETRO_ENVIRONMENT_SET_HW_RENDER)
// Receta equivalente a LibretroDroid (Lemuroid): el core (Mupen64Plus-Next GLES3 + GLideN64)
// dibuja directamente en un FBO propio dentro del contexto EGL del GLSurfaceView.
// retro_run() se ejecuta en el hilo GL (getVideoFrame), por lo que no hace falta contexto compartido.
// ---------------------------------------------------------------------------
static struct retro_hw_render_callback s_hwCallback {};
static std::atomic<bool> s_hwRenderEnabled{false};
static std::atomic<bool> s_hwContextLost{false};
static bool s_hwContextReady = false;
static GLuint s_hwFbo = 0, s_hwTex = 0, s_hwDepth = 0;
static unsigned s_hwFboW = 0, s_hwFboH = 0;
static unsigned s_hwMaxW = 640, s_hwMaxH = 480;
static std::atomic<int> s_hwReadbackState{0}; // 0 idle, 1 requested, 2 done
static unsigned s_hwFrameCounter = 0;

static uintptr_t cb_hw_get_current_framebuffer() {
    return static_cast<uintptr_t>(s_hwFbo);
}

static retro_proc_address_t cb_hw_get_proc_address(const char *sym) {
    void *p = reinterpret_cast<void*>(eglGetProcAddress(sym));
    if (!p) {
        static void *s_glesLib = nullptr;
        if (!s_glesLib) s_glesLib = dlopen("libGLESv3.so", RTLD_NOW | RTLD_LOCAL);
        if (!s_glesLib) s_glesLib = dlopen("libGLESv2.so", RTLD_NOW | RTLD_LOCAL);
        if (s_glesLib) p = dlsym(s_glesLib, sym);
    }
    return reinterpret_cast<retro_proc_address_t>(p);
}

// Restauración completa de estado GLES3 (requerida antes de context_reset de cores HW
// distintos como PSP -> N64, ya que la caché de GLideN64 asume un contexto GL virgen).
static void hwResetFullGles3State() {
    for (int i = 0; i < 16 && glGetError() != GL_NO_ERROR; ++i) {}
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 0);
    glBindRenderbuffer(GL_RENDERBUFFER, 0);
    glBindVertexArray(0);
    glBindBuffer(GL_ARRAY_BUFFER, 0);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
    glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
    glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    glBindBuffer(GL_UNIFORM_BUFFER, 0);
    glBindBuffer(GL_COPY_READ_BUFFER, 0);
    glBindBuffer(GL_COPY_WRITE_BUFFER, 0);
    glBindBuffer(GL_TRANSFORM_FEEDBACK_BUFFER, 0);
    for (GLuint i = 0; i < 16; ++i) {
        glActiveTexture(GL_TEXTURE0 + i);
        glBindTexture(GL_TEXTURE_2D, 0);
        glBindTexture(GL_TEXTURE_CUBE_MAP, 0);
        glBindSampler(i, 0);
    }
    glActiveTexture(GL_TEXTURE0);
    for (GLuint i = 0; i < 16; ++i) {
        glDisableVertexAttribArray(i);
    }
    glUseProgram(0);
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    glDepthMask(GL_TRUE);
    glDepthFunc(GL_LESS);
    glDepthRangef(0.0f, 1.0f);
    glStencilMask(0xFF);
    glStencilFunc(GL_ALWAYS, 0, 0xFF);
    glStencilOp(GL_KEEP, GL_KEEP, GL_KEEP);
    glBlendEquation(GL_FUNC_ADD);
    glBlendFunc(GL_ONE, GL_ZERO);
    glBlendColor(0.0f, 0.0f, 0.0f, 0.0f);
    glFrontFace(GL_CCW);
    glCullFace(GL_BACK);
    glPolygonOffset(0.0f, 0.0f);
    glDisable(GL_DEPTH_TEST);
    glDisable(GL_STENCIL_TEST);
    glDisable(GL_SCISSOR_TEST);
    glDisable(GL_BLEND);
    glDisable(GL_CULL_FACE);
    glDisable(GL_POLYGON_OFFSET_FILL);
    glDisable(GL_SAMPLE_ALPHA_TO_COVERAGE);
    glDisable(GL_SAMPLE_COVERAGE);
    glEnable(GL_DITHER);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    glPixelStorei(GL_PACK_ALIGNMENT, 4);
    glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
    glPixelStorei(GL_UNPACK_SKIP_ROWS, 0);
    glPixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
    glPixelStorei(GL_PACK_ROW_LENGTH, 0);
    glPixelStorei(GL_PACK_SKIP_ROWS, 0);
    glPixelStorei(GL_PACK_SKIP_PIXELS, 0);
    for (int i = 0; i < 16 && glGetError() != GL_NO_ERROR; ++i) {}
}

static void hwDestroyGlObjects() {
    if (s_hwContextReady && s_hwCallback.context_destroy) {
        SAFE_NATIVE_EXEC({
            s_hwCallback.context_destroy();
        }, {});
    }
    if (s_hwFbo) { glDeleteFramebuffers(1, &s_hwFbo); s_hwFbo = 0; }
    if (s_hwTex) { glDeleteTextures(1, &s_hwTex); s_hwTex = 0; }
    if (s_hwDepth) { glDeleteRenderbuffers(1, &s_hwDepth); s_hwDepth = 0; }
    s_hwFboW = 0;
    s_hwFboH = 0;
    s_hwContextReady = false;
    if (eglGetCurrentContext() != EGL_NO_CONTEXT) {
        hwResetFullGles3State();
    }
}

static void hwResetCoreState() {
    if (s_hwContextReady && eglGetCurrentContext() != EGL_NO_CONTEXT) {
        hwDestroyGlObjects();
    }
    s_hwContextLost.store(true);
    s_hwCallback = retro_hw_render_callback{};
    s_hwRenderEnabled.store(false);
    s_hwContextReady = false;
    s_hwReadbackState.store(0);
}

static bool hwCreateFbo(unsigned w, unsigned h) {
    if (s_hwFbo) glDeleteFramebuffers(1, &s_hwFbo);
    if (s_hwTex) glDeleteTextures(1, &s_hwTex);
    if (s_hwDepth) glDeleteRenderbuffers(1, &s_hwDepth);
    s_hwFbo = s_hwTex = s_hwDepth = 0;

    glGenTextures(1, &s_hwTex);
    glBindTexture(GL_TEXTURE_2D, s_hwTex);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    glBindTexture(GL_TEXTURE_2D, 0);

    glGenFramebuffers(1, &s_hwFbo);
    glBindFramebuffer(GL_FRAMEBUFFER, s_hwFbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, s_hwTex, 0);

    if (s_hwCallback.depth) {
        glGenRenderbuffers(1, &s_hwDepth);
        glBindRenderbuffer(GL_RENDERBUFFER, s_hwDepth);
        GLenum depthFormat = s_hwCallback.stencil ? GL_DEPTH24_STENCIL8 : GL_DEPTH_COMPONENT16;
        GLenum attachment = s_hwCallback.stencil ? GL_DEPTH_STENCIL_ATTACHMENT : GL_DEPTH_ATTACHMENT;
        glRenderbufferStorage(GL_RENDERBUFFER, depthFormat, w, h);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, attachment, GL_RENDERBUFFER, s_hwDepth);
        glBindRenderbuffer(GL_RENDERBUFFER, 0);
    }

    GLenum status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
    glClearColor(0, 0, 0, 1);
    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT | GL_STENCIL_BUFFER_BIT);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    if (status != GL_FRAMEBUFFER_COMPLETE) {
        LOGE("HW render: FBO incompleto (0x%x) %ux%u", status, w, h);
        return false;
    }
    s_hwFboW = w;
    s_hwFboH = h;
    LOGI("HW render: FBO %ux%u listo (depth=%d stencil=%d)", w, h, s_hwCallback.depth, s_hwCallback.stencil);
    return true;
}

// Debe llamarse en el hilo GL antes de retro_run()
static bool hwEnsureContext() {
    if (s_hwContextLost.exchange(false)) {
        // Nuevo contexto EGL: los objetos GL anteriores ya murieron con el contexto viejo.
        // NO llamar context_destroy() sobre el contexto EGL nuevo o se corrompen shaders/texturas.
        s_hwFbo = s_hwTex = s_hwDepth = 0;
        s_hwFboW = s_hwFboH = 0;
        s_hwContextReady = false;
    }
    unsigned w = s_hwMaxW, h = s_hwMaxH;
    if (!s_hwFbo || s_hwFboW != w || s_hwFboH != h) {
        if (!hwCreateFbo(w, h)) return false;
    }
    if (!s_hwContextReady) {
        hwResetFullGles3State();
        if (s_hwCallback.context_reset) s_hwCallback.context_reset();
        s_hwContextReady = true;
        LOGI("HW render: context_reset enviado al core");
    }
    return true;
}

// Deja el estado GL como lo espera GLRenderer (Kotlin) tras la ejecución del core
static void hwRestoreFrontendState() {
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glBindVertexArray(0);
    glBindBuffer(GL_ARRAY_BUFFER, 0);
    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, 0);
    glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
    glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    glDisable(GL_DEPTH_TEST);
    glDisable(GL_STENCIL_TEST);
    glDisable(GL_SCISSOR_TEST);
    glDisable(GL_BLEND);
    glDisable(GL_CULL_FACE);
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    for (GLuint i = 0; i < 8; ++i) glDisableVertexAttribArray(i);
    glActiveTexture(GL_TEXTURE0);
    glBindSampler(0, 0);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
    glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
    glPixelStorei(GL_PACK_ALIGNMENT, 4);
    glUseProgram(0);
}

// Copia el FBO a s_videoBuffer (miniaturas, save-states, detección de contenido)
static void hwReadbackToVideoBuffer() {
    if (!s_hwFbo) return;
    unsigned w = std::min(s_videoWidth, s_hwFboW);
    unsigned h = std::min(s_videoHeight, s_hwFboH);
    if (w == 0 || h == 0) return;
    glBindFramebuffer(GL_FRAMEBUFFER, s_hwFbo);
    glPixelStorei(GL_PACK_ALIGNMENT, 4);
    glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, s_videoBuffer);
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    if (s_hwCallback.bottom_left_origin) {
        // Voltear verticalmente para dejarlo en orden top-down (igual que los cores por software)
        static uint32_t row[MAX_CORE_WIDTH];
        for (unsigned y = 0; y < h / 2; ++y) {
            uint32_t *a = s_videoBuffer + y * w;
            uint32_t *b = s_videoBuffer + (h - 1 - y) * w;
            std::memcpy(row, a, w * 4);
            std::memcpy(a, b, w * 4);
            std::memcpy(b, row, w * 4);
        }
    }
    for (unsigned i = 0; i < w * h; ++i) s_videoBuffer[i] |= 0xFF000000u;
}

static std::unordered_map<std::string, std::string> s_coreDefaultVariables = {
    {"mupen64plus-astick-sensitivity", "100"},
    {"mupen64plus-astick-deadzone", "15"},
    {"mupen64plus-EnableCopyDepthToRDRAM", "Software"},
    {"mupen64plus-GLideN64IniBehaviour", "late"},
    {"mupen64plus-GLideN64IniBehavior", "late"},
    {"mupen64plus-EnableFBEmulation", "True"},
    {"mupen64plus-EnableShadersStorage", "False"},
    {"pcsx_rearmed_psxclock", "70"},
    {"pcsx_rearmed_spuirq", "enabled"},
    {"pcsx_rearmed_async_cd", "sync"},
    {"pcsx_rearmed_cdrom_read_ahead", "enabled"},
    {"pcsx_rearmed_multitap1", "disabled"},
    {"pcsx_rearmed_multitap2", "disabled"},
    {"melonds_mic_input", "Blow Noise"},
};

static bool cb_environment(unsigned cmd, void *data) {
    switch (cmd) {
        case 39: /* RETRO_ENVIRONMENT_GET_LANGUAGE */ {
            if (data) {
                // 3 = RETRO_LANGUAGE_SPANISH, 0 = ENGLISH, 1 = JAPANESE, 2 = FRENCH, 4 = GERMAN, 5 = ITALIAN, 7 = PORTUGUESE
                *(unsigned*)data = s_retroLanguageId.load(std::memory_order_relaxed);
                return true;
            }
            return false;
        }
        case RETRO_ENVIRONMENT_GET_LOG_INTERFACE: {
            auto *cb = static_cast<struct retro_log_callback*>(data);
            if (cb) {
                cb->log = cb_log;
                return true;
            }
            return false;
        }
        case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT: {
            const auto *fmt = static_cast<const enum retro_pixel_format*>(data);
            if (*fmt == RETRO_PIXEL_FORMAT_RGB565 || *fmt == RETRO_PIXEL_FORMAT_0RGB1555 || *fmt == RETRO_PIXEL_FORMAT_XRGB8888) {
                s_pixelFormat = *fmt;
                LOGI("Pixel format set to: %d", static_cast<int>(s_pixelFormat));
                return true;
            }
            return false;
        }
        case RETRO_ENVIRONMENT_SET_HW_RENDER: {
            auto *cb = static_cast<struct retro_hw_render_callback*>(data);
            if (!cb) return false;
            bool supported = cb->context_type == RETRO_HW_CONTEXT_OPENGLES2 ||
                             cb->context_type == RETRO_HW_CONTEXT_OPENGLES3 ||
                             (cb->context_type == RETRO_HW_CONTEXT_OPENGLES_VERSION && cb->version_major <= 3);
            if (!supported) {
                LOGW("HW render: contexto %d no soportado", static_cast<int>(cb->context_type));
                return false;
            }
            cb->get_current_framebuffer = cb_hw_get_current_framebuffer;
            cb->get_proc_address = cb_hw_get_proc_address;
            s_hwCallback = *cb;
            s_hwContextReady = false;
            s_hwRenderEnabled.store(true);
            LOGI("HW render habilitado: ctx=%d v%u.%u depth=%d stencil=%d bottomLeft=%d",
                 static_cast<int>(cb->context_type), cb->version_major, cb->version_minor,
                 cb->depth, cb->stencil, cb->bottom_left_origin);
            return true;
        }
        case RETRO_ENVIRONMENT_GET_PREFERRED_HW_RENDER: {
            if (data) *static_cast<unsigned*>(data) = RETRO_HW_CONTEXT_OPENGLES3;
            return true;
        }
        case RETRO_ENVIRONMENT_SET_HW_SHARED_CONTEXT:
            return true;
        case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO: {
            const auto *av = static_cast<const struct retro_system_av_info*>(data);
            if (!av) return false;
            if (av->geometry.base_width > 0 && av->geometry.base_height > 0) {
                s_videoWidth = std::min<unsigned>(av->geometry.base_width, MAX_CORE_WIDTH);
                s_videoHeight = std::min<unsigned>(av->geometry.base_height, MAX_CORE_HEIGHT);
            }
            if (av->geometry.max_width > 0 && av->geometry.max_height > 0) {
                s_hwMaxW = std::min<unsigned>(std::max(av->geometry.max_width, av->geometry.base_width), MAX_CORE_WIDTH);
                s_hwMaxH = std::min<unsigned>(std::max(av->geometry.max_height, av->geometry.base_height), MAX_CORE_HEIGHT);
            }
            if (av->timing.sample_rate > 8000.0) s_sampleRate = av->timing.sample_rate;
            return true;
        }
        case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
        case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
        case RETRO_ENVIRONMENT_GET_CORE_ASSETS_DIRECTORY: {
            *(const char**)data = s_systemDir.c_str();
            return true;
        }
        case RETRO_ENVIRONMENT_GET_CAN_DUPE: {
            *(bool*)data = true;
            return true;
        }
        case RETRO_ENVIRONMENT_SET_GEOMETRY: {
            const auto *geom = static_cast<const struct retro_game_geometry*>(data);
            if (geom && geom->base_width > 0 && geom->base_height > 0) {
                s_videoWidth = (geom->base_width > MAX_CORE_WIDTH) ? MAX_CORE_WIDTH : geom->base_width;
                s_videoHeight = (geom->base_height > MAX_CORE_HEIGHT) ? MAX_CORE_HEIGHT : geom->base_height;
            }
            return true;
        }
        case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE: {
            if (data) *(bool*)data = s_variableUpdated.exchange(false);
            return true;
        }
        case RETRO_ENVIRONMENT_GET_VARIABLE: {
            auto *var = static_cast<struct retro_variable*>(data);
            if (!var || !var->key) return false;
            if (strcmp(var->key, "gambatte_gb_colorization") == 0) {
                var->value = "internal";
                return true;
            }
            if (strcmp(var->key, "gambatte_rumble_level") == 0) {
                var->value = s_gbRumbleEnabled.load(std::memory_order_relaxed) ? "10" : "0";
                return true;
            }
            if (strcmp(var->key, "gambatte_gb_internal_palette") == 0 || strcmp(var->key, "gambatte_gb_palette") == 0) {
                int idx = s_currentGBPaletteIndex.load(std::memory_order_relaxed);
                if (idx < 0 || idx >= NUM_GB_PALETTES) idx = 0;
                var->value = s_gbPalettes[idx];
                return true;
            }
            if (strcmp(var->key, "mgba_solar_sensor_level") == 0) {
                var->value = "sensor";
                return true;
            }
            if (strcmp(var->key, "mgba_gb_colors") == 0) {
                int idx = s_currentGBPaletteIndex.load(std::memory_order_relaxed);
                if (idx < 0 || idx >= NUM_GB_PALETTES) idx = 0;
                var->value = s_mgbaGbPalettes[idx];
                return true;
            }
            if (strcmp(var->key, "mgba_gb_colors_preset") == 0) {
                var->value = "3";
                return true;
            }
            if (strcmp(var->key, "mgba_sgb_borders") == 0) {
                var->value = "OFF";
                return true;
            }
            if (strcmp(var->key, "fceumm_zapper_mode") == 0) {
                var->value = "touchscreen";
                return true;
            }
            if (strcmp(var->key, "fceumm_zapper_tolerance") == 0) {
                var->value = "12";
                return true;
            }
            if (strcmp(var->key, "gambatte_gb_link_mode") == 0) {
                if (s_isLinkActive.load(std::memory_order_relaxed) && (s_loadedSystem == "gb" || s_loadedSystem == "gbc")) {
                    var->value = "Network Server";
                } else {
                    int role = s_gbWirelessRole.load(std::memory_order_relaxed);
                    if (role == 1) var->value = "Network Server";
                    else if (role == 2) var->value = "Network Client";
                    else var->value = "Not Connected";
                }
                return true;
            }
            if (strcmp(var->key, "gambatte_gb_link_network_port") == 0) {
                var->value = "56400";
                return true;
            }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip") == 0) {
                var->value = (s_gbWirelessRole.load(std::memory_order_relaxed) == 2)
                             ? s_gbWirelessServerIp.c_str() : "127.0.0.1";
                return true;
            }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_1") == 0)  { var->value = s_gbWirelessServerIpDigits[0].c_str(); return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_2") == 0)  { var->value = s_gbWirelessServerIpDigits[1].c_str(); return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_3") == 0)  { var->value = s_gbWirelessServerIpDigits[2].c_str(); return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_4") == 0)  { var->value = s_gbWirelessServerIpDigits[3].c_str(); return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_5") == 0)  { var->value = s_gbWirelessServerIpDigits[4].c_str(); return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_6") == 0)  { var->value = s_gbWirelessServerIpDigits[5].c_str(); return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_7") == 0)  { var->value = s_gbWirelessServerIpDigits[6].c_str(); return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_8") == 0)  { var->value = s_gbWirelessServerIpDigits[7].c_str(); return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_9") == 0)  { var->value = s_gbWirelessServerIpDigits[8].c_str(); return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_10") == 0) { var->value = s_gbWirelessServerIpDigits[9].c_str(); return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_11") == 0) { var->value = s_gbWirelessServerIpDigits[10].c_str(); return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_12") == 0) { var->value = s_gbWirelessServerIpDigits[11].c_str(); return true; }
            if (strcmp(var->key, "pcsx_rearmed_bios") == 0) {
                bool hasRealBios = false;
                const char* biosNames[] = {"scph5501.bin", "scph1001.bin", "scph7001.bin", "SCPH5501.BIN", "SCPH1001.BIN"};
                for (const char* bname : biosNames) {
                    std::string bp = s_systemDir + "/" + bname;
                    FILE* bf = fopen(bp.c_str(), "rb");
                    if (bf) { fclose(bf); hasRealBios = true; break; }
                }
                var->value = hasRealBios ? "auto" : "HLE";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_show_bios_bootlogo") == 0) {
                var->value = "disabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_region") == 0) {
                var->value = "Auto";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_dithering") == 0) {
                var->value = "enabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_pad1type") == 0) {
                var->value = "dualshock";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_drc") == 0) {
                var->value = "enabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_neon_interlace_enable_v2") == 0) {
                var->value = "disabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_neon_enhancement_enable") == 0) {
                var->value = (s_psxResolutionFactor.load(std::memory_order_relaxed) >= 2) ? "enabled" : "disabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_neon_enhancement_tex_adj_v2") == 0) {
                var->value = (s_psxResolutionFactor.load(std::memory_order_relaxed) >= 3) ? "enabled" : "disabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_scale_hires") == 0) {
                var->value = (s_psxResolutionFactor.load(std::memory_order_relaxed) >= 3) ? "enabled" : "disabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_frameskip") == 0) {
                var->value = "0";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_psxclock") == 0) {
                var->value = "70";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_spuirq") == 0) {
                var->value = "enabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_async_cd") == 0) {
                var->value = "sync";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_cdrom_read_ahead") == 0) {
                var->value = "enabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_multitap1") == 0) {
                var->value = "disabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_multitap2") == 0) {
                var->value = "disabled";
                return true;
            }
            if (strncmp(var->key, "mupen64plus-", 12) == 0) {
                if (strcmp(var->key, "mupen64plus-astick-deadzone") == 0) {
                    var->value = "15";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-astick-sensitivity") == 0) {
                    var->value = "100";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-Independent-C-button-Controls") == 0) {
                    var->value = "False";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-r-cbutton") == 0) {
                    var->value = "C1";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-l-cbutton") == 0) {
                    var->value = "C2";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-d-cbutton") == 0) {
                    var->value = "C3";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-u-cbutton") == 0) {
                    var->value = "C4";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-pak1") == 0) {
                    var->value = currentN64Pak1Value();
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-ForceDisableExtraMem") == 0) {
                    // Always keep the 4 MB Expansion Pak (8 MB RDRAM total) enabled by default
                    var->value = "False";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-pak2") == 0 ||
                    strcmp(var->key, "mupen64plus-pak3") == 0 ||
                    strcmp(var->key, "mupen64plus-pak4") == 0) {
                    var->value = "none";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-CountPerOp") == 0) {
                    var->value = isDonkeyKong64() ? "2" : "0";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-43screensize") == 0) {
                    int f = s_n64ResolutionFactor.load(std::memory_order_relaxed);
                    var->value = (f >= 3) ? "960x720" : (f == 2) ? "640x480" : "320x240";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-EnableNativeResFactor") == 0) {
                    var->value = "0";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-FrameDuping") == 0) {
                    var->value = "True";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-cpucore") == 0) {
                    var->value = "dynamic_recompiler";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-EnableTextureCache") == 0) {
                    var->value = "False";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-EnableShadersStorage") == 0) {
                    var->value = "False";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-MaxTxCacheSize") == 0) {
                    var->value = "8000";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-EnableCopyDepthToRDRAM") == 0) {
                    var->value = isDonkeyKong64() ? "Off" : "Software";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-GLideN64IniBehaviour") == 0 ||
                    strcmp(var->key, "mupen64plus-GLideN64IniBehavior") == 0 ||
                    strcmp(var->key, "mupen64plus-ini-behavior") == 0) {
                    var->value = isDonkeyKong64() ? "disabled" : "late";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-EnableFBEmulation") == 0) {
                    var->value = "True";
                    return true;
                }
            }
            if (strncmp(var->key, "ppsspp_", 7) == 0) {
                if (strcmp(var->key, "ppsspp_internal_resolution") == 0) {
                    int f = s_pspResolutionFactor.load(std::memory_order_relaxed);
                    var->value = (f >= 3) ? "1440x816" : (f == 2) ? "960x544" : "480x272";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_language") == 0) {
                    var->value = s_pspLanguage.c_str();
                    return true;
                }
                if (strcmp(var->key, "ppsspp_cpu_core") == 0) {
                    var->value = "jit";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_backend") == 0) {
                    var->value = "opengl";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_fast_memory") == 0 ||
                    strcmp(var->key, "ppsspp_ignore_bad_memory_access") == 0 ||
                    strcmp(var->key, "ppsspp_frame_duplication") == 0) {
                    var->value = "enabled";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_io_timing_method") == 0) {
                    var->value = "Host (bugs, less lag)";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_lower_resolution_for_effects") == 0) {
                    var->value = "Aggressive";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_inflight_frames") == 0) {
                    var->value = "Up to 2";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_force_lag_sync") == 0 ||
                    strcmp(var->key, "ppsspp_skip_buffer_effects") == 0 ||
                    strcmp(var->key, "ppsspp_texture_deposterize") == 0 ||
                    strcmp(var->key, "ppsspp_depth_raster") == 0 ||
                    strcmp(var->key, "ppsspp_cache_iso") == 0 ||
                    strcmp(var->key, "ppsspp_detect_vsync_swap_interval") == 0 ||
                    strcmp(var->key, "ppsspp_software_rendering") == 0) {
                    var->value = "disabled";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_skip_gpu_readbacks") == 0) {
                    var->value = "Skip";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_locked_cpu_speed") == 0) {
                    var->value = "off";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_auto_frameskip") == 0) {
                    var->value = s_pspAutoFrameskip.load(std::memory_order_relaxed) ? "enabled" : "disabled";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_frameskip") == 0) {
                    var->value = s_pspAutoFrameskip.load(std::memory_order_relaxed) ? "1" : "0";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_frameskiptype") == 0) {
                    var->value = "Number of frames";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_texture_scaling_level") == 0) {
                    var->value = "1";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_texture_anisotropic_filtering") == 0) {
                    var->value = "off";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_mulitsample_level") == 0) {
                    var->value = "0";
                    return true;
                }
            }
            if (strncmp(var->key, "melonds_", 8) == 0) {
                if (strcmp(var->key, "melonds_boot_directly") == 0) {
                    var->value = "enabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_screen_layout") == 0) {
                    var->value = "Top/Bottom";
                    return true;
                }
                if (strcmp(var->key, "melonds_screen_gap") == 0) {
                    var->value = "0";
                    return true;
                }
                if (strcmp(var->key, "melonds_jit_enable") == 0) {
                    var->value = s_isLinkActive.load(std::memory_order_relaxed) ? "disabled" : "enabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_jit_block_size") == 0) {
                    var->value = "32";
                    return true;
                }
                if (strcmp(var->key, "melonds_jit_branch_optimisations") == 0) {
                    var->value = "enabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_jit_literal_optimisations") == 0) {
                    var->value = "enabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_jit_fast_memory") == 0) {
                    var->value = "disabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_threaded_renderer") == 0) {
                    var->value = s_isLinkActive.load(std::memory_order_relaxed) ? "disabled" : "enabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_touch_mode") == 0) {
                    var->value = "Touch";
                    return true;
                }
                if (strcmp(var->key, "melonds_console_mode") == 0) {
                    var->value = "DS";
                    return true;
                }
                if (strcmp(var->key, "melonds_audio_interpolation") == 0) {
                    var->value = "Linear";
                    return true;
                }
                if (strcmp(var->key, "melonds_audio_bitrate") == 0) {
                    var->value = "16-bit";
                    return true;
                }
                if (strcmp(var->key, "melonds_use_fw_settings") == 0) {
                    var->value = "disabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_swapscreen_mode") == 0) {
                    var->value = "disabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_language") == 0) {
                    var->value = s_ndsLanguage.c_str();
                    return true;
                }
                if (strcmp(var->key, "melonds_randomize_mac_address") == 0) {
                    var->value = "disabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_mic_input") == 0) {
                    var->value = "Blow Noise";
                    return true;
                }
            }
            if (s_isLinkActive.load(std::memory_order_relaxed)) {
                if (strcmp(var->key, "splitscreen_players") == 0 || strcmp(var->key, "mgba_splitscreen_players") == 0) {
                    var->value = "2";
                    return true;
                }
                if (strcmp(var->key, "splitscreen_layout") == 0 || strcmp(var->key, "mgba_splitscreen_layout") == 0) {
                    var->value = "1x2";
                    return true;
                }
                if (strcmp(var->key, "splitscreen_audio") == 0 || strcmp(var->key, "mgba_splitscreen_audio") == 0) {
                    var->value = (s_activeScreen.load(std::memory_order_relaxed) == 1) ? "player 2" : "player 1";
                    return true;
                }
                if (strcmp(var->key, "splitscreen_fs_assist") == 0 || strcmp(var->key, "mgba_splitscreen_fs_assist") == 0) {
                    var->value = "on";
                    return true;
                }
                if (strcmp(var->key, "splitscreen_focus_player") == 0 || strcmp(var->key, "mgba_splitscreen_focus_player") == 0) {
                    var->value = (s_activeScreen.load(std::memory_order_relaxed) == 1) ? "2" : "1";
                    return true;
                }
                if (strcmp(var->key, "splitscreen_overlays") == 0 || strcmp(var->key, "mgba_splitscreen_overlays") == 0) {
                    var->value = "off";
                    return true;
                }
            }
            auto it = s_coreDefaultVariables.find(var->key);
            if (it != s_coreDefaultVariables.end()) {
                var->value = it->second.c_str();
                return true;
            }
            return false;
        }
        case RETRO_ENVIRONMENT_GET_RUMBLE_INTERFACE: {
            auto *rumble = static_cast<struct retro_rumble_interface*>(data);
            if (rumble) {
                rumble->set_rumble_state = cb_set_rumble_state;
                return true;
            }
            return false;
        }
        case 25 /* RETRO_ENVIRONMENT_GET_SENSOR_INTERFACE */:
        case (25 | RETRO_ENVIRONMENT_EXPERIMENTAL): {
            auto *sensor = static_cast<struct retro_sensor_interface*>(data);
            if (sensor) {
                sensor->set_sensor_state = cb_set_sensor_state;
                sensor->get_sensor_input = cb_get_sensor_input;
                return true;
            }
            return false;
        }
        case 2 /* RETRO_ENVIRONMENT_GET_OVERSCAN */: {
            if (data) *(bool*)data = true;
            return true;
        }
        case 11 /* RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS */:
            return true;
        case RETRO_ENVIRONMENT_GET_USERNAME: {
            if (data) {
                *(const char**)data = "SF-EMU";
                return true;
            }
            return false;
        }
        case RETRO_ENVIRONMENT_SET_VARIABLES: {
            const auto *vars = static_cast<const struct retro_variable*>(data);
            if (vars) {
                for (size_t i = 0; vars[i].key != nullptr && vars[i].value != nullptr; ++i) {
                    const char *semi = strchr(vars[i].value, ';');
                    if (semi) {
                        const char *p = semi + 1;
                        while (*p == ' ' || *p == '\t') ++p;
                        const char *pipe = strchr(p, '|');
                        std::string defVal = pipe ? std::string(p, pipe - p) : std::string(p);
                        s_coreDefaultVariables[vars[i].key] = defVal;
                    }
                }
            }
            return true;
        }
        case 52 /* RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION */: {
            if (data) *(unsigned*)data = 0;
            return false; // Fuerza al core a registrar sus defaults vía RETRO_ENVIRONMENT_SET_VARIABLES
        }
        case 35 /* RETRO_ENVIRONMENT_SET_CONTROLLER_INFO */:
        case 53 /* RETRO_ENVIRONMENT_SET_CORE_OPTIONS */:
        case 54 /* RETRO_ENVIRONMENT_SET_CORE_OPTIONS_INTL */:
        case 67 /* RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2 */:
        case 68 /* RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2_INTL */:
            return true;
        case RETRO_ENVIRONMENT_SET_MEMORY_MAPS:
        case 36 /* Fallback for experimental RETRO_ENVIRONMENT_SET_MEMORY_MAPS */: {
            const auto *mmap = static_cast<const struct retro_memory_map*>(data);
            if (mmap) {
                saveCoreMemoryDescriptors(mmap);
                return true;
            }
            return false;
        }
        case RETRO_ENVIRONMENT_SET_SUPPORT_ACHIEVEMENTS:
        case 42 /* Fallback for experimental RETRO_ENVIRONMENT_SET_SUPPORT_ACHIEVEMENTS */: {
            return true;
        }
        case RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE: {
            const auto* cb = static_cast<const struct retro_disk_control_ext_callback*>(data);
            if (cb) {
                s_diskControlExt = *cb;
                s_hasDiskControlExt = true;
                LOGI("Libretro Disk Control EXT interface registered");
            } else {
                s_diskControlExt = {};
                s_hasDiskControlExt = false;
            }
            return true;
        }
        case RETRO_ENVIRONMENT_SET_DISK_CONTROL_INTERFACE: {
            const auto* cb = static_cast<const struct retro_disk_control_callback*>(data);
            if (cb) {
                s_diskControl = *cb;
                s_hasDiskControl = true;
                LOGI("Libretro Disk Control interface registered");
            } else {
                s_diskControl = {};
                s_hasDiskControl = false;
            }
            return true;
        }
        default:
            return false;
    }
}

static inline void swizzle_xrgb_to_rgba_fast(const uint8_t* src, size_t pitch, uint32_t* dst, unsigned width, unsigned height) {
    if (pitch == width * sizeof(uint32_t)) {
        size_t total = (size_t)width * height;
        size_t i = 0;
#if defined(__aarch64__)
        const uint8_t* s = src;
        uint8_t* d = reinterpret_cast<uint8_t*>(dst);
        // Mascara vqtbl1q_u8: reordena [B, G, R, X] en [R, G, B, 0]
        static const uint8_t tbl[16] = {
            2, 1, 0, 0x80,
            6, 5, 4, 0x80,
            10, 9, 8, 0x80,
            14, 13, 12, 0x80
        };
        uint8x16_t mask = vld1q_u8(tbl);
        uint32x4_t alpha = vdupq_n_u32(0xFF000000u);

        for (; i + 16 <= total; i += 16) {
            uint8x16_t v0 = vld1q_u8(s);
            uint8x16_t v1 = vld1q_u8(s + 16);
            uint8x16_t v2 = vld1q_u8(s + 32);
            uint8x16_t v3 = vld1q_u8(s + 48);

            v0 = vqtbl1q_u8(v0, mask);
            v1 = vqtbl1q_u8(v1, mask);
            v2 = vqtbl1q_u8(v2, mask);
            v3 = vqtbl1q_u8(v3, mask);

            uint32x4_t o0 = vorrq_u32(vreinterpretq_u32_u8(v0), alpha);
            uint32x4_t o1 = vorrq_u32(vreinterpretq_u32_u8(v1), alpha);
            uint32x4_t o2 = vorrq_u32(vreinterpretq_u32_u8(v2), alpha);
            uint32x4_t o3 = vorrq_u32(vreinterpretq_u32_u8(v3), alpha);

            vst1q_u32(reinterpret_cast<uint32_t*>(d), o0);
            vst1q_u32(reinterpret_cast<uint32_t*>(d + 16), o1);
            vst1q_u32(reinterpret_cast<uint32_t*>(d + 32), o2);
            vst1q_u32(reinterpret_cast<uint32_t*>(d + 48), o3);

            s += 64;
            d += 64;
        }
#endif
        const uint32_t* src32 = reinterpret_cast<const uint32_t*>(src);
        for (; i < total; ++i) {
            uint32_t p = src32[i];
            dst[i] = 0xFF000000u | ((p & 0xFFu) << 16) | (p & 0xFF00u) | ((p >> 16) & 0xFFu);
        }
    } else {
        for (unsigned y = 0; y < height; ++y) {
            const uint8_t* s = src + y * pitch;
            uint32_t* dstRow = dst + (y * width);
            unsigned x = 0;
#if defined(__aarch64__)
            static const uint8_t tbl[16] = {
                2, 1, 0, 0x80,
                6, 5, 4, 0x80,
                10, 9, 8, 0x80,
                14, 13, 12, 0x80
            };
            uint8x16_t mask = vld1q_u8(tbl);
            uint32x4_t alpha = vdupq_n_u32(0xFF000000u);
            uint8_t* d = reinterpret_cast<uint8_t*>(dstRow);

            for (; x + 16 <= width; x += 16) {
                uint8x16_t v0 = vqtbl1q_u8(vld1q_u8(s), mask);
                uint8x16_t v1 = vqtbl1q_u8(vld1q_u8(s + 16), mask);
                uint8x16_t v2 = vqtbl1q_u8(vld1q_u8(s + 32), mask);
                uint8x16_t v3 = vqtbl1q_u8(vld1q_u8(s + 48), mask);

                vst1q_u32(reinterpret_cast<uint32_t*>(d),      vorrq_u32(vreinterpretq_u32_u8(v0), alpha));
                vst1q_u32(reinterpret_cast<uint32_t*>(d + 16), vorrq_u32(vreinterpretq_u32_u8(v1), alpha));
                vst1q_u32(reinterpret_cast<uint32_t*>(d + 32), vorrq_u32(vreinterpretq_u32_u8(v2), alpha));
                vst1q_u32(reinterpret_cast<uint32_t*>(d + 48), vorrq_u32(vreinterpretq_u32_u8(v3), alpha));

                s += 64;
                d += 64;
            }
#endif
            const auto* row = reinterpret_cast<const uint32_t*>(src + y * pitch);
            for (; x < width; ++x) {
                uint32_t p = row[x];
                dstRow[x] = 0xFF000000u | ((p & 0xFFu) << 16) | (p & 0xFF00u) | ((p >> 16) & 0xFFu);
            }
        }
    }
}

static inline void convert_rgb565_to_rgba_fast(const uint8_t* src, size_t pitch, uint32_t* dst, unsigned width, unsigned height) {
#if defined(__aarch64__)
    const uint16x8_t mask6 = vdupq_n_u16(0x3Fu);
    const uint16x8_t mask5 = vdupq_n_u16(0x1Fu);
    const uint8x8_t alpha = vdup_n_u8(0xFFu);
#endif
    for (unsigned y = 0; y < height; ++y) {
        const auto* row = reinterpret_cast<const uint16_t*>(src + y * pitch);
        uint32_t* dstRow = dst + (y * width);
        unsigned x = 0;
#if defined(__aarch64__)
        for (; x + 8 <= width; x += 8) {
            uint16x8_t p = vld1q_u16(row + x);
            uint8x8_t r5 = vmovn_u16(vshrq_n_u16(p, 11));
            uint8x8_t g6 = vmovn_u16(vandq_u16(vshrq_n_u16(p, 5), mask6));
            uint8x8_t b5 = vmovn_u16(vandq_u16(p, mask5));

            uint8x8x4_t rgba;
            rgba.val[0] = vorr_u8(vshl_n_u8(r5, 3), vshr_n_u8(r5, 2));
            rgba.val[1] = vorr_u8(vshl_n_u8(g6, 2), vshr_n_u8(g6, 4));
            rgba.val[2] = vorr_u8(vshl_n_u8(b5, 3), vshr_n_u8(b5, 2));
            rgba.val[3] = alpha;
            vst4_u8(reinterpret_cast<uint8_t*>(dstRow + x), rgba);
        }
#endif
        for (; x < width; ++x) {
            uint16_t p = row[x];
            uint8_t r = (p >> 11) & 0x1F; r = (r << 3) | (r >> 2);
            uint8_t g = (p >> 5)  & 0x3F; g = (g << 2) | (g >> 4);
            uint8_t b =  p        & 0x1F; b = (b << 3) | (b >> 2);
            dstRow[x] = 0xFF000000u | (b << 16) | (g << 8) | r;
        }
    }
}

static void cb_video_refresh(const void *data, unsigned width, unsigned height, size_t pitch) {
    if (data == RETRO_HW_FRAME_BUFFER_VALID) {
        // El core ya dibujó en nuestro FBO; registramos la región válida y crecemos el FBO si subió la resolución (ej. PSP 1x->3x)
        if (width > 0 && height > 0) {
            unsigned clampedW = std::min<unsigned>(width, MAX_CORE_WIDTH);
            unsigned clampedH = std::min<unsigned>(height, MAX_CORE_HEIGHT);
            if (clampedW > s_hwMaxW) s_hwMaxW = clampedW;
            if (clampedH > s_hwMaxH) s_hwMaxH = clampedH;
            s_videoWidth = std::min<unsigned>(clampedW, s_hwFboW ? s_hwFboW : clampedW);
            s_videoHeight = std::min<unsigned>(clampedH, s_hwFboH ? s_hwFboH : clampedH);
        }
        return;
    }
    if (!data || width == 0 || height == 0) return;

    int tf = s_lightgunTriggerFrames.load(std::memory_order_relaxed);
    if (tf > 0) {
        s_lightgunTriggerFrames.store(tf - 1, std::memory_order_relaxed);
    }

    if (s_skipVideoFrame.load(std::memory_order_relaxed)) {
        return;
    }

    // Descartar fotogramas del menú inicial de selección de 4 jugadores de mgba_splitscreen
    if (s_loadedSystem == "gba" && s_isLinkActive.load(std::memory_order_relaxed)) {
        if (s_spMenuActive && s_spMenuActive()) {
            return;
        }
    }

    const auto *srcBytes = static_cast<const uint8_t*>(data);

    // GBA Splitscreen: 2 Players (1x2 240x320 or 2x1 480x160) or 4 Players (2x2 480x320)
    if (s_loadedSystem == "gba" && s_isLinkActive.load(std::memory_order_relaxed)) {
        if (width == 480 && height == 320) {
            // GBA 4-Player Splitscreen (Quad 2x2)
            // Extraer limpiamente los 4 jugadores
            if (s_pixelFormat == RETRO_PIXEL_FORMAT_RGB565) {
                for (unsigned y = 0; y < 160; ++y) {
                    const auto *rowTop = reinterpret_cast<const uint16_t*>(srcBytes + y * pitch);
                    const auto *rowBot = reinterpret_cast<const uint16_t*>(srcBytes + (y + 160) * pitch);
                    for (unsigned x = 0; x < 240; ++x) {
                        uint16_t p0 = rowTop[x];
                        uint8_t r0 = (p0 >> 11) & 0x1F; r0 = (r0 << 3) | (r0 >> 2);
                        uint8_t g0 = (p0 >> 5)  & 0x3F; g0 = (g0 << 2) | (g0 >> 4);
                        uint8_t b0 =  p0        & 0x1F; b0 = (b0 << 3) | (b0 >> 2);
                        s_gbaPlayerFrames[0][y * 240 + x] = 0xFF000000 | (b0 << 16) | (g0 << 8) | r0;

                        uint16_t p1 = rowTop[x + 240];
                        uint8_t r1 = (p1 >> 11) & 0x1F; r1 = (r1 << 3) | (r1 >> 2);
                        uint8_t g1 = (p1 >> 5)  & 0x3F; g1 = (g1 << 2) | (g1 >> 4);
                        uint8_t b1 =  p1        & 0x1F; b1 = (b1 << 3) | (b1 >> 2);
                        s_gbaPlayerFrames[1][y * 240 + x] = 0xFF000000 | (b1 << 16) | (g1 << 8) | r1;

                        uint16_t p2 = rowBot[x];
                        uint8_t r2 = (p2 >> 11) & 0x1F; r2 = (r2 << 3) | (r2 >> 2);
                        uint8_t g2 = (p2 >> 5)  & 0x3F; g2 = (g2 << 2) | (g2 >> 4);
                        uint8_t b2 =  p2        & 0x1F; b2 = (b2 << 3) | (b2 >> 2);
                        s_gbaPlayerFrames[2][y * 240 + x] = 0xFF000000 | (b2 << 16) | (g2 << 8) | r2;

                        uint16_t p3 = rowBot[x + 240];
                        uint8_t r3 = (p3 >> 11) & 0x1F; r3 = (r3 << 3) | (r3 >> 2);
                        uint8_t g3 = (p3 >> 5)  & 0x3F; g3 = (g3 << 2) | (g3 >> 4);
                        uint8_t b3 =  p3        & 0x1F; b3 = (b3 << 3) | (b3 >> 2);
                        s_gbaPlayerFrames[3][y * 240 + x] = 0xFF000000 | (b3 << 16) | (g3 << 8) | r3;
                    }
                }
            } else if (s_pixelFormat == RETRO_PIXEL_FORMAT_0RGB1555) {
                for (unsigned y = 0; y < 160; ++y) {
                    const auto *rowTop = reinterpret_cast<const uint16_t*>(srcBytes + y * pitch);
                    const auto *rowBot = reinterpret_cast<const uint16_t*>(srcBytes + (y + 160) * pitch);
                    for (unsigned x = 0; x < 240; ++x) {
                        uint16_t p0 = rowTop[x];
                        uint8_t r0 = (p0 >> 10) & 0x1F; r0 = (r0 << 3) | (r0 >> 2);
                        uint8_t g0 = (p0 >> 5)  & 0x1F; g0 = (g0 << 3) | (g0 >> 2);
                        uint8_t b0 =  p0        & 0x1F; b0 = (b0 << 3) | (b0 >> 2);
                        s_gbaPlayerFrames[0][y * 240 + x] = 0xFF000000 | (b0 << 16) | (g0 << 8) | r0;

                        uint16_t p1 = rowTop[x + 240];
                        uint8_t r1 = (p1 >> 10) & 0x1F; r1 = (r1 << 3) | (r1 >> 2);
                        uint8_t g1 = (p1 >> 5)  & 0x1F; g1 = (g1 << 3) | (g1 >> 2);
                        uint8_t b1 =  p1        & 0x1F; b1 = (b1 << 3) | (b1 >> 2);
                        s_gbaPlayerFrames[1][y * 240 + x] = 0xFF000000 | (b1 << 16) | (g1 << 8) | r1;

                        uint16_t p2 = rowBot[x];
                        uint8_t r2 = (p2 >> 10) & 0x1F; r2 = (r2 << 3) | (r2 >> 2);
                        uint8_t g2 = (p2 >> 5)  & 0x1F; g2 = (g2 << 3) | (g2 >> 2);
                        uint8_t b2 =  p2        & 0x1F; b2 = (b2 << 3) | (b2 >> 2);
                        s_gbaPlayerFrames[2][y * 240 + x] = 0xFF000000 | (b2 << 16) | (g2 << 8) | r2;

                        uint16_t p3 = rowBot[x + 240];
                        uint8_t r3 = (p3 >> 10) & 0x1F; r3 = (r3 << 3) | (r3 >> 2);
                        uint8_t g3 = (p3 >> 5)  & 0x1F; g3 = (g3 << 3) | (g3 >> 2);
                        uint8_t b3 =  p3        & 0x1F; b3 = (b3 << 3) | (b3 >> 2);
                        s_gbaPlayerFrames[3][y * 240 + x] = 0xFF000000 | (b3 << 16) | (g3 << 8) | r3;
                    }
                }
            } else { // XRGB8888
                for (unsigned y = 0; y < 160; ++y) {
                    const auto *rowTop = reinterpret_cast<const uint32_t*>(srcBytes + y * pitch);
                    const auto *rowBot = reinterpret_cast<const uint32_t*>(srcBytes + (y + 160) * pitch);
                    for (unsigned x = 0; x < 240; ++x) {
                        s_gbaPlayerFrames[0][y * 240 + x] = 0xFF000000 | (rowTop[x] & 0x00FFFFFF);
                        s_gbaPlayerFrames[1][y * 240 + x] = 0xFF000000 | (rowTop[x + 240] & 0x00FFFFFF);
                        s_gbaPlayerFrames[2][y * 240 + x] = 0xFF000000 | (rowBot[x] & 0x00FFFFFF);
                        s_gbaPlayerFrames[3][y * 240 + x] = 0xFF000000 | (rowBot[x + 240] & 0x00FFFFFF);
                    }
                }
            }

            if (s_isLandscape.load(std::memory_order_relaxed)) {
                // Modo Horizontal: el área para una sola partida se divide en 4 (2x2 Quad)
                s_videoWidth = 480;
                s_videoHeight = 320;
                s_videoWidthP2 = 0;
                s_videoHeightP2 = 0;
                for (unsigned y = 0; y < 160; ++y) {
                    uint32_t *dstTop = s_videoBuffer + (y * 480);
                    uint32_t *dstBot = s_videoBuffer + ((y + 160) * 480);
                    std::memcpy(dstTop + 0,   &s_gbaPlayerFrames[0][y * 240], 240 * sizeof(uint32_t));
                    std::memcpy(dstTop + 240, &s_gbaPlayerFrames[1][y * 240], 240 * sizeof(uint32_t));
                    std::memcpy(dstBot + 0,   &s_gbaPlayerFrames[2][y * 240], 240 * sizeof(uint32_t));
                    std::memcpy(dstBot + 240, &s_gbaPlayerFrames[3][y * 240], 240 * sizeof(uint32_t));
                }
                return;
            }

            int focused = s_linkFocusedPlayer.load(std::memory_order_relaxed);
            if (focused < 0 || focused > 3) focused = 0;

            // Modo Vertical: 1 Pantalla Principal (Arriba) + 3 Mini-Pantallas (Abajo)
            s_videoWidth = 240;
            s_videoHeight = 160;
            std::memcpy(s_videoBuffer, s_gbaPlayerFrames[focused], 240 * 160 * sizeof(uint32_t));

            // Pantallas Secundarias (Abajo): Los otros 3 jugadores en fila horizontal (720x160)
            s_videoWidthP2 = 720;
            s_videoHeightP2 = 160;
            int miniIdx[3];
            int m = 0;
            for (int i = 0; i < 4; ++i) {
                if (i != focused) miniIdx[m++] = i;
            }
            for (unsigned y = 0; y < 160; ++y) {
                uint32_t *dstRow = s_videoBufferP2 + (y * 720);
                std::memcpy(dstRow + 0,   &s_gbaPlayerFrames[miniIdx[0]][y * 240], 240 * sizeof(uint32_t));
                std::memcpy(dstRow + 240, &s_gbaPlayerFrames[miniIdx[1]][y * 240], 240 * sizeof(uint32_t));
                std::memcpy(dstRow + 480, &s_gbaPlayerFrames[miniIdx[2]][y * 240], 240 * sizeof(uint32_t));
            }
            return;
        } else if (width == 240 && height == 320) {
            // GBA 2P Stacked
            if (s_pixelFormat == RETRO_PIXEL_FORMAT_RGB565) {
                for (unsigned y = 0; y < 160; ++y) {
                    const auto *rowP1 = reinterpret_cast<const uint16_t*>(srcBytes + y * pitch);
                    const auto *rowP2 = reinterpret_cast<const uint16_t*>(srcBytes + (y + 160) * pitch);
                    for (unsigned x = 0; x < 240; ++x) {
                        uint16_t p1 = rowP1[x];
                        uint8_t r1 = (p1 >> 11) & 0x1F; r1 = (r1 << 3) | (r1 >> 2);
                        uint8_t g1 = (p1 >> 5)  & 0x3F; g1 = (g1 << 2) | (g1 >> 4);
                        uint8_t b1 =  p1        & 0x1F; b1 = (b1 << 3) | (b1 >> 2);
                        s_gbaPlayerFrames[0][y * 240 + x] = 0xFF000000 | (b1 << 16) | (g1 << 8) | r1;

                        uint16_t p2 = rowP2[x];
                        uint8_t r2 = (p2 >> 11) & 0x1F; r2 = (r2 << 3) | (r2 >> 2);
                        uint8_t g2 = (p2 >> 5)  & 0x3F; g2 = (g2 << 2) | (g2 >> 4);
                        uint8_t b2 =  p2        & 0x1F; b2 = (b2 << 3) | (b2 >> 2);
                        s_gbaPlayerFrames[1][y * 240 + x] = 0xFF000000 | (b2 << 16) | (g2 << 8) | r2;
                    }
                }
            } else if (s_pixelFormat == RETRO_PIXEL_FORMAT_0RGB1555) {
                for (unsigned y = 0; y < 160; ++y) {
                    const auto *rowP1 = reinterpret_cast<const uint16_t*>(srcBytes + y * pitch);
                    const auto *rowP2 = reinterpret_cast<const uint16_t*>(srcBytes + (y + 160) * pitch);
                    for (unsigned x = 0; x < 240; ++x) {
                        uint16_t p1 = rowP1[x];
                        uint8_t r1 = (p1 >> 10) & 0x1F; r1 = (r1 << 3) | (r1 >> 2);
                        uint8_t g1 = (p1 >> 5)  & 0x1F; g1 = (g1 << 3) | (g1 >> 2);
                        uint8_t b1 =  p1        & 0x1F; b1 = (b1 << 3) | (b1 >> 2);
                        s_gbaPlayerFrames[0][y * 240 + x] = 0xFF000000 | (b1 << 16) | (g1 << 8) | r1;

                        uint16_t p2 = rowP2[x];
                        uint8_t r2 = (p2 >> 10) & 0x1F; r2 = (r2 << 3) | (r2 >> 2);
                        uint8_t g2 = (p2 >> 5)  & 0x1F; g2 = (g2 << 3) | (g2 >> 2);
                        uint8_t b2 =  p2        & 0x1F; b2 = (b2 << 3) | (b2 >> 2);
                        s_gbaPlayerFrames[1][y * 240 + x] = 0xFF000000 | (b2 << 16) | (g2 << 8) | r2;
                    }
                }
            } else { // XRGB8888
                for (unsigned y = 0; y < 160; ++y) {
                    const auto *rowP1 = reinterpret_cast<const uint32_t*>(srcBytes + y * pitch);
                    const auto *rowP2 = reinterpret_cast<const uint32_t*>(srcBytes + (y + 160) * pitch);
                    for (unsigned x = 0; x < 240; ++x) {
                        s_gbaPlayerFrames[0][y * 240 + x] = 0xFF000000 | (rowP1[x] & 0x00FFFFFF);
                        s_gbaPlayerFrames[1][y * 240 + x] = 0xFF000000 | (rowP2[x] & 0x00FFFFFF);
                    }
                }
            }

            int focused = s_linkFocusedPlayer.load(std::memory_order_relaxed);
            if (focused != 1) focused = 0;
            int other = (focused == 0) ? 1 : 0;

            s_videoWidth = 240;
            s_videoHeight = 160;
            std::memcpy(s_videoBuffer, s_gbaPlayerFrames[focused], 240 * 160 * sizeof(uint32_t));

            s_videoWidthP2 = 240;
            s_videoHeightP2 = 160;
            std::memcpy(s_videoBufferP2, s_gbaPlayerFrames[other], 240 * 160 * sizeof(uint32_t));
            return;
        } else if (width == 480 && height == 160) {
            // GBA 2P Side by side
            if (s_pixelFormat == RETRO_PIXEL_FORMAT_RGB565) {
                for (unsigned y = 0; y < 160; ++y) {
                    const auto *row = reinterpret_cast<const uint16_t*>(srcBytes + y * pitch);
                    for (unsigned x = 0; x < 240; ++x) {
                        uint16_t p1 = row[x];
                        uint8_t r1 = (p1 >> 11) & 0x1F; r1 = (r1 << 3) | (r1 >> 2);
                        uint8_t g1 = (p1 >> 5)  & 0x3F; g1 = (g1 << 2) | (g1 >> 4);
                        uint8_t b1 =  p1        & 0x1F; b1 = (b1 << 3) | (b1 >> 2);
                        s_gbaPlayerFrames[0][y * 240 + x] = 0xFF000000 | (b1 << 16) | (g1 << 8) | r1;

                        uint16_t p2 = row[x + 240];
                        uint8_t r2 = (p2 >> 11) & 0x1F; r2 = (r2 << 3) | (r2 >> 2);
                        uint8_t g2 = (p2 >> 5)  & 0x3F; g2 = (g2 << 2) | (g2 >> 4);
                        uint8_t b2 =  p2        & 0x1F; b2 = (b2 << 3) | (b2 >> 2);
                        s_gbaPlayerFrames[1][y * 240 + x] = 0xFF000000 | (b2 << 16) | (g2 << 8) | r2;
                    }
                }
            } else if (s_pixelFormat == RETRO_PIXEL_FORMAT_0RGB1555) {
                for (unsigned y = 0; y < 160; ++y) {
                    const auto *row = reinterpret_cast<const uint16_t*>(srcBytes + y * pitch);
                    for (unsigned x = 0; x < 240; ++x) {
                        uint16_t p1 = row[x];
                        uint8_t r1 = (p1 >> 10) & 0x1F; r1 = (r1 << 3) | (r1 >> 2);
                        uint8_t g1 = (p1 >> 5)  & 0x1F; g1 = (g1 << 3) | (g1 >> 2);
                        uint8_t b1 =  p1        & 0x1F; b1 = (b1 << 3) | (b1 >> 2);
                        s_gbaPlayerFrames[0][y * 240 + x] = 0xFF000000 | (b1 << 16) | (g1 << 8) | r1;

                        uint16_t p2 = row[x + 240];
                        uint8_t r2 = (p2 >> 10) & 0x1F; r2 = (r2 << 3) | (r2 >> 2);
                        uint8_t g2 = (p2 >> 5)  & 0x1F; g2 = (g2 << 3) | (g2 >> 2);
                        uint8_t b2 =  p2        & 0x1F; b2 = (b2 << 3) | (b2 >> 2);
                        s_gbaPlayerFrames[1][y * 240 + x] = 0xFF000000 | (b2 << 16) | (g2 << 8) | r2;
                    }
                }
            } else { // XRGB8888
                for (unsigned y = 0; y < 160; ++y) {
                    const auto *row = reinterpret_cast<const uint32_t*>(srcBytes + y * pitch);
                    for (unsigned x = 0; x < 240; ++x) {
                        s_gbaPlayerFrames[0][y * 240 + x] = 0xFF000000 | (row[x] & 0x00FFFFFF);
                        s_gbaPlayerFrames[1][y * 240 + x] = 0xFF000000 | (row[x + 240] & 0x00FFFFFF);
                    }
                }
            }

            int focused = s_linkFocusedPlayer.load(std::memory_order_relaxed);
            if (focused != 1) focused = 0;
            int other = (focused == 0) ? 1 : 0;

            s_videoWidth = 240;
            s_videoHeight = 160;
            std::memcpy(s_videoBuffer, s_gbaPlayerFrames[focused], 240 * 160 * sizeof(uint32_t));

            s_videoWidthP2 = 240;
            s_videoHeightP2 = 160;
            std::memcpy(s_videoBufferP2, s_gbaPlayerFrames[other], 240 * 160 * sizeof(uint32_t));
            return;
        }
    }

    s_videoWidth = (width > MAX_CORE_WIDTH) ? MAX_CORE_WIDTH : width;
    s_videoHeight = (height > MAX_CORE_HEIGHT) ? MAX_CORE_HEIGHT : height;

    if (s_pixelFormat == RETRO_PIXEL_FORMAT_RGB565) {
        convert_rgb565_to_rgba_fast(srcBytes, pitch, s_videoBuffer, s_videoWidth, s_videoHeight);
    } else if (s_pixelFormat == RETRO_PIXEL_FORMAT_0RGB1555) {
        for (unsigned y = 0; y < s_videoHeight; ++y) {
            const auto *row = reinterpret_cast<const uint16_t*>(srcBytes + y * pitch);
            uint32_t *dstRow = s_videoBuffer + (y * s_videoWidth);
            for (unsigned x = 0; x < s_videoWidth; ++x) {
                uint16_t p = row[x];
                uint8_t r = (p >> 10) & 0x1F; r = (r << 3) | (r >> 2);
                uint8_t g = (p >> 5)  & 0x1F; g = (g << 3) | (g >> 2);
                uint8_t b =  p        & 0x1F; b = (b << 3) | (b >> 2);
                dstRow[x] = 0xFF000000 | (b << 16) | (g << 8) | r;
            }
        }
    } else { // XRGB8888 (Ultra-fast ARM NEON SIMD)
        swizzle_xrgb_to_rgba_fast(srcBytes, pitch, s_videoBuffer, s_videoWidth, s_videoHeight);
    }
}

static void cb_audio_sample(int16_t left, int16_t right) {
    if (s_audioMuted.load(std::memory_order_relaxed) || s_skipAudioFrame.load(std::memory_order_relaxed)) return;
    if (s_loadedSystem != "gba" && s_isLinkActive.load(std::memory_order_relaxed) && s_activeScreen.load(std::memory_order_relaxed) == 1) return;
    if (s_fastForwardActive.load(std::memory_order_relaxed)) {
        size_t r = s_audioReadHead.load(std::memory_order_acquire);
        size_t w = s_audioWriteHead.load(std::memory_order_relaxed);
        if ((w - r) >= 4096) return;
    }
    size_t w = s_audioWriteHead.load(std::memory_order_relaxed);
    s_audioRingBuffer[w & (AUDIO_BUFFER_SIZE - 1)] = left;
    s_audioRingBuffer[(w + 1) & (AUDIO_BUFFER_SIZE - 1)] = right;
    s_audioWriteHead.store(w + 2, std::memory_order_release);
}

static size_t cb_audio_sample_batch(const int16_t *data, size_t frames) {
    if (s_audioMuted.load(std::memory_order_relaxed) || s_skipAudioFrame.load(std::memory_order_relaxed)) return frames;
    if (s_loadedSystem != "gba" && s_isLinkActive.load(std::memory_order_relaxed) && s_activeScreen.load(std::memory_order_relaxed) == 1) return frames;
    if (s_fastForwardActive.load(std::memory_order_relaxed)) {
        size_t r = s_audioReadHead.load(std::memory_order_acquire);
        size_t w = s_audioWriteHead.load(std::memory_order_relaxed);
        if ((w - r) >= 4096) return frames;
    }
    size_t samples = frames * 2;
    if (samples == 0) return frames;
    if (samples >= AUDIO_BUFFER_SIZE) {
        data += (samples - (AUDIO_BUFFER_SIZE - 2));
        samples = AUDIO_BUFFER_SIZE - 2;
    }
    size_t w = s_audioWriteHead.load(std::memory_order_relaxed);
    size_t r = s_audioReadHead.load(std::memory_order_acquire);
    if ((w - r) + samples >= AUDIO_BUFFER_SIZE) {
        size_t newR = (w + samples) - (AUDIO_BUFFER_SIZE - 2);
        s_audioReadHead.store(newR, std::memory_order_release);
    }
    size_t idx = w & (AUDIO_BUFFER_SIZE - 1);
    size_t first = std::min(samples, AUDIO_BUFFER_SIZE - idx);
    std::memcpy(&s_audioRingBuffer[idx], data, first * sizeof(int16_t));
    if (samples > first) {
        std::memcpy(&s_audioRingBuffer[0], data + first, (samples - first) * sizeof(int16_t));
    }
    s_audioWriteHead.store(w + samples, std::memory_order_release);
    return frames;
}

// Callbacks específicos para la Instancia 2 (Player 2 Link Cable)
static bool cb_environment_p2(unsigned cmd, void *data) {
    switch (cmd) {
        case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT: {
            const auto *fmt = static_cast<const enum retro_pixel_format*>(data);
            if (fmt) s_pixelFormat = *fmt;
            return true;
        }
        case RETRO_ENVIRONMENT_GET_CAN_DUPE: {
            *(bool*)data = true;
            return true;
        }
        case RETRO_ENVIRONMENT_SET_GEOMETRY: {
            const auto *geom = static_cast<const struct retro_game_geometry*>(data);
            if (geom && geom->base_width > 0 && geom->base_height > 0) {
                s_videoWidthP2 = (geom->base_width > MAX_CORE_WIDTH) ? MAX_CORE_WIDTH : geom->base_width;
                s_videoHeightP2 = (geom->base_height > MAX_CORE_HEIGHT) ? MAX_CORE_HEIGHT : geom->base_height;
            }
            return true;
        }
        case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE: {
            if (data) *(bool*)data = s_variableUpdatedP2.exchange(false);
            return true;
        }
        case RETRO_ENVIRONMENT_GET_RUMBLE_INTERFACE: {
            auto *rumble = static_cast<struct retro_rumble_interface*>(data);
            if (rumble) {
                rumble->set_rumble_state = cb_set_rumble_state;
                return true;
            }
            return false;
        }
        case 25 /* RETRO_ENVIRONMENT_GET_SENSOR_INTERFACE */:
        case (25 | RETRO_ENVIRONMENT_EXPERIMENTAL): {
            auto *sensor = static_cast<struct retro_sensor_interface*>(data);
            if (sensor) {
                sensor->set_sensor_state = cb_set_sensor_state;
                sensor->get_sensor_input = cb_get_sensor_input;
                return true;
            }
            return false;
        }
        case 2 /* RETRO_ENVIRONMENT_GET_OVERSCAN */: {
            if (data) *(bool*)data = true;
            return true;
        }
        case RETRO_ENVIRONMENT_GET_USERNAME: {
            if (data) {
                *(const char**)data = "SF-EMU2";
                return true;
            }
            return false;
        }
        case RETRO_ENVIRONMENT_GET_VARIABLE: {
            auto *var = static_cast<struct retro_variable*>(data);
            if (!var || !var->key) return false;
            if (strcmp(var->key, "gambatte_gb_colorization") == 0) {
                var->value = "internal";
                return true;
            }
            if (strcmp(var->key, "gambatte_rumble_level") == 0) {
                var->value = s_gbRumbleEnabled.load(std::memory_order_relaxed) ? "10" : "0";
                return true;
            }
            if (strcmp(var->key, "gambatte_gb_internal_palette") == 0 || strcmp(var->key, "gambatte_gb_palette") == 0) {
                int idx = s_currentGBPaletteIndex.load(std::memory_order_relaxed);
                if (idx < 0 || idx >= NUM_GB_PALETTES) idx = 0;
                var->value = s_gbPalettes[idx];
                return true;
            }
            if (strcmp(var->key, "mgba_solar_sensor_level") == 0) {
                var->value = "sensor";
                return true;
            }
            if (strcmp(var->key, "gambatte_gb_link_mode") == 0) {
                var->value = "Network Client";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_bios") == 0) {
                bool hasRealBios = false;
                const char* biosNames[] = {"scph5501.bin", "scph1001.bin", "scph7001.bin", "SCPH5501.BIN", "SCPH1001.BIN"};
                for (const char* bname : biosNames) {
                    std::string bp = s_systemDir + "/" + bname;
                    FILE* bf = fopen(bp.c_str(), "rb");
                    if (bf) { fclose(bf); hasRealBios = true; break; }
                }
                var->value = hasRealBios ? "auto" : "HLE";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_show_bios_bootlogo") == 0) {
                var->value = "disabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_region") == 0) {
                var->value = "Auto";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_dithering") == 0) {
                var->value = "enabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_pad1type") == 0) {
                var->value = "dualshock";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_drc") == 0) {
                var->value = "enabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_neon_interlace_enable_v2") == 0) {
                var->value = "disabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_neon_enhancement_enable") == 0) {
                var->value = (s_psxResolutionFactor.load(std::memory_order_relaxed) >= 2) ? "enabled" : "disabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_neon_enhancement_tex_adj_v2") == 0) {
                var->value = (s_psxResolutionFactor.load(std::memory_order_relaxed) >= 3) ? "enabled" : "disabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_scale_hires") == 0) {
                var->value = (s_psxResolutionFactor.load(std::memory_order_relaxed) >= 3) ? "enabled" : "disabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_frameskip") == 0) {
                var->value = "0";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_psxclock") == 0) {
                var->value = "70";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_spuirq") == 0) {
                var->value = "enabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_async_cd") == 0) {
                var->value = "sync";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_cdrom_read_ahead") == 0) {
                var->value = "enabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_multitap1") == 0) {
                var->value = "disabled";
                return true;
            }
            if (strcmp(var->key, "pcsx_rearmed_multitap2") == 0) {
                var->value = "disabled";
                return true;
            }
            if (strncmp(var->key, "mupen64plus-", 12) == 0) {
                if (strcmp(var->key, "mupen64plus-astick-deadzone") == 0) {
                    var->value = "15";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-astick-sensitivity") == 0) {
                    var->value = "100";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-Independent-C-button-Controls") == 0) {
                    var->value = "False";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-r-cbutton") == 0) {
                    var->value = "C1";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-l-cbutton") == 0) {
                    var->value = "C2";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-d-cbutton") == 0) {
                    var->value = "C3";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-u-cbutton") == 0) {
                    var->value = "C4";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-pak1") == 0) {
                    var->value = currentN64Pak1Value();
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-ForceDisableExtraMem") == 0) {
                    // Always keep the 4 MB Expansion Pak (8 MB RDRAM total) enabled by default
                    var->value = "False";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-pak2") == 0 ||
                    strcmp(var->key, "mupen64plus-pak3") == 0 ||
                    strcmp(var->key, "mupen64plus-pak4") == 0) {
                    var->value = "none";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-CountPerOp") == 0) {
                    var->value = isDonkeyKong64() ? "2" : "0";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-43screensize") == 0) {
                    int f = s_n64ResolutionFactor.load(std::memory_order_relaxed);
                    var->value = (f >= 3) ? "960x720" : (f == 2) ? "640x480" : "320x240";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-EnableNativeResFactor") == 0) {
                    var->value = "0";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-FrameDuping") == 0) {
                    var->value = "True";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-cpucore") == 0) {
                    var->value = "dynamic_recompiler";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-EnableTextureCache") == 0) {
                    var->value = "False";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-EnableShadersStorage") == 0) {
                    var->value = "False";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-MaxTxCacheSize") == 0) {
                    var->value = "8000";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-EnableCopyDepthToRDRAM") == 0) {
                    var->value = isDonkeyKong64() ? "Off" : "Software";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-GLideN64IniBehaviour") == 0 ||
                    strcmp(var->key, "mupen64plus-GLideN64IniBehavior") == 0 ||
                    strcmp(var->key, "mupen64plus-ini-behavior") == 0) {
                    var->value = isDonkeyKong64() ? "disabled" : "late";
                    return true;
                }
                if (strcmp(var->key, "mupen64plus-EnableFBEmulation") == 0) {
                    var->value = "True";
                    return true;
                }
            }
            if (strncmp(var->key, "ppsspp_", 7) == 0) {
                if (strcmp(var->key, "ppsspp_internal_resolution") == 0) {
                    int f = s_pspResolutionFactor.load(std::memory_order_relaxed);
                    var->value = (f >= 3) ? "1440x816" : (f == 2) ? "960x544" : "480x272";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_language") == 0) {
                    var->value = s_pspLanguage.c_str();
                    return true;
                }
                if (strcmp(var->key, "ppsspp_cpu_core") == 0) {
                    var->value = "jit";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_backend") == 0) {
                    var->value = "opengl";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_fast_memory") == 0 ||
                    strcmp(var->key, "ppsspp_ignore_bad_memory_access") == 0 ||
                    strcmp(var->key, "ppsspp_frame_duplication") == 0) {
                    var->value = "enabled";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_io_timing_method") == 0) {
                    var->value = "Host (bugs, less lag)";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_lower_resolution_for_effects") == 0) {
                    var->value = "Aggressive";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_inflight_frames") == 0) {
                    var->value = "Up to 2";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_force_lag_sync") == 0 ||
                    strcmp(var->key, "ppsspp_skip_buffer_effects") == 0 ||
                    strcmp(var->key, "ppsspp_texture_deposterize") == 0 ||
                    strcmp(var->key, "ppsspp_depth_raster") == 0 ||
                    strcmp(var->key, "ppsspp_cache_iso") == 0 ||
                    strcmp(var->key, "ppsspp_detect_vsync_swap_interval") == 0 ||
                    strcmp(var->key, "ppsspp_software_rendering") == 0) {
                    var->value = "disabled";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_skip_gpu_readbacks") == 0) {
                    var->value = "Skip";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_locked_cpu_speed") == 0) {
                    var->value = "off";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_auto_frameskip") == 0) {
                    var->value = s_pspAutoFrameskip.load(std::memory_order_relaxed) ? "enabled" : "disabled";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_frameskip") == 0) {
                    var->value = s_pspAutoFrameskip.load(std::memory_order_relaxed) ? "1" : "0";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_frameskiptype") == 0) {
                    var->value = "Number of frames";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_texture_scaling_level") == 0) {
                    var->value = "1";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_texture_anisotropic_filtering") == 0) {
                    var->value = "off";
                    return true;
                }
                if (strcmp(var->key, "ppsspp_mulitsample_level") == 0) {
                    var->value = "0";
                    return true;
                }
            }
            if (strncmp(var->key, "melonds_", 8) == 0) {
                if (strcmp(var->key, "melonds_boot_directly") == 0) {
                    var->value = "enabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_screen_layout") == 0) {
                    var->value = "Top/Bottom";
                    return true;
                }
                if (strcmp(var->key, "melonds_screen_gap") == 0) {
                    var->value = "0";
                    return true;
                }
                if (strcmp(var->key, "melonds_jit_enable") == 0) {
                    var->value = "disabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_jit_block_size") == 0) {
                    var->value = "32";
                    return true;
                }
                if (strcmp(var->key, "melonds_jit_branch_optimisations") == 0) {
                    var->value = "enabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_jit_literal_optimisations") == 0) {
                    var->value = "enabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_jit_fast_memory") == 0) {
                    var->value = "disabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_threaded_renderer") == 0) {
                    var->value = "disabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_touch_mode") == 0) {
                    var->value = "Touch";
                    return true;
                }
                if (strcmp(var->key, "melonds_console_mode") == 0) {
                    var->value = "DS";
                    return true;
                }
                if (strcmp(var->key, "melonds_audio_interpolation") == 0) {
                    var->value = "Linear";
                    return true;
                }
                if (strcmp(var->key, "melonds_audio_bitrate") == 0) {
                    var->value = "16-bit";
                    return true;
                }
                if (strcmp(var->key, "melonds_use_fw_settings") == 0) {
                    var->value = "disabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_swapscreen_mode") == 0) {
                    var->value = "disabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_language") == 0) {
                    var->value = s_ndsLanguage.c_str();
                    return true;
                }
                if (strcmp(var->key, "melonds_randomize_mac_address") == 0) {
                    var->value = "disabled";
                    return true;
                }
                if (strcmp(var->key, "melonds_mic_input") == 0) {
                    var->value = "Blow Noise";
                    return true;
                }
            }
            if (strcmp(var->key, "gambatte_gb_link_network_port") == 0) {
                var->value = "56400";
                return true;
            }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip") == 0) {
                var->value = "127.0.0.1";
                return true;
            }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_octet1") == 0) { var->value = "127"; return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_octet2") == 0) { var->value = "0"; return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_octet3") == 0) { var->value = "0"; return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_octet4") == 0) { var->value = "1"; return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_1") == 0) { var->value = "1"; return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_2") == 0) { var->value = "2"; return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_3") == 0) { var->value = "7"; return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_4") == 0) { var->value = "0"; return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_5") == 0) { var->value = "0"; return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_6") == 0) { var->value = "0"; return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_7") == 0) { var->value = "0"; return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_8") == 0) { var->value = "0"; return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_9") == 0) { var->value = "0"; return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_10") == 0) { var->value = "0"; return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_11") == 0) { var->value = "0"; return true; }
            if (strcmp(var->key, "gambatte_gb_link_network_server_ip_12") == 0) { var->value = "1"; return true; }
            auto it = s_coreDefaultVariables.find(var->key);
            if (it != s_coreDefaultVariables.end()) {
                var->value = it->second.c_str();
                return true;
            }
            return false;
        }
        case RETRO_ENVIRONMENT_SET_VARIABLES: {
            const auto *vars = static_cast<const struct retro_variable*>(data);
            if (vars) {
                for (size_t i = 0; vars[i].key != nullptr && vars[i].value != nullptr; ++i) {
                    const char *semi = strchr(vars[i].value, ';');
                    if (semi) {
                        const char *p = semi + 1;
                        while (*p == ' ' || *p == '\t') ++p;
                        const char *pipe = strchr(p, '|');
                        std::string defVal = pipe ? std::string(p, pipe - p) : std::string(p);
                        s_coreDefaultVariables[vars[i].key] = defVal;
                    }
                }
            }
            return true;
        }
        case 52 /* RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION */: {
            if (data) *(unsigned*)data = 0;
            return false;
        }
        case 11:
        case 35:
        case 36:
        case 42:
        case 53:
        case 54:
        case 67:
        case 68:
            return true;
        default:
            return false;
    }
}

static void cb_video_refresh_p2(const void *data, unsigned width, unsigned height, size_t pitch) {
    if (!data || width == 0 || height == 0) return;

    s_videoWidthP2 = (width > MAX_CORE_WIDTH) ? MAX_CORE_WIDTH : width;
    s_videoHeightP2 = (height > MAX_CORE_HEIGHT) ? MAX_CORE_HEIGHT : height;

    const auto *srcBytes = static_cast<const uint8_t*>(data);

    if (s_pixelFormat == RETRO_PIXEL_FORMAT_RGB565) {
        convert_rgb565_to_rgba_fast(srcBytes, pitch, s_videoBufferP2, s_videoWidthP2, s_videoHeightP2);
    } else if (s_pixelFormat == RETRO_PIXEL_FORMAT_0RGB1555) {
        for (unsigned y = 0; y < s_videoHeightP2; ++y) {
            const auto *row = reinterpret_cast<const uint16_t*>(srcBytes + y * pitch);
            uint32_t *dstRow = s_videoBufferP2 + (y * s_videoWidthP2);
            for (unsigned x = 0; x < s_videoWidthP2; ++x) {
                uint16_t p = row[x];
                uint8_t r = (p >> 10) & 0x1F; r = (r << 3) | (r >> 2);
                uint8_t g = (p >> 5)  & 0x1F; g = (g << 3) | (g >> 2);
                uint8_t b =  p        & 0x1F; b = (b << 3) | (b >> 2);
                dstRow[x] = 0xFF000000 | (b << 16) | (g << 8) | r;
            }
        }
    } else { // XRGB8888 (Ultra-fast ARM NEON SIMD)
        swizzle_xrgb_to_rgba_fast(srcBytes, pitch, s_videoBufferP2, s_videoWidthP2, s_videoHeightP2);
    }
}

static void cb_audio_sample_p2(int16_t left, int16_t right) {
    if (s_audioMuted.load(std::memory_order_relaxed)) return;
    if (s_isWirelessMode.load(std::memory_order_relaxed)) {
        size_t w = s_audioWriteHeadP2.load(std::memory_order_relaxed);
        s_audioRingBufferP2[w & (AUDIO_BUFFER_SIZE - 1)] = left;
        s_audioRingBufferP2[(w + 1) & (AUDIO_BUFFER_SIZE - 1)] = right;
        s_audioWriteHeadP2.store(w + 2, std::memory_order_release);
        return;
    }
    if (s_activeScreen.load(std::memory_order_relaxed) != 1) return;
    size_t w = s_audioWriteHead.load(std::memory_order_relaxed);
    s_audioRingBuffer[w & (AUDIO_BUFFER_SIZE - 1)] = left;
    s_audioRingBuffer[(w + 1) & (AUDIO_BUFFER_SIZE - 1)] = right;
    s_audioWriteHead.store(w + 2, std::memory_order_release);
}

static size_t cb_audio_sample_batch_p2(const int16_t *data, size_t frames) {

    if (s_audioMuted.load(std::memory_order_relaxed)) return frames;
    if (s_isWirelessMode.load(std::memory_order_relaxed)) {
        size_t samples = frames * 2;
        size_t w = s_audioWriteHeadP2.load(std::memory_order_relaxed);
        for (size_t i = 0; i < samples; ++i) {
            s_audioRingBufferP2[(w + i) & (AUDIO_BUFFER_SIZE - 1)] = data[i];
        }
        s_audioWriteHeadP2.store(w + samples, std::memory_order_release);
        return frames;
    }
    if (s_activeScreen.load(std::memory_order_relaxed) != 1) return frames;
    size_t samples = frames * 2;
    if (samples == 0) return frames;
    if (samples >= AUDIO_BUFFER_SIZE) {
        data += (samples - (AUDIO_BUFFER_SIZE - 2));
        samples = AUDIO_BUFFER_SIZE - 2;
    }
    size_t w = s_audioWriteHead.load(std::memory_order_relaxed);
    size_t r = s_audioReadHead.load(std::memory_order_acquire);
    if ((w - r) + samples >= AUDIO_BUFFER_SIZE) {
        size_t newR = (w + samples) - (AUDIO_BUFFER_SIZE - 2);
        s_audioReadHead.store(newR, std::memory_order_release);
    }
    size_t idx = w & (AUDIO_BUFFER_SIZE - 1);
    size_t first = std::min(samples, AUDIO_BUFFER_SIZE - idx);
    std::memcpy(&s_audioRingBuffer[idx], data, first * sizeof(int16_t));
    if (samples > first) {
        std::memcpy(&s_audioRingBuffer[0], data + first, (samples - first) * sizeof(int16_t));
    }
    s_audioWriteHead.store(w + samples, std::memory_order_release);
    return frames;
}

static int16_t cb_input_state_p2(unsigned port, unsigned device, unsigned index, unsigned id) {
    const unsigned baseDevice = device & RETRO_DEVICE_MASK;

    if (baseDevice == RETRO_DEVICE_LIGHTGUN || baseDevice == RETRO_DEVICE_POINTER) {
        if (s_loadedSystem == "nds") {
            if (id == RETRO_DEVICE_ID_LIGHTGUN_X || id == 13 || id == RETRO_DEVICE_ID_POINTER_X)
                return s_p2PointerPressed.load(std::memory_order_relaxed) ? s_p2PointerX.load(std::memory_order_relaxed) : 0;
            if (id == RETRO_DEVICE_ID_LIGHTGUN_Y || id == 14 || id == RETRO_DEVICE_ID_POINTER_Y)
                return s_p2PointerPressed.load(std::memory_order_relaxed) ? s_p2PointerY.load(std::memory_order_relaxed) : 0;
            if (id == RETRO_DEVICE_ID_LIGHTGUN_TRIGGER || id == RETRO_DEVICE_ID_POINTER_PRESSED)
                return s_p2PointerPressed.load(std::memory_order_relaxed) ? 1 : 0;
            return 0;
        }
        if (s_activeScreen.load(std::memory_order_relaxed) != 1) return 0;
        if (id == RETRO_DEVICE_ID_LIGHTGUN_X || id == 13 || id == RETRO_DEVICE_ID_POINTER_X)
            return s_pointerPressed.load(std::memory_order_relaxed) ? s_pointerX.load(std::memory_order_relaxed) : 0;
        if (id == RETRO_DEVICE_ID_LIGHTGUN_Y || id == 14 || id == RETRO_DEVICE_ID_POINTER_Y)
            return s_pointerPressed.load(std::memory_order_relaxed) ? s_pointerY.load(std::memory_order_relaxed) : 0;
        if (id == RETRO_DEVICE_ID_LIGHTGUN_TRIGGER || id == RETRO_DEVICE_ID_POINTER_PRESSED)
            return s_pointerPressed.load(std::memory_order_relaxed) ? 1 : 0;
        return 0;
    }

    if (baseDevice == RETRO_DEVICE_ANALOG) {
        if (index == RETRO_DEVICE_INDEX_ANALOG_LEFT) {
            int16_t ax = s_analogX[1].load(std::memory_order_relaxed);
            int16_t ay = s_analogY[1].load(std::memory_order_relaxed);
            if (ax == 0 && ay == 0) {
                int pad = s_currentPad2.load(std::memory_order_relaxed);
                if (pad & SNES_LEFT) ax = -0x7fff;
                else if (pad & SNES_RIGHT) ax = 0x7fff;
                if (pad & SNES_UP) ay = -0x7fff;
                else if (pad & SNES_DOWN) ay = 0x7fff;
            }
            if (id == RETRO_DEVICE_ID_ANALOG_X) return ax;
            if (id == RETRO_DEVICE_ID_ANALOG_Y) return ay;
            return 0;
        }
        if (index == RETRO_DEVICE_INDEX_ANALOG_RIGHT) {
            int16_t rx = s_analogX_r[1].load(std::memory_order_relaxed);
            int16_t ry = s_analogY_r[1].load(std::memory_order_relaxed);
            if (rx != 0 || ry != 0) {
                if (id == RETRO_DEVICE_ID_ANALOG_X) return rx;
                if (id == RETRO_DEVICE_ID_ANALOG_Y) return ry;
                return 0;
            }
            int pad = s_currentPad2.load(std::memory_order_relaxed);
            if (s_loadedSystem == "n64") {
                if (id == RETRO_DEVICE_ID_ANALOG_X) {
                    if (pad & SNES_Y) return -0x7fff;
                    if (pad & SNES_R2) return 0x7fff;
                }
                if (id == RETRO_DEVICE_ID_ANALOG_Y) {
                    if (pad & SNES_X) return -0x7fff;
                    if (pad & SNES_L3) return 0x7fff;
                }
            }
            return 0;
        }
        return 0;
    }

    if (baseDevice != RETRO_DEVICE_JOYPAD) {
        return 0;
    }

    int pad = s_currentPad2.load(std::memory_order_relaxed);
    if ((pad & SNES_LEFT) && (pad & SNES_RIGHT)) pad &= ~(SNES_LEFT | SNES_RIGHT);
    if ((pad & SNES_UP) && (pad & SNES_DOWN)) pad &= ~(SNES_UP | SNES_DOWN);
    if (s_loadedSystem == "n64") {
        switch (id) {
            case RETRO_DEVICE_ID_JOYPAD_B:      return (pad & SNES_A)      ? 1 : 0; // N64 Button A
            case RETRO_DEVICE_ID_JOYPAD_Y:      return (pad & SNES_B)      ? 1 : 0; // N64 Button B
            case RETRO_DEVICE_ID_JOYPAD_START:  return (pad & SNES_START)  ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_UP:     return (pad & SNES_UP)     ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_DOWN:   return (pad & SNES_DOWN)   ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_LEFT:   return (pad & SNES_LEFT)   ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_RIGHT:  return (pad & SNES_RIGHT)  ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_L:      return (pad & SNES_L)      ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_R:      return (pad & SNES_R)      ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_L2:     return (pad & SNES_L2)     ? 1 : 0; // Z Trigger
            default:                            return 0;
        }
    }
    switch (id) {
        case RETRO_DEVICE_ID_JOYPAD_B:      return (pad & SNES_B)      ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_Y:      return (pad & SNES_Y)      ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_SELECT: return (pad & SNES_SELECT) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_START:  return (pad & SNES_START)  ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_UP:     return (pad & SNES_UP)     ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_DOWN:   return (pad & SNES_DOWN)   ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_LEFT:   return (pad & SNES_LEFT)   ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_RIGHT:  return (pad & SNES_RIGHT)  ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_A:      return (pad & SNES_A)      ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_X:      return (pad & SNES_X)      ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_L:      return (pad & SNES_L)      ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_R:      return (pad & SNES_R)      ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_L2:     return (pad & SNES_L2)     ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_R2:     return (pad & SNES_R2)     ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_L3:     return (pad & SNES_L3)     ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_R3:     return (pad & SNES_R3)     ? 1 : 0;
        default:                            return 0;
    }
}

static void cb_input_poll() {}

static int16_t cb_input_state(unsigned port, unsigned device, unsigned index, unsigned id) {
    const unsigned baseDevice = device & RETRO_DEVICE_MASK;

    if (baseDevice == RETRO_DEVICE_LIGHTGUN || baseDevice == RETRO_DEVICE_POINTER) {
        if (s_loadedSystem == "nds") {
            if (id == RETRO_DEVICE_ID_LIGHTGUN_X || id == 13 || id == RETRO_DEVICE_ID_POINTER_X)
                return s_pointerPressed.load(std::memory_order_relaxed) ? s_pointerX.load(std::memory_order_relaxed) : 0;
            if (id == RETRO_DEVICE_ID_LIGHTGUN_Y || id == 14 || id == RETRO_DEVICE_ID_POINTER_Y)
                return s_pointerPressed.load(std::memory_order_relaxed) ? s_pointerY.load(std::memory_order_relaxed) : 0;
            if (id == RETRO_DEVICE_ID_LIGHTGUN_TRIGGER || id == RETRO_DEVICE_ID_POINTER_PRESSED)
                return s_pointerPressed.load(std::memory_order_relaxed) ? 1 : 0;
            return 0;
        }
        if (s_isLinkActive.load(std::memory_order_relaxed) && s_activeScreen.load(std::memory_order_relaxed) != 0) return 0;
        if (id == RETRO_DEVICE_ID_LIGHTGUN_X || id == 13 || id == RETRO_DEVICE_ID_POINTER_X)
            return s_pointerPressed.load(std::memory_order_relaxed) ? s_pointerX.load(std::memory_order_relaxed) : s_lightgunX.load(std::memory_order_relaxed);
        if (id == RETRO_DEVICE_ID_LIGHTGUN_Y || id == 14 || id == RETRO_DEVICE_ID_POINTER_Y)
            return s_pointerPressed.load(std::memory_order_relaxed) ? s_pointerY.load(std::memory_order_relaxed) : s_lightgunY.load(std::memory_order_relaxed);
        if (id == RETRO_DEVICE_ID_LIGHTGUN_TRIGGER || id == RETRO_DEVICE_ID_POINTER_PRESSED) {
            return (s_pointerPressed.load(std::memory_order_relaxed) || s_lightgunTriggerFrames.load(std::memory_order_relaxed) > 0) ? 1 : 0;
        }
        if (id == RETRO_DEVICE_ID_LIGHTGUN_CURSOR) return 1;
        if (id == 15) return 0;
        return 0;
    }
    if (baseDevice == RETRO_DEVICE_MOUSE) {
        if (id == RETRO_DEVICE_ID_MOUSE_X) return s_mouseDeltaX.exchange(0, std::memory_order_relaxed);
        if (id == RETRO_DEVICE_ID_MOUSE_Y) return s_mouseDeltaY.exchange(0, std::memory_order_relaxed);
        if (id == RETRO_DEVICE_ID_MOUSE_LEFT) return s_mouseLeft.load(std::memory_order_relaxed) ? 1 : 0;
        if (id == RETRO_DEVICE_ID_MOUSE_RIGHT) return s_mouseRight.load(std::memory_order_relaxed) ? 1 : 0;
        return 0;
    }

    if (baseDevice == RETRO_DEVICE_ANALOG) {
        if (port >= 4) return 0;
        int pad = getPadForPort(port);
        if (index == RETRO_DEVICE_INDEX_ANALOG_LEFT) {
            int16_t ax = s_analogX[port].load(std::memory_order_relaxed);
            int16_t ay = s_analogY[port].load(std::memory_order_relaxed);
            if (ax == 0 && ay == 0) {
                if (pad & SNES_LEFT) ax = -0x7fff;
                else if (pad & SNES_RIGHT) ax = 0x7fff;
                if (pad & SNES_UP) ay = -0x7fff;
                else if (pad & SNES_DOWN) ay = 0x7fff;
            }
            if (id == RETRO_DEVICE_ID_ANALOG_X) return ax;
            if (id == RETRO_DEVICE_ID_ANALOG_Y) return ay;
            return 0;
        }
        if (index == RETRO_DEVICE_INDEX_ANALOG_RIGHT) {
            int16_t rx = s_analogX_r[port].load(std::memory_order_relaxed);
            int16_t ry = s_analogY_r[port].load(std::memory_order_relaxed);
            if (rx != 0 || ry != 0) {
                if (id == RETRO_DEVICE_ID_ANALOG_X) return rx;
                if (id == RETRO_DEVICE_ID_ANALOG_Y) return ry;
                return 0;
            }
            if (s_loadedSystem == "n64") {
                if (id == RETRO_DEVICE_ID_ANALOG_X) {
                    if (pad & SNES_Y) return -0x7fff;  // C-Left
                    if (pad & SNES_R2) return 0x7fff;  // C-Right
                }
                if (id == RETRO_DEVICE_ID_ANALOG_Y) {
                    if (pad & SNES_X) return -0x7fff;  // C-Up
                    if (pad & SNES_L3) return 0x7fff;  // C-Down
                }
            }
            return 0;
        }
        return 0;
    }

    if (baseDevice != RETRO_DEVICE_JOYPAD) {
        return 0;
    }

    // Auto-confirmación del menú de inicio de mgba_splitscreen en el primer fotograma
    if (s_loadedSystem == "gba" && s_isLinkActive.load(std::memory_order_relaxed)) {
        if (s_spMenuActive && s_spMenuActive()) {
            if (id == RETRO_DEVICE_ID_JOYPAD_START || id == RETRO_DEVICE_ID_JOYPAD_B || id == RETRO_DEVICE_ID_JOYPAD_A) {
                return 1;
            }
        }
    }

    if (port >= 4) {
        return 0;
    }

    int pad = getPadForPort(port);
    if ((pad & SNES_LEFT) && (pad & SNES_RIGHT)) pad &= ~(SNES_LEFT | SNES_RIGHT);
    if ((pad & SNES_UP) && (pad & SNES_DOWN)) pad &= ~(SNES_UP | SNES_DOWN);
    if (s_loadedSystem == "n64") {
        switch (id) {
            case RETRO_DEVICE_ID_JOYPAD_B:      return (pad & SNES_A)      ? 1 : 0; // N64 Button A
            case RETRO_DEVICE_ID_JOYPAD_Y:      return (pad & SNES_B)      ? 1 : 0; // N64 Button B
            case RETRO_DEVICE_ID_JOYPAD_START:  return (pad & SNES_START)  ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_UP:     return (pad & SNES_UP)     ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_DOWN:   return (pad & SNES_DOWN)   ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_LEFT:   return (pad & SNES_LEFT)   ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_RIGHT:  return (pad & SNES_RIGHT)  ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_L:      return (pad & SNES_L)      ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_R:      return (pad & SNES_R)      ? 1 : 0;
            case RETRO_DEVICE_ID_JOYPAD_L2:     return (pad & SNES_L2)     ? 1 : 0; // Z Trigger
            default:                            return 0;
        }
    }
    switch (id) {
        case RETRO_DEVICE_ID_JOYPAD_B:      return (pad & SNES_B)      ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_Y:      return (pad & SNES_Y)      ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_SELECT: return (pad & SNES_SELECT) ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_START:  return (pad & SNES_START)  ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_UP:     return (pad & SNES_UP)     ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_DOWN:   return (pad & SNES_DOWN)   ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_LEFT:   return (pad & SNES_LEFT)   ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_RIGHT:  return (pad & SNES_RIGHT)  ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_A:      return (pad & SNES_A)      ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_X:      return (pad & SNES_X)      ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_L:      return (pad & SNES_L)      ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_R:      return (pad & SNES_R)      ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_L2:     return (pad & SNES_L2)     ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_R2:     return (pad & SNES_R2)     ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_L3:     return (pad & SNES_L3)     ? 1 : 0;
        case RETRO_DEVICE_ID_JOYPAD_R3:     return (pad & SNES_R3)     ? 1 : 0;
        default:                            return 0;
    }
}

// ---------------------------------------------------------------------------
// Core Switching Helper
// ---------------------------------------------------------------------------

static void clearVideoBuffers() {
    std::memset(s_videoBuffer, 0, sizeof(s_videoBuffer));
    std::memset(s_videoBufferP2, 0, sizeof(s_videoBufferP2));
    std::memset(s_gbaPlayerFrames, 0, sizeof(s_gbaPlayerFrames));
    s_linkFocusedPlayer.store(0, std::memory_order_release);
}


// Sockets optimization for Gambatte GB/GBC Netlink (TCP_NODELAY prevents 40ms Nagle delays)
static void optimizeLinkSockets() {
    for (int fd = 3; fd < 256; ++fd) {
        struct sockaddr_storage ss = {};
        socklen_t len = sizeof(ss);
        bool isLinkSocket = false;
        if (getsockname(fd, (struct sockaddr*)&ss, &len) == 0 && ss.ss_family == AF_INET) {
            auto* sin = reinterpret_cast<struct sockaddr_in*>(&ss);
            if (ntohs(sin->sin_port) == 56400) isLinkSocket = true;
        }
        len = sizeof(ss);
        if (!isLinkSocket && getpeername(fd, (struct sockaddr*)&ss, &len) == 0 && ss.ss_family == AF_INET) {
            auto* sin = reinterpret_cast<struct sockaddr_in*>(&ss);
            if (ntohs(sin->sin_port) == 56400) isLinkSocket = true;
        }
        if (isLinkSocket) {
            int flag = 1;
            setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, (char*)&flag, sizeof(flag));
#if defined(TCP_QUICKACK)
            int quickack = 1;
            setsockopt(fd, IPPROTO_TCP, TCP_QUICKACK, (char*)&quickack, sizeof(quickack));
#endif
            int bufSize = 4096;
            setsockopt(fd, SOL_SOCKET, SO_RCVBUF, (char*)&bufSize, sizeof(bufSize));
            setsockopt(fd, SOL_SOCKET, SO_SNDBUF, (char*)&bufSize, sizeof(bufSize));
        }
    }
}

static void closeLinkSockets() {
    for (int fd = 3; fd < 256; ++fd) {
        struct sockaddr_storage ss = {};
        socklen_t len = sizeof(ss);
        bool isLinkSocket = false;
        if (getsockname(fd, (struct sockaddr*)&ss, &len) == 0 && ss.ss_family == AF_INET) {
            auto* sin = reinterpret_cast<struct sockaddr_in*>(&ss);
            if (ntohs(sin->sin_port) == 56400) isLinkSocket = true;
        }
        len = sizeof(ss);
        if (!isLinkSocket && getpeername(fd, (struct sockaddr*)&ss, &len) == 0 && ss.ss_family == AF_INET) {
            auto* sin = reinterpret_cast<struct sockaddr_in*>(&ss);
            if (ntohs(sin->sin_port) == 56400) isLinkSocket = true;
        }
        if (isLinkSocket) {
            shutdown(fd, SHUT_RDWR);
        }
    }
}

// P1 & P2 Dual Background Worker Threads for Gambatte Link Cable
static std::thread s_p1WorkerThread;
static std::thread s_p2WorkerThread;
static std::atomic<bool> s_linkWorkersShouldExit{false};
static std::atomic<bool> s_linkEmulationPaused{false};
static std::atomic<uint64_t> s_gbP1FrameCount{0};
static std::atomic<uint64_t> s_gbP2FrameCount{0};

static void stopGbLinkWorkers() {
    if (s_p1WorkerThread.joinable() || s_p2WorkerThread.joinable()) {
        s_linkWorkersShouldExit.store(true, std::memory_order_release);
        closeLinkSockets();
        if (s_p1WorkerThread.joinable()) s_p1WorkerThread.join();
        if (s_p2WorkerThread.joinable()) s_p2WorkerThread.join();
        s_linkWorkersShouldExit.store(false, std::memory_order_relaxed);
        s_gbP1FrameCount.store(0, std::memory_order_relaxed);
        s_gbP2FrameCount.store(0, std::memory_order_relaxed);
        LOGI("Gambatte: P1 & P2 background worker threads stopped");
    }
}

static void p1WorkerLoop() {
    using clock = std::chrono::steady_clock;
    s_gbP1FrameCount.store(0, std::memory_order_relaxed);
    while (!s_linkWorkersShouldExit.load(std::memory_order_relaxed)) {
        if (s_linkEmulationPaused.load(std::memory_order_relaxed)) {
            std::this_thread::sleep_for(std::chrono::milliseconds(8));
            continue;
        }

        if (s_isLinkActive.load(std::memory_order_relaxed)) {
            uint64_t f1 = s_gbP1FrameCount.load(std::memory_order_relaxed);
            for (int waitIter = 0; waitIter < 20; ++waitIter) {
                uint64_t f2 = s_gbP2FrameCount.load(std::memory_order_acquire);
                if (f1 <= f2 + 1 || s_linkWorkersShouldExit.load(std::memory_order_relaxed) ||
                    s_linkEmulationPaused.load(std::memory_order_relaxed)) {
                    break;
                }
                std::this_thread::sleep_for(std::chrono::microseconds(100));
            }
        }

        auto start = clock::now();
        if (s_activeCore.handle && s_activeCore.run) {
            SAFE_CALL({ s_activeCore.run(); });
        }
        s_gbP1FrameCount.fetch_add(1, std::memory_order_release);
        s_globalEmulationFrames++;
        checkSramModifications();

        auto elapsed = std::chrono::duration_cast<std::chrono::microseconds>(clock::now() - start).count();
        if (elapsed < 16667) {
            std::this_thread::sleep_for(std::chrono::microseconds(16667 - elapsed));
        }
    }
}

static void p2WorkerLoop() {
    using clock = std::chrono::steady_clock;
    s_gbP2FrameCount.store(0, std::memory_order_relaxed);
    while (!s_linkWorkersShouldExit.load(std::memory_order_relaxed)) {
        if (s_linkEmulationPaused.load(std::memory_order_relaxed)) {
            std::this_thread::sleep_for(std::chrono::milliseconds(8));
            continue;
        }

        if (s_isLinkActive.load(std::memory_order_relaxed)) {
            uint64_t f2 = s_gbP2FrameCount.load(std::memory_order_relaxed);
            for (int waitIter = 0; waitIter < 20; ++waitIter) {
                uint64_t f1 = s_gbP1FrameCount.load(std::memory_order_acquire);
                if (f2 <= f1 + 1 || s_linkWorkersShouldExit.load(std::memory_order_relaxed) ||
                    s_linkEmulationPaused.load(std::memory_order_relaxed)) {
                    break;
                }
                std::this_thread::sleep_for(std::chrono::microseconds(100));
            }
        }

        auto start = clock::now();
        if (s_linkCore.handle && s_linkCore.run) {
            SAFE_CALL({ s_linkCore.run(); });
        }
        s_gbP2FrameCount.fetch_add(1, std::memory_order_release);

        auto elapsed = std::chrono::duration_cast<std::chrono::microseconds>(clock::now() - start).count();
        if (elapsed < 16667) {
            std::this_thread::sleep_for(std::chrono::microseconds(16667 - elapsed));
        }
    }
}


class P2Worker {
public:
    void start(std::function<void()> runFunc) {
        std::lock_guard<std::mutex> lock(m_mutex);
        if (m_running.load(std::memory_order_relaxed)) return;
        m_runFunc = std::move(runFunc);
        m_stop.store(false, std::memory_order_relaxed);
        m_running.store(true, std::memory_order_relaxed);
        m_targetGen.store(0, std::memory_order_relaxed);
        m_doneGen.store(0, std::memory_order_relaxed);
        m_thread = std::thread(&P2Worker::loop, this);
    }

    void stop() {
        {
            std::lock_guard<std::mutex> lock(m_mutex);
            if (!m_running.load(std::memory_order_relaxed)) return;
            m_stop.store(true, std::memory_order_relaxed);
        }
        m_cvStart.notify_all();
        m_cvDone.notify_all();
        if (m_thread.joinable()) {
            m_thread.join();
        }
        m_running.store(false, std::memory_order_relaxed);
    }

    void beginFrame() {
        m_targetGen.fetch_add(1, std::memory_order_release);
        m_cvStart.notify_one();
    }

    void waitFrame() {
        uint64_t target = m_targetGen.load(std::memory_order_relaxed);
        if (m_doneGen.load(std::memory_order_acquire) >= target || m_stop.load(std::memory_order_relaxed)) {
            return;
        }

        // Fast spin-wait con yield (hasta ~150 us) para evitar llamada al kernel futex si P2 ya termino
        for (int spin = 0; spin < 300; ++spin) {
            #if defined(__aarch64__) || defined(__arm__)
            asm volatile("yield");
            #endif
            if (m_doneGen.load(std::memory_order_acquire) >= target || m_stop.load(std::memory_order_relaxed)) {
                return;
            }
        }

        std::unique_lock<std::mutex> lock(m_mutex);
        m_cvDone.wait(lock, [this, target] {
            return m_doneGen.load(std::memory_order_acquire) >= target || m_stop.load(std::memory_order_relaxed);
        });
    }

private:
    void loop() {
        nice(-4);
#if defined(__linux__) && defined(__aarch64__)
        cpu_set_t cpuset;
        CPU_ZERO(&cpuset);
        for (int c = 4; c < 8; ++c) CPU_SET(c, &cpuset);
        sched_setaffinity(0, sizeof(cpu_set_t), &cpuset);
#endif
        uint64_t localGen = 0;

        while (true) {
            {
                std::unique_lock<std::mutex> lock(m_mutex);
                m_cvStart.wait(lock, [this, localGen] {
                    return m_targetGen.load(std::memory_order_acquire) > localGen || m_stop.load(std::memory_order_relaxed);
                });
                if (m_stop.load(std::memory_order_relaxed)) break;
                localGen = m_targetGen.load(std::memory_order_relaxed);
            }

            if (m_runFunc) m_runFunc();

            m_doneGen.store(localGen, std::memory_order_release);
            m_cvDone.notify_one();
        }
    }

    std::thread m_thread;
    std::mutex m_mutex;
    std::condition_variable m_cvStart;
    std::condition_variable m_cvDone;
    std::function<void()> m_runFunc;
    std::atomic<uint64_t> m_targetGen{0};
    std::atomic<uint64_t> m_doneGen{0};
    std::atomic<bool> m_stop{false};
    std::atomic<bool> m_running{false};
};

static P2Worker s_p2Worker;

static void unloadActiveCoreInternal(bool clearRomBuffers = false) {
    stopGbLinkWorkers();
    s_gbPrinterEnabled.store(false, std::memory_order_release);
    detachGbPrinterSioDriver();
    s_gbWirelessRole.store(0, std::memory_order_relaxed);
    sf_mp_set_link_active(false);
    s_p2Worker.stop();
    s_spMenuActive = nullptr;
    s_spMenuTakeConfirmed = nullptr;
    s_diskControlExt = {};
    s_diskControl = {};
    s_hasDiskControlExt = false;
    s_hasDiskControl = false;
    if (s_isRomLoaded) {
        flushPendingSramToDisk();
        SAFE_NATIVE_EXEC({
            if (s_activeCore.handle && s_activeCore.unload_game) {
                s_activeCore.unload_game();
            } else {
                ::retro_unload_game();
            }
        }, {});
        s_isRomLoaded = false;
    }

    if (s_activeCore.handle) {
        SAFE_NATIVE_EXEC({
            if (s_activeCore.deinit) s_activeCore.deinit();
        }, {});
        dlclose(s_activeCore.handle);
        s_activeCore = CoreDispatch{};
        installCrashShield();
    }
    if (clearRomBuffers) {
        cleanupMmap();
        s_romData.clear();
        s_romData.shrink_to_fit();
    }
    s_audioWriteHead.store(0, std::memory_order_release);
    s_audioReadHead.store(0, std::memory_order_release);
    s_audioWriteHeadP2.store(0, std::memory_order_release);
    s_audioReadHeadP2.store(0, std::memory_order_release);
    resetAudioSmoother();
    clearCoreMemoryDescriptors();
    hwResetCoreState();
    clearVideoBuffers();
    if (clearRomBuffers) {
#if defined(__GLIBC__)
        malloc_trim(0);
#elif defined(__ANDROID__)
        // Trigger jemalloc/Scudo page purge on Android (M_PURGE = -101)
        if (mallopt) mallopt(-101, 0);
#endif
    }
}

static bool switchCoreInternal(const std::string& coreLibPath) {
    installCrashShield();
    if (coreLibPath.find("splitscreen") == std::string::npos && !coreLibPath.empty()) {
        s_savedOriginalCorePath = coreLibPath;
    }
    if (coreLibPath.empty() || coreLibPath == "builtin") {
        // Built-in SNES (Snes9x)
        if (s_activeCore.handle == nullptr && s_activeCore.loadedPath == "builtin") {
            return true;
        }
        unloadActiveCoreInternal();

        SAFE_NATIVE_EXEC({
            ::retro_set_environment(cb_environment);
            ::retro_set_video_refresh(cb_video_refresh);
            ::retro_set_audio_sample(cb_audio_sample);
            ::retro_set_audio_sample_batch(cb_audio_sample_batch);
            ::retro_set_input_poll(cb_input_poll);
            ::retro_set_input_state(cb_input_state);
            ::retro_init();
        }, { return false; });

        s_activeCore = CoreDispatch{};
        s_activeCore.loadedPath = "builtin";
        s_activeCore.cheat_reset = ::retro_cheat_reset;
        s_activeCore.cheat_set = ::retro_cheat_set;
        s_videoWidth = 256;
        s_videoHeight = 224;
        s_sampleRate = 32000.0;
        clearVideoBuffers();
        LOGI("Switched to built-in Snes9x Core");
        return true;
    }

    if (s_activeCore.handle != nullptr && s_activeCore.loadedPath == coreLibPath) {
        if (coreLibPath.find("parallel_n64") != std::string::npos ||
            coreLibPath.find("mupen64plus") != std::string::npos ||
            coreLibPath.find("ppsspp") != std::string::npos ||
            coreLibPath.find("pcsx_rearmed") != std::string::npos ||
            coreLibPath.find("melonds") != std::string::npos) {
            // Mupen64plus, PPSSPP, PCSX ReARMed y melonDS requieren descarga limpia entre juegos para resetear hilos, GL, JIT y estados internos
            unloadActiveCoreInternal();
        } else {
            return true; // Already loaded
        }
    }

    unloadActiveCoreInternal();

    void* h = dlopen(coreLibPath.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!h) {
        LOGE("dlopen failed for %s: %s", coreLibPath.c_str(), dlerror());
        return false;
    }

    s_activeCore.handle = h;
    s_activeCore.loadedPath = coreLibPath;

    if (s_loadedSystem == "nds") {
        typedef void (*set_id_fn)(int);
        auto setId = (set_id_fn)dlsym(h, "melonds_set_instance_id");
        if (setId) {
            setId(0);
            LOGI("Assigned melonDS Instance ID 0 to P1");
        }
        typedef void (*set_bridge_fn)(int (*)(int, const uint8_t*, int), int (*)(int, uint8_t*, int), void (*)(),
                              void (*)(int, bool, uint16_t, bool), bool (*)(int, uint16_t), bool (*)(int), bool (*)());
        auto setBridge = (set_bridge_fn)dlsym(h, "melonds_set_mp_bridge");
        if (setBridge) {
            setBridge(sf_mp_send, sf_mp_recv, sf_mp_sync_slice, sf_mp_update_wifi_state, sf_mp_can_peer_reply, sf_mp_has_pending_packets, sf_mp_is_link_active);
            LOGI("Connected mp_shared_bridge to P1 core (loadCore)");
        }
    }

    #define DLSYM_CORE(sym) \
        s_activeCore.sym = reinterpret_cast<decltype(s_activeCore.sym)>(dlsym(h, "retro_" #sym))

    DLSYM_CORE(init);
    DLSYM_CORE(deinit);
    DLSYM_CORE(set_environment);
    DLSYM_CORE(set_video_refresh);
    DLSYM_CORE(set_audio_sample);
    DLSYM_CORE(set_audio_sample_batch);
    DLSYM_CORE(set_input_poll);
    DLSYM_CORE(set_input_state);
    DLSYM_CORE(set_controller_port_device);
    DLSYM_CORE(load_game);
    DLSYM_CORE(load_game_special);
    DLSYM_CORE(unload_game);
    DLSYM_CORE(run);
    DLSYM_CORE(reset);
    DLSYM_CORE(serialize_size);
    DLSYM_CORE(serialize);
    DLSYM_CORE(unserialize);
    DLSYM_CORE(get_memory_data);
    DLSYM_CORE(get_memory_size);
    DLSYM_CORE(get_system_av_info);
    DLSYM_CORE(cheat_reset);
    DLSYM_CORE(cheat_set);
    #undef DLSYM_CORE



    s_spMenuActive = reinterpret_cast<sp_menu_active_fn>(dlsym(h, "spMenuActive"));
    s_spMenuTakeConfirmed = reinterpret_cast<sp_menu_take_confirmed_fn>(dlsym(h, "spMenuTakeConfirmed"));

    SAFE_NATIVE_EXEC({
        if (s_activeCore.set_environment) s_activeCore.set_environment(cb_environment);
        if (s_activeCore.set_video_refresh) s_activeCore.set_video_refresh(cb_video_refresh);
        if (s_activeCore.set_audio_sample) s_activeCore.set_audio_sample(cb_audio_sample);
        if (s_activeCore.set_audio_sample_batch) s_activeCore.set_audio_sample_batch(cb_audio_sample_batch);
        if (s_activeCore.set_input_poll) s_activeCore.set_input_poll(cb_input_poll);
        if (s_activeCore.set_input_state) s_activeCore.set_input_state(cb_input_state);
        if (s_activeCore.init) s_activeCore.init();
    }, { return false; });

    clearVideoBuffers();
    LOGI("Successfully loaded external core: %s", coreLibPath.c_str());
    return true;
}

// ---------------------------------------------------------------------------
// JNI Implementations
// ---------------------------------------------------------------------------

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_initCore(JNIEnv *env, jobject thiz) {
    signal(SIGPIPE, SIG_IGN);
    installCrashShield();
    std::lock_guard<std::mutex> lock(s_coreMutex);
    clearVideoBuffers();
    return switchCoreInternal("builtin") ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_unloadCore(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    std::lock_guard<std::mutex> lock(s_coreMutex);
    unloadActiveCoreInternal(true);
    s_loadedSystem.clear();
    s_loadedFilename.clear();
    s_romCrc32 = 0;
    s_coreFps.store(60.0, std::memory_order_relaxed);
    s_romTitle = "SF-EMU Standby";
    LOGI("Active Libretro core completely unloaded and memory trimmed");
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_destroyHwGlResources(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (eglGetCurrentContext() != EGL_NO_CONTEXT) {
        hwDestroyGlObjects();
    }
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setNdsSavePath(JNIEnv *env, jobject thiz, jstring jpath) {
    (void)thiz;
    if (jpath) {
        const char* str = env->GetStringUTFChars(jpath, nullptr);
        if (str) {
            s_pendingNdsSavePath = str;
            env->ReleaseStringUTFChars(jpath, str);
            LOGI("Pending melonDS save path set to: %s", s_pendingNdsSavePath.c_str());
        }
    } else {
        s_pendingNdsSavePath.clear();
    }
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setSystemDir(JNIEnv *env, jobject thiz, jstring jdir) {
    if (jdir) {
        const char* str = env->GetStringUTFChars(jdir, nullptr);
        if (str) {
            s_systemDir = str;
            env->ReleaseStringUTFChars(jdir, str);
            LOGI("System directory set to: %s", s_systemDir.c_str());
        }
    }
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setCore(JNIEnv *env, jobject thiz, jstring jcore_path) {
#if defined(__aarch64__)
    mallopt(M_BIONIC_SET_HEAP_TAGGING_LEVEL, M_HEAP_TAGGING_LEVEL_NONE);
#endif
    std::lock_guard<std::mutex> lock(s_coreMutex);
    clearCoreMemoryDescriptors();
    std::string path;
    if (jcore_path) {
        const char* str = env->GetStringUTFChars(jcore_path, nullptr);
        if (str) {
            path = str;
            env->ReleaseStringUTFChars(jcore_path, str);
        }
    }
    return switchCoreInternal(path) ? JNI_TRUE : JNI_FALSE;
}



JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_loadRom(
    JNIEnv *env, jobject thiz,
    jbyteArray rom_bytes, jstring jfilename, jstring jsystem_name
) {
    jsize len = env->GetArrayLength(rom_bytes);
    if (len <= 0) {
        LOGE("Empty ROM byte array provided");
        return JNI_FALSE;
    }

    std::string filename = "game.rom";
    if (jfilename) {
        const char* fstr = env->GetStringUTFChars(jfilename, nullptr);
        if (fstr) {
            filename = fstr;
            env->ReleaseStringUTFChars(jfilename, fstr);
        }
    }

    std::string systemName = "snes";
    if (jsystem_name) {
        const char* sstr = env->GetStringUTFChars(jsystem_name, nullptr);
        if (sstr) {
            systemName = sstr;
            env->ReleaseStringUTFChars(jsystem_name, sstr);
        }
    }

    if (systemName == "nes") {
        if (filename.find(".nes") == std::string::npos && filename.find(".NES") == std::string::npos) {
            filename += ".nes";
        }
    }

    std::lock_guard<std::mutex> lock(s_coreMutex);

    s_romData.resize(len);
    env->GetByteArrayRegion(rom_bytes, 0, len, reinterpret_cast<jbyte*>(s_romData.data()));
    s_romCrc32 = calculate_crc32(s_romData.data(), len);

    s_loadedFilename = filename;
    s_loadedSystem = systemName;
    clearCoreMemoryDescriptors();

    if (s_isRomLoaded) {
        flushPendingSramToDisk();
        SAFE_NATIVE_EXEC({
            if (s_activeCore.handle && s_activeCore.unload_game) {
                s_activeCore.unload_game();
            } else {
                ::retro_unload_game();
            }
        }, {});
        s_isRomLoaded = false;
    }

    if (systemName == "n64" || s_loadedSystem == "n64" || systemName == "psx" || s_loadedSystem == "psx" || systemName == "nds" || s_loadedSystem == "nds" || systemName == "psp" || s_loadedSystem == "psp") {
        std::string currentCore = s_activeCore.loadedPath;
        unloadActiveCoreInternal();
        if (!currentCore.empty()) {
            switchCoreInternal(currentCore);
        }
    }

    clearVideoBuffers();

    // Reset audio ring buffer
    s_audioWriteHead.store(0, std::memory_order_seq_cst);
    s_audioReadHead.store(0, std::memory_order_seq_cst);
    s_audioMuted.store(false, std::memory_order_relaxed);

    std::string fullPath = filename;
    std::string tempRomPath;
    bool needFullPath = false;
    if (s_activeCore.handle) {
        typedef void (*get_sys_info_t)(struct retro_system_info*);
        auto getSysInfo = reinterpret_cast<get_sys_info_t>(dlsym(s_activeCore.handle, "retro_get_system_info"));
        if (getSysInfo) {
            struct retro_system_info sysInfo = {};
            getSysInfo(&sysInfo);
            needFullPath = sysInfo.need_fullpath;
        }
    }
    if (needFullPath || systemName == "nes" || systemName == "psx" || systemName == "n64" || systemName == "nds" ) {
        std::string ext = "";
        size_t dotPos = filename.find_last_of('.');
        if (dotPos != std::string::npos) {
            ext = filename.substr(dotPos);
        } else {
            ext = (systemName == "nes") ? ".nes" : (systemName == "psx" ? ".cue" : (systemName == "n64" ? ".z64" : (systemName == "nds" ? ".nds" : "")));
        }
        tempRomPath = s_systemDir + "/running_game" + ext;
        FILE* f = fopen(tempRomPath.c_str(), "wb");
        if (f) {
            fwrite(s_romData.data(), 1, s_romData.size(), f);
            fclose(f);
            fullPath = tempRomPath;
            LOGI("Wrote ROM to temp file for core needing fullpath: %s (%zu bytes)", fullPath.c_str(), s_romData.size());
        }
    }

    if (systemName == "nds" || s_loadedSystem == "nds") {
        typedef void (*set_id_fn)(int);
        auto setId = (set_id_fn)dlsym(s_activeCore.handle, "melonds_set_instance_id");
        if (setId) {
            setId(0);
            LOGI("Explicitly assigned melonDS Instance ID 0 to P1 before load_game");
        }
        if (!s_pendingNdsSavePath.empty()) {
            typedef void (*set_save_fn)(const char*);
            auto setSave = (set_save_fn)dlsym(s_activeCore.handle, "melonds_set_save_path");
            if (setSave) {
                setSave(s_pendingNdsSavePath.c_str());
                LOGI("Assigned melonDS explicit save path (loadRom): %s", s_pendingNdsSavePath.c_str());
            }
        }
        typedef void (*set_bridge_fn)(int (*)(int, const uint8_t*, int), int (*)(int, uint8_t*, int), void (*)(),
                              void (*)(int, bool, uint16_t, bool), bool (*)(int, uint16_t), bool (*)(int), bool (*)());
        auto setBridge = (set_bridge_fn)dlsym(s_activeCore.handle, "melonds_set_mp_bridge");
        if (setBridge) {
            setBridge(sf_mp_send, sf_mp_recv, sf_mp_sync_slice, sf_mp_update_wifi_state, sf_mp_can_peer_reply, sf_mp_has_pending_packets, sf_mp_is_link_active);
            LOGI("Connected mp_shared_bridge to P1 core (loadRom)");
        }
    }

    struct retro_game_info game {};
    game.path = fullPath.c_str();
    game.data = s_romData.data();
    game.size = s_romData.size();
    game.meta = nullptr;

    bool loaded = false;
    if (systemName == "n64") {
        syncTransferPakPathsToCore();
    }
    SAFE_NATIVE_EXEC({
        if (s_activeCore.handle && s_activeCore.load_game) {
            loaded = s_activeCore.load_game(&game);
        } else if (systemName == "snes" && s_activeCore.loadedPath == "builtin") {
            loaded = ::retro_load_game(&game);
        } else {
            LOGE("No suitable core loaded for system %s", systemName.c_str());
        }
    }, { loaded = false; });

    if (!loaded) {
        LOGE("load_game failed for ROM (size %d bytes)", static_cast<int>(len));
        return JNI_FALSE;
    }

    s_isRomLoaded = true;
    setAllVariablesUpdated();

    if (s_activeCore.handle && s_activeCore.set_controller_port_device) {
        SAFE_NATIVE_EXEC({
            for (unsigned p = 0; p < 4; ++p) {
                s_activeCore.set_controller_port_device(p, RETRO_DEVICE_JOYPAD);
            }
        }, {});
    }
    if (s_activeCore.loadedPath == "builtin" || s_loadedSystem == "snes") {
        for (unsigned p = 0; p < 2; ++p) {
            ::retro_set_controller_port_device(p, RETRO_DEVICE_JOYPAD);
        }
    }

    // Retrieve AV info if supported
    struct retro_system_av_info avInfo {};
    SAFE_NATIVE_EXEC({
        if (s_activeCore.handle && s_activeCore.get_system_av_info) {
            s_activeCore.get_system_av_info(&avInfo);
        } else {
            ::retro_get_system_av_info(&avInfo);
        }
    }, {});

    if (avInfo.geometry.base_width > 0 && avInfo.geometry.base_height > 0) {
        s_videoWidth = (avInfo.geometry.base_width > MAX_CORE_WIDTH) ? MAX_CORE_WIDTH : avInfo.geometry.base_width;
        s_videoHeight = (avInfo.geometry.base_height > MAX_CORE_HEIGHT) ? MAX_CORE_HEIGHT : avInfo.geometry.base_height;
    }
    if (avInfo.timing.sample_rate > 8000.0) {
        s_sampleRate = avInfo.timing.sample_rate;
    }
    if (avInfo.timing.fps >= 20.0 && avInfo.timing.fps <= 120.0) {
        s_coreFps.store(avInfo.timing.fps, std::memory_order_relaxed);
    } else {
        s_coreFps.store(60.0, std::memory_order_relaxed);
    }
    if (s_hwRenderEnabled.load()) {
        unsigned mw = std::max(avInfo.geometry.max_width, avInfo.geometry.base_width);
        unsigned mh = std::max(avInfo.geometry.max_height, avInfo.geometry.base_height);
        if (systemName == "psp") {
            int rf = s_pspResolutionFactor.load(std::memory_order_relaxed);
            if (rf < 1) rf = 1;
            if (rf > 3) rf = 3;
            mw = std::max(mw, 480u * static_cast<unsigned>(rf));
            mh = std::max(mh, 272u * static_cast<unsigned>(rf));
        }
        s_hwMaxW = std::min<unsigned>(mw ? mw : 640, MAX_CORE_WIDTH);
        s_hwMaxH = std::min<unsigned>(mh ? mh : 480, MAX_CORE_HEIGHT);
        LOGI("HW render: geometria max %ux%u", s_hwMaxW, s_hwMaxH);
    }

    // Parse ROM title
    s_romTitle = "";
    if (systemName == "snes") {
        size_t copierOffset = (len % 1024 == 512 && s_romData.size() > 512) ? 512 : 0;
        auto extractTitle = [&](size_t offset) -> std::string {
            if (s_romData.size() < offset + copierOffset + 21) return "";
            std::string res;
            for (size_t i = 0; i < 21; ++i) {
                uint8_t c = s_romData[offset + copierOffset + i];
                if (c >= 32 && c <= 126) res.push_back(static_cast<char>(c));
                else if (c == 0) break;
                else res.push_back(' ');
            }
            while (!res.empty() && res.back() == ' ') res.pop_back();
            return res;
        };

        std::string loTitle = extractTitle(0x7FC0);
        std::string hiTitle = extractTitle(0xFFC0);
        auto countAlnum = [](const std::string& s) {
            int cnt = 0;
            for (char c : s) if (isalnum(static_cast<unsigned char>(c))) cnt++;
            return cnt;
        };
        s_romTitle = (countAlnum(hiTitle) > countAlnum(loTitle)) ? hiTitle : loTitle;
    } else if (systemName == "gb" && s_romData.size() >= 0x144) {
        std::string gbTitle;
        for (size_t i = 0x134; i <= 0x142; ++i) {
            char c = static_cast<char>(s_romData[i]);
            if (c >= 32 && c <= 126) gbTitle.push_back(c);
            else break;
        }
        while (!gbTitle.empty() && gbTitle.back() == ' ') gbTitle.pop_back();
        if (!gbTitle.empty()) s_romTitle = gbTitle;
    } else if (systemName == "gba" && s_romData.size() >= 0x0AC) {
        std::string gbaTitle;
        for (size_t i = 0xA0; i <= 0xAB; ++i) {
            char c = static_cast<char>(s_romData[i]);
            if (c >= 32 && c <= 126) gbaTitle.push_back(c);
            else break;
        }
        while (!gbaTitle.empty() && gbaTitle.back() == ' ') gbaTitle.pop_back();
        if (!gbaTitle.empty()) s_romTitle = gbaTitle;
    } else if (systemName == "nds" && s_romData.size() >= 0x010) {
        std::string ndsTitle;
        for (size_t i = 0x000; i < 0x00C; ++i) {
            char c = static_cast<char>(s_romData[i]);
            if (c >= 32 && c <= 126) ndsTitle.push_back(c);
            else break;
        }
        while (!ndsTitle.empty() && ndsTitle.back() == ' ') ndsTitle.pop_back();
        if (!ndsTitle.empty()) s_romTitle = ndsTitle;
    }

    if (s_romTitle.empty()) {
        size_t dot = filename.find_last_of('.');
        s_romTitle = (dot != std::string::npos) ? filename.substr(0, dot) : filename;
    }

    s_p1HasSavedGame = false;
    s_p1LoadedFromDisk = false;
    s_p1InitialChecksum = 0;
    s_p1LastSavedChecksum = 0;
    s_p1DebounceLastCrc = 0;
    s_p1LastModifiedFrame = 0;
    s_p1SramDirty = false;
    s_p1PendingNdsLoad = false;
    s_p1PendingNdsPath.clear();
    s_p1SavePath.clear();
    s_p2HasSavedGame = false;
    s_p2LoadedFromDisk = false;
    s_p2InitialChecksum = 0;
    s_p2LastSavedChecksum = 0;
    s_p2DebounceLastCrc = 0;
    s_p2LastModifiedFrame = 0;
    s_p2SramDirty = false;
    s_p2SavePath.clear();
    s_dirtySramMask.store(0);

    LOGI("ROM loaded: Title=%s, System=%s, Res=%ux%u, AudioRate=%.0f, CRC32=0x%08X",
         s_romTitle.c_str(), systemName.c_str(), s_videoWidth, s_videoHeight, s_sampleRate, s_romCrc32);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_loadRomFile(
    JNIEnv *env, jobject thiz,
    jstring jfilepath, jstring jfilename, jstring jsystem_name
) {
    if (!jfilepath) {
        LOGE("loadRomFile: null file path provided");
        return JNI_FALSE;
    }

    const char* pstr = env->GetStringUTFChars(jfilepath, nullptr);
    std::string filePath = pstr ? pstr : "";
    if (pstr) env->ReleaseStringUTFChars(jfilepath, pstr);

    if (filePath.empty()) {
        LOGE("loadRomFile: empty file path provided");
        return JNI_FALSE;
    }

    std::string filename = "game.rom";
    if (jfilename) {
        const char* fstr = env->GetStringUTFChars(jfilename, nullptr);
        if (fstr) {
            filename = fstr;
            env->ReleaseStringUTFChars(jfilename, fstr);
        }
    }

    std::string systemName = "psx";
    if (jsystem_name) {
        const char* sstr = env->GetStringUTFChars(jsystem_name, nullptr);
        if (sstr) {
            systemName = sstr;
            env->ReleaseStringUTFChars(jsystem_name, sstr);
        }
    }

    std::lock_guard<std::mutex> lock(s_coreMutex);

    // Free any old in-memory rom data to reclaim RAM
    s_romData.clear();
    s_romData.shrink_to_fit();

    // Check file existence and get file size
    struct stat st;
    size_t fileSize = 0;
    if (stat(filePath.c_str(), &st) == 0) {
        fileSize = st.st_size;
    } else {
        LOGE("loadRomFile: Cannot stat file: %s", filePath.c_str());
        return JNI_FALSE;
    }

    // Fast CRC32 calculation from initial 128KB (inspecciona binario real si es un descriptor .cue)
    s_romCrc32 = 0;
    std::string dataPath = filePath;
    if (filePath.size() >= 4 && filePath.compare(filePath.size() - 4, 4, ".cue") == 0) {
        size_t lastSlash = filePath.find_last_of("/\\");
        std::string dir = (lastSlash != std::string::npos) ? filePath.substr(0, lastSlash + 1) : "";
        FILE* cueF = fopen(filePath.c_str(), "r");
        if (cueF) {
            char lineBuf[512];
            while (fgets(lineBuf, sizeof(lineBuf), cueF)) {
                char* p = strstr(lineBuf, "FILE \"");
                if (p) {
                    p += 6;
                    char* end = strchr(p, '"');
                    if (end) {
                        *end = '\0';
                        dataPath = dir + p;
                        break;
                    }
                }
            }
            fclose(cueF);
        }
    }

    FILE* f = fopen(dataPath.c_str(), "rb");
    if (f) {
        std::vector<uint8_t> head(131072);
        size_t n = fread(head.data(), 1, head.size(), f);
        fclose(f);
        if (n > 0) {
            s_romCrc32 = calculate_crc32(head.data(), n);
        }
    }

    // Mezclar hash del título o nombre para garantizar unicidad absoluta en cada juego
    if (!filename.empty()) {
        uint32_t titleHash = 0x811c9dc5;
        for (char c : filename) {
            titleHash ^= (uint8_t)c;
            titleHash *= 0x01000193;
        }
        if (s_romCrc32 != 0) {
            s_romCrc32 ^= titleHash;
        } else {
            s_romCrc32 = titleHash;
        }
    }

    if (s_romCrc32 == 0) {
        uint32_t h = 0x811c9dc5;
        for (char c : filename) {
            h ^= (uint8_t)c;
            h *= 0x01000193;
        }
        h ^= (uint32_t)fileSize;
        s_romCrc32 = h ? h : 1;
    }

    s_loadedFilename = filename;
    s_loadedSystem = systemName;
    clearCoreMemoryDescriptors();

    if (s_isRomLoaded) {
        flushPendingSramToDisk();
        SAFE_NATIVE_EXEC({
            if (s_activeCore.handle && s_activeCore.unload_game) {
                s_activeCore.unload_game();
            } else {
                ::retro_unload_game();
            }
        }, {});
        s_isRomLoaded = false;
    }

    if (systemName == "n64" || s_loadedSystem == "n64" || systemName == "psx" || s_loadedSystem == "psx" || systemName == "nds" || s_loadedSystem == "nds" || systemName == "psp" || s_loadedSystem == "psp") {
        std::string currentCore = s_activeCore.loadedPath;
        unloadActiveCoreInternal();
        if (!currentCore.empty()) {
            switchCoreInternal(currentCore);
        }
    }

    clearVideoBuffers();

    // Reset audio ring buffer
    s_audioWriteHead.store(0, std::memory_order_seq_cst);
    s_audioReadHead.store(0, std::memory_order_seq_cst);
    s_audioMuted.store(false, std::memory_order_relaxed);

    cleanupMmap();

    if (systemName == "nds" || s_loadedSystem == "nds") {
        typedef void (*set_id_fn)(int);
        auto setId = (set_id_fn)dlsym(s_activeCore.handle, "melonds_set_instance_id");
        if (setId) {
            setId(0);
            LOGI("Explicitly assigned melonDS Instance ID 0 to P1 before loadRomFile");
        }
        if (!s_pendingNdsSavePath.empty()) {
            typedef void (*set_save_fn)(const char*);
            auto setSave = (set_save_fn)dlsym(s_activeCore.handle, "melonds_set_save_path");
            if (setSave) {
                setSave(s_pendingNdsSavePath.c_str());
                LOGI("Assigned melonDS explicit save path (loadRomFile): %s", s_pendingNdsSavePath.c_str());
            }
        }
        typedef void (*set_bridge_fn)(int (*)(int, const uint8_t*, int), int (*)(int, uint8_t*, int), void (*)(),
                              void (*)(int, bool, uint16_t, bool), bool (*)(int, uint16_t), bool (*)(int), bool (*)());
        auto setBridge = (set_bridge_fn)dlsym(s_activeCore.handle, "melonds_set_mp_bridge");
        if (setBridge) {
            setBridge(sf_mp_send, sf_mp_recv, sf_mp_sync_slice, sf_mp_update_wifi_state, sf_mp_can_peer_reply, sf_mp_has_pending_packets, sf_mp_is_link_active);
            LOGI("Connected mp_shared_bridge to P1 core (loadRomFile)");
        }
    }

    struct retro_game_info game {};
    game.path = filePath.c_str();
    game.data = nullptr;
    game.size = fileSize;
    game.meta = nullptr;

    // Memory-map the file for ROM-based cores (N64, etc.), NOT huge disc images (PSP/PSX)
    if (fileSize > 0 && systemName != "psp" && systemName != "psx") {
        int fd = open(filePath.c_str(), O_RDONLY);
        if (fd >= 0) {
            void* m = mmap(nullptr, fileSize, PROT_READ | PROT_WRITE, MAP_PRIVATE, fd, 0);
            close(fd);
            if (m != MAP_FAILED) {
                s_mmapData = m;
                s_mmapSize = fileSize;
                game.data = s_mmapData;
                LOGI("loadRomFile: memory-mapped %zu bytes (MAP_PRIVATE/RW) at %p for %s", fileSize, s_mmapData, filePath.c_str());
            } else {
                LOGE("loadRomFile: mmap failed errno=%d (%s)", errno, strerror(errno));
            }
        }
    }

    bool loaded = false;
    if (systemName == "n64") {
        syncTransferPakPathsToCore();
    }
    SAFE_NATIVE_EXEC({
        if (s_activeCore.handle && s_activeCore.load_game) {
            loaded = s_activeCore.load_game(&game);
        } else if (systemName == "snes" && s_activeCore.loadedPath == "builtin") {
            loaded = ::retro_load_game(&game);
        } else {
            LOGE("No suitable core loaded for system %s in loadRomFile", systemName.c_str());
        }
    }, { loaded = false; });

    if (!loaded) {
        LOGE("loadRomFile failed for path %s (size %zu bytes)", filePath.c_str(), fileSize);
        cleanupMmap();
        return JNI_FALSE;
    }

    s_isRomLoaded = true;
    setAllVariablesUpdated();

    if (s_activeCore.handle && s_activeCore.set_controller_port_device) {
        SAFE_NATIVE_EXEC({
            for (unsigned p = 0; p < 4; ++p) {
                s_activeCore.set_controller_port_device(p, RETRO_DEVICE_JOYPAD);
            }
        }, {});
    }
    if (s_activeCore.loadedPath == "builtin" || s_loadedSystem == "snes") {
        for (unsigned p = 0; p < 2; ++p) {
            ::retro_set_controller_port_device(p, RETRO_DEVICE_JOYPAD);
        }
    }

    // Retrieve AV info if supported
    struct retro_system_av_info avInfo {};
    SAFE_NATIVE_EXEC({
        if (s_activeCore.handle && s_activeCore.get_system_av_info) {
            s_activeCore.get_system_av_info(&avInfo);
        } else {
            ::retro_get_system_av_info(&avInfo);
        }
    }, {});

    if (avInfo.geometry.base_width > 0 && avInfo.geometry.base_height > 0) {
        s_videoWidth = (avInfo.geometry.base_width > MAX_CORE_WIDTH) ? MAX_CORE_WIDTH : avInfo.geometry.base_width;
        s_videoHeight = (avInfo.geometry.base_height > MAX_CORE_HEIGHT) ? MAX_CORE_HEIGHT : avInfo.geometry.base_height;
    }
    if (avInfo.timing.sample_rate > 8000.0) {
        s_sampleRate = avInfo.timing.sample_rate;
    }
    if (avInfo.timing.fps >= 20.0 && avInfo.timing.fps <= 120.0) {
        s_coreFps.store(avInfo.timing.fps, std::memory_order_relaxed);
    } else {
        s_coreFps.store(60.0, std::memory_order_relaxed);
    }
    if (s_hwRenderEnabled.load()) {
        unsigned mw = std::max(avInfo.geometry.max_width, avInfo.geometry.base_width);
        unsigned mh = std::max(avInfo.geometry.max_height, avInfo.geometry.base_height);
        if (systemName == "psp") {
            int rf = s_pspResolutionFactor.load(std::memory_order_relaxed);
            if (rf < 1) rf = 1;
            if (rf > 3) rf = 3;
            mw = std::max(mw, 480u * static_cast<unsigned>(rf));
            mh = std::max(mh, 272u * static_cast<unsigned>(rf));
        }
        s_hwMaxW = std::min<unsigned>(mw ? mw : 640, MAX_CORE_WIDTH);
        s_hwMaxH = std::min<unsigned>(mh ? mh : 480, MAX_CORE_HEIGHT);
        LOGI("HW render: geometria max %ux%u", s_hwMaxW, s_hwMaxH);
    }

    size_t dot = filename.find_last_of('.');
    s_romTitle = (dot != std::string::npos) ? filename.substr(0, dot) : filename;

    if (systemName == "nds" && s_mmapData && fileSize >= 16) {
        const uint8_t* mbytes = static_cast<const uint8_t*>(s_mmapData);
        std::string ndsTitle;
        for (size_t i = 0x000; i < 0x00C; ++i) {
            char c = static_cast<char>(mbytes[i]);
            if (c >= 32 && c <= 126) ndsTitle.push_back(c);
            else break;
        }
        while (!ndsTitle.empty() && ndsTitle.back() == ' ') ndsTitle.pop_back();
        if (!ndsTitle.empty()) s_romTitle = ndsTitle;
    }

    s_p1HasSavedGame = false;
    s_p1LoadedFromDisk = false;
    s_p1InitialChecksum = 0;
    s_p1LastSavedChecksum = 0;
    s_p1DebounceLastCrc = 0;
    s_p1LastModifiedFrame = 0;
    s_p1SramDirty = false;
    s_p1PendingNdsLoad = false;
    s_p1PendingNdsPath.clear();
    s_p1SavePath.clear();
    s_p2HasSavedGame = false;
    s_p2LoadedFromDisk = false;
    s_p2InitialChecksum = 0;
    s_p2LastSavedChecksum = 0;
    s_p2DebounceLastCrc = 0;
    s_p2LastModifiedFrame = 0;
    s_p2SramDirty = false;
    s_p2SavePath.clear();
    s_dirtySramMask.store(0);

    LOGI("loadRomFile SUCCESS: Title=%s, System=%s, Res=%ux%u, AudioRate=%.0f, Path=%s",
         s_romTitle.c_str(), systemName.c_str(), s_videoWidth, s_videoHeight, s_sampleRate, filePath.c_str());
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_stepFrame(JNIEnv *env, jobject thiz, jint pad1_mask, jint pad2_mask, jint pad3_mask, jint pad4_mask) {
    s_currentPad1.store(pad1_mask, std::memory_order_relaxed);
    s_currentPad2.store(pad2_mask, std::memory_order_relaxed);
    s_currentPad3.store(pad3_mask, std::memory_order_relaxed);
    s_currentPad4.store(pad4_mask, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setAnalogStick(JNIEnv *env, jobject thiz, jint port, jfloat x, jfloat y) {
    if (port < 0 || port >= 4) return;
    float cx = std::max(-1.0f, std::min(1.0f, (float)x));
    float cy = std::max(-1.0f, std::min(1.0f, (float)y));
    int16_t ix = (int16_t)(cx * 32767.0f);
    int16_t iy = (int16_t)(cy * 32767.0f);
    s_analogX[port].store(ix, std::memory_order_relaxed);
    s_analogY[port].store(iy, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setRightAnalogStick(JNIEnv *env, jobject thiz, jint port, jfloat x, jfloat y) {
    if (port < 0 || port >= 4) return;
    float cx = std::max(-1.0f, std::min(1.0f, (float)x));
    float cy = std::max(-1.0f, std::min(1.0f, (float)y));
    int16_t ix = (int16_t)(cx * 32767.0f);
    int16_t iy = (int16_t)(cy * 32767.0f);
    s_analogX_r[port].store(ix, std::memory_order_relaxed);
    s_analogY_r[port].store(iy, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setLinkPlayerCount(JNIEnv *env, jobject thiz, jint count) {
    s_linkPlayerCount.store((count == 4) ? 4 : 2, std::memory_order_release);
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getLinkPlayerCount(JNIEnv *env, jobject thiz) {
    return s_linkPlayerCount.load(std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setIsLandscape(JNIEnv *env, jobject thiz, jboolean isLandscape) {
    s_isLandscape.store(isLandscape, std::memory_order_release);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setLinkFocusedPlayer(JNIEnv *env, jobject thiz, jint playerIndex) {
    if (playerIndex < 0) playerIndex = 0;
    if (playerIndex > 3) playerIndex = 3;
    s_linkFocusedPlayer.store(playerIndex, std::memory_order_release);
    s_quadFocusedPlayer.store(playerIndex, std::memory_order_release);
    s_activeScreen.store(playerIndex, std::memory_order_release);
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getLinkFocusedPlayer(JNIEnv *env, jobject thiz) {
    return s_linkFocusedPlayer.load(std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setQuadScreenFocusedPlayer(JNIEnv *env, jobject thiz, jint playerIndex) {
    if (playerIndex >= 0 && playerIndex <= 3) {
        s_linkFocusedPlayer.store(playerIndex, std::memory_order_release);
    }
    s_quadFocusedPlayer.store(playerIndex, std::memory_order_release);
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getQuadScreenFocusedPlayer(JNIEnv *env, jobject thiz) {
    return s_quadFocusedPlayer.load(std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setFastForwardActive(JNIEnv *env, jobject thiz, jboolean active) {
    s_fastForwardActive.store(active, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_stepFrameSkipVideo(JNIEnv *env, jobject thiz, jboolean skipAudio) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isRomLoaded) return;
    if (s_isLinkActive.load(std::memory_order_relaxed) ||
        s_isWirelessMode.load(std::memory_order_relaxed) ||
        s_gbWirelessRole.load(std::memory_order_relaxed) != 0) {
        return;
    }

    const bool hw = s_hwRenderEnabled.load(std::memory_order_relaxed);
    if (hw && !hwEnsureContext()) return;

    s_skipVideoFrame.store(true, std::memory_order_relaxed);
    s_skipAudioFrame.store(skipAudio, std::memory_order_relaxed);
    SAFE_NATIVE_EXEC({
        if (s_activeCore.handle && s_activeCore.run) {
            s_activeCore.run();
        } else {
            ::retro_run();
        }
    }, {
        if (s_activeCore.handle && s_activeCore.reset) s_activeCore.reset();
        else ::retro_reset();
    });
    s_skipVideoFrame.store(false, std::memory_order_relaxed);
    s_skipAudioFrame.store(false, std::memory_order_relaxed);

    s_globalEmulationFrames++;
    checkGbPrinterAutoFlush();
    if (hw) {
        hwRestoreFrontendState();
    }
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getVideoFrame(JNIEnv *env, jobject thiz, jobject direct_buffer) {
    void* bufferAddress = env->GetDirectBufferAddress(direct_buffer);
    if (!bufferAddress) return;

#if defined(__linux__) && defined(__aarch64__)
    static thread_local bool s_affinityP1Set = false;
    if (!s_affinityP1Set) {
        s_affinityP1Set = true;
        nice(-4);
        long ncpus = sysconf(_SC_NPROCESSORS_CONF);
        if (ncpus >= 8) {
            cpu_set_t cpuset;
            CPU_ZERO(&cpuset);
            for (int i = 4; i < std::min(ncpus, 8L); i++) CPU_SET(i, &cpuset);
            sched_setaffinity(0, sizeof(cpu_set_t), &cpuset);
        }
    }
#endif

    {
        std::lock_guard<std::mutex> lock(s_coreMutex);
        if (!s_isRomLoaded) {
            std::memset(bufferAddress, 0, s_videoWidth * s_videoHeight * sizeof(uint32_t));
            return;
        }

        const bool hw = s_hwRenderEnabled.load(std::memory_order_relaxed);
        if (hw && !hwEnsureContext()) return;

        bool isGbBackgroundLink = (s_loadedSystem == "gb") &&
                                  (s_isLinkActive.load(std::memory_order_relaxed) ||
                                   s_gbWirelessRole.load(std::memory_order_relaxed) != 0);

        if (isGbBackgroundLink) {
            static int s_optCheck = 0;
            if (++s_optCheck % 60 == 1) {
                optimizeLinkSockets();
            }
        } else {
            SAFE_NATIVE_EXEC({
                if (s_isLinkActive.load(std::memory_order_relaxed) && s_loadedSystem == "nds") {
                    static uint64_t s_p1FrameCount = 0;
                    static auto s_lastFpsTime = std::chrono::steady_clock::now();
                    s_p1FrameCount++;

                    auto t0 = std::chrono::steady_clock::now();
                    s_p2Worker.beginFrame();
                    if (s_activeCore.handle && s_activeCore.run) {
                        s_activeCore.run();
                    } else {
                        ::retro_run();
                    }
                    auto t1 = std::chrono::steady_clock::now();
                    s_p2Worker.waitFrame();
                    auto t2 = std::chrono::steady_clock::now();

                    auto p1RunUs = std::chrono::duration_cast<std::chrono::microseconds>(t1 - t0).count();
                    auto p2WaitUs = std::chrono::duration_cast<std::chrono::microseconds>(t2 - t1).count();

                    if (std::chrono::duration_cast<std::chrono::milliseconds>(t2 - s_lastFpsTime).count() >= 1000) {
                        s_lastFpsTime = t2;
                        LOGI("FRAME SYNC METRICS: P1_Frames=%llu, P1_RunUs=%lld, P2_WaitUs=%lld",
                             (unsigned long long)s_p1FrameCount, (long long)p1RunUs, (long long)p2WaitUs);
                    }
                } else {
                    if (s_activeCore.handle && s_activeCore.run) {
                        s_activeCore.run();
                    } else {
                        ::retro_run();
                    }
                }
            }, {
                if (s_activeCore.handle && s_activeCore.reset) s_activeCore.reset();
                else ::retro_reset();
            });
        }
        s_globalEmulationFrames++;
        checkGbPrinterAutoFlush();
        if (s_p1PendingNdsLoad) {
            void* sram = (s_activeCore.handle && s_activeCore.get_memory_data)
                         ? s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM) : ::retro_get_memory_data(RETRO_MEMORY_SAVE_RAM);
            size_t size = (s_activeCore.handle && s_activeCore.get_memory_size)
                          ? s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM) : ::retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);
            if (sram && size > 0 && !s_p1PendingNdsPath.empty()) {
                FILE* f = fopen(s_p1PendingNdsPath.c_str(), "rb");
                if (f) {
                    fseek(f, 0, SEEK_END);
                    long fsize = ftell(f);
                    fseek(f, 0, SEEK_SET);
                    if (fsize > 0) {
                        std::vector<uint8_t> tempBuf(fsize);
                        size_t readCount = fread(tempBuf.data(), 1, fsize, f);
                        if (readCount > 0 && isSramBufferNonEmpty(tempBuf.data(), readCount)) {
                            size_t toRead = (readCount < size) ? readCount : size;
                            memcpy(sram, tempBuf.data(), toRead);
                            s_p1HasSavedGame = true;
                            s_p1InitialChecksum = calculate_crc32((const uint8_t*)sram, size);
                            s_p1LastSavedChecksum = s_p1InitialChecksum;
                            s_p1DebounceLastCrc = s_p1InitialChecksum;
                            s_p1SramDirty = false;
                            LOGI("Post-frame-1 SRAM injection successful: loaded %zu bytes from %s", toRead, s_p1PendingNdsPath.c_str());
                        }
                    }
                    fclose(f);
                }
                s_p1PendingNdsLoad = false;
            }
        }
        if (!isGbBackgroundLink) {
            checkSramModifications();
        }

        if (hw) {
            hwRestoreFrontendState();
            // Lectura del FBO estrictamente bajo demanda (captura de miniaturas/save-states)
            // para evitar bloqueos de pipeline GPU (~10-30 ms) durante gameplay normal.
            if (s_hwReadbackState.load(std::memory_order_acquire) == 1) {
                hwReadbackToVideoBuffer();
                hwRestoreFrontendState();
                s_hwReadbackState.store(2, std::memory_order_release);
            }
            return; // GLRenderer muestrea directamente la textura del FBO (sin memcpy ni subida)
        }
    }

    if (s_loadedSystem == "gba" && s_isLinkActive.load(std::memory_order_relaxed)) {
        std::memcpy(bufferAddress, s_videoBuffer, s_videoWidth * s_videoHeight * sizeof(uint32_t));
        return;
    }
    int activeScr = s_activeScreen.load(std::memory_order_relaxed);
    if (activeScr == 1 && s_isLinkActive.load(std::memory_order_relaxed) && s_loadedSystem != "nds") {
        std::memcpy(bufferAddress, s_videoBufferP2, s_videoWidthP2 * s_videoHeightP2 * sizeof(uint32_t));
    } else {
        std::memcpy(bufferAddress, s_videoBuffer, s_videoWidth * s_videoHeight * sizeof(uint32_t));
    }
}

// --- HW render: información para GLRenderer ---
// out = [textureId, frameW, frameH, fboW, fboH, bottomLeftOrigin]; devuelve false si el core no usa HW render
JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getHwFrameInfo(JNIEnv *env, jobject thiz, jintArray out_info) {
    if (!s_hwRenderEnabled.load(std::memory_order_relaxed) || !s_hwTex || !s_hwContextReady) return JNI_FALSE;
    jint info[6] = {
        static_cast<jint>(s_hwTex), static_cast<jint>(s_videoWidth), static_cast<jint>(s_videoHeight),
        static_cast<jint>(s_hwFboW), static_cast<jint>(s_hwFboH),
        static_cast<jint>(s_hwCallback.bottom_left_origin ? 1 : 0)
    };
    env->SetIntArrayRegion(out_info, 0, 6, info);
    return JNI_TRUE;
}

// Llamar desde GLRenderer.onSurfaceCreated: un contexto EGL nuevo invalida el FBO y requiere context_reset
JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_notifyGlContextCreated(JNIEnv *env, jobject thiz) {
    s_hwContextLost.store(true);
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getVideoWidth(JNIEnv *env, jobject thiz) {
    if (s_loadedSystem == "gba" && s_isLinkActive.load(std::memory_order_relaxed)) {
        return static_cast<jint>(s_videoWidth);
    }
    int activeScr = s_activeScreen.load(std::memory_order_relaxed);
    if (activeScr == 1 && s_isLinkActive.load(std::memory_order_relaxed) && s_loadedSystem != "nds") {
        return static_cast<jint>(s_videoWidthP2);
    }
    return static_cast<jint>(s_videoWidth);
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getVideoHeight(JNIEnv *env, jobject thiz) {
    if (s_loadedSystem == "gba" && s_isLinkActive.load(std::memory_order_relaxed)) {
        return static_cast<jint>(s_videoHeight);
    }
    int activeScr = s_activeScreen.load(std::memory_order_relaxed);
    if (activeScr == 1 && s_isLinkActive.load(std::memory_order_relaxed) && s_loadedSystem != "nds") {
        return static_cast<jint>(s_videoHeightP2);
    }
    return static_cast<jint>(s_videoHeight);
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getAudioSampleRate(JNIEnv *env, jobject thiz) {
    return static_cast<jint>(s_sampleRate);
}

JNIEXPORT jdouble JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getCoreFps(JNIEnv *env, jobject thiz) {
    return static_cast<jdouble>(s_coreFps.load(std::memory_order_relaxed));
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_pullAudio(JNIEnv *env, jobject thiz, jshortArray out_buffer, jint max_samples) {
    (void)thiz;
    if (!out_buffer || max_samples < 2) return 0;
    if (s_audioSmootherResetReq.exchange(false, std::memory_order_acq_rel)) {
        s_audioFracPos = 0.0;
        s_audioRateRatio = 1.0;
        s_audioLastL = 0;
        s_audioLastR = 0;
        s_audioWasUnderrun = true;
        s_audioFadeInFrames = 0;
        s_audioOverflowFadeFrames = 0;
    }
    if (!s_isRomLoaded) {
        return 0;
    }

    jint capped = (max_samples > 2048) ? 2048 : max_samples;
    size_t outFrames = static_cast<size_t>(capped / 2);
    if (outFrames == 0) return 0;

    jshort temp[2048];
    const double sr = (s_sampleRate >= 8000.0 && s_sampleRate <= 192000.0) ? s_sampleRate : 44100.0;
    size_t targetFrames = static_cast<size_t>(std::clamp(sr * 0.055, 1024.0, 3200.0));

    size_t w = s_audioWriteHead.load(std::memory_order_acquire) & ~static_cast<size_t>(1);
    size_t r = s_audioReadHead.load(std::memory_order_relaxed) & ~static_cast<size_t>(1);
    if (r > w) {
        r = w;
        s_audioReadHead.store(r, std::memory_order_release);
    }

    size_t availFrames = (w >= r) ? ((w - r) / 2) : 0;

    // Overflow con crossfade suave (sin clic metálico)
    if (availFrames > targetFrames * 3) {
        r = w - (targetFrames * 2) * 2;
        s_audioFracPos = 0.0;
        s_audioOverflowFadeFrames = 32;
        availFrames = (w - r) / 2;
    }

    // Underrun severo: emitir rampa lineal anti-pop hacia silencio en vez de cortar en seco
    if (availFrames < 4) {
        size_t emitFrames = std::min<size_t>(outFrames, 256);
        int16_t startL = s_audioLastL;
        int16_t startR = s_audioLastR;
        bool needRamp = (startL != 0 || startR != 0);
        for (size_t i = 0; i < emitFrames; ++i) {
            if (needRamp && i < 64) {
                float gain = 1.0f - (static_cast<float>(i + 1) / 64.0f);
                temp[i * 2] = static_cast<int16_t>(startL * gain);
                temp[i * 2 + 1] = static_cast<int16_t>(startR * gain);
            } else {
                temp[i * 2] = 0;
                temp[i * 2 + 1] = 0;
            }
        }
        s_audioLastL = 0;
        s_audioLastR = 0;
        s_audioWasUnderrun = true;
        s_audioRateRatio = s_audioRateRatio * 0.90 + 0.85 * 0.10;
        env->SetShortArrayRegion(out_buffer, 0, static_cast<jsize>(emitFrames * 2), temp);
        return static_cast<jint>(emitFrames * 2);
    }

    // Control Dinámico de Tasa (DRC) + estiramiento adaptativo suave (rango [0.82, 1.12])
    double err = (static_cast<double>(availFrames) - static_cast<double>(targetFrames)) / static_cast<double>(targetFrames);
    err = std::clamp(err, -1.0, 1.0);
    double desiredRatio = (err < 0.0) ? (1.0 + err * 0.18) : (1.0 + err * 0.12);
    s_audioRateRatio = s_audioRateRatio * 0.92 + desiredRatio * 0.08;

    if (s_audioWasUnderrun) {
        s_audioFadeInFrames = 64;
        s_audioWasUnderrun = false;
    }

    const int16_t fadeBaseL = s_audioLastL;
    const int16_t fadeBaseR = s_audioLastR;
    int16_t outL = fadeBaseL;
    int16_t outR = fadeBaseR;
    bool hitTailUnderrun = false;
    int tailRampIdx = 0;
    int16_t tailStartL = 0;
    int16_t tailStartR = 0;

    for (size_t i = 0; i < outFrames; ++i) {
        if (!hitTailUnderrun) {
            size_t avail = (w >= r) ? ((w - r) / 2) : 0;
            size_t wholePos = static_cast<size_t>(s_audioFracPos);
            if (wholePos + 1 < avail) {
                double frac = s_audioFracPos - static_cast<double>(wholePos);
                size_t idx0 = (r + wholePos * 2) & (AUDIO_BUFFER_SIZE - 1);
                size_t idx1 = (r + (wholePos + 1) * 2) & (AUDIO_BUFFER_SIZE - 1);
                double l0 = static_cast<double>(s_audioRingBuffer[idx0]);
                double r0 = static_cast<double>(s_audioRingBuffer[(idx0 + 1) & (AUDIO_BUFFER_SIZE - 1)]);
                double l1 = static_cast<double>(s_audioRingBuffer[idx1]);
                double r1 = static_cast<double>(s_audioRingBuffer[(idx1 + 1) & (AUDIO_BUFFER_SIZE - 1)]);
                double l = l0 + (l1 - l0) * frac;
                double ri = r0 + (r1 - r0) * frac;

                if (s_audioFadeInFrames > 0) {
                    double mix = 1.0 - (static_cast<double>(s_audioFadeInFrames) / 64.0);
                    l = fadeBaseL + (l - fadeBaseL) * mix;
                    ri = fadeBaseR + (ri - fadeBaseR) * mix;
                    s_audioFadeInFrames--;
                } else if (s_audioOverflowFadeFrames > 0) {
                    double mix = 1.0 - (static_cast<double>(s_audioOverflowFadeFrames) / 32.0);
                    l = fadeBaseL + (l - fadeBaseL) * mix;
                    ri = fadeBaseR + (ri - fadeBaseR) * mix;
                    s_audioOverflowFadeFrames--;
                }

                outL = static_cast<int16_t>(std::clamp(l, -32768.0, 32767.0));
                outR = static_cast<int16_t>(std::clamp(ri, -32768.0, 32767.0));

                s_audioFracPos += s_audioRateRatio;
                if (s_audioFracPos >= 1.0) {
                    size_t advance = static_cast<size_t>(s_audioFracPos);
                    r += advance * 2;
                    s_audioFracPos -= static_cast<double>(advance);
                }
            } else {
                hitTailUnderrun = true;
                tailStartL = outL;
                tailStartR = outR;
                tailRampIdx = 0;
                s_audioWasUnderrun = true;
                s_audioFracPos = 0.0;
                r = w;
            }
        }
        if (hitTailUnderrun) {
            if (tailRampIdx < 64 && (tailStartL != 0 || tailStartR != 0)) {
                float gain = 1.0f - (static_cast<float>(++tailRampIdx) / 64.0f);
                outL = static_cast<int16_t>(tailStartL * gain);
                outR = static_cast<int16_t>(tailStartR * gain);
            } else {
                outL = 0;
                outR = 0;
            }
        }
        temp[i * 2] = outL;
        temp[i * 2 + 1] = outR;
    }

    s_audioLastL = outL;
    s_audioLastR = outR;
    s_audioReadHead.store(r, std::memory_order_release);

    env->SetShortArrayRegion(out_buffer, 0, static_cast<jsize>(outFrames * 2), temp);
    return static_cast<jint>(outFrames * 2);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setWirelessMode(JNIEnv *env, jobject thiz, jboolean enabled) {
    s_isWirelessMode.store(enabled == JNI_TRUE, std::memory_order_release);
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_isWirelessMode(JNIEnv *env, jobject thiz) {
    return s_isWirelessMode.load(std::memory_order_relaxed) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_reloadGbCoreForWireless(
    JNIEnv *env, jobject thiz, jint role, jstring jhost_ip) {
    signal(SIGPIPE, SIG_IGN);
    stopGbLinkWorkers();
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (role != 0) {
        s_gbPrinterEnabled.store(false, std::memory_order_release);
        detachGbPrinterSioDriver();
    }
    if (s_loadedSystem != "gb" || s_romData.empty() || !s_activeCore.run) {
        LOGE("reloadGbCoreForWireless: GB core not loaded or no ROM data");
        return JNI_FALSE;
    }

    s_gbWirelessRole.store(role, std::memory_order_release);
    if (role == 2 && jhost_ip != nullptr) {
        const char* ipStr = env->GetStringUTFChars(jhost_ip, nullptr);
        if (ipStr) {
            s_gbWirelessServerIp = ipStr;
            int o1 = 127, o2 = 0, o3 = 0, o4 = 1;
            sscanf(ipStr, "%d.%d.%d.%d", &o1, &o2, &o3, &o4);
            char padded[16];
            snprintf(padded, sizeof(padded), "%03d%03d%03d%03d", o1, o2, o3, o4);
            for (int i = 0; i < 12; ++i) {
                s_gbWirelessServerIpDigits[i] = std::string(1, padded[i]);
            }
            LOGI("Gambatte Wireless Client target IP: %s (digits: %s)", ipStr, padded);
            env->ReleaseStringUTFChars(jhost_ip, ipStr);
        }
    } else {
        s_gbWirelessServerIp = "127.0.0.1";
        const char* localDigits[12] = {"1","2","7","0","0","0","0","0","0","0","0","1"};
        for (int i = 0; i < 12; ++i) s_gbWirelessServerIpDigits[i] = localDigits[i];
    }

    setAllVariablesUpdated();

    if (s_activeCore.unload_game && s_activeCore.load_game) {
        std::vector<uint8_t> p1State;
        if (s_activeCore.serialize && s_activeCore.serialize_size) {
            size_t sz = s_activeCore.serialize_size();
            if (sz > 0) {
                p1State.resize(sz);
                s_activeCore.serialize(p1State.data(), sz);
            }
        }
        std::vector<uint8_t> sramBackup;
        if (s_activeCore.get_memory_data && s_activeCore.get_memory_size) {
            void* sramPtr = s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM);
            size_t sramSz = s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM);
            if (sramPtr && sramSz > 0) {
                sramBackup.assign((const uint8_t*)sramPtr, (const uint8_t*)sramPtr + sramSz);
            }
        }

        s_activeCore.unload_game();
        struct retro_game_info p1Game = {};
        p1Game.path = s_loadedFilename.empty() ? "game.gb" : s_loadedFilename.c_str();
        p1Game.data = s_romData.data();
        p1Game.size = s_romData.size();
        if (s_activeCore.load_game(&p1Game)) {
            if (!p1State.empty() && s_activeCore.unserialize) {
                s_activeCore.unserialize(p1State.data(), p1State.size());
            }
            if (!sramBackup.empty() && s_activeCore.get_memory_data && s_activeCore.get_memory_size) {
                void* sramPtr = s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM);
                size_t sramSz = s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM);
                if (sramPtr && sramSz >= sramBackup.size()) {
                    memcpy(sramPtr, sramBackup.data(), sramBackup.size());
                }
            }
        }
    }

    if (role == 1 || role == 2) {
        s_linkWorkersShouldExit.store(false, std::memory_order_relaxed);
        s_linkEmulationPaused.store(false, std::memory_order_relaxed);
        s_p1WorkerThread = std::thread(p1WorkerLoop);
        optimizeLinkSockets();
        LOGI("Gambatte Wireless: Started background worker thread for role %d", role);
    }

    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getGbWirelessRole(JNIEnv *env, jobject thiz) {
    return s_gbWirelessRole.load(std::memory_order_relaxed);
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_pullAudioP2(JNIEnv *env, jobject thiz, jshortArray out_buffer, jint max_samples) {
    size_t w = s_audioWriteHeadP2.load(std::memory_order_acquire);
    size_t r = s_audioReadHeadP2.load(std::memory_order_relaxed);
    if (r > w) {
        r = w;
        s_audioReadHeadP2.store(r, std::memory_order_release);
        return 0;
    }
    if (w <= r) return 0;

    size_t available = w - r;
    if (available > 8192) {
        r = w - 4096;
        available = 4096;
    }

    size_t count = (available < static_cast<size_t>(max_samples)) ? available : static_cast<size_t>(max_samples);
    if (count == 0) return 0;

    jshort temp[2048];
    if (count > 2048) count = 2048;

    for (size_t i = 0; i < count; ++i) {
        temp[i] = s_audioRingBufferP2[(r + i) & (AUDIO_BUFFER_SIZE - 1)];
    }
    s_audioReadHeadP2.store(r + count, std::memory_order_release);

    env->SetShortArrayRegion(out_buffer, 0, count, temp);
    return static_cast<jint>(count);
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_saveState(JNIEnv *env, jobject thiz, jint slot) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isRomLoaded || slot < 0 || slot >= 10) return JNI_FALSE;

    size_t stateSize = (s_activeCore.handle && s_activeCore.serialize_size)
                       ? s_activeCore.serialize_size() : ::retro_serialize_size();
    if (stateSize == 0) return JNI_FALSE;

    s_saveStateSlots[slot].resize(stateSize);
    bool ok = (s_activeCore.handle && s_activeCore.serialize)
              ? s_activeCore.serialize(s_saveStateSlots[slot].data(), stateSize)
              : ::retro_serialize(s_saveStateSlots[slot].data(), stateSize);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_loadState(JNIEnv *env, jobject thiz, jint slot) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isRomLoaded || slot < 0 || slot >= 10) return JNI_FALSE;
    if (s_saveStateSlots[slot].empty()) return JNI_FALSE;

    bool ok = (s_activeCore.handle && s_activeCore.unserialize)
              ? s_activeCore.unserialize(s_saveStateSlots[slot].data(), s_saveStateSlots[slot].size())
              : ::retro_unserialize(s_saveStateSlots[slot].data(), s_saveStateSlots[slot].size());
    if (ok) setAllVariablesUpdated();
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_resetCore(JNIEnv *env, jobject thiz) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (s_isRomLoaded) {
        if (s_activeCore.handle && s_activeCore.reset) {
            s_activeCore.reset();
        } else {
            ::retro_reset();
        }
    }
}

JNIEXPORT jstring JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getRomTitle(JNIEnv *env, jobject thiz) {
    std::string safe;
    for (char c : s_romTitle) {
        unsigned char uc = static_cast<unsigned char>(c);
        if (uc >= 32 && uc <= 126) safe.push_back(c);
    }
    if (safe.empty()) safe = "Game";
    return env->NewStringUTF(safe.c_str());
}

JNIEXPORT jlong JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getRomCRC32(JNIEnv *env, jobject thiz) {
    return static_cast<jlong>(s_romCrc32);
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_isRomLoaded(JNIEnv *env, jobject thiz) {
    return s_isRomLoaded ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getFramePixels(JNIEnv *env, jobject thiz, jintArray out_pixels) {
    if (s_hwRenderEnabled.load()) {
        // Pedir una lectura del FBO al hilo GL y esperarla brevemente
        s_hwReadbackState.store(1);
        for (int i = 0; i < 20 && s_hwReadbackState.load() != 2; ++i) {
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
        s_hwReadbackState.store(0);
    }
    std::lock_guard<std::mutex> lock(s_coreMutex);
    jsize len = env->GetArrayLength(out_pixels);
    jsize toCopy = std::min(len, static_cast<jsize>(s_videoWidth * s_videoHeight));
    if (toCopy > 0) {
        env->SetIntArrayRegion(out_pixels, 0, toCopy, reinterpret_cast<const jint*>(s_videoBuffer));
    }
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_runHeadlessFrames(JNIEnv *env, jobject thiz, jint frame_count, jint pad1_mask) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isRomLoaded) return JNI_FALSE;
    const bool isHw = s_hwRenderEnabled.load(std::memory_order_relaxed);
    if (isHw) {
        EGLContext currentCtx = eglGetCurrentContext();
        if (currentCtx == EGL_NO_CONTEXT) return JNI_FALSE;
        if (!hwEnsureContext()) return JNI_FALSE;
    }
    s_audioMuted.store(true, std::memory_order_relaxed);
    s_currentPad1.store(pad1_mask, std::memory_order_relaxed);

    try {
        for (int i = 0; i < frame_count; ++i) {
            if (s_activeCore.handle && s_activeCore.run) {
                s_activeCore.run();
            } else {
                ::retro_run();
            }
        }
        if (isHw && s_hwFbo) {
            glBindFramebuffer(GL_FRAMEBUFFER, s_hwFbo);
            glReadPixels(0, 0, s_hwFboW, s_hwFboH, GL_RGBA, GL_UNSIGNED_BYTE, s_videoBuffer);
            s_videoWidth = s_hwFboW;
            s_videoHeight = s_hwFboH;
        }
    } catch (...) {
        LOGE("Exception caught in runHeadlessFrames");
    }
    s_audioMuted.store(false, std::memory_order_relaxed);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_hasVisualContent(JNIEnv *env, jobject thiz) {
    if (s_hwRenderEnabled.load(std::memory_order_relaxed)) {
        // Pedir una lectura bajo demanda del FBO al hilo GL antes de inspeccionar píxeles
        s_hwReadbackState.store(1, std::memory_order_release);
        for (int i = 0; i < 20 && s_hwReadbackState.load(std::memory_order_acquire) != 2; ++i) {
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
        s_hwReadbackState.store(0, std::memory_order_release);
    }
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isRomLoaded) return JNI_FALSE;
    int nonBlackCount = 0;
    const int total = s_videoWidth * s_videoHeight;
    for (int i = 0; i < total; i += 8) {
        uint32_t p = s_videoBuffer[i] & 0x00FFFFFF;
        if (p > 0x00050505) {
            nonBlackCount++;
            if (nonBlackCount > 200) return JNI_TRUE;
        }
    }
    return JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_saveSRAM(JNIEnv *env, jobject thiz, jstring jpath) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isRomLoaded) return JNI_FALSE;

    if (s_loadedSystem == "nds") {
        typedef void (*flush_fn)(void);
        if (s_activeCore.handle) {
            auto flushSram = (flush_fn)dlsym(s_activeCore.handle, "melonds_flush_sram");
            if (flushSram) {
                flushSram();
                LOGI("melonDS SRAM flushed immediately to disk");
            }
        }
        const char* path = env->GetStringUTFChars(jpath, nullptr);
        if (!path) return JNI_FALSE;
        std::string target(path);
        env->ReleaseStringUTFChars(jpath, path);
        FILE* f = fopen(target.c_str(), "rb");
        if (f) {
            fseek(f, 0, SEEK_END);
            long sz = ftell(f);
            fclose(f);
            if (sz > 0) return JNI_TRUE;
        }
        return JNI_FALSE;
    }

    void* sram = nullptr;
    size_t size = 0;
    if (s_loadedSystem == "gba" && s_isLinkActive.load(std::memory_order_relaxed)) {
        GbaSaveInfo p1Info = getGbaCoreSaveInfo(0);
        sram = p1Info.data;
        size = p1Info.size;
    } else {
        sram = (s_activeCore.handle && s_activeCore.get_memory_data)
               ? s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM) : ::retro_get_memory_data(RETRO_MEMORY_SAVE_RAM);
        size = (s_activeCore.handle && s_activeCore.get_memory_size)
               ? s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM) : ::retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);
    }
    if (!sram || size == 0) return JNI_FALSE;

    if (!isSramBufferNonEmpty((const uint8_t*)sram, size)) {
        LOGI("saveSRAM skipped: Buffer is uniform (0x00 or 0xFF), not genuine in-game save data.");
        return JNI_FALSE;
    }

    uint32_t currentCrc = calculate_crc32((const uint8_t*)sram, size);
    if (!s_p1LoadedFromDisk && (currentCrc == s_p1InitialChecksum || !s_p1HasSavedGame)) {
        LOGI("saveSRAM skipped: No save loaded and SRAM has not been modified in-game (CRC=0x%08X).", currentCrc);
        return JNI_FALSE;
    }

    const char* path = env->GetStringUTFChars(jpath, nullptr);
    if (!path) return JNI_FALSE;

    s_p1SavePath = path;
    bool ok = atomicSaveSramToFile(s_p1SavePath, (const uint8_t*)sram, size, s_loadedSystem == "gba");
    env->ReleaseStringUTFChars(jpath, path);

    if (ok) {
        s_p1HasSavedGame = true;
        s_p1SramDirty = false;
        s_p1LastSavedChecksum = currentCrc;
        s_p1DebounceLastCrc = s_p1LastSavedChecksum;
        LOGI("SRAM saved atomically (%zu bytes) to %s", size, s_p1SavePath.c_str());
        return JNI_TRUE;
    } else {
        return JNI_FALSE;
    }
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_loadSRAM(JNIEnv *env, jobject thiz, jstring jpath) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isRomLoaded) return JNI_FALSE;

    const char* path = env->GetStringUTFChars(jpath, nullptr);
    if (!path) return JNI_FALSE;
    s_p1SavePath = path;

    if (s_loadedSystem == "nds") {
        s_pendingNdsSavePath = path;
        if (s_activeCore.handle) {
            typedef void (*discard_sram_fn)(void);
            auto discardSram = (discard_sram_fn)dlsym(s_activeCore.handle, "melonds_discard_pending_sram");
            if (discardSram) discardSram();
            typedef void (*set_save_fn)(const char*);
            auto setSave = (set_save_fn)dlsym(s_activeCore.handle, "melonds_set_save_path");
            if (setSave) setSave(path);
        }
        LOGI("loadSRAM (nds): bound melonDS save path to %s", path);
        env->ReleaseStringUTFChars(jpath, path);
        return JNI_TRUE;
    }

    void* sram = nullptr;
    size_t size = 0;
    if (s_loadedSystem == "gba" && s_isLinkActive.load(std::memory_order_relaxed)) {
        GbaSaveInfo p1Info = getGbaCoreSaveInfo(0);
        sram = p1Info.data;
        size = p1Info.size;
    } else {
        sram = (s_activeCore.handle && s_activeCore.get_memory_data)
               ? s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM) : ::retro_get_memory_data(RETRO_MEMORY_SAVE_RAM);
        size = (s_activeCore.handle && s_activeCore.get_memory_size)
               ? s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM) : ::retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);
    }

    if (!sram || size == 0) {
        // En melonDS y ciertos cores, retro_get_memory_size() puede reportar 0 antes del frame 1
        s_p1PendingNdsLoad = true;
        s_p1PendingNdsPath = path;
        LOGI("loadSRAM: Core aún no inicializó SRAM (size=0). Programando inyección post-frame-1 desde %s", path);
        env->ReleaseStringUTFChars(jpath, path);
        return JNI_TRUE;
    }

    FILE* f = fopen(path, "rb");
    env->ReleaseStringUTFChars(jpath, path);
    if (!f) return JNI_FALSE;

    fseek(f, 0, SEEK_END);
    long fsize = ftell(f);
    fseek(f, 0, SEEK_SET);

    if (fsize <= 0) {
        fclose(f);
        return JNI_FALSE;
    }

    std::vector<uint8_t> tempBuf(fsize);
    size_t readCount = fread(tempBuf.data(), 1, fsize, f);
    fclose(f);

    if (readCount == 0 || !isSramBufferNonEmpty(tempBuf.data(), readCount)) {
        LOGI("loadSRAM: File %s has 0 bytes or blank uninitialized data. Skipping load.", s_p1SavePath.c_str());
        return JNI_FALSE;
    }

    size_t toRead = (readCount < size) ? readCount : size;
    memcpy(sram, tempBuf.data(), toRead);
    s_p1HasSavedGame = true;
    s_p1LoadedFromDisk = true;
    s_p1InitialChecksum = calculate_crc32((const uint8_t*)sram, size);
    s_p1LastSavedChecksum = s_p1InitialChecksum;
    s_p1DebounceLastCrc = s_p1InitialChecksum;
    s_p1SramDirty = false;
    s_p1PendingNdsLoad = false;
    LOGI("SRAM loaded successfully (%zu bytes) from %s", toRead, s_p1SavePath.c_str());
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setSramSavePath(JNIEnv *env, jobject thiz, jstring jpath) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!jpath) {
        s_p1SavePath.clear();
        s_p1PendingNdsPath.clear();
        return;
    }
    const char* path = env->GetStringUTFChars(jpath, nullptr);
    if (path) {
        s_p1SavePath = path;
        env->ReleaseStringUTFChars(jpath, path);
    }
    void* sram = (s_activeCore.handle && s_activeCore.get_memory_data)
                 ? s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM) : ::retro_get_memory_data(RETRO_MEMORY_SAVE_RAM);
    size_t size = (s_activeCore.handle && s_activeCore.get_memory_size)
                  ? s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM) : ::retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);
    if (sram && size > 0) {
        uint32_t crc = calculate_crc32((const uint8_t*)sram, size);
        if (s_p1InitialChecksum == 0) {
            s_p1InitialChecksum = crc;
            s_p1LastSavedChecksum = crc;
            s_p1DebounceLastCrc = crc;
        }
        if (isSramBufferNonEmpty((const uint8_t*)sram, size)) {
            s_p1HasSavedGame = true;
        }
    } else {
        s_p1PendingNdsPath = s_p1SavePath;
    }
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_checkAndClearSramDirty(JNIEnv *env, jobject thiz) {
    return s_dirtySramMask.exchange(0, std::memory_order_acq_rel);
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_saveStateFile(JNIEnv *env, jobject thiz, jstring jpath) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isRomLoaded) return JNI_FALSE;

    size_t stateSize = (s_activeCore.handle && s_activeCore.serialize_size)
                       ? s_activeCore.serialize_size() : ::retro_serialize_size();
    if (stateSize == 0) return JNI_FALSE;

    std::vector<uint8_t> buffer(stateSize);
    bool ok = (s_activeCore.handle && s_activeCore.serialize)
              ? s_activeCore.serialize(buffer.data(), stateSize) : ::retro_serialize(buffer.data(), stateSize);
    if (!ok) return JNI_FALSE;

    const char* path = env->GetStringUTFChars(jpath, nullptr);
    if (!path) return JNI_FALSE;

    FILE* f = fopen(path, "wb");
    env->ReleaseStringUTFChars(jpath, path);
    if (!f) return JNI_FALSE;

    fwrite(buffer.data(), 1, stateSize, f);
    fclose(f);
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_loadStateFile(JNIEnv *env, jobject thiz, jstring jpath) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isRomLoaded) return JNI_FALSE;

    const char* path = env->GetStringUTFChars(jpath, nullptr);
    if (!path) return JNI_FALSE;

    FILE* f = fopen(path, "rb");
    env->ReleaseStringUTFChars(jpath, path);
    if (!f) return JNI_FALSE;

    fseek(f, 0, SEEK_END);
    long fsize = ftell(f);
    fseek(f, 0, SEEK_SET);

    if (fsize <= 0) {
        fclose(f);
        return JNI_FALSE;
    }

    std::vector<uint8_t> buffer(fsize);
    fread(buffer.data(), 1, fsize, f);
    fclose(f);

    bool ok = (s_activeCore.handle && s_activeCore.unserialize)
              ? s_activeCore.unserialize(buffer.data(), fsize) : ::retro_unserialize(buffer.data(), fsize);
    if (ok) setAllVariablesUpdated();
    return ok ? JNI_TRUE : JNI_FALSE;
}

// ---------------------------------------------------------------------------
// Link Cable JNI API
// ---------------------------------------------------------------------------

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_startLinkSession(
    JNIEnv *env, jobject thiz, jstring jcore_path, jbyteArray jrom_bytes, jstring jfilename, jstring jsystem,
    jstring jp1_save_path, jstring jp2_save_path, jstring jp3_save_path, jstring jp4_save_path) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    s_gbPrinterEnabled.store(false, std::memory_order_release);
    detachGbPrinterSioDriver();
    installCrashShield();
    const char* corePath = env->GetStringUTFChars(jcore_path, nullptr);
    if (!corePath) return JNI_FALSE;

    std::string p1SavePath = "";
    if (jp1_save_path != nullptr) {
        const char* p1Str = env->GetStringUTFChars(jp1_save_path, nullptr);
        if (p1Str) {
            p1SavePath = p1Str;
            env->ReleaseStringUTFChars(jp1_save_path, p1Str);
        }
    }
    std::string p2SavePath = "";
    if (jp2_save_path != nullptr) {
        const char* p2Str = env->GetStringUTFChars(jp2_save_path, nullptr);
        if (p2Str) {
            p2SavePath = p2Str;
            env->ReleaseStringUTFChars(jp2_save_path, p2Str);
        }
    }
    std::string p3SavePath = "";
    if (jp3_save_path != nullptr) {
        const char* p3Str = env->GetStringUTFChars(jp3_save_path, nullptr);
        if (p3Str) {
            p3SavePath = p3Str;
            env->ReleaseStringUTFChars(jp3_save_path, p3Str);
        }
    }
    std::string p4SavePath = "";
    if (jp4_save_path != nullptr) {
        const char* p4Str = env->GetStringUTFChars(jp4_save_path, nullptr);
        if (p4Str) {
            p4SavePath = p4Str;
            env->ReleaseStringUTFChars(jp4_save_path, p4Str);
        }
    }
    s_p1SavePath = p1SavePath;
    s_p2SavePath = p2SavePath;
    s_p3SavePath = p3SavePath;
    s_p4SavePath = p4SavePath;

    std::string sysStr = s_loadedSystem;
    const char* sysChars = env->GetStringUTFChars(jsystem, nullptr);
    if (sysChars) {
        sysStr = sysChars;
        env->ReleaseStringUTFChars(jsystem, sysChars);
    }

    if (sysStr != "gba" && sysStr != "nds" && sysStr != "gb") {
        LOGW("Link session is only supported for GBA, NDS and GB");
        env->ReleaseStringUTFChars(jcore_path, corePath);
        return JNI_FALSE;
    }

    // Only flush Player 1's single-core SRAM if it was actually modified by in-game saving (s_p1SramDirty).
    // NEVER overwrite p1SavePath if unmodified, as p1SavePath was just cleanly synchronized from storage.
    if (s_isRomLoaded && s_p1SramDirty && s_activeCore.handle && s_activeCore.get_memory_data && s_activeCore.get_memory_size) {
        void* sramPtr = s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM);
        size_t sramSz = s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM);
        if (sramPtr && sramSz > 0 && isSramBufferNonEmpty(static_cast<const uint8_t*>(sramPtr), sramSz) && !p1SavePath.empty()) {
            std::string tmp = p1SavePath + ".tmp";
            FILE* fFlush = fopen(tmp.c_str(), "wb");
            if (fFlush) {
                fwrite(sramPtr, 1, sramSz, fFlush);
                fflush(fFlush);
                fsync(fileno(fFlush));
                fclose(fFlush);
                safeBackupFile(p1SavePath);
                rename(tmp.c_str(), p1SavePath.c_str());
                s_p1SramDirty = false;
                LOGI("Pre-link flush: Safely saved modified P1 SRAM (%zu bytes) to %s", sramSz, p1SavePath.c_str());
            }
        }
    }

    s_isLinkActive.store(true, std::memory_order_release);
    s_activeScreen.store(0, std::memory_order_release);
    setAllVariablesUpdated();

    if (sysStr == "nds" || sysStr == "gb") {
        if (sysStr == "nds") {
            s_videoWidth = 256;
            s_videoHeight = 384;
            s_videoWidthP2 = 256;
            s_videoHeightP2 = 384;
            if (s_loadedSystem == "nds") {
                sf_mp_reset_queues();
            }
        } else {
            s_videoWidth = 160;
            s_videoHeight = 144;
            s_videoWidthP2 = 160;
            s_videoHeightP2 = 144;
        }

        s_linkCore.handle = dlopen(corePath, RTLD_LOCAL | RTLD_NOW);
        if (!s_linkCore.handle) {
            LOGE("Failed to dlopen NDS P2 core: %s (error: %s)", corePath, dlerror());
            s_isLinkActive.store(false, std::memory_order_release);
            env->ReleaseStringUTFChars(jcore_path, corePath);
            return JNI_FALSE;
        }

        #define DLSYM_LINK(sym) \
            s_linkCore.sym = reinterpret_cast<decltype(s_linkCore.sym)>(dlsym(s_linkCore.handle, "retro_" #sym))

        DLSYM_LINK(init);
        DLSYM_LINK(deinit);
        DLSYM_LINK(set_environment);
        DLSYM_LINK(set_video_refresh);
        DLSYM_LINK(set_audio_sample);
        DLSYM_LINK(set_audio_sample_batch);
        DLSYM_LINK(set_input_poll);
        DLSYM_LINK(set_input_state);
        DLSYM_LINK(load_game);
        DLSYM_LINK(unload_game);
        DLSYM_LINK(run);
        DLSYM_LINK(reset);
        DLSYM_LINK(get_memory_data);
        DLSYM_LINK(get_memory_size);

        if (s_loadedSystem == "nds") {
            typedef void (*set_id_fn)(int);
            auto setId = (set_id_fn)dlsym(s_linkCore.handle, "melonds_set_instance_id");
            if (setId) {
                setId(1);
                LOGI("Assigned melonDS Instance ID 1 to P2");
            }
            typedef void (*set_bridge_fn)(int (*)(int, const uint8_t*, int), int (*)(int, uint8_t*, int), void (*)(),
                              void (*)(int, bool, uint16_t, bool), bool (*)(int, uint16_t), bool (*)(int), bool (*)());
            auto setBridge = (set_bridge_fn)dlsym(s_linkCore.handle, "melonds_set_mp_bridge");
            if (setBridge) {
                setBridge(sf_mp_send, sf_mp_recv, sf_mp_sync_slice, sf_mp_update_wifi_state, sf_mp_can_peer_reply, sf_mp_has_pending_packets, sf_mp_is_link_active);
                LOGI("Connected mp_shared_bridge to P2 core");
            }
            sf_mp_reset_queues();
        }
        DLSYM_LINK(cheat_reset);
        DLSYM_LINK(cheat_set);
        #undef DLSYM_LINK

        if (s_linkCore.set_environment) s_linkCore.set_environment(cb_environment_p2);
        if (s_linkCore.set_video_refresh) s_linkCore.set_video_refresh(cb_video_refresh_p2);
        if (s_linkCore.set_audio_sample) s_linkCore.set_audio_sample(cb_audio_sample_p2);
        if (s_linkCore.set_audio_sample_batch) s_linkCore.set_audio_sample_batch(cb_audio_sample_batch_p2);
        if (s_linkCore.set_input_poll) s_linkCore.set_input_poll(cb_input_poll);
        if (s_linkCore.set_input_state) s_linkCore.set_input_state(cb_input_state_p2);
        if (s_linkCore.init) s_linkCore.init();



        // Si es GB: PRIMERO recargamos P1 como Network Server en 127.0.0.1:56400 (receta exacta OLD)
        if (sysStr == "gb") {
            stopGbLinkWorkers();
            if (!s_romData.empty() && s_activeCore.unload_game && s_activeCore.load_game) {
                std::vector<uint8_t> p1State;
                if (s_activeCore.serialize && s_activeCore.serialize_size) {
                    size_t sz = s_activeCore.serialize_size();
                    if (sz > 0) {
                        p1State.resize(sz);
                        s_activeCore.serialize(p1State.data(), sz);
                    }
                }

                s_activeCore.unload_game();
                struct retro_game_info p1Game = {};
                p1Game.path = s_loadedFilename.empty() ? "game.gb" : s_loadedFilename.c_str();
                p1Game.data = s_romData.data();
                p1Game.size = s_romData.size();
                LOGI("Gambatte: Reloading P1 as Network Server on port 56400...");
                if (s_activeCore.load_game(&p1Game)) {
                    LOGI("Gambatte: P1 Server started and listening.");
                    if (!p1State.empty() && s_activeCore.unserialize) {
                        s_activeCore.unserialize(p1State.data(), p1State.size());
                    }
                    if (!p1SavePath.empty() && access(p1SavePath.c_str(), F_OK) == 0 && s_activeCore.get_memory_data && s_activeCore.get_memory_size) {
                        void* sram1 = s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM);
                        size_t sz1 = s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM);
                        if (sram1 && sz1 > 0) {
                            FILE* f1 = fopen(p1SavePath.c_str(), "rb");
                            if (f1) { fread(sram1, 1, sz1, f1); fclose(f1); }
                        }
                    }
                }
                std::this_thread::sleep_for(std::chrono::milliseconds(40));
            }
        }

        jsize p2Len = (jrom_bytes != nullptr) ? env->GetArrayLength(jrom_bytes) : 0;
        if (p2Len > 0) {
            s_p2RomData.resize(p2Len);
            env->GetByteArrayRegion(jrom_bytes, 0, p2Len, reinterpret_cast<jbyte*>(s_p2RomData.data()));
        } else {
            s_p2RomData = s_romData;
        }

        const char* p2Filename = (jfilename != nullptr) ? env->GetStringUTFChars(jfilename, nullptr) : nullptr;
        struct retro_game_info ndsGameP2 = {};
        ndsGameP2.path = p2Filename ? p2Filename : (s_loadedFilename.empty() ? (sysStr == "nds" ? "game_p2.nds" : "game_p2.gb") : s_loadedFilename.c_str());
        ndsGameP2.data = s_p2RomData.data();
        ndsGameP2.size = s_p2RomData.size();

        bool okP2 = false;
        if (s_linkCore.load_game) {
            LOGI("Loading NDS P2 game (%zu bytes)...", ndsGameP2.size);
            SAFE_CALL({ okP2 = s_linkCore.load_game(&ndsGameP2); });
        }
        if (p2Filename) env->ReleaseStringUTFChars(jfilename, p2Filename);

        if (!okP2) {
            LOGE("Failed to load game in NDS P2 core");
            if (s_linkCore.deinit) s_linkCore.deinit();
            dlclose(s_linkCore.handle);
            s_linkCore = CoreDispatch();
            s_isLinkActive.store(false, std::memory_order_release);
            env->ReleaseStringUTFChars(jcore_path, corePath);
            return JNI_FALSE;
        }

        if (!p2SavePath.empty() && access(p2SavePath.c_str(), F_OK) == 0) {
            void* sram = s_linkCore.get_memory_data ? s_linkCore.get_memory_data(RETRO_MEMORY_SAVE_RAM) : nullptr;
            size_t sz = s_linkCore.get_memory_size ? s_linkCore.get_memory_size(RETRO_MEMORY_SAVE_RAM) : 0;
            if (sram && sz > 0) {
                FILE* f = fopen(p2SavePath.c_str(), "rb");
                if (f) {
                    size_t rc = fread(sram, 1, sz, f);
                    fclose(f);
                    LOGI("Loaded NDS P2 SRAM (%zu bytes) from %s", rc, p2SavePath.c_str());
                }
            }
        }

        s_isLinkActive.store(true, std::memory_order_release);
        if (sysStr == "nds") {
            sf_mp_set_link_active(true);
        }
        s_isRomLoaded = true;
        setAllVariablesUpdated();
        if (sysStr == "gb") {
            s_linkWorkersShouldExit.store(false, std::memory_order_relaxed);
            s_linkEmulationPaused.store(false, std::memory_order_relaxed);
            s_p1WorkerThread = std::thread(p1WorkerLoop);
            s_p2WorkerThread = std::thread(p2WorkerLoop);
            optimizeLinkSockets();
            LOGI("Gambatte: P1 & P2 dual background worker threads started with independent 60 FPS pacing");
        } else {
            s_p2Worker.start([&]() {
                if (s_linkCore.handle && s_linkCore.run) {
                    s_linkCore.run();
                }
            });
        }
        env->ReleaseStringUTFChars(jcore_path, corePath);
        LOGI("%s Dual-Instance Link Session initialized cleanly: Core 1 & Core 2 paired with 0ms loopback socket", sysStr.c_str());
        return JNI_TRUE;
    }

    s_videoWidth = 240;
    s_videoHeight = 160;
    s_videoWidthP2 = 240;
    s_videoHeightP2 = 160;

    bool switched = switchCoreInternal(corePath);
    env->ReleaseStringUTFChars(jcore_path, corePath);
    if (!switched) {
        LOGE("Failed to switch to mgba_splitscreen core");
        s_isLinkActive.store(false, std::memory_order_release);
        return JNI_FALSE;
    }

    // Install the sp_load GOT hook so mgba_splitscreen cleanly instantiates
    // Player 1 with ROM 1 and Player 2 with ROM 2 from frame zero.
    install_sp_load_hook();

    jsize p2Len = (jrom_bytes != nullptr) ? env->GetArrayLength(jrom_bytes) : 0;
    if (p2Len > 0) {
        s_p2RomData.resize(p2Len);
        env->GetByteArrayRegion(jrom_bytes, 0, p2Len, reinterpret_cast<jbyte*>(s_p2RomData.data()));
    } else {
        s_p2RomData = s_romData;
    }

    const char* p2Filename = (jfilename != nullptr) ? env->GetStringUTFChars(jfilename, nullptr) : nullptr;

    int linkCount = s_linkPlayerCount.load(std::memory_order_relaxed);
    bool ok = false;
    struct retro_game_info gbaGames[4] = {};
    for (int i = 0; i < 4; ++i) {
        gbaGames[i].path = (i == 1 && p2Filename) ? p2Filename : (s_loadedFilename.empty() ? "game.gba" : s_loadedFilename.c_str());
        gbaGames[i].data = (i == 1 && !s_p2RomData.empty()) ? s_p2RomData.data() : s_romData.data();
        gbaGames[i].size = (i == 1 && !s_p2RomData.empty()) ? s_p2RomData.size() : s_romData.size();
    }

    if (linkCount == 4) {
        if (s_activeCore.load_game_special) {
            LOGI("Loading GBA 4P subsystem (0x203)...");
            SAFE_CALL({ ok = s_activeCore.load_game_special(0x203, gbaGames, 4); });
        }
    } else {
        if (s_activeCore.load_game_special) {
            LOGI("Loading GBA 2P subsystem (0x201) with ROM 1 (%zu bytes) and ROM 2 (%zu bytes)...",
                 gbaGames[0].size, gbaGames[1].size);
            SAFE_CALL({ ok = s_activeCore.load_game_special(0x201, gbaGames, 2); });
        }
    }
    if (!ok && s_activeCore.load_game) {
        LOGW("Fallback to retro_load_game with single ROM");
        SAFE_CALL({ ok = s_activeCore.load_game(&gbaGames[0]); });
    }

    if (p2Filename) env->ReleaseStringUTFChars(jfilename, p2Filename);

    if (!ok) {
        LOGE("Failed to load game in mgba_splitscreen");
        s_isLinkActive.store(false, std::memory_order_release);
        return JNI_FALSE;
    }

    s_isRomLoaded = true;
    setAllVariablesUpdated();
    LOGI("GBA mGBA-Splitscreen Link Session initialized cleanly with sp_load GOT hook armed");
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_stopLinkSession(JNIEnv *env, jobject thiz) {
    stopGbLinkWorkers();
    s_p2Worker.stop();
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isLinkActive.load(std::memory_order_relaxed)) {
        s_real_sp_load = nullptr;
        s_real_anon_map = nullptr;
        s_real_memcpy = nullptr;
        s_real_vfile_from_mem = nullptr;
        s_mgba_base = 0;
        return JNI_TRUE;
    }

    // Flush P1 and P2 SRAM buffers before tearing down link cores ONLY IF MODIFIED
    if (s_loadedSystem == "gba") {
        if (s_p1SramDirty && !s_p1SavePath.empty()) {
            GbaSaveInfo p1Info = getGbaCoreSaveInfo(0);
            if (p1Info.data && p1Info.size > 0 && isSramBufferNonEmpty(p1Info.data, p1Info.size)) {
                if (atomicSaveSramToFile(s_p1SavePath, p1Info.data, p1Info.size, true)) {
                    s_p1LastSavedChecksum = calculate_crc32(p1Info.data, p1Info.size);
                    s_p1SramDirty = false;
                    LOGI("Link session exit: safely flushed modified P1 SRAM (%zu bytes) to %s", p1Info.size, s_p1SavePath.c_str());
                }
            }
        }
        if (s_p2SramDirty && !s_p2SavePath.empty()) {
            GbaSaveInfo p2Info = getGbaCoreSaveInfo(1);
            if (p2Info.data && p2Info.size > 0 && isSramBufferNonEmpty(p2Info.data, p2Info.size)) {
                if (atomicSaveSramToFile(s_p2SavePath, p2Info.data, p2Info.size, true)) {
                    s_p2LastSavedChecksum = calculate_crc32(p2Info.data, p2Info.size);
                    s_p2SramDirty = false;
                    LOGI("Link session exit: safely flushed modified P2 SRAM (%zu bytes) to %s", p2Info.size, s_p2SavePath.c_str());
                }
            }
        }
        if (s_p3SramDirty && !s_p3SavePath.empty()) {
            GbaSaveInfo p3Info = getGbaCoreSaveInfo(2);
            if (p3Info.data && p3Info.size > 0 && isSramBufferNonEmpty(p3Info.data, p3Info.size)) {
                if (atomicSaveSramToFile(s_p3SavePath, p3Info.data, p3Info.size, true)) {
                    s_p3LastSavedChecksum = calculate_crc32(p3Info.data, p3Info.size);
                    s_p3SramDirty = false;
                    LOGI("Link session exit: safely flushed modified P3 SRAM (%zu bytes) to %s", p3Info.size, s_p3SavePath.c_str());
                }
            }
        }
        if (s_p4SramDirty && !s_p4SavePath.empty()) {
            GbaSaveInfo p4Info = getGbaCoreSaveInfo(3);
            if (p4Info.data && p4Info.size > 0 && isSramBufferNonEmpty(p4Info.data, p4Info.size)) {
                if (atomicSaveSramToFile(s_p4SavePath, p4Info.data, p4Info.size, true)) {
                    s_p4LastSavedChecksum = calculate_crc32(p4Info.data, p4Info.size);
                    s_p4SramDirty = false;
                    LOGI("Link session exit: safely flushed modified P4 SRAM (%zu bytes) to %s", p4Info.size, s_p4SavePath.c_str());
                }
            }
        }
    } else if (s_loadedSystem == "gb") {
        if (s_p2SramDirty && s_linkCore.handle && s_linkCore.get_memory_data && !s_p2SavePath.empty()) {
            void* sram2 = s_linkCore.get_memory_data(RETRO_MEMORY_SAVE_RAM);
            size_t sz2 = s_linkCore.get_memory_size ? s_linkCore.get_memory_size(RETRO_MEMORY_SAVE_RAM) : 0;
            if (sram2 && sz2 > 0 && isSramBufferNonEmpty((const uint8_t*)sram2, sz2)) {
                if (atomicSaveSramToFile(s_p2SavePath, (const uint8_t*)sram2, sz2, false)) {
                    s_p2LastSavedChecksum = calculate_crc32((const uint8_t*)sram2, sz2);
                    s_p2SramDirty = false;
                    LOGI("GB Link exit: safely flushed modified P2 SRAM (%zu bytes) to %s", sz2, s_p2SavePath.c_str());
                }
            }
        }
    } else if (s_loadedSystem == "nds") {
        if (s_p2SramDirty && s_linkCore.handle && s_linkCore.get_memory_data && !s_p2SavePath.empty()) {
            void* sram2 = s_linkCore.get_memory_data(RETRO_MEMORY_SAVE_RAM);
            size_t sz2 = s_linkCore.get_memory_size ? s_linkCore.get_memory_size(RETRO_MEMORY_SAVE_RAM) : 0;
            if (sram2 && sz2 > 0 && isSramBufferNonEmpty((const uint8_t*)sram2, sz2)) {
                if (atomicSaveSramToFile(s_p2SavePath, (const uint8_t*)sram2, sz2, false)) {
                    s_p2LastSavedChecksum = calculate_crc32((const uint8_t*)sram2, sz2);
                    s_p2SramDirty = false;
                    LOGI("NDS Link exit: safely flushed modified P2 SRAM (%zu bytes) to %s", sz2, s_p2SavePath.c_str());
                }
            }
        }
        if (s_ndsLinkFds[0] >= 0) { close(s_ndsLinkFds[0]); s_ndsLinkFds[0] = -1; }
        if (s_ndsLinkFds[1] >= 0) { close(s_ndsLinkFds[1]); s_ndsLinkFds[1] = -1; }
        sf_mp_set_link_active(false);
        sf_mp_reset_queues();
    }

    std::vector<uint8_t> p1State;
    std::vector<uint8_t> sramBackup;
    if (s_loadedSystem == "gb") {
        if (s_activeCore.serialize && s_activeCore.serialize_size) {
            size_t sz = s_activeCore.serialize_size();
            if (sz > 0) {
                p1State.resize(sz);
                s_activeCore.serialize(p1State.data(), sz);
            }
        }
        if (s_activeCore.get_memory_data && s_activeCore.get_memory_size) {
            void* sramPtr = s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM);
            size_t sramSz = s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM);
            if (sramPtr && sramSz > 0) {
                sramBackup.assign((const uint8_t*)sramPtr, (const uint8_t*)sramPtr + sramSz);
            }
        }
    }

    s_real_sp_load = nullptr;
    s_real_anon_map = nullptr;
    s_real_memcpy = nullptr;
    s_real_vfile_from_mem = nullptr;
    s_mgba_base = 0;
    s_isLinkActive.store(false, std::memory_order_release);
    sf_mp_set_link_active(false);
    s_activeScreen.store(0, std::memory_order_release);
    setAllVariablesUpdated();

    if (s_linkCore.handle) {
        SAFE_CALL({
            if (s_linkCore.unload_game) s_linkCore.unload_game();
            if (s_linkCore.deinit) s_linkCore.deinit();
        });
        dlclose(s_linkCore.handle);
        s_linkCore = CoreDispatch();
    }
    s_p2RomData.clear();

    if (s_loadedSystem == "gba") {
        if (!s_savedOriginalCorePath.empty()) {
            switchCoreInternal(s_savedOriginalCorePath);
            struct retro_game_info gbaGame = {};
            gbaGame.path = s_loadedFilename.empty() ? "game.gba" : s_loadedFilename.c_str();
            gbaGame.data = s_romData.data();
            gbaGame.size = s_romData.size();
            bool loadedOk = false;
            if (s_activeCore.load_game) {
                SAFE_CALL({ loadedOk = s_activeCore.load_game(&gbaGame); });
            }
            if (loadedOk) {
                s_isRomLoaded = true;
    setAllVariablesUpdated();
                void* sram = s_activeCore.get_memory_data ? s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM) : nullptr;
                size_t sramSize = s_activeCore.get_memory_size ? s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM) : 0;
                if (sram && sramSize > 0) {
                    if (!s_p1SavePath.empty() && access(s_p1SavePath.c_str(), F_OK) == 0) {
                        FILE* f = fopen(s_p1SavePath.c_str(), "rb");
                        if (f) {
                            fseek(f, 0, SEEK_END);
                            long fsz = ftell(f);
                            fseek(f, 0, SEEK_SET);
                            if (fsz > 0) {
                                std::vector<uint8_t> fbuf(fsz);
                                size_t rc = fread(fbuf.data(), 1, fsz, f);
                                if (rc > 0 && isSramBufferNonEmpty(fbuf.data(), rc)) {
                                    size_t toRead = (rc < sramSize) ? rc : sramSize;
                                    memcpy(sram, fbuf.data(), toRead);
                                    s_p1InitialChecksum = calculate_crc32((const uint8_t*)sram, sramSize);
                                    s_p1LastSavedChecksum = s_p1InitialChecksum;
                                    s_p1HasSavedGame = true;
                                    s_p1LoadedFromDisk = true;
                                }
                            }
                            fclose(f);
                        }
                    }
                }
            }
        }
    } else if (s_loadedSystem == "gb" && !s_romData.empty() && s_activeCore.unload_game && s_activeCore.load_game) {
        s_activeCore.unload_game();
        struct retro_game_info p1Game = {};
        p1Game.path = s_loadedFilename.empty() ? "game.gb" : s_loadedFilename.c_str();
        p1Game.data = s_romData.data();
        p1Game.size = s_romData.size();
        if (s_activeCore.load_game(&p1Game)) {
            s_isRomLoaded = true;
            setAllVariablesUpdated();
            if (!p1State.empty() && s_activeCore.unserialize) {
                s_activeCore.unserialize(p1State.data(), p1State.size());
            }
            if (!sramBackup.empty() && s_activeCore.get_memory_data && s_activeCore.get_memory_size) {
                void* sramPtr = s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM);
                size_t sramSz = s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM);
                if (sramPtr && sramSz >= sramBackup.size()) {
                    memcpy(sramPtr, sramBackup.data(), sramBackup.size());
                }
            }
        }
    }

    LOGI("Link Session stopped and cleaned up");
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_isLinkActive(JNIEnv *env, jobject thiz) {
    return s_isLinkActive.load(std::memory_order_relaxed) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setActiveScreen(JNIEnv *env, jobject thiz, jint screenIndex) {
    s_activeScreen.store(screenIndex, std::memory_order_relaxed);
    if (s_loadedSystem == "gba") {
        s_linkFocusedPlayer.store(screenIndex, std::memory_order_release);
    }
    s_audioReadHead.store(s_audioWriteHead.load(std::memory_order_relaxed), std::memory_order_relaxed);
    // Only notify variable update on GBA (mgba_splitscreen audio routing); on GB it would re-run check_variables() and restart NetSerial!
    if (s_loadedSystem == "gba") {
        setAllVariablesUpdated();
    }
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getActiveScreen(JNIEnv *env, jobject thiz) {
    return s_activeScreen.load(std::memory_order_relaxed);
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_saveP2SRAM(JNIEnv *env, jobject thiz, jstring jpath) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isLinkActive.load(std::memory_order_relaxed)) return JNI_FALSE;
    void* sram = nullptr;
    size_t size = 0;
    if (s_loadedSystem == "gba") {
        GbaSaveInfo p2Info = getGbaCoreSaveInfo(1);
        sram = p2Info.data;
        size = p2Info.size;
    } else {
        if (!s_linkCore.handle || !s_linkCore.get_memory_data) return JNI_FALSE;
        sram = s_linkCore.get_memory_data(RETRO_MEMORY_SAVE_RAM);
        size = s_linkCore.get_memory_size ? s_linkCore.get_memory_size(RETRO_MEMORY_SAVE_RAM) : 0;
    }
    if (!sram || size == 0) return JNI_FALSE;

    if (!isSramBufferNonEmpty((const uint8_t*)sram, size)) {
        LOGI("saveP2SRAM skipped: P2 Buffer is uniform (0x00 or 0xFF), not genuine in-game save data.");
        return JNI_FALSE;
    }

    uint32_t currentCrc = calculate_crc32((const uint8_t*)sram, size);
    if (!s_p2LoadedFromDisk && (currentCrc == s_p2InitialChecksum || !s_p2HasSavedGame)) {
        LOGI("saveP2SRAM skipped: P2 has not saved in-game (CRC=0x%08X).", currentCrc);
        return JNI_FALSE;
    }

    const char* path = env->GetStringUTFChars(jpath, nullptr);
    if (!path) return JNI_FALSE;
    s_p2SavePath = path;
    std::string tmpPath = s_p2SavePath + ".tmp";
    FILE* fp = fopen(tmpPath.c_str(), "wb");
    env->ReleaseStringUTFChars(jpath, path);
    if (!fp) return JNI_FALSE;
    size_t written = fwrite(sram, 1, size, fp);
    fflush(fp);
    fsync(fileno(fp));
    fclose(fp);
    if (written == size) {
        safeBackupFile(s_p2SavePath);
        rename(tmpPath.c_str(), s_p2SavePath.c_str());
        s_p2HasSavedGame = true;
        s_p2LastSavedChecksum = currentCrc;
        LOGI("P2 SRAM saved atomically (%zu bytes) to %s", size, s_p2SavePath.c_str());
        return JNI_TRUE;
    } else {
        remove(tmpPath.c_str());
        return JNI_FALSE;
    }
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_loadP2SRAM(JNIEnv *env, jobject thiz, jstring jpath) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isLinkActive.load(std::memory_order_relaxed)) return JNI_FALSE;
    void* sram = nullptr;
    size_t size = 0;
    if (s_loadedSystem == "gba") {
        GbaSaveInfo p2Info = getGbaCoreSaveInfo(1);
        sram = p2Info.data;
        size = p2Info.size;
    } else {
        if (!s_linkCore.handle || !s_linkCore.get_memory_data) return JNI_FALSE;
        sram = s_linkCore.get_memory_data(RETRO_MEMORY_SAVE_RAM);
        size = s_linkCore.get_memory_size ? s_linkCore.get_memory_size(RETRO_MEMORY_SAVE_RAM) : 0;
    }
    const char* path = env->GetStringUTFChars(jpath, nullptr);
    if (!path) return JNI_FALSE;
    s_p2SavePath = path;

    if (!sram || size == 0) {
        env->ReleaseStringUTFChars(jpath, path);
        return JNI_TRUE;
    }
    FILE* fp = fopen(path, "rb");
    env->ReleaseStringUTFChars(jpath, path);
    if (!fp) return JNI_FALSE;
    fseek(fp, 0, SEEK_END);
    long fsize = ftell(fp);
    fseek(fp, 0, SEEK_SET);

    if (fsize <= 0) {
        fclose(fp);
        return JNI_FALSE;
    }

    std::vector<uint8_t> tempBuf(fsize);
    size_t readCount = fread(tempBuf.data(), 1, fsize, fp);
    fclose(fp);

    if (readCount == 0 || !isSramBufferNonEmpty(tempBuf.data(), readCount)) {
        LOGI("loadP2SRAM: File %s is empty or blank dummy data. Skipping.", s_p2SavePath.c_str());
        return JNI_FALSE;
    }

    size_t toRead = (readCount < size) ? readCount : size;
    memcpy(sram, tempBuf.data(), toRead);
    s_p2HasSavedGame = true;
    s_p2LoadedFromDisk = true;
    s_p2InitialChecksum = calculate_crc32((const uint8_t*)sram, size);
    s_p2LastSavedChecksum = s_p2InitialChecksum;
    LOGI("P2 SRAM loaded successfully (%zu bytes) from %s", toRead, s_p2SavePath.c_str());
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_saveP3SRAM(JNIEnv *env, jobject thiz, jstring jpath) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isLinkActive.load(std::memory_order_relaxed)) return JNI_FALSE;
    GbaSaveInfo p3Info = getGbaCoreSaveInfo(2);
    if (!p3Info.data || p3Info.size == 0) return JNI_FALSE;
    if (!isSramBufferNonEmpty((const uint8_t*)p3Info.data, p3Info.size)) return JNI_FALSE;
    uint32_t currentCrc = calculate_crc32((const uint8_t*)p3Info.data, p3Info.size);
    const char* path = env->GetStringUTFChars(jpath, nullptr);
    if (!path) return JNI_FALSE;
    s_p3SavePath = path;
    env->ReleaseStringUTFChars(jpath, path);
    return atomicSaveSramToFile(s_p3SavePath, p3Info.data, p3Info.size, true) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_loadP3SRAM(JNIEnv *env, jobject thiz, jstring jpath) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isLinkActive.load(std::memory_order_relaxed)) return JNI_FALSE;
    GbaSaveInfo p3Info = getGbaCoreSaveInfo(2);
    if (!p3Info.data || p3Info.size == 0) return JNI_TRUE;
    const char* path = env->GetStringUTFChars(jpath, nullptr);
    if (!path) return JNI_FALSE;
    s_p3SavePath = path;
    FILE* fp = fopen(path, "rb");
    env->ReleaseStringUTFChars(jpath, path);
    if (!fp) return JNI_FALSE;
    size_t rc = fread(p3Info.data, 1, p3Info.size, fp);
    fclose(fp);
    return (rc > 0) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_saveP4SRAM(JNIEnv *env, jobject thiz, jstring jpath) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isLinkActive.load(std::memory_order_relaxed)) return JNI_FALSE;
    GbaSaveInfo p4Info = getGbaCoreSaveInfo(3);
    if (!p4Info.data || p4Info.size == 0) return JNI_FALSE;
    if (!isSramBufferNonEmpty((const uint8_t*)p4Info.data, p4Info.size)) return JNI_FALSE;
    uint32_t currentCrc = calculate_crc32((const uint8_t*)p4Info.data, p4Info.size);
    const char* path = env->GetStringUTFChars(jpath, nullptr);
    if (!path) return JNI_FALSE;
    s_p4SavePath = path;
    env->ReleaseStringUTFChars(jpath, path);
    return atomicSaveSramToFile(s_p4SavePath, p4Info.data, p4Info.size, true) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_loadP4SRAM(JNIEnv *env, jobject thiz, jstring jpath) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (!s_isLinkActive.load(std::memory_order_relaxed)) return JNI_FALSE;
    GbaSaveInfo p4Info = getGbaCoreSaveInfo(3);
    if (!p4Info.data || p4Info.size == 0) return JNI_TRUE;
    const char* path = env->GetStringUTFChars(jpath, nullptr);
    if (!path) return JNI_FALSE;
    s_p4SavePath = path;
    FILE* fp = fopen(path, "rb");
    env->ReleaseStringUTFChars(jpath, path);
    if (!fp) return JNI_FALSE;
    size_t rc = fread(p4Info.data, 1, p4Info.size, fp);
    fclose(fp);
    return (rc > 0) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getSecondaryVideoFrame(JNIEnv *env, jobject thiz, jobject direct_buffer) {
    void* bufferAddress = env->GetDirectBufferAddress(direct_buffer);
    if (!bufferAddress) return;
    if (!s_isLinkActive.load(std::memory_order_relaxed)) return;

    if (s_loadedSystem == "nds" || s_loadedSystem == "gba") {
        std::memcpy(bufferAddress, s_videoBufferP2, s_videoWidthP2 * s_videoHeightP2 * sizeof(uint32_t));
        return;
    }

    int activeScr = s_activeScreen.load(std::memory_order_relaxed);
    if (activeScr == 0) {
        // En foco está P1, el secundario fuera de foco es P2
        std::memcpy(bufferAddress, s_videoBufferP2, s_videoWidthP2 * s_videoHeightP2 * sizeof(uint32_t));
    } else {
        // En foco está P2, el secundario fuera de foco es P1
        std::memcpy(bufferAddress, s_videoBuffer, s_videoWidth * s_videoHeight * sizeof(uint32_t));
    }
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getSecondaryVideoWidth(JNIEnv *env, jobject thiz) {
    if (!s_isLinkActive.load(std::memory_order_relaxed)) return 0;
    if (s_loadedSystem == "nds") return static_cast<jint>(s_videoWidthP2);
    if (s_loadedSystem == "gba") return static_cast<jint>(s_videoWidthP2);
    int activeScr = s_activeScreen.load(std::memory_order_relaxed);
    return (activeScr == 0) ? static_cast<jint>(s_videoWidthP2) : static_cast<jint>(s_videoWidth);
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getSecondaryVideoHeight(JNIEnv *env, jobject thiz) {
    if (!s_isLinkActive.load(std::memory_order_relaxed)) return 0;
    if (s_loadedSystem == "nds") return static_cast<jint>(s_videoHeightP2);
    if (s_loadedSystem == "gba") return static_cast<jint>(s_videoHeightP2);
    int activeScr = s_activeScreen.load(std::memory_order_relaxed);
    return (activeScr == 0) ? static_cast<jint>(s_videoHeightP2) : static_cast<jint>(s_videoHeight);
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_cycleGBPalette(JNIEnv *env, jobject thiz) {
    int nextIdx = (s_currentGBPaletteIndex.load(std::memory_order_relaxed) + 1) % NUM_GB_PALETTES;
    s_currentGBPaletteIndex.store(nextIdx, std::memory_order_release);
    if (!s_isLinkActive.load(std::memory_order_relaxed) && s_gbWirelessRole.load(std::memory_order_relaxed) == 0) {
        setAllVariablesUpdated();
    }
    LOGI("Switched GB Palette to index %d: %s", nextIdx, s_gbPalettes[nextIdx]);
    return nextIdx;
}

JNIEXPORT jstring JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getCurrentGBPaletteName(JNIEnv *env, jobject thiz) {
    int idx = s_currentGBPaletteIndex.load(std::memory_order_relaxed);
    if (idx < 0 || idx >= NUM_GB_PALETTES) idx = 0;
    return env->NewStringUTF(s_gbPalettes[idx]);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setLinkEmulationPaused(JNIEnv *env, jobject thiz, jboolean paused) {
    (void)env; (void)thiz;
    s_linkEmulationPaused.store(paused == JNI_TRUE, std::memory_order_release);
}

// ---------------------------------------------------------------------------
// Peripherals & Sensors JNI API
// ---------------------------------------------------------------------------

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setLightgunState(JNIEnv *env, jobject thiz, jint x, jint y, jboolean trigger) {
    s_lightgunX.store(static_cast<int16_t>(x), std::memory_order_relaxed);
    s_lightgunY.store(static_cast<int16_t>(y), std::memory_order_relaxed);
    if (trigger) {
        s_lightgunTriggerFrames.store(8, std::memory_order_release);
    }
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setPointerState(JNIEnv *env, jobject thiz, jint x, jint y, jboolean pressed) {
    s_pointerX.store(static_cast<int16_t>(x), std::memory_order_relaxed);
    s_pointerY.store(static_cast<int16_t>(y), std::memory_order_relaxed);
    s_pointerPressed.store(pressed == JNI_TRUE, std::memory_order_release);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setPointerStateForPlayer(JNIEnv *env, jobject thiz, jint player, jint x, jint y, jboolean pressed) {
    if (pressed == JNI_TRUE) {
        LOGI("USER TOUCH P%d: x=%d y=%d", player + 1, x, y);
    }
    if (player == 1) {
        s_p2PointerX.store(static_cast<int16_t>(x), std::memory_order_relaxed);
        s_p2PointerY.store(static_cast<int16_t>(y), std::memory_order_relaxed);
        s_p2PointerPressed.store(pressed == JNI_TRUE, std::memory_order_release);
    } else {
        s_pointerX.store(static_cast<int16_t>(x), std::memory_order_relaxed);
        s_pointerY.store(static_cast<int16_t>(y), std::memory_order_relaxed);
        s_pointerPressed.store(pressed == JNI_TRUE, std::memory_order_release);
    }
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setNdsLanguage(JNIEnv *env, jobject thiz, jstring jlang) {
    if (jlang) {
        const char* l = env->GetStringUTFChars(jlang, nullptr);
        if (l) {
            s_ndsLanguage = l;
            s_variableUpdated.store(true, std::memory_order_release);
            env->ReleaseStringUTFChars(jlang, l);
        }
    }
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setPspResolution(JNIEnv *env, jobject thiz, jint factor) {
    int f = (factor >= 3) ? 3 : (factor == 2) ? 2 : 1;
    s_pspResolutionFactor.store(f, std::memory_order_relaxed);
    if (s_loadedSystem == "psp" && s_hwRenderEnabled.load(std::memory_order_relaxed)) {
        unsigned tw = std::min<unsigned>(480u * static_cast<unsigned>(f), MAX_CORE_WIDTH);
        unsigned th = std::min<unsigned>(272u * static_cast<unsigned>(f), MAX_CORE_HEIGHT);
        s_hwMaxW = tw;
        s_hwMaxH = th;
    }
    s_variableUpdated.store(true, std::memory_order_release);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setPspAutoFrameskip(JNIEnv *env, jobject thiz, jboolean enabled) {
    (void)env; (void)thiz;
    s_pspAutoFrameskip.store(enabled == JNI_TRUE, std::memory_order_relaxed);
    s_variableUpdated.store(true, std::memory_order_release);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setN64Resolution(JNIEnv *env, jobject thiz, jint factor) {
    (void)env; (void)thiz;
    int f = (factor >= 3) ? 3 : (factor == 2) ? 2 : 1;
    s_n64ResolutionFactor.store(f, std::memory_order_relaxed);
    s_variableUpdated.store(true, std::memory_order_release);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setPsxResolution(JNIEnv *env, jobject thiz, jint factor) {
    (void)env; (void)thiz;
    int f = (factor >= 3) ? 3 : (factor == 2) ? 2 : 1;
    s_psxResolutionFactor.store(f, std::memory_order_relaxed);
    s_variableUpdated.store(true, std::memory_order_release);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setPspLanguage(JNIEnv *env, jobject thiz, jstring jlang) {
    if (!jlang) return;
    const char* l = env->GetStringUTFChars(jlang, nullptr);
    if (l) {
        s_pspLanguage = l;
        if (s_pspLanguage == "en_US") s_retroLanguageId.store(0, std::memory_order_relaxed);
        else if (s_pspLanguage == "ja_JP") s_retroLanguageId.store(1, std::memory_order_relaxed);
        else if (s_pspLanguage == "fr_FR") s_retroLanguageId.store(2, std::memory_order_relaxed);
        else if (s_pspLanguage == "es_ES") s_retroLanguageId.store(3, std::memory_order_relaxed);
        else if (s_pspLanguage == "de_DE") s_retroLanguageId.store(4, std::memory_order_relaxed);
        else if (s_pspLanguage == "it_IT") s_retroLanguageId.store(5, std::memory_order_relaxed);
        else if (s_pspLanguage == "pt_PT") s_retroLanguageId.store(7, std::memory_order_relaxed);
        s_variableUpdated.store(true, std::memory_order_release);
        env->ReleaseStringUTFChars(jlang, l);
    }
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setMouseState(JNIEnv *env, jobject thiz, jint dx, jint dy, jboolean left, jboolean right) {
    s_mouseDeltaX.fetch_add(static_cast<int16_t>(dx), std::memory_order_relaxed);
    s_mouseDeltaY.fetch_add(static_cast<int16_t>(dy), std::memory_order_relaxed);
    s_mouseLeft.store(left, std::memory_order_relaxed);
    s_mouseRight.store(right, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setMousePositionDelta(JNIEnv *env, jobject thiz, jint dx, jint dy) {
    s_mouseDeltaX.fetch_add(static_cast<int16_t>(dx), std::memory_order_relaxed);
    s_mouseDeltaY.fetch_add(static_cast<int16_t>(dy), std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setMouseButtonState(JNIEnv *env, jobject thiz, jint button, jboolean isDown) {
    if (button == 0) {
        s_mouseLeft.store(isDown, std::memory_order_relaxed);
    } else if (button == 1) {
        s_mouseRight.store(isDown, std::memory_order_relaxed);
    }
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setControllerPortDevice(JNIEnv *env, jobject thiz, jint port, jint device) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    try {
        if (s_loadedSystem == "nes" && (device == 4 || device == 0x102)) {
            device = 0x102; // FCEUmm RETRO_DEVICE_ZAPPER
        }
        if (s_activeCore.handle && s_activeCore.set_controller_port_device) {
            s_activeCore.set_controller_port_device(port, device);
            LOGI("Configured controller port %d as device %d on active core", port, device);
        } else if (s_activeCore.loadedPath == "builtin" && s_loadedSystem == "snes" && s_isRomLoaded) {
            ::retro_set_controller_port_device(port, device);
            LOGI("Configured controller port %d as device %d on Snes9x", port, device);
        } else {
            LOGI("Controller port %d device %d cached (core not yet loaded)", port, device);
        }
    } catch (...) {
        LOGE("Exception in setControllerPortDevice");
    }
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setSolarSensorLevel(JNIEnv *env, jobject thiz, jint level) {
    int prev = s_solarSensorLevel.exchange(level, std::memory_order_release);
    if (prev != level) {
        setAllVariablesUpdated();
    }
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getSolarSensorLevel(JNIEnv *env, jobject thiz) {
    return s_solarSensorLevel.load(std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setAccelerometerData(JNIEnv *env, jobject thiz, jfloat x, jfloat y, jfloat z) {
    s_accelX.store(x, std::memory_order_relaxed);
    s_accelY.store(y, std::memory_order_relaxed);
    s_accelZ.store(z, std::memory_order_relaxed);
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setGbPrinterEnabled(JNIEnv *env, jobject thiz, jboolean enabled) {
    (void)env; (void)thiz;
    bool en = (enabled == JNI_TRUE);
    if (en) {
        if (s_isLinkActive.load(std::memory_order_relaxed) ||
            s_gbWirelessRole.load(std::memory_order_relaxed) != 0) {
            LOGW("GB Printer: cannot enable while Link Cable multiplayer is active");
            s_gbPrinterEnabled.store(false, std::memory_order_release);
            return;
        }
        // Mutual exclusivity: enabling Printer disables GB Rumble
        s_gbRumbleEnabled.store(false, std::memory_order_release);
        s_rumbleStrong.store(0, std::memory_order_relaxed);
        s_rumbleWeak.store(0, std::memory_order_relaxed);
        s_activeRumbleStrength.store(0, std::memory_order_release);
        s_pendingRumbleStrength.store(0, std::memory_order_release);
        s_printerLoggedFirstSync.store(false, std::memory_order_relaxed);
        {
            std::lock_guard<std::mutex> plock(s_printerMutex);
            s_printerRxState = 0;
            s_printerStatus = 0x00;
            s_printerBusyPollsRemaining = 0;
            s_printerPayload.clear();
            s_printerTileBuffer.clear();
            s_printerAccumulatedPixels.clear();
        }
        s_gbPrinterEnabled.store(true, std::memory_order_release);
        std::lock_guard<std::mutex> lock(s_coreMutex);
        if ((s_loadedSystem == "gb" || s_loadedSystem == "gbc") && s_isRomLoaded) {
            attachGbPrinterSioDriver(s_activeCore);
        }
        setAllVariablesUpdated();
    } else {
        s_gbPrinterEnabled.store(false, std::memory_order_release);
        {
            std::lock_guard<std::mutex> plock(s_printerMutex);
            flushPrinterAccumulatedLocked();
        }
        std::lock_guard<std::mutex> lock(s_coreMutex);
        detachGbPrinterSioDriver();
    }
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setGbRumbleEnabled(JNIEnv *env, jobject thiz, jboolean enabled) {
    (void)env; (void)thiz;
    bool en = (enabled == JNI_TRUE);
    s_gbRumbleEnabled.store(en, std::memory_order_release);
    if (en) {
        // Mutual exclusivity: enabling Rumble disables GB Printer
        s_gbPrinterEnabled.store(false, std::memory_order_release);
        {
            std::lock_guard<std::mutex> plock(s_printerMutex);
            flushPrinterAccumulatedLocked();
        }
        std::lock_guard<std::mutex> lock(s_coreMutex);
        detachGbPrinterSioDriver();
    } else {
        s_rumbleStrong.store(0, std::memory_order_relaxed);
        s_rumbleWeak.store(0, std::memory_order_relaxed);
        s_activeRumbleStrength.store(0, std::memory_order_release);
        s_pendingRumbleStrength.store(0, std::memory_order_release);
    }
    if (s_loadedSystem == "gb" || s_loadedSystem == "gbc") {
        setAllVariablesUpdated();
    }
    LOGI("GB Rumble: %s", en ? "ON" : "OFF");
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_hasPendingPrinterImage(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    return s_hasPendingPrinterImage.load(std::memory_order_acquire) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_pullPrinterImageDimensions(JNIEnv *env, jobject thiz, jintArray out_dims) {
    (void)thiz;
    if (out_dims == nullptr || env->GetArrayLength(out_dims) < 2) return JNI_FALSE;
    std::lock_guard<std::mutex> plock(s_printerMutex);
    if (!s_hasPendingPrinterImage.load(std::memory_order_acquire) || s_printerReadyPixels.empty()) {
        return JNI_FALSE;
    }
    jint dims[2] = { s_printerReadyWidth, s_printerReadyHeight };
    env->SetIntArrayRegion(out_dims, 0, 2, dims);
    return JNI_TRUE;
}

JNIEXPORT jintArray JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_pullPrinterImagePixels(JNIEnv *env, jobject thiz) {
    (void)thiz;
    std::lock_guard<std::mutex> plock(s_printerMutex);
    if (!s_hasPendingPrinterImage.load(std::memory_order_acquire) || s_printerReadyPixels.empty()) {
        return nullptr;
    }
    jsize count = static_cast<jsize>(s_printerReadyPixels.size());
    jintArray arr = env->NewIntArray(count);
    if (!arr) return nullptr;
    env->SetIntArrayRegion(arr, 0, count, reinterpret_cast<const jint*>(s_printerReadyPixels.data()));
    s_printerReadyPixels.clear();
    s_printerReadyWidth = 0;
    s_printerReadyHeight = 0;
    s_hasPendingPrinterImage.store(false, std::memory_order_release);
    return arr;
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setN64RumblePakEnabled(JNIEnv *env, jobject thiz, jboolean enabled) {
    (void)env; (void)thiz;
    s_n64Pak1Rumble.store(enabled, std::memory_order_relaxed);
    s_n64PakMode.store(enabled ? 2 : 1, std::memory_order_relaxed);
    if (!enabled) {
        s_rumbleStrong.store(0, std::memory_order_relaxed);
        s_rumbleWeak.store(0, std::memory_order_relaxed);
        s_activeRumbleStrength.store(0, std::memory_order_release);
        s_pendingRumbleStrength.store(0, std::memory_order_release);
    }
    setAllVariablesUpdated();
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setN64PakMode(JNIEnv *env, jobject thiz, jint mode) {
    (void)env; (void)thiz;
    int m = (mode < 0 || mode > 3) ? 2 : static_cast<int>(mode);
    s_n64PakMode.store(m, std::memory_order_relaxed);
    s_n64Pak1Rumble.store(m == 2, std::memory_order_relaxed);
    if (m != 2) {
        s_rumbleStrong.store(0, std::memory_order_relaxed);
        s_rumbleWeak.store(0, std::memory_order_relaxed);
        s_activeRumbleStrength.store(0, std::memory_order_release);
        s_pendingRumbleStrength.store(0, std::memory_order_release);
    }
    LOGI("N64 pak1 -> %s (mode=%d, tpak=%d)", currentN64Pak1Value(), m, s_tpakActive.load() ? 1 : 0);
    setAllVariablesUpdated();
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setTransferPakGbRom(JNIEnv *env, jobject thiz, jstring jromPath, jstring jsavPath) {
    (void)thiz;
    std::string romPath;
    std::string savPath;
    if (jromPath) {
        const char *r = env->GetStringUTFChars(jromPath, nullptr);
        if (r) {
            romPath = r;
            env->ReleaseStringUTFChars(jromPath, r);
        }
    }
    if (jsavPath) {
        const char *s = env->GetStringUTFChars(jsavPath, nullptr);
        if (s) {
            savPath = s;
            env->ReleaseStringUTFChars(jsavPath, s);
        }
    }

    {
        std::lock_guard<std::mutex> lock(s_tpakMutex);
        s_tpakRomPath = romPath;
        s_tpakRamPath = savPath;
        s_tpakActive.store(!romPath.empty(), std::memory_order_release);
    }

    syncTransferPakPathsToCore();
    setAllVariablesUpdated();
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_isTransferPakActive(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    return s_tpakActive.load(std::memory_order_relaxed) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_pullRumbleStrength(JNIEnv *env, jobject thiz) {
    return static_cast<jint>(s_pendingRumbleStrength.exchange(0, std::memory_order_relaxed));
}



JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_cheatReset(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    std::lock_guard<std::mutex> lock(s_coreMutex);
    SAFE_NATIVE_EXEC({
        if (s_activeCore.cheat_reset) {
            s_activeCore.cheat_reset();
        }
        if (s_linkCore.cheat_reset) {
            s_linkCore.cheat_reset();
        }
    }, {});
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_cheatSet(JNIEnv *env, jobject thiz, jint index, jboolean enabled, jstring jcode) {
    if (!jcode) return;
    const char *code = env->GetStringUTFChars(jcode, nullptr);
    if (!code) return;

    std::lock_guard<std::mutex> lock(s_coreMutex);
    SAFE_NATIVE_EXEC({
        if (s_activeCore.cheat_set) {
            s_activeCore.cheat_set((unsigned)index, enabled == JNI_TRUE, code);
        }
        if (s_linkCore.cheat_set) {
            s_linkCore.cheat_set((unsigned)index, enabled == JNI_TRUE, code);
        }
    }, {});

    env->ReleaseStringUTFChars(jcode, code);
}

// ============================================================================
// RETROACHIEVEMENTS LIVE RAM MEMORY ACCESS (MULTI-CONSOLE READ BRIDGE)
// Supports GBA, N64, Genesis, NES, GB, GBC, PSX, NDS, SNES
// ============================================================================

static int readCoreMemoryByteInternal(uint32_t address) {
    // 1. Check cached memory map descriptors (mGBA, etc.)
    {
        std::lock_guard<std::mutex> lock(s_mmapMutex);
        if (!s_cachedMemoryDescriptors.empty()) {
            uint32_t target_bus_address = address;
            // Map flat RetroAchievements address to GBA hardware bus address if needed
            if (s_loadedSystem == "gba") {
                if (address < 0x008000) {
                    target_bus_address = 0x03000000 + address; // IWRAM (32KB)
                } else if (address < 0x048000) {
                    target_bus_address = 0x02000000 + (address - 0x008000); // EWRAM (256KB)
                } else if (address < 0x058000) {
                    target_bus_address = 0x0E000000 + (address - 0x048000); // Cartridge SRAM (64KB)
                }
            }

            for (const auto &desc : s_cachedMemoryDescriptors) {
                if (!desc.ptr) continue;
                if (desc.select == 0) {
                    if (target_bus_address >= desc.start && target_bus_address < desc.start + desc.len) {
                        size_t off = target_bus_address - desc.start;
                        return static_cast<const uint8_t*>(desc.ptr)[desc.offset + off];
                    }
                } else {
                    if (((desc.start ^ target_bus_address) & desc.select) == 0) {
                        uint32_t reduced = target_bus_address - (uint32_t)desc.start;
                        uint32_t disconnect_mask = (uint32_t)desc.disconnect;
                        while (disconnect_mask) {
                            const uint32_t tmp = (disconnect_mask - 1) & ~disconnect_mask;
                            reduced = (reduced & tmp) | ((reduced >> 1) & ~tmp);
                            disconnect_mask = (disconnect_mask & (disconnect_mask - 1)) >> 1;
                        }
                        if (reduced < desc.len) {
                            return static_cast<const uint8_t*>(desc.ptr)[desc.offset + reduced];
                        }
                    }
                }
            }
        }
    }

    // 2. Standard Libretro memory buffers (System RAM and Save/Cartridge RAM)
    void* sys_ram = (s_activeCore.handle && s_activeCore.get_memory_data)
            ? s_activeCore.get_memory_data(RETRO_MEMORY_SYSTEM_RAM)
            : ::retro_get_memory_data(RETRO_MEMORY_SYSTEM_RAM);
    size_t sys_size = (s_activeCore.handle && s_activeCore.get_memory_size)
            ? s_activeCore.get_memory_size(RETRO_MEMORY_SYSTEM_RAM)
            : ::retro_get_memory_size(RETRO_MEMORY_SYSTEM_RAM);

    void* save_ram = (s_activeCore.handle && s_activeCore.get_memory_data)
            ? s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM)
            : ::retro_get_memory_data(RETRO_MEMORY_SAVE_RAM);
    size_t save_size = (s_activeCore.handle && s_activeCore.get_memory_size)
            ? s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM)
            : ::retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);

    if (s_loadedSystem == "nes") {
        if (address < 0x2000 && sys_ram && sys_size > 0) {
            return static_cast<const uint8_t*>(sys_ram)[address & 0x7FF];
        }
        if (address >= 0x6000 && address < 0x8000 && save_ram && save_size > 0) {
            size_t off = address - 0x6000;
            if (off < save_size) return static_cast<const uint8_t*>(save_ram)[off];
        }
    } else if (s_loadedSystem == "gb" || s_loadedSystem == "gbc") {
        if (address >= 0xA000 && address < 0xC000 && save_ram && save_size > 0) {
            size_t off = address - 0xA000;
            return static_cast<const uint8_t*>(save_ram)[off % save_size];
        }
        if (address >= 0xC000 && address < 0x10000 && sys_ram && sys_size > 0) {
            size_t off = address - 0xC000;
            return static_cast<const uint8_t*>(sys_ram)[off % sys_size];
        }
        if (address < sys_size && sys_ram) {
            return static_cast<const uint8_t*>(sys_ram)[address];
        }
    } else if (s_loadedSystem == "genesis") {
        if (address < 0x10000 && sys_ram && sys_size > 0) {
            return static_cast<const uint8_t*>(sys_ram)[address & 0xFFFF];
        }
        if (address >= 0x10000 && address < 0x20000 && save_ram && save_size > 0) {
            size_t off = address - 0x10000;
            if (off < save_size) return static_cast<const uint8_t*>(save_ram)[off];
        }
    } else if (s_loadedSystem == "snes") {
        if (address >= 0x7E0000 && address < 0x800000) {
            address -= 0x7E0000;
        }
        if (sys_ram && address < sys_size) {
            return static_cast<const uint8_t*>(sys_ram)[address];
        }
    }

    if (sys_ram && sys_size > 0 && address < sys_size) {
        return static_cast<const uint8_t*>(sys_ram)[address];
    }
    if (save_ram && save_size > 0 && address < save_size) {
        return static_cast<const uint8_t*>(save_ram)[address];
    }

    return -1;
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getSystemRamSize(JNIEnv *env, jobject thiz) {
    std::lock_guard<std::mutex> lock(s_coreMutex);
    if (s_loadedSystem == "gba") {
        return 0x58000; // 352 KB: IWRAM (32KB) + EWRAM (256KB) + Cartridge SRAM (64KB)
    }
    if (s_loadedSystem == "genesis") {
        return 0x20000; // 128 KB: 68k System RAM (64KB) + Cartridge Save RAM (64KB)
    }
    if (s_loadedSystem == "gb" || s_loadedSystem == "gbc") {
        return 0x10000; // 64 KB flat Game Boy address space (0x0000..0xFFFF)
    }
    if (s_loadedSystem == "nes") {
        return 0x10000; // 64 KB NES address space
    }
    size_t ramSize = (s_activeCore.handle && s_activeCore.get_memory_size)
            ? s_activeCore.get_memory_size(RETRO_MEMORY_SYSTEM_RAM)
            : ::retro_get_memory_size(RETRO_MEMORY_SYSTEM_RAM);
    if (ramSize == 0) {
        std::lock_guard<std::mutex> mlock(s_mmapMutex);
        if (!s_cachedMemoryDescriptors.empty()) {
            return 0x58000;
        }
    }
    return (jint)ramSize;
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_readSystemRamByte(JNIEnv *env, jobject thiz, jint address) {
    bool isGbBackgroundLink = (s_loadedSystem == "gb") &&
                              (s_isLinkActive.load(std::memory_order_relaxed) ||
                               s_gbWirelessRole.load(std::memory_order_relaxed) != 0);
    std::unique_lock<std::mutex> lock(s_coreMutex, std::defer_lock);
    if (!isGbBackgroundLink) {
        lock.lock();
    }
    if (address < 0) return -1;
    if (s_isLinkActive.load(std::memory_order_relaxed)) return -1;
    return readCoreMemoryByteInternal((uint32_t)address);
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_readSystemRam(
        JNIEnv *env, jobject thiz, jbyteArray out_buffer, jint offset, jint length) {
    bool isGbBackgroundLink = (s_loadedSystem == "gb") &&
                              (s_isLinkActive.load(std::memory_order_relaxed) ||
                               s_gbWirelessRole.load(std::memory_order_relaxed) != 0);
    std::unique_lock<std::mutex> lock(s_coreMutex, std::defer_lock);
    if (!isGbBackgroundLink) {
        lock.lock();
    }
    if (s_isLinkActive.load(std::memory_order_relaxed)) return 0;
    if (!out_buffer || offset < 0 || length <= 0) return 0;

    jsize outLen = env->GetArrayLength(out_buffer);
    if (offset >= outLen) return 0;
    size_t reqLen = std::min((size_t)length, (size_t)(outLen - offset));

    void* sys_ram = (s_activeCore.handle && s_activeCore.get_memory_data)
            ? s_activeCore.get_memory_data(RETRO_MEMORY_SYSTEM_RAM)
            : ::retro_get_memory_data(RETRO_MEMORY_SYSTEM_RAM);
    size_t sys_size = (s_activeCore.handle && s_activeCore.get_memory_size)
            ? s_activeCore.get_memory_size(RETRO_MEMORY_SYSTEM_RAM)
            : ::retro_get_memory_size(RETRO_MEMORY_SYSTEM_RAM);

    void* save_ram = (s_activeCore.handle && s_activeCore.get_memory_data)
            ? s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM)
            : ::retro_get_memory_data(RETRO_MEMORY_SAVE_RAM);
    size_t save_size = (s_activeCore.handle && s_activeCore.get_memory_size)
            ? s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM)
            : ::retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);

    // 1. Genesis / Mega Drive (Genesis Plus GX): 64KB 68k RAM (0x0000..0xFFFF) + Cartridge Save RAM (0x10000..0x1FFFF)
    if (s_loadedSystem == "genesis") {
        size_t written = 0;
        size_t off = (size_t)offset;
        size_t len = reqLen;

        // Part 1: System RAM (0x0000..0xFFFF)
        if (off < 0x10000 && sys_ram && sys_size > 0) {
            size_t copyLen = std::min(len, 0x10000 - off);
            copyLen = std::min(copyLen, sys_size - std::min(off, sys_size));
            if (copyLen > 0) {
                env->SetByteArrayRegion(out_buffer, 0, (jsize)copyLen, (const jbyte*)sys_ram + off);
                written += copyLen;
            }
        }
        // Part 2: Cartridge Save RAM (0x10000..0x1FFFF)
        if (off + len > 0x10000 && save_ram && save_size > 0) {
            size_t sramStart = (off < 0x10000) ? 0 : (off - 0x10000);
            size_t bufOffset = (off < 0x10000) ? (0x10000 - off) : 0;
            size_t remainingLen = (off + len) - std::max((size_t)0x10000, off);
            size_t copyLen = std::min(remainingLen, save_size - std::min(sramStart, save_size));
            if (copyLen > 0) {
                env->SetByteArrayRegion(out_buffer, (jsize)bufOffset, (jsize)copyLen, (const jbyte*)save_ram + sramStart);
                written = std::max(written, bufOffset + copyLen);
            }
        }
        return (jint)written;
    }

    // 2. Game Boy / Game Boy Color (Gambatte): Full 64KB address space
    if (s_loadedSystem == "gb" || s_loadedSystem == "gbc") {
        std::lock_guard<std::mutex> mlock(s_mmapMutex);
        if (!s_cachedMemoryDescriptors.empty()) {
            for (const auto &desc : s_cachedMemoryDescriptors) {
                if (!desc.ptr || desc.select != 0) continue;
                size_t dStart = desc.start;
                size_t dEnd = desc.start + desc.len;
                size_t reqStart = (size_t)offset;
                size_t reqEnd = (size_t)(offset + reqLen);
                if (dEnd > reqStart && dStart < reqEnd) {
                    size_t overlapStart = std::max(dStart, reqStart);
                    size_t overlapEnd = std::min(dEnd, reqEnd);
                    size_t copyLen = overlapEnd - overlapStart;
                    size_t srcOffset = desc.offset + (overlapStart - dStart);
                    size_t dstOffset = overlapStart - reqStart;
                    env->SetByteArrayRegion(out_buffer, (jsize)dstOffset, (jsize)copyLen, (const jbyte*)desc.ptr + srcOffset);
                }
            }
            return (jint)reqLen;
        }
        // Fallback: copy sys_ram to WRAM (0xC000) and save_ram to Cart RAM (0xA000)
        if (sys_ram && sys_size > 0) {
            size_t wramStart = 0xC000;
            if ((size_t)offset < wramStart + sys_size && (size_t)(offset + reqLen) > wramStart) {
                size_t oStart = std::max((size_t)offset, wramStart);
                size_t oEnd = std::min((size_t)(offset + reqLen), wramStart + sys_size);
                env->SetByteArrayRegion(out_buffer, (jsize)(oStart - offset), (jsize)(oEnd - oStart), (const jbyte*)sys_ram + (oStart - wramStart));
            }
        }
        if (save_ram && save_size > 0) {
            size_t sramStart = 0xA000;
            if ((size_t)offset < sramStart + save_size && (size_t)(offset + reqLen) > sramStart) {
                size_t oStart = std::max((size_t)offset, sramStart);
                size_t oEnd = std::min((size_t)(offset + reqLen), sramStart + save_size);
                env->SetByteArrayRegion(out_buffer, (jsize)(oStart - offset), (jsize)(oEnd - oStart), (const jbyte*)save_ram + (oStart - sramStart));
            }
        }
        return (jint)reqLen;
    }

    // 3. GBA (mGBA): IWRAM (32KB), EWRAM (256KB), Cartridge SRAM (64KB)
    if (s_loadedSystem == "gba") {
        std::lock_guard<std::mutex> mlock(s_mmapMutex);
        if (s_cachedMemoryDescriptors.empty() && s_isLinkActive.load(std::memory_order_relaxed)) {
            void* sp = get_sp_manager_ptr();
            if (sp) {
                uint8_t* p1 = static_cast<uint8_t*>(sp);
                void* p1Core = *reinterpret_cast<void**>(p1 + PLAYER_CORE_OFF);
                void* p1Board = p1Core ? *reinterpret_cast<void**>(p1Core) : nullptr;
                if (p1Board) {
                    const uint8_t* ewram_ptr = *reinterpret_cast<const uint8_t**>(static_cast<uint8_t*>(p1Board) + 5 * sizeof(void*));
                    const uint8_t* iwram_ptr = *reinterpret_cast<const uint8_t**>(static_cast<uint8_t*>(p1Board) + 6 * sizeof(void*));
                    const uint8_t* sram_ptr  = *reinterpret_cast<const uint8_t**>(p1 + PLAYER_SAVEDATA_OFF);
                    size_t reqStart = (size_t)offset;
                    size_t reqEnd = (size_t)(offset + reqLen);
                    if (iwram_ptr && reqStart < 0x8000) {
                        size_t oStart = reqStart;
                        size_t oEnd = std::min(reqEnd, (size_t)0x8000);
                        env->SetByteArrayRegion(out_buffer, (jsize)(oStart - reqStart), (jsize)(oEnd - oStart), (const jbyte*)iwram_ptr + oStart);
                    }
                    if (ewram_ptr && reqEnd > 0x8000 && reqStart < 0x48000) {
                        size_t oStart = std::max(reqStart, (size_t)0x8000);
                        size_t oEnd = std::min(reqEnd, (size_t)0x48000);
                        env->SetByteArrayRegion(out_buffer, (jsize)(oStart - reqStart), (jsize)(oEnd - oStart), (const jbyte*)ewram_ptr + (oStart - 0x8000));
                    }
                    if (sram_ptr && reqEnd > 0x48000 && reqStart < 0x58000) {
                        size_t oStart = std::max(reqStart, (size_t)0x48000);
                        size_t oEnd = std::min(reqEnd, (size_t)0x58000);
                        env->SetByteArrayRegion(out_buffer, (jsize)(oStart - reqStart), (jsize)(oEnd - oStart), (const jbyte*)sram_ptr + (oStart - 0x48000));
                    }
                    return (jint)reqLen;
                }
            }
        }
        if (!s_cachedMemoryDescriptors.empty()) {
            const uint8_t* iwram_ptr = nullptr; size_t iwram_len = 0;
            const uint8_t* ewram_ptr = nullptr; size_t ewram_len = 0;
            const uint8_t* sram_ptr  = nullptr; size_t sram_len  = 0;

            for (const auto &desc : s_cachedMemoryDescriptors) {
                if (!desc.ptr) continue;
                if ((desc.start & 0xFF000000) == 0x03000000) {
                    iwram_ptr = static_cast<const uint8_t*>(desc.ptr) + desc.offset;
                    iwram_len = desc.len;
                } else if ((desc.start & 0xFF000000) == 0x02000000) {
                    ewram_ptr = static_cast<const uint8_t*>(desc.ptr) + desc.offset;
                    ewram_len = desc.len;
                } else if ((desc.start & 0xFF000000) == 0x0E000000) {
                    sram_ptr = static_cast<const uint8_t*>(desc.ptr) + desc.offset;
                    sram_len = desc.len;
                }
            }

            size_t reqStart = (size_t)offset;
            size_t reqEnd = (size_t)(offset + reqLen);

            // Copy IWRAM (0x000000..0x007FFF)
            if (iwram_ptr && reqStart < 0x8000) {
                size_t oStart = reqStart;
                size_t oEnd = std::min(reqEnd, (size_t)0x8000);
                size_t cLen = std::min(oEnd - oStart, iwram_len - std::min(oStart, iwram_len));
                if (cLen > 0) env->SetByteArrayRegion(out_buffer, (jsize)(oStart - reqStart), (jsize)cLen, (const jbyte*)iwram_ptr + oStart);
            }
            // Copy EWRAM (0x008000..0x047FFF)
            if (ewram_ptr && reqEnd > 0x8000 && reqStart < 0x48000) {
                size_t oStart = std::max(reqStart, (size_t)0x8000);
                size_t oEnd = std::min(reqEnd, (size_t)0x48000);
                size_t srcOff = oStart - 0x8000;
                size_t cLen = std::min(oEnd - oStart, ewram_len - std::min(srcOff, ewram_len));
                if (cLen > 0) env->SetByteArrayRegion(out_buffer, (jsize)(oStart - reqStart), (jsize)cLen, (const jbyte*)ewram_ptr + srcOff);
            }
            // Copy SRAM (0x048000..0x057FFF)
            if (sram_ptr && reqEnd > 0x48000 && reqStart < 0x58000) {
                size_t oStart = std::max(reqStart, (size_t)0x48000);
                size_t oEnd = std::min(reqEnd, (size_t)0x58000);
                size_t srcOff = oStart - 0x48000;
                size_t cLen = std::min(oEnd - oStart, sram_len - std::min(srcOff, sram_len));
                if (cLen > 0) env->SetByteArrayRegion(out_buffer, (jsize)(oStart - reqStart), (jsize)cLen, (const jbyte*)sram_ptr + srcOff);
            }
            return (jint)reqLen;
        }
    }

    // 4. NES: System RAM (2KB) mirrored across 0x0000..0x1FFF + Save RAM at 0x6000..0x7FFF
    if (s_loadedSystem == "nes" && sys_ram && sys_size > 0) {
        const size_t NES_RAM_SIZE = 2048;
        const jbyte* sram_bytes = (const jbyte*)sys_ram;
        size_t off = (size_t)offset;
        size_t len = reqLen;
        if (off < 0x2000) {
            size_t maxCopy = std::min(len, 0x2000 - off);
            for (size_t i = 0; i < maxCopy; ++i) {
                jbyte b = sram_bytes[(off + i) % NES_RAM_SIZE];
                env->SetByteArrayRegion(out_buffer, (jsize)i, 1, &b);
            }
        }
        if (off + len > 0x6000 && save_ram && save_size > 0) {
            size_t sStart = (off < 0x6000) ? 0 : (off - 0x6000);
            size_t bOff = (off < 0x6000) ? (0x6000 - off) : 0;
            size_t rem = (off + len) - std::max((size_t)0x6000, off);
            size_t cLen = std::min(rem, save_size - std::min(sStart, save_size));
            if (cLen > 0) env->SetByteArrayRegion(out_buffer, (jsize)bOff, (jsize)cLen, (const jbyte*)save_ram + sStart);
        }
        return (jint)reqLen;
    }

    // 5. Default bulk path (SNES, PSX, N64, NDS, etc.): direct contiguous memory copy
    if (sys_ram && sys_size > 0 && (size_t)offset < sys_size) {
        size_t toCopy = std::min(reqLen, sys_size - (size_t)offset);
        env->SetByteArrayRegion(out_buffer, 0, (jsize)toCopy, (const jbyte*)sys_ram + offset);
        return (jint)toCopy;
    }

    return 0;
}

extern "C" void sf_mp_set_profile(int profile);

extern "C"
JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setMpProfile(JNIEnv *env, jobject thiz, jint profile) {
    sf_mp_set_profile((int)profile);
}

static unsigned disk_get_num_images() {
    if (s_hasDiskControlExt && s_diskControlExt.get_num_images) {
        return s_diskControlExt.get_num_images();
    }
    if (s_hasDiskControl && s_diskControl.get_num_images) {
        return s_diskControl.get_num_images();
    }
    return 0;
}

static unsigned disk_get_image_index() {
    if (s_hasDiskControlExt && s_diskControlExt.get_image_index) {
        return s_diskControlExt.get_image_index();
    }
    if (s_hasDiskControl && s_diskControl.get_image_index) {
        return s_diskControl.get_image_index();
    }
    return 0;
}

static bool disk_get_eject_state() {
    if (s_hasDiskControlExt && s_diskControlExt.get_eject_state) {
        return s_diskControlExt.get_eject_state();
    }
    if (s_hasDiskControl && s_diskControl.get_eject_state) {
        return s_diskControl.get_eject_state();
    }
    return false;
}

static bool disk_set_eject_state(bool ejected) {
    if (s_hasDiskControlExt && s_diskControlExt.set_eject_state) {
        return s_diskControlExt.set_eject_state(ejected);
    }
    if (s_hasDiskControl && s_diskControl.set_eject_state) {
        return s_diskControl.set_eject_state(ejected);
    }
    return false;
}

static bool disk_set_image_index(unsigned index) {
    if (s_hasDiskControlExt && s_diskControlExt.set_image_index) {
        return s_diskControlExt.set_image_index(index);
    }
    if (s_hasDiskControl && s_diskControl.set_image_index) {
        return s_diskControl.set_image_index(index);
    }
    return false;
}

static bool disk_add_image_index(const char* fullPath) {
    bool hasExt = (s_hasDiskControlExt && s_diskControlExt.add_image_index && s_diskControlExt.replace_image_index);
    bool hasLegacy = (s_hasDiskControl && s_diskControl.add_image_index && s_diskControl.replace_image_index);
    if (!hasExt && !hasLegacy) {
        LOGE("disk_add_image_index: No disk control interface available!");
        return false;
    }
    
    if (!disk_get_eject_state()) {
        disk_set_eject_state(true);
    }

    bool added = false;
    if (hasExt) {
        added = s_diskControlExt.add_image_index();
    } else {
        added = s_diskControl.add_image_index();
    }

    if (!added) {
        LOGE("disk_add_image_index: add_image_index callback failed!");
        return false;
    }

    unsigned newIndex = disk_get_num_images();
    if (newIndex == 0) return false;
    newIndex -= 1;

    struct retro_game_info info = {};
    info.path = fullPath;
    info.data = nullptr;
    info.size = 0;
    info.meta = nullptr;

    bool replaced = false;
    if (hasExt) {
        replaced = s_diskControlExt.replace_image_index(newIndex, &info);
    } else {
        replaced = s_diskControl.replace_image_index(newIndex, &info);
    }

    if (!replaced) {
        LOGE("disk_add_image_index: replace_image_index failed for index %u path %s", newIndex, fullPath);
        return false;
    }

    disk_set_image_index(newIndex);
    disk_set_eject_state(false);

    LOGI("disk_add_image_index: successfully loaded disc index %u from %s", newIndex, fullPath);
    return true;
}

static std::string disk_get_image_label(unsigned index) {
    char buf[256] = {};
    if (s_hasDiskControlExt && s_diskControlExt.get_image_label) {
        if (s_diskControlExt.get_image_label(index, buf, sizeof(buf))) {
            return std::string(buf);
        }
    }
    if (s_hasDiskControlExt && s_diskControlExt.get_image_path) {
        if (s_diskControlExt.get_image_path(index, buf, sizeof(buf))) {
            std::string p(buf);
            size_t slash = p.find_last_of("/\\");
            if (slash != std::string::npos) return p.substr(slash + 1);
            return p;
        }
    }
    return "Disco " + std::to_string(index + 1);
}

extern "C" {

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_diskGetNumImages(JNIEnv *env, jobject thiz) {
    return (jint)disk_get_num_images();
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_diskGetImageIndex(JNIEnv *env, jobject thiz) {
    return (jint)disk_get_image_index();
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_diskGetEjectState(JNIEnv *env, jobject thiz) {
    return disk_get_eject_state() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_diskSetEjectState(JNIEnv *env, jobject thiz, jboolean ejected) {
    return disk_set_eject_state(ejected == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_diskSetImageIndex(JNIEnv *env, jobject thiz, jint index) {
    return disk_set_image_index((unsigned)index) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_diskAddImageIndex(JNIEnv *env, jobject thiz, jstring jpath) {
    if (!jpath) return JNI_FALSE;
    const char* pathStr = env->GetStringUTFChars(jpath, nullptr);
    if (!pathStr) return JNI_FALSE;
    bool res = disk_add_image_index(pathStr);
    env->ReleaseStringUTFChars(jpath, pathStr);
    return res ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_diskGetImageLabel(JNIEnv *env, jobject thiz, jint index) {
    std::string label = disk_get_image_label((unsigned)index);
    return env->NewStringUTF(label.c_str());
}

// ===========================================================================
// Extensiones unificadas SF-Pocket: Rumble activo, Diorama 2.5D, RTC GB/GBC
// (via RETRO_MEMORY_RTC estándar compatible con Gambatte) y GBA Wireless P2P
// ===========================================================================
#ifndef RETRO_MEMORY_RTC
#define RETRO_MEMORY_RTC 3
#endif

static std::atomic<int> s_gbaWirelessRole{0};
static std::string s_gbaWirelessLocalSavePath = "";
static std::string s_gbaWirelessRemoteSavePath = "";

typedef uint16_t (*GBASIOWriteSIOCNT_fn)(void* sio, uint16_t value);
typedef uint16_t (*GBASIOWriteRegister_fn)(void* sio, uint32_t address, uint16_t value);
typedef uint16_t (*GBASIODriverWriteReg_fn)(void* driver, uint32_t address, uint16_t value);

static GBASIOWriteSIOCNT_fn   s_fnGBASIOWriteSIOCNT   = nullptr;
static GBASIOWriteRegister_fn s_fnGBASIOWriteRegister = nullptr;

static std::atomic<uint16_t> s_localGbaSioRcnt{0x8000};
static std::atomic<uint16_t> s_localGbaSioCnt{0x0000};
static std::atomic<uint16_t> s_localGbaSioMltSend{0xFFFF};
static std::atomic<uint16_t> s_localGbaSioData32Lo{0xFFFF};
static std::atomic<uint16_t> s_localGbaSioData32Hi{0xFFFF};
static std::atomic<bool>     s_localGbaSioDirty{false};
static std::atomic<bool>     s_localGbaSioTransferTriggered{false};
static uint64_t              s_lastPulledGbaFrame{0};
static int                   s_lastPulledGbaPadMask{-1};
static GBASIODriverWriteReg_fn s_realLocalDriverWriteReg = nullptr;
static void*                   s_hookedLocalDriverPtr    = nullptr;

static void resolveGbaSioSymbols() {
    if (!s_activeCore.handle) return;
    s_fnGBASIOWriteSIOCNT = reinterpret_cast<GBASIOWriteSIOCNT_fn>(dlsym(s_activeCore.handle, "GBASIOWriteSIOCNT"));
    s_fnGBASIOWriteRegister = reinterpret_cast<GBASIOWriteRegister_fn>(dlsym(s_activeCore.handle, "GBASIOWriteRegister"));
}

static uint16_t hooked_gba_sio_driver_write_reg(void* driver, uint32_t address, uint16_t value) {
    switch (address) {
        case 0x120:
            s_localGbaSioData32Lo.store(value, std::memory_order_relaxed);
            s_localGbaSioDirty.store(true, std::memory_order_release);
            break;
        case 0x122:
            s_localGbaSioData32Hi.store(value, std::memory_order_relaxed);
            s_localGbaSioDirty.store(true, std::memory_order_release);
            break;
        case 0x128:
            s_localGbaSioCnt.store(value, std::memory_order_relaxed);
            if (value & 0x0080) {
                s_localGbaSioTransferTriggered.store(true, std::memory_order_release);
            }
            s_localGbaSioDirty.store(true, std::memory_order_release);
            break;
        case 0x12A:
            s_localGbaSioMltSend.store(value, std::memory_order_relaxed);
            s_localGbaSioDirty.store(true, std::memory_order_release);
            break;
        case 0x134:
            s_localGbaSioRcnt.store(value, std::memory_order_relaxed);
            s_localGbaSioDirty.store(true, std::memory_order_release);
            break;
        default:
            break;
    }
    if (s_realLocalDriverWriteReg) {
        return s_realLocalDriverWriteReg(driver, address, value);
    }
    return value;
}

static void* getVerifiedGbaPlayerSioPtr(int playerIndex) {
    if (s_loadedSystem != "gba" || !s_isLinkActive.load(std::memory_order_relaxed)) return nullptr;
    void* sp = get_sp_manager_ptr();
    if (!sp) return nullptr;
    uint8_t* playerSlot = static_cast<uint8_t*>(sp) + (playerIndex * SP_PLAYER_STRIDE);
    void* pCore = *reinterpret_cast<void**>(playerSlot + PLAYER_CORE_OFF);
    void* pBoard = pCore ? *reinterpret_cast<void**>(pCore) : nullptr;
    if (!pBoard) return nullptr;
    void** driverStruct = reinterpret_cast<void**>(playerSlot + PLAYER_DRIVER_OFF);
    void* candidateSio = driverStruct[0];
    if (candidateSio && *reinterpret_cast<void**>(candidateSio) == pBoard) {
        return candidateSio;
    }
    return nullptr;
}

static void installLocalGbaSioDriverHook(int localPlayerIndex) {
    void* sp = get_sp_manager_ptr();
    if (!sp) return;
    uint8_t* playerSlot = static_cast<uint8_t*>(sp) + (localPlayerIndex * SP_PLAYER_STRIDE);
    void* pCore = *reinterpret_cast<void**>(playerSlot + PLAYER_CORE_OFF);
    void* pBoard = pCore ? *reinterpret_cast<void**>(pCore) : nullptr;
    if (!pBoard) return;
    void** driverVtable = reinterpret_cast<void**>(playerSlot + PLAYER_DRIVER_OFF);
    void* candidateSio = driverVtable[0];
    if (!candidateSio || *reinterpret_cast<void**>(candidateSio) != pBoard) return;
    void* currentWriteFn = driverVtable[5];
    if (currentWriteFn && currentWriteFn != reinterpret_cast<void*>(hooked_gba_sio_driver_write_reg)) {
        s_realLocalDriverWriteReg = reinterpret_cast<GBASIODriverWriteReg_fn>(currentWriteFn);
        s_hookedLocalDriverPtr = driverVtable;
        driverVtable[5] = reinterpret_cast<void*>(hooked_gba_sio_driver_write_reg);
        LOGI("Installed GBASIODriver::writeRegister hook on player %d", localPlayerIndex);
    }
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getActiveRumbleStrength(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    return static_cast<jint>(s_activeRumbleStrength.load(std::memory_order_relaxed));
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_setDioramaLayerMaskEnabled(JNIEnv *env, jobject thiz, jboolean enabled) {
    (void)env; (void)thiz;
    // Blindaje N64: NO tocar s_variableUpdated aquí
    s_dioramaLayerTaggingEnabled.store(enabled == JNI_TRUE, std::memory_order_relaxed);
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_syncGbRtcClock(
    JNIEnv *env, jobject thiz, jint targetDayOfWeek, jint targetHour, jint targetMinute, jint targetSecond, jstring jsavePath) {
    (void)thiz;
    std::string targetSavePath = s_p1SavePath;
    if (jsavePath != nullptr) {
        const char* sp = env->GetStringUTFChars(jsavePath, nullptr);
        if (sp) {
            targetSavePath = sp;
            env->ReleaseStringUTFChars(jsavePath, sp);
        }
    }
    int d = ((targetDayOfWeek % 7) + 7) % 7;
    int h = ((targetHour % 24) + 24) % 24;
    int m = ((targetMinute % 60) + 60) % 60;
    int s = ((targetSecond % 60) + 60) % 60;

    std::lock_guard<std::mutex> lock(s_coreMutex);
    uint8_t wStartDay = 0, wStartHour = 0, wStartMinute = 0, wStartSecond = 0;
    const uint8_t* sramBytes = nullptr;
    size_t sramSize = 0;
    std::vector<uint8_t> diskSram;
    if (s_isRomLoaded && (s_loadedSystem == "gb" || s_loadedSystem == "gbc") &&
        s_activeCore.handle && s_activeCore.get_memory_data && s_activeCore.get_memory_size) {
        sramBytes = static_cast<const uint8_t*>(s_activeCore.get_memory_data(RETRO_MEMORY_SAVE_RAM));
        sramSize = s_activeCore.get_memory_size(RETRO_MEMORY_SAVE_RAM);
    } else if (!targetSavePath.empty()) {
        FILE* fs = fopen(targetSavePath.c_str(), "rb");
        if (fs) {
            fseek(fs, 0, SEEK_END);
            long fsz = ftell(fs);
            fseek(fs, 0, SEEK_SET);
            if (fsz >= 0x2050) {
                diskSram.resize(fsz);
                if (fread(diskSram.data(), 1, fsz, fs) == static_cast<size_t>(fsz)) {
                    sramBytes = diskSram.data();
                    sramSize = diskSram.size();
                }
            }
            fclose(fs);
        }
    }
    if (sramBytes && sramSize >= 0x2048) {
        wStartDay = sramBytes[0x2044] % 7;
        wStartHour = sramBytes[0x2045] % 24;
        wStartMinute = sramBytes[0x2046] % 60;
        wStartSecond = sramBytes[0x2047] % 60;
    }

    uint8_t rtcSec = static_cast<uint8_t>((60 + s - wStartSecond) % 60);
    int secCarry = (static_cast<int>(rtcSec) + wStartSecond >= 60) ? 1 : 0;
    uint8_t rtcMin = static_cast<uint8_t>((60 + m - wStartMinute - secCarry) % 60);
    int minCarry = (static_cast<int>(rtcMin) + wStartMinute + secCarry >= 60) ? 1 : 0;
    uint8_t rtcHour = static_cast<uint8_t>((24 + h - wStartHour - minCarry) % 24);
    int hourCarry = (static_cast<int>(rtcHour) + wStartHour + minCarry >= 24) ? 1 : 0;
    uint8_t rtcDaysLo = static_cast<uint8_t>((7 + d - ((wStartDay + hourCarry) % 7)) % 7);
    uint8_t newRegs[5] = { rtcSec, rtcMin, rtcHour, rtcDaysLo, 0x00 };
    int64_t nowEpoch = static_cast<int64_t>(time(nullptr));

    // Actualización segura vía RETRO_MEMORY_RTC estándar en Gambatte (sin offsets frágiles)
    if (s_isRomLoaded && (s_loadedSystem == "gb" || s_loadedSystem == "gbc") &&
        s_activeCore.handle && s_activeCore.get_memory_data && s_activeCore.get_memory_size) {
        void* rtcData = s_activeCore.get_memory_data(RETRO_MEMORY_RTC);
        size_t rtcSize = s_activeCore.get_memory_size(RETRO_MEMORY_RTC);
        if (rtcData && rtcSize >= 4) {
            uint8_t* r = static_cast<uint8_t*>(rtcData);
            r[0] = rtcSec;
            r[1] = rtcMin;
            r[2] = rtcHour;
            r[3] = rtcDaysLo;
            if (rtcSize >= 5) r[4] = 0x00;
            LOGI("syncGbRtcClock: RETRO_MEMORY_RTC updated (%zu bytes) -> D=%d %02d:%02d:%02d", rtcSize, d, h, m, s);
        }
    }
    if (!targetSavePath.empty()) {
        uint8_t rtcBlob[16] = {};
        rtcBlob[0] = 'R'; rtcBlob[1] = 'T'; rtcBlob[2] = 'C';
        std::memcpy(rtcBlob + 3, newRegs, 5);
        std::memcpy(rtcBlob + 8, &nowEpoch, 8);
        std::string rtcPath = targetSavePath + ".rtc";
        FILE* f = fopen(rtcPath.c_str(), "wb");
        if (f) {
            fwrite(rtcBlob, 1, sizeof(rtcBlob), f);
            fclose(f);
        }
    }
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_startGbaWirelessLink(
    JNIEnv *env, jobject thiz, jstring jcore_path, jint role, jstring jlocal_save_path, jstring jremote_save_path) {
    if (role != 1 && role != 2) return JNI_FALSE;
    if (s_loadedSystem != "gba" || s_romData.empty()) {
        LOGE("startGbaWirelessLink: GBA ROM must be loaded first");
        return JNI_FALSE;
    }

    std::string localSave = "";
    if (jlocal_save_path != nullptr) {
        const char* str = env->GetStringUTFChars(jlocal_save_path, nullptr);
        if (str) { localSave = str; env->ReleaseStringUTFChars(jlocal_save_path, str); }
    }
    std::string remoteSave = "";
    if (jremote_save_path != nullptr) {
        const char* str = env->GetStringUTFChars(jremote_save_path, nullptr);
        if (str) { remoteSave = str; env->ReleaseStringUTFChars(jremote_save_path, str); }
    }

    s_gbaWirelessRole.store(role, std::memory_order_release);
    s_gbaWirelessLocalSavePath = localSave;
    s_gbaWirelessRemoteSavePath = remoteSave;
    s_localGbaSioRcnt.store(0x8000, std::memory_order_relaxed);
    s_localGbaSioCnt.store(0x0000, std::memory_order_relaxed);
    s_localGbaSioMltSend.store(0xFFFF, std::memory_order_relaxed);
    s_localGbaSioData32Lo.store(0xFFFF, std::memory_order_relaxed);
    s_localGbaSioData32Hi.store(0xFFFF, std::memory_order_relaxed);
    s_localGbaSioDirty.store(false, std::memory_order_relaxed);
    s_localGbaSioTransferTriggered.store(false, std::memory_order_relaxed);
    s_lastPulledGbaFrame = 0;
    s_lastPulledGbaPadMask = -1;
    s_realLocalDriverWriteReg = nullptr;
    s_hookedLocalDriverPtr = nullptr;

    jstring jp1Save = (role == 1) ? jlocal_save_path : jremote_save_path;
    jstring jp2Save = (role == 1) ? jremote_save_path : jlocal_save_path;
    jstring jsys = env->NewStringUTF("gba");
    jstring jfname = env->NewStringUTF(s_loadedFilename.empty() ? "game.gba" : s_loadedFilename.c_str());

    s_linkPlayerCount.store(2, std::memory_order_release);
    jboolean ok = Java_com_retrosnes_emulator_core_NativeCoreBridge_startLinkSession(
        env, thiz, jcore_path, nullptr, jfname, jsys, jp1Save, jp2Save, nullptr, nullptr
    );
    env->DeleteLocalRef(jsys);
    env->DeleteLocalRef(jfname);

    if (ok == JNI_TRUE) {
        int activePlayerIdx = (role == 2) ? 1 : 0;
        s_linkFocusedPlayer.store(activePlayerIdx, std::memory_order_release);
        s_quadFocusedPlayer.store(activePlayerIdx, std::memory_order_release);
        s_activeScreen.store(activePlayerIdx, std::memory_order_release);
        setAllVariablesUpdated();
        resolveGbaSioSymbols();
        installLocalGbaSioDriverHook(activePlayerIdx);
        LOGI("GBA P2P Wireless Link started: role=%d (activePlayerIdx=%d)", role, activePlayerIdx);
    } else {
        s_gbaWirelessRole.store(0, std::memory_order_release);
    }
    return ok;
}

JNIEXPORT jboolean JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_stopGbaWirelessLink(JNIEnv *env, jobject thiz) {
    int role = s_gbaWirelessRole.exchange(0, std::memory_order_acq_rel);
    if (role == 2 && !s_gbaWirelessLocalSavePath.empty()) {
        std::lock_guard<std::mutex> lock(s_coreMutex);
        GbaSaveInfo p2Info = getGbaCoreSaveInfo(1);
        if (p2Info.data && p2Info.size > 0 && isSramBufferNonEmpty(p2Info.data, p2Info.size)) {
            atomicSaveSramToFile(s_gbaWirelessLocalSavePath, p2Info.data, p2Info.size, true);
        }
        s_p1SavePath = s_gbaWirelessLocalSavePath;
        s_p2SavePath.clear();
    }
    s_realLocalDriverWriteReg = nullptr;
    s_hookedLocalDriverPtr = nullptr;
    return Java_com_retrosnes_emulator_core_NativeCoreBridge_stopLinkSession(env, thiz);
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_getGbaWirelessRole(JNIEnv *env, jobject thiz) {
    (void)env; (void)thiz;
    return s_gbaWirelessRole.load(std::memory_order_relaxed);
}

JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_pullLocalGbaSioPacket(JNIEnv *env, jobject thiz, jbyteArray out_packet) {
    (void)thiz;
    if (!out_packet || env->GetArrayLength(out_packet) < 20) return 0;
    int role = s_gbaWirelessRole.load(std::memory_order_relaxed);
    if (role == 0 || !s_isLinkActive.load(std::memory_order_relaxed)) return 0;

    int localIdx = (role == 2) ? 1 : 0;
    if (!s_realLocalDriverWriteReg) {
        resolveGbaSioSymbols();
        installLocalGbaSioDriverHook(localIdx);
    }
    void* localSio = getVerifiedGbaPlayerSioPtr(localIdx);
    if (localSio) {
#if defined(__aarch64__) || defined(__x86_64__)
        uint16_t hwRcnt   = *reinterpret_cast<uint16_t*>(static_cast<uint8_t*>(localSio) + 0x18);
        uint16_t hwSiocnt = *reinterpret_cast<uint16_t*>(static_cast<uint8_t*>(localSio) + 0x1A);
#else
        uint16_t hwRcnt   = *reinterpret_cast<uint16_t*>(static_cast<uint8_t*>(localSio) + 0x0C);
        uint16_t hwSiocnt = *reinterpret_cast<uint16_t*>(static_cast<uint8_t*>(localSio) + 0x0E);
#endif
        if (hwRcnt != s_localGbaSioRcnt.load(std::memory_order_relaxed)) {
            s_localGbaSioRcnt.store(hwRcnt, std::memory_order_relaxed);
            s_localGbaSioDirty.store(true, std::memory_order_release);
        }
        if (hwSiocnt != s_localGbaSioCnt.load(std::memory_order_relaxed)) {
            s_localGbaSioCnt.store(hwSiocnt, std::memory_order_relaxed);
            s_localGbaSioDirty.store(true, std::memory_order_release);
        }
    }

    uint64_t curFrame = s_globalEmulationFrames;
    int localPad = (role == 2) ? s_currentPad2.load(std::memory_order_relaxed)
                               : s_currentPad1.load(std::memory_order_relaxed);
    bool sioDirty = s_localGbaSioDirty.exchange(false, std::memory_order_acq_rel);
    bool xferTrig = s_localGbaSioTransferTriggered.exchange(false, std::memory_order_acq_rel);
    if (!sioDirty && !xferTrig && localPad == s_lastPulledGbaPadMask && curFrame == s_lastPulledGbaFrame) {
        return 0;
    }
    s_lastPulledGbaFrame = curFrame;
    s_lastPulledGbaPadMask = localPad;

    uint16_t flags = 0;
    if (sioDirty) flags |= 0x0001;
    if (xferTrig) flags |= 0x0002;
    uint16_t rcnt    = s_localGbaSioRcnt.load(std::memory_order_relaxed);
    uint16_t siocnt  = s_localGbaSioCnt.load(std::memory_order_relaxed);
    uint16_t mltSend = s_localGbaSioMltSend.load(std::memory_order_relaxed);
    uint16_t d32Lo   = s_localGbaSioData32Lo.load(std::memory_order_relaxed);
    uint16_t d32Hi   = s_localGbaSioData32Hi.load(std::memory_order_relaxed);
    uint32_t f32     = static_cast<uint32_t>(curFrame & 0xFFFFFFFFu);
    uint16_t pad16   = static_cast<uint16_t>(localPad & 0xFFFF);

    uint8_t pkt[20];
    pkt[0] = (f32 >> 24) & 0xFF;
    pkt[1] = (f32 >> 16) & 0xFF;
    pkt[2] = (f32 >> 8) & 0xFF;
    pkt[3] = f32 & 0xFF;
    pkt[4] = (pad16 >> 8) & 0xFF;
    pkt[5] = pad16 & 0xFF;
    pkt[6] = (flags >> 8) & 0xFF;
    pkt[7] = flags & 0xFF;
    pkt[8] = (rcnt >> 8) & 0xFF;
    pkt[9] = rcnt & 0xFF;
    pkt[10] = (siocnt >> 8) & 0xFF;
    pkt[11] = siocnt & 0xFF;
    pkt[12] = (mltSend >> 8) & 0xFF;
    pkt[13] = mltSend & 0xFF;
    pkt[14] = (d32Lo >> 8) & 0xFF;
    pkt[15] = d32Lo & 0xFF;
    pkt[16] = (d32Hi >> 8) & 0xFF;
    pkt[17] = d32Hi & 0xFF;
    pkt[18] = static_cast<uint8_t>(role);
    pkt[19] = 0x5A;

    env->SetByteArrayRegion(out_packet, 0, 20, reinterpret_cast<const jbyte*>(pkt));
    return 20;
}

JNIEXPORT void JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_applyRemoteGbaSioPacket(
    JNIEnv *env, jobject thiz, jbyteArray jpacket, jint length) {
    (void)thiz;
    if (!jpacket || length < 20) return;
    uint8_t pkt[20];
    env->GetByteArrayRegion(jpacket, 0, 20, reinterpret_cast<jbyte*>(pkt));
    if (pkt[19] != 0x5A) return;
    // Ignorar paquetes seriales GB 'G' si se enviaran por compatibilidad
    if (pkt[0] == 0x47) return;

    int role = s_gbaWirelessRole.load(std::memory_order_relaxed);
    if (role == 0 || !s_isLinkActive.load(std::memory_order_relaxed)) return;

    uint16_t remotePad  = (static_cast<uint16_t>(pkt[4]) << 8) | pkt[5];
    uint16_t flags      = (static_cast<uint16_t>(pkt[6]) << 8) | pkt[7];
    uint16_t rcnt       = (static_cast<uint16_t>(pkt[8]) << 8) | pkt[9];
    uint16_t siocnt     = (static_cast<uint16_t>(pkt[10]) << 8) | pkt[11];
    uint16_t mltSend    = (static_cast<uint16_t>(pkt[12]) << 8) | pkt[13];
    uint16_t d32Lo      = (static_cast<uint16_t>(pkt[14]) << 8) | pkt[15];
    uint16_t d32Hi      = (static_cast<uint16_t>(pkt[16]) << 8) | pkt[17];

    if (role == 1) {
        s_currentPad2.store(static_cast<int>(remotePad), std::memory_order_release);
    } else if (role == 2) {
        s_currentPad1.store(static_cast<int>(remotePad), std::memory_order_release);
    }

    if ((flags & 0x0003) != 0 && s_fnGBASIOWriteRegister && s_fnGBASIOWriteSIOCNT) {
        int remotePlayerIdx = (role == 1) ? 1 : 0;
        std::unique_lock<std::mutex> lock(s_coreMutex, std::try_to_lock);
        if (lock.owns_lock()) {
            void* remoteSio = getVerifiedGbaPlayerSioPtr(remotePlayerIdx);
            if (remoteSio) {
                SAFE_NATIVE_EXEC({
                    s_fnGBASIOWriteRegister(remoteSio, 0x134, rcnt);
                    s_fnGBASIOWriteRegister(remoteSio, 0x120, d32Lo);
                    s_fnGBASIOWriteRegister(remoteSio, 0x122, d32Hi);
                    s_fnGBASIOWriteRegister(remoteSio, 0x12A, mltSend);
                    s_fnGBASIOWriteSIOCNT(remoteSio, siocnt);
                }, {});
            }
        }
    }
}

typedef size_t (*zstd_decompress_fn)(void* dst, size_t dstCapacity, const void* src, size_t compressedSize);
typedef unsigned (*zstd_is_error_fn)(size_t code);

static zstd_decompress_fn g_zstdDecompress = nullptr;
static zstd_is_error_fn g_zstdIsError = nullptr;
static std::mutex g_zstdMutex;

static bool ensureZstdSymbolsLoaded() {
    if (g_zstdDecompress && g_zstdIsError) return true;
    std::lock_guard<std::mutex> lock(g_zstdMutex);
    if (g_zstdDecompress && g_zstdIsError) return true;
    void* handle = dlopen("libcitra-android.so", RTLD_LAZY | RTLD_NOLOAD);
    if (!handle) {
        handle = dlopen("libcitra-android.so", RTLD_LAZY);
    }
    if (!handle) {
        LOGW("zstdDecompress: failed to dlopen libcitra-android.so: %s", dlerror());
        return false;
    }
    g_zstdDecompress = reinterpret_cast<zstd_decompress_fn>(dlsym(handle, "ZSTD_decompress"));
    g_zstdIsError = reinterpret_cast<zstd_is_error_fn>(dlsym(handle, "ZSTD_isError"));
    if (!g_zstdDecompress || !g_zstdIsError) {
        LOGW("zstdDecompress: missing ZSTD symbols in libcitra-android.so");
        g_zstdDecompress = nullptr;
        g_zstdIsError = nullptr;
        return false;
    }
    return true;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_retrosnes_emulator_core_NativeCoreBridge_zstdDecompress(
        JNIEnv* env, jobject /*thiz*/, jbyteArray srcArr, jbyteArray dstArr) {
    if (!srcArr || !dstArr) return -1;
    if (!ensureZstdSymbolsLoaded()) return -1;

    const jsize srcLen = env->GetArrayLength(srcArr);
    const jsize dstLen = env->GetArrayLength(dstArr);
    if (srcLen <= 0 || dstLen <= 0) return -1;

    jbyte* src = env->GetByteArrayElements(srcArr, nullptr);
    if (!src) return -1;
    jbyte* dst = env->GetByteArrayElements(dstArr, nullptr);
    if (!dst) {
        env->ReleaseByteArrayElements(srcArr, src, JNI_ABORT);
        return -1;
    }

    size_t res = 0;
    bool faulted = false;
    SAFE_NATIVE_EXEC({
        res = g_zstdDecompress(dst, static_cast<size_t>(dstLen), src, static_cast<size_t>(srcLen));
    }, {
        faulted = true;
    });

    env->ReleaseByteArrayElements(srcArr, src, JNI_ABORT);
    env->ReleaseByteArrayElements(dstArr, dst, faulted ? JNI_ABORT : 0);

    if (faulted || g_zstdIsError(res)) {
        return -1;
    }
    return static_cast<jint>(res);
}

} // extern "C"

#ifndef M_BIONIC_SET_HEAP_TAGGING_LEVEL
#define M_BIONIC_SET_HEAP_TAGGING_LEVEL (-201)
#endif
#ifndef M_HEAP_TAGGING_LEVEL_NONE
#define M_HEAP_TAGGING_LEVEL_NONE 0
#endif

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM *vm, void *reserved) {
#if defined(__aarch64__)
    mallopt(M_BIONIC_SET_HEAP_TAGGING_LEVEL, M_HEAP_TAGGING_LEVEL_NONE);
#endif
    typedef int (*fdsan_set_fn)(int);
    auto set_fdsan = (fdsan_set_fn)dlsym(RTLD_DEFAULT, "android_fdsan_set_error_level");
    if (set_fdsan) {
        set_fdsan(0 /* ANDROID_FDSAN_ERROR_LEVEL_DISABLED */);
    }
    return JNI_VERSION_1_6;
}

} // extern "C"
