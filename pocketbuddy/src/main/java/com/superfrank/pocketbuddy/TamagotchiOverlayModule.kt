package com.superfrank.pocketbuddy

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Vibrator
import android.os.VibrationEffect
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.util.AttributeSet
import android.view.View

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import com.superfrank.pocketbuddy.R
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * ============================================================================
 * SF-EMU "TAMAGOTCHI VIVO" + RETROACHIEVEMENTS CHEST MODULE (100% Kotlin)
 * ============================================================================
 * Arquitectura Zero-Allocation para `TouchOverlayView`:
 *
 * - PRIORIDAD #1 ABSOLUTA: Animación de Desbloqueo de Logros (`ACHIEVEMENT_UNLOCK`).
 *   Cuando el jugador desbloquea un logro en SF-EMU, el cofre a la izquierda del
 *   personaje tiembla, se abre de golpe y de su interior emerge un Trofeo/Copa 16x16
 *   subiendo con destellos mientras la mascota salta celebrando y un texto deslizante
 *   muestra el nombre del logro y sus puntos. Soporta cola de logros si saltan varios.
 *
 * - LAS 9 INTERACCIONES REACTIVAS ("TAMAGOTCHI VIVO") PARA LOS 20 PERSONAJES:
 *   1. Pánico por machacar botones (> 6 pulsaciones en < 800 ms + manos en la cabeza si sigue).
 *   2. Carrera con zancada rápida (120 ms/frame), inclinación hacia adelante, espejo horizontal
 *      automático (izq/der) y nubecita de polvo al mantener D-Pad/Stick > 10 segundos.
 *   3. Siesta ligera por inactividad (AFK > 30s) con ojos `- -` y `Zzz` flotando + Despertar
 *      instantáneo en el milisegundo exacto de tocar un botón con brinco y signo `!`.
 *   4. Mareo por agitar el teléfono (Acelerómetro > 13 m/s²) con ojos `@_@` y estrellas orbitando.
 *   5. Lentes de sol oscuros ("Deal with it") cuando el brillo de pantalla supera el 85%.
 *   6. Auriculares de diadema + movimiento rítmico (headbobbing a 400 ms) al conectar audio.
 *   7. Temblor de frío + bufanda cuando la batería baja del 15% sin cargador.
 *   8. Relámpago de energía y chispas al enchufar el cargador USB.
 *   9. Taparse las orejas con mueca de esfuerzo cuando el volumen multimedia está al 100%.
 */

// ============================================================================
// 1. ENUMERACIONES DE ETAPAS, PANTALLAS Y POSTURAS REACTIVAS
// ============================================================================

enum class GrowthStage {
    BABY,       // Personajes 0..1
    CHILD,      // Personajes 2..5
    TEEN,       // Personajes 6..10
    ADULT,      // Personajes 11..17
    SECRET      // Personajes 18..19
}

enum class TamaScreenMode {
    HOME_ROOM,      // Pantalla principal (habitación con el cofre + mascota viva)
    STATUS_MENU,    // Icono 0: Hambre, Felicidad, Disciplina, Edad, Peso, Especie, Logros
    FEED_MENU,      // Icono 1: Elegir Meal (Comida) o Snack (Dulce)
    EATING_ANIM,    // Animación comiendo
    BATH_ANIM,      // Icono 2: Limpiando la habitación
    MINIGAME,       // Icono 3: Minijuego "Catch the Star"
    CONNECT_CHEST,  // Icono 4: Abrir cofre sorpresa manual
    DISCIPLINE_ANIM,// Icono 5: Regañar / Acariciar
    MEDICINE_ANIM,  // Icono 6: Curar enfermedad
    SLEEP_TOGGLE,   // Icono 7: Luz encendida / apagada
    BOOK_DEX,       // Icono 8: Enciclopedia y selector de los 20 personajes
    PRAISE_ANIM     // Icono 9: Celebrar / Evolucionar
}

/**
 * Micro-animaciones espontáneas del Motor "Anti-Bucle" para dar vida orgánica en reposo.
 */
enum class IdleFidgetType {
    NONE,
    BLINK,              // Parpadeo natural asíncrono (cada 3-7s)
    YAWN_STRETCH,       // Estiramiento de brazos hacia arriba y bostezo
    TRIP_STUMBLE,       // Tropiezo cómico al caminar/correr y recomponerse
    FOURTH_WALL,        // Se acerca al cristal virtual apoyando las manitas y mira al jugador
    CURIOUS_BUTTERFLY,  // Se sienta a observar una mariposa pixel-art flotando
    MORNING_COFFEE,     // Desayuno / tacita humeante en sesiones matutinas
    CARTRIDGE_SNACK     // Masticando felizmente un mini-cartucho de Game Boy
}

/**
 * Catálogo de Sombreros y Accesorios (Hats / Gear) superpuestos en capa de 16x16.
 */
enum class TamaHatGear(val displayName: String) {
    NONE("None"),
    HAT_PLUMBER_CAP("Cap"),
    HAT_HERO_HOOD("Hood"),
    HAT_SPACE_HELMET("Visor Helmet"),
    HAT_TRAINER_CAP("Sport Cap"),
    HAT_SONIC_QUILLS("Spikes"),
    HAT_KIRBY_CHEF("Chef Hat"),
    HAT_ROYAL_CROWN("Crown"),
    GEAR_SHADES("8-Bit Shades")
}

/**
 * Jerarquía estricta de prioridades para las reacciones en vivo dentro de `HOME_ROOM`.
 */
enum class LiveReactionState {
    ACHIEVEMENT_CHEST_TADA, // PRIORIDAD #1: Cofre abriéndose con Trofeo emergente + Festejo
    VICTORY_DANCE,          // PRIORIDAD #1B: Baile de victoria con salto y confeti 1-bit
    GAME_OVER_CRY,          // PRIORIDAD #2: Derrota / Game Over sollozando sentado con lágrimas
    SAVE_STATE_SNAPSHOT,    // PRIORIDAD #3: Cámara instantánea retro + Flash + Foto Polaroid
    LOAD_STATE_TELEPORT,    // PRIORIDAD #4: Teletransportación en píxeles + Suspiro de alivio
    GAME_RESET_COMFORT,     // PRIORIDAD #5: Banderita blanca de tregua consolando tras Reset
    CARTRIDGE_SNACK,        // PRIORIDAD #5B: Hora del aperitivo / Carga mordisqueando cartucho GB
    REWIND_MOONWALK,        // PRIORIDAD #5: Caminata en reversa + Casete rebobinando
    WAKE_SHOCK,             // PRIORIDAD #6: Salto instantáneo con '!' al despertar del AFK
    DIZZY_SHAKE,            // PRIORIDAD #7: Mareo por sacudir el celular (> 13 m/s²)
    CHARGING_SURGE,         // PRIORIDAD #8: Relámpago de recarga al conectar el cable USB
    TOUCH_PETTING_LOVE,     // PRIORIDAD #9: Caricias con corazones o cosquillas con estrellitas
    BUTTON_MASH_PANIC,      // PRIORIDAD #10: Pánico por machacar botones (> 6 en < 800 ms)
    FAST_FORWARD_TURBO,     // PRIORIDAD #11: Cinta de correr a 2x velocidad + Líneas de viento
    SPRINTING,              // PRIORIDAD #12: Corriendo a toda velocidad (D-Pad/Stick >= 2s)
    EAR_COVER_LOUD,         // PRIORIDAD #13: Tapándose los oídos (Volumen al 100%)
    SHIVER_LOW_BAT,         // PRIORIDAD #14: Tiritando de frío (Batería < 15% sin cargar)
    GAME_PAUSED_POPCORN,    // PRIORIDAD #15: Palomitas de maíz / Binoculares mientras está en pausa
    LINK_CABLE_WAVE,        // PRIORIDAD #16: Antena de radio con ondas saludando al Jugador 2
    LIGHT_NAP_AFK,          // PRIORIDAD #17: Cabezadita de siesta (Inactividad > 10s)
    HEADBOB_MUSIC,          // PRIORIDAD #18: Bailando al ritmo con auriculares puestos
    NORMAL_IDLE             // Estado base relajado con Motor Anti-Bucle (Fidgets + Sol/Noche)
}

/**
 * Estructura de un logro de RetroAchievements en cola para mostrarse en el cofre.
 */
data class AchievementPopupItem(
    val title: String,
    val points: Int,
    val isHardcore: Boolean
)

/**
 * Cada uno de los 20 personajes incluye sus metadatos anatómicos (`headTopRow`, `eyeRow`, `footRow`)
 * y sus frames pre-calculados al arranque para que todas las animaciones corran con 0 allocations.
 */
class TamaSpecies(
    val id: Int,
    val name: String,
    val stage: GrowthStage,
    val baseWeight: Int,
    val headTopRow: Int,
    val eyeRow: Int,
    val footRow: Int,
    val idleFrame1: IntArray,
    val idleFrame2: IntArray,
    val happyFrame: IntArray,
    val runFramesRight: Array<IntArray>, // 3 frames de carrera (zancada 1, 2, 3)
    val panicFrame1: IntArray,           // Brazos arriba + ojos desorbitados
    val panicCoverHeadFrame: IntArray,   // Cubriéndose la cabeza por machaque continuo
    val napFrame1: IntArray,             // Ojos cerrados '- -' respirando 1
    val napFrame2: IntArray,             // Ojos cerrados '- -' respirando 2
    val wakeShockFrame: IntArray,        // Salto con ojos abiertos 'O O' al despertar
    val dizzyFrameLeft: IntArray,        // Tambaleo a la izquierda con ojos '@_@'
    val dizzyFrameRight: IntArray,       // Tambaleo a la derecha con ojos '@_@'
    val shiverFrame1: IntArray,          // Encogido de frío con bufanda 1
    val shiverFrame2: IntArray,          // Encogido de frío con bufanda 2
    val earCoverFrame: IntArray,         // Tapándose las orejas por volumen al 100%
    val blinkFrame: IntArray,            // Parpadeo natural espontáneo '- -'
    val yawnStretchFrame: IntArray,      // Estiramiento alto con brazos arriba y bostezo 'o'
    val tripStumbleFrame: IntArray,      // Tropiezo cómico hacia adelante
    val fourthWallFrame: IntArray,       // Manitas apoyadas en el cristal mirando al jugador
    val curiousSitFrame: IntArray        // Sentado en el suelo mirando mariposa / burbuja
)

// ============================================================================
// 2. CATÁLOGO DE 20 PERSONAJES + COMPOSITOR PROCEDURAL DE POSES Y CAPAS 16x16
// ============================================================================

object TamaSpriteCatalog {

    /**
     * Convierte un dibujo ASCII de 16x16 ('.' = apagado, '#' o 'X' = encendido)
     * en un arreglo de 16 enteros (bitmasks de 16 bits).
     */
    fun sprite16(rows: Array<String>): IntArray {
        require(rows.size == 16) { "El sprite debe tener exactamente 16 filas" }
        return IntArray(16) { y ->
            var mask = 0
            val row = rows[y]
            for (x in 0 until min(16, row.length)) {
                val ch = row[x]
                if (ch == '#' || ch == 'X') {
                    mask = mask or (1 shl (15 - x))
                }
            }
            mask
        }
    }

    /** Invierte horizontalmente una fila de 16 bits en 1 instrucción de CPU */
    fun flipRowHorizontal16(rowMask: Int): Int {
        return Integer.reverse(rowMask) ushr 16
    }

    // ------------------------------------------------------------------------
    // GENERADORES MORFOLÓGICOS DE POSES (PRE-COMPUTADOS AL INICIAR PARA LOS 20 BICHOS)
    // ------------------------------------------------------------------------

    private fun buildBounceFrame(base: IntArray): IntArray {
        return IntArray(16) { y -> if (y < 15) base[y + 1] else 0 }
    }

    private fun buildHappyFrame(base: IntArray, eyeRow: Int): IntArray {
        val out = buildBounceFrame(base)
        // Brazos celebrando a los lados y destellos superiores
        val armRow = (eyeRow + 2).coerceIn(2, 13)
        out[armRow - 1] = out[armRow - 1] or 0b0100_0000_0000_0010
        out[armRow] = out[armRow] or 0b0110_0000_0000_0110
        out[1] = out[1] or 0b1000_0000_0000_0001
        return out
    }

    /**
     * Construye los 3 frames de carrera hacia la derecha:
     * - Inclina la mitad superior 1 píxel hacia adelante (derecha) para dar sensación de velocidad.
     * - Anima las patitas en 3 fases de zancada rápida (120 ms por frame).
     */
    private fun buildRunFramesRight(base: IntArray, eyeRow: Int, footRow: Int): Array<IntArray> {
        return Array(3) { phase ->
            val out = IntArray(16)
            for (y in 0 until 16) {
                var row = base[y]
                // Inclina cabeza y torso hacia adelante (derecha = >> 1)
                if (y <= eyeRow + 2) {
                    row = (row ushr 1) and 0xFFFF
                }
                out[y] = row
            }
            // Modifica las filas de los pies para alternar la zancada en 3 tiempos
            val fRow = footRow.coerceIn(10, 14)
            when (phase) {
                0 -> { // Zancada abierta (pie delantero adelante, trasero atrás)
                    out[fRow] = (out[fRow] and 0b1111_0000_0000_1111) or 0b0001_1000_0001_1000
                }
                1 -> { // Fase de vuelo / piernas recogidas al centro
                    out[fRow] = (out[fRow] and 0b1111_0000_0000_1111) or 0b0000_0110_0110_0000
                }
                2 -> { // Impulso cruzado
                    out[fRow] = (out[fRow] and 0b1111_0000_0000_1111) or 0b0000_1100_0011_0000
                }
            }
            out
        }
    }

    /** Pánico frame 1: Ojos abiertos desorbitados y brazos levantados agitándose */
    private fun buildPanicFrame1(base: IntArray, eyeRow: Int): IntArray {
        val out = base.clone()
        val er = eyeRow.coerceIn(3, 10)
        // Abre los ojos con pupilas dilatadas y levanta los bracitos laterales
        out[er] = out[er] or 0b0100_1001_1001_0010
        out[(er - 1).coerceAtLeast(1)] = out[(er - 1).coerceAtLeast(1)] or 0b1000_0000_0000_0001
        return out
    }

    /** Pánico frame 2 (machaque continuo): Se cubre la cabeza con las manos */
    private fun buildPanicCoverHeadFrame(base: IntArray, headTopRow: Int, eyeRow: Int): IntArray {
        val out = buildBounceFrame(base)
        val top = headTopRow.coerceIn(1, 7)
        val er = eyeRow.coerceIn(3, 10)
        // Arco de las manos cubriendo las sienes y la cabeza
        out[top] = out[top] or 0b0011_1000_0001_1100
        out[top + 1] = out[top + 1] or 0b0110_0000_0000_0110
        out[er] = (out[er] and 0b1111_0001_1000_1111) or 0b0100_1110_0111_0010 // Ojos apretados '> <'
        return out
    }

    /** Siesta ligera (AFK > 30s): Ojos cerrados en línea recta '- -' */
    private fun buildNapFrame(base: IntArray, eyeRow: Int, breatheDown: Boolean): IntArray {
        val out = IntArray(16)
        for (y in 0 until 16) {
            out[y] = if (breatheDown && y > 0 && y <= eyeRow + 2) base[y - 1] else base[y]
        }
        val er = (if (breatheDown) eyeRow + 1 else eyeRow).coerceIn(2, 12)
        // Limpia el área central de los ojos y dibuja dos líneas horizontales '- -'
        if (er - 1 >= 0) {
            out[er - 1] = out[er - 1] and 0b1111_0001_1000_1111
        }
        out[er] = (out[er] and 0b1111_0001_1000_1111) or 0b0000_1110_0111_0000
        return out
    }

    /** Despertar instantáneo ('!'): Salto de 1px hacia arriba con ojos bien abiertos */
    private fun buildWakeShockFrame(base: IntArray, eyeRow: Int): IntArray {
        val out = buildBounceFrame(base)
        val er = (eyeRow - 1).coerceIn(2, 11)
        out[er] = (out[er] and 0b1111_0001_1000_1111) or 0b0100_1010_0101_0010
        return out
    }

    /** Mareo por agitar el celular: Tambaleo a izquierda/derecha con ojos en cruz/espiral */
    private fun buildDizzyFrame(base: IntArray, eyeRow: Int, leanLeft: Boolean): IntArray {
        val out = IntArray(16)
        for (y in 0 until 16) {
            val r = base[y]
            out[y] = if (y < 12) {
                if (leanLeft) (r shl 1) and 0xFFFF else (r ushr 1) and 0xFFFF
            } else r
        }
        val er = eyeRow.coerceIn(3, 10)
        // Dibuja ojos mareados '@_@' / 'x_x'
        out[er - 1] = (out[er - 1] and 0b1111_0001_1000_1111) or 0b0000_1010_0101_0000
        out[er] = (out[er] and 0b1111_0001_1000_1111) or 0b0000_0100_0010_0000
        return out
    }

    /** Temblor de frío (Batería < 15%): Encogido con bufanda y líneas de tiritar */
    private fun buildShiverFrame(base: IntArray, eyeRow: Int, shiftRight: Boolean): IntArray {
        val out = IntArray(16)
        for (y in 0 until 16) {
            out[y] = if (shiftRight) (base[y] ushr 1) and 0xFFFF else base[y]
        }
        val neckRow = (eyeRow + 2).coerceIn(4, 12)
        // Bufanda abrigadora en el cuello + líneas laterales de temblor
        out[neckRow] = out[neckRow] or 0b0001_1111_1111_1000
        out[neckRow + 1] = out[neckRow + 1] or 0b0000_1111_1111_0110
        out[eyeRow] = out[eyeRow] or 0b1000_0000_0000_0001
        return out
    }

    /** Taparse las orejas por volumen al 100%: Manos pegadas a los lados de la cabeza y ojos '> <' */
    private fun buildEarCoverFrame(base: IntArray, eyeRow: Int): IntArray {
        val out = base.clone()
        val er = eyeRow.coerceIn(3, 10)
        // Manos bloqueando ambos lados de la cabeza + ojos entrecerrados de esfuerzo
        out[er - 1] = out[er - 1] or 0b0110_0000_0000_0110
        out[er] = (out[er] and 0b1111_0001_1000_1111) or 0b0110_1010_0101_0110
        out[er + 1] = out[er + 1] or 0b0110_0000_0000_0110
        return out
    }

    /** Parpadeo espontáneo natural (1 frame de 200ms con ojos cerrados '- -') */
    private fun buildBlinkFrame(base: IntArray, eyeRow: Int): IntArray {
        val out = base.clone()
        val er = eyeRow.coerceIn(2, 12)
        if (er - 1 >= 0) {
            out[er - 1] = out[er - 1] and 0b1111_0001_1000_1111
        }
        out[er] = (out[er] and 0b1111_0001_1000_1111) or 0b0000_1110_0111_0000
        return out
    }

    /** Estiramiento alto con brazos levantados al cielo y bostezo redondo 'o' */
    private fun buildYawnStretchFrame(base: IntArray, headTopRow: Int, eyeRow: Int): IntArray {
        val out = IntArray(16)
        // Estira la mitad superior 1 píxel hacia arriba
        for (y in 0 until 16) {
            out[y] = if (y <= eyeRow + 2 && y + 1 < 16) base[y + 1] else base[y]
        }
        val top = (headTopRow - 1).coerceIn(1, 8)
        val er = (eyeRow - 1).coerceIn(2, 11)
        // Brazos estirados hacia arriba a los lados de la cabeza
        out[top] = out[top] or 0b0100_0000_0000_0010
        out[(top + 1).coerceAtMost(15)] = out[(top + 1).coerceAtMost(15)] or 0b0110_0000_0000_0110
        // Ojos cerrados de placer '- -' y boquita abierta de bostezo 'o'
        out[er] = (out[er] and 0b1111_0001_1000_1111) or 0b0000_1100_0011_0000
        val mouthRow = (er + 2).coerceAtMost(14)
        out[mouthRow] = (out[mouthRow] and 0b1111_1100_0011_1111) or 0b0000_0001_1000_0000
        return out
    }

    /** Tropiezo cómico al caminar/correr: inclinado hacia adelante con patitas enredadas */
    private fun buildTripStumbleFrame(base: IntArray, eyeRow: Int, footRow: Int): IntArray {
        val out = IntArray(16)
        for (y in 0 until 16) {
            var r = base[y]
            if (y <= eyeRow + 1) {
                r = (r ushr 2) and 0xFFFF
            } else if (y < footRow) {
                r = (r ushr 1) and 0xFFFF
            }
            out[y] = r
        }
        val er = eyeRow.coerceIn(3, 10)
        // Ojos de sorpresa '> <' al tropezar + gorrita/chispa saltando arriba
        out[er] = (out[er] and 0b1111_0001_1000_1111) or 0b0000_1010_0101_0000
        out[1] = out[1] or 0b0001_1100_0000_0000
        return out
    }

    /** Romper la 4ta pared: se acerca al cristal frontal apoyando ambas manitas y mira fijo */
    private fun buildFourthWallFrame(base: IntArray, eyeRow: Int): IntArray {
        val out = base.clone()
        val er = eyeRow.coerceIn(3, 10)
        val handRow = (er + 2).coerceIn(5, 13)
        // Ojos grandes brillantes mirando directo al jugador
        out[er - 1] = out[er - 1] or 0b0000_1110_0111_0000
        out[er] = (out[er] and 0b1111_0001_1000_1111) or 0b0000_1010_0101_0000
        // Dos manitas con deditos apoyadas contra el cristal (izquierda y derecha)
        out[handRow - 1] = out[handRow - 1] or 0b0101_0000_0000_1010
        out[handRow] = out[handRow] or 0b0111_0000_0000_1110
        return out
    }

    /** Sentado en el suelo mirando con curiosidad hacia arriba (mariposa / burbuja) */
    private fun buildCuriousSitFrame(base: IntArray, eyeRow: Int, footRow: Int): IntArray {
        val out = IntArray(16)
        // Baja el cuerpo 1px como si estuviera sentado en el piso
        for (y in 1 until 16) {
            out[y] = base[y - 1]
        }
        val fRow = (footRow + 1).coerceIn(10, 15)
        // Patitas abiertas sentadas hacia los lados
        out[fRow] = out[fRow] or 0b0011_1000_0001_1100
        return out
    }

    private fun createSpecies(
        id: Int,
        name: String,
        stage: GrowthStage,
        baseWeight: Int,
        headTopRow: Int,
        eyeRow: Int,
        footRow: Int,
        rows: Array<String>
    ): TamaSpecies {
        val f1 = sprite16(rows)
        return TamaSpecies(
            id = id,
            name = name,
            stage = stage,
            baseWeight = baseWeight,
            headTopRow = headTopRow,
            eyeRow = eyeRow,
            footRow = footRow,
            idleFrame1 = f1,
            idleFrame2 = buildBounceFrame(f1),
            happyFrame = buildHappyFrame(f1, eyeRow),
            runFramesRight = buildRunFramesRight(f1, eyeRow, footRow),
            panicFrame1 = buildPanicFrame1(f1, eyeRow),
            panicCoverHeadFrame = buildPanicCoverHeadFrame(f1, headTopRow, eyeRow),
            napFrame1 = buildNapFrame(f1, eyeRow, false),
            napFrame2 = buildNapFrame(f1, eyeRow, true),
            wakeShockFrame = buildWakeShockFrame(f1, eyeRow),
            dizzyFrameLeft = buildDizzyFrame(f1, eyeRow, true),
            dizzyFrameRight = buildDizzyFrame(f1, eyeRow, false),
            shiverFrame1 = buildShiverFrame(f1, eyeRow, false),
            shiverFrame2 = buildShiverFrame(f1, eyeRow, true),
            earCoverFrame = buildEarCoverFrame(f1, eyeRow),
            blinkFrame = buildBlinkFrame(f1, eyeRow),
            yawnStretchFrame = buildYawnStretchFrame(f1, headTopRow, eyeRow),
            tripStumbleFrame = buildTripStumbleFrame(f1, eyeRow, footRow),
            fourthWallFrame = buildFourthWallFrame(f1, eyeRow),
            curiousSitFrame = buildCuriousSitFrame(f1, eyeRow, footRow)
        )
    }

    // ------------------------------------------------------------------------
    // SPRITES DEL COFRE Y DEL TROFEO DE RETROACHIEVEMENTS (PRIORIDAD #1)
    // ------------------------------------------------------------------------

    val CHEST_CLOSED: IntArray = sprite16(arrayOf(
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "..############..",
        ".#............#.",
        ".#...######...#.",
        ".##############.",
        ".#.....##.....#.",
        ".#.....##.....#.",
        ".#............#.",
        ".##############.",
        "................",
        "................"
    ))

    /** Cofre temblando con líneas de impacto antes de escupir el trofeo */
    val CHEST_SHAKING: IntArray = sprite16(arrayOf(
        "................",
        "................",
        "................",
        "................",
        "..#..........#..",
        ".#............#.",
        "...############.",
        "..#............#",
        "..#...######...#",
        "..##############",
        "..#.....##.....#",
        "..#.....##.....#",
        "..#............#",
        "..##############",
        "................",
        "................"
    ))

