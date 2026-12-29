package com.example.janggi.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

interface Frame {
    val width: Int
    val height: Int
    /** ARGB */
    fun pixel(x: Int, y: Int): Int
}

class ArrayFrame(override val width: Int, override val height: Int, private val px: IntArray) : Frame {
    override fun pixel(x: Int, y: Int) = px[y * width + x]
}

private fun red(p: Int) = (p shr 16) and 255
private fun grn(p: Int) = (p shr 8) and 255
private fun blu(p: Int) = p and 255

object Px {
    fun lum(p: Int): Float = 0.299f * red(p) + 0.587f * grn(p) + 0.114f * blu(p)

    fun isGray(p: Int): Boolean {
        val r = red(p); val g = grn(p); val b = blu(p)
        val mx = max(r, max(g, b)); val mn = min(r, min(g, b))
        return mx - mn < 40 && mn > 135
    }

    /** 나무 장기판 바탕색 (황금 팔각 기물 B<65, r-b>145 는 제외해 오인식 방지) */
    fun isTan(p: Int): Boolean {
        val r = red(p); val g = grn(p); val b = blu(p)
        val rb = r - b
        return r > 155 && g > 115 && b in 65..155 && rb in 56..144 && g - b > 25 && g * 100 > r * 55
    }

    /** 황금 팔각 기물 몸체(높은 R·G, 아주 낮은 B) */
    fun isGoldBody(p: Int): Boolean {
        val r = red(p); val g = grn(p); val b = blu(p)
        return r > 165 && g > 125 && b < 75 && (r - b) > 120 && (g - b) > 85
    }

    /** 녹색 기물(에메랄드 보석 초 / 황금 기물의 진녹색 글자) */
    fun isGreen(p: Int): Boolean {
        val r = red(p); val g = grn(p); val b = blu(p)
        return g > r + 15 && g > b + 15 && g > 45
    }

    /** 파랑 기물(클래식 초 글자 / 파랑 보석 초) */
    fun isBlue(p: Int): Boolean {
        val r = red(p); val g = grn(p); val b = blu(p)
        return b > r + 20 && b > g + 15
    }

    /** 빨강 기물(클래식 한 글자 / 루비 보석 한 / 황금 한 글자) */
    fun isRed(p: Int): Boolean {
        val r = red(p); val g = grn(p); val b = blu(p)
        return r > g + 40 && r > b + 40
    }

    /** 클래식·보석(녹색/빨강/파랑)·황금 팔각 등 모든 기물 스킨 몸체 픽셀 */
    fun isPieceBody(p: Int): Boolean =
        isGray(p) || isGoldBody(p) || isGreen(p) || isRed(p) || isBlue(p)

    fun isRedInk(p: Int): Boolean {
        val r = red(p); val g = grn(p); val b = blu(p)
        return r > b + 50 && g * 100 < r * 55
    }

    /** 황금 팔각 기물의 짙은 호박색 테두리(g/r > 0.68)가 빨강(한) 글자로 오인되지 않도록 분리한 투표용 판정 */
    fun isRedInkVote(p: Int): Boolean {
        val r = red(p); val g = grn(p); val b = blu(p)
        return r > g + 45 && r > b + 50 && g * 100 < r * 60
    }

    /** 마지막 착수 기물 주변의 따뜻한 연노랑 광원(할로) 픽셀 판정 */
    fun isGlow(p: Int): Boolean {
        val r = red(p); val g = grn(p); val b = blu(p)
        return r >= 228 && g >= 208 && b >= 132 && (r - b) >= 25 && r >= g && g >= b
    }

    fun isBlueInk(p: Int): Boolean {
        val r = red(p); val g = grn(p); val b = blu(p)
        return b > r + 25 && b > g + 15
    }

    fun isDark(p: Int): Boolean = max(red(p), max(grn(p), blu(p))) < 110

    /** 클래식 기물(회색 얼굴) 대비 어두운 정도 0..1 */
    fun inkness(p: Int): Float {
        if (isTan(p)) return 0f
        val m = min(red(p), min(grn(p), blu(p)))
        return ((215 - m) / 110f).coerceIn(0f, 1f)
    }

    /** 보석 기물(진한 녹/빨강 몸체) 위의 흰 글자 강도 0..1 */
    fun whiteness(p: Int): Float {
        val r = red(p); val g = grn(p); val b = blu(p)
        val mn = min(r, min(g, b))
        val mx = max(r, max(g, b))
        val sat = mx - mn
        var v = ((mn - 120f) / 85f).coerceIn(0f, 1f)
        if (sat > 45) {
            v *= (1f - (sat - 45f) / 65f).coerceIn(0f, 1f)
        }
        return v
    }

