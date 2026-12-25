package com.retrosnes.emulator.input

/**
 * Standard Retro Gamepad bitmasks used by SNES and Libretro hardware.
 */
object SNESButton {
    const val B = 0x8000
    const val Y = 0x4000
    const val SELECT = 0x2000
    const val START = 0x1000
    const val UP = 0x0800
    const val DOWN = 0x0400
    const val LEFT = 0x0200
    const val RIGHT = 0x0100
    const val A = 0x0080
    const val X = 0x0040
    const val L = 0x0020
    const val R = 0x0010
    const val L2 = 0x0008
    const val R2 = 0x0004
    const val L3 = 0x0002
    const val R3 = 0x0001

    // Virtual Turbo helpers
    const val TURBO_A = 0x10000
    const val TURBO_B = 0x20000
    const val TURBO_X = 0x40000
    const val TURBO_Y = 0x80000
}
