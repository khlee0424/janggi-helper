package com.example.janggi

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.example.janggi.core.FairyStockfish
import com.example.janggi.core.ForegroundGameTracker
import com.example.janggi.core.Frame
import com.example.janggi.core.FrameAnalyzer
import com.example.janggi.core.GridInfo
import com.example.janggi.core.MonitorMode
import com.example.janggi.core.MoveGen
import com.example.janggi.core.Position
import com.example.janggi.core.RepetitionTracker
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

private class BitmapFrame(private val bmp: Bitmap) : Frame {
    override val width: Int = bmp.width
    override val height: Int = bmp.height
    override fun pixel(x: Int, y: Int): Int = bmp.getPixel(x, y)
}

/**
 * 접근성 기반 자동 게임 감지 및 무대화상자 화면 인식 서비스.
 * - 지정된/감지된 장기 게임이 전면에 있을 때만 takeScreenshot()으로 화면을 분석한다.
 * - 게임을 벗어나거나 화면이 꺼지면 오버레이와 알림을 숨기고 캡처를 완전히 중단한다.
 * - 자동 터치/제스처 주입(dispatchGesture) 기능은 일절 포함하지 않는다.
 */
class AutoCaptureAccessibilityService : AccessibilityService() {
    companion object {
        const val ACTION_AUTO_PAUSE = "com.example.janggi.AUTO_PAUSE"
        const val ACTION_AUTO_RESUME = "com.example.janggi.AUTO_RESUME"
        const val ACTION_AUTO_REDETECT = "com.example.janggi.AUTO_REDETECT"
        const val ACTION_AUTO_MUTE_SESSION = "com.example.janggi.AUTO_MUTE_SESSION"
        const val ACTION_AUTO_RELOAD_CONFIG = "com.example.janggi.AUTO_RELOAD_CONFIG"

        private const val CH_AUTO = "janggi_auto"
        private const val NOTI_AUTO = 101

        @Volatile var isConnected = false
        @Volatile var isAutoPaused = false
    }

    private val main = Handler(Looper.getMainLooper())
    private var workThread: HandlerThread? = null
    private var work: Handler? = null
    private var screenshotExec: ExecutorService? = null
    private var wm: WindowManager? = null
    private var overlay: OverlayView? = null

    private lateinit var tracker: ForegroundGameTracker
    private val labelCache = ConcurrentHashMap<String, String>()
    private val repetitionTracker = RepetitionTracker()
    private val analyzer = FrameAnalyzer { gi ->
        getSharedPreferences("cfg", Context.MODE_PRIVATE).edit().putString("grid", gi.serialize()).apply()
        main.post { overlay?.grid = gi.grid }
    }

    @Volatile private var mutedForSession = false
    @Volatile private var searchGen = 0
    @Volatile private var lastBoardMs = 0L
    @Volatile private var lastShotAt = 0L
    @Volatile private var lastProbeAt = 0L
    @Volatile private var screenshotInFlight = false
    @Volatile private var inFlightSince = 0L
    @Volatile private var pendingProbe = false
    @Volatile private var tickAt = Long.MAX_VALUE

    private var controlRxRegistered = false
    private var screenRxRegistered = false

    private val minIntervalMs: Long
        get() = if (Build.VERSION.SDK_INT >= 33) 430L else 1050L

    private val captureRunnable = Runnable {
        tickAt = Long.MAX_VALUE
        try {
            captureTick()
        } catch (_: Throwable) {
            screenshotInFlight = false
            if (isConnected && !isAutoPaused && !mutedForSession && tracker.currentMode() == MonitorMode.ACTIVE_GAME) {
                scheduleCapture(1200L)
            }
        }
    }

