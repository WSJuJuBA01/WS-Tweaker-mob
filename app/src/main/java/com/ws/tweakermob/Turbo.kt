package com.ws.tweakermob

import android.content.Context

enum class Risk(val label: String) {
    SAFE("безопасно"),
    MEDIUM("с оговорками")
}

sealed class Part {
    // settings put <ns> <key> <value>
    data class Setting(val ns: String, val key: String, val value: String) : Part()

    // device_config put activity_manager <key> <value>
    data class Config(val key: String, val value: String) : Part()
}

data class TurboTweak(
    val id: String,
    val title: String,
    val desc: String,
    val risk: Risk,
    val recommended: Boolean,
    val parts: List<Part>
)

data class TurboAction(
    val id: String,
    val title: String,
    val desc: String,
    val quick: Boolean,
    val run: () -> ShellResult
)

object Turbo {

    private const val NULL = "__null__"
    private const val CFG = "activity_manager"
    private const val PREFS = "turbo"

    fun tweaks(ramTotalMb: Long, sdk: Int): List<TurboTweak> {
        val cached = when {
            ramTotalMb <= 3300 -> 48
            ramTotalMb <= 6300 -> 64
            else -> 96
        }
        val list = mutableListOf<TurboTweak>()

        if (sdk >= 30) {
            list += TurboTweak(
                id = "cached",
                title = "Больше приложений в памяти",
                desc = "Лимит кэшированных процессов $cached вместо стандартных 32. Приложения реже перезапускаются с нуля.",
                risk = Risk.SAFE,
                recommended = true,
                parts = listOf(Part.Config("max_cached_processes", cached.toString()))
            )
            list += TurboTweak(
                id = "compaction",
                title = "Сжатие фоновых приложений",
                desc = "Система сжимает память фоновых приложений вместо того, чтобы их убивать.",
                risk = Risk.SAFE,
                recommended = true,
                parts = listOf(Part.Config("use_compaction", "true"))
            )
        }

        if (sdk >= 29) {
            list += TurboTweak(
                id = "nolog",
                title = "Не вести журнал запусков",
                desc = "Отключает логирование запуска экранов приложений, чуть меньше фоновой работы.",
                risk = Risk.SAFE,
                recommended = true,
                parts = listOf(Part.Setting("global", "activity_starts_logging_enabled", "0"))
            )
        }

        if (sdk >= 31) {
            list += TurboTweak(
                id = "blur",
                title = "Отключить размытие окон",
                desc = "Снимает нагрузку с видеочипа, если система использует размытие. На Realme эффект может быть малозаметен.",
                risk = Risk.SAFE,
                recommended = true,
                parts = listOf(Part.Setting("global", "disable_window_blurs", "1"))
            )
            list += TurboTweak(
                id = "phantom",
                title = "Не убивать дочерние процессы",
                desc = "Система не будет убивать вспомогательные процессы приложений. Меньше вылетов, но чуть больше расход батареи.",
                risk = Risk.MEDIUM,
                recommended = false,
                parts = listOf(Part.Setting("global", "settings_enable_monitor_phantom_procs", "false"))
            )
        }

        list += TurboTweak(
            id = "refresh",
            title = "Фиксировать 90 Гц",
            desc = "Интерфейс плавнее, но батарея садится быстрее. Realme может перекрывать это своей настройкой: Экран и яркость, Частота обновления.",
            risk = Risk.MEDIUM,
            recommended = false,
            parts = listOf(
                Part.Setting("system", "peak_refresh_rate", "90.0"),
                Part.Setting("system", "min_refresh_rate", "90.0")
            )
        )

        list += TurboTweak(
            id = "scans",
            title = "Меньше фоновых сканов",
            desc = "Выключает постоянный поиск Wi-Fi и Bluetooth и сетевые рекомендации. Геолокация может определяться чуть дольше.",
            risk = Risk.MEDIUM,
            recommended = false,
            parts = listOf(
                Part.Setting("global", "wifi_scan_always_enabled", "0"),
                Part.Setting("global", "ble_scan_always_enabled", "0"),
                Part.Setting("global", "network_recommendations_enabled", "0")
            )
        )

        return list
    }

