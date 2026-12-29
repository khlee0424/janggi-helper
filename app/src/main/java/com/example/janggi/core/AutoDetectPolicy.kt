package com.example.janggi.core

const val USAGE_EVENT_RESUMED = 1   // UsageEvents.Event.ACTIVITY_RESUMED
const val USAGE_EVENT_STOPPED = 23  // UsageEvents.Event.ACTIVITY_STOPPED

data class UsageEventRecord(
    val packageName: String,
    val className: String?,
    val eventType: Int,
    val timeStamp: Long
)

/** 자동 감지 서비스의 현재 감시 모드 */
enum class MonitorMode {
    INACTIVE,
    ACTIVE_GAME,
    PROBE_UNKNOWN
}

/** 패키지명·앱 이름 키워드 및 시스템/오버레이 예외 판별 */
object GamePackageDetector {
    private val PKG_KEYWORDS = listOf(
        "janggi", "jangki", "changgi", "koreanchess", "korean_chess", "korean.chess"
    )
    private val LABEL_KEYWORDS = listOf(
        "장기", "將棋", "janggi", "jangki", "changgi", "korean chess"
    )

    private val NEVER_GAME_EXACT = setOf(
        "android",
        "com.android.settings",
        "com.android.vending",
        "com.sec.android.app.samsungapps",
        "com.google.android.permissioncontroller",
        "com.android.permissioncontroller",
        "com.android.packageinstaller",
        "com.android.packageinstaller.samsung",
        "com.google.android.packageinstaller",
        "com.android.phone",
        "com.samsung.android.dialer",
        "com.samsung.android.incallui",
        "com.android.contacts",
        "com.samsung.android.messaging",
        "com.google.android.apps.messaging",
        "com.kakao.talk"
    )

    // StartActivity는 투명 트램펄린이므로 제외해 게임 위에서 호출돼도 currentAppPkg가 유지되도록 한다.
    private val SELF_UI_CLASSES = setOf(
        "com.example.janggi.MainActivity"
    )

    fun isLikelyJanggiApp(
        packageName: String,
        label: String,
        selfPackage: String = "com.example.janggi"
    ): Boolean {
        if (packageName.isBlank() || packageName == selfPackage) return false
        val pkgLow = packageName.lowercase()
        val lblLow = label.lowercase()
        return PKG_KEYWORDS.any { it in pkgLow } || LABEL_KEYWORDS.any { it in lblLow }
    }

    fun isNeverGamePackage(
        pkg: String,
        selfPackage: String,
        homePackages: Set<String>
    ): Boolean {
        if (pkg.isBlank() || pkg == selfPackage || pkg in homePackages) return true
        return pkg in NEVER_GAME_EXACT
    }

    private val TRANSIENT_PACKAGES = setOf(
        "android",
        "com.android.systemui",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
        "com.samsung.android.permissioncontroller",
        "com.samsung.android.app.smartcapture",
        "com.samsung.android.game.gametools",
        "com.samsung.android.game.gos",
        "com.samsung.android.app.cocktailbarservice"
    )

    /**
     * 오버레이 뷰 갱신, 투명 StartActivity, 키보드(IME), 볼륨·권한·상단 알림·삼성 게임부스터 등 일시적 이벤트가
     * 현재 실행 중인 게임을 떠난 것으로 오판되지 않도록 필터링한다.
     */
    fun isTransientOverlayEvent(
        pkg: String,
        className: String?,
        selfPackage: String,
        imePackages: Set<String>
    ): Boolean {
        if (pkg in imePackages || pkg.contains("inputmethod", ignoreCase = true) || pkg == "com.samsung.android.honeyboard") {
            return true
        }
        if (pkg in TRANSIENT_PACKAGES) return true
        if (pkg == selfPackage) {
            return className !in SELF_UI_CLASSES
        }
        return false
    }
}

