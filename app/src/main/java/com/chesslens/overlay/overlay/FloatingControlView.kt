package com.chesslens.overlay.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.chesslens.overlay.chess.PieceColor
import com.chesslens.overlay.engine.EloProfile
import com.chesslens.overlay.engine.MoveSuggestion
import com.chesslens.overlay.gambit.GambitBook
import com.chesslens.overlay.service.OverlaySettings
import com.chesslens.overlay.service.PlayStyleMode
import com.chesslens.overlay.service.PlayerSideMode
import kotlin.math.abs

/**
 * Sleek translucent geometric Diamond + Thin Ring floating orb (38dp):
 * - Ultra-clean, subtle semi-transparent aesthetic when collapsed
 * - Tap 1x: Instant ON / OFF toggle for arrows & active analysis
 * - Long-press (0.42s): Opens full settings panel
 * - Drag: Freely repositionable anywhere along screen edges
 */
private class MinimalOrbView(context: Context) : View(context) {
    private var isActiveOn = true
    private var isTalMode = false
    private var isBoardLocked = false

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(190, 12, 16, 24)
    }

    private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.2f
        strokeCap = Paint.Cap.ROUND
    }

    private val diamondStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.8f
        strokeJoin = Paint.Join.ROUND
    }

    private val coreDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val diamondPath = Path()

    fun updateVisuals(activeOn: Boolean, talMode: Boolean, boardLocked: Boolean) {
        isActiveOn = activeOn
        isTalMode = talMode
        isBoardLocked = boardLocked
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val radius = (minOf(width, height) * 0.5f) - 4f
        if (radius <= 4f) return

        // Translucent dark-glass backing
        bgPaint.color = if (isActiveOn) {
            Color.argb(185, 11, 15, 23)
        } else {
            Color.argb(135, 15, 20, 30)
        }
        canvas.drawCircle(cx, cy, radius, bgPaint)

        // Accent color: muted slate when OFF, emerald when ON, fiery coral when ON + Mikhail Tal
        val accentColor = when {
            !isActiveOn -> Color.rgb(148, 163, 184)
            isTalMode -> Color.rgb(255, 118, 67)
            isBoardLocked -> Color.rgb(0, 232, 126)
            else -> Color.rgb(56, 189, 248)
        }

        // Thin minimalist outer ring
        outerRingPaint.color = accentColor
        outerRingPaint.alpha = if (isActiveOn) 225 else 110
        canvas.drawCircle(cx, cy, radius - 1.5f, outerRingPaint)

        // Sleek inner geometric diamond (❖)
        val d = radius * 0.44f
        diamondPath.reset()
        diamondPath.moveTo(cx, cy - d)
        diamondPath.lineTo(cx + d, cy)
        diamondPath.lineTo(cx, cy + d)
        diamondPath.lineTo(cx - d, cy)
        diamondPath.close()

        diamondStrokePaint.color = accentColor
        diamondStrokePaint.alpha = if (isActiveOn) 245 else 145
        canvas.drawPath(diamondPath, diamondStrokePaint)

        // Tiny glowing center crystal dot only when ON
        if (isActiveOn) {
            coreDotPaint.color = accentColor
            coreDotPaint.alpha = 240
            canvas.drawCircle(cx, cy, radius * 0.14f, coreDotPaint)
        }
    }
}

/**
 * Collapsible, draggable floating HUD v2.2:
 * - Minimalist Samar Mode (Default): tiny 38dp translucent geometric Diamond Orb (tap = ON/OFF, long-press = ⚙ panel)
 * - Full Pill Mode (Optional): compact status bar with quick chips
 * - Expanded `⚙` Panel:
 *   1. Playstyle Mode selector (`Objektif (Stockfish)` | `🔥 Mikhail Tal`)
 *   2. Minimalist HUD & Opacity controls (`❖ Samar` / `▬ Bilah` + `20%` `35%` `60%` `100%`)
 *   3. Live 56-Gambit switcher (`◀` / `▶` + `OFF`, including Alien Gambit & Martian Gambit)
 *   4. Player Color selector (`Auto` / `Putih` / `Hitam`)
 *   5. Elo 100..3300 `-100` / `+100` stepper + 8 quick presets
 *   6. Top 3 Recommended Moves text HUD + Live 8x8 Board Preview + `🔒 Kunci Kotak`
 */
