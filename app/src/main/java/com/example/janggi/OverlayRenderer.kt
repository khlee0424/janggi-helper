package com.example.janggi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import com.example.janggi.core.Grid
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

internal data class MoveVisual(
    val rank: Int,       // 1 = 빨간색(1순위), 2 = 주황색(2순위)
    val from: Int,
    val to: Int,
    val isPass: Boolean,
    val label: String
)

internal class OverlayState(
    val moves: List<MoveVisual>,
    val note: String
)

internal class OverlayView(ctx: Context) : View(ctx) {
    var grid: Grid? = null
    var state: OverlayState? = null
    var status: String = ""
    var frameWidth: Int = 0
    var frameHeight: Int = 0
    var displayWidth: Int = 0
    var displayHeight: Int = 0

    private val loc = IntArray(2)
    private val dp = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity

    // 1순위 = 선명한 빨간색, 2순위 = 진한 주황색 (G=124 -> 광원 감지 기준 g>=208 과 분리)
    private val COLOR_RANK1 = Color.rgb(255, 32, 32)
    private val COLOR_RANK2 = Color.rgb(255, 124, 0)

    private val outlineStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCC000000.toInt()
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val mainStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val bannerText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13.5f * sp
        isFakeBoldText = true
    }
    private val bannerBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDD101014.toInt()
    }
    private val keepClearPath = Path()
    private val arrowPath = Path()
    private val bannerRect = RectF()
    private val bannerLines = ArrayList<Pair<Int, String>>(3)

    /** (px, py) 에서 선분 (x1, y1)-(x2, y2) 까지의 최단 거리 */
    private fun distToSegment(px: Float, py: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        val len2 = dx * dx + dy * dy
        if (len2 < 1e-4f) return hypot(px - x1, py - y1)
        val t = (((px - x1) * dx + (py - y1) * dy) / len2).coerceIn(0f, 1f)
        return hypot(px - (x1 + t * dx), py - (y1 + t * dy))
    }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(loc)
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
        val rawGrid = grid
        // Binder IPC 제거: CaptureService 가 전달한 displayWidth/displayHeight 우선 사용
        val dw = if (displayWidth > 0) displayWidth else width
        val dh = if (displayHeight > 0) displayHeight else height
        val g = if (rawGrid != null && frameWidth > 0 && frameHeight > 0 && dw > 0 && dh > 0 &&
            (frameWidth != dw || frameHeight != dh)
        ) {
            val sx = dw.toFloat() / frameWidth
            val sy = dh.toFloat() / frameHeight
            Grid(rawGrid.x0 * sx, rawGrid.y0 * sy, rawGrid.dx * sx, rawGrid.dy * sy)
        } else {
            rawGrid
        }
        val st = state

        if (g != null && st != null && st.moves.isNotEmpty()) {
            val cell = min(g.dx, g.dy)
            val m1 = st.moves.firstOrNull { it.rank == 1 }
            val m2 = st.moves.firstOrNull { it.rank == 2 }
            val sameFrom = (m1 != null && m2 != null && m1.from == m2.from)
            val sameTo = (m1 != null && m2 != null && m1.to == m2.to)

            // 전체 90칸 대신 화살표 경로 주변(여유 반경 내) 교차점만 클리핑 제외해 GPU 부하 대폭 절감
            keepClearPath.reset()
            val safeRad = 0.40f * cell
            val hitThr = safeRad + 0.65f * cell
            val minR = minOf(m1?.from?.div(9) ?: 9, m1?.to?.div(9) ?: 9, m2?.from?.div(9) ?: 9, m2?.to?.div(9) ?: 9)
                .minus(1).coerceAtLeast(0)
            val maxR = maxOf(m1?.from?.div(9) ?: 0, m1?.to?.div(9) ?: 0, m2?.from?.div(9) ?: 0, m2?.to?.div(9) ?: 0)
                .plus(1).coerceAtMost(9)
            val minC = minOf(m1?.from?.rem(9) ?: 8, m1?.to?.rem(9) ?: 8, m2?.from?.rem(9) ?: 8, m2?.to?.rem(9) ?: 8)
                .minus(1).coerceAtLeast(0)
            val maxC = maxOf(m1?.from?.rem(9) ?: 0, m1?.to?.rem(9) ?: 0, m2?.from?.rem(9) ?: 0, m2?.to?.rem(9) ?: 0)
                .plus(1).coerceAtMost(8)

            for (r in minR..maxR) {
                val cy = g.cy(r)
                for (c in minC..maxC) {
                    val cx = g.cx(c)
                    val nearM1 = m1 != null && distToSegment(
                        cx, cy, g.cx(m1.from % 9), g.cy(m1.from / 9), g.cx(m1.to % 9), g.cy(m1.to / 9)
                    ) <= hitThr
                    val nearM2 = m2 != null && distToSegment(
                        cx, cy, g.cx(m2.from % 9), g.cy(m2.from / 9), g.cx(m2.to % 9), g.cy(m2.to / 9)
                    ) <= hitThr
                    if (nearM1 || nearM2) {
                        keepClearPath.addCircle(cx, cy, safeRad, Path.Direction.CW)
                    }
                }
            }

            canvas.save()
            canvas.clipOutPath(keepClearPath)

            // 2순위(주황색)를 먼저 그리고 1순위(빨간색)를 위에 그려 가독성 확보
            if (m2 != null) {
                drawRecommendation(canvas, g, m2, COLOR_RANK2, sameFrom, sameTo, dw)
            }
            if (m1 != null) {
                drawRecommendation(canvas, g, m1, COLOR_RANK1, sameFrom, sameTo, dw)
            }
            canvas.restore()

            drawMultiLineBanner(canvas, g, st, dw, dh)
            return
        }

        if (status.isNotEmpty()) {
            drawSingleBanner(canvas, g, status, dw, dh)
        }
    }

    private fun drawRecommendation(
        canvas: Canvas,
        g: Grid,
        mv: MoveVisual,
        color: Int,
        sameFrom: Boolean,
        sameTo: Boolean,
        dw: Int
    ) {
        val cell = min(g.dx, g.dy)
        val fx = g.cx(mv.from % 9)
        val fy = g.cy(mv.from / 9)
        val tx = g.cx(mv.to % 9)
        val ty = g.cy(mv.to / 9)

        val baseRad = 0.465f * cell
        val fromRad = if (sameFrom && mv.rank == 2) baseRad * 1.13f else baseRad
        val toRad = if (sameTo && mv.rank == 2) baseRad * 1.13f else baseRad
        val strokeW = (if (mv.rank == 1) 0.105f else 0.088f) * cell

        // 1) 출발 칸 원 + 도착 칸 원 (검은 외곽선 + 색상 본선)
        outlineStroke.strokeWidth = strokeW + 2.5f * dp
        mainStroke.strokeWidth = strokeW
        mainStroke.color = color

        canvas.drawCircle(fx, fy, fromRad, outlineStroke)
        canvas.drawCircle(fx, fy, fromRad, mainStroke)

        if (!mv.isPass) {
            canvas.drawCircle(tx, ty, toRad, outlineStroke)
            canvas.drawCircle(tx, ty, toRad, mainStroke)

            // 2) 출발 원 바깥에서 도착 원 바깥까지 방향 화살표
            val dx = tx - fx
            val dy = ty - fy
            val dist = hypot(dx, dy)
            if (dist > fromRad + toRad + 4f) {
                val ux = dx / dist
                val uy = dy / dist
                val perpX = if (sameFrom && sameTo) -uy * 0.06f * cell else 0f
                val perpY = if (sameFrom && sameTo) ux * 0.06f * cell else 0f

                val sx = fx + ux * fromRad + perpX
                val sy = fy + uy * fromRad + perpY
                val headLen = 0.24f * cell
                val ex = tx - ux * (toRad + headLen * 0.72f) + perpX
                val ey = ty - uy * (toRad + headLen * 0.72f) + perpY
                val tipX = tx - ux * (toRad * 0.92f) + perpX
                val tipY = ty - uy * (toRad * 0.92f) + perpY

                outlineStroke.strokeWidth = strokeW * 0.85f + 2.5f * dp
                mainStroke.strokeWidth = strokeW * 0.85f
                canvas.drawLine(sx, sy, ex, ey, outlineStroke)
                canvas.drawLine(sx, sy, ex, ey, mainStroke)

                val angle = atan2(dy, dx)
                val wing = 0.48f
                arrowPath.reset()
                arrowPath.moveTo(tipX, tipY)
                arrowPath.lineTo(
                    (tipX - headLen * cos(angle - wing)).toFloat(),
                    (tipY - headLen * sin(angle - wing)).toFloat()
                )
                arrowPath.lineTo(
                    (tipX - headLen * cos(angle + wing)).toFloat(),
                    (tipY - headLen * sin(angle + wing)).toFloat()
                )
                arrowPath.close()

                outlineStroke.strokeWidth = 2.5f * dp
                canvas.drawPath(arrowPath, outlineStroke)
                fillPaint.color = color
                canvas.drawPath(arrowPath, fillPaint)
            }
        }

        // 3) 도착 칸 바깥 모서리(광원 감지 0.56*cell 밖)에 "1" / "2" 순위 배지 표시
        val badgeR = 0.16f * cell
        val cornerSignY = if (sameTo && mv.rank == 2) 1f else -1f
        val bx = (tx + 0.58f * g.dx).coerceIn(badgeR + 4f, dw - badgeR - 4f)
        val by = ty + cornerSignY * 0.58f * g.dy
        fillPaint.color = 0xDD000000.toInt()
        canvas.drawCircle(bx, by, badgeR + 1.5f * dp, fillPaint)
        fillPaint.color = color
        canvas.drawCircle(bx, by, badgeR, fillPaint)
        badgeText.textSize = badgeR * 1.35f
        val textOffset = (badgeText.descent() + badgeText.ascent()) / 2f
        canvas.drawText(mv.rank.toString(), bx, by - textOffset, badgeText)
    }

    private fun computeBannerTop(g: Grid, boxH: Float, dh: Int): Float {
        val boardTopLimit = g.y0 - 0.52f * g.dy
        val boardBottomLimit = g.cy(9) + 0.52f * g.dy
        return when {
            boardTopLimit >= boxH + 6f * dp -> (boardTopLimit - boxH).coerceAtLeast(4f * dp)
            dh - boardBottomLimit >= boxH + 6f * dp -> boardBottomLimit + 4f * dp
            else -> 4f * dp
        }
    }

    private fun drawMultiLineBanner(canvas: Canvas, g: Grid, st: OverlayState, dw: Int, dh: Int) {
        val lineH = bannerText.textSize * 1.42f
        bannerLines.clear()
        for (mv in st.moves) {
            val c = if (mv.rank == 1) COLOR_RANK1 else COLOR_RANK2
            bannerLines.add(c to mv.label)
        }
        if (st.note.isNotEmpty()) {
            bannerLines.add(Color.LTGRAY to st.note)
        }

        val dotR = bannerText.textSize * 0.34f
        var maxW = 0f
        for ((_, text) in bannerLines) {
            val w = bannerText.measureText(text)
            if (w > maxW) maxW = w
        }

        val padX = 14f * dp
        val padY = 8f * dp
        val boxH = bannerLines.size * lineH + padY * 1.6f
        val boxW = maxW + padX * 2 + dotR * 3.5f
        val topY = computeBannerTop(g, boxH, dh)
        bannerRect.set(
            14f * dp,
            topY,
            (14f * dp + boxW).coerceAtMost(dw - 10f * dp),
            topY + boxH
        )
        canvas.drawRoundRect(bannerRect, 12f * dp, 12f * dp, bannerBg)

        for (i in bannerLines.indices) {
            val (dotColor, text) = bannerLines[i]
            val baseY = bannerRect.top + padY + (i + 0.82f) * lineH
            fillPaint.color = dotColor
            canvas.drawCircle(bannerRect.left + padX, baseY - bannerText.textSize * 0.34f, dotR, fillPaint)
            canvas.drawText(text, bannerRect.left + padX + dotR * 2.4f, baseY, bannerText)
        }
    }

    private fun drawSingleBanner(canvas: Canvas, g: Grid?, msg: String, dw: Int, dh: Int) {
        val boxH = bannerText.textSize * 1.95f
        val topY = if (g != null) computeBannerTop(g, boxH, dh) else 44f * dp
        val w = bannerText.measureText(msg)
        val right = (14f * dp + w + 32f * dp).coerceAtMost(dw - 10f * dp)
        bannerRect.set(14f * dp, topY, right, topY + boxH)
        canvas.drawRoundRect(bannerRect, 12f * dp, 12f * dp, bannerBg)
        val textY = topY + bannerText.textSize * 1.32f
        canvas.drawText(msg, 28f * dp, textY, bannerText)
    }
}
