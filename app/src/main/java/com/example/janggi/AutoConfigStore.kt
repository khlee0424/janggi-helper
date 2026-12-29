package com.example.janggi

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.view.inputmethod.InputMethodManager
import com.example.janggi.core.GamePackageDetector

internal data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val isLikelyJanggi: Boolean
)

/** 자동 감지 설정 저장소 및 UsageStats 권한/설치 앱/런처/키보드 패키지 조회 헬퍼 */
internal object AutoConfigStore {
    private const val PREFS = "auto_cfg"
    private const val KEY_SELECTED = "selected_pkgs"
    private const val KEY_EXCLUDED = "excluded_pkgs"
    private const val KEY_LEARNED = "learned_pkgs"
    private const val KEY_AUTO_LEARN = "auto_learn"
    private const val KEY_ALWAYS_ALL = "always_all"
    private const val KEY_WATCH_ENABLED = "watch_enabled"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getSelected(ctx: Context): Set<String> =
        prefs(ctx).getStringSet(KEY_SELECTED, emptySet())?.toSet() ?: emptySet()

    fun getExcluded(ctx: Context): Set<String> =
        prefs(ctx).getStringSet(KEY_EXCLUDED, emptySet())?.toSet() ?: emptySet()

    fun getLearned(ctx: Context): Set<String> =
        prefs(ctx).getStringSet(KEY_LEARNED, emptySet())?.toSet() ?: emptySet()

    fun isAutoLearnEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_AUTO_LEARN, true)

    fun isAlwaysAllEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_ALWAYS_ALL, false)

    fun isWatchEnabledPref(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_WATCH_ENABLED, true)

    fun setWatchEnabledPref(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_WATCH_ENABLED, enabled).apply()
    }

    fun saveSelection(
        ctx: Context,
        selected: Set<String>,
        excluded: Set<String>,
        autoLearn: Boolean,
        alwaysAll: Boolean
    ) {
        prefs(ctx).edit()
            .putStringSet(KEY_SELECTED, selected.toSet())
            .putStringSet(KEY_EXCLUDED, excluded.toSet())
            .putBoolean(KEY_AUTO_LEARN, autoLearn)
            .putBoolean(KEY_ALWAYS_ALL, alwaysAll)
            .apply()
    }

    fun saveLearned(ctx: Context, learned: Set<String>) {
        prefs(ctx).edit().putStringSet(KEY_LEARNED, learned.toSet()).apply()
    }

    fun queryLaunchableApps(ctx: Context): List<InstalledAppInfo> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolves = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        val selected = getSelected(ctx)
        val excluded = getExcluded(ctx)
        val learned = getLearned(ctx)
        val map = LinkedHashMap<String, InstalledAppInfo>()
        for (ri in resolves) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (pkg == ctx.packageName || map.containsKey(pkg)) continue
            val label = runCatching { ri.loadLabel(pm).toString() }.getOrDefault(pkg).ifBlank { pkg }
            val likely = GamePackageDetector.isLikelyJanggiApp(pkg, label, ctx.packageName)
            map[pkg] = InstalledAppInfo(pkg, label, likely)
        }
        return map.values.sortedWith(
            compareByDescending<InstalledAppInfo> {
                val active = (it.isLikelyJanggi && it.packageName !in excluded) ||
                    it.packageName in selected ||
                    (it.packageName in learned && it.packageName !in excluded)
                it.isLikelyJanggi || active
            }.thenBy { it.label.lowercase() }
        )
    }

    fun queryHomePackages(ctx: Context): Set<String> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolves = if (Build.VERSION.SDK_INT >= 33) {
            pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(intent, 0)
        }
        return resolves.mapNotNull { it.activityInfo?.packageName }.toSet()
    }

    fun queryImePackages(ctx: Context): Set<String> {
        val imm = ctx.getSystemService(InputMethodManager::class.java) ?: return emptySet()
        return runCatching {
            imm.enabledInputMethodList.mapNotNull { it.packageName }.toSet()
        }.getOrDefault(emptySet())
    }

    fun hasUsageStatsPermission(ctx: Context): Boolean {
        val appOps = ctx.getSystemService(AppOpsManager::class.java) ?: return false
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            ctx.packageName
        )
        return if (mode == AppOpsManager.MODE_DEFAULT) {
            ctx.checkCallingOrSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            mode == AppOpsManager.MODE_ALLOWED
        }
    }
}
