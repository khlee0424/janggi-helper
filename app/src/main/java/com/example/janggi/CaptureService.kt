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
private class ImageFrame(image: Image) : Frame {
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
            // 모든 교차점 중심(반지름 0.37*cell)을 클리핑 제외해 MediaProjection 재캡처 시 자기 간섭을 0%로 차단
            keepClearPath.reset()
            val safeRad = 0.37f * cell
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

        val baseRad = 0.455f * cell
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
    private lateinit var thread: HandlerThread
    private lateinit var work: Handler
    private val engineExec = Executors.newSingleThreadExecutor()
    private val engine = Engine()
    private val repetitionTracker = RepetitionTracker()

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var held: Image? = null
    private var overlay: OverlayView? = null
    private var wm: WindowManager? = null

    private var info: GridInfo? = null
    private var fails = 0
    private var pending = false
    private var candidate: IntArray? = null
    private var candidateCount = 0
    private var stable: IntArray? = null
    private var searchGen = 0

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
        if (projection == null || !::work.isInitialized) { stopSelf(); return START_NOT_STICKY }
        when (act) {
            ACTION_PAUSE -> pause()
            ACTION_RESUME -> resume()
            ACTION_REDETECT -> {
                if (paused) paused = false
                FairyStockfish.stop()
                searchGen++
                info = null; stable = null; candidate = null; fails = 0
                repetitionTracker.reset()
                FairyStockfish.newGame()
                clearOverlay()
                updateNotification()
                work.post { process() }
            }
            ACTION_STOP -> { restartable = true; stopSelf() }
        }
        return START_NOT_STICKY
    }

    private fun pause() {
        if (paused) return
        paused = true
        searchGen++
        FairyStockfish.stop()
        work.removeCallbacksAndMessages(null)
        pending = false
        candidate = null; stable = null; candidateCount = 0
        clearOverlay()
        updateNotification()
    }

    private fun resume() {
        if (!paused) return
        paused = false
        fails = 0; candidate = null; stable = null; candidateCount = 0
        updateNotification()
        work.post { process() }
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

    private fun initSuperEngineAsync() {
        engineExec.execute {
            try {
                ProBook.ensureLoaded { assets.open(BOOK_ASSET) }
                val nnueFile = File(filesDir, NNUE_ASSET)
                if (!nnueFile.exists() || nnueFile.length() < 1_000_000L) {
                    assets.open(NNUE_ASSET).use { inp ->
                        nnueFile.outputStream().use { out -> inp.copyTo(out) }
                    }
                }
                val cores = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
                FairyStockfish.init(nnueFile.absolutePath, threads = cores, hashMb = 64)
            } catch (_: Throwable) {
                // 실패 시 내장 합법수 Multi-PV 엔진 + 프로 포진 북으로 자동 폴백
            } finally {
                engineInitialized = true
                if (::work.isInitialized) work.post { process() }
            }
        }
    }

    private fun start(intent: Intent) {
        paused = false; restartable = false
        getSystemService(NotificationManager::class.java).cancel(NOTI_IDLE)
        startForeground(NOTI_RUN, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        thread = HandlerThread("janggi-work").also { it.start() }
        work = Handler(thread.looper)

        val code = intent.getIntExtra("code", 0)
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>("data") ?: return stopSelf()
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = mpm.getMediaProjection(code, data)
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { main.post { restartable = true; stopSelf() } }
        }, main)

        val b = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val w = b.width(); val h = b.height()
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        reader = r
        display = mp.createVirtualDisplay(
            "janggi", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null
        )
        r.setOnImageAvailableListener({
            if (!pending && !paused) {
                pending = true
                work.postDelayed({ pending = false; process() }, 380)
            }
        }, work)

        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        info = prefs.getString("grid", null)?.let { GridInfo.parse(it) }?.takeIf { it.w == w && it.h == h }
        wm = getSystemService(WindowManager::class.java)
        main.post {
            val v = OverlayView(this)
            v.grid = info?.grid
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

        initSuperEngineAsync()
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
        candidate = null; candidateCount = 0; stable = null
        clearOverlay()
        val now = System.currentTimeMillis()
        if (lastBoardMs != 0L && now - lastBoardMs > 90_000L) {
            // 오래 장기판을 떠났다면 새 대국으로 간주
            repetitionTracker.reset()
            FairyStockfish.newGame()
            lastBoardMs = 0L
        }
    }

    private fun latestFrame(): Frame? {
        val img = reader?.acquireLatestImage()
        if (img != null) { held?.close(); held = img }
        return held?.let { ImageFrame(it) }
    }

    private fun process() {
        if (paused || !engineInitialized) return
        val frame = latestFrame() ?: return
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)

        // 1) 화면이 장기판인지 확인 (저장된 격자가 맞지 않으면 새로 검출, 없으면 후보수 전부 제거)
        var gi = info
        if (gi == null || !Vision.boardPresent(frame, gi.grid)) {
            val (g, _) = Vision.detectGrid(frame)
            if (g == null || !Vision.boardPresent(frame, g)) {
                notBoard()
                work.postDelayed({ process() }, 1200)
                return
            }
            if (gi == null || abs(g.x0 - gi.grid.x0) > 2f || abs(g.y0 - gi.grid.y0) > 2f || abs(g.dx - gi.grid.dx) > 1f) {
                stable = null; candidate = null; candidateCount = 0
                gi = GridInfo(frame.width, frame.height, g, gi?.rf ?: Vision.RF)
                info = gi
                prefs.edit().putString("grid", gi.serialize()).apply()
                main.post { overlay?.grid = g }
            }
        }
        lastBoardMs = System.currentTimeMillis()

        // 2) 기물 인식 (착수 애니메이션 중 일시 실패는 잠깐 유지, 계속 실패하면 후보수 제거)
        val (rec, rf) = Vision.recognize(frame, gi)
        val board = rec.board
        if (board == null) {
            candidate = null
            fails++
            if (fails >= 4) { notBoard(); info = null }
            work.postDelayed({ process() }, 600)
            return
        }

        fails = 0
        if (rf != gi.rf) {
            info = GridInfo(gi.w, gi.h, gi.grid, rf)
            prefs.edit().putString("grid", info!!.serialize()).apply()
        }

        // 3) 연속 두 프레임 동일 국면이면 확정
        if (candidate != null && candidate!!.contentEquals(board)) {
            candidateCount++
        } else {
            candidate = board
            candidateCount = 1
        }
        if (candidateCount < 2) {
            work.postDelayed({ process() }, 420)
            return
        }
        if (stable != null && stable!!.contentEquals(board)) return

        stable = board
        val mine = rec.bottom
        val snap = repetitionTracker.observe(board, mine, mine)
        val noteParts = ArrayList<String>(2)
        if (snap.inferredTurn == -mine) noteParts.add("상대 차례·미리보기")
        if (snap.bannedUciMoves.isNotEmpty()) noteParts.add("반복수 자동제외 ${snap.bannedUciMoves.size}수")
        recommend(board, mine, snap, noteParts.joinToString(" · "))
    }

    private fun recommend(
        board: IntArray,
        side: Int,
        snap: RepetitionTracker.StateSnapshot,
        note: String
    ) {
        val gen = ++searchGen
        FairyStockfish.stop()
        setStatus("초고수 수읽기 중...")
        engineExec.execute {
            val topMoves = engine.searchTopMoves(
                position = Position(board.copyOf(), side),
                side = side,
                timeMs = 2000L,
                topK = 2,
                anchorFen = snap.anchorFen,
                uciHistory = snap.uciHistory,
                bannedUciMoves = snap.bannedUciMoves
            )
            if (gen != searchGen) return@execute
            if (topMoves.isEmpty()) {
                setStatus("둘 수 있는 합법수가 없습니다")
                return@execute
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
                overlay?.apply {
                    state = OverlayState(visuals, note)
                    visibility = View.VISIBLE
                    invalidate()
                }
            }
        }
    }

    /** 내 쪽 기준 좌표: 내 쪽에서 몇 번째 줄(1~10), 왼쪽에서 몇 번째 열(1~9) */
    private fun coord(idx: Int) = "${10 - idx / 9}줄${idx % 9 + 1}열"

    override fun onDestroy() {
        searchGen++
        FairyStockfish.stop()
        main.post { overlay?.let { runCatching { wm?.removeView(it) } }; overlay = null }
        display?.release(); reader?.close(); held?.close()
        projection?.stop()
        if (::thread.isInitialized) thread.quitSafely()
        engineExec.shutdownNow()
        if (restartable) postIdleNotification()
        super.onDestroy()
    }
}
