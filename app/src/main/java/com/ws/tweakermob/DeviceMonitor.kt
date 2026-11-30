package com.ws.tweakermob

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.BatteryManager
import android.os.Build
import java.io.File

/** Данные одного логического ядра CPU. Частоты могут быть недоступны на отдельных прошивках. */
data class CpuCoreReading(
    val index: Int,
    val usagePercent: Float?,
    val frequencyMhz: Float?,
    val maxFrequencyMhz: Float?
)

data class GpuReading(
    val vendor: String,
    val renderer: String,
    val openGlVersion: String,
    val usagePercent: Float?,
    val frequencyMhz: Float?
)

data class DeviceSnapshot(
    val sampledAtMillis: Long,
    val deviceName: String,
    val socName: String,
    val cpuUsagePercent: Float?,
    val cpuCores: List<CpuCoreReading>,
    val ramTotalBytes: Long,
    val ramAvailableBytes: Long,
    val batteryPercent: Int?,
    val batteryTemperatureC: Float?,
    val socTemperatureC: Float?,
    val batteryVoltageMv: Int?,
    val batteryCurrentMa: Float?,
    val batteryStatus: String,
    val batteryHealth: String,
    val batteryTechnology: String?,
    val gpu: GpuReading
) {
    val ramUsedBytes: Long
        get() = (ramTotalBytes - ramAvailableBytes).coerceAtLeast(0L)
}

private data class CpuTicks(
    val total: Long,
    val idle: Long
)

/** Всё, что удалось прочитать одной командой через Shizuku. */
private class ShellData(
    val ticks: Map<String, CpuTicks>,
    val curKhz: Map<Int, Long>,
    val maxKhz: Map<Int, Long>,
    val zoneTypes: Map<Int, String>,
    val zoneTemps: Map<Int, String>,
    val gpuFiles: Map<String, String>,
    val devfreqCur: Map<String, Long>
)

private val GPU_USAGE_PATHS = listOf(
    "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
    "/sys/class/kgsl/kgsl-3d0/devfreq/gpu/load",
    "/sys/class/misc/mali0/device/utilization",
    "/sys/devices/platform/gpu/gpu_busy",
    "/sys/class/devfreq/gpu/load",
    "/sys/kernel/ged/hal/gpu_utilization",
    "/sys/module/ged/parameters/gpu_loading"
)

private val GPU_FREQ_PATHS = listOf(
    "/sys/class/kgsl/kgsl-3d0/gpuclk",
    "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
    "/sys/class/devfreq/gpu/cur_freq",
    "/sys/devices/platform/gpu/devfreq/gpu/cur_freq"
)

/**
 * Обычным приложениям Android закрывает /proc/stat и часть /sys, поэтому всё читаем
 * из оболочки Shizuku одной командой: grep -H печатает «путь:значение».
 */
private val SHELL_SCRIPT: String = listOf(
    "grep '^cpu' /proc/stat",
    "grep -H . /sys/devices/system/cpu/cpu[0-9]*/cpufreq/scaling_cur_freq " +
        "/sys/devices/system/cpu/cpu[0-9]*/cpufreq/cpuinfo_max_freq 2>/dev/null",
    "grep -H . /sys/class/thermal/thermal_zone*/type " +
        "/sys/class/thermal/thermal_zone*/temp 2>/dev/null",
    "grep -H . ${(GPU_USAGE_PATHS + GPU_FREQ_PATHS).joinToString(" ")} " +
        "/sys/class/devfreq/*/cur_freq 2>/dev/null"
).joinToString("; ")

private val SOC_SENSOR_MARKERS = listOf(
    "cpu",
    "soc",
    "gpu",
    "ap_thermal",
    "ap-thermal",
    "cluster"
)

class DeviceMonitor(context: Context) {

    private val appContext = context.applicationContext
    private var previousCpuTicks: Map<String, CpuTicks> = emptyMap()

    // EGL запрашивается один раз: создавать графический контекст каждую секунду незачем.
    private val gpuInfo: Triple<String, String, String> by lazy {
        readGpuInfo()
    }

