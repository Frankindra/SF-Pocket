package com.retrosnes.emulator.pkvault

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.text.Editable
import android.text.InputFilter
import android.text.TextWatcher
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import com.retrosnes.emulator.R
import com.retrosnes.emulator.core.NativeCoreBridge
import com.retrosnes.emulator.library.CartridgeManager
import com.retrosnes.emulator.library.ConsoleType
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Calendar

/**
 * PkVaultDialog: Controlador visual retro para PK-Vault.
 * - Ventana adaptativa al 96%x92% de cualquier pantalla u orientación + conmutador Vista Dual / Caja Grande.
 * - Detector de Legalidad y Legitimidad con semáforos vectoriales propios (0 emojis).
 * - Modo Editor protegido con Candado Vectorial (Nivel, Shiny, IVs, EVs, Naturaleza, Objeto, Ball y 4 Ataques).
 * - Selector de todos los ataques ordenados con buscador y semáforo vectorial individual por movimiento.
 */
class PkVaultDialog(
    private val context: Context,
    private val activeSaveFile: File? = null,
    private val activeConsole: ConsoleType? = null,
    private val activeRomTitle: String? = null,
    private val activeRomUri: Uri? = null,
    private val onSaveModified: ((File) -> Unit)? = null,
    private val onDismiss: (() -> Unit)? = null
) {

    private val db = PkVaultDB.getInstance(context)
    private var dialog: AlertDialog? = null

    private data class CartridgeEntry(
        val displayName: String,
        val saveFile: File,
        val console: ConsoleType,
        val title: String
    )

    private data class MoveCatalogRow(
        val info: PkLegalityAndDataEngine.MoveInfo,
        val status: PkLegalityAndDataEngine.MoveLegalityStatus,
        val typeName: String,
        val statusDescription: String
    )

    private val cartridgeList = mutableListOf<CartridgeEntry>()
    private val knownTrainersById = mutableMapOf<Int, String>()
    private var defaultGen1TrainerName: String? = null

    private var selectedCartridge: CartridgeEntry? = null
    private var currentSaveBytes: ByteArray? = null
    private var currentSaveGen: PkSaveEngine.SaveGeneration = PkSaveEngine.SaveGeneration.UNKNOWN
    private var isCartridgeDirty = false
    private var hasBackupCreatedForCurrentCart = false

    // Navegación de Cajas
    private var currentGameBoxIndex = 0
    private var currentVaultBoxIndex = 0

    // Listas en memoria de la caja actual (30 slots cada una)
    private val currentGameMonsters = MutableList<UniversalMonster?>(30) { null }
    private val currentVaultMonsters = MutableList<UniversalMonster?>(30) { null }

    // Selección actual
    private var selectedIsGame = true
    private var selectedSlotIndex = -1

    // Vault-Only mode ONLY when opened from the Library without an active game
    private val isVaultOnlyMode: Boolean = (activeRomTitle == null && activeSaveFile == null)

    // Estado del Candado del Modo Editor y Modo de Vista Adaptativa (0=Dual, 1=Solo Juego Grande, 2=Solo Bóveda Grande)
    private var isEditorUnlocked = false
    private var viewMode = if (activeRomTitle == null && activeSaveFile == null) 2 else 0
    private var resetSaveBtnRunnable: Runnable? = null

    // Vistas principales
    private lateinit var btnViewModeToggle: Button
    private lateinit var layoutCartridgeSelectorRow: View
    private lateinit var layoutTransferActionsRow: View
    private lateinit var txtVaultSubtitle: TextView
    private lateinit var panelGameBox: LinearLayout
    private lateinit var panelVaultBox: LinearLayout
    private lateinit var spinnerCartridges: Spinner
    private lateinit var txtGameBoxTitle: TextView
    private lateinit var txtVaultBoxTitle: TextView
    private lateinit var gridGameSlots: GridView
    private lateinit var gridVaultSlots: GridView
    private lateinit var imgInspectorBadge: ImageView
    private lateinit var txtInspectorTitle: TextView
    private lateinit var txtInspectorTrainer: TextView
    private lateinit var txtInspectorStats: TextView
    private lateinit var txtInspectorMoves: TextView
    private lateinit var txtStatusFeedback: TextView
    private lateinit var btnDepositToVault: Button
    private lateinit var btnWithdrawFromVault: Button
    private lateinit var btnSaveAndSync: Button
    private lateinit var btnRestoreBackup: Button

    // Vistas de Candado, Semáforo de Legalidad y Editor
    private lateinit var btnToggleEditLock: LinearLayout
    private lateinit var imgEditLockIcon: ImageView
    private lateinit var txtEditLockLabel: TextView
    private lateinit var imgLegalitySemaphore: ImageView
    private lateinit var txtLegalityStatus: TextView
    private lateinit var txtLegalityDetails: TextView
    private lateinit var btnAutoFixLegality: Button
    private lateinit var layoutVaultSpecialActions: LinearLayout
    private lateinit var btnCloneToVault: Button
    private lateinit var btnCreateInVault: Button
    private lateinit var btnDeleteFromVault: Button
    private lateinit var layoutEditorControls: LinearLayout
    private lateinit var imgShinyVector: ImageView
    private lateinit var txtShinyToggle: TextView
    private lateinit var btnEditTrainerOt: Button
    private lateinit var btnSyncRtcClock: Button
    private lateinit var btnEditGender: Button
    private lateinit var btnEditPokerus: Button
    private lateinit var btnEditOriginMeta: Button

    // Vistas de los 4 Ataques
    private lateinit var btnMoveSlots: Array<LinearLayout>
    private lateinit var imgMoveSems: Array<ImageView>
    private lateinit var txtMoveSlots: Array<TextView>

    private lateinit var gameAdapter: SlotAdapter
    private lateinit var vaultAdapter: SlotAdapter

    fun show() {
        val inflater = LayoutInflater.from(context)
        val view = inflater.inflate(R.layout.dialog_pkvault, null)

        val builder = AlertDialog.Builder(context)
        builder.setView(view)
        builder.setCancelable(true)
        val dlg = builder.create()
        dialog = dlg

        dlg.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dlg.window?.setWindowAnimations(R.style.RetroDialogAnimation)
        dlg.setOnDismissListener {
            PkRomIconRenderer.setOnSpritesExtractedListener(null)
            if (isCartridgeDirty) {
                saveChangesToCartridge()
            }
            CartridgeManager.syncPkVaultDbToExternalAsync(context)
            if (selectedCartridge?.console == ConsoleType.N3DS || activeConsole == ConsoleType.N3DS) {
                CartridgeManager.sync3dsSavesToExternalAsync(context)
            }
            onDismiss?.invoke()
        }

        bindViews(view)

        // Extraer sprites/textos ÚNICAMENTE cuando se abre desde un juego Pokémon activo.
        // En modo Solo Bóveda (Biblioteca), usar solo caché existente sin escanear ROMs.
        if (isVaultOnlyMode) {
            PkLegalityAndDataEngine.ensureFallbackTablesReady()
        } else {
            PkLegalityAndDataEngine.ensureLoadedForActiveGame(
                context, activeConsole, activeRomUri, activeRomTitle
            ) {
                getCurrentSelectedMonster()?.let { inspectMonster(it) }
            }
            PkRomIconRenderer.setOnSpritesExtractedListener {
                gameAdapter.notifyDataSetChanged()
                vaultAdapter.notifyDataSetChanged()
                getCurrentSelectedMonster()?.let { inspectMonster(it) }
            }
            PkRomIconRenderer.triggerActiveGameExtraction(context, activeConsole, activeRomUri, activeRomTitle)
        }

        if (isVaultOnlyMode) {
            selectedIsGame = false
            layoutCartridgeSelectorRow.visibility = View.GONE
            layoutTransferActionsRow.visibility = View.GONE
            btnViewModeToggle.visibility = View.GONE
            btnSaveAndSync.visibility = View.GONE
            btnRestoreBackup.visibility = View.GONE
            panelGameBox.visibility = View.GONE
            panelVaultBox.visibility = View.VISIBLE
            txtVaultSubtitle.text = context.getString(R.string.pkv_subtitle_vault_only)
            txtStatusFeedback.text = context.getString(R.string.pkv_status_vault_only)
        } else {
            setupCartridgeList()
        }
        setupListeners(view)
        loadVaultBox(currentVaultBoxIndex)

        dlg.show()
        applyResponsiveWindowDimensions(dlg)
    }

    private fun applyResponsiveWindowDimensions(dlg: AlertDialog) {
        val dm = context.resources.displayMetrics
        val targetW = (dm.widthPixels * 0.96f).toInt()
        val targetH = (dm.heightPixels * 0.92f).toInt()
        dlg.window?.setLayout(targetW, targetH)
        dlg.window?.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)

        updateViewModeLayout()
    }

    private fun bindViews(view: View) {
        btnViewModeToggle = view.findViewById(R.id.btnViewModeToggle)
        layoutCartridgeSelectorRow = view.findViewById(R.id.layoutCartridgeSelectorRow)
        layoutTransferActionsRow = view.findViewById(R.id.layoutTransferActionsRow)
        txtVaultSubtitle = view.findViewById(R.id.txtVaultSubtitle)
        panelGameBox = view.findViewById(R.id.panelGameBox)
        panelVaultBox = view.findViewById(R.id.panelVaultBox)
        spinnerCartridges = view.findViewById(R.id.spinnerCartridges)
        txtGameBoxTitle = view.findViewById(R.id.txtGameBoxTitle)
        txtVaultBoxTitle = view.findViewById(R.id.txtVaultBoxTitle)
        gridGameSlots = view.findViewById(R.id.gridGameSlots)
        gridVaultSlots = view.findViewById(R.id.gridVaultSlots)
        imgInspectorBadge = view.findViewById(R.id.imgInspectorBadge)
        txtInspectorTitle = view.findViewById(R.id.txtInspectorTitle)
        txtInspectorTrainer = view.findViewById(R.id.txtInspectorTrainer)
        txtInspectorStats = view.findViewById(R.id.txtInspectorStats)
        txtInspectorMoves = view.findViewById(R.id.txtInspectorMoves)
        txtStatusFeedback = view.findViewById(R.id.txtStatusFeedback)
        btnDepositToVault = view.findViewById(R.id.btnDepositToVault)
        btnWithdrawFromVault = view.findViewById(R.id.btnWithdrawFromVault)
        btnSaveAndSync = view.findViewById(R.id.btnSaveAndSync)
        btnRestoreBackup = view.findViewById(R.id.btnRestoreBackup)

        btnToggleEditLock = view.findViewById(R.id.btnToggleEditLock)
        imgEditLockIcon = view.findViewById(R.id.imgEditLockIcon)
        txtEditLockLabel = view.findViewById(R.id.txtEditLockLabel)
        imgLegalitySemaphore = view.findViewById(R.id.imgLegalitySemaphore)
        txtLegalityStatus = view.findViewById(R.id.txtLegalityStatus)
        txtLegalityDetails = view.findViewById(R.id.txtLegalityDetails)
        btnAutoFixLegality = view.findViewById(R.id.btnAutoFixLegality)
        layoutVaultSpecialActions = view.findViewById(R.id.layoutVaultSpecialActions)
        btnCloneToVault = view.findViewById(R.id.btnCloneToVault)
        btnCreateInVault = view.findViewById(R.id.btnCreateInVault)
        btnDeleteFromVault = view.findViewById(R.id.btnDeleteFromVault)
        layoutEditorControls = view.findViewById(R.id.layoutEditorControls)
        imgShinyVector = view.findViewById(R.id.imgShinyVector)
        txtShinyToggle = view.findViewById(R.id.txtShinyToggle)
        btnEditTrainerOt = view.findViewById(R.id.btnEditTrainerOt)
        btnSyncRtcClock = view.findViewById(R.id.btnSyncRtcClock)
        btnEditGender = view.findViewById(R.id.btnEditGender)
        btnEditPokerus = view.findViewById(R.id.btnEditPokerus)
        btnEditOriginMeta = view.findViewById(R.id.btnEditOriginMeta)

        btnMoveSlots = arrayOf(
            view.findViewById(R.id.btnMoveSlot1),
            view.findViewById(R.id.btnMoveSlot2),
            view.findViewById(R.id.btnMoveSlot3),
            view.findViewById(R.id.btnMoveSlot4)
        )
        imgMoveSems = arrayOf(
            view.findViewById(R.id.imgMoveSem1),
            view.findViewById(R.id.imgMoveSem2),
            view.findViewById(R.id.imgMoveSem3),
            view.findViewById(R.id.imgMoveSem4)
        )
        txtMoveSlots = arrayOf(
            view.findViewById(R.id.txtMoveSlot1),
            view.findViewById(R.id.txtMoveSlot2),
            view.findViewById(R.id.txtMoveSlot3),
            view.findViewById(R.id.txtMoveSlot4)
        )

        gameAdapter = SlotAdapter(isGameGrid = true)
        vaultAdapter = SlotAdapter(isGameGrid = false)
        gridGameSlots.adapter = gameAdapter
        gridVaultSlots.adapter = vaultAdapter
    }

    private fun updateViewModeLayout() {
        if (isVaultOnlyMode) {
            viewMode = 2
            btnViewModeToggle.visibility = View.GONE
            panelGameBox.visibility = View.GONE
            panelVaultBox.visibility = View.VISIBLE
            panelVaultBox.requestLayout()
            gridVaultSlots.post { adjustGridHeightForColumns(gridVaultSlots) }
            return
        }
        when (viewMode) {
            0 -> {
                btnViewModeToggle.text = context.getString(R.string.pkv_view_dual)
                panelGameBox.visibility = View.VISIBLE
                panelVaultBox.visibility = View.VISIBLE
                (panelGameBox.layoutParams as? LinearLayout.LayoutParams)?.weight = 1f
                (panelVaultBox.layoutParams as? LinearLayout.LayoutParams)?.weight = 1f
            }
            1 -> {
                btnViewModeToggle.text = context.getString(R.string.pkv_view_game)
                panelGameBox.visibility = View.VISIBLE
                panelVaultBox.visibility = View.GONE
            }
            2 -> {
                btnViewModeToggle.text = context.getString(R.string.pkv_view_vault)
                panelGameBox.visibility = View.GONE
                panelVaultBox.visibility = View.VISIBLE
            }
        }
        panelGameBox.requestLayout()
        panelVaultBox.requestLayout()
        gridGameSlots.post { adjustGridHeightForColumns(gridGameSlots) }
        gridVaultSlots.post { adjustGridHeightForColumns(gridVaultSlots) }
    }

    private fun adjustGridHeightForColumns(grid: GridView) {
        val dm = context.resources.displayMetrics
        val density = dm.density
        val isLandscape = dm.widthPixels > dm.heightPixels
        var w = grid.width
        if (w <= 0) {
            val totalW = (dm.widthPixels * 0.96f).toInt() - (32 * density).toInt()
            w = if (viewMode == 0) (totalW / 2) else totalW
        }
        val spacingPx = (2 * density).toInt()
        val rawColWidth = (w - (spacingPx * 5)) / 6
        val maxColPx = if (isLandscape) (34 * density).toInt() else (58 * density).toInt()
        val minColPx = (22 * density).toInt()
        val colWidth = rawColWidth.coerceIn(minColPx, maxColPx)
        val desiredHeight = (colWidth * 5) + (spacingPx * 6) + (6 * density).toInt()
        val lp = grid.layoutParams
        if (lp != null && lp.height != desiredHeight) {
            lp.height = desiredHeight
            grid.layoutParams = lp
        }
    }

    private fun getCurrentSelectedMonster(): UniversalMonster? {
        if (selectedSlotIndex !in 0..29) return null
        return if (selectedIsGame) currentGameMonsters[selectedSlotIndex] else currentVaultMonsters[selectedSlotIndex]
    }

    private fun persistCurrentSelectedMonsterModification(mon: UniversalMonster) {
        mon.isEdited = true
        mon.rawGen3Bytes = null
        mon.rawNdsBytes = null
        mon.raw3dsBytes = null
        if (selectedIsGame) {
            if (!applySlotMutationSafely(selectedSlotIndex, mon)) {
                return
            }
            gameAdapter.notifyDataSetChanged()
        } else {
            db.saveMonster(mon)
            vaultAdapter.notifyDataSetChanged()
        }
        inspectMonster(mon)
    }

    private fun setupCartridgeList() {
        cartridgeList.clear()
        knownTrainersById.clear()
        defaultGen1TrainerName = null

        if (activeSaveFile != null || !activeRomTitle.isNullOrBlank()) {
            val title = activeRomTitle ?: activeSaveFile?.nameWithoutExtension ?: "Game"
            val console = activeConsole ?: ConsoleType.GBA
            val primaryFile = activeSaveFile ?: if (console == ConsoleType.N3DS) {
                val lower = title.lowercase()
                Pk3dsSaveEngine.discover3dsPokemonSaves(context).firstOrNull { entry ->
                    val dLower = entry.displayTitle.lowercase()
                    lower.contains(dLower) || dLower.contains(lower) ||
                        (lower.contains("pokemon y") && entry.titleIdLow == "00055e00") ||
                        (lower.contains("pokemon x") && entry.titleIdLow == "00055d00")
                }?.saveFile
            } else {
                CartridgeManager.getSaveFile(context, title, 0L)
            }
            if (primaryFile != null) {
                cartridgeList.add(CartridgeEntry("[EN CURSO] $title", primaryFile, console, title))
            }
        }

        val allGames = CartridgeManager.getSavedGames(context)
        val pkGames = allGames.filter { it.console in listOf(ConsoleType.GB, ConsoleType.GBA, ConsoleType.NDS) }

        for (g in pkGames) {
            val save = CartridgeManager.getSaveFile(context, g.title, g.crc32)
            if (save.exists() && save.length() > 0 &&
                PkSaveEngine.detectGeneration(save) != PkSaveEngine.SaveGeneration.UNKNOWN &&
                cartridgeList.none { it.saveFile.absolutePath == save.absolutePath }
            ) {
                cartridgeList.add(CartridgeEntry("${g.console.displayName}: ${g.title}", save, g.console, g.title))
            }
        }

        val savesDir = CartridgeManager.getSavesDir(context)
        val files = savesDir.listFiles { _, name ->
            val lower = name.lowercase()
            lower.endsWith(".sav") || lower.endsWith(".srm") || lower.endsWith(".dsv")
        } ?: emptyArray()
        for (f in files) {
            if (f.name.lowercase().contains("_temp.")) continue
            if (cartridgeList.any { it.saveFile.absolutePath == f.absolutePath }) continue
            val detGen = PkSaveEngine.detectGeneration(f)
            runCatching {
                Log.i("PkVault", "SaveScan file='${f.name}' size=${f.length()} gen=${detGen.name}")
            }
            if (detGen == PkSaveEngine.SaveGeneration.UNKNOWN) continue
            val assumedConsole = when (detGen) {
                PkSaveEngine.SaveGeneration.GEN1,
                PkSaveEngine.SaveGeneration.GEN2 -> ConsoleType.GB
                PkSaveEngine.SaveGeneration.GEN3 -> ConsoleType.GBA
                PkSaveEngine.SaveGeneration.GEN4_DP,
                PkSaveEngine.SaveGeneration.GEN4_PT,
                PkSaveEngine.SaveGeneration.GEN4_HGSS,
                PkSaveEngine.SaveGeneration.GEN5_BW,
                PkSaveEngine.SaveGeneration.GEN5_B2W2 -> ConsoleType.NDS
                PkSaveEngine.SaveGeneration.GEN6_XY,
                PkSaveEngine.SaveGeneration.GEN6_ORAS,
                PkSaveEngine.SaveGeneration.GEN7_SM,
                PkSaveEngine.SaveGeneration.GEN7_USUM -> ConsoleType.N3DS
                else -> ConsoleType.GB
            }
            cartridgeList.add(CartridgeEntry("${assumedConsole.displayName}: ${f.nameWithoutExtension}", f, assumedConsole, f.nameWithoutExtension))
        }

        // Auto-discover 3DS Pokémon saves inside Azahar RF's SDMC directory
        for (s3ds in Pk3dsSaveEngine.discover3dsPokemonSaves(context)) {
            if (cartridgeList.none { it.saveFile.absolutePath == s3ds.saveFile.absolutePath }) {
                cartridgeList.add(
                    CartridgeEntry(
                        "${ConsoleType.N3DS.displayName}: ${s3ds.displayTitle}",
                        s3ds.saveFile,
                        ConsoleType.N3DS,
                        s3ds.displayTitle
                    )
                )
            }
        }

        for (entry in cartridgeList) {
            try {
                val gen = PkSaveEngine.detectGeneration(entry.saveFile)
                val bytes = entry.saveFile.readBytes()
                when (gen) {
                    PkSaveEngine.SaveGeneration.GEN1 -> {
                        val tid = PkSaveEngine.getGen1PlayerId(bytes)
                        val name = PkSaveEngine.getGen1PlayerName(bytes)
                        if (!PkSaveEngine.isGenericPlaceholderTrainerName(name)) {
                            knownTrainersById[tid] = name
                            if (defaultGen1TrainerName == null) defaultGen1TrainerName = name
                        }
                    }
                    PkSaveEngine.SaveGeneration.GEN2 -> {
                        val tid = PkSaveEngine.getGen2PlayerId(bytes)
                        val name = PkSaveEngine.getGen2PlayerName(bytes)
                        if (!PkSaveEngine.isGenericPlaceholderTrainerName(name)) {
                            knownTrainersById[tid] = name
                        }
                    }
                    PkSaveEngine.SaveGeneration.GEN3 -> {
                        val tid = PkSaveEngine.getGen3PlayerId(bytes)
                        val name = PkSaveEngine.getGen3PlayerName(bytes)
                        if (!PkSaveEngine.isGenericPlaceholderTrainerName(name)) {
                            knownTrainersById[tid] = name
                        }
                    }
                    PkSaveEngine.SaveGeneration.GEN4_DP,
                    PkSaveEngine.SaveGeneration.GEN4_PT,
                    PkSaveEngine.SaveGeneration.GEN4_HGSS,
                    PkSaveEngine.SaveGeneration.GEN5_BW,
                    PkSaveEngine.SaveGeneration.GEN5_B2W2 -> {
                        val tid = PkNdsSaveEngine.getPlayerId(bytes, gen)
                        val name = PkNdsSaveEngine.getPlayerName(bytes, gen)
                        if (!PkSaveEngine.isGenericPlaceholderTrainerName(name)) {
                            knownTrainersById[tid] = name
                        }
                    }
                    PkSaveEngine.SaveGeneration.GEN6_XY,
                    PkSaveEngine.SaveGeneration.GEN6_ORAS,
                    PkSaveEngine.SaveGeneration.GEN7_SM,
                    PkSaveEngine.SaveGeneration.GEN7_USUM -> {
                        val tid = Pk3dsSaveEngine.getPlayerId(bytes, gen)
                        val name = Pk3dsSaveEngine.getPlayerName(bytes, gen)
                        if (!PkSaveEngine.isGenericPlaceholderTrainerName(name)) {
                            knownTrainersById[tid] = name
                        }
                    }
                    else -> {}
                }
            } catch (_: Exception) {}
        }

        if (cartridgeList.isEmpty()) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("No compatible GB / GBC / GBA / NDS / 3DS saves detected.", "No se detectaron partidas compatibles de GB / GBC / GBA / NDS / 3DS.")
            return
        }

        val adapter = ArrayAdapter(
            context,
            android.R.layout.simple_spinner_dropdown_item,
            cartridgeList.map { it.displayName }
        )
        spinnerCartridges.adapter = adapter
        spinnerCartridges.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) {
                val target = cartridgeList[position]
                if (selectedCartridge?.saveFile?.absolutePath == target.saveFile.absolutePath) return
                if (isCartridgeDirty) {
                    saveChangesToCartridge()
                }
                loadCartridge(target)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        loadCartridge(cartridgeList[0])
    }

    private fun resolveFallbackTrainerForMonster(mon: UniversalMonster): String? {
        knownTrainersById[mon.otId]?.let { return it }
        if (mon.sourceGen == 1 && !defaultGen1TrainerName.isNullOrBlank()) {
            return defaultGen1TrainerName
        }
        return null
    }

    private fun getDetectedTargetGenOrNull(): Int? {
        return currentSaveGen.generationNumber.takeIf { it > 0 }
    }

    private fun getTargetGenNumber(): Int {
        return getDetectedTargetGenOrNull()
            ?: getCurrentSelectedMonster()?.sourceGen?.coerceIn(1, 7)
            ?: 7
    }

    private fun loadCartridge(entry: CartridgeEntry) {
        selectedCartridge = entry
        isCartridgeDirty = false
        hasBackupCreatedForCurrentCart = false
        currentSaveGen = PkSaveEngine.SaveGeneration.UNKNOWN

        val file = entry.saveFile
        if (!file.exists() || file.length() == 0L) {
            txtStatusFeedback.text = context.getString(R.string.pkv_no_save_yet, entry.title)
            currentSaveBytes = null
            currentGameMonsters.fill(null)
            gameAdapter.notifyDataSetChanged()
            return
        }

        currentSaveGen = PkSaveEngine.detectGeneration(file)
        if (currentSaveGen == PkSaveEngine.SaveGeneration.UNKNOWN) {
            txtStatusFeedback.text = context.getString(R.string.pkv_no_save_yet, entry.title)
            currentSaveBytes = null
            currentGameMonsters.fill(null)
            gameAdapter.notifyDataSetChanged()
            return
        }
        val bytes = ByteArray(file.length().toInt())
        FileInputStream(file).use { it.read(bytes) }
        currentSaveBytes = bytes
        updateRestoreBackupVisibility()

        val isRtcSupported = PkSaveEngine.isRtcCompatibleCartridge(currentSaveGen, entry.title, bytes)
        btnSyncRtcClock.visibility = if (isRtcSupported) View.VISIBLE else View.GONE

        currentGameBoxIndex = PkSaveEngine.getActiveBoxIndex(bytes, currentSaveGen)

        if (entry.console == ConsoleType.GBA) {
            PkLegalityAndDataEngine.ensureLoaded(context, entry.title) {
                getCurrentSelectedMonster()?.let { inspectMonster(it) }
            }
        }

        txtStatusFeedback.text = "Cargado: ${entry.displayName} [Gen: ${currentSaveGen.name}]"
        loadGameBox(currentGameBoxIndex)
        getCurrentSelectedMonster()?.let { inspectMonster(it) }
    }

    private fun loadGameBox(boxIndex: Int) {
        val bytes = currentSaveBytes ?: return
        currentGameBoxIndex = boxIndex

        val customBoxName = PkSaveEngine.getBoxName(bytes, currentSaveGen, boxIndex)
        txtGameBoxTitle.text = if (customBoxName.isNotBlank()) {
            com.retrosnes.emulator.ui.AppLanguageManager.tr("GAME: BOX ${boxIndex + 1} ($customBoxName)", "JUEGO: CAJA ${boxIndex + 1} ($customBoxName)")
        } else {
            com.retrosnes.emulator.ui.AppLanguageManager.tr("GAME: BOX ${boxIndex + 1}", "JUEGO: CAJA ${boxIndex + 1}")
        }

        val monsters = when (currentSaveGen) {
            PkSaveEngine.SaveGeneration.GEN1 -> PkSaveEngine.readGen1Box(bytes, boxIndex)
            PkSaveEngine.SaveGeneration.GEN2 -> PkSaveEngine.readGen2Box(bytes, boxIndex)
            PkSaveEngine.SaveGeneration.GEN3 -> PkSaveEngine.readGen3Box(bytes, boxIndex)
            PkSaveEngine.SaveGeneration.GEN4_DP,
            PkSaveEngine.SaveGeneration.GEN4_PT,
            PkSaveEngine.SaveGeneration.GEN4_HGSS,
            PkSaveEngine.SaveGeneration.GEN5_BW,
            PkSaveEngine.SaveGeneration.GEN5_B2W2 -> PkNdsSaveEngine.readNdsBox(bytes, currentSaveGen, boxIndex)
            PkSaveEngine.SaveGeneration.GEN6_XY,
            PkSaveEngine.SaveGeneration.GEN6_ORAS,
            PkSaveEngine.SaveGeneration.GEN7_SM,
            PkSaveEngine.SaveGeneration.GEN7_USUM -> Pk3dsSaveEngine.read3dsBox(bytes, currentSaveGen, boxIndex)
            else -> emptyList()
        }

        var boxHealed = false
        for (i in 0 until 30) {
            val mon = monsters.getOrNull(i)
            if (mon != null) {
                val fallbackTrainer = resolveFallbackTrainerForMonster(mon)
                if (PkSaveEngine.repairLegacyCorruptedMonster(mon, fallbackTrainer)) {
                    boxHealed = true
                }
            }
            currentGameMonsters[i] = mon
        }

        if (boxHealed) {
            flushGameMonstersToBuffer()
            isCartridgeDirty = true
            persistSaveBytesToDiskOnly()
        }

        gameAdapter.notifyDataSetChanged()
        gridGameSlots.post { adjustGridHeightForColumns(gridGameSlots) }
    }

    private fun loadVaultBox(boxIndex: Int) {
        currentVaultBoxIndex = boxIndex.coerceIn(0, 9)
        txtVaultBoxTitle.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("VAULT: BOX ${currentVaultBoxIndex + 1}", "BÓVEDA: CAJA ${currentVaultBoxIndex + 1}")

        val map = db.getMonstersInBox(currentVaultBoxIndex)
        for (i in 0 until 30) {
            val mon = map[i]
            if (mon != null) {
                val fallbackTrainer = resolveFallbackTrainerForMonster(mon)
                if (PkSaveEngine.repairLegacyCorruptedMonster(mon, fallbackTrainer)) {
                    db.saveMonster(mon)
                }
            }
            currentVaultMonsters[i] = mon
        }
        vaultAdapter.notifyDataSetChanged()
        gridVaultSlots.post { adjustGridHeightForColumns(gridVaultSlots) }
    }

    private fun setupListeners(view: View) {
        view.findViewById<View>(R.id.btnClosePkVault).setOnClickListener {
            if (isCartridgeDirty) saveChangesToCartridge()
            dialog?.dismiss()
        }
        view.findViewById<View>(R.id.btnExitVault).setOnClickListener {
            if (isCartridgeDirty) saveChangesToCartridge()
            dialog?.dismiss()
        }

        // Conmutador de Vista Adaptativa (Dual / Juego Grande / Bóveda Grande)
        btnViewModeToggle.setOnClickListener {
            viewMode = (viewMode + 1) % 3
            updateViewModeLayout()
        }

        // Candado Vectorial para Desbloquear/Bloquear el Modo Editor
        btnToggleEditLock.setOnClickListener {
            isEditorUnlocked = !isEditorUnlocked
            updateEditorLockUI()
            val mon = getCurrentSelectedMonster()
            if (isEditorUnlocked) {
                txtStatusFeedback.text = if (mon != null) {
                    com.retrosnes.emulator.ui.AppLanguageManager.tr("Editor Mode UNLOCKED for ${mon.displayName}. Tap any move or attribute.", "Modo Editor DESBLOQUEADO para ${mon.displayName}. Toca cualquier ataque o atributo.")
                } else {
                    com.retrosnes.emulator.ui.AppLanguageManager.tr("Editor Mode UNLOCKED. Select a Pokémon to edit its attributes or moves.", "Modo Editor DESBLOQUEADO. Selecciona un Pokémon para editar sus atributos o ataques.")
                }
            } else {
                txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Editor Mode LOCKED (Protection against accidental edits).", "Modo Editor BLOQUEADO (Protección contra cambios accidentales).")
            }
        }

        // Auto-Legalizar Criatura
        btnAutoFixLegality.setOnClickListener {
            val mon = getCurrentSelectedMonster() ?: return@setOnClickListener
            if (selectedIsGame && currentSaveGen != PkSaveEngine.SaveGeneration.UNKNOWN) {
                PkLegalityAndDataEngine.autoFixMonsterToLegal(mon, currentSaveGen)
                if (!applySlotMutationSafely(selectedSlotIndex, mon)) return@setOnClickListener
                gameAdapter.notifyDataSetChanged()
            } else {
                val fixGen = maxOf(mon.sourceGen.coerceIn(1, 7), PkLegalityAndDataEngine.minDebutGenForSpecies(mon.nationalDex))
                PkLegalityAndDataEngine.autoFixMonsterToLegal(mon, fixGen)
                db.saveMonster(mon)
                vaultAdapter.notifyDataSetChanged()
            }
            inspectMonster(mon)
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("${mon.displayName} auto-adjusted to 100% legal parameters.", "${mon.displayName} auto-ajustado a parámetros 100% legales.")
        }

        // 4 Slots de Ataques (Al tocar con el candado abierto abre el Selector de Ataques Ordenado con Semáforo)
        for (slotIdx in 0..3) {
            btnMoveSlots[slotIdx].setOnClickListener {
                val mon = getCurrentSelectedMonster()
                if (mon == null) {
                    txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Select a Pokémon from a box first.", "Selecciona primero un Pokémon de una caja.")
                    return@setOnClickListener
                }
                if (!isEditorUnlocked) {
                    txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Tap the [LOCKED] padlock at the top right to enable move editing.", "Toca el CANDADO [BLOQUEADO] arriba a la derecha para habilitar la edición de ataques.")
                    return@setOnClickListener
                }
                showMoveSelectorDialog(mon, slotIdx)
            }
        }

        // Controles de Nivel en Modo Editor
        view.findViewById<View>(R.id.btnLvlMinus10).setOnClickListener { adjustMonsterLevel(-10) }
        view.findViewById<View>(R.id.btnLvlMinus1).setOnClickListener { adjustMonsterLevel(-1) }
        view.findViewById<View>(R.id.btnLvlPlus1).setOnClickListener { adjustMonsterLevel(+1) }
        view.findViewById<View>(R.id.btnLvlPlus10).setOnClickListener { adjustMonsterLevel(+10) }
        view.findViewById<View>(R.id.btnLvlMax100).setOnClickListener { setMonsterExactLevel(100) }

        // Toggle Shiny con Estrella Vectorial
        view.findViewById<View>(R.id.btnToggleShiny).setOnClickListener {
            val mon = getCurrentSelectedMonster() ?: return@setOnClickListener
            if (!isEditorUnlocked) return@setOnClickListener
            mon.isShiny = !mon.isShiny
            if (mon.isShiny && (selectedIsGame && currentSaveGen != PkSaveEngine.SaveGeneration.GEN3)) {
                mon.ivAtk = 31
                mon.ivDef = 21
                mon.ivSpd = 21
                mon.ivSpa = 21
                mon.ivSpdDef = 21
            }
            persistCurrentSelectedMonsterModification(mon)
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("${mon.displayName}: Shiny = ${if (mon.isShiny) "YES" else "NO"}.", "${mon.displayName}: Estado Variocolor (Shiny) = ${if (mon.isShiny) "SÍ" else "NO"}.")
        }

        // Selector de Naturaleza
        view.findViewById<View>(R.id.btnEditNature).setOnClickListener {
            val mon = getCurrentSelectedMonster() ?: return@setOnClickListener
            if (!isEditorUnlocked) return@setOnClickListener
            showNatureSelectorDialog(mon)
        }

        // Selector de Objeto Equipado
        view.findViewById<View>(R.id.btnEditHeldItem).setOnClickListener {
            val mon = getCurrentSelectedMonster() ?: return@setOnClickListener
            if (!isEditorUnlocked) return@setOnClickListener
            showHeldItemSelectorDialog(mon)
        }

        // Selector de Poké Ball
        view.findViewById<View>(R.id.btnEditPokeBall).setOnClickListener {
            val mon = getCurrentSelectedMonster() ?: return@setOnClickListener
            if (!isEditorUnlocked) return@setOnClickListener
            showPokeBallSelectorDialog(mon)
        }

        // Botones de IVs / EVs
        view.findViewById<View>(R.id.btnMaxIvs31).setOnClickListener {
            val mon = getCurrentSelectedMonster() ?: return@setOnClickListener
            if (!isEditorUnlocked) return@setOnClickListener
            mon.ivHp = 31
            mon.ivAtk = 31
            mon.ivDef = 31
            mon.ivSpd = 31
            mon.ivSpa = 31
            mon.ivSpdDef = 31
            persistCurrentSelectedMonsterModification(mon)
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("${mon.displayName}: All IVs set to 31 (Legal Max).", "${mon.displayName}: Todos los IVs ajustados a 31 (Máximo Legal).")
        }

        view.findViewById<View>(R.id.btnEditCustomIvs).setOnClickListener {
            val mon = getCurrentSelectedMonster() ?: return@setOnClickListener
            if (!isEditorUnlocked) return@setOnClickListener
            showCustomStatsEditorDialog(mon)
        }

        // Fila 4: Editor de Entrenador (OT / Apodo) y Sincronizador de Reloj (RTC)
        btnEditTrainerOt.setOnClickListener {
            val mon = getCurrentSelectedMonster() ?: return@setOnClickListener
            if (!isEditorUnlocked) return@setOnClickListener
            showTrainerOtEditorDialog(mon)
        }

        btnSyncRtcClock.setOnClickListener {
            if (!isEditorUnlocked) return@setOnClickListener
            showRtcSyncDialog()
        }

        // Fila 5: Género, Pokérus y Origen / Fecha / Idioma / Habilidad / Forma
        btnEditGender.setOnClickListener {
            val mon = getCurrentSelectedMonster() ?: return@setOnClickListener
            if (!isEditorUnlocked) return@setOnClickListener
            val allowed = PkLegalityAndDataEngine.getAllowedGendersForSpecies(mon.nationalDex)
            if (allowed.size <= 1) {
                val fixed = allowed.first()
                mon.gender = fixed
                persistCurrentSelectedMonsterModification(mon)
                txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("${mon.displayName}: fixed species gender (${formatGenderLabel(fixed)}).", "${mon.displayName}: género fijo por especie (${formatGenderLabel(fixed)}).")
                return@setOnClickListener
            }
            val curIdx = allowed.indexOf(mon.gender)
            val next = allowed[(curIdx + 1) % allowed.size]
            mon.gender = next
            persistCurrentSelectedMonsterModification(mon)
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("${mon.displayName}: gender changed to ${formatGenderLabel(next)}.", "${mon.displayName}: género cambiado a ${formatGenderLabel(next)}.")
        }

        btnEditPokerus.setOnClickListener {
            val mon = getCurrentSelectedMonster() ?: return@setOnClickListener
            if (!isEditorUnlocked) return@setOnClickListener
            mon.pokerus = when {
                mon.pokerus == 0 -> 0x13 // Strain 1, 3 days remaining (Active)
                (mon.pokerus and 0x0F) > 0 -> 0x10 // Strain 1, 0 days (Cured)
                else -> 0x00 // Clean
            }
            persistCurrentSelectedMonsterModification(mon)
            txtStatusFeedback.text = "${mon.displayName}: Pokérus = ${formatPokerusLabel(mon.pokerus)}."
        }

        btnEditOriginMeta.setOnClickListener {
            val mon = getCurrentSelectedMonster() ?: return@setOnClickListener
            if (!isEditorUnlocked) return@setOnClickListener
            showOriginMetadataEditorDialog(mon)
        }

        // Navegación de Cajas de Juego (12 Gen 1, 14 Gen 2/3, 18 Gen 4, 24 Gen 5)
        view.findViewById<View>(R.id.btnGameBoxPrev).setOnClickListener {
            val maxBoxes = currentSaveGen.maxBoxes.coerceAtLeast(1)
            if (currentGameBoxIndex > 0) {
                loadGameBox(currentGameBoxIndex - 1)
            } else {
                loadGameBox(maxBoxes - 1)
            }
        }
        view.findViewById<View>(R.id.btnGameBoxNext).setOnClickListener {
            val maxBoxes = currentSaveGen.maxBoxes.coerceAtLeast(1)
            if (currentGameBoxIndex < maxBoxes - 1) {
                loadGameBox(currentGameBoxIndex + 1)
            } else {
                loadGameBox(0)
            }
        }

        // Navegación de Cajas del Banco (10 cajas)
        view.findViewById<View>(R.id.btnVaultBoxPrev).setOnClickListener {
            if (currentVaultBoxIndex > 0) {
                loadVaultBox(currentVaultBoxIndex - 1)
            } else {
                loadVaultBox(9)
            }
        }
        view.findViewById<View>(R.id.btnVaultBoxNext).setOnClickListener {
            if (currentVaultBoxIndex < 9) {
                loadVaultBox(currentVaultBoxIndex + 1)
            } else {
                loadVaultBox(0)
            }
        }

        btnSaveAndSync.setOnClickListener {
            saveChangesToCartridge()
        }

        btnRestoreBackup.setOnClickListener {
            confirmAndRestoreBackup()
        }

        btnDepositToVault.setOnClickListener {
            depositSelectedToVault()
        }

        btnWithdrawFromVault.setOnClickListener {
            withdrawSelectedToGame()
        }

        btnCloneToVault.setOnClickListener {
            cloneSelectedMonsterToVault()
        }

        btnCreateInVault.setOnClickListener {
            showCreateMonsterInVaultDialog()
        }

        btnDeleteFromVault.setOnClickListener {
            deleteSelectedMonsterFromVault()
        }
    }

    private fun updateEditorLockUI() {
        if (isEditorUnlocked) {
            imgEditLockIcon.setImageResource(R.drawable.ic_pkvault_lock_open)
            txtEditLockLabel.text = "EDITOR ON"
            txtEditLockLabel.setTextColor(Color.parseColor("#00E676"))
            btnToggleEditLock.setBackgroundColor(Color.parseColor("#183328"))
            layoutVaultSpecialActions.visibility = View.VISIBLE
            layoutEditorControls.visibility = View.VISIBLE
        } else {
            imgEditLockIcon.setImageResource(R.drawable.ic_pkvault_lock_closed)
            txtEditLockLabel.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("LOCKED", "BLOQUEADO")
            txtEditLockLabel.setTextColor(Color.parseColor("#B0BEC5"))
            btnToggleEditLock.setBackgroundColor(Color.parseColor("#262634"))
            layoutVaultSpecialActions.visibility = View.GONE
            layoutEditorControls.visibility = View.GONE
        }
    }

    private fun adjustMonsterLevel(delta: Int) {
        val mon = getCurrentSelectedMonster() ?: return
        if (!isEditorUnlocked) return
        val newLvl = (mon.level + delta).coerceIn(1, 100)
        setMonsterExactLevel(newLvl)
    }

    private fun setMonsterExactLevel(newLvl: Int) {
        val mon = getCurrentSelectedMonster() ?: return
        if (!isEditorUnlocked) return
        mon.level = newLvl.coerceIn(1, 100)
        mon.exp = PkSaveEngine.getExpForLevel(mon.nationalDex, mon.level)
        persistCurrentSelectedMonsterModification(mon)
        txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("${mon.displayName}: Level updated to Lv.${mon.level} (EXP: ${mon.exp}).", "${mon.displayName}: Nivel actualizado a Lv.${mon.level} (EXP: ${mon.exp}).")
    }

    // -----------------------------------------------------------------------------------------
    // SELECTOR ORDENADO DE TODOS LOS ATAQUES CON BUSCADOR Y SEMÁFORO VECTORIAL
    // -----------------------------------------------------------------------------------------

    private fun buildSortedMoveCatalog(mon: UniversalMonster, targetGen: Int): List<MoveCatalogRow> {
        val rawMoves = PkLegalityAndDataEngine.getAllMovesForGen(maxOf(targetGen, mon.sourceGen).coerceIn(1, 7))
        val rows = ArrayList<MoveCatalogRow>(rawMoves.size)
        for (info in rawMoves) {
            val st = PkLegalityAndDataEngine.evaluateMoveForMonster(mon, info.id, targetGen)
            val tName = PkLegalityAndDataEngine.getTypeName(info.typeId)
            val desc = when (st) {
                PkLegalityAndDataEngine.MoveLegalityStatus.LEGAL_NATURAL ->
                    com.retrosnes.emulator.ui.AppLanguageManager.tr("Natural Legal (Learned by level-up or pre-evolution)", "Legal Natural (Aprendido por nivel o pre-evolución)")
                PkLegalityAndDataEngine.MoveLegalityStatus.LEGAL_TM_HM ->
                    com.retrosnes.emulator.ui.AppLanguageManager.tr("Legal via official TM / HM / Tutor", "Legal por MT / MO / Tutor oficial")
                PkLegalityAndDataEngine.MoveLegalityStatus.WARNING_HIGH_LEVEL ->
                    com.retrosnes.emulator.ui.AppLanguageManager.tr("Warning: Learned above Lv.${mon.level}", "Advertencia: Lo aprende a un nivel superior a Lv.${mon.level}")
                PkLegalityAndDataEngine.MoveLegalityStatus.WARNING_GEN_LOSS ->
                    com.retrosnes.emulator.ui.AppLanguageManager.tr("Warning: Does not exist in Gen $targetGen (removed on transfer)", "Advertencia: No existe en Gen $targetGen (se borrará al transferir)")
                PkLegalityAndDataEngine.MoveLegalityStatus.ILLEGAL ->
                    com.retrosnes.emulator.ui.AppLanguageManager.tr("Illegal: ${mon.speciesName} cannot learn this move", "Ilegal: ${mon.speciesName} no puede aprender este movimiento")
            }
            rows.add(MoveCatalogRow(info, st, tName, desc))
        }
        // Ordenar primero por estado del semáforo (Legales arriba, Advertencias en medio, Ilegales abajo) y luego alfabéticamente
        return rows.sortedWith(compareBy<MoveCatalogRow> { it.status.ordinal }.thenBy { it.info.name })
    }

    private fun showMoveSelectorDialog(mon: UniversalMonster, moveSlotIndex: Int) {
        val targetGen = getTargetGenNumber()
        val allCatalog = buildSortedMoveCatalog(mon, targetGen)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 24, 28, 20)
            setBackgroundColor(Color.parseColor("#181820"))
        }

        val titleView = TextView(context).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("SELECT MOVE #${moveSlotIndex + 1} • ${mon.displayName.uppercase()} (Lv.${mon.level})", "ELEGIR ATAQUE #${moveSlotIndex + 1} • ${mon.displayName.uppercase()} (Lv.${mon.level})")
            setTextColor(Color.WHITE)
            textSize = 13f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        root.addView(titleView)

        val subTitle = TextView(context).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Green = Legal / TM • Yellow = Level or Gen Warning • Red = Illegal", "Verde = Legal Natural / MT • Amarillo = Advertencia de Nivel o Gen • Rojo = Ilegal")
            setTextColor(Color.parseColor("#AAAAAA"))
            textSize = 9.5f
            typeface = Typeface.MONOSPACE
            setPadding(0, 4, 0, 10)
        }
        root.addView(subTitle)

        val searchRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val searchInput = EditText(context).apply {
            hint = com.retrosnes.emulator.ui.AppLanguageManager.tr("Search move or type (e.g. Thunder, Fire, TM)...", "Buscar ataque o tipo (ej. Rayo, Fuego, MT)...")
            setHintTextColor(Color.parseColor("#777788"))
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setBackgroundColor(Color.parseColor("#242430"))
            setPadding(16, 12, 16, 12)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        searchRow.addView(searchInput)

        var onlyLegalFilter = false
        val btnFilter = Button(context).apply {
            text = "TODOS (${allCatalog.size})"
            setTextColor(Color.parseColor("#00E5FF"))
            textSize = 9.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setBackgroundColor(Color.parseColor("#252538"))
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.marginStart = 10
            layoutParams = lp
        }
        searchRow.addView(btnFilter)
        root.addView(searchRow)

        val filteredList = mutableListOf<MoveCatalogRow>()
        filteredList.addAll(allCatalog)

        val listView = ListView(context).apply {
            divider = ColorDrawable(Color.parseColor("#282834"))
            dividerHeight = 1
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            lp.topMargin = 10
            layoutParams = lp
        }
        root.addView(listView)

        val moveDlgBuilder = AlertDialog.Builder(context)
        moveDlgBuilder.setView(root)
        val moveDlg = moveDlgBuilder.create()

        val listAdapter = object : BaseAdapter() {
            override fun getCount(): Int = filteredList.size + (if (moveSlotIndex > 0) 1 else 0)
            override fun getItem(position: Int): Any? {
                if (moveSlotIndex > 0 && position == 0) return null
                val idx = if (moveSlotIndex > 0) position - 1 else position
                return filteredList.getOrNull(idx)
            }
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val row = (convertView as? LinearLayout) ?: LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(12, 12, 12, 12)

                    val semImg = ImageView(context).apply {
                        id = android.R.id.icon
                        layoutParams = LinearLayout.LayoutParams(36, 36)
                    }
                    addView(semImg)

                    val textCol = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        lp.marginStart = 14
                        layoutParams = lp

                        val t1 = TextView(context).apply {
                            id = android.R.id.text1
                            setTextColor(Color.WHITE)
                            textSize = 11.5f
                            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                        }
                        val t2 = TextView(context).apply {
                            id = android.R.id.text2
                            setTextColor(Color.parseColor("#AAAAAA"))
                            textSize = 9.5f
                            typeface = Typeface.MONOSPACE
                        }
                        addView(t1)
                        addView(t2)
                    }
                    addView(textCol)
                }

                val semImg = row.findViewById<ImageView>(android.R.id.icon)
                val t1 = row.findViewById<TextView>(android.R.id.text1)
                val t2 = row.findViewById<TextView>(android.R.id.text2)

                val item = getItem(position) as? MoveCatalogRow
                if (item == null) {
                    semImg.setImageResource(R.drawable.ic_pkvault_semaphore_blue)
                    t1.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("[CLEAR THIS MOVE SLOT]", "[VACIAR ESTE SLOT DE ATAQUE]")
                    t1.setTextColor(Color.parseColor("#80D8FF"))
                    t2.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Leave this slot empty (0)", "Dejar esta ranura sin movimiento (0)")
                    row.setOnClickListener {
                        setMonsterMoveAtSlot(mon, moveSlotIndex, 0)
                        moveDlg.dismiss()
                    }
                } else {
                    when (item.status) {
                        PkLegalityAndDataEngine.MoveLegalityStatus.LEGAL_NATURAL,
                        PkLegalityAndDataEngine.MoveLegalityStatus.LEGAL_TM_HM -> {
                            semImg.setImageResource(R.drawable.ic_pkvault_semaphore_green)
                            t1.setTextColor(Color.parseColor("#E8F5E9"))
                        }
                        PkLegalityAndDataEngine.MoveLegalityStatus.WARNING_HIGH_LEVEL,
                        PkLegalityAndDataEngine.MoveLegalityStatus.WARNING_GEN_LOSS -> {
                            semImg.setImageResource(R.drawable.ic_pkvault_semaphore_yellow)
                            t1.setTextColor(Color.parseColor("#FFF8E1"))
                        }
                        PkLegalityAndDataEngine.MoveLegalityStatus.ILLEGAL -> {
                            semImg.setImageResource(R.drawable.ic_pkvault_semaphore_red)
                            t1.setTextColor(Color.parseColor("#FFEBEE"))
                        }
                    }

                    val pwrStr = if (item.info.power > 0) "Pwr:${item.info.power}" else "Estado"
                    t1.text = "${item.info.name}  [#${item.info.id} • ${item.typeName} • $pwrStr • PP:${item.info.pp}]"
                    t2.text = item.statusDescription

                    row.setOnClickListener {
                        setMonsterMoveAtSlot(mon, moveSlotIndex, item.info.id)
                        moveDlg.dismiss()
                    }
                }
                return row
            }
        }
        listView.adapter = listAdapter

        fun applyFilter() {
            val q = searchInput.text.toString().trim().lowercase()
            filteredList.clear()
            for (ev in allCatalog) {
                if (onlyLegalFilter) {
                    val isLeg = ev.status == PkLegalityAndDataEngine.MoveLegalityStatus.LEGAL_NATURAL ||
                            ev.status == PkLegalityAndDataEngine.MoveLegalityStatus.LEGAL_TM_HM
                    if (!isLeg) continue
                }
                if (q.isNotEmpty()) {
                    val matchName = ev.info.name.lowercase().contains(q)
                    val matchType = ev.typeName.lowercase().contains(q)
                    val matchReason = ev.statusDescription.lowercase().contains(q)
                    val matchId = ev.info.id.toString() == q
                    if (!matchName && !matchType && !matchReason && !matchId) continue
                }
                filteredList.add(ev)
            }
            listAdapter.notifyDataSetChanged()
        }

        btnFilter.setOnClickListener {
            onlyLegalFilter = !onlyLegalFilter
            btnFilter.text = if (onlyLegalFilter) com.retrosnes.emulator.ui.AppLanguageManager.tr("LEGAL ONLY", "SOLO LEGALES") else com.retrosnes.emulator.ui.AppLanguageManager.tr("ALL (${allCatalog.size})", "TODOS (${allCatalog.size})")
            btnFilter.setTextColor(if (onlyLegalFilter) Color.parseColor("#00E676") else Color.parseColor("#00E5FF"))
            applyFilter()
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        val btnCancel = Button(context).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("CLOSE SELECTOR", "CERRAR SELECTOR")
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2E2E38"))
            typeface = Typeface.MONOSPACE
            setOnClickListener { moveDlg.dismiss() }
        }
        root.addView(btnCancel)

        moveDlg.show()
        val dm = context.resources.displayMetrics
        moveDlg.window?.setLayout((dm.widthPixels * 0.94f).toInt(), (dm.heightPixels * 0.86f).toInt())
    }

    private fun setMonsterMoveAtSlot(mon: UniversalMonster, slotIdx: Int, newMoveId: Int) {
        when (slotIdx) {
            0 -> mon.move1 = if (newMoveId == 0) 33 else newMoveId
            1 -> mon.move2 = newMoveId
            2 -> mon.move3 = newMoveId
            3 -> mon.move4 = newMoveId
        }
        persistCurrentSelectedMonsterModification(mon)
        val moveName = if (newMoveId == 0) com.retrosnes.emulator.ui.AppLanguageManager.tr("None", "Ninguno") else PkLegalityAndDataEngine.getMoveInfo(newMoveId).name
        txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("${mon.displayName}: Move #${slotIdx + 1} changed to $moveName.", "${mon.displayName}: Ataque #${slotIdx + 1} cambiado a $moveName.")
    }

    // -----------------------------------------------------------------------------------------
    // SELECTORES DE NATURALEZA, OBJETO EQUIPADO, POKÉ BALL E IVs/EVs
    // -----------------------------------------------------------------------------------------

    private fun showNatureSelectorDialog(mon: UniversalMonster) {
        val natures = PkLegalityAndDataEngine.NATURE_NAMES.mapIndexed { idx, name ->
            if (idx == mon.effectiveNature) "$name (ACTUAL)" else name
        }.toTypedArray()

        AlertDialog.Builder(context)
            .setTitle(com.retrosnes.emulator.ui.AppLanguageManager.tr("Select Nature • ${mon.displayName}", "Seleccionar Naturaleza • ${mon.displayName}"))
            .setItems(natures) { _, which ->
                mon.nature = which
                persistCurrentSelectedMonsterModification(mon)
                val chosenName = PkLegalityAndDataEngine.NATURE_NAMES.getOrElse(which) { "Fuerte" }
                txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("${mon.displayName}: Nature changed to $chosenName.", "${mon.displayName}: Naturaleza cambiada a $chosenName.")
            }
            .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Cancel", "Cancelar"), null)
            .show()
    }

    private fun showHeldItemSelectorDialog(mon: UniversalMonster) {
        val effectiveSaveGen = if (selectedIsGame && currentSaveGen != PkSaveEngine.SaveGeneration.UNKNOWN) {
            currentSaveGen
        } else {
            when (mon.sourceGen) {
                1 -> PkSaveEngine.SaveGeneration.GEN1
                2 -> PkSaveEngine.SaveGeneration.GEN2
                3 -> PkSaveEngine.SaveGeneration.GEN3
                4 -> PkSaveEngine.SaveGeneration.GEN4_HGSS
                5 -> PkSaveEngine.SaveGeneration.GEN5_B2W2
                6 -> PkSaveEngine.SaveGeneration.GEN6_ORAS
                else -> PkSaveEngine.SaveGeneration.GEN7_USUM
            }
        }
        val catalogMap = PkLegalityAndDataEngine.getSelectableItemsForSaveGen(effectiveSaveGen)
        val entries = catalogMap.entries.toList()
        val labels = entries.map { (id, name) ->
            val currentTag = if (id == mon.heldItem) " [EQUIPADO]" else ""
            "$name (ID $id)$currentTag"
        }.toTypedArray()

        AlertDialog.Builder(context)
            .setTitle(com.retrosnes.emulator.ui.AppLanguageManager.tr("Equip Item (${effectiveSaveGen.displayName}) • ${mon.displayName}", "Equipar Objeto (${effectiveSaveGen.displayName}) • ${mon.displayName}"))
            .setItems(labels) { _, which ->
                val chosen = entries[which]
                mon.heldItem = chosen.key
                persistCurrentSelectedMonsterModification(mon)
                txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("${mon.displayName}: Held item = ${chosen.value}.", "${mon.displayName}: Objeto equipado = ${chosen.value}.")
            }
            .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Cancel", "Cancelar"), null)
            .show()
    }

    private fun showPokeBallSelectorDialog(mon: UniversalMonster) {
        val entries = PkLegalityAndDataEngine.POKEBALL_NAMES.entries.toList()
        val balls = entries.map { (id, name) ->
            val tag = if (id == mon.pokeBall) " [ACTUAL]" else ""
            "$name$tag"
        }.toTypedArray()

        AlertDialog.Builder(context)
            .setTitle(com.retrosnes.emulator.ui.AppLanguageManager.tr("Catch Poké Ball • ${mon.displayName}", "Poké Ball de Captura • ${mon.displayName}"))
            .setItems(balls) { _, which ->
                val chosen = entries[which]
                mon.pokeBall = chosen.key
                persistCurrentSelectedMonsterModification(mon)
                txtStatusFeedback.text = "${mon.displayName}: Poké Ball = ${chosen.value}."
            }
            .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Cancel", "Cancelar"), null)
            .show()
    }

    private fun showCustomStatsEditorDialog(mon: UniversalMonster) {
        val scroll = ScrollView(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 24, 32, 16)
            setBackgroundColor(Color.parseColor("#1A1A24"))
        }
        scroll.addView(root)

        val statNames = if (com.retrosnes.emulator.ui.AppLanguageManager.isSpanishActive()) arrayOf("HP (PS)", "Ataque (ATK)", "Defensa (DEF)", "Velocidad (SPD)", "At. Esp (SPA)", "Def. Esp (SPD)") else arrayOf("HP", "Attack (ATK)", "Defense (DEF)", "Speed (SPD)", "Sp. Atk (SPA)", "Sp. Def (SPD)")
        val ivValues = intArrayOf(mon.ivHp, mon.ivAtk, mon.ivDef, mon.ivSpd, mon.ivSpa, mon.ivSpdDef)
        val evValues = intArrayOf(mon.evHp, mon.evAtk, mon.evDef, mon.evSpd, mon.evSpa, mon.evSpdDef)

        val txtTotalEvs = TextView(context).apply {
            textSize = 11f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(Color.parseColor("#00E676"))
            setPadding(0, 0, 0, 12)
        }
        root.addView(txtTotalEvs)

        fun updateEvSumHeader() {
            val sum = evValues.sum()
            txtTotalEvs.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("TOTAL EV SUM: $sum / 510 LEGAL MAX", "SUMA TOTAL DE EVs: $sum / 510 MÁXIMO LEGAL")
            txtTotalEvs.setTextColor(if (sum <= 510) Color.parseColor("#00E676") else Color.parseColor("#FF5252"))
        }
        updateEvSumHeader()

        for (i in 0..5) {
            val label = TextView(context).apply {
                text = "${statNames[i]} -> IV: ${ivValues[i]}/31 | EV: ${evValues[i]}/255"
                setTextColor(Color.WHITE)
                textSize = 10.5f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setPadding(0, 8, 0, 2)
            }
            root.addView(label)

            val ivBar = SeekBar(context).apply {
                max = 31
                progress = ivValues[i].coerceIn(0, 31)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        ivValues[i] = progress
                        label.text = "${statNames[i]} -> IV: ${ivValues[i]}/31 | EV: ${evValues[i]}/255"
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }
            root.addView(ivBar)

            val evBar = SeekBar(context).apply {
                max = 255
                progress = evValues[i].coerceIn(0, 255)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        evValues[i] = progress
                        label.text = "${statNames[i]} -> IV: ${ivValues[i]}/31 | EV: ${evValues[i]}/255"
                        updateEvSumHeader()
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }
            root.addView(evBar)
        }

        AlertDialog.Builder(context)
            .setTitle("Ajustar IVs (0..31) y EVs (0..255)")
            .setView(scroll)
            .setPositiveButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Save Stats", "Guardar Estadísticas")) { _, _ ->
                mon.ivHp = ivValues[0]
                mon.ivAtk = ivValues[1]
                mon.ivDef = ivValues[2]
                mon.ivSpd = ivValues[3]
                mon.ivSpa = ivValues[4]
                mon.ivSpdDef = ivValues[5]
                mon.evHp = evValues[0]
                mon.evAtk = evValues[1]
                mon.evDef = evValues[2]
                mon.evSpd = evValues[3]
                mon.evSpa = evValues[4]
                mon.evSpdDef = evValues[5]
                persistCurrentSelectedMonsterModification(mon)
                txtStatusFeedback.text = "${mon.displayName}: IVs y EVs actualizados."
            }
            .setNeutralButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Clear EVs to 0", "Limpiar EVs a 0")) { _, _ ->
                mon.evHp = 0; mon.evAtk = 0; mon.evDef = 0; mon.evSpd = 0; mon.evSpa = 0; mon.evSpdDef = 0
                persistCurrentSelectedMonsterModification(mon)
                txtStatusFeedback.text = "${mon.displayName}: EVs reiniciados a 0."
            }
            .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Cancel", "Cancelar"), null)
            .show()
    }

    // -----------------------------------------------------------------------------------------
    // TRANSFERENCIA CON BLINDAJE DE COMPATIBILIDAD Y ADVERTENCIAS CLARAS
    // -----------------------------------------------------------------------------------------

    private fun depositSelectedToVault() {
        if (!selectedIsGame || selectedSlotIndex !in 0..29) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Select a Pokémon from the cartridge to deposit.", "Selecciona una criatura del cartucho para depositarla.")
            return
        }
        val mon = currentGameMonsters[selectedSlotIndex]
        if (mon == null) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("The selected cartridge slot is empty.", "El slot del cartucho seleccionado está vacío.")
            return
        }

        PkSaveEngine.repairLegacyCorruptedMonster(mon, resolveFallbackTrainerForMonster(mon))

        val freeSlot = currentVaultMonsters.indexOfFirst { it == null }
        if (freeSlot == -1) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Vault Box ${currentVaultBoxIndex + 1} is full (max 30).", "La Caja ${currentVaultBoxIndex + 1} de la Bóveda está llena (máx 30).")
            return
        }

        val success = db.depositMonster(currentVaultBoxIndex, freeSlot, mon)
        if (success) {
            if (!applySlotMutationSafely(selectedSlotIndex, null)) {
                db.deleteMonster(currentVaultBoxIndex, freeSlot)
                return
            }

            loadVaultBox(currentVaultBoxIndex)
            gameAdapter.notifyDataSetChanged()

            selectedIsGame = false
            selectedSlotIndex = freeSlot
            vaultAdapter.notifyDataSetChanged()
            inspectMonster(currentVaultMonsters[freeSlot])

            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("${mon.nickname} (#${mon.nationalDex}) deposited in Vault Box ${currentVaultBoxIndex + 1}.", "${mon.nickname} (#${mon.nationalDex}) depositado en Caja ${currentVaultBoxIndex + 1} de la Bóveda.")
        } else {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Failed to save Pokémon to Vault.", "Error al guardar criatura en la Bóveda.")
        }
    }

    private fun withdrawSelectedToGame() {
        if (selectedIsGame || selectedSlotIndex !in 0..29) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Select a Pokémon from the Vault to transfer.", "Selecciona una criatura de la Bóveda para transferirla.")
            return
        }
        val mon = currentVaultMonsters[selectedSlotIndex]
        if (mon == null) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("The selected Vault slot is empty.", "El slot de la Bóveda seleccionado está vacío.")
            return
        }

        PkSaveEngine.repairLegacyCorruptedMonster(mon, resolveFallbackTrainerForMonster(mon))

        val targetGen = getDetectedTargetGenOrNull()
        if (currentSaveBytes == null || targetGen == null) {
            val title = selectedCartridge?.title ?: activeRomTitle ?: "Game"
            val msg = context.getString(R.string.pkv_no_save_yet, title)
            txtStatusFeedback.text = msg
            AlertDialog.Builder(context)
                .setTitle(com.retrosnes.emulator.ui.AppLanguageManager.tr("Save not detected", "Partida no detectada"))
                .setMessage(msg)
                .setPositiveButton("Entendido", null)
                .show()
            return
        }

        // 1. Verificar filtro completo de transferencia por edición exacta (sub-versión)
        val check = PkSaveEngine.canTransferToGen(mon, currentSaveGen)
        if (!check.success || check.monster == null) {
            txtStatusFeedback.text = check.errorMessage ?: com.retrosnes.emulator.ui.AppLanguageManager.tr("Incompatible with this cartridge's generation.", "Incompatible con la generación de este cartucho.")
            AlertDialog.Builder(context)
                .setTitle("Transferencia Bloqueada (Incompatible)")
                .setMessage(check.errorMessage ?: com.retrosnes.emulator.ui.AppLanguageManager.tr("This species does not exist in the target cartridge's generation.", "Esta especie no existe en la generación del cartucho destino."))
                .setPositiveButton("Entendido", null)
                .show()
            return
        }

        // 2. Inspeccionar advertencias de pérdida de ataques/objetos/habilidades/formas antes de escribir
        val report = PkLegalityAndDataEngine.inspectMonsterLegality(mon, currentSaveGen, currentSaveBytes)
        val warningsList = mutableListOf<String>()
        warningsList.addAll(check.sanitizationNotes)
        warningsList.addAll(report.transferWarnings)
        if (report.status == PkLegalityAndDataEngine.SemaphoreStatus.ILLEGAL) {
            warningsList.addAll(report.details)
        }

        if (warningsList.isNotEmpty()) {
            val msg = StringBuilder(com.retrosnes.emulator.ui.AppLanguageManager.tr("Before sending ${mon.displayName} (#${mon.nationalDex}) to ${currentSaveGen.displayName}, note:\n\n", "Antes de enviar a ${mon.displayName} (#${mon.nationalDex}) a ${currentSaveGen.displayName}, ten en cuenta:\n\n"))
            for (w in warningsList.distinct()) {
                msg.append("• ").append(w).append("\n")
            }
            msg.append(com.retrosnes.emulator.ui.AppLanguageManager.tr("\nHow would you like to proceed?", "\n¿Cómo deseas proceder?"))

            AlertDialog.Builder(context)
                .setTitle(com.retrosnes.emulator.ui.AppLanguageManager.tr("Compatibility & Legality Notice", "Aviso de Compatibilidad y Legalidad"))
                .setMessage(msg.toString())
                .setPositiveButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Auto-Legalize & Send", "Auto-Legalizar y Enviar")) { _, _ ->
                    PkLegalityAndDataEngine.autoFixMonsterToLegal(mon, currentSaveGen)
                    val fixedCheck = PkSaveEngine.canTransferToGen(mon, currentSaveGen)
                    if (fixedCheck.success && fixedCheck.monster != null) {
                        executeWithdrawToGameSlot(fixedCheck.monster)
                    }
                }
                .setNeutralButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Send Adapted", "Enviar Adaptado")) { _, _ ->
                    executeWithdrawToGameSlot(check.monster)
                }
                .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Cancel", "Cancelar"), null)
                .show()
            return
        }

        executeWithdrawToGameSlot(check.monster)
    }

    private fun executeWithdrawToGameSlot(transferredMon: UniversalMonster) {
        val maxSlotsForGen = currentSaveGen.slotsPerBox
        val freeGameSlot = (0 until maxSlotsForGen).firstOrNull { currentGameMonsters[it] == null }
        if (freeGameSlot == null) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("The current Cartridge Box is full (max $maxSlotsForGen in ${currentSaveGen.displayName}).", "La Caja actual del Cartucho está llena (máx $maxSlotsForGen en ${currentSaveGen.displayName}).")
            return
        }

        // Surgical write + in-memory checksum/MemeCrypto/round-trip verification BEFORE touching disk or deleting from Vault!
        if (!applySlotMutationSafely(freeGameSlot, transferredMon)) {
            return
        }

        db.deleteMonster(currentVaultBoxIndex, selectedSlotIndex)
        loadVaultBox(currentVaultBoxIndex)
        loadGameBox(currentGameBoxIndex)

        selectedIsGame = true
        selectedSlotIndex = freeGameSlot
        gameAdapter.notifyDataSetChanged()
        vaultAdapter.notifyDataSetChanged()

        val boxLabel = txtGameBoxTitle.text.toString().removePrefix("JUEGO: ")
        txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("${transferredMon.nickname} (#${transferredMon.nationalDex}) sent to $boxLabel (Slot ${freeGameSlot + 1}).", "${transferredMon.nickname} (#${transferredMon.nationalDex}) enviado a $boxLabel (Slot ${freeGameSlot + 1}).")
        inspectMonster(currentGameMonsters[freeGameSlot] ?: transferredMon)
    }

    // -----------------------------------------------------------------------------------------
    // FUNCIONES AVANZADAS DE BÓVEDA (COPIAR/CLONAR, CREAR Y BORRAR - SOLO CON CANDADO ABIERTO)
    // -----------------------------------------------------------------------------------------

    private fun cloneSelectedMonsterToVault() {
        if (!isEditorUnlocked) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Unlock the Editor Mode padlock to copy Pokémon to the Vault.", "Desbloquea el candado del Modo Editor para copiar Pokémon a la Bóveda.")
            return
        }
        val sourceMon = getCurrentSelectedMonster()
        if (sourceMon == null) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Select a Pokémon first (from cartridge or Vault) to copy it.", "Selecciona primero un Pokémon (del cartucho o de la Bóveda) para copiarlo.")
            return
        }

        PkSaveEngine.repairLegacyCorruptedMonster(sourceMon, resolveFallbackTrainerForMonster(sourceMon))

        val freeSlot = currentVaultMonsters.indexOfFirst { it == null }
        if (freeSlot == -1) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Vault Box ${currentVaultBoxIndex + 1} is full (max 30). Switch to another Vault box.", "La Caja ${currentVaultBoxIndex + 1} de la Bóveda está llena (máx 30). Cambia de caja en la Bóveda.")
            return
        }

        val cloned = sourceMon.copy(
            id = 0L,
            vaultBox = currentVaultBoxIndex,
            vaultSlot = freeSlot,
            rawGen3Bytes = sourceMon.rawGen3Bytes?.clone(),
            rawNdsBytes = sourceMon.rawNdsBytes?.clone(),
            raw3dsBytes = sourceMon.raw3dsBytes?.clone()
        )

        val ok = db.depositMonster(currentVaultBoxIndex, freeSlot, cloned)
        if (ok) {
            loadVaultBox(currentVaultBoxIndex)
            selectedIsGame = false
            selectedSlotIndex = freeSlot
            gameAdapter.notifyDataSetChanged()
            vaultAdapter.notifyDataSetChanged()
            inspectMonster(currentVaultMonsters[freeSlot])
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Copy of ${cloned.displayName} (#${cloned.nationalDex}) saved to Vault (Box ${currentVaultBoxIndex + 1}, Slot ${freeSlot + 1}).", "Copia de ${cloned.displayName} (#${cloned.nationalDex}) guardada en Bóveda (Caja ${currentVaultBoxIndex + 1}, Slot ${freeSlot + 1}).")
        } else {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Failed to save copy to Vault.", "Error al guardar la copia en la Bóveda.")
        }
    }

    private fun showCreateMonsterInVaultDialog() {
        if (!isEditorUnlocked) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Unlock the Editor Mode padlock to create Pokémon in the Vault.", "Desbloquea el candado del Modo Editor para crear Pokémon en la Bóveda.")
            return
        }

        val targetSlot = if (!selectedIsGame && selectedSlotIndex in 0..29 && currentVaultMonsters[selectedSlotIndex] == null) {
            selectedSlotIndex
        } else {
            currentVaultMonsters.indexOfFirst { it == null }
        }

        if (targetSlot == -1) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Vault Box ${currentVaultBoxIndex + 1} has no empty slots. Switch to another Vault box.", "La Caja ${currentVaultBoxIndex + 1} de la Bóveda no tiene espacios vacíos. Cambia a otra caja de la Bóveda.")
            return
        }

        val maxGen = getTargetGenNumber()
        val allDexIds = (1..807).toList()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 24, 28, 20)
            setBackgroundColor(Color.parseColor("#181820"))
        }

        val titleView = TextView(context).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("CREATE POKÉMON IN VAULT (BOX ${currentVaultBoxIndex + 1} • SLOT ${targetSlot + 1})", "CREAR POKÉMON EN BÓVEDA (CAJA ${currentVaultBoxIndex + 1} • SLOT ${targetSlot + 1})")
            setTextColor(Color.parseColor("#00E676"))
            textSize = 12.5f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        root.addView(titleView)

        val subTitle = TextView(context).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Created with 100% legal stats and moves in the Vault (cartridge untouched).", "Se creará con atributos y movimientos 100% legales en la Bóveda (sin alterar tu cartucho).")
            setTextColor(Color.parseColor("#AAAAAA"))
            textSize = 9.5f
            typeface = Typeface.MONOSPACE
            setPadding(0, 4, 0, 10)
        }
        root.addView(subTitle)

        val searchInput = EditText(context).apply {
            hint = com.retrosnes.emulator.ui.AppLanguageManager.tr("Search by name or Pokédex # (e.g. 25, Pikachu, Lucario, Victini)...", "Buscar por nombre o # de Pokédex (ej. 25, Pikachu, Lucario, Victini)...")
            setHintTextColor(Color.parseColor("#777788"))
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setBackgroundColor(Color.parseColor("#242430"))
            setPadding(16, 12, 16, 12)
        }
        root.addView(searchInput)

        val filteredDex = mutableListOf<Int>()
        filteredDex.addAll(allDexIds)

        val listView = ListView(context).apply {
            divider = ColorDrawable(Color.parseColor("#282834"))
            dividerHeight = 1
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            lp.topMargin = 10
            layoutParams = lp
        }
        root.addView(listView)

        val createDlg = AlertDialog.Builder(context).setView(root).create()

        val speciesAdapter = object : BaseAdapter() {
            override fun getCount(): Int = filteredDex.size
            override fun getItem(position: Int): Any = filteredDex[position]
            override fun getItemId(position: Int): Long = filteredDex[position].toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val row = (convertView as? LinearLayout) ?: LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(12, 10, 12, 10)

                    val iconView = ImageView(context).apply {
                        id = android.R.id.icon
                        layoutParams = LinearLayout.LayoutParams(84, 84)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                    }
                    addView(iconView)

                    val col = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        lp.marginStart = 16
                        layoutParams = lp

                        val t1 = TextView(context).apply {
                            id = android.R.id.text1
                            setTextColor(Color.WHITE)
                            textSize = 12f
                            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                        }
                        val t2 = TextView(context).apply {
                            id = android.R.id.text2
                            setTextColor(Color.parseColor("#90CAF9"))
                            textSize = 9.5f
                            typeface = Typeface.MONOSPACE
                        }
                        addView(t1)
                        addView(t2)
                    }
                    addView(col)
                }

                val dex = filteredDex[position]
                val spName = PkSaveEngine.getSpeciesName(dex)
                val minLvl = PkLegalityAndDataEngine.getMinLegalLevelForSpecies(dex).coerceAtLeast(5)
                val (t1Id, t2Id) = PkLegalityAndDataEngine.getSpeciesTypes(dex)
                val typeStr = if (t1Id == t2Id) {
                    PkLegalityAndDataEngine.getTypeName(t1Id)
                } else {
                    "${PkLegalityAndDataEngine.getTypeName(t1Id)} / ${PkLegalityAndDataEngine.getTypeName(t2Id)}"
                }
                val genOrigin = when {
                    dex <= 151 -> "Gen 1 (Kanto)"
                    dex <= 251 -> "Gen 2 (Johto)"
                    dex <= 386 -> "Gen 3 (Hoenn)"
                    dex <= 493 -> "Gen 4 (Sinnoh)"
                    dex <= 649 -> "Gen 5 (Unova)"
                    dex <= 721 -> "Gen 6 (Kalos)"
                    else -> "Gen 7 (Alola)"
                }

                val previewMon = UniversalMonster(nationalDex = dex, nickname = spName.uppercase(), level = minLvl)
                val iconView = row.findViewById<ImageView>(android.R.id.icon)
                iconView.setImageBitmap(PkRomIconRenderer.getOrRenderBadge(context, previewMon, 48))

                val txt1 = row.findViewById<TextView>(android.R.id.text1)
                val txt2 = row.findViewById<TextView>(android.R.id.text2)
                txt1.text = "#${dex.toString().padStart(3, '0')} • ${spName.uppercase()}"
                txt2.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Type: $typeStr • Min Legal Lv: Lv.$minLvl • $genOrigin", "Tipo: $typeStr • Nivel Inicial Legal: Lv.$minLvl • $genOrigin")

                row.setOnClickListener {
                    createLegalMonsterInVaultSlot(dex, targetSlot, maxGen)
                    createDlg.dismiss()
                }
                return row
            }
        }
        listView.adapter = speciesAdapter

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val q = s?.toString()?.trim()?.lowercase().orEmpty()
                filteredDex.clear()
                for (dex in allDexIds) {
                    if (q.isEmpty()) {
                        filteredDex.add(dex)
                    } else {
                        val name = PkSaveEngine.getSpeciesName(dex).lowercase()
                        val numStr = dex.toString()
                        val padStr = numStr.padStart(3, '0')
                        if (name.contains(q) || numStr == q || padStr == q) {
                            filteredDex.add(dex)
                        }
                    }
                }
                speciesAdapter.notifyDataSetChanged()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        val btnCancel = Button(context).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("CANCEL", "CANCELAR")
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2E2E38"))
            typeface = Typeface.MONOSPACE
            setOnClickListener { createDlg.dismiss() }
        }
        root.addView(btnCancel)

        createDlg.show()
        val dm = context.resources.displayMetrics
        createDlg.window?.setLayout((dm.widthPixels * 0.94f).toInt(), (dm.heightPixels * 0.86f).toInt())
    }

    private fun createLegalMonsterInVaultSlot(nationalDex: Int, targetSlot: Int, targetGen: Int) {
        val debutGen = PkLegalityAndDataEngine.minDebutGenForSpecies(nationalDex)
        val effectiveTargetGen = getDetectedTargetGenOrNull() ?: maxOf(7, debutGen)
        val spName = PkSaveEngine.getSpeciesName(nationalDex).uppercase()
        val minLvl = PkLegalityAndDataEngine.getMinLegalLevelForSpecies(nationalDex).coerceAtLeast(5)
        val exp = PkSaveEngine.getExpForLevel(nationalDex, minLvl)
        val moves = PkLegalityAndDataEngine.getRecommendedLegalMovesForSpecies(nationalDex, minLvl, effectiveTargetGen)

        // Determinar OT, ID, SID, género, idioma y juego de origen del cartucho activo si existe
        val bytes = currentSaveBytes
        var otName = "SF-EMU"
        var otId = 12345
        var otSid = 0
        var otGender = 0
        var lang = PkLegalityAndDataEngine.defaultLanguageForLocale()
        var originGame = 0
        when {
            bytes != null && currentSaveGen == PkSaveEngine.SaveGeneration.GEN1 -> {
                otName = PkSaveEngine.getGen1PlayerName(bytes)
                otId = PkSaveEngine.getGen1PlayerId(bytes)
            }
            bytes != null && currentSaveGen == PkSaveEngine.SaveGeneration.GEN2 -> {
                otName = PkSaveEngine.getGen2PlayerName(bytes)
                otId = PkSaveEngine.getGen2PlayerId(bytes)
            }
            bytes != null && currentSaveGen == PkSaveEngine.SaveGeneration.GEN3 -> {
                otName = PkSaveEngine.getGen3PlayerName(bytes)
                otId = PkSaveEngine.getGen3PlayerId(bytes)
                otSid = PkSaveEngine.getGen3PlayerSid(bytes)
                otGender = PkSaveEngine.getGen3PlayerGender(bytes)
            }
            bytes != null && currentSaveGen in listOf(
                PkSaveEngine.SaveGeneration.GEN4_DP,
                PkSaveEngine.SaveGeneration.GEN4_PT,
                PkSaveEngine.SaveGeneration.GEN4_HGSS,
                PkSaveEngine.SaveGeneration.GEN5_BW,
                PkSaveEngine.SaveGeneration.GEN5_B2W2
            ) -> {
                otName = PkNdsSaveEngine.getPlayerName(bytes, currentSaveGen)
                otId = PkNdsSaveEngine.getPlayerId(bytes, currentSaveGen)
                otSid = PkNdsSaveEngine.getPlayerSid(bytes, currentSaveGen)
                otGender = PkNdsSaveEngine.getPlayerGender(bytes, currentSaveGen)
            }
            bytes != null && currentSaveGen in listOf(
                PkSaveEngine.SaveGeneration.GEN6_XY,
                PkSaveEngine.SaveGeneration.GEN6_ORAS,
                PkSaveEngine.SaveGeneration.GEN7_SM,
                PkSaveEngine.SaveGeneration.GEN7_USUM
            ) -> {
                otName = Pk3dsSaveEngine.getPlayerName(bytes, currentSaveGen)
                otId = Pk3dsSaveEngine.getPlayerId(bytes, currentSaveGen)
                otSid = Pk3dsSaveEngine.getPlayerSid(bytes, currentSaveGen)
                otGender = Pk3dsSaveEngine.getPlayerGender(bytes, currentSaveGen)
                val saveLang = Pk3dsSaveEngine.getPlayerLanguage(bytes, currentSaveGen)
                if (saveLang > 0) lang = saveLang
                originGame = Pk3dsSaveEngine.getPlayerVersion(bytes, currentSaveGen)
            }
            knownTrainersById.isNotEmpty() -> {
                val first = knownTrainersById.entries.first()
                otName = first.value
                otId = first.key
            }
        }

        val sourceGen = maxOf(debutGen, effectiveTargetGen.coerceIn(1, 7))
        val targetSaveGenForMeta = if (currentSaveGen != PkSaveEngine.SaveGeneration.UNKNOWN) {
            currentSaveGen
        } else when (sourceGen) {
            1 -> PkSaveEngine.SaveGeneration.GEN1
            2 -> PkSaveEngine.SaveGeneration.GEN2
            3 -> PkSaveEngine.SaveGeneration.GEN3
            4 -> PkSaveEngine.SaveGeneration.GEN4_HGSS
            5 -> PkSaveEngine.SaveGeneration.GEN5_B2W2
            6 -> PkSaveEngine.SaveGeneration.GEN6_ORAS
            else -> PkSaveEngine.SaveGeneration.GEN7_USUM
        }
        val cal = Calendar.getInstance()
        val safeGender = PkLegalityAndDataEngine.sanitizeGenderForSpecies(nationalDex, -1)
        val safeAbility = PkSaveEngine.sanitizeAbilityForGeneration(1, targetSaveGenForMeta)

        val created = UniversalMonster(
            vaultBox = currentVaultBoxIndex,
            vaultSlot = targetSlot,
            nationalDex = nationalDex,
            nickname = spName,
            level = minLvl,
            exp = exp,
            move1 = moves.getOrElse(0) { 33 },
            move2 = moves.getOrElse(1) { 0 },
            move3 = moves.getOrElse(2) { 0 },
            move4 = moves.getOrElse(3) { 0 },
            ivHp = 25,
            ivAtk = 25,
            ivDef = 25,
            ivSpd = 25,
            ivSpa = 25,
            ivSpdDef = 25,
            isShiny = false,
            otName = otName,
            otId = otId,
            otSid = otSid,
            abilityId = safeAbility,
            formId = 0,
            sourceGen = sourceGen,
            heldItem = 0,
            pokeBall = 4,
            nature = 0,
            isEdited = true,
            metYear = cal.get(Calendar.YEAR),
            metMonth = cal.get(Calendar.MONTH) + 1,
            metDay = cal.get(Calendar.DAY_OF_MONTH),
            gender = safeGender,
            pokerus = 0,
            originGame = originGame,
            language = lang,
            otGender = otGender,
            metLocation = 0
        )

        if (db.depositMonster(currentVaultBoxIndex, targetSlot, created)) {
            loadVaultBox(currentVaultBoxIndex)
            selectedIsGame = false
            selectedSlotIndex = targetSlot
            gameAdapter.notifyDataSetChanged()
            vaultAdapter.notifyDataSetChanged()
            inspectMonster(currentVaultMonsters[targetSlot])
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("$spName (#$nationalDex) Lv.$minLvl created in Vault (Box ${currentVaultBoxIndex + 1}, Slot ${targetSlot + 1}).", "$spName (#$nationalDex) Lv.$minLvl creado en Bóveda (Caja ${currentVaultBoxIndex + 1}, Slot ${targetSlot + 1}).")
        }
    }

    private fun deleteSelectedMonsterFromVault() {
        if (!isEditorUnlocked) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Unlock the Editor Mode padlock to delete Pokémon from the Vault.", "Desbloquea el candado del Modo Editor para borrar Pokémon de la Bóveda.")
            return
        }
        if (selectedIsGame) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("For safety, deletion is only allowed inside the Vault (select a Vault slot).", "Por seguridad solo se permite borrar Pokémon dentro de la Bóveda (selecciona una casilla de la Bóveda).")
            AlertDialog.Builder(context)
                .setTitle(com.retrosnes.emulator.ui.AppLanguageManager.tr("Cartridge Protection", "Protección de Cartucho"))
                .setMessage(com.retrosnes.emulator.ui.AppLanguageManager.tr("To protect your save, DELETE only removes Pokémon stored in the Vault (right side).\n\nSelect a Pokémon from the Vault to delete it.", "Por seguridad de tu partida, el botón BORRAR solo elimina Pokémon alojados en la Bóveda (lado derecho).\n\nSelecciona un Pokémon de la Bóveda si deseas eliminarlo."))
                .setPositiveButton("Entendido", null)
                .show()
            return
        }
        if (selectedSlotIndex !in 0..29) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Select a Pokémon from the Vault to delete.", "Selecciona un Pokémon de la Bóveda para borrarlo.")
            return
        }
        val mon = currentVaultMonsters[selectedSlotIndex]
        if (mon == null) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("The selected Vault slot is already empty.", "La casilla seleccionada de la Bóveda ya está vacía.")
            return
        }

        val slotToRemove = selectedSlotIndex
        AlertDialog.Builder(context)
            .setTitle(com.retrosnes.emulator.ui.AppLanguageManager.tr("Delete from Vault?", "¿Borrar de la Bóveda?"))
            .setMessage(com.retrosnes.emulator.ui.AppLanguageManager.tr("Are you sure you want to delete ${mon.displayName} (#${mon.nationalDex} • Lv.${mon.level}) from Vault Box ${currentVaultBoxIndex + 1}?", "¿Estás seguro de que deseas eliminar a ${mon.displayName} (#${mon.nationalDex} • Lv.${mon.level}) de la Caja ${currentVaultBoxIndex + 1} de la Bóveda?"))
            .setPositiveButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Yes, Delete", "Sí, Borrar")) { _, _ ->
                if (db.deleteMonster(currentVaultBoxIndex, slotToRemove)) {
                    loadVaultBox(currentVaultBoxIndex)
                    inspectMonster(null)
                    txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("${mon.displayName} deleted from Vault.", "${mon.displayName} eliminado de la Bóveda.")
                }
            }
            .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Cancel", "Cancelar"), null)
            .show()
    }

    private fun showTrainerOtEditorDialog(mon: UniversalMonster) {
        val maxNickLen = if (getTargetGenNumber() >= 6) 12 else 10
        val maxOtLen = if (getTargetGenNumber() >= 6) 12 else 7
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 16)
        }

        val txtLabelNick = TextView(context).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Pokémon Nickname (Max $maxNickLen chars):", "Mote / Apodo del Pokémon (Máx $maxNickLen letras):")
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.MONOSPACE
        }
        root.addView(txtLabelNick)

        val editNick = EditText(context).apply {
            setText(mon.nickname)
            setTextColor(Color.parseColor("#4DD0E1"))
            textSize = 14f
            typeface = Typeface.MONOSPACE
            filters = arrayOf(InputFilter.LengthFilter(maxNickLen))
            isSingleLine = true
        }
        root.addView(editNick)

        val txtLabelOt = TextView(context).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("\nOriginal Trainer (OT) (Max $maxOtLen chars):", "\nEntrenador Original (OT) (Máx $maxOtLen letras):")
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.MONOSPACE
        }
        root.addView(txtLabelOt)

        val editOt = EditText(context).apply {
            setText(mon.otName)
            setTextColor(Color.parseColor("#CE93D8"))
            textSize = 14f
            typeface = Typeface.MONOSPACE
            filters = arrayOf(InputFilter.LengthFilter(maxOtLen))
            isSingleLine = true
        }
        root.addView(editOt)

        val checkSyncCartridge = CheckBox(context).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Also update active cartridge primary trainer", "Actualizar también como Entrenador principal del Cartucho activo")
            setTextColor(Color.parseColor("#FFE082"))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            isChecked = selectedIsGame
            visibility = if (currentSaveBytes != null) View.VISIBLE else View.GONE
        }
        root.addView(checkSyncCartridge)

        AlertDialog.Builder(context)
            .setTitle(com.retrosnes.emulator.ui.AppLanguageManager.tr("Edit Trainer (OT) & Nickname", "Editar Entrenador (OT) y Apodo"))
            .setView(root)
            .setPositiveButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Apply", "Aplicar")) { _, _ ->
                val newNick = editNick.text.toString().trim().take(maxNickLen)
                val newOt = editOt.text.toString().trim().uppercase().take(maxOtLen)
                val oldOt = mon.otName

                if (newNick.isNotEmpty()) {
                    mon.nickname = newNick
                }
                if (newOt.isNotEmpty()) {
                    mon.otName = newOt
                    mon.rawGen3Bytes = null
                    mon.rawNdsBytes = null
                    mon.raw3dsBytes = null
                }

                if (checkSyncCartridge.isChecked && currentSaveBytes != null && newOt.isNotEmpty()) {
                    val bytes = currentSaveBytes!!
                    val updatedCart = PkSaveEngine.updateCartridgeTrainerName(bytes, currentSaveGen, oldOt, newOt)
                    if (updatedCart) {
                        for (m in currentGameMonsters) {
                            if (m != null && (m.otName.equals(oldOt, ignoreCase = true) || PkSaveEngine.isGenericPlaceholderTrainerName(m.otName))) {
                                m.otName = newOt
                                m.rawGen3Bytes = null
                                m.rawNdsBytes = null
                                m.raw3dsBytes = null
                            }
                        }
                        isCartridgeDirty = true
                    }
                }

                persistCurrentSelectedMonsterModification(mon)
                inspectMonster(mon)
                txtStatusFeedback.text = "${mon.displayName}: Apodo='$newNick', OT='$newOt' actualizados."
            }
            .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Cancel", "Cancelar"), null)
            .show()
    }

    private fun showRtcSyncDialog() {
        val bytes = currentSaveBytes
        val cart = selectedCartridge
        if (bytes == null || cart == null) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Select a compatible cartridge to sync the RTC clock.", "Selecciona un cartucho compatible para sincronizar el reloj RTC.")
            return
        }

        val cal = Calendar.getInstance()
        val curDayOfWeek = cal.get(Calendar.DAY_OF_WEEK) // 1=Sun, 2=Mon...
        // Mapeo retro estándar: 0=Domingo, 1=Lunes, 2=Martes, 3=Miércoles, 4=Jueves, 5=Viernes, 6=Sábado
        val gbDayOfWeek = (curDayOfWeek - 1) % 7
        val dayNames = if (com.retrosnes.emulator.ui.AppLanguageManager.isSpanishActive()) arrayOf("Domingo", "Lunes", "Martes", "Miércoles", "Jueves", "Viernes", "Sábado") else arrayOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
        val curH = cal.get(Calendar.HOUR_OF_DAY)
        val curM = cal.get(Calendar.MINUTE)
        val curS = cal.get(Calendar.SECOND)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 24, 40, 16)
        }

        val txtInfo = TextView(context).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr(
                "Detected game: ${cart.title} [${currentSaveGen.name}]\nCurrent phone time:\n${dayNames[gbDayOfWeek]} - ${String.format("%02d:%02d:%02d", curH, curM, curS)}\n\nThis injects the real time and fixes any drift caused by fast-forward (x2).",
                "Juego detectado: ${cart.title} [${currentSaveGen.name}]\nHora actual del teléfono:\n${dayNames[gbDayOfWeek]} - ${String.format("%02d:%02d:%02d", curH, curM, curS)}\n\nEsto inyectará la hora real y resolverá cualquier desfase por haber usado velocidad rápida (x2)."
            )
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.MONOSPACE
        }
        root.addView(txtInfo)

        val checkPromptClock = CheckBox(context).apply {
            text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Enable in-game clock confirmation prompt (Gen 2)", "Activar confirmación de hora oficial dentro del juego (Gen 2)")
            setTextColor(Color.parseColor("#FFE082"))
            textSize = 11f
            typeface = Typeface.MONOSPACE
            isChecked = (currentSaveGen == PkSaveEngine.SaveGeneration.GEN2)
            visibility = if (currentSaveGen == PkSaveEngine.SaveGeneration.GEN2) View.VISIBLE else View.GONE
        }
        root.addView(checkPromptClock)

        AlertDialog.Builder(context)
            .setTitle(com.retrosnes.emulator.ui.AppLanguageManager.tr("⌚ Sync Clock / Day (RTC)", "⌚ Sincronizar Reloj / Día (RTC)"))
            .setView(root)
            .setPositiveButton("Sincronizar Hora Real") { _, _ ->
                val savePath = cart.saveFile.absolutePath
                var success = false

                if (currentSaveGen == PkSaveEngine.SaveGeneration.GEN2) {
                    NativeCoreBridge.syncGbRtcClock(gbDayOfWeek, curH, curM, curS, savePath)
                    if (checkPromptClock.isChecked) {
                        PkSaveEngine.enableGen2InGameClockResetPrompt(bytes)
                    }
                    PkSaveEngine.recalculateGen2Checksums(bytes)
                    success = true
                } else if (currentSaveGen == PkSaveEngine.SaveGeneration.GEN3) {
                    success = PkSaveEngine.syncGen3RtcClock(bytes, curH, curM, curS)
                }

                if (success) {
                    isCartridgeDirty = true
                    persistSaveBytesToDiskOnly()
                    txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("RTC clock synced: ${dayNames[gbDayOfWeek]} ${String.format("%02d:%02d", curH, curM)}.", "Reloj RTC sincronizado con éxito: ${dayNames[gbDayOfWeek]} ${String.format("%02d:%02d", curH, curM)}.")
                    AlertDialog.Builder(context)
                        .setTitle("Reloj Sincronizado")
                        .setMessage(com.retrosnes.emulator.ui.AppLanguageManager.tr("In-game clock synced to:\n\n${dayNames[gbDayOfWeek]}, ${String.format("%02d:%02d:%02d", curH, curM, curS)}\n\n(Your save was safely written and backed up as .bak).", "El reloj interno del juego se sincronizó con éxito a:\n\n${dayNames[gbDayOfWeek]}, ${String.format("%02d:%02d:%02d", curH, curM, curS)}\n\n(Tu partida fue guardada y respaldada en .bak de forma segura)."))
                        .setPositiveButton("Genial", null)
                        .show()
                } else {
                    txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Could not update cartridge RTC clock.", "No se pudo actualizar el reloj RTC del cartucho.")
                }
            }
            .setNegativeButton(com.retrosnes.emulator.ui.AppLanguageManager.tr("Cancel", "Cancelar"), null)
            .show()
    }

    /**
     * Applies a surgical single-slot mutation onto an in-memory copy, verifies all save checksums
     * (including Gen 7 MemeCrypto) and round-trip box decoding BEFORE committing to disk.
     * If anything fails, the live save file and Vault database remain untouched.
     */
    private fun applySlotMutationSafely(slotIndex: Int, newMonster: UniversalMonster?): Boolean {
        val baseBytes = currentSaveBytes ?: return false
        val gen = currentSaveGen
        if (gen == PkSaveEngine.SaveGeneration.UNKNOWN || slotIndex !in 0..29) return false

        val candidate = baseBytes.copyOf()
        val updatedList = currentGameMonsters.toMutableList()
        updatedList[slotIndex] = newMonster

        val applied = when (gen) {
            PkSaveEngine.SaveGeneration.GEN1 -> {
                PkSaveEngine.writeGen1Box(candidate, currentGameBoxIndex, updatedList)
                true
            }
            PkSaveEngine.SaveGeneration.GEN2 -> {
                PkSaveEngine.writeGen2Box(candidate, currentGameBoxIndex, updatedList)
                true
            }
            PkSaveEngine.SaveGeneration.GEN3 -> {
                PkSaveEngine.writeGen3Slot(candidate, currentGameBoxIndex, slotIndex, newMonster)
                true
            }
            PkSaveEngine.SaveGeneration.GEN4_DP,
            PkSaveEngine.SaveGeneration.GEN4_PT,
            PkSaveEngine.SaveGeneration.GEN4_HGSS,
            PkSaveEngine.SaveGeneration.GEN5_BW,
            PkSaveEngine.SaveGeneration.GEN5_B2W2 -> {
                PkNdsSaveEngine.writeNdsSlot(candidate, gen, currentGameBoxIndex, slotIndex, newMonster)
            }
            PkSaveEngine.SaveGeneration.GEN6_XY,
            PkSaveEngine.SaveGeneration.GEN6_ORAS,
            PkSaveEngine.SaveGeneration.GEN7_SM,
            PkSaveEngine.SaveGeneration.GEN7_USUM -> {
                Pk3dsSaveEngine.write3dsSlot(candidate, gen, currentGameBoxIndex, slotIndex, newMonster)
            }
            PkSaveEngine.SaveGeneration.UNKNOWN -> false
        }

        val integrityOk = applied && PkSaveEngine.verifySaveIntegrity(candidate, gen)
        val roundTripOk = if (integrityOk) {
            val reRead = when (gen) {
                PkSaveEngine.SaveGeneration.GEN1 -> PkSaveEngine.readGen1Box(candidate, currentGameBoxIndex)
                PkSaveEngine.SaveGeneration.GEN2 -> PkSaveEngine.readGen2Box(candidate, currentGameBoxIndex)
                PkSaveEngine.SaveGeneration.GEN3 -> PkSaveEngine.readGen3Box(candidate, currentGameBoxIndex)
                PkSaveEngine.SaveGeneration.GEN4_DP,
                PkSaveEngine.SaveGeneration.GEN4_PT,
                PkSaveEngine.SaveGeneration.GEN4_HGSS,
                PkSaveEngine.SaveGeneration.GEN5_BW,
                PkSaveEngine.SaveGeneration.GEN5_B2W2 -> PkNdsSaveEngine.readNdsBox(candidate, gen, currentGameBoxIndex)
                PkSaveEngine.SaveGeneration.GEN6_XY,
                PkSaveEngine.SaveGeneration.GEN6_ORAS,
                PkSaveEngine.SaveGeneration.GEN7_SM,
                PkSaveEngine.SaveGeneration.GEN7_USUM -> Pk3dsSaveEngine.read3dsBox(candidate, gen, currentGameBoxIndex)
                PkSaveEngine.SaveGeneration.UNKNOWN -> emptyList()
            }
            if (gen == PkSaveEngine.SaveGeneration.GEN1 || gen == PkSaveEngine.SaveGeneration.GEN2) {
                val expectedCount = updatedList.count { it != null }.coerceAtMost(20)
                val actualCount = reRead.count { it != null }
                val dexOk = if (newMonster != null) {
                    reRead.any { it?.nationalDex == newMonster.nationalDex }
                } else {
                    true
                }
                actualCount == expectedCount && dexOk
            } else {
                val slotMon = reRead.getOrNull(slotIndex)
                if (newMonster == null) slotMon == null else (slotMon != null && slotMon.nationalDex == newMonster.nationalDex)
            }
        } else {
            false
        }

        if (!integrityOk || !roundTripOk) {
            Log.e("PkVault", "Pre-write verification FAILED gen=$gen box=$currentGameBoxIndex slot=$slotIndex applied=$applied integrityOk=$integrityOk roundTripOk=$roundTripOk")
            val msg = context.getString(R.string.pkv_write_aborted_integrity)
            txtStatusFeedback.text = msg
            return false
        }

        currentSaveBytes = candidate
        currentGameMonsters[slotIndex] = newMonster
        return if (persistSaveBytesToDiskOnly()) {
            isCartridgeDirty = false
            selectedCartridge?.saveFile?.let { onSaveModified?.invoke(it) }
            true
        } else {
            // Rollback in-memory state if disk write failed
            currentSaveBytes = baseBytes
            currentGameMonsters[slotIndex] = if (newMonster == null) updatedList[slotIndex] else null
            false
        }
    }

    private fun updateRestoreBackupVisibility() {
        if (!::btnRestoreBackup.isInitialized || isVaultOnlyMode) return
        val file = selectedCartridge?.saveFile
        val hasBak = file != null && File(file.parentFile, file.name + ".bak").exists()
        btnRestoreBackup.visibility = if (hasBak) View.VISIBLE else View.GONE
    }

    private fun confirmAndRestoreBackup() {
        val cart = selectedCartridge ?: return
        val bakFile = File(cart.saveFile.parentFile, cart.saveFile.name + ".bak")
        if (!bakFile.exists() || bakFile.length() == 0L) return

        AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.pkv_restore_bak_title))
            .setMessage(context.getString(R.string.pkv_restore_bak_msg, cart.title))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val detected = PkSaveEngine.detectGeneration(bakFile)
                if (detected == PkSaveEngine.SaveGeneration.UNKNOWN) {
                    txtStatusFeedback.text = context.getString(R.string.pkv_write_aborted_integrity)
                    return@setPositiveButton
                }
                try {
                    val tmpFile = File(cart.saveFile.parentFile, cart.saveFile.name + ".pkvtmp")
                    bakFile.copyTo(tmpFile, overwrite = true)
                    if (!tmpFile.renameTo(cart.saveFile)) {
                        bakFile.copyTo(cart.saveFile, overwrite = true)
                        tmpFile.delete()
                    }
                    isCartridgeDirty = false
                    loadCartridge(cart)
                    onSaveModified?.invoke(cart.saveFile)
                    txtStatusFeedback.text = context.getString(R.string.pkv_restore_bak_done, cart.title)
                } catch (e: Exception) {
                    txtStatusFeedback.text = "Error restoring backup: ${e.message}"
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun flushGameMonstersToBuffer() {
        val bytes = currentSaveBytes ?: return
        when (currentSaveGen) {
            PkSaveEngine.SaveGeneration.GEN1 -> {
                PkSaveEngine.writeGen1Box(bytes, currentGameBoxIndex, currentGameMonsters)
            }
            PkSaveEngine.SaveGeneration.GEN2 -> {
                PkSaveEngine.writeGen2Box(bytes, currentGameBoxIndex, currentGameMonsters)
            }
            PkSaveEngine.SaveGeneration.GEN3 -> {
                PkSaveEngine.writeGen3Box(bytes, currentGameBoxIndex, currentGameMonsters)
            }
            PkSaveEngine.SaveGeneration.GEN4_DP,
            PkSaveEngine.SaveGeneration.GEN4_PT,
            PkSaveEngine.SaveGeneration.GEN4_HGSS,
            PkSaveEngine.SaveGeneration.GEN5_BW,
            PkSaveEngine.SaveGeneration.GEN5_B2W2 -> {
                PkNdsSaveEngine.writeNdsBox(bytes, currentSaveGen, currentGameBoxIndex, currentGameMonsters)
            }
            PkSaveEngine.SaveGeneration.GEN6_XY,
            PkSaveEngine.SaveGeneration.GEN6_ORAS,
            PkSaveEngine.SaveGeneration.GEN7_SM,
            PkSaveEngine.SaveGeneration.GEN7_USUM -> {
                Pk3dsSaveEngine.write3dsBox(bytes, currentSaveGen, currentGameBoxIndex, currentGameMonsters)
            }
            else -> {}
        }
    }

    private fun persistSaveBytesToDiskOnly(): Boolean {
        val cart = selectedCartridge ?: return false
        val bytes = currentSaveBytes ?: return false
        val file = cart.saveFile

        return try {
            val bakFile = File(file.parentFile, file.name + ".bak")
            if (!hasBackupCreatedForCurrentCart && file.exists()) {
                file.copyTo(bakFile, overwrite = true)
                hasBackupCreatedForCurrentCart = true
            }

            val tmpFile = File(file.parentFile, file.name + ".pkvtmp")
            FileOutputStream(tmpFile, false).use { out ->
                out.write(bytes)
                out.flush()
                try { out.fd.sync() } catch (_: Exception) {}
            }
            if (!tmpFile.renameTo(file)) {
                FileOutputStream(file, false).use { out ->
                    out.write(bytes)
                    out.flush()
                    try { out.fd.sync() } catch (_: Exception) {}
                }
                tmpFile.delete()
            }

            CartridgeManager.syncSaveToExternalStorage(context, cart.console, cart.title, file)
            updateRestoreBackupVisibility()
            true
        } catch (e: Exception) {
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Error writing .sav file: ${e.message}", "Error al escribir archivo .sav: ${e.message}")
            false
        }
    }

    private fun saveChangesToCartridge() {
        val cart = selectedCartridge ?: return
        val file = cart.saveFile

        if (persistSaveBytesToDiskOnly()) {
            isCartridgeDirty = false
            CartridgeManager.syncPkVaultDbToExternalAsync(context)
            if (cart.console == ConsoleType.N3DS) {
                CartridgeManager.sync3dsSavesToExternalAsync(context)
            }
            txtStatusFeedback.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Save written and synced (.bak created).", "Partida guardada y sincronizada (.bak creado).")
            onSaveModified?.invoke(file)

            resetSaveBtnRunnable?.let { btnSaveAndSync.removeCallbacks(it) }
            btnSaveAndSync.text = "CAMBIOS GUARDADOS"
            btnSaveAndSync.setBackgroundColor(Color.parseColor("#2E7D32"))
            val resetRunnable = Runnable {
                btnSaveAndSync.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("SAVE CHANGES TO CARTRIDGE", "GUARDAR CAMBIOS EN CARTUCHO")
                btnSaveAndSync.setBackgroundColor(Color.parseColor("#E65100"))
            }
            resetSaveBtnRunnable = resetRunnable
            btnSaveAndSync.postDelayed(resetRunnable, 2500L)
        }
    }

    // -----------------------------------------------------------------------------------------
    // INSPECTOR DETALLADO CON SEMÁFORO DE LEGALIDAD Y LEGITIMIDAD
    // -----------------------------------------------------------------------------------------

    private fun inspectMonster(mon: UniversalMonster?) {
        if (mon == null) {
            imgInspectorBadge.setImageDrawable(null)
            txtInspectorTitle.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("SELECT A POKÉMON", "SELECCIONA UNA CRIATURA")
            txtInspectorTrainer.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("OT: --- | ID: --- | Nature: ---", "OT: --- | ID: --- | Naturaleza: ---")
            txtInspectorStats.text = "IVs: HP:-- ATK:-- DEF:-- SPD:-- SPA:-- SPD:--"
            txtInspectorMoves.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Item: --- | Ball: ---", "Objeto: --- | Ball: ---")
            imgLegalitySemaphore.setImageResource(R.drawable.ic_pkvault_semaphore_green)
            txtLegalityStatus.text = "VEREDICTO: ---"
            txtLegalityDetails.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Select a Pokémon to analyze its legality and moves.", "Selecciona un Pokémon para analizar su legalidad y movimientos.")
            btnAutoFixLegality.visibility = View.GONE
            for (i in 0..3) {
                txtMoveSlots[i].text = "${i + 1}. ---"
                imgMoveSems[i].setImageResource(R.drawable.ic_pkvault_semaphore_green)
            }
            return
        }

        val badge = PkRomIconRenderer.getOrRenderBadge(context, mon, 64)
        imgInspectorBadge.setImageBitmap(badge)

        val shinyTag = if (mon.isShiny) " [SHINY]" else ""
        val speciesName = PkSaveEngine.getSpeciesName(mon.nationalDex).uppercase()
        val titlePrefix = if (mon.nickname.equals(speciesName, ignoreCase = true)) {
            mon.nickname
        } else {
            "${mon.nickname} ($speciesName)"
        }
        txtInspectorTitle.text = "$titlePrefix (#${mon.nationalDex})$shinyTag • Lv.${mon.level}"

        val natureName = PkLegalityAndDataEngine.NATURE_NAMES.getOrElse(mon.effectiveNature) { com.retrosnes.emulator.ui.AppLanguageManager.tr("Hardy (Neutral)", "Fuerte (Neutra)") }
        txtInspectorTrainer.text = "OT: ${mon.otName} (${mon.otId.toString().padStart(5, '0')}) | Nat: $natureName"

        val evSum = mon.evHp + mon.evAtk + mon.evDef + mon.evSpd + mon.evSpa + mon.evSpdDef
        txtInspectorStats.text = "IVs: ${mon.ivHp}/${mon.ivAtk}/${mon.ivDef}/${mon.ivSpd}/${mon.ivSpa}/${mon.ivSpdDef} | EVs Totales: $evSum/510"

        val itemName = if (mon.heldItem == 0) {
            "Ninguno"
        } else {
            val itemGen = if (selectedIsGame) getTargetGenNumber() else mon.sourceGen.coerceIn(1, 7)
            PkLegalityAndDataEngine.getItemName(mon.heldItem, itemGen)
        }
        val ballName = PkLegalityAndDataEngine.POKEBALL_NAMES[mon.pokeBall] ?: "Poké Ball"
        val effGender = PkLegalityAndDataEngine.sanitizeGenderForSpecies(mon.nationalDex, mon.gender)
        val pkrsTag = if (mon.pokerus > 0) " | ${formatPokerusLabel(mon.pokerus)}" else ""
        val dateTag = if (mon.sourceGen >= 4 && mon.metYear in 2000..2099 && mon.metMonth in 1..12 && mon.metDay in 1..31) {
            String.format(java.util.Locale.US, " | %04d-%02d-%02d", mon.metYear, mon.metMonth, mon.metDay)
        } else ""
        val langTag = if (mon.language > 0) " | ${shortLangCode(mon.language)}" else ""
        txtInspectorMoves.text = com.retrosnes.emulator.ui.AppLanguageManager.tr("Item: $itemName | $ballName | ${formatGenderLabel(effGender)} | G${mon.sourceGen}$langTag$dateTag$pkrsTag", "Objeto: $itemName | $ballName | ${formatGenderLabel(effGender)} | G${mon.sourceGen}$langTag$dateTag$pkrsTag")

        if (::btnEditGender.isInitialized) {
            btnEditGender.text = formatGenderLabel(effGender)
            btnEditPokerus.visibility = if (getTargetGenNumber() >= 2) View.VISIBLE else View.GONE
            btnEditPokerus.text = if (mon.pokerus > 0) formatPokerusLabel(mon.pokerus) else "PKRS: NO"
            btnEditOriginMeta.visibility = if (getTargetGenNumber() >= 3) View.VISIBLE else View.GONE
        }

        imgShinyVector.setImageResource(if (mon.isShiny) R.drawable.ic_pkvault_star_on else R.drawable.ic_pkvault_star_off)
        txtShinyToggle.text = if (mon.isShiny) com.retrosnes.emulator.ui.AppLanguageManager.tr("SHINY: YES", "SHINY: SÍ") else "SHINY: NO"

        // Evaluar Legalidad y Legitimidad (en modo Solo Bóveda o sin partida válida usar UNKNOWN para no aplicar reglas de Gen 3)
        val reportGen = if (!isVaultOnlyMode && currentSaveBytes != null) currentSaveGen else PkSaveEngine.SaveGeneration.UNKNOWN
        val reportBytes = if (!isVaultOnlyMode) currentSaveBytes else null
        val report = PkLegalityAndDataEngine.inspectMonsterLegality(mon, reportGen, reportBytes)

        when (report.status) {
            PkLegalityAndDataEngine.SemaphoreStatus.LEGITIMATE_ORIGINAL -> {
                imgLegalitySemaphore.setImageResource(R.drawable.ic_pkvault_semaphore_green)
                txtLegalityStatus.setTextColor(Color.parseColor("#00E676"))
                btnAutoFixLegality.visibility = View.GONE
            }
            PkLegalityAndDataEngine.SemaphoreStatus.LEGAL_EDITED -> {
                imgLegalitySemaphore.setImageResource(R.drawable.ic_pkvault_semaphore_blue)
                txtLegalityStatus.setTextColor(Color.parseColor("#29B6F6"))
                btnAutoFixLegality.visibility = View.GONE
            }
            PkLegalityAndDataEngine.SemaphoreStatus.WARNING -> {
                imgLegalitySemaphore.setImageResource(R.drawable.ic_pkvault_semaphore_yellow)
                txtLegalityStatus.setTextColor(Color.parseColor("#FFD600"))
                btnAutoFixLegality.visibility = View.VISIBLE
            }
            PkLegalityAndDataEngine.SemaphoreStatus.ILLEGAL -> {
                imgLegalitySemaphore.setImageResource(R.drawable.ic_pkvault_semaphore_red)
                txtLegalityStatus.setTextColor(Color.parseColor("#FF5252"))
                btnAutoFixLegality.visibility = View.VISIBLE
            }
        }

        txtLegalityStatus.text = "SEMAFORO: ${report.title}"
        val detailsList = mutableListOf<String>()
        detailsList.addAll(report.details)
        detailsList.addAll(report.transferWarnings)
        txtLegalityDetails.text = detailsList.joinToString(" • ")

        // Actualizar los 4 botones de Ataques y su Semáforo Vectorial individual
        val moveIds = intArrayOf(mon.move1, mon.move2, mon.move3, mon.move4)
        val statusValues = PkLegalityAndDataEngine.MoveLegalityStatus.values()
        for (i in 0..3) {
            val mId = moveIds[i]
            if (mId <= 0) {
                txtMoveSlots[i].text = com.retrosnes.emulator.ui.AppLanguageManager.tr("${i + 1}. (Empty)", "${i + 1}. (Vacío)")
                txtMoveSlots[i].setTextColor(Color.parseColor("#888899"))
                imgMoveSems[i].setImageResource(R.drawable.ic_pkvault_semaphore_blue)
            } else {
                val mInfo = PkLegalityAndDataEngine.getMoveInfo(mId)
                txtMoveSlots[i].text = "${i + 1}. ${mInfo.name}"
                val stOrdinal = report.moveStatuses.getOrElse(i) { 0 }
                val st = statusValues.getOrElse(stOrdinal) { PkLegalityAndDataEngine.MoveLegalityStatus.LEGAL_NATURAL }
                when (st) {
                    PkLegalityAndDataEngine.MoveLegalityStatus.LEGAL_NATURAL,
                    PkLegalityAndDataEngine.MoveLegalityStatus.LEGAL_TM_HM -> {
                        imgMoveSems[i].setImageResource(R.drawable.ic_pkvault_semaphore_green)
                        txtMoveSlots[i].setTextColor(Color.WHITE)
                    }
                    PkLegalityAndDataEngine.MoveLegalityStatus.WARNING_HIGH_LEVEL,
                    PkLegalityAndDataEngine.MoveLegalityStatus.WARNING_GEN_LOSS -> {
                        imgMoveSems[i].setImageResource(R.drawable.ic_pkvault_semaphore_yellow)
                        txtMoveSlots[i].setTextColor(Color.parseColor("#FFE082"))
                    }
                    PkLegalityAndDataEngine.MoveLegalityStatus.ILLEGAL -> {
                        imgMoveSems[i].setImageResource(R.drawable.ic_pkvault_semaphore_red)
                        txtMoveSlots[i].setTextColor(Color.parseColor("#FF8A80"))
                    }
                }
            }
        }
    }

    private fun formatGenderLabel(g: Int): String = when (g) {
        0 -> "♂ M"
        1 -> "♀ F"
        2 -> "— N"
        else -> "AUTO"
    }

    private fun formatPokerusLabel(pkrs: Int): String = when {
        pkrs == 0 -> "PKRS: NO"
        (pkrs and 0x0F) > 0 -> "PKRS: ON"
        else -> "PKRS: CUR"
    }

    private fun shortLangCode(langId: Int): String = when (langId) {
        1 -> "JPN"
        2 -> "ENG"
        3 -> "FRA"
        4 -> "ITA"
        5 -> "DEU"
        7 -> "ESP"
        8 -> "KOR"
        else -> "L$langId"
    }

    private fun showOriginMetadataEditorDialog(mon: UniversalMonster) {
        val effSaveGen = if (selectedIsGame && currentSaveGen != PkSaveEngine.SaveGeneration.UNKNOWN) {
            currentSaveGen
        } else when (mon.sourceGen) {
            1 -> PkSaveEngine.SaveGeneration.GEN1
            2 -> PkSaveEngine.SaveGeneration.GEN2
            3 -> PkSaveEngine.SaveGeneration.GEN3
            4 -> PkSaveEngine.SaveGeneration.GEN4_HGSS
            5 -> PkSaveEngine.SaveGeneration.GEN5_B2W2
            6 -> PkSaveEngine.SaveGeneration.GEN6_ORAS
            else -> PkSaveEngine.SaveGeneration.GEN7_USUM
        }
        val scroll = ScrollView(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 24, 36, 16)
            setBackgroundColor(Color.parseColor("#181820"))
        }
        scroll.addView(root)

        val cal = Calendar.getInstance()
        val editYear = EditText(context).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setTextColor(Color.WHITE)
            setText((if (mon.metYear in 2000..2099) mon.metYear else cal.get(Calendar.YEAR)).toString())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f)
        }
        val editMonth = EditText(context).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setTextColor(Color.WHITE)
            setText((if (mon.metMonth in 1..12) mon.metMonth else cal.get(Calendar.MONTH) + 1).toString())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val editDay = EditText(context).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setTextColor(Color.WHITE)
            setText((if (mon.metDay in 1..31) mon.metDay else cal.get(Calendar.DAY_OF_MONTH)).toString())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        if (effSaveGen.generationNumber >= 4) {
            root.addView(TextView(context).apply {
                text = context.getString(R.string.pkv_meta_date_label)
                setTextColor(Color.parseColor("#A5D6A7"))
                textSize = 11f
                typeface = Typeface.MONOSPACE
            })
            val dateRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            dateRow.addView(editYear)
            dateRow.addView(editMonth)
            dateRow.addView(editDay)
            val btnToday = Button(context).apply {
                text = context.getString(R.string.pkv_meta_today)
                setTextColor(Color.parseColor("#00E5FF"))
                setBackgroundColor(Color.parseColor("#252538"))
                textSize = 10f
                setOnClickListener {
                    val now = Calendar.getInstance()
                    editYear.setText(now.get(Calendar.YEAR).toString())
                    editMonth.setText((now.get(Calendar.MONTH) + 1).toString())
                    editDay.setText(now.get(Calendar.DAY_OF_MONTH).toString())
                }
            }
            dateRow.addView(btnToday)
            root.addView(dateRow)
        }

        val langEntries = PkLegalityAndDataEngine.LANGUAGE_NAMES.entries.toList()
        val langSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_dropdown_item,
                langEntries.map { it.value }
            )
            val curLangIdx = langEntries.indexOfFirst { it.key == mon.language }.takeIf { it >= 0 } ?: 0
            setSelection(curLangIdx)
        }
        if (effSaveGen.generationNumber >= 3) {
            root.addView(TextView(context).apply {
                text = context.getString(R.string.pkv_meta_lang_label)
                setTextColor(Color.parseColor("#90CAF9"))
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setPadding(0, 14, 0, 0)
            })
            root.addView(langSpinner)
        }

        val maxAbil = effSaveGen.maxAbilityId.coerceAtLeast(1)
        val editAbility = EditText(context).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setTextColor(Color.WHITE)
            setText(PkSaveEngine.sanitizeAbilityForGeneration(mon.abilityId, effSaveGen).toString())
        }
        if (effSaveGen.maxAbilityId > 0) {
            root.addView(TextView(context).apply {
                text = context.getString(R.string.pkv_meta_ability_label, maxAbil)
                setTextColor(Color.parseColor("#FFE082"))
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setPadding(0, 14, 0, 0)
            })
            root.addView(editAbility)
        }

        val editForm = EditText(context).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setTextColor(Color.WHITE)
            setText(mon.formId.coerceAtLeast(0).toString())
        }
        if (effSaveGen.generationNumber >= 4) {
            root.addView(TextView(context).apply {
                text = context.getString(R.string.pkv_meta_form_label)
                setTextColor(Color.parseColor("#CE93D8"))
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setPadding(0, 14, 0, 0)
            })
            root.addView(editForm)
        }

        AlertDialog.Builder(context)
            .setTitle("${context.getString(R.string.pkv_meta_editor_title)} • ${mon.displayName}")
            .setView(scroll)
            .setPositiveButton(context.getString(R.string.pkv_meta_save)) { _, _ ->
                if (effSaveGen.generationNumber >= 4) {
                    val y = editYear.text.toString().toIntOrNull()?.coerceIn(2000, 2099) ?: cal.get(Calendar.YEAR)
                    val m = editMonth.text.toString().toIntOrNull()?.coerceIn(1, 12) ?: (cal.get(Calendar.MONTH) + 1)
                    val d = editDay.text.toString().toIntOrNull()?.coerceIn(1, 31) ?: cal.get(Calendar.DAY_OF_MONTH)
                    mon.metYear = y
                    mon.metMonth = m
                    mon.metDay = d
                    val rawForm = editForm.text.toString().toIntOrNull() ?: 0
                    mon.formId = PkSaveEngine.sanitizeFormForGeneration(mon.nationalDex, rawForm, effSaveGen)
                }
                if (effSaveGen.generationNumber >= 3) {
                    val chosenLang = langEntries.getOrNull(langSpinner.selectedItemPosition)?.key ?: mon.language
                    mon.language = chosenLang
                }
                if (effSaveGen.maxAbilityId > 0) {
                    val rawAbil = editAbility.text.toString().toIntOrNull() ?: mon.abilityId
                    mon.abilityId = PkSaveEngine.sanitizeAbilityForGeneration(rawAbil, effSaveGen)
                }
                persistCurrentSelectedMonsterModification(mon)
                txtStatusFeedback.text = "${mon.displayName}: metadatos actualizados (${mon.metYear}-${mon.metMonth}-${mon.metDay})."
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // Adaptador de cuadrícula retro de 30 casillas
    private inner class SlotAdapter(private val isGameGrid: Boolean) : BaseAdapter() {
        override fun getCount(): Int = 30
        override fun getItem(position: Int): Any? = if (isGameGrid) currentGameMonsters[position] else currentVaultMonsters[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val v = convertView ?: LayoutInflater.from(context).inflate(R.layout.item_pkvault_slot, parent, false)
            val mon = if (isGameGrid) currentGameMonsters[position] else currentVaultMonsters[position]

            val frame = v.findViewById<FrameLayout>(R.id.slotFrame)
            val img = v.findViewById<ImageView>(R.id.imgSlotIcon)
            val txtEmpty = v.findViewById<TextView>(R.id.txtSlotEmpty)
            val txtBadge = v.findViewById<TextView>(R.id.txtSlotBadge)

            val isSelected = (selectedIsGame == isGameGrid && selectedSlotIndex == position)
            if (isSelected) {
                frame.setBackgroundColor(Color.parseColor("#FF8A00"))
            } else {
                frame.setBackgroundColor(Color.parseColor("#1E1E24"))
            }

            val dm = context.resources.displayMetrics
            val density = dm.density
            val isLandscape = dm.widthPixels > dm.heightPixels
            val spacingPx = (2 * density).toInt()
            val parentW = if (parent != null && parent.width > 0) {
                parent.width
            } else {
                val totalW = (dm.widthPixels * 0.96f).toInt() - (32 * density).toInt()
                if (viewMode == 0) (totalW / 2) else totalW
            }
            val rawColWidth = (parentW - (spacingPx * 5)) / 6
            val maxColPx = if (isLandscape) (34 * density).toInt() else (58 * density).toInt()
            val minColPx = (22 * density).toInt()
            val colWidth = rawColWidth.coerceIn(minColPx, maxColPx)
            val lp = frame.layoutParams
            if (lp != null && lp.height != colWidth) {
                lp.width = colWidth
                lp.height = colWidth
                frame.layoutParams = lp
            }

            if (mon != null) {
                txtEmpty.visibility = View.GONE
                img.visibility = View.VISIBLE
                val bmp = PkRomIconRenderer.getOrRenderBadge(context, mon, 64)
                img.setImageBitmap(bmp)
                txtBadge.visibility = View.GONE
            } else {
                txtEmpty.visibility = View.VISIBLE
                img.visibility = View.GONE
                txtBadge.visibility = View.GONE
            }

            v.setOnClickListener {
                selectedIsGame = isGameGrid
                selectedSlotIndex = position
                inspectMonster(mon)
                gameAdapter.notifyDataSetChanged()
                vaultAdapter.notifyDataSetChanged()
            }

            return v
        }
    }
}
