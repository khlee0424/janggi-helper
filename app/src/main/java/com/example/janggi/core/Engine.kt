package com.example.janggi.core

import kotlin.math.abs
import kotlin.math.max

// 기물 종류
const val PK = 1 // 궁
const val PA = 2 // 사
const val PE = 3 // 상
const val PH = 4 // 마
const val PR = 5 // 차
const val PC = 6 // 포
const val PP = 7 // 졸/병

const val CHO = 1   // 초 (파랑, 선공)
const val HAN = -1  // 한 (빨강, 후공)

val PIECE_NAMES = arrayOf("", "궁", "사", "상", "마", "차", "포", "졸·병")

fun sideOf(p: Int) = if (p > 0) 1 else -1

/** 보드: 화면 좌표(행 0 = 화면 맨 위, 열 0 = 왼쪽). 값 = 종류 * 진영(CHO=+1, HAN=-1). */
class Position(val sq: IntArray = IntArray(90), var bottom: Int = HAN) {
    fun copy() = Position(sq.copyOf(), bottom)
}

fun moveFrom(m: Int) = m shr 7
fun moveTo(m: Int) = m and 127
fun makeMove(from: Int, to: Int) = (from shl 7) or to

object MoveGen {
    private val ORTH = arrayOf(intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1))
    private val ALL8 = arrayOf(
        intArrayOf(-1, 0), intArrayOf(1, 0), intArrayOf(0, -1), intArrayOf(0, 1),
        intArrayOf(-1, -1), intArrayOf(-1, 1), intArrayOf(1, -1), intArrayOf(1, 1)
    )

    fun inPalace(r: Int, c: Int) = c in 3..5 && (r <= 2 || r >= 7)

    /** 궁성 안에서 대각선이 지나는 점(모서리 4 + 중앙) */
    fun onDiag(r: Int, c: Int): Boolean {
        if (!inPalace(r, c)) return false
        val top = if (r <= 2) 0 else 7
        return ((r - top) + (c - 3)) % 2 == 0
    }

    private fun canStep(r: Int, c: Int, dr: Int, dc: Int): Boolean {
        val nr = r + dr
        val nc = c + dc
        if (nr < 0 || nr >= 10 || nc < 0 || nc >= 9) return false
        if (dr == 0 || dc == 0) return true
        return onDiag(r, c) && onDiag(nr, nc)
    }

    /** 의사 합법수 생성. 반환: 수 개수 */
    fun gen(pos: Position, side: Int, out: IntArray, capsOnly: Boolean): Int {
        val sq = pos.sq
        var n = 0
        fun add(from: Int, to: Int) {
            val q = sq[to]
            if (q != 0 && sideOf(q) == side) return
            if (capsOnly && q == 0) return
            out[n++] = (from shl 7) or to
        }
        for (idx in 0 until 90) {
            val p = sq[idx]
            if (p == 0 || sideOf(p) != side) continue
            val t = abs(p)
            val r = idx / 9
            val c = idx % 9
            when (t) {
                PK, PA -> for (d in ALL8) {
                    if (canStep(r, c, d[0], d[1]) && inPalace(r + d[0], c + d[1])) add(idx, (r + d[0]) * 9 + c + d[1])
                }
                PR -> for (d in ALL8) {
                    var rr = r; var cc = c
                    while (canStep(rr, cc, d[0], d[1])) {
                        rr += d[0]; cc += d[1]
                        val q = sq[rr * 9 + cc]
                        if (q == 0) add(idx, rr * 9 + cc) else {
                            if (sideOf(q) != side) add(idx, rr * 9 + cc)
                            break
                        }
                    }
                }
                PC -> for (d in ALL8) {
                    var rr = r; var cc = c
                    var jumped = false
                    while (canStep(rr, cc, d[0], d[1])) {
                        rr += d[0]; cc += d[1]
                        val q = sq[rr * 9 + cc]
                        if (!jumped) {
                            if (q == 0) continue
                            if (abs(q) == PC) break
                            jumped = true
                        } else {
                            if (q == 0) add(idx, rr * 9 + cc) else {
                                if (sideOf(q) != side && abs(q) != PC) add(idx, rr * 9 + cc)
                                break
                            }
                        }
                    }
                }
                PH -> for (d in ORTH) {
                    val lr = r + d[0]; val lc = c + d[1]
                    if (lr < 0 || lr >= 10 || lc < 0 || lc >= 9 || sq[lr * 9 + lc] != 0) continue
                    for (s in intArrayOf(-1, 1)) {
                        val nr = if (d[0] != 0) lr + d[0] else lr + s
                        val nc = if (d[0] != 0) lc + s else lc + d[1]
                        if (nr in 0..9 && nc in 0..8) add(idx, nr * 9 + nc)
                    }
                }
                PE -> for (d in ORTH) {
                    val lr = r + d[0]; val lc = c + d[1]
                    if (lr < 0 || lr >= 10 || lc < 0 || lc >= 9 || sq[lr * 9 + lc] != 0) continue
                    for (s in intArrayOf(-1, 1)) {
                        val sr = if (d[0] != 0) d[0] else s
                        val sc = if (d[0] != 0) s else d[1]
                        val r1 = lr + sr; val c1 = lc + sc
                        if (r1 !in 0..9 || c1 !in 0..8 || sq[r1 * 9 + c1] != 0) continue
                        val r2 = r1 + sr; val c2 = c1 + sc
                        if (r2 in 0..9 && c2 in 0..8) add(idx, r2 * 9 + c2)
                    }
                }
                PP -> {
                    val fwd = if (side == pos.bottom) -1 else 1
                    for (d in arrayOf(intArrayOf(fwd, 0), intArrayOf(0, -1), intArrayOf(0, 1))) {
                        if (canStep(r, c, d[0], d[1])) add(idx, (r + d[0]) * 9 + c + d[1])
                    }
                    for (s in intArrayOf(-1, 1)) {
                        val nr = r + fwd; val nc = c + s
                        val enemyPalace = (fwd == -1 && nr <= 2) || (fwd == 1 && nr >= 7)
                        if (enemyPalace && canStep(r, c, fwd, s)) add(idx, nr * 9 + nc)
                    }
                }
            }
        }
        return n
    }

    /** side의 궁이 장군(공격받는 상태)인지 판정 */
    fun isInCheck(pos: Position, side: Int): Boolean {
        val targetKing = PK * side
        var kingSq = -1
        for (i in 0 until 90) {
            if (pos.sq[i] == targetKing) {
                kingSq = i
                break
            }
        }
        if (kingSq < 0) return true
        val oppMoves = IntArray(192)
        val n = gen(pos, -side, oppMoves, true)
        for (i in 0 until n) {
            if (moveTo(oppMoves[i]) == kingSq) return true
        }
        return false
    }

    /** 자살수(자신 궁 방치)를 제외한 완전 합법수 목록 */
    fun legalMoves(pos: Position, side: Int): IntArray {
        val copy = pos.copy()
        val sq = copy.sq
        val raw = IntArray(192)
        val n = gen(copy, side, raw, false)
        val out = ArrayList<Int>(n)
        for (i in 0 until n) {
            val m = raw[i]
            val from = moveFrom(m)
            val to = moveTo(m)
            val moved = sq[from]
            val cap = sq[to]
            sq[to] = moved
            sq[from] = 0
            val illegal = isInCheck(copy, side)
            sq[from] = moved
            sq[to] = cap
            if (!illegal) out.add(m)
        }
        return out.toIntArray()
    }
}

