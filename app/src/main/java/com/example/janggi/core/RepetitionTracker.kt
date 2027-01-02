package com.example.janggi.core

/**
 * 실시간 캡처 국면 변화 추적 및 동일수/동일국면 3회 반복 금지 판정기.
 *
 * - @Synchronized 로 janggi-work 스레드와 janggi-engine 스레드(Pondering) 간 동시 접근을 안전하게 보호한다.
 * - 상대방 '한수쉼'으로 보드는 같고 차례만 바뀐 경우에도 UCI 패스 수(<king><king>)를 기록해 반복수 체인을 유지한다.
 * - previewAfterOpponentMove() 로 실제 상태를 변경하지 않고 예상 응수 이후의 반복 금지수를 사전 계산한다.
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
    private var lastObservedTurn: Int = 0
    private val uciMoves = ArrayList<String>()
    private val boardSnapshots = ArrayList<IntArray>()
    private val moveCounts = HashMap<String, Int>()

    @Synchronized
    fun reset() {
        bottomSide = 0
        lastBoard = null
        anchorBoard = null
        lastObservedTurn = 0
        uciMoves.clear()
        boardSnapshots.clear()
        moveCounts.clear()
    }

    /**
     * 새 확정 보드(now)를 반영하고 현재 차례 추정값·히스토리·반복 금지수 목록을 반환한다.
     */
    @Synchronized
    fun observe(now: IntArray, bottom: Int, targetSide: Int = bottom, currentTurn: Int = 0): StateSnapshot {
        val prev = lastBoard
        if (prev == null || bottom != bottomSide || totalPieces(now) > totalPieces(prev)) {
            val initTurn = if (currentTurn != 0) currentTurn else if (Vision.isInitial32(now)) CHO else 0
            startAnchor(now, bottom, if (initTurn != 0) initTurn else targetSide)
            lastObservedTurn = if (initTurn != 0) initTurn else targetSide
            return buildSnapshot(now, bottom, targetSide, initTurn)
        }
        if (now.contentEquals(prev)) {
            if (currentTurn != 0 && lastObservedTurn != 0 && currentTurn != lastObservedTurn) {
                // 동일 보드에서 차례만 전환됨 => 상대(또는 직전 차례)의 '한수쉼' 반영
                val passerSide = -currentTurn
                val expectedMover = if (uciMoves.size % 2 == 0) anchorTurn else -anchorTurn
                val kingIdx = now.indexOfFirst { it == PK * passerSide }
                if (anchorBoard != null && expectedMover == passerSide && kingIdx >= 0 &&
                    !MoveGen.isInCheck(Position(now, bottom), passerSide)
                ) {
                    uciMoves.add(JanggiFen.screenMoveToUci(kingIdx, kingIdx, bottom))
                    boardSnapshots.add(now.copyOf())
                    if (uciMoves.size > 240) {
                        anchorBoard = now.copyOf()
                        anchorTurn = currentTurn
                        uciMoves.clear()
                    }
                    trimHistory()
                } else {
                    anchorBoard = now.copyOf()
                    anchorTurn = currentTurn
                    uciMoves.clear()
                }
                lastObservedTurn = currentTurn
            } else if (currentTurn != 0 && lastObservedTurn == 0) {
                lastObservedTurn = currentTurn
            }
            return buildSnapshot(now, bottom, targetSide, currentTurn)
        }

        val prevCount = totalPieces(prev)
        val nowCount = totalPieces(now)
        val diff = deduceTransition(prev, now)
        when {
            diff == null -> {
                val t = if (currentTurn != 0) currentTurn else targetSide
                startAnchor(now, bottom, t)
                lastObservedTurn = t
                return buildSnapshot(now, bottom, targetSide, currentTurn)
            }
            diff.captureOccurred || nowCount < prevCount -> {
                val nextTurn = if (currentTurn != 0) currentTurn else -diff.lastMover
                startAnchor(now, bottom, nextTurn)
                lastObservedTurn = nextTurn
                return buildSnapshot(now, bottom, targetSide, nextTurn)
            }
            else -> {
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
                    lastObservedTurn = if (currentTurn != 0) currentTurn else nextTurn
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
                lastObservedTurn = if (currentTurn != 0) currentTurn else nextTurn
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

    /**
     * Pondering 전용 읽기 전용 미리보기: 실제 내부 상태를 변경하지 않고,
     * 상대가 oppFrom -> oppTo 를 두었다고 가정했을 때 내 차례의 StateSnapshot 을 반환한다.
     */
    @Synchronized
    fun previewAfterOpponentMove(
        oppBoard: IntArray,
        predBoard: IntArray,
        oppFrom: Int,
        oppTo: Int,
        bottom: Int,
        mySide: Int
    ): StateSnapshot {
        val isPass = (oppFrom == oppTo)
        val isCapture = !isPass && oppBoard[oppTo] != 0
        if (isCapture) {
            return StateSnapshot(
                anchorFen = JanggiFen.toFen(predBoard, bottom, mySide),
                uciHistory = emptyList(),
                bannedUciMoves = emptySet(),
                inferredTurn = mySide
            )
        }
        val oppMoveKey = if (isPass) null else "${oppBoard[oppFrom]}:${oppFrom}->${oppTo}"
        val banned = computeBannedMovesInternal(
            board = predBoard,
            bottom = bottom,
            targetSide = mySide,
            extraMoveKey = oppMoveKey,
            extraBoard = if (isPass) null else predBoard
        )
        val expectedTurnBefore = if (uciMoves.size % 2 == 0) anchorTurn else -anchorTurn
        val canExtendHistory = anchorBoard != null &&
            lastBoard != null &&
            lastBoard!!.contentEquals(oppBoard) &&
            expectedTurnBefore == -mySide &&
            uciMoves.size < 240

        return if (canExtendHistory) {
            val oppUci = JanggiFen.screenMoveToUci(oppFrom, oppTo, bottom)
            StateSnapshot(
                anchorFen = JanggiFen.toFen(anchorBoard!!, bottom, anchorTurn),
                uciHistory = uciMoves.toList() + oppUci,
                bannedUciMoves = banned,
                inferredTurn = mySide
            )
        } else {
            StateSnapshot(
                anchorFen = JanggiFen.toFen(predBoard, bottom, mySide),
                uciHistory = emptyList(),
                bannedUciMoves = banned,
                inferredTurn = mySide
            )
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
    @Synchronized
    fun computeBannedMoves(board: IntArray, bottom: Int, targetSide: Int): Set<String> =
        computeBannedMovesInternal(board, bottom, targetSide, extraMoveKey = null, extraBoard = null)

    private fun computeBannedMovesInternal(
        board: IntArray,
        bottom: Int,
        targetSide: Int,
        extraMoveKey: String?,
        extraBoard: IntArray?
    ): Set<String> {
        val banned = HashSet<String>()
        val pos = Position(board.copyOf(), bottom)
        val legal = MoveGen.legalMoves(pos, targetSide)
        for (m in legal) {
            val from = moveFrom(m)
            val to = moveTo(m)
            if (board[to] != 0) continue
            val piece = board[from]
            val moveKey = "${piece}:${from}->${to}"
            val playedTimes = (moveCounts[moveKey] ?: 0) + (if (moveKey == extraMoveKey) 1 else 0)

            val next = board.copyOf()
            next[to] = piece
            next[from] = 0
            var sameBoardCount = boardSnapshots.count { it.contentEquals(next) }
            if (extraBoard != null && extraBoard.contentEquals(next)) sameBoardCount++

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
        lastObservedTurn = turn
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
        val banned = computeBannedMovesInternal(now, bottom, targetSide, null, null)
        val expectedTurnAfterHistory = if (uciMoves.size % 2 == 0) anchorTurn else -anchorTurn
        val anchorFen: String
        val hist: List<String>
        if (anchorBoard != null && expectedTurnAfterHistory == targetSide && !oppInCheck) {
            anchorFen = JanggiFen.toFen(anchorBoard!!, bottom, anchorTurn)
            hist = uciMoves.toList()
        } else {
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
        if (vacated.size == 1 && changedDest.size == 1) {
            val from = vacated[0]
            val to = changedDest[0]
            if (prev[from] == now[to]) {
                val cap = prev[to] != 0
                return Transition(listOf(from to to), sideOf(now[to]), cap)
            }
        }
        if (vacated.size == 2 && changedDest.size == 2) {
            val f0 = vacated[0]; val f1 = vacated[1]
            val t0 = changedDest[0]; val t1 = changedDest[1]
            if (prev[t0] == 0 && prev[t1] == 0 && sideOf(prev[f0]) != sideOf(prev[f1])) {
                val pairA = prev[f0] == now[t0] && prev[f1] == now[t1]
                val pairB = prev[f0] == now[t1] && prev[f1] == now[t0]
                if (pairA || pairB) {
                    val m0 = if (pairA) f0 to t0 else f0 to t1
                    val m1 = if (pairA) f1 to t1 else f1 to t0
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
