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
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Full-screen transparent, click-through View that draws:
 * - Subtle corner lock brackets around the detected chessboard
 * - Top 3 Stockfish move arrows with win-probability percentage badges
 */
class ArrowOverlayView(context: Context) : View(context) {

    private var boardBounds: BoardBounds? = null
    private var isFlipped: Boolean = false
    private var suggestions: List<MoveSuggestion> = emptyList()
    private var arrowsVisible: Boolean = true

    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(180, 0, 230, 118)
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(225, 16, 20, 28)
    }

    private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 26f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    fun updateOverlay(
        bounds: BoardBounds?,
        flipped: Boolean,
        moves: List<MoveSuggestion>,
        visible: Boolean
    ) {
        boardBounds = bounds
        isFlipped = flipped
        suggestions = moves
        arrowsVisible = visible
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!arrowsVisible) return
        val bounds = boardBounds ?: return

        drawCornerBrackets(canvas, bounds)

        // Draw rank #3 first, then #2, then #1 on top so best move is always clearest
        for (move in suggestions.sortedByDescending { it.rank }) {
            drawMoveArrow(canvas, bounds, move)
        }
    }

    private fun drawCornerBrackets(canvas: Canvas, b: BoardBounds) {
        val len = (b.cellSize * 0.45f).coerceAtLeast(24f)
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

    private fun drawMoveArrow(canvas: Canvas, b: BoardBounds, move: MoveSuggestion) {
        val (fx, fy) = squareCenter(b, move.from)
        val (tx, ty) = squareCenter(b, move.to)

        val dx = tx - fx
        val dy = ty - fy
        val dist = hypot(dx, dy)
        if (dist < 1f) return

        val (color, strokeRatio, alpha) = when (move.rank) {
            1 -> Triple(Color.rgb(0, 230, 118), 0.16f, 225)     // Emerald Green (#1 Best)
            2 -> Triple(Color.rgb(41, 182, 246), 0.125f, 195)   // Sky Blue (#2)
            else -> Triple(Color.rgb(255, 183, 77), 0.105f, 175) // Amber (#3)
        }

        val strokeWidth = (b.cellSize * strokeRatio).coerceIn(8f, 24f)
        val headLength = strokeWidth * 2.3f
        val headWidth = strokeWidth * 1.9f

        val ux = dx / dist
        val uy = dy / dist

        // Start slightly off center, end slightly before target center
        val startX = fx + ux * (b.cellSize * 0.14f)
        val startY = fy + uy * (b.cellSize * 0.14f)
        val tipX = tx - ux * (b.cellSize * 0.08f)
        val tipY = ty - uy * (b.cellSize * 0.08f)
        val shaftEndX = tipX - ux * (headLength * 0.75f)
        val shaftEndY = tipY - uy * (headLength * 0.75f)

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

        // Shaft
        canvas.drawLine(startX, startY, shaftEndX, shaftEndY, shaftPaint)

        // Arrowhead triangle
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

        // Win % pill badge near arrowhead
        val badgeText = "${move.winPercent}%"
        badgeTextPaint.textSize = (b.cellSize * 0.24f).coerceIn(20f, 34f)
        val textW = badgeTextPaint.measureText(badgeText)
        val padH = 12f
        val padV = 6f
        val fm = badgeTextPaint.fontMetrics
        val textH = fm.descent - fm.ascent

        val badgeCx = tx
        val badgeCy = (ty - b.cellSize * 0.34f).coerceIn(b.top + textH, b.bottom - textH)
        val rect = RectF(
            badgeCx - textW / 2f - padH,
            badgeCy - textH / 2f - padV,
            badgeCx + textW / 2f + padH,
            badgeCy + textH / 2f + padV
        )

        badgeBorderPaint.color = color
        canvas.drawRoundRect(rect, 14f, 14f, badgeBgPaint)
        canvas.drawRoundRect(rect, 14f, 14f, badgeBorderPaint)
        val textY = badgeCy - (fm.ascent + fm.descent) / 2f
        canvas.drawText(badgeText, badgeCx, textY, badgeTextPaint)
    }

    private fun squareCenter(b: BoardBounds, sq: Square): Pair<Float, Float> {
        val vr = if (isFlipped) 7 - sq.row else sq.row
        val vc = if (isFlipped) 7 - sq.col else sq.col
        val cx = b.left + (vc + 0.5f) * b.cellSize
        val cy = b.top + (vr + 0.5f) * b.cellSize
        return cx to cy
    }
}
