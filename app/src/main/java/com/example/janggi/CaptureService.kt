package com.example.janggi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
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
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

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

private data class MoveVisual(
    val rank: Int,       // 1 = 빨간색(1순위), 2 = 주황색(2순위)
    val from: Int,
    val to: Int,
    val isPass: Boolean,
    val label: String
)

private class OverlayState(
    val moves: List<MoveVisual>,
    val note: String
)

private class OverlayView(ctx: Context) : View(ctx) {
    var grid: Grid? = null
    var state: OverlayState? = null
    var status: String = ""

    private val loc = IntArray(2)
    private val dp = resources.displayMetrics.density
    private val sp = resources.displayMetrics.scaledDensity

    // 1순위 = 선명한 빨간색, 2순위 = 선명한 주황색
    private val COLOR_RANK1 = Color.rgb(255, 32, 32)
    private val COLOR_RANK2 = Color.rgb(255, 148, 0)

    private val outlineStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xCC000000.toInt()
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val mainStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val bannerText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 13.5f * sp
        isFakeBoldText = true
    }
    private val bannerBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xDD101014.toInt()
    }
    private val keepClearPath = Path()
    private val arrowPath = Path()

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(loc)
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
        val g = grid
        val st = state

        if (g != null && st != null && st.moves.isNotEmpty()) {
            val cell = min(g.dx, g.dy)
            // 모든 교차점 중심(반지름 0.40*cell)을 클리핑 제외해 MediaProjection 재캡처 시 기물·스킨 판별 자기 간섭을 0%로 차단
            keepClearPath.reset()
            val safeRad = 0.40f * cell
            for (r in 0..9) {
                for (c in 0..8) {
                    keepClearPath.addCircle(g.cx(c), g.cy(r), safeRad, Path.Direction.CW)
                }
            }

            canvas.save()
            canvas.clipOutPath(keepClearPath)

            val m1 = st.moves.firstOrNull { it.rank == 1 }
            val m2 = st.moves.firstOrNull { it.rank == 2 }
            val sameFrom = (m1 != null && m2 != null && m1.from == m2.from)
            val sameTo = (m1 != null && m2 != null && m1.to == m2.to)

            // 2순위(주황색)를 먼저 그리고 1순위(빨간색)를 위에 그려 가독성 확보
            if (m2 != null) {
                drawRecommendation(canvas, g, m2, COLOR_RANK2, sameFrom, sameTo)
            }
            if (m1 != null) {
                drawRecommendation(canvas, g, m1, COLOR_RANK1, sameFrom, sameTo)
            }
            canvas.restore()

            drawMultiLineBanner(canvas, g, st)
            return
        }

        if (status.isNotEmpty()) {
            drawSingleBanner(canvas, g, status)
        }
    }

    private fun drawRecommendation(
        canvas: Canvas,
        g: Grid,
        mv: MoveVisual,
        color: Int,
        sameFrom: Boolean,
        sameTo: Boolean
    ) {
        val cell = min(g.dx, g.dy)
        val fx = g.cx(mv.from % 9)
        val fy = g.cy(mv.from / 9)
        val tx = g.cx(mv.to % 9)
        val ty = g.cy(mv.to / 9)

        val baseRad = 0.465f * cell
        val fromRad = if (sameFrom && mv.rank == 2) baseRad * 1.13f else baseRad
        val toRad = if (sameTo && mv.rank == 2) baseRad * 1.13f else baseRad
        val strokeW = (if (mv.rank == 1) 0.105f else 0.088f) * cell

        // 1) 출발 칸 원 + 도착 칸 원 (검은 외곽선 + 색상 본선)
        outlineStroke.strokeWidth = strokeW + 2.5f * dp
        mainStroke.strokeWidth = strokeW
        mainStroke.color = color

        canvas.drawCircle(fx, fy, fromRad, outlineStroke)
        canvas.drawCircle(fx, fy, fromRad, mainStroke)

        if (!mv.isPass) {
            canvas.drawCircle(tx, ty, toRad, outlineStroke)
            canvas.drawCircle(tx, ty, toRad, mainStroke)

            // 2) 출발 원 바깥에서 도착 원 바깥까지 방향 화살표
            val dx = tx - fx
            val dy = ty - fy
            val dist = hypot(dx, dy)
            if (dist > fromRad + toRad + 4f) {
                val ux = dx / dist
                val uy = dy / dist
                // 같은 경로에 겹치지 않도록 2순위는 아주 살짝 평행 오프셋
                val perpX = if (sameFrom && sameTo) -uy * 0.06f * cell else 0f
                val perpY = if (sameFrom && sameTo) ux * 0.06f * cell else 0f

                val sx = fx + ux * fromRad + perpX
                val sy = fy + uy * fromRad + perpY
                val headLen = 0.24f * cell
                val ex = tx - ux * (toRad + headLen * 0.72f) + perpX
                val ey = ty - uy * (toRad + headLen * 0.72f) + perpY
                val tipX = tx - ux * (toRad * 0.92f) + perpX
                val tipY = ty - uy * (toRad * 0.92f) + perpY

                outlineStroke.strokeWidth = strokeW * 0.85f + 2.5f * dp
                mainStroke.strokeWidth = strokeW * 0.85f
                canvas.drawLine(sx, sy, ex, ey, outlineStroke)
                canvas.drawLine(sx, sy, ex, ey, mainStroke)

                val angle = atan2(dy, dx)
                val wing = 0.48f
                arrowPath.reset()
                arrowPath.moveTo(tipX, tipY)
                arrowPath.lineTo(
                    (tipX - headLen * cos(angle - wing)).toFloat(),
                    (tipY - headLen * sin(angle - wing)).toFloat()
                )
                arrowPath.lineTo(
                    (tipX - headLen * cos(angle + wing)).toFloat(),
                    (tipY - headLen * sin(angle + wing)).toFloat()
                )
                arrowPath.close()

                outlineStroke.strokeWidth = 2.5f * dp
                canvas.drawPath(arrowPath, outlineStroke)
                fillPaint.color = color
                canvas.drawPath(arrowPath, fillPaint)
            }
        }

        // 3) 도착 칸 모서리(교차점 사이 빈 공간)에 "1" / "2" 순위 배지 표시
        val badgeR = 0.16f * cell
        val cornerSignY = if (sameTo && mv.rank == 2) 1f else -1f
        val bx = (tx + 0.46f * g.dx).coerceIn(badgeR + 4f, width - badgeR - 4f)
        val by = ty + cornerSignY * 0.46f * g.dy
        fillPaint.color = 0xDD000000.toInt()
        canvas.drawCircle(bx, by, badgeR + 1.5f * dp, fillPaint)
        fillPaint.color = color
        canvas.drawCircle(bx, by, badgeR, fillPaint)
        badgeText.textSize = badgeR * 1.35f
        val textOffset = (badgeText.descent() + badgeText.ascent()) / 2f
        canvas.drawText(mv.rank.toString(), bx, by - textOffset, badgeText)
    }

    private fun drawMultiLineBanner(canvas: Canvas, g: Grid, st: OverlayState) {
        val lineH = bannerText.textSize * 1.42f
        val lines = ArrayList<Pair<Int, String>>(3)
        for (mv in st.moves) {
            val c = if (mv.rank == 1) COLOR_RANK1 else COLOR_RANK2
            lines.add(c to mv.label)
        }
        if (st.note.isNotEmpty()) {
            lines.add(Color.LTGRAY to st.note)
        }

        val dotR = bannerText.textSize * 0.34f
        var maxW = 0f
        for ((_, text) in lines) {
            val w = bannerText.measureText(text)
            if (w > maxW) maxW = w
        }

        val padX = 14f * dp
        val padY = 8f * dp
        val boxH = lines.size * lineH + padY * 1.6f
        val boxW = maxW + padX * 2 + dotR * 3.5f
        // 보드 최상단 기물(0행)과 절대 겹치지 않도록 0행 위쪽 여백 영역에 배치
        val bottomY = (g.y0 - 0.62f * g.dy).coerceAtLeast(boxH + 12f * dp)
        val topY = (bottomY - boxH).coerceAtLeast(8f * dp)
        val rect = RectF(14f * dp, topY, (14f * dp + boxW).coerceAtMost(width - 10f * dp), topY + boxH)
        canvas.drawRoundRect(rect, 12f * dp, 12f * dp, bannerBg)

        for ((i, pair) in lines.withIndex()) {
            val (dotColor, text) = pair
            val baseY = rect.top + padY + (i + 0.82f) * lineH
            fillPaint.color = dotColor
            canvas.drawCircle(rect.left + padX, baseY - bannerText.textSize * 0.34f, dotR, fillPaint)
            canvas.drawText(text, rect.left + padX + dotR * 2.4f, baseY, bannerText)
        }
    }

    private fun drawSingleBanner(canvas: Canvas, g: Grid?, msg: String) {
        val y = (g?.let { it.y0 - it.dy * 0.9f } ?: (72f * dp)).coerceAtLeast(44f * dp)
        val w = bannerText.measureText(msg)
        val rect = RectF(14f * dp, y - bannerText.textSize * 1.35f, w + 46f * dp, y + bannerText.textSize * 0.6f)
        canvas.drawRoundRect(rect, 12f * dp, 12f * dp, bannerBg)
        canvas.drawText(msg, 28f * dp, y, bannerText)
    }
}

