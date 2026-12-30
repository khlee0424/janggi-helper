package com.example.janggi

import android.content.Context
import android.os.Process
import com.example.janggi.core.CandidateMove
import com.example.janggi.core.Engine
import com.example.janggi.core.FairyStockfish
import com.example.janggi.core.PIECE_NAMES
import com.example.janggi.core.ProBook
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * 서비스들이 공유하는 단일 엔진 런타임.
 * - 배경 스레드 우선순위(THREAD_PRIORITY_BACKGROUND)와 최대 4코어 제한으로 SystemServer/SurfaceFlinger/게임 UI 기아 방지.
 * - 유계 큐 + 이전 대기 탐색 제거(submitSearch)로 큐/클로저 메모리 누수 차단.
 */
internal object EngineRuntime {
    private const val NNUE_ASSET = "janggi-9991472750de.nnue"
    private const val BOOK_ASSET = "pro_book.txt"

    private val queue = LinkedBlockingQueue<Runnable>(16)
    private val exec = ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        queue,
        { r ->
            Thread({
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                r.run()
            }, "janggi-engine").apply {
                isDaemon = true
            }
        },
        ThreadPoolExecutor.DiscardOldestPolicy()
    )
    private val searchQueueLock = Any()
    private var pendingSearchTask: Runnable? = null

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

    /** 대기 중인 이전 수읽기 태스크를 제거하고 최신 태스크만 실행한다 */
    fun submitSearch(block: () -> Unit) {
        val task = object : Runnable {
            override fun run() {
                synchronized(searchQueueLock) {
                    if (pendingSearchTask === this) pendingSearchTask = null
                }
                block()
            }
        }
        synchronized(searchQueueLock) {
            pendingSearchTask?.let { queue.remove(it) }
            pendingSearchTask = task
        }
        try {
            exec.execute(task)
        } catch (_: Throwable) {
            synchronized(searchQueueLock) {
                if (pendingSearchTask === task) pendingSearchTask = null
            }
        }
    }

    fun cancelPendingSearches() {
        synchronized(searchQueueLock) {
            pendingSearchTask?.let { queue.remove(it) }
            pendingSearchTask = null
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
                // Android 시스템/SurfaceFlinger/게임 UI용 코어를 남기기 위해 최대 4코어 · 256MB 해시(약 2,500만 엔트리) 사용
                val cores = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
                FairyStockfish.init(nnueFile.absolutePath, threads = cores, hashMb = 256)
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

    fun buildVisuals(
        board: IntArray,
        topMoves: List<CandidateMove>,
        stageTag: String = ""
    ): List<MoveVisual> =
        topMoves.map { cand ->
            val rankName = if (cand.rank == 1) "1순위" else "2순위"
            val moveDesc = if (cand.isPass) {
                "한수 쉼"
            } else {
                val pName = PIECE_NAMES[abs(board[cand.from])]
                val cap = if (board[cand.to] != 0) "(잡기:${PIECE_NAMES[abs(board[cand.to])]})" else ""
                "$pName ${coord(cand.from)}→${coord(cand.to)}$cap"
            }
            val meta = when {
                cand.proGames > 0 -> "프로기보 ${cand.proGames}국 · ${cand.depth}수"
                stageTag.isNotEmpty() -> "$stageTag ${cand.depth}수읽기"
                else -> "${cand.depth}수읽기"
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
