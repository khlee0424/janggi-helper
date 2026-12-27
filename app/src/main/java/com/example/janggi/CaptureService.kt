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
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min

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

private class Suggestion(val from: Int, val to: Int, val text: String)

private class OverlayView(ctx: Context) : View(ctx) {
    var grid: Grid? = null
    var suggestion: Suggestion? = null
    var status: String = ""
    private val loc = IntArray(2)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 15f * resources.displayMetrics.scaledDensity }
    private val bg = Paint().apply { color = 0xCC000000.toInt() }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(loc)
        canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
        val g = grid
        val s = suggestion
        var banner = status
        if (g != null && s != null) {
            val rad = 0.46f * min(g.dx, g.dy)
            ring.strokeWidth = 0.12f * min(g.dx, g.dy)
            ring.color = Color.rgb(0, 200, 0)
            canvas.drawCircle(g.cx(s.from % 9), g.cy(s.from / 9), rad, ring)
            ring.color = Color.rgb(255, 40, 160)
            canvas.drawCircle(g.cx(s.to % 9), g.cy(s.to / 9), rad, ring)
            banner = s.text
        }
        if (banner.isNotEmpty()) {
            val y = (g?.let { it.y0 - it.dy * 1.2f } ?: 160f)
            val w = txt.measureText(banner)
            val rect = RectF(20f, y - txt.textSize * 1.3f, w + 60f, y + txt.textSize * 0.6f)
            canvas.drawRoundRect(rect, 20f, 20f, bg)
            canvas.drawText(banner, 40f, y, txt)
        }
    }
}

class CaptureService : Service() {
    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val ACTION_REDETECT = "redetect"
        private const val CH = "janggi"
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var thread: HandlerThread
    private lateinit var work: Handler
    private val engineExec = Executors.newSingleThreadExecutor()
    private val engine = Engine()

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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent)
            ACTION_REDETECT -> if (::work.isInitialized) {
                info = null; stable = null; candidate = null
                setStatus("보드를 다시 찾는 중...")
                work.post { process() }
            }
            ACTION_STOP -> { stopSelf() }
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "장기 추천", NotificationManager.IMPORTANCE_LOW))
        fun pi(a: String) = PendingIntent.getService(this, a.hashCode(), Intent(this, CaptureService::class.java).setAction(a),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle("장기 추천 실행 중")
            .setContentText("장기 화면을 켜 두면 자동으로 분석합니다")
            .addAction(Notification.Action.Builder(null, "다시 인식", pi(ACTION_REDETECT)).build())
            .addAction(Notification.Action.Builder(null, "정지", pi(ACTION_STOP)).build())
            .build()
    }

    private fun start(intent: Intent) {
        startForeground(1, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        thread = HandlerThread("janggi-work").also { it.start() }
        work = Handler(thread.looper)
        val code = intent.getIntExtra("code", 0)
        @Suppress("DEPRECATION")
        val data = intent.getParcelableExtra<Intent>("data") ?: return stopSelf()
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = mpm.getMediaProjection(code, data)
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { main.post { stopSelf() } }
        }, main)
        val b = getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val w = b.width(); val h = b.height()
        val r = ImageReader.newInstance(w, h, android.graphics.PixelFormat.RGBA_8888, 3)
        reader = r
        display = mp.createVirtualDisplay("janggi", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, null)
        r.setOnImageAvailableListener({
            // 프레임이 들어오면 잠시 뒤 처리 (연속 프레임은 한 번으로 합침)
            if (!pending) { pending = true; work.postDelayed({ pending = false; process() }, 400) }
        }, work)

        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        info = prefs.getString("grid", null)?.let { GridInfo.parse(it) }?.takeIf { it.w == w && it.h == h }
        wm = getSystemService(WindowManager::class.java)
        main.post {
            val v = OverlayView(this)
            v.grid = info?.grid
            v.status = "장기 화면을 분석합니다..."
            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
            )
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            wm!!.addView(v, lp)
            overlay = v
        }
    }

    private fun setStatus(s: String) = main.post {
        overlay?.apply { status = s; suggestion = null; visibility = View.VISIBLE; invalidate() }
    }

    private fun latestFrame(): Frame? {
        val img = reader?.acquireLatestImage()
        if (img != null) { held?.close(); held = img }
        return held?.let { ImageFrame(it) }
    }

    private fun process() {
        val frame = latestFrame() ?: return
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        // 1) 보드 격자 자동 검출 (초기 배치/중반 무관: 보드의 선과 기물 위치를 사용)
        var gi = info
        if (gi == null) {
            val (g, err) = Vision.detectGrid(frame)
            if (g == null) {
                setStatus(err)
                work.postDelayed({ process() }, 2000)
                return
            }
            gi = GridInfo(frame.width, frame.height, g, Vision.RF)
            info = gi
            prefs.edit().putString("grid", gi.serialize()).apply()
            main.post { overlay?.grid = g }
        }
        // 2) 기물 인식 (내장 템플릿)
        val (rec, rf) = Vision.recognize(frame, gi)
        val board = rec.board
        if (board == null) {
            candidate = null
            if (++fails >= 4) { info = null; fails = 0 }  // 계속 실패하면 격자부터 다시 검출
            work.postDelayed({ process() }, 600)
            if (stable == null) setStatus(rec.err)
            return
        }
        fails = 0
        if (rf != gi.rf) { info = GridInfo(gi.w, gi.h, gi.grid, rf); prefs.edit().putString("grid", info!!.serialize()).apply() }
        // 3) 캡처 시점의 판이 두 번 연속 같으면 확정
        if (candidate != null && candidate!!.contentEquals(board)) candidateCount++ else { candidate = board; candidateCount = 1 }
        if (candidateCount < 2) { work.postDelayed({ process() }, 450); return }
        if (stable != null && stable!!.contentEquals(board)) return
        val turn = Turn.infer(stable, board)
        stable = board
        val mine = rec.bottom
        recommend(board, mine, info!!, if (turn == -mine) "상대 차례·참고" else if (turn == 0) "" else "")
    }

    private fun recommend(board: IntArray, side: Int, gi: GridInfo, note: String) {
        val gen = ++searchGen
        setStatus("계산 중...")
        engineExec.execute {
            val res = engine.search(Position(board.copyOf(), side), side, 2500)
            if (gen != searchGen) return@execute
            if (res == null) { setStatus("둘 수 있는 수가 없습니다"); return@execute }
            val from = moveFrom(res.move); val to = moveTo(res.move)
            val name = PIECE_NAMES[abs(board[from])]
            val cap = if (board[to] != 0) " (잡기: ${PIECE_NAMES[abs(board[to])]})" else ""
            val text = "추천: $name ${coord(from, side)}→${coord(to, side)}$cap  평가 ${"%+.1f".format(res.score / 10.0)}" +
                (if (note.isNotEmpty()) "  [$note]" else "")
            main.post { overlay?.apply { suggestion = Suggestion(from, to, text); visibility = View.VISIBLE; invalidate() } }
        }
    }

    /** 내 쪽 기준 좌표: 내 쪽에서 몇 번째 줄(1~10), 왼쪽에서 몇 번째 칸(1~9) */
    private fun coord(idx: Int, bottom: Int) = "${10 - idx / 9}줄 ${idx % 9 + 1}열"

    override fun onDestroy() {
        searchGen++
        main.post { overlay?.let { runCatching { wm?.removeView(it) } }; overlay = null }
        display?.release(); reader?.close(); held?.close()
        projection?.stop()
        if (::thread.isInitialized) thread.quitSafely()
        engineExec.shutdownNow()
        super.onDestroy()
    }
}
