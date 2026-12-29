package com.example.janggi

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * 자동 감지 배너 또는 알림의 '시작' 버튼에서 호출되는 투명 액티비티.
 * 앱 화면을 보여주지 않고 전체 화면 캡처 허용창(Android 14+ 기본 전체 화면)만 띄운 뒤 서비스를 시작한다.
 * 시스템 다이얼로그가 결과 없이 닫히거나 화면 회전/재생성돼도 투명 액티비티가 터치를 가로채며 남지 않도록 즉시 종료 안전장치를 둔다.
 */
class StartActivity : ComponentActivity() {
    private val main = Handler(Looper.getMainLooper())
    private var launchedDialog = false
    private var pausedForDialog = false
    private var finishedByResult = false

    private val safetyTimeout = Runnable {
        if (!finishedByResult && !isFinishing) {
            GameWatchService.onPromptCanceled()
            finish()
        }
    }

    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        finishedByResult = true
        main.removeCallbacks(safetyTimeout)
        if (r.resultCode == Activity.RESULT_OK && r.data != null) {
            val i = Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_START)
                .putExtra("code", r.resultCode).putExtra("data", r.data)
            runCatching { startForegroundService(i) }
            getSystemService(NotificationManager::class.java)?.cancel(2)
            GameWatchService.onCaptureStarted()
        } else {
            GameWatchService.onPromptCanceled()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (CaptureService.isRunning || savedInstanceState != null) {
            finish()
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "먼저 앱에서 오버레이 권한을 허용해 주세요", Toast.LENGTH_LONG).show()
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
            GameWatchService.onPromptCanceled()
            finish()
            return
        }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        if (mpm == null) {
            GameWatchService.onPromptCanceled()
            finish()
            return
        }
        val intent = if (Build.VERSION.SDK_INT >= 34) {
            mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
        } else {
            mpm.createScreenCaptureIntent()
        }
        try {
            launchedDialog = true
            main.postDelayed(safetyTimeout, 20_000L)
            projection.launch(intent)
        } catch (_: Throwable) {
            main.removeCallbacks(safetyTimeout)
            GameWatchService.onPromptCanceled()
            finish()
        }
    }

    override fun onPause() {
        if (launchedDialog) pausedForDialog = true
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (launchedDialog && pausedForDialog && !finishedByResult) {
            main.removeCallbacks(safetyTimeout)
            main.postDelayed(safetyTimeout, 3_000L)
        }
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean {
        if (!finishedByResult) {
            GameWatchService.onPromptCanceled()
        }
        finish()
        return true
    }

    override fun onDestroy() {
        main.removeCallbacks(safetyTimeout)
        super.onDestroy()
    }
}
