package com.example.janggi.core

import kotlin.math.abs

/**
 * 실시간 캡처 국면 변화 추적 및 동일수/동일국면 3회 반복 금지(모노몹 장기 규칙) 판정기.
 *
 * - 대국 중간부터 캡처가 시작되어도 그 시점을 기준점(anchorFen)으로 삼아 이후 기물 이동을 역추적한다.
 * - 포획(잡기)이 발생하면 불가역 변화이므로 반복 기록을 리셋한다.
 * - 모노몹 장기 규칙("동일한 수를 2회 반복하였습니다. 동일한 수를 3회 이상 반복할 수 없습니다"):
 *   1) 가역(비포획) 구간에서 동일한 기물 이동(piece, from -> to)을 이미 2회 둔 경우 3회째 금지
 *   2) 해당 수를 두었을 때 도달하는 보드 상태가 가역 구간에서 이미 2회 이상 등장한 경우(3회 동형 반복) 금지
 */
class RepetitionTracker {
    data class StateSnapshot(
        val anchorFen: String,
        val uciHistory: List<String>,
        val bannedUciMoves: Set<String>,
        val inferredTurn: Int
    )

    private var bottomSide: Int = 0
    private var lastBoard: IntArray? = null
    private var anchorBoard: IntArray? = null
    private var anchorTurn: Int = CHO
    private val uciMoves = ArrayList<String>()
    private val boardSnapshots = ArrayList<IntArray>()
    private val moveCounts = HashMap<String, Int>()

    fun reset() {
        bottomSide = 0
        lastBoard = null
        anchorBoard = null
        uciMoves.clear()
        boardSnapshots.clear()
        moveCounts.clear()
    }

