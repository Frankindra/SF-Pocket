cmake_minimum_required(VERSION 3.22.1)

project("sf-emu-jni" C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_C_STANDARD 99)

set(CORE_DIR ${CMAKE_CURRENT_SOURCE_DIR}/snes9x)
set(LIBRETRO_COMM_DIR ${CORE_DIR}/libretro/libretro-common)

set(SNES9X_SOURCES
    ${CORE_DIR}/src/apu.c
    ${CORE_DIR}/src/hdpack.c
    ${CORE_DIR}/src/bsx.c
    ${CORE_DIR}/src/bsflash.c
    ${CORE_DIR}/src/c4emu.c
    ${CORE_DIR}/src/cheats.c
    ${CORE_DIR}/src/controls.c
    ${CORE_DIR}/src/cpu.c
    ${CORE_DIR}/src/cpuexec.c
    ${CORE_DIR}/src/dsp.c
    ${CORE_DIR}/src/fxemu.c
    ${CORE_DIR}/src/globals.c
    ${CORE_DIR}/src/memmap.c
    ${CORE_DIR}/src/obc1.c
    ${CORE_DIR}/src/msu1.c
    ${CORE_DIR}/src/msu1_pack.c
    ${CORE_DIR}/src/ppu.c
    ${CORE_DIR}/src/sa1.c
    ${CORE_DIR}/src/sdd1.c
    ${CORE_DIR}/src/seta.c
    ${CORE_DIR}/src/snapshot.c
    ${CORE_DIR}/src/spc7110.c
    ${CORE_DIR}/src/srtc.c
    ${CORE_DIR}/src/tile.c
    ${CORE_DIR}/src/hwregisters.c
    ${CORE_DIR}/filter/snes_ntsc.c
    ${CORE_DIR}/libretro/libretro.c

    ${LIBRETRO_COMM_DIR}/streams/memory_stream.c
    ${LIBRETRO_COMM_DIR}/rthreads/rthreads.c
    ${LIBRETRO_COMM_DIR}/rthreads/retro_eventcount.c
    ${LIBRETRO_COMM_DIR}/features/features_cpu.c
    ${LIBRETRO_COMM_DIR}/encodings/encoding_crc32.c
    ${LIBRETRO_COMM_DIR}/compat/compat_posix_string.c
    ${LIBRETRO_COMM_DIR}/compat/compat_strcasestr.c
    ${LIBRETRO_COMM_DIR}/compat/compat_snprintf.c
    ${LIBRETRO_COMM_DIR}/compat/compat_strl.c
    ${LIBRETRO_COMM_DIR}/compat/fopen_utf8.c
    ${LIBRETRO_COMM_DIR}/encodings/encoding_utf.c
    ${LIBRETRO_COMM_DIR}/file/file_path.c
    ${LIBRETRO_COMM_DIR}/file/file_path_io.c
    ${LIBRETRO_COMM_DIR}/memmap/memalign.c
    ${LIBRETRO_COMM_DIR}/streams/file_stream.c
    ${LIBRETRO_COMM_DIR}/streams/file_stream_transforms.c
    ${LIBRETRO_COMM_DIR}/string/stdstring.c
    ${LIBRETRO_COMM_DIR}/string/rstrtod.c
    ${LIBRETRO_COMM_DIR}/time/rtime.c
    ${LIBRETRO_COMM_DIR}/vfs/vfs_implementation.c
    ${LIBRETRO_COMM_DIR}/vfs/vfs_hybrid.c
    ${LIBRETRO_COMM_DIR}/file/retro_dirent.c

    ${LIBRETRO_COMM_DIR}/formats/png/rpng.c
    ${LIBRETRO_COMM_DIR}/formats/png/rpng_encode.c
    ${LIBRETRO_COMM_DIR}/formats/png/rpng_apng.c
    ${LIBRETRO_COMM_DIR}/file/rpng_file.c
    ${LIBRETRO_COMM_DIR}/formats/image_transfer.c
    ${LIBRETRO_COMM_DIR}/formats/webp/rwebp.c
    ${LIBRETRO_COMM_DIR}/formats/vp8/rvp8.c
    ${LIBRETRO_COMM_DIR}/formats/dds/rdds.c
    ${LIBRETRO_COMM_DIR}/streams/trans_stream.c
    ${LIBRETRO_COMM_DIR}/streams/trans_stream_pipe.c
    ${LIBRETRO_COMM_DIR}/streams/trans_stream_deflate.c
    ${LIBRETRO_COMM_DIR}/encodings/encoding_deflate.c
    ${LIBRETRO_COMM_DIR}/streams/interface_stream.c
    ${LIBRETRO_COMM_DIR}/streams/rzip_stream.c
)

