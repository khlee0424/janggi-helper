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

    /** 루비·핑크·마젠타 팔각 크리스탈 보석 한(漢) 기물 면 픽셀 */
    fun isPinkRuby(p: Int): Boolean {
        val r = red(p); val g = grn(p); val b = blu(p)
        return r > g + 28 && r > 55 && r >= b - 20 && (r - g) * 4 >= (b - g) * 3 &&
            !isTan(p) && !isGoldBody(p)
    }

    /** 시안·아쿠아·사파이어 팔각 크리스탈 보석 초(楚) 기물 면 픽셀 */
    fun isCyan(p: Int): Boolean {
        val r = red(p); val g = grn(p); val b = blu(p)
        return g > r + 20 && b > r + 20 && max(g, b) > 65
    }

    /** 클래식·보석(녹색/빨강/핑크루비/파랑/시안)·황금 팔각 등 모든 기물 스킨 몸체 픽셀 */
    fun isPieceBody(p: Int): Boolean =
        isGray(p) || isGoldBody(p) || isGreen(p) || isRed(p) || isBlue(p) || isPinkRuby(p) || isCyan(p)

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
        var ringChoGem = 0; var ringHanGem = 0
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
                        if (!Px.isTan(p) && !Px.isGlow(p)) {
                            val lum = Px.lum(p)
                            if (d2 >= rRingIn2) {
                                ringTot++
                                when {
                                    Px.isGoldBody(p) -> ringGold++
                                    Px.isGray(p) -> ringGray++
                                    Px.isGreen(p) || Px.isBlue(p) || Px.isCyan(p) -> ringChoGem++
                                    Px.isRed(p) || Px.isPinkRuby(p) -> ringHanGem++
                                }
                            }
                            if (d2 <= rInk2) {
                                when {
                                    (Px.isBlue(p) || Px.isCyan(p)) && lum < 155f -> inkBlue++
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
        // 2) 보석/크리스탈형 기물(에메랄드·시안·파랑 초, 루비·핑크·마젠타 한 + 흰 글자)
        val ringGem = max(ringChoGem, ringHanGem)
        if (ringGem >= 0.40f * ringTot && ringGem > ringGray * 1.25f) {
            val side = if (ringChoGem > ringHanGem) CHO else if (ringHanGem > ringChoGem) HAN else 0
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
        val crystalGem = Builtin.crystalGemNorm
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
                var d = cosDistNorm(normFeat, tm)
                if (skin == SKIN_GEM) {
                    val ct = crystalGem[key]
                    if (ct != null) d = min(d, cosDistNorm(normFeat, ct))
                }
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

    // ---------- 상대 '한수쉼' / '한수 쉼' 중앙 텍스트 및 하단 HUD 차례 감지 ----------

    private const val PASS_TPL_W = 36
    private const val PASS_TPL_H = 12
    private const val PASS_TPL_N = PASS_TPL_W * PASS_TPL_H
    private const val PASS_CORR_THR = 0.53f

    private val passTemplates: Array<FloatArray> by lazy {
        val b64List = arrayOf(
            // 실제 게임 '한수쉼' 배너 전용 디스플레이 폰트 템플릿 (36x12)
            "qanVf3OzqanJ+dapqamp1vn5+fnuqampqam33t7ezqmpqfnxR39/f39/f/0IfympqamxanI9OGJ/3qmpqak4f1Jvc7apqX9/838yr8BcarIIf0ner6kCfwWpqcZ/TKmpqbt8RqntfwWpqX9/X3++qakBfwsIf3VPyLFnc7OpqalDf+CpqQ1/BamzdV+pqX9/eX/JqakBfxoIfyypqQJ/Iampqanpf0ypqVl8uqmpP3/hqX9/GH9Fy9tnd9MIfympq09lxampqamrTWfOqdHWwMDAz9jLy39/qfhNZ2U1y6kIfympqampqampqampqampqVJncn9/Z2dnbH9/qanY26mpqakIfymp4X9/f39/f39/f381qamp7X9DqamptH9/qal/f76pqanLCNupsdjY2NtlfwXY2NjDqanQd39/amdnb39/qal/f8Cpqampqampqampqalnf9ipqampqanYf3/Gw8PD0n9/qal/f+DAwMDAwLmpqampqalnf9ipqampqanYf3+rqamps39/qallamdnZ2dnei6pqampqaldf9apqampqanTf39sZ2dncn91",
            // 한수쉼 (NotoSansBold / NotoSansReg / NotoSerifBold)
            "y8vLJBLLy8sSNt3Ly8vLy8vrC+vLy8vLy8vLy+sL68vLyyQ2CBQUQjkUFPwhS+HLy8vLy8sUSxrLy8vLy8vLyxFLJMvLyzZLFycnJycnJwghS+HLy8vLy+1CS0Xey8vLy8vL7UI/SBHVyzZLy+EdNjIS3cshSwTvy8vT+kBECEA9AdPLy9YkSDbkIUs93TZL3UA9/QREL88hS0s2ywtISyvky+EyS0gWy8sBCM/Ly+H60zZL80sdy84wSN4hS/Dby+cO9s7Ly8vR8w7qywInJycnLTk8BTZL1S1IJC1LF8shS+HL5BQUFBQUFBQUFBQU2PAUFCpLJ/zw2DZLy9YEHRn9z8shS+HL7zY2NjZAS0A2NjY23cvL5CFLIfb29ggIy9ohEsvLy8sSNt3Ly8vLy8sLSwvLy8vLy8vLIUtLS0tLS0tLy+FLNsvLy8vLy8vLy8vLy8sLSwvLy8vLy8vLIUvw3t7e3jlLy+FLRScnJycnJwjLy8vLy8sLSwvLy8vLy8vLIUsdFBQUFEJLy9ohISEhISEhIQTLy8vLy8sBNgHLy8vLy8vLDzY2NjY2NjYy",
            "19fXOiHX19cIU9fX19fX19fXIePX19fX19fX19cZBNfX1+9oHiwsV0wsLAEIU9fX19fX19febPrX19fX19fX19dBKNfX1+9sAAgICAgICO8IU9fX19fX19cdZDbb19fX19fX1w1TUwDX1+9s1/46QUEz4dcIV+zo19fX5SVT90g679fX19f6N1D6/kg69+9s51sI19shKtcIaFM+1/guVzrv1+MqWzYE19cEEd/X198E5+9s+lre19f+PtcIU9fX1/MX89fX19fX7BD+1/MsLCwsN0E3MPds3jdFGh5MBdcIU9fX3gEBAQEBAQEBAQEB3uUBAQFIGuzh1+9s19v8GRXv19cIU9fX5zo6Ojo6bEM6Ojo659fX3+9DGe/v7/QI19cw99fX19cBQdfX19fX19fXbO/X19fX19fXCGVBQUFBQUhs19dTCNfX19fX19fX19fX19fXbO/X19fX19fXCFPX19fX1+9s19dTJQEBAQEBAezX19fX19fXbO/X19fX19fXCFfs7Ozs7AFs19cqOjo6Ojo6OgjX19fX19fXaOvX19fX19fXAFNTU1NTU1NT",
            "1dju39XV1R9aH9XV1dXV1dXqCuHV1dXV1dXV1dz63NXVG1Uo1dg9amon1dU9P9XV1dXV1dXjX17f1dXV1dXV1d9NWOHV1T9RBwcHBwcOKAc4P9XV1dXV1dUjakHj1dXV1dXV1fhmUeXV1T9R+iofMTAHB/g4P9XV1dXV2ChcDhtOQRjZ1dXV8lEoDlFc+j9R1fFRTklV/tU4Tg8f7tXyPyzn1dXYB0ow1dURNPXV1dX/7j9R1TVN2NU1SdU4VR8f6t8T49XV1dXV1dXV1fIHBwcbHyw4SVxR1SNe8eVKONU4P9XV4ScfHx8fHx8fMD9RHOEuQS5RTv7n1So01dwbSk0j4dU4NdXV1fgfDgcHXDgHBwcH9dXV1dU4ONXV1Qr61dXuHw/c1dUwGNXV1dXV1dXVVR/V1dXV1dXV1f9mX1FRUWNB1dXZLmrq1dXV1dXV1dXV1dXVVR/V1dXV1dXV1dU4P9XV1VUs1dXVFWoYBwcPNRPV1dXV1dXVVQ/V1dXV1dXV1dU0TgcHC18k1dXV3xsfHx8fHwLV1dXV1dXVH+rV1dXV1dXV1dUTPx8fHx8C",
            // 한수 쉼 (NotoSansBold / NotoSansReg / NotoSerifBold)
            "0NDvPO/Q0P484NDQ0NDQ4xHx0NDQ0NDQ0NDQ0ND7EdrQ0B08DhoqUSoaDghR49DQ0NDQ/VEg0NDQ0NDQ0NDQ0NAtUfjQ0C1RHS0tLS0tHQhR49DQ0NDYMlFL49DQ0NDQ0NDQ0wpORTft0C1R0OwtPC340AhRCOnQ0OYtURdHQwLT0NDQ0NDaMFEu8UJO/i1R4kgw+y1O4ghRURrQPFFF/tDmOFFI8tDQ0NDQCPvQ0NcC4y1R+FEF0AJR+AhR89vQBQrg0NDQ1/sS1tDQ0NAALS0tLTo/Ii1R2jdEJUQ/2ghR49D1GhoaGhoaGhoaBdDQ0NDwGhg5URL45S1R0OAUJhTi0AhR49AGPDw8QlFHPDw8HdDQ0NDQ0PI1UQj7+wsN0Okm9dDQ0P484NDQ0NDQ9VER0NDQ0NDQ0NDQ0D9RUVFRUVFR0PVRCNDQ0NDQ0NDQ0NDQ9VER0NDQ0NDQ0NDQ0D8/4+Pj4zJR0PVRPC0tLS0tBdDQ0NDQ9VER0NDQ0NDQ0NDQ0D9IGhoaGkJR0OkmJiYmJiYmAtDQ0NDQ7zwG0NDQ0NDQ0NDQ0Co8PDw8PDw4",
            "2trvcdra2vNY2tra2tra2hnv2tra2tra2tra2troO+ba2u9tIjA6cTAwGPNY2tra2tra2l8O2tra2tra2tra2tr2cfra2u9xBAwMDAwM/vNY2tra2traCGlC3dra2tra2tra2t40VEfe2u9x2ghDRkIF2vNc7+ba2t0RXP5ANuja2tra2tra/kpA6SVNDu9x61jz2vdU5fNtWCLaFUpRANrlNFwu7Nra2traCAzd2tr39+9x/kza2t1S8/NY2traDAvg2tra2vce5tra2trzMDAwMEJCOgVx4UA2Gz893fNY2troBQUFBQUFBQUF+dra2trmBQUVYvPs2u9x2uEJJQTd2vNY2tr7Pz8/P2lNPz8/Itra2tra2uYFX/Pz8/cM2ukz2tra2u9G2tra2tra2lgF2tra2tra2tra2iVfRkZGRkxx2u9c2tra2tra2tra2tra2lgF2tra2tra2tra2iUw2tra2u9x2u9iBQUFBQUF7Nra2tra2lgF2tra2tra2tra2iU67+/v7wJx2ug/Pz8/Pz8/Bdra2tra2lgB2tra2tra2tra2hlYWFhYWFhY",
            "2N/x29jY/F4k2NjY2NjY4xLq2NjY2NjY2NjY2Njt7djYA1sz2OZbcW3q2CdF2NjY2NjY21Rm49jY2NjY2NjY2NgDcR3Y2C9bCwsLCwskJCtF2NjY2NjYEnFM5tjY2NjY2NjY2NgocR3Y2C9bBy8oPiALCydF2NjY2NgHZh0ZVEEO2NjY2NjY2AteDjZpHS9b2ANeRV4v2yRUFiTj2x1E9djY2xJbC9jY2NjYFi7m2NjtAC9b2FAr2Phx/CRbJCDf+ADY2NjY2NjY2NjY2NjxCwsSJCg+TF5b2D5F4xZp7SRF2NgAKCQkJCQkJDZJTvHY2NjjM0Q2cSj12xlB2OYzV0UA2CQ62NjbEh0LC1RFCwsLC+PY2NjY2NjtcfzY2AAH2NgDIPXY2B4d2NjY2NjY2EUv2NjY2NjY2NjY2NgvcVtXV2ZM2NjmVy/Y2NjY2NjY2NjY2EUv2NjY2NjY2NjY2NjtcQPY2EU62NjYRUkLCxE6DtjY2NjY2EUg2NjY2NjY2NjY2NjqbSgLC1cz2NjY+CQkJCQkANjY2NjY2Bb42NjY2NjY2NjY2NjYRS8kJCQL"
        )
        val dec = java.util.Base64.getDecoder()
        Array(b64List.size) { idx ->
            val bytes = dec.decode(b64List[idx])
            val v = FloatArray(bytes.size) { bytes[it].toFloat() / 1000f }
            normalizeZeroMean(v)
        }
    }

    private fun normalizeZeroMean(v: FloatArray): FloatArray {
        var mean = 0f
        for (x in v) mean += x
        mean /= v.size
        var ss = 0f
        for (i in v.indices) {
            val d = v[i] - mean
            v[i] = d
            ss += d * d
        }
        val inv = if (ss > 1e-6f) 1f / kotlin.math.sqrt(ss) else 0f
        for (i in v.indices) v[i] *= inv
        return v
    }

    private fun centerRoiBounds(f: Frame, g: Grid): IntArray? {
        if (f.width < 80 || f.height < 80 || g.dx < 8f || g.dy < 8f) return null
        val rx0 = (g.x0 + 0.8f * g.dx).toInt().coerceIn(0, f.width - 1)
        val rx1 = (g.x0 + 7.2f * g.dx).toInt().coerceIn(0, f.width - 1)
        val ry0 = (g.y0 - 0.35f * g.dy).toInt().coerceIn(0, f.height - 1)
        val ry1 = max(g.cy(9) + 0.45f * g.dy, min(f.height - 4f, f.height * 0.72f)).toInt().coerceIn(0, f.height - 1)
        val st = max(1, (min(g.dx, g.dy) / 28f).roundToInt())
        val mw = (rx1 - rx0) / st + 1
        val mh = (ry1 - ry0) / st + 1
        if (mw < 24 || mh < 12) return null
        return intArrayOf(rx0, ry0, rx1, ry1, st, mw, mh)
    }

    /** 보드 전체(상/하 궁성 + 중앙) ROI 저해상도 RGB 썸네일 캡처 (한수쉼 차분 감지용) */
    fun captureCenterRoiThumb(f: Frame, g: Grid, outBuf: IntArray? = null): Triple<IntArray, Int, Int>? {
        val b = centerRoiBounds(f, g) ?: return null
        val rx0 = b[0]; val ry0 = b[1]; val st = b[4]; val mw = b[5]; val mh = b[6]
        val total = mw * mh
        val buf = if (outBuf != null && outBuf.size == total) outBuf else IntArray(total)
        var di = 0
        for (y in 0 until mh) {
            val fy = ry0 + y * st
            for (x in 0 until mw) {
                buf[di++] = f.pixel(rx0 + x * st, fy)
            }
        }
        return Triple(buf, mw, mh)
    }

    private fun findAllRuns(flags: BooleanArray, gapMax: Int, minLen: Int, maxLen: Int): List<IntArray> {
        val n = flags.size
        val f = flags.copyOf()
        var i = 0
        while (i < n) {
            if (!f[i]) {
                var j = i
                while (j < n && !f[j]) j++
                if (i > 0 && j < n && j - i <= gapMax) {
                    for (k in i until j) f[k] = true
                }
                i = j
            } else i++
        }
        val runs = ArrayList<IntArray>(4)
        var s = -1
        for (k in 0..n) {
            val on = k < n && f[k]
            if (on && s < 0) s = k
            if (!on && s >= 0) {
                val len = k - s
                if (len in minLen..maxLen) {
                    runs.add(intArrayOf(s, k - 1))
                } else if (len > maxLen) {
                    val win = ((minLen + maxLen) / 2).coerceIn(minLen, maxLen)
                    val step = max(2, minLen / 2)
                    var pos = s
                    var emitted = 0
                    while (pos + minLen <= k && emitted < 12) {
                        val end = min(k - 1, pos + win - 1)
                        runs.add(intArrayOf(pos, end))
                        emitted++
                        if (end == k - 1) break
                        pos += step
                    }
                }
                s = -1
            }
        }
        return runs
    }

    private fun normalizePassVec(v: FloatArray): FloatArray? {
        var mean = 0f
        for (x in v) mean += x
        mean /= v.size
        var ss = 0f
        for (i in v.indices) {
            val d = v[i] - mean
            v[i] = d
            ss += d * d
        }
        if (ss < 1e-4f) return null
        val inv = 1f / kotlin.math.sqrt(ss)
        for (i in v.indices) v[i] *= inv
        return v
    }

    private fun matchesPassGlyph(
        fgMask: BooleanArray,
        mw: Int,
        bx0: Int,
        by0: Int,
        bx1: Int,
        by1: Int,
        rx0: Int,
        st: Int,
        g: Grid,
        cellRoi: Float
    ): Boolean {
        if (bx1 <= bx0 || by1 <= by0) return false
        val rawW = bx1 - bx0 + 1
        val rawH = by1 - by0 + 1
        val rowThr = max(2, rawW / 36)
        val colThr = max(2, rawH / 10)
        var ty0 = by1 + 1; var ty1 = by0 - 1
        for (y in by0..by1) {
            var c = 0
            val ro = y * mw
            for (x in bx0..bx1) if (fgMask[ro + x]) c++
            if (c >= rowThr) {
                if (y < ty0) ty0 = y
                if (y > ty1) ty1 = y
            }
        }
        if (ty1 <= ty0) return false
        var tx0 = bx1 + 1; var tx1 = bx0 - 1
        for (x in bx0..bx1) {
            var c = 0
            for (y in ty0..ty1) if (fgMask[y * mw + x]) c++
            if (c >= colThr) {
                if (x < tx0) tx0 = x
                if (x > tx1) tx1 = x
            }
        }
        if (tx1 <= tx0) return false

        val tw = tx1 - tx0 + 1
        val th = ty1 - ty0 + 1
        if (tw < 1.15f * cellRoi || tw > 6.3f * cellRoi) return false
        if (th < 0.26f * cellRoi || th > 1.90f * cellRoi) return false
        val aspect = tw.toFloat() / th.toFloat()
        if (aspect !in 2.10f..4.35f) return false

        val centerXScreen = rx0 + ((tx0 + tx1) * 0.5f) * st
        if (abs(centerXScreen - g.cx(4)) > 1.15f * min(g.dx, g.dy)) return false

        var totOn = 0
        val t1End = tx0 + tw / 3
        val t2End = tx0 + (tw * 2) / 3
        var third0 = 0; var third1 = 0; var third2 = 0
        var c0 = 0; var c1 = 0; var c2 = 0
        for (y in ty0..ty1) {
            val ro = y * mw
            for (x in tx0..tx1) {
                val on = fgMask[ro + x]
                if (on) totOn++
                when {
                    x < t1End -> { c0++; if (on) third0++ }
                    x < t2End -> { c1++; if (on) third1++ }
                    else -> { c2++; if (on) third2++ }
                }
            }
        }
        val density = totOn.toFloat() / (tw * th).coerceAtLeast(1)
        if (density !in 0.13f..0.72f) return false
        if (c0 == 0 || third0.toFloat() / c0 < 0.09f) return false
        if (c1 == 0 || third1.toFloat() / c1 < 0.09f) return false
        if (c2 == 0 || third2.toFloat() / c2 < 0.09f) return false

        val vec = FloatArray(PASS_TPL_N)
        for (gy in 0 until PASS_TPL_H) {
            val fy0 = ty0 + (gy * th).toFloat() / PASS_TPL_H
            val fy1 = ty0 + ((gy + 1) * th).toFloat() / PASS_TPL_H
            val iy0 = fy0.toInt().coerceIn(ty0, ty1)
            val iy1 = (kotlin.math.ceil(fy1).toInt() - 1).coerceIn(iy0, ty1)
            for (gx in 0 until PASS_TPL_W) {
                val fx0 = tx0 + (gx * tw).toFloat() / PASS_TPL_W
                val fx1 = tx0 + ((gx + 1) * tw).toFloat() / PASS_TPL_W
                val ix0 = fx0.toInt().coerceIn(tx0, tx1)
                val ix1 = (kotlin.math.ceil(fx1).toInt() - 1).coerceIn(ix0, tx1)
                var s = 0
                var c = 0
                for (yy in iy0..iy1) {
                    val ro = yy * mw
                    for (xx in ix0..ix1) {
                        if (fgMask[ro + xx]) s++
                        c++
                    }
                }
                vec[gy * PASS_TPL_W + gx] = s.toFloat() / c.coerceAtLeast(1)
            }
        }
        val norm = normalizePassVec(vec) ?: return false
        var best = -1f
        for (tpl in passTemplates) {
            var dot = 0f
            for (i in 0 until PASS_TPL_N) dot += norm[i] * tpl[i]
            if (dot > best) best = dot
        }
        return best >= PASS_CORR_THR
    }

    /**
     * 화면 중앙에 상대방의 '한수쉼' / '한수 쉼' 알림(어두운 토스트·밝은 배너·외곽선 플로팅 글자·이전 대비 차분)이
     * 표시되어 있는지 판별한다.
     */
    fun detectCenterPassText(
        f: Frame,
        g: Grid,
        knownBoard: IntArray? = null,
        refThumb: IntArray? = null,
        refW: Int = 0,
        refH: Int = 0
    ): Boolean {
        val b = centerRoiBounds(f, g) ?: return false
        val rx0 = b[0]; val ry0 = b[1]; val st = b[4]; val mw = b[5]; val mh = b[6]
        val cellRoi = min(g.dx, g.dy) / st
        val total = mw * mh
        val cur = IntArray(total)
        val lum = FloatArray(total)
        var di = 0
        for (y in 0 until mh) {
            val fy = ry0 + y * st
            for (x in 0 until mw) {
                val p = f.pixel(rx0 + x * st, fy)
                cur[di] = p
                lum[di] = Px.lum(p)
                di++
            }
        }

        val cxMid0 = (mw * 0.22f).toInt()
        val cxMid1 = (mw * 0.78f).toInt()
        val cxMidN = (cxMid1 - cxMid0 + 1).coerceAtLeast(1)
        val gapX = max(1, (0.18f * cellRoi).toInt())
        val minPw = max(6, (1.35f * cellRoi).toInt())
        val maxPw = max(10, (6.6f * cellRoi).toInt())

        // 채널 1) 어두운 토스트/반투명 배너 위 밝은·크림색 글자 (다중 밴드)
        run {
            val rowHas = BooleanArray(mh)
            for (y in 0 until mh) {
                var cnt = 0
                val ro = y * mw
                for (x in cxMid0..cxMid1) {
                    val p = cur[ro + x]
                    if (lum[ro + x] < 112f && !Px.isTan(p)) cnt++
                }
                rowHas[y] = cnt >= 0.25f * cxMidN
            }
            val yRuns = findAllRuns(
                rowHas,
                gapMax = max(1, (0.14f * cellRoi).toInt()),
                minLen = max(4, (0.36f * cellRoi).toInt()),
                maxLen = max(6, (2.75f * cellRoi).toInt())
            )
            var fg: BooleanArray? = null
            for (yr in yRuns) {
                val ph = yr[1] - yr[0] + 1
                val colHas = BooleanArray(mw)
                for (x in 0 until mw) {
                    var cnt = 0
                    for (y in yr[0]..yr[1]) {
                        val idx = y * mw + x
                        if (lum[idx] < 112f && !Px.isTan(cur[idx])) cnt++
                    }
                    colHas[x] = cnt >= 0.35f * ph
                }
                for (xr in findAllRuns(colHas, gapX, minPw, maxPw)) {
                    val pw = xr[1] - xr[0] + 1
                    val mx = max(2, pw / 14)
                    val my = max(2, ph / 8)
                    val ix0 = (xr[0] + mx).coerceAtMost(xr[1])
                    val ix1 = (xr[1] - mx).coerceAtLeast(ix0)
                    val iy0 = (yr[0] + my).coerceAtMost(yr[1])
                    val iy1 = (yr[1] - my).coerceAtLeast(iy0)
                    val mask = fg ?: BooleanArray(total).also { fg = it }
                    for (y in iy0..iy1) {
                        val ro = y * mw
                        for (x in ix0..ix1) {
                            val p = cur[ro + x]
                            mask[ro + x] = lum[ro + x] > 142f || (red(p) > 185 && grn(p) > 155)
                        }
                    }
                    if (matchesPassGlyph(mask, mw, ix0, iy0, ix1, iy1, rx0, st, g, cellRoi)) return true
                }
            }
        }

        // 채널 2) 밝은/흰색 토스트/배너 위 어두운 글자 (다중 밴드)
        run {
            val rowHas = BooleanArray(mh)
            for (y in 0 until mh) {
                var cnt = 0
                val ro = y * mw
                for (x in cxMid0..cxMid1) {
                    val p = cur[ro + x]
                    val r = red(p); val gg = grn(p); val bb = blu(p)
                    if (lum[ro + x] > 195f && max(r, max(gg, bb)) - min(r, min(gg, bb)) < 42) cnt++
                }
                rowHas[y] = cnt >= 0.25f * cxMidN
            }
            val yRuns = findAllRuns(
                rowHas,
                gapMax = max(1, (0.14f * cellRoi).toInt()),
                minLen = max(4, (0.36f * cellRoi).toInt()),
                maxLen = max(6, (2.35f * cellRoi).toInt())
            )
            var fg: BooleanArray? = null
            for (yr in yRuns) {
                val ph = yr[1] - yr[0] + 1
                val colHas = BooleanArray(mw)
                for (x in 0 until mw) {
                    var cnt = 0
                    for (y in yr[0]..yr[1]) {
                        val idx = y * mw + x
                        val p = cur[idx]
                        val r = red(p); val gg = grn(p); val bb = blu(p)
                        if (lum[idx] > 195f && max(r, max(gg, bb)) - min(r, min(gg, bb)) < 42) cnt++
                    }
                    colHas[x] = cnt >= 0.35f * ph
                }
                for (xr in findAllRuns(colHas, gapX, minPw, maxPw)) {
                    val pw = xr[1] - xr[0] + 1
                    val mx = max(2, pw / 14)
                    val my = max(2, ph / 8)
                    val ix0 = (xr[0] + mx).coerceAtMost(xr[1])
                    val ix1 = (xr[1] - mx).coerceAtLeast(ix0)
                    val iy0 = (yr[0] + my).coerceAtMost(yr[1])
                    val iy1 = (yr[1] - my).coerceAtLeast(iy0)
                    val mask = fg ?: BooleanArray(total).also { fg = it }
                    for (y in iy0..iy1) {
                        val ro = y * mw
                        for (x in ix0..ix1) {
                            mask[ro + x] = lum[ro + x] < 120f
                        }
                    }
                    if (matchesPassGlyph(mask, mw, ix0, iy0, ix1, iy1, rx0, st, g, cellRoi)) return true
                }
            }
        }

        // 채널 3) 보드 위에 배경 없이 직접 떠 있는 외곽선 텍스트(흰색/노랑/빨강 + 어두운 테두리)
        run {
            val usePieceMask = (knownBoard != null && knownBoard.size == 90)
            val safeR2 = (0.38f * min(g.dx, g.dy)).let { it * it }
            val fg = BooleanArray(total)
            for (y in 0 until mh) {
                val fy = ry0 + y * st
                val ro = y * mw
                for (x in 0 until mw) {
                    val fx = rx0 + x * st
                    if (usePieceMask) {
                        val col = ((fx - g.x0) / g.dx).roundToInt()
                        val row = ((fy - g.y0) / g.dy).roundToInt()
                        if (row in 0..9 && col in 0..8 && knownBoard!![row * 9 + col] != 0) {
                            val dx = fx - g.cx(col); val dy = fy - g.cy(row)
                            if (dx * dx + dy * dy <= safeR2) continue
                        }
                    }
                    val p = cur[ro + x]
                    val r = red(p); val gg = grn(p); val bb = blu(p)
                    val isStroke = min(r, min(gg, bb)) >= 202 ||
                        (r >= 225 && gg >= 180 && bb <= 118) ||
                        (r >= 210 && r - gg >= 85 && r - bb >= 85)
                    if (!isStroke) continue
                    var hasDarkNb = false
                    val ny0 = max(0, y - 2); val ny1 = min(mh - 1, y + 2)
                    val nx0 = max(0, x - 2); val nx1 = min(mw - 1, x + 2)
                    for (ny in ny0..ny1) {
                        val nro = ny * mw
                        for (nx in nx0..nx1) {
                            if (lum[nro + nx] < 88f) {
                                hasDarkNb = true
                                break
                            }
                        }
                        if (hasDarkNb) break
                    }
                    if (hasDarkNb) fg[ro + x] = true
                }
            }
            val rowThr = max(2, (mw * 0.025f).toInt())
            val rowHas = BooleanArray(mh)
            for (y in 0 until mh) {
                var cnt = 0
                val ro = y * mw
                for (x in 0 until mw) if (fg[ro + x]) cnt++
                rowHas[y] = cnt >= rowThr
            }
            val yRuns = findAllRuns(
                rowHas,
                gapMax = max(1, (0.12f * cellRoi).toInt()),
                minLen = max(3, (0.26f * cellRoi).toInt()),
                maxLen = max(5, (1.95f * cellRoi).toInt())
            )
            for (yr in yRuns) {
                val colThr = max(2, ((yr[1] - yr[0] + 1) * 0.06f).toInt())
                var bx0 = mw; var bx1 = -1
                for (x in 0 until mw) {
                    var cnt = 0
                    for (y in yr[0]..yr[1]) if (fg[y * mw + x]) cnt++
                    if (cnt >= colThr) {
                        if (x < bx0) bx0 = x
                        if (x > bx1) bx1 = x
                    }
                }
                if (bx1 > bx0 && matchesPassGlyph(fg, mw, bx0, yr[0], bx1, yr[1], rx0, st, g, cellRoi)) return true
            }
        }

        // 채널 4) 직전 깨끗한 전체 보드 ROI 썸네일 대비 변화(차분) 마스크
        if (refThumb != null && refW == mw && refH == mh && refThumb.size == total) {
            val diff = BooleanArray(total)
            for (i in 0 until total) {
                val p = cur[i]; val rp = refThumb[i]
                val d = abs(red(p) - red(rp)) + abs(grn(p) - grn(rp)) + abs(blu(p) - blu(rp))
                diff[i] = d > 72
            }
            val rowThr = max(2, (mw * 0.03f).toInt())
            val rowHas = BooleanArray(mh)
            for (y in 0 until mh) {
                var cnt = 0
                val ro = y * mw
                for (x in 0 until mw) if (diff[ro + x]) cnt++
                rowHas[y] = cnt >= rowThr
            }
            val yRuns = findAllRuns(
                rowHas,
                gapMax = max(1, (0.14f * cellRoi).toInt()),
                minLen = max(3, (0.26f * cellRoi).toInt()),
                maxLen = max(6, (2.75f * cellRoi).toInt())
            )
            var bright: BooleanArray? = null
            var dark: BooleanArray? = null
            for (yr in yRuns) {
                val by0 = yr[0]; val by1 = yr[1]
                val colThr = max(2, ((by1 - by0 + 1) * 0.08f).toInt())
                var bx0 = mw; var bx1 = -1
                for (x in 0 until mw) {
                    var cnt = 0
                    for (y in by0..by1) if (diff[y * mw + x]) cnt++
                    if (cnt >= colThr) {
                        if (x < bx0) bx0 = x
                        if (x > bx1) bx1 = x
                    }
                }
                if (bx1 <= bx0) continue
                val bw = bx1 - bx0 + 1; val bh = by1 - by0 + 1
                var diffOn = 0
                for (y in by0..by1) {
                    val ro = y * mw
                    for (x in bx0..bx1) if (diff[ro + x]) diffOn++
                }
                val isSolidPill = diffOn > 0.75f * bw * bh
                val mx = if (isSolidPill) max(1, bw / 16) else 0
                val my = if (isSolidPill) max(1, bh / 10) else 0
                val ix0 = (bx0 + mx).coerceAtMost(bx1)
                val ix1 = (bx1 - mx).coerceAtLeast(ix0)
                val iy0 = (by0 + my).coerceAtMost(by1)
                val iy1 = (by1 - my).coerceAtLeast(iy0)

                val bMask = bright ?: BooleanArray(total).also { bright = it }
                val dMask = dark ?: BooleanArray(total).also { dark = it }
                for (y in iy0..iy1) {
                    val ro = y * mw
                    for (x in ix0..ix1) {
                        val idx = ro + x
                        if (!diff[idx]) {
                            bMask[idx] = false
                            dMask[idx] = false
                            continue
                        }
                        bMask[idx] = lum[idx] > 142f
                        dMask[idx] = lum[idx] < 118f
                    }
                }
                if (matchesPassGlyph(bMask, mw, ix0, iy0, ix1, iy1, rx0, st, g, cellRoi)) return true
                if (matchesPassGlyph(dMask, mw, ix0, iy0, ix1, iy1, rx0, st, g, cellRoi)) return true
            }
        }

        return false
    }

    /**
     * 하단 HUD 차례 막대(좌=초, 우=한 흰색 게이지 바)를 보조 신호로 읽어 활성 진영(CHO/HAN)을 반환.
     * 해당 UI 레이아웃이 아니면 0.
     */
    fun detectHudActiveSide(f: Frame, g: Grid): Int {
        val yStart = (g.cy(9) + 1.80f * g.dy).toInt()
        val yEnd = (g.cy(9) + 2.40f * g.dy).toInt()
        if (yStart < 0 || yEnd >= f.height || f.width < 120) return 0
        val yStep = max(1, (g.dy * 0.03f).toInt())
        val lx0 = (f.width * 0.05f).toInt()
        val lx1 = (f.width * 0.45f).toInt()
        val rx0 = (f.width * 0.55f).toInt()
        val rx1 = (f.width * 0.95f).toInt()
        val xStep = max(1, f.width / 120)

        var y = yStart
        while (y <= yEnd) {
            var lw = 0; var ld = 0; var lt = 0
            var x = lx0
            while (x <= lx1) {
                val p = f.pixel(x, y)
                val r = red(p); val gg = grn(p); val bb = blu(p)
                val mn = min(r, min(gg, bb)); val mx = max(r, max(gg, bb))
                if (mn >= 175 && mx - mn <= 30) lw++
                if (mx <= 95) ld++
                lt++
                x += xStep
            }
            var rw = 0; var rd = 0; var rt = 0
            x = rx0
            while (x <= rx1) {
                val p = f.pixel(x, y)
                val r = red(p); val gg = grn(p); val bb = blu(p)
                val mn = min(r, min(gg, bb)); val mx = max(r, max(gg, bb))
                if (mn >= 175 && mx - mn <= 30) rw++
                if (mx <= 95) rd++
                rt++
                x += xStep
            }
            if (lt > 0 && rt > 0) {
                val lf = lw.toFloat() / lt; val ldf = ld.toFloat() / lt
                val rf = rw.toFloat() / rt; val rdf = rd.toFloat() / rt
                if (lf >= 0.78f && rdf >= 0.78f) return CHO
                if (rf >= 0.78f && ldf >= 0.78f) return HAN
            }
            y += yStep
        }
        return 0
    }
}
