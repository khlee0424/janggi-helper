package com.example.janggi.core

import org.junit.Assert.*
import org.junit.Test

/** 화면 전환 · 일시정지/재개 · 시작 시나리오 테스트 (안드로이드 없이 서비스의 판단 로직만 검증) */
class FlowTest {
    private fun load(name: String): Frame {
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

    private val board = load("start.jpg")
    private val w = board.width
    private val h = board.height
    private fun solid(c: Int) = ArrayFrame(w, h, IntArray(w * h) { c })
    private val gray = solid(0xFF303030.toInt())
    private val white = solid(0xFFFFFFFF.toInt())
    private val dimmed = ArrayFrame(w, h, IntArray(w * h) {
        val p = board.pixel(it % w, it / w)
        val r = ((p shr 16 and 255) * 0.45f).toInt(); val g = ((p shr 8 and 255) * 0.45f).toInt(); val b = ((p and 255) * 0.45f).toInt()
        (255 shl 24) or (r shl 16) or (g shl 8) or b
    })

    /** 서비스처럼 한 프레임을 연속 두 번(확정에 2프레임 필요) 분석 */
    private fun settle(a: FrameAnalyzer, f: Frame): FrameAnalyzer.Result {
        var r: FrameAnalyzer.Result = a.analyze(f)
        repeat(2) { if (r is FrameAnalyzer.Result.Pending) r = a.analyze(f) }
        return r
    }

    @Test fun firstBoardBecomesStableAfterTwoFrames() {
        val a = FrameAnalyzer()
        assertTrue(a.analyze(board) is FrameAnalyzer.Result.Pending)
        val r = a.analyze(board)
        assertTrue(r is FrameAnalyzer.Result.Stable)
        assertEquals(HAN, (r as FrameAnalyzer.Result.Stable).bottom)
        assertTrue(a.analyze(board) is FrameAnalyzer.Result.Unchanged)
    }

    @Test fun nonBoardScreensAreRejectedImmediately() {
        val a = FrameAnalyzer()
        for (f in listOf(gray, white, solid(0xFF1E88E5.toInt()))) {
            assertTrue(a.analyze(f) is FrameAnalyzer.Result.NotBoard)
        }
    }

    @Test fun switchAwayAndBackRecomputes() {
        val a = FrameAnalyzer()
        assertTrue(settle(a, board) is FrameAnalyzer.Result.Stable)
        // 다른 앱으로 전환 → 장기판 아님
        assertTrue(a.analyze(gray) is FrameAnalyzer.Result.NotBoard)
        // 다시 장기판 → 같은 국면이라도 새로 확정(=수읽기 다시 시작)돼야 함
        assertTrue(settle(a, board) is FrameAnalyzer.Result.Stable)
    }

    @Test fun pauseResumeOnSameBoardRecomputes() {
        val a = FrameAnalyzer()
        assertTrue(settle(a, board) is FrameAnalyzer.Result.Stable)
        a.resetState() // 일시정지
        a.resetState() // 재개
        assertTrue(settle(a, board) is FrameAnalyzer.Result.Stable)
    }

    @Test fun pauseThenSwitchScreenThenResumeStartsAnalysis() {
        val a = FrameAnalyzer()
        assertTrue(settle(a, board) is FrameAnalyzer.Result.Stable)
        a.resetState()                       // 일시정지
        // (일시정지 중 화면이 장기판 → 다른 앱 → 다시 장기판으로 바뀜)
        a.resetState()                       // 재개
        assertTrue(settle(a, board) is FrameAnalyzer.Result.Stable)
    }

    @Test fun resumeWhileOnNonBoardShowsNothingThenAnalyzesWhenBoardAppears() {
        val a = FrameAnalyzer()
        assertTrue(settle(a, board) is FrameAnalyzer.Result.Stable)
        a.resetState()
        assertTrue(a.analyze(gray) is FrameAnalyzer.Result.NotBoard)   // 재개했지만 아직 다른 화면
        assertTrue(a.analyze(gray) is FrameAnalyzer.Result.NotBoard)
        assertTrue(settle(a, board) is FrameAnalyzer.Result.Stable)    // 장기판으로 오면 바로 분석
    }

    @Test fun startFromScratchWithSavedGridOnDifferentScreen() {
        // 저장된 격자가 있어도 지금 화면이 장기판이 아니면 NotBoard, 장기판이면 Stable
        val g = Vision.detectGrid(board).first!!
        val a = FrameAnalyzer(GridInfo(w, h, g, Vision.RF))
        assertTrue(a.analyze(white) is FrameAnalyzer.Result.NotBoard)
        assertTrue(settle(a, board) is FrameAnalyzer.Result.Stable)
    }

    @Test fun savedGridFromOtherLayoutIsReplaced() {
        // 이전 세션의 격자가 현재 화면과 다르면 새로 검출해서 인식
        val bad = GridInfo(w, h, Grid(5f, 5f, 20f, 20f), Vision.RF)
        var changed = 0
        val a = FrameAnalyzer(bad) { changed++ }
        assertTrue(settle(a, board) is FrameAnalyzer.Result.Stable)
        assertTrue(changed >= 1)
    }

    @Test fun differentScaleBoardIsRegridded() {
        val a = FrameAnalyzer()
        assertTrue(settle(a, board) is FrameAnalyzer.Result.Stable)
        val big = load("start_big.jpg")
        val r = settle(a, big)
        assertTrue("scaled board must be recognised, got $r", r is FrameAnalyzer.Result.Stable)
    }

    @Test fun dimmedPopupDoesNotKeepOldRecommendations() {
        val a = FrameAnalyzer()
        assertTrue(settle(a, board) is FrameAnalyzer.Result.Stable)
        // 팝업으로 화면이 어두워지면 장기판으로 인정하지 않거나(일시 실패 후) 결국 NotBoard
        var last: FrameAnalyzer.Result = a.analyze(dimmed)
        var n = 0
        while (last is FrameAnalyzer.Result.Transient && n++ < 10) last = a.analyze(dimmed)
        assertTrue("dimmed screen should end as NotBoard, got $last", last is FrameAnalyzer.Result.NotBoard)
        // 팝업이 닫히면 다시 분석
        assertTrue(settle(a, board) is FrameAnalyzer.Result.Stable)
    }

    @Test fun brokenBoardIsTransientThenNotBoard() {
        // 왕이 가려진 프레임(착수 애니메이션): 처음엔 일시 실패로 유지, 계속되면 NotBoard
        val g = Vision.detectGrid(board).first!!
        val px = IntArray(w * h) { board.pixel(it % w, it / w) }
        // 한 궁 위치(1,4) 칸을 판 색으로 덮어 지움
        val cx = g.cx(4).toInt(); val cy = g.cy(1).toInt()
        val bg = board.pixel((g.cx(3) + g.dx * 0.5f).toInt(), (g.cy(4) + g.dy * 0.25f).toInt())
        val hw = (g.dx * 0.45f).toInt(); val hh = (g.dy * 0.45f).toInt()
        for (y in -hh..hh) for (x in -hw..hw) px[(cy + y) * w + cx + x] = bg
        val broken = ArrayFrame(w, h, px)
        val a = FrameAnalyzer()
        assertTrue(settle(a, board) is FrameAnalyzer.Result.Stable)
        assertTrue(a.analyze(broken) is FrameAnalyzer.Result.Transient)
        assertTrue(a.analyze(broken) is FrameAnalyzer.Result.Transient)
        assertTrue(a.analyze(broken) is FrameAnalyzer.Result.Transient)
        assertTrue(a.analyze(broken) is FrameAnalyzer.Result.NotBoard)
        assertTrue(settle(a, board) is FrameAnalyzer.Result.Stable)
    }

    // ---------- 프레임 버퍼 (ImageReader) 시뮬레이션 ----------

    /** 화면 한 장(라벨 포함). close() 되면 ImageReader 버퍼가 반환된다 */
    private class FakeImage(val inner: Frame, val label: String, val reader: FakeReader) : ClosableFrame {
        override val width get() = inner.width
        override val height get() = inner.height
        override fun pixel(x: Int, y: Int) = inner.pixel(x, y)
        var open = true
        override fun close() { if (open) { open = false; reader.acquired-- } }
    }

    /** maxImages=3 인 ImageReader: 버퍼가 가득 차면 새 프레임은 버려지고 콜백도 오지 않음 */
    private class FakeReader(val max: Int = 3) {
        val queue = ArrayList<FakeImage>()
        var acquired = 0
        fun produce(inner: Frame, label: String, onAvailable: () -> Unit) {
            if (queue.size + acquired >= max) return // 드롭
            queue.add(FakeImage(inner, label, this))
            onAvailable()
        }
        fun acquireLatest(): ClosableFrame? {
            if (queue.isEmpty()) return null
            val last = queue.last()
            queue.clear()          // 이전 프레임은 버려 반환
            acquired++
            return last
        }
    }

    private fun runPauseScenario(drainWhilePaused: Boolean): String? {
        val rd = FakeReader()
        val keeper = FrameKeeper { rd.acquireLatest() }
        var paused = false
        val onAvail = { if (paused && drainWhilePaused) keeper.drain() }
        rd.produce(board, "board", onAvail); keeper.latest()
        paused = true
        // 일시정지 중 화면 전환: 다른 앱 → 다른 앱 → 장기 앱(마지막)
        rd.produce(gray, "other1", onAvail)
        rd.produce(white, "other2", onAvail)
        rd.produce(board, "board-again", onAvail)
        paused = false
        return (keeper.latest() as? FakeImage)?.label
    }

    @Test fun withoutDrainResumeSeesStaleFrame() {
        // 문제 재현: 일시정지 중 프레임을 비우지 않으면 재개 시 오래된 화면을 보게 된다
        val label = runPauseScenario(drainWhilePaused = false)
        assertNotEquals("board-again", label)
    }

    @Test fun withDrainResumeSeesCurrentScreen() {
        // 수정: 일시정지 중에도 프레임을 비우면 재개 시 현재 화면을 본다
        assertEquals("board-again", runPauseScenario(drainWhilePaused = true))
    }

    /** start.jpg 에서 특정 기물 주변(0.36..0.52*cell)에 실제 게임과 같은 연노랑 광원 할로를 합성 */
    private fun withGlowOn(r: Int, c: Int): Frame {
        val g = Vision.detectGrid(board).first!!
        val cell = minOf(g.dx, g.dy)
        val cx = g.cx(c); val cy = g.cy(r)
        val px = IntArray(w * h) { board.pixel(it % w, it / w) }
        val rIn2 = (0.36f * cell) * (0.36f * cell)
        val rOut2 = (0.52f * cell) * (0.52f * cell)
        val x0 = (cx - 0.55f * cell).toInt().coerceAtLeast(0)
        val x1 = (cx + 0.55f * cell).toInt().coerceAtMost(w - 1)
        val y0 = (cy - 0.55f * cell).toInt().coerceAtLeast(0)
        val y1 = (cy + 0.55f * cell).toInt().coerceAtMost(h - 1)
        for (y in y0..y1) {
            for (x in x0..x1) {
                val dx = x - cx; val dy = y - cy
                val d2 = dx * dx + dy * dy
                if (d2 in rIn2..rOut2) {
                    val p = px[y * w + x]
                    if (Px.isTan(p)) {
                        px[y * w + x] = 0xFFFBF0B4.toInt() // RGB(251,240,180) 광원 할로
                    }
                }
            }
        }
        return ArrayFrame(w, h, px)
    }

    @Test fun glowTurnOnlyTriggersSearchOnMyTurn() {
        // 1) 초기 배치(광원 없음, bottom=HAN) -> 선공 초(CHO) 차례이므로 대기(turn != HAN)
        val a = FrameAnalyzer()
        val rInit = settle(a, board) as FrameAnalyzer.Result.Stable
        assertEquals(HAN, rInit.bottom)
        assertEquals("Initial 32-piece board without glow must be CHO turn", CHO, rInit.turn)

        // 2) 상대(초) 기물 (3,4)에 광원 생성 -> 내(한) 차례(HAN)가 되어 수읽기 실행 대상!
        val choMoved = withGlowOn(3, 4)
        val p1 = a.analyze(choMoved)
        assertTrue("Expected Pending(boardChanged=true), got $p1", p1 is FrameAnalyzer.Result.Pending && p1.boardChanged)
        val rMyTurn = a.analyze(choMoved) as FrameAnalyzer.Result.Stable
        assertEquals("Glow on CHO piece must mean HAN turn", HAN, rMyTurn.turn)

        // 3) 내(한) 기물 (6,4)에 광원 생성 -> 상대(초) 차례(CHO)가 되어 오버레이 제거·탐색 생략!
        val hanMoved = withGlowOn(6, 4)
        val p2 = a.analyze(hanMoved)
        assertTrue("Expected Pending(boardChanged=true), got $p2", p2 is FrameAnalyzer.Result.Pending && p2.boardChanged)
        val rOppTurn = a.analyze(hanMoved) as FrameAnalyzer.Result.Stable
        assertEquals("Glow on HAN piece must mean CHO turn", CHO, rOppTurn.turn)
    }

    @Test fun gamePackageDetectorMatchesKoreanAndEnglishJanggiApps() {
        assertTrue(GamePackageDetector.isLikelyJanggiApp("com.example.kakaogame", "카카오장기"))
        assertTrue(GamePackageDetector.isLikelyJanggiApp("com.nhn.game", "한게임 신장기"))
        assertTrue(GamePackageDetector.isLikelyJanggiApp("com.kakaogames.janggi", "게임"))
        assertTrue(GamePackageDetector.isLikelyJanggiApp("com.game.jangki", "Board"))
        assertFalse(GamePackageDetector.isLikelyJanggiApp("com.example.janggi", "장기 추천 (연습용)"))
        assertFalse(GamePackageDetector.isLikelyJanggiApp("com.kakao.talk", "카카오톡"))
        assertFalse(GamePackageDetector.isLikelyJanggiApp("com.sec.android.app.launcher", "One UI 홈"))
    }

    @Test fun foregroundTrackerIgnoresSelfOverlaySystemUiAndImeWithoutFlicker() {
        val t = ForegroundGameTracker("com.example.janggi").apply {
            homePackages = setOf("com.sec.android.app.launcher")
            imePackages = setOf("com.samsung.android.honeyboard")
            autoDetectedJanggi = setOf("com.example.kakaogame")
        }

        assertEquals(MonitorMode.ACTIVE_GAME, t.onWindowEvent("com.example.kakaogame", "com.example.kakaogame.Main"))
        // 오버레이, 시스템 UI, 키보드 이벤트는 게임을 떠난 것으로 취급하지 않아야 함
        assertEquals(MonitorMode.ACTIVE_GAME, t.onWindowEvent("com.example.janggi", "com.example.janggi.OverlayView"))
        assertEquals(MonitorMode.ACTIVE_GAME, t.onWindowEvent("com.example.janggi", null))
        assertEquals(MonitorMode.ACTIVE_GAME, t.onWindowEvent("com.android.systemui", "VolumeDialog"))
        assertEquals(MonitorMode.ACTIVE_GAME, t.onWindowEvent("com.samsung.android.honeyboard", "Keyboard"))
        assertEquals("com.example.kakaogame", t.currentAppPkg)

        // 화면 꺼짐 → INACTIVE, 켜짐 → 다시 ACTIVE_GAME 복귀
        assertEquals(MonitorMode.INACTIVE, t.onScreenInteractive(false))
        assertEquals(MonitorMode.ACTIVE_GAME, t.onScreenInteractive(true))

        // 내 앱 UI 열기, 홈 런처, 카카오톡 이동 → 즉시 INACTIVE
        assertEquals(MonitorMode.INACTIVE, t.onWindowEvent("com.example.janggi", "com.example.janggi.MainActivity"))
        assertEquals(MonitorMode.ACTIVE_GAME, t.onWindowEvent("com.example.kakaogame", "Game"))
        assertEquals(MonitorMode.INACTIVE, t.onWindowEvent("com.sec.android.app.launcher", "Launcher"))
        assertEquals(MonitorMode.ACTIVE_GAME, t.onWindowEvent("com.example.kakaogame", "Game"))
        assertEquals(MonitorMode.INACTIVE, t.onWindowEvent("com.kakao.talk", "Chat"))
    }

    @Test fun unknownPackageAutoLearnPromotesOnConfirmedBoard() {
        val t = ForegroundGameTracker("com.example.janggi").apply {
            homePackages = setOf("com.sec.android.app.launcher")
            autoLearnUnknownApps = true
        }

        // 시스템·런처·스토어는 탐색 대상이 아님
        assertEquals(MonitorMode.INACTIVE, t.onWindowEvent("com.sec.android.app.launcher", "Home"))
        assertEquals(MonitorMode.INACTIVE, t.onWindowEvent("com.android.settings", "Settings"))
        assertEquals(MonitorMode.INACTIVE, t.onWindowEvent("com.android.vending", "Play"))

        // 키워드 없는 신규 게임 앱은 PROBE_UNKNOWN으로 1회 탐색 후 장기판 확인 시 ACTIVE_GAME으로 자동 승격
        assertEquals(MonitorMode.PROBE_UNKNOWN, t.onWindowEvent("com.mystery.boardapp", "Activity"))
        assertTrue(t.onBoardConfirmedInCurrentApp())
        assertTrue("com.mystery.boardapp" in t.learnedPackages)
        assertEquals(MonitorMode.ACTIVE_GAME, t.currentMode())
        assertFalse(t.onBoardConfirmedInCurrentApp())

        // 다른 앱을 다녀온 뒤에는 즉시 ACTIVE_GAME으로 활성화
        assertEquals(MonitorMode.INACTIVE, t.onWindowEvent("com.sec.android.app.launcher", "Home"))
        assertEquals(MonitorMode.ACTIVE_GAME, t.onWindowEvent("com.mystery.boardapp", "Activity"))
    }

    @Test fun explicitExclusionDisablesAutoDetectedPackage() {
        val t = ForegroundGameTracker("com.example.janggi").apply {
            autoDetectedJanggi = setOf("com.nhn.janggi")
            explicitExcluded = setOf("com.nhn.janggi")
            autoLearnUnknownApps = true
        }

        assertEquals(MonitorMode.INACTIVE, t.onWindowEvent("com.nhn.janggi", "Game"))
        assertFalse(t.onBoardConfirmedInCurrentApp())
        assertFalse("com.nhn.janggi" in t.effectiveTargets())
        t.registerRuntimeLabel("com.nhn.janggi", "한게임 신장기")
        assertEquals(MonitorMode.INACTIVE, t.currentMode())
    }

    @Test fun usageEventsKeepGameAcrossStartActivityAndInternalTransitions() {
        val t = ForegroundGameTracker("com.example.janggi").apply {
            homePackages = setOf("com.sec.android.app.launcher")
            autoDetectedJanggi = setOf("com.example.kakaogame")
        }

        // 게임 진입 -> 투명 StartActivity 표시/종료 -> 여전히 ACTIVE_GAME 유지
        assertEquals(
            MonitorMode.ACTIVE_GAME,
            t.processUsageEvents(
                listOf(
                    UsageEventRecord("com.example.kakaogame", "LobbyActivity", USAGE_EVENT_RESUMED, 100L),
                    UsageEventRecord("com.example.janggi", "com.example.janggi.StartActivity", USAGE_EVENT_RESUMED, 200L),
                    UsageEventRecord("com.example.janggi", "com.example.janggi.StartActivity", USAGE_EVENT_STOPPED, 300L)
                )
            )
        )
        assertEquals("com.example.kakaogame", t.currentAppPkg)

        // 내부 화면 전환(MatchActivity RESUMED 후 LobbyActivity STOPPED) -> ACTIVE_GAME 유지
        assertEquals(
            MonitorMode.ACTIVE_GAME,
            t.processUsageEvents(
                listOf(
                    UsageEventRecord("com.example.kakaogame", "MatchActivity", USAGE_EVENT_RESUMED, 400L),
                    UsageEventRecord("com.example.kakaogame", "LobbyActivity", USAGE_EVENT_STOPPED, 450L)
                )
            )
        )
        assertEquals("MatchActivity", t.currentAppClass)

        // 현재 MatchActivity 자체가 STOPPED(홈 이동/강제종료 등) -> 즉시 INACTIVE
        assertEquals(
            MonitorMode.INACTIVE,
            t.processUsageEvents(
                listOf(
                    UsageEventRecord("com.example.kakaogame", "MatchActivity", USAGE_EVENT_STOPPED, 500L)
                )
            )
        )
        assertNull(t.currentAppPkg)
    }

    @Test fun nonGlowBoardDiffTurnDeductionCoversSingleMoveRecaptureAndTwoMoves() {
        val init = Layouts.initial("EHEH", "EHEH", HAN)
        // 1) 초 1수 이동(상단 (3,4)->(4,4)) -> 다음 차례 HAN
        val afterCho = init.copyOf().apply {
            this[4 * 9 + 4] = this[3 * 9 + 4]
            this[3 * 9 + 4] = 0
        }
        assertEquals(HAN, Vision.deduceTurnFromPrevBoard(init, afterCho, CHO))

        // 2) 한 1수 이동(하단 (6,4)->(5,4)) -> 다음 차례 CHO
        val afterHan = afterCho.copyOf().apply {
            this[5 * 9 + 4] = this[6 * 9 + 4]
            this[6 * 9 + 4] = 0
        }
        assertEquals(CHO, Vision.deduceTurnFromPrevBoard(afterCho, afterHan, HAN))

        // 3) 같은 칸 재포획 2수 연속: 남아 있는 기물이 나중에 움직인 쪽(-sideOf(now[t]))
        val beforeRecap = IntArray(90).apply {
            this[1 * 9 + 4] = PK
            this[8 * 9 + 4] = -PK
            this[3 * 9 + 0] = PR   // 초 차
            this[5 * 9 + 0] = -PR  // 한 차
            this[4 * 9 + 0] = -PP  // 중간 한 병
        }
        val afterRecap = IntArray(90).apply {
            this[1 * 9 + 4] = PK
            this[8 * 9 + 4] = -PK
            this[4 * 9 + 0] = -PR  // 한 차가 (4,0)에 남아 생존 -> 한이 두 번째로 잡음 -> 다음 차례 CHO
        }
        assertEquals(CHO, Vision.deduceTurnFromPrevBoard(beforeRecap, afterRecap, CHO))

        // 4) 서로 다른 칸 2수 이동 -> prevTurn 유지
        val afterTwo = init.copyOf().apply {
            this[4 * 9 + 4] = this[3 * 9 + 4]; this[3 * 9 + 4] = 0
            this[5 * 9 + 4] = this[6 * 9 + 4]; this[6 * 9 + 4] = 0
        }
        assertEquals(CHO, Vision.deduceTurnFromPrevBoard(init, afterTwo, CHO))
    }

    @Test fun frameAnalyzerTurnLockPreventsOverlayFeedbackAndUnlocksOnMove() {
        val a = FrameAnalyzer()
        val rInit = settle(a, board) as FrameAnalyzer.Result.Stable
        assertEquals(CHO, rInit.turn)

        // 오버레이 픽셀 간섭 시나리오: 동일 보드에 HAN 광원이 생겨도 turnLock이 걸려 있으면 기존 turn(HAN) 유지
        val boardArr = rInit.board.copyOf()
        a.lockTurnForBoard(boardArr, HAN)
        val selfGlowFrame = withGlowOn(6, 4) // 하단 한 말에 가짜 광원
        val rLocked = settle(a, selfGlowFrame) as FrameAnalyzer.Result.Stable
        assertEquals("Turn lock must hold HAN on unchanged board", HAN, rLocked.turn)

        // 실제 잠금 해제 후에는 광원 판별대로 CHO로 전환
        a.clearTurnLock()
        val rUnlocked = settle(a, selfGlowFrame) as FrameAnalyzer.Result.Stable
        assertEquals("Without lock, glow on HAN piece flips turn to CHO", CHO, rUnlocked.turn)
    }

    @Test fun expandedTransientOverlaysNeverDropActiveGame() {
        val t = ForegroundGameTracker("com.example.janggi").apply {
            homePackages = setOf("com.sec.android.app.launcher")
            autoDetectedJanggi = setOf("com.example.kakaogame")
        }
        assertEquals(MonitorMode.ACTIVE_GAME, t.onWindowEvent("com.example.kakaogame", "GameActivity"))
        for (transientPkg in listOf(
            "android",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.samsung.android.permissioncontroller",
            "com.samsung.android.game.gametools",
            "com.samsung.android.game.gos",
            "com.samsung.android.app.smartcapture",
            "com.samsung.android.app.cocktailbarservice"
        )) {
            assertEquals(
                "Transient $transientPkg must keep ACTIVE_GAME",
                MonitorMode.ACTIVE_GAME,
                t.onWindowEvent(transientPkg, "Dialog")
            )
            assertEquals("com.example.kakaogame", t.currentAppPkg)
        }
    }

    @Test fun repetitionTrackerBoundsMemoryAcrossRepeatedChainBreaks() {
        val tracker = RepetitionTracker()
        val b = Layouts.initial("EHEH", "EHEH", HAN)
        tracker.observe(b, HAN, HAN, CHO)
        for (i in 0 until 350) {
            val next = b.copyOf()
            val dstRow = if (i % 2 == 0) 4 else 5
            next[dstRow * 9 + 4] = next[3 * 9 + 4]
            next[3 * 9 + 4] = 0
            tracker.observe(next, HAN, HAN, HAN)
        }
        val snapsField = RepetitionTracker::class.java.getDeclaredField("boardSnapshots").apply { isAccessible = true }
        val countsField = RepetitionTracker::class.java.getDeclaredField("moveCounts").apply { isAccessible = true }
        val snapsSize = (snapsField.get(tracker) as List<*>).size
        val countsSize = (countsField.get(tracker) as Map<*, *>).size
        assertTrue("boardSnapshots must stay <= 160, got $snapsSize", snapsSize <= 160)
        assertTrue("moveCounts must stay <= 512, got $countsSize", countsSize <= 512)
    }

    private fun withDarkPassPill(src: Frame, g: Grid, text: String): Frame {
        val w = src.width
        val h = src.height
        val biCls = Class.forName("java.awt.image.BufferedImage")
        val bi = biCls.getConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .newInstance(w, h, 2) // TYPE_INT_ARGB = 2
        val px = IntArray(w * h) { src.pixel(it % w, it / w) }
        biCls.getMethod(
            "setRGB",
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            IntArray::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        ).invoke(bi, 0, 0, w, h, px, 0, w)

        val g2 = biCls.getMethod("createGraphics").invoke(bi)
        val g2Cls = Class.forName("java.awt.Graphics2D")
        val rhCls = Class.forName("java.awt.RenderingHints")
        g2Cls.getMethod("setRenderingHint", rhCls.getField("KEY_TEXT_ANTIALIASING").type, Any::class.java)
            .invoke(g2, rhCls.getField("KEY_TEXT_ANTIALIASING").get(null), rhCls.getField("VALUE_TEXT_ANTIALIAS_ON").get(null))

        val cell = minOf(g.dx, g.dy)
        val fontCls = Class.forName("java.awt.Font")
        val font = fontCls.getConstructor(String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .newInstance("Noto Sans CJK KR", 1, (cell * 0.78f).toInt().coerceAtLeast(16))
        g2Cls.getMethod("setFont", fontCls).invoke(g2, font)

        val fm = g2Cls.getMethod("getFontMetrics").invoke(g2)
        val fmCls = Class.forName("java.awt.FontMetrics")
        val tw = fmCls.getMethod("stringWidth", String::class.java).invoke(fm, text) as Int
        val ascent = fmCls.getMethod("getAscent").invoke(fm) as Int
        val descent = fmCls.getMethod("getDescent").invoke(fm) as Int
        val th = ascent + descent
        val cx = g.cx(4).toInt()
        val cy = (g.cy(4) + g.dy * 0.5f).toInt()
        val tx = cx - tw / 2
        val ty = cy + ascent / 2 - descent / 2
        val padX = (cell * 0.45f).toInt()
        val padY = (cell * 0.25f).toInt()

        val colorCls = Class.forName("java.awt.Color")
        val colorCtor = colorCls.getConstructor(
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        )
        val setColor = g2Cls.getMethod("setColor", colorCls)
        setColor.invoke(g2, colorCtor.newInstance(24, 24, 28, 228))
        g2Cls.getMethod(
            "fillRoundRect",
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        ).invoke(g2, tx - padX, cy - th / 2 - padY, tw + padX * 2, th + padY * 2, padY * 2, padY * 2)
        setColor.invoke(g2, colorCtor.newInstance(255, 255, 255, 255))
        g2Cls.getMethod("drawString", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .invoke(g2, text, tx, ty)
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

    private fun withHudActiveSide(src: Frame, g: Grid, activeSide: Int): Frame {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h) { src.pixel(it % w, it / w) }
        val y0 = (g.cy(9) + 1.95f * g.dy).toInt().coerceIn(0, h - 1)
        val y1 = (g.cy(9) + 2.08f * g.dy).toInt().coerceIn(y0, h - 1)
        val leftColor = if (activeSide == CHO) 0xFFEEEEEE.toInt() else 0xFF222222.toInt()
        val rightColor = if (activeSide == HAN) 0xFFEEEEEE.toInt() else 0xFF222222.toInt()
        for (y in y0..y1) {
            for (x in (w * 0.04f).toInt()..(w * 0.46f).toInt()) px[y * w + x] = leftColor
            for (x in (w * 0.54f).toInt()..(w * 0.96f).toInt()) px[y * w + x] = rightColor
        }
        return ArrayFrame(w, h, px)
    }

    private fun withGlowOnFrame(src: Frame, g: Grid, r: Int, c: Int): ArrayFrame {
        val sw = src.width
        val sh = src.height
        val cell = minOf(g.dx, g.dy)
        val cx = g.cx(c); val cy = g.cy(r)
        val px = IntArray(sw * sh) { src.pixel(it % sw, it / sw) }
        val rIn2 = (0.36f * cell) * (0.36f * cell)
        val rOut2 = (0.52f * cell) * (0.52f * cell)
        val x0 = (cx - 0.55f * cell).toInt().coerceAtLeast(0)
        val x1 = (cx + 0.55f * cell).toInt().coerceAtMost(sw - 1)
        val y0 = (cy - 0.55f * cell).toInt().coerceAtLeast(0)
        val y1 = (cy + 0.55f * cell).toInt().coerceAtMost(sh - 1)
        for (y in y0..y1) {
            for (x in x0..x1) {
                val d2 = (x - cx) * (x - cx) + (y - cy) * (y - cy)
                if (d2 in rIn2..rOut2) {
                    px[y * sw + x] = 0xFFFBF0B4.toInt()
                }
            }
        }
        return ArrayFrame(sw, sh, px)
    }

    private fun compositeBannerAtKing(src: Frame, g: Grid, banner: Frame, anchorRow: Float = 8.0f): ArrayFrame {
        val sw = src.width
        val sh = src.height
        val px = IntArray(sw * sh) { src.pixel(it % sw, it / sw) }
        val left = (g.cx(4) - 246f).toInt()
        val top = (g.y0 + anchorRow * g.dy - 238f).toInt()
        for (by in 0 until banner.height) {
            val dy = top + by
            if (dy !in 0 until sh) continue
            for (bx in 0 until banner.width) {
                val dx = left + bx
                if (dx !in 0 until sw) continue
                px[dy * sw + dx] = banner.pixel(bx, by)
            }
        }
        return ArrayFrame(sw, sh, px)
    }

    private fun movePiecePatch(src: Frame, g: Grid, fromR: Int, fromC: Int, toR: Int, toC: Int): ArrayFrame {
        val sw = src.width
        val sh = src.height
        val px = IntArray(sw * sh) { src.pixel(it % sw, it / sw) }
        val rad = (minOf(g.dx, g.dy) * 0.42f).toInt()
        val fcx = g.cx(fromC).toInt(); val fcy = g.cy(fromR).toInt()
        val tcx = g.cx(toC).toInt(); val tcy = g.cy(toR).toInt()
        val wood = src.pixel((g.cx(4) + 0.45f * g.dx).toInt(), (g.cy(4) + 0.45f * g.dy).toInt())
        for (dy in -rad..rad) {
            for (dx in -rad..rad) {
                if (dx * dx + dy * dy > rad * rad) continue
                val sx = (fcx + dx).coerceIn(0, sw - 1)
                val sy = (fcy + dy).coerceIn(0, sh - 1)
                val tx = (tcx + dx).coerceIn(0, sw - 1)
                val ty = (tcy + dy).coerceIn(0, sh - 1)
                px[ty * sw + tx] = src.pixel(sx, sy)
                px[sy * sw + sx] = wood
            }
        }
        return ArrayFrame(sw, sh, px)
    }

    @Test fun opponentPassBannerWithGlowStillOnMyPieceFlipsToMyTurn() {
        val a = FrameAnalyzer()
        val g = Vision.detectGrid(board).first!!
        // 1) 내가(HAN) (6,4)를 두어 광원이 내 기물에 있음 -> 상대(CHO) 차례
        val myGlowBoard = withGlowOn(6, 4)
        val rOpp = settle(a, myGlowBoard) as FrameAnalyzer.Result.Stable
        assertEquals(HAN, rOpp.bottom)
        assertEquals(CHO, rOpp.turn)

        // 2) 상대(CHO)가 한수쉼 -> 광원은 여전히 내 기물(6,4)에 있지만 '한수쉼' 프레임 1장에서 즉시 HAN 차례 Stable 반환!
        val passFrame = withDarkPassPill(myGlowBoard, g, "한수쉼")
        val firstPass = a.analyze(passFrame)
        assertTrue("Pass frame 1 must immediately emit Stable, got $firstPass", firstPass is FrameAnalyzer.Result.Stable)
        assertEquals("Immediate pass flip must set turn=HAN", HAN, (firstPass as FrameAnalyzer.Result.Stable).turn)
        assertTrue("Subsequent pass frame must emit Unchanged", a.analyze(passFrame) is FrameAnalyzer.Result.Unchanged)

        // 3) '한수쉼' 알림이 사라진 뒤에도 광원은 여전히 내 기물(6,4)이지만 내 차례(HAN)를 유지(Unchanged)!
        repeat(4) {
            val after = a.analyze(myGlowBoard)
            assertTrue("After banner fades, must remain Unchanged (HAN), got $after", after is FrameAnalyzer.Result.Unchanged)
            assertEquals(HAN, a.stableTurn)
        }
    }

    @Test fun realPassBannerOccludingPalaceKingForManyFramesTriggersImmediateSearchAndNeverResets() {
        val big = load("start_big.jpg")
        val banner = load("pass_banner.jpg")
        val g = Vision.detectGrid(big).first!!
        val myGlowBig = withGlowOnFrame(big, g, 6, 4)

        // 실제 게임처럼 (8,4) 漢 궁을 '한수쉼' 배너로 가리면 recognize 가 board==null 을 반환하는지 확인
        val occluded = compositeBannerAtKing(myGlowBig, g, banner, anchorRow = 8.0f)
        val occRec = Vision.recognize(occluded, GridInfo(big.width, big.height, g, Vision.RF)).first
        assertNull("Expected occluded palace king frame to fail Vision.recognize (board==null)", occRec.board)

        val a = FrameAnalyzer()
        val rOpp = settle(a, myGlowBig) as FrameAnalyzer.Result.Stable
        assertEquals(HAN, rOpp.bottom)
        assertEquals(CHO, rOpp.turn)

        // 1) '한수쉼' 8프레임 연속 노출 (>2초): 1프레임 즉시 Stable(HAN), 2..8프레임 Unchanged (절대 NotBoard 금지!)
        val r1 = a.analyze(occluded)
        assertTrue("Frame 1 of occluded pass banner must immediately emit Stable, got $r1", r1 is FrameAnalyzer.Result.Stable)
        assertEquals(HAN, (r1 as FrameAnalyzer.Result.Stable).turn)
        assertTrue("Stable board must remain uncorrupted", rOpp.board.contentEquals(r1.board))
        for (i in 2..8) {
            val ri = a.analyze(occluded)
            assertTrue("Frame $i of persistent pass banner must emit Unchanged, got $ri", ri is FrameAnalyzer.Result.Unchanged)
        }

        // 2) 페이드아웃 직후 궁이 잠시 안 읽히는 프레임 2장(fails=1..2 < 8): Transient 유지, NotBoard 금지!
        val kingHidden = movePiecePatch(myGlowBig, g, 8, 4, 8, 4) // (8,4) 궁을 나무색으로 덮어 board==null 유도
        repeat(2) {
            val rt = a.analyze(kingHidden)
            assertTrue("Fade-out frame must stay Transient (never NotBoard), got $rt", rt is FrameAnalyzer.Result.Transient)
        }

        // 3) 배너가 완전히 사라진 뒤에도 광원이 내 기물(6,4)에 남지만 HAN 차례 유지!
        repeat(4) {
            val rf = a.analyze(myGlowBig)
            assertTrue("Post-banner frame must stay Unchanged, got $rf", rf is FrameAnalyzer.Result.Unchanged)
            assertEquals(HAN, a.stableTurn)
        }

        // 4) 漢 궁이 (9,3)으로 피신한 상태에서 배너가 (7,4)/(8,4)를 가려 rec.board!=null 인 손상 국면이 나오더라도
        //    손상 없는 stable 국면으로 즉시 Stable(HAN) 전환!
        val kingMoved = movePiecePatch(myGlowBig, g, 8, 4, 9, 3)
        val a2 = FrameAnalyzer()
        val rOpp2 = settle(a2, kingMoved) as FrameAnalyzer.Result.Stable
        assertEquals(CHO, rOpp2.turn)
        val occMoved = compositeBannerAtKing(kingMoved, g, banner, anchorRow = 8.0f)
        val rMovedPass = a2.analyze(occMoved)
        assertTrue("Pass banner with moved king must emit Stable immediately, got $rMovedPass", rMovedPass is FrameAnalyzer.Result.Stable)
        assertEquals(HAN, (rMovedPass as FrameAnalyzer.Result.Stable).turn)
        assertTrue("Returned board must match uncorrupted stable board", rOpp2.board.contentEquals(rMovedPass.board))
    }

    @Test fun hudBarFlipSignalsOpponentPassWhenTextWasMissed() {
        val a = FrameAnalyzer()
        val g = Vision.detectGrid(board).first!!
        val myGlow = withGlowOn(6, 4)
        // 상대(CHO) 차례 HUD 바
        val oppHud = withHudActiveSide(myGlow, g, CHO)
        val rOpp = settle(a, oppHud) as FrameAnalyzer.Result.Stable
        assertEquals(CHO, rOpp.turn)

        // 한수쉼 텍스트 프레임을 놓쳤더라도 하단 HUD 바가 HAN으로 반전되면 내 차례(HAN)로 전환!
        val myHud = withHudActiveSide(myGlow, g, HAN)
        val rMy = settle(a, myHud) as FrameAnalyzer.Result.Stable
        assertEquals("HUD flip from CHO to HAN must trigger my turn", HAN, rMy.turn)
    }

    @Test fun repetitionTrackerHandlesPassAndReadOnlyPonderPreview() {
        val tracker = RepetitionTracker()
        val init = Layouts.initial("EHEH", "EHEH", HAN)
        // 초 선공(CHO)으로 시작 -> 초가 중앙 졸(3,4->4,4) 이동 -> 한 차례(HAN)
        tracker.observe(init, HAN, HAN, CHO)
        val afterCho1 = init.copyOf().apply {
            this[4 * 9 + 4] = this[3 * 9 + 4]
            this[3 * 9 + 4] = 0
        }
        val s1 = tracker.observe(afterCho1, HAN, HAN, HAN)
        assertEquals(HAN, s1.inferredTurn)

        // 한이 (6,4->5,4) 이동 -> 초 차례(CHO)
        val afterHan1 = afterCho1.copyOf().apply {
            this[5 * 9 + 4] = this[6 * 9 + 4]
            this[6 * 9 + 4] = 0
        }
        val sOpp = tracker.observe(afterHan1, HAN, HAN, CHO)
        assertEquals(CHO, sOpp.inferredTurn)

        // Pondering preview: 초가 (4,4->4,5) 둔다고 가정해도 live tracker 상태는 변경되지 않아야 함
        val predFrom = 4 * 9 + 4
        val predTo = 4 * 9 + 5
        val predBoard = afterHan1.copyOf().apply {
            this[predTo] = this[predFrom]
            this[predFrom] = 0
        }
        val preview = tracker.previewAfterOpponentMove(afterHan1, predBoard, predFrom, predTo, HAN, HAN)
        assertEquals(HAN, preview.inferredTurn)
        assertEquals("Preview history must extend live history by 1 move", 3, preview.uciHistory.size)

        // 초가 실제로 '한수쉼' (보드는 afterHan1 그대로, 차례만 CHO -> HAN) -> 패스 UCI(<초 궁><초 궁>) 추가 확인
        val afterOppPass = tracker.observe(afterHan1, HAN, HAN, HAN)
        val choKingIdx = afterHan1.indexOfFirst { it == PK }
        val expectedPassUci = JanggiFen.screenMoveToUci(choKingIdx, choKingIdx, HAN)
        assertEquals("Pass move must record CHO king pass UCI", expectedPassUci, afterOppPass.uciHistory.lastOrNull())
        assertEquals(3, afterOppPass.uciHistory.size)
    }
}