@SuppressLint("ViewConstructor")
class FloatingControlView(
    context: Context,
    private val windowManager: WindowManager,
    private val layoutParams: WindowManager.LayoutParams,
    private val onScanClick: () -> Unit,
    private val onToggleAutoClick: () -> Unit,
    private val onToggleBoxLockClick: () -> Unit,
    private val onSideSelected: (PlayerSideMode) -> Unit,
    private val onEloChanged: (Int) -> Unit,
    private val onGambitChanged: (String) -> Unit,
    private val onPlayStyleChanged: (PlayStyleMode) -> Unit,
    private val onMinimalHudChanged: (Boolean) -> Unit,
    private val onHudOpacityChanged: (Int) -> Unit,
    private val onOpenAppClick: () -> Unit,
    private val onToggleVisibleClick: () -> Unit,
    private val onCloseClick: () -> Unit
) : LinearLayout(context) {

    private var expanded = false
    private var minimalHudMode = true
    private var hudOpacityPercent = 35
    private var currentSide = PlayerSideMode.AUTO
    private var currentElo = EloProfile.DEFAULT_ELO
    private var currentGambitId = GambitBook.NONE_ID
    private var currentPlayStyle = PlayStyleMode.NORMAL
    private var isBoxLocked = false

    private val minimalOrb: MinimalOrbView
    private val pillRow: LinearLayout
    private val expandedPanel: LinearLayout

    // Pill widgets
    private val statusDot: View
    private val statusText: TextView
    private val talChipPill: TextView
    private val sideChipPill: TextView
    private val visBtn: TextView

    // Expanded panel widgets
    private val panelTitle: TextView
    private val gambitNameText: TextView
    private val gambitDescText: TextView
    private val eloValueText: TextView
    private val modeToggleChip: TextView
    private val lockBoxChip: TextView
    private val hudStyleToggleChip: TextView
    private val topMovesText: TextView
    private val boardPreviewText: TextView
    private val engineFooterText: TextView
    private val playStyleButtons = mutableMapOf<PlayStyleMode, TextView>()
    private val opacityButtons = mutableMapOf<Int, TextView>()
    private val sideButtons = mutableMapOf<PlayerSideMode, TextView>()
    private val presetButtons = mutableMapOf<Int, TextView>()

    init {
        orientation = VERTICAL
        elevation = dp(10).toFloat()

        // ===== 0. Minimalist Translucent ON/OFF Orb (Default in v2.2) =====
        minimalOrb = MinimalOrbView(context).apply {
            val sizePx = dp(40)
            layoutParams = LayoutParams(sizePx, sizePx)
            alpha = 0.35f
            visibility = VISIBLE
        }
        addView(minimalOrb)

        // ===== 1. Full Collapsed Pill (Optional mode) =====
        pillRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = GONE
            setPadding(dp(10), dp(6), dp(8), dp(6))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(24).toFloat()
                setColor(Color.argb(242, 14, 18, 26))
                setStroke(dp(1), Color.argb(175, 0, 232, 126))
            }
        }

        statusDot = View(context).apply {
            layoutParams = LayoutParams(dp(9), dp(9)).apply { marginEnd = dp(6) }
            background = makeDot(Color.rgb(255, 193, 7))
        }
        pillRow.addView(statusDot)

        statusText = TextView(context).apply {
            text = "Memantau..."
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            maxLines = 1
            setPadding(0, 0, dp(5), 0)
        }
        pillRow.addView(statusText)

        talChipPill = makeChip("TAL", Color.rgb(160, 174, 192)) {
            onPlayStyleChanged(currentPlayStyle.next())
        }
        pillRow.addView(talChipPill)

        sideChipPill = makeChip("AUTO", Color.rgb(41, 182, 246)) {
            onSideSelected(currentSide.next())
        }
        pillRow.addView(sideChipPill)

        pillRow.addView(makeChip("⚙", Color.rgb(226, 232, 240)) {
            setExpanded(true)
        })

        pillRow.addView(makeChip("⟳", Color.rgb(0, 232, 126)) {
            onScanClick()
        })

        visBtn = makeChip("👁", Color.rgb(200, 210, 225)) {
            onToggleVisibleClick()
        }
        pillRow.addView(visBtn)

        pillRow.addView(makeChip("✕", Color.rgb(255, 82, 82)) {
            onCloseClick()
        })

        addView(pillRow)

        // ===== 2. Expanded Control Panel v2.2 =====
        expandedPanel = LinearLayout(context).apply {
            orientation = VERTICAL
            visibility = GONE
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LayoutParams(dp(300), LayoutParams.WRAP_CONTENT)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(18).toFloat()
                setColor(Color.argb(246, 12, 16, 24))
                setStroke(dp(1), Color.argb(175, 0, 232, 126))
            }
        }

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(6))
        }
        panelTitle = TextView(context).apply {
            text = "♟ ChessLens v2.1"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        header.addView(panelTitle)
        header.addView(makeChip("Daftar 56", Color.rgb(255, 183, 77)) {
            setExpanded(false)
            onOpenAppClick()
        })
        header.addView(makeChip("−", Color.rgb(203, 213, 225)) { setExpanded(false) })
        header.addView(makeChip("✕", Color.rgb(255, 82, 82)) { onCloseClick() })
        expandedPanel.addView(header)

        // --- Playstyle Mode Selector (Normal Stockfish vs 🔥 Mode Mikhail Tal) ---
        expandedPanel.addView(makeSectionLabel("GAYA BERMAIN (MODE MIKHAIL TAL)"))
        val styleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(3)
                bottomMargin = dp(7)
            }
        }
        for (style in listOf(PlayStyleMode.NORMAL, PlayStyleMode.MIKHAIL_TAL)) {
            val btn = makeSegmentButton(style.displayLabel) {
                onPlayStyleChanged(style)
            }
            playStyleButtons[style] = btn
            styleRow.addView(btn)
        }
        expandedPanel.addView(styleRow)

        // --- Gambit Selector Bar (56 Variations including Alien Gambit!) ---
        expandedPanel.addView(makeSectionLabel("MODE GAMBIT (56 VARIASI + ALIEN GAMBIT)"))
        val gambitRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(3)
            }
        }
        gambitRow.addView(makeStepperButton("◀") {
            val filter = sideFilterColor()
            onGambitChanged(GambitBook.cycleGambit(currentGambitId, -1, filter))
        })
        gambitNameText = TextView(context).apply {
            text = "Stockfish Murni (OFF)"
            setTextColor(Color.rgb(255, 183, 77))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(4), 0, dp(4), 0)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        gambitRow.addView(gambitNameText)
        gambitRow.addView(makeStepperButton("▶") {
            val filter = sideFilterColor()
            onGambitChanged(GambitBook.cycleGambit(currentGambitId, +1, filter))
        })
        gambitRow.addView(makeChip("OFF", Color.rgb(255, 138, 128)) {
            onGambitChanged(GambitBook.NONE_ID)
        })
        expandedPanel.addView(gambitRow)

        gambitDescText = TextView(context).apply {
            text = "Ketuk ◀ / ▶ atau tombol 'Daftar 56' untuk memilih gambit"
            setTextColor(Color.rgb(148, 163, 184))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            maxLines = 1
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
                bottomMargin = dp(7)
            }
        }
        expandedPanel.addView(gambitDescText)

        // --- Player Color Selector ---
        expandedPanel.addView(makeSectionLabel("WARNA PEMAIN"))
        val sideRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(3)
                bottomMargin = dp(7)
            }
        }
        for (mode in listOf(PlayerSideMode.AUTO, PlayerSideMode.WHITE, PlayerSideMode.BLACK)) {
            val btn = makeSegmentButton(mode.displayLabel) {
                onSideSelected(mode)
            }
            sideButtons[mode] = btn
            sideRow.addView(btn)
        }
        expandedPanel.addView(sideRow)

        // --- Elo Stepper & Presets ---
        expandedPanel.addView(makeSectionLabel("KEKUATAN ENGINE (ELO 100 – 3300)"))
        val stepperRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(3)
                bottomMargin = dp(4)
            }
        }
        stepperRow.addView(makeStepperButton("−100") {
            onEloChanged(EloProfile.clamp(currentElo - 100))
        })
        eloValueText = TextView(context).apply {
            text = "$currentElo • ${EloProfile.tierLabel(currentElo)}"
            setTextColor(Color.rgb(0, 232, 126))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        }
        stepperRow.addView(eloValueText)
        stepperRow.addView(makeStepperButton("+100") {
            onEloChanged(EloProfile.clamp(currentElo + 100))
        })
        expandedPanel.addView(stepperRow)

        val presetRow1 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(3)
            }
        }
        for ((elo, label) in listOf(200 to "200", 600 to "600", 1000 to "1000", 1400 to "1400")) {
            val btn = makePresetButton(label) { onEloChanged(elo) }
            presetButtons[elo] = btn
            presetRow1.addView(btn)
        }
        expandedPanel.addView(presetRow1)

        val presetRow2 = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(7)
            }
        }
        for ((elo, label) in listOf(1800 to "1800", 2200 to "2200", 2600 to "2600", 3300 to "MAX")) {
            val btn = makePresetButton(label) { onEloChanged(elo) }
            presetButtons[elo] = btn
            presetRow2.addView(btn)
        }
        expandedPanel.addView(presetRow2)

        // --- Top 3 Moves Readout ---
        expandedPanel.addView(makeSectionLabel("3 REKOMENDASI TERBAIK"))
        topMovesText = TextView(context).apply {
            text = "Menunggu giliran Anda..."
            setTextColor(Color.rgb(175, 248, 255))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.MONOSPACE
            setPadding(dp(8), dp(4), dp(8), dp(4))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
                bottomMargin = dp(6)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(9).toFloat()
                setColor(Color.argb(140, 20, 14, 68))
                setStroke(dp(1), Color.argb(95, 0, 176, 255))
            }
        }
        expandedPanel.addView(topMovesText)

        // --- Live 8x8 Board Preview ---
        expandedPanel.addView(makeSectionLabel("PAPAN YANG TERBACA LIVE (64 KOTAK)"))
        boardPreviewText = TextView(context).apply {
            text = "Belum ada papan terbaca"
            setTextColor(Color.rgb(226, 232, 240))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            gravity = Gravity.CENTER
            setPadding(dp(6), dp(4), dp(6), dp(4))
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2)
                bottomMargin = dp(7)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.argb(145, 6, 10, 16))
                setStroke(dp(1), Color.argb(70, 148, 163, 184))
            }
        }
        expandedPanel.addView(boardPreviewText)

        // --- Minimalist HUD & Opacity Row (Samar Mode!) ---
        expandedPanel.addView(makeSectionLabel("TAMPILAN SAMAR (KETUK ORB = ON/OFF • TAHAN = ⚙)"))
        val hudRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(3)
                bottomMargin = dp(6)
            }
        }
        hudStyleToggleChip = makeSegmentButton("❖ Samar") {
            onMinimalHudChanged(!minimalHudMode)
        }
        hudRow.addView(hudStyleToggleChip)
        for ((pct, label) in listOf(20 to "20%", 35 to "35%", 60 to "60%", 100 to "100%")) {
            val btn = makePresetButton(label) { onHudOpacityChanged(pct) }
            opacityButtons[pct] = btn
            hudRow.addView(btn)
        }
        expandedPanel.addView(hudRow)

        // --- Bottom Quick Actions (including Kunci Kotak for 0ms board lock!) ---
        val actionRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(4)
            }
        }
        modeToggleChip = makeSegmentButton("AUTO") { onToggleAutoClick() }
        lockBoxChip = makeSegmentButton("🔓 Kotak") { onToggleBoxLockClick() }
        actionRow.addView(modeToggleChip)
        actionRow.addView(lockBoxChip)
        actionRow.addView(makeSegmentButton("⟳ Sync") { onScanClick() })
        actionRow.addView(makeSegmentButton("👁") { onToggleVisibleClick() })
        expandedPanel.addView(actionRow)

        engineFooterText = TextView(context).apply {
            text = "Stockfish 19 • Siap"
            setTextColor(Color.rgb(148, 163, 184))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            gravity = Gravity.CENTER
            setPadding(0, dp(1), 0, 0)
        }
        expandedPanel.addView(engineFooterText)

        addView(expandedPanel)

        enableOrbInteraction(minimalOrb)
        enableDragging(pillRow)
        enableDragging(header)
        refreshHighlightStates()
    }

    private fun sideFilterColor(): PieceColor? = when (currentSide) {
        PlayerSideMode.WHITE -> PieceColor.WHITE
        PlayerSideMode.BLACK -> PieceColor.BLACK
        PlayerSideMode.AUTO -> null
    }

    private fun setExpanded(open: Boolean) {
        expanded = open
        minimalOrb.visibility = if (!open && minimalHudMode) VISIBLE else GONE
        pillRow.visibility = if (!open && !minimalHudMode) VISIBLE else GONE
        expandedPanel.visibility = if (open) VISIBLE else GONE
        try {
            windowManager.updateViewLayout(this, layoutParams)
        } catch (_: Exception) {
        }
    }

    fun updateState(
        label: String,
        boardLocked: Boolean,
        boxPositionPinned: Boolean,
        autoMode: Boolean,
        visible: Boolean,
        sideMode: PlayerSideMode,
        elo: Int,
        gambitId: String,
        playStyle: PlayStyleMode = PlayStyleMode.NORMAL,
        minimalHud: Boolean = true,
        hudOpacity: Int = 35,
        engineName: String,
        boardPreview: String? = null,
        suggestions: List<MoveSuggestion> = emptyList()
    ) {
        post {
            val hudModeChanged = minimalHudMode != minimalHud
            minimalHudMode = minimalHud
            hudOpacityPercent = hudOpacity.coerceIn(15, 100)
            currentSide = sideMode
            currentElo = EloProfile.clamp(elo)
            currentGambitId = gambitId
            currentPlayStyle = playStyle
            isBoxLocked = boxPositionPinned

            val isTal = playStyle == PlayStyleMode.MIKHAIL_TAL

            // Update sleek translucent Diamond Orb visuals & opacity
            val baseAlpha = (hudOpacityPercent / 100f).coerceIn(0.15f, 1f)
            minimalOrb.alpha = if (visible) baseAlpha else (baseAlpha * 0.65f).coerceAtLeast(0.14f)
            minimalOrb.updateVisuals(activeOn = visible, talMode = isTal, boardLocked = boardLocked)
            if (hudModeChanged && !expanded) {
                minimalOrb.visibility = if (minimalHudMode) VISIBLE else GONE
                pillRow.visibility = if (!minimalHudMode) VISIBLE else GONE
                try {
                    windowManager.updateViewLayout(this, layoutParams)
                } catch (_: Exception) {
                }
            }

            statusText.text = label
            statusDot.background = makeDot(
                when {
                    !visible -> Color.GRAY
                    boardLocked && isTal -> Color.rgb(255, 112, 67)
                    boardLocked -> Color.rgb(0, 232, 126)
                    else -> Color.rgb(255, 193, 7)
                }
            )

            talChipPill.text = if (isTal) "🔥 TAL" else "TAL"
            talChipPill.setTextColor(if (isTal) Color.rgb(15, 18, 25) else Color.rgb(160, 174, 192))
            talChipPill.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(11).toFloat()
                setColor(if (isTal) Color.rgb(255, 126, 71) else Color.argb(44, 255, 255, 255))
            }

            sideChipPill.text = when (sideMode) {
                PlayerSideMode.WHITE -> "PUTIH"
                PlayerSideMode.BLACK -> "HITAM"
                PlayerSideMode.AUTO -> "AUTO"
            }
            sideChipPill.setTextColor(
                when (sideMode) {
                    PlayerSideMode.WHITE -> Color.rgb(248, 250, 252)
                    PlayerSideMode.BLACK -> Color.rgb(255, 183, 77)
                    PlayerSideMode.AUTO -> Color.rgb(41, 182, 246)
                }
            )
            visBtn.alpha = if (visible) 1f else 0.4f

            val activeGambit = GambitBook.findById(gambitId)
            if (activeGambit != null) {
                val sideTag = if (activeGambit.color == PieceColor.WHITE) "P" else "H"
                gambitNameText.text = "★ ${activeGambit.name} [$sideTag]"
                gambitNameText.setTextColor(Color.rgb(0, 232, 126))
                gambitDescText.text = "${activeGambit.signature} • ${activeGambit.description}"
            } else if (isTal) {
                gambitNameText.text = "🔥 Repertoar Gambit Mikhail Tal (Auto)"
                gambitNameText.setTextColor(Color.rgb(255, 138, 101))
                gambitDescText.text = "Otomatis pilih Alien, Smith-Morra, Evans, Traxler, Benoni, dll!"
            } else {
                gambitNameText.text = "Stockfish Murni (Tanpa Gambit)"
                gambitNameText.setTextColor(Color.rgb(203, 213, 225))
                gambitDescText.text = "Ketuk ◀ / ▶ atau 'Daftar 56' untuk aktifkan pembukaan gambit"
            }

            panelTitle.text = if (isTal) "🔥 Tal Mode • Elo $currentElo" else "♟ ChessLens v2.2 • $currentElo"
            eloValueText.text = "$currentElo • ${EloProfile.tierLabel(currentElo)}"
            modeToggleChip.text = if (autoMode) "AUTO" else "1-TAP"
            modeToggleChip.setTextColor(if (autoMode) Color.rgb(41, 182, 246) else Color.rgb(255, 183, 77))

            lockBoxChip.text = if (boxPositionPinned) "🔒 Kunci" else "🔓 Auto"
            lockBoxChip.setTextColor(if (boxPositionPinned) Color.rgb(0, 232, 126) else Color.rgb(226, 232, 240))

            hudStyleToggleChip.text = if (minimalHudMode) "❖ Samar" else "▬ Bilah"
            hudStyleToggleChip.setTextColor(if (minimalHudMode) Color.rgb(0, 232, 126) else Color.rgb(203, 213, 225))

            topMovesText.text = if (suggestions.isEmpty()) {
                label
            } else {
                suggestions.sortedBy { it.rank }.joinToString("\n") { m ->
                    val prefix = when {
                        m.isGambitBook && m.isTalMove -> "🔥 #1"
                        m.isGambitBook -> "★ #1"
                        m.isTalMove -> "🔥 #1"
                        else -> "  #${m.rank}"
                    }
                    val tag = when {
                        m.isGambitBook && m.isTalMove -> "TAL GAMBIT (${m.winPercent}%)"
                        m.isGambitBook -> "GAMBIT (${m.winPercent}%)"
                        m.isTalMove -> "TAL ATTACK ${m.winPercent}% (${m.evalLabel})"
                        else -> "${m.winPercent}% (${m.evalLabel})"
                    }
                    "$prefix ${m.uciMove}  •  $tag"
                }
            }

            if (boardPreview != null) {
                boardPreviewText.text = boardPreview
            }
            val styleFooter = if (isTal) "🔥 Tal Mode" else engineName
            engineFooterText.text = "$styleFooter • $label"

            refreshHighlightStates()
        }
    }

    private fun refreshHighlightStates() {
        for ((style, btn) in playStyleButtons) {
            val active = style == currentPlayStyle
            val activeBg = if (style == PlayStyleMode.MIKHAIL_TAL) {
                Color.rgb(255, 126, 71)
            } else {
                Color.rgb(0, 232, 126)
            }
            btn.setTextColor(if (active) Color.rgb(11, 15, 23) else Color.rgb(203, 213, 225))
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(if (active) activeBg else Color.argb(40, 255, 255, 255))
            }
        }
        for ((pct, btn) in opacityButtons) {
            val active = abs(hudOpacityPercent - pct) <= 7
            btn.setTextColor(if (active) Color.rgb(11, 15, 23) else Color.rgb(226, 232, 240))
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(if (active) Color.rgb(0, 232, 126) else Color.argb(38, 255, 255, 255))
            }
        }
        for ((mode, btn) in sideButtons) {
            val active = mode == currentSide
            btn.setTextColor(if (active) Color.rgb(11, 15, 23) else Color.rgb(203, 213, 225))
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(if (active) Color.rgb(0, 232, 126) else Color.argb(40, 255, 255, 255))
            }
        }
        for ((presetElo, btn) in presetButtons) {
            val active = abs(currentElo - presetElo) <= 25
            btn.setTextColor(if (active) Color.rgb(11, 15, 23) else Color.rgb(226, 232, 240))
            btn.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(if (active) Color.rgb(41, 182, 246) else Color.argb(38, 255, 255, 255))
            }
        }
    }

    private fun makeSectionLabel(text: String): TextView = TextView(context).apply {
        this.text = text
        setTextColor(Color.rgb(148, 163, 184))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun makeChip(label: String, textColor: Int, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(7), dp(4), dp(7), dp(4))
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(3)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(11).toFloat()
                setColor(Color.argb(48, 255, 255, 255))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeSegmentButton(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(Color.rgb(226, 232, 240))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(3), dp(6), dp(3), dp(6))
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(4)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(10).toFloat()
                setColor(Color.argb(40, 255, 255, 255))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeStepperButton(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(5), dp(9), dp(5))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(9).toFloat()
                setColor(Color.argb(65, 255, 255, 255))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makePresetButton(label: String, onClick: () -> Unit): TextView {
        return TextView(context).apply {
            text = label
            setTextColor(Color.rgb(226, 232, 240))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(dp(2), dp(5), dp(2), dp(5))
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(4)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(8).toFloat()
                setColor(Color.argb(38, 255, 255, 255))
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeDot(color: Int): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    /**
     * Minimalist Orb gesture controller:
     * - Short Tap: Instant ON / OFF toggle
     * - Long Press (420ms): Open full ⚙ control panel
     * - Drag: Reposition orb anywhere on screen
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun enableOrbInteraction(orb: View) {
        val longPressHandler = Handler(Looper.getMainLooper())
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var dragging = false
        var longPressTriggered = false

        val longPressRunnable = Runnable {
            if (!dragging) {
                longPressTriggered = true
                setExpanded(true)
            }
        }

        orb.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    dragging = false
                    longPressTriggered = false
                    longPressHandler.removeCallbacks(longPressRunnable)
                    longPressHandler.postDelayed(longPressRunnable, 420L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) {
                        dragging = true
                        longPressHandler.removeCallbacks(longPressRunnable)
                    }
                    if (dragging) {
                        layoutParams.x = initialX + dx
                        layoutParams.y = initialY + dy
                        try {
                            windowManager.updateViewLayout(this, layoutParams)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    longPressHandler.removeCallbacks(longPressRunnable)
                    if (dragging) {
                        OverlaySettings.setPillPosition(context, layoutParams.x, layoutParams.y)
                    } else if (!longPressTriggered) {
                        onToggleVisibleClick()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    longPressHandler.removeCallbacks(longPressRunnable)
                    false
                }
                else -> false
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun enableDragging(handle: View) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var dragging = false

        handle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = layoutParams.x
                    initialY = layoutParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 6 || abs(dy) > 6) dragging = true
                    if (dragging) {
                        layoutParams.x = initialX + dx
                        layoutParams.y = initialY + dy
                        try {
                            windowManager.updateViewLayout(this, layoutParams)
                        } catch (_: Exception) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        OverlaySettings.setPillPosition(context, layoutParams.x, layoutParams.y)
                    }
                    dragging
                }
                else -> false
            }
        }
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()
}