    fun sample(): DeviceSnapshot {
        val shell = readShell()

        val currentTicks = shell?.ticks?.takeIf { it.isNotEmpty() } ?: readCpuTicks()
        val cpuLoads = calculateCpuLoads(currentTicks)

        val tickIndexes = currentTicks.keys
            .filter { it.startsWith("cpu") && it != "cpu" }
            .mapNotNull { it.removePrefix("cpu").toIntOrNull() }
        val shellIndexes = (shell?.curKhz?.keys ?: emptySet<Int>()) +
            (shell?.maxKhz?.keys ?: emptySet<Int>())
        val coreIndexes = (tickIndexes + shellIndexes).distinct().sorted()

        val coreCount = if (coreIndexes.isNotEmpty()) {
            (coreIndexes.maxOrNull() ?: 0) + 1
        } else {
            Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        }

        val cores = (0 until coreCount).map { index ->
            CpuCoreReading(
                index = index,
                usagePercent = cpuLoads["cpu$index"],
                frequencyMhz = shell?.curKhz?.get(index)?.let { khzToMhz(it) }
                    ?: readCpuFrequencyMhz(index, false),
                maxFrequencyMhz = shell?.maxKhz?.get(index)?.let { khzToMhz(it) }
                    ?: readCpuFrequencyMhz(index, true)
            )
        }

        val totalCpuUsage = cpuLoads["cpu"] ?: cores
            .mapNotNull { it.usagePercent }
            .takeIf { it.isNotEmpty() }
            ?.average()
            ?.toFloat()

        val activityManager = appContext.getSystemService(
            Context.ACTIVITY_SERVICE
        ) as ActivityManager
        val memoryInfo = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memoryInfo)