    /** 황금 기물(밝은 노랑 몸체) 위의 어두운 글자 강도 0..1 */
    fun goldInkness(p: Int): Float {
        if (isTan(p)) return 0f
        return ((170f - lum(p)) / 100f).coerceIn(0f, 1f)
    }

    fun softRed(p: Int) = red(p) > grn(p) + 45 && red(p) > blu(p) + 45
    fun softBlue(p: Int) = blu(p) > red(p) + 20 && blu(p) > grn(p) + 15
    fun isInk(p: Int) = isRedInk(p) || isBlueInk(p) || isDark(p)
}

class Grid(val x0: Float, val y0: Float, val dx: Float, val dy: Float) {
    fun cx(c: Int) = x0 + c * dx
    fun cy(r: Int) = y0 + r * dy
}

const val FEAT_N = 12
const val SKIN_CLASSIC = 0
const val SKIN_GEM = 1
const val SKIN_GOLD = 2

fun templateKey(side: Int, type: Int) = (if (side == CHO) 0 else 1) * 8 + type

/** 자동 감지된 보드 격자 + 인식에 쓴 반지름 비율 */
class GridInfo(val w: Int, val h: Int, val grid: Grid, val rf: Float) {
    fun serialize() = "${w},${h},${grid.x0},${grid.y0},${grid.dx},${grid.dy},$rf"

    companion object {
        fun parse(s: String): GridInfo? {
            return try {
                val t = s.trim().split(",")
                if (t.size < 7) return null
                val w = t[0].toInt(); val h = t[1].toInt()
                val x0 = t[2].toFloat(); val y0 = t[3].toFloat()
                val dx = t[4].toFloat(); val dy = t[5].toFloat()
                val rf = t[6].toFloat()
                if (w <= 0 || h <= 0 ||
                    !x0.isFinite() || !y0.isFinite() || !dx.isFinite() || !dy.isFinite() || !rf.isFinite() ||
                    dx < 8f || dy < 8f || rf !in 0.15f..0.45f
                ) return null
                GridInfo(w, h, Grid(x0, y0, dx, dy), rf)
            } catch (e: Exception) { null }
        }
    }
}

class Recognition(val board: IntArray?, val bottom: Int, val totalDist: Float, val err: String)

object Layouts {
    /** setup: 열 1,2,6,7 의 상(E)/마(H) 배치 4글자. 예: "EHEH" */
    fun initial(topSetup: String, bottomSetup: String, bottom: Int): IntArray {
        val b = IntArray(90)
        val top = -bottom
        fun side(isTop: Boolean, setup: String, s: Int) {
            val back = if (isTop) 0 else 9
            val king = if (isTop) 1 else 8
            val can = if (isTop) 2 else 7
            val paw = if (isTop) 3 else 6
            fun put(r: Int, c: Int, t: Int) { b[r * 9 + c] = t * s }
            fun eh(ch: Char) = if (ch == 'E') PE else PH
            put(back, 0, PR); put(back, 8, PR)
            put(back, 1, eh(setup[0])); put(back, 2, eh(setup[1]))
            put(back, 6, eh(setup[2])); put(back, 7, eh(setup[3]))
            put(back, 3, PA); put(back, 5, PA)
            put(king, 4, PK)
            put(can, 1, PC); put(can, 7, PC)
            for (c in 0..8 step 2) put(paw, c, PP)
        }
        side(true, topSetup, top)
        side(false, bottomSetup, bottom)
        return b
    }
}

private class Comp(val cx: Float, val cy: Float, val w: Int, val h: Int)

object Vision {
    const val RF = 0.28f
    private fun radius(g: Grid, rf: Float) = rf * min(g.dx, g.dy)