    private val controlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!isConnected) return
            when (intent?.action) {
                ACTION_AUTO_PAUSE -> {
                    isAutoPaused = true
                    cancelActiveWork(clearNoti = false)
                    updateNotification()
                }
                ACTION_AUTO_RESUME -> {
                    isAutoPaused = false
                    mutedForSession = false
                    if (tracker.currentMode() == MonitorMode.ACTIVE_GAME) {
                        updateNotification()
                        work?.post { analyzer.resetState(); scheduleCapture(200L) }
                    }
                }
                ACTION_AUTO_REDETECT -> {
                    isAutoPaused = false
                    mutedForSession = false
                    searchGen++
                    FairyStockfish.stop()
                    repetitionTracker.reset()
                    EngineRuntime.newGameAsync()
                    clearOverlay()
                    if (tracker.currentMode() == MonitorMode.ACTIVE_GAME) updateNotification()
                    work?.post { analyzer.resetAll(); scheduleCapture(200L) }
                }
                ACTION_AUTO_MUTE_SESSION -> {
                    mutedForSession = true
                    cancelActiveWork(clearNoti = true)
                }
                ACTION_AUTO_RELOAD_CONFIG -> {
                    val prevMode = tracker.currentMode()
                    loadConfigIntoTracker()
                    val newMode = tracker.currentMode()
                    handleModeTransition(prevMode, newMode)
                }
            }
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!isConnected) return
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    val prevMode = tracker.currentMode()
                    val newMode = tracker.onScreenInteractive(false)
                    handleModeTransition(prevMode, newMode)
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    val pm = getSystemService(PowerManager::class.java)
                    if (pm?.isInteractive == true) {
                        val prevMode = tracker.currentMode()
                        val newMode = tracker.onScreenInteractive(true)
                        handleModeTransition(prevMode, newMode)
                    }
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        teardown()

        tracker = ForegroundGameTracker(packageName)
        loadConfigIntoTracker()
        val pm = getSystemService(PowerManager::class.java)
        tracker.onScreenInteractive(pm?.isInteractive ?: true)

        isConnected = true
        isAutoPaused = false
        mutedForSession = false

        val ht = HandlerThread("janggi-auto-work").also { it.start() }
        workThread = ht
        work = Handler(ht.looper)
        screenshotExec = Executors.newSingleThreadExecutor()

        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        analyzer.info = prefs.getString("grid", null)?.let { GridInfo.parse(it) }

        registerReceivers()
        attachOverlay()

        EngineRuntime.ensureInitialized(this) {
            if (isConnected && tracker.currentMode() == MonitorMode.ACTIVE_GAME && !isAutoPaused && !mutedForSession) {
                work?.post { scheduleCapture(250L) }
            }
        }
    }

    private fun registerReceivers() {
        val ctrlFilter = IntentFilter().apply {
            addAction(ACTION_AUTO_PAUSE)
            addAction(ACTION_AUTO_RESUME)
            addAction(ACTION_AUTO_REDETECT)
            addAction(ACTION_AUTO_MUTE_SESSION)
            addAction(ACTION_AUTO_RELOAD_CONFIG)
        }
        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(controlReceiver, ctrlFilter, Context.RECEIVER_NOT_EXPORTED)
            registerReceiver(screenReceiver, screenFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(controlReceiver, ctrlFilter)
            registerReceiver(screenReceiver, screenFilter)
        }
        controlRxRegistered = true
        screenRxRegistered = true
    }

    private fun loadConfigIntoTracker() {
        val apps = runCatching { AutoConfigStore.queryLaunchableApps(this) }.getOrDefault(emptyList())
        val autoJanggi = apps.filter { it.isLikelyJanggi }.mapTo(LinkedHashSet()) { it.packageName }
        for (app in apps) {
            labelCache[app.packageName] = app.label
        }
        tracker.homePackages = runCatching { AutoConfigStore.queryHomePackages(this) }.getOrDefault(emptySet())
        tracker.imePackages = runCatching { AutoConfigStore.queryImePackages(this) }.getOrDefault(emptySet())
        tracker.autoDetectedJanggi = autoJanggi
        tracker.explicitSelected = AutoConfigStore.getSelected(this)
        tracker.explicitExcluded = AutoConfigStore.getExcluded(this)
        tracker.learnedPackages.clear()
        tracker.learnedPackages.addAll(AutoConfigStore.getLearned(this))
        tracker.autoLearnUnknownApps = AutoConfigStore.isAutoLearnEnabled(this)
        tracker.alwaysAllApps = AutoConfigStore.isAlwaysAllEnabled(this)
    }

    private fun attachOverlay() {
        val windowMgr = getSystemService(WindowManager::class.java)
        wm = windowMgr
        main.post {
            if (!isConnected) return@post
            val old = overlay
            if (old != null) runCatching { windowMgr.removeView(old) }
            val v = OverlayView(this)
            v.grid = analyzer.info?.grid
            v.visibility = View.GONE
            val baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

            val primaryLp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                baseFlags,
                PixelFormat.TRANSLUCENT
            ).apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }

            val added = runCatching {
                windowMgr.addView(v, primaryLp)
                true
            }.getOrDefault(false)

            if (added) {
                overlay = v
            } else if (Settings.canDrawOverlays(this)) {
                val fallbackLp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    baseFlags,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
                if (runCatching { windowMgr.addView(v, fallbackLp) }.isSuccess) {
                    overlay = v
                }
            }
        }
    }

    private fun loadAppLabel(pkg: String): String =
        runCatching {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault("")

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!isConnected || event == null || !::tracker.isInitialized) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString()
        val type = event.eventType

        val label = labelCache.computeIfAbsent(pkg) { loadAppLabel(it) }
        if (label.isNotEmpty()) {
            tracker.registerRuntimeLabel(pkg, label)
        } else {
            tracker.registerRuntimeLabel(pkg, "")
        }

        when (type) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val prevPkg = tracker.currentAppPkg
                val prevMode = tracker.currentMode()
                val newMode = tracker.onWindowEvent(pkg, cls)
                if (tracker.currentAppPkg != prevPkg || newMode != prevMode) {
                    if (tracker.currentAppPkg != prevPkg) {
                        mutedForSession = false
                    }
                    handleModeTransition(prevMode, newMode)
                }
            }
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                if (tracker.currentAppPkg == null) {
                    val prevMode = tracker.currentMode()
                    val newMode = tracker.onWindowEvent(pkg, null)
                    if (newMode != prevMode) {
                        handleModeTransition(prevMode, newMode)
                        return
                    }
                }
                when (tracker.currentMode()) {
                    MonitorMode.ACTIVE_GAME -> {
                        if (!isAutoPaused && !mutedForSession && !CaptureService.isRunning) {
                            work?.post { scheduleCapture(450L, isProbe = false) }
                        }
                    }
                    MonitorMode.PROBE_UNKNOWN -> {
                        if (!isAutoPaused && !mutedForSession && !CaptureService.isRunning) {
                            val now = SystemClock.uptimeMillis()
                            if (now - lastProbeAt >= 3500L) {
                                lastProbeAt = now
                                work?.post { scheduleCapture(1100L, isProbe = true) }
                            }
                        }
                    }
                    MonitorMode.INACTIVE -> Unit
                }
            }
        }
    }

    private fun handleModeTransition(prevMode: MonitorMode, newMode: MonitorMode) {
        when {
            newMode == MonitorMode.ACTIVE_GAME -> {
                if (!mutedForSession && !CaptureService.isRunning) {
                    if (!isAutoPaused) updateNotification()
                    work?.post {
                        analyzer.resetState()
                        scheduleCapture(350L, isProbe = false)
                    }
                }
            }
            newMode == MonitorMode.PROBE_UNKNOWN -> {
                if (prevMode == MonitorMode.ACTIVE_GAME) {
                    cancelActiveWork(clearNoti = true)
                }
                if (!isAutoPaused && !mutedForSession && !CaptureService.isRunning) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastProbeAt >= 2000L) {
                        lastProbeAt = now
                        work?.post {
                            analyzer.resetState()
                            scheduleCapture(1100L, isProbe = true)
                        }
                    }
                }
            }
            else -> {
                // INACTIVE
                cancelActiveWork(clearNoti = true)
            }
        }
    }

    private fun cancelActiveWork(clearNoti: Boolean) {
        searchGen++
        FairyStockfish.stop()
        pendingProbe = false
        work?.post {
            work?.removeCallbacks(captureRunnable)
            tickAt = Long.MAX_VALUE
            analyzer.resetState()
        }
        clearOverlay()
        if (clearNoti) dismissNotification()
    }

    private fun scheduleCapture(delayMs: Long, isProbe: Boolean = false) {
        val h = work ?: return
        if (!isConnected || isAutoPaused || mutedForSession || CaptureService.isRunning) return
        val mode = tracker.currentMode()
        if (mode == MonitorMode.INACTIVE) return
        val safeDelay = delayMs.coerceAtLeast(100L)
        val now = SystemClock.uptimeMillis()
        val at = now + safeDelay
        val cur = tickAt
        if (!isProbe && pendingProbe) {
            pendingProbe = false
        } else if (cur in now..at) {
            return
        } else {
            pendingProbe = isProbe
        }
        h.removeCallbacks(captureRunnable)
        tickAt = at
        h.postDelayed(captureRunnable, safeDelay)
    }

    private fun captureTick() {
        if (!isConnected || isAutoPaused || mutedForSession || CaptureService.isRunning) {
            clearOverlay()
            return
        }
        val mode = tracker.currentMode()
        if (mode == MonitorMode.INACTIVE) {
            cancelActiveWork(clearNoti = true)
            return
        }
        if (!EngineRuntime.initialized) {
            scheduleCapture(400L, isProbe = (mode == MonitorMode.PROBE_UNKNOWN))
            return
        }

        val now = SystemClock.uptimeMillis()
        if (screenshotInFlight) {
            if (now - inFlightSince < 3000L) {
                scheduleCapture(450L, isProbe = pendingProbe)
                return
            }
            screenshotInFlight = false
        }
        val sinceLast = now - lastShotAt
        if (sinceLast < minIntervalMs) {
            scheduleCapture(minIntervalMs - sinceLast + 20L, isProbe = pendingProbe)
            return
        }

        val reqPkg = tracker.currentAppPkg ?: return
        val reqMode = mode
        val exec = screenshotExec ?: return
        screenshotInFlight = true
        inFlightSince = now
        lastShotAt = now

        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            exec,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    var sw: Bitmap? = null
                    val hw = screenshot.hardwareBuffer
                    try {
                        val hwBmp = Bitmap.wrapHardwareBuffer(hw, screenshot.colorSpace)
                        if (hwBmp != null) {
                            try {
                                sw = hwBmp.copy(Bitmap.Config.ARGB_8888, false)
                            } finally {
                                hwBmp.recycle()
                            }
                        }
                    } catch (_: Throwable) {
                        sw?.recycle()
                        sw = null
                    } finally {
                        runCatching { hw.close() }
                    }

                    val h = work
                    val finalBmp = sw
                    if (finalBmp == null || h == null) {
                        finalBmp?.recycle()
                        screenshotInFlight = false
                        if (reqMode == MonitorMode.ACTIVE_GAME) {
                            h?.post { scheduleCapture(900L, isProbe = false) }
                        }
                        return
                    }
                    val posted = h.post {
                        try {
                            handleCapturedBitmap(finalBmp, reqPkg, reqMode)
                        } finally {
                            screenshotInFlight = false
                            if (!finalBmp.isRecycled) finalBmp.recycle()
                        }
                    }
                    if (!posted) {
                        finalBmp.recycle()
                        screenshotInFlight = false
                    }
                }

                override fun onFailure(errorCode: Int) {
                    screenshotInFlight = false
                    val h = work ?: return
                    if (errorCode == ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) {
                        h.post { scheduleCapture(minIntervalMs + 80L, isProbe = (reqMode == MonitorMode.PROBE_UNKNOWN)) }
                    } else if (reqMode == MonitorMode.ACTIVE_GAME &&
                        isConnected && !isAutoPaused && !mutedForSession && !CaptureService.isRunning
                    ) {
                        h.post { scheduleCapture(1200L, isProbe = false) }
                    }
                }
            }
        )
    }

    private fun handleCapturedBitmap(bmp: Bitmap, reqPkg: String, reqMode: MonitorMode) {
        if (!isConnected || isAutoPaused || mutedForSession || CaptureService.isRunning) {
            clearOverlay()
            return
        }
        val curMode = tracker.currentMode()
        if (tracker.currentAppPkg != reqPkg || curMode == MonitorMode.INACTIVE) {
            cancelActiveWork(clearNoti = true)
            return
        }

        val fw = bmp.width
        val fh = bmp.height
        main.post {
            overlay?.let { v ->
                if (v.frameWidth != fw || v.frameHeight != fh) {
                    v.frameWidth = fw
                    v.frameHeight = fh
                }
            }
        }

        val result = try {
            analyzer.analyze(BitmapFrame(bmp))
        } catch (_: Throwable) {
            FrameAnalyzer.Result.Transient
        }

        when (result) {
            is FrameAnalyzer.Result.NotBoard -> {
                notBoard()
                if (curMode == MonitorMode.ACTIVE_GAME) {
                    scheduleCapture(1400L, isProbe = false)
                }
            }
            is FrameAnalyzer.Result.Transient -> {
                lastBoardMs = System.currentTimeMillis()
                if (curMode == MonitorMode.ACTIVE_GAME) {
                    scheduleCapture(600L, isProbe = false)
                }
            }
            is FrameAnalyzer.Result.Pending -> {
                lastBoardMs = System.currentTimeMillis()
                if (result.boardChanged) {
                    searchGen++
                    FairyStockfish.stop()
                    clearOverlay()
                }
                scheduleCapture(460L, isProbe = (curMode == MonitorMode.PROBE_UNKNOWN))
            }
            is FrameAnalyzer.Result.Unchanged -> {
                lastBoardMs = System.currentTimeMillis()
                scheduleCapture(700L, isProbe = false)
            }
            is FrameAnalyzer.Result.Stable -> {
                lastBoardMs = System.currentTimeMillis()
                if (tracker.onBoardConfirmedInCurrentApp()) {
                    AutoConfigStore.saveLearned(this, tracker.learnedPackages)
                    updateNotification(extraTitle = "장기 게임 자동 등록됨")
                } else if (reqMode == MonitorMode.PROBE_UNKNOWN) {
                    updateNotification()
                }

                val board = result.board
                val mine = result.bottom
                val snap = repetitionTracker.observe(board, mine, mine, result.turn)
                // Pull 방식: 다음 수를 감지하기 위해 항상 다음 캡처를 예약
                scheduleCapture(750L, isProbe = false)

                if (result.turn != mine) {
                    searchGen++
                    FairyStockfish.stop()
                    clearOverlay()
                    return
                }
                val pos = Position(board, mine)
                val noteParts = ArrayList<String>(2)
                if (MoveGen.isInCheck(pos, mine)) noteParts.add("장군 방어")
                if (snap.bannedUciMoves.isNotEmpty()) noteParts.add("반복수 자동제외 ${snap.bannedUciMoves.size}수")
                recommend(board, mine, snap, noteParts.joinToString(" · "))
            }
        }
    }

    private fun notBoard() {
        searchGen++
        FairyStockfish.stop()
        clearOverlay()
        val now = System.currentTimeMillis()
        if (lastBoardMs != 0L && now - lastBoardMs > 90_000L) {
            repetitionTracker.reset()
            EngineRuntime.newGameAsync()
            lastBoardMs = 0L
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
        val watchdog = Runnable {
            if (gen == searchGen) FairyStockfish.stop()
        }
        main.postDelayed(watchdog, 8000L)
        EngineRuntime.run {
            try {
                if (gen != searchGen || isAutoPaused || mutedForSession || !isConnected) return@run
                val topMoves = EngineRuntime.engine.searchTopMoves(
                    position = Position(board.copyOf(), side),
                    side = side,
                    timeMs = 2500L,
                    topK = 2,
                    anchorFen = snap.anchorFen,
                    uciHistory = snap.uciHistory,
                    bannedUciMoves = snap.bannedUciMoves
                )
                if (gen != searchGen || isAutoPaused || mutedForSession || !isConnected) return@run
                if (topMoves.isEmpty()) {
                    val inCheck = MoveGen.isInCheck(Position(board, side), side)
                    setStatus(if (inCheck) "외통 (장군을 피할 수 없습니다)" else "둘 수 있는 합법수가 없습니다")
                    return@run
                }
                val visuals = EngineRuntime.buildVisuals(board, topMoves)
                main.post {
                    if (isAutoPaused || mutedForSession || !isConnected || gen != searchGen) return@post
                    overlay?.apply {
                        state = OverlayState(visuals, note)
                        visibility = View.VISIBLE
                        invalidate()
                    }
                }
            } catch (_: Throwable) {
                if (gen == searchGen && !isAutoPaused && !mutedForSession && isConnected) {
                    work?.post { analyzer.resetState(); scheduleCapture(600L, isProbe = false) }
                }
            } finally {
                main.removeCallbacks(watchdog)
            }
        }
    }

    private fun setStatus(s: String) = main.post {
        if (isAutoPaused || mutedForSession || !isConnected) return@post
        overlay?.apply { status = s; state = null; visibility = View.VISIBLE; invalidate() }
    }

    private fun clearOverlay() = main.post {
        overlay?.apply { status = ""; state = null; visibility = View.GONE; invalidate() }
    }

    private fun ensureChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CH_AUTO, "장기 자동 인식", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun updateNotification(extraTitle: String? = null) {
        ensureChannel()
        fun bpi(action: String): PendingIntent = PendingIntent.getBroadcast(
            this,
            action.hashCode(),
            Intent(action).setPackage(packageName),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val title = extraTitle ?: if (isAutoPaused) "장기 자동 인식 일시정지됨" else "장기 자동 인식 활성 중"
        val appName = tracker.currentAppPkg?.let { labelCache[it] }?.takeIf { it.isNotBlank() } ?: "장기 게임"
        val text = if (isAutoPaused) {
            "왼쪽 '시작'을 누르면 다시 자동 추천합니다"
        } else {
            "$appName 감지됨 · 내 차례에 1순위(빨강)·2순위(주황) 표시"
        }

        val b = Notification.Builder(this, CH_AUTO)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(title)
            .setContentText(text)
            .setOnlyAlertOnce(true)
            .setOngoing(!isAutoPaused)
        if (isAutoPaused) {
            b.addAction(Notification.Action.Builder(null, "시작", bpi(ACTION_AUTO_RESUME)).build())
        } else {
            b.addAction(Notification.Action.Builder(null, "일시정지", bpi(ACTION_AUTO_PAUSE)).build())
            b.addAction(Notification.Action.Builder(null, "다시 인식", bpi(ACTION_AUTO_REDETECT)).build())
        }
        b.addAction(Notification.Action.Builder(null, "이번 판 숨김", bpi(ACTION_AUTO_MUTE_SESSION)).build())

        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTI_AUTO, b.build())
        }
    }

    private fun dismissNotification() {
        runCatching {
            getSystemService(NotificationManager::class.java).cancel(NOTI_AUTO)
        }
    }

    private fun teardown() {
        isConnected = false
        searchGen++
        FairyStockfish.stop()
        screenshotInFlight = false
        pendingProbe = false

        if (controlRxRegistered) {
            runCatching { unregisterReceiver(controlReceiver) }
            controlRxRegistered = false
        }
        if (screenRxRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            screenRxRegistered = false
        }

        val oldWork = work
        val oldThread = workThread
        work = null
        workThread = null
        oldWork?.removeCallbacksAndMessages(null)
        oldThread?.quitSafely()

        val oldExec = screenshotExec
        screenshotExec = null
        oldExec?.shutdownNow()

        val oldOverlay = overlay
        overlay = null
        if (oldOverlay != null) {
            main.post { runCatching { wm?.removeView(oldOverlay) } }
        }
        dismissNotification()
        analyzer.resetState()
        repetitionTracker.reset()
    }

    override fun onInterrupt() {
        cancelActiveWork(clearNoti = false)
    }

    override fun onUnbind(intent: Intent?): Boolean {
        teardown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        teardown()
        super.onDestroy()
    }
}
