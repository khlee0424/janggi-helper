package com.example.janggi

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

class MainActivity : ComponentActivity() {
    private lateinit var statusView: TextView
    private lateinit var targetsView: TextView
    private lateinit var autoLearnCheck: CheckBox
    private lateinit var autoPauseBtn: Button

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

        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad * 2)
        }
        fun button(t: String, a: () -> Unit) = Button(this).apply {
            text = t
            setOnClickListener { a() }
        }
        fun sectionHeader(t: String) = TextView(this).apply {
            text = t
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, (14 * d).toInt(), 0, (4 * d).toInt())
        }

        root.addView(TextView(this).apply {
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            text = "장기 추천 v3.6"
        })

        // 실시간 자동 인식 상태 배너
        statusView = TextView(this).apply {
            textSize = 14.5f
            setTypeface(typeface, Typeface.BOLD)
            setPadding((12 * d).toInt(), (10 * d).toInt(), (12 * d).toInt(), (10 * d).toInt())
            setBackgroundColor(Color.rgb(236, 241, 248))
        }
        root.addView(statusView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (8 * d).toInt() })

        targetsView = TextView(this).apply {
            textSize = 13f
            setPadding((4 * d).toInt(), (6 * d).toInt(), (4 * d).toInt(), (4 * d).toInt())
        }
        root.addView(targetsView)

        root.addView(sectionHeader("자동 인식 모드 (권장 — 매번 시작/공유앱 선택 불필요)"))
        root.addView(TextView(this).apply {
            textSize = 13f
            text = "접근성 서비스를 한 번만 켜 두면, 앱을 열거나 '공유할 앱'을 고르지 않아도 장기 게임 실행 시 자동으로 인식·추천하고 게임을 나가면 즉시 중지합니다.\n" +
                "※ Android 13 이상(One UI 등)에서 직접 설치한 APK는 접근성 스위치가 회색으로 잠겨 있을 수 있습니다. 그때는 아래 [앱 정보 열기] → 오른쪽 위 ⋮ → '제한된 설정 허용'을 한 번 눌러 주세요."
        })

        root.addView(button("1. 자동 인식 켜기 / 설정 (접근성)") {
            runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                .onFailure { Toast.makeText(this, "접근성 설정 화면을 열 수 없습니다", Toast.LENGTH_SHORT).show() }
        })
        root.addView(button("앱 정보 열기 ('제한된 설정 허용' 해제용)") {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        })
        root.addView(button("2. 자동 인식할 게임 앱 선택") {
            showAppPickerDialog()
        })

        autoLearnCheck = CheckBox(this).apply {
            text = "목록 외 앱에서 장기판 발견 시 자동 등록"
            textSize = 13.5f
            isChecked = AutoConfigStore.isAutoLearnEnabled(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                AutoConfigStore.saveSelection(
                    this@MainActivity,
                    selected = AutoConfigStore.getSelected(this@MainActivity),
                    excluded = AutoConfigStore.getExcluded(this@MainActivity),
                    autoLearn = checked,
                    alwaysAll = AutoConfigStore.isAlwaysAllEnabled(this@MainActivity)
                )
                broadcastAutoAction(AutoCaptureAccessibilityService.ACTION_AUTO_RELOAD_CONFIG)
                refreshStatus()
            }
        }
        root.addView(autoLearnCheck)

        autoPauseBtn = button("자동 인식 일시정지 / 재개") {
            if (!AutoCaptureAccessibilityService.isConnected) {
                Toast.makeText(this, "먼저 [1. 자동 인식 켜기]에서 접근성을 켜 주세요", Toast.LENGTH_SHORT).show()
                return@button
            }
            val act = if (AutoCaptureAccessibilityService.isAutoPaused) {
                AutoCaptureAccessibilityService.ACTION_AUTO_RESUME
            } else {
                AutoCaptureAccessibilityService.ACTION_AUTO_PAUSE
            }
            broadcastAutoAction(act)
            statusView.postDelayed({ refreshStatus() }, 180L)
        }
        root.addView(autoPauseBtn)

        root.addView(sectionHeader("수동 화면 캡처 모드 (보조 — 접근성을 쓰지 않을 때만)"))
        root.addView(TextView(this).apply {
            textSize = 13f
            text = "Android 14+에서는 수동 시작 시 '단일 앱 선택' 대신 '전체 화면'을 기본으로 요청합니다."
        })
        root.addView(button("오버레이 권한 설정") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        root.addView(button("수동 시작 (전체 화면 캡처)") {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                return@button
            }
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val intent = if (Build.VERSION.SDK_INT >= 34) {
                mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                mpm.createScreenCaptureIntent()
            }
            projection.launch(intent)
        })
        root.addView(button("수동 일시정지 / 재개") {
            val a = if (CaptureService.isPaused) CaptureService.ACTION_RESUME else CaptureService.ACTION_PAUSE
            runCatching { startService(Intent(this, CaptureService::class.java).setAction(a)) }
        })
        root.addView(button("수동 종료") {
            runCatching { startService(Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_STOP)) }
        })

        root.addView(sectionHeader("탑재 엔진 · 기능 (v3.6)"))
        root.addView(TextView(this).apply {
            textSize = 13.5f
            text = "• 대한장기협회 프로 기보 2,430국 기반 29,207국면 확장 DB\n" +
                "• Fairy-Stockfish 장기 신경망(janggi-9991472750de.nnue) + ARMv8.2 DotProd 가속\n" +
                "• 광원(마지막 착수 말) 감지로 내 순서일 때만 심층 수읽기(MultiPV=2)\n" +
                "• 포 장군·핀·기물 수/궁성 정밀 검증, 반복수 3회 자동 회피\n" +
                "• 1순위(빨간색) · 2순위(주황색) 동시 화살표 및 평가값 표시\n\n" +
                "※ 연습·AI 대전·복기 연구용으로 사용하세요. (자동 터치/대리 착수 기능 없음)"
        })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun broadcastAutoAction(action: String) {
        sendBroadcast(Intent(action).setPackage(packageName))
    }

    private fun refreshStatus() {
        val enabled = AutoConfigStore.isAccessibilityEnabled(this)
        val connected = AutoCaptureAccessibilityService.isConnected
        val paused = AutoCaptureAccessibilityService.isAutoPaused
        when {
            connected && paused -> {
                statusView.text = "⏸ 자동 인식 일시정지됨 (접근성 연결됨)"
                statusView.setBackgroundColor(Color.rgb(255, 244, 224))
                autoPauseBtn.text = "자동 인식 재개"
            }
            connected -> {
                statusView.text = "✅ 자동 인식 켜짐 — 게임을 실행하면 공유앱 선택 없이 자동 인식합니다"
                statusView.setBackgroundColor(Color.rgb(228, 246, 232))
                autoPauseBtn.text = "자동 인식 일시정지"
            }
            enabled -> {
                statusView.text = "⏳ 접근성 설정 켜짐 — 서비스 연결 대기 중 (잠시 후 다시 확인)"
                statusView.setBackgroundColor(Color.rgb(255, 249, 222))
                autoPauseBtn.text = "자동 인식 일시정지 / 재개"
            }
            else -> {
                statusView.text = "⚪ 자동 인식 꺼짐 — 아래 [1. 자동 인식 켜기]에서 한 번만 켜 두세요"
                statusView.setBackgroundColor(Color.rgb(236, 241, 248))
                autoPauseBtn.text = "자동 인식 일시정지 / 재개"
            }
        }

        val apps = runCatching { AutoConfigStore.queryLaunchableApps(this) }.getOrDefault(emptyList())
        val selected = AutoConfigStore.getSelected(this)
        val excluded = AutoConfigStore.getExcluded(this)
        val learned = AutoConfigStore.getLearned(this)
        val autoLearn = AutoConfigStore.isAutoLearnEnabled(this)
        if (::autoLearnCheck.isInitialized && autoLearnCheck.isChecked != autoLearn) {
            autoLearnCheck.isChecked = autoLearn
        }

        val activeLabels = apps.filter {
            (it.isLikelyJanggi && it.packageName !in excluded) ||
                it.packageName in selected ||
                (it.packageName in learned && it.packageName !in excluded)
        }.map { it.label }

        targetsView.text = buildString {
            append("감지 대상 게임: ")
            if (activeLabels.isEmpty()) {
                append(if (autoLearn) "아직 없음 (장기판이 있는 앱을 열면 자동 등록)" else "없음 ([2. 자동 인식할 게임 앱 선택]에서 지정)")
            } else {
                append(activeLabels.joinToString(", "))
            }
        }
    }

    private fun showAppPickerDialog() {
        val apps = runCatching { AutoConfigStore.queryLaunchableApps(this) }.getOrDefault(emptyList())
        if (apps.isEmpty()) {
            Toast.makeText(this, "설치된 앱 목록을 불러올 수 없습니다", Toast.LENGTH_SHORT).show()
            return
        }
        val selected = AutoConfigStore.getSelected(this).toMutableSet()
        val excluded = AutoConfigStore.getExcluded(this).toMutableSet()
        val learned = AutoConfigStore.getLearned(this)

        val names = Array(apps.size) { i ->
            val app = apps[i]
            val tag = when {
                app.isLikelyJanggi -> " (장기 자동감지)"
                app.packageName in learned -> " (자동등록됨)"
                else -> ""
            }
            "${app.label}$tag"
        }
        val checked = BooleanArray(apps.size) { i ->
            val app = apps[i]
            (app.isLikelyJanggi && app.packageName !in excluded) ||
                app.packageName in selected ||
                (app.packageName in learned && app.packageName !in excluded)
        }

        AlertDialog.Builder(this)
            .setTitle("자동 인식할 게임 앱 선택")
            .setMultiChoiceItems(names, checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("저장") { _, _ ->
                val newSelected = LinkedHashSet<String>()
                val newExcluded = LinkedHashSet<String>()
                for (i in apps.indices) {
                    val app = apps[i]
                    val isAutoOrLearned = app.isLikelyJanggi || app.packageName in learned
                    if (checked[i]) {
                        if (!app.isLikelyJanggi) newSelected.add(app.packageName)
                    } else {
                        if (isAutoOrLearned) newExcluded.add(app.packageName)
                    }
                }
                AutoConfigStore.saveSelection(
                    this,
                    selected = newSelected,
                    excluded = newExcluded,
                    autoLearn = AutoConfigStore.isAutoLearnEnabled(this),
                    alwaysAll = AutoConfigStore.isAlwaysAllEnabled(this)
                )
                broadcastAutoAction(AutoCaptureAccessibilityService.ACTION_AUTO_RELOAD_CONFIG)
                refreshStatus()
            }
            .setNegativeButton("취소", null)
            .show()
    }
}