    /**
     * 기물 외곽 링(0.25..0.35*cell)으로 스킨(클래식/보석/황금)을 판별하고,
     * 스킨에 맞는 색상 기준으로 진영(초/한)을 판별한다.
     * (오버레이 클리핑 반지름 0.40*cell 안쪽에 위치해 자기 간섭 0%)
     */
    fun classifySkinAndSide(f: Frame, g: Grid, r: Int, c: Int): Pair<Int, Int> {
        val cell = min(g.dx, g.dy)
        if (cell < 8f) return Pair(SKIN_CLASSIC, 0)
        val cx = g.cx(c); val cy = g.cy(r)
        val rOut = 0.35f * cell
        val rOut2 = rOut * rOut
        val rRingIn2 = (0.25f * cell).let { it * it }
        val rInk2 = (0.28f * cell).let { it * it }
        val step = max(1f, rOut / 10f)
        val nSteps = ((2f * rOut) / step).toInt().coerceIn(0, 64)

        var ringTot = 0; var ringGray = 0; var ringGold = 0
        var ringGreen = 0; var ringRed = 0; var ringBlue = 0
        var inkBlue = 0; var inkGreen = 0; var inkRed = 0

        for (yiStep in 0..nSteps) {
            val y = -rOut + yiStep * step
            if (y > rOut + 0.001f) break
            for (xiStep in 0..nSteps) {
                val x = -rOut + xiStep * step
                if (x > rOut + 0.001f) break
                val d2 = x * x + y * y
                if (d2 <= rOut2) {
                    val xi = (cx + x).roundToInt(); val yi = (cy + y).roundToInt()
                    if (xi in 0 until f.width && yi in 0 until f.height) {
                        val p = f.pixel(xi, yi)
                        if (!Px.isTan(p)) {
                            val lum = Px.lum(p)
                            if (d2 >= rRingIn2) {
                                ringTot++
                                when {
                                    Px.isGoldBody(p) -> ringGold++
                                    Px.isGray(p) -> ringGray++
                                    Px.isGreen(p) -> ringGreen++
                                    Px.isRed(p) -> ringRed++
                                    Px.isBlue(p) -> ringBlue++
                                }
                            }
                            if (d2 <= rInk2) {
                                when {
                                    Px.isBlue(p) && lum < 155f -> inkBlue++
                                    Px.isGreen(p) && lum < 120f -> inkGreen++
                                    Px.isRedInkVote(p) && lum < 155f -> inkRed++
                                }
                            }
                        }
                    }
                }
            }
        }
        if (ringTot < 5) return Pair(SKIN_CLASSIC, 0)

        // 1) 황금 팔각 기물
        if (ringGold >= 0.25f * ringTot && ringGold > ringGray) {
            val choV = inkGreen + inkBlue
            val hanV = inkRed
            val side = if (choV + hanV < 3) 0 else if (choV > hanV) CHO else HAN
            return Pair(SKIN_GOLD, side)
        }
        // 2) 보석/유리형 기물(에메랄드 녹색/파랑 초, 루비 빨강 한 + 흰 글자)
        val ringGem = max(ringGreen, max(ringRed, ringBlue))
        if (ringGem >= 0.42f * ringTot && ringGem > ringGray * 1.4f) {
            val choV = ringGreen + ringBlue
            val hanV = ringRed
            val side = if (choV > hanV) CHO else if (hanV > choV) HAN else 0
            return Pair(SKIN_GEM, side)
        }
        // 3) 클래식 회색 팔각 기물
        val choV = inkBlue + inkGreen
        val hanV = inkRed
        val side = if (choV + hanV < 3) 0 else if (choV > hanV) CHO else HAN
        return Pair(SKIN_CLASSIC, side)
    }

    /** 셀 중심 주변 원형 영역에서 스킨에 맞는 글자 특징벡터(12x12) 추출 */
    private fun disc(f: Frame, cx: Float, cy: Float, rad: Float, skin: Int, feat: FloatArray) {
        val n = FEAT_N
        val step = 2 * rad / n
        val rad2 = rad * rad
        for (j in 0 until n) for (i in 0 until n) {
            var cnt = 0f
            for (sj in 0..2) for (si in 0..2) {
                val x = cx - rad + (i + (si + 0.5f) / 3f) * step
                val y = cy - rad + (j + (sj + 0.5f) / 3f) * step
                val dx = x - cx; val dy = y - cy
                if (dx * dx + dy * dy > rad2) continue
                val xi = x.roundToInt(); val yi = y.roundToInt()
                if (xi < 0 || yi < 0 || xi >= f.width || yi >= f.height) continue
                val p = f.pixel(xi, yi)
                cnt += when (skin) {
                    SKIN_GEM -> Px.whiteness(p)
                    SKIN_GOLD -> Px.goldInkness(p)
                    else -> Px.inkness(p)
                }
            }
            feat[j * n + i] = cnt / 9f
        }
    }

    fun isPresent(f: Frame, g: Grid, r: Int, c: Int): Boolean {
        val cell = min(g.dx, g.dy)
        if (cell < 8f) return false
        val rad = 0.2f * cell
        val rad2 = rad * rad
        var tan = 0; var tot = 0
        val cx = g.cx(c); val cy = g.cy(r)
        val step = max(1f, rad / 6f)
        val nSteps = ((2f * rad) / step).toInt().coerceIn(0, 64)
        for (yiStep in 0..nSteps) {
            val y = -rad + yiStep * step
            if (y > rad + 0.001f) break
            for (xiStep in 0..nSteps) {
                val x = -rad + xiStep * step
                if (x > rad + 0.001f) break
                if (x * x + y * y <= rad2) {
                    val xi = (cx + x).roundToInt(); val yi = (cy + y).roundToInt()
                    if (xi in 0 until f.width && yi in 0 until f.height) {
                        tot++
                        if (Px.isTan(f.pixel(xi, yi))) tan++
                    }
                }
            }
        }
        return tot > 0 && tan < 0.4f * tot
    }

