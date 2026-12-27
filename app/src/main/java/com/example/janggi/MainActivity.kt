package com.example.janggi

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

class MainActivity : ComponentActivity() {
    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null) {
            val i = Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_START)
                .putExtra("code", r.resultCode).putExtra("data", r.data)
            startForegroundService(i)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad * 2, pad, pad) }
        fun button(t: String, a: () -> Unit) = Button(this).apply { text = t; setOnClickListener { a() } }
        root.addView(TextView(this).apply {
            textSize = 15f
            text = "장기 추천 (연습/AI 대전용)\n\n" +
                "사용법\n1) 오버레이 권한 허용\n2) 시작 → 화면 캡처 허용\n3) 모노몹 장기 화면(초기 배치든 대국 중간이든)을 띄우면 " +
                "보드 위치·기물·내 진영을 자동으로 인식하고, 캡처된 시점의 판에서 내 최선수를 계산해 표시합니다.\n" +
                "(초록 원 = 출발, 분홍 원 = 도착)\n\n" +
                "인식이 이상하면 알림의 '다시 인식'을 누르세요.\n"
        })
        root.addView(button("1. 오버레이 권한 설정") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        root.addView(button("2. 시작 (화면 캡처)") {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                return@button
            }
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
            val mpm = getSystemService(MediaProjectionManager::class.java)
            projection.launch(mpm.createScreenCaptureIntent())
        })
        root.addView(button("3. 정지") {
            startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
        })
        root.addView(TextView(this).apply {
            text = "\n※ 사람과의 온라인 대국 중 사용은 상대에게 불공정하며 약관 위반일 수 있습니다. 연습/AI 대전/복기용으로만 사용하세요."
            textSize = 13f
        })
        setContentView(ScrollView(this).apply { addView(root) })
    }
}