    val CHEST_OPEN: IntArray = sprite16(arrayOf(
        "................",
        "......#..#......",
        "...#........#...",
        "..############..",
        ".#............#.",
        ".##############.",
        "................",
        ".##############.",
        ".#.....##.....#.",
        ".#............#.",
        ".#............#.",
        ".##############.",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Copa / Trofeo de Logro Desbloqueado emergiendo del cofre con asas y pedestal */
    val SPRITE_TROPHY_CUP: IntArray = sprite16(arrayOf(
        "...#...##...#...",
        ".#....####....#.",
        "...##########...",
        "..############..",
        ".##.########.##.",
        ".##.########.##.",
        "..############..",
        "...##########...",
        "....########....",
        "......####......",
        "......####......",
        ".....######.....",
        "...##########...",
        "...##########...",
        "................",
        "................"
    ))

    // ------------------------------------------------------------------------
    // CAPAS SUPERPUESTAS (OVERLAYS 16x16 DEL PLAN DE ANIMACIONES)
    // ------------------------------------------------------------------------

    /** Nubecita de polvo al correr > 10s (2 frames animados) */
    val LAYER_DUST_1: IntArray = sprite16(arrayOf(
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        ".....##.........",
        "...##..#...##...",
        "..#......##..#..",
        "...#####...##...",
        "................",
        "................"
    ))

    val LAYER_DUST_2: IntArray = sprite16(arrayOf(
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "....###.........",
        "..##...#........",
        ".#......#..###..",
        "..######..#...#.",
        "...........###..",
        "................",
        "................"
    ))

    /** Gotas de sudor laterales para el Pánico por Button Mash */
    val LAYER_SWEAT_DROPS_1: IntArray = sprite16(arrayOf(
        ".#............#.",
        "##............##",
        ".#............#.",
        "................",
        "#..............#",
        "#..............#",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    val LAYER_SWEAT_DROPS_2: IntArray = sprite16(arrayOf(
        "................",
        ".#............#.",
        "##............##",
        ".#............#.",
        "................",
        "#..............#",
        "#..............#",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Letras Z z z flotando para la Siesta Ligera (3 frames ascendentes) */
    val LAYER_ZZZ_1: IntArray = sprite16(arrayOf(
        "................",
        "................",
        "...........####.",
        ".............#..",
        "............#...",
        "...........####.",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    val LAYER_ZZZ_2: IntArray = sprite16(arrayOf(
        "............###.",
        ".............#..",
        "............###.",
        "................",
        "........####....",
        "..........#.....",
        ".........#......",
        "........####....",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Símbolo '!' de despertar instantáneo al tocar un botón tras el AFK */
    val LAYER_WAKE_EXCLAMATION: IntArray = sprite16(arrayOf(
        ".......##.......",
        ".......##.......",
        ".......##.......",
        "................",
        ".......##.......",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Estrellitas orbitando para el Mareo por Acelerómetro (2 frames) */
    val LAYER_DIZZY_STARS_1: IntArray = sprite16(arrayOf(
        "...#........#...",
        "..###......###..",
        "...#........#...",
        ".......##.......",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    val LAYER_DIZZY_STARS_2: IntArray = sprite16(arrayOf(
        ".......##.......",
        "......####......",
        "..#....##....#..",
        ".###........###.",
        "..#..........#..",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Relámpago y chispas eléctricas al conectar el cargador USB */
    val LAYER_LIGHTNING_1: IntArray = sprite16(arrayOf(
        ".......###......",
        "......###.......",
        ".....#####......",
        ".......###......",
        "......##........",
        ".#...#........#.",
        "................",
        "#..............#",
        "................",
        "................",
        ".#............#.",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    val LAYER_LIGHTNING_2: IntArray = sprite16(arrayOf(
        "..#..........#..",
        ".###........###.",
        "..#....##....#..",
        "......####......",
        ".......##.......",
        "................",
        ".#............#.",
        "###..........###",
        ".#............#.",
        "................",
        "................",
        "..#..........#..",
        "................",
        "................",
        "................",
        "................"
    ))

    val SPRITE_MEAL: IntArray = sprite16(arrayOf(
        "................",
        "......####......",
        "....########....",
        "...##########...",
        "..###.#..#.###..",
        "..############..",
        "...##########...",
        "....########....",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    val SPRITE_SNACK: IntArray = sprite16(arrayOf(
        "................",
        ".......##.......",
        "......####......",
        ".....######.....",
        "....########....",
        "...##########...",
        "...#..####..#...",
        "....########....",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    val SPRITE_POOP: IntArray = sprite16(arrayOf(
        "................",
        "................",
        ".......##.......",
        "......#..#......",
        ".....#....#.....",
        "....#..##..#....",
        "...#........#...",
        "..############..",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    val SPRITE_SKULL: IntArray = sprite16(arrayOf(
        "....########....",
        "...#........#...",
        "..#..##..##..#..",
        "..#..##..##..#..",
        "..#..........#..",
        "...#..####..#...",
        "....#.#..#.#....",
        "....########....",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /**
     * Superpone los lentes de sol estilo "Deal with it" directamente sobre la fila `eyeRow`
     * del personaje actual, limpiando un borde de 1px para que resalten sobre cualquier cara.
     */
    /** Bebida / Vaso con pajilla para la opción BEBER en COMER/BEBER */
    val SPRITE_DRINK: IntArray = sprite16(arrayOf(
        ".........###....",
        "........##......",
        ".......##.......",
        "...##########...",
        "...#........#...",
        "...#.######.#...",
        "...#.######.#...",
        "....########....",
        "....########....",
        ".....######.....",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    // ------------------------------------------------------------------------
    // 6 ICONOS PIXEL-ART 16x16 DEL MENÚ PRINCIPAL GAMER-GOTCHI
    // 0: COMER/BEBER | 1: DORMIR | 2: CURAR | 3: BAÑO | 4: PERSONAJE | 5: STATS
    // ------------------------------------------------------------------------

    /** Icono 0: COMER / BEBER (Onigiri + Vaso con pajilla en Pixel Art 16x16) */
    val ICON_FEED_16: IntArray = sprite16(arrayOf(
        "...........###..",
        "..........##....",
        "...###....######",
        "..#####...#....#",
        ".#######..#.####",
        "#########.#.####",
        "###...###.#.####",
        "#########..####.",
        "................",
        "..############..",
        "...##########...",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Icono 1: DORMIR (Luna creciente + Zzz en Pixel Art 16x16) */
    val ICON_SLEEP_16: IntArray = sprite16(arrayOf(
        "..........#####.",
        "....####.....##.",
        "..######....##..",
        ".#####.....#####",
        "####............",
        "####.....####...",
        "####.......#....",
        ".#####....#.....",
        "..######.####...",
        "....#######.....",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Icono 2: CURAR (Botiquín con Cruz Médica en Pixel Art 16x16) */
    val ICON_HEAL_16: IntArray = sprite16(arrayOf(
        ".....######.....",
        ".....#....#.....",
        ".##############.",
        "#..............#",
        "#.....####.....#",
        "#.....####.....#",
        "#...########...#",
        "#...########...#",
        "#.....####.....#",
        "#.....####.....#",
        "#..............#",
        ".##############.",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Icono 3: BAÑO (Ducha + Gotas de Agua limpiando en Pixel Art 16x16) */
    val ICON_BATH_16: IntArray = sprite16(arrayOf(
        "..########......",
        "..##....###.....",
        "..##...#####....",
        "..##..#######...",
        "..##............",
        "..##..#..#..#...",
        "..##.#..#..#....",
        "..##....#..#..#.",
        "..##..#..#..#...",
        ".####...........",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Icono 4: CAMBIAR PERSONAJE (Carita Pixel-Art con flechas < >) */
    val ICON_CHAR_SELECT_16: IntArray = sprite16(arrayOf(
        "....########....",
        "...##########...",
        "..###..##..###..",
        "..###..##..###..",
        ".#..########..#.",
        "##...######...##",
        ".#..########..#.",
        "...###....###...",
        "....##....##....",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Icono 5: ESTADÍSTICAS Y SCORE (Trofeo + Barras de Nivel en Pixel Art 16x16) */
    val ICON_STATS_16: IntArray = sprite16(arrayOf(
        "............###.",
        ".######.....###.",
        "########....###.",
        ".######.#######.",
        "..####..#######.",
        "...##...#######.",
        "..####..#######.",
        ".######.#######.",
        "................",
        "################",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    val MENU_ICONS_6: Array<IntArray> = arrayOf(
        ICON_FEED_16,
        ICON_SLEEP_16,
        ICON_HEAL_16,
        ICON_BATH_16,
        ICON_CHAR_SELECT_16,
        ICON_STATS_16
    )

    val MENU_LABELS_6: Array<String> = arrayOf(
        "COMER",
        "DORMIR",
        "CURAR",
        "BANO",
        "PERS.",
        "STATS"
    )

    fun applySunglassesToRow(rowIndex: Int, eyeRow: Int, currentMask: Int): Int {
        return when (rowIndex) {
            eyeRow - 1 -> {
                // Marco superior de los lentes de sol de barra completa
                (currentMask and 0b1100_0000_0000_0011) or 0b0011_1111_1111_1100
            }
            eyeRow -> {
                // Cristales oscuros rectangulares con reflejo de 1 píxel
                (currentMask and 0b1100_0000_0000_0011) or 0b0001_1011_0110_1100
            }
            else -> currentMask
        }
    }

    /**
     * Superpone la diadema de auriculares retro sobre `headTopRow` y las almohadillas en `eyeRow`.
     */
    fun applyHeadphonesToRow(rowIndex: Int, headTopRow: Int, eyeRow: Int, currentMask: Int): Int {
        val archRow = (headTopRow - 1).coerceAtLeast(0)
        return when (rowIndex) {
            archRow -> currentMask or 0b0001_1111_1111_1000 // Arco superior de la diadema
            in headTopRow until eyeRow -> currentMask or 0b0010_0000_0000_0100 // Bajantes laterales
            eyeRow, eyeRow + 1 -> currentMask or 0b0110_0000_0000_0110 // Esponjitas en las orejas
            else -> currentMask
        }
    }

    /** Superpone un gorrito de dormir a rayas con pompón en sesiones nocturnas (22:00 a 05:59) */
    fun applyNightCapToRow(rowIndex: Int, headTopRow: Int, currentMask: Int): Int {
        val capBase = (headTopRow - 1).coerceAtLeast(2)
        return when (rowIndex) {
            capBase - 2 -> currentMask or 0b0000_0011_1110_0000 // Punta caída del gorrito + pompón
            capBase - 1 -> currentMask or 0b0000_1110_1101_1000 // Cuerpo a rayas del gorrito
            capBase     -> currentMask or 0b0001_1111_1111_0000 // Borde inferior mullido
            else -> currentMask
        }
    }

    // ------------------------------------------------------------------------
    // SPRITES DEL PACK DE EXPANSIÓN DE INTELIGENCIA Y CONCIENCIA DEL EMULADOR
    // ------------------------------------------------------------------------

    /** Variante de Sol Intenso: Sombrilla de playa tropical + Rayos de sol (2 frames) */
    val SPRITE_BEACH_UMBRELLA_1: IntArray = sprite16(arrayOf(
        ".#.#..####......",
        "..##.######.....",
        ".#.##########...",
        "..############..",
        ".##############.",
        ".#.##.####.##.#.",
        ".......##.......",
        ".......##.......",
        ".......##.......",
        "......##........",
        "......##........",
        ".....##.........",
        "...##########...",
        "..############..",
        "................",
        "................"
    ))

    val SPRITE_BEACH_UMBRELLA_2: IntArray = sprite16(arrayOf(
        "..#...####..#...",
        ".###.######.....",
        "..#.##########..",
        "...############.",
        "..##############",
        "..#.##.####.##.#",
        "........##......",
        "........##......",
        ".......##.......",
        ".......##.......",
        "......##........",
        ".....##.........",
        "...##########...",
        "..############..",
        "................",
        "................"
    ))

    /** Variante de Oscuridad / Boktai Sol = 0: Linterna / Vela parpadeante (2 frames) */
    val SPRITE_NIGHT_LANTERN_1: IntArray = sprite16(arrayOf(
        ".......##.......",
        "......####......",
        "..#...####...#..",
        "......####......",
        ".......##.......",
        ".....######.....",
        "....#......#....",
        "....#..##..#....",
        "....#..##..#....",
        "....#..##..#....",
        "....########....",
        "...##########...",
        "................",
        "................",
        "................",
        "................"
    ))

    val SPRITE_NIGHT_LANTERN_2: IntArray = sprite16(arrayOf(
        "........#.......",
        "...#...###..#...",
        "......####......",
        "..#...####...#..",
        ".......##.......",
        ".....######.....",
        "....#......#....",
        "....#..##..#....",
        "....#..##..#....",
        "....#..##..#....",
        "....########....",
        "...##########...",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Save State Fase 1: Cámara fotográfica retro disparando flash */
    val SPRITE_CAMERA_FLASH_1: IntArray = sprite16(arrayOf(
        ".#.....##.....#.",
        "..#....##....#..",
        "....########....",
        "..############..",
        ".##..........##.",
        ".##...####...##.",
        ".##..##..##..##.",
        ".##..##..##..##.",
        ".##...####...##.",
        ".##..........##.",
        "..############..",
        "..#..........#..",
        ".#............#.",
        "................",
        "................",
        "................"
    ))

    /** Save State Fase 2: Fotografía Polaroid revelada */
    val SPRITE_POLAROID_PHOTO: IntArray = sprite16(arrayOf(
        "..############..",
        "..#..........#..",
        "..#.########.#..",
        "..#.#..##..#.#..",
        "..#.#.####.#.#..",
        "..#.#..##..#.#..",
        "..#.########.#..",
        "..#..........#..",
        "..#...####...#..",
        "..#..........#..",
        "..############..",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Load State: Haces de teletransportación cuántica (2 frames) */
    val LAYER_TELEPORT_BEAM_1: IntArray = sprite16(arrayOf(
        "..#...#..#...#..",
        "..#..........#..",
        "....#......#....",
        "..#...#..#...#..",
        "....#......#....",
        "..#..........#..",
        "....#......#....",
        "..#...#..#...#..",
        "....#......#....",
        "..#..........#..",
        "....#......#....",
        "..#...#..#...#..",
        "................",
        "................",
        "................",
        "................"
    ))

    val LAYER_TELEPORT_BEAM_2: IntArray = sprite16(arrayOf(
        "....#......#....",
        "..#...#..#...#..",
        "..#..........#..",
        "....#......#....",
        "..#...#..#...#..",
        "....#......#....",
        "..#..........#..",
        "....#......#....",
        "..#...#..#...#..",
        "....#......#....",
        "..#..........#..",
        "....#..##..#....",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Rewind (Retroceso): Cinta de casete y flechas '<<' rebobinando el tiempo */
    val SPRITE_REWIND_TAPE_1: IntArray = sprite16(arrayOf(
        "....#....#......",
        "...##...##......",
        "..###..###......",
        "...##...##......",
        "....#....#......",
        ".##############.",
        "#..............#",
        "#..###....###..#",
        "#..#.#....#.#..#",
        "#..###....###..#",
        "#...########...#",
        ".##############.",
        "................",
        "................",
        "................",
        "................"
    ))

    val SPRITE_REWIND_TAPE_2: IntArray = sprite16(arrayOf(
        "..#....#........",
        ".##...##........",
        "###..###........",
        ".##...##........",
        "..#....#........",
        ".##############.",
        "#..............#",
        "#..###....###..#",
        "#..###....###..#",
        "#..###....###..#",
        "#...########...#",
        ".##############.",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Fast Forward ('>>'): Líneas aerodinámicas de viento a máxima velocidad */
    val LAYER_SPEED_LINES_1: IntArray = sprite16(arrayOf(
        "######..........",
        "..........#####.",
        "...#####........",
        "................",
        "#######.........",
        "...........####.",
        "................",
        "..######........",
        "................",
        "#####...........",
        ".........######.",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    val LAYER_SPEED_LINES_2: IntArray = sprite16(arrayOf(
        "....######......",
        "######..........",
        ".........######.",
        "................",
        "...#######......",
        "#####...........",
        "................",
        "........######..",
        "####............",
        "................",
        "..#######.......",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Pausa del Juego Variante 1: Cubo de palomitas de maíz recién hechas */
    val SPRITE_POPCORN_BUCKET: IntArray = sprite16(arrayOf(
        "....##..###.....",
        "..#####.#####...",
        ".#############..",
        "..###########...",
        ".##############.",
        "..#..##..##..#..",
        "..#..##..##..#..",
        "..#..##..##..#..",
        "...#.##..##.#...",
        "...#.##..##.#...",
        "...##########...",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Pausa del Juego Variante 2: Binoculares explorando la pantalla en pausa */
    val SPRITE_BINOCULARS: IntArray = sprite16(arrayOf(
        "................",
        "................",
        "...###....###...",
        "..#####..#####..",
        ".##############.",
        "######.##.######",
        "##..##.##.##..##",
        "##..##....##..##",
        "######....######",
        ".####......####.",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Reset Core / Consuelo tras perder: Banderita blanca ondeando + Corazón de ánimo */
    val SPRITE_WHITE_FLAG_1: IntArray = sprite16(arrayOf(
        "...........##.#.",
        "..##......#####.",
        "..#######..###..",
        "..#.....#...#...",
        "..#.....#.......",
        "..#######.......",
        "..##............",
        "..##............",
        "..##............",
        "..##............",
        ".####...........",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    val SPRITE_WHITE_FLAG_2: IntArray = sprite16(arrayOf(
        "..........##.#..",
        "..##.....#####..",
        "..######..###...",
        "..#....##..#....",
        "..#.....#.......",
        "..#######.......",
        "..##............",
        "..##............",
        "..##............",
        "..##............",
        ".####...........",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Link Cable / Multijugador: Antena de radio emitiendo ondas al Jugador 2 */
    val SPRITE_LINK_ANTENNA_1: IntArray = sprite16(arrayOf(
        "...#........#...",
        "..#...####...#..",
        ".#...######...#.",
        "..#...####...#..",
        "...#...##...#...",
        ".......##.......",
        "......####......",
        "......####......",
        ".....##..##.....",
        "....########....",
        "...##......##...",
        "..###......###..",
        "................",
        "................",
        "................",
        "................"
    ))

    val SPRITE_LINK_ANTENNA_2: IntArray = sprite16(arrayOf(
        ".#............#.",
        "#..#..####..#..#",
        "#.#..######..#.#",
        "#..#..####..#..#",
        ".#.....##.....#.",
        ".......##.......",
        "......####......",
        "......####......",
        ".....##..##.....",
        "....########....",
        "...##......##...",
        "..###......###..",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Fidget Curiosidad: Mariposa pixel-art aleteando (2 frames) */
    val LAYER_BUTTERFLY_1: IntArray = sprite16(arrayOf(
        "..........##.##.",
        ".........#######",
        "..........#####.",
        ".........##.#.##",
        "..........#...#.",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    val LAYER_BUTTERFLY_2: IntArray = sprite16(arrayOf(
        "................",
        "..........#.#...",
        "..........###...",
        ".........#####..",
        "..........###...",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Interacción Táctil (Caricias) y Batería 100%: Corazoncitos flotando */
    val LAYER_HEARTS_1: IntArray = sprite16(arrayOf(
        ".##.#......##.#.",
        "#####.....#####.",
        ".###.......###..",
        "..#.........#...",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    val LAYER_HEARTS_2: IntArray = sprite16(arrayOf(
        ".....##.#.......",
        "....#####.......",
        ".....###........",
        ".##.#.#....##.#.",
        "#####.....#####.",
        ".###.......###..",
        "..#.........#...",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Interacción Táctil (Cosquillas): Estrellitas de risa saltarinas */
    val LAYER_TICKLE_SPARKS_1: IntArray = sprite16(arrayOf(
        "..#..........#..",
        ".###........###.",
        "..#..........#..",
        "................",
        "#..............#",
        "##............##",
        "#..............#",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    val LAYER_TICKLE_SPARKS_2: IntArray = sprite16(arrayOf(
        "......#..#......",
        ".....######.....",
        "......#..#......",
        ".#............#.",
        "###..........###",
        ".#............#.",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Reloj Circadiano Mañana (06:00-10:59): Tacita de café / chocolate caliente humeante */
    val SPRITE_MORNING_COFFEE_1: IntArray = sprite16(arrayOf(
        ".....#....#.....",
        "....#....#......",
        ".....#....#.....",
        "................",
        "..##########....",
        "..#........###..",
        "..#.######.#.#..",
        "..#.######.###..",
        "...#......#.....",
        "....######......",
        "..##########....",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    val SPRITE_MORNING_COFFEE_2: IntArray = sprite16(arrayOf(
        "....#....#......",
        ".....#....#.....",
        "....#....#......",
        "................",
        "..##########....",
        "..#........###..",
        "..#.######.#.#..",
        "..#.######.###..",
        "...#......#.....",
        "....######......",
        "..##########....",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    // ========================================================================
    // PARTE 1: ANIMACIONES EMOCIONALES REACTIVAS (16x16 1-BIT PIXEL ART)
    // ========================================================================

    /**
     * 1. "GAME_OVER_CRY" (Derrota del jugador - 2 frames de bucle):
     * El personaje sentado en el suelo, sollozando con la boca abierta y
     * chorros de lágrimas de píxeles cayendo a ambos lados.
     */
    val GAME_OVER_CRY_1: IntArray = sprite16(arrayOf(
        "................",
        "....########....",
        "...##########...",
        "..###......###..",
        "..##.######.##..",
        ".#.##########.#.",
        "#..##..##..##..#",
        "...##.####.##...",
        "..###.#..#.###..",
        ".#..########..#.",
        "#...########...#",
        "...##########...",
        "..####....####..",
        ".#####....#####.",
        "................",
        "................"
    ))

    val GAME_OVER_CRY_2: IntArray = sprite16(arrayOf(
        "................",
        "................",
        "....########....",
        "...##########...",
        "..###......###..",
        ".###.######.###.",
        "#..##########..#",
        ".#.##.####.##.#.",
        "#..##.####.##..#",
        "...##########...",
        ".#.##########.#.",
        "..############..",
        "..####....####..",
        ".#####....#####.",
        "................",
        "................"
    ))

    /** Capa superpuesta de lágrimas cayendo para aplicar "GAME_OVER_CRY" a cualquiera de los 20 personajes */
    val LAYER_GAME_OVER_TEARS_1: IntArray = sprite16(arrayOf(
        "................",
        "................",
        "................",
        "................",
        ".#............#.",
        "#.#..........#.#",
        "#..............#",
        ".#............#.",
        "................",
        "#..............#",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    val LAYER_GAME_OVER_TEARS_2: IntArray = sprite16(arrayOf(
        "................",
        "................",
        "................",
        "................",
        "................",
        ".#............#.",
        "#.#..........#.#",
        "#..............#",
        ".#............#.",
        "................",
        ".#............#.",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /**
     * 2. "VICTORY_DANCE" (Victoria de jefe / Logro desbloqueado - 2 frames):
     * El personaje saltando con los bracitos arriba y destellos/confeti de 1 píxel alrededor.
     */
    val VICTORY_DANCE_1: IntArray = sprite16(arrayOf(
        ".#..........#...",
        "...####..####...",
        "..############..",
        ".###........###.",
        "#.##.#....#.##.#",
        "###..........###",
        ".###..####..###.",
        "..############..",
        "...##########...",
        ".#..########..#.",
        "....###..###....",
        "...##......##...",
        ".............#..",
        "..#.............",
        "................",
        "................"
    ))

    val VICTORY_DANCE_2: IntArray = sprite16(arrayOf(
        "...#..........#.",
        "................",
        "...####..####...",
        "..############..",
        ".###........###.",
        ".#.##..##..##.#.",
        "..##........##..",
        "#..###.##.###..#",
        ".#.##########.#.",
        "...##########...",
        "....########....",
        ".....##..##.....",
        "....##....##....",
        ".#............#.",
        "................",
        "................"
    ))

    /** Capa de confeti y destellos de 1 píxel para superponer en "VICTORY_DANCE" sobre los 20 personajes */
    val LAYER_VICTORY_CONFETTI_1: IntArray = sprite16(arrayOf(
        ".#.....#......#.",
        "....#.......#...",
        "#.............#.",
        "................",
        ".#............#.",
        "................",
        "#..............#",
        "................",
        ".#............#.",
        "................",
        "................",
        "#..............#",
        "...#........#...",
        "................",
        "................",
        "................"
    ))

    val LAYER_VICTORY_CONFETTI_2: IntArray = sprite16(arrayOf(
        "...#........#...",
        ".#.....#......#.",
        "....#.......#...",
        "#..............#",
        "................",
        ".#............#.",
        "................",
        "#..............#",
        "................",
        ".#............#.",
        "#..............#",
        "................",
        ".#............#.",
        "....#......#....",
        "................",
        "................"
    ))

    /**
     * 3. "PANIC_RUSH" (Pánico cuando el jugador aporrea botones rápido - 2 frames):
     * Ojos abiertos de par en par, gota de sudor lateral y pies en movimiento agitado.
     */
    val PANIC_RUSH_1: IntArray = sprite16(arrayOf(
        ".............##.",
        "....########.###",
        "...##########.##",
        "..##........##..",
        ".##.##....##.##.",
        "#.#.##....##.#.#",
        "#.#..........#.#",
        "..#...####...#..",
        "..#..#....#..#..",
        "...##########...",
        "....########....",
        "...###....##....",
        "..###......##...",
        "................",
        "................",
        "................"
    ))

    val PANIC_RUSH_2: IntArray = sprite16(arrayOf(
        ".##.............",
        "###.########....",
        "##.##########...",
        "..##........##..",
        ".##.##....##.##.",
        "#.#.##....##.#.#",
        "#.#..........#.#",
        "..#...####...#..",
        "..#..#....#..#..",
        "...##########...",
        "....########....",
        "....##....###...",
        "...##......###..",
        "................",
        "................",
        "................"
    ))

    /**
     * 4. "CARTRIDGE_SNACK" (Hora del aperitivo / Carga de batería - 2 frames):
     * El bicho sosteniendo un mini-cartucho de Game Boy y dándole mordisquitos felices.
     */
    val CARTRIDGE_SNACK_1: IntArray = sprite16(arrayOf(
        "................",
        "....########....",
        "...##########...",
        "..###......###..",
        "..##.#....#.##..",
        "..##........##..",
        "..###.####.###..",
        ".#####....#####.",
        ".##.########.##.",
        "..#.#.####.#.#..",
        "..#.#.#..#.#.#..",
        "..#.########.#..",
        "...##########...",
        "...###....###...",
        "................",
        "................"
    ))

    val CARTRIDGE_SNACK_2: IntArray = sprite16(arrayOf(
        "..#..........#..",
        "....########....",
        "...##########...",
        "..###......###..",
        "..##.##..##.##..",
        "..##........##..",
        "..###..##..###..",
        ".#####....#####.",
        ".##..#######.##.",
        "..#..#.###.#.#..",
        "..#..#.###.#.#..",
        "..#..#######.#..",
        "...##########...",
        "...###....###...",
        "................",
        "................"
    ))

    /** Prop de 16x16: Mini-Cartucho clásico de Game Boy (con muesca superior y etiqueta) */
    val SPRITE_GB_CARTRIDGE_1: IntArray = sprite16(arrayOf(
        "................",
        "..###########...",
        "..#############.",
        "..##.........##.",
        "..##.#######.##.",
        "..##.#######.##.",
        "..##.#.....#.##.",
        "..##.#.###.#.##.",
        "..##.#######.##.",
        "..##.........##.",
        "..##...###...##.",
        "..##....#....##.",
        "..#############.",
        "..#############.",
        "................",
        "................"
    ))

    /** Mini-Cartucho con mordisco en la esquina y migajas de píxeles */
    val SPRITE_GB_CARTRIDGE_2: IntArray = sprite16(arrayOf(
        ".#..............",
        "....#########...",
        "...############.",
        "#..#.........##.",
        "..##.#######.##.",
        "..##.#######.##.",
        "..##.#.....#.##.",
        "..##.#.###.#.##.",
        "..##.#######.##.",
        "..##.........##.",
        "..##...###...##.",
        "..##....#....##.",
        "..#############.",
        "..#############.",
        "................",
        "................"
    ))

    /**
     * 5. "NAP_SLEEP" (Inactividad prolongada - 2 frames):
     * El personaje acurrucado durmiendo plácidamente con letras "z" flotantes que ascienden.
     */
    val NAP_SLEEP_1: IntArray = sprite16(arrayOf(
        "................",
        "...........####.",
        ".............#..",
        "............#...",
        "...........####.",
        "................",
        "....########....",
        "...##########...",
        "..##........##..",
        ".##.##....##.##.",
        ".##..........##.",
        ".###...##...###.",
        "..############..",
        "...##########...",
        "................",
        "................"
    ))

    val NAP_SLEEP_2: IntArray = sprite16(arrayOf(
        "............###.",
        ".............#..",
        "............###.",
        "........####....",
        "..........#.....",
        "........####....",
        "................",
        "....########....",
        "...##########...",
        "..##........##..",
        ".##.##....##.##.",
        ".##....##....##.",
        "..############..",
        "...##########...",
        "................",
        "................"
    ))

    // ========================================================================
    // PARTE 2: ACCESORIOS SUPERPUESTOS (HATS / GEAR EN CAPA DE 16x16)
    // Diseñados para encajar en la parte superior/ojos de una criatura con
    // cabeza estándar de 10 píxeles de ancho (columnas 3..12).
    // ========================================================================

    /** 1. "HAT_PLUMBER_CAP": Gorra clásica con visera pronunciada hacia adelante (derecha) */
    val HAT_PLUMBER_CAP: IntArray = sprite16(arrayOf(
        ".....######.....",
        "...##########...",
        "..###########...",
        "..##############",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** 2. "HAT_HERO_HOOD": Gorro largo puntiagudo de héroe con caída trasera y pluma lateral */
    val HAT_HERO_HOOD: IntArray = sprite16(arrayOf(
        "..........####..",
        "........######..",
        "..####.#####....",
        "...##########...",
        "..############..",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** 3. "HAT_SPACE_HELMET": Visor futurista de cazarrecompensas espacial con antena */
    val HAT_SPACE_HELMET: IntArray = sprite16(arrayOf(
        ".......##.......",
        "....########....",
        "...##########...",
        "..###......###..",
        "..##.######.##..",
        "..##.######.##..",
        "..###......###..",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** 4. "HAT_ROYAL_CROWN": Corona real clásica de 3 puntas con joyas en la base */
    val HAT_ROYAL_CROWN: IntArray = sprite16(arrayOf(
        "...#...##...#...",
        "...##.####.##...",
        "...##########...",
        "...#.##..##.#...",
        "..############..",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** 5. "GEAR_SHADES": Gafas de sol oscuras pixeladas de 8 bits ("Deal With It") */
    val GEAR_SHADES: IntArray = sprite16(arrayOf(
        "................",
        "................",
        "................",
        "................",
        "..############..",
        "..#.###..#.###..",
        "...####...####..",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** 6. "GEAR_HEADPHONES": Auriculares de diadema retro apoyados en los laterales de la cabeza */
    val GEAR_HEADPHONES: IntArray = sprite16(arrayOf(
        "....########....",
        "...##########...",
        "..##........##..",
        "..#..........#..",
        ".###........###.",
        ".###........###.",
        ".###........###.",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Cosplay Pokémon: Gorra de entrenador Ash con visera */
    val HAT_TRAINER_CAP: IntArray = sprite16(arrayOf(
        "......####......",
        ".....######.....",
        "....###..###....",
        "...########.....",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Cosplay Sonic: Púas aerodinámicas de erizo */
    val HAT_SONIC_QUILLS: IntArray = sprite16(arrayOf(
        "..##....##......",
        "...###...###....",
        "....###...###...",
        ".....#######....",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Cosplay Kirby: Gorro abombado blanco de Chef */
    val HAT_KIRBY_CHEF: IntArray = sprite16(arrayOf(
        ".....######.....",
        "....########....",
        "....########....",
        ".....######.....",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /** Cama con cobija y conejo enfermo en reposo (Frame 1) */
    val SPRITE_BED_SICK_1: IntArray = sprite16(arrayOf(
        "................",
        ".....###........",
        "....#####.......",
        "...##...##......",
        "..#..#.#..#.....",
        "..#.......#.....",
        "..#..-..-..#....",
        "..#...==...####.",
        "..#........#....",
        ".###############",
        ".#.#.#.#.#.#.#.#",
        ".#.#.#.#.#.#.#.#",
        ".###############",
        "##.............#",
        "#...............",
        "#..............."
    ))

    /** Cama con cobija y conejo enfermo en reposo (Frame 2 - respiración suave) */
    val SPRITE_BED_SICK_2: IntArray = sprite16(arrayOf(
        "................",
        ".....###........",
        "....#####.......",
        "...##...##......",
        "..#..#.#..#.....",
        "..#.......#.....",
        "..#..-..-..#....",
        "..#...==...###..",
        "..#........#....",
        ".###############",
        ".#.#.#.#.#.#.#.#",
        ".#.#.#.#.#.#.#.#",
        ".###############",
        "##.............#",
        "#...............",
        "#..............."
    ))

    /** Cuchara con gotero medicinal */
    val SPRITE_MEDICINE_SPOON: IntArray = sprite16(arrayOf(
        "................",
        "................",
        ".......###......",
        "......#...#.....",
        "......#.#.#.....",
        ".......###......",
        "........#.......",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................",
        "................"
    ))

    /**
     * Superpone cualquiera de los 6 accesorios (HAT_PLUMBER_CAP, HAT_HERO_HOOD,
     * HAT_SPACE_HELMET, HAT_ROYAL_CROWN, GEAR_SHADES, GEAR_HEADPHONES) ajustándolo
     * automáticamente a la altura de cabeza (`headTopRow`) y ojos (`eyeRow`) de cada especie.
     */
    fun applyHatGearToRow(
        hat: TamaHatGear,
        rowIndex: Int,
        headTopRow: Int,
        eyeRow: Int,
        currentMask: Int
    ): Int {
        return when (hat) {
            TamaHatGear.NONE -> currentMask
            TamaHatGear.HAT_PLUMBER_CAP -> {
                val srcRow = rowIndex - (headTopRow - 2).coerceAtLeast(0)
                if (srcRow in 0..3) currentMask or HAT_PLUMBER_CAP[srcRow] else currentMask
            }
            TamaHatGear.HAT_HERO_HOOD -> {
                val srcRow = rowIndex - (headTopRow - 2).coerceAtLeast(0)
                if (srcRow in 0..4) currentMask or HAT_HERO_HOOD[srcRow] else currentMask
            }
            TamaHatGear.HAT_SPACE_HELMET -> {
                val srcRow = rowIndex - (eyeRow - 4).coerceAtLeast(0)
                if (srcRow in 0..6) {
                    if (srcRow in 4..5) {
                        // El visor espacial limpia el interior para que destaque el cristal T-Visor
                        (currentMask and 0b1100_0000_0000_0011) or HAT_SPACE_HELMET[srcRow]
                    } else {
                        currentMask or HAT_SPACE_HELMET[srcRow]
                    }
                } else currentMask
            }
            TamaHatGear.HAT_ROYAL_CROWN -> {
                val srcRow = rowIndex - (headTopRow - 3).coerceAtLeast(0)
                if (srcRow in 0..4) currentMask or HAT_ROYAL_CROWN[srcRow] else currentMask
            }
            TamaHatGear.GEAR_SHADES -> {
                val srcRow = rowIndex - (eyeRow - 1) + 4
                if (srcRow in 4..6) {
                    (currentMask and 0b1100_0000_0000_0011) or GEAR_SHADES[srcRow]
                } else currentMask
            }
            TamaHatGear.HAT_TRAINER_CAP -> {
                val srcRow = rowIndex - (headTopRow - 2).coerceAtLeast(0)
                if (srcRow in 0..3) currentMask or HAT_TRAINER_CAP[srcRow] else currentMask
            }
            TamaHatGear.HAT_SONIC_QUILLS -> {
                val srcRow = rowIndex - (headTopRow - 3).coerceAtLeast(0)
                if (srcRow in 0..3) currentMask or HAT_SONIC_QUILLS[srcRow] else currentMask
            }
            TamaHatGear.HAT_KIRBY_CHEF -> {
                val srcRow = rowIndex - (headTopRow - 3).coerceAtLeast(0)
                if (srcRow in 0..3) currentMask or HAT_KIRBY_CHEF[srcRow] else currentMask
            }
        }
    }

    // ------------------------------------------------------------------------
    // LOS 20 PERSONAJES CON SUS METADATOS DE ANCLAJE FACIAL Y CORPORAL
    // ------------------------------------------------------------------------
    val ALL_SPECIES: List<TamaSpecies> = listOf(
        // 0. Bitling
        createSpecies(0, "Bitling", GrowthStage.BABY, 5, headTopRow = 5, eyeRow = 7, footRow = 11, arrayOf(
            "................",
            "................",
            "................",
            "................",
            "................",
            ".....######.....",
            "....########....",
            "...##.####.##...",
            "...##########...",
            "...###....###...",
            "....########....",
            ".....######.....",
            "................",
            "................",
            "................",
            "................"
        )),
        // 1. Cloudbit
        createSpecies(1, "Cloudbit", GrowthStage.BABY, 5, headTopRow = 5, eyeRow = 7, footRow = 11, arrayOf(
            "................",
            "................",
            "................",
            "................",
            "................",
            ".....######.....",
            "....#......#....",
            "...#.#....#.#...",
            "...#........#...",
            "...#..####..#...",
            "....#......#....",
            ".....######.....",
            "................",
            "................",
            "................",
            "................"
        )),
        // 2. Pebblex
        createSpecies(2, "Pebblex", GrowthStage.CHILD, 10, headTopRow = 3, eyeRow = 5, footRow = 11, arrayOf(
            "................",
            "................",
            "................",
            "....########....",
            "...#........#...",
            "..#..#....#..#..",
            "..#..........#..",
            "..#...####...#..",
            "..#..........#..",
            "...#........#...",
            "....########....",
            "....##....##....",
            "................",
            "................",
            "................",
            "................"
        )),
        // 3. Sproutix
        createSpecies(3, "Sproutix", GrowthStage.CHILD, 10, headTopRow = 2, eyeRow = 5, footRow = 10, arrayOf(
            "................",
            ".......##.......",
            "......####......",
            "....########....",
            "...#........#...",
            "..#..#....#..#..",
            "..#....##....#..",
            "..#..........#..",
            "...#........#...",
            "....########....",
            "....#......#....",
            "................",
            "................",
            "................",
            "................",
            "................"
        )),
        // 4. Nibbit
        createSpecies(4, "Nibbit", GrowthStage.CHILD, 12, headTopRow = 2, eyeRow = 5, footRow = 11, arrayOf(
            "................",
            "................",
            "....########....",
            "...#........#...",
            "..#..##..##..#..",
            "..#..##..##..#..",
            "..#..........#..",
            "..#...####...#..",
            "...#........#...",
            "....########....",
            "....#..##..#....",
            "...##......##...",
            "................",
            "................",
            "................",
            "................"
        )),
        // 5. Spikix
        createSpecies(5, "Spikix", GrowthStage.CHILD, 11, headTopRow = 2, eyeRow = 5, footRow = 10, arrayOf(
            ".......##.......",
            "......####......",
            ".......##.......",
            "....########....",
            "...#........#...",
            "..#..#....#..#..",
            "..#..........#..",
            "..#..######..#..",
            "...#........#...",
            "....########....",
            "....##....##....",
            "................",
            "................",
            "................",
            "................",
            "................"
        )),
        // 6. Berrion
        createSpecies(6, "Berrion", GrowthStage.TEEN, 15, headTopRow = 1, eyeRow = 4, footRow = 10, arrayOf(
            "....##.##.##....",
            "...##########...",
            "....########....",
            "...#........#...",
            "..#..#....#..#..",
            "..#.#......#.#..",
            "...#...##...#...",
            "...#.#....#.#...",
            "....#......#....",
            ".....######.....",
            ".....#....#.....",
            "................",
            "................",
            "................",
            "................",
            "................"
        )),
        // 7. Sparky
        createSpecies(7, "Sparky", GrowthStage.TEEN, 18, headTopRow = 1, eyeRow = 5, footRow = 11, arrayOf(
            "................",
            "...###....###...",
            "..#####..#####..",
            "..#..........#..",
            "..#..##..##..#..",
            "..#..##..##..#..",
            "..#..........#..",
            "...##########...",
            "....#......#....",
            "...##......##...",
            "....########....",
            "....#......#....",
            "................",
            "................",
            "................",
            "................"
        )),
        // 8. Pyrobit
        createSpecies(8, "Pyrobit", GrowthStage.TEEN, 16, headTopRow = 1, eyeRow = 4, footRow = 9, arrayOf(
            "......#..#......",
            "....#.####.#....",
            "...##########...",
            "..#..........#..",
            "..#..##..##..#..",
            "..#....##....#..",
            "..#..######..#..",
            "...#........#...",
            "....########....",
            ".....#....#.....",
            "................",
            "................",
            "................",
            "................",
            "................",
            "................"
        )),
        // 9. Bulbit
        createSpecies(9, "Bulbit", GrowthStage.TEEN, 15, headTopRow = 2, eyeRow = 5, footRow = 10, arrayOf(
            ".......##.......",
            "......####......",
            ".....##..##.....",
            "....#......#....",
            "...#........#...",
            "..#..#....#..#..",
            "..#..........#..",
            "..#....##....#..",
            "...#........#...",
            "....########....",
            "....##....##....",
            "................",
            "................",
            "................",
            "................",
            "................"
        )),
        // 10. Zapkin
        createSpecies(10, "Zapkin", GrowthStage.TEEN, 17, headTopRow = 2, eyeRow = 4, footRow = 9, arrayOf(
            "..##........##..",
            "...#........#...",
            "...##########...",
            "..#..........#..",
            "..#.##....##.#..",
            "..#..........#..",
            "..#..######..#..",
            "...#..####..#...",
            "....########....",
            "....#......#....",
            "................",
            "................",
            "................",
            "................",
            "................",
            "................"
        )),
        // 11. Luminox
        createSpecies(11, "Luminox", GrowthStage.ADULT, 30, headTopRow = 1, eyeRow = 5, footRow = 13, arrayOf(
            "................",
            "..####....####..",
            ".######..######.",
            ".##############.",
            ".##...####...##.",
            ".#..##.##.##..#.",
            ".#..##.##.##..#.",
            ".##...####...##.",
            "..############..",
            "...#........#...",
            "..###......###..",
            "..#.#......#.#..",
            "....########....",
            "...##......##...",
            "................",
            "................"
        )),
        // 12. Mossling
        createSpecies(12, "Mossling", GrowthStage.ADULT, 35, headTopRow = 1, eyeRow = 3, footRow = 12, arrayOf(
            "....########....",
            "...#........#...",
            "..#..#....#..#..",
            "..#..........#..",
            "..#..######..#..",
            "..#.#......#.#..",
            "..#..######..#..",
            "...#........#...",
            "..##........##..",
            ".#.#........#.#.",
            "...#........#...",
            "....########....",
            "...##......##...",
            "................",
            "................",
            "................"
        )),
        // 13. Ribbonix
        createSpecies(13, "Ribbonix", GrowthStage.ADULT, 28, headTopRow = 2, eyeRow = 5, footRow = 12, arrayOf(
            "......####......",
            ".....#....#.....",
            ".....#.##.#.....",
            "....########....",
            "...#........#...",
            "..#..##..##..#..",
            "..#..##..##..#..",
            "..#....##....#..",
            "...#........#...",
            "..##.######.##..",
            "....#......#....",
            "....########....",
            "....##....##....",
            "................",
            "................",
            "................"
        )),
        // 14. Shadownix
        createSpecies(14, "Shadownix", GrowthStage.ADULT, 30, headTopRow = 1, eyeRow = 3, footRow = 10, arrayOf(
            "...##########...",
            "..############..",
            ".####......####.",
            ".###..#..#..###.",
            ".####......####.",
            "..############..",
            "...##########...",
            "..############..",
            ".##.########.##.",
            "....########....",
            "...##......##...",
            "................",
            "................",
            "................",
            "................",
            "................"
        )),
        // 15. Starbit
        createSpecies(15, "Starbit", GrowthStage.ADULT, 27, headTopRow = 1, eyeRow = 5, footRow = 11, arrayOf(
            "...###....###...",
            "..#..#....#..#..",
            "..#..#....#..#..",
            "..#..######..#..",
            "..#..........#..",
            "..#..##..##..#..",
            "..#..........#..",
            "...#...##...#...",
            "..##........##..",
            "..#..........#..",
            "...##########...",
            "...##......##...",
            "................",
            "................",
            "................",
            "................"
        )),
        // 16. Florix
        createSpecies(16, "Florix", GrowthStage.ADULT, 26, headTopRow = 1, eyeRow = 4, footRow = 11, arrayOf(
            "..###......###..",
            ".#.#.#....#.#.#.",
            "..###.####.###..",
            "...#........#...",
            "..#..#....#..#..",
            "..#..........#..",
            "..#...####...#..",
            "...#........#...",
            "..##.######.##..",
            "...#........#...",
            "....########....",
            "....##....##....",
            "................",
            "................",
            "................",
            "................"
        )),
        // 17. Driftox
        createSpecies(17, "Driftox", GrowthStage.ADULT, 34, headTopRow = 1, eyeRow = 3, footRow = 11, arrayOf(
            "....########....",
            "...#........#...",
            "..#..#....#..#..",
            "..#..........#..",
            "..#.########.#..",
            "..#.#......#.#..",
            "..#.########.#..",
            "...#........#...",
            "....########....",
            "...##......##...",
            "..####....####..",
            ".######..######.",
            "................",
            "................",
            "................",
            "................"
        )),
        // 18. MechaBit
        createSpecies(18, "MechaBit", GrowthStage.SECRET, 45, headTopRow = 2, eyeRow = 5, footRow = 12, arrayOf(
            ".......##.......",
            ".......##.......",
            "..############..",
            "..#..........#..",
            "..#.########.#..",
            "..#.#.#..#.#.#..",
            "..#.########.#..",
            "..#..........#..",
            "..############..",
            "...#........#...",
            "..############..",
            "..#..######..#..",
            "....##....##....",
            "................",
            "................",
            "................"
        )),
        // 19. Eldermax
        createSpecies(19, "Eldermax", GrowthStage.SECRET, 40, headTopRow = 1, eyeRow = 3, footRow = 11, arrayOf(
            "....########....",
            "..##........##..",
            ".#..##....##..#.",
            ".#............#.",
            ".#...######...#.",
            ".#..########..#.",
            "..#...####...#..",
            "...##########...",
            "..##........##..",
            "..#..#....#..#..",
            "...##########...",
            "....##....##....",
            "................",
            "................",
            "................",
            "................"
        ))
    )
}

// ============================================================================
// 3. MOTOR LÓGICO "TAMAGOTCHI VIVO" + COLA DE LOGROS RETROACHIEVEMENTS
// ============================================================================

class TamagotchiEngine(val context: Context) {

    companion object {
        val SPEECH_PHRASES: Map<LiveReactionState, List<String>> = mapOf(
            LiveReactionState.ACHIEVEMENT_CHEST_TADA to listOf(
                "¡MIRA NADA MÁS!", "¡QUÉ BÁRBARO!", "¡ORO PURO CARNAL!", "¡TE LA RIFASTE!", "¡VÁMONOS!",
                "¡QUÉ ELEGANCIA!", "¡ESTÁS PICUDO!", "¡CHULADA DE LOGRO!", "¡ROMPIENDO RÉCORDS!", "¡PEAK RETRO!",
                "¡MEDALLA DE ORO!", "¡PURO CRACK!", "¡ASÍ SE JUEGA!", "¡VÁLGAME DIOS!", "¡QUÉ NIVELAZO!",
                "¡SOPAS!", "¡OTRO PA' LA COLECCIÓN!", "¡DE PELÍCULA!", "¡BOTÍN PESADO!", "¡CON TODO!",
                "¡CORONA BIEN GANADA!", "¡QUÉ PROEZA VIEJO!", "¡ERES UNA LEYENDA!", "¡TESORO DESBLOQUEADO!", "¡FUEGO PURO!",
                "¡ASÍ MERO SE HACE!", "¡REVIENTA EL MARCADOR!", "¡CERO DUDAS CRACK!", "¡QUÉ CHULADA!", "¡MÁQUINA TOTAL!"
            ),
            LiveReactionState.VICTORY_DANCE to listOf(
                "¡A QUE CHANGO!", "¡LES DIMOS EN LA TORRE!", "¡QUÉ PALIZA VIEJO!", "¡FÁCIL Y SENCILLITO!", "¡A CELEBRAR CON TACOS!",
                "¡QUÉ PASEO LES DIMOS!", "¡CHAO PESCAO!", "¡SIN DESPEINARNOS!", "¡MIRA MI BAILECITO!", "¡PURO TALENTO BRUTO!",
                "¡LOS MANDAMOS AL LOBBY!", "¡VENGAN POR OTRA!", "¡INVENCIBLES CARNAL!", "¡QUÉ JUGADÓN!", "¡ASÍ MERO SE HACE!",
                "¡BAILE DE CAMPEÓN!", "¡NO AGUANTARON NADA!", "¡A CASA TEMPRANO!", "¡RITMO PICUDO!", "¡NI ME ROZARON!",
                "¡CONFETI Y SALSA!", "¡TRIUNFO REDONDO!", "¡GG BIEN JUGADO!", "¡SOMOS LOS REYES!", "¡A VOLAR MONOS!"
            ),
            LiveReactionState.GAME_OVER_CRY to listOf(
                "¡NO MANCHES!", "¡FUE EL LAG TE DIGO!", "¡ESE MONO HIZO TRAMPA!", "¡EL BOTÓN SE TRABÓ!", "¡AY MI MADRE!",
                "¡CASI LO TENÍAMOS!", "¡ME ROBARON EL TIRO!", "¡DAME LA REVANCHA!", "¡ESA CAÍDA NO VALIÓ!", "¡QUÉ MALA PATA!",
                "¡NO VI ESE PIXEL!", "¡AUXILIO SAN PEDRO!", "¡PÁSAME EL CONTROL!", "¡VA LA BUENA AHORA SÍ!", "¡AQUÍ NO PASÓ NADA!",
                "¡MALDITO HITBOX CHUECO!", "¡ME DISTRAJO UNA MOSCA!", "¡NO SE VALE EMPUJAR!", "¡AY MI CORAZONCITO!", "¡ESE PISO ERA FALSO!",
                "¡SOPLA EL CARTUCHO!", "¡F EN EL CHAT VIEJO!", "¡CERO Y VAN DOS!", "¡NO ME MIRES CON ESA CARA!", "¡DAME OTRA CHANCE!"
            ),
            LiveReactionState.SAVE_STATE_SNAPSHOT to listOf(
                "¡FOTO PAL RECUERDO!", "¡AQUÍ NO ME MATAN!", "¡POR SI LAS MOSCAS!", "¡GUARDADITO SE VE MEJOR!", "¡SEGURO CONTRA MANCOS!",
                "¡CONGELA EL TIEMPO!", "¡ANTES DEL PELIGRO!", "¡SMILE PAL FLASH!", "¡CLON LISTO CARNAL!", "¡CERO RIESGOS HOY!",
                "¡SALVAVIDAS DE 16 BITS!", "¡MEMORIA DE ACERO!", "¡AQUÍ NO PASA NADA!", "¡RESPALDO TÁCTICO!", "¡FOTITO FAMILIAR!",
                "¡SEGURO DE VIDA RETRO!", "¡PUNTO FIJO AMIGO!", "¡NI UN PASO ATRÁS!", "¡ANTI DESASTRES!", "¡LISTO EL CHECKPOINT!"
            ),
            LiveReactionState.LOAD_STATE_TELEPORT to listOf(
                "¡AQUÍ NO PASÓ NADA!", "¡DEJA VU MÁGICO!", "¡REVIVÍ DE MILAGRO!", "¡BORRA ESE CHOPAZO!", "¡VIAJE EN EL TIEMPO!",
                "¡SEGUNDA OPORTUNIDAD!", "¡ZAS EN EL ESPACIO!", "¡FUE PURA ILUSIÓN!", "¡AHORA SÍ SALE BIEN!", "¡YA ME SÉ LA MAÑA!",
                "¡TELETRANSPORTE PRO!", "¡REGRESO DE LA TUMBA!", "¡COMO NUEVECITO!", "¡DESHACER LA REGADA!", "¡BORRÓN Y CUENTA NUEVA!",
                "¡SALTO CUÁNTICO CHINGÓN!", "¡MAGIA PURA CARNAL!", "¡FINGE QUE NO VISTE!", "¡OTRA VEZ AL RUEDO!", "¡AQUÍ NO HA NACIDO EL QUE ME GANE!"
            ),
            LiveReactionState.GAME_RESET_COMFORT to listOf(
                "¡DESDE CERITO VIEJO!", "¡REINICIO TÁCTICO!", "¡SOPLA EL CARTUCHO Y ARRANCA OTRA VEZ!", "¡AHORA SÍ VA LA BUENA!",
                "¡BORRÓN Y CUENTA NUEVA!", "¡CALENTAMIENTO APENAS!", "¡MENTE FRÍA Y PULGARES FIRMES!", "¡PÁGINA NUEVA, CERO MIEDO!",
                "¡RESET MÁGICO PAL SISTEMA!", "¡VÁMONOS RECIO DESDE EL INICIO!", "¡ESTA ES LA BUENA CARNAL!"
            ),
            LiveReactionState.CARTRIDGE_SNACK to listOf(
                "¡NUEVO CARTUCHO, NUEVA AVENTURA!", "¡A VER QUÉ TAL ESTÁ ESTA JOYA!", "¡SOPLA EL CARTUCHO Y VÁMONOS!",
                "¡AQUÍ SÍ SE VIENE LO CHIDO!", "¡CAMBIO DE JUEGO, CAMBIO DE SUERTE!", "¡A VER SI EN ESTE NO PIERDES TANTO!",
                "¡INSERTASTE OTRA CHULADA CARNAL!", "¡MIRA NADA MÁS QUÉ BUEN GUSTO!", "¡VÁMONOS RECIO CON ESTE CLÁSICO!",
                "¡SABE A GLORIA Y A PÍXELES NUEVOS!", "¡AQUÍ SÍ VAMOS A DARLE CON TODO!", "¡NUEVO JUEGO EN LA BANDEJA!",
                "¡QUÉ BUEN CARTUCHO TRAJISTE HOY!", "¡A JUGAR SE HA DICHO VIEJO!", "¡DESEMPOLVANDO LA NOSTALGIA PURA!"
            ),
            LiveReactionState.REWIND_MOONWALK to listOf(
                "¡REVERSA REVERSA!", "¡NO VISTE NADA VIEJO!", "¡MOONWALK TÁCTICO!", "¡REGRESA ESA METIDA DE PATA!", "¡VHS EN REVERSA!",
                "¡ESO NO CONTÓ CARNAL!", "¡FINGE DEMENCIA!", "¡TIEMPO PARA ATRÁS!", "¡QUITA ESA CAÍDA!", "¡AQUÍ NO CAÍ!",
                "¡CINTA REBOBINADA!", "¡MATRIX CALLEJERO!", "¡DESLIZA SIN PENA!", "¡BORRA EL GOLPAZO!", "¡NADIE VIO NINGÚN RESBALÓN!"
            ),
            LiveReactionState.WAKE_SHOCK to listOf(
                "¡AY NANITA QUÉ SUSTO!", "¡YA DESPERTÉ NO ME PEGUES!", "¡QUIÉN ANDA AHÍ!", "¡SOLO PESTAÑEÉ UN RATITO!", "¡SE ME SALIÓ EL CORAZÓN!",
                "¡QUÉ FUE ESE RUIDAZO!", "¡MEDITABA CON LOS OJOS CERRADOS!", "¡LISTO PAL COMBATE!", "¡BRINCO DE GATO!", "¡AUCH MI ESPALDA!",
                "¡CASI TIRO EL REFRESCO!", "¡ALERTA ROJA EN EL CUARTO!", "¡OJOS BIEN PELONES!", "¡FIN DE LA SIESTITA!", "¡GUARDIA ARRIBA CARNAL!"
            ),
            LiveReactionState.DIZZY_SHAKE to listOf(
                "¡AY ME MAREO!", "¡NO SOY LICUADORA CARNAL!", "¡SUELTA EL TELÉFONO!", "¡VEO TRES PANTALLAS!", "¡SE ME MUEVE EL PISO!",
                "¡TERREMOTO 9.0!", "¡NO ME AGITES ASÍ!", "¡VOY A ECHAR EL TACO!", "¡TODO DA VUELTAS!", "¡PISO FIRME POR FAVOR!",
                "¡SE ME REVUELVE EL SISTEMA!", "¡MIS PÍXELES ANDAN CHUECOS!", "¡PARÁLE AL ZAPATEADO!", "¡TORBELLINO DE FRUSTACIÓN!", "¡AY MI CABECITA!"
            ),
            LiveReactionState.CHARGING_SURGE to listOf(
                "¡LUZ BENDITA!", "¡CHISPAZO SABROSO!", "¡PICA PERO RICO!", "¡MODO SUPER SAIYAJIN!", "¡JUGO ELÉCTRICO PURO!",
                "¡1000 VOLTIOS AL CUERPO!", "¡PELOS DE PUNTA CARNAL!", "¡GRACIAS POR EL ENCHUFE!", "¡BATERÍA A TOPE!", "¡RECARGANDO EL KI!",
                "¡RAYO PODEROSO!", "¡ENERGÍA LIMPIA DE LA BUENA!", "¡REVIVO DE GOLPE!", "¡FUSIÓN ATÓMICA!", "¡VOLTAJE PICUDO!"
            ),
            LiveReactionState.TOUCH_PETTING_LOVE to listOf(
                "¡Oye, no me despeines las orejas!", "¿Qué onda, me confundes con pantalla táctil de cajero?",
                "Si me tocas tanto cóbrame entrada, carnal.", "Menos caricias y más reflejos en el juego.",
                "Tranquilo, no soy un peluche virtual.", "¿Buscabas el botón secreto o qué?",
                "A ver si juegas con la misma pasión con la que me picas la panza.",
                "No me distraigas que ando en modo competitivo.", "Cuidado con los píxeles, son de colección.",
                "Concentración en la pantalla, mi estimado."
            ),
            LiveReactionState.BUTTON_MASH_PANIC to listOf(
                "¡No aprietes tan duro!", "¡No es carne machaca!", "¡Calma esos dedos locos!", "¡Vas a romper el cristal!",
                "¡Sale humo del pad!", "¡Piedad a los botones!", "¡Despacito que llevo prisa!", "¡Respira hondo!",
                "¡No mates el touch!", "¡Suave compadre!"
            ),
            LiveReactionState.FAST_FORWARD_TURBO to listOf(
                "¡Turbo descontrolado!", "¡A 300 por hora!", "¡Agárrate que volamos!", "¡Sin frenos por la pista!",
                "¡Hiperespacio activado!", "¡Píxeles en llamas!", "¡Salto a la velocidad de la luz!", "¡Vámonos recio!"
            ),
            LiveReactionState.SPRINTING to listOf(
                "¡Pies pa' qué los quiero!", "¡Córrele que te alcanzan!", "¡Cardio obligatorio!",
                "¡A toda máquina!", "¡No me paro hasta la meta!", "¡Patitas de fuego!"
            ),
            LiveReactionState.EAR_COVER_LOUD to listOf(
                "¡Baja el volumen!", "¡Retumba el vecindario!", "¡Mis orejitas retro!", "¡Suena como cañón!",
                "¡Explota la bocina!", "¡Bájale dos rayitas!"
            ),
            LiveReactionState.SHIVER_LOW_BAT to listOf(
                "¡Batería en las últimas, saca el cargador!", "Nos vamos a apagar a medio nivel.",
                "Alerta roja, un cable por piedad.", "Los píxeles se me están desvaneciendo.",
                "Conéctame antes de que pierdas la partida."
            ),
            LiveReactionState.GAME_PAUSED_POPCORN to listOf(
                "Pausa táctica... o el jefe te dio miedo.", "Voy por agua en lo que planeas la estrategia.",
                "El tiempo se detuvo, pero la vergüenza sigue ahí.", "Aprovecha para secarte el sudor de las manos.",
                "¿Fuiste al baño o estás buscando la guía en internet?", "Pausa técnica de la vieja escuela.",
                "Respira hondo, ese salto no estaba tan difícil.", "Aquí te espero, no te tardes un siglo."
            ),
            LiveReactionState.LINK_CABLE_WAVE to listOf(
                "¡Quiúbole Player 2!", "¡Llegó el reto del día!", "¡Duelo en el barrio!",
                "¡A ver de cuál cuero sale más correa!", "¡Bienvenido a la retita!", "¡Sincronizado y listo!"
            ),
            LiveReactionState.LIGHT_NAP_AFK to listOf(
                "Zzz... pantalla en pausa...", "Mimi time...", "Cabezadita estratégica...",
                "Despiértame si hay jefe...", "Almohada virtual...", "Zzz... hasta que muevas el control..."
            ),
            LiveReactionState.HEADBOB_MUSIC to emptyList()
        )
        val NEED_HUNGER_PHRASES = listOf(
            "La panza me ruge como motor desvielado.", "¿Y si nos comemos un emparedado antes del jefe?",
            "Con hambre no se puede apuntar bien.", "La glucosa en cero, compadre.",
            "Una botanita táctica no nos caería mal.", "Hasta los píxeles me huelen a pizza."
        )
        val NEED_DIRTY_PHRASES = listOf(
            "Tírame un baldazo de agua, por higiene.", "Hay cochinada en el piso, saca la escoba.",
            "Desinfecta este humilde cuarto virtual.", "Limpieza general o me voy a huelga.",
            "Un trapito con agua tibia no le hace daño a nadie."
        )
        val NEED_SICK_PHRASES = listOf(
            "Me dio el patatús retro, pásame la medicina.", "Salud vital en peligro, necesito un jarabe.",
            "Fiebre de 8 bits, saca el termómetro.", "Cuidado con los virus de la memoria RAM."
        )
        val NEED_BORED_PHRASES = listOf(
            "¡ESTOY MÁS ABURRIDO QUE UNA OSTRA!", "¡DALE AL BOTÓN QUE ME DORMÍ!", "¡SACA LA ACCIÓN NO TE DUERMAS!",
            "¡CUÉNTAME UN CHISTE O ALGO!", "¿A POCO VAMOS A ESTAR AQUÍ PARADOS?", "¡VAMOS A BUSCAR UN JEFE PA' DARLE!",
            "¡MENOS PLÁTICA Y MÁS DIVERSIÓN!", "¡HAZME CASO NO SEAS CHINVERGÜENZON!", "¡DESPIERTA ESE STICK VIRTUAL!",
            "¡DALE PLAY QUE ME DA LA PEREZA!", "¡UN MINIJUEGO O ME PONGO A RONCAR!", "¡QUÉ CALMA TAN SOSPECHOSA!",
            "¡AVIENTA UN COMBO AUNQUE SEA AL AIRE!", "¿Y LA AVENTURA DÓNDE QUEDÓ?", "¡MÁS ACCIÓN QUE PAREZCO ESTATUA!",
            "¡TÓCAME LA PANTALLA PA' SENTIR ALGO!", "¡ME ESTOY OXIDANDO AQUÍ SENTADO!", "¡MUCHO SILENCIO ME DA ANSIEDAD!",
            "¡DALE GAS AL MANDO CARNAL!", "¡SÁCATE UN RETO DE LOS BUENOS!", "¿TE ASUSTÓ EL ENEMIGO O POR QUÉ TAN QUIETO?",
            "¡HAZ ALGO PICUDO VIEJO!", "¡ME VOY A ECHAR UNA PESTAÑITA SI NO JUEGAS!", "¡DALE BRILLO AL D-PAD!",
            "¡LA PANTALLA NO SE VA A MOVER SOLA!", "¡MUÉVETE QUE TE HACES PALO!", "¡SACA LAS RETAS NO TE ME ACHIQUES!",
            "¡ABURRIMIENTO NIVEL EXTREMO!", "¡DAME EMOCIÓN QUE SOY DE BARRIO!", "¡AQUÍ HACE FALTA PUNCH Y DIVERSIÓN!"
        )

        @Volatile
        private var sharedInstance: TamagotchiEngine? = null

        fun getSharedInstance(context: Context): TamagotchiEngine {
            return sharedInstance ?: synchronized(this) {
                sharedInstance ?: TamagotchiEngine(context.applicationContext).also {
                    sharedInstance = it
                }
            }
        }
    }

    fun reloadState() {
        loadState()
        applyOfflineElapsedTime()
    }

    fun isAchievementAlertActive(): Boolean = (activeAchievement != null)

    fun isMaintenanceAlertActive(): Boolean = needsAttention || criticalAlertIconIndex != -1

    fun triggerAchievementAlert(title: String, points: Int, isHardcore: Boolean = false) {
        onAchievementUnlocked(title, points, isHardcore)
    }


    private val prefs: SharedPreferences =
        context.getSharedPreferences("sf_emu_tamagotchi_prefs", Context.MODE_PRIVATE)

    // Estado biológico clásico
    var speciesId: Int = 15 // Mimitchi (Conejito de orejitas largas)
        private set
    var hunger: Int = 4
        private set
    var happiness: Int = 4
        private set
    var discipline: Int = 2
        private set
    var poopCount: Int = 0
        private set
    var isSick: Boolean = false
        private set
    var healthHearts: Int = 4
        private set
    var energyPercent: Int = 100
        private set
    var sleepProgressMs: Long = 300_000L
        private set
    private var energyDecayTimerMs: Long = 0L
    private var hungerDecayTimerMs: Long = 0L
    private var moodDecayTimerMs: Long = 0L
    private var hygieneDecayTimerMs: Long = 0L
    private var lowEnergyNeglectTimerMs: Long = 0L
    private var starvationTimerMs: Long = 0L
    private var dirtNeglectTimerMs: Long = 0L
    val FULL_SLEEP_DURATION_MS = 300_000L // 5 minutos exactos para recarga completa de sueño
    var isSleeping: Boolean = true
    var isPetHidden: Boolean = true
    var lightsOn: Boolean = true
        private set
    var needsAttention: Boolean = false
        private set
    var careMistakes: Int = 0
        private set
    var ageDays: Int = 3
        private set
    var weightGrams: Int = 30
        private set
    var gotchiPoints: Int = 150
        private set
    var level: Int = 1
        private set
    var xp: Int = 0
        private set

    fun xpToNextLevel(): Int = 100 + (level - 1) * 40

    fun stageLabel(): String = when {
        level >= 15 -> "Leyenda"
        level >= 10 -> "Campeón"
        level >= 6 -> "Juvenil"
        level >= 3 -> "Infante"
        else -> "Cría"
    }

    /**
     * Otorga Bits (moneda interna) y XP por acciones de cuidado, minijuegos o logros.
     */
    fun rewardBits(amount: Int, xpGain: Int = 0) {
        if (amount > 0) gotchiPoints += amount
        if (xpGain > 0) {
            xp += xpGain
            while (xp >= xpToNextLevel()) {
                xp -= xpToNextLevel()
                level++
                happiness = min(4, happiness + 1)
                triggerHappyJump()
            }
        }
        saveState()
        onRequestInvalidate?.invoke()
    }

    fun feedMeal() {
        if (isSleeping) {
            lightsOn = true
            isSleeping = false
        }
        hunger = min(4, hunger + 1)
        hungerDecayTimerMs = 0L
        happiness = min(4, happiness + 1)
        energyPercent = min(100, energyPercent + 8)
        weightGrams += 1
        careActionsCompleted++
        needsAttention = criticalAlertIconIndex != -1
        screenMode = TamaScreenMode.EATING_ANIM
        animTimerMs = 1_800L
        rewardBits(amount = 8, xpGain = 15)
    }

    fun cleanRoom() {
        poopCount = 0
        hygieneDecayTimerMs = 0L
        dirtNeglectTimerMs = 0L
        happiness = min(4, happiness + 1)
        careActionsCompleted++
        needsAttention = criticalAlertIconIndex != -1
        screenMode = TamaScreenMode.BATH_ANIM
        animTimerMs = 1_800L
        rewardBits(amount = 8, xpGain = 12)
    }

    fun toggleSleepRest() {
        lightsOn = !lightsOn
        isSleeping = !lightsOn
        if (isSleeping) {
            careActionsCompleted++
        } else if (energyPercent >= 80) {
            happiness = min(4, happiness + 1)
        }
        needsAttention = criticalAlertIconIndex != -1
        saveState()
        onRequestInvalidate?.invoke()
    }

    fun healPet() {
        healthHearts = min(4, healthHearts + 2)
        if (healthHearts >= 3) isSick = false
        starvationTimerMs = 0L
        dirtNeglectTimerMs = 0L
        lowEnergyNeglectTimerMs = 0L
        happiness = min(4, happiness + 1)
        careActionsCompleted++
        needsAttention = criticalAlertIconIndex != -1
        screenMode = TamaScreenMode.MEDICINE_ANIM
        animTimerMs = 2_200L
        rewardBits(amount = 6, xpGain = 15)
    }

    fun selectSpecies(newSpeciesId: Int) {
        val clamped = newSpeciesId.coerceIn(0, TamaSpriteCatalog.ALL_SPECIES.lastIndex)
        speciesId = clamped
        unlockedMask = unlockedMask or (1 shl clamped)
        weightGrams = max(weightGrams, currentSpecies.baseWeight)
        screenMode = TamaScreenMode.HOME_ROOM
        triggerHappyJump()
        saveState()
        onRequestInvalidate?.invoke()
    }
    var totalAchievementsUnlocked: Int = 0
        private set
    var activePlayMinutes: Int = 0
        private set
    var careActionsCompleted: Int = 0
        private set

    fun wakeUp() {
        if (isSleeping || !lightsOn) {
            isSleeping = false
            lightsOn = true
            saveState()
        }
    }

    /**
     * Devuelve cuál de las 4 necesidades básicas está crítica para mostrar su icono Pixel-Art
     * directamente sobre la cabeza del personaje:
     * - 2 (CURAR) si está enfermo (`isSick`)
     * - 3 (BAÑO) si hay suciedad (`poopCount > 0`)
     * - 0 (COMER/BEBER) si tiene hambre crítica (`hunger <= 1`)
     * - 1 (DORMIR) si tiene sueño/cansancio crítico (`happiness <= 1` y no está durmiendo)
     * - -1 si todo está en buen estado
     */
    val criticalAlertIconIndex: Int
        get() = when {
            isSick -> 2
            poopCount > 0 -> 3
            hunger <= 1 -> 0
            happiness <= 1 && !isSleeping -> 1
            else -> -1
        }

    val criticalAlertSprite: IntArray?
        get() = when (criticalAlertIconIndex) {
            0 -> TamaSpriteCatalog.ICON_FEED_16
            1 -> TamaSpriteCatalog.ICON_SLEEP_16
            2 -> TamaSpriteCatalog.ICON_HEAL_16
            3 -> TamaSpriteCatalog.ICON_BATH_16
            else -> null
        }

    /**
     * Convierte todas las estadísticas del personaje y del jugador en un SCORE GENERAL (Gamer-Score):
     * - Logros vistos desbloqueados: 500 pts c/u
     * - Tiempo de juego activo junto a la mascota: 15 pts por minuto
     * - Acciones de cuidado (comer, beber, curar, baño, dormir): 50 pts c/u
     * - Estado de salud y felicidad actual (Hambre + Felicidad + Limpieza + Salud): hasta 1000 pts
     * - Peso saludable cercano al ideal de la especie: +300 pts
     * - Gotchi Points acumulados: x2 pts
     */
    fun calculateGamerScore(): Int {
        val achievementPts = totalAchievementsUnlocked * 500
        val playtimePts = activePlayMinutes * 15
        val carePts = careActionsCompleted * 50
        val healthBonus = (hunger * 100) + (happiness * 100) +
            (if (!isSick) 200 else 0) + (if (poopCount == 0) 100 else 0)
        val weightDiff = abs(weightGrams - currentSpecies.baseWeight)
        val weightBonus = max(0, 300 - weightDiff * 15)
        val ageBonus = ageDays * 40
        val gotchiBonus = gotchiPoints * 2
        return achievementPts + playtimePts + carePts + healthBonus + weightBonus + ageBonus + gotchiBonus
    }

    val gamerRankTitle: String
        get() {
            val score = calculateGamerScore()
            return when {
                score >= 15_000 -> "S+ LEGEND"
                score >= 8_000 -> "S MASTER"
                score >= 4_000 -> "A PRO"
                score >= 1_800 -> "B GAMER"
                else -> "C ROOKIE"
            }
        }

    var unlockedMask: Int = (1 shl 11) or (1 shl 0)
        private set

    // Navegación por los 10 iconos de la pantalla LCD
    var selectedIconIndex: Int = -1
        private set
    var screenMode: TamaScreenMode = TamaScreenMode.HOME_ROOM
        private set
    var subMenuIndex: Int = 0
        private set
    var dexPreviewSpeciesId: Int = 11
        private set

    // Minijuego "Catch the Star"
    var minigamePlayerX: Int = 1
        private set
    var minigameStarX: Int = 0
        private set
    var minigameStarY: Int = 0
        private set
    var minigameScore: Int = 0
        private set

    // ------------------------------------------------------------------------
    // PRIORIDAD #1: COLA Y ANIMACIÓN DEL COFRE DE LOGROS RETROACHIEVEMENTS
    // ------------------------------------------------------------------------
    private val achievementQueue = ArrayDeque<AchievementPopupItem>(8)
    var activeAchievement: AchievementPopupItem? = null
        private set
    var achievementAnimElapsedMs: Long = 0L
        private set
    val achievementTotalDurationMs: Long = 10_000L

    // ------------------------------------------------------------------------
    // SISTEMA DE HABLA INTELIGENTE (MAZOS BARAJADOS DE 30 FRASES + COOLDOWNS ORGÁNICOS)
    // ------------------------------------------------------------------------
    private var lastObservedReaction: LiveReactionState = LiveReactionState.NORMAL_IDLE
    private var lastSpokenPhrase: String? = null
    private val phraseBags = HashMap<String, MutableList<String>>()
    private val sessionSpokenPhrases = HashSet<String>()

    fun resetSessionSpokenHistory() {
        sessionSpokenPhrases.clear()
        phraseBags.clear()
    }
    private val reactionSpeechCooldownUntilMs = HashMap<LiveReactionState, Long>()
    private var nextPetSpeechAllowedMs: Long = 0L
    private var nextGlobalAmbientSpeechAllowedMs: Long = 0L
    var nextGlobalSpeechAllowedMs: Long = 0L
        private set

    var currentSpeechText: String? = null
        private set
    var speechAnimElapsedMs: Long = 0L
        private set
    var speechDurationMs: Long = 10_000L
        private set
    var isPreSpeechAlertActive: Boolean = false
        private set
    private var preSpeechAlertRemainingMs: Long = 0L
    private var pendingSpontaneousSpeech: String? = null
    private var periodicNeedSpeechTimerMs: Long = 0L
    private var nextAmbientIntervalTargetMs: Long = 65_000L
    private var continuousReactionSpeechTimerMs: Long = 0L

    fun updateSpeechDuration(durationMs: Long) {
        speechDurationMs = durationMs
        nextGlobalSpeechAllowedMs = System.currentTimeMillis() + durationMs + 60_000L
    }

    fun clearCurrentSpeech() {
        currentSpeechText = null
        speechAnimElapsedMs = 0L
        nextGlobalSpeechAllowedMs = System.currentTimeMillis() + 60_000L
        onRequestInvalidate?.invoke()
    }

    fun prepareSpontaneousSpeech(text: String) {
        // Pocket Buddy v3: 100% silencioso durante el juego (solo reacciones visuales y banner de logros).
        isPreSpeechAlertActive = false
        pendingSpontaneousSpeech = null
    }

    var onRequestInvalidate: (() -> Unit)? = null

    fun isSpeechActive(): Boolean = false

    /**
     * Extrae una frase de una baraja mezclada (shuffled bag) de 30 frases por categoría,
     * garantizando que recorra las 30 opciones distintas antes de repetir cualquiera.
     */
    private fun drawFromPhraseBag(bagKey: String, sourceList: List<String>): String? {
        if (sourceList.isEmpty()) return null
        val available = sourceList.filter { !sessionSpokenPhrases.contains(it) }
        if (available.isEmpty()) {
            return null // No repetir frases ya dichas en la misma sesión
        }
        val chosen = available.random()
        sessionSpokenPhrases.add(chosen)
        lastSpokenPhrase = chosen
        return chosen
    }

    fun triggerSpeech(text: String) {
        // Pocket Buddy v3: sin globos de texto espontáneos.
        currentSpeechText = null
        speechAnimElapsedMs = 0L
        isPreSpeechAlertActive = false
        pendingSpontaneousSpeech = null
    }

    fun triggerReactionSpeech(reaction: LiveReactionState, forceImmediate: Boolean = false) {
        // Solo animaciones pixel-art contextuales, cero frases repetitivas.
        lastObservedReaction = reaction
        continuousReactionSpeechTimerMs = 0L
    }

    fun triggerNeedSpeechFromList(needKey: String, phrases: List<String>, forceImmediate: Boolean = false) {
        // Las necesidades se comunican visualmente con iconos y barras en el hub Pocket Buddy.
    }

    // ------------------------------------------------------------------------
    // ESTADO REACTIVO DE LAS 9 INTERACCIONES DEL PLAN "TAMAGOTCHI VIVO"
    // ------------------------------------------------------------------------

    // [Interacción 1] Ring-buffer Zero-Allocation para detectar Button Mash sobre UN MISMO botón
    private val buttonMashRingMs = LongArray(8)
    private var buttonMashHead = 0
    private var lastMashButtonId: Int = -999
    private var nextButtonMashPanicAllowedMs: Long = 0L
    private var buttonMashPanicRemainingMs: Long = 0L
    var isIntenseMashCoverHead: Boolean = false
        private set

    // [Interacción 2] Carrera por mantener D-Pad / Stick analógico (> 10s continuos)
    var heldDirectionX: Int = 0 // -1 = Izquierda, 0 = Neutro, 1 = Derecha
        private set
    var directionHoldDurationMs: Long = 0L
        private set

    // [Interacción 3] Siesta ligera por inactividad (AFK > 30s) + Despertar instantáneo ('!')
    var idleAfkElapsedMs: Long = 0L
        private set
    private var wakeShockRemainingMs: Long = 0L

    // [Interacción 4] Mareo por agitar el celular (Acelerómetro > 13 m/s²)
    private var dizzyRemainingMs: Long = 0L

    // [Interacción 5] Lentes de sol o Sombrilla de playa (50/50) por brillo > 85% / Sol GBA >= 9
    var sunglassesEquipped: Boolean = false
        private set
    var useBeachUmbrellaVariant: Boolean = false
        private set

    // [Variante Nocturna / Oscuridad] Linterna/Vela cuando Brillo <= 12% o Sol GBA == 0
    var darkRoomLantern: Boolean = false
        private set
    private var isSolarGameActive: Boolean = false
    private var currentSolarLevel: Int = 5

    // [Interacción 6] Auriculares conectados (Jack / USB-C / Bluetooth)
    var headphonesConnected: Boolean = false
        private set

    // [Interacción 7] Temblor de frío por batería baja (< 15% y descargando) + Super Aura al 100%
    var lowBatteryCold: Boolean = false
        private set
    var batteryFullSuperAura: Boolean = false
        private set

    // [Interacción 8] Relámpago de energía al conectar el cargador
    private var isDeviceCharging: Boolean = false
    private var chargingSurgeRemainingMs: Long = 0L

    // [Interacción 9] Taparse las orejas por volumen multimedia al 100%
    var volumeMaxedLoud: Boolean = false
        private set

    // [Nuevas Animaciones Emocionales Reactivas y Sombreros Superpuestos]
    var gameOverCryRemainingMs: Long = 0L
        private set
    var victoryDanceRemainingMs: Long = 0L
        private set
    var cartridgeSnackRemainingMs: Long = 0L
        private set
    var equippedHatGear: TamaHatGear = TamaHatGear.NONE
        private set

    // [Nuevas Reacciones Conectadas al Emulador y Tacto]
    var saveStateSnapRemainingMs: Long = 0L
        private set
    var loadStateTeleportRemainingMs: Long = 0L
        private set
    var gameResetComfortRemainingMs: Long = 0L
        private set
    var rewindRemainingMs: Long = 0L
        private set
    var touchLoveRemainingMs: Long = 0L
        private set
    var isTouchSwipeHearts: Boolean = false
        private set
    var isFastForwardActive: Boolean = false
        private set
    var isEmulatorPaused: Boolean = false
        private set
    var pauseUseBinocularsVariant: Boolean = false
        private set
    var isLinkCableActive: Boolean = false
        private set

    // [Conciencia Circadiana del Reloj Real]
    var isLateNightSession: Boolean = false
        private set
    var isMorningSession: Boolean = false
        private set

    // [Motor Anti-Bucle: Parpadeo Asíncrono, Micro-Fidgets y Tropiezo en Carrera]
    var currentFidget: IdleFidgetType = IdleFidgetType.NONE
        private set
    private var fidgetRemainingMs: Long = 0L
    private var nextBlinkCountdownMs: Long = 3_400L
    private var nextFidgetCountdownMs: Long = 9_200L
    var sprintStumbleRemainingMs: Long = 0L
        private set

    // Temporizador para animaciones de menús internos (comer, baño, cofre manual)
    var animTimerMs: Long = 0L
        private set
    var chestOpenState: Boolean = false
        private set
    var chestRewardText: String = "+20G"
        private set

    private var lastTickTimestampMs: Long = System.currentTimeMillis()
    private var internalClockAccumulatorMs: Long = 0L

    init {
        loadState()
        applyOfflineElapsedTime()
        refreshCircadianWindow()
    }

    private fun refreshCircadianWindow() {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        isLateNightSession = hour in 0..5
        isMorningSession = hour in 6..10
    }

    val currentSpecies: TamaSpecies
        get() = TamaSpriteCatalog.ALL_SPECIES[speciesId.coerceIn(0, TamaSpriteCatalog.ALL_SPECIES.lastIndex)]

    /**
     * Evalúa en tiempo real cuál de las reacciones en vivo tiene la prioridad más alta.
     * Garantiza que NADA interrumpa el trofeo saliendo del cofre cuando se desbloquea un logro.
     */
    val currentLiveReaction: LiveReactionState
        get() = when {
            activeAchievement != null -> LiveReactionState.ACHIEVEMENT_CHEST_TADA
            victoryDanceRemainingMs > 0L -> LiveReactionState.VICTORY_DANCE
            gameOverCryRemainingMs > 0L -> LiveReactionState.GAME_OVER_CRY
            saveStateSnapRemainingMs > 0L -> LiveReactionState.SAVE_STATE_SNAPSHOT
            loadStateTeleportRemainingMs > 0L -> LiveReactionState.LOAD_STATE_TELEPORT
            gameResetComfortRemainingMs > 0L -> LiveReactionState.GAME_RESET_COMFORT
            cartridgeSnackRemainingMs > 0L -> LiveReactionState.CARTRIDGE_SNACK
            rewindRemainingMs > 0L -> LiveReactionState.REWIND_MOONWALK
            dizzyRemainingMs > 0L -> LiveReactionState.DIZZY_SHAKE
            chargingSurgeRemainingMs > 0L -> LiveReactionState.CHARGING_SURGE
            touchLoveRemainingMs > 0L -> LiveReactionState.TOUCH_PETTING_LOVE
            buttonMashPanicRemainingMs > 0L -> LiveReactionState.BUTTON_MASH_PANIC
            wakeShockRemainingMs > 0L -> LiveReactionState.WAKE_SHOCK
            isFastForwardActive -> LiveReactionState.FAST_FORWARD_TURBO
            heldDirectionX != 0 && directionHoldDurationMs >= 1_500L -> LiveReactionState.SPRINTING
            volumeMaxedLoud -> LiveReactionState.EAR_COVER_LOUD
            lowBatteryCold -> LiveReactionState.SHIVER_LOW_BAT
            isLinkCableActive -> LiveReactionState.LINK_CABLE_WAVE
            isEmulatorPaused -> LiveReactionState.GAME_PAUSED_POPCORN
            idleAfkElapsedMs >= 25_000L -> LiveReactionState.LIGHT_NAP_AFK
            else -> LiveReactionState.NORMAL_IDLE
        }

    /**
     * Indica a `TouchOverlayView` cada cuántos milisegundos conviene refrescar el Canvas:
     * - 60..75 ms (14..16 FPS) cuando está saliendo un trofeo del cofre, corriendo, turbo, etc.
     * - 400 ms cuando baila con audífonos o está en reposo normal.
     */
    val recommendedFrameDelayMs: Long
        get() = when {
            isSpeechActive() || activeAchievement != null -> 33L
            currentLiveReaction in listOf(
                LiveReactionState.ACHIEVEMENT_CHEST_TADA,
                LiveReactionState.VICTORY_DANCE,
                LiveReactionState.GAME_OVER_CRY,
                LiveReactionState.CARTRIDGE_SNACK,
                LiveReactionState.WAKE_SHOCK,
                LiveReactionState.DIZZY_SHAKE,
                LiveReactionState.CHARGING_SURGE,
                LiveReactionState.SAVE_STATE_SNAPSHOT,
                LiveReactionState.LOAD_STATE_TELEPORT,
                LiveReactionState.GAME_RESET_COMFORT,
                LiveReactionState.REWIND_MOONWALK,
                LiveReactionState.TOUCH_PETTING_LOVE,
                LiveReactionState.BUTTON_MASH_PANIC,
                LiveReactionState.FAST_FORWARD_TURBO,
                LiveReactionState.SPRINTING
            ) -> 75L
            currentLiveReaction in listOf(
                LiveReactionState.SHIVER_LOW_BAT,
                LiveReactionState.LINK_CABLE_WAVE,
                LiveReactionState.GAME_PAUSED_POPCORN
            ) -> 160L
            currentLiveReaction == LiveReactionState.HEADBOB_MUSIC -> 360L
            else -> if (currentFidget != IdleFidgetType.NONE) 160L else 420L
        }

    /**
     * Loop principal llamado en cada `draw()` con `System.currentTimeMillis()`.
     */
    fun update(nowMs: Long = System.currentTimeMillis()) {
        val dt = (nowMs - lastTickTimestampMs).coerceIn(0L, 5_000L)
        lastTickTimestampMs = nowMs

        // 0. Actualizar habla con ritmo natural e impredecible según reacción activa o necesidades
        val currentRx = currentLiveReaction
        if (currentRx != lastObservedReaction) {
            lastObservedReaction = currentRx
            continuousReactionSpeechTimerMs = 0L
            if (currentRx != LiveReactionState.NORMAL_IDLE && currentRx != LiveReactionState.ACHIEVEMENT_CHEST_TADA) {
                // No hablar forzosamente con cada animación: 15% de probabilidad (o 60% en derrota)
                val speakChance = if (currentRx == LiveReactionState.GAME_OVER_CRY) 60 else 15
                if (Random.nextInt(100) < speakChance) {
                    triggerReactionSpeech(currentRx, forceImmediate = false)
                }
            }
        }

        if (isPreSpeechAlertActive) {
            preSpeechAlertRemainingMs -= dt
            if (preSpeechAlertRemainingMs <= 0L) {
                isPreSpeechAlertActive = false
                val text = pendingSpontaneousSpeech
                pendingSpontaneousSpeech = null
                if (text != null) {
                    triggerSpeech(text)
                }
            }
        }

        // Actualización de energía y recarga progresiva de sueño (5 minutos)
        val isHibernating = (isSleeping && isPetHidden)
        if (isSleeping) {
            energyDecayTimerMs = 0L
            lowEnergyNeglectTimerMs = 0L
            sleepProgressMs = (sleepProgressMs + dt).coerceAtMost(FULL_SLEEP_DURATION_MS)
            energyPercent = ((sleepProgressMs.toFloat() / FULL_SLEEP_DURATION_MS.toFloat()) * 100f).toInt().coerceIn(0, 100)
            if (sleepProgressMs >= FULL_SLEEP_DURATION_MS && energyPercent < 100) {
                energyPercent = 100
                happiness = kotlin.math.min(4, happiness + 2)
            }
        } else if (!isHibernating) {
            // Desgaste real por tiempo (dt) solo mientras está despierto y activo (sin penalización offline)
            energyDecayTimerMs += dt
            if (energyDecayTimerMs >= 60_000L) { // -1% cada 60 s (~1.5 h de 100% a 10%)
                val steps = (energyDecayTimerMs / 60_000L).toInt()
                energyDecayTimerMs %= 60_000L
                energyPercent = max(0, energyPercent - steps)
                saveState()
            }

            hungerDecayTimerMs += dt
            if (hungerDecayTimerMs >= 12 * 60_000L) { // -1 cada 12 min
                hungerDecayTimerMs %= 12 * 60_000L
                if (hunger > 0) {
                    hunger = max(0, hunger - 1)
                    saveState()
                }
            }

            moodDecayTimerMs += dt
            if (moodDecayTimerMs >= 12 * 60_000L) { // -1 cada 12 min
                moodDecayTimerMs %= 12 * 60_000L
                if (happiness > 0) {
                    happiness = max(0, happiness - 1)
                    saveState()
                }
            }

            hygieneDecayTimerMs += dt
            if (hygieneDecayTimerMs >= 15 * 60_000L) { // +1 suciedad (-25%) cada 15 min
                hygieneDecayTimerMs %= 15 * 60_000L
                if (poopCount < 4) {
                    poopCount = min(4, poopCount + 1)
                    saveState()
                }
            }
        }

        // Salud solo baja por descuido sostenido (la mascota nunca muere)
        if (isHibernating) {
            starvationTimerMs = 0L
            dirtNeglectTimerMs = 0L
            lowEnergyNeglectTimerMs = 0L
        } else {
            if (hunger == 0) {
                starvationTimerMs += dt
                if (starvationTimerMs >= 15 * 60_000L) {
                    starvationTimerMs = 0L
                    healthHearts = max(1, healthHearts - 1)
                    if (healthHearts <= 1) isSick = true
                    saveState()
                }
            } else {
                starvationTimerMs = 0L
            }

            if (poopCount >= 2) {
                dirtNeglectTimerMs += dt
                if (dirtNeglectTimerMs >= 15 * 60_000L) {
                    dirtNeglectTimerMs = 0L
                    healthHearts = max(1, healthHearts - 1)
                    if (healthHearts <= 1) isSick = true
                    saveState()
                }
            } else {
                dirtNeglectTimerMs = 0L
            }

            if (!isSleeping && energyPercent <= 10) {
                lowEnergyNeglectTimerMs += dt
                if (lowEnergyNeglectTimerMs >= 15 * 60_000L) {
                    lowEnergyNeglectTimerMs = 0L
                    healthHearts = max(1, healthHearts - 1)
                    if (healthHearts <= 1) isSick = true
                    saveState()
                }
            } else {
                lowEnergyNeglectTimerMs = 0L
            }
        }
        needsAttention = criticalAlertIconIndex != -1

        if (currentSpeechText != null) {
            currentSpeechText = null
            speechAnimElapsedMs = 0L
        }

        // 1. Actualizar animación prioritaria de Logro RetroAchievements en el cofre
        if (activeAchievement != null) {
            achievementAnimElapsedMs += dt
            if (achievementAnimElapsedMs >= achievementTotalDurationMs) {
                activeAchievement = achievementQueue.removeFirstOrNull()
                achievementAnimElapsedMs = 0L
            }
        } else if (achievementQueue.isNotEmpty()) {
            activeAchievement = achievementQueue.removeFirst()
            achievementAnimElapsedMs = 0L
            // Si estaba en algún submenú secundario, vuelve al cuarto para exhibir el trofeo
            if (screenMode != TamaScreenMode.MINIGAME) {
                screenMode = TamaScreenMode.HOME_ROOM
            }
        }

        // 2. Actualizar contadores de las interacciones reactivas y eventos del emulador
        if (wakeShockRemainingMs > 0L) {
            wakeShockRemainingMs = max(0L, wakeShockRemainingMs - dt)
        }
        if (dizzyRemainingMs > 0L) {
            dizzyRemainingMs = max(0L, dizzyRemainingMs - dt)
        }
        if (chargingSurgeRemainingMs > 0L) {
            chargingSurgeRemainingMs = max(0L, chargingSurgeRemainingMs - dt)
        }
        if (gameOverCryRemainingMs > 0L) {
            gameOverCryRemainingMs = max(0L, gameOverCryRemainingMs - dt)
        }
        if (victoryDanceRemainingMs > 0L) {
            victoryDanceRemainingMs = max(0L, victoryDanceRemainingMs - dt)
        }
        if (cartridgeSnackRemainingMs > 0L) {
            cartridgeSnackRemainingMs = max(0L, cartridgeSnackRemainingMs - dt)
        }
        if (saveStateSnapRemainingMs > 0L) {
            saveStateSnapRemainingMs = max(0L, saveStateSnapRemainingMs - dt)
        }
        if (loadStateTeleportRemainingMs > 0L) {
            loadStateTeleportRemainingMs = max(0L, loadStateTeleportRemainingMs - dt)
        }
        if (gameResetComfortRemainingMs > 0L) {
            gameResetComfortRemainingMs = max(0L, gameResetComfortRemainingMs - dt)
        }
        if (rewindRemainingMs > 0L) {
            rewindRemainingMs = max(0L, rewindRemainingMs - dt)
        }
        if (touchLoveRemainingMs > 0L) {
            touchLoveRemainingMs = max(0L, touchLoveRemainingMs - dt)
        }
        if (sprintStumbleRemainingMs > 0L) {
            sprintStumbleRemainingMs = max(0L, sprintStumbleRemainingMs - dt)
        }
        if (buttonMashPanicRemainingMs > 0L) {
            buttonMashPanicRemainingMs = max(0L, buttonMashPanicRemainingMs - dt)
            if (buttonMashPanicRemainingMs == 0L) {
                isIntenseMashCoverHead = false
            }
        }

        // Si el jugador mantiene presionada la cruceta / stick en una dirección horizontal
        if (heldDirectionX != 0) {
            val prevHold = directionHoldDurationMs
            directionHoldDurationMs += dt
            idleAfkElapsedMs = 0L
            // Cada ~4.5s de carrera continua, 25% de probabilidad de un micro-tropiezo cómico (420 ms)
            if (directionHoldDurationMs >= 4_500L && (prevHold / 4_500L) < (directionHoldDurationMs / 4_500L)) {
                if (Random.nextInt(100) < 28) {
                    sprintStumbleRemainingMs = 420L
                }
            }
        } else {
            directionHoldDurationMs = 0L
            sprintStumbleRemainingMs = 0L
            if (!isSleeping && screenMode == TamaScreenMode.HOME_ROOM && activeAchievement == null && !isEmulatorPaused) {
                idleAfkElapsedMs += dt
            }
        }

        // 2B. Motor Anti-Bucle (Parpadeo Asíncrono + Fidgets Espontáneos en reposo)
        if (currentLiveReaction == LiveReactionState.NORMAL_IDLE && !isSleeping) {
            if (fidgetRemainingMs > 0L) {
                fidgetRemainingMs = max(0L, fidgetRemainingMs - dt)
                if (fidgetRemainingMs == 0L) {
                    currentFidget = IdleFidgetType.NONE
                }
            } else {
                nextBlinkCountdownMs -= dt
                nextFidgetCountdownMs -= dt
                if (nextFidgetCountdownMs <= 0L) {
                    nextFidgetCountdownMs = Random.nextLong(8_500L, 16_500L)
                    val roll = Random.nextInt(100)
                    when {
                        isMorningSession && roll < 22 -> {
                            currentFidget = IdleFidgetType.MORNING_COFFEE
                            fidgetRemainingMs = 2_400L
                        }
                        roll in 22..34 -> {
                            currentFidget = IdleFidgetType.CARTRIDGE_SNACK
                            fidgetRemainingMs = 2_400L
                        }
                        roll < 42 -> {
                            currentFidget = IdleFidgetType.YAWN_STRETCH
                            fidgetRemainingMs = 1_500L
                        }
                        roll < 65 -> {
                            currentFidget = IdleFidgetType.FOURTH_WALL
                            fidgetRemainingMs = 1_900L
                        }
                        roll < 86 -> {
                            currentFidget = IdleFidgetType.CURIOUS_BUTTERFLY
                            fidgetRemainingMs = 2_300L
                        }
                        else -> {
                            currentFidget = IdleFidgetType.TRIP_STUMBLE
                            fidgetRemainingMs = 950L
                        }
                    }
                } else if (nextBlinkCountdownMs <= 0L) {
                    nextBlinkCountdownMs = Random.nextLong(2_800L, 6_200L)
                    currentFidget = IdleFidgetType.BLINK
                    fidgetRemainingMs = 220L
                }
            }
        } else {
            currentFidget = IdleFidgetType.NONE
            fidgetRemainingMs = 0L
        }

        // 2C. Actualizar indicador de atención sin auto-rellenar estadísticas (interacción real en Pocket Buddy)
        needsAttention = criticalAlertIconIndex != -1

        // 3. Actualizar animaciones de menús propios del Tamagotchi
        if (animTimerMs > 0L) {
            animTimerMs = max(0L, animTimerMs - dt)
            if (animTimerMs == 0L) {
                if (screenMode == TamaScreenMode.EATING_ANIM ||
                    screenMode == TamaScreenMode.BATH_ANIM ||
                    screenMode == TamaScreenMode.CONNECT_CHEST ||
                    screenMode == TamaScreenMode.DISCIPLINE_ANIM ||
                    screenMode == TamaScreenMode.MEDICINE_ANIM ||
                    screenMode == TamaScreenMode.PRAISE_ANIM
                ) {
                    chestOpenState = false
                    screenMode = TamaScreenMode.HOME_ROOM
                }
            }
        }

        // 4. Paso del minijuego "Catch the Star"
        if (screenMode == TamaScreenMode.MINIGAME) {
            internalClockAccumulatorMs += dt
            if (internalClockAccumulatorMs >= 450L) {
                internalClockAccumulatorMs = 0L
                stepMinigame()
            }
            return
        }

        // 5. Reloj biológico cada 60 segundos
        internalClockAccumulatorMs += dt
        if (internalClockAccumulatorMs >= 60_000L) {
            internalClockAccumulatorMs -= 60_000L
            refreshCircadianWindow()
            runBiologicalMinuteTick()
        }
    }

    // ------------------------------------------------------------------------
    // HOOK #1 (PRIORIDAD MÁXIMA): DESBLOQUEO DE LOGRO RETROACHIEVEMENTS
    // ------------------------------------------------------------------------

    /**
     * Llama a este método desde tu cliente `rcheevos` / `dorequest.php` cuando el jugador
     * desbloquee cualquier logro en SF-EMU.
     *
     * Efecto en el Tamagotchi:
     * - El cofre a la izquierda tiembla (0..700 ms).
     * - Se abre de golpe y emerge una Copa/Trofeo 16x16 subiendo con destellos (700..2200 ms).
     * - El trofeo brilla en lo alto mientras en la pantalla LCD corre el título y puntos del logro (2200..4600 ms).
     * - La mascota salta feliz, suma Gotchi Points y desbloquea especies si es un logro grande.
     */
    fun onAchievementUnlocked(
        title: String,
        points: Int = 10,
        isHardcore: Boolean = false
    ) {
        wakeUpIfNapping(System.currentTimeMillis())

        val cleanTitle = title.trim().ifEmpty { "RETRO ACHIEVEMENT!" }.uppercase()
        val item = AchievementPopupItem(cleanTitle, points.coerceAtLeast(1), isHardcore)

        if (activeAchievement == null) {
            activeAchievement = item
            achievementAnimElapsedMs = 0L
            if (screenMode != TamaScreenMode.MINIGAME) {
                screenMode = TamaScreenMode.HOME_ROOM
            }
        } else if (achievementQueue.size < 8) {
            achievementQueue.addLast(item)
        }

        // Recompensa real para la mascota
        totalAchievementsUnlocked++
        gotchiPoints += points * (if (isHardcore) 3 else 2)
        happiness = min(4, happiness + 1)
        if (points >= 25 || totalAchievementsUnlocked % 5 == 0) {
            val randomSpecies = Random.nextInt(TamaSpriteCatalog.ALL_SPECIES.size)
            unlockedMask = unlockedMask or (1 shl randomSpecies)
        }
        saveState()
    }

    // ------------------------------------------------------------------------
    // HOOKS DE LAS INTERACCIONES REACTIVAS, EMULADOR, TACTO Y SENSORES
    // ------------------------------------------------------------------------

    /**
     * [Interacción 1 y 3] Llama a este método cada vez que el jugador presione CUALQUIER botón
     * de acción del gamepad virtual (A, B, X, Y, L, R, Start, Select).
     * - Si la mascota estaba en Siesta Ligera (AFK > 10s), pega un salto inmediato con '!'.
     * - Si detecta > 6 pulsaciones en < 800 ms, dispara la animación de PÁNICO con gotas de sudor.
     */
    fun notifyGamepadButtonDown(nowMs: Long = System.currentTimeMillis(), buttonId: Int = -1) {
        wakeUpIfNapping(nowMs, allowShock = true)

        // Ignorar combinaciones de varios botones simultáneos o cambios de botón en combos (ej. A -> B -> X)
        if (buttonId > 0 && Integer.bitCount(buttonId) > 1) {
            buttonMashRingMs.fill(0L)
            lastMashButtonId = -999
            return
        }
        if (buttonId != -1 && buttonId != lastMashButtonId) {
            buttonMashRingMs.fill(0L)
            buttonMashHead = 0
            lastMashButtonId = buttonId
        }

        buttonMashRingMs[buttonMashHead] = nowMs
        // Exigimos 8 pulsaciones rápidas del MISMO botón en <= 700 ms (el elemento más antiguo del ring buffer de 8)
        val oldestIdx = (buttonMashHead + 1) and 7
        val oldestTime = buttonMashRingMs[oldestIdx]
        buttonMashHead = (buttonMashHead + 1) and 7

        if (oldestTime > 0L && (nowMs - oldestTime) <= 700L) {
            if (buttonMashPanicRemainingMs > 0L) {
                isIntenseMashCoverHead = true
                buttonMashPanicRemainingMs = 1_850L
            } else if (nowMs >= nextButtonMashPanicAllowedMs) {
                nextButtonMashPanicAllowedMs = nowMs + Random.nextLong(14_000L, 20_000L)
                buttonMashPanicRemainingMs = 2_100L
                triggerReactionSpeech(LiveReactionState.BUTTON_MASH_PANIC, forceImmediate = true)
            }
        }
    }

    /**
     * [Interacción 2 y 3] Llama a este método cuando cambie el estado del D-Pad o Joystick analógico.
     * @param dirX `-1` si mantiene izquierda, `1` si mantiene derecha, `0` si soltó o está centrado.
     */
    fun notifyDirectionInput(dirX: Int, nowMs: Long = System.currentTimeMillis()) {
        val normalized = dirX.coerceIn(-1, 1)
        if (normalized != 0) {
            wakeUpIfNapping(nowMs, allowShock = true)
        }
        if (normalized != heldDirectionX) {
            heldDirectionX = normalized
            directionHoldDurationMs = 0L
            sprintStumbleRemainingMs = 0L
        }
    }

    /**
     * [Interacción 3] Despierta al instante (0 ms de retraso) con el frame de sobresalto '!'
     * si llevaba más de 25 segundos en siesta ligera.
     */
    fun notifyAnyScreenTouch(nowMs: Long = System.currentTimeMillis()) {
        wakeUpIfNapping(nowMs, allowShock = true)
    }

    private fun wakeUpIfNapping(nowMs: Long, allowShock: Boolean = true) {
        if (allowShock && idleAfkElapsedMs >= 25_000L) {
            wakeShockRemainingMs = 1_300L
            triggerReactionSpeech(LiveReactionState.WAKE_SHOCK, forceImmediate = true)
        } else if (!allowShock) {
            wakeShockRemainingMs = 0L
        }
        idleAfkElapsedMs = 0L
    }

    /**
     * [Interacción 4] Llama cuando el acelerómetro supere el umbral (delta > 13 m/s²).
     */
    fun notifyPhoneShaken(accelDelta: Float = 15f) {
        if (accelDelta > 13.0f) {
            wakeUpIfNapping(System.currentTimeMillis(), allowShock = false)
            dizzyRemainingMs = 2_200L
        }
    }

    /**
     * [Evento Emulador: Guardar Estado / Quick Save]
     * Dispara cámara fotográfica con flash + Polaroid saliendo y pose de victoria.
     */
    fun notifySaveState() {
        wakeUpIfNapping(System.currentTimeMillis(), allowShock = false)
        saveStateSnapRemainingMs = 2_200L
        triggerReactionSpeech(LiveReactionState.SAVE_STATE_SNAPSHOT, forceImmediate = true)
    }

    /**
     * [Evento Emulador: Cargar Estado / Quick Load]
     * Dispara rayo de teletransporte cuántico que desmaterializa y rematerializa a la mascota.
     */
    fun notifyLoadState() {
        wakeUpIfNapping(System.currentTimeMillis(), allowShock = false)
        loadStateTeleportRemainingMs = 2_000L
        triggerReactionSpeech(LiveReactionState.LOAD_STATE_TELEPORT, forceImmediate = true)
    }

    /**
     * [Evento Emulador: Reiniciar Juego / Reset]
     * La mascota ondea una banderita blanca de ánimo y te consuela tras un reinicio.
     */
    fun notifyGameReset() {
        wakeUpIfNapping(System.currentTimeMillis(), allowShock = false)
        gameResetComfortRemainingMs = 2_400L
        triggerReactionSpeech(LiveReactionState.GAME_RESET_COMFORT, forceImmediate = true)
    }

    /**
     * [Parte 1.1 - GAME_OVER_CRY]
     * Activa la animación de derrota / Game Over (sentado sollozando con lágrimas).
     */
    fun notifyGameOverCry(durationMs: Long = 2_800L) {
        wakeUpIfNapping(System.currentTimeMillis(), allowShock = false)
        gameOverCryRemainingMs = durationMs
        triggerReactionSpeech(LiveReactionState.GAME_OVER_CRY, forceImmediate = true)
    }

    /**
     * [Parte 1.2 - VICTORY_DANCE]
     * Activa el baile de victoria con salto, bracitos arriba y confeti de 1 píxel.
     */
    fun notifyVictoryDance(durationMs: Long = 2_800L) {
        wakeUpIfNapping(System.currentTimeMillis(), allowShock = false)
        victoryDanceRemainingMs = durationMs
        happiness = min(4, happiness + 1)
        triggerReactionSpeech(LiveReactionState.VICTORY_DANCE, forceImmediate = true)
    }

    /**
     * [Parte 1.4 - CARTRIDGE_SNACK]
     * El bicho sostiene un mini-cartucho de Game Boy y le da mordisquitos felices.
     */
    fun notifyCartridgeSnack(durationMs: Long = 2_500L) {
        wakeUpIfNapping(System.currentTimeMillis(), allowShock = false)
        cartridgeSnackRemainingMs = durationMs
        hunger = min(4, hunger + 1)
        happiness = min(4, happiness + 1)
        triggerReactionSpeech(LiveReactionState.CARTRIDGE_SNACK, forceImmediate = true)
    }

    /**
     * [Parte 2 - HATS / GEAR]
     * Equipa un sombrero o accesorio específico o rota al siguiente disponible.
     */
    /**
     * Determina el disfraz cosmético activo.
     * Si hay un juego insignia activo (Mario, Zelda, Metroid, Pokémon, Sonic, Kirby),
     * el traje del juego tiene PRIORIDAD MÁXIMA automática sobre cualquier accesorio manual.
     */
    fun getActiveCosplayGear(): TamaHatGear {
        // Bloqueador de trajes eliminado: el accesorio equipado manualmente por el usuario se respeta siempre
        return equippedHatGear
    }

    fun equipHatGear(hat: TamaHatGear) {
        equippedHatGear = hat
        saveState()
    }

    fun cycleHatGear(): TamaHatGear {
        val values = TamaHatGear.values()
        equippedHatGear = values[(equippedHatGear.ordinal + 1) % values.size]
        saveState()
        return equippedHatGear
    }

    /**
     * [Evento Emulador: Rebobinar / Rewind]
     * Cinta VHS girando hacia atrás y la mascota caminando en Moonwalk en reversa.
     */
    fun notifyRewind() {
        wakeUpIfNapping(System.currentTimeMillis(), allowShock = false)
        rewindRemainingMs = 2_000L
        triggerReactionSpeech(LiveReactionState.REWIND_MOONWALK, forceImmediate = true)
    }

    /**
     * [Evento Emulador: Turbo / Fast Forward (2x)]
     * Activa o desactiva la carrera supersónica con líneas aerodinámicas.
     */
    fun notifyFastForward(active: Boolean) {
        val wasActive = isFastForwardActive
        if (active) wakeUpIfNapping(System.currentTimeMillis(), allowShock = false)
        isFastForwardActive = active
        if (active && !wasActive) {
            triggerReactionSpeech(LiveReactionState.FAST_FORWARD_TURBO, forceImmediate = false)
        }
    }

    /**
     * [Evento Emulador: Pausa / Menú NSO abierto]
     * La mascota saca un bote de palomitas o mira con binoculares (50/50 aleatorio).
     */
    fun notifyGamePaused(paused: Boolean) {
        val wasPaused = isEmulatorPaused
        if (paused && !wasPaused) {
            pauseUseBinocularsVariant = Random.nextBoolean()
        }
        isEmulatorPaused = paused
        if (paused && !wasPaused) {
            triggerReactionSpeech(LiveReactionState.GAME_PAUSED_POPCORN, forceImmediate = false)
        }
    }

    /**
     * [Evento Emulador: Multijugador / Link Cable / Netplay]
     * La mascota saca una antena parabólica con ondas de radio y saluda emocionada.
     */
    fun notifyLinkCable(active: Boolean) {
        val wasActive = isLinkCableActive
        if (active) wakeUpIfNapping(System.currentTimeMillis(), allowShock = false)
        isLinkCableActive = active
        if (active && !wasActive) {
            triggerReactionSpeech(LiveReactionState.LINK_CABLE_WAVE, forceImmediate = false)
        }
    }

    /**
     * [Evento Emulador: Sensor Solar GBA (Boktai)]
     * Sincroniza el nivel solar (0..10) con la mascota (0 = linterna nocturna, 9..10 = gafas o sombrilla 50/50).
     */
    fun notifySolarLevel(level: Int, isSolarGame: Boolean = true) {
        isSolarGameActive = isSolarGame
        currentSolarLevel = level.coerceIn(0, 10)
        val highSun = currentSolarLevel >= 9
        if (highSun && !sunglassesEquipped) {
            useBeachUmbrellaVariant = Random.nextBoolean()
        }
        sunglassesEquipped = highSun
        darkRoomLantern = isSolarGameActive && currentSolarLevel == 0
    }

    /**
     * [Interacción Directa: Caricias y Cosquillas en el Mini-VMU o Habitación]
     * @param isSwipe `true` si el jugador frotó/acarició con el dedo (corazones), `false` si dio un toque (cosquillas).
     * Incluye un tiempo de recarga de 6.5 a 10.5 segundos para el habla, permitiendo frotar a la mascota
     * viendo los corazones sin saturar la pantalla con frases en cada movimiento del dedo.
     */
    fun notifyPetTouched(isSwipe: Boolean = false) {
        val now = System.currentTimeMillis()
        wakeUpIfNapping(now, allowShock = false)
        isTouchSwipeHearts = isSwipe || (isTouchSwipeHearts && touchLoveRemainingMs > 0L)
        touchLoveRemainingMs = if (isSwipe) 1_900L else 1_450L
        if (isSwipe && happiness < 4 && Random.nextInt(100) < 35) {
            happiness = min(4, happiness + 1)
        }
        if (now >= nextPetSpeechAllowedMs) {
            triggerReactionSpeech(LiveReactionState.TOUCH_PETTING_LOVE, forceImmediate = false)
        }
    }

    /**
     * [Interacciones 5, 6, 7, 8 y 9] Actualiza el estado ambiental del dispositivo Android.
     * Puedes llamarlo directamente o usar `TamagotchiDeviceMonitor` (incluido al final del archivo).
     */
    fun updateDeviceEnvironment(
        brightnessRatio: Float = if (sunglassesEquipped) 0.9f else 0.5f,
        headphonesPlugged: Boolean = this.headphonesConnected,
        batteryPercent: Int = 80,
        isCharging: Boolean = this.isDeviceCharging,
        isVolumeMaxed: Boolean = this.volumeMaxedLoud
    ) {
        // Interacción 5: Lentes de sol o Sombrilla de playa (50/50 aleatorio al activarse) si el brillo supera el 85%
        val shouldEquipSolar = brightnessRatio >= 0.85f || (isSolarGameActive && currentSolarLevel >= 9)
        if (shouldEquipSolar && !sunglassesEquipped) {
            useBeachUmbrellaVariant = Random.nextBoolean()
        }
        sunglassesEquipped = shouldEquipSolar

        // Variante Oscuridad: Linterna o vela cuando el brillo está al mínimo (<= 12%) o el sensor solar GBA está en 0
        darkRoomLantern = brightnessRatio <= 0.12f || (isSolarGameActive && currentSolarLevel == 0)

        // Interacción 6: Auriculares conectados (Jack 3.5mm, USB-C o Bluetooth) - 100% estético, sin habla
        headphonesConnected = headphonesPlugged

        // Interacción 8: Relámpago de recarga al pasar de no cargando a cargando
        if (isCharging && !this.isDeviceCharging) {
            wakeUpIfNapping(System.currentTimeMillis(), allowShock = false)
            chargingSurgeRemainingMs = 2_200L
            happiness = min(4, happiness + 1)
            triggerReactionSpeech(LiveReactionState.CHARGING_SURGE, forceImmediate = true)
        }
        this.isDeviceCharging = isCharging

        // Interacción 7: Temblor de frío si batería < 15% y no está conectado al cargador
        val wasLowBat = this.lowBatteryCold
        lowBatteryCold = (batteryPercent in 1..14) && !isCharging
        if (lowBatteryCold && !wasLowBat) {
            triggerReactionSpeech(LiveReactionState.SHIVER_LOW_BAT, forceImmediate = false)
        }
        // Variante Batería 100%: Super Aura de plenitud cuando está cargada al máximo
        batteryFullSuperAura = batteryPercent >= 99 && isCharging

        // Interacción 9: Taparse las orejas si el volumen multimedia está al 100%
        val wasLoud = this.volumeMaxedLoud
        volumeMaxedLoud = isVolumeMaxed
        if (volumeMaxedLoud && !wasLoud) {
            triggerReactionSpeech(LiveReactionState.EAR_COVER_LOUD, forceImmediate = false)
        }
    }

    // ------------------------------------------------------------------------
    // LÓGICA BIOLÓGICA Y BOTONES FÍSICOS A, B, C DEL TAMAGOTCHI
    // ------------------------------------------------------------------------

    private fun runBiologicalMinuteTick() {
        // Avanza el reloj de Tiempo de Juego Activo (sólo corre mientras juegas en el emulador)
        activePlayMinutes++
        gotchiPoints += 5
        if (activePlayMinutes % 60 == 0) {
            ageDays++
        }
        if (isSleeping) {
            if (happiness < 4 && activePlayMinutes % 3 == 0) {
                happiness = min(4, happiness + 1)
            }
            needsAttention = criticalAlertIconIndex != -1
            saveState()
            return
        }
        runBiologicalMinuteTickBody()
    }

    private fun runBiologicalMinuteTickBody() {
        if (isSleeping) return

        val rng = Random.nextInt(100)
        if (rng < 9) {
            // Auto-alimentación espontánea o por hambre: muestra animación de comida/bebida en el LCD
            subMenuIndex = if (Random.nextBoolean()) 0 else 1
            hunger = 4
            happiness = min(4, happiness + 1)
            needsAttention = false
            careActionsCompleted++
            if (activeAchievement == null && animTimerMs == 0L) {
                screenMode = TamaScreenMode.EATING_ANIM
                animTimerMs = 4_500L
            }
        } else if (rng in 9..16) {
            // Auto-ducha espontánea (regadera) en el LCD
            poopCount = 0
            happiness = min(4, happiness + 1)
            needsAttention = false
            careActionsCompleted++
            if (activeAchievement == null && animTimerMs == 0L) {
                screenMode = TamaScreenMode.BATH_ANIM
                animTimerMs = 4_500L
            }
        } else if (rng == 17) {
            // Auto-cuidado médico ocasional
            isSick = false
            healthHearts = 4
            needsAttention = false
            if (activeAchievement == null && animTimerMs == 0L) {
                screenMode = TamaScreenMode.MEDICINE_ANIM
                animTimerMs = 4_200L
            }
        }

        saveState()
    }

    fun onButtonAPressed() {
        wakeUpIfNapping(System.currentTimeMillis())
        when (screenMode) {
            TamaScreenMode.HOME_ROOM -> {
                selectedIconIndex = if (selectedIconIndex < 0) 0 else (selectedIconIndex + 1) % 6
            }
            TamaScreenMode.STATUS_MENU -> {
                subMenuIndex = (subMenuIndex + 1) % 3
            }
            TamaScreenMode.FEED_MENU -> {
                subMenuIndex = (subMenuIndex + 1) % 2
            }
            TamaScreenMode.BOOK_DEX -> {
                dexPreviewSpeciesId = (dexPreviewSpeciesId + 1) % TamaSpriteCatalog.ALL_SPECIES.size
            }
            TamaScreenMode.MINIGAME -> {
                minigamePlayerX = max(0, minigamePlayerX - 1)
            }
            else -> {}
        }
    }

    fun executeIconAction(index: Int) {
        wakeUpIfNapping(System.currentTimeMillis())
        selectedIconIndex = index
        onButtonBPressed()
    }

    private fun onHomeRoomActionConfirmed() {
        when (selectedIconIndex) {
            -1 -> triggerHappyJump()
            0 -> {
                // Ícono 0 (Superior 1): COMER / BEBER
                if (isSleeping) {
                    lightsOn = true
                    isSleeping = false
                }
                screenMode = TamaScreenMode.FEED_MENU
                subMenuIndex = 0
            }
            1 -> {
                // Ícono 1 (Superior 2): DORMIR (Recarga progresiva de 5 min)
                lightsOn = !lightsOn
                isSleeping = !lightsOn
                if (isSleeping) {
                    // Inicia el ciclo de sueño
                    careActionsCompleted++
                } else {
                    // Despertó a voluntad: reacción visual silenciosa
                    if (energyPercent >= 80) {
                        triggerHappyJump()
                    }
                }
                needsAttention = criticalAlertIconIndex != -1
                saveState()
            }
            2 -> {
                // Ícono 2 (Superior 3): CURAR (Medicina en reposo en cama)
                healthHearts = kotlin.math.min(4, healthHearts + 2)
                if (healthHearts >= 3) {
                    isSick = false
                }
                happiness = kotlin.math.min(4, happiness + 1)
                careActionsCompleted++
                needsAttention = criticalAlertIconIndex != -1
                screenMode = TamaScreenMode.MEDICINE_ANIM
                animTimerMs = 2_800L
                saveState()
            }
            3 -> {
                // Ícono 3 (Superior 4): BAÑO (Ducha y Limpieza)
                poopCount = 0
                happiness = min(4, happiness + 1)
                careActionsCompleted++
                needsAttention = criticalAlertIconIndex != -1
                screenMode = TamaScreenMode.BATH_ANIM
                animTimerMs = 1_800L
                saveState()
            }
            4 -> {
                // Ícono 4 (Inferior Izquierda): CAMBIAR DE PERSONAJE (Selector libre de los 20 personajes)
                if (isSleeping) {
                    lightsOn = true
                    isSleeping = false
                }
                dexPreviewSpeciesId = speciesId
                screenMode = TamaScreenMode.BOOK_DEX
            }
            5 -> {
                // Ícono 5 (Inferior Derecha): ESTADÍSTICAS Y GAMER-SCORE GENERAL
                if (isSleeping) {
                    lightsOn = true
                    isSleeping = false
                }
                screenMode = TamaScreenMode.STATUS_MENU
                subMenuIndex = 0
            }
        }
    }

    fun onButtonBPressed() {
        wakeUpIfNapping(System.currentTimeMillis())
        if (screenMode == TamaScreenMode.HOME_ROOM) {
            onHomeRoomActionConfirmed()
            return
        }
        wakeUpIfNapping(System.currentTimeMillis())
        when (screenMode) {
            TamaScreenMode.HOME_ROOM -> {
                when (selectedIconIndex) {
                    -1 -> triggerHappyJump()
                    0 -> {
                        // Ícono 0: Medidor / Báscula (Menú de Estado / Métricas)
                        screenMode = TamaScreenMode.STATUS_MENU
                        subMenuIndex = 0
                    }
                    1 -> {
                        // Ícono 1: Gorro de Chef (Comida / FEED_MENU)
                        if (!isSleeping) {
                            screenMode = TamaScreenMode.FEED_MENU
                            subMenuIndex = 0
                        }
                    }
                    2 -> {
                        // Ícono 2: Inodoro / Retrete (Limpieza y Baño)
                        poopCount = 0
                        happiness = min(4, happiness + 1)
                        screenMode = TamaScreenMode.BATH_ANIM
                        animTimerMs = 1_800L
                        saveState()
                    }
                    3 -> {
                        // Ícono 3: Bate y pelota (Minijuego)
                        if (!isSleeping) startMinigame()
                    }
                    4 -> {
                        // Ícono 4: Corazón (Elogiar / Trofeo / Abrir Cofre)
                        openMysteryChest()
                    }
                    5 -> {
                        // Ícono 5: Pacman gritando / Llamada de Atención (Disciplina / Atender Alerta)
                        discipline = min(4, discipline + 1)
                        needsAttention = false
                        screenMode = TamaScreenMode.DISCIPLINE_ANIM
                        animTimerMs = 1_600L
                        saveState()
                    }
                    6 -> {
                        // Ícono 6: Botiquín con Cruz (Curar Enfermedad)
                        isSick = false
                        needsAttention = false
                        screenMode = TamaScreenMode.MEDICINE_ANIM
                        animTimerMs = 1_800L
                        saveState()
                    }
                    7 -> {
                        // Ícono 7: Lámpara de mesa (Apagar / Encender Luz y Siesta)
                        lightsOn = !lightsOn
                        isSleeping = !lightsOn
                        saveState()
                    }
                    8 -> {
                        // Ícono 8: Libro / Dex (Enciclopedia de Especies)
                        dexPreviewSpeciesId = speciesId
                        screenMode = TamaScreenMode.BOOK_DEX
                    }
                    9 -> {
                        // Ícono 9: Dos caras hablando (Conexión / Elogiar)
                        praiseOrEvolve()
                    }
                }
            }
            TamaScreenMode.STATUS_MENU -> {
                subMenuIndex = (subMenuIndex + 1) % 3
            }
            TamaScreenMode.FEED_MENU -> {
                if (subMenuIndex == 0) {
                    hunger = min(4, hunger + 1)
                    weightGrams += 1
                } else {
                    happiness = min(4, happiness + 1)
                    weightGrams += 2
                }
                if (hunger > 0 && happiness > 0 && !isSick) {
                    needsAttention = false
                }
                careActionsCompleted++
                if (subMenuIndex == 1) hunger = min(4, hunger + 1)
                needsAttention = criticalAlertIconIndex != -1
                screenMode = TamaScreenMode.EATING_ANIM
                animTimerMs = 1_800L
                saveState()
            }
            TamaScreenMode.BOOK_DEX -> {
                speciesId = dexPreviewSpeciesId
                unlockedMask = unlockedMask or (1 shl speciesId)
                weightGrams = max(weightGrams, currentSpecies.baseWeight)
                screenMode = TamaScreenMode.HOME_ROOM
                saveState()
            }
            TamaScreenMode.MINIGAME -> {
                minigamePlayerX = min(2, minigamePlayerX + 1)
            }
            else -> {
                animTimerMs = 0L
                screenMode = TamaScreenMode.HOME_ROOM
            }
        }
    }

    fun onButtonCPressed() {
        wakeUpIfNapping(System.currentTimeMillis())
        if (screenMode != TamaScreenMode.HOME_ROOM) {
            screenMode = TamaScreenMode.HOME_ROOM
            animTimerMs = 0L
            chestOpenState = false
        } else {
            selectedIconIndex = -1
        }
    }

    private fun startMinigame() {
        screenMode = TamaScreenMode.MINIGAME
        minigamePlayerX = 1
        minigameStarX = Random.nextInt(3)
        minigameStarY = 0
        minigameScore = 0
        internalClockAccumulatorMs = 0L
    }

    private fun stepMinigame() {
        minigameStarY++
        if (minigameStarY >= 4) {
            if (minigameStarX == minigamePlayerX) {
                minigameScore++
                gotchiPoints += 10
                if (minigameScore >= 5) {
                    happiness = min(4, happiness + 1)
                    weightGrams = max(currentSpecies.baseWeight, weightGrams - 1)
                    screenMode = TamaScreenMode.PRAISE_ANIM
                    animTimerMs = 1_800L
                    saveState()
                    return
                }
            } else {
                if (minigameScore > 0) {
                    happiness = min(4, happiness + 1)
                }
                screenMode = TamaScreenMode.HOME_ROOM
                saveState()
                return
            }
            minigameStarY = 0
            minigameStarX = Random.nextInt(3)
        }
    }

    private fun openMysteryChest() {
        chestOpenState = true
        screenMode = TamaScreenMode.CONNECT_CHEST
        animTimerMs = 2_200L

        val roll = Random.nextInt(100)
        when {
            roll < 50 -> {
                val pts = (15..50).random()
                gotchiPoints += pts
                happiness = min(4, happiness + 1)
                chestRewardText = "+${pts}G"
            }
            roll < 80 -> {
                hunger = min(4, hunger + 1)
                happiness = min(4, happiness + 1)
                chestRewardText = "HEART!"
            }
            else -> {
                val randomSpecies = Random.nextInt(TamaSpriteCatalog.ALL_SPECIES.size)
                unlockedMask = unlockedMask or (1 shl randomSpecies)
                chestRewardText = "NEW #${randomSpecies + 1}"
            }
        }
        saveState()
    }

    private fun praiseOrEvolve() {
        happiness = min(4, happiness + 1)
        if (hunger >= 3 && happiness >= 3) {
            val nextId = pickNextEvolutionSpecies()
            if (nextId != speciesId) {
                speciesId = nextId
                unlockedMask = unlockedMask or (1 shl speciesId)
                ageDays++
                weightGrams = max(weightGrams, currentSpecies.baseWeight)
            }
        }
        screenMode = TamaScreenMode.PRAISE_ANIM
        animTimerMs = 2_000L
        saveState()
    }

    private fun pickNextEvolutionSpecies(): Int {
        return when (currentSpecies.stage) {
            GrowthStage.BABY -> (2..5).random()
            GrowthStage.CHILD -> (6..10).random()
            GrowthStage.TEEN -> if (careMistakes == 0) 11 else (11..17).random()
            GrowthStage.ADULT -> if (discipline >= 4) (18..19).random() else speciesId
            GrowthStage.SECRET -> 0
        }
    }

    fun triggerHappyJump() {
        screenMode = TamaScreenMode.PRAISE_ANIM
        animTimerMs = 1_200L
    }

    /**
     * Compatibilidad directa con llamadas generales del emulador:
     * ahora dispara directamente el cofre con el trofeo de logro.
     */
    fun onEmulatorEvent(
        rewardPoints: Int = 50,
        unlockRandomSpecies: Boolean = false,
        achievementTitle: String = "RETRO ACHIEVEMENT!"
    ) {
        onAchievementUnlocked(achievementTitle, rewardPoints, unlockRandomSpecies)
    }

    private fun applyOfflineElapsedTime() {
        // CERO PENALIZACIÓN OFFLINE ("Modo Gamer"):
        // Puedes dejar de usar el emulador durante días, semanas o meses y el personaje
        // se conserva intacto en criostasis. Todo su progreso, hambre, baño y edad
        // avanzan exclusivamente durante el tiempo de gameplay activo.
        needsAttention = criticalAlertIconIndex != -1
        if (true) return
        val savedTime = prefs.getLong("last_saved_ms", 0L)
        if (savedTime <= 0L) return
        val elapsedMinutes = ((System.currentTimeMillis() - savedTime) / 60_000L).toInt()
        if (elapsedMinutes <= 0) return

        val drops = (elapsedMinutes / 90).coerceAtMost(3)
        if (drops > 0 && !isSleeping) {
            hunger = max(1, hunger - drops)
            happiness = max(1, happiness - drops)
            poopCount = min(4, poopCount + (drops / 2))
            if (hunger <= 1 || happiness <= 1) {
                needsAttention = true
            }
        }
        val elapsedDays = elapsedMinutes / (60 * 24)
        if (elapsedDays > 0) {
            ageDays += elapsedDays
        }
    }

    fun saveState() {
        val json = JSONObject().apply {
            put("speciesId", speciesId)
            put("hunger", hunger)
            put("happiness", happiness)
            put("discipline", discipline)
            put("poopCount", poopCount)
            put("isSick", isSick)
            put("healthHearts", healthHearts)
            put("energyPercent", energyPercent)
            put("sleepProgressMs", sleepProgressMs)
            put("isSleeping", isSleeping)
            put("lightsOn", lightsOn)
            put("needsAttention", needsAttention)
            put("careMistakes", careMistakes)
            put("ageDays", ageDays)
            put("weightGrams", weightGrams)
            put("gotchiPoints", gotchiPoints)
            put("buddyLevel", level)
            put("buddyXp", xp)
            put("totalAchievementsUnlocked", totalAchievementsUnlocked)
            put("activePlayMinutes", activePlayMinutes)
            put("careActionsCompleted", careActionsCompleted)
            put("equippedHatOrdinal", equippedHatGear.ordinal)
            put("unlockedMask", unlockedMask)
        }
        prefs.edit()
            .putString("tama_state_json", json.toString())
            .putLong("last_saved_ms", System.currentTimeMillis())
            .apply()
    }

    fun loadState() {
        val raw = prefs.getString("tama_state_json", null) ?: return
        runCatching {
            val json = JSONObject(raw)
            speciesId = json.optInt("speciesId", 15).coerceIn(0, TamaSpriteCatalog.ALL_SPECIES.lastIndex)
            hunger = json.optInt("hunger", 4).coerceIn(0, 4)
            happiness = json.optInt("happiness", 4).coerceIn(0, 4)
            discipline = json.optInt("discipline", 2).coerceIn(0, 4)
            poopCount = json.optInt("poopCount", 0).coerceIn(0, 4)
            isSick = json.optBoolean("isSick", false)
            healthHearts = json.optInt("healthHearts", 4).coerceIn(0, 4)
            energyPercent = json.optInt("energyPercent", 100).coerceIn(0, 100)
            sleepProgressMs = json.optLong("sleepProgressMs", 300_000L).coerceIn(0L, 300_000L)
            isSleeping = json.optBoolean("isSleeping", true)
            lightsOn = json.optBoolean("lightsOn", true)
            needsAttention = json.optBoolean("needsAttention", false)
            careMistakes = json.optInt("careMistakes", 0)
            ageDays = json.optInt("ageDays", 3)
            weightGrams = json.optInt("weightGrams", 30)
            gotchiPoints = json.optInt("gotchiPoints", 150)
            level = json.optInt("buddyLevel", 1).coerceAtLeast(1)
            xp = json.optInt("buddyXp", 0).coerceAtLeast(0)
            totalAchievementsUnlocked = json.optInt("totalAchievementsUnlocked", 0)
            activePlayMinutes = json.optInt("activePlayMinutes", 0)
            careActionsCompleted = json.optInt("careActionsCompleted", 0)
            val hatOrd = json.optInt("equippedHatOrdinal", 0)
            equippedHatGear = TamaHatGear.values().getOrElse(hatOrd) { TamaHatGear.NONE }
            if (selectedIconIndex >= 6) selectedIconIndex = -1
            unlockedMask = json.optInt("unlockedMask", (1 shl 11) or (1 shl 0))
        }
    }
}

// ============================================================================
// 4. RENDERIZADOR CANVAS ZERO-ALLOCATION CON 5 CAPAS SUPERPUESTAS + TROFEO
// ============================================================================

class TamagotchiOverlayWidget(
    val context: Context,
    val engine: TamagotchiEngine = TamagotchiEngine.getSharedInstance(context),
    private val onRequestInvalidate: () -> Unit
) {
    init {
        engine.onRequestInvalidate = onRequestInvalidate
    }

    private val shellBounds = RectF()
    private val lcdOuterRect = RectF()
    private val lcdInnerRoomRect = RectF()
    private val irDomeRect = RectF()
    private val antennaCapRect = RectF()
    private val pixelRect = RectF()
    private val bannerRect = RectF()

    private val shellPath = Path()
    private val jaggedFramePath = Path()
    private val roomPerspectivePath = Path()
    private val starPath = Path()

    // 4 Botones de acción lateral (Ocultar, Accesorio, Subtítulos, Salir)
    var isPetHidden: Boolean = true
    var areSubtitlesEnabled: Boolean = false
    private var classicMonitorDrawable: android.graphics.drawable.Drawable? = null
    var onToggleHidePet: (() -> Unit)? = null
    var onCycleHat: (() -> Unit)? = null
    var onToggleSubtitles: (() -> Unit)? = null
    var onCloseRequested: (() -> Unit)? = null

    private val sideButtonCentersX = FloatArray(4)
    private val sideButtonCentersY = FloatArray(4)
    private var sideButtonRadius = 0f
    private val sideButtonPressed = BooleanArray(4)
    private val activePointerToSideButton = mutableMapOf<Int, Int>()
    private val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
    private fun triggerWidgetHaptic() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createOneShot(10, 100))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(10)
            }
        } catch (_: Exception) {}
    }

    private val sideBtnSocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sideBtnTopPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sideBtnStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val sideBtnIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = Color.WHITE
    }

    // Buffer reusable de 16 filas para componer (Mascota + Lentes + Audífonos + Efectos) sin allocs
    private val composedPetBuffer = IntArray(16)

    // Botones táctiles A, B, C
    private val buttonCentersX = FloatArray(3)
    private val buttonCentersY = FloatArray(3)
    private var buttonRadius = 0f
    private val buttonPressed = BooleanArray(3)
    private val activePointerToButton = mutableMapOf<Int, Int>()

    // Paints pre-alocados
    private val shellBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val shellStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(210, 215, 222, 225)
    }
    private val irWindowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(168, 46, 18)
    }
    private val antennaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(255, 168, 18)
    }
    private val jaggedBezelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(255, 145, 0)
    }
    private val jaggedBezelStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.rgb(214, 108, 0)
    }
    private val lcdBackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(236, 232, 214)
    }
    private val lcdRoomWallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(219, 179, 119)
    }
    private val lcdRoomFloorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(235, 216, 178)
    }
    private val lcdPixelOnPaint = Paint().apply {
        style = Paint.Style.FILL
        color = Color.rgb(28, 25, 20)
    }
    private val lcdPixelGhostPaint = Paint().apply {
        style = Paint.Style.FILL
        color = Color.argb(18, 28, 25, 20)
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.rgb(65, 58, 45)
    }
    private val iconActiveBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(120, 255, 180, 40)
    }
    private val buttonSocketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(190, 255, 140, 20)
    }
    private val buttonTopPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(255, 196, 12)
    }
    private val buttonPressedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(230, 140, 0)
    }
    private val decoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val logoTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val lcdTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(28, 25, 20)
        typeface = Typeface.MONOSPACE
        isFakeBoldText = true
    }

    // Hoja de iconos de 5x2 (100x100 cada uno) cargada desde recursos
    private val iconsBitmap: Bitmap? = runCatching {
        BitmapFactory.decodeResource(context.resources, R.drawable.tamagotchi_icons_sheet)
    }.getOrNull()
    private val iconSrcRect = Rect()
    private val iconDstRect = RectF()
    private val iconTouchRects = Array(10) { RectF() }
    private val iconBitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val iconNormalFilter = PorterDuffColorFilter(Color.rgb(28, 25, 20), PorterDuff.Mode.SRC_IN)
    private val iconAlertFilter = PorterDuffColorFilter(Color.rgb(255, 255, 255), PorterDuff.Mode.SRC_IN)
    private val iconActiveRedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(255, 35, 35)
    }
    private val iconGoldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(255, 215, 0)
    }
    private val buttonLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(55, 42, 30)
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
    private val tvGrillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(120, 180, 190, 200)
        strokeCap = Paint.Cap.ROUND
    }
    private val tvHandlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(180, 170, 180, 195)
        strokeCap = Paint.Cap.ROUND
    }

    fun setBounds(left: Float, top: Float, right: Float, bottom: Float) {
        shellBounds.set(left, top, right, bottom)
        val w = shellBounds.width()
        val h = shellBounds.height()

        shellStrokePaint.strokeWidth = max(2f, w * 0.015f)
        jaggedBezelStrokePaint.strokeWidth = max(1.5f, w * 0.01f)
        iconPaint.strokeWidth = max(1.4f, w * 0.009f)

        shellBodyPaint.shader = LinearGradient(
            left, top, right, bottom,
            intArrayOf(
                Color.argb(215, 240, 245, 248),
                Color.argb(185, 210, 220, 226),
                Color.argb(220, 232, 238, 242)
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )

        val cx = shellBounds.centerX()
        val tvPadX = w * 0.045f
        val tvPadTop = h * 0.045f
        val tvPadBottom = h * 0.025f
        val tvRect = RectF(left + tvPadX, top + tvPadTop, right - tvPadX, bottom - tvPadBottom)
        val tvCorner = w * 0.14f
        shellPath.reset()
        shellPath.addRoundRect(tvRect, tvCorner, tvCorner, Path.Direction.CW)

        irDomeRect.set(cx - w * 0.18f, top + h * 0.025f, cx + w * 0.18f, top + h * 0.09f)
        antennaCapRect.set(0f, 0f, 0f, 0f)

        val lcdLeft = left + w * 0.23f
        val lcdRight = left + w * 0.77f
        val lcdTop = top + h * 0.30f
        val lcdBottom = top + h * 0.71f
        lcdOuterRect.set(lcdLeft, lcdTop, lcdRight, lcdBottom)

        val iconBarH = lcdOuterRect.height() * 0.18f
        lcdInnerRoomRect.set(
            lcdOuterRect.left + lcdOuterRect.width() * 0.14f,
            lcdOuterRect.top + iconBarH,
            lcdOuterRect.right - lcdOuterRect.width() * 0.14f,
            lcdOuterRect.bottom - iconBarH
        )

        // Marco biselado estilo televisor retro con esquinas redondeadas
        val bezelPad = w * 0.035f
        val bezelRect = RectF(
            lcdOuterRect.left - bezelPad,
            lcdOuterRect.top - bezelPad * 0.85f,
            lcdOuterRect.right + bezelPad,
            lcdOuterRect.bottom + bezelPad * 0.85f
        )
        jaggedFramePath.reset()
        jaggedFramePath.addRoundRect(bezelRect, w * 0.07f, w * 0.07f, Path.Direction.CW)

        // Pre-calcular áreas táctiles de los 6 iconos Pixel-Art (4 arriba + 2 abajo)
        val barH6 = lcdOuterRect.height() * 0.18f
        val topCellW = lcdOuterRect.width() / 4f
        for (i in 0 until 4) {
            val icx = lcdOuterRect.left + i * topCellW + topCellW * 0.5f
            val icy = lcdOuterRect.top + barH6 * 0.52f
            iconTouchRects[i].set(icx - topCellW * 0.48f, icy - barH6 * 0.55f, icx + topCellW * 0.48f, icy + barH6 * 0.55f)
        }
        val botCellW = lcdOuterRect.width() / 2f
        for (i in 4 until 6) {
            val col = i - 4
            val icx = lcdOuterRect.left + col * botCellW + botCellW * 0.5f
            val icy = lcdOuterRect.bottom - barH6 * 0.52f
            iconTouchRects[i].set(icx - botCellW * 0.45f, icy - barH6 * 0.55f, icx + botCellW * 0.45f, icy + barH6 * 0.55f)
        }
        for (i in 6 until 10) {
            iconTouchRects[i].setEmpty()
        }

        buttonRadius = w * 0.058f
        buttonCentersX[0] = cx - w * 0.17f
        buttonCentersY[0] = top + h * 0.835f
        buttonCentersX[1] = cx
        buttonCentersY[1] = top + h * 0.855f
        buttonCentersX[2] = cx + w * 0.17f
        buttonCentersY[2] = top + h * 0.835f

        // 4 Botones de acción vertical en el marco lateral derecho (Ocultar, Accesorio, Subtítulos, Salir)
        sideButtonRadius = w * 0.044f
        val sideBtnX = left + w * 0.885f
        sideButtonCentersX[0] = sideBtnX
        sideButtonCentersY[0] = top + h * 0.22f
        sideButtonCentersX[1] = sideBtnX
        sideButtonCentersY[1] = top + h * 0.38f
        sideButtonCentersX[2] = sideBtnX
        sideButtonCentersY[2] = top + h * 0.54f
        sideButtonCentersX[3] = sideBtnX
        sideButtonCentersY[3] = top + h * 0.70f
    }
    
    // Pre-alocados para Mini VMU y Banner Superior de Logros
    private val miniVmuFramePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val miniVmuBezelStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val miniVmuScreenStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(65, 58, 45) }
    private val miniVmuLedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val miniVmuLedStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val topBannerBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val topBannerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val topBannerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        isFakeBoldText = true
    }
    private val topBannerRect = RectF()
    private val topBannerTextClipRect = RectF()
    private val miniLcdRect = RectF()
    private val miniLcdInnerRect = RectF()
    private val savedInnerRoomRect = RectF()
    private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(25, 255, 255, 255)
    }
    private val sheenPath = Path()

    private fun drawGlassSheen(canvas: Canvas, rect: RectF) {
        val save = canvas.save()
        canvas.clipRect(rect)
        sheenPath.reset()
        sheenPath.moveTo(rect.left, rect.top)
        sheenPath.lineTo(rect.right, rect.top)
        sheenPath.lineTo(rect.left, rect.top + rect.height() * 0.70f)
        sheenPath.close()
        canvas.drawPath(sheenPath, sheenPaint)
        canvas.restoreToCount(save)
    }

    fun drawMiniVmu(canvas: Canvas, bounds: RectF, alphaFloat: Float = 1.0f, crystalTintColor: Int? = null, isClassicMonitor: Boolean = false) {
        if (bounds.isEmpty) return
        val now = System.currentTimeMillis()
        engine.update(now)

        val w = bounds.width()
        val h = bounds.height()

        val saveAlpha = alphaFloat.coerceIn(0.15f, 1.0f)
        val needLayer = saveAlpha < 0.98f || crystalTintColor != null
        val saveCount = if (needLayer) {
            canvas.saveLayerAlpha(bounds, (saveAlpha * 255).toInt())
        } else -1

        val density = context.resources.displayMetrics.density
        var corner = 8f * density
        var lcdCorner = 4f * density

        if (isClassicMonitor) {
            // ====================================================================
            // 1. MODO CLÁSICO: MONITOR RETRO CRT/LCD CON BEZEL DETALLADO
            // ====================================================================
            if (classicMonitorDrawable == null) {
                classicMonitorDrawable = androidx.core.content.ContextCompat.getDrawable(
                    context,
                    com.superfrank.pocketbuddy.R.drawable.bg_tamagotchi_monitor_bezel
                )
            }
            classicMonitorDrawable?.let { d ->
                d.setBounds(
                    bounds.left.toInt(),
                    bounds.top.toInt(),
                    bounds.right.toInt(),
                    bounds.bottom.toInt()
                )
                d.draw(canvas)
            }

            // Insets definidos para la ventana activa del monitor retro
            val padL = 5.5f * density
            val padT = 5.5f * density
            val padR = 5.5f * density
            val padB = 7.5f * density

            miniLcdRect.set(
                bounds.left + padL,
                bounds.top + padT,
                bounds.right - padR,
                bounds.bottom - padB
            )
        } else {
            // ====================================================================
            // 1. CARCASA EXTERIOR DE MICROCHIP IC (DIP/SOIC CON PATILLAS METÁLICAS)
            // ====================================================================
            val pinCountPerSide = 6
            val pinW = max(3.5f, w * 0.055f)
            val chipRect = RectF(
                bounds.left + pinW,
                bounds.top + h * 0.015f,
                bounds.right - pinW,
                bounds.bottom - h * 0.015f
            )
            val chipW = chipRect.width()
            val chipH = chipRect.height()
            corner = min(chipW, chipH) * 0.065f

            // Patillas metálicas soldadas a izquierda y derecha (estaño plateado + almohadilla cobriza)
            val pinZoneTop = chipRect.top + chipH * 0.11f
            val pinZoneBottom = chipRect.bottom - chipH * 0.11f
            val pinStep = (pinZoneBottom - pinZoneTop) / pinCountPerSide.toFloat()
            val pinThick = max(2.2f, pinStep * 0.46f)

            val tintFactor = if (crystalTintColor != null) 0.44f else 1.0f
            val trPin = crystalTintColor?.let { Color.red(it) } ?: 0
            val tgPin = crystalTintColor?.let { Color.green(it) } ?: 0
            val tbPin = crystalTintColor?.let { Color.blue(it) } ?: 0

            miniVmuFramePaint.style = Paint.Style.FILL
            for (i in 0 until pinCountPerSide) {
                val py = pinZoneTop + (i + 0.5f) * pinStep - pinThick * 0.5f
                // Almohadilla de soldadura dorada/cobre en la base (suavizada con el tinte de la carcasa)
                val padR = ((184 * tintFactor) + (trPin * (1f - tintFactor))).toInt().coerceIn(0, 255)
                val padG = ((142 * tintFactor) + (tgPin * (1f - tintFactor))).toInt().coerceIn(0, 255)
                val padB = ((68 * tintFactor) + (tbPin * (1f - tintFactor))).toInt().coerceIn(0, 255)
                miniVmuFramePaint.color = Color.rgb(padR, padG, padB)
                canvas.drawRoundRect(bounds.left, py - 0.8f, chipRect.left + 1.5f, py + pinThick + 0.8f, 1.5f, 1.5f, miniVmuFramePaint)
                canvas.drawRoundRect(chipRect.right - 1.5f, py - 0.8f, bounds.right, py + pinThick + 0.8f, 1.5f, 1.5f, miniVmuFramePaint)
                // Patilla metálica plateada IC
                val pinR = ((205 * tintFactor) + (trPin * (1f - tintFactor))).toInt().coerceIn(0, 255)
                val pinG = ((214 * tintFactor) + (tgPin * (1f - tintFactor))).toInt().coerceIn(0, 255)
                val pinB = ((224 * tintFactor) + (tbPin * (1f - tintFactor))).toInt().coerceIn(0, 255)
                miniVmuFramePaint.color = Color.rgb(pinR, pinG, pinB)
                canvas.drawRect(bounds.left + pinW * 0.22f, py, chipRect.left + 1f, py + pinThick, miniVmuFramePaint)
                canvas.drawRect(chipRect.right - 1f, py, bounds.right - pinW * 0.22f, py + pinThick, miniVmuFramePaint)
                // Brillo especular superior en cada patilla
                miniVmuFramePaint.color = Color.argb(if (crystalTintColor != null) 90 else 170, 255, 255, 255)
                canvas.drawRect(bounds.left + pinW * 0.22f, py, chipRect.left + 1f, py + pinThick * 0.35f, miniVmuFramePaint)
                canvas.drawRect(chipRect.right - 1f, py, bounds.right - pinW * 0.22f, py + pinThick * 0.35f, miniVmuFramePaint)
            }

            // Sombra de relieve del encapsulado epóxico sobre la placa PCB
            miniVmuFramePaint.color = Color.argb(165, 4, 6, 10)
            canvas.drawRoundRect(
                chipRect.left + 1.5f,
                chipRect.top + 2.2f,
                chipRect.right + 1.5f,
                chipRect.bottom + 2.2f,
                corner, corner, miniVmuFramePaint
            )

            // Cuerpo principal de silicio epóxico oscuro del Microchip
            miniVmuFramePaint.color = Color.rgb(18, 20, 25)
            canvas.drawRoundRect(chipRect, corner, corner, miniVmuFramePaint)

            miniVmuBezelStrokePaint.style = Paint.Style.STROKE
            miniVmuBezelStrokePaint.strokeWidth = max(1.6f, chipW * 0.018f)
            miniVmuBezelStrokePaint.color = Color.argb(220, 5, 7, 10)
            canvas.drawRoundRect(chipRect, corner, corner, miniVmuBezelStrokePaint)

            // Bisel interno biselado del encapsulado IC
            val bezelPad = max(2.2f, chipW * 0.032f)
            val bezelRect = RectF(
                chipRect.left + bezelPad,
                chipRect.top + bezelPad,
                chipRect.right - bezelPad,
                chipRect.bottom - bezelPad
            )
            val bezelCorner = corner * 0.80f
            miniVmuFramePaint.color = Color.rgb(26, 29, 36)
            canvas.drawRoundRect(bezelRect, bezelCorner, bezelCorner, miniVmuFramePaint)

            miniVmuBezelStrokePaint.strokeWidth = max(1.0f, chipW * 0.011f)
            miniVmuBezelStrokePaint.color = Color.argb(55, 255, 255, 255)
            canvas.drawRoundRect(bezelRect, bezelCorner, bezelCorner, miniVmuBezelStrokePaint)

            // Muesca semicircular clásica de orientación de Microchip (Pin-1 Notch arriba al centro) y marca de Pin 1
            val notchRadius = max(3.2f, chipW * 0.042f)
            miniVmuFramePaint.color = Color.rgb(11, 13, 17)
            canvas.drawArc(
                chipRect.centerX() - notchRadius,
                chipRect.top - notchRadius,
                chipRect.centerX() + notchRadius,
                chipRect.top + notchRadius,
                0f, 180f, true, miniVmuFramePaint
            )
            // Punto dorado indicador de Pin 1 en esquina superior izquierda
            miniVmuFramePaint.color = Color.argb(180, 218, 178, 92)
            canvas.drawCircle(
                bezelRect.left + chipW * 0.055f,
                bezelRect.top + chipH * 0.065f,
                max(1.6f, chipW * 0.016f),
                miniVmuFramePaint
            )

            // Serigrafía técnica "SF-EMU" + código de chip
            val headerH = chipH * 0.135f
            val origTypeface = lcdTextPaint.typeface
            val origAlign = lcdTextPaint.textAlign
            val origColor = lcdTextPaint.color

            lcdTextPaint.textSize = max(7.5f, headerH * 0.66f)
            lcdTextPaint.typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)

            val strS = "S"
            val strF = "F"
            val strEmu = "-IC"

            val wS = lcdTextPaint.measureText(strS)
            val wF = lcdTextPaint.measureText(strF)
            val wEmu = lcdTextPaint.measureText(strEmu)
            val totalW = wS + wF + wEmu

            val textY = bezelRect.top + headerH * 0.84f
            var curX = bezelRect.centerX() - (totalW / 2f)

            lcdTextPaint.textAlign = Paint.Align.LEFT
            lcdTextPaint.color = Color.parseColor("#FF3E24")
            canvas.drawText(strS, curX, textY, lcdTextPaint)
            curX += wS

            lcdTextPaint.color = Color.parseColor("#00B4FF")
            canvas.drawText(strF, curX, textY, lcdTextPaint)
            curX += wF

            lcdTextPaint.color = Color.argb(195, 190, 200, 212)
            canvas.drawText(strEmu, curX, textY, lcdTextPaint)
            curX += wEmu

            // Indicador LED SMD a la derecha de la serigrafía
            val ledRadius = max(2.0f, headerH * 0.20f)
            val ledCx = (curX + ledRadius * 2.1f).coerceAtMost(bezelRect.right - chipW * 0.055f - ledRadius)
            val ledCy = textY - lcdTextPaint.textSize * 0.35f
            val isMaintenanceAlert = engine.isMaintenanceAlertActive() || engine.screenMode != TamaScreenMode.HOME_ROOM
            val isSpeechAlert = engine.isPreSpeechAlertActive
            val isLedLit = (isMaintenanceAlert && ((now / 420L) % 2L == 0L)) ||
                           (isSpeechAlert && ((now / 160L) % 2L == 0L))

            miniVmuLedPaint.color = Color.rgb(10, 12, 16)
            canvas.drawCircle(ledCx, ledCy, ledRadius * 1.30f, miniVmuLedPaint)

            if (isLedLit) {
                miniVmuLedPaint.color = Color.argb(95, 255, 32, 32)
                canvas.drawCircle(ledCx, ledCy, ledRadius * 1.85f, miniVmuLedPaint)
                miniVmuLedPaint.color = Color.rgb(255, 38, 38)
                canvas.drawCircle(ledCx, ledCy, ledRadius, miniVmuLedPaint)
                miniVmuLedPaint.color = Color.argb(215, 255, 210, 210)
                canvas.drawCircle(ledCx - ledRadius * 0.28f, ledCy - ledRadius * 0.28f, ledRadius * 0.36f, miniVmuLedPaint)
            } else {
                miniVmuLedPaint.color = Color.rgb(52, 18, 22)
                canvas.drawCircle(ledCx, ledCy, ledRadius, miniVmuLedPaint)
                miniVmuLedPaint.color = Color.argb(55, 255, 255, 255)
                canvas.drawCircle(ledCx - ledRadius * 0.28f, ledCy - ledRadius * 0.28f, ledRadius * 0.28f, miniVmuLedPaint)
            }

            miniVmuLedStrokePaint.strokeWidth = max(0.8f, chipW * 0.007f)
            miniVmuLedStrokePaint.color = Color.argb(180, 0, 0, 0)
            canvas.drawCircle(ledCx, ledCy, ledRadius * 1.12f, miniVmuLedStrokePaint)

            lcdTextPaint.typeface = origTypeface
            lcdTextPaint.textAlign = origAlign
            lcdTextPaint.color = origColor

            // 3. PANTALLA LCD INTERIOR ENCAPSULADA EN EL MICROCHIP
            val lcdPadX = chipW * 0.055f
            val lcdPadTop = headerH + chipH * 0.02f
            val lcdPadBottom = chipH * 0.055f
            miniLcdRect.set(
                bezelRect.left + lcdPadX,
                bezelRect.top + lcdPadTop,
                bezelRect.right - lcdPadX,
                bezelRect.bottom - lcdPadBottom
            )
            lcdCorner = corner * 0.45f
            lcdBackPaint.color = Color.rgb(156, 172, 134)
            canvas.drawRoundRect(miniLcdRect, lcdCorner, lcdCorner, lcdBackPaint)

            miniVmuScreenStrokePaint.color = Color.argb(135, 30, 40, 25)
            miniVmuScreenStrokePaint.strokeWidth = max(1.2f, chipW * 0.018f)
            canvas.drawRoundRect(miniLcdRect, lcdCorner, lcdCorner, miniVmuScreenStrokePaint)
        }

        // 4. CONTENIDO VIVO DEL LCD (HABITACIÓN + ANIMACIONES AUTÓNOMAS DE COMIDA / REGADERA / MEDICINA)
        miniLcdInnerRect.set(
            miniLcdRect.left + miniLcdRect.width() * 0.04f,
            miniLcdRect.top + miniLcdRect.height() * 0.05f,
            miniLcdRect.right - miniLcdRect.width() * 0.04f,
            miniLcdRect.bottom - miniLcdRect.height() * 0.05f
        )

        val isAutonomousAnim = (engine.screenMode == TamaScreenMode.EATING_ANIM ||
                                engine.screenMode == TamaScreenMode.BATH_ANIM ||
                                engine.screenMode == TamaScreenMode.MEDICINE_ANIM)

        if (!engine.lightsOn && !engine.isAchievementAlertActive() && !isAutonomousAnim) {
            lcdPixelOnPaint.alpha = 180
            canvas.drawRect(miniLcdInnerRect, lcdPixelOnPaint)
            lcdPixelOnPaint.alpha = 255
            lcdTextPaint.color = Color.rgb(236, 232, 214)
            lcdTextPaint.textSize = miniLcdInnerRect.height() * 0.26f
            lcdTextPaint.textAlign = Paint.Align.CENTER
            canvas.drawText("Zzz...", miniLcdInnerRect.centerX(), miniLcdInnerRect.centerY() + miniLcdInnerRect.height() * 0.08f, lcdTextPaint)
        } else {
            savedInnerRoomRect.set(lcdInnerRoomRect)
            lcdInnerRoomRect.set(miniLcdInnerRect)
            val slowToggle = ((now / 450L) % 2L) == 1L
            val spriteSize = lcdInnerRoomRect.width() * 0.44f
            val baseY = lcdInnerRoomRect.bottom - spriteSize * 0.88f

            when (engine.screenMode) {
                TamaScreenMode.EATING_ANIM -> {
                    val foodSprite = if (engine.subMenuIndex == 0) {
                        TamaSpriteCatalog.SPRITE_MEAL
                    } else {
                        TamaSpriteCatalog.SPRITE_DRINK
                    }
                    if (slowToggle) {
                        drawBitmap16x16(
                            canvas = canvas,
                            rows = foodSprite,
                            left = lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.06f,
                            top = baseY,
                            size = spriteSize * 0.85f
                        )
                    }
                    drawBitmap16x16(
                        canvas = canvas,
                        rows = if (slowToggle) engine.currentSpecies.happyFrame else engine.currentSpecies.idleFrame1,
                        left = lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.46f,
                        top = baseY,
                        size = spriteSize
                    )
                    lcdTextPaint.color = Color.rgb(28, 25, 20)
                    lcdTextPaint.textAlign = Paint.Align.CENTER
                    lcdTextPaint.textSize = lcdInnerRoomRect.height() * 0.145f
                    val label = if (engine.subMenuIndex == 0) "ÑAM ÑAM ♪" else "GLUP GLUP ♪"
                    canvas.drawText(label, lcdInnerRoomRect.centerX(), lcdInnerRoomRect.top + lcdInnerRoomRect.height() * 0.19f, lcdTextPaint)
                }
                TamaScreenMode.BATH_ANIM -> {
                    if (slowToggle) {
                        drawBitmap16x16(
                            canvas = canvas,
                            rows = TamaSpriteCatalog.ICON_BATH_16,
                            left = lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.06f,
                            top = baseY - spriteSize * 0.06f,
                            size = spriteSize * 0.84f,
                            drawGhostGrid = false
                        )
                    }
                    drawBitmap16x16(
                        canvas = canvas,
                        rows = if (slowToggle) engine.currentSpecies.happyFrame else engine.currentSpecies.idleFrame2,
                        left = lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.46f,
                        top = baseY,
                        size = spriteSize
                    )
                    lcdTextPaint.color = Color.rgb(28, 25, 20)
                    lcdTextPaint.textAlign = Paint.Align.CENTER
                    lcdTextPaint.textSize = lcdInnerRoomRect.height() * 0.145f
                    canvas.drawText("REGADERA 🚿", lcdInnerRoomRect.centerX(), lcdInnerRoomRect.top + lcdInnerRoomRect.height() * 0.19f, lcdTextPaint)
                }
                TamaScreenMode.MEDICINE_ANIM -> {
                    val bedRows = if (slowToggle) TamaSpriteCatalog.SPRITE_BED_SICK_1 else TamaSpriteCatalog.SPRITE_BED_SICK_2
                    drawBitmap16x16(
                        canvas = canvas,
                        rows = bedRows,
                        left = lcdInnerRoomRect.centerX() - spriteSize * 0.5f,
                        top = baseY,
                        size = spriteSize
                    )
                    drawBitmap16x16(
                        canvas = canvas,
                        rows = TamaSpriteCatalog.SPRITE_MEDICINE_SPOON,
                        left = lcdInnerRoomRect.centerX() - spriteSize * 0.15f,
                        top = baseY - spriteSize * 0.42f,
                        size = spriteSize * 0.62f,
                        drawGhostGrid = false
                    )
                    lcdTextPaint.color = Color.rgb(28, 25, 20)
                    lcdTextPaint.textAlign = Paint.Align.CENTER
                    lcdTextPaint.textSize = lcdInnerRoomRect.height() * 0.145f
                    canvas.drawText("♥ CURANDO...", lcdInnerRoomRect.centerX(), lcdInnerRoomRect.top + lcdInnerRoomRect.height() * 0.19f, lcdTextPaint)
                }
                else -> {
                    drawHomeRoomWithLivingPetAndChest(canvas, now, insetBottom = 0f)
                }
            }
            lcdInnerRoomRect.set(savedInnerRoomRect)
        }

        drawGlassSheen(canvas, miniLcdRect)

        // 5. VELO DE DIFUMINADO / REFRACCIÓN BAJO CARCASA CRISTAL TRANSLÚCIDA
        // Como el microchip tiene mayor relieve que la PCB pero sigue dentro del plástico transparente,
        // recibe un barniz esmerilado suave del color de la carcasa para que el texto sea tipo "Easter Egg".
        if (!isClassicMonitor && crystalTintColor != null) {
            val tr = Color.red(crystalTintColor)
            val tg = Color.green(crystalTintColor)
            val tb = Color.blue(crystalTintColor)
            // Velo esmerilado sobre todo el microchip y patillas soldadas para integrarlo bajo la carcasa translúcida
            miniVmuFramePaint.style = Paint.Style.FILL
            miniVmuFramePaint.color = Color.argb(86, tr, tg, tb)
            canvas.drawRoundRect(bounds, corner, corner, miniVmuFramePaint)
            // Neblina lechosa interna de difusión óptica (suaviza el contraste como visto a través de acrílico)
            miniVmuFramePaint.color = Color.argb(44, (tr + 255) / 2, (tg + 255) / 2, (tb + 255) / 2)
            canvas.drawRoundRect(miniLcdRect, lcdCorner, lcdCorner, miniVmuFramePaint)
        }

        if (needLayer) canvas.restoreToCount(saveCount)
    }

    /**
     * Dibuja la notificación de logro en la parte superior central (Modo Vertical / Portrait),
     * encadenada directamente a `engine.activeAchievement` y `engine.achievementAnimElapsedMs`
     * (el mismo estado que activa el cofre y la marquesina en la pantalla LCD del Mini-VMU).
     * Queda estrictamente centrada entre los botones izquierdos y derechos de la barra superior.
     */
    fun drawTopPortraitAchievementBanner(canvas: Canvas, screenW: Float, screenH: Float) {
        // Soporta modo Vertical y Horizontal (siempre arriba al centro)
        val activeAch = engine.activeAchievement ?: return
        val elapsed = engine.achievementAnimElapsedMs
        val totalDur = engine.achievementTotalDurationMs

        val density = context.resources.displayMetrics.density
        val enterDur = 340f
        val exitStart = (totalDur - 380L).toFloat()

        val progress: Float = when {
            elapsed < enterDur -> (elapsed / enterDur).coerceIn(0f, 1f)
            elapsed > exitStart -> ((totalDur - elapsed).toFloat() / 380f).coerceIn(0f, 1f)
            else -> 1f
        }
        // Curva suave ease-out
        val smooth = 1f - (1f - progress) * (1f - progress)

        // Espacio central seguro de la barra superior (sin tocar botones izquierdos ni derechos)
        val safeLeft = screenW * 0.23f
        val safeRight = screenW * 0.77f
        val maxBannerW = (safeRight - safeLeft).coerceAtLeast(120f * density)

        val bannerH = 28f * density
        val titleSize = 11f * density
        val ptsSize = 10.5f * density
        val medalRadius = 9.5f * density
        val padH = 10f * density

        val ptsStr = " +${activeAch.points}P"
        val titleStr = activeAch.title

        topBannerTextPaint.textSize = ptsSize
        val ptsW = topBannerTextPaint.measureText(ptsStr)

        topBannerTextPaint.textSize = titleSize
        val rawTitleW = topBannerTextPaint.measureText(titleStr)

        val iconAreaW = medalRadius * 2f + 6f * density
        val desiredW = padH * 2f + iconAreaW + rawTitleW + ptsW
        val actualBannerW = desiredW.coerceIn(135f * density, maxBannerW)

        val cx = screenW * 0.5f
        val baseTop = 6f * density
        val slideOffsetY = -bannerH * 1.35f * (1f - smooth)
        val topY = baseTop + slideOffsetY

        topBannerRect.set(
            cx - actualBannerW * 0.5f,
            topY,
            cx + actualBannerW * 0.5f,
            topY + bannerH
        )

        val alphaInt = (smooth * 255f).toInt().coerceIn(0, 255)
        if (alphaInt <= 4) return

        val save = canvas.save()

        // Fondo semi-traslúcido tipo píldora con borde dorado
        val cornerR = bannerH * 0.5f
        topBannerBgPaint.color = Color.argb((alphaInt * 0.84f).toInt(), 18, 22, 34)
        canvas.drawRoundRect(topBannerRect, cornerR, cornerR, topBannerBgPaint)

        topBannerStrokePaint.strokeWidth = max(1.2f, 1.3f * density)
        topBannerStrokePaint.color = Color.argb((alphaInt * 0.85f).toInt(), 255, 215, 0)
        canvas.drawRoundRect(topBannerRect, cornerR, cornerR, topBannerStrokePaint)

        // Medalla dorada con mini-trofeo a la izquierda
        val medalCx = topBannerRect.left + padH + medalRadius
        val medalCy = topBannerRect.centerY()

        topBannerBgPaint.color = Color.argb(alphaInt, 255, 193, 7)
        canvas.drawCircle(medalCx, medalCy, medalRadius, topBannerBgPaint)

        topBannerStrokePaint.strokeWidth = max(1f, 1f * density)
        topBannerStrokePaint.color = Color.argb(alphaInt, 255, 240, 150)
        canvas.drawCircle(medalCx, medalCy, medalRadius * 0.82f, topBannerStrokePaint)

        // Dibujar el trofeo pixel-art 16x16 dentro de la medalla
        val trophySize = medalRadius * 1.35f
        val prevPixelColor = lcdPixelOnPaint.color
        val prevPixelAlpha = lcdPixelOnPaint.alpha
        lcdPixelOnPaint.color = Color.argb(alphaInt, 38, 26, 8)
        drawBitmap16x16(
            canvas = canvas,
            rows = TamaSpriteCatalog.SPRITE_TROPHY_CUP,
            left = medalCx - trophySize * 0.5f,
            top = medalCy - trophySize * 0.48f,
            size = trophySize,
            drawGhostGrid = false
        )
        lcdPixelOnPaint.color = prevPixelColor
        lcdPixelOnPaint.alpha = prevPixelAlpha

        // Puntos a la derecha (+XXP)
        topBannerTextPaint.textSize = ptsSize
        topBannerTextPaint.color = Color.argb(alphaInt, 0, 229, 255)
        topBannerTextPaint.textAlign = Paint.Align.RIGHT
        val fmPts = topBannerTextPaint.fontMetrics
        val ptsBaseline = topBannerRect.centerY() - (fmPts.ascent + fmPts.descent) * 0.5f
        val ptsRightX = topBannerRect.right - padH
        canvas.drawText(ptsStr, ptsRightX, ptsBaseline, topBannerTextPaint)

        // Título del logro en el espacio central (con marquesina suave si es largo)
        val textLeft = medalCx + medalRadius + 6f * density
        val textRight = (ptsRightX - ptsW - 4f * density).coerceAtLeast(textLeft + 10f)
        topBannerTextClipRect.set(textLeft, topBannerRect.top, textRight, topBannerRect.bottom)

        val clipSave = canvas.save()
        canvas.clipRect(topBannerTextClipRect)

        topBannerTextPaint.textSize = titleSize
        topBannerTextPaint.color = Color.argb(alphaInt, 255, 215, 0)
        topBannerTextPaint.textAlign = Paint.Align.LEFT
        val fmTitle = topBannerTextPaint.fontMetrics
        val titleBaseline = topBannerRect.centerY() - (fmTitle.ascent + fmTitle.descent) * 0.5f
        val availTitleW = topBannerTextClipRect.width()

        if (rawTitleW <= availTitleW) {
            canvas.drawText(titleStr, textLeft, titleBaseline, topBannerTextPaint)
        } else {
            val loopStr = "$titleStr   •   "
            val loopW = topBannerTextPaint.measureText(loopStr).coerceAtLeast(1f)
            val scrollSpeed = 38f * density
            val scrollPx = ((elapsed / 1000f) * scrollSpeed) % loopW
            val startX = textLeft - scrollPx
            canvas.drawText(loopStr, startX, titleBaseline, topBannerTextPaint)
            if (startX + loopW < textRight) {
                canvas.drawText(loopStr, startX + loopW, titleBaseline, topBannerTextPaint)
            }
        }

        canvas.restoreToCount(clipSave)
        canvas.restoreToCount(save)
    }


    fun draw(canvas: Canvas) {
        if (shellBounds.isEmpty) return

        val now = System.currentTimeMillis()
        engine.update(now)

        canvas.drawArc(irDomeRect, 180f, 180f, true, irWindowPaint)
        canvas.drawPath(shellPath, shellBodyPaint)
        canvas.drawPath(shellPath, shellStrokePaint)
        drawShellDecorations(canvas, now)

        canvas.drawPath(jaggedFramePath, jaggedBezelPaint)
        canvas.drawPath(jaggedFramePath, jaggedBezelStrokePaint)

        val cornerR = lcdOuterRect.width() * 0.06f
        canvas.drawRoundRect(lcdOuterRect, cornerR, cornerR, lcdBackPaint)
        canvas.drawRoundRect(lcdOuterRect, cornerR, cornerR, iconPaint)

        drawTenStatusIcons(canvas)
        drawLcdScreenContent(canvas, now)
        drawPhysicalButtons(canvas)
        drawSideActionButtons(canvas)
    }

    private fun drawLeftAntenna(canvas: Canvas) {
        val h = shellBounds.height()
        val stemLeft = antennaCapRect.left + antennaCapRect.width() * 0.12f
        val stemRight = antennaCapRect.right - antennaCapRect.width() * 0.12f
        val stemTop = antennaCapRect.centerY()
        val stemBottom = shellBounds.top + h * 0.28f
        canvas.drawRect(stemLeft, stemTop, stemRight, stemBottom, shellBodyPaint)
        canvas.drawRect(stemLeft, stemTop, stemRight, stemBottom, shellStrokePaint)

        canvas.drawArc(antennaCapRect, 180f, 180f, true, antennaPaint)
        canvas.drawRect(
            antennaCapRect.left,
            antennaCapRect.centerY(),
            antennaCapRect.right,
            antennaCapRect.bottom,
            antennaPaint
        )
    }

    private fun drawShellDecorations(canvas: Canvas, nowMs: Long) {
        val cx = shellBounds.centerX()
        val top = shellBounds.top
        val w = shellBounds.width()
        val h = shellBounds.height()

        // 1. Asa superior metálica de televisor retro portátil
        tvHandlePaint.strokeWidth = max(2.5f, w * 0.018f)
        val handleW = w * 0.28f
        val handleH = h * 0.035f
        val handleRect = RectF(cx - handleW * 0.5f, top + h * 0.022f, cx + handleW * 0.5f, top + h * 0.022f + handleH)
        canvas.drawRoundRect(handleRect, handleH * 0.5f, handleH * 0.5f, tvHandlePaint)

        // 2. Letrero de la marca: "SUPER FRANK" con colores SF y "EMULATION"
        val textY1 = top + h * 0.178f
        val textY2 = top + h * 0.228f

        logoTextPaint.textSize = w * 0.052f
        logoTextPaint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

        val strSuper = "SUPER "
        val strFrank = "FRANK"
        val wSuper = logoTextPaint.measureText(strSuper)
        val wFrank = logoTextPaint.measureText(strFrank)
        val totalW1 = wSuper + wFrank
        var curX = cx - totalW1 * 0.5f

        logoTextPaint.textAlign = Paint.Align.LEFT
        logoTextPaint.setShadowLayer(2f, 0f, 1.2f, Color.argb(160, 40, 50, 60))

        logoTextPaint.color = Color.parseColor("#FF3E24") // Rojo/naranja de la 'S'
        canvas.drawText(strSuper, curX, textY1, logoTextPaint)
        curX += wSuper

        logoTextPaint.color = Color.parseColor("#00B4FF") // Azul/cian de la 'F'
        canvas.drawText(strFrank, curX, textY1, logoTextPaint)

        // Línea 2: EMULATION en blanco perlado
        logoTextPaint.textSize = w * 0.038f
        logoTextPaint.color = Color.rgb(238, 242, 246)
        logoTextPaint.textAlign = Paint.Align.CENTER
        canvas.drawText("EMULATION", cx, textY2, logoTextPaint)
        logoTextPaint.clearShadowLayer()

        // 3. Rejilla de altavoz retro en la esquina inferior derecha
        tvGrillPaint.strokeWidth = max(2f, w * 0.012f)
        val grillStartX = shellBounds.right - w * 0.18f
        val grillY = top + h * 0.835f
        val grillSpacing = h * 0.016f
        for (g in 0 until 3) {
            val gy = grillY + g * grillSpacing
            canvas.drawLine(grillStartX, gy, grillStartX + w * 0.08f, gy, tvGrillPaint)
        }

        // 4. LED de notificación en retro TV
        val ledActive = engine.needsAttention || engine.activeAchievement != null || engine.isPreSpeechAlertActive
        if (ledActive && ((nowMs / 160L) % 2L == 0L)) {
            decoPaint.color = if (engine.activeAchievement != null) {
                Color.rgb(255, 215, 0) // LED Dorado para Logro RetroAchievements
            } else {
                Color.rgb(255, 50, 40) // LED Rojo para Alerta de Mascota
            }
            canvas.drawCircle(cx - w * 0.32f, top + h * 0.19f, w * 0.024f, decoPaint)
        }
    }

    private fun drawDecoGem(canvas: Canvas, x: Float, y: Float, radius: Float, color: Int) {
        decoPaint.color = color
        starPath.reset()
        for (i in 0 until 8) {
            val r = if (i % 2 == 0) radius else radius * 0.48f
            val angle = i * (Math.PI / 4.0)
            val px = x + (cos(angle) * r).toFloat()
            val py = y + (sin(angle) * r).toFloat()
            if (i == 0) starPath.moveTo(px, py) else starPath.lineTo(px, py)
        }
        starPath.close()
        canvas.drawPath(starPath, decoPaint)
    }

    private fun drawSixPixelArtIcons(canvas: Canvas) {
        val barH = lcdOuterRect.height() * 0.18f
        val topCellW = lcdOuterRect.width() / 4f
        val botCellW = lcdOuterRect.width() / 2f
        val criticalIdx = engine.criticalAlertIconIndex
        val savedColor = lcdPixelOnPaint.color

        for (i in 0 until 6) {
            val isTop = i < 4
            val cellW = if (isTop) topCellW else botCellW
            val col = if (isTop) i else (i - 4)
            val cx = lcdOuterRect.left + col * cellW + cellW * 0.5f
            val cy = if (isTop) {
                lcdOuterRect.top + barH * 0.52f
            } else {
                lcdOuterRect.bottom - barH * 0.52f
            }
            val iconSize = min(cellW * 0.68f, barH * 0.78f)
            val r = iconSize * 0.62f

            val isSelected = engine.selectedIconIndex == i
            val isCriticalAlert = (criticalIdx == i)
            val isTrophyAlert = (i == 5 && engine.activeAchievement != null)

            if (isCriticalAlert) {
                canvas.drawCircle(cx, cy, r * 1.18f, iconActiveRedPaint)
            } else if (isTrophyAlert) {
                canvas.drawCircle(cx, cy, r * 1.18f, iconGoldPaint)
            } else if (isSelected) {
                canvas.drawCircle(cx, cy, r * 1.18f, iconActiveBgPaint)
            }

            lcdPixelOnPaint.color = if (isCriticalAlert) Color.WHITE else Color.rgb(28, 25, 20)
            drawBitmap16x16(
                canvas = canvas,
                rows = TamaSpriteCatalog.MENU_ICONS_6[i],
                left = cx - iconSize * 0.5f,
                top = cy - iconSize * 0.46f,
                size = iconSize,
                drawGhostGrid = false
            )
        }
        lcdPixelOnPaint.color = savedColor
    }

    private fun drawTenStatusIcons(canvas: Canvas) {
        drawSixPixelArtIcons(canvas)
        if (true) return
        val cols = 5
        val cellW = lcdOuterRect.width() / cols
        val barH = lcdOuterRect.height() * 0.17f
        val bmp = iconsBitmap

        for (i in 0 until 10) {
            val col = i % 5
            val isTop = i < 5
            val cx = lcdOuterRect.left + col * cellW + cellW * 0.5f
            val cy = if (isTop) {
                lcdOuterRect.top + barH * 0.55f
            } else {
                lcdOuterRect.bottom - barH * 0.55f
            }
            val r = min(cellW, barH) * 0.38f

            val isSelected = engine.selectedIconIndex == i
            val isAttentionAlert = (i == 5 && engine.needsAttention)
            val isTrophyAlert = (i == 4 && engine.activeAchievement != null) || (i == 9 && engine.activeAchievement != null)

            // Dibuja el fondo resaltado:
            // - Si es la alerta de atención (ícono 5 / Pacman gritando), se ilumina en ROJO brillante
            // - Si es un logro desbloqueado, se ilumina en DORADO
            // - Si está seleccionado por el usuario, se ilumina en ÁMBAR tradicional
            if (isAttentionAlert) {
                canvas.drawCircle(cx, cy, r * 1.30f, iconActiveRedPaint)
            } else if (isTrophyAlert) {
                canvas.drawCircle(cx, cy, r * 1.30f, iconGoldPaint)
            } else if (isSelected) {
                canvas.drawCircle(cx, cy, r * 1.30f, iconActiveBgPaint)
            }

            if (bmp != null) {
                val sheetRow = if (i < 5) 0 else 1
                val sheetCol = i % 5
                iconSrcRect.set(sheetCol * 100, sheetRow * 100, (sheetCol + 1) * 100, (sheetRow + 1) * 100)
                iconDstRect.set(cx - r, cy - r, cx + r, cy + r)

                // Filtro de color: en fondo rojo usa blanco puro de alto contraste; en reposo usa verde LCD oscuro
                iconBitmapPaint.colorFilter = if (isAttentionAlert) iconAlertFilter else iconNormalFilter
                canvas.drawBitmap(bmp, iconSrcRect, iconDstRect, iconBitmapPaint)
            }
        }
    }

    private fun drawLcdScreenContent(canvas: Canvas, nowMs: Long) {
        // 1. Capa Fondo: Habitación 3D en perspectiva
        canvas.drawRect(lcdInnerRoomRect, lcdRoomWallPaint)

        val insetX = lcdInnerRoomRect.width() * 0.16f
        val insetBottom = lcdInnerRoomRect.height() * 0.18f

        roomPerspectivePath.reset()
        roomPerspectivePath.moveTo(lcdInnerRoomRect.left, lcdInnerRoomRect.top)
        roomPerspectivePath.lineTo(lcdInnerRoomRect.right, lcdInnerRoomRect.top)
        roomPerspectivePath.lineTo(lcdInnerRoomRect.right - insetX, lcdInnerRoomRect.bottom - insetBottom)
        roomPerspectivePath.lineTo(lcdInnerRoomRect.left + insetX, lcdInnerRoomRect.bottom - insetBottom)
        roomPerspectivePath.close()
        canvas.drawPath(roomPerspectivePath, lcdRoomFloorPaint)

        if (!engine.lightsOn && engine.activeAchievement == null) {
            lcdPixelOnPaint.alpha = 180
            canvas.drawRect(lcdInnerRoomRect, lcdPixelOnPaint)
            lcdPixelOnPaint.alpha = 255
            lcdTextPaint.color = Color.rgb(236, 232, 214)
            lcdTextPaint.textSize = lcdInnerRoomRect.height() * 0.16f
            canvas.drawText(
                "Zzz...",
                lcdInnerRoomRect.centerX() - lcdInnerRoomRect.width() * 0.22f,
                lcdInnerRoomRect.centerY(),
                lcdTextPaint
            )
            lcdTextPaint.color = Color.rgb(28, 25, 20)
            return
        }

        val slowToggle = ((nowMs / 500L) % 2L) == 1L

        when (engine.screenMode) {
            TamaScreenMode.HOME_ROOM -> {
                drawHomeRoomWithLivingPetAndChest(canvas, nowMs, insetBottom)
            }

            TamaScreenMode.STATUS_MENU -> {
                lcdTextPaint.textSize = lcdInnerRoomRect.height() * 0.135f
                val startX = lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.08f
                var y = lcdInnerRoomRect.top + lcdInnerRoomRect.height() * 0.22f
                val stepY = lcdInnerRoomRect.height() * 0.19f

                when (engine.subMenuIndex) {
                    0 -> {
                        canvas.drawText("VIDA: ${"♥".repeat(engine.healthHearts)}${"·".repeat(4 - engine.healthHearts)}", startX, y, lcdTextPaint)
                        y += stepY
                        canvas.drawText("HGR : ${"♥".repeat(engine.hunger)}${"·".repeat(4 - engine.hunger)}", startX, y, lcdTextPaint)
                        y += stepY
                        canvas.drawText("HAP : ${"♥".repeat(engine.happiness)}${"·".repeat(4 - engine.happiness)}", startX, y, lcdTextPaint)
                        y += stepY
                        canvas.drawText("ENR : [${engine.energyPercent}%]", startX, y, lcdTextPaint)
                    }
                    1 -> {
                        canvas.drawText("LOGROS: ${engine.totalAchievementsUnlocked}", startX, y, lcdTextPaint)
                        y += stepY
                        canvas.drawText("PESO:${engine.weightGrams}g ED:${engine.ageDays}", startX, y, lcdTextPaint)
                        y += stepY
                        canvas.drawText("FELICIDAD: ${engine.happiness * 25}%", startX, y, lcdTextPaint)
                        y += stepY
                        canvas.drawText("SCORE: ${engine.calculateGamerScore()}", startX, y, lcdTextPaint)
                        if (false) {
                        y += stepY
                        canvas.drawText("WGT: ${engine.weightGrams} G", startX, y, lcdTextPaint)
                        y += stepY
                        canvas.drawText("BITS: ${engine.gotchiPoints}", startX, y, lcdTextPaint)
                        y += stepY
                        canvas.drawText("TROPHIES: ${engine.totalAchievementsUnlocked}", startX, y, lcdTextPaint)
                        }
                    }
                    else -> {
                        canvas.drawText("SCORE:${engine.calculateGamerScore()}", startX, y, lcdTextPaint)
                        y += stepY
                        canvas.drawText("RNK:${engine.gamerRankTitle}", startX, y, lcdTextPaint)
                        y += stepY
                        canvas.drawText("PLAY:${engine.activePlayMinutes}m C:${engine.careActionsCompleted}", startX, y, lcdTextPaint)
                        y += stepY
                        canvas.drawText("[B]PAG [C]SALIR", startX, y, lcdTextPaint)
                        if (false) {
                        val unlockedCount = Integer.bitCount(engine.unlockedMask)
                        canvas.drawText("DEX: $unlockedCount/20", startX, y, lcdTextPaint)
                        y += stepY
                        canvas.drawText("STATE: ${engine.currentLiveReaction.name.take(6)}", startX, y, lcdTextPaint)
                        y += stepY
                        canvas.drawText("[B] NEXT", startX, y, lcdTextPaint)
                        y += stepY
                        canvas.drawText("[C] EXIT", startX, y, lcdTextPaint)
                        }
                    }
                }
            }

            TamaScreenMode.FEED_MENU -> {
                lcdTextPaint.textSize = lcdInnerRoomRect.height() * 0.15f
                val startX = lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.10f
                val y1 = lcdInnerRoomRect.top + lcdInnerRoomRect.height() * 0.35f
                val y2 = lcdInnerRoomRect.top + lcdInnerRoomRect.height() * 0.68f
                canvas.drawText(if (engine.subMenuIndex == 0) "> COMER" else "  COMER", startX, y1, lcdTextPaint)
                canvas.drawText(if (engine.subMenuIndex == 1) "> BEBER" else "  BEBER", startX, y2, lcdTextPaint)
                val previewSprite = if (engine.subMenuIndex == 0) TamaSpriteCatalog.SPRITE_MEAL else TamaSpriteCatalog.SPRITE_DRINK
                val pSize = lcdInnerRoomRect.height() * 0.42f
                drawBitmap16x16(
                    canvas = canvas,
                    rows = previewSprite,
                    left = lcdInnerRoomRect.right - pSize * 1.15f,
                    top = lcdInnerRoomRect.centerY() - pSize * 0.45f,
                    size = pSize,
                    drawGhostGrid = false
                )
                if (false)
                canvas.drawText(if (engine.subMenuIndex == 1) "> SNACK" else "  SNACK", startX, y2, lcdTextPaint)
            }

            TamaScreenMode.EATING_ANIM -> {
                val spriteSize = lcdInnerRoomRect.width() * 0.44f
                val baseY = lcdInnerRoomRect.bottom - insetBottom - spriteSize * 0.85f
                val foodSprite = if (engine.subMenuIndex == 0) {
                    TamaSpriteCatalog.SPRITE_MEAL
                } else {
                    TamaSpriteCatalog.SPRITE_DRINK
                }
                if (slowToggle) {
                    drawBitmap16x16(
                        canvas = canvas,
                        rows = foodSprite,
                        left = lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.08f,
                        top = baseY,
                        size = spriteSize * 0.85f
                    )
                }
                drawBitmap16x16(
                    canvas = canvas,
                    rows = engine.currentSpecies.happyFrame,
                    left = lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.46f,
                    top = baseY,
                    size = spriteSize
                )
            }

            TamaScreenMode.CONNECT_CHEST -> {
                val spriteSize = lcdInnerRoomRect.width() * 0.44f
                val baseY = lcdInnerRoomRect.bottom - insetBottom - spriteSize * 0.85f
                drawBitmap16x16(
                    canvas = canvas,
                    rows = TamaSpriteCatalog.CHEST_OPEN,
                    left = lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.05f,
                    top = baseY,
                    size = spriteSize
                )
                drawBitmap16x16(
                    canvas = canvas,
                    rows = engine.currentSpecies.happyFrame,
                    left = lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.48f,
                    top = baseY,
                    size = spriteSize
                )
                lcdTextPaint.textSize = lcdInnerRoomRect.height() * 0.14f
                canvas.drawText(
                    engine.chestRewardText,
                    lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.12f,
                    lcdInnerRoomRect.top + lcdInnerRoomRect.height() * 0.22f,
                    lcdTextPaint
                )
            }

            TamaScreenMode.BOOK_DEX -> {
                val preview = TamaSpriteCatalog.ALL_SPECIES[engine.dexPreviewSpeciesId]
                val spriteSize = lcdInnerRoomRect.width() * 0.48f
                drawBitmap16x16(
                    canvas = canvas,
                    rows = if (slowToggle) preview.idleFrame2 else preview.idleFrame1,
                    left = lcdInnerRoomRect.centerX() - spriteSize * 0.5f,
                    top = lcdInnerRoomRect.top + lcdInnerRoomRect.height() * 0.22f,
                    size = spriteSize
                )
                lcdTextPaint.textSize = lcdInnerRoomRect.height() * 0.125f
                canvas.drawText(
                    "#${preview.id + 1}/20 ${preview.name}",
                    lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.06f,
                    lcdInnerRoomRect.top + lcdInnerRoomRect.height() * 0.16f,
                    lcdTextPaint
                )
                canvas.drawText(
                    "[A]NEXT [B]USE",
                    lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.06f,
                    lcdInnerRoomRect.bottom - lcdInnerRoomRect.height() * 0.06f,
                    lcdTextPaint
                )
            }

            TamaScreenMode.MINIGAME -> {
                val laneW = lcdInnerRoomRect.width() / 3f
                val starX = lcdInnerRoomRect.left + engine.minigameStarX * laneW + laneW * 0.35f
                val starY = lcdInnerRoomRect.top + (engine.minigameStarY / 4f) * (lcdInnerRoomRect.height() * 0.65f)
                lcdTextPaint.textSize = lcdInnerRoomRect.height() * 0.16f
                canvas.drawText("★", starX, starY + lcdInnerRoomRect.height() * 0.15f, lcdTextPaint)

                val spriteSize = laneW * 0.95f
                val playerLeft = lcdInnerRoomRect.left + engine.minigamePlayerX * laneW + laneW * 0.02f
                drawBitmap16x16(
                    canvas = canvas,
                    rows = engine.currentSpecies.idleFrame1,
                    left = playerLeft,
                    top = lcdInnerRoomRect.bottom - spriteSize * 1.05f,
                    size = spriteSize
                )
                lcdTextPaint.textSize = lcdInnerRoomRect.height() * 0.12f
                canvas.drawText(
                    "SCORE:${engine.minigameScore}",
                    lcdInnerRoomRect.left + 4f,
                    lcdInnerRoomRect.top + lcdInnerRoomRect.height() * 0.14f,
                    lcdTextPaint
                )
            }

            else -> {
                val spriteSize = lcdInnerRoomRect.width() * 0.44f
                val baseY = lcdInnerRoomRect.bottom - insetBottom - spriteSize * 0.85f
                if (engine.screenMode == TamaScreenMode.MEDICINE_ANIM) {
                    // Cama en reposo mientras recibe medicina
                    val bedRows = if (slowToggle) TamaSpriteCatalog.SPRITE_BED_SICK_1 else TamaSpriteCatalog.SPRITE_BED_SICK_2
                    drawBitmap16x16(
                        canvas = canvas,
                        rows = bedRows,
                        left = lcdInnerRoomRect.centerX() - spriteSize * 0.5f,
                        top = baseY,
                        size = spriteSize
                    )
                    // Gotero / Cuchara de medicina flotando encima
                    drawBitmap16x16(
                        canvas = canvas,
                        rows = TamaSpriteCatalog.SPRITE_MEDICINE_SPOON,
                        left = lcdInnerRoomRect.centerX() - spriteSize * 0.15f,
                        top = baseY - spriteSize * 0.45f,
                        size = spriteSize * 0.65f,
                        drawGhostGrid = false
                    )
                    lcdTextPaint.textSize = lcdInnerRoomRect.height() * 0.14f
                    canvas.drawText("♥ SANANDO...", lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.12f, lcdInnerRoomRect.top + lcdInnerRoomRect.height() * 0.22f, lcdTextPaint)
                } else if (engine.screenMode == TamaScreenMode.BATH_ANIM) {
                    val actionIcon = TamaSpriteCatalog.ICON_BATH_16
                    if (slowToggle) {
                        drawBitmap16x16(
                            canvas = canvas,
                            rows = actionIcon,
                            left = lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.08f,
                            top = baseY,
                            size = spriteSize * 0.82f,
                            drawGhostGrid = false
                        )
                    }
                    drawBitmap16x16(
                        canvas = canvas,
                        rows = engine.currentSpecies.happyFrame,
                        left = lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.46f,
                        top = baseY,
                        size = spriteSize
                    )
                } else {
                    drawBitmap16x16(
                        canvas = canvas,
                        rows = engine.currentSpecies.happyFrame,
                        left = lcdInnerRoomRect.centerX() - spriteSize * 0.5f,
                        top = lcdInnerRoomRect.centerY() - spriteSize * 0.45f,
                        size = spriteSize
                    )
                }
                if (false)
                drawBitmap16x16(
                    canvas = canvas,
                    rows = engine.currentSpecies.happyFrame,
                    left = lcdInnerRoomRect.centerX() - spriteSize * 0.5f,
                    top = lcdInnerRoomRect.centerY() - spriteSize * 0.45f,
                    size = spriteSize
                )
            }
        }
    }

    // ------------------------------------------------------------------------
    // RENDERIZADO DE LAS 5 CAPAS EN `HOME_ROOM` + COFRE DE TROFEOS (PRIORIDAD #1)
    // ------------------------------------------------------------------------

    private fun drawHomeRoomWithLivingPetAndChest(
        canvas: Canvas,
        nowMs: Long,
        insetBottom: Float
    ) {
        val species = engine.currentSpecies
        val reaction = engine.currentLiveReaction
        val spriteSize = lcdInnerRoomRect.width() * 0.44f
        val baseY = lcdInnerRoomRect.bottom - insetBottom - spriteSize * 0.85f
        val chestLeft = lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.05f
        val petBaseLeft = lcdInnerRoomRect.left + lcdInnerRoomRect.width() * 0.48f

        // ====================================================================
        // A. LADO IZQUIERDO: COFRE DE TROFEOS (PRIORIDAD #1) O PROP CONTEXTUAL 16x16
        // ====================================================================
        if (reaction == LiveReactionState.ACHIEVEMENT_CHEST_TADA) {
            val elapsed = engine.achievementAnimElapsedMs
            when {
                elapsed < 700L -> {
                    // Fase 1 (0..700 ms): El cofre cerrado tiembla de un lado a otro con destellos
                    val shakeOffset = if (((elapsed / 70L) % 2L) == 0L) -spriteSize * 0.05f else spriteSize * 0.05f
                    drawBitmap16x16(
                        canvas = canvas,
                        rows = TamaSpriteCatalog.CHEST_SHAKING,
                        left = chestLeft + shakeOffset,
                        top = baseY,
                        size = spriteSize
                    )
                }
                else -> {
                    // Fase 2 y 3 (700..4600 ms): El cofre se abre de golpe y el Trofeo emerge hacia arriba
                    drawBitmap16x16(
                        canvas = canvas,
                        rows = TamaSpriteCatalog.CHEST_OPEN,
                        left = chestLeft,
                        top = baseY + spriteSize * 0.06f,
                        size = spriteSize
                    )
                    // Progreso de elevación del trofeo saliendo desde adentro del cofre (700..1900 ms)
                    // Se limita por arriba justo debajo del banner LCD para que jamás invada el texto del logro
                    val riseProgress = ((elapsed - 700L).toFloat() / 1_100f).coerceIn(0f, 1f)
                    val bobOffset = if (riseProgress >= 1f && ((nowMs / 220L) % 2L == 0L)) {
                        -spriteSize * 0.04f
                    } else 0f
                    val minTrophyTop = lcdInnerRoomRect.top + lcdInnerRoomRect.height() * 0.25f + 1f
                    val rawTrophyTop = (baseY - spriteSize * 0.06f) - (spriteSize * 0.44f * riseProgress) + bobOffset
                    val trophyTop = max(minTrophyTop, rawTrophyTop)

                    drawBitmap16x16(
                        canvas = canvas,
                        rows = TamaSpriteCatalog.SPRITE_TROPHY_CUP,
                        left = chestLeft + spriteSize * 0.06f,
                        top = trophyTop,
                        size = spriteSize * 0.84f,
                        drawGhostGrid = false
                    )
                }
            }
        } else {
            val altPropTick = ((nowMs / 260L) % 2L) == 0L
            val leftPropRows: IntArray = when {
                reaction == LiveReactionState.SAVE_STATE_SNAPSHOT -> {
                    if (engine.saveStateSnapRemainingMs > 1_050L) {
                        TamaSpriteCatalog.SPRITE_CAMERA_FLASH_1
                    } else {
                        TamaSpriteCatalog.SPRITE_POLAROID_PHOTO
                    }
                }
                reaction == LiveReactionState.REWIND_MOONWALK -> {
                    if (((nowMs / 120L) % 2L) == 0L) {
                        TamaSpriteCatalog.SPRITE_REWIND_TAPE_1
                    } else {
                        TamaSpriteCatalog.SPRITE_REWIND_TAPE_2
                    }
                }
                reaction == LiveReactionState.GAME_RESET_COMFORT -> {
                    if (altPropTick) {
                        TamaSpriteCatalog.SPRITE_WHITE_FLAG_1
                    } else {
                        TamaSpriteCatalog.SPRITE_WHITE_FLAG_2
                    }
                }
                reaction == LiveReactionState.GAME_PAUSED_POPCORN -> {
                    if (engine.pauseUseBinocularsVariant) {
                        TamaSpriteCatalog.SPRITE_BINOCULARS
                    } else {
                        TamaSpriteCatalog.SPRITE_POPCORN_BUCKET
                    }
                }
                reaction == LiveReactionState.LINK_CABLE_WAVE -> {
                    if (altPropTick) {
                        TamaSpriteCatalog.SPRITE_LINK_ANTENNA_1
                    } else {
                        TamaSpriteCatalog.SPRITE_LINK_ANTENNA_2
                    }
                }
                engine.sunglassesEquipped && engine.useBeachUmbrellaVariant -> {
                    if (((nowMs / 420L) % 2L) == 0L) {
                        TamaSpriteCatalog.SPRITE_BEACH_UMBRELLA_1
                    } else {
                        TamaSpriteCatalog.SPRITE_BEACH_UMBRELLA_2
                    }
                }
                engine.darkRoomLantern -> {
                    if (altPropTick) {
                        TamaSpriteCatalog.SPRITE_NIGHT_LANTERN_1
                    } else {
                        TamaSpriteCatalog.SPRITE_NIGHT_LANTERN_2
                    }
                }
                reaction == LiveReactionState.CARTRIDGE_SNACK ||
                    (reaction == LiveReactionState.NORMAL_IDLE && engine.currentFidget == IdleFidgetType.CARTRIDGE_SNACK) -> {
                    if (altPropTick) {
                        TamaSpriteCatalog.SPRITE_GB_CARTRIDGE_1
                    } else {
                        TamaSpriteCatalog.SPRITE_GB_CARTRIDGE_2
                    }
                }
                reaction == LiveReactionState.NORMAL_IDLE && engine.currentFidget == IdleFidgetType.MORNING_COFFEE -> {
                    if (altPropTick) {
                        TamaSpriteCatalog.SPRITE_MORNING_COFFEE_1
                    } else {
                        TamaSpriteCatalog.SPRITE_MORNING_COFFEE_2
                    }
                }
                else -> TamaSpriteCatalog.CHEST_CLOSED
            }
            drawBitmap16x16(
                canvas = canvas,
                rows = leftPropRows,
                left = chestLeft,
                top = baseY,
                size = spriteSize
            )
        }

        // ====================================================================
        // B. CAPA 2 (EFECTOS DE SUELO): NUBECITA DE POLVO EN CARRERA O TURBO
        // ====================================================================
        if (reaction == LiveReactionState.SPRINTING || reaction == LiveReactionState.FAST_FORWARD_TURBO) {
            val dustPeriod = if (reaction == LiveReactionState.FAST_FORWARD_TURBO) 75L else 140L
            val dustFrame = if (((nowMs / dustPeriod) % 2L) == 0L) {
                TamaSpriteCatalog.LAYER_DUST_1
            } else {
                TamaSpriteCatalog.LAYER_DUST_2
            }
            val runningLeft = engine.heldDirectionX < 0
            // Si corre hacia la derecha, el polvo sale detrás (a su izquierda); si corre a la izquierda, sale a su derecha
            val dustLeft = if (runningLeft) {
                petBaseLeft + spriteSize * 0.36f
            } else {
                petBaseLeft - spriteSize * 0.36f
            }
            drawBitmap16x16(
                canvas = canvas,
                rows = dustFrame,
                left = dustLeft,
                top = baseY + spriteSize * 0.05f,
                size = spriteSize * 0.90f,
                flipHorizontal = runningLeft,
                drawGhostGrid = false
            )
        }

        // ====================================================================
        // C. CAPA 3 + 4 + 5: COMPOSICIÓN BITWISE DE MASCOTA + ACCESORIOS + AIRE
        // ====================================================================
        val basePetRows: IntArray
        var flipPetHorizontal = false
        var petOffsetX = 0f
        var petOffsetY = 0f
        var airOverlayRows: IntArray? = null

        when (reaction) {
            LiveReactionState.ACHIEVEMENT_CHEST_TADA -> {
                val fastBounce = ((nowMs / 180L) % 2L) == 0L
                basePetRows = if (fastBounce) species.happyFrame else species.idleFrame1
                if (fastBounce) petOffsetY = -spriteSize * 0.08f
                airOverlayRows = if (fastBounce) {
                    TamaSpriteCatalog.LAYER_VICTORY_CONFETTI_1
                } else {
                    TamaSpriteCatalog.LAYER_VICTORY_CONFETTI_2
                }
            }

            LiveReactionState.VICTORY_DANCE -> {
                val danceBeat = ((nowMs / 170L) % 2L) == 0L
                basePetRows = if (danceBeat) species.happyFrame else species.idleFrame2
                if (danceBeat) petOffsetY = -spriteSize * 0.09f
                airOverlayRows = if (danceBeat) {
                    TamaSpriteCatalog.LAYER_VICTORY_CONFETTI_1
                } else {
                    TamaSpriteCatalog.LAYER_VICTORY_CONFETTI_2
                }
            }

            LiveReactionState.GAME_OVER_CRY -> {
                val crySob = ((nowMs / 240L) % 2L) == 0L
                basePetRows = if (crySob) species.curiousSitFrame else species.shiverFrame1
                petOffsetY = if (crySob) spriteSize * 0.04f else spriteSize * 0.02f
                airOverlayRows = if (crySob) {
                    TamaSpriteCatalog.LAYER_GAME_OVER_TEARS_1
                } else {
                    TamaSpriteCatalog.LAYER_GAME_OVER_TEARS_2
                }
            }

            LiveReactionState.CARTRIDGE_SNACK -> {
                val munchTick = ((nowMs / 200L) % 2L) == 0L
                basePetRows = if (munchTick) TamaSpriteCatalog.CARTRIDGE_SNACK_1 else TamaSpriteCatalog.CARTRIDGE_SNACK_2
            }

            LiveReactionState.WAKE_SHOCK -> {
                basePetRows = species.wakeShockFrame
                petOffsetY = -spriteSize * 0.10f
                airOverlayRows = TamaSpriteCatalog.LAYER_WAKE_EXCLAMATION
            }

            LiveReactionState.DIZZY_SHAKE -> {
                val wobbleLeft = ((nowMs / 160L) % 2L) == 0L
                basePetRows = if (wobbleLeft) species.dizzyFrameLeft else species.dizzyFrameRight
                airOverlayRows = if (wobbleLeft) {
                    TamaSpriteCatalog.LAYER_DIZZY_STARS_1
                } else {
                    TamaSpriteCatalog.LAYER_DIZZY_STARS_2
                }
            }

            LiveReactionState.CHARGING_SURGE -> {
                val flash = ((nowMs / 150L) % 2L) == 0L
                basePetRows = if (flash) species.happyFrame else species.idleFrame2
                airOverlayRows = if (flash) {
                    TamaSpriteCatalog.LAYER_LIGHTNING_1
                } else {
                    TamaSpriteCatalog.LAYER_LIGHTNING_2
                }
            }

            LiveReactionState.SAVE_STATE_SNAPSHOT -> {
                val flashPhase = engine.saveStateSnapRemainingMs > 1_100L
                basePetRows = if (flashPhase) species.fourthWallFrame else species.happyFrame
                if (!flashPhase && ((nowMs / 180L) % 2L) == 0L) {
                    petOffsetY = -spriteSize * 0.06f
                }
                airOverlayRows = if (flashPhase) TamaSpriteCatalog.LAYER_LIGHTNING_2 else null
            }

            LiveReactionState.LOAD_STATE_TELEPORT -> {
                val beamPhase = ((nowMs / 95L) % 2L) == 0L
                basePetRows = if (engine.loadStateTeleportRemainingMs > 850L) {
                    species.wakeShockFrame
                } else {
                    species.happyFrame
                }
                airOverlayRows = if (beamPhase) {
                    TamaSpriteCatalog.LAYER_TELEPORT_BEAM_1
                } else {
                    TamaSpriteCatalog.LAYER_TELEPORT_BEAM_2
                }
            }

            LiveReactionState.GAME_RESET_COMFORT -> {
                val waveTick = ((nowMs / 220L) % 2L) == 0L
                basePetRows = if (waveTick) species.fourthWallFrame else species.happyFrame
                petOffsetX = if (waveTick) -spriteSize * 0.03f else spriteSize * 0.03f
            }

            LiveReactionState.REWIND_MOONWALK -> {
                // Caminata Moonwalk en reversa (ciclo inverso 2 -> 1 -> 0)
                val revIndex = (2 - ((nowMs / 100L) % 3L).toInt()).coerceIn(0, 2)
                basePetRows = species.runFramesRight[revIndex]
                petOffsetX = if (((nowMs / 160L) % 2L) == 0L) -spriteSize * 0.05f else spriteSize * 0.02f
                airOverlayRows = if (((nowMs / 130L) % 2L) == 0L) {
                    TamaSpriteCatalog.LAYER_SPEED_LINES_1
                } else {
                    TamaSpriteCatalog.LAYER_SPEED_LINES_2
                }
            }

            LiveReactionState.TOUCH_PETTING_LOVE -> {
                val bounce = ((nowMs / 160L) % 2L) == 0L
                basePetRows = if (bounce) species.happyFrame else species.fourthWallFrame
                if (bounce) petOffsetY = -spriteSize * 0.07f
                airOverlayRows = if (engine.isTouchSwipeHearts) {
                    if (bounce) TamaSpriteCatalog.LAYER_HEARTS_1 else TamaSpriteCatalog.LAYER_HEARTS_2
                } else {
                    if (bounce) TamaSpriteCatalog.LAYER_TICKLE_SPARKS_1 else TamaSpriteCatalog.LAYER_TICKLE_SPARKS_2
                }
            }

            LiveReactionState.BUTTON_MASH_PANIC -> {
                val fastShake = ((nowMs / 100L) % 2L) == 0L
                basePetRows = if (engine.isIntenseMashCoverHead) {
                    species.panicCoverHeadFrame
                } else {
                    species.panicFrame1
                }
                petOffsetX = if (fastShake) -spriteSize * 0.04f else spriteSize * 0.04f
                airOverlayRows = if (fastShake) {
                    TamaSpriteCatalog.LAYER_SWEAT_DROPS_1
                } else {
                    TamaSpriteCatalog.LAYER_SWEAT_DROPS_2
                }
            }

            LiveReactionState.FAST_FORWARD_TURBO -> {
                val turboStride = ((nowMs / 60L) % 3L).toInt()
                basePetRows = species.runFramesRight[turboStride]
                flipPetHorizontal = engine.heldDirectionX < 0
                airOverlayRows = if (((nowMs / 90L) % 2L) == 0L) {
                    TamaSpriteCatalog.LAYER_SPEED_LINES_1
                } else {
                    TamaSpriteCatalog.LAYER_SPEED_LINES_2
                }
            }

            LiveReactionState.SPRINTING -> {
                if (engine.sprintStumbleRemainingMs > 0L) {
                    // Micro-tropiezo cómico ocasional durante carreras largas
                    basePetRows = species.tripStumbleFrame
                    petOffsetY = spriteSize * 0.04f
                    airOverlayRows = TamaSpriteCatalog.LAYER_SWEAT_DROPS_1
                } else {
                    // 3 frames de carrera a 120 ms por frame
                    val strideIndex = ((nowMs / 120L) % 3L).toInt()
                    basePetRows = species.runFramesRight[strideIndex]
                }
                // Si el D-Pad/Stick va hacia la izquierda (-1), aplicamos espejo horizontal automático
                flipPetHorizontal = engine.heldDirectionX < 0
            }

            LiveReactionState.EAR_COVER_LOUD -> {
                basePetRows = species.earCoverFrame
            }

            LiveReactionState.SHIVER_LOW_BAT -> {
                val shiverTick = ((nowMs / 110L) % 2L) == 0L
                basePetRows = if (shiverTick) species.shiverFrame1 else species.shiverFrame2
            }

            LiveReactionState.LINK_CABLE_WAVE -> {
                val wave = ((nowMs / 240L) % 2L) == 0L
                basePetRows = if (wave) species.happyFrame else species.fourthWallFrame
                if (wave) petOffsetY = -spriteSize * 0.05f
            }

            LiveReactionState.GAME_PAUSED_POPCORN -> {
                val munch = ((nowMs / 340L) % 2L) == 0L
                basePetRows = if (engine.pauseUseBinocularsVariant) {
                    if (munch) species.fourthWallFrame else species.curiousSitFrame
                } else {
                    if (munch) species.curiousSitFrame else species.idleFrame2
                }
            }

            LiveReactionState.LIGHT_NAP_AFK -> {
                val slowBreath = ((nowMs / 700L) % 2L) == 0L
                basePetRows = if (slowBreath) species.napFrame1 else species.napFrame2
                airOverlayRows = if (slowBreath) {
                    TamaSpriteCatalog.LAYER_ZZZ_1
                } else {
                    TamaSpriteCatalog.LAYER_ZZZ_2
                }
            }

            LiveReactionState.HEADBOB_MUSIC -> {
                // Movimiento rítmico de cabeza (headbobbing a 400 ms)
                val beat = ((nowMs / 400L) % 2L) == 0L
                basePetRows = if (beat) species.idleFrame2 else species.idleFrame1
            }

            LiveReactionState.NORMAL_IDLE -> {
                val slow = ((nowMs / 550L) % 2L) == 0L
                when (engine.currentFidget) {
                    IdleFidgetType.BLINK -> {
                        basePetRows = species.blinkFrame
                    }
                    IdleFidgetType.YAWN_STRETCH -> {
                        basePetRows = species.yawnStretchFrame
                    }
                    IdleFidgetType.TRIP_STUMBLE -> {
                        basePetRows = species.tripStumbleFrame
                        petOffsetY = spriteSize * 0.03f
                    }
                    IdleFidgetType.FOURTH_WALL -> {
                        basePetRows = if (((nowMs / 280L) % 2L) == 0L) species.fourthWallFrame else species.happyFrame
                    }
                    IdleFidgetType.CURIOUS_BUTTERFLY -> {
                        basePetRows = species.curiousSitFrame
                        airOverlayRows = if (((nowMs / 240L) % 2L) == 0L) {
                            TamaSpriteCatalog.LAYER_BUTTERFLY_1
                        } else {
                            TamaSpriteCatalog.LAYER_BUTTERFLY_2
                        }
                    }
                    IdleFidgetType.MORNING_COFFEE -> {
                        basePetRows = if (slow) species.happyFrame else species.idleFrame2
                    }
                    IdleFidgetType.CARTRIDGE_SNACK -> {
                        val munch = ((nowMs / 220L) % 2L) == 0L
                        basePetRows = if (munch) TamaSpriteCatalog.CARTRIDGE_SNACK_1 else TamaSpriteCatalog.CARTRIDGE_SNACK_2
                    }
                    IdleFidgetType.NONE -> {
                        basePetRows = when {
                            engine.isSick -> if (slow) TamaSpriteCatalog.SPRITE_BED_SICK_1 else TamaSpriteCatalog.SPRITE_BED_SICK_2
                            engine.isSleeping -> if (slow) species.napFrame1 else species.napFrame2
                            else -> if (slow) species.idleFrame2 else species.idleFrame1
                        }
                    }
                }
                if (airOverlayRows == null && engine.batteryFullSuperAura) {
                    airOverlayRows = if (slow) TamaSpriteCatalog.LAYER_HEARTS_1 else TamaSpriteCatalog.LAYER_HEARTS_2
                }
            }
        }

        // Composición Bitwise en `composedPetBuffer` (Cero Allocations):
        // 1. Copia el frame postural de la especie (aplicando espejo horizontal si corre a la izquierda)
        // 2. Superpone Lentes de Sol ("Deal with it") si el brillo > 85% y no tocó la variante de Sombrilla
        // 3. Superpone Auriculares si están conectados, o Gorrito de Dormir si juega de madrugada (00:00..05:59)
        // 4. Superpone Efectos de Aire (Zzz, sudor, chispas, estrellas de mareo, '!', mariposa, corazones, turbo)
        val canShowSunglasses = engine.sunglassesEquipped &&
            !engine.useBeachUmbrellaVariant &&
            reaction != LiveReactionState.LIGHT_NAP_AFK &&
            reaction != LiveReactionState.DIZZY_SHAKE &&
            reaction != LiveReactionState.EAR_COVER_LOUD

        for (y in 0 until 16) {
            var rowBits = basePetRows[y]
            if (flipPetHorizontal) {
                rowBits = TamaSpriteCatalog.flipRowHorizontal16(rowBits)
            }
            if (canShowSunglasses) {
                rowBits = TamaSpriteCatalog.applySunglassesToRow(y, species.eyeRow, rowBits)
            }
            val activeCosplay = engine.getActiveCosplayGear()
            if (activeCosplay != TamaHatGear.NONE && reaction != LiveReactionState.EAR_COVER_LOUD) {
                rowBits = TamaSpriteCatalog.applyHatGearToRow(
                    hat = activeCosplay,
                    rowIndex = y,
                    headTopRow = species.headTopRow,
                    eyeRow = species.eyeRow,
                    currentMask = rowBits
                )
            }
            if (engine.headphonesConnected && reaction != LiveReactionState.EAR_COVER_LOUD) {
                rowBits = TamaSpriteCatalog.applyHeadphonesToRow(y, species.headTopRow, species.eyeRow, rowBits)
            } else if (engine.isLateNightSession && engine.equippedHatGear == TamaHatGear.NONE && reaction != LiveReactionState.EAR_COVER_LOUD) {
                rowBits = TamaSpriteCatalog.applyNightCapToRow(y, species.headTopRow, rowBits)
            }
            if (airOverlayRows != null) {
                rowBits = rowBits or airOverlayRows[y]
            }
            composedPetBuffer[y] = rowBits
        }

        drawBitmap16x16(
            canvas = canvas,
            rows = composedPetBuffer,
            left = petBaseLeft + petOffsetX,
            top = baseY + petOffsetY,
            size = spriteSize
        )

        // Si está durmiendo, mostrar barra de recarga en tiempo real
        if (engine.isSleeping) {
            val barW = lcdInnerRoomRect.width() * 0.70f
            val barH = lcdInnerRoomRect.height() * 0.12f
            val barLeft = lcdInnerRoomRect.centerX() - barW * 0.5f
            val barTop = lcdInnerRoomRect.bottom - insetBottom - barH * 1.3f
            val fillW = barW * (engine.energyPercent / 100f)
            
            lcdTextPaint.textSize = barH * 0.95f
            canvas.drawText("ZZZ [${engine.energyPercent}%]", barLeft, barTop - 2f, lcdTextPaint)
        }

        // ====================================================================
        // D. BANNER SUPERIOR EN PANTALLA LCD (LOGROS Y FRASES DE LA MASCOTA)
        // ====================================================================
        val activeAch = engine.activeAchievement
        if (activeAch != null) {
            val bannerH = (lcdInnerRoomRect.height() * 0.24f).coerceAtLeast(11f)
            bannerRect.set(
                lcdInnerRoomRect.left + 1.5f,
                lcdInnerRoomRect.top + 1.5f,
                lcdInnerRoomRect.right - 1.5f,
                lcdInnerRoomRect.top + bannerH
            )
            canvas.drawRect(bannerRect, lcdPixelOnPaint)

            val clipSave = canvas.save()
            canvas.clipRect(bannerRect)

            lcdTextPaint.color = Color.rgb(236, 232, 214)
            lcdTextPaint.textSize = (bannerH * 0.64f).coerceAtLeast(7f)
            lcdTextPaint.textAlign = Paint.Align.LEFT

            // Efecto marquee suave en píxeles perfectamente contenido dentro del recuadro negro LCD
            val fullBanner = "★ ${activeAch.title} (+${activeAch.points}P)   "
            val textW = lcdTextPaint.measureText(fullBanner).coerceAtLeast(1f)
            val speedPxPerSec = bannerRect.width() * 0.45f
            val scrollPx = ((engine.achievementAnimElapsedMs / 1000f) * speedPxPerSec) % textW
            val startX = bannerRect.left + 4f - scrollPx
            val fm = lcdTextPaint.fontMetrics
            val baselineY = bannerRect.centerY() - (fm.ascent + fm.descent) * 0.5f

            canvas.drawText(fullBanner, startX, baselineY, lcdTextPaint)
            if (startX + textW < bannerRect.right) {
                canvas.drawText(fullBanner, startX + textW, baselineY, lcdTextPaint)
            }

            canvas.restoreToCount(clipSave)
            lcdTextPaint.color = Color.rgb(28, 25, 20)
            return
        }

        // BANNER SUPERIOR EN LA PANTALLA LCD PARA EL HABLA DE LA MASCOTA (MARQUESINA FLUIDA 10 SEGUNDOS)
        val speech = engine.currentSpeechText
        if (speech != null && engine.speechAnimElapsedMs < engine.speechDurationMs) {
            val bannerH = (lcdInnerRoomRect.height() * 0.25f).coerceAtLeast(11.5f)
            bannerRect.set(
                lcdInnerRoomRect.left + 1.5f,
                lcdInnerRoomRect.top + 1.5f,
                lcdInnerRoomRect.right - 1.5f,
                lcdInnerRoomRect.top + bannerH
            )
            canvas.drawRect(bannerRect, lcdPixelOnPaint)

            val clipSave = canvas.save()
            canvas.clipRect(bannerRect)

            lcdTextPaint.color = Color.rgb(236, 232, 214)
            lcdTextPaint.textSize = (bannerH * 0.68f).coerceAtLeast(7.5f)
            lcdTextPaint.textAlign = Paint.Align.LEFT

            val fullBanner = "$speech       "
            val textW = lcdTextPaint.measureText(fullBanner).coerceAtLeast(1f)
            val speedPxPerSec = (bannerRect.width() * 0.38f).coerceAtLeast(14f)
            val requiredDurationMs = ((5.0f * textW / speedPxPerSec) * 1000f).toLong().coerceAtLeast(10_000L)
            engine.updateSpeechDuration(requiredDurationMs)

            val elapsedSec = engine.speechAnimElapsedMs / 1000f
            val shift = (elapsedSec * speedPxPerSec) % textW
            val startX = bannerRect.left + 2f - shift

            val fm = lcdTextPaint.fontMetrics
            val baselineY = bannerRect.centerY() - (fm.ascent + fm.descent) * 0.5f

            var drawX = startX
            while (drawX < bannerRect.right) {
                canvas.drawText(fullBanner, drawX, baselineY, lcdTextPaint)
                drawX += textW
            }

            canvas.restoreToCount(clipSave)
            lcdTextPaint.color = Color.rgb(28, 25, 20)
            return
        }

        // ALERTA DE NECESIDAD CRÍTICA DIRECTAMENTE SOBRE LA CABEZA DEL PERSONAJE
        // (Comer/Beber, Dormir, Curar o Baño en Pixel-Art 16x16 parpadeando sobre la mascota)
        val criticalSprite = engine.criticalAlertSprite
        if (criticalSprite != null) {
            val alertBlink = ((nowMs / 360L) % 2L) == 0L
            val alertSize = spriteSize * 0.52f
            val alertLeft = petBaseLeft + (spriteSize - alertSize) * 0.5f + petOffsetX
            val alertBob = if (alertBlink) -spriteSize * 0.05f else 0f
            val alertTop = max(lcdInnerRoomRect.top + 1f, baseY - alertSize * 0.78f + alertBob)
            drawBitmap16x16(
                canvas = canvas,
                rows = criticalSprite,
                left = alertLeft,
                top = alertTop,
                size = alertSize,
                drawGhostGrid = false
            )
        }
        // Si necesita baño, dibuja también la suciedad en el piso junto al personaje
        if (engine.poopCount > 0) {
            drawBitmap16x16(
                canvas = canvas,
                rows = TamaSpriteCatalog.SPRITE_POOP,
                left = lcdInnerRoomRect.right - spriteSize * 0.42f,
                top = baseY + spriteSize * 0.42f,
                size = spriteSize * 0.44f,
                drawGhostGrid = false
            )
        }
        if (true) return
        // Indicadores de suciedad o enfermedad cuando no hay banner de logro
        if (engine.poopCount > 0) {
            drawBitmap16x16(
                canvas = canvas,
                rows = TamaSpriteCatalog.SPRITE_POOP,
                left = lcdInnerRoomRect.right - spriteSize * 0.55f,
                top = lcdInnerRoomRect.top + spriteSize * 0.05f,
                size = spriteSize * 0.5f,
                drawGhostGrid = false
            )
        }
        if (engine.isSick) {
            drawBitmap16x16(
                canvas = canvas,
                rows = TamaSpriteCatalog.SPRITE_SKULL,
                left = lcdInnerRoomRect.left + spriteSize * 0.08f,
                top = lcdInnerRoomRect.top + spriteSize * 0.05f,
                size = spriteSize * 0.55f,
                drawGhostGrid = false
            )
        }
    }

    private fun drawBitmap16x16(
        canvas: Canvas,
        rows: IntArray,
        left: Float,
        top: Float,
        size: Float,
        flipHorizontal: Boolean = false,
        drawGhostGrid: Boolean = true
    ) {
        val cell = size / 16f
        val gap = max(0.4f, cell * 0.10f)
        for (y in 0 until 16) {
            val rowBits = if (flipHorizontal) {
                TamaSpriteCatalog.flipRowHorizontal16(rows[y])
            } else {
                rows[y]
            }
            val py = top + y * cell
            for (x in 0 until 16) {
                val isOn = (rowBits and (1 shl (15 - x))) != 0
                val px = left + x * cell
                pixelRect.set(px, py, px + cell - gap, py + cell - gap)
                if (isOn) {
                    canvas.drawRect(pixelRect, lcdPixelOnPaint)
                } else if (drawGhostGrid) {
                    canvas.drawRect(pixelRect, lcdPixelGhostPaint)
                }
            }
        }
    }

    private fun drawSideActionButtons(canvas: Canvas) {
        val r = sideButtonRadius
        if (r <= 0f) return
        sideBtnStrokePaint.strokeWidth = max(1.5f, r * 0.10f)
        sideBtnStrokePaint.color = Color.argb(120, 0, 0, 0)
        sideBtnIconPaint.strokeWidth = max(2.2f, r * 0.16f)

        // Botón 0: Ocultar / Mostrar Mascota en el mando (CYAN / TEAL)
        drawSingleSideButton(
            canvas, 0,
            socketColor = 0xFF005F73.toInt(),
            baseColor = 0xFF00B4D8.toInt()
        ) { cx, cy, sz ->
            val eyeW = sz * 0.65f
            val eyeH = sz * 0.38f
            val eyeRect = RectF(cx - eyeW, cy - eyeH, cx + eyeW, cy + eyeH)
            if (isPetHidden) {
                // Ojo cerrado con línea curvada y pestañas
                canvas.drawArc(eyeRect, 0f, 180f, false, sideBtnIconPaint)
                canvas.drawLine(cx, cy + eyeH, cx, cy + eyeH + sz * 0.22f, sideBtnIconPaint)
                canvas.drawLine(cx - eyeW * 0.5f, cy + eyeH * 0.7f, cx - eyeW * 0.7f, cy + eyeH + sz * 0.18f, sideBtnIconPaint)
                canvas.drawLine(cx + eyeW * 0.5f, cy + eyeH * 0.7f, cx + eyeW * 0.7f, cy + eyeH + sz * 0.18f, sideBtnIconPaint)
            } else {
                // Ojo abierto con pupila
                canvas.drawArc(eyeRect, 0f, 180f, false, sideBtnIconPaint)
                canvas.drawArc(eyeRect, 180f, 180f, false, sideBtnIconPaint)
                sideBtnIconPaint.style = Paint.Style.FILL
                canvas.drawCircle(cx, cy, sz * 0.20f, sideBtnIconPaint)
                sideBtnIconPaint.style = Paint.Style.STROKE
            }
        }

        // Botón 1: Cambiar Accesorio en Vivo (PURPLE / VIOLET)
        drawSingleSideButton(
            canvas, 1,
            socketColor = 0xFF3C096C.toInt(),
            baseColor = 0xFF9D4EDD.toInt()
        ) { cx, cy, sz ->
            // Icono de Corona con 3 puntas
            val path = Path()
            val w2 = sz * 0.60f
            val h2 = sz * 0.42f
            path.moveTo(cx - w2, cy + h2)
            path.lineTo(cx - w2, cy - h2 * 0.3f)
            path.lineTo(cx - w2 * 0.5f, cy + h2 * 0.2f)
            path.lineTo(cx, cy - h2)
            path.lineTo(cx + w2 * 0.5f, cy + h2 * 0.2f)
            path.lineTo(cx + w2, cy - h2 * 0.3f)
            path.lineTo(cx + w2, cy + h2)
            path.close()
            sideBtnIconPaint.style = Paint.Style.FILL_AND_STROKE
            canvas.drawPath(path, sideBtnIconPaint)
            sideBtnIconPaint.style = Paint.Style.STROKE
            canvas.drawLine(cx - w2 * 1.05f, cy + h2 + 2f, cx + w2 * 1.05f, cy + h2 + 2f, sideBtnIconPaint)
        }

        // Botón 2: Subtítulos flotantes en pantalla de juego [SUB SUB] (EMERALD si ON, GRIS si OFF)
        val subSocket = if (areSubtitlesEnabled) 0xFF0A5C36.toInt() else 0xFF2B2D42.toInt()
        val subBase = if (areSubtitlesEnabled) 0xFF2EC4B6.toInt() else 0xFF555B6E.toInt()
        drawSingleSideButton(
            canvas, 2,
            socketColor = subSocket,
            baseColor = subBase
        ) { cx, cy, sz ->
            val bw = sz * 0.62f
            val bh = sz * 0.40f
            val bubbleRect = RectF(cx - bw, cy - bh, cx + bw, cy + bh * 0.60f)
            sideBtnIconPaint.style = Paint.Style.STROKE
            canvas.drawRoundRect(bubbleRect, 2.5f, 2.5f, sideBtnIconPaint)
            val p = Path()
            p.moveTo(cx - bw * 0.35f, cy + bh * 0.60f)
            p.lineTo(cx - bw * 0.65f, cy + bh * 1.05f)
            p.lineTo(cx - bw * 0.05f, cy + bh * 0.60f)
            canvas.drawPath(p, sideBtnIconPaint)
            // Rayas de texto de subtítulo dentro de la burbuja
            canvas.drawLine(cx - bw * 0.55f, cy - bh * 0.15f, cx + bw * 0.55f, cy - bh * 0.15f, sideBtnIconPaint)
            canvas.drawLine(cx - bw * 0.35f, cy + bh * 0.22f, cx + bw * 0.35f, cy + bh * 0.22f, sideBtnIconPaint)
        }

        // Botón 3: Salir / Volver al juego (CRIMSON / RED)
        drawSingleSideButton(
            canvas, 3,
            socketColor = 0xFF780000.toInt(),
            baseColor = 0xFFE63946.toInt()
        ) { cx, cy, sz ->
            val d = sz * 0.45f
            canvas.drawLine(cx - d, cy - d, cx + d, cy + d, sideBtnIconPaint)
            canvas.drawLine(cx + d, cy - d, cx - d, cy + d, sideBtnIconPaint)
        }
    }

    private inline fun drawSingleSideButton(
        canvas: Canvas,
        index: Int,
        socketColor: Int,
        baseColor: Int,
        drawIcon: (cx: Float, cy: Float, sz: Float) -> Unit
    ) {
        val bx = sideButtonCentersX[index]
        val by = sideButtonCentersY[index]
        val r = sideButtonRadius
        val isPressed = sideButtonPressed[index]
        // Hundimiento 3D visible idéntico al tacto de los botones A, B, C
        val pressOffset = if (isPressed) r * 0.18f else 0f

        // 1. Hueco cóncavo base en la carcasa
        sideBtnSocketPaint.color = socketColor
        canvas.drawCircle(bx, by, r * 1.28f, sideBtnSocketPaint)

        // 2. Relieve 3D inferior del cilindro
        if (!isPressed) {
            sideBtnSocketPaint.color = Color.argb(140, 0, 0, 0)
            canvas.drawCircle(bx, by + r * 0.20f, r, sideBtnSocketPaint)
        }

        // 3. Superficie del botón (oscurece al hundirse como A, B, C)
        val rC = (baseColor shr 16) and 0xFF
        val gC = (baseColor shr 8) and 0xFF
        val bC = baseColor and 0xFF
        val pressedColor = Color.rgb((rC * 0.65f).toInt(), (gC * 0.65f).toInt(), (bC * 0.65f).toInt())
        sideBtnTopPaint.color = if (isPressed) pressedColor else baseColor
        canvas.drawCircle(bx, by + pressOffset, r, sideBtnTopPaint)
        canvas.drawCircle(bx, by + pressOffset, r, sideBtnStrokePaint)

        // 4. Brillo especular superior (desaparece al hundirse)
        if (!isPressed) {
            sideBtnTopPaint.color = Color.argb(100, 255, 255, 255)
            canvas.drawCircle(bx - r * 0.28f, by - r * 0.28f, r * 0.30f, sideBtnTopPaint)
        }

        // 5. Dibujar icono centrado con su correspondiente desplazamiento de pulsación
        drawIcon(bx, by + pressOffset, r * 0.55f)
    }

    private fun findHitSideButton(x: Float, y: Float): Int {
        for (i in 0 until 4) {
            val dx = x - sideButtonCentersX[i]
            val dy = y - sideButtonCentersY[i]
            if (dx * dx + dy * dy <= (sideButtonRadius * 1.55f) * (sideButtonRadius * 1.55f)) {
                return i
            }
        }
        return -1
    }

    private fun drawPhysicalButtons(canvas: Canvas) {
        val labels = arrayOf("A", "B", "C")
        buttonLabelPaint.textSize = buttonRadius * 0.90f
        val fontMetrics = buttonLabelPaint.fontMetrics

        for (i in 0 until 3) {
            val bx = buttonCentersX[i]
            val by = buttonCentersY[i]
            canvas.drawCircle(bx, by, buttonRadius * 1.28f, buttonSocketPaint)
            val offsetY = if (buttonPressed[i]) buttonRadius * 0.14f else 0f
            val paint = if (buttonPressed[i]) buttonPressedPaint else buttonTopPaint
            canvas.drawCircle(bx, by + offsetY, buttonRadius, paint)
            canvas.drawCircle(bx, by + offsetY, buttonRadius, jaggedBezelStrokePaint)

            val textY = by + offsetY - (fontMetrics.ascent + fontMetrics.descent) / 2f
            canvas.drawText(labels[i], bx, textY, buttonLabelPaint)
        }
    }

    private var lcdTouchDownX: Float = 0f
    private var lcdTouchDownY: Float = 0f
    private var lcdTouchActive: Boolean = false

    fun onTouchEvent(event: MotionEvent): Boolean {
        val now = System.currentTimeMillis()
        // Cualquier toque en la pantalla despierta al instante al bicho si estaba en siesta AFK
        engine.notifyAnyScreenTouch(now)

        val action = event.actionMasked
        val actionIndex = event.actionIndex
        val pointerId = event.getPointerId(actionIndex)
        val x = event.getX(actionIndex)
        val y = event.getY(actionIndex)

        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val hitSide = findHitSideButton(x, y)
                if (hitSide != -1) {
                    activePointerToSideButton[pointerId] = hitSide
                    sideButtonPressed[hitSide] = true
                    triggerWidgetHaptic()
                    onRequestInvalidate()
                    return true
                }
                // 1. Primero verificar si tocó directamente alguno de los 3 botones físicos A, B, C
                val hitBtn = findHitButton(x, y)
                if (hitBtn != -1) {
                    activePointerToButton[pointerId] = hitBtn
                    buttonPressed[hitBtn] = true
                    triggerWidgetHaptic()
                    triggerButton(hitBtn)
                    onRequestInvalidate()
                    return true
                }

                // 2. Verificar si tocó directamente alguno de los 10 iconos de acción del menú
                for (i in 0 until 6) {
                    if (iconTouchRects[i].contains(x, y)) {
                        engine.executeIconAction(i)
                        onRequestInvalidate()
                        return true
                    }
                }

                // 3. Toque interactivo o caricia dentro de la habitación LCD
                if (lcdOuterRect.contains(x, y)) {
                    lcdTouchDownX = x
                    lcdTouchDownY = y
                    lcdTouchActive = true
                    when (engine.screenMode) {
                        TamaScreenMode.HOME_ROOM -> {
                            engine.notifyPetTouched(isSwipe = false)
                        }
                        TamaScreenMode.MINIGAME -> {
                            if (x < lcdOuterRect.centerX()) {
                                engine.onButtonAPressed()
                            } else {
                                engine.onButtonBPressed()
                            }
                        }
                        TamaScreenMode.STATUS_MENU, TamaScreenMode.FEED_MENU, TamaScreenMode.BOOK_DEX -> {
                            engine.onButtonAPressed()
                        }
                        else -> engine.onButtonBPressed()
                    }
                    onRequestInvalidate()
                    return true
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (lcdTouchActive && engine.screenMode == TamaScreenMode.HOME_ROOM && lcdOuterRect.contains(x, y)) {
                    val dist = sqrt((x - lcdTouchDownX) * (x - lcdTouchDownX) + (y - lcdTouchDownY) * (y - lcdTouchDownY))
                    if (dist >= lcdOuterRect.width() * 0.14f) {
                        engine.notifyPetTouched(isSwipe = true)
                        lcdTouchDownX = x
                        lcdTouchDownY = y
                        onRequestInvalidate()
                    }
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                lcdTouchActive = false
                val releasedSide = activePointerToSideButton.remove(pointerId)
                if (releasedSide != null) {
                    sideButtonPressed[releasedSide] = false
                    when (releasedSide) {
                        0 -> {
                            isPetHidden = !isPetHidden
                            onToggleHidePet?.invoke()
                        }
                        1 -> {
                            engine.cycleHatGear()
                            onCycleHat?.invoke()
                        }
                        2 -> {
                            areSubtitlesEnabled = !areSubtitlesEnabled
                            onToggleSubtitles?.invoke()
                        }
                        3 -> {
                            onCloseRequested?.invoke()
                        }
                    }
                    onRequestInvalidate()
                    return true
                }
                val releasedBtn = activePointerToButton.remove(pointerId)
                if (releasedBtn != null) {
                    buttonPressed[releasedBtn] = false
                    onRequestInvalidate()
                    return true
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                lcdTouchActive = false
                activePointerToSideButton.clear()
                sideButtonPressed.fill(false)
                if (activePointerToButton.isNotEmpty()) {
                    activePointerToButton.clear()
                    for (i in 0..2) buttonPressed[i] = false
                    onRequestInvalidate()
                }
            }
        }
        return false
    }

    private fun findHitButton(x: Float, y: Float): Int {
        val hitRadiusSq = (buttonRadius * 1.55f) * (buttonRadius * 1.55f)
        for (i in 0 until 3) {
            val dx = x - buttonCentersX[i]
            val dy = y - buttonCentersY[i]
            if (dx * dx + dy * dy <= hitRadiusSq) {
                return i
            }
        }
        return -1
    }

    private fun triggerButton(index: Int) {
        when (index) {
            0 -> engine.onButtonAPressed()
            1 -> engine.onButtonBPressed()
            2 -> engine.onButtonCPressed()
        }
    }
}

// ============================================================================
// 5. MONITOR AUTOMÁTICO DE SENSORES Y HARDWARE ANDROID PARA SF-EMU
// ============================================================================

/**
 * Conecta automáticamente los sensores reales del teléfono (Acelerómetro, Brillo,
 * Auriculares Jack/USB/Bluetooth, Batería, Cargador y Volumen al 100%) con `TamagotchiEngine`.
 *
 * Uso en tu `Activity` o `TouchOverlayView`:
 *   val monitor = TamagotchiDeviceMonitor(context, tamagotchiWidget.engine) { postInvalidateOnAnimation() }
 *   // En onResume() / onAttachedToWindow(): monitor.start()
 *   // En onPause() / onDetachedFromWindow(): monitor.stop()
 */
class TamagotchiDeviceMonitor(
    context: Context,
    private val engine: TamagotchiEngine,
    private val onStateChanged: () -> Unit
) : SensorEventListener {

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var isRegistered = false
    private var lastShakeTimeMs = 0L

    private var cachedBrightness = 0.5f
    private var cachedHeadphones = false
    private var cachedBatteryPct = 80
    private var cachedCharging = false
    private var cachedVolumeMaxed = false

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshHardwareState()
        }
    }

    private val settingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (System.currentTimeMillis() - lastManualBrightnessMs > 450L) {
                manualBrightnessOverride = null
            }
            refreshHardwareState()
        }

        override fun onChange(selfChange: Boolean, uri: android.net.Uri?) {
            if (System.currentTimeMillis() - lastManualBrightnessMs > 450L) {
                manualBrightnessOverride = null
            }
            refreshHardwareState()
        }
    }

    private val unusedSettingsObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            refreshHardwareState()
        }

        override fun onChange(selfChange: Boolean, uri: android.net.Uri?) {
            refreshHardwareState()
        }
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshHardwareState()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshHardwareState()
        }
    }

    fun start() {
        if (isRegistered) return
        isRegistered = true

        // 1. Acelerómetro para detectar sacudidas (> 13 m/s²)
        sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { accel ->
            sensorManager.registerListener(this, accel, SensorManager.SENSOR_DELAY_UI)
        }

        // 2. Batería, Cargador y Volumen
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction("android.media.VOLUME_CHANGED_ACTION")
        }
        appContext.registerReceiver(systemReceiver, filter)

        // 3. Brillo de pantalla (estándar y float moderno)
        runCatching {
            appContext.contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS),
                false,
                settingsObserver
            )
        }
        runCatching {
            appContext.contentResolver.registerContentObserver(
                Settings.System.getUriFor("screen_brightness_float"),
                false,
                settingsObserver
            )
        }

        // 4. Auriculares (Jack 3.5mm, USB-C, Bluetooth A2DP/BLE)
        audioManager?.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)

        refreshHardwareState()
    }

    fun stop() {
        if (!isRegistered) return
        isRegistered = false
        sensorManager?.unregisterListener(this)
        runCatching { appContext.unregisterReceiver(systemReceiver) }
        runCatching { appContext.contentResolver.unregisterContentObserver(settingsObserver) }
        audioManager?.unregisterAudioDeviceCallback(audioDeviceCallback)
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event?.sensor?.type != Sensor.TYPE_ACCELEROMETER) return
        val ax = event.values[0]
        val ay = event.values[1]
        val az = event.values[2]
        val magnitude = sqrt(ax * ax + ay * ay + az * az)
        val delta = abs(magnitude - SensorManager.GRAVITY_EARTH)

        // [Interacción 4] Si supera 13 m/s², marea al Tamagotchi
        if (delta > 13.0f) {
            val now = System.currentTimeMillis()
            if (now - lastShakeTimeMs > 500L) {
                lastShakeTimeMs = now
                engine.notifyPhoneShaken(delta)
                onStateChanged()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    var onBrightnessChanged: ((Float) -> Unit)? = null
    val currentBrightness: Float get() = cachedBrightness
    private var isFirstBrightnessRead = true
    private var manualBrightnessOverride: Float? = null
    private var lastManualBrightnessMs: Long = 0L

    fun setManualBrightnessRatio(ratio: Float) {
        val clamped = ratio.coerceIn(0f, 1f)
        manualBrightnessOverride = clamped
        lastManualBrightnessMs = System.currentTimeMillis()
        cachedBrightness = clamped
        engine.updateDeviceEnvironment(
            brightnessRatio = cachedBrightness,
            headphonesPlugged = cachedHeadphones,
            batteryPercent = cachedBatteryPct,
            isCharging = cachedCharging,
            isVolumeMaxed = cachedVolumeMaxed
        )
        onStateChanged()
    }

    fun refreshHardwareState() {
        // 1. Leer brillo actual (detecta tanto screen_brightness_float como SCREEN_BRIGHTNESS de 0..255)
        val prevBrightness = cachedBrightness
        cachedBrightness = manualBrightnessOverride ?: runCatching {
            val floatVal = try {
                Settings.System.getFloat(appContext.contentResolver, "screen_brightness_float")
            } catch (_: Exception) { -1f }

            if (floatVal in 0f..1f) {
                floatVal
            } else {
                val raw = Settings.System.getInt(
                    appContext.contentResolver,
                    Settings.System.SCREEN_BRIGHTNESS,
                    128
                )
                val scaleMax = when {
                    raw > 2047 -> 4095f
                    raw > 1023 -> 2047f
                    raw > 255 -> 1023f
                    else -> 255f
                }
                (raw / scaleMax).coerceIn(0f, 1f)
            }
        }.getOrDefault(0.5f)

        if (isFirstBrightnessRead || abs(cachedBrightness - prevBrightness) > 0.015f) {
            isFirstBrightnessRead = false
            onBrightnessChanged?.invoke(cachedBrightness)
        }

        // 2. Detectar auriculares por cable o Bluetooth
        cachedHeadphones = audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any { dev ->
            dev.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                dev.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                dev.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        } ?: false

        // 3. Leer volumen multimedia al 100%
        cachedVolumeMaxed = audioManager?.let { am ->
            val current = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            maxVol > 0 && current >= maxVol
        } ?: false

        // 4. Leer porcentaje de batería y estado del cargador
        val batIntent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (batIntent != null) {
            val level = batIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = batIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) {
                cachedBatteryPct = (level * 100) / scale
            }
            val status = batIntent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val isNowCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            cachedCharging = isNowCharging
        }

        engine.updateDeviceEnvironment(
            brightnessRatio = cachedBrightness,
            headphonesPlugged = cachedHeadphones,
            batteryPercent = cachedBatteryPct,
            isCharging = cachedCharging,
            isVolumeMaxed = cachedVolumeMaxed
        )
        onStateChanged()
    }
}


// ============================================================================
// 6. VISTA INTERACTIVA PARA DIÁLOGO A PANTALLA COMPLETA
// ============================================================================

/**
 * Vista interactiva completa para el diálogo de configuración y cuidados de la mascota.
 */
class TamagotchiInteractiveView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
    sharedEngine: TamagotchiEngine = TamagotchiEngine.getSharedInstance(context)
) : View(context, attrs, defStyleAttr) {

    val widget = TamagotchiOverlayWidget(context, sharedEngine) { postInvalidateOnAnimation() }

    var onCloseRequested: (() -> Unit)? = null
        set(value) {
            field = value
            widget.onCloseRequested = value
        }

    var onToggleHidePet: (() -> Unit)? = null
        set(value) {
            field = value
            widget.onToggleHidePet = value
        }

    var onToggleSubtitles: (() -> Unit)? = null
        set(value) {
            field = value
            widget.onToggleSubtitles = value
        }

    init {
        post(object : Runnable {
            override fun run() {
                invalidate()
                postDelayed(this, 120L)
            }
        })
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val pad = min(w, h) * 0.04f
        widget.setBounds(pad, pad, w - pad, h - pad)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        widget.draw(canvas)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        return widget.onTouchEvent(event) || super.onTouchEvent(event)
    }
}