    /** 특징벡터와 진영(초/한) 반환 (하위 호환용) */
    fun feature(f: Frame, g: Grid, r: Int, c: Int, rf: Float = RF): Pair<FloatArray, Int> {
        val (skin, side) = classifySkinAndSide(f, g, r, c)
        val feat = FloatArray(FEAT_N * FEAT_N)
        disc(f, g.cx(c), g.cy(r), radius(g, rf), skin, feat)
        return Pair(feat, side)
    }

    /** 정규화된 두 벡터 간 코사인 거리 (0 = 완전 일치, 2 = 정반대) */
    private fun cosDistNorm(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        for (i in a.indices) dot += a[i] * b[i]
        return 1f - dot
    }

    /** 정규화 코사인 거리 허용 임계값 (포->마/차 오인식 차단) */
    const val COS_THR = 0.30f

    private fun inSidePalace(r: Int, c: Int, side: Int, bottom: Int): Boolean {
        if (c !in 3..5) return false
        return if (side == bottom) r in 7..9 else r in 0..2
    }

    private fun recognizeWith(f: Frame, g: Grid, rf: Float): Recognition {
        val classic = Builtin.classicNorm
        val gem = Builtin.gemNorm
        val gold = Builtin.goldNorm
        val board = IntArray(90)
        val featBuf = FloatArray(FEAT_N * FEAT_N)
        var total = 0f
        var pieceCount = 0
        for (r in 0..9) for (c in 0..8) {
            if (!isPresent(f, g, r, c)) continue
            val (skin, side) = classifySkinAndSide(f, g, r, c)
            if (side == 0) return Recognition(null, 0, 0f, "기물 색 판별 실패 ($r,$c)")
            disc(f, g.cx(c), g.cy(r), radius(g, rf), skin, featBuf)
            val normFeat = Builtin.normalize(featBuf)
            var bestT = 0; var bestD = Float.MAX_VALUE; var secondD = Float.MAX_VALUE
            for (t in 1..7) {
                val key = templateKey(side, t)
                val tm = when (skin) {
                    SKIN_GEM -> gem[key]
                    SKIN_GOLD -> gold[key] ?: classic[key]
                    else -> classic[key]
                } ?: continue
                val d = cosDistNorm(normFeat, tm)
                if (d < bestD) { secondD = bestD; bestD = d; bestT = t }
                else if (d < secondD) { secondD = d }
            }
            val accepted = bestT != 0 && (bestD <= COS_THR || (bestD <= 0.36f && secondD - bestD >= 0.12f))
            if (!accepted) return Recognition(null, 0, 0f, "기물 인식 실패 ($r,$c)")
            board[r * 9 + c] = bestT * side
            total += bestD
            pieceCount++
        }
        var kcRow = -1; var kcCol = -1; var khRow = -1; var khCol = -1
        var nc = 0; var nh = 0
        for (i in 0 until 90) {
            when (board[i]) {
                PK -> { kcRow = i / 9; kcCol = i % 9; nc++ }
                -PK -> { khRow = i / 9; khCol = i % 9; nh++ }
            }
        }
        if (nc != 1 || nh != 1) return Recognition(null, 0, 0f, "궁 인식 이상 (애니메이션 중?)")
        // 아래쪽 진영 = 7~9행 궁성 안에 궁이 있는 쪽
        val bottom = if (kcRow in 7..9 && khRow in 0..2) CHO
        else if (khRow in 7..9 && kcRow in 0..2) HAN
        else return Recognition(null, 0, 0f, "궁 위치 이상")

        // 궁·사 궁성 범위 및 진영별 기물 수 상한 검증 (오인식 국면 원천 차단)
        if (!inSidePalace(kcRow, kcCol, CHO, bottom) || !inSidePalace(khRow, khCol, HAN, bottom)) {
            return Recognition(null, 0, 0f, "기물 수/궁성 위치 이상")
        }
        val choCnt = IntArray(8)
        val hanCnt = IntArray(8)
        for (i in 0 until 90) {
            val p = board[i]
            if (p == 0) continue
            val t = abs(p)
            val s = sideOf(p)
            if (t == PA && !inSidePalace(i / 9, i % 9, s, bottom)) {
                return Recognition(null, 0, 0f, "기물 수/궁성 위치 이상")
            }
            if (s == CHO) choCnt[t]++ else hanCnt[t]++
        }
        val limits = intArrayOf(0, 1, 2, 2, 2, 2, 2, 5)
        for (t in 1..7) {
            if (choCnt[t] > limits[t] || hanCnt[t] > limits[t]) {
                return Recognition(null, 0, 0f, "기물 수/궁성 위치 이상")
            }
        }
        if (pieceCount < 2) return Recognition(null, 0, 0f, "기물 수/궁성 위치 이상")
        return Recognition(board, bottom, total, "")
    }

