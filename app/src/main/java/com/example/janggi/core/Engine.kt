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
const val HAN = -1  // 한 (빨강)

val PIECE_NAMES = arrayOf("", "궁", "사", "상", "마", "차", "포", "졸·병")

fun sideOf(p: Int) = if (p > 0) 1 else -1

/** 보드: 화면 좌표(행 0 = 화면 맨 위, 열 0 = 왼쪽). 값 = 종류 * 진영(CHO=+1, HAN=-1). */
class Position(val sq: IntArray = IntArray(90), var bottom: Int = HAN) {
    fun copy() = Position(sq.copyOf(), bottom)
}

fun moveFrom(m: Int) = m shr 7
fun moveTo(m: Int) = m and 127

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
}

class SearchResult(val move: Int, val score: Int, val depth: Int)

/** 알파-베타 탐색 엔진 (자체 구현, 시간 제한 반복 심화) */
class Engine {
    private val INF = 1_000_000
    private val MATE = 100_000
    private val VAL = intArrayOf(0, 0, 30, 30, 50, 130, 70, 20)
    private val bufs = Array(64) { IntArray(160) }
    private val scs = Array(64) { IntArray(160) }
    private var nodes = 0L
    private var deadline = 0L
    private var aborted = false
    private lateinit var pos: Position
    private lateinit var sq: IntArray

    fun search(position: Position, side: Int, timeMs: Long, maxDepth: Int = 7): SearchResult? {
        pos = position.copy()
        sq = pos.sq
        deadline = System.currentTimeMillis() + timeMs
        aborted = false
        nodes = 0
        val root = IntArray(160)
        var n = MoveGen.gen(pos, side, root, false)
        if (n == 0) return null
        var best = root[0]
        var bestScore = -INF
        var doneDepth = 0
        for (depth in 1..maxDepth) {
            var iterBest = -1
            var iterScore = -INF
            var alpha = -INF
            // 이전 최선수를 먼저
            for (i in 0 until n) if (root[i] == best) { root[i] = root[0]; root[0] = best; break }
            for (i in 0 until n) {
                val m = root[i]
                val from = moveFrom(m); val to = moveTo(m)
                val cap = sq[to]
                val s: Int
                if (abs(cap) == PK) {
                    s = MATE
                } else {
                    sq[to] = sq[from]; sq[from] = 0
                    s = -nega(depth - 1, -INF, -alpha, -side, 1)
                    sq[from] = sq[to]; sq[to] = cap
                }
                if (aborted) break
                if (s > iterScore) { iterScore = s; iterBest = m }
                if (s > alpha) alpha = s
            }
            if (aborted) break
            best = iterBest; bestScore = iterScore; doneDepth = depth
            if (bestScore >= MATE - 100) break
        }
        return SearchResult(best, bestScore, doneDepth)
    }

    private fun nega(depth: Int, alpha0: Int, beta: Int, side: Int, ply: Int): Int {
        if (aborted) return 0
        if ((++nodes and 2047L) == 0L && System.currentTimeMillis() > deadline) { aborted = true; return 0 }
        if (depth <= 0) return quiesce(alpha0, beta, side, ply, 0)
        val buf = bufs[ply]
        val n = MoveGen.gen(pos, side, buf, false)
        if (n == 0) return eval(side)
        order(buf, scs[ply], n)
        var alpha = alpha0
        var best = -INF
        for (i in 0 until n) {
            val m = buf[i]
            val from = moveFrom(m); val to = moveTo(m)
            val cap = sq[to]
            if (abs(cap) == PK) return MATE - ply
            sq[to] = sq[from]; sq[from] = 0
            val s = -nega(depth - 1, -beta, -alpha, -side, ply + 1)
            sq[from] = sq[to]; sq[to] = cap
            if (aborted) return 0
            if (s > best) best = s
            if (best > alpha) alpha = best
            if (alpha >= beta) break
        }
        return best
    }

    private fun quiesce(alpha0: Int, beta: Int, side: Int, ply: Int, qd: Int): Int {
        val stand = eval(side)
        if (qd >= 4 || ply >= 60) return stand
        if (stand >= beta) return stand
        var alpha = max(alpha0, stand)
        val buf = bufs[ply]
        val n = MoveGen.gen(pos, side, buf, true)
        order(buf, scs[ply], n)
        for (i in 0 until n) {
            val m = buf[i]
            val from = moveFrom(m); val to = moveTo(m)
            val cap = sq[to]
            if (abs(cap) == PK) return MATE - ply
            sq[to] = sq[from]; sq[from] = 0
            val s = -quiesce(-beta, -alpha, -side, ply + 1, qd + 1)
            sq[from] = sq[to]; sq[to] = cap
            if (aborted) return 0
            if (s >= beta) return s
            if (s > alpha) alpha = s
        }
        return alpha
    }

    private fun order(buf: IntArray, sc: IntArray, n: Int) {
        for (i in 0 until n) {
            val m = buf[i]
            val cap = sq[moveTo(m)]
            sc[i] = if (cap == 0) 0 else VAL[abs(cap)] * 10 - VAL[abs(sq[moveFrom(m)])] + 1000
        }
        // 삽입 정렬 (내림차순)
        for (i in 1 until n) {
            val m = buf[i]; val s = sc[i]
            var j = i - 1
            while (j >= 0 && sc[j] < s) { buf[j + 1] = buf[j]; sc[j + 1] = sc[j]; j-- }
            buf[j + 1] = m; sc[j + 1] = s
        }
    }

    private fun eval(side: Int): Int {
        var total = 0
        for (idx in 0 until 90) {
            val p = sq[idx]
            if (p == 0) continue
            val s = sideOf(p)
            val t = abs(p)
            var v = VAL[t]
            if (t == PP) {
                val r = idx / 9
                val adv = if (s == pos.bottom) 6 - r else r - 3
                v += max(0, adv) * 4
            }
            total += if (s == side) v else -v
        }
        return total
    }
}
