package com.retrosnes.emulator.library

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.retrosnes.emulator.core.NativeCoreBridge
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Evaluador completo de condiciones de memoria RAM en tiempo real para RetroAchievements (compatible con rcheevos).
 * Soporta:
 * - Contadores acumulativos de impactos (HitCount `.N.` y `(N)`) con bloqueo (latch) al cumplirse.
 * - Banderas rcheevos: `R:` (ResetIf), `Z:` (ResetNextIf), `P:` (PauseIf), `A:` (AddSource),
 *   `B:` (SubSource), `C:` (AddHits), `D:` (SubHits), `I:` (AddAddress / punteros),
 *   `N:` (AndNext), `O:` (OrNext), `M:`/`G:`/`Q:`/`T:` (Measured / Trigger).
 * - Operandos de memoria: 8-bit, 16-bit, 24-bit, 32-bit (Little-Endian y Big-Endian),
 *   nibbles (`L`/`U`), bits (`M`..`T`), `BitCount` (`K`), `Delta` (`d`), `Prior` (`p`) y `BCD` (`b`).
 * - Mapeo de memoria completo hasta 8 MB (GBA 288 KB IWRAM+EWRAM, SNES, NES, GB, Genesis, N64).
 */
object AchievementEvaluator {

    private const val TAG = "AchievementEvaluator"
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    private var activeGameId: Long = 0L

    private val activeAchievements = mutableListOf<ParsedAchievement>()
    private val lock = Any()

    private var currentRam = ByteArray(0)
    private var previousRam = ByteArray(0)
    private var hasValidPreviousFrame = false
    private var maxReferencedAddress = 0
    private val priorByteValues = HashMap<Int, Byte>()
    private val isEvaluating = AtomicBoolean(false)

    var onAchievementTriggered: ((achId: Long, title: String, points: Int) -> Unit)? = null

    enum class CondFlag {
        NONE,
        RESET_IF,       // R: Reinicia todos los HitCounts del logro si se cumple
        RESET_NEXT_IF,  // Z: Reinicia el HitCount de la siguiente condición si se cumple
        PAUSE_IF,       // P: Pausa el grupo actual mientras se cumpla
        ADD_SOURCE,     // A: Suma el valor izquierdo al acumulador de fuente para la siguiente condición
        SUB_SOURCE,     // B: Resta el valor izquierdo al acumulador de fuente para la siguiente condición
        ADD_HITS,       // C: Suma los hits de esta condición a la siguiente condición en la cadena
        SUB_HITS,       // D: Resta los hits de esta condición a la siguiente condición en la cadena
        ADD_ADDRESS,    // I: Usa el valor leído como offset de puntero para la siguiente condición
        AND_NEXT,       // N: Combina con AND lógico hacia la siguiente condición antes de sumar hits
        OR_NEXT,        // O: Combina con OR lógico hacia la siguiente condición antes de sumar hits
        MEASURED,       // M: / G: Condición de progreso medido (se evalúa como condición estándar)
        MEASURED_IF,    // Q: Condición habilitadora de medición (se evalúa como condición estándar)
        TRIGGER         // T: Condición de reto (se evalúa como condición estándar)
    }

    enum class ValueModifier {
        CURRENT, // Valor en el frame actual
        DELTA,   // d: Valor en el frame anterior
        PRIOR,   // p: Último valor distinto al actual
        BCD      // b: Decodificación Binary-Coded Decimal (con soporte d/p combinado)
    }

    enum class AddrType {
        BYTE_8,
        WORD_16,
        TBYTE_24,
        DWORD_32,
        WORD_16_BE,
        TBYTE_24_BE,
        DWORD_32_BE,
        BIT_0, BIT_1, BIT_2, BIT_3, BIT_4, BIT_5, BIT_6, BIT_7,
        LOW_NIBBLE,
        HIGH_NIBBLE,
        BITCOUNT,
        FLOAT_32
    }

    data class ParsedCondition(
        val flag: CondFlag,
        val leftModifier: ValueModifier,
        val leftIsBcd: Boolean,
        val leftAddress: Int,
        val leftType: AddrType,
        val leftConstant: Long?,
        val op: String,
        val rightModifier: ValueModifier,
        val rightIsBcd: Boolean,
        val rightAddress: Int?,
        val rightType: AddrType?,
        val rightConstant: Long,
        val targetHits: Int = 0,
        var currentHits: Int = 0
    )

    data class ParsedGroup(
        val conditions: List<ParsedCondition>
    )

    data class ParsedAchievement(
        val id: Long,
        val title: String,
        val points: Int,
        val coreGroup: ParsedGroup,
        val altGroups: List<ParsedGroup>
    )

    /**
     * O(1) guard checked from the GL loop so zero work runs when no achievements are active.
     */
    fun hasActiveAchievements(): Boolean {
        return activeGameId > 0L && activeAchievements.isNotEmpty()
    }

