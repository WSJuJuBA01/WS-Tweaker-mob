package com.ws.tweakermob

import android.content.Context

data class TweakStep(
    val id: String,
    val title: String,
    val desc: String,
    val defaultOn: Boolean,
    val run: () -> String
)

object AutoTweak {

    // Консервативный список известного мусора. Дополняй под свой телефон.
    private val BLOAT = setOf(
        // Facebook, предустановленный
        "com.facebook.appmanager",
        "com.facebook.services",
        "com.facebook.system",
        // Google
        "com.google.android.videos",
        "com.google.android.music",
        "com.google.android.apps.magazines",
        // Samsung
        "com.samsung.android.bixby.agent",
        "com.samsung.android.bixby.service",
        "com.samsung.android.app.spage",
        "com.samsung.android.visionintelligence",
        "com.samsung.android.game.gamehome",
        "com.samsung.android.kidsinstaller",
        "com.samsung.android.app.tips",
        // Xiaomi
        "com.miui.analytics",
        "com.miui.msa.global",
        "com.miui.bugreport",
        "com.xiaomi.mipicks",
        "com.miui.hybrid"
    )

    fun buildPlan(context: Context, p: DeviceProfile, apps: List<AppItem>): List<TweakStep> {
        val ctx = context.applicationContext
        val steps = mutableListOf<TweakStep>()

        if (p.tier != Tier.HIGH) {
            val scale = if (p.tier == Tier.LOW) "0.5" else "0.75"
            steps += TweakStep(
                id = "anim",
                title = "Анимации ${scale}x",
                desc = "Интерфейс ощущается быстрее",
                defaultOn = true
            ) { Tweaks.setAnimations(scale).msg() }
        }

        steps += TweakStep(
            id = "cache",
            title = "Очистить кэш",
            desc = "Освобождает место и разгружает систему",
            defaultOn = true
        ) { Tweaks.trimCaches().msg() }

        steps += TweakStep(
            id = "clean",
            title = "Остановить фоновые приложения",
            desc = "Закроет сторонние приложения, кроме лаунчера и клавиатуры",
            defaultOn = p.tier != Tier.HIGH
        ) { "Остановлено: ${Tweaks.cleanMemory(ctx)}" }

        val bloat = apps.filter {
            it.pkg in BLOAT && it.enabled && !Tweaks.isProtected(ctx, it.pkg)
        }
        if (bloat.isNotEmpty()) {
            val names = bloat.joinToString { it.label }.take(150)

            steps += TweakStep(
                id = "bg",
                title = "Запретить фон известному мусору (${bloat.size})",
                desc = names,
                defaultOn = true
            ) {
                bloat.forEach { Tweaks.restrictBackground(it.pkg) }
                "Готово"
            }

            steps += TweakStep(
                id = "debloat",
                title = "Отключить известный мусор (${bloat.size})",
                desc = "Вернуть можно кнопкой «Включить» в списке приложений",
                defaultOn = false
            ) {
                val ok = bloat.count { Tweaks.disableApp(it.pkg).ok }
                "Отключено: $ok из ${bloat.size}"
            }
        }

        if (p.tier != Tier.HIGH) {
            steps += TweakStep(
                id = "scan",
                title = "Выключить фоновый поиск Wi-Fi и Bluetooth",
                desc = "Меньше фоновой нагрузки. Точность геолокации может слегка упасть",
                defaultOn = false
            ) {
                ShizukuShell.exec("settings put global wifi_scan_always_enabled 0")
                ShizukuShell.exec("settings put global ble_scan_always_enabled 0").msg()
            }
        }

        if (p.sdk >= 24) {
            steps += TweakStep(
                id = "art",
                title = "Пересобрать ART",
                desc = "Ускоряет запуск приложений. Может занять несколько минут",
                defaultOn = false
            ) { ShizukuShell.exec("cmd package compile -m speed-profile -a").msg() }
        }

        return steps
    }

    fun run(steps: List<TweakStep>): List<String> =
        steps.map { step ->
            val result = try {
                step.run()
            } catch (t: Throwable) {
                "ошибка: ${t.message}"
            }
            "${step.title}: $result"
        }
}
