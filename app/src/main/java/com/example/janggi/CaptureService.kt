package com.example.janggi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import com.example.janggi.core.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Hardware GraphicBuffer를 즉시 반환하기 위한 2-슬롯 재사용 IntArray 스냅샷 풀.
 * android.media.Image 는 복사 직후 finally 에서 즉시 close() 되어 SurfaceFlinger/DMA-BUF 점유 시간이 < 2ms 로 유지된다.
 */
private class SnapshotPool {
    private class Slot : ClosableFrame {
        var buf = IntArray(0)
        override var width = 0
        override var height = 0
        var inUse = false
        override fun pixel(x: Int, y: Int): Int = buf[y * width + x]
        override fun close() {
            inUse = false
        }
    }

    private val slots = arrayOf(Slot(), Slot())

    fun copyFromRgbaImage(image: Image): ClosableFrame? {
        val w = image.width
        val h = image.height
        if (w <= 0 || h <= 0) return null
        val slot = slots.firstOrNull { !it.inUse } ?: slots[0]
        val total = w * h
        if (slot.buf.size != total) {
            slot.buf = IntArray(total)
        }
        val plane = image.planes[0]
        val src = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val dst = slot.buf
        if (pixelStride == 4) {
            var di = 0
            for (y in 0 until h) {
                var si = y * rowStride
                for (x in 0 until w) {
                    val r = src.get(si).toInt() and 255
                    val g = src.get(si + 1).toInt() and 255
                    val b = src.get(si + 2).toInt() and 255
                    dst[di++] = (255 shl 24) or (r shl 16) or (g shl 8) or b
                    si += 4
                }
            }
        } else {
            var di = 0
            for (y in 0 until h) {
                var si = y * rowStride
                for (x in 0 until w) {
                    val r = src.get(si).toInt() and 255
                    val g = src.get(si + 1).toInt() and 255
                    val b = src.get(si + 2).toInt() and 255
                    dst[di++] = (255 shl 24) or (r shl 16) or (g shl 8) or b
                    si += pixelStride
                }
            }
        }
        slot.width = w
        slot.height = h
        slot.inUse = true
        return slot
    }
}

class CaptureService : Service() {
    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_REDETECT = "redetect"
        const val ACTION_PAUSE = "pause"
        const val ACTION_RESUME = "resume"
        private const val CAPTURE_SHORT_EDGE_MAX = 720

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