    /**
     * 새 확정 보드(now)를 반영하고 현재 차례 추정값·히스토리·반복 금지수 목록을 반환한다.
     * targetSide: 추천수를 계산할 진영(일반적으로 내 진영 bottom)
     * currentTurn: 광원/장군 등으로 판별한 실제 현재 차례(0이면 자동 추정)
     */
    fun observe(now: IntArray, bottom: Int, targetSide: Int = bottom, currentTurn: Int = 0): StateSnapshot {
        val prev = lastBoard
        if (prev == null || bottom != bottomSide || totalPieces(now) > totalPieces(prev)) {
            // 첫 캡처이거나 진영 변경 또는 새 대국 시작(기물 수 증가)
            val initTurn = if (currentTurn != 0) currentTurn else if (Vision.isInitial32(now)) CHO else 0
            startAnchor(now, bottom, if (initTurn != 0) initTurn else targetSide)
            return buildSnapshot(now, bottom, targetSide, initTurn)
        }
        if (now.contentEquals(prev)) {
            return buildSnapshot(now, bottom, targetSide, currentTurn)
        }

        val prevCount = totalPieces(prev)
        val nowCount = totalPieces(now)
        val diff = deduceTransition(prev, now)
        when {
            diff == null -> {
                // 3수 이상 건너뛰었거나 무르기 등: 현재 시점을 새 기준점으로 재설정
                startAnchor(now, bottom, if (currentTurn != 0) currentTurn else targetSide)
                return buildSnapshot(now, bottom, targetSide, currentTurn)
            }
            diff.captureOccurred || nowCount < prevCount -> {
                // 기물 포획 발생 -> 불가역 변화이므로 반복 카운트 초기화
                val nextTurn = if (currentTurn != 0) currentTurn else -diff.lastMover
                startAnchor(now, bottom, nextTurn)
                return buildSnapshot(now, bottom, targetSide, nextTurn)
            }
            else -> {
                // 비포획 가역 이동(1수 또는 빠른 응수 포함 2수) 기록 누적
                // 단, 한수 쉼·프레임 누락 등으로 차례/합법성 사슬이 끊어지면 새 기준점으로 안전하게 재설정한다.
                var cur = prev.copyOf()
                var chainValid = anchorBoard != null
                if (chainValid) {
                    var ply = uciMoves.size
                    for (step in diff.steps) {
                        val expectedMover = if (ply % 2 == 0) anchorTurn else -anchorTurn
                        val piece = cur[step.first]
                        if (piece == 0 || sideOf(piece) != expectedMover) {
                            chainValid = false
                            break
                        }
                        val legal = MoveGen.legalMoves(Position(cur, bottom), expectedMover)
                        if (makeMove(step.first, step.second) !in legal) {
                            chainValid = false
                            break
                        }
                        cur[step.second] = piece
                        cur[step.first] = 0
                        ply++
                    }
                }
                val nextTurn = -diff.lastMover
                if (!chainValid) {
                    // 이동 횟수/국면 히스토리는 유지하되 엔진에 넘길 anchorFen 만 현재 시점으로 재설정
                    cur = prev.copyOf()
                    for (step in diff.steps) {
                        val piece = cur[step.first]
                        val key = "${piece}:${step.first}->${step.second}"
                        moveCounts[key] = (moveCounts[key] ?: 0) + 1
                        cur[step.second] = piece
                        cur[step.first] = 0
                        boardSnapshots.add(cur.copyOf())
                    }
                    anchorBoard = now.copyOf()
                    anchorTurn = nextTurn
                    uciMoves.clear()
                    lastBoard = now.copyOf()
                    trimHistory()
                    return buildSnapshot(now, bottom, targetSide, nextTurn)
                }

                cur = prev.copyOf()
                for (step in diff.steps) {
                    val piece = cur[step.first]
                    val uci = JanggiFen.screenMoveToUci(step.first, step.second, bottom)
                    uciMoves.add(uci)
                    val key = "${piece}:${step.first}->${step.second}"
                    moveCounts[key] = (moveCounts[key] ?: 0) + 1
                    cur[step.second] = piece
                    cur[step.first] = 0
                    boardSnapshots.add(cur.copyOf())
                }
                lastBoard = now.copyOf()
                // 초장기전 메모리/히스토리 재실행 상한 보호
                if (uciMoves.size > 240) {
                    anchorBoard = now.copyOf()
                    anchorTurn = nextTurn
                    uciMoves.clear()
                }
                trimHistory()
                return buildSnapshot(now, bottom, targetSide, nextTurn)
            }
        }
    }

    private fun trimHistory() {
        if (boardSnapshots.size > 160) {
            boardSnapshots.subList(0, boardSnapshots.size - 160).clear()
        }
        if (moveCounts.size > 512) {
            moveCounts.clear()
        }
    }

    /** 특정 국면에서 targetSide가 두면 3회 반복 금지에 걸리는 UCI 수 집합을 계산 */
    fun computeBannedMoves(board: IntArray, bottom: Int, targetSide: Int): Set<String> {
        val banned = HashSet<String>()
        val pos = Position(board.copyOf(), bottom)
        val legal = MoveGen.legalMoves(pos, targetSide)
        for (m in legal) {
            val from = moveFrom(m)
            val to = moveTo(m)
            if (board[to] != 0) continue // 포획수는 반복수 금지에 해당하지 않음
            val piece = board[from]
            val moveKey = "${piece}:${from}->${to}"
            val playedTimes = moveCounts[moveKey] ?: 0

            val next = board.copyOf()
            next[to] = piece
            next[from] = 0
            val sameBoardCount = boardSnapshots.count { it.contentEquals(next) }

            // 이미 2회 같은 수를 반복했거나(3회째 금지), 동일 보드 국면이 이미 2회 등장한 경우(3회째 동형) 금지
            if (playedTimes >= 2 || sameBoardCount >= 2) {
                banned.add(JanggiFen.screenMoveToUci(from, to, bottom))
            }
        }
        return banned
    }

    private fun startAnchor(board: IntArray, bottom: Int, turn: Int) {
        bottomSide = bottom
        lastBoard = board.copyOf()
        anchorBoard = board.copyOf()
        anchorTurn = turn
        uciMoves.clear()
        boardSnapshots.clear()
        boardSnapshots.add(board.copyOf())
        moveCounts.clear()
    }

