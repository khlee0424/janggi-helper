package com.example.janggi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import com.example.janggi.core.*

/** MediaProjection 이미지를 복사 없이 읽는 Frame (RGBA_8888) */
private class ImageFrame(private val image: Image) : ClosableFrame {
    override fun close() = image.close()
    private val plane = image.planes[0]
    private val buf = plane.buffer
    private val rs = plane.rowStride
    override val width = image.width
    override val height = image.height
    override fun pixel(x: Int, y: Int): Int {
        val i = y * rs + x * 4
        val r = buf.get(i).toInt() and 255
        val g = buf.get(i + 1).toInt() and 255
        val b = buf.get(i + 2).toInt() and 255
        return (255 shl 24) or (r shl 16) or (g shl 8) or b
    }
}

class CaptureService : Service() {
    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_REDETECT = "redetect"
        const val ACTION_PAUSE = "pause"
        const val ACTION_RESUME = "resume"
        @Volatile var isRunning = false
        @Volatile var isPaused = false
        @Volatile var isAutoStandby = false
            private set
        @Volatile private var instance: CaptureService? = null
        private const val NOTI_RUN = 1
        private const val NOTI_IDLE = 2
        private const val CH = "janggi"

        fun setAutoStandby(standby: Boolean) {
            instance?.applyAutoStandby(standby)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val frameLock = Any()
    private var workThread: HandlerThread? = null
    private var work: Handler? = null
    private val repetitionTracker = RepetitionTracker()

    private var projection: MediaProjection? = null
    private var activeCallback: MediaProjection.Callback? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var capW = 0
    private var capH = 0
    private var overlay: OverlayView? = null
    private var wm: WindowManager? = null

    private val keeper = FrameKeeper {
        reader?.acquireLatestImage()?.let { ImageFrame(it) }
    }
    private val analyzer = FrameAnalyzer { gi ->
        getSharedPreferences("cfg", Context.MODE_PRIVATE).edit().putString("grid", gi.serialize()).apply()
        main.post { overlay?.grid = gi.grid }
    }

    @Volatile
    private var sessionId = 0
    @Volatile
    private var searchGen = 0
    @Volatile
    private var tickAt = Long.MAX_VALUE
    private val tick = Runnable {
        tickAt = Long.MAX_VALUE
        try {
            process()
        } catch (_: Throwable) {
            if (!paused && !isAutoStandby) schedule(1000)
        }
    }

    /** work 스레드 전용: 다음 처리 예약(과거 시각 tickAt 무시, 중복 루프 방지) */
    private fun schedule(delayMs: Long) {
        val h = work ?: return
        val now = SystemClock.uptimeMillis()
        val at = now + delayMs
        val cur = tickAt
        if (cur in now..at) return
        h.removeCallbacks(tick)
        tickAt = at
        h.postDelayed(tick, delayMs)
    }

    private var paused: Boolean
        get() = isPaused
        set(v) { isPaused = v }
    private var restartable = false     // 종료 후 알림에 '시작' 버튼을 남길지
    private var lastBoardMs = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val act = intent?.action
        if (act == ACTION_START) { start(intent); return START_NOT_STICKY }
        if (projection == null || work == null) { stopSelf(); return START_NOT_STICKY }
        when (act) {
            ACTION_PAUSE -> pause()
            ACTION_RESUME -> resume()
            ACTION_REDETECT -> {
                paused = false
                isAutoStandby = false
                searchGen++
                FairyStockfish.stop()
                repetitionTracker.reset()
                EngineRuntime.newGameAsync()
                clearOverlay()
                updateNotification()
                work?.post {
                    tickAt = Long.MAX_VALUE
                    analyzer.resetAll()
                    schedule(150)
                }
            }
            ACTION_STOP -> { restartable = true; stopSelf() }
        }
        return START_NOT_STICKY
    }

    private fun applyAutoStandby(standby: Boolean) {
        if (standby == isAutoStandby) return
        isAutoStandby = standby
        if (standby) {
            searchGen++
            FairyStockfish.stop()
            work?.removeCallbacks(tick)
            work?.post { tickAt = Long.MAX_VALUE; analyzer.resetState() }
            clearOverlay()
            updateNotification()
        } else {
            updateNotification()
            if (!paused) {
                work?.post {
                    tickAt = Long.MAX_VALUE
                    analyzer.resetState()
                    schedule(120)
                }
            }
        }
    }