    /**
     * Inicializa los logros activos del juego actual para su evaluación en memoria.
     */
    fun loadSessionAchievements(gameId: Long, achievements: List<AchievementItem>) {
        synchronized(lock) {
            activeGameId = gameId
            activeAchievements.clear()
            priorByteValues.clear()
            hasValidPreviousFrame = false
            var highestAddr = 64 * 1024

            for (ach in achievements) {
                if (ach.isUnlocked || ach.memAddr.isBlank()) continue
                val parsed = parseMemAddr(ach.id, ach.title, ach.points, ach.memAddr)
                if (parsed != null) {
                    activeAchievements.add(parsed)
                    for (c in parsed.coreGroup.conditions) {
                        if (c.leftConstant == null && c.leftAddress > highestAddr) highestAddr = c.leftAddress
                        if (c.rightAddress != null && c.rightAddress > highestAddr) highestAddr = c.rightAddress
                    }
                    for (alt in parsed.altGroups) {
                        for (c in alt.conditions) {
                            if (c.leftConstant == null && c.leftAddress > highestAddr) highestAddr = c.leftAddress
                            if (c.rightAddress != null && c.rightAddress > highestAddr) highestAddr = c.rightAddress
                        }
                    }
                }
            }
            maxReferencedAddress = highestAddr
            Log.i(TAG, "Cargados ${activeAchievements.size} logros activos con mem_addr para GameID $gameId (maxAddr=0x${highestAddr.toString(16)})")
        }
    }

    /**
     * Reinicia todos los contadores HitCount de la sesión actual.
     */
    fun resetSessionHits() {
        synchronized(lock) {
            hasValidPreviousFrame = false
            priorByteValues.clear()
            for (ach in activeAchievements) {
                resetAchievementHits(ach)
            }
        }
    }

    fun stopSession() {
        synchronized(lock) {
            activeGameId = 0L
            activeAchievements.clear()
            currentRam = ByteArray(0)
            previousRam = ByteArray(0)
            priorByteValues.clear()
            hasValidPreviousFrame = false
        }
    }

