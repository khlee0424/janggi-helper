package com.example.janggi.core

import kotlin.math.abs

/** 닫을 수 있는 프레임 (MediaProjection Image 래퍼용) */
interface ClosableFrame : Frame {
    fun close()
}

/**
 * ImageReader 의 "가장 최근 프레임"을 보관한다.
 * 화면이 멈춰 있으면 새 프레임이 오지 않으므로, 일시정지 중에도 [drain]으로 계속 비워 줘야
 * 버퍼가 가득 차서 재개 시 오래된 화면을 보는 문제가 생기지 않는다.
 */
class FrameKeeper(private val acquire: () -> ClosableFrame?) {
    private var held: ClosableFrame? = null
    val hasFrame get() = held != null

    fun latest(): Frame? {
        val n = acquire()
        if (n != null) { held?.close(); held = n }
        return held
    }

    fun drain() { latest() }

    fun close() { held?.close(); held = null }
}

/**
 * 프레임 1장을 받아 "장기판 아님 / 일시 실패 / 확인 중 / 변화 없음 / 확정 국면"을 판정하는 순수 로직.
 * (안드로이드 의존성 없음 → 단위 테스트 가능)
 */
class FrameAnalyzer(
    var info: GridInfo? = null,
    private val onGridChanged: (GridInfo) -> Unit = {}
) {
    sealed class Result {
        object NotBoard : Result()
        object Transient : Result()
        class Pending(val boardChanged: Boolean) : Result()
        object Unchanged : Result()
        class Stable(val board: IntArray, val bottom: Int, val turn: Int) : Result()
    }

    private var fails = 0
    private var candidate: IntArray? = null
    private var candidateTurn = 0
    private var candidateCount = 0
    var stable: IntArray? = null
        private set
    var stableTurn: Int = 0
        private set
    private var lockedTurnBoard: IntArray? = null
    private var lockedTurn: Int = 0

    /** 오버레이가 그려진 동일 국면에서는 자체 렌더링 픽셀 간섭으로 차례가 뒤집히지 않도록 고정 */
    fun lockTurnForBoard(board: IntArray, turn: Int) {
        lockedTurnBoard = board.copyOf()
        lockedTurn = turn
    }

    fun clearTurnLock() {
        lockedTurnBoard = null
        lockedTurn = 0
    }

    /** 일시정지·재개·다시 인식·화면 전환 시: 확정 국면을 버려 다음 프레임에서 반드시 새로 수읽기 */
    fun resetState() {
        fails = 0; candidate = null; candidateTurn = 0; candidateCount = 0
        stable = null; stableTurn = 0
        lockedTurnBoard = null; lockedTurn = 0
    }

    fun resetAll() { resetState(); info = null }

    fun analyze(frame: Frame): Result {
        var gi = info?.takeIf { it.w == frame.width && it.h == frame.height }
        if (gi == null || !Vision.boardPresent(frame, gi.grid)) {
            val (g, _) = Vision.detectGrid(frame)
            if (g == null || !Vision.boardPresent(frame, g)) {
                resetState()
                return Result.NotBoard
            }
            if (gi == null || abs(g.x0 - gi.grid.x0) > 2f || abs(g.y0 - gi.grid.y0) > 2f || abs(g.dx - gi.grid.dx) > 1f) {
                resetState()
                gi = GridInfo(frame.width, frame.height, g, gi?.rf ?: Vision.RF)
                info = gi
                onGridChanged(gi)
            }
        }

        val (rec, rf) = Vision.recognize(frame, gi)
        val board = rec.board
        if (board == null) {
            candidate = null; candidateTurn = 0; candidateCount = 0
            fails++
            if (fails >= 4) { resetState(); info = null; return Result.NotBoard }
            return Result.Transient
        }
        fails = 0
        if (rf != gi.rf) {
            val ni = GridInfo(gi.w, gi.h, gi.grid, rf)
            info = ni
            onGridChanged(ni)
        }

        val locked = lockedTurnBoard
        val turn = if (locked != null && locked.contentEquals(board) && lockedTurn != 0) {
            lockedTurn
        } else {
            if (locked != null && !locked.contentEquals(board)) {
                lockedTurnBoard = null
                lockedTurn = 0
            }
            Vision.determineTurn(frame, gi.grid, board, rec.bottom, stable, stableTurn)
        }
        if (candidate != null && candidate!!.contentEquals(board) && candidateTurn == turn) {
            candidateCount++
        } else {
            candidate = board
            candidateTurn = turn
            candidateCount = 1
        }
        if (candidateCount < 2) {
            val changed = stable != null && (!stable!!.contentEquals(board) || stableTurn != turn)
            return Result.Pending(changed)
        }
        if (stable != null && stable!!.contentEquals(board) && stableTurn == turn) {
            return Result.Unchanged
        }
        stable = board
        stableTurn = turn
        return Result.Stable(board, rec.bottom, turn)
    }
}