data class CandidateMove(
    val rank: Int,          // 1 = 1순위(빨강), 2 = 2순위(주황)
    val move: Int,          // (from shl 7) or to
    val from: Int,
    val to: Int,
    val isPass: Boolean,
    val scoreCp: Int,       // 센티폰 기준 평가값 (+100 = 1점 우세)
    val mateIn: Int?,       // 외통수까지 수 (양수=승, 음수=패)
    val depth: Int,
    val uci: String,
    val proGames: Int = 0,  // 한국 프로 9단 기보 등장 횟수
    val proWinRate: Int = 0 // 프로 기보 승률(%)
) {
    fun formattedScore(): String {
        if (mateIn != null) {
            return if (mateIn > 0) "외통+${mateIn}" else "외통${mateIn}"
        }
        return "%+.1f".format(scoreCp / 100.0)
    }
}

class SearchResult(val move: Int, val score: Int, val depth: Int)

/**
 * 초고수 레벨 하이브리드 장기 엔진:
 * 1) 한국 프로 9단 기보 2,435국 포진 북(ProBook) +
 * 2) Fairy-Stockfish(janggimodern + janggi-9991472750de.nnue 신경망, Multi-PV 탐색) +
 * 3) 동일수/동일국면 3회 반복 금지(banMoves) 완벽 필터링
 * (네이티브 미초기화 환경에서는 완전 합법수 검증이 적용된 내장 알파-베타 Multi-PV 폴백 사용)
 */
