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

    private val projection = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null) {
            val i = Intent(this, CaptureService::class.java).setAction(CaptureService.ACTION_START)
                .putExtra("code", r.resultCode).putExtra("data", r.data)
            startForegroundService(i)
            GameWatchService.onCaptureStarted()
        } else {
            GameWatchService.onPromptCanceled()
        }
        statusView.postDelayed({ refreshStatus() }, 200L)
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
            text = "장기 추천 v4.1"
        })

        statusView = TextView(this).apply {
            textSize = 14f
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

        root.addView(sectionHeader("게임 실행 자동 감지 (Play 프로텍트 호환)"))
        root.addView(TextView(this).apply {
            textSize = 13f
            text = "접근성 권한을 완전히 제거하고 표준 '사용정보 접근 허용(UsageStatsManager)'으로 전환했습니다.\n" +
                "• 장기 게임을 열면 '공유할 앱 선택' 없이 전체 화면 캡처([지금 시작])만 1회 띄웁니다.\n" +
                "• 다른 앱으로 이동하면 화면 캡처를 유지한 채 0% 자동 대기(오버레이 숨김)로 들어가므로, 다시 게임으로 돌아오거나 다음 판을 시작할 때는 아무 버튼도 누를 필요 없이 즉시 재개됩니다."
        })

        root.addView(button("1. 오버레이 권한 허용") {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        root.addView(button("2. 사용정보 접근 허용 (게임 실행 자동 감지)") {
            val perPkg = Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName"))
            runCatching { startActivity(perPkg) }
                .onFailure {
                    runCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
                        .onFailure { Toast.makeText(this, "사용정보 접근 설정 화면을 열 수 없습니다", Toast.LENGTH_SHORT).show() }
                }
        })
        root.addView(button("감지할 게임 앱 선택") {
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
                reloadWatchIfRunning()
                refreshStatus()
            }
        }
        root.addView(autoLearnCheck)

        root.addView(button("자동 게임 감지 켜기 / 다시 시작") {
            if (!Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "먼저 [1. 오버레이 권한 허용]을 켜 주세요", Toast.LENGTH_SHORT).show()
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                return@button
            }
            if (!AutoConfigStore.hasUsageStatsPermission(this)) {
                Toast.makeText(this, "먼저 [2. 사용정보 접근 허용]을 켜 주세요", Toast.LENGTH_SHORT).show()
                runCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName"))) }
                    .onFailure { runCatching { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) } }
                return@button
            }
            AutoConfigStore.setWatchEnabledPref(this, true)
            runCatching {
                startForegroundService(Intent(this, GameWatchService::class.java).setAction(GameWatchService.ACTION_START_WATCH))
            }
            statusView.postDelayed({ refreshStatus() }, 200L)
        })

        root.addView(sectionHeader("캡처 세션 직접 제어"))
        root.addView(button("지금 바로 전체화면 공유 연결 (수동 1회)") {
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
        root.addView(button("일시정지 / 재개") {
            val a = if (CaptureService.isPaused) CaptureService.ACTION_RESUME else CaptureService.ACTION_PAUSE
            runCatching { startService(Intent(this, CaptureService::class.java).setAction(a)) }
            statusView.postDelayed({ refreshStatus() }, 180L)
        })
        root.addView(button("완전히 종료") {
            AutoConfigStore.setWatchEnabledPref(this, false)
            runCatching { startService(Intent(this, GameWatchService::class.java).setAction(GameWatchService.ACTION_STOP_WATCH)) }
            runCatching { stopService(Intent(this, CaptureService::class.java)) }
            statusView.postDelayed({ refreshStatus() }, 220L)
        })

        root.addView(sectionHeader("탑재 엔진 · 안정성 (v4.1)"))
        root.addView(TextView(this).apply {
            textSize = 13.5f
            text = "• 상대 차례 예상 착수 초심층 선행 수읽기(Pondering) + 256MB 해시 테이블\n" +
                "• 단일 통합 필승 탐색(Split-Beam MultiPV=1): 예상 적중 시 즉시/단축 확정, 외통수 발견 시 0초 표시\n" +
                "• 상대 '한수쉼' / '한수 쉼' 중앙 텍스트(다중 폰트·차분) + 하단 HUD 차례 반전 감지 버그 수정\n" +
                "• Full-LTO + Precomputed Magics ARMv8.2 DotProd 가속 (최대 4코어 · 배경 우선순위)\n" +
                "• 프로 9단 진영별 가중치 + NNUE 교차검증 포진 북(29,207국면), 중반 한수쉼 차단·빅장 회피\n" +
                "• 720p 저전력 제로-버퍼 캡처(Image 즉시 반환 · Surface 분리) 및 프리징·메모리 누수 차단\n\n" +
                "※ 연습·AI 대전·복기 연구용으로 사용하세요. (자동 터치/대리 착수 기능 없음)"
        })

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasUsage = AutoConfigStore.hasUsageStatsPermission(this)
        if (hasOverlay && hasUsage && AutoConfigStore.isWatchEnabledPref(this) && !GameWatchService.isRunning) {
            runCatching {
                startForegroundService(Intent(this, GameWatchService::class.java).setAction(GameWatchService.ACTION_START_WATCH))
            }
            statusView.postDelayed({ refreshStatus() }, 250L)
        }
        refreshStatus()
    }

    private fun reloadWatchIfRunning() {
        if (GameWatchService.isRunning) {
            runCatching {
                startService(Intent(this, GameWatchService::class.java).setAction(GameWatchService.ACTION_RELOAD_CONFIG))
            }
        }
    }

    private fun refreshStatus() {
        val hasOverlay = Settings.canDrawOverlays(this)
        val hasUsage = AutoConfigStore.hasUsageStatsPermission(this)
        val watchOn = GameWatchService.isRunning
        val capOn = CaptureService.isRunning
        val paused = CaptureService.isPaused
        val standby = CaptureService.isAutoStandby

        val lines = ArrayList<String>(2)
        when {
            capOn && paused -> {
                lines.add("⏸ 추천 일시정지됨 (알림/버튼에서 재개)")
                statusView.setBackgroundColor(Color.rgb(255, 244, 224))
            }
            capOn && standby -> {
                lines.add("✅ 자동 대기 중 — 장기 게임으로 가면 허용창 없이 즉시 재개")
                statusView.setBackgroundColor(Color.rgb(228, 246, 232))
            }
            capOn -> {
                lines.add("✅ 화면 인식 실행 중 (자동 감지: ${if (watchOn) "켜짐" else "꺼짐"})")
                statusView.setBackgroundColor(Color.rgb(228, 246, 232))
            }
            watchOn && hasUsage -> {
                lines.add("✅ 자동 게임 감지 켜짐 — 장기 게임을 열면 자동 실행됩니다")
                statusView.setBackgroundColor(Color.rgb(228, 246, 232))
            }
            else -> {
                val missing = ArrayList<String>(2)
                if (!hasOverlay) missing.add("오버레이")
                if (!hasUsage) missing.add("사용정보 접근")
                if (missing.isNotEmpty()) {
                    lines.add("⚪ 권한 필요: ${missing.joinToString(", ")}")
                } else {
                    lines.add("⚪ 자동 감지 꺼짐 — [자동 게임 감지 켜기]를 눌러 주세요")
                }
                statusView.setBackgroundColor(Color.rgb(236, 241, 248))
            }
        }
        statusView.text = lines.joinToString("\n")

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
                append(if (autoLearn) "아직 없음 (장기판이 있는 앱을 열면 자동 등록)" else "없음 ([감지할 게임 앱 선택]에서 지정)")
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
            .setTitle("감지할 게임 앱 선택")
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
                reloadWatchIfRunning()
                refreshStatus()
            }
            .setNegativeButton("취소", null)
            .show()
    }
}