        /** QHD+ 등 고해상도 단말에서 DMA-BUF/GPU 부하를 줄이기 위해 짧은 변을 720p(짝수) 이하로 축소 */
        internal fun computeCaptureSize(rawW: Int, rawH: Int): Pair<Int, Int> {
            if (rawW <= 0 || rawH <= 0) return Pair(720, 1280)
            val shortEdge = min(rawW, rawH)
            if (shortEdge <= CAPTURE_SHORT_EDGE_MAX) {
                val ew = (rawW and 1.inv()).coerceAtLeast(2)
                val eh = (rawH and 1.inv()).coerceAtLeast(2)
                return Pair(ew, eh)
            }
            val scale = CAPTURE_SHORT_EDGE_MAX.toFloat() / shortEdge.toFloat()
            val cw = (((rawW * scale).roundToInt()) and 1.inv()).coerceAtLeast(2)
            val ch = (((rawH * scale).roundToInt()) and 1.inv()).coerceAtLeast(2)
            return Pair(cw, ch)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val frameLock = Any()
    private val snapshotPool = SnapshotPool()
    private val surfaceAttached = AtomicBoolean(false)

    private var workThread: HandlerThread? = null
    private var work: Handler? = null
    private val repetitionTracker = RepetitionTracker()

    private var projection: MediaProjection? = null
    private var activeCallback: MediaProjection.Callback? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var rawDispW = 0
    private var rawDispH = 0
    private var capW = 0
    private var capH = 0
    @Volatile private var targetRawW = 0
    @Volatile private var targetRawH = 0
    private var pendingResizeRunnable: Runnable? = null

    private var overlay: OverlayView? = null
    private var wm: WindowManager? = null
    private var screenRxRegistered = false
    @Volatile private var screenInteractive = true
    @Volatile private var lastOverlayVisible = false
    @Volatile private var lastStatusText = ""

    private val keeper = FrameKeeper {
        val img = runCatching { reader?.acquireLatestImage() }.getOrNull() ?: return@FrameKeeper null
        try {
            snapshotPool.copyFromRgbaImage(img)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { img.close() }
        }
    }

    private val analyzer = FrameAnalyzer { gi ->
        getSharedPreferences("cfg", Context.MODE_PRIVATE).edit().putString("grid", gi.serialize()).apply()
        main.post {
            overlay?.apply {
                grid = gi.grid
                displayWidth = rawDispW
                displayHeight = rawDispH
                frameWidth = capW
                frameHeight = capH
            }
        }
    }

    @Volatile private var sessionId = 0
    @Volatile private var searchGen = 0
    @Volatile private var tickAt = Long.MAX_VALUE
    private val tick = Runnable {
        tickAt = Long.MAX_VALUE
        try {
            process()
        } catch (_: Throwable) {
            if (isActiveForCapture()) schedule(1000)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!isRunning) return
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    stopActiveWorkAndDetachSurface()
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    val interactive = getSystemService(PowerManager::class.java)?.isInteractive ?: true
                    if (interactive) {
                        screenInteractive = true
                        if (!paused && !isAutoStandby) {
                            resumeCaptureSurfaceAndSchedule(180L)
                        }
                    }
                }
            }
        }
    }

    private fun isActiveForCapture(): Boolean = isRunning && !paused && !isAutoStandby && screenInteractive

    /** work 스레드 전용: 다음 처리 예약(과거 시각 tickAt 무시, 중복 루프 방지) */
    private fun schedule(delayMs: Long) {
        val h = work ?: return
        if (!isActiveForCapture()) return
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
    private var restartable = false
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
                cancelCurrentSearch()
                repetitionTracker.reset()
                EngineRuntime.newGameAsync()
                clearOverlay()
                updateNotification()
                work?.post {
                    tickAt = Long.MAX_VALUE
                    analyzer.resetAll()
                    synchronized(frameLock) { setSurfaceActiveLocked(screenInteractive) }
                    if (screenInteractive) schedule(150)
                }
            }
            ACTION_STOP -> { restartable = true; stopSelf() }
        }
        return START_NOT_STICKY
    }

    private fun cancelCurrentSearch() {
        searchGen++
        EngineRuntime.cancelPendingSearches()
        FairyStockfish.stop()
    }

    /** 대기/일시정지/화면꺼짐 시 VirtualDisplay.surface 를 분리해 SurfaceFlinger 120Hz 미러링과 CPU 웨이크업을 0 으로 차단 */
    private fun setSurfaceActiveLocked(active: Boolean) {
        val d = display
        val r = reader
        if (active) {
            if (d != null && r != null && surfaceAttached.compareAndSet(false, true)) {
                runCatching { d.surface = r.surface }
            }
        } else {
            if (d != null && surfaceAttached.getAndSet(false)) {
                runCatching { d.surface = null }
            }
            // 분리 직후 Consumer 큐에 남아있는 GraphicBuffer 즉시 모두 반환
            if (r != null) {
                var drained = 0
                while (drained < 4) {
                    val img = runCatching { r.acquireLatestImage() }.getOrNull() ?: break
                    runCatching { img.close() }
                    drained++
                }
            }
            runCatching { keeper.close() }
        }
    }

    private fun stopActiveWorkAndDetachSurface() {
        cancelCurrentSearch()
        work?.removeCallbacks(tick)
        work?.post {
            tickAt = Long.MAX_VALUE
            analyzer.resetState()
            synchronized(frameLock) { setSurfaceActiveLocked(false) }
        }
        clearOverlay()
    }

    private fun resumeCaptureSurfaceAndSchedule(delayMs: Long) {
        work?.post {
            tickAt = Long.MAX_VALUE
            analyzer.resetState()
            synchronized(frameLock) { setSurfaceActiveLocked(true) }
            schedule(delayMs)
        }
    }

    private fun applyAutoStandby(standby: Boolean) {
        if (standby == isAutoStandby) return
        isAutoStandby = standby
        if (standby) {
            stopActiveWorkAndDetachSurface()
            updateNotification()
        } else {
            updateNotification()
            if (!paused && screenInteractive) {
                resumeCaptureSurfaceAndSchedule(160L)
            }
        }
    }

    private fun unregisterScreenReceiver() {
        if (screenRxRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            screenRxRegistered = false
        }
    }

    /** 이전 캡처 세션 리소스를 안전한 순서(surface=null -> display.release -> reader.close -> projection.stop)로 정리 */
    private fun cleanupCapture() {
        isRunning = false
        isAutoStandby = false
        if (instance === this) instance = null
        sessionId++
        cancelCurrentSearch()
        unregisterScreenReceiver()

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
        pendingResizeRunnable = null
        oldWork?.removeCallbacksAndMessages(null)
        oldThread?.quitSafely()

        val oldDisplay = display
        display = null
        surfaceAttached.set(false)
        // 반드시 Consumer(ImageReader)를 닫기 전에 Producer(VirtualDisplay.surface)를 먼저 분리·해제
        runCatching { oldDisplay?.surface = null }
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
        lastOverlayVisible = false
        lastStatusText = ""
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
        stopActiveWorkAndDetachSurface()
        updateNotification()
    }

    private fun resume() {
        if (!paused) return
        paused = false
        updateNotification()
        if (!isAutoStandby && screenInteractive) {
            resumeCaptureSurfaceAndSchedule(160L)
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
        // maxImages = 2 로 DMA-BUF 상주 메모리를 절반 이하로 축소 (즉시 close 되는 구조)
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        r.setOnImageAvailableListener({
            if (isActiveForCapture()) {
                schedule(340)
            } else {
                // 비활성 상태에서는 surface 가 분리돼야 하지만, 경계 시점 프레임이 도착했다면 즉시 반환
                val img = runCatching { r.acquireLatestImage() }.getOrNull()
                runCatching { img?.close() }
            }
        }, handler)
        return r
    }

    /** 연속된 onCapturedContentResize 이벤트를 250ms 디바운스하고, surface=null 이후 안전하게 재생성 */
    private fun resizeCapture(newRawW: Int, newRawH: Int, mySession: Int) {
        if (mySession != sessionId || newRawW <= 0 || newRawH <= 0) return
        val h = work ?: return
        targetRawW = newRawW
        targetRawH = newRawH
        pendingResizeRunnable?.let { h.removeCallbacks(it) }
        val r = Runnable {
            pendingResizeRunnable = null
            if (mySession != sessionId) return@Runnable
            val d = display ?: return@Runnable
            val rw = targetRawW
            val rh = targetRawH
            val (nw, nh) = computeCaptureSize(rw, rh)
            if (rw <= 0 || rh <= 0 || (rw == rawDispW && rh == rawDispH && nw == capW && nh == capH)) {
                return@Runnable
            }
            synchronized(frameLock) {
                val wasAttached = surfaceAttached.getAndSet(false)
                // 반드시 Surface 먼저 분리 -> Reader 닫기 -> 새 Reader 생성 -> resize -> 재연결
                runCatching { d.surface = null }
                runCatching { keeper.close() }
                runCatching { reader?.setOnImageAvailableListener(null, null) }
                runCatching { reader?.close() }

                val nr = createReader(nw, nh, h)
                reader = nr
                rawDispW = rw; rawDispH = rh
                capW = nw; capH = nh
                runCatching {
                    d.resize(nw, nh, resources.displayMetrics.densityDpi)
                }
                if (wasAttached && isActiveForCapture()) {
                    surfaceAttached.set(true)
                    runCatching { d.surface = nr.surface }
                }
                main.post {
                    if (mySession == sessionId) {
                        overlay?.apply {
                            displayWidth = rw
                            displayHeight = rh
                            frameWidth = nw
                            frameHeight = nh
                        }
                    }
                }
                analyzer.resetAll()
            }
            if (isActiveForCapture()) schedule(300)
        }
        pendingResizeRunnable = r
        h.postDelayed(r, 250L)
    }

    private fun start(intent: Intent) {
        cleanupCapture()
        val mySession = sessionId
        instance = this
        isRunning = true
        isAutoStandby = false
        screenInteractive = getSystemService(PowerManager::class.java)?.isInteractive ?: true

        paused = false; restartable = false
        getSystemService(NotificationManager::class.java).cancel(NOTI_IDLE)
        startForeground(NOTI_RUN, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
        screenRxRegistered = true

        val ht = HandlerThread("janggi-work", Process.THREAD_PRIORITY_BACKGROUND).also { it.start() }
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
        val rw = b.width(); val rh = b.height()
        val (cw, ch) = computeCaptureSize(rw, rh)
        rawDispW = rw; rawDispH = rh
        targetRawW = rw; targetRawH = rh
        capW = cw; capH = ch
        val r = createReader(cw, ch, h)
        synchronized(frameLock) { reader = r }
        val initSurface = if (screenInteractive) r.surface else null
        display = try {
            mp.createVirtualDisplay(
                "janggi", cw, ch, resources.displayMetrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, initSurface, null, null
            ).also {
                surfaceAttached.set(initSurface != null)
            }
        } catch (_: Throwable) {
            restartable = true
            return stopSelf()
        }

        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        analyzer.info = prefs.getString("grid", null)?.let { GridInfo.parse(it) }?.takeIf { it.w == cw && it.h == ch }
        wm = getSystemService(WindowManager::class.java)
        main.post {
            if (mySession != sessionId) return@post
            val v = OverlayView(this)
            v.grid = analyzer.info?.grid
            v.displayWidth = rw
            v.displayHeight = rh
            v.frameWidth = cw
            v.frameHeight = ch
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
            if (runCatching { wm?.addView(v, lp) }.isSuccess) {
                overlay = v
            }
        }

        GameWatchService.onCaptureStarted()

        EngineRuntime.ensureInitialized(this) {
            if (mySession == sessionId && isActiveForCapture()) {
                work?.post { schedule(120) }
            }
        }
    }

    private fun setStatus(s: String) {
        if (!isActiveForCapture()) return
        if (lastOverlayVisible && lastStatusText == s) return
        lastOverlayVisible = true
        lastStatusText = s
        main.post {
            if (!isActiveForCapture()) return@post
            overlay?.apply { status = s; state = null; visibility = View.VISIBLE; invalidate() }
        }
    }

    /** 오버레이의 모든 후보수·배너 제거 (이미 숨김 상태면 invalidate 생략) */
    private fun clearOverlay() {
        if (!lastOverlayVisible && lastStatusText.isEmpty()) return
        lastOverlayVisible = false
        lastStatusText = ""
        main.post {
            overlay?.apply { status = ""; state = null; visibility = View.GONE; invalidate() }
        }
    }

    /** 장기판이 아닌 화면: 후보수 제거 + 진행 중 수읽기 취소 */
    private fun notBoard() {
        cancelCurrentSearch()
        analyzer.clearTurnLock()
        clearOverlay()
        val now = System.currentTimeMillis()
        if (lastBoardMs != 0L && now - lastBoardMs > 90_000L) {
            repetitionTracker.reset()
            EngineRuntime.newGameAsync()
            lastBoardMs = 0L
        }
    }

    private fun process() {
        if (!isActiveForCapture() || !EngineRuntime.initialized) return
        val result: FrameAnalyzer.Result? = synchronized(frameLock) {
            val frame = keeper.latest() ?: return@synchronized null
            try {
                analyzer.analyze(frame)
            } catch (_: Throwable) {
                FrameAnalyzer.Result.Transient
            }
        }
        if (!isActiveForCapture()) return
        if (result == null) {
            schedule(500)
            return
        }
        when (result) {
            is FrameAnalyzer.Result.NotBoard -> { notBoard(); schedule(1200) }
            is FrameAnalyzer.Result.Transient -> { lastBoardMs = System.currentTimeMillis(); schedule(550) }
            is FrameAnalyzer.Result.Pending -> {
                lastBoardMs = System.currentTimeMillis()
                if (result.boardChanged) {
                    cancelCurrentSearch()
                    analyzer.clearTurnLock()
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
                val snap = repetitionTracker.observe(board, mine, mine, result.turn)
                val pos = Position(board, mine)
                // 상대 차례에는 0% CPU로 대기(오버레이 제거, 발열/쓰로틀링 방지로 내 차례 터보 깊이 극대화)
                if (result.turn != mine) {
                    cancelCurrentSearch()
                    analyzer.clearTurnLock()
                    clearOverlay()
                    return
                }
                val noteParts = ArrayList<String>(3)
                if (MoveGen.isInCheck(pos, mine)) noteParts.add("장군 방어")
                if (snap.bannedUciMoves.isNotEmpty()) noteParts.add("반복수 자동제외 ${snap.bannedUciMoves.size}수")
                recommend(board.copyOf(), mine, snap, noteParts.joinToString(" · "))
            }
        }
    }

    private fun recommend(
        board: IntArray,
        side: Int,
        snap: RepetitionTracker.StateSnapshot,
        baseNote: String
    ) {
        val gen = ++searchGen
        FairyStockfish.stop()
        val pos = Position(board, side)
        val inCheck = MoveGen.isInCheck(pos, side)
        setStatus(if (inCheck) "장군 방어 수읽기 중..." else "초고수 수읽기 중...")
        // 3단계 전체 마스터 워치독: 7.2초 상한(무한 탐색 Hang 원천 차단)
        val watchdog = Runnable {
            if (gen == searchGen) FairyStockfish.stop()
        }
        main.postDelayed(watchdog, 7_200L)

        EngineRuntime.submitSearch {
            fun isCurrent(): Boolean = gen == searchGen && isActiveForCapture()
            fun publish(moves: List<CandidateMove>, stageTag: String, suffix: String) {
                val fullNote = listOf(baseNote, suffix).filter { it.isNotEmpty() }.joinToString(" · ")
                val visuals = EngineRuntime.buildVisuals(board, moves, stageTag)
                work?.post {
                    if (isCurrent()) analyzer.lockTurnForBoard(board, side)
                }
                main.post {
                    if (!isCurrent()) return@post
                    lastOverlayVisible = true
                    lastStatusText = ""
                    overlay?.apply {
                        state = OverlayState(visuals, fullNote)
                        visibility = View.VISIBLE
                        invalidate()
                    }
                }
            }

            try {
                if (!isCurrent()) return@submitSearch
                val legalCount = MoveGen.legalMoves(Position(board.copyOf(), side), side).size

                // Stage 1 (700ms): 빠른 1차 표시 (MultiPV=2)
                val moves1 = EngineRuntime.engine.searchTopMoves(
                    position = Position(board.copyOf(), side),
                    side = side,
                    timeMs = 700L,
                    topK = 2,
                    anchorFen = snap.anchorFen,
                    uciHistory = snap.uciHistory,
                    bannedUciMoves = snap.bannedUciMoves,
                    fastSeedOnly = true
                )
                if (!isCurrent()) return@submitSearch
                if (moves1.isEmpty()) {
                    setStatus(if (inCheck) "외통 (장군을 피할 수 없습니다)" else "둘 수 있는 합법수가 없습니다")
                    return@submitSearch
                }
                val top1Mate = moves1[0].mateIn
                val stopAfterStage1 = legalCount <= 1 || (top1Mate != null && top1Mate in 1..3)
                publish(moves1, if (stopAfterStage1) "최종" else "1차", if (stopAfterStage1) "" else "심층분석중")
                if (stopAfterStage1) return@submitSearch

                // Stage 2 (2,300ms): Split-Beam MultiPV=1 (1순위 72% + 2순위 28%, 핫 TT 공유)
                val moves2 = EngineRuntime.engine.searchTopMoves(
                    position = Position(board.copyOf(), side),
                    side = side,
                    timeMs = 2_300L,
                    topK = 2,
                    anchorFen = snap.anchorFen,
                    uciHistory = snap.uciHistory,
                    bannedUciMoves = snap.bannedUciMoves,
                    fastSeedOnly = false
                )
                if (!isCurrent()) return@submitSearch
                val base2 = if (moves2.isNotEmpty()) moves2 else moves1
                val top2 = base2[0]
                val gap = if (base2.size >= 2) top2.scoreCp - base2[1].scoreCp else 999
                val skipStage3 = top2.mateIn != null ||
                    top2.proGames >= 15 ||
                    (top2.move == moves1[0].move && top2.depth >= 19 && gap >= 120)
                if (skipStage3) {
                    publish(base2, "최종", "")
                    return@submitSearch
                }
                publish(base2, "심층", "초심층검증중")

                // Stage 3 (2,500ms): 순수 단일빔 MultiPV=1 초심층 재검증 (핫 TT 활용)
                val best3 = EngineRuntime.engine.searchSingleBest(
                    position = Position(board.copyOf(), side),
                    side = side,
                    timeMs = 2_500L,
                    anchorFen = snap.anchorFen,
                    uciHistory = snap.uciHistory,
                    bannedUciMoves = snap.bannedUciMoves
                )
                if (!isCurrent()) return@submitSearch
                val finalMoves = if (best3 != null) {
                    if (best3.move == base2[0].move) {
                        listOfNotNull(best3.copy(rank = 1), base2.getOrNull(1))
                    } else {
                        listOf(best3.copy(rank = 1), base2[0].copy(rank = 2))
                    }
                } else {
                    base2
                }
                publish(finalMoves, "최종", "")
            } catch (_: Throwable) {
                if (isCurrent()) {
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