class Engine {
    fun searchTopMoves(
        position: Position,
        side: Int,
        timeMs: Long,
        topK: Int = 2,
        anchorFen: String? = null,
        uciHistory: List<String> = emptyList(),
        bannedUciMoves: Set<String> = emptySet(),
        maxDepth: Int = 0
    ): List<CandidateMove> {
        // 상대 궁이 이미 장군 상태라면 상대 차례(우리가 방금 장군을 부른 직후)이므로
        // 불법 FEN(상대 궁을 잡을 수 있는 국면)을 엔진에 보내지 않는다.
        if (MoveGen.isInCheck(position, -side)) {
            return emptyList()
        }

        val legalMoves = MoveGen.legalMoves(position, side)
        if (legalMoves.isEmpty()) {
            return emptyList()
        }

        // 모든 합법수가 금지되는 경우(예: 외길 장군 회피)에는 금지 목록을 해제해 합법 회피수를 반드시 추천한다.
        val hasUnbannedLegal = legalMoves.any {
            JanggiFen.screenMoveToUci(moveFrom(it), moveTo(it), position.bottom) !in bannedUciMoves
        }
        val effectiveBanned = if (hasUnbannedLegal) bannedUciMoves else emptySet()

        val proEntries = ProBook.lookup(position, side)
            .filter { it.uci !in effectiveBanned }
        val proByUci = proEntries.associateBy { it.uci }

        val directFen = JanggiFen.toFen(position.sq, position.bottom, side)
        if (FairyStockfish.isReady()) {
            val multiPv = if (proEntries.isNotEmpty()) max(topK, 3) else max(1, topK)
            val useHistory = anchorFen != null && uciHistory.isNotEmpty()
            val firstFen = if (useHistory) anchorFen!! else directFen
            val firstHist = if (useHistory) uciHistory else emptyList()

            val nativeLines = FairyStockfish.search(
                fen = firstFen,
                historyMoves = firstHist,
                banMoves = effectiveBanned,
                multiPv = multiPv,
                moveTimeMs = timeMs.toInt(),
                maxDepth = maxDepth
            )
            if (nativeLines.isNotEmpty()) {
                val ranked = rankWithProBook(position, side, nativeLines, proByUci, effectiveBanned, topK)
                if (ranked.isNotEmpty()) return ranked
            }

            // 히스토리 기반 탐색이 비었거나 현재 국면 합법수와 어긋난 경우, 깨끗한 직접 FEN으로 한 번 더 탐색
            if (useHistory) {
                val retryLines = FairyStockfish.search(
                    fen = directFen,
                    historyMoves = emptyList(),
                    banMoves = effectiveBanned,
                    multiPv = multiPv,
                    moveTimeMs = max(600L, timeMs / 2).toInt(),
                    maxDepth = maxDepth
                )
                if (retryLines.isNotEmpty()) {
                    val ranked = rankWithProBook(position, side, retryLines, proByUci, effectiveBanned, topK)
                    if (ranked.isNotEmpty()) return ranked
                }
            }
        }

        val fallback = fallbackSearchTopMoves(position, side, timeMs, topK, proByUci, effectiveBanned, maxDepth)
        if (fallback.isNotEmpty()) return fallback

        // 최후 안전장치: 합법수가 존재하면 절대 빈 목록을 반환하지 않는다.
        return legalMoves.take(topK).mapIndexed { idx, m ->
            val f = moveFrom(m); val t = moveTo(m)
            CandidateMove(
                rank = idx + 1, move = m, from = f, to = t, isPass = false,
                scoreCp = 0, mateIn = null, depth = 1,
                uci = JanggiFen.screenMoveToUci(f, t, position.bottom)
            )
        }
    }