    val actions: List<TurboAction> = listOf(
        TurboAction(
            id = "killall",
            title = "Мягкая очистка памяти",
            desc = "Закрывает кэшированные фоновые процессы. То, что на экране, не трогает.",
            quick = true
        ) { ShizukuShell.exec("am kill-all") },
        TurboAction(
            id = "trim",
            title = "Очистить кэш приложений",
            desc = "Освобождает место, занятое кэшем.",
            quick = true
        ) { Tweaks.trimCaches() },
        TurboAction(
            id = "idle",
            title = "Обслуживание накопителя (TRIM)",
            desc = "Запускает фоновое обслуживание и TRIM, это помогает скорости записи.",
            quick = true
        ) { ShizukuShell.exec("sm idle-maint run") },
        TurboAction(
            id = "bgdex",
            title = "Фоновая оптимизация приложений",
            desc = "Запускает системную задачу dexopt прямо сейчас.",
            quick = true
        ) { ShizukuShell.exec("cmd package bg-dexopt-job") },
        TurboAction(
            id = "art",
            title = "Пересобрать ART (долго)",
            desc = "Компилирует все приложения по профилям. Может идти несколько минут, не закрывай приложение.",
            quick = false
        ) { ShizukuShell.exec("cmd package compile -m speed-profile -a") }
    )

    // ---------- чтение состояния ----------

    private fun readValue(command: String): String? {
        val r = ShizukuShell.exec(command)
        val v = r.out.trim()
        return if (!r.ok || v.isEmpty() || v == "null") null else v
    }

    private fun current(p: Part): String? = when (p) {
        is Part.Setting -> readValue("settings get ${p.ns} ${p.key}")
        is Part.Config -> readValue("device_config get $CFG ${p.key}")
    }

    private fun target(p: Part): String = when (p) {
        is Part.Setting -> p.value
        is Part.Config -> p.value
    }

    private fun storeKey(p: Part): String = when (p) {
        is Part.Setting -> "s:${p.ns}:${p.key}"
        is Part.Config -> "c:${p.key}"
    }

    fun isOn(t: TurboTweak): Boolean = t.parts.all { current(it) == target(it) }

    // ---------- применение и откат ----------

    fun apply(context: Context, t: TurboTweak): ShellResult {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var last = ShellResult(0, "", "")
        for (p in t.parts) {
            val k = storeKey(p)
            // запоминаем исходное значение, чтобы потом вернуть
            if (!prefs.contains(k)) {
                prefs.edit().putString(k, current(p) ?: NULL).apply()
            }
            last = when (p) {
                is Part.Setting ->
                    ShizukuShell.exec("settings put ${p.ns} ${p.key} ${p.value}")
                is Part.Config -> {
                    ShizukuShell.exec("device_config set_sync_disabled_for_tests persistent")
                    ShizukuShell.exec("device_config put $CFG ${p.key} ${p.value}")
                }
            }
            if (!last.ok) return last
        }
        return last
    }

    private fun revert(context: Context, t: TurboTweak): ShellResult {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        var last = ShellResult(0, "", "")
        for (p in t.parts) {
            val k = storeKey(p)
            val old = prefs.getString(k, null)
            val restore = old != null && old != NULL
            last = when (p) {
                is Part.Setting ->
                    if (restore) ShizukuShell.exec("settings put ${p.ns} ${p.key} $old")
                    else ShizukuShell.exec("settings delete ${p.ns} ${p.key}")
                is Part.Config ->
                    if (restore) ShizukuShell.exec("device_config put $CFG ${p.key} $old")
                    else ShizukuShell.exec("device_config delete $CFG ${p.key}")
            }
            prefs.edit().remove(k).apply()
        }
        return last
    }

    // Возвращаем синхронизацию флагов Google, когда ни один device_config-твик не включён
    private fun releaseSyncIfUnused(all: List<TurboTweak>) {
        val stillUsed = all.any { tw -> tw.parts.any { it is Part.Config } && isOn(tw) }
        if (!stillUsed) {
            ShizukuShell.exec("device_config set_sync_disabled_for_tests none")
        }
    }

    fun turnOff(context: Context, t: TurboTweak, all: List<TurboTweak>): ShellResult {
        val r = revert(context, t)
        releaseSyncIfUnused(all)
        return r
    }

    fun applyRecommended(context: Context, all: List<TurboTweak>): List<String> {
        val lines = mutableListOf<String>()
        for (t in all.filter { it.recommended }) {
            lines += "${t.title}: ${apply(context, t).msg()}"
        }
        for (a in actions.filter { it.quick }) {
            lines += "${a.title}: ${a.run().msg()}"
        }
        return lines
    }

    fun revertAll(context: Context, all: List<TurboTweak>): List<String> {
        val lines = mutableListOf<String>()
        for (t in all) {
            if (isOn(t)) lines += "${t.title}: ${revert(context, t).msg()}"
        }
        releaseSyncIfUnused(all)
        if (lines.isEmpty()) lines += "Нечего откатывать"
        return lines
    }
}