    /** 기물 외곽 링(0.30..0.56*cell)의 연노랑 광원(할로) 비율을 반환 */
    fun pieceGlowScore(f: Frame, g: Grid, r: Int, c: Int): Float {
        val cell = min(g.dx, g.dy)
        if (cell < 8f) return 0f
        val cx = g.cx(c); val cy = g.cy(r)
        val rIn = 0.30f * cell
        val rIn2 = rIn * rIn
        val rOut = 0.56f * cell
        val rOut2 = rOut * rOut
        val step = max(1f, rOut / 12f)
        val nSteps = ((2f * rOut) / step).toInt().coerceIn(0, 64)
        var tot = 0; var glow = 0
        for (yiStep in 0..nSteps) {
            val y = -rOut + yiStep * step
            if (y > rOut + 0.001f) break
            for (xiStep in 0..nSteps) {
                val x = -rOut + xiStep * step
                if (x > rOut + 0.001f) break
                val d2 = x * x + y * y
                if (d2 in rIn2..rOut2) {
                    val xi = (cx + x).roundToInt(); val yi = (cy + y).roundToInt()
                    if (xi in 0 until f.width && yi in 0 until f.height) {
                        tot++
                        if (Px.isGlow(f.pixel(xi, yi))) glow++
                    }
                }
            }
        }
        return if (tot == 0) 0f else glow.toFloat() / tot
    }

    /** 광원(할로)이 가장 강한 마지막 착수 기물의 진영(CHO/HAN) 반환. 뚜렷한 광원이 없으면 0 */
    fun detectLastMoverByGlow(f: Frame, g: Grid, board: IntArray): Int {
        var maxCho = 0f
        var maxHan = 0f
        for (i in 0 until 90) {
            val p = board[i]
            if (p == 0) continue
            val sc = pieceGlowScore(f, g, i / 9, i % 9)
            if (p > 0) {
                if (sc > maxCho) maxCho = sc
            } else {
                if (sc > maxHan) maxHan = sc
            }
        }
        return when {
            maxCho >= 0.10f && maxCho >= maxHan * 1.8f -> CHO
            maxHan >= 0.10f && maxHan >= maxCho * 1.8f -> HAN
            else -> 0
        }
    }

    /** 초기 32개 배치(양쪽 궁 (1,4)/(8,4) + 졸/병 10개 제자리) 여부 */
    fun isInitial32(sq: IntArray): Boolean {
        var tot = 0
        for (v in sq) if (v != 0) tot++
        if (tot != 32) return false
        if (abs(sq[1 * 9 + 4]) != PK || abs(sq[8 * 9 + 4]) != PK) return false
        for (col in 0..8 step 2) {
            if (abs(sq[3 * 9 + col]) != PP || abs(sq[6 * 9 + col]) != PP) return false
        }
        return true
    }

    /** 광원이 없는 AI 앱용: 직전 확정 국면과 현재 국면 차이로 다음 착수 차례(CHO/HAN) 추정 */
    fun deduceTurnFromPrevBoard(prev: IntArray, now: IntArray, prevTurn: Int): Int {
        if (prev.size != 90 || now.size != 90 || prev.contentEquals(now)) return 0
        val vacated = ArrayList<Int>(4)
        val changedDest = ArrayList<Int>(4)
        for (i in 0 until 90) {
            if (prev[i] == now[i]) continue
            if (prev[i] != 0 && now[i] == 0) vacated.add(i)
            else if (now[i] != 0) changedDest.add(i)
        }
        // 1) 일반 1수 이동(비포획/포획)
        if (vacated.size == 1 && changedDest.size == 1) {
            val f = vacated[0]
            val t = changedDest[0]
            if (prev[f] == now[t]) {
                return -sideOf(now[t])
            }
        }
        // 2) 같은 칸 재포획(2수 연속 발생): 남아 있는 기물이 나중에 움직인 쪽
        if (vacated.size == 2 && changedDest.size == 1) {
            val f0 = vacated[0]
            val f1 = vacated[1]
            val t = changedDest[0]
            if (sideOf(prev[f0]) != sideOf(prev[f1]) && (now[t] == prev[f0] || now[t] == prev[f1])) {
                return -sideOf(now[t])
            }
        }
        // 3) 서로 다른 칸 2수 이동(초 1수 + 한 1수) -> 차례 유지
        if (vacated.size == 2 && changedDest.size == 2) {
            val f0 = vacated[0]
            val f1 = vacated[1]
            val t0 = changedDest[0]
            val t1 = changedDest[1]
            if (prev[t0] == 0 && prev[t1] == 0 && sideOf(prev[f0]) != sideOf(prev[f1])) {
                val matchA = prev[f0] == now[t0] && prev[f1] == now[t1]
                val matchB = prev[f0] == now[t1] && prev[f1] == now[t0]
                if ((matchA || matchB) && prevTurn != 0) return prevTurn
            }
        }
        return 0
    }