add_library(
    sf-emu-jni
    SHARED
    sf-emu-jni.cpp
    mp_shared_bridge.cpp
    ${SNES9X_SOURCES}
)

target_include_directories(sf-emu-jni PRIVATE
    ${CORE_DIR}/libretro
    ${CORE_DIR}/src
    ${LIBRETRO_COMM_DIR}/include
    ${LIBRETRO_COMM_DIR}/include/compat
)

target_compile_definitions(sf-emu-jni PRIVATE
    __LIBRETRO__
    INLINE=inline
    FRONTEND_SUPPORTS_RGB565
    HAVE_THREADS
    HAVE_RPNG
    HAVE_RWEBP
    HAVE_RDDS
)

target_compile_options(sf-emu-jni PRIVATE
    -ffunction-sections
    -fdata-sections
    -fvisibility=hidden
)

target_link_options(sf-emu-jni PRIVATE
    -Wl,--gc-sections
)

find_library(log-lib log)

target_link_libraries(
    sf-emu-jni
    ${log-lib}
    dl
    EGL
    GLESv3
)

# ===========================================================================
# melonDS Core (Nintendo DS) con Wi-Fi Local MP en RAM
# ===========================================================================
set(MELONDS_DIR ${CMAKE_CURRENT_SOURCE_DIR}/melonds_core)

set(MELONDS_SOURCES
    ${MELONDS_DIR}/src/NDS.cpp
    ${MELONDS_DIR}/src/AREngine.cpp
    ${MELONDS_DIR}/src/ARCodeFile.cpp
    ${MELONDS_DIR}/src/ARM.cpp
    ${MELONDS_DIR}/src/ARMInterpreter.cpp
    ${MELONDS_DIR}/src/ARMInterpreter_ALU.cpp
    ${MELONDS_DIR}/src/ARMInterpreter_Branch.cpp
    ${MELONDS_DIR}/src/ARMInterpreter_LoadStore.cpp
    ${MELONDS_DIR}/src/CP15.cpp
    ${MELONDS_DIR}/src/CRC32.cpp
    ${MELONDS_DIR}/src/DMA.cpp
    ${MELONDS_DIR}/src/DSi.cpp
    ${MELONDS_DIR}/src/DSi_AES.cpp
    ${MELONDS_DIR}/src/DSi_Camera.cpp
    ${MELONDS_DIR}/src/DSi_DSP.cpp
    ${MELONDS_DIR}/src/DSi_I2C.cpp
    ${MELONDS_DIR}/src/DSi_NAND.cpp
    ${MELONDS_DIR}/src/DSi_NDMA.cpp
    ${MELONDS_DIR}/src/DSi_NWifi.cpp
    ${MELONDS_DIR}/src/DSi_SD.cpp
    ${MELONDS_DIR}/src/DSi_SPI_TSC.cpp
    ${MELONDS_DIR}/src/DSiCrypto.cpp
    ${MELONDS_DIR}/src/GBACart.cpp
    ${MELONDS_DIR}/src/GPU.cpp
    ${MELONDS_DIR}/src/GPU2D.cpp
    ${MELONDS_DIR}/src/GPU2D_Soft.cpp
    ${MELONDS_DIR}/src/GPU3D.cpp
    ${MELONDS_DIR}/src/GPU3D_Soft.cpp
    ${MELONDS_DIR}/src/NDSCart.cpp
    ${MELONDS_DIR}/src/NDSCart_SRAMManager.cpp
    ${MELONDS_DIR}/src/RTC.cpp
    ${MELONDS_DIR}/src/Savestate.cpp
    ${MELONDS_DIR}/src/SPI.cpp
    ${MELONDS_DIR}/src/SPU.cpp
    ${MELONDS_DIR}/src/Wifi.cpp
    ${MELONDS_DIR}/src/WifiAP.cpp
    ${MELONDS_DIR}/src/frontend/Util_ROM.cpp
    ${MELONDS_DIR}/src/xxhash/xxhash.c
    ${MELONDS_DIR}/src/tiny-AES-c/aes.c
    ${MELONDS_DIR}/src/fatfs/diskio.c
    ${MELONDS_DIR}/src/fatfs/ff.c
    ${MELONDS_DIR}/src/fatfs/ffsystem.c
    ${MELONDS_DIR}/src/fatfs/ffunicode.c
    ${MELONDS_DIR}/src/sha1/sha1.c
    # Capa Libretro
    ${MELONDS_DIR}/src/libretro/libretro.cpp
    ${MELONDS_DIR}/src/libretro/input.cpp
    ${MELONDS_DIR}/src/libretro/platform.cpp
    ${MELONDS_DIR}/src/libretro/config.cpp
    ${MELONDS_DIR}/src/libretro/screenlayout.cpp
    ${MELONDS_DIR}/src/libretro/utils.cpp
    # Libretro common
    ${MELONDS_DIR}/src/libretro/libretro-common/compat/compat_strl.c
    ${MELONDS_DIR}/src/libretro/libretro-common/compat/compat_posix_string.c
    ${MELONDS_DIR}/src/libretro/libretro-common/compat/compat_strcasestr.c
    ${MELONDS_DIR}/src/libretro/libretro-common/compat/fopen_utf8.c
    ${MELONDS_DIR}/src/libretro/libretro-common/encodings/encoding_utf.c
    ${MELONDS_DIR}/src/libretro/libretro-common/file/file_path.c
    ${MELONDS_DIR}/src/libretro/libretro-common/rthreads/rthreads.c
    ${MELONDS_DIR}/src/libretro/libretro-common/rthreads/rsemaphore.c
    ${MELONDS_DIR}/src/libretro/libretro-common/streams/file_stream.c
    ${MELONDS_DIR}/src/libretro/libretro-common/streams/file_stream_transforms.c
    ${MELONDS_DIR}/src/libretro/libretro-common/streams/memory_stream.c
    ${MELONDS_DIR}/src/libretro/libretro-common/string/stdstring.c
    ${MELONDS_DIR}/src/libretro/libretro-common/vfs/vfs_implementation.c
    # Teakra DSP
    ${MELONDS_DIR}/src/teakra/src/ahbm.cpp
    ${MELONDS_DIR}/src/teakra/src/apbp.cpp
    ${MELONDS_DIR}/src/teakra/src/btdmp.cpp
    ${MELONDS_DIR}/src/teakra/src/disassembler_c.cpp
    ${MELONDS_DIR}/src/teakra/src/disassembler.cpp
    ${MELONDS_DIR}/src/teakra/src/dma.cpp
    ${MELONDS_DIR}/src/teakra/src/memory_interface.cpp
    ${MELONDS_DIR}/src/teakra/src/mmio.cpp
    ${MELONDS_DIR}/src/teakra/src/parser.cpp
    ${MELONDS_DIR}/src/teakra/src/processor.cpp
    ${MELONDS_DIR}/src/teakra/src/teakra_c.cpp
    ${MELONDS_DIR}/src/teakra/src/teakra.cpp
    ${MELONDS_DIR}/src/teakra/src/timer.cpp
)

