package com.example.janggi.core

import org.junit.Assert.*
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

class CoreTest {
    companion object {
        private const val SCRATCH =
            "/home/antigravity/.gemini/jetski/brain/v1/default/jetski_remote_agents_3p_devbox/fa056381-a800-4737-8d43-c5c240795c65/scratch"

        @JvmStatic
        @BeforeClass
        fun setupNative() {
            ProBook.ensureLoaded()
            val hostSo = "$SCRATCH/host_lib/libfairystockfish.so"
            val nnue = "/home/antigravity/JanggiHelper/app/src/main/assets/janggi-9991472750de.nnue"
            if (File(hostSo).exists() && File(nnue).exists()) {
                val ok = FairyStockfish.init(nnue, threads = 2, hashMb = 32, explicitLibPath = hostSo)
                println("Native FairyStockfish NNUE initialized: $ok")
            }
        }
    }

    private fun frame(name: String): Frame {
        val io = Class.forName("javax.imageio.ImageIO")
        val img = io.getMethod("read", java.io.InputStream::class.java).invoke(null, javaClass.getResourceAsStream("/$name"))
        val cls = img.javaClass
        val w = cls.getMethod("getWidth").invoke(img) as Int
        val h = cls.getMethod("getHeight").invoke(img) as Int
        val px = IntArray(w * h)
        cls.getMethod("getRGB", Int::class.java, Int::class.java, Int::class.java, Int::class.java, IntArray::class.java, Int::class.java, Int::class.java)
            .invoke(img, 0, 0, w, h, px, 0, w)
        return ArrayFrame(w, h, px)
    }

    @Test fun gridDetected() {
        val (g, err) = Vision.detectGrid(frame("start.jpg"))
        assertNotNull(err, g)
        println("GRID ${g!!.x0} ${g.y0} ${g.dx} ${g.dy}")
        assertEquals(27f, g.x0, 2f); assertEquals(177f, g.y0, 2f)
        assertEquals(59.5f, g.dx, 1f); assertEquals(52.7f, g.dy, 1f)
    }

    private fun recog(name: String): Recognition {
        val f = frame(name)
        val (g, err) = Vision.detectGrid(f)
        assertNotNull("$name: $err", g)
        val (r, rf) = Vision.recognize(f, GridInfo(f.width, f.height, g!!, Vision.RF))
        println("RECOG $name rf=$rf total=${r.totalDist} err=${r.err}")
        return r
    }

    @Test fun recognizeInitialAnyScale() {
        val exp = Layouts.initial("EHEH", "EHEH", HAN)
        for (n in listOf("start.jpg", "start_mid.jpg", "start_big.jpg")) {
            val r = recog(n)
            assertNotNull("$n: ${r.err}", r.board)
            assertArrayEquals(n, exp, r.board)
            assertEquals(HAN, r.bottom)
        }
    }

    @Test fun recognizeSyntheticMiddlegame() {
        val f0 = frame("start.jpg")
        val g = Vision.detectGrid(f0).first!!
        val w = f0.width; val h = f0.height
        val px = IntArray(w * h) { f0.pixel(it % w, it / w) }
        fun copy(sr: Int, sc: Int, dr: Int, dc: Int) {
            val hw = (g.dx / 2).toInt() - 1; val hh = (g.dy / 2).toInt() - 1
            for (y in -hh..hh) for (x in -hw..hw)
                px[(g.cy(dr).toInt() + y) * w + g.cx(dc).toInt() + x] = f0.pixel(g.cx(sc).toInt() + x, g.cy(sr).toInt() + y)
        }
        fun clear(r: Int, c: Int) = copy(5, 2, r, c)
        fun move(sr: Int, sc: Int, dr: Int, dc: Int) { copy(sr, sc, dr, dc); clear(sr, sc) }
        val exp = Layouts.initial("EHEH", "EHEH", HAN)
        fun emove(sr: Int, sc: Int, dr: Int, dc: Int) { exp[dr * 9 + dc] = exp[sr * 9 + sc]; exp[sr * 9 + sc] = 0 }
        move(7, 1, 4, 1); emove(7, 1, 4, 1)
        move(3, 4, 4, 4); emove(3, 4, 4, 4)
        move(9, 0, 5, 0); emove(9, 0, 5, 0)
        clear(0, 3); exp[0 * 9 + 3] = 0
        clear(6, 2); exp[6 * 9 + 2] = 0
        clear(0, 8); exp[0 * 9 + 8] = 0
        val f = ArrayFrame(w, h, px)
        val (g2, err) = Vision.detectGrid(f)
        assertNotNull(err, g2)
        val (r, _) = Vision.recognize(f, GridInfo(w, h, g2!!, Vision.RF))
        assertNotNull(r.err, r.board)
        assertArrayEquals(exp, r.board)
    }

