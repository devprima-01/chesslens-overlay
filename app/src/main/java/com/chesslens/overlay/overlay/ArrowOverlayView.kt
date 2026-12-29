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
 * Full-screen transparent, click-through View that renders:
 * - Physical-screen-aligned coordinates (`getLocationOnScreen` compensation for status bars/notches)
 * - Outer corner lock brackets & horizontal Eval Bar OUTSIDE the 8x8 squares (zero pixel intrusion)
 * - Special ★ GAMBIT double origin ring & badge for Gambit Book moves, plus chroma-keyed Stockfish arrows.
 */
class ArrowOverlayView(context: Context) : View(context) {

    private var boardBounds: BoardBounds? = null
    private var isFlipped: Boolean = false
    private var isMyTurn: Boolean = true
    private var isBoxLocked: Boolean = false
    private var suggestions: List<MoveSuggestion> = emptyList()
    private var arrowsVisible: Boolean = true
    private val windowLocation = IntArray(2)

    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }

    private val originRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        color = Color.rgb(0, 232, 126)
    }

    private val gambitInnerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        color = Color.rgb(0, 176, 255)
    }

    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(220, 28, 16, 118)
    }

    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(242, 28, 16, 118)
    }

    private val badgeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.8f
    }

    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(175, 248, 255)
        textSize = 24f
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }

    private val evalBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(225, 28, 16, 118)
    }

    private val evalFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(0, 232, 126)
    }

    private val evalBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.rgb(0, 176, 255)
    }

    fun updateOverlay(
        bounds: BoardBounds?,
        flipped: Boolean,
        moves: List<MoveSuggestion>,
        visible: Boolean,
        myTurn: Boolean = true,
        boxLocked: Boolean = false
    ) {
        boardBounds = bounds
        isFlipped = flipped
        suggestions = moves
        arrowsVisible = visible
        isMyTurn = myTurn
        isBoxLocked = boxLocked
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!arrowsVisible) return
        val bounds = boardBounds ?: return

        getLocationOnScreen(windowLocation)
        val saveCount = canvas.save()
        canvas.translate(-windowLocation[0].toFloat(), -windowLocation[1].toFloat())

        try {
            drawOuterCornerBrackets(canvas, bounds)

            val topMove = suggestions.firstOrNull()
            if (topMove != null) {
                drawOuterHorizontalEvalBar(canvas, bounds, topMove)
                drawBestOriginHighlight(canvas, bounds, topMove)
            }

            if (suggestions.isNotEmpty()) {
                val placedBadges = mutableListOf<RectF>()
                for (move in suggestions.sortedByDescending { it.rank }) {
                    drawMoveArrow(canvas, bounds, move, placedBadges)
                }
            }
        } finally {
            canvas.restoreToCount(saveCount)
        }
    }

    private fun drawBestOriginHighlight(canvas: Canvas, b: BoardBounds, best: MoveSuggestion) {
        val (cx, cy) = squareCenter(b, best.from)
        val inset = b.cellSize * 0.42f
        val rect = RectF(cx - inset, cy - inset, cx + inset, cy + inset)
        val specialHighlight = best.isGambitBook || best.isTalMove
        originRingPaint.color = if (specialHighlight) Color.rgb(210, 40, 255) else Color.rgb(0, 232, 126)
        canvas.drawRoundRect(rect, 10f, 10f, originRingPaint)

        if (specialHighlight) {
            val inner = inset - 5f
            if (inner > 6f) {
                val innerRect = RectF(cx - inner, cy - inner, cx + inner, cy + inner)
                gambitInnerRingPaint.color = if (best.isTalMove && !best.isGambitBook) {
                    Color.rgb(0, 232, 126)
                } else {
                    Color.rgb(0, 176, 255)
                }
                canvas.drawRoundRect(innerRect, 8f, 8f, gambitInnerRingPaint)
            }
        }
    }

    private fun drawOuterCornerBrackets(canvas: Canvas, b: BoardBounds) {
        bracketPaint.color = when {
            isBoxLocked && isMyTurn -> Color.rgb(0, 232, 126)
            isMyTurn -> Color.rgb(0, 232, 126)
            else -> Color.rgb(0, 176, 255)
        }

        val len = (b.cellSize * 0.40f).coerceAtLeast(22f)
        val maxScreenX = (width + windowLocation[0] - 1).toFloat()
        val maxScreenY = (height + windowLocation[1] - 1).toFloat()

        val l = (b.left - 2f).coerceAtLeast(1f)
        val t = (b.top - 3f).coerceAtLeast(1f)
        val r = (b.right + 2f).coerceAtMost(maxScreenX)
        val bt = (b.bottom + 3f).coerceAtMost(maxScreenY)

        canvas.drawLine(l, t, l + len, t, bracketPaint)
        canvas.drawLine(l, t, l, t + len, bracketPaint)

        canvas.drawLine(r, t, r - len, t, bracketPaint)
        canvas.drawLine(r, t, r, t + len, bracketPaint)

        canvas.drawLine(l, bt, l + len, bt, bracketPaint)
        canvas.drawLine(l, bt, l, bt - len, bracketPaint)

        canvas.drawLine(r, bt, r - len, bt, bracketPaint)
        canvas.drawLine(r, bt, r, bt - len, bracketPaint)
    }

    private fun drawOuterHorizontalEvalBar(canvas: Canvas, b: BoardBounds, topMove: MoveSuggestion) {
        val barH = 8f
        val barTop = if (b.top >= 18f) b.top - 13f else (b.bottom + 6f)
        val barLeft = b.left + 28f
        val barRight = b.right - 28f
        val barW = barRight - barLeft
        if (barW < 80f) return

        val bgRect = RectF(barLeft, barTop, barRight, barTop + barH)
        canvas.drawRoundRect(bgRect, 4f, 4f, evalBgPaint)

        val fraction = (topMove.winPercent / 100f).coerceIn(0.05f, 0.95f)
        val fillRight = barLeft + barW * fraction
        val fillRect = RectF(barLeft, barTop, fillRight, barTop + barH)
        evalFillPaint.color = when {
            topMove.isGambitBook -> Color.rgb(0, 232, 126)
            topMove.winPercent >= 54 -> Color.rgb(0, 232, 126)
            topMove.winPercent <= 44 -> Color.rgb(210, 40, 255)
            else -> Color.rgb(0, 176, 255)
        }
        canvas.drawRoundRect(fillRect, 4f, 4f, evalFillPaint)
        canvas.drawRoundRect(bgRect, 4f, 4f, evalBorderPaint)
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

        val (color, strokeRatio) = when (move.rank) {
            1 -> Color.rgb(0, 232, 126) to 0.16f
            2 -> Color.rgb(0, 176, 255) to 0.12f
            else -> Color.rgb(210, 40, 255) to 0.105f
        }

        val strokeWidth = (b.cellSize * strokeRatio).coerceIn(8f, 22f)
        val headLength = strokeWidth * 2.2f
        val headWidth = strokeWidth * 1.9f

        val ux = dx / dist
        val uy = dy / dist

        val startX = fx + ux * (b.cellSize * 0.15f)
        val startY = fy + uy * (b.cellSize * 0.15f)
        val tipX = tx - ux * (b.cellSize * 0.08f)
        val tipY = ty - uy * (b.cellSize * 0.08f)
        val shaftEndX = tipX - ux * (headLength * 0.72f)
        val shaftEndY = tipY - uy * (headLength * 0.72f)

        outlinePaint.strokeWidth = strokeWidth + 4.5f
        canvas.drawLine(startX, startY, shaftEndX, shaftEndY, outlinePaint)

        val shaftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
            strokeCap = Paint.Cap.ROUND
        }
        val headPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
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

        // Monochrome symbols only (no color emojis on board canvas!) to preserve 100% chroma-key purity
        val badgeText = when {
            move.isGambitBook && move.isTalMove -> "★ TAL ${move.winPercent}%"
            move.isGambitBook -> "★ GAMBIT ${move.winPercent}%"
            move.isTalMove -> "★ TAL ${move.winPercent}% (${move.evalLabel})"
            move.rank == 1 -> "#1 ${move.winPercent}% (${move.evalLabel})"
            else -> "#${move.rank} ${move.winPercent}%"
        }
        badgeTextPaint.textSize = (b.cellSize * 0.19f).coerceIn(16.5f, 26f)
        val textW = badgeTextPaint.measureText(badgeText)
        val padH = 9f
        val padV = 4.5f
        val fm = badgeTextPaint.fontMetrics
        val textH = fm.descent - fm.ascent

        val halfW = textW / 2f + padH
        val halfH = textH / 2f + padV

        val badgeCx = tx.coerceIn(b.left + halfW + 6f, b.right - halfW - 6f)
        var badgeCy = (ty - b.cellSize * 0.35f).coerceIn(b.top + halfH + 4f, b.bottom - halfH - 4f)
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

        badgeBorderPaint.color = if (move.isGambitBook || move.isTalMove) Color.rgb(210, 40, 255) else color
        canvas.drawRoundRect(rect, 11f, 11f, badgeBgPaint)
        canvas.drawRoundRect(rect, 11f, 11f, badgeBorderPaint)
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