/**
 * 전면 앱 패키지·액티비티 생명주기·화면 켜짐 상태·자동/수동 선택 목록을 조합해
 * 자동 인식을 켤지(ACTIVE_GAME), 탐색할지(PROBE_UNKNOWN), 대기할지(INACTIVE) 판정한다.
 */
class ForegroundGameTracker(
    val selfPackage: String = "com.example.janggi"
) {
    var homePackages: Set<String> = emptySet()
    var imePackages: Set<String> = emptySet()
    var autoDetectedJanggi: Set<String> = emptySet()
    var explicitSelected: Set<String> = emptySet()
    var explicitExcluded: Set<String> = emptySet()
    val learnedPackages: MutableSet<String> = LinkedHashSet()
    var autoLearnUnknownApps: Boolean = true
    var alwaysAllApps: Boolean = false

    var currentAppPkg: String? = null
        private set
    var currentAppClass: String? = null
        private set
    var isScreenInteractive: Boolean = true
        private set

    fun effectiveTargets(): Set<String> {
        val out = LinkedHashSet<String>()
        for (p in autoDetectedJanggi) if (p !in explicitExcluded && p != selfPackage) out.add(p)
        for (p in explicitSelected) if (p != selfPackage) out.add(p)
        for (p in learnedPackages) if (p !in explicitExcluded && p != selfPackage) out.add(p)
        return out
    }

    fun registerRuntimeLabel(pkg: String, label: String) {
        if (pkg !in explicitExcluded && GamePackageDetector.isLikelyJanggiApp(pkg, label, selfPackage)) {
            if (pkg !in autoDetectedJanggi) {
                autoDetectedJanggi = autoDetectedJanggi + pkg
            }
        }
    }

    fun onWindowEvent(pkg: String?, className: String?): MonitorMode {
        if (pkg.isNullOrBlank()) return currentMode()
        if (GamePackageDetector.isTransientOverlayEvent(pkg, className, selfPackage, imePackages)) {
            return currentMode()
        }
        currentAppPkg = pkg
        currentAppClass = className
        return currentMode()
    }

    fun onActivityStopped(pkg: String?, className: String?): MonitorMode {
        if (!pkg.isNullOrBlank() && pkg == currentAppPkg) {
            if (!GamePackageDetector.isTransientOverlayEvent(pkg, className, selfPackage, imePackages)) {
                if (currentAppClass == null || className == null || className == currentAppClass) {
                    currentAppPkg = null
                    currentAppClass = null
                }
            }
        }
        return currentMode()
    }

    fun processUsageEvents(events: Iterable<UsageEventRecord>): MonitorMode {
        for (e in events) {
            when (e.eventType) {
                USAGE_EVENT_RESUMED -> onWindowEvent(e.packageName, e.className)
                USAGE_EVENT_STOPPED -> onActivityStopped(e.packageName, e.className)
            }
        }
        return currentMode()
    }

    fun onScreenInteractive(interactive: Boolean): MonitorMode {
        isScreenInteractive = interactive
        return currentMode()
    }

    fun currentMode(): MonitorMode {
        if (!isScreenInteractive) return MonitorMode.INACTIVE
        val pkg = currentAppPkg ?: return MonitorMode.INACTIVE
        if (pkg in effectiveTargets()) return MonitorMode.ACTIVE_GAME
        if (GamePackageDetector.isNeverGamePackage(pkg, selfPackage, homePackages)) return MonitorMode.INACTIVE
        if (alwaysAllApps) return MonitorMode.ACTIVE_GAME
        if (autoLearnUnknownApps && pkg !in explicitExcluded) return MonitorMode.PROBE_UNKNOWN
        return MonitorMode.INACTIVE
    }

    fun onBoardConfirmedInCurrentApp(): Boolean {
        val pkg = currentAppPkg ?: return false
        if (GamePackageDetector.isNeverGamePackage(pkg, selfPackage, homePackages) || pkg in explicitExcluded) {
            return false
        }
        if (pkg in effectiveTargets()) return false
        learnedPackages.add(pkg)
        return true
    }
}