    @Test fun nonBoardScreenRejected() {
        val w = 300; val h = 600
        val f = ArrayFrame(w, h, IntArray(w * h) { 0xFF202020.toInt() })
        assertNull(Vision.detectGrid(f).first)
    }

    @Test fun boardPresentOnlyOnJanggiBoard() {
        for (n in listOf("start.jpg", "start_mid.jpg", "start_big.jpg")) {
            val f = frame(n)
            val g = Vision.detectGrid(f).first!!
            assertTrue("$n should be a board", Vision.boardPresent(f, g))
            // 같은 격자 위치라도 화면이 다른 앱(어두운/단색)으로 바뀌면 장기판이 아님
            val gray = ArrayFrame(f.width, f.height, IntArray(f.width * f.height) { 0xFF303030.toInt() })
            assertFalse("$n gray screen must not be a board", Vision.boardPresent(gray, g))
            val white = ArrayFrame(f.width, f.height, IntArray(f.width * f.height) { 0xFFFFFFFF.toInt() })
            assertFalse(Vision.boardPresent(white, g))
        }
    }

    @Test fun proBookLoadedAndMatchesSetups() {
        assertTrue("ProBook should contain >5000 positions", ProBook.size() > 5000)
        // 초 하단 및 한 하단(180도 회전) 모두 동일하게 프로 9단 포진 북 조회 가능 검증
        val posChoBottom = Position(Layouts.initial("EHEH", "EHEH", CHO), CHO)
        val entriesCho = ProBook.lookup(posChoBottom, CHO)
        assertTrue("ProBook must have opening moves for CHO", entriesCho.isNotEmpty())
        println("ProBook CHO opening moves: $entriesCho")

        val posHanBottom = Position(Layouts.initial("EHEH", "EHEH", HAN), HAN)
        // 초가 첫 수(병 진격: 화면상 (3,8)->(3,7))를 둔 뒤 한의 응수 프로 기보 조회
        posHanBottom.sq[3 * 9 + 7] = posHanBottom.sq[3 * 9 + 8]
        posHanBottom.sq[3 * 9 + 8] = 0
        val entriesHan = ProBook.lookup(posHanBottom, HAN)
        assertTrue("ProBook must have opening replies for HAN", entriesHan.isNotEmpty())
        println("ProBook HAN opening replies: $entriesHan")
    }

    @Test fun nativeNnueAndTop2Recommendations() {
        assertTrue("Native Fairy-Stockfish NNUE must be ready", FairyStockfish.isReady())
        val p = Position(Layouts.initial("EHEH", "EHEH", CHO), CHO)
        val top2 = Engine().searchTopMoves(p, CHO, timeMs = 1200, topK = 2)
        assertEquals("Must return 1순위 and 2순위", 2, top2.size)
        assertEquals(1, top2[0].rank)
        assertEquals(2, top2[1].rank)
        assertNotEquals("1순위 and 2순위 must be distinct moves", top2[0].move, top2[1].move)
        println("Opening Top1(Red): ${top2[0]} | Top2(Orange): ${top2[1]}")
        assertTrue("Opening depth with NNUE should be >= 10", top2[0].depth >= 10)
        assertTrue("Opening Top1 should match Korean Pro 9-dan book", top2[0].proGames > 0)
    }