class CaptureService : Service() {
    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_REDETECT = "redetect"
        const val ACTION_PAUSE = "pause"
        const val ACTION_RESUME = "resume"
        @Volatile var isPaused = false
        private const val NOTI_RUN = 1
        private const val NOTI_IDLE = 2
        private const val CH = "janggi"
        private const val NNUE_ASSET = "janggi-9991472750de.nnue"
        private const val BOOK_ASSET = "pro_book.txt"
    }

    private val main = Handler(Looper.getMainLooper())
    private val frameLock = Any()
    private var workThread: HandlerThread? = null
    private var work: Handler? = null
    private val engineExec = Executors.newSingleThreadExecutor()
    private val engine = Engine()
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
            if (!paused) schedule(1000)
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

    /** 종료된 Executor 에 대한 RejectedExecutionException 방지 */
    private fun runEngine(block: () -> Unit) {
        if (engineExec.isShutdown) return
        try {
            engineExec.execute(block)
        } catch (_: Throwable) {
        }
    }

    @Volatile
    private var engineInitialized = false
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
                searchGen++
                FairyStockfish.stop()
                repetitionTracker.reset()
                runEngine { runCatching { FairyStockfish.newGame() } }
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

    /** 이전 캡처 세션 리소스를 모두 정리(재시작 시 구 MediaProjection 의 onStop 이 새 세션을 죽이지 않도록 차단) */
    private fun cleanupCapture() {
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
        work?.post {
            tickAt = Long.MAX_VALUE
            analyzer.resetState()
            schedule(150)
        }
    }

    private fun updateNotification() {
        getSystemService(NotificationManager::class.java).notify(NOTI_RUN, notification())
    }

    private fun ensureChannel() {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CH, "장기 추천", NotificationManager.IMPORTANCE_LOW))
    }

    /** 실행 중/일시정지 상태의 알림. 왼쪽 버튼 = 일시정지 ↔ 시작(재개) 토글, 오른쪽 = 종료 */
    private fun notification(): Notification {
        ensureChannel()
        fun pi(a: String) = PendingIntent.getService(
            this, a.hashCode(), Intent(this, CaptureService::class.java).setAction(a),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val title = if (paused) "장기 추천 일시정지됨" else "장기 추천 실행 중 (프로기보 + NNUE)"
        val text = if (paused) "왼쪽 '시작'을 누르면 다시 추천합니다" else "장기판이 보일 때만 1순위 빨간색 · 2순위 주황색으로 추천합니다"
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

    /** 종료 후 남기는 알림: 앱을 열지 않고도 '시작'으로 다시 시작 (화면 캡처 허용창만 표시) */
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

    private fun initSuperEngineAsync(mySession: Int) {
        runEngine {
            try {
                ProBook.ensureLoaded { assets.open(BOOK_ASSET) }
                val nnueFile = File(filesDir, NNUE_ASSET)
                if (!nnueFile.exists() || nnueFile.length() < 1_000_000L) {
                    assets.open(NNUE_ASSET).use { inp ->
                        nnueFile.outputStream().use { out -> inp.copyTo(out) }
                    }
                }
                val cores = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
                FairyStockfish.init(nnueFile.absolutePath, threads = cores, hashMb = 128)
            } catch (_: Throwable) {
                // 실패 시 내장 합법수 Multi-PV 엔진 + 프로 포진 북으로 자동 폴백
            } finally {
                engineInitialized = true
                if (mySession == sessionId) {
                    work?.post { schedule(120) }
                }
            }
        }
    }

    private fun createReader(w: Int, h: Int, handler: Handler): ImageReader {
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 4)
        r.setOnImageAvailableListener({
            if (paused) {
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
                runCatching {
                    d.resize(newW, newH, resources.displayMetrics.densityDpi)
                    d.surface = nr.surface
                }
                analyzer.resetAll()
            }
            schedule(300)
        }
    }

    private fun start(intent: Intent) {
        // 기존 세션이 살아 있을 때(예: 최근 앱에서 닫고 다시 '시작'을 누른 경우) 먼저 깨끗이 정리
        cleanupCapture()
        val mySession = sessionId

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

        initSuperEngineAsync(mySession)
    }

    private fun setStatus(s: String) = main.post {
        if (paused) return@post
        overlay?.apply { status = s; state = null; visibility = View.VISIBLE; invalidate() }
    }

    /** 오버레이의 모든 후보수·배너 제거 */
    private fun clearOverlay() = main.post {
        overlay?.apply { status = ""; state = null; invalidate() }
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
            runEngine { runCatching { FairyStockfish.newGame() } }
            lastBoardMs = 0L
        }
    }

    private fun process() {
        if (paused || !engineInitialized) return
        val result: FrameAnalyzer.Result? = synchronized(frameLock) {
            val frame = keeper.latest() ?: return@synchronized null
            try {
                analyzer.analyze(frame)
            } catch (_: Throwable) {
                FrameAnalyzer.Result.Transient
            }
        }
        if (paused) return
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
        runEngine {
            try {
                if (gen != searchGen || paused) return@runEngine
                val topMoves = engine.searchTopMoves(
                    position = Position(board.copyOf(), side),
                    side = side,
                    timeMs = 2500L,
                    topK = 2,
                    anchorFen = snap.anchorFen,
                    uciHistory = snap.uciHistory,
                    bannedUciMoves = snap.bannedUciMoves
                )
                if (gen != searchGen || paused) return@runEngine
                if (topMoves.isEmpty()) {
                    val inCheck = MoveGen.isInCheck(Position(board, side), side)
                    setStatus(if (inCheck) "외통 (장군을 피할 수 없습니다)" else "둘 수 있는 합법수가 없습니다")
                    return@runEngine
                }

                val visuals = topMoves.map { cand ->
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
                main.post {
                    if (paused || gen != searchGen) return@post
                    overlay?.apply {
                        state = OverlayState(visuals, note)
                        visibility = View.VISIBLE
                        invalidate()
                    }
                }
            } catch (_: Throwable) {
                if (gen == searchGen && !paused) {
                    work?.post { analyzer.resetState(); schedule(500) }
                }
            } finally {
                main.removeCallbacks(watchdog)
            }
        }
    }

    /** 내 쪽 기준 좌표: 내 쪽에서 몇 번째 줄(1~10), 왼쪽에서 몇 번째 열(1~9) */
    private fun coord(idx: Int) = "${10 - idx / 9}줄${idx % 9 + 1}열"

    override fun onDestroy() {
        cleanupCapture()
        engineExec.shutdownNow()
        if (restartable) postIdleNotification()
        super.onDestroy()
    }
}