    private fun buildSnapshot(now: IntArray, bottom: Int, targetSide: Int, inferredTurn: Int): StateSnapshot {
        val pos = Position(now, bottom)
        val oppInCheck = MoveGen.isInCheck(pos, -targetSide)
        val myInCheck = MoveGen.isInCheck(pos, targetSide)
        val effectiveInferred = when {
            oppInCheck -> -targetSide
            myInCheck -> targetSide
            else -> inferredTurn
        }
        val banned = computeBannedMoves(now, bottom, targetSide)
        // anchorTurn에서 시작해 uciMoves 수만큼 진행했을 때 현재 차례가 targetSide와 맞는지 확인
        val expectedTurnAfterHistory = if (uciMoves.size % 2 == 0) anchorTurn else -anchorTurn
        val anchorFen: String
        val hist: List<String>
        if (anchorBoard != null && expectedTurnAfterHistory == targetSide && !oppInCheck) {
            anchorFen = JanggiFen.toFen(anchorBoard!!, bottom, anchorTurn)
            hist = uciMoves.toList()
        } else {
            // 중간에 상대 차례 상태에서 참고용 탐색을 돌리는 경우 현재 보드 FEN 직접 사용 (banMoves는 그대로 유지!)
            anchorFen = JanggiFen.toFen(now, bottom, targetSide)
            hist = emptyList()
        }
        return StateSnapshot(anchorFen, hist, banned, effectiveInferred)
    }

    private class Transition(
        val steps: List<Pair<Int, Int>>,
        val lastMover: Int,
        val captureOccurred: Boolean
    )

    private fun deduceTransition(prev: IntArray, now: IntArray): Transition? {
        val vacated = ArrayList<Int>(4)
        val changedDest = ArrayList<Int>(4)
        for (i in 0 until 90) {
            if (prev[i] == now[i]) continue
            if (now[i] == 0 && prev[i] != 0) vacated.add(i)
            else if (now[i] != 0) changedDest.add(i)
        }
        // 1) 일반적인 1수 이동 (비포획 또는 포획)
        if (vacated.size == 1 && changedDest.size == 1) {
            val from = vacated[0]
            val to = changedDest[0]
            if (prev[from] == now[to]) {
                val cap = prev[to] != 0
                return Transition(listOf(from to to), sideOf(now[to]), cap)
            }
        }
        // 2) 내가 둔 직후 AI가 빠르게 응수해 2수가 한 번에 바뀐 경우 (각 진영 1수씩 비포획 이동)
        if (vacated.size == 2 && changedDest.size == 2) {
            val f0 = vacated[0]; val f1 = vacated[1]
            val t0 = changedDest[0]; val t1 = changedDest[1]
            if (prev[t0] == 0 && prev[t1] == 0 && sideOf(prev[f0]) != sideOf(prev[f1])) {
                val pairA = prev[f0] == now[t0] && prev[f1] == now[t1]
                val pairB = prev[f0] == now[t1] && prev[f1] == now[t0]
                if (pairA || pairB) {
                    val m0 = if (pairA) f0 to t0 else f0 to t1
                    val m1 = if (pairA) f1 to t1 else f1 to t0
                    // 직전 차례(expectedTurn)가 먼저 둔 것으로 정렬
                    val curExpected = if (uciMoves.size % 2 == 0) anchorTurn else -anchorTurn
                    return if (sideOf(prev[m0.first]) == curExpected) {
                        Transition(listOf(m0, m1), sideOf(prev[m1.first]), false)
                    } else {
                        Transition(listOf(m1, m0), sideOf(prev[m0.first]), false)
                    }
                }
            }
        }
        return null
    }

    private fun totalPieces(sq: IntArray): Int {
        var c = 0
        for (v in sq) if (v != 0) c++
        return c
    }
}
