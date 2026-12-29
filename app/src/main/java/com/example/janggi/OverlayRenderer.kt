package com.example.janggi

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.WindowManager
import com.example.janggi.core.Grid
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

    private val loc = IntArray(2)
    private val dp = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity

    // 1순위 = 선명한 빨간색, 2순위 = 선명한 주황색
    private val COLOR_RANK1 = Color.rgb(255, 32, 32)
    private val COLOR_RANK2 = Color.rgb(255, 148, 0)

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

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(loc)
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
        val rawGrid = grid
        val disp = context.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val dw = disp.width()
        val dh = disp.height()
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
            // 모든 교차점 중심(반지름 0.40*cell)을 클리핑 제외해 재캡처 시 기물·스킨 판별 자기 간섭을 차단
            keepClearPath.reset()
            val safeRad = 0.40f * cell
            for (r in 0..9) {
                for (c in 0..8) {
                    keepClearPath.addCircle(g.cx(c), g.cy(r), safeRad, Path.Direction.CW)
                }
            }

            canvas.save()
            canvas.clipOutPath(keepClearPath)

            val m1 = st.moves.firstOrNull { it.rank == 1 }
            val m2 = st.moves.firstOrNull { it.rank == 2 }
            val sameFrom = (m1 != null && m2 != null && m1.from == m2.from)
            val sameTo = (m1 != null && m2 != null && m1.to == m2.to)

            // 2순위(주황색)를 먼저 그리고 1순위(빨간색)를 위에 그려 가독성 확보
            if (m2 != null) {
                drawRecommendation(canvas, g, m2, COLOR_RANK2, sameFrom, sameTo)
            }
            if (m1 != null) {
                drawRecommendation(canvas, g, m1, COLOR_RANK1, sameFrom, sameTo)
            }
            canvas.restore()

            drawMultiLineBanner(canvas, g, st)
            return
        }

        if (status.isNotEmpty()) {
            drawSingleBanner(canvas, g, status)
        }
    }

    private fun drawRecommendation(
        canvas: Canvas,
        g: Grid,
        mv: MoveVisual,
        color: Int,
        sameFrom: Boolean,
        sameTo: Boolean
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
                // 같은 경로에 겹치지 않도록 2순위는 아주 살짝 평행 오프셋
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

        // 3) 도착 칸 모서리(교차점 사이 빈 공간)에 "1" / "2" 순위 배지 표시
        val badgeR = 0.16f * cell
        val cornerSignY = if (sameTo && mv.rank == 2) 1f else -1f
        val bx = (tx + 0.46f * g.dx).coerceIn(badgeR + 4f, width - badgeR - 4f)
        val by = ty + cornerSignY * 0.46f * g.dy
        fillPaint.color = 0xDD000000.toInt()
        canvas.drawCircle(bx, by, badgeR + 1.5f * dp, fillPaint)
        fillPaint.color = color
        canvas.drawCircle(bx, by, badgeR, fillPaint)
        badgeText.textSize = badgeR * 1.35f
        val textOffset = (badgeText.descent() + badgeText.ascent()) / 2f
        canvas.drawText(mv.rank.toString(), bx, by - textOffset, badgeText)
    }

    private fun drawMultiLineBanner(canvas: Canvas, g: Grid, st: OverlayState) {
        val lineH = bannerText.textSize * 1.42f
        val lines = ArrayList<Pair<Int, String>>(3)
        for (mv in st.moves) {
            val c = if (mv.rank == 1) COLOR_RANK1 else COLOR_RANK2
            lines.add(c to mv.label)
        }
        if (st.note.isNotEmpty()) {
            lines.add(Color.LTGRAY to st.note)
        }

        val dotR = bannerText.textSize * 0.34f
        var maxW = 0f
        for ((_, text) in lines) {
            val w = bannerText.measureText(text)
            if (w > maxW) maxW = w
        }

        val padX = 14f * dp
        val padY = 8f * dp
        val boxH = lines.size * lineH + padY * 1.6f
        val boxW = maxW + padX * 2 + dotR * 3.5f
        // 보드 최상단 기물(0행)과 절대 겹치지 않도록 0행 위쪽 여백 영역에 배치
        val bottomY = (g.y0 - 0.62f * g.dy).coerceAtLeast(boxH + 12f * dp)
        val topY = (bottomY - boxH).coerceAtLeast(8f * dp)
        val rect = RectF(14f * dp, topY, (14f * dp + boxW).coerceAtMost(width - 10f * dp), topY + boxH)
        canvas.drawRoundRect(rect, 12f * dp, 12f * dp, bannerBg)

        for ((i, pair) in lines.withIndex()) {
            val (dotColor, text) = pair
            val baseY = rect.top + padY + (i + 0.82f) * lineH
            fillPaint.color = dotColor
            canvas.drawCircle(rect.left + padX, baseY - bannerText.textSize * 0.34f, dotR, fillPaint)
            canvas.drawText(text, rect.left + padX + dotR * 2.4f, baseY, bannerText)
        }
    }

    private fun drawSingleBanner(canvas: Canvas, g: Grid?, msg: String) {
        val y = (g?.let { it.y0 - it.dy * 0.9f } ?: (72f * dp)).coerceAtLeast(44f * dp)
        val w = bannerText.measureText(msg)
        val rect = RectF(14f * dp, y - bannerText.textSize * 1.35f, w + 46f * dp, y + bannerText.textSize * 0.6f)
        canvas.drawRoundRect(rect, 12f * dp, 12f * dp, bannerBg)
        canvas.drawText(msg, 28f * dp, y, bannerText)
    }
}
