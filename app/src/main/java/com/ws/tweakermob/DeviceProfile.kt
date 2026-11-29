package com.ws.tweakermob

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.io.File

enum class Tier(val title: String) {
    LOW("слабый"),
    MID("средний"),
    HIGH("мощный")
}

data class DeviceProfile(
    val manufacturer: String,
    val model: String,
    val androidVersion: String,
    val sdk: Int,
    val abi: String,
    val soc: String,
    val cores: Int,
    val maxFreqMhz: Int,
    val ramTotalMb: Long,
    val ramFreeMb: Long,
    val swapMb: Long,
    val lowRamFlag: Boolean,
    val dpi: Int,
    val tier: Tier
) {
    fun summary(): String = buildString {
        appendLine("$manufacturer $model")
        appendLine("Android $androidVersion (API $sdk), $abi")
        appendLine(
            "Процессор: $soc, ядер: $cores" +
                if (maxFreqMhz > 0) ", до $maxFreqMhz МГц" else ""
        )
        appendLine("ОЗУ: $ramTotalMb МБ (свободно $ramFreeMb МБ), swap: $swapMb МБ")
        if (lowRamFlag) appendLine("Система помечает устройство как low-RAM")
        append("Класс устройства: ${tier.title}")
    }

    companion object {

        fun detect(context: Context): DeviceProfile {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val mi = ActivityManager.MemoryInfo()
            am.getMemoryInfo(mi)

            val totalMb = mi.totalMem / 1048576
            val freeMb = mi.availMem / 1048576
            val cores = Runtime.getRuntime().availableProcessors()
            val sdk = Build.VERSION.SDK_INT
            val lowRam = am.isLowRamDevice

            val soc = if (sdk >= 31 && Build.SOC_MODEL.isNotBlank() && Build.SOC_MODEL != Build.UNKNOWN) {
                "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}"
            } else {
                Build.HARDWARE
            }

            return DeviceProfile(
                manufacturer = Build.MANUFACTURER.replaceFirstChar { it.uppercase() },
                model = Build.MODEL,
                androidVersion = Build.VERSION.RELEASE,
                sdk = sdk,
                abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "?",
                soc = soc,
                cores = cores,
                maxFreqMhz = readMaxFreqMhz(cores),
                ramTotalMb = totalMb,
                ramFreeMb = freeMb,
                swapMb = readMeminfoKb("SwapTotal") / 1024,
                lowRamFlag = lowRam,
                dpi = context.resources.displayMetrics.densityDpi,
                tier = classify(totalMb, cores, sdk, lowRam)
            )
        }

        // totalMem на телефоне с 2 ГБ показывает около 1800-1950 МБ, с 3 ГБ около 2800-2950, с 4 ГБ около 3600-3900
        private fun classify(ramMb: Long, cores: Int, sdk: Int, lowRam: Boolean): Tier {
            var tier = when {
                lowRam || ramMb <= 2300 -> Tier.LOW
                ramMb <= 4300 -> Tier.MID
                else -> Tier.HIGH
            }
            if (tier == Tier.MID && cores <= 4 && sdk <= 28) tier = Tier.LOW
            return tier
        }

        private fun readMeminfoKb(key: String): Long =
            try {
                File("/proc/meminfo").readLines()
                    .firstOrNull { it.startsWith("$key:") }
                    ?.filter { it.isDigit() }
                    ?.toLongOrNull() ?: 0L
            } catch (_: Throwable) {
                0L
            }

        private fun readMaxFreqMhz(cores: Int): Int {
            var best = 0L
            for (i in 0 until cores) {
                try {
                    val khz = File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq")
                        .readText().trim().toLong()
                    if (khz > best) best = khz
                } catch (_: Throwable) {
                }
            }
            return (best / 1000).toInt()
        }
    }
}
