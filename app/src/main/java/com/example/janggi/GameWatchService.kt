package com.example.janggi

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.example.janggi.core.ForegroundGameTracker
import com.example.janggi.core.MonitorMode
import com.example.janggi.core.USAGE_EVENT_RESUMED
import com.example.janggi.core.USAGE_EVENT_STOPPED
import com.example.janggi.core.UsageEventRecord
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max

/**
 * Play Protect 완전 호환 게임 실행 자동 감지 서비스.
 * - BIND_ACCESSIBILITY_SERVICE 대신 표준 사용정보 접근(PACKAGE_USAGE_STATS)으로 전면 앱 전환을 감지한다.
 * - 장기 게임 실행 시 상단 플로팅 배너를 띄우고 전체 화면 캡처 허용창(StartActivity)을 1회만 자동 요청한다.
 * - 게임을 벗어나면 MediaProjection 세션은 유지한 채 CaptureService를 0% CPU 자동 대기 상태로 전환해,
 *   재진입/다음 대국 시 추가 대화상자나 터치 없이 즉시 재개된다.
 */
class GameWatchService : Service() {
    companion object {
        const val ACTION_START_WATCH = "com.example.janggi.WATCH_START"
        const val ACTION_STOP_WATCH = "com.example.janggi.WATCH_STOP"
        const val ACTION_RELOAD_CONFIG = "com.example.janggi.WATCH_RELOAD"

        private const val CH_WATCH = "janggi_watch"
        private const val NOTI_WATCH = 21
        private const val POLL_IDLE_MS = 1500L
        private const val POLL_ACTIVE_CAP_MS = 2200L
        private const val POLL_NO_PERM_MS = 3000L
        private const val AUTO_LAUNCH_COOLDOWN_MS = 45_000L

        @Volatile var isRunning = false
        @Volatile private var instance: GameWatchService? = null

        fun onCaptureStarted() {
            instance?.handleCaptureStarted()
        }

        fun onPromptCanceled() {
            instance?.handlePromptCanceled()
        }

        fun onBoardConfirmedInCapture() {
            instance?.handleBoardConfirmed()
        }

        fun currentDetectedGameLabel(): String? = instance?.currentGameLabel()
    }

    private val main = Handler(Looper.getMainLooper())
    private val trackerLock = Any()
    private val tracker = ForegroundGameTracker("com.example.janggi")
    private val labelCache = ConcurrentHashMap<String, String>()

    private var watchThread: HandlerThread? = null
    private var watchHandler: Handler? = null
    private var wm: WindowManager? = null
    private var pillView: View? = null

    @Volatile private var lastQueryWallMs = 0L
    @Volatile private var lastProcessedEventTs = 0L
    @Volatile private var lastAutoLaunchElapsedMs = 0L
    @Volatile private var canceledForPkg: String? = null
    @Volatile private var promptedForCurrentVisit = false
    @Volatile private var lastNotiText = ""
    @Volatile private var screenInteractive = true
    private var screenRxRegistered = false
    private var autoLaunchRunnable: Runnable? = null