    /** 하위 호환용 단일 최선수 반환 */
    fun search(position: Position, side: Int, timeMs: Long, maxDepth: Int = 7): SearchResult? {
        val top = searchTopMoves(position, side, timeMs, topK = 1, maxDepth = if (FairyStockfish.isReady()) 0 else maxDepth)
        val best = top.firstOrNull() ?: return null
        return SearchResult(best.move, best.scoreCp / 10, best.depth)
    }

    private fun rankWithProBook(
        pos: Position,
        side: Int,
        nativeLines: List<NativePv>,
        proByUci: Map<String, ProBookEntry>,
        bannedUci: Set<String>,
        topK: Int
    ): List<CandidateMove> {
        val inCheck = MoveGen.isInCheck(pos, side)
        val legalSet = MoveGen.legalMoves(pos, side).toHashSet()
        data class RawCand(
            val from: Int,
            val to: Int,
            val isPass: Boolean,
            val scoreCp: Int,
            val mateIn: Int?,
            val depth: Int,
            val uci: String,
            val pro: ProBookEntry?,
            val rankScore: Double
        )

        val bestNnueCp = nativeLines.first().scoreCp
        val cands = ArrayList<RawCand>(nativeLines.size)
        val seenMoves = HashSet<Int>()

        for (nl in nativeLines) {
            if (nl.firstMoveUci in bannedUci) continue
            val pair = JanggiFen.uciToScreenMove(nl.firstMoveUci, pos.bottom) ?: continue
            val (from, to) = pair
            val isPass = (from == to)
            if (isPass && inCheck) continue
            val mv = makeMove(from, to)
            if (!isPass && mv !in legalSet) continue
            if (!seenMoves.add(mv)) continue

            val pro = proByUci[nl.firstMoveUci]
            // 장군 상황이 아니고, NNUE 검증 결과 1위 대비 30cp 이내이며 프로 기보(2국 이상 또는 승률 55%+)로 검증된 수에만 가산점
            val proBonus = if (!inCheck && pro != null && (pro.games >= 2 || pro.winRatePct >= 55) &&
                nl.mateIn == null && (bestNnueCp - nl.scoreCp) <= 30
            ) {
                minOf(32.0, kotlin.math.ln(pro.games.toDouble() + 1.0) * 7.5) + (pro.winRatePct - 50) * 0.28
            } else 0.0
            // 한수 쉼(pass)은 확실한 점수 우세 종반이 아니면 후순위 처리
            val passPenalty = if (isPass && nl.scoreCp < 150) -120.0 else 0.0
            cands.add(
                RawCand(
                    from = from,
                    to = to,
                    isPass = isPass,
                    scoreCp = nl.scoreCp,
                    mateIn = nl.mateIn,
                    depth = nl.depth,
                    uci = nl.firstMoveUci,
                    pro = pro,
                    rankScore = nl.scoreCp + proBonus + passPenalty
                )
            )
        }

        // NNUE 결과가 모두 탈락해 비었을 때만 프로 기보 합법수를 보완(미검증 가짜 점수 삽입 금지)
        if (cands.isEmpty()) {
            for ((uci, pro) in proByUci.entries.sortedByDescending { it.value.games }) {
                if (cands.size >= topK) break
                if (uci in bannedUci) continue
                val pair = JanggiFen.uciToScreenMove(uci, pos.bottom) ?: continue
                val mv = makeMove(pair.first, pair.second)
                if (mv in legalSet && seenMoves.add(mv)) {
                    cands.add(
                        RawCand(
                            from = pair.first,
                            to = pair.second,
                            isPass = false,
                            scoreCp = bestNnueCp - 15,
                            mateIn = null,
                            depth = nativeLines.first().depth,
                            uci = uci,
                            pro = pro,
                            rankScore = (bestNnueCp - 15).toDouble()
                        )
                    )
                }
            }
        }

        return cands.sortedByDescending { it.rankScore }
            .take(topK)
            .mapIndexed { idx, rc ->
                CandidateMove(
                    rank = idx + 1,
                    move = makeMove(rc.from, rc.to),
                    from = rc.from,
                    to = rc.to,
                    isPass = rc.isPass,
                    scoreCp = rc.scoreCp,
                    mateIn = rc.mateIn,
                    depth = rc.depth,
                    uci = rc.uci,
                    proGames = rc.pro?.games ?: 0,
                    proWinRate = rc.pro?.winRatePct ?: 0
                )
            }
    }