if (CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a")
    enable_language(ASM)
    list(APPEND MELONDS_SOURCES
        ${MELONDS_DIR}/src/ARM_InstrInfo.cpp
        ${MELONDS_DIR}/src/ARMJIT.cpp
        ${MELONDS_DIR}/src/ARMJIT_Memory.cpp
        ${MELONDS_DIR}/src/dolphin/CommonFuncs.cpp
        ${MELONDS_DIR}/src/dolphin/Arm64Emitter.cpp
        ${MELONDS_DIR}/src/dolphin/MathUtil.cpp
        ${MELONDS_DIR}/src/ARMJIT_A64/ARMJIT_Compiler.cpp
        ${MELONDS_DIR}/src/ARMJIT_A64/ARMJIT_ALU.cpp
        ${MELONDS_DIR}/src/ARMJIT_A64/ARMJIT_LoadStore.cpp
        ${MELONDS_DIR}/src/ARMJIT_A64/ARMJIT_Branch.cpp
        ${MELONDS_DIR}/src/ARMJIT_A64/ARMJIT_Linkage.S
    )
endif()

add_library(melonds_libretro_android SHARED ${MELONDS_SOURCES})

if (CMAKE_ANDROID_ARCH_ABI STREQUAL "arm64-v8a")
    target_compile_definitions(melonds_libretro_android PRIVATE JIT_ENABLED)
endif()

target_include_directories(melonds_libretro_android PRIVATE
    ${MELONDS_DIR}/src
    ${MELONDS_DIR}/src/libretro
    ${MELONDS_DIR}/src/libretro/libretro-common/include
    ${MELONDS_DIR}/src/teakra/include
    ${MELONDS_DIR}/src/teakra/src
)

target_compile_definitions(melonds_libretro_android PRIVATE
    __LIBRETRO__
    HAVE_THREADS
    HAVE_WIFI
    ANDROIDSYS
    MELONDS_VERSION="0.9.3"
)

target_compile_options(melonds_libretro_android PRIVATE
    -O3
    -ffast-math
    -fno-strict-aliasing
    -fvisibility=hidden
    -ffunction-sections
    -fdata-sections
)

target_link_options(melonds_libretro_android PRIVATE
    -Wl,--gc-sections
)

target_link_libraries(melonds_libretro_android
    android
    ${log-lib}
    dl
    m
)