    private val pollRunnable = Runnable {
        try {
            pollOnce()
        } catch (_: Throwable) {
            schedulePoll(2500L)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (!isRunning) return
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    synchronized(trackerLock) { tracker.onScreenInteractive(false) }
                    watchHandler?.removeCallbacks(pollRunnable)
                    hidePromptPill()
                    if (CaptureService.isRunning) CaptureService.setAutoStandby(true)
                    updateNotificationIfChanged("화면 꺼짐 · 대기 중")
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> {
                    val interactive = getSystemService(PowerManager::class.java)?.isInteractive ?: true
                    if (interactive) {
                        screenInteractive = true
                        synchronized(trackerLock) { tracker.onScreenInteractive(true) }
                        schedulePoll(300L)
                    }
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        wm = getSystemService(WindowManager::class.java)
        val ht = HandlerThread("janggi-watch", android.os.Process.THREAD_PRIORITY_BACKGROUND).also { it.start() }
        watchThread = ht
        watchHandler = Handler(ht.looper)

        screenInteractive = getSystemService(PowerManager::class.java)?.isInteractive ?: true
        synchronized(trackerLock) {
            loadConfigLocked()
            tracker.onScreenInteractive(screenInteractive)
        }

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
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_WATCH) {
            AutoConfigStore.setWatchEnabledPref(this, false)
            if (CaptureService.isRunning) {
                runCatching { stopService(Intent(this, CaptureService::class.java)) }
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        isRunning = true
        AutoConfigStore.setWatchEnabledPref(this, true)
        val initText = if (AutoConfigStore.hasUsageStatsPermission(this)) {
            "대기 중 — 장기 게임을 열면 자동 실행됩니다"
        } else {
            "사용정보 접근 허용 필요 (앱에서 설정)"
        }
        lastNotiText = initText
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTI_WATCH, buildWatchNotification(initText), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTI_WATCH, buildWatchNotification(initText))
        }

        if (intent?.action == ACTION_RELOAD_CONFIG) {
            watchHandler?.post {
                synchronized(trackerLock) { loadConfigLocked() }
                pollOnce()
            }
        } else if (screenInteractive) {
            schedulePoll(150L)
        }
        return START_STICKY
    }

    private fun loadConfigLocked() {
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

    private fun loadAppLabel(pkg: String): String =
        runCatching {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault("")

    private fun schedulePoll(delayMs: Long) {
        val h = watchHandler ?: return
        if (!isRunning || !screenInteractive) return
        h.removeCallbacks(pollRunnable)
        h.postDelayed(pollRunnable, delayMs)
    }

    private fun pollOnce() {
        if (!isRunning || !screenInteractive) return
        if (!AutoConfigStore.hasUsageStatsPermission(this)) {
            updateNotificationIfChanged("사용정보 접근 허용 필요 (앱에서 설정)")
            schedulePoll(POLL_NO_PERM_MS)
            return
        }

        val usm = getSystemService(UsageStatsManager::class.java)
        if (usm == null) {
            schedulePoll(POLL_NO_PERM_MS)
            return
        }

        val now = System.currentTimeMillis()
        // 매 폴링마다 lastQueryWallMs 를 전진시켜 이벤트 없는 구간에서 Binder 스캔 창이 무한 확장되는 문제를 차단
        val fromTs = if (lastQueryWallMs == 0L) {
            (now - 120_000L).coerceAtLeast(0L)
        } else {
            (now - 3_000L).coerceAtLeast(lastQueryWallMs - 500L)
        }
        lastQueryWallMs = now

        val usageEvents = runCatching { usm.queryEvents(fromTs, now) }.getOrNull()
        val records = ArrayList<UsageEventRecord>()
        var maxTs = lastProcessedEventTs
        if (labelCache.size > 256) labelCache.clear()
        if (usageEvents != null) {
            val ev = UsageEvents.Event()
            var count = 0
            while (usageEvents.hasNextEvent() && count++ < 400) {
                usageEvents.getNextEvent(ev)
                val ts = ev.timeStamp
                if (ts <= lastProcessedEventTs) continue
                val type = ev.eventType
                if (type == USAGE_EVENT_RESUMED || type == USAGE_EVENT_STOPPED) {
                    val pkg = ev.packageName ?: continue
                    val label = labelCache.computeIfAbsent(pkg) { loadAppLabel(it) }
                    synchronized(trackerLock) {
                        tracker.registerRuntimeLabel(pkg, label)
                    }
                    records.add(UsageEventRecord(pkg, ev.className, type, ts))
                }
                if (ts > maxTs && ts <= now + 5_000L) {
                    maxTs = ts
                }
            }
        }
        if (maxTs > lastProcessedEventTs) {
            lastProcessedEventTs = maxTs
        }

        val mode: MonitorMode
        val curPkg: String?
        synchronized(trackerLock) {
            mode = if (records.isNotEmpty()) tracker.processUsageEvents(records) else tracker.currentMode()
            curPkg = tracker.currentAppPkg
        }
        if (curPkg != null && canceledForPkg != null && curPkg != canceledForPkg) {
            canceledForPkg = null
            promptedForCurrentVisit = false
        }

        var nextDelayMs = POLL_IDLE_MS
        when (mode) {
            MonitorMode.ACTIVE_GAME -> {
                val gameName = curPkg?.let { labelCache[it]?.ifBlank { it } } ?: "장기 게임"
                if (CaptureService.isRunning) {
                    hidePromptPill()
                    CaptureService.setAutoStandby(false)
                    updateNotificationIfChanged("인식 활성 중: $gameName")
                    nextDelayMs = POLL_ACTIVE_CAP_MS
                } else {
                    updateNotificationIfChanged("게임 감지됨: $gameName (화면 인식 시작 대기)")
                    val elapsed = android.os.SystemClock.elapsedRealtime()
                    val cooldownOk = lastAutoLaunchElapsedMs == 0L || (elapsed - lastAutoLaunchElapsedMs >= AUTO_LAUNCH_COOLDOWN_MS)
                    val notCanceled = (curPkg == null || curPkg != canceledForPkg)
                    if (!promptedForCurrentVisit && notCanceled && cooldownOk && Settings.canDrawOverlays(this)) {
                        promptedForCurrentVisit = true
                        lastAutoLaunchElapsedMs = elapsed
                        showPromptPill(gameName)
                        scheduleAutoLaunchStartActivity()
                    }
                }
            }
            MonitorMode.PROBE_UNKNOWN -> {
                hidePromptPill()
                if (CaptureService.isRunning) {
                    CaptureService.setAutoStandby(false)
                    updateNotificationIfChanged("대기 중 — 장기판 확인 시 자동 등록")
                } else {
                    updateNotificationIfChanged("대기 중 — 장기 게임을 열면 자동 실행됩니다")
                }
            }
            MonitorMode.INACTIVE -> {
                promptedForCurrentVisit = false
                hidePromptPill()
                if (CaptureService.isRunning) {
                    CaptureService.setAutoStandby(true)
                    updateNotificationIfChanged("자동 대기 중 (게임 복귀 시 즉시 재개)")
                } else {
                    updateNotificationIfChanged("대기 중 — 장기 게임을 열면 자동 실행됩니다")
                }
            }
        }

        schedulePoll(nextDelayMs)
    }

    private fun scheduleAutoLaunchStartActivity() {
        main.post {
            autoLaunchRunnable?.let { main.removeCallbacks(it) }
            val r = Runnable {
                autoLaunchRunnable = null
                val stillActive = synchronized(trackerLock) { tracker.currentMode() == MonitorMode.ACTIVE_GAME }
                if (isRunning && !CaptureService.isRunning && stillActive) {
                    runCatching {
                        startActivity(Intent(this, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
            }
            autoLaunchRunnable = r
            main.postDelayed(r, 140L)
        }
    }

    private fun handleCaptureStarted() {
        canceledForPkg = null
        hidePromptPill()
        val mode = synchronized(trackerLock) { tracker.currentMode() }
        CaptureService.setAutoStandby(mode == MonitorMode.INACTIVE)
        watchHandler?.post { pollOnce() }
    }

    private fun handlePromptCanceled() {
        promptedForCurrentVisit = true
        canceledForPkg = synchronized(trackerLock) { tracker.currentAppPkg }
        hidePromptPill()
    }

    private fun handleBoardConfirmed() {
        watchHandler?.post {
            val added: Boolean
            val snapshot: Set<String>
            synchronized(trackerLock) {
                added = tracker.onBoardConfirmedInCurrentApp()
                snapshot = tracker.learnedPackages.toSet()
            }
            if (added) {
                AutoConfigStore.saveLearned(this, snapshot)
                val name = currentGameLabel() ?: "장기 게임"
                updateNotificationIfChanged("장기 게임 자동 등록됨: $name")
            }
        }
    }

    private fun currentGameLabel(): String? {
        val pkg = synchronized(trackerLock) { tracker.currentAppPkg } ?: return null
        return labelCache[pkg]?.ifBlank { pkg } ?: pkg
    }

    private fun showPromptPill(gameName: String) {
        if (!Settings.canDrawOverlays(this)) return
        main.post {
            if (!isRunning || CaptureService.isRunning) return@post
            val windowMgr = wm ?: return@post
            pillView?.let { runCatching { windowMgr.removeView(it) } }
            pillView = null

            val d = resources.displayMetrics.density
            val bg = GradientDrawable().apply {
                setColor(0xEE181A20.toInt())
                cornerRadius = 24f * d
                setStroke((1.2f * d).toInt().coerceAtLeast(1), 0xFF4CAF50.toInt())
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = bg
                setPadding((14 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
            }

            val label = TextView(this).apply {
                text = "♟ $gameName 감지됨 · 화면 인식 켜기"
                setTextColor(Color.WHITE)
                textSize = 13.5f
                isSingleLine = true
                setPadding(0, 0, (10 * d).toInt(), 0)
                setOnClickListener {
                    runCatching {
                        startActivity(Intent(this@GameWatchService, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
            }
            val closeBtn = TextView(this).apply {
                text = "✕"
                setTextColor(0xFFCCCCCC.toInt())
                textSize = 15f
                setPadding((8 * d).toInt(), (2 * d).toInt(), (6 * d).toInt(), (2 * d).toInt())
                setOnClickListener {
                    promptedForCurrentVisit = true
                    hidePromptPill()
                }
            }
            row.addView(label)
            row.addView(closeBtn)

            val lp = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = (44 * d).toInt()
            }

            if (runCatching { windowMgr.addView(row, lp) }.isSuccess) {
                pillView = row
            }
        }
    }

    private fun hidePromptPill() {
        main.post {
            autoLaunchRunnable?.let { main.removeCallbacks(it) }
            autoLaunchRunnable = null
            val v = pillView ?: return@post
            pillView = null
            runCatching { wm?.removeView(v) }
        }
    }

    private fun ensureChannel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CH_WATCH, "장기 게임 자동 감지", NotificationManager.IMPORTANCE_LOW)
        )
    }

    private fun buildWatchNotification(text: String): Notification {
        ensureChannel()
        val openPi = PendingIntent.getActivity(
            this, 201, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPi = PendingIntent.getService(
            this, 202, Intent(this, GameWatchService::class.java).setAction(ACTION_STOP_WATCH),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CH_WATCH)
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentTitle("장기 게임 자동 감지 중")
            .setContentText(text)
            .setContentIntent(openPi)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "자동감지 끄기", stopPi).build())
            .build()
    }

    private fun updateNotificationIfChanged(text: String) {
        if (text == lastNotiText) return
        lastNotiText = text
        runCatching {
            getSystemService(NotificationManager::class.java).notify(NOTI_WATCH, buildWatchNotification(text))
        }
    }

    override fun onDestroy() {
        isRunning = false
        if (instance === this) instance = null
        hidePromptPill()
        if (screenRxRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            screenRxRegistered = false
        }
        val oldH = watchHandler
        val oldT = watchThread
        watchHandler = null
        watchThread = null
        oldH?.removeCallbacksAndMessages(null)
        oldT?.quitSafely()
        super.onDestroy()
    }
}