    // ---------------- 내장 폴백 알파-베타 (합법수 + 반복수 제외 + Multi-PV) ----------------
    private val INF = 1_000_000
    private val MATE = 30_000
    private val VAL = intArrayOf(0, 0, 300, 320, 520, 1300, 720, 210)

    private fun fallbackSearchTopMoves(
        position: Position,
        side: Int,
        timeMs: Long,
        topK: Int,
        proByUci: Map<String, ProBookEntry>,
        bannedUci: Set<String>,
        maxDepthArg: Int
    ): List<CandidateMove> {
        val pos = position.copy()
        val sq = pos.sq
        val legal = MoveGen.legalMoves(pos, side).filter {
            JanggiFen.screenMoveToUci(moveFrom(it), moveTo(it), pos.bottom) !in bannedUci
        }
        if (legal.isEmpty()) return emptyList()

        val maxD = if (maxDepthArg > 0) maxDepthArg else 6
        val deadline = System.currentTimeMillis() + timeMs
        val bufs = Array(48) { IntArray(192) }
        val scs = Array(48) { IntArray(192) }
        var nodes = 0L
        var aborted = false

        fun eval(s: Int): Int {
            var total = if (s == HAN) 150 else -150 // 한 1.5점 덤 반영
            for (idx in 0 until 90) {
                val p = sq[idx]
                if (p == 0) continue
                val ps = sideOf(p)
                val t = abs(p)
                var v = VAL[t]
                val r = idx / 9
                val c = idx % 9
                val centerBonus = (4 - abs(c - 4)) * 8
                if (t == PP) {
                    val adv = if (ps == pos.bottom) 6 - r else r - 3
                    v += max(0, adv) * 35 + centerBonus
                } else if (t == PH || t == PC || t == PR) {
                    v += centerBonus
                }
                total += if (ps == s) v else -v
            }
            return total
        }

        fun order(buf: IntArray, sc: IntArray, n: Int) {
            for (i in 0 until n) {
                val m = buf[i]
                val cap = sq[moveTo(m)]
                sc[i] = if (cap == 0) 0 else VAL[abs(cap)] * 10 - VAL[abs(sq[moveFrom(m)])] + 5000
            }
            for (i in 1 until n) {
                val m = buf[i]; val s = sc[i]
                var j = i - 1
                while (j >= 0 && sc[j] < s) { buf[j + 1] = buf[j]; sc[j + 1] = sc[j]; j-- }
                buf[j + 1] = m; sc[j + 1] = s
            }
        }

        fun quiesce(alpha0: Int, beta: Int, s: Int, ply: Int, qd: Int): Int {
            val stand = eval(s)
            if (qd >= 4 || ply >= 44) return stand
            if (stand >= beta) return stand
            var alpha = max(alpha0, stand)
            val buf = bufs[ply]
            val n = MoveGen.gen(pos, s, buf, true)
            order(buf, scs[ply], n)
            for (i in 0 until n) {
                val m = buf[i]
                val f = moveFrom(m); val t = moveTo(m)
                val cap = sq[t]
                if (abs(cap) == PK) return MATE - ply * 10
                sq[t] = sq[f]; sq[f] = 0
                val v = -quiesce(-beta, -alpha, -s, ply + 1, qd + 1)
                sq[f] = sq[t]; sq[t] = cap
                if (aborted) return 0
                if (v >= beta) return v
                if (v > alpha) alpha = v
            }
            return alpha
        }

        fun nega(depth: Int, alpha0: Int, beta: Int, s: Int, ply: Int): Int {
            if (aborted) return 0
            if ((++nodes and 2047L) == 0L && System.currentTimeMillis() > deadline) { aborted = true; return 0 }
            if (depth <= 0) return quiesce(alpha0, beta, s, ply, 0)
            val buf = bufs[ply]
            val n = MoveGen.gen(pos, s, buf, false)
            if (n == 0) return eval(s)
            order(buf, scs[ply], n)
            var alpha = alpha0
            var best = -INF
            var legalCount = 0
            for (i in 0 until n) {
                val m = buf[i]
                val f = moveFrom(m); val t = moveTo(m)
                val moved = sq[f]; val cap = sq[t]
                if (abs(cap) == PK) return MATE - ply * 10
                sq[t] = moved; sq[f] = 0
                if (MoveGen.isInCheck(pos, s)) {
                    sq[f] = moved; sq[t] = cap
                    continue
                }
                legalCount++
                val v = -nega(depth - 1, -beta, -alpha, -s, ply + 1)
                sq[f] = moved; sq[t] = cap
                if (aborted) return 0
                if (v > best) best = v
                if (best > alpha) alpha = best
                if (alpha >= beta) break
            }
            return if (legalCount == 0) -MATE + ply * 10 else best
        }

        var scored = legal.map { it to 0 }
        var doneDepth = 1
        for (d in 1..maxD) {
            val iter = ArrayList<Pair<Int, Int>>(legal.size)
            for ((m, _) in scored) {
                val f = moveFrom(m); val t = moveTo(m)
                val moved = sq[f]; val cap = sq[t]
                val uci = JanggiFen.screenMoveToUci(f, t, pos.bottom)
                val proBonus = proByUci[uci]?.let { minOf(45, it.games / 4 + 10) } ?: 0
                sq[t] = moved; sq[f] = 0
                val s = -nega(d - 1, -INF, INF, -side, 1) + proBonus
                sq[f] = moved; sq[t] = cap
                if (aborted) break
                iter.add(m to s)
            }
            if (aborted && iter.size < minOf(topK, legal.size)) break
            if (!aborted) {
                scored = iter.sortedByDescending { it.second }
                doneDepth = d
            }
        }
        return scored.take(topK).mapIndexed { idx, (m, sc) ->
            val f = moveFrom(m); val t = moveTo(m)
            val uci = JanggiFen.screenMoveToUci(f, t, pos.bottom)
            val pro = proByUci[uci]
            CandidateMove(
                rank = idx + 1,
                move = m,
                from = f,
                to = t,
                isPass = false,
                scoreCp = sc,
                mateIn = if (abs(sc) >= MATE - 500) (if (sc > 0) 1 else -1) else null,
                depth = doneDepth,
                uci = uci,
                proGames = pro?.games ?: 0,
                proWinRate = pro?.winRatePct ?: 0
            )
        }
    }
}