    /**
     * 현재 착수할 차례(CHO/HAN) 판별:
     * 1) 상대 궁 장군이면 상대 차례, 내 궁 장군이면 내 차례
     * 2) 마지막 착수 기물 광원(할로)이 있으면 그 반대편 차례
     * 3) 초기 32기물 배치(광원 없음)면 선공 초(CHO) 차례
     * 4) 광원이 없는 AI 앱에서는 직전 확정 국면 대비 이동 차이로 차례 역추적
     * 5) 그 외에는 내(bottom) 차례로 간주
     */
    fun determineTurn(
        f: Frame,
        g: Grid,
        board: IntArray,
        bottom: Int,
        prevBoard: IntArray? = null,
        prevTurn: Int = 0
    ): Int {
        val pos = Position(board, bottom)
        if (MoveGen.isInCheck(pos, -bottom)) return -bottom
        if (MoveGen.isInCheck(pos, bottom)) return bottom
        val lastMover = detectLastMoverByGlow(f, g, board)
        if (lastMover != 0) return -lastMover
        if (isInitial32(board)) return CHO
        if (prevBoard != null) {
            if (prevBoard.contentEquals(board) && prevTurn != 0) return prevTurn
            val deduced = deduceTurnFromPrevBoard(prevBoard, board, prevTurn)
            if (deduced != 0) return deduced
        }
        return bottom
    }

    /**
     * 저장된 격자 위치가 지금 화면에서도 실제 장기판(나무색 바탕)인지 빠르게 확인.
     * 기물·선이 없는 칸 안쪽 지점(0.5, 0.25 / 0.25, 0.5)이 대부분 나무색이어야 장기판으로 판단.
     */
    fun boardPresent(f: Frame, g: Grid): Boolean {
        if (g.dx < 8f || g.dy < 8f) return false
        var tot = 0; var tan = 0
        for (r in 0..8) for (c in 0..7) {
            for (k in 0..1) {
                val x = (g.cx(c) + (if (k == 0) 0.5f else 0.25f) * g.dx).toInt()
                val y = (g.cy(r) + (if (k == 0) 0.25f else 0.5f) * g.dy).toInt()
                if (x < 0 || y < 0 || x >= f.width || y >= f.height) return false
                tot++
                if (Px.isTan(f.pixel(x, y))) tan++
            }
        }
        return tot > 0 && tan >= 0.6 * tot
    }

    /** 안전한 반지름 비율(0.24..0.30)만 사용해 가장 잘 맞는 결과를 선택 */
    fun recognize(f: Frame, info: GridInfo): Pair<Recognition, Float> {
        val safeRadii = floatArrayOf(0.28f, 0.26f, 0.30f, 0.24f)
        val cands = ArrayList<Float>(4)
        val hintInSafe = info.rf in 0.24f..0.30f
        if (hintInSafe) cands.add(info.rf)
        for (x in safeRadii) if (x != info.rf || !hintInSafe) cands.add(x)

        var best: Recognition? = null
        var bestRf = cands[0]
        var lastErr: Recognition? = null

        for ((i, rf) in cands.withIndex()) {
            val r = recognizeWith(f, info.grid, rf)
            val b = r.board
            if (b == null) {
                if (lastErr == null || i == 0) lastErr = r
                continue
            }
            var pieceCount = 0
            for (v in b) if (v != 0) pieceCount++
            val avgDist = r.totalDist / maxOf(1, pieceCount)
            if (best == null || r.totalDist < best.totalDist) {
                best = r
                bestRf = rf
            }
            // 첫 후보가 0.28f(또는 평균 거리 매우 양호 <= 0.12f)이면 즉시 반환
            if (i == 0 && avgDist <= 0.12f) return Pair(r, rf)
            // 0.28f 가 아닌 hint 였다면 최소한 0.28f 까지는 비교해 최적 반지름 선택
            if (rf == 0.28f && avgDist <= 0.12f) return Pair(best, bestRf)
        }
        return Pair(best ?: lastErr!!, bestRf)
    }

    // ---------- 캘리브레이션 ----------

    /** 가장 긴 true 구간. 기물에 가려진 짧은 틈(길이의 1/12 이하)은 메운다 */
    private fun longestRun(flags: BooleanArray): IntArray? {
        val gapMax = flags.size / 12
        val f = flags.copyOf()
        var i = 0
        while (i < f.size) {
            if (!f[i]) {
                var j = i
                while (j < f.size && !f[j]) j++
                if (i > 0 && j < f.size && j - i <= gapMax) for (k in i until j) f[k] = true
                i = j
            } else i++
        }
        var bs = -1; var bl = 0; var s = -1
        for (k in 0..f.size) {
            val on = k < f.size && f[k]
            if (on && s < 0) s = k
            if (!on && s >= 0) { if (k - s > bl) { bl = k - s; bs = s }; s = -1 }
        }
        return if (bs < 0) null else intArrayOf(bs, bs + bl - 1)
    }