        val batteryIntent = try {
            appContext.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED)
            )
        } catch (_: Throwable) {
            null
        }

        val batteryManager = appContext.getSystemService(
            Context.BATTERY_SERVICE
        ) as? BatteryManager

        val batteryPercent = batteryIntent?.let { intent ->
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) {
                ((level * 100f) / scale).toInt().coerceIn(0, 100)
            } else {
                null
            }
        } ?: batteryManager?.getIntProperty(
            BatteryManager.BATTERY_PROPERTY_CAPACITY
        )?.takeIf { it in 0..100 }

        val batteryTemperature = batteryIntent
            ?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
            ?.takeIf { it > 0 }
            ?.div(10f)

        val batteryVoltage = batteryIntent
            ?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
            ?.takeIf { it > 0 }

        val rawCurrentMicroAmps = try {
            batteryManager?.getIntProperty(
                BatteryManager.BATTERY_PROPERTY_CURRENT_NOW
            )
        } catch (_: Throwable) {
            null
        }

        val batteryCurrentMa = rawCurrentMicroAmps
            ?.takeIf { it != Int.MIN_VALUE }
            ?.div(1000f)

        val batteryStatusCode = batteryIntent?.getIntExtra(
            BatteryManager.EXTRA_STATUS,
            BatteryManager.BATTERY_STATUS_UNKNOWN
        ) ?: BatteryManager.BATTERY_STATUS_UNKNOWN

        val batteryHealthCode = batteryIntent?.getIntExtra(
            BatteryManager.EXTRA_HEALTH,
            BatteryManager.BATTERY_HEALTH_UNKNOWN
        ) ?: BatteryManager.BATTERY_HEALTH_UNKNOWN

        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Build.SOC_MODEL.takeIf { it.isNotBlank() && it != Build.UNKNOWN }
        } else {
            null
        } ?: Build.HARDWARE.takeIf {
            it.isNotBlank() && it != Build.UNKNOWN
        } ?: "Неизвестно"

        val gpu = gpuInfo

        return DeviceSnapshot(
            sampledAtMillis = System.currentTimeMillis(),
            deviceName = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            socName = soc,
            cpuUsagePercent = totalCpuUsage,
            cpuCores = cores,
            ramTotalBytes = memoryInfo.totalMem,
            ramAvailableBytes = memoryInfo.availMem,
            batteryPercent = batteryPercent,
            batteryTemperatureC = batteryTemperature,
            socTemperatureC = shell?.let { socTempFrom(it) } ?: readSocTemperatureC(),
            batteryVoltageMv = batteryVoltage,
            batteryCurrentMa = batteryCurrentMa,
            batteryStatus = batteryStatusText(batteryStatusCode),
            batteryHealth = batteryHealthText(batteryHealthCode),
            batteryTechnology = batteryIntent
                ?.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY)
                ?.takeIf { it.isNotBlank() },
            gpu = GpuReading(
                vendor = gpu.first,
                renderer = gpu.second,
                openGlVersion = gpu.third,
                usagePercent = shell?.let { gpuUsageFrom(it) } ?: readGpuUsagePercent(),
                frequencyMhz = shell?.let { gpuFreqFrom(it) } ?: readGpuFrequencyMhz()
            )
        )
    }

    // ---------- чтение через Shizuku ----------

    private fun readShell(): ShellData? {
        if (!ShizukuShell.isRunning() || !ShizukuShell.hasPermission()) return null
        val result = ShizukuShell.exec(SHELL_SCRIPT)
        if (result.out.isBlank()) return null
        return parseShell(result.out)
    }

    private fun parseShell(output: String): ShellData {
        val ticks = mutableMapOf<String, CpuTicks>()
        val cur = mutableMapOf<Int, Long>()
        val max = mutableMapOf<Int, Long>()
        val zoneTypes = mutableMapOf<Int, String>()
        val zoneTemps = mutableMapOf<Int, String>()
        val gpuFiles = mutableMapOf<String, String>()
        val devfreq = mutableMapOf<String, Long>()

        val cpuFreqRegex =
            Regex("^/sys/devices/system/cpu/cpu(\\d+)/cpufreq/(scaling_cur_freq|cpuinfo_max_freq)$")
        val zoneRegex = Regex("^/sys/class/thermal/thermal_zone(\\d+)/(type|temp)$")
        val devfreqRegex = Regex("^/sys/class/devfreq/([^/]+)/cur_freq$")
        val coreNameRegex = Regex("cpu\\d+")

        for (rawLine in output.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            if (line.startsWith("cpu")) {
                val parts = line.split(Regex("\\s+"))
                val name = parts[0]
                if (name != "cpu" && !name.matches(coreNameRegex)) continue

                val values = parts.drop(1).mapNotNull { it.toLongOrNull() }
                if (values.size < 4) continue

                val total = values.take(8).sum()
                val idle = values.getOrElse(3) { 0L } + values.getOrElse(4) { 0L }
                ticks[name] = CpuTicks(total = total, idle = idle)
                continue
            }

            val colon = line.indexOf(':')
            if (colon <= 0) continue
            val path = line.substring(0, colon)
            val value = line.substring(colon + 1).trim()
            if (value.isEmpty()) continue

            val freqMatch = cpuFreqRegex.matchEntire(path)
            if (freqMatch != null) {
                val core = freqMatch.groupValues[1].toInt()
                val khz = value.toLongOrNull()
                if (khz != null) {
                    if (freqMatch.groupValues[2] == "scaling_cur_freq") {
                        cur[core] = khz
                    } else {
                        max[core] = khz
                    }
                }
                continue
            }

            val zoneMatch = zoneRegex.matchEntire(path)
            if (zoneMatch != null) {
                val zone = zoneMatch.groupValues[1].toInt()
                if (zoneMatch.groupValues[2] == "type") {
                    zoneTypes[zone] = value.lowercase()
                } else {
                    zoneTemps[zone] = value
                }
                continue
            }

            val devfreqMatch = devfreqRegex.matchEntire(path)
            if (devfreqMatch != null) {
                val raw = value.toLongOrNull()
                if (raw != null) devfreq[devfreqMatch.groupValues[1]] = raw
                continue
            }

            // У многострочных файлов берём только первую строку
            if (path !in gpuFiles) gpuFiles[path] = value
        }

        return ShellData(
            ticks = ticks,
            curKhz = cur,
            maxKhz = max,
            zoneTypes = zoneTypes,
            zoneTemps = zoneTemps,
            gpuFiles = gpuFiles,
            devfreqCur = devfreq
        )
    }

    private fun khzToMhz(raw: Long): Float? =
        (raw / 1000f).takeIf { it > 0f && it < 10000f }

    private fun socTempFrom(data: ShellData): Float? {
        val temperatures = data.zoneTypes.mapNotNull { (zone, type) ->
            if (SOC_SENSOR_MARKERS.none { marker -> type.contains(marker) }) {
                return@mapNotNull null
            }
            val raw = data.zoneTemps[zone]?.toFloatOrNull() ?: return@mapNotNull null
            val celsius = if (raw > 1000f) raw / 1000f else raw
            celsius.takeIf { it in 0f..125f }
        }
        return temperatures.maxOrNull()
    }

    private fun parseUsage(value: String): Float? {
        val withPercent = Regex("(-?\\d+(?:\\.\\d+)?)\\s*%")
            .find(value)
            ?.groupValues
            ?.getOrNull(1)
            ?.toFloatOrNull()

        val number = withPercent
            ?: value.split(Regex("\\s+")).firstOrNull()?.toFloatOrNull()

        return number?.takeIf { it in 0f..100f }
    }

    private fun gpuUsageFrom(data: ShellData): Float? {
        for (path in GPU_USAGE_PATHS) {
            val value = data.gpuFiles[path] ?: continue
            val usage = parseUsage(value)
            if (usage != null) return usage
        }
        return null
    }

    private fun gpuFreqFrom(data: ShellData): Float? {
        val direct = GPU_FREQ_PATHS.firstNotNullOfOrNull { path ->
            data.gpuFiles[path]?.toLongOrNull()
        }

        val raw = direct ?: data.devfreqCur.entries
            .firstOrNull {
                val name = it.key.lowercase()
                name.contains("gpu") || name.contains("mali") || name.contains("kgsl")
            }
            ?.value
            ?: return null

        return gpuFreqToMhz(raw)
    }

    private fun gpuFreqToMhz(raw: Long): Float? {
        val mhz = when {
            raw >= 100_000_000L -> raw / 1_000_000f
            raw >= 10_000L -> raw / 1000f
            else -> raw.toFloat()
        }
        return mhz.takeIf { it > 0f && it < 5000f }
    }

    // ---------- запасной вариант: прямое чтение файлов ----------

    private fun calculateCpuLoads(
        current: Map<String, CpuTicks>
    ): Map<String, Float> {
        if (current.isEmpty()) return emptyMap()

        val result = mutableMapOf<String, Float>()
        for ((name, now) in current) {
            val before = previousCpuTicks[name] ?: continue
            val totalDelta = now.total - before.total
            val idleDelta = now.idle - before.idle
            if (totalDelta <= 0L) continue

            val busyDelta = (totalDelta - idleDelta).coerceIn(0L, totalDelta)
            result[name] = (busyDelta.toDouble() / totalDelta * 100.0)
                .toFloat()
                .coerceIn(0f, 100f)
        }

        previousCpuTicks = current
        return result
    }

    private fun readCpuTicks(): Map<String, CpuTicks> {
        val stat = readText(File("/proc/stat")) ?: return emptyMap()
        val result = mutableMapOf<String, CpuTicks>()

        for (line in stat.lineSequence()) {
            val parts = line.trim().split(Regex("\\s+"))
            val name = parts.firstOrNull() ?: continue
            if (name != "cpu" && !name.matches(Regex("cpu\\d+"))) continue

            val values = parts.drop(1).mapNotNull { it.toLongOrNull() }
            if (values.size < 4) continue

            val total = values.take(8).sum()
            val idle = values.getOrElse(3) { 0L } + values.getOrElse(4) { 0L }
            result[name] = CpuTicks(total = total, idle = idle)
        }

        return result
    }

    private fun readCpuFrequencyMhz(
        core: Int,
        maximum: Boolean
    ): Float? {
        val fileNames = if (maximum) {
            listOf("cpuinfo_max_freq", "scaling_max_freq")
        } else {
            listOf("scaling_cur_freq", "cpuinfo_cur_freq")
        }

        val root = File("/sys/devices/system/cpu/cpu$core/cpufreq")
        val raw = fileNames.firstNotNullOfOrNull { name ->
            readText(File(root, name))?.trim()?.toLongOrNull()
        } ?: return null

        // Linux cpufreq обычно отдаёт kHz.
        return khzToMhz(raw)
    }

    private fun readSocTemperatureC(): Float? {
        val thermalRoot = File("/sys/class/thermal")
        val zones = thermalRoot.listFiles()
            ?.filter { it.name.startsWith("thermal_zone") }
            ?: return null

        val relevantTemperatures = zones.mapNotNull { zone ->
            val type = readText(File(zone, "type"))
                ?.trim()
                ?.lowercase()
                ?: return@mapNotNull null

            if (SOC_SENSOR_MARKERS.none { marker -> type.contains(marker) }) {
                return@mapNotNull null
            }

            val raw = readText(File(zone, "temp"))
                ?.trim()
                ?.toFloatOrNull()
                ?: return@mapNotNull null

            val celsius = if (raw > 1000f) raw / 1000f else raw
            celsius.takeIf { it in 0f..125f }
        }

        return relevantTemperatures.maxOrNull()
    }

    private fun readGpuUsagePercent(): Float? {
        for (path in GPU_USAGE_PATHS) {
            val value = readText(File(path))?.trim().orEmpty()
            if (value.isEmpty()) continue

            val usage = parseUsage(value)
            if (usage != null) return usage
        }

        return null
    }

    private fun readGpuFrequencyMhz(): Float? {
        val direct = GPU_FREQ_PATHS.firstNotNullOfOrNull { path ->
            readText(File(path))?.trim()?.toLongOrNull()
        }

        val raw = direct ?: File("/sys/class/devfreq")
            .listFiles()
            ?.filter {
                val name = it.name.lowercase()
                name.contains("gpu") || name.contains("mali") || name.contains("kgsl")
            }
            ?.firstNotNullOfOrNull { directory ->
                readText(File(directory, "cur_freq"))
                    ?.trim()
                    ?.toLongOrNull()
            }
            ?: return null

        return gpuFreqToMhz(raw)
    }

    private fun readGpuInfo(): Triple<String, String, String> {
        var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        var initialized = false

        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            if (display == EGL14.EGL_NO_DISPLAY) {
                return Triple("Недоступно", "Не удалось открыть EGL", "Недоступно")
            }

            val versions = IntArray(2)
            if (!EGL14.eglInitialize(display, versions, 0, versions, 1)) {
                return Triple("Недоступно", "Не удалось инициализировать EGL", "Недоступно")
            }
            initialized = true

            val configAttributes = intArrayOf(
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val configCount = IntArray(1)

            val selected = EGL14.eglChooseConfig(
                display,
                configAttributes,
                0,
                configs,
                0,
                configs.size,
                configCount,
                0
            )

            val config = if (selected && configCount[0] > 0) {
                configs[0]
            } else {
                null
            } ?: return Triple("Недоступно", "EGL config не найден", "Недоступно")

            surface = EGL14.eglCreatePbufferSurface(
                display,
                config,
                intArrayOf(
                    EGL14.EGL_WIDTH, 1,
                    EGL14.EGL_HEIGHT, 1,
                    EGL14.EGL_NONE
                ),
                0
            )

            if (surface == EGL14.EGL_NO_SURFACE) {
                return Triple("Недоступно", "Не удалось создать EGL surface", "Недоступно")
            }

            eglContext = EGL14.eglCreateContext(
                display,
                config,
                EGL14.EGL_NO_CONTEXT,
                intArrayOf(
                    EGL14.EGL_CONTEXT_CLIENT_VERSION, 2,
                    EGL14.EGL_NONE
                ),
                0
            )

            if (eglContext == EGL14.EGL_NO_CONTEXT) {
                return Triple("Недоступно", "Не удалось создать EGL context", "Недоступно")
            }

            if (!EGL14.eglMakeCurrent(display, surface, surface, eglContext)) {
                return Triple("Недоступно", "Не удалось активировать EGL context", "Недоступно")
            }

            val vendor = GLES20.glGetString(GLES20.GL_VENDOR)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: "Неизвестно"
            val renderer = GLES20.glGetString(GLES20.GL_RENDERER)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: "Неизвестно"
            val version = GLES20.glGetString(GLES20.GL_VERSION)
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: "Неизвестно"

            return Triple(vendor, renderer, version)
        } catch (_: Throwable) {
            return Triple("Недоступно", "Не удалось прочитать GPU через EGL", "Недоступно")
        } finally {
            try {
                if (display != EGL14.EGL_NO_DISPLAY) {
                    if (eglContext != EGL14.EGL_NO_CONTEXT) {
                        EGL14.eglMakeCurrent(
                            display,
                            EGL14.EGL_NO_SURFACE,
                            EGL14.EGL_NO_SURFACE,
                            EGL14.EGL_NO_CONTEXT
                        )
                        EGL14.eglDestroyContext(display, eglContext)
                    }
                    if (surface != EGL14.EGL_NO_SURFACE) {
                        EGL14.eglDestroySurface(display, surface)
                    }
                    if (initialized) {
                        EGL14.eglTerminate(display)
                    }
                }
            } catch (_: Throwable) {
                // Освобождение EGL-ресурсов не должно ломать сам мониторинг.
            }
        }
    }

    private fun batteryStatusText(status: Int): String = when (status) {
        BatteryManager.BATTERY_STATUS_CHARGING -> "Заряжается"
        BatteryManager.BATTERY_STATUS_DISCHARGING -> "Разряжается"
        BatteryManager.BATTERY_STATUS_FULL -> "Полностью заряжена"
        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "Не заряжается"
        else -> "Неизвестно"
    }

    private fun batteryHealthText(health: Int): String = when (health) {
        BatteryManager.BATTERY_HEALTH_GOOD -> "Хорошее"
        BatteryManager.BATTERY_HEALTH_OVERHEAT -> "Перегрев"
        BatteryManager.BATTERY_HEALTH_DEAD -> "Изношена / неисправна"
        BatteryManager.BATTERY_HEALTH_OVER_VOLTAGE -> "Перенапряжение"
        BatteryManager.BATTERY_HEALTH_COLD -> "Переохлаждение"
        else -> "Неизвестно"
    }

    private fun readText(file: File): String? = try {
        if (file.isFile && file.canRead()) file.readText() else null
    } catch (_: Throwable) {
        null
    }
}
