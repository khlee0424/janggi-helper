package com.example.janggi.core

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import kotlin.math.abs

/**
 * 화면 보드(Position) <-> Fairy-Stockfish 표준 장기 FEN / UCI 좌표 변환기.
 *
 * Fairy-Stockfish 장기(janggi / janggimodern) 규칙:
 * - 대문자(K,A,B,N,R,C,P) = 초(CHO, 선공 'w'), 표준 보드 하단(rank 1..4, canonical row 6..9)
 * - 소문자(k,a,b,n,r,c,p) = 한(HAN, 후공 'b'), 표준 보드 상단(rank 10..7, canonical row 0..3)
 *   주의: 상(PE)은 'B'/'b', 마(PH)는 'N'/'n', 사(PA)는 'A'/'a' 를 사용한다.
 * - 화면 하단이 한(bottom == HAN)인 경우 보드가 180도 회전된 상태이므로
 *   화면 (r, c) <-> 표준 (9 - r, 8 - c) 로 변환하여 좌우 포진(왼귀마/오른귀마) 대칭까지 보존한다.
 */
object JanggiFen {
    private val UCI_MOVE_RE = Regex("^([a-i])(10|[1-9])([a-i])(10|[1-9])$")

    private fun pieceChar(p: Int): Char {
        val ch = when (abs(p)) {
            PK -> 'K'
            PA -> 'A'
            PE -> 'B'
            PH -> 'N'
            PR -> 'R'
            PC -> 'C'
            PP -> 'P'
            else -> '?'
        }
        return if (p > 0) ch else ch.lowercaseChar()
    }

    /** 화면 인덱스(0..89) -> 표준 보드 인덱스(0..89, 초 하단 기준) */
    fun screenToCanonical(idx: Int, bottom: Int): Int {
        val r = idx / 9
        val c = idx % 9
        return if (bottom == CHO) idx else (9 - r) * 9 + (8 - c)
    }

    /** 표준 보드 인덱스(0..89, 초 하단 기준) -> 화면 인덱스(0..89) */
    fun canonicalToScreen(cIdx: Int, bottom: Int): Int {
        val cr = cIdx / 9
        val cc = cIdx % 9
        return if (bottom == CHO) cIdx else (9 - cr) * 9 + (8 - cc)
    }

    /** 화면 인덱스(from, to) -> Fairy-Stockfish UCI 이동 문자열 (예: "h1g3", "a10a9") */
    fun screenMoveToUci(fromScreen: Int, toScreen: Int, bottom: Int): String {
        val cf = screenToCanonical(fromScreen, bottom)
        val ct = screenToCanonical(toScreen, bottom)
        return squareToUci(cf) + squareToUci(ct)
    }

    fun squareToUci(canonicalIdx: Int): String {
        val cr = canonicalIdx / 9
        val cc = canonicalIdx % 9
        val file = 'a' + cc
        val rank = 10 - cr
        return "$file$rank"
    }

    /** Fairy-Stockfish UCI 이동 문자열 -> 화면 (from, to) 인덱스 쌍. 파싱 실패 시 null */
    fun uciToScreenMove(uci: String, bottom: Int): Pair<Int, Int>? {
        val m = UCI_MOVE_RE.matchEntire(uci.trim()) ?: return null
        val f1 = m.groupValues[1][0] - 'a'
        val r1 = 10 - m.groupValues[2].toInt()
        val f2 = m.groupValues[3][0] - 'a'
        val r2 = 10 - m.groupValues[4].toInt()
        if (r1 !in 0..9 || r2 !in 0..9) return null
        val s1 = canonicalToScreen(r1 * 9 + f1, bottom)
        val s2 = canonicalToScreen(r2 * 9 + f2, bottom)
        return Pair(s1, s2)
    }

    /** 보드 부분만 추출한 FEN ("rnba1abnr/4k4/...") — ProBook 조회 키로 사용 */
    fun toBoardFen(sq: IntArray, bottom: Int): String {
        val sb = StringBuilder(96)
        for (cr in 0..9) {
            if (cr > 0) sb.append('/')
            var empty = 0
            for (cc in 0..8) {
                val sIdx = canonicalToScreen(cr * 9 + cc, bottom)
                val p = sq[sIdx]
                if (p == 0) {
                    empty++
                } else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    sb.append(pieceChar(p))
                }
            }
            if (empty > 0) sb.append(empty)
        }
        return sb.toString()
    }

    /** 전체 FEN ("<board> <w|b> - - 0 1") */
    fun toFen(sq: IntArray, bottom: Int, sideToMove: Int): String {
        val sideChar = if (sideToMove == CHO) 'w' else 'b'
        return "${toBoardFen(sq, bottom)} $sideChar - - 0 1"
    }
}

data class ProBookEntry(
    val uci: String,
    val games: Int,
    val winRatePct: Int
)

/**
 * 대한장기협회 프로 기보(명인전·국수전·KBS장기왕전·왕중왕전 등 2,435국)에서 구축한 프로 9단 포진 북.
 */
object ProBook {
    @Volatile
    private var table: Map<String, List<ProBookEntry>>? = null

    fun ensureLoaded(openStream: (() -> InputStream?)? = null) {
        if (table != null) return
        synchronized(this) {
            if (table != null) return
            val stream = openStream?.invoke()
                ?: ProBook::class.java.getResourceAsStream("/pro_book.txt")
            if (stream == null) {
                table = emptyMap()
                return
            }
            val map = HashMap<String, List<ProBookEntry>>(8192)
            stream.use { inp ->
                BufferedReader(InputStreamReader(inp, Charsets.UTF_8)).forEachLine { line ->
                    val tab = line.indexOf('\t')
                    if (tab <= 0) return@forEachLine
                    val key = line.substring(0, tab).trim()
                    val movesPart = line.substring(tab + 1).trim()
                    if (movesPart.isEmpty()) return@forEachLine
                    val entries = ArrayList<ProBookEntry>(4)
                    for (item in movesPart.split(',')) {
                        val parts = item.split(':')
                        if (parts.size == 3) {
                            val uci = parts[0]
                            val cnt = parts[1].toIntOrNull() ?: continue
                            val wr = parts[2].toIntOrNull() ?: continue
                            entries.add(ProBookEntry(uci, cnt, wr))
                        }
                    }
                    if (entries.isNotEmpty()) {
                        map[key] = entries
                    }
                }
            }
            table = map
        }
    }

    fun size(): Int {
        ensureLoaded()
        return table?.size ?: 0
    }

    /** 현재 국면에서 프로 기보 추천수 목록 반환 */
    fun lookup(pos: Position, sideToMove: Int): List<ProBookEntry> {
        ensureLoaded()
        val key = "${JanggiFen.toBoardFen(pos.sq, pos.bottom)} ${if (sideToMove == CHO) 'w' else 'b'}"
        return table?.get(key) ?: emptyList()
    }
}