    @Test fun engineTakesHangingRookAndChecksEvasion() {
        val p = Position(IntArray(90), HAN)
        p.sq[8 * 9 + 4] = -PK; p.sq[1 * 9 + 4] = PK
        p.sq[9 * 9 + 0] = -PR; p.sq[5 * 9 + 0] = PR
        val top2 = Engine().searchTopMoves(p, HAN, timeMs = 600, topK = 2)
        assertTrue(top2.size >= 2)
        assertEquals(9 * 9, top2[0].from)
        assertEquals(5 * 9, top2[0].to)

        // 장군 방어 검증: 한 궁(8,4)이 초 차(4,4)에게 정면 장군을 당한 상태에서 1·2순위 모두 장군을 해소해야 함
        val chk = Position(IntArray(90), HAN)
        chk.sq[8 * 9 + 4] = -PK
        chk.sq[9 * 9 + 3] = -PA
        chk.sq[1 * 9 + 4] = PK
        chk.sq[4 * 9 + 4] = PR
        val evasions = Engine().searchTopMoves(chk, HAN, timeMs = 500, topK = 2)
        assertTrue(evasions.isNotEmpty())
        for (cand in evasions) {
            val after = chk.copy()
            after.sq[cand.to] = after.sq[cand.from]
            after.sq[cand.from] = 0
            assertFalse("Recommended move $cand must not leave king in check", MoveGen.isInCheck(after, HAN))
        }
    }

    @Test fun repetitionTrackerPreventsThirdRepeatedMove() {
        val tracker = RepetitionTracker()
        val b = IntArray(90)
        // 한(하단): 궁(8,4), 차(9,0) | 초(상단): 궁(1,4), 차(5,0) -> 한 차가 초 차를 잡는 게 최선이지만,
        // 만약 한 차가 (9,0)<->(9,1), 초 궁이 (1,4)<->(1,3) 을 2회 왕복했다고 가정하면 3회째 (9,0)->(9,1)은 금지되어야 함
        b[8 * 9 + 4] = -PK
        b[9 * 9 + 0] = -PR
        b[1 * 9 + 4] = PK
        b[0 * 9 + 8] = PR

        fun step(from: Int, to: Int) {
            b[to] = b[from]; b[from] = 0
        }

        // 초기 기준점 캡처
        tracker.observe(b, HAN, HAN)
        // 1회차 왕복
        step(9 * 9 + 0, 9 * 9 + 1); tracker.observe(b, HAN, HAN)
        step(1 * 9 + 4, 1 * 9 + 3); tracker.observe(b, HAN, HAN)
        step(9 * 9 + 1, 9 * 9 + 0); tracker.observe(b, HAN, HAN)
        step(1 * 9 + 3, 1 * 9 + 4); tracker.observe(b, HAN, HAN)
        // 2회차 왕복
        step(9 * 9 + 0, 9 * 9 + 1); tracker.observe(b, HAN, HAN)
        step(1 * 9 + 4, 1 * 9 + 3); tracker.observe(b, HAN, HAN)
        step(9 * 9 + 1, 9 * 9 + 0); tracker.observe(b, HAN, HAN)
        step(1 * 9 + 3, 1 * 9 + 4)
        val snap = tracker.observe(b, HAN, HAN)

        val forbiddenUci = JanggiFen.screenMoveToUci(9 * 9 + 0, 9 * 9 + 1, HAN)
        println("Banned moves after 2 repeats: ${snap.bannedUciMoves} (expecting $forbiddenUci)")
        assertTrue("3rd repetition move must be in bannedUciMoves", forbiddenUci in snap.bannedUciMoves)

        val recs = Engine().searchTopMoves(
            Position(b.copyOf(), HAN),
            side = HAN,
            timeMs = 600,
            topK = 2,
            anchorFen = snap.anchorFen,
            uciHistory = snap.uciHistory,
            bannedUciMoves = snap.bannedUciMoves
        )
        assertEquals(2, recs.size)
        for (r in recs) {
            assertNotEquals("Engine must NOT recommend banned repeated move", forbiddenUci, r.uci)
        }
        println("Non-repeating Top2 recommendations: $recs")
    }
}