    /** 이전 캡처 세션 리소스를 모두 정리(재시작 시 구 MediaProjection 의 onStop 이 새 세션을 죽이지 않도록 차단) */
    private fun cleanupCapture() {
        isRunning = false
        isAutoStandby = false
        if (instance === this) instance = null
        sessionId++
        searchGen++
        FairyStockfish.stop()

        val oldCb = activeCallback
        val oldProj = projection
        activeCallback = null
        projection = null
        if (oldProj != null && oldCb != null) {
            runCatching { oldProj.unregisterCallback(oldCb) }
        }

        val oldWork = work
        val oldThread = workThread
        work = null
        workThread = null
        oldWork?.removeCallbacksAndMessages(null)
        oldThread?.quitSafely()

        val oldDisplay = display
        display = null
        runCatching { oldDisplay?.release() }

        synchronized(frameLock) {
            runCatching { keeper.close() }
            runCatching { reader?.setOnImageAvailableListener(null, null) }
            runCatching { reader?.close() }
            reader = null
        }

        runCatching { oldProj?.stop() }

        val oldOverlay = overlay
        overlay = null
        if (oldOverlay != null) {
            main.post { runCatching { wm?.removeView(oldOverlay) } }
        }

        tickAt = Long.MAX_VALUE
        lastBoardMs = 0L
        analyzer.resetState()
        repetitionTracker.reset()
    }

    private fun pause() {
        if (paused) return
        paused = true
        searchGen++
        FairyStockfish.stop()
        work?.removeCallbacks(tick)
        work?.post { tickAt = Long.MAX_VALUE; analyzer.resetState() }
        clearOverlay()
        updateNotification()
    }

    private fun resume() {
        if (!paused) return
        paused = false
        updateNotification()
        // 일시정지 중에도 keeper.drain() 이 최신 화면을 유지하므로 바로 다시 분석 시작
        if (!isAutoStandby) {
            work?.post {
                tickAt = Long.MAX_VALUE
                analyzer.resetState()
                schedule(150)
            }
        }
    }

