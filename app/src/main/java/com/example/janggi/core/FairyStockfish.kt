package com.example.janggi.core

import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class NativePv(
    val multiPv: Int,
    val depth: Int,
    val scoreCp: Int,
    val mateIn: Int?,
    val firstMoveUci: String,
    val pvUci: String
)

/**
 * Fairy-Stockfish (janggimodern + janggi-9991472750de.nnue) JNI 브리지.
 */
object FairyStockfish {
    private const val AT_NULL = 0L
    private const val AT_HWCAP = 16L
    private const val HWCAP_ASIMDDP = 1L shl 20

    @Volatile
    private var loaded = false

    @Volatile
    private var initialized = false

    private fun cpuSupportsDotProd(): Boolean {
        val auxvSupported = runCatching {
            val bytes = FileInputStream("/proc/self/auxv").use { it.readBytes() }
            if (bytes.size >= 16) {
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val maxEntries = minOf(128, bytes.size / 16)
                for (i in 0 until maxEntries) {
                    val type = buf.getLong(i * 16)
                    val value = buf.getLong(i * 16 + 8)
                    if (type == AT_NULL) break
                    if (type == AT_HWCAP) {
                        return@runCatching (value and HWCAP_ASIMDDP) != 0L
                    }
                }
            }
            null
        }.getOrNull()
        if (auxvSupported != null) return auxvSupported
        return runCatching { File("/proc/cpuinfo").readText().contains("asimddp") }.getOrDefault(false)
    }

    fun ensureLoaded(explicitLibPath: String? = null): Boolean {
        if (loaded) return true
        synchronized(this) {
            if (loaded) return true
            try {
                if (explicitLibPath != null && File(explicitLibPath).exists()) {
                    System.load(explicitLibPath)
                    loaded = true
                } else {
                    if (cpuSupportsDotProd()) {
                        try {
                            System.loadLibrary("fairystockfish_dotprod")
                            loaded = true
                        } catch (_: Throwable) {
                            // 미지원 기기/로딩 실패 시 범용 NEON 라이브러리로 폴백
                        }
                    }
                    if (!loaded) {
                        System.loadLibrary("fairystockfish")
                        loaded = true
                    }
                }
            } catch (_: Throwable) {
                loaded = false
            }
            return loaded
        }
    }

    fun init(nnuePath: String, threads: Int = 4, hashMb: Int = 64, explicitLibPath: String? = null): Boolean {
        if (!ensureLoaded(explicitLibPath)) return false
        synchronized(this) {
            val ok = nativeInit(nnuePath, threads, hashMb)
            initialized = ok
            return ok
        }
    }

    fun isReady(): Boolean = loaded && initialized

    fun newGame() {
        if (isReady()) nativeNewGame()
    }

    fun stop() {
        if (loaded) nativeStop()
    }

    fun search(
        fen: String,
        historyMoves: List<String> = emptyList(),
        banMoves: Collection<String> = emptyList(),
        multiPv: Int = 4,
        moveTimeMs: Int = 2000,
        maxDepth: Int = 0
    ): List<NativePv> {
        if (!isReady()) return emptyList()
        val raw = nativeSearch(
            fen,
            historyMoves.joinToString(" "),
            banMoves.joinToString(" "),
            multiPv,
            moveTimeMs,
            maxDepth
        )
        if (raw.isBlank()) return emptyList()
        val out = ArrayList<NativePv>(multiPv)
        for (line in raw.lines()) {
            if (line.isBlank()) continue
            val cols = line.split('\t')
            if (cols.size < 4) continue
            val mpv = cols[0].toIntOrNull() ?: continue
            val depth = cols[1].toIntOrNull() ?: 1
            val scoreParts = cols[2].trim().split(' ')
            var cp = 0
            var mate: Int? = null
            if (scoreParts.size >= 2) {
                val v = scoreParts[1].toIntOrNull() ?: 0
                if (scoreParts[0] == "mate") {
                    mate = v
                    cp = if (v >= 0) 30000 - v * 10 else -30000 - v * 10
                } else {
                    cp = v
                }
            }
            val firstMove = cols[3].trim()
            val pv = if (cols.size >= 5) cols[4].trim() else firstMove
            out.add(NativePv(mpv, depth, cp, mate, firstMove, pv))
        }
        return out.sortedBy { it.multiPv }
    }

    private external fun nativeInit(nnuePath: String, threads: Int, hashMb: Int): Boolean
    private external fun nativeNewGame()
    private external fun nativeStop()
    private external fun nativeSearch(
        fen: String,
        historyMoves: String,
        banMoves: String,
        multiPv: Int,
        moveTimeMs: Int,
        maxDepth: Int
    ): String
}
