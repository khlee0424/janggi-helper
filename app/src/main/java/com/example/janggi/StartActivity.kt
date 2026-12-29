package com.example.janggi

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * 자동 감지 배너 또는 알림의 '시작' 버튼에서 호출되는 투명 액티비티.
 * 앱 화면을 보여주지 않고 전체 화면 캡처 허용창(Android 14+ 기본 전체 화면)만 띄운 뒤 서비스를 시작한다.
 */
class StartActivity : ComponentActivity() {
    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null) {
            val i = Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_START)
                .putExtra("code", r.resultCode).putExtra("data", r.data)
            startForegroundService(i)
            getSystemService(NotificationManager::class.java).cancel(2)
            GameWatchService.onCaptureStarted()
        } else {
            GameWatchService.onPromptCanceled()
        }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "먼저 앱에서 오버레이 권한을 허용해 주세요", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            GameWatchService.onPromptCanceled()
            finish()
            return
        }
        if (savedInstanceState == null) {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val intent = if (Build.VERSION.SDK_INT >= 34) {
                mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                mpm.createScreenCaptureIntent()
            }
            projection.launch(intent)
        }
    }
}