    private fun updateNotification() {
        if (projection == null) return
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTI_RUN, notification())
        }
    }

    private fun ensureChannel() {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CH, "장기 추천", NotificationManager.IMPORTANCE_LOW))
    }

    /** 실행 중/일시정지/자동대기 상태의 알림. 왼쪽 버튼 = 일시정지 ↔ 시작(재개) 토글, 오른쪽 = 종료 */
    private fun notification(): Notification {
        ensureChannel()
        fun pi(a: String) = PendingIntent.getService(
            this, a.hashCode(), Intent(this, CaptureService::class.java).setAction(a),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val title = when {
            paused -> "장기 추천 일시정지됨"
            isAutoStandby -> "장기 추천 자동 대기 중"
            else -> "장기 추천 실행 중"
        }
        val text = when {
            paused -> "왼쪽 '시작'을 누르면 다시 추천합니다"
            isAutoStandby -> "장기 게임으로 전환하면 허용창 없이 즉시 재개합니다"
            else -> "장기판이 보일 때만 1순위 빨간색 · 2순위 주황색으로 추천합니다"
        }
        val b = Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
        if (paused) b.addAction(Notification.Action.Builder(null, "시작", pi(ACTION_RESUME)).build())
        else b.addAction(Notification.Action.Builder(null, "일시정지", pi(ACTION_PAUSE)).build())
        if (!paused) b.addAction(Notification.Action.Builder(null, "다시 인식", pi(ACTION_REDETECT)).build())
        b.addAction(Notification.Action.Builder(null, "종료", pi(ACTION_STOP)).build())
        return b.build()
    }

    /** 종료 후 남기는 알림: 앱을 열지 않고도 '시작'으로 다시 시작 (전체 화면 캡처 허용창만 표시) */
    private fun postIdleNotification() {
        ensureChannel()
        val pi = PendingIntent.getActivity(
            this, 77, Intent(this, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("장기 추천 종료됨")
            .setContentText("왼쪽 '시작'을 누르면 앱을 열지 않고 다시 시작합니다")
            .setContentIntent(pi)
            .setAutoCancel(false)
            .addAction(Notification.Action.Builder(null, "시작", pi).build())
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTI_IDLE, n)
    }

    private fun createReader(w: Int, h: Int, handler: Handler): ImageReader {
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 4)
        r.setOnImageAvailableListener({
            if (paused || isAutoStandby) {
                synchronized(frameLock) { keeper.drain() }
            } else {
                schedule(320)
            }
        }, handler)
        return r
    }

    private fun resizeCapture(newW: Int, newH: Int, mySession: Int) {
        if (mySession != sessionId || newW <= 0 || newH <= 0 || (newW == capW && newH == capH)) return
        val h = work ?: return
        val d = display ?: return
        h.post {
            if (mySession != sessionId) return@post
            synchronized(frameLock) {
                keeper.close()
                runCatching { reader?.setOnImageAvailableListener(null, null) }
                runCatching { reader?.close() }
                val nr = createReader(newW, newH, h)
                reader = nr
                capW = newW; capH = newH
                main.post {
                    if (mySession == sessionId) {
                        overlay?.frameWidth = newW
                        overlay?.frameHeight = newH
                    }
                }
                runCatching {
                    d.resize(newW, newH, resources.displayMetrics.densityDpi)
                    d.surface = nr.surface
                }
                analyzer.resetAll()
            }
            if (!paused && !isAutoStandby) schedule(300)
        }
    }

    private fun start(intent: Intent) {
        // 기존 세션이 살아 있을 때(예: 최근 앱에서 닫고 다시 '시작'을 누른 경우) 먼저 깨끗이 정리
        cleanupCapture()
        val mySession = sessionId
        instance = this
        isRunning = true
        isAutoStandby = false

        paused = false; restartable = false
        getSystemService(NotificationManager::class.java).cancel(NOTI_IDLE)
        startForeground(NOTI_RUN, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val ht = HandlerThread("janggi-work").also { it.start() }
        val h = Handler(ht.looper)
        workThread = ht
        work = h

        val code = intent.getIntExtra("code", 0)
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>("data")
        if (data == null) { restartable = true; return stopSelf() }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = try {
            mpm.getMediaProjection(code, data)
        } catch (_: Throwable) {
            null
        }
        if (mp == null) { restartable = true; return stopSelf() }
        projection = mp

        val cb = object : MediaProjection.Callback() {
            override fun onStop() {
                main.post {
                    if (mySession == sessionId) {
                        restartable = true
                        stopSelf()
                    }
                }
            }

            override fun onCapturedContentResize(width: Int, height: Int) {
                resizeCapture(width, height, mySession)
            }
        }
        activeCallback = cb
        mp.registerCallback(cb, main)

        val b = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val w = b.width(); val hPx = b.height()
        capW = w; capH = hPx
        val r = createReader(w, hPx, h)
        synchronized(frameLock) { reader = r }
        display = try {
            mp.createVirtualDisplay(
                "janggi", w, hPx, resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null
            )
        } catch (_: Throwable) {
            restartable = true
            return stopSelf()
        }

        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        analyzer.info = prefs.getString("grid", null)?.let { GridInfo.parse(it) }?.takeIf { it.w == w && it.h == hPx }
        wm = getSystemService(WindowManager::class.java)
        main.post {
            if (mySession != sessionId) return@post
            val v = OverlayView(this)
            v.grid = analyzer.info?.grid
            v.frameWidth = w
            v.frameHeight = hPx
            v.visibility = View.GONE
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            wm!!.addView(v, lp)
            overlay = v
        }

        GameWatchService.onCaptureStarted()

        EngineRuntime.ensureInitialized(this) {
            if (mySession == sessionId && !paused && !isAutoStandby) {
                work?.post { schedule(120) }
            }
        }
    }

    private fun setStatus(s: String) = main.post {
        if (paused || isAutoStandby) return@post
        overlay?.apply { status = s; state = null; visibility = View.VISIBLE; invalidate() }
    }

    /** 오버레이의 모든 후보수·배너 제거 */
    private fun clearOverlay() = main.post {
        overlay?.apply { status = ""; state = null; visibility = View.GONE; invalidate() }
    }

    /** 장기판이 아닌 화면: 후보수 제거 + 진행 중 수읽기 취소 */
    private fun notBoard() {
        searchGen++
        FairyStockfish.stop()
        clearOverlay()
        val now = System.currentTimeMillis()
        if (lastBoardMs != 0L && now - lastBoardMs > 90_000L) {
            // 오래 장기판을 떠났다면 새 대국으로 간주
            repetitionTracker.reset()
            EngineRuntime.newGameAsync()
            lastBoardMs = 0L
        }
    }

    private fun process() {
        if (paused || isAutoStandby || !EngineRuntime.initialized) return
        val result: FrameAnalyzer.Result? = synchronized(frameLock) {
            val frame = keeper.latest() ?: return@synchronized null
            try {
                analyzer.analyze(frame)
            } catch (_: Throwable) {
                FrameAnalyzer.Result.Transient
            }
        }
        if (paused || isAutoStandby) return
        if (result == null) {
            // 아직 첫 화면 프레임이 오지 않았으면 잠시 뒤 재확인 (VirtualDisplay.surface 를 건드리지 않음)
            schedule(500)
            return
        }
        when (result) {
            is FrameAnalyzer.Result.NotBoard -> { notBoard(); schedule(1200) }
            is FrameAnalyzer.Result.Transient -> { lastBoardMs = System.currentTimeMillis(); schedule(550) }
            is FrameAnalyzer.Result.Pending -> {
                lastBoardMs = System.currentTimeMillis()
                if (result.boardChanged) {
                    // 착수 직후: 기존 추천 화살표를 즉시 지워 새 광원 판별을 방해하지 않게 함
                    searchGen++
                    FairyStockfish.stop()
                    clearOverlay()
                }
                schedule(340)
            }
            is FrameAnalyzer.Result.Unchanged -> { lastBoardMs = System.currentTimeMillis() }
            is FrameAnalyzer.Result.Stable -> {
                lastBoardMs = System.currentTimeMillis()
                GameWatchService.onBoardConfirmedInCapture()
                val board = result.board
                val mine = result.bottom
                // 양쪽 수를 모두 반복 금지 히스토리에 반영
                val snap = repetitionTracker.observe(board, mine, mine, result.turn)
                val pos = Position(board, mine)
                // 상대 차례(내 말에 광원이 있거나 상대 궁 장군 또는 상대 선공)에는 수읽기를 하지 않고 오버레이 제거
                if (result.turn != mine) {
                    searchGen++
                    FairyStockfish.stop()
                    clearOverlay()
                    return
                }
                val noteParts = ArrayList<String>(2)
                if (MoveGen.isInCheck(pos, mine)) noteParts.add("장군 방어")
                if (snap.bannedUciMoves.isNotEmpty()) noteParts.add("반복수 자동제외 ${snap.bannedUciMoves.size}수")
                recommend(board, mine, snap, noteParts.joinToString(" · "))
            }
        }
    }

    private fun recommend(
        board: IntArray,
        side: Int,
        snap: RepetitionTracker.StateSnapshot,
        note: String
    ) {
        val gen = ++searchGen
        FairyStockfish.stop()
        setStatus(if (MoveGen.isInCheck(Position(board, side), side)) "장군 방어 수읽기 중..." else "초고수 수읽기 중...")
        // 무한 수읽기(Hang) 방지 워치독: 8초 이상 걸리면 네이티브 탐색 강제 중단
        val watchdog = Runnable {
            if (gen == searchGen) FairyStockfish.stop()
        }
        main.postDelayed(watchdog, 8000L)
        EngineRuntime.run {
            try {
                if (gen != searchGen || paused || isAutoStandby) return@run
                val topMoves = EngineRuntime.engine.searchTopMoves(
                    position = Position(board.copyOf(), side),
                    side = side,
                    timeMs = 2500L,
                    topK = 2,
                    anchorFen = snap.anchorFen,
                    uciHistory = snap.uciHistory,
                    bannedUciMoves = snap.bannedUciMoves
                )
                if (gen != searchGen || paused || isAutoStandby) return@run
                if (topMoves.isEmpty()) {
                    val inCheck = MoveGen.isInCheck(Position(board, side), side)
                    setStatus(if (inCheck) "외통 (장군을 피할 수 없습니다)" else "둘 수 있는 합법수가 없습니다")
                    return@run
                }

                val visuals = EngineRuntime.buildVisuals(board, topMoves)
                main.post {
                    if (paused || isAutoStandby || gen != searchGen) return@post
                    overlay?.apply {
                        state = OverlayState(visuals, note)
                        visibility = View.VISIBLE
                        invalidate()
                    }
                }
            } catch (_: Throwable) {
                if (gen == searchGen && !paused && !isAutoStandby) {
                    work?.post { analyzer.resetState(); schedule(500) }
                }
            } finally {
                main.removeCallbacks(watchdog)
            }
        }
    }

    override fun onDestroy() {
        cleanupCapture()
        if (restartable && !GameWatchService.isRunning) postIdleNotification()
        super.onDestroy()
    }
}
