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
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad * 2, pad, pad) }
        fun button(t: String, a: () -> Unit) = Button(this).apply { text = t; setOnClickListener { a() } }
        root.addView(TextView(this).apply {
            textSize = 15f
            text = "장기 추천 v3.5 — 프로 기보 확장 DB + NNUE DotProd 초고수 엔진\n\n" +
                "탑재 기능\n" +
                "• 대한장기협회 프로 기보 2,430국(28만+수, 고단·타이틀전 가중) 기반 29,000+ 국면 확장 DB\n" +
                "• Fairy-Stockfish 장기 전용 신경망(janggi-9991472750de.nnue) + ARMv8.2 DotProd 가속\n" +
                "• 광원(마지막 착수 기물) 감지로 내 순서일 때만 집중 심층 수읽기(MultiPV=2)\n" +
                "• 포 장군·핀·기물 수/궁성 정밀 검증, 동일수 3회 반복 금지 자동 회피\n" +
                "• 1순위(빨간색) · 2순위(주황색) 동시 화살표 및 평가값 표시\n\n" +
                "사용법\n" +
                "1) 오버레이 권한 허용\n" +
                "2) 시작 → 화면 캡처 허용\n" +
                "3) 장기 화면을 켜 두면 상대 말에 광원이 뜬(내 차례) 시점에 1순위(빨강)·2순위(주황) 추천수를 표시하며, 상대 차례나 장기판이 아닌 화면에서는 표시를 지웁니다.\n\n" +
                "알림으로 조작 (앱을 열 필요 없음)\n" +
                "• 왼쪽 버튼: 일시정지 ↔ 시작(재개)\n" +
                "• 다시 인식: 새 판에서 보드를 다시 잡기\n" +
                "• 종료: 완전히 끄기 — 알림에 '시작'이 남아 앱 없이 다시 시작 가능\n"
        })
        root.addView(button("1. 오버레이 권한 설정") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        root.addView(button("2. 시작 (화면 캡처)") {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                return@button
            }
            val mpm = getSystemService(MediaProjectionManager::class.java)
            projection.launch(mpm.createScreenCaptureIntent())
        })
        root.addView(button("일시정지 / 재개") {
            val a = if (CaptureService.isPaused) CaptureService.ACTION_RESUME else CaptureService.ACTION_PAUSE
            runCatching { startService(Intent(this, CaptureService::class.java).setAction(a)) }
        })
        root.addView(button("3. 종료") {
            runCatching { startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP)) }
        })
        root.addView(TextView(this).apply {
            text = "\n※ 연습·AI 대전·복기 연구용으로 사용하세요."
            textSize = 13f
        })
        setContentView(ScrollView(this).apply { addView(root) })
    }
}