    private fun findComponents(f: Frame, rx0: Int, ry0: Int, rx1: Int, ry1: Int): List<Comp> {
        val st = max(1, (rx1 - rx0) / 180)
        val mw = (rx1 - rx0) / st
        val mh = (ry1 - ry0) / st
        if (mw <= 0 || mh <= 0) return emptyList()
        val mask = BooleanArray(mw * mh)
        for (y in 0 until mh) for (x in 0 until mw) mask[y * mw + x] = Px.isPieceBody(f.pixel(rx0 + x * st, ry0 + y * st))
        val seen = BooleanArray(mw * mh)
        val out = ArrayList<Comp>()
        val stack = IntArray(mw * mh)
        for (s in 0 until mw * mh) {
            if (!mask[s] || seen[s]) continue
            var sp = 0
            stack[sp++] = s; seen[s] = true
            var minx = mw; var maxx = 0; var miny = mh; var maxy = 0
            while (sp > 0) {
                val cur = stack[--sp]
                val x = cur % mw; val y = cur / mw
                if (x < minx) minx = x; if (x > maxx) maxx = x
                if (y < miny) miny = y; if (y > maxy) maxy = y
                if (x > 0 && mask[cur - 1] && !seen[cur - 1]) { seen[cur - 1] = true; stack[sp++] = cur - 1 }
                if (x < mw - 1 && mask[cur + 1] && !seen[cur + 1]) { seen[cur + 1] = true; stack[sp++] = cur + 1 }
                if (y > 0 && mask[cur - mw] && !seen[cur - mw]) { seen[cur - mw] = true; stack[sp++] = cur - mw }
                if (y < mh - 1 && mask[cur + mw] && !seen[cur + mw]) { seen[cur + mw] = true; stack[sp++] = cur + mw }
            }
            out.add(Comp(rx0 + (minx + maxx + 1) / 2f * st, ry0 + (miny + maxy + 1) / 2f * st,
                (maxx - minx + 1) * st, (maxy - miny + 1) * st))
        }
        return out
    }

    private fun boardRect(f: Frame): IntArray? {
        if (f.width < 100 || f.height < 100) return null
        val sx = max(1, f.width / 200); val sy = max(1, f.height / 400)
        val rows = BooleanArray(f.height / sy)
        for (j in rows.indices) {
            var t = 0; var n = 0
            var x = 0
            while (x < f.width) { n++; if (Px.isTan(f.pixel(x, j * sy))) t++; x += sx }
            rows[j] = t > 0.10 * n
        }
        val rr = longestRun(rows) ?: return null
        val ry0 = rr[0] * sy; val ry1 = rr[1] * sy
        val cols = BooleanArray(f.width / sx)
        for (i in cols.indices) {
            var t = 0; var n = 0
            var y = ry0
            while (y <= ry1) { n++; if (Px.isTan(f.pixel(i * sx, y))) t++; y += sy }
            cols[i] = t > 0.10 * n
        }
        val cr = longestRun(cols) ?: return null
        return intArrayOf(cr[0] * sx, ry0, cr[1] * sx, ry1)
    }

    private fun max3(p: IntArray, i: Int): Int {
        var m = 0
        for (k in i - 1..i + 1) if (k >= 0 && k < p.size && p[k] > m) m = p[k]
        return m
    }

    /** 어두운 선 프로파일에 n개의 등간격 선을 2단계(거친 탐색→정밀 탐색)로 맞춘다. 반환 [시작, 간격] */
    private fun fitLines(profile: IntArray, lo: Int, hi: Int, n: Int): FloatArray? {
        val len = (hi - lo).toFloat()
        if (!len.isFinite() || len < 50f) return null
        val dMax = len / (n - 1)
        val dMin = len / (n - 1 + 2.4f)
        val coarse = max(0.25f, len / 1000f)
        var best = -1; var bs = 0f; var bd = 0f

        val dSteps = ((dMax - dMin) / coarse).toInt().coerceIn(0, 1024)
        for (di in 0..dSteps) {
            val d = dMin + di * coarse
            if (d > dMax + 0.001f) break
            val xEnd = hi - (n - 1) * d
            val sSteps = ((xEnd - lo) / coarse).toInt().coerceIn(0, 1024)
            for (si in 0..sSteps) {
                val x0 = lo + si * coarse
                if (x0 > xEnd + 0.001f) break
                var sc = 0
                for (k in 0 until n) sc += max3(profile, (x0 + k * d).roundToInt())
                if (sc > best) { best = sc; bs = x0; bd = d }
            }
        }
        if (best <= 0) return null

        // 거친 단계가 0.25보다 크면 최적 주변을 0.25px 단위로 정밀 보정
        if (coarse > 0.25f) {
            val dLo = max(dMin, bd - coarse * 2f)
            val dHi = min(dMax, bd + coarse * 2f)
            val sLo = max(lo.toFloat(), bs - coarse * 2f)
            val sHiBase = bs + coarse * 2f
            val dfSteps = ((dHi - dLo) / 0.25f).toInt().coerceIn(0, 256)
            for (di in 0..dfSteps) {
                val df = dLo + di * 0.25f
                if (df > dHi + 0.001f) break
                val xEnd = min(sHiBase, hi - (n - 1) * df)
                val sfSteps = ((xEnd - sLo) / 0.25f).toInt().coerceIn(0, 256)
                for (si in 0..sfSteps) {
                    val x0 = sLo + si * 0.25f
                    if (x0 > xEnd + 0.001f) break
                    var sc = 0
                    for (k in 0 until n) sc += max3(profile, (x0 + k * df).roundToInt())
                    if (sc > best) { best = sc; bs = x0; bd = df }
                }
            }
        }
        return floatArrayOf(bs, bd)
    }

