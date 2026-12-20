package com.example.chessreviewer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

data class ArrowSpec(
    val from: Int,
    val to: Int,
    val color: Int = 0xFF2ED573.toInt(),
    val label: String = "",
    val rank: Int = 0
)

class ArrowOverlay(context: Context) : View(context) {
    private var fromSq = -1
    private var toSq = -1
    private var whiteBottom = true
    private var arrows: List<ArrowSpec> = emptyList()

    private val green = 0xFF2ED573.toInt()
    private val haloColor = 0x70000000

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        color = 0xFFFFFFFF.toInt()
    }
    private val labelBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xCC000000.toInt()
    }

    init {
        setWillNotDraw(false)
    }

    fun hasMove(): Boolean =
        arrows.isNotEmpty() || (fromSq in 0..63 && toSq in 0..63 && fromSq != toSq)

    fun setMove(from: Int, to: Int, whiteAtBottom: Boolean) {
        arrows = emptyList()
        fromSq = from
        toSq = to
        whiteBottom = whiteAtBottom
        invalidate()
    }

    fun setMoves(moves: List<ArrowSpec>, whiteAtBottom: Boolean) {
        arrows = moves
        fromSq = -1
        toSq = -1
        whiteBottom = whiteAtBottom
        invalidate()
    }

    fun setOrientation(whiteAtBottom: Boolean) {
        if (whiteBottom == whiteAtBottom) return
        whiteBottom = whiteAtBottom
        invalidate()
    }

    fun clear() {
        if (arrows.isEmpty() && fromSq == -1 && toSq == -1) return
        arrows = emptyList()
        fromSq = -1
        toSq = -1
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val side = min(width, height).toFloat()
        if (side <= 0f) return
        val cell = side / 8f

        if (arrows.isNotEmpty()) {
            val sorted = arrows.sortedByDescending { it.rank }
            for (spec in sorted) {
                val scale = (1.0f - 0.18f * spec.rank.coerceAtMost(3)).coerceAtLeast(0.5f)
                drawArrow(canvas, spec.from, spec.to, cell, spec.color, spec.label, scale)
            }
            return
        }

        if (fromSq !in 0..63 || toSq !in 0..63 || fromSq == toSq) return
        drawArrow(canvas, fromSq, toSq, cell, green, "", 1.0f)
    }

    private fun drawArrow(
        canvas: Canvas,
        from: Int,
        to: Int,
        cell: Float,
        color: Int,
        label: String,
        thicknessScale: Float
    ) {
        if (from !in 0..63 || to !in 0..63 || from == to) return

        val sx = centerX(from, cell)
        val sy = centerY(from, cell)
        val tx = centerX(to, cell)
        val ty = centerY(to, cell)

        val dx = tx - sx
        val dy = ty - sy
        val dist = hypot(dx, dy)
        if (dist < cell * 0.5f) return
        val ux = dx / dist
        val uy = dy / dist

        val startX = sx + ux * cell * 0.22f
        val startY = sy + uy * cell * 0.22f
        val tipX = tx - ux * cell * 0.20f
        val tipY = ty - uy * cell * 0.20f
        val headLen = cell * 0.40f
        val headHalf = cell * 0.25f
        val baseX = tipX - ux * headLen
        val baseY = tipY - uy * headLen

        ringPaint.color = (color and 0x00FFFFFF) or 0x40000000
        canvas.drawCircle(tx, ty, cell * 0.43f, ringPaint)

        val width = cell * 0.18f * thicknessScale

        strokePaint.color = haloColor
        strokePaint.strokeWidth = width * 1.5f
        canvas.drawLine(startX, startY, baseX, baseY, strokePaint)

        strokePaint.color = color
        strokePaint.strokeWidth = width
        canvas.drawLine(startX, startY, baseX, baseY, strokePaint)

        val outer = Path()
        outer.moveTo(tipX + ux * headLen * 0.12f, tipY + uy * headLen * 0.12f)
        outer.lineTo(baseX - uy * headHalf * 1.16f, baseY + ux * headHalf * 1.16f)
        outer.lineTo(baseX + uy * headHalf * 1.16f, baseY - ux * headHalf * 1.16f)
        outer.close()
        fillPaint.color = haloColor
        canvas.drawPath(outer, fillPaint)

        val inner = Path()
        inner.moveTo(tipX, tipY)
        inner.lineTo(baseX - uy * headHalf * 0.82f, baseY + ux * headHalf * 0.82f)
        inner.lineTo(baseX + uy * headHalf * 0.82f, baseY - ux * headHalf * 0.82f)
        inner.close()
        fillPaint.color = color
        canvas.drawPath(inner, fillPaint)

        if (label.isNotEmpty()) {
            val ts = cell * 0.30f * thicknessScale.coerceAtLeast(0.85f)
            textPaint.textSize = ts
            val tw = textPaint.measureText(label)
            val pad = cell * 0.06f
            val perpX = -uy * cell * 0.32f
            val perpY = ux * cell * 0.32f
            val lx = baseX + perpX
            val ly = baseY + perpY
            val rect = RectF(lx - tw / 2 - pad, ly - ts / 2 - pad, lx + tw / 2 + pad, ly + ts / 2 + pad)
            canvas.drawRoundRect(rect, cell * 0.08f, cell * 0.08f, labelBgPaint)
            canvas.drawText(label, lx, ly + ts * 0.35f, textPaint)
        }
    }

    private fun centerX(sq: Int, cell: Float): Float {
        val file = sq % 8
        val col = if (whiteBottom) file else 7 - file
        return (col + 0.5f) * cell
    }

    private fun centerY(sq: Int, cell: Float): Float {
        val rank = sq / 8
        val row = if (whiteBottom) 7 - rank else rank
        return (row + 0.5f) * cell
    }
}
