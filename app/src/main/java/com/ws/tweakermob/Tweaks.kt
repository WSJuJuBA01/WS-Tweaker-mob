package com.ws.tweakermob

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.provider.Settings

data class AppItem(
    val pkg: String,
    val label: String,
    val isSystem: Boolean,
    val enabled: Boolean
)

fun ShellResult.msg(): String =
    if (ok) "Готово"
    else "Ошибка: " + err.ifBlank { out }.ifBlank { "код $code" }.take(100)

object Tweaks {

    private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"

    // Критичные пакеты, которые нельзя отключать
    private val PROTECTED_PREFIXES = listOf(
        "com.android.systemui",
        "com.android.settings",
        "com.android.phone",
        "com.android.providers",
        "com.android.shell",
        "com.android.server",
        "com.android.bluetooth",
        "com.android.nfc",
        "com.android.inputmethod",
        "com.android.packageinstaller",
        "com.android.permissioncontroller",
        "com.android.launcher",
        "com.android.networkstack",
        "com.android.webview",
        "com.android.emergency",
        "com.android.cellbroadcast",
        "com.android.stk",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.permissioncontroller",
        "com.google.android.packageinstaller",
        "com.google.android.inputmethod",
        "com.google.android.webview",
        SHIZUKU_PKG
    )

    fun ramMb(context: Context): Pair<Long, Long> {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return (info.availMem / 1048576) to (info.totalMem / 1048576)
    }

    fun loadApps(context: Context): List<AppItem> {
        val pm = context.packageManager
        return pm.getInstalledApplications(0)
            .filter { it.packageName != context.packageName }
            .map {
                AppItem(
                    pkg = it.packageName,
                    label = it.loadLabel(pm).toString(),
                    isSystem = (it.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
                    enabled = it.enabled
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    private fun homePackage(context: Context): String? {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return context.packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName
    }

    private fun imePackage(context: Context): String? =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.substringBefore('/')

    fun isProtected(context: Context, pkg: String): Boolean =
        pkg == "android" ||
            pkg == homePackage(context) ||
            pkg == imePackage(context) ||
            PROTECTED_PREFIXES.any { pkg.startsWith(it) }

    fun forceStop(pkg: String): ShellResult =
        ShizukuShell.exec("am force-stop $pkg")

    fun restrictBackground(pkg: String): ShellResult {
        ShizukuShell.exec("cmd appops set $pkg RUN_IN_BACKGROUND ignore")
        val result = ShizukuShell.exec("cmd appops set $pkg RUN_ANY_IN_BACKGROUND ignore")
        val bucket = ShizukuShell.exec("am set-standby-bucket $pkg restricted")
        if (!bucket.ok) ShizukuShell.exec("am set-standby-bucket $pkg rare")
        ShizukuShell.exec("am force-stop $pkg")
        return result
    }

    fun allowBackground(pkg: String): ShellResult {
        ShizukuShell.exec("cmd appops set $pkg RUN_IN_BACKGROUND allow")
        val result = ShizukuShell.exec("cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow")
        ShizukuShell.exec("am set-standby-bucket $pkg active")
        return result
    }

    fun disableApp(pkg: String): ShellResult =
        ShizukuShell.exec("pm disable-user --user 0 $pkg")

    fun enableApp(pkg: String): ShellResult =
        ShizukuShell.exec("pm enable --user 0 $pkg")

    // Останавливает все сторонние приложения, кроме лаунчера, клавиатуры и Shizuku
    fun cleanMemory(context: Context): Int {
        val home = homePackage(context)
        val ime = imePackage(context)
        val targets = loadApps(context)
            .filter { !it.isSystem && it.enabled && it.pkg != home && it.pkg != ime && it.pkg != SHIZUKU_PKG }
            .map { it.pkg }
        if (targets.isEmpty()) return 0
        ShizukuShell.exec(targets.joinToString("; ") { "am force-stop $it" })
        return targets.size
    }

    fun trimCaches(): ShellResult =
        ShizukuShell.exec("pm trim-caches 999G")

    fun setAnimations(scale: String): ShellResult {
        var last = ShellResult(0, "", "")
        for (key in listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")) {
            last = ShizukuShell.exec("settings put global $key $scale")
            if (!last.ok) return last
        }
        return last
    }
}
