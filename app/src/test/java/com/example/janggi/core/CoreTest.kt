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
        assertTrue("ProBook should contain >25000 positions, got ${ProBook.size()}", ProBook.size() > 25000)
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

    @Test fun checkEvasionsAllPieceTypesAndSingleForcedMove() {
        // 1) 상대 차·포·마·졸 장군 시 모두 합법적인 방어수를 반환해야 함 (한수 쉼 불가)
        val engine = Engine()
        // 포 장군: 초 포(3,4)가 졸(5,4)을 넘어 한 궁(8,4) 장군
        val cannonChk = Position(IntArray(90), HAN).apply {
            sq[8 * 9 + 4] = -PK; sq[1 * 9 + 4] = PK
            sq[3 * 9 + 4] = PC; sq[5 * 9 + 4] = PP
        }
        val cRes = engine.searchTopMoves(cannonChk, HAN, timeMs = 400, topK = 2)
        assertTrue("Cannon check must return evasions", cRes.isNotEmpty())
        for (c in cRes) {
            assertFalse("Cannot pass while in check", c.isPass)
            val after = cannonChk.copy().apply { sq[c.to] = sq[c.from]; sq[c.from] = 0 }
            assertFalse("Move $c must resolve cannon check", MoveGen.isInCheck(after, HAN))
        }

        // 2) 외길 장군 회피(합법수 단 1개)인데 그 수까지 반복금지 목록에 들어간 경우에도 반드시 그 회피수를 추천
        val singleEscape = Position(IntArray(90), HAN).apply {
            sq[8 * 9 + 4] = -PK; sq[1 * 9 + 4] = PK
            sq[7 * 9 + 4] = PR // 정면 차 장군
            sq[8 * 9 + 3] = PR // 왼쪽 차
            sq[8 * 9 + 5] = PR // 오른쪽 차 -> 유일한 회피수는 차 잡기 (8,4)->(7,4)
        }
        val legal = MoveGen.legalMoves(singleEscape, HAN)
        assertEquals("Expected exactly 1 legal check evasion", 1, legal.size)
        val onlyUci = JanggiFen.screenMoveToUci(moveFrom(legal[0]), moveTo(legal[0]), HAN)
        val forcedRes = engine.searchTopMoves(
            singleEscape, HAN, timeMs = 400, topK = 2,
            bannedUciMoves = setOf(onlyUci)
        )
        assertEquals("Must still return the only legal check evasion even if in ban set", 1, forcedRes.size)
        assertEquals(onlyUci, forcedRes[0].uci)
    }

    @Test fun brokenHistoryAndPassBeforeCheckRecoversCleanly() {
        val tracker = RepetitionTracker()
        val engine = Engine()
        val b = IntArray(90)
        b[8 * 9 + 4] = -PK; b[1 * 9 + 4] = PK
        b[9 * 9 + 0] = -PR; b[0 * 9 + 4] = PR
        b[7 * 9 + 1] = -PC

        // 초기 캡처 후, 초가 두 번 연속 이동(한이 한수 쉼 / 프레임 누락)해 장군을 부른 상황 시뮬레이션
        tracker.observe(b, HAN, HAN)
        b[0 * 9 + 4] = 0; b[2 * 9 + 4] = PR
        tracker.observe(b, HAN, HAN)
        // 한의 응수 없이 초가 다시 이동해 (5,4)에서 한 궁(8,4) 장군!
        b[2 * 9 + 4] = 0; b[5 * 9 + 4] = PR
        val snap = tracker.observe(b, HAN, HAN)
        assertEquals("When our king is in check, inferredTurn must be our side", HAN, snap.inferredTurn)

        // 심지어 잘못된 historyMoves가 직접 들어와도 직접 FEN 재시도로 반드시 장군 방어수를 찾아야 함
        val res = engine.searchTopMoves(
            Position(b.copyOf(), HAN), HAN, timeMs = 500, topK = 2,
            anchorFen = snap.anchorFen,
            uciHistory = listOf("a1a2", "invalidmove"),
            bannedUciMoves = snap.bannedUciMoves
        )
        assertTrue("Engine must recover from invalid history and solve check", res.isNotEmpty())
        for (c in res) {
            val after = Position(b.copyOf(), HAN).apply { sq[c.to] = sq[c.from]; sq[c.from] = 0 }
            assertFalse("Move $c must resolve check", MoveGen.isInCheck(after, HAN))
        }
    }

    @Test fun opponentInCheckAndCheckmateAndRepeatedInitDoNotBreakEngine() {
        val engine = Engine()
        // 1) 우리가 상대 궁에 장군을 부른 직후(상대 궁이 장군 상태): 불법 FEN을 네이티브에 보내지 않고 빈 목록 반환
        val oppInCheck = Position(IntArray(90), HAN).apply {
            sq[8 * 9 + 4] = -PK; sq[1 * 9 + 4] = PK
            sq[5 * 9 + 4] = -PR // 한 차가 초 궁(1,4)에 장군 중
        }
        assertTrue(MoveGen.isInCheck(oppInCheck, CHO))
        val skipped = engine.searchTopMoves(oppInCheck, HAN, timeMs = 300, topK = 2)
        assertTrue("Must not search illegal FEN where opponent king is in check", skipped.isEmpty())

        // 2) 외통(체크메이트, 합법수 0개) 후에도 크래시/정지 없이 다음 탐색이 정상 동작해야 함
        val mate = Position(IntArray(90), HAN).apply {
            sq[8 * 9 + 4] = -PK; sq[1 * 9 + 4] = PK
            sq[7 * 9 + 4] = PR; sq[8 * 9 + 3] = PR; sq[8 * 9 + 5] = PR; sq[9 * 9 + 4] = PR
        }
        assertTrue(engine.searchTopMoves(mate, HAN, timeMs = 300, topK = 2).isEmpty())

        // 3) 서비스 종료 후 같은 프로세스에서 재시작(FairyStockfish.init 반복 호출 + stop/newGame) 시 정상 복구
        val hostSo = "$SCRATCH/host_lib/libfairystockfish.so"
        val nnue = "/home/antigravity/JanggiHelper/app/src/main/assets/janggi-9991472750de.nnue"
        repeat(3) {
            FairyStockfish.stop()
            assertTrue(FairyStockfish.init(nnue, threads = 2, hashMb = 32, explicitLibPath = hostSo))
            FairyStockfish.newGame()
        }

        // 4) 위 모든 시나리오 이후에도 일반 장군 방어 수읽기가 즉시 정상 작동해야 함
        val chk = Position(IntArray(90), HAN).apply {
            sq[8 * 9 + 4] = -PK; sq[1 * 9 + 4] = PK; sq[4 * 9 + 4] = PR
        }
        val afterRestart = engine.searchTopMoves(chk, HAN, timeMs = 500, topK = 2)
        assertTrue("Engine must work normally after opponent-check, checkmate, and repeated init", afterRestart.isNotEmpty())
        for (c in afterRestart) {
            val next = chk.copy().apply { sq[c.to] = sq[c.from]; sq[c.from] = 0 }
            assertFalse(MoveGen.isInCheck(next, HAN))
        }
    }

    @Test fun recognizeGemAndGoldAndMixedSkinFullBoards() {
        val greenGem = frame("skin_green_gem.jpg") // 1024x419 (rows 0..3, CHO)
        val redGem = frame("skin_red_gem.jpg")     // 1024x510 (rows 0..4, HAN)
        val goldCho = frame("skin_gold_cho.jpg")   // 1024x508 (rows 0..4, CHO)

        // 1) 상단 에메랄드 보석 초(0..3행) + 빈 4행 + 하단 루비 보석 한(5..9행, 궁이 8행 궁성에 오도록 정방향 배치)
        run {
            val fullGem = buildStitchedFullGem()
            val w = fullGem.width; val h = fullGem.height
            val (g, err) = Vision.detectGrid(fullGem)
            assertNotNull("Gem full board detectGrid failed: $err", g)
            assertTrue("boardPresent must be true on gem board", Vision.boardPresent(fullGem, g!!))
            val (rec, rf) = Vision.recognize(fullGem, GridInfo(w, h, g, Vision.RF))
            assertNotNull("Gem full board recognize failed: ${rec.err}", rec.board)
            assertEquals("Bottom side must be HAN", HAN, rec.bottom)
            val b = rec.board!!
            assertEquals(PR, b[0 * 9 + 0]); assertEquals(PH, b[0 * 9 + 1]); assertEquals(PE, b[0 * 9 + 2])
            assertEquals(PA, b[0 * 9 + 3]); assertEquals(PK, b[1 * 9 + 4]); assertEquals(PC, b[2 * 9 + 1])
            assertEquals(PP, b[3 * 9 + 7])
            assertEquals(-PP, b[5 * 9 + 7]); assertEquals(-PR, b[7 * 9 + 0]); assertEquals(-PC, b[7 * 9 + 4])
            assertEquals(-PK, b[8 * 9 + 4]); assertEquals(-PE, b[9 * 9 + 2])
            println("GEM full board recognized 100%! rf=$rf dist=${rec.totalDist}")

            // 인식된 보석 기물 보드로 실제 수읽기까지 정상 동작 확인
            val moves = Engine().searchTopMoves(Position(b, rec.bottom), rec.bottom, timeMs = 400, topK = 2)
            assertTrue("Engine must recommend moves on gem board", moves.isNotEmpty())
        }

        // 2) 상단 루비 보석 한(5행) + 하단 황금 팔각 초(5행) = 서로 다른 스킨 혼용 전체 장기판!
        run {
            val w = redGem.width
            val padTop = 180; val padBot = 240
            val h = padTop + redGem.height + goldCho.height + padBot
            val px = IntArray(w * h) { 0xFF202020.toInt() }
            for (y in 0 until redGem.height) for (x in 0 until w) px[(padTop + y) * w + x] = redGem.pixel(x, y)
            for (y in 0 until goldCho.height) for (x in 0 until w) px[(padTop + redGem.height + y) * w + x] = goldCho.pixel(x, y)
            val mixed = ArrayFrame(w, h, px)
            val (g, err) = Vision.detectGrid(mixed)
            assertNotNull("Gold+Gem mixed board detectGrid failed: $err", g)
            assertTrue("boardPresent must be true on gold+gem board", Vision.boardPresent(mixed, g!!))
            val (rec, rf) = Vision.recognize(mixed, GridInfo(w, h, g, Vision.RF))
            assertNotNull("Gold+Gem mixed board recognize failed: ${rec.err}", rec.board)
            assertEquals("Bottom side must be CHO (gold)", CHO, rec.bottom)
            val b = rec.board!!
            // 상단(0..4행) 루비 보석 한 검증
            assertEquals(-PK, b[1 * 9 + 4]); assertEquals(-PR, b[2 * 9 + 0]); assertEquals(-PC, b[2 * 9 + 4])
            // 하단(5..9행) 황금 팔각 초 검증
            assertEquals(PP, b[5 * 9 + 3]); assertEquals(PR, b[5 * 9 + 5]); assertEquals(PE, b[6 * 9 + 5])
            assertEquals(PH, b[7 * 9 + 5]); assertEquals(PA, b[8 * 9 + 4]); assertEquals(PK, b[9 * 9 + 3])
            assertEquals(PC, b[9 * 9 + 4])
            println("GOLD+GEM mixed full board recognized 100%! rf=$rf dist=${rec.totalDist}")

            val moves = Engine().searchTopMoves(Position(b, rec.bottom), rec.bottom, timeMs = 400, topK = 2)
            assertTrue("Engine must recommend moves on gold+gem mixed board", moves.isNotEmpty())
        }
    }

    @Test fun antiInfiniteBugGuards() {
        // 1) 비정상 격자(dx=0, dy=0)가 들어와도 무한루프 없이 즉시 false 반환
        val f = frame("start.jpg")
        val badGrid = Grid(0f, 0f, 0f, 0f)
        assertFalse(Vision.boardPresent(f, badGrid))
        assertFalse(Vision.isPresent(f, badGrid, 0, 0))
        assertEquals(0, Vision.classifySkinAndSide(f, badGrid, 0, 0).second)

        // 2) 프레임 해상도가 바뀌어도 FrameAnalyzer 가 즉시 재검출
        val a = FrameAnalyzer()
        val small = frame("start.jpg")
        val big = frame("start_big.jpg")
        assertTrue(a.analyze(small) is FrameAnalyzer.Result.Pending)
        assertTrue(a.analyze(small) is FrameAnalyzer.Result.Stable)
        assertTrue(a.analyze(big) is FrameAnalyzer.Result.Pending)
        assertTrue(a.analyze(big) is FrameAnalyzer.Result.Stable)

        // 3) 초장기전(300수 비포획 반복)에서도 RepetitionTracker 가 메모리/히스토리 상한을 유지하며 정상 동작
        val tracker = RepetitionTracker()
        val b = IntArray(90)
        b[8 * 9 + 4] = -PK; b[1 * 9 + 4] = PK
        b[9 * 9 + 0] = -PR; b[0 * 9 + 8] = PR
        tracker.observe(b, HAN, HAN)
        var hr = 9; var hc = 0; var cr = 0; var cc = 8
        for (i in 0 until 150) {
            val nhc = if (hc == 0) 1 else 0
            b[hr * 9 + nhc] = b[hr * 9 + hc]; b[hr * 9 + hc] = 0; hc = nhc
            tracker.observe(b, HAN, HAN)
            val ncc = if (cc == 8) 7 else 8
            b[cr * 9 + ncc] = b[cr * 9 + cc]; b[cr * 9 + cc] = 0; cc = ncc
            val snap = tracker.observe(b, HAN, HAN)
            assertTrue("uciHistory must stay bounded", snap.uciHistory.size <= 242)
        }
    }

    private fun buildStitchedFullGem(): ArrayFrame {
        val greenGem = frame("skin_green_gem.jpg") // rows 0..3, row height ~101px
        val redGem = frame("skin_red_gem.jpg")     // rows 0..4, centers at y=50.5+r*101.2
        val w = greenGem.width
        val padTop = 180; val padBot = 240; val gapH = 90
        val bandH = 101
        val h = padTop + greenGem.height + gapH + bandH * 5 + padBot
        val px = IntArray(w * h) { 0xFF202020.toInt() }
        for (y in 0 until greenGem.height) for (x in 0 until w) px[(padTop + y) * w + x] = greenGem.pixel(x, y)
        for (y in 0 until gapH) {
            val isHLine = (y == 37 || y == 38)
            for (x in 0 until w) {
                px[(padTop + greenGem.height + y) * w + x] =
                    if (isHLine && x in 53..(w - 54)) 0xFF2B2214.toInt() else greenGem.pixel(x, 412)
            }
        }
        // 글자 방향은 정방향으로 유지하고 5개 행(0..4)을 역순 배치해 漢 궁을 실제 하단 궁성(8행)에 위치
        for (destRow in 0..4) {
            val srcRow = 4 - destRow
            val srcY0 = (srcRow * 101.2f).toInt()
            val dstY0 = padTop + greenGem.height + gapH + destRow * bandH
            for (dy in 0 until bandH) {
                val sy = (srcY0 + dy).coerceIn(0, redGem.height - 1)
                for (x in 0 until w) px[(dstY0 + dy) * w + x] = redGem.pixel(x, sy)
            }
        }
        return ArrayFrame(w, h, px)
    }

    private fun maskGlowHalo(src: Frame, g: Grid, r: Int, c: Int, woodColor: Int): ArrayFrame {
        val px = IntArray(src.width * src.height) { src.pixel(it % src.width, it / src.width) }
        val cell = minOf(g.dx, g.dy)
        val cx = g.cx(c); val cy = g.cy(r)
        val rOut = 0.62f * cell
        val x0 = (cx - rOut).toInt().coerceAtLeast(0)
        val x1 = (cx + rOut).toInt().coerceAtMost(src.width - 1)
        val y0 = (cy - rOut).toInt().coerceAtLeast(0)
        val y1 = (cy + rOut).toInt().coerceAtMost(src.height - 1)
        for (y in y0..y1) {
            for (x in x0..x1) {
                val p = px[y * src.width + x]
                if (Px.isGlow(p)) px[y * src.width + x] = woodColor
            }
        }
        return ArrayFrame(src.width, src.height, px)
    }

    @Test fun glowTurnDetectionAcrossSkinsAndInitial() {
        // 1) 사용자가 첨부한 실제 광원 기물 크롭(8ps6lg.jpg) 광원 점수 검증
        val glowCrop = frame("glow_piece.jpg")
        val cropCell = minOf(glowCrop.width, glowCrop.height) * 0.82f
        val cropGrid = Grid(glowCrop.width / 2f, glowCrop.height * 0.47f, cropCell, cropCell)
        val cropScore = Vision.pieceGlowScore(glowCrop, cropGrid, 0, 0)
        println("glow_piece.jpg halo score = $cropScore")
        assertTrue("glow_piece.jpg must have halo score > 0.20f, got $cropScore", cropScore > 0.20f)

        // 2) 초기 배치(광원 없음) -> detectLastMoverByGlow == 0, determineTurn == CHO (선공)
        val start = frame("start.jpg")
        val sg = Vision.detectGrid(start).first!!
        val sRec = Vision.recognize(start, GridInfo(start.width, start.height, sg, Vision.RF)).first
        assertNotNull(sRec.err, sRec.board)
        val sBoard = sRec.board!!
        assertEquals(0, Vision.detectLastMoverByGlow(start, sg, sBoard))
        assertEquals(CHO, Vision.determineTurn(start, sg, sBoard, sRec.bottom))

        // 3) 보석 스킨 전체 장기판: (3,7) 녹색 초 졸에 광원, (7,0) 빨강 한 차에 광원
        val fullGem = buildStitchedFullGem()
        val gg = Vision.detectGrid(fullGem).first!!
        val gRec = Vision.recognize(fullGem, GridInfo(fullGem.width, fullGem.height, gg, Vision.RF)).first
        assertNotNull(gRec.err, gRec.board)
        val gBoard = gRec.board!!
        val wood = 0xFFD1B667.toInt() // RGB(209,182,103) 일반 나무판

        // 초 졸(3,7) 광원만 남김 -> 마지막 수 CHO -> 다음 차례 HAN
        val onlyChoGlow = maskGlowHalo(fullGem, gg, 7, 0, wood)
        assertEquals(CHO, Vision.detectLastMoverByGlow(onlyChoGlow, gg, gBoard))
        assertEquals(HAN, Vision.determineTurn(onlyChoGlow, gg, gBoard, gRec.bottom))

        // 한 차(7,0) 광원만 남김 -> 마지막 수 HAN -> 다음 차례 CHO
        val onlyHanGlow = maskGlowHalo(fullGem, gg, 3, 7, wood)
        assertEquals(HAN, Vision.detectLastMoverByGlow(onlyHanGlow, gg, gBoard))
        assertEquals(CHO, Vision.determineTurn(onlyHanGlow, gg, gBoard, gRec.bottom))
    }

    @Test fun cannonPinAndCannonCheckNeverBlunderBlocker() {
        val engine = Engine()

        // 1) 직선 포 핀: 상대 초 포(0,4), 다리(3,4), 우리 한 차(7,4)=유일한 방어막, 우리 한 궁(8,4)
        //    (초 궁은 4열 밖 (1,3)에 배치해 실제 핀 성립!)
        //    (7,4)가 4열(col=4)을 벗어나는 수는 포 장군 자살수이므로 1·2순위 모두 절대 추천하면 안 됨!
        val rookPin = Position(IntArray(90), HAN).apply {
            sq[0 * 9 + 4] = PC   // 초 포
            sq[3 * 9 + 4] = PP   // 다리
            sq[7 * 9 + 4] = -PR  // 한 차 (유일 방어막)
            sq[8 * 9 + 4] = -PK  // 한 궁
            sq[1 * 9 + 3] = PK   // 초 궁 (4열 밖)
        }
        val rookPinMoves = engine.searchTopMoves(rookPin, HAN, timeMs = 500, topK = 2)
        assertTrue(rookPinMoves.isNotEmpty())
        for (cand in rookPinMoves) {
            if (cand.from == 7 * 9 + 4) {
                assertEquals("Pinned rook on (7,4) must stay on file 4", 4, cand.to % 9)
            }
            val after = rookPin.copy().apply { if (!cand.isPass) { sq[cand.to] = sq[cand.from]; sq[cand.from] = 0 } }
            assertFalse("Candidate $cand must not expose king to cannon check", MoveGen.isInCheck(after, HAN))
        }

        // 2) 포가 포를 막는 핀: 상대 초 포(0,4), 다리(3,4), 우리 한 포(7,4), 우리 한 궁(8,4)
        val cannonPin = Position(IntArray(90), HAN).apply {
            sq[0 * 9 + 4] = PC
            sq[3 * 9 + 4] = PP
            sq[7 * 9 + 4] = -PC
            sq[8 * 9 + 4] = -PK
            sq[1 * 9 + 3] = PK   // 초 궁 (4열 밖)
        }
        val cannonPinMoves = engine.searchTopMoves(cannonPin, HAN, timeMs = 500, topK = 2)
        assertTrue(cannonPinMoves.isNotEmpty())
        for (cand in cannonPinMoves) {
            if (cand.from == 7 * 9 + 4) {
                assertEquals("Pinned cannon on (7,4) must stay on file 4", 4, cand.to % 9)
            }
            val after = cannonPin.copy().apply { if (!cand.isPass) { sq[cand.to] = sq[cand.from]; sq[cand.from] = 0 } }
            assertFalse("Candidate $cand must not leave king in check", MoveGen.isInCheck(after, HAN))
        }

        // 3) 궁성 대각선 포 장군: 초 포(7,3), 다리 한 사(8,4), 한 궁(9,5)
        val diagChk = Position(IntArray(90), HAN).apply {
            sq[7 * 9 + 3] = PC
            sq[8 * 9 + 4] = -PA
            sq[9 * 9 + 5] = -PK
            sq[1 * 9 + 4] = PK
        }
        assertTrue("King at (9,5) must be in diagonal cannon check", MoveGen.isInCheck(diagChk, HAN))
        val dummyFrame = ArrayFrame(100, 100, IntArray(100 * 100) { 0xFFD1B667.toInt() })
        assertEquals("Turn must be HAN when HAN king is in cannon check", HAN,
            Vision.determineTurn(dummyFrame, Grid(0f, 0f, 10f, 10f), diagChk.sq, HAN))
        val diagEvasions = engine.searchTopMoves(diagChk, HAN, timeMs = 500, topK = 2)
        assertTrue("Diagonal cannon check must return evasions", diagEvasions.isNotEmpty())
        for (cand in diagEvasions) {
            assertFalse("Cannot pass while in diagonal cannon check", cand.isPass)
            val after = diagChk.copy().apply { sq[cand.to] = sq[cand.from]; sq[cand.from] = 0 }
            assertFalse("Move $cand must resolve diagonal cannon check", MoveGen.isInCheck(after, HAN))
        }

        // 4) 직선 포 장군: 초 포(2,4), 다리(5,4), 한 궁(8,4)
        val orthChk = Position(IntArray(90), HAN).apply {
            sq[2 * 9 + 4] = PC
            sq[5 * 9 + 4] = PP
            sq[8 * 9 + 4] = -PK
            sq[1 * 9 + 3] = PK
            sq[8 * 9 + 3] = -PA
        }
        assertTrue(MoveGen.isInCheck(orthChk, HAN))
        val orthEvasions = engine.searchTopMoves(orthChk, HAN, timeMs = 500, topK = 2)
        assertTrue(orthEvasions.isNotEmpty())
        for (cand in orthEvasions) {
            assertFalse(cand.isPass)
            val after = orthChk.copy().apply { sq[cand.to] = sq[cand.from]; sq[cand.from] = 0 }
            assertFalse("Move $cand must resolve orthogonal cannon check", MoveGen.isInCheck(after, HAN))
        }

        // 5) Vision.recognize 가 위험한 구 반지름(0.21f / 0.36f) 힌트가 들어와도 0.28f로 교정해 포->마 오인식을 차단
        val start = frame("start.jpg")
        val sg = Vision.detectGrid(start).first!!
        val expStart = Layouts.initial("EHEH", "EHEH", HAN)
        for (badHint in floatArrayOf(0.21f, 0.36f)) {
            val (r, chosenRf) = Vision.recognize(start, GridInfo(start.width, start.height, sg, badHint))
            assertNotNull("start.jpg with hint $badHint failed: ${r.err}", r.board)
            assertArrayEquals("Must not misrecognize any piece with stale hint $badHint", expStart, r.board)
            assertTrue("Chosen rf must stay in safe range 0.24..0.30, got $chosenRf", chosenRf in 0.24f..0.30f)
        }

        // 6) 보석판과 혼용판에서도 모든 안전 반지름에서 포/마 오인식 없이 100% 정확해야 함
        val fullGem = buildStitchedFullGem()
        val gg = Vision.detectGrid(fullGem).first!!
        val (gRec, gRf) = Vision.recognize(fullGem, GridInfo(fullGem.width, fullGem.height, gg, 0.36f))
        assertNotNull("fullGem with stale hint failed: ${gRec.err}", gRec.board)
        val gBoard = gRec.board!!
        assertEquals(PC, gBoard[2 * 9 + 1])
        assertEquals(PC, gBoard[2 * 9 + 7])
        assertEquals(-PC, gBoard[7 * 9 + 4])
        assertEquals(-PC, gBoard[7 * 9 + 7])
        assertTrue(gRf in 0.24f..0.30f)

        // 7) 혼용판(루비 한 + 황금 초)에서도 위험한 0.36f 힌트를 교정해 포/마 오인식 차단
        val redGem = frame("skin_red_gem.jpg")
        val goldCho = frame("skin_gold_cho.jpg")
        run {
            val w = redGem.width
            val padTop = 180; val padBot = 240
            val h = padTop + redGem.height + goldCho.height + padBot
            val px = IntArray(w * h) { 0xFF202020.toInt() }
            for (y in 0 until redGem.height) for (x in 0 until w) px[(padTop + y) * w + x] = redGem.pixel(x, y)
            for (y in 0 until goldCho.height) for (x in 0 until w) px[(padTop + redGem.height + y) * w + x] = goldCho.pixel(x, y)
            val mixed = ArrayFrame(w, h, px)
            val mg = Vision.detectGrid(mixed).first!!
            val (mRec, mRf) = Vision.recognize(mixed, GridInfo(w, h, mg, 0.36f))
            assertNotNull("mixed with stale hint failed: ${mRec.err}", mRec.board)
            val mBoard = mRec.board!!
            assertEquals(-PC, mBoard[2 * 9 + 4])
            assertEquals(-PC, mBoard[2 * 9 + 7])
            assertEquals(PC, mBoard[9 * 9 + 4])
            assertTrue(mRf in 0.24f..0.30f)
        }

        // 8) 비정상 기물 수(초 포 3개) 및 궁성 밖 사(PA) 배치 국면은 반드시 인식 거부해야 함
        fun copyCell(src: Frame, g: Grid, sr: Int, sc: Int, dr: Int, dc: Int): ArrayFrame {
            val px = IntArray(src.width * src.height) { src.pixel(it % src.width, it / src.width) }
            val hw = (g.dx / 2).toInt() - 1; val hh = (g.dy / 2).toInt() - 1
            for (y in -hh..hh) for (x in -hw..hw) {
                val sx = (g.cx(sc).toInt() + x).coerceIn(0, src.width - 1)
                val sy = (g.cy(sr).toInt() + y).coerceIn(0, src.height - 1)
                val dx = (g.cx(dc).toInt() + x).coerceIn(0, src.width - 1)
                val dy = (g.cy(dr).toInt() + y).coerceIn(0, src.height - 1)
                px[dy * src.width + dx] = src.pixel(sx, sy)
            }
            return ArrayFrame(src.width, src.height, px)
        }
        val threeCannons = copyCell(start, sg, 2, 1, 4, 4)
        assertNull("3 cannons for one side must be rejected",
            Vision.recognize(threeCannons, GridInfo(start.width, start.height, sg, Vision.RF)).first.board)
        val advisorOutsidePalace = copyCell(start, sg, 0, 3, 4, 4)
        assertNull("Advisor outside palace must be rejected",
            Vision.recognize(advisorOutsidePalace, GridInfo(start.width, start.height, sg, Vision.RF)).first.board)
    }

    @Test fun middlegamePassSuppressedAndSplitBeamReturnsTwoDistinctMoves() {
        val engine = Engine()
        // 기물 >14개인 중반 유리 국면(초 +1차/졸 등 우세): 한수 쉼(pass)을 절대 추천하지 않고 Split-Beam으로 서로 다른 2수를 반환해야 함
        val pos = Position(Layouts.initial("EHEH", "EHEH", CHO), CHO).apply {
            sq[0 * 9 + 8] = 0 // 상대 차 제거로 +13점 이상 유리
        }
        val moves = engine.searchTopMoves(pos, CHO, timeMs = 1200L, topK = 2, fastSeedOnly = false)
        assertEquals("Split-beam must return 2 top moves", 2, moves.size)
        assertNotEquals("Top 2 moves must be distinct", moves[0].uci, moves[1].uci)
        for (m in moves) {
            assertFalse("Middlegame must not recommend pass: $m", m.isPass)
        }

        val single = engine.searchSingleBest(pos, CHO, timeMs = 500L)
        assertNotNull("searchSingleBest must return a move", single)
        assertFalse("searchSingleBest must not pass in middlegame", single!!.isPass)
    }

    @Test fun bikjangDetectionAndAvoidance() {
        val posBikjang = Position(IntArray(90), HAN).apply {
            sq[1 * 9 + 4] = PK
            sq[8 * 9 + 4] = -PK
        }
        assertTrue("Facing kings with empty file must be bikjang", MoveGen.isBikjang(posBikjang))

        val posBlocked = posBikjang.copy().apply { sq[4 * 9 + 4] = PR }
        assertFalse("Blocked file is not bikjang", MoveGen.isBikjang(posBlocked))

        // 한(+차 우세)이 포진한 상태에서, 차가 4열 밖으로 빠지면 즉시 빅장이 되는 상황 검증
        val posCanAllow = Position(IntArray(90), HAN).apply {
            sq[1 * 9 + 4] = PK
            sq[8 * 9 + 4] = -PK
            sq[5 * 9 + 3] = -PR
        }
        assertTrue("Opening file 4 or leaving king on file 4 allows immediate bikjang", MoveGen.allowsImmediateBikjang(posCanAllow, CHO))
    }

    @Test fun proBookRejectsLowWinRateBonus() {
        val pos = Position(Layouts.initial("EHEH", "EHEH", CHO), CHO)
        val engine = Engine()
        // lowWinRate(30%) pro entry must not beat a higher-scored NNUE move
        val legal = MoveGen.legalMoves(pos, CHO)
        val uci0 = JanggiFen.screenMoveToUci(moveFrom(legal[0]), moveTo(legal[0]), pos.bottom)
        val uci1 = JanggiFen.screenMoveToUci(moveFrom(legal[1]), moveTo(legal[1]), pos.bottom)
        val method = Engine::class.java.getDeclaredMethod(
            "rankWithProBook",
            Position::class.java,
            Int::class.javaPrimitiveType,
            List::class.java,
            Map::class.java,
            Set::class.java,
            Int::class.javaPrimitiveType
        )
        method.isAccessible = true
        val nativeLines = listOf(
            NativePv(1, 14, 100, null, uci0, uci0),
            NativePv(2, 14, 98, null, uci1, uci1)
        )
        val proMap = mapOf(uci1 to ProBookEntry(uci1, games = 50, winRatePct = 30))
        @Suppress("UNCHECKED_CAST")
        val ranked = method.invoke(engine, pos, CHO, nativeLines, proMap, emptySet<String>(), 2) as List<CandidateMove>
        assertEquals("Low win-rate pro book move must never overtake higher NNUE move", uci0, ranked[0].uci)
    }

    @Test fun downsampled720pBoardRecognizedCleanly() {
        val big = frame("start_big.jpg")
        val tw = 720
        val th = ((big.height.toFloat() * tw / big.width).toInt()) and 1.inv()
        val px = IntArray(tw * th)
        for (y in 0 until th) {
            val sy = (y * big.height) / th
            for (x in 0 until tw) {
                val sx = (x * big.width) / tw
                px[y * tw + x] = big.pixel(sx, sy)
            }
        }
        val scaled = ArrayFrame(tw, th, px)
        val (g, err) = Vision.detectGrid(scaled)
        assertNotNull("720p grid detect failed: $err", g)
        val (rec, _) = Vision.recognize(scaled, GridInfo(tw, th, g!!, Vision.RF))
        assertNotNull("720p recognize failed: ${rec.err}", rec.board)
        assertArrayEquals(Layouts.initial("EHEH", "EHEH", HAN), rec.board)
    }

    @Test fun corruptedGridInfoParseReturnsNull() {
        assertNull(GridInfo.parse("1080,1920,NaN,100,80,80,0.28"))
        assertNull(GridInfo.parse("1080,1920,10,Infinity,80,80,0.28"))
        assertNull(GridInfo.parse("1080,1920,10,100,-5,80,0.28"))
        assertNull(GridInfo.parse("1080,1920,10,100,4,80,0.28"))
        assertNull(GridInfo.parse("1080,1920,10,100,80,80,0.99"))
        assertNull(GridInfo.parse("0,1920,10,100,80,80,0.28"))
        assertNull(GridInfo.parse("bad,input"))
        assertNotNull(GridInfo.parse("720,1390,36,240,80.5,71.2,0.28"))
    }

    private fun renderPassOverlay(
        base: Frame,
        g: Grid,
        text: String,
        style: String,
        fontName: String = "Noto Sans CJK KR",
        yCenterFrac: Float = 0.45f
    ): Frame {
        val w = base.width
        val h = base.height
        val biCls = Class.forName("java.awt.image.BufferedImage")
        val bi = biCls.getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .newInstance(w, h, 2) // TYPE_INT_ARGB = 2
        val px = IntArray(w * h) { base.pixel(it % w, it / w) }
        biCls.getMethod(
            "setRGB",
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            IntArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        ).invoke(bi, 0, 0, w, h, px, 0, w)

        val g2 = biCls.getMethod("createGraphics").invoke(bi)
        val g2Cls = Class.forName("java.awt.Graphics2D")
        val rhCls = Class.forName("java.awt.RenderingHints")
        val setHint = g2Cls.getMethod("setRenderingHint", rhCls.getField("KEY_TEXT_ANTIALIASING").type, Any::class.java)
        setHint.invoke(g2, rhCls.getField("KEY_TEXT_ANTIALIASING").get(null), rhCls.getField("VALUE_TEXT_ANTIALIAS_ON").get(null))
        setHint.invoke(g2, rhCls.getField("KEY_ANTIALIASING").get(null), rhCls.getField("VALUE_ANTIALIAS_ON").get(null))

        val cell = minOf(g.dx, g.dy)
        val fontSize = (cell * 0.78f).toInt().coerceAtLeast(16)
        val fontCls = Class.forName("java.awt.Font")
        val font = fontCls.getConstructor(String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .newInstance(fontName, 1, fontSize) // BOLD = 1
        g2Cls.getMethod("setFont", fontCls).invoke(g2, font)

        val fm = g2Cls.getMethod("getFontMetrics").invoke(g2)
        val fmCls = Class.forName("java.awt.FontMetrics")
        val tw = fmCls.getMethod("stringWidth", String::class.java).invoke(fm, text) as Int
        val ascent = fmCls.getMethod("getAscent").invoke(fm) as Int
        val descent = fmCls.getMethod("getDescent").invoke(fm) as Int
        val th = ascent + descent
        val cx = g.cx(4).toInt()
        val cy = (h * yCenterFrac).toInt()
        val tx = cx - tw / 2
        val ty = cy + ascent / 2 - descent / 2

        val colorCls = Class.forName("java.awt.Color")
        val colorCtor = colorCls.getConstructor(
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        )
        val setColor = g2Cls.getMethod("setColor", colorCls)
        val fillRoundRect = g2Cls.getMethod(
            "fillRoundRect",
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        )
        val drawString = g2Cls.getMethod("drawString", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)

        when (style) {
            "dark_pill" -> {
                val padX = (cell * 0.45f).toInt()
                val padY = (cell * 0.25f).toInt()
                setColor.invoke(g2, colorCtor.newInstance(24, 24, 28, 228))
                fillRoundRect.invoke(g2, tx - padX, cy - th / 2 - padY, tw + padX * 2, th + padY * 2, padY * 2, padY * 2)
                setColor.invoke(g2, colorCtor.newInstance(255, 255, 255, 255))
                drawString.invoke(g2, text, tx, ty)
            }
            "light_pill" -> {
                val padX = (cell * 0.45f).toInt()
                val padY = (cell * 0.25f).toInt()
                setColor.invoke(g2, colorCtor.newInstance(248, 248, 250, 245))
                fillRoundRect.invoke(g2, tx - padX, cy - th / 2 - padY, tw + padX * 2, th + padY * 2, padY * 2, padY * 2)
                setColor.invoke(g2, colorCtor.newInstance(30, 30, 35, 255))
                drawString.invoke(g2, text, tx, ty)
            }
            "floating_outline" -> {
                val stroke = (cell * 0.08f).toInt().coerceAtLeast(2)
                setColor.invoke(g2, colorCtor.newInstance(15, 15, 20, 255))
                for (dy in -stroke..stroke) {
                    for (dx in -stroke..stroke) {
                        if (dx * dx + dy * dy <= stroke * stroke) {
                            drawString.invoke(g2, text, tx + dx, ty + dy)
                        }
                    }
                }
                setColor.invoke(g2, colorCtor.newInstance(255, 224, 64, 255))
                drawString.invoke(g2, text, tx, ty)
            }
        }
        g2Cls.getMethod("dispose").invoke(g2)
        val out = IntArray(w * h)
        biCls.getMethod(
            "getRGB",
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            IntArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        ).invoke(bi, 0, 0, w, h, out, 0, w)
        return ArrayFrame(w, h, out)
    }

    @Test fun detectCenterPassTextRecognizesAllStylesAndRejectsNegatives() {
        for (name in listOf("start.jpg", "start_mid.jpg", "start_big.jpg")) {
            val f = frame(name)
            val g = Vision.detectGrid(f).first!!
            assertFalse("Clean $name must not trigger pass text", Vision.detectCenterPassText(f, g))
        }

        val start = frame("start.jpg")
        val sg = Vision.detectGrid(start).first!!
        val refThumb = Vision.captureCenterRoiThumb(start, sg)!!
        val initBoard = Layouts.initial("EHEH", "EHEH", HAN)

        for (word in listOf("한수쉼", "한수 쉼")) {
            for (style in listOf("dark_pill", "light_pill", "floating_outline")) {
                val ov = renderPassOverlay(start, sg, word, style)
                assertTrue(
                    "Must detect '$word' ($style) on start.jpg",
                    Vision.detectCenterPassText(ov, sg, initBoard, refThumb.first, refThumb.second, refThumb.third)
                )
            }
        }
        // 다른 폰트(WenQuanYi Zen Hei) 및 refThumb 없는 단일 프레임 검출 확인
        val wqyOv = renderPassOverlay(start, sg, "한수쉼", "dark_pill", fontName = "WenQuanYi Zen Hei")
        assertTrue("Must detect WenQuanYi Zen Hei 한수쉼 without refThumb", Vision.detectCenterPassText(wqyOv, sg, initBoard))

        // 고해상도(start_big.jpg) 중앙 기물 위(row 3.5)에 겹쳐진 '한수 쉼' 검출 확인
        val big = frame("start_big.jpg")
        val bg = Vision.detectGrid(big).first!!
        val bigRef = Vision.captureCenterRoiThumb(big, bg)!!
        val bigOv = renderPassOverlay(big, bg, "한수 쉼", "floating_outline", yCenterFrac = 0.42f)
        assertTrue(
            "Must detect floating 한수 쉼 over center pieces on start_big.jpg",
            Vision.detectCenterPassText(bigOv, bg, initBoard, bigRef.first, bigRef.second, bigRef.third)
        )

        // 비-패스 텍스트는 절대 오탐지하면 안 됨
        for (neg in listOf("장군", "멍군", "빅장", "외통", "동일수 반복 금지")) {
            for (style in listOf("dark_pill", "light_pill", "floating_outline")) {
                val ov = renderPassOverlay(start, sg, neg, style)
                assertFalse(
                    "Negative word '$neg' ($style) must NOT trigger pass text",
                    Vision.detectCenterPassText(ov, sg, initBoard, refThumb.first, refThumb.second, refThumb.third)
                )
            }
        }
    }

    @Test fun candidateMoveCarriesPvUciForPondering() {
        val engine = Engine()
        val pos = Position(Layouts.initial("EHEH", "EHEH", CHO), CHO)
        val moves = engine.searchTopMoves(pos, CHO, timeMs = 800L, topK = 1, fastSeedOnly = true)
        assertTrue("Expected at least 1 move", moves.isNotEmpty())
        val first = moves[0]
        assertTrue("pvUci must not be empty", first.pvUci.isNotBlank())
        assertTrue("pvUci must start with first move uci '${first.uci}', got '${first.pvUci}'", first.pvUci.startsWith(first.uci))
    }

    private fun rgbR(p: Int) = (p shr 16) and 255
    private fun rgbG(p: Int) = (p shr 8) and 255
    private fun rgbB(p: Int) = p and 255

    private fun downsampleBilinear(src: Frame, nw: Int, nh: Int): ArrayFrame {
        val sw = src.width
        val sh = src.height
        val out = IntArray(nw * nh)
        for (y in 0 until nh) {
            val fy = (y + 0.5f) * sh / nh - 0.5f
            val y0 = fy.toInt().coerceIn(0, sh - 1)
            val y1 = (y0 + 1).coerceAtMost(sh - 1)
            val wy = (fy - y0).coerceIn(0f, 1f)
            for (x in 0 until nw) {
                val fx = (x + 0.5f) * sw / nw - 0.5f
                val x0 = fx.toInt().coerceIn(0, sw - 1)
                val x1 = (x0 + 1).coerceAtMost(sw - 1)
                val wx = (fx - x0).coerceIn(0f, 1f)
                val p00 = src.pixel(x0, y0)
                val p10 = src.pixel(x1, y0)
                val p01 = src.pixel(x0, y1)
                val p11 = src.pixel(x1, y1)
                val r = ((rgbR(p00) * (1 - wx) + rgbR(p10) * wx) * (1 - wy) +
                    (rgbR(p01) * (1 - wx) + rgbR(p11) * wx) * wy).toInt().coerceIn(0, 255)
                val gg = ((rgbG(p00) * (1 - wx) + rgbG(p10) * wx) * (1 - wy) +
                    (rgbG(p01) * (1 - wx) + rgbG(p11) * wx) * wy).toInt().coerceIn(0, 255)
                val bb = ((rgbB(p00) * (1 - wx) + rgbB(p10) * wx) * (1 - wy) +
                    (rgbB(p01) * (1 - wx) + rgbB(p11) * wx) * wy).toInt().coerceIn(0, 255)
                out[y * nw + x] = (255 shl 24) or (r shl 16) or (gg shl 8) or bb
            }
        }
        return ArrayFrame(nw, nh, out)
    }

    private fun compositeRealPassBanner(base: Frame, g: Grid, banner: Frame, anchorRow: Float, alpha: Float = 1.0f): ArrayFrame {
        val w = base.width
        val h = base.height
        val px = IntArray(w * h) { base.pixel(it % w, it / w) }
        val left = (g.cx(4) - 246f).toInt()
        val top = (g.y0 + anchorRow * g.dy - 238f).toInt()
        for (by in 0 until banner.height) {
            val dy = top + by
            if (dy !in 0 until h) continue
            for (bx in 0 until banner.width) {
                val dx = left + bx
                if (dx !in 0 until w) continue
                val bp = banner.pixel(bx, by)
                if (alpha >= 0.999f) {
                    px[dy * w + dx] = bp
                } else {
                    val sp = px[dy * w + dx]
                    val r = (rgbR(sp) * (1f - alpha) + rgbR(bp) * alpha).toInt().coerceIn(0, 255)
                    val gg = (rgbG(sp) * (1f - alpha) + rgbG(bp) * alpha).toInt().coerceIn(0, 255)
                    val bb = (rgbB(sp) * (1f - alpha) + rgbB(bp) * alpha).toInt().coerceIn(0, 255)
                    px[dy * w + dx] = (255 shl 24) or (r shl 16) or (gg shl 8) or bb
                }
            }
        }
        return ArrayFrame(w, h, px)
    }

    @Test fun realGamePassBannerDetectedAcrossTopCenterBottomPalacesAnd720p() {
        val big = frame("start_big.jpg")
        val banner = frame("pass_banner.jpg")
        val bg = Vision.detectGrid(big).first!!
        val bigRef = Vision.captureCenterRoiThumb(big, bg)!!
        val initBoard = Layouts.initial("EHEH", "EHEH", HAN)

        // (1) 하단 궁성(실제 캡처 위치: 배너 (246,238) == (8,4) 漢 궁), (2) 상단 궁성, (3) 중앙 초한지대
        val placements = listOf(
            "bottom_palace" to 8.0f,
            "top_palace" to 2.0f,
            "river_center" to 5.0f
        )
        for ((label, anchorRow) in placements) {
            val comp = compositeRealPassBanner(big, bg, banner, anchorRow, alpha = 1.0f)
            assertTrue(
                "QHD+ without refThumb must detect real pass banner at $label",
                Vision.detectCenterPassText(comp, bg, initBoard)
            )
            assertTrue(
                "QHD+ with refThumb must detect real pass banner at $label",
                Vision.detectCenterPassText(comp, bg, initBoard, bigRef.first, bigRef.second, bigRef.third)
            )

            // CaptureService 720p 캡처 축소 해상도 검증 (720x1390)
            val c720 = downsampleBilinear(comp, 720, 1390)
            val sx = 720f / big.width
            val sy = 1390f / big.height
            val g720 = Grid(bg.x0 * sx, bg.y0 * sy, bg.dx * sx, bg.dy * sy)
            val big720 = downsampleBilinear(big, 720, 1390)
            val ref720 = Vision.captureCenterRoiThumb(big720, g720)!!
            assertTrue(
                "720p without refThumb must detect real pass banner at $label",
                Vision.detectCenterPassText(c720, g720, initBoard)
            )
            assertTrue(
                "720p with refThumb must detect real pass banner at $label",
                Vision.detectCenterPassText(c720, g720, initBoard, ref720.first, ref720.second, ref720.third)
            )

            // 75% 페이드 구간 검증
            val faded = compositeRealPassBanner(big, bg, banner, anchorRow, alpha = 0.75f)
            assertTrue(
                "75% faded banner must still be detected at $label",
                Vision.detectCenterPassText(faded, bg, initBoard, bigRef.first, bigRef.second, bigRef.third)
            )
        }
    }

    private fun paintGlowHaloBlend(src: Frame, g: Grid, targets: List<Pair<Int, Int>>): ArrayFrame {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h) { src.pixel(it % w, it / w) }
        val cell = minOf(g.dx, g.dy)
        for ((r, c) in targets) {
            val cx = g.cx(c); val cy = g.cy(r)
            val x0 = (cx - 0.55f * cell).toInt().coerceAtLeast(0)
            val x1 = (cx + 0.55f * cell).toInt().coerceAtMost(w - 1)
            val y0 = (cy - 0.55f * cell).toInt().coerceAtLeast(0)
            val y1 = (cy + 0.55f * cell).toInt().coerceAtMost(h - 1)
            for (y in y0..y1) {
                for (x in x0..x1) {
                    val d = kotlin.math.hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()
                    if (d in (0.28f * cell)..(0.52f * cell)) {
                        val sp = px[y * w + x]
                        val nr = (rgbR(sp) * 0.3f + 255f * 0.7f).toInt().coerceIn(0, 255)
                        val ng = (rgbG(sp) * 0.3f + 235f * 0.7f).toInt().coerceIn(0, 255)
                        val nb = (rgbB(sp) * 0.3f + 112f * 0.7f).toInt().coerceIn(0, 255)
                        px[y * w + x] = (255 shl 24) or (nr shl 16) or (ng shl 8) or nb
                    }
                }
            }
        }
        return ArrayFrame(w, h, px)
    }

    @Test fun recognizePinkCrystalGemFullBoardAtQhd720pAndWithGlow() {
        val pinkHan = frame("skin_pink_crystal_han.jpg") // 1024x425 (rows 0..3 HAN)
        val goldCho = frame("skin_gold_cho.jpg")         // 1024x508 (rows 5..9 CHO)
        val w = pinkHan.width
        val padTop = 180; val gapH = 95; val padBot = 240
        val h = padTop + pinkHan.height + gapH + goldCho.height + padBot
        val px = IntArray(w * h) { 0xFF202020.toInt() }
        for (y in 0 until pinkHan.height) {
            for (x in 0 until w) px[(padTop + y) * w + x] = pinkHan.pixel(x, y)
        }
        // 강가 빈 1행(4행) 나무색 배경 + 가로 격자선
        val gapStart = padTop + pinkHan.height
        val lineColor = 0xFF2B2214.toInt()
        for (dy in 0 until gapH) {
            val isHLine = (dy == 39 || dy == 40)
            for (x in 0 until w) {
                px[(gapStart + dy) * w + x] = if (isHLine && x in 53..(w - 54)) lineColor else pinkHan.pixel(x, pinkHan.height - 6)
            }
        }
        val botStart = gapStart + gapH
        for (y in 0 until goldCho.height) {
            for (x in 0 until w) px[(botStart + y) * w + x] = goldCho.pixel(x, y)
        }
        val fullBoard = ArrayFrame(w, h, px)

        val expectedHan = listOf(
            Triple(0, 0, -PR), Triple(0, 1, -PE), Triple(0, 2, -PH), Triple(0, 3, -PA),
            Triple(0, 5, -PA), Triple(0, 6, -PE), Triple(0, 7, -PH), Triple(0, 8, -PR),
            Triple(1, 4, -PK),
            Triple(2, 1, -PC), Triple(2, 7, -PC),
            Triple(3, 0, -PP), Triple(3, 2, -PP), Triple(3, 4, -PP), Triple(3, 6, -PP), Triple(3, 8, -PP)
        )

        // 1) 원본 1024px 전체 장기판 인식 검증
        val (g1024, err1024) = Vision.detectGrid(fullBoard)
        assertNotNull("Pink crystal 1024px detectGrid failed: $err1024", g1024)
        assertTrue("Pink crystal 1024px boardPresent must be true", Vision.boardPresent(fullBoard, g1024!!))
        val (rec1024, rf1024) = Vision.recognize(fullBoard, GridInfo(w, h, g1024, Vision.RF))
        assertNotNull("Pink crystal 1024px recognize failed: ${rec1024.err}", rec1024.board)
        assertEquals(CHO, rec1024.bottom)
        for ((r, c, exp) in expectedHan) {
            assertEquals("1024px ($r,$c) piece mismatch", exp, rec1024.board!![r * 9 + c])
            assertEquals("1024px ($r,$c) skin must be SKIN_GEM", SKIN_GEM, Vision.classifySkinAndSide(fullBoard, g1024, r, c).first)
        }
        println("Pink crystal 1024px full board recognized 16/16 HAN pieces! rf=$rf1024 dist=${rec1024.totalDist}")

        // 2) CaptureService 720p 축소 해상도 전체 장기판 인식 검증
        val h720 = (h * 720f / w).toInt()
        val f720 = downsampleBilinear(fullBoard, 720, h720)
        val (g720, err720) = Vision.detectGrid(f720)
        assertNotNull("Pink crystal 720p detectGrid failed: $err720", g720)
        assertTrue("Pink crystal 720p boardPresent must be true", Vision.boardPresent(f720, g720!!))
        val (rec720, rf720) = Vision.recognize(f720, GridInfo(720, h720, g720, Vision.RF))
        assertNotNull("Pink crystal 720p recognize failed: ${rec720.err}", rec720.board)
        assertEquals(CHO, rec720.bottom)
        for ((r, c, exp) in expectedHan) {
            assertEquals("720p ($r,$c) piece mismatch", exp, rec720.board!![r * 9 + c])
            assertEquals("720p ($r,$c) skin must be SKIN_GEM", SKIN_GEM, Vision.classifySkinAndSide(f720, g720, r, c).first)
        }
        println("Pink crystal 720p full board recognized 16/16 HAN pieces! rf=$rf720 dist=${rec720.totalDist}")

        // 3) 720p 보드에서 (1,4) 漢 궁 + (3,6) 兵 에 노란 광원 할로가 있어도 SKIN_GEM/HAN 유지 및 광원 감지 확인
        val glow720 = paintGlowHaloBlend(f720, g720, listOf(1 to 4, 3 to 6))
        for (pos in listOf(1 to 4, 3 to 6)) {
            val (skin, side) = Vision.classifySkinAndSide(glow720, g720, pos.first, pos.second)
            assertEquals("Glow 720p $pos skin must remain SKIN_GEM", SKIN_GEM, skin)
            assertEquals("Glow 720p $pos side must remain HAN", HAN, side)
        }
        val (recGlow, _) = Vision.recognize(glow720, GridInfo(720, h720, g720, Vision.RF))
        assertNotNull("Pink crystal 720p with glow recognize failed: ${recGlow.err}", recGlow.board)
        for ((r, c, exp) in expectedHan) {
            assertEquals("Glow 720p ($r,$c) piece mismatch", exp, recGlow.board!![r * 9 + c])
        }
        assertEquals("Glow on (1,4)/(3,6) must report HAN as last mover", HAN, Vision.detectLastMoverByGlow(glow720, g720, recGlow.board!!))

        // 4) 시안/아쿠아 크리스탈 초(CHO) 패치 분류 검증
        val cyanColor = 0xFF23B9C8.toInt() // RGB(35, 185, 200)
        assertTrue(Px.isCyan(cyanColor))
        assertTrue(Px.isPieceBody(cyanColor))
        val pw = 160; val ph = 160
        val ppx = IntArray(pw * ph) { 0xFFD1B667.toInt() }
        val cx = 80f; val cy = 80f; val rad = 42f
        for (y in 0 until ph) {
            for (x in 0 until pw) {
                val dx = kotlin.math.abs(x - cx); val dy = kotlin.math.abs(y - cy)
                if (dx <= rad && dy <= rad && dx + dy <= rad * 1.41f) {
                    ppx[y * pw + x] = if (dx <= 14f && dy <= 14f) 0xFFFFFFFF.toInt() else cyanColor
                }
            }
        }
        val cyanFrame = ArrayFrame(pw, ph, ppx)
        val cyanGrid = Grid(cx, cy, 100f, 100f)
        val (cSkin, cSide) = Vision.classifySkinAndSide(cyanFrame, cyanGrid, 0, 0)
        assertEquals("Cyan crystal octagon must classify as SKIN_GEM", SKIN_GEM, cSkin)
        assertEquals("Cyan crystal octagon must classify as CHO", CHO, cSide)
    }
}