    /** 화면에서 보드 격자를 자동 검출 (게임 진행 중·모든 기물 스킨에서 동작) */
    fun detectGrid(f: Frame): Pair<Grid?, String> {
        val rect = boardRect(f) ?: return Pair(null, "장기 보드를 찾지 못했습니다")
        val (rx0, ry0, rx1, ry1) = rect
        if (rx1 - rx0 < f.width / 2 || ry1 - ry0 < (rx1 - rx0) / 2) return Pair(null, "장기 보드를 찾지 못했습니다")
        val colP = IntArray(f.width); val rowP = IntArray(f.height)
        val sy = max(1, (ry1 - ry0) / 300); val sx = max(1, (rx1 - rx0) / 300)
        for (x in rx0..rx1) { var c = 0; var y = ry0; while (y <= ry1) { if (Px.isDark(f.pixel(x, y))) c++; y += sy }; colP[x] = c }
        for (y in ry0..ry1) { var c = 0; var x = rx0; while (x <= rx1) { if (Px.isDark(f.pixel(x, y))) c++; x += sx }; rowP[y] = c }
        val fx = fitLines(colP, rx0, rx1, 9) ?: return Pair(null, "세로선을 찾지 못했습니다")
        val fy = fitLines(rowP, ry0, ry1, 10) ?: return Pair(null, "가로선을 찾지 못했습니다")
        val grid = Grid(fx[0], fy[0], fx[1], fy[1])
        // 검증: 기물 후보가 격자 교점에 맞는지
        val bw = rx1 - rx0
        val comps = findComponents(f, rx0, ry0, rx1, ry1).filter {
            it.w >= bw / 22 && it.w <= bw / 7 && it.h >= bw / 22 && it.h <= bw / 7 &&
                abs(it.w - it.h) <= 0.35f * max(it.w, it.h)
        }
        if (comps.size < 2) return Pair(null, "기물을 찾지 못했습니다")
        var ok = 0
        for (c in comps) {
            val col = ((c.cx - grid.x0) / grid.dx).roundToInt(); val row = ((c.cy - grid.y0) / grid.dy).roundToInt()
            if (col in 0..8 && row in 0..9 && abs(c.cx - grid.cx(col)) <= 0.3f * grid.dx && abs(c.cy - grid.cy(row)) <= 0.3f * grid.dy) ok++
        }
        if (ok < 2 || ok < comps.size * 0.70f) return Pair(null, "격자 검증 실패 ($ok/${comps.size})")
        return Pair(grid, "")
    }

    /** (개발용) 초기 배치 화면에서 기물 템플릿을 학습 — 내장 템플릿 생성에 사용 */
    fun learnTemplates(f: Frame, grid: Grid, topSetup: String, bottomSetup: String): Array<FloatArray?> {
        val kingFeat = feature(f, grid, 8, 4)
        val bottom = kingFeat.second
        val expected = Layouts.initial(topSetup, bottomSetup, bottom)
        val sum = Array(16) { FloatArray(FEAT_N * FEAT_N) }
        val cnt = IntArray(16)
        for (i in 0 until 90) {
            val p = expected[i]
            if (p == 0) continue
            val (feat, side) = feature(f, grid, i / 9, i % 9)
            require(side == sideOf(p)) { "color mismatch at ${i / 9},${i % 9}" }
            val k = templateKey(side, abs(p))
            for (q in feat.indices) sum[k][q] += feat[q]
            cnt[k]++
        }
        val tm = arrayOfNulls<FloatArray>(16)
        for (k in 0 until 16) if (cnt[k] > 0) tm[k] = FloatArray(sum[k].size) { sum[k][it] / cnt[k] }
        return tm
    }
}
