package com.example.janggi

import android.content.Context
import com.example.janggi.core.CandidateMove
import com.example.janggi.core.Engine
import com.example.janggi.core.FairyStockfish
import com.example.janggi.core.PIECE_NAMES
import com.example.janggi.core.ProBook
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * CaptureService(수동)와 AutoCaptureAccessibilityService(자동)가 공유하는 단일 엔진 런타임.
 * 개별 서비스 종료 시 Executor를 닫지 않아 재시작/전환 시 RejectedExecutionException과 JNI 경쟁을 방지한다.
 */
internal object EngineRuntime {
    private const val NNUE_ASSET = "janggi-9991472750de.nnue"
    private const val BOOK_ASSET = "pro_book.txt"

    private val exec = Executors.newSingleThreadExecutor()
    val engine = Engine()

    @Volatile
    var initialized = false
        private set

    fun run(block: () -> Unit) {
        try {
            exec.execute(block)
        } catch (_: Throwable) {
        }
    }

    fun ensureInitialized(ctx: Context, onReady: () -> Unit) {
        val appCtx = ctx.applicationContext
        run {
            try {
                ProBook.ensureLoaded { appCtx.assets.open(BOOK_ASSET) }
                val nnueFile = File(appCtx.filesDir, NNUE_ASSET)
                if (!nnueFile.exists() || nnueFile.length() < 1_000_000L) {
                    appCtx.assets.open(NNUE_ASSET).use { inp ->
                        nnueFile.outputStream().use { out -> inp.copyTo(out) }
                    }
                }
                val cores = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
                FairyStockfish.init(nnueFile.absolutePath, threads = cores, hashMb = 128)
            } catch (_: Throwable) {
                // 실패 시 내장 합법수 Multi-PV 엔진 + 프로 포진 북으로 자동 폴백
            } finally {
                initialized = true
                onReady()
            }
        }
    }

    fun newGameAsync() = run {
        runCatching { FairyStockfish.newGame() }
    }

    fun buildVisuals(board: IntArray, topMoves: List<CandidateMove>): List<MoveVisual> =
        topMoves.map { cand ->
            val rankName = if (cand.rank == 1) "1순위" else "2순위"
            val moveDesc = if (cand.isPass) {
                "한수 쉼"
            } else {
                val pName = PIECE_NAMES[abs(board[cand.from])]
                val cap = if (board[cand.to] != 0) "(잡기:${PIECE_NAMES[abs(board[cand.to])]})" else ""
                "$pName ${coord(cand.from)}→${coord(cand.to)}$cap"
            }
            val meta = if (cand.proGames > 0) {
                "프로기보 ${cand.proGames}국"
            } else {
                "${cand.depth}수읽기"
            }
            val label = "$rankName: $moveDesc  ${cand.formattedScore()} [$meta]"
            MoveVisual(
                rank = cand.rank,
                from = cand.from,
                to = cand.to,
                isPass = cand.isPass,
                label = label
            )
        }

    /** 내 쪽 기준 좌표: 내 쪽에서 몇 번째 줄(1~10), 왼쪽에서 몇 번째 열(1~9) */
    fun coord(idx: Int) = "${10 - idx / 9}줄${idx % 9 + 1}열"
}
