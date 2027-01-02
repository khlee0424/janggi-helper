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

    private class PonderEntry(
        val board: IntArray,
        val side: Int,
        val moves: List<CandidateMove>,
        val ponderedMs: Long,
        val complete: Boolean,
        val createdAtMs: Long
    )

    private val ponderLock = Any()
    private val ponderCache = ArrayDeque<PonderEntry>(4)
    private val PONDER_TTL_MS = 180_000L
    @Volatile private var activePonderBoard: IntArray? = null
    @Volatile private var lastPonderSourceBoard: IntArray? = null
    @Volatile private var lastPredictedOppUci: String = ""
    @Volatile private var lastKnownBottom: Int = 0
    @Volatile private var lastKnownTurn: Int = 0
    private var lastSettledFrameSeq: Long = -1L

    private fun storePonderEntry(entry: PonderEntry) {
        synchronized(ponderLock) {
            ponderCache.removeAll { it.side == entry.side && it.board.contentEquals(entry.board) }
            ponderCache.addFirst(entry)
            while (ponderCache.size > 3) ponderCache.removeLast()
        }
    }

    private fun findPonderEntry(board: IntArray, side: Int): PonderEntry? {
        val now = SystemClock.elapsedRealtime()
        synchronized(ponderLock) {
            ponderCache.removeAll { now - it.createdAtMs > PONDER_TTL_MS }
            return ponderCache.firstOrNull { it.side == side && it.board.contentEquals(board) }
        }
    }

    private fun clearPonderState() {
        synchronized(ponderLock) { ponderCache.clear() }
        activePonderBoard = null
        lastPonderSourceBoard = null
        lastPredictedOppUci = ""
        lastKnownBottom = 0
        lastKnownTurn = 0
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
                clearPonderState()
                repetitionTracker.reset()
                EngineRuntime.newGameAsync()
                clearOverlay()
                updateNotification()
                work?.post {
                    tickAt = Long.MAX_VALUE
                    lastSettledFrameSeq = -1L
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
            lastSettledFrameSeq = -1L
            analyzer.resetState()
            synchronized(frameLock) { setSurfaceActiveLocked(false) }
        }
        clearOverlay()
    }

    private fun resumeCaptureSurfaceAndSchedule(delayMs: Long) {
        work?.post {
            tickAt = Long.MAX_VALUE
            lastSettledFrameSeq = -1L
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
        lastSettledFrameSeq = -1L
        clearPonderState()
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
                val oppTurn = lastKnownTurn != 0 && lastKnownBottom != 0 && lastKnownTurn != lastKnownBottom
                schedule(if (oppTurn) 150L else 340L)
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
            clearPonderState()
            repetitionTracker.reset()
            EngineRuntime.newGameAsync()
            lastBoardMs = 0L
        }
    }

    private fun process() {
        if (!isActiveForCapture() || !EngineRuntime.initialized) return
        var frameSeq = -1L
        var skippedUnchanged = false
        val result: FrameAnalyzer.Result? = synchronized(frameLock) {
            val frame = keeper.latest() ?: return@synchronized null
            val seq = keeper.seq
            frameSeq = seq
            if (seq > 0L && seq == lastSettledFrameSeq) {
                skippedUnchanged = true
                return@synchronized null
            }
            try {
                analyzer.analyze(frame)
            } catch (_: Throwable) {
                FrameAnalyzer.Result.Transient
            }
        }
        if (!isActiveForCapture()) return
        val oppTurnNow = lastKnownTurn != 0 && lastKnownBottom != 0 && lastKnownTurn != lastKnownBottom
        if (skippedUnchanged) {
            if (oppTurnNow) schedule(500L)
            return
        }
        if (result == null) {
            schedule(500)
            return
        }
        when (result) {
            is FrameAnalyzer.Result.NotBoard -> { lastSettledFrameSeq = -1L; notBoard(); schedule(1200) }
            is FrameAnalyzer.Result.Transient -> { lastSettledFrameSeq = -1L; lastBoardMs = System.currentTimeMillis(); schedule(400) }
            is FrameAnalyzer.Result.Pending -> {
                lastSettledFrameSeq = -1L
                lastBoardMs = System.currentTimeMillis()
                if (result.boardChanged) {
                    analyzer.clearTurnLock()
                    clearOverlay()
                    // 예상 응수(activePonderBoard)와 일치하는 국면이 확정 중이면 Pondering을 끊지 않고 그대로 이어감
                    val cand = analyzer.currentCandidateBoard()
                    val pond = activePonderBoard
                    if (pond == null || cand == null || !pond.contentEquals(cand)) {
                        cancelCurrentSearch()
                    }
                }
                schedule(240)
            }
            is FrameAnalyzer.Result.Unchanged -> {
                lastSettledFrameSeq = frameSeq
                lastBoardMs = System.currentTimeMillis()
                if (oppTurnNow) schedule(500L)
            }
            is FrameAnalyzer.Result.Stable -> {
                lastSettledFrameSeq = frameSeq
                lastBoardMs = System.currentTimeMillis()
                GameWatchService.onBoardConfirmedInCapture()
                val board = result.board
                val mine = result.bottom
                lastKnownBottom = mine
                lastKnownTurn = result.turn
                val snap = repetitionTracker.observe(board, mine, mine, result.turn)
                val pos = Position(board, mine)
                if (result.turn != mine) {
                    // 상대 차례: 오버레이는 숨긴 채 상대 최선 2수 + 한수쉼 예상 응수 초심층 Pondering 실행
                    analyzer.clearTurnLock()
                    clearOverlay()
                    startOpponentPonder(board.copyOf(), mine)
                    schedule(500L)
                    return
                }
                lastPonderSourceBoard = null
                val noteParts = ArrayList<String>(3)
                if (MoveGen.isInCheck(pos, mine)) noteParts.add("장군 방어")
                if (snap.bannedUciMoves.isNotEmpty()) noteParts.add("반복수 자동제외 ${snap.bannedUciMoves.size}수")
                recommend(board.copyOf(), mine, snap, noteParts.joinToString(" · "))
            }
        }
    }

    /**
     * 상대가 고민하는 동안 상위 예상 착수 2가지(및 '한수쉼')에 대해 내 초심층 필승 응수를 선행 계산해
     * ponderCache 및 256MB 해시 테이블(TT)에 적재한다.
     */
    private fun startOpponentPonder(oppBoard: IntArray, mySide: Int) {
        if (lastPonderSourceBoard?.contentEquals(oppBoard) == true) return
        lastPonderSourceBoard = oppBoard.copyOf()
        val oppSide = -mySide
        val gen = ++searchGen
        FairyStockfish.stop()
        val watchdog = Runnable {
            if (gen == searchGen) FairyStockfish.stop()
        }
        main.postDelayed(watchdog, 18_500L)

        EngineRuntime.submitSearch {
            fun isCurrent(): Boolean = gen == searchGen && isActiveForCapture()
            try {
                if (!isCurrent()) return@submitSearch
                val oppBanned = repetitionTracker.computeBannedMoves(oppBoard, mySide, oppSide)
                val oppTop = EngineRuntime.engine.searchTopMoves(
                    position = Position(oppBoard.copyOf(), mySide),
                    side = oppSide,
                    timeMs = 1_100L,
                    topK = 2,
                    bannedUciMoves = oppBanned,
                    fastSeedOnly = true
                )
                if (!isCurrent()) return@submitSearch

                val oppLegal = MoveGen.legalMoves(Position(oppBoard.copyOf(), mySide), oppSide)
                val oppCands = ArrayList<Pair<Int, Int>>(3)
                val seenOpp = HashSet<String>(4)
                for (mv in oppTop) {
                    if (!mv.isPass && seenOpp.add(mv.uci)) oppCands.add(mv.from to mv.to)
                }
                val hintUci = lastPredictedOppUci
                if (hintUci.isNotEmpty() && hintUci !in seenOpp) {
                    val hp = JanggiFen.uciToScreenMove(hintUci, mySide)
                    if (hp != null && hp.first != hp.second && makeMove(hp.first, hp.second) in oppLegal) {
                        oppCands.add(hp)
                    }
                }
                val oppKingIdx = oppBoard.indexOfFirst { it == PK * oppSide }
                val canOppPass = oppKingIdx >= 0 && !MoveGen.isInCheck(Position(oppBoard, mySide), oppSide)
                if (oppCands.isEmpty() && !canOppPass) return@submitSearch

                fun ponderReplyFor(oppFrom: Int, oppTo: Int, budgetRank1Ms: Long, budgetRank2Ms: Long) {
                    if (!isCurrent()) return
                    val predBoard = oppBoard.copyOf()
                    if (oppFrom != oppTo) {
                        predBoard[oppTo] = predBoard[oppFrom]
                        predBoard[oppFrom] = 0
                    }
                    if (MoveGen.isInCheck(Position(predBoard, mySide), oppSide)) return
                    val legalMy = MoveGen.legalMoves(Position(predBoard, mySide), mySide)
                    if (legalMy.isEmpty()) return
                    val predSnap = repetitionTracker.previewAfterOpponentMove(
                        oppBoard = oppBoard,
                        predBoard = predBoard,
                        oppFrom = oppFrom,
                        oppTo = oppTo,
                        bottom = mySide,
                        mySide = mySide
                    )
                    activePonderBoard = predBoard
                    val t0 = SystemClock.elapsedRealtime()
                    val best1 = EngineRuntime.engine.searchSingleBest(
                        position = Position(predBoard.copyOf(), mySide),
                        side = mySide,
                        timeMs = budgetRank1Ms,
                        anchorFen = predSnap.anchorFen,
                        uciHistory = predSnap.uciHistory,
                        bannedUciMoves = predSnap.bannedUciMoves
                    )
                    val elapsed1 = SystemClock.elapsedRealtime() - t0
                    if (best1 != null && best1.depth >= 8) {
                        storePonderEntry(
                            PonderEntry(
                                board = predBoard.copyOf(),
                                side = mySide,
                                moves = listOf(best1.copy(rank = 1)),
                                ponderedMs = elapsed1,
                                complete = (legalMy.size == 1),
                                createdAtMs = SystemClock.elapsedRealtime()
                            )
                        )
                    }
                    if (!isCurrent() || best1 == null || legalMy.size < 2) return
                    if (best1.mateIn != null && best1.mateIn in 1..4) {
                        storePonderEntry(
                            PonderEntry(
                                board = predBoard.copyOf(),
                                side = mySide,
                                moves = listOf(best1.copy(rank = 1)),
                                ponderedMs = elapsed1,
                                complete = true,
                                createdAtMs = SystemClock.elapsedRealtime()
                            )
                        )
                        return
                    }
                    val best2 = EngineRuntime.engine.searchSingleBest(
                        position = Position(predBoard.copyOf(), mySide),
                        side = mySide,
                        timeMs = budgetRank2Ms,
                        anchorFen = predSnap.anchorFen,
                        uciHistory = predSnap.uciHistory,
                        bannedUciMoves = predSnap.bannedUciMoves + best1.uci
                    )
                    val elapsedTot = SystemClock.elapsedRealtime() - t0
                    val top2 = ArrayList<CandidateMove>(2)
                    top2.add(best1.copy(rank = 1))
                    if (best2 != null && best2.uci != best1.uci) {
                        top2.add(best2.copy(rank = 2))
                    }
                    storePonderEntry(
                        PonderEntry(
                            board = predBoard.copyOf(),
                            side = mySide,
                            moves = top2,
                            ponderedMs = elapsedTot,
                            complete = true,
                            createdAtMs = SystemClock.elapsedRealtime()
                        )
                    )
                }

                if ((oppTop.firstOrNull()?.isPass == true || oppCands.isEmpty()) && canOppPass) {
                    ponderReplyFor(oppKingIdx, oppKingIdx, 5_800L, 2_000L)
                    if (isCurrent() && oppCands.isNotEmpty()) {
                        ponderReplyFor(oppCands[0].first, oppCands[0].second, 3_400L, 1_200L)
                    }
                    return@submitSearch
                }
                // Step P2: 1순위 예상 착수에 5.8s + 2.0s 초심층 선행 수읽기
                ponderReplyFor(oppCands[0].first, oppCands[0].second, 5_800L, 2_000L)
                // Step P3: 2순위 예상 착수에 3.4s + 1.2s 선행 수읽기
                if (isCurrent() && oppCands.size >= 2) {
                    ponderReplyFor(oppCands[1].first, oppCands[1].second, 3_400L, 1_200L)
                }
                // Step P4: 상대 '한수쉼' 대비 선행 수읽기(3.0s + 1.0s)
                if (isCurrent() && canOppPass) {
                    ponderReplyFor(oppKingIdx, oppKingIdx, 3_000L, 1_000L)
                }
            } catch (_: Throwable) {
                // 선행 탐색 실패는 무시(본 차례 탐색이 정상 수행)
            } finally {
                activePonderBoard = null
                main.removeCallbacks(watchdog)
            }
        }
    }

    /** 단일 통합 초심층 필승 탐색: 3단계 중간 표시 없이 한 번에 최고 깊이 수읽기 결과를 출력한다. */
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
        val preHit = findPonderEntry(board, side)
        setStatus(
            when {
                inCheck -> "장군 방어 필승 수읽기 중..."
                preHit != null -> "예상적중 · 초심층 확정 수읽기 중..."
                else -> "초고수 필승 수읽기 중..."
            }
        )
        val watchdog = Runnable {
            if (gen == searchGen) FairyStockfish.stop()
        }
        main.postDelayed(watchdog, 8_600L)

        EngineRuntime.submitSearch {
            fun isCurrent(): Boolean = gen == searchGen && isActiveForCapture()
            fun publish(moves: List<CandidateMove>, stageTag: String) {
                lastPredictedOppUci = moves.firstOrNull()?.pvUci?.split(' ')?.getOrNull(1) ?: ""
                val visuals = EngineRuntime.buildVisuals(board, moves, stageTag)
                work?.post {
                    if (isCurrent()) analyzer.lockTurnForBoard(board, side)
                }
                main.post {
                    if (!isCurrent()) return@post
                    lastOverlayVisible = true
                    lastStatusText = ""
                    overlay?.apply {
                        state = OverlayState(visuals, baseNote)
                        visibility = View.VISIBLE
                        invalidate()
                    }
                }
            }

            try {
                if (!isCurrent()) return@submitSearch
                // FairyStockfish.stop() 으로 직전 중단된 Ponder 가 방금 저장한 부분 결과까지 재조회
                val hit = findPonderEntry(board, side)
                val legal = MoveGen.legalMoves(Position(board.copyOf(), side), side)
                if (legal.isEmpty()) {
                    setStatus(if (inCheck) "외통 (장군을 피할 수 없습니다)" else "둘 수 있는 합법수가 없습니다")
                    return@submitSearch
                }
                if (legal.size == 1) {
                    val onlyMove = EngineRuntime.engine.searchTopMoves(
                        position = Position(board.copyOf(), side),
                        side = side,
                        timeMs = 600L,
                        topK = 1,
                        anchorFen = snap.anchorFen,
                        uciHistory = snap.uciHistory,
                        bannedUciMoves = snap.bannedUciMoves,
                        fastSeedOnly = true
                    )
                    if (!isCurrent()) return@submitSearch
                    if (onlyMove.isNotEmpty()) publish(onlyMove, "필승")
                    return@submitSearch
                }

                // 상대 고민 시간에 이미 필승 외통수가 증명된 경우 즉시 출력
                if (hit != null && hit.complete && hit.moves.firstOrNull()?.let { it.mateIn != null && it.mateIn > 0 } == true) {
                    publish(hit.moves, "예상적중")
                    return@submitSearch
                }

                val budgetMs: Long
                val tag: String
                when {
                    hit != null && hit.complete && hit.ponderedMs >= 5_500L -> {
                        budgetMs = 2_200L
                        tag = "예상적중"
                    }
                    hit != null && hit.ponderedMs >= 1_400L -> {
                        budgetMs = (6_400L - (hit.ponderedMs * 65L / 100L)).coerceIn(2_400L, 4_800L)
                        tag = "예상적중"
                    }
                    else -> {
                        budgetMs = 5_400L
                        tag = "필승"
                    }
                }
                if (hit != null && preHit == null) {
                    setStatus("예상적중 · 초심층 확정 수읽기 중...")
                }

                val freshMoves = EngineRuntime.engine.searchTopMoves(
                    position = Position(board.copyOf(), side),
                    side = side,
                    timeMs = budgetMs,
                    topK = 2,
                    anchorFen = snap.anchorFen,
                    uciHistory = snap.uciHistory,
                    bannedUciMoves = snap.bannedUciMoves,
                    fastSeedOnly = false
                )
                if (!isCurrent()) return@submitSearch

                val finalMoves = if (hit != null && hit.moves.isNotEmpty()) {
                    if (freshMoves.isEmpty()) {
                        hit.moves
                    } else if (freshMoves[0].move == hit.moves[0].move &&
                        hit.moves[0].depth > freshMoves[0].depth &&
                        freshMoves[0].mateIn == null
                    ) {
                        val r1 = freshMoves[0].copy(rank = 1, depth = hit.moves[0].depth)
                        val r2 = freshMoves.getOrNull(1) ?: hit.moves.firstOrNull { it.move != r1.move }?.copy(rank = 2)
                        listOfNotNull(r1, r2)
                    } else if (freshMoves.size < 2) {
                        val r2 = hit.moves.firstOrNull { it.move != freshMoves[0].move }?.copy(rank = 2)
                        listOfNotNull(freshMoves[0].copy(rank = 1), r2)
                    } else {
                        freshMoves
                    }
                } else {
                    freshMoves
                }
                if (finalMoves.isEmpty()) {
                    setStatus(if (inCheck) "외통 (장군을 피할 수 없습니다)" else "둘 수 있는 합법수가 없습니다")
                    return@submitSearch
                }
                publish(finalMoves, tag)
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
