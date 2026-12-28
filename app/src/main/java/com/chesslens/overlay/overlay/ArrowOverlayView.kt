package com.chesslens.overlay.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import com.chesslens.overlay.chess.Square
import com.chesslens.overlay.engine.MoveSuggestion
import com.chesslens.overlay.vision.BoardBounds
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Full-screen transparent, click-through View that draws:
 * - Corner lock brackets (green on your turn, muted gray while waiting for opponent)
 * - Subtle live evaluation bar along the left edge of the board
 * - Top 3 move arrows with crisp outlines & collision-free win% pill badges
 */
class ArrowOverlayView(context: Context) : View(context) {

    private var boardBounds: BoardBounds? = null
    private var isFlipped: Boolean = false
    private var isMyTurn: Boolean = true
    private var suggestions: List<MoveSuggestion> = emptyList()
    private var arrowsVisible: Boolean = true

    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }

    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(185, 8, 12, 18)
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(235, 14, 18, 26)
    }

    private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 24f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private val evalBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(215, 24, 28, 36)
    }

    private val evalFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(235, 242, 245, 250)
    }

    private val evalBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.argb(170, 0, 230, 118)
    }

    fun updateOverlay(
        bounds: BoardBounds?,
        flipped: Boolean,
        moves: List<MoveSuggestion>,
        visible: Boolean,
        myTurn: Boolean = true
    ) {
        boardBounds = bounds
        isFlipped = flipped
        suggestions = moves
        arrowsVisible = visible
        isMyTurn = myTurn
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!arrowsVisible) return
        val bounds = boardBounds ?: return

        drawCornerBrackets(canvas, bounds)

        val topMove = suggestions.firstOrNull()
        if (topMove != null) {
            drawEvalBar(canvas, bounds, topMove)
        }

        if (suggestions.isEmpty()) return

        // Draw rank #3 first, then #2, then #1 on top so best move is always clearest
        val placedBadges = mutableListOf<RectF>()
        for (move in suggestions.sortedByDescending { it.rank }) {
            drawMoveArrow(canvas, bounds, move, placedBadges)
        }
    }

    private fun drawCornerBrackets(canvas: Canvas, b: BoardBounds) {
        bracketPaint.color = if (isMyTurn) {
            Color.argb(200, 0, 230, 118)
        } else {
            Color.argb(120, 148, 163, 184)
        }

        val len = (b.cellSize * 0.42f).coerceAtLeast(22f)
        val l = b.left
        val t = b.top
        val r = b.right
        val bt = b.bottom

        // Top-left
        canvas.drawLine(l, t, l + len, t, bracketPaint)
        canvas.drawLine(l, t, l, t + len, bracketPaint)
        // Top-right
        canvas.drawLine(r, t, r - len, t, bracketPaint)
        canvas.drawLine(r, t, r, t + len, bracketPaint)
        // Bottom-left
        canvas.drawLine(l, bt, l + len, bt, bracketPaint)
        canvas.drawLine(l, bt, l, bt - len, bracketPaint)
        // Bottom-right
        canvas.drawLine(r, bt, r - len, bt, bracketPaint)
        canvas.drawLine(r, bt, r, bt - len, bracketPaint)
    }

    private fun drawEvalBar(canvas: Canvas, b: BoardBounds, topMove: MoveSuggestion) {
        val barWidth = 10f
        val barLeft = (b.left + 3f).coerceAtLeast(2f)
        val barTop = b.top + 8f
        val barBottom = b.bottom - 8f
        val barH = barBottom - barTop
        if (barH < 60f) return

        val bgRect = RectF(barLeft, barTop, barLeft + barWidth, barBottom)
        canvas.drawRoundRect(bgRect, 5f, 5f, evalBgPaint)

        // Fill from bottom (player's side) based on winPercent (0..100)
        val fraction = (topMove.winPercent / 100f).coerceIn(0.05f, 0.95f)
        val fillTop = barBottom - barH * fraction
        val fillRect = RectF(barLeft, fillTop, barLeft + barWidth, barBottom)
        evalFillPaint.color = when {
            topMove.winPercent >= 55 -> Color.argb(235, 0, 230, 118)
            topMove.winPercent <= 42 -> Color.argb(235, 255, 82, 82)
            else -> Color.argb(230, 241, 245, 249)
        }
        canvas.drawRoundRect(fillRect, 5f, 5f, evalFillPaint)
        canvas.drawRoundRect(bgRect, 5f, 5f, evalBorderPaint)
    }

    private fun drawMoveArrow(
        canvas: Canvas,
        b: BoardBounds,
        move: MoveSuggestion,
        placedBadges: MutableList<RectF>
    ) {
        val (fx, fy) = squareCenter(b, move.from)
        val (tx, ty) = squareCenter(b, move.to)

        val dx = tx - fx
        val dy = ty - fy
        val dist = hypot(dx, dy)
        if (dist < 1f) return

        val (color, strokeRatio, alpha) = when (move.rank) {
            1 -> Triple(Color.rgb(0, 230, 118), 0.16f, 235)     // Emerald Green (#1 Best)
            2 -> Triple(Color.rgb(41, 182, 246), 0.125f, 205)   // Sky Blue (#2)
            else -> Triple(Color.rgb(255, 183, 77), 0.105f, 190) // Amber (#3)
        }

        val strokeWidth = (b.cellSize * strokeRatio).coerceIn(8f, 22f)
        val headLength = strokeWidth * 2.25f
        val headWidth = strokeWidth * 1.95f

        val ux = dx / dist
        val uy = dy / dist

        val startX = fx + ux * (b.cellSize * 0.14f)
        val startY = fy + uy * (b.cellSize * 0.14f)
        val tipX = tx - ux * (b.cellSize * 0.08f)
        val tipY = ty - uy * (b.cellSize * 0.08f)
        val shaftEndX = tipX - ux * (headLength * 0.72f)
        val shaftEndY = tipY - uy * (headLength * 0.72f)

        // Subtle dark outline so arrow pops over both light and dark squares
        outlinePaint.strokeWidth = strokeWidth + 5f
        canvas.drawLine(startX, startY, shaftEndX, shaftEndY, outlinePaint)

        val shaftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            this.alpha = alpha
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
            strokeCap = Paint.Cap.ROUND
        }
        val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            this.alpha = (alpha + 20).coerceAtMost(255)
            style = Paint.Style.FILL
        }

        canvas.drawLine(startX, startY, shaftEndX, shaftEndY, shaftPaint)

        val angle = atan2(dy.toDouble(), dx.toDouble())
        val leftX = tipX - headLength * cos(angle).toFloat() + headWidth * 0.5f * sin(angle).toFloat()
        val leftY = tipY - headLength * sin(angle).toFloat() - headWidth * 0.5f * cos(angle).toFloat()
        val rightX = tipX - headLength * cos(angle).toFloat() - headWidth * 0.5f * sin(angle).toFloat()
        val rightY = tipY - headLength * sin(angle).toFloat() + headWidth * 0.5f * cos(angle).toFloat()

        val headPath = Path().apply {
            moveTo(tipX, tipY)
            lineTo(leftX, leftY)
            lineTo(rightX, rightY)
            close()
        }
        canvas.drawPath(headPath, headPaint)

        // Win% + Eval pill badge (only #1 shows eval label for compactness, others show win%)
        val badgeText = if (move.rank == 1) "${move.winPercent}% (${move.evalLabel})" else "${move.winPercent}%"
        badgeTextPaint.textSize = (b.cellSize * 0.21f).coerceIn(18f, 30f)
        val textW = badgeTextPaint.measureText(badgeText)
        val padH = 10f
        val padV = 5f
        val fm = badgeTextPaint.fontMetrics
        val textH = fm.descent - fm.ascent

        val halfW = textW / 2f + padH
        val halfH = textH / 2f + padV

        // Avoid overlapping previously placed badges
        val badgeCx = tx.coerceIn(b.left + halfW + 12f, b.right - halfW - 6f)
        var badgeCy = (ty - b.cellSize * 0.34f).coerceIn(b.top + halfH + 4f, b.bottom - halfH - 4f)
        var rect = RectF(badgeCx - halfW, badgeCy - halfH, badgeCx + halfW, badgeCy + halfH)

        var shifts = 0
        while (shifts < 3 && placedBadges.any { RectF.intersects(it, rect) }) {
            badgeCy = if (shifts % 2 == 0) {
                (badgeCy + halfH * 2.2f).coerceAtMost(b.bottom - halfH - 4f)
            } else {
                (badgeCy - halfH * 2.2f).coerceAtLeast(b.top + halfH + 4f)
            }
            rect = RectF(badgeCx - halfW, badgeCy - halfH, badgeCx + halfW, badgeCy + halfH)
            shifts++
        }
        placedBadges.add(rect)

        badgeBorderPaint.color = color
        canvas.drawRoundRect(rect, 12f, 12f, badgeBgPaint)
        canvas.drawRoundRect(rect, 12f, 12f, badgeBorderPaint)
        val textY = badgeCy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(badgeText, badgeCx, textY, badgeTextPaint)

        // Subtle rank dot on #1 target corner when moves share visual proximity
        if (abs(dx) < b.cellSize * 0.5f && abs(dy) < b.cellSize * 0.5f) return
    }

    private fun squareCenter(b: BoardBounds, sq: Square): Pair<Float, Float> {
        val vr = if (isFlipped) 7 - sq.row else sq.row
        val vc = if (isFlipped) 7 - sq.col else sq.col
        val cx = b.left + (vc + 0.5f) * b.cellSize
        val cy = b.top + (vr + 0.5f) * b.cellSize
        return cx to cy
    }
}