    /**
     * Llamado periódicamente desde el loop de emulación.
     */
    fun evaluateFrame() {
        if (NativeCoreBridge.isLinkActive()) return
        if (activeGameId <= 0L || activeAchievements.isEmpty()) return
        if (!isEvaluating.compareAndSet(false, true)) return

        try {
            val ramSize = NativeCoreBridge.getSystemRamSize()
            if (ramSize <= 0) return

            // Leemos la memoria requerida según la arquitectura de cada consola (GBA 352KB, N64 4MB-8MB, SNES 128KB)
            val desiredMax = (maxReferencedAddress + 64 * 1024).coerceIn(128 * 1024, 8 * 1024 * 1024)
            val targetSize = ramSize.coerceAtMost(desiredMax)

            val isFirstRead: Boolean
            if (currentRam.size != targetSize) {
                currentRam = ByteArray(targetSize)
                previousRam = ByteArray(targetSize)
                hasValidPreviousFrame = false
                isFirstRead = true
            } else {
                System.arraycopy(currentRam, 0, previousRam, 0, currentRam.size)
                isFirstRead = !hasValidPreviousFrame
            }

            val read = NativeCoreBridge.readSystemRam(currentRam, 0, targetSize)
            if (read <= 0) return

            if (isFirstRead) {
                System.arraycopy(currentRam, 0, previousRam, 0, currentRam.size)
                hasValidPreviousFrame = true
                return
            }

            val unlockedThisFrame = mutableListOf<ParsedAchievement>()

            synchronized(lock) {
                val it = activeAchievements.iterator()
                while (it.hasNext()) {
                    val ach = it.next()
                    if (evaluateAchievement(ach)) {
                        unlockedThisFrame.add(ach)
                        it.remove()
                    }
                }
            }

            if (unlockedThisFrame.isNotEmpty()) {
                mainHandler.post {
                    for (unlocked in unlockedThisFrame) {
                        Log.i(TAG, "¡LOGRO DESBLOQUEADO EN MEMORIA! ID=${unlocked.id} - ${unlocked.title} (${unlocked.points}P)")
                        onAchievementTriggered?.invoke(unlocked.id, unlocked.title, unlocked.points)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error evaluating RAM achievements: ${e.message}")
        } finally {
            isEvaluating.set(false)
        }
    }

    private fun resetAchievementHits(ach: ParsedAchievement) {
        for (c in ach.coreGroup.conditions) c.currentHits = 0
        for (alt in ach.altGroups) {
            for (c in alt.conditions) c.currentHits = 0
        }
    }

    private fun evaluateAchievement(ach: ParsedAchievement): Boolean {
        var resetTriggered = false

        val coreResult = evaluateGroup(ach.coreGroup) { resetTriggered = true }
        var anyAltMet = ach.altGroups.isEmpty()

        for (alt in ach.altGroups) {
            val altResult = evaluateGroup(alt) { resetTriggered = true }
            if (altResult) {
                anyAltMet = true
            }
        }

        if (resetTriggered) {
            resetAchievementHits(ach)
            return false
        }

        return coreResult && anyAltMet
    }

    /**
     * Evalúa un grupo completo de condiciones respetando el estándar rcheevos:
     * 1. Primero procesa `PauseIf` (y cualquier cadena que lleve a un `PauseIf`). Si alguna `PauseIf` está activa,
     *    el grupo queda en pausa (retorna false y congela contadores).
     * 2. Luego evalúa todas las condiciones en orden procesando acumuladores (`AddSource`, `SubSource`, `AddAddress`),
     *    cadenas lógicas (`AndNext`, `OrNext`), contadores encadenados (`AddHits`, `SubHits`),
     *    reinicios locales (`ResetNextIf`) y reinicios globales (`ResetIf`).
     */
    private fun evaluateGroup(group: ParsedGroup, onGlobalReset: () -> Unit): Boolean {
        val conds = group.conditions
        if (conds.isEmpty()) return false

        // Paso 1: Evaluar si existe algún PauseIf activo en este grupo
        if (isGroupPaused(conds)) {
            return false
        }

        // Una condición sólo de reinicio (ResetIf / ResetNextIf / PauseIf) no puede desbloquear un logro por sí sola.
        var hasTriggerCondition = false
        for (c in conds) {
            if (c.flag != CondFlag.RESET_IF && c.flag != CondFlag.PAUSE_IF &&
                c.flag != CondFlag.RESET_NEXT_IF && c.flag != CondFlag.ADD_ADDRESS &&
                c.flag != CondFlag.ADD_SOURCE && c.flag != CondFlag.SUB_SOURCE &&
                c.flag != CondFlag.ADD_HITS && c.flag != CondFlag.SUB_HITS) {
                hasTriggerCondition = true
                break
            }
        }
        if (!hasTriggerCondition) return false

        // Paso 2: Evaluar condiciones normales, contadores HitCount y ResetIf
        var allRequiredMet = true
        var sourceAccum = 0L
        var addressOffset = 0
        var hasAddressOffset = false
        var chainHitsAccum = 0

        var chainBoolActive = false
        var chainBoolValue = true

        var resetNextActive = false

        for (i in conds.indices) {
            val cond = conds[i]

            when (cond.flag) {
                CondFlag.ADD_ADDRESS -> {
                    val ptrVal = evaluateConditionSourceValue(cond, sourceAccum, if (hasAddressOffset) addressOffset else 0)
                    addressOffset = ptrVal.toInt()
                    hasAddressOffset = true
                    sourceAccum = 0L
                    continue
                }
                CondFlag.ADD_SOURCE -> {
                    val v = evaluateConditionSourceValue(cond, 0L, if (hasAddressOffset) addressOffset else 0)
                    sourceAccum += v
                    hasAddressOffset = false
                    addressOffset = 0
                    continue
                }
                CondFlag.SUB_SOURCE -> {
                    val v = evaluateConditionSourceValue(cond, 0L, if (hasAddressOffset) addressOffset else 0)
                    sourceAccum -= v
                    hasAddressOffset = false
                    addressOffset = 0
                    continue
                }
                else -> {}
            }

            val curComparison = evaluateSingleComparison(cond, sourceAccum, if (hasAddressOffset) addressOffset else 0)
            sourceAccum = 0L
            hasAddressOffset = false
            addressOffset = 0

            if (cond.flag == CondFlag.PAUSE_IF) {
                // Ya fue evaluado en isGroupPaused
                chainBoolActive = false
                chainBoolValue = true
                continue
            }

            val combinedFrameTruth = if (chainBoolActive) {
                chainBoolValue
            } else {
                true
            }

            if (cond.flag == CondFlag.AND_NEXT) {
                val baseTruth = if (chainBoolActive) (chainBoolValue && curComparison) else curComparison
                chainBoolActive = true
                chainBoolValue = baseTruth
                continue
            } else if (cond.flag == CondFlag.OR_NEXT) {
                val baseTruth = if (chainBoolActive) (chainBoolValue || curComparison) else curComparison
                chainBoolActive = true
                chainBoolValue = baseTruth
                continue
            }

            val finalFrameTruth = if (chainBoolActive) {
                // La condición anterior era AND_NEXT u OR_NEXT; debemos combinar según el flag previo
                val prevFlag = if (i > 0) conds[i - 1].flag else CondFlag.NONE
                if (prevFlag == CondFlag.OR_NEXT) {
                    chainBoolValue || curComparison
                } else {
                    chainBoolValue && curComparison
                }
            } else {
                curComparison && combinedFrameTruth
            }
            chainBoolActive = false
            chainBoolValue = true

            // Si la condición previa era ResetNextIf y se activó, reinicia este contador
            if (resetNextActive) {
                cond.currentHits = 0
                resetNextActive = false
            }

            if (cond.flag == CondFlag.ADD_HITS) {
                if (finalFrameTruth && (cond.targetHits == 0 || cond.currentHits < cond.targetHits)) {
                    cond.currentHits++
                }
                chainHitsAccum += cond.currentHits
                continue
            } else if (cond.flag == CondFlag.SUB_HITS) {
                if (finalFrameTruth && (cond.targetHits == 0 || cond.currentHits < cond.targetHits)) {
                    cond.currentHits++
                }
                chainHitsAccum -= cond.currentHits
                continue
            }

            // Para condiciones terminales (NONE, RESET_IF, RESET_NEXT_IF, MEASURED, TRIGGER, etc.):
            val totalHitsBefore = cond.currentHits + chainHitsAccum
            val alreadyLatched = cond.targetHits > 0 && totalHitsBefore >= cond.targetHits

            if (!alreadyLatched && finalFrameTruth) {
                cond.currentHits++
            }

            val effectiveHits = (cond.currentHits + chainHitsAccum).coerceAtLeast(0)
            chainHitsAccum = 0

            val isConditionMet = if (cond.targetHits > 0) {
                effectiveHits >= cond.targetHits
            } else {
                finalFrameTruth
            }

            when (cond.flag) {
                CondFlag.RESET_NEXT_IF -> {
                    if (isConditionMet) {
                        resetNextActive = true
                        if (cond.targetHits > 0) cond.currentHits = 0
                    }
                }
                CondFlag.RESET_IF -> {
                    if (isConditionMet) {
                        onGlobalReset()
                        return false
                    }
                }
                else -> {
                    if (!isConditionMet) {
                        allRequiredMet = false
                    }
                }
            }
        }

        return allRequiredMet
    }

    private fun isGroupPaused(conds: List<ParsedCondition>): Boolean {
        var hasAnyPause = false
        for (c in conds) {
            if (c.flag == CondFlag.PAUSE_IF) {
                hasAnyPause = true
                break
            }
        }
        if (!hasAnyPause) return false

        var sourceAccum = 0L
        var addressOffset = 0
        var hasAddressOffset = false
        var chainBoolActive = false
        var chainBoolValue = true
        var chainHitsAccum = 0
        var resetNextActive = false

        for (i in conds.indices) {
            val cond = conds[i]
            when (cond.flag) {
                CondFlag.ADD_ADDRESS -> {
                    val ptrVal = evaluateConditionSourceValue(cond, sourceAccum, if (hasAddressOffset) addressOffset else 0)
                    addressOffset = ptrVal.toInt()
                    hasAddressOffset = true
                    sourceAccum = 0L
                    continue
                }
                CondFlag.ADD_SOURCE -> {
                    val v = evaluateConditionSourceValue(cond, 0L, if (hasAddressOffset) addressOffset else 0)
                    sourceAccum += v
                    hasAddressOffset = false
                    addressOffset = 0
                    continue
                }
                CondFlag.SUB_SOURCE -> {
                    val v = evaluateConditionSourceValue(cond, 0L, if (hasAddressOffset) addressOffset else 0)
                    sourceAccum -= v
                    hasAddressOffset = false
                    addressOffset = 0
                    continue
                }
                else -> {}
            }

            val curComparison = evaluateSingleComparison(cond, sourceAccum, if (hasAddressOffset) addressOffset else 0)
            sourceAccum = 0L
            hasAddressOffset = false
            addressOffset = 0

            if (cond.flag == CondFlag.AND_NEXT) {
                chainBoolValue = if (chainBoolActive) (chainBoolValue && curComparison) else curComparison
                chainBoolActive = true
                continue
            } else if (cond.flag == CondFlag.OR_NEXT) {
                chainBoolValue = if (chainBoolActive) (chainBoolValue || curComparison) else curComparison
                chainBoolActive = true
                continue
            }

            val finalTruth = if (chainBoolActive) {
                val prevFlag = if (i > 0) conds[i - 1].flag else CondFlag.NONE
                if (prevFlag == CondFlag.OR_NEXT) (chainBoolValue || curComparison) else (chainBoolValue && curComparison)
            } else {
                curComparison
            }
            chainBoolActive = false
            chainBoolValue = true

            if (cond.flag == CondFlag.RESET_NEXT_IF) {
                val met = if (cond.targetHits > 0) (cond.currentHits + (if (finalTruth) 1 else 0) >= cond.targetHits) else finalTruth
                resetNextActive = met
                continue
            }

            if (cond.flag == CondFlag.PAUSE_IF) {
                if (resetNextActive) {
                    cond.currentHits = 0
                    resetNextActive = false
                }
                val totalBefore = cond.currentHits + chainHitsAccum
                if (cond.targetHits > 0) {
                    if (totalBefore < cond.targetHits && finalTruth) {
                        cond.currentHits++
                    }
                    if (cond.currentHits + chainHitsAccum >= cond.targetHits) {
                        return true
                    }
                } else if (finalTruth) {
                    return true
                }
                chainHitsAccum = 0
            } else {
                resetNextActive = false
                chainHitsAccum = 0
            }
        }
        return false
    }

    private fun evaluateConditionSourceValue(
        cond: ParsedCondition,
        addedSource: Long,
        addrOffset: Int
    ): Long {
        val rawLeft = if (cond.leftConstant != null) {
            cond.leftConstant
        } else {
            readMemoryValue(cond.leftAddress + addrOffset, cond.leftType, cond.leftModifier, cond.leftIsBcd)
        }
        val baseVal = rawLeft + addedSource
        val rhs = if (cond.rightAddress != null && cond.rightType != null) {
            readMemoryValue(cond.rightAddress + addrOffset, cond.rightType, cond.rightModifier, cond.rightIsBcd)
        } else {
            cond.rightConstant
        }

        return when (cond.op) {
            "*" -> baseVal * rhs
            "/" -> if (rhs != 0L) baseVal / rhs else 0L
            "%" -> if (rhs != 0L) baseVal % rhs else 0L
            "&" -> baseVal and rhs
            "^" -> baseVal xor rhs
            "+" -> baseVal + rhs
            "-" -> baseVal - rhs
            else -> baseVal
        }
    }

    private fun evaluateSingleComparison(
        cond: ParsedCondition,
        addedSource: Long,
        addrOffset: Int
    ): Boolean {
        val rawLeft = if (cond.leftConstant != null) {
            cond.leftConstant
        } else {
            readMemoryValue(cond.leftAddress + addrOffset, cond.leftType, cond.leftModifier, cond.leftIsBcd)
        }

        val rightVal = if (cond.rightAddress != null && cond.rightType != null) {
            readMemoryValue(cond.rightAddress + addrOffset, cond.rightType, cond.rightModifier, cond.rightIsBcd)
        } else {
            cond.rightConstant
        }

        // Si la condición tiene un operador aritmético (ej. & mask = val codificado o similar)
        val leftVal = rawLeft + addedSource

        return when (cond.op) {
            "=", "==" -> leftVal == rightVal
            "!=" -> leftVal != rightVal
            "<" -> leftVal < rightVal
            "<=" -> leftVal <= rightVal
            ">" -> leftVal > rightVal
            ">=" -> leftVal >= rightVal
            else -> leftVal != 0L
        }
    }

    private fun decodeBcd(rawVal: Long): Long {
        var result = 0L
        var multiplier = 1L
        var temp = rawVal
        while (temp > 0L) {
            val digit = (temp and 0x0FL).coerceAtMost(9L)
            result += digit * multiplier
            multiplier *= 10L
            temp = temp ushr 4
        }
        return result
    }

    private fun resolveRamOffset(address: Int, ramSize: Int): Int {
        if (ramSize <= 0) return -1
        var addr = address
        // Normalizar bits altos o negativos de direcciones virtuales de consolas
        if (addr < 0) {
            addr = addr and 0x7FFFFFFF
        }

        // Mapeo específico GBA de bus hardware a espacio lineal RetroAchievements (0x000000..0x057FFF)
        if (addr >= 0x02000000) {
            when {
                // GBA IWRAM: 0x03000000..0x03007FFF -> 0x0000..0x7FFF
                addr in 0x03000000..0x03007FFF -> addr -= 0x03000000
                // GBA EWRAM: 0x02000000..0x0203FFFF -> 0x8000..0x47FFF
                addr in 0x02000000..0x0203FFFF -> addr = (addr - 0x02000000) + 0x8000
                // GBA Cartridge SRAM: 0x0E000000..0x0E00FFFF -> 0x48000..0x57FFF
                addr in 0x0E000000..0x0E00FFFF -> addr = (addr - 0x0E000000) + 0x48000
                else -> addr = addr and 0x007FFFFF
            }
        }

        // Mapeo NES: espejos de System RAM (.. -> ..)
        if (ramSize in 2048..65536 && addr in 0x0800..0x1FFF) {
            addr = addr and 0x7FF
        }

        // Mapeo Game Boy: WRAM (..)
        if (addr in 0xC000..0xFDFF && ramSize < 0x10000) {
            val offsetInWram = (addr - 0xC000) % ramSize
            return offsetInWram
        }

        if (addr in 0 until ramSize) return addr
        // Si la dirección excede ramSize por bits altos de banco, ajustar con máscara de potencia de 2
        if (ramSize > 0 && (ramSize and (ramSize - 1)) == 0) {
            return addr and (ramSize - 1)
        }
        return -1
    }

    private fun readByteAt(offset: Int, modifier: ValueModifier): Int {
        if (offset < 0 || offset >= currentRam.size) return 0
        val cur = currentRam[offset]
        val prev = if (offset < previousRam.size) previousRam[offset] else cur
        if (cur != prev) {
            priorByteValues[offset] = prev
        }
        val b = when (modifier) {
            ValueModifier.DELTA -> prev
            ValueModifier.PRIOR -> priorByteValues[offset] ?: prev
            else -> cur
        }
        return b.toInt() and 0xFF
    }

    private fun readMemoryValue(
        address: Int,
        type: AddrType,
        modifier: ValueModifier,
        isBcd: Boolean
    ): Long {
        val cleanAddr = resolveRamOffset(address, currentRam.size)
        if (cleanAddr < 0 || cleanAddr >= currentRam.size) return 0L

        val rawResult: Long = when (type) {
            AddrType.BYTE_8 -> readByteAt(cleanAddr, modifier).toLong()
            AddrType.WORD_16 -> {
                if (cleanAddr + 1 >= currentRam.size) return 0L
                val b0 = readByteAt(cleanAddr, modifier)
                val b1 = readByteAt(cleanAddr + 1, modifier)
                (b0 or (b1 shl 8)).toLong()
            }
            AddrType.TBYTE_24 -> {
                if (cleanAddr + 2 >= currentRam.size) return 0L
                val b0 = readByteAt(cleanAddr, modifier)
                val b1 = readByteAt(cleanAddr + 1, modifier)
                val b2 = readByteAt(cleanAddr + 2, modifier)
                (b0 or (b1 shl 8) or (b2 shl 16)).toLong()
            }
            AddrType.DWORD_32, AddrType.FLOAT_32 -> {
                if (cleanAddr + 3 >= currentRam.size) return 0L
                val b0 = readByteAt(cleanAddr, modifier).toLong()
                val b1 = readByteAt(cleanAddr + 1, modifier).toLong()
                val b2 = readByteAt(cleanAddr + 2, modifier).toLong()
                val b3 = readByteAt(cleanAddr + 3, modifier).toLong()
                b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
            }
            AddrType.WORD_16_BE -> {
                if (cleanAddr + 1 >= currentRam.size) return 0L
                val b0 = readByteAt(cleanAddr, modifier)
                val b1 = readByteAt(cleanAddr + 1, modifier)
                ((b0 shl 8) or b1).toLong()
            }
            AddrType.TBYTE_24_BE -> {
                if (cleanAddr + 2 >= currentRam.size) return 0L
                val b0 = readByteAt(cleanAddr, modifier)
                val b1 = readByteAt(cleanAddr + 1, modifier)
                val b2 = readByteAt(cleanAddr + 2, modifier)
                ((b0 shl 16) or (b1 shl 8) or b2).toLong()
            }
            AddrType.DWORD_32_BE -> {
                if (cleanAddr + 3 >= currentRam.size) return 0L
                val b0 = readByteAt(cleanAddr, modifier).toLong()
                val b1 = readByteAt(cleanAddr + 1, modifier).toLong()
                val b2 = readByteAt(cleanAddr + 2, modifier).toLong()
                val b3 = readByteAt(cleanAddr + 3, modifier).toLong()
                (b0 shl 24) or (b1 shl 16) or (b2 shl 8) or b3
            }
            AddrType.LOW_NIBBLE -> (readByteAt(cleanAddr, modifier) and 0x0F).toLong()
            AddrType.HIGH_NIBBLE -> ((readByteAt(cleanAddr, modifier) ushr 4) and 0x0F).toLong()
            AddrType.BITCOUNT -> Integer.bitCount(readByteAt(cleanAddr, modifier)).toLong()
            AddrType.BIT_0 -> ((readByteAt(cleanAddr, modifier) ushr 0) and 1).toLong()
            AddrType.BIT_1 -> ((readByteAt(cleanAddr, modifier) ushr 1) and 1).toLong()
            AddrType.BIT_2 -> ((readByteAt(cleanAddr, modifier) ushr 2) and 1).toLong()
            AddrType.BIT_3 -> ((readByteAt(cleanAddr, modifier) ushr 3) and 1).toLong()
            AddrType.BIT_4 -> ((readByteAt(cleanAddr, modifier) ushr 4) and 1).toLong()
            AddrType.BIT_5 -> ((readByteAt(cleanAddr, modifier) ushr 5) and 1).toLong()
            AddrType.BIT_6 -> ((readByteAt(cleanAddr, modifier) ushr 6) and 1).toLong()
            AddrType.BIT_7 -> ((readByteAt(cleanAddr, modifier) ushr 7) and 1).toLong()
        }

        return if (isBcd) decodeBcd(rawResult) else rawResult
    }

    private fun splitGroupsByS(raw: String): List<String> {
        // Divide por 'S' separadora de grupos Alt en rcheevos, sin romper "0xS..." (Bit 6)
        val result = mutableListOf<String>()
        var start = 0
        var i = 0
        while (i < raw.length) {
            if (raw[i] == 'S') {
                val isBit6Prefix = (i >= 2 && raw[i - 1] == 'x' && raw[i - 2] == '0')
                if (!isBit6Prefix) {
                    result.add(raw.substring(start, i))
                    start = i + 1
                }
            }
            i++
        }
        result.add(raw.substring(start))
        return result
    }

    private fun parseMemAddr(id: Long, title: String, points: Int, raw: String): ParsedAchievement? {
        return try {
            val groups = splitGroupsByS(raw.trim())
            if (groups.isEmpty()) return null
            val coreConds = parseGroupConditions(groups[0])

            val altGroups = mutableListOf<ParsedGroup>()
            for (i in 1 until groups.size) {
                val altConds = parseGroupConditions(groups[i])
                if (altConds.isNotEmpty()) {
                    altGroups.add(ParsedGroup(altConds))
                }
            }

            if (coreConds.isEmpty() && altGroups.isEmpty()) return null

            ParsedAchievement(
                id = id,
                title = title,
                points = points,
                coreGroup = ParsedGroup(coreConds),
                altGroups = altGroups
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun parseGroupConditions(groupStr: String): List<ParsedCondition> {
        val list = mutableListOf<ParsedCondition>()
        val parts = groupStr.split("_")

        for (part in parts) {
            val trimmed = part.trim()
            if (trimmed.isEmpty()) continue
            val cond = parseSingleConditionString(trimmed)
            if (cond != null) {
                list.add(cond)
            }
        }
        return list
    }

    private fun parseSingleConditionString(str: String): ParsedCondition? {
        var s = str.trim()
        var flag = CondFlag.NONE

        while (s.length >= 2 && s[1] == ':') {
            val prefix = s[0].uppercaseChar()
            flag = when (prefix) {
                'R' -> CondFlag.RESET_IF
                'Z' -> CondFlag.RESET_NEXT_IF
                'P' -> CondFlag.PAUSE_IF
                'A' -> CondFlag.ADD_SOURCE
                'B' -> CondFlag.SUB_SOURCE
                'C' -> CondFlag.ADD_HITS
                'D' -> CondFlag.SUB_HITS
                'I' -> CondFlag.ADD_ADDRESS
                'N' -> CondFlag.AND_NEXT
                'O' -> CondFlag.OR_NEXT
                'M', 'G' -> CondFlag.MEASURED
                'Q' -> CondFlag.MEASURED_IF
                'T' -> CondFlag.TRIGGER
                else -> flag
            }
            s = s.substring(2).trim()
        }

        // Extraer HitCount al final de la condición: formato ".N." o "(N)"
        var targetHits = 0
        if (s.endsWith(")") && s.contains("(")) {
            val openIdx = s.lastIndexOf('(')
            val numStr = s.substring(openIdx + 1, s.length - 1).trim()
            targetHits = numStr.toIntOrNull()?.coerceAtLeast(0) ?: 0
            s = s.substring(0, openIdx).trim()
        } else {
            val firstDot = s.indexOf('.')
            if (firstDot >= 0) {
                val tail = s.substring(firstDot + 1).removeSuffix(".").trim()
                targetHits = tail.toIntOrNull()?.coerceAtLeast(0) ?: 0
                s = s.substring(0, firstDot).trim()
            }
        }

        // Detectar operador de comparación o aritmético (para AddSource / SubSource / AddAddress)
        val opList = listOf("<=", ">=", "!=", "==", "=", "<", ">", "*", "/", "%", "&", "^", "+", "-")
        var matchedOp: String? = null
        var opPos = -1

        for (op in opList) {
            val pos = s.indexOf(op)
            if (pos > 0) {
                matchedOp = op
                opPos = pos
                break
            }
        }

        if (matchedOp == null || opPos <= 0) {
            // En rcheevos, AddAddress (I:), AddSource (A:) y SubSource (B:) pueden no llevar operador (ej. I:0xX001234)
            if (flag == CondFlag.ADD_ADDRESS || flag == CondFlag.ADD_SOURCE || flag == CondFlag.SUB_SOURCE) {
                val (lMod, lBcd, cleanL) = extractModifiers(s)
                val (leftAddr, leftType, leftConst) = parseOperand(cleanL)
                return ParsedCondition(
                    flag = flag,
                    leftModifier = lMod,
                    leftIsBcd = lBcd,
                    leftAddress = leftAddr ?: 0,
                    leftType = leftType ?: AddrType.BYTE_8,
                    leftConstant = leftConst,
                    op = "",
                    rightModifier = ValueModifier.CURRENT,
                    rightIsBcd = false,
                    rightAddress = null,
                    rightType = null,
                    rightConstant = 0L,
                    targetHits = targetHits
                )
            }
            return null
        }

        val leftStr = s.substring(0, opPos).trim()
        val rightStr = s.substring(opPos + matchedOp.length).trim()

        val (leftMod, leftBcd, cleanLeft) = extractModifiers(leftStr)
        val (leftAddr, leftType, leftConst) = parseOperand(cleanLeft)

        val (rightMod, rightBcd, cleanRight) = extractModifiers(rightStr)
        val (rightAddr, rightType, rightConst) = parseOperand(cleanRight)

        return ParsedCondition(
            flag = flag,
            leftModifier = leftMod,
            leftIsBcd = leftBcd,
            leftAddress = leftAddr ?: 0,
            leftType = leftType ?: AddrType.BYTE_8,
            leftConstant = leftConst,
            op = matchedOp,
            rightModifier = rightMod,
            rightIsBcd = rightBcd,
            rightAddress = rightAddr,
            rightType = rightType,
            rightConstant = rightConst ?: 0L,
            targetHits = targetHits
        )
    }

    private data class ModifierParseResult(
        val modifier: ValueModifier,
        val isBcd: Boolean,
        val cleanOperand: String
    )

    private fun extractModifiers(raw: String): ModifierParseResult {
        var s = raw.trim()
        var mod = ValueModifier.CURRENT
        var isBcd = false

        var changed = true
        while (changed && s.isNotEmpty() && !s.startsWith("0x", ignoreCase = true)) {
            changed = false
            when {
                s.startsWith("d", ignoreCase = true) && (s.length > 1 && !s[1].isDigit() || s.startsWith("d0x", ignoreCase = true)) -> {
                    mod = ValueModifier.DELTA
                    s = s.substring(1).trim()
                    changed = true
                }
                s.startsWith("p", ignoreCase = true) && (s.length > 1 && !s[1].isDigit() || s.startsWith("p0x", ignoreCase = true)) -> {
                    mod = ValueModifier.PRIOR
                    s = s.substring(1).trim()
                    changed = true
                }
                s.startsWith("b", ignoreCase = true) && s.startsWith("b0x", ignoreCase = true) -> {
                    isBcd = true
                    s = s.substring(1).trim()
                    changed = true
                }
                s.startsWith("~") -> {
                    s = s.substring(1).trim()
                    changed = true
                }
            }
        }
        return ModifierParseResult(mod, isBcd, s)
    }

    private data class OperandResult(val address: Int?, val type: AddrType?, val constant: Long?)

    private fun parseOperand(raw: String): OperandResult {
        val s = raw.trim()
        if (!s.startsWith("0x", ignoreCase = true)) {
            val cleanVal = s.removePrefix("v").removePrefix("V").removePrefix("h").removePrefix("H")
            val num = if (s.startsWith("h", ignoreCase = true) || cleanVal.endsWith("h", ignoreCase = true)) {
                cleanVal.removeSuffix("h").removeSuffix("H").toLongOrNull(16) ?: 0L
            } else {
                cleanVal.toLongOrNull() ?: cleanVal.toLongOrNull(16) ?: 0L
            }
            return OperandResult(null, null, num)
        }

        if (s.length <= 2) return OperandResult(0, AddrType.BYTE_8, null)

        val typeChar = s[2]
        val (type, addrHex) = when (typeChar) {
            'H', 'h' -> Pair(AddrType.BYTE_8, s.substring(3))
            ' ' -> Pair(AddrType.WORD_16, s.substring(3).trim())
            'W', 'w' -> Pair(AddrType.TBYTE_24, s.substring(3))
            'X', 'x' -> Pair(AddrType.DWORD_32, s.substring(3))
            'I', 'i' -> Pair(AddrType.WORD_16_BE, s.substring(3))
            'J', 'j' -> Pair(AddrType.TBYTE_24_BE, s.substring(3))
            'G', 'g' -> Pair(AddrType.DWORD_32_BE, s.substring(3))
            'L', 'l' -> Pair(AddrType.LOW_NIBBLE, s.substring(3))
            'U', 'u' -> Pair(AddrType.HIGH_NIBBLE, s.substring(3))
            'K', 'k' -> Pair(AddrType.BITCOUNT, s.substring(3))
            'M', 'm' -> Pair(AddrType.BIT_0, s.substring(3))
            'N', 'n' -> Pair(AddrType.BIT_1, s.substring(3))
            'O', 'o' -> Pair(AddrType.BIT_2, s.substring(3))
            'P', 'p' -> Pair(AddrType.BIT_3, s.substring(3))
            'Q', 'q' -> Pair(AddrType.BIT_4, s.substring(3))
            'R', 'r' -> Pair(AddrType.BIT_5, s.substring(3))
            'S', 's' -> Pair(AddrType.BIT_6, s.substring(3))
            'T', 't' -> Pair(AddrType.BIT_7, s.substring(3))
            'F', 'f' -> Pair(AddrType.FLOAT_32, s.substring(3))
            else -> {
                // En rcheevos, "0x001234" sin letra de tipo después de "0x" es un entero de 16-bit (WORD_16)!
                Pair(AddrType.WORD_16, s.substring(2))
            }
        }

        val addr = addrHex.trim().toIntOrNull(16) ?: 0
        return OperandResult(addr, type, null)
    }
}