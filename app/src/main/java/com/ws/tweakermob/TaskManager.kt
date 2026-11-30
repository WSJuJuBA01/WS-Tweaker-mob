
package com.ws.tweakermob

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.SystemClock
import java.util.Locale

/** Один процесс из вывода ps -A. RSS хранится в килобайтах. */
data class RunningProcess(
    val pid: Int,
    val uid: String,
    val uidNumber: Int?,
    val processName: String,
    val packageName: String?,
    val label: String,
    val rssKb: Long,
    val cpuPercent: Float?,
    val downloadBytesPerSecond: Long?,
    val uploadBytesPerSecond: Long?,
    val isSystem: Boolean,
    val isSystemApp: Boolean,
    val isIsolated: Boolean,
    val isUnknownAppOwner: Boolean,
    val appEnabled: Boolean?,
    val canManage: Boolean
)

data class TaskSnapshot(
    val processes: List<RunningProcess>,
    val error: String? = null,
    val sampledAtMillis: Long = System.currentTimeMillis()
)

data class ProcessGroup(
    val key: String,
    val label: String,
    val packageName: String?,
    val uid: String,
    val processes: List<RunningProcess>,
    val rssKb: Long,
    val cpuPercent: Float?,
    val downloadBytesPerSecond: Long?,
    val uploadBytesPerSecond: Long?,
    val isSystem: Boolean,
    val isSystemApp: Boolean,
    val isUnknownAppOwner: Boolean,
    val appEnabled: Boolean?,
    val canManage: Boolean
)

data class ProcessAuditFinding(
    val pid: Int,
    val processName: String,
    val executablePath: String
)

data class ProcessAuditResult(
    val checkedProcessCount: Int,
    val suspiciousPaths: List<ProcessAuditFinding>,
    val unmappedAppProcesses: List<RunningProcess>,
    val error: String? = null
)

/*
 * Уникальное имя важно: DeviceMonitor.kt уже объявляет собственный CpuTicks.
 * Этот тип относится только к TaskManager.
 */
private data class TaskManagerCpuTicks(
    val total: Long
)

private data class NetworkCounter(
    val rxBytes: Long,
    val txBytes: Long
)

private data class NetworkRate(
    val rxBytesPerSecond: Long,
    val txBytesPerSecond: Long
)

private data class RuntimeMetrics(
    val systemCpuTicks: TaskManagerCpuTicks?,
    val processCpuTicks: Map<Int, Long>,
    val networkCounters: Map<Int, NetworkCounter>
)

object TaskManager {

    private val packageRegex = Regex(
        "^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$"
    )

    private val appUidRegex = Regex("^u\\d+_a\\d+$")
    private val isolatedUidRegex = Regex("^u\\d+_i\\d+$")

    private var previousSystemCpuTicks: Long? = null
    private var previousProcessCpuTicks: Map<Int, Long> = emptyMap()
    private var previousNetworkCounters: Map<Int, NetworkCounter> = emptyMap()
    private var previousNetworkSampleTime: Long? = null

    /**
     * Загружает все процессы, видимые Shizuku shell (`ps -A`),
     * и измеряет дельты CPU/сети.
     * Вызывать с фонового потока.
     */
    @Synchronized
    fun load(context: Context): TaskSnapshot {
        val appContext = context.applicationContext
        val psResult = ShizukuShell.exec(
            "LC_ALL=C ps -A -o PID,UID,RSS,NAME"
        )

        if (!psResult.ok) {
            return TaskSnapshot(
                processes = emptyList(),
                error = psResult.err.ifBlank {
                    psResult.out.ifBlank {
                        "Не удалось получить список процессов через Shizuku"
                    }
                }
            )
        }

        val lines = psResult.out.lines()
        val headerIndex = lines.indexOfFirst { line ->
            val columns = line.trim()
                .split(Regex("\\s+"))
                .map { it.uppercase(Locale.ROOT) }

            columns.contains("PID") &&
                columns.contains("UID") &&
                columns.contains("RSS") &&
                listOf("NAME", "COMMAND", "CMD", "ARGS")
                    .any { columns.contains(it) }
        }

        if (headerIndex < 0) {
            return TaskSnapshot(
                emptyList(),
                "Не удалось распознать вывод ps. Проверь поддержку полей PID, UID, RSS и NAME."
            )
        }

        val header = lines[headerIndex]
            .trim()
            .split(Regex("\\s+"))
            .map { it.uppercase(Locale.ROOT) }

        val pidIndex = header.indexOf("PID")
        val uidIndex = header.indexOf("UID")
        val rssIndex = header.indexOf("RSS")
        val nameIndex = listOf("NAME", "COMMAND", "CMD", "ARGS")
            .firstNotNullOfOrNull {
                header.indexOf(it).takeIf { index -> index >= 0 }
            } ?: -1

        if (pidIndex < 0 || uidIndex < 0 || rssIndex < 0 || nameIndex < 0) {
            return TaskSnapshot(
                emptyList(),
                "В выводе ps отсутствуют обязательные столбцы"
            )
        }

        val installedApps = try {
            appContext.packageManager.getInstalledApplications(0)
        } catch (throwable: Throwable) {
            return TaskSnapshot(
                emptyList(),
                "Не удалось получить список установленных приложений: ${throwable.message}"
            )
        }

        val appsByPackage = installedApps.associateBy { it.packageName }
        val appsByUid = installedApps.groupBy { it.uid }

        data class RawProcess(
            val pid: Int,
            val uid: String,
            val uidNumber: Int?,
            val processName: String,
            val rssKb: Long
        )

        val rawProcesses = mutableListOf<RawProcess>()

        for (line in lines.drop(headerIndex + 1)) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue

            val columns = trimmed.split(Regex("\\s+"))
            val requiredIndex = maxOf(pidIndex, uidIndex, rssIndex, nameIndex)
            if (columns.size <= requiredIndex) continue

            val pid = columns[pidIndex].toIntOrNull() ?: continue
            if (pid <= 0) continue

            val uid = columns[uidIndex]
            val rssKb = columns[rssIndex].toLongOrNull() ?: continue
            if (rssKb < 0L) continue

            val processName = columns.drop(nameIndex).joinToString(" ").trim()
            if (processName.isEmpty()) continue

            rawProcesses += RawProcess(
                pid = pid,
                uid = uid,
                uidNumber = parseUid(uid),
                processName = processName,
                rssKb = rssKb
            )
        }

        if (rawProcesses.isEmpty()) {
            return TaskSnapshot(emptyList(), "ps не вернул ни одного процесса")
        }

        val uniquePids = rawProcesses.map { it.pid }.distinct()
        val uniqueUids = rawProcesses.mapNotNull { it.uidNumber }.toSet()
        val metrics = readRuntimeMetrics(uniquePids, uniqueUids)

        val now = SystemClock.elapsedRealtime()
        val cpuRates = calculateProcessCpuRates(metrics)
        val networkRates = calculateNetworkRates(
            metrics.networkCounters,
            now
        )

        val processes = rawProcesses.map { raw ->
            val basePackage = raw.processName.substringBefore(':')
            val appInfo = if (packageRegex.matches(basePackage)) {
                appsByPackage[basePackage]
            } else {
                null
            } ?: raw.uidNumber?.let { uid ->
                appsByUid[uid]?.singleOrNull()
            }

            val packageName = appInfo?.packageName
            val label = appInfo?.let { info ->
                try {
                    info.loadLabel(appContext.packageManager).toString()
                } catch (_: Throwable) {
                    info.packageName
                }
            } ?: raw.processName

            val isolated = isIsolatedUid(raw.uid, raw.uidNumber)
            val appUid = isApplicationUid(raw.uid, raw.uidNumber)
            val isSystemApp = appInfo != null &&
                (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isSystemProcess = appInfo?.let { isSystemApp } ?: !appUid

            val canManage = appInfo != null &&
                packageName != appContext.packageName &&
                packageName != null &&
                !Tweaks.isProtected(appContext, packageName)

            val netRate = raw.uidNumber?.let { networkRates[it] }

            RunningProcess(
                pid = raw.pid,
                uid = raw.uid,
                uidNumber = raw.uidNumber,
                processName = raw.processName,
                packageName = packageName,
                label = label,
                rssKb = raw.rssKb,
                cpuPercent = cpuRates[raw.pid],
                downloadBytesPerSecond = netRate?.rxBytesPerSecond,
                uploadBytesPerSecond = netRate?.txBytesPerSecond,
                isSystem = isSystemProcess,
                isSystemApp = isSystemApp,
                isIsolated = isolated,
                isUnknownAppOwner = appInfo == null && appUid && !isolated,
                appEnabled = appInfo?.enabled,
                canManage = canManage
            )
        }

        return TaskSnapshot(
            processes = processes.sortedByDescending { it.rssKb }
        )
    }

    fun groupProcesses(processes: List<RunningProcess>): List<ProcessGroup> {
        return processes
            .groupBy { process ->
                process.packageName?.let { "package:$it" } ?: "pid:${process.pid}"
            }
            .map { (key, members) ->
                val knownCpu = members.mapNotNull { it.cpuPercent }
                val uidLabels = members.map { it.uid }.distinct()

                ProcessGroup(
                    key = key,
                    label = members.first().label,
                    packageName = members.first().packageName,
                    uid = uidLabels.joinToString(", "),
                    processes = members.sortedBy { it.pid },
                    rssKb = members.sumOf { it.rssKb },
                    cpuPercent = if (knownCpu.isEmpty()) null else {
                        knownCpu.sum().coerceIn(0f, 100f)
                    },
                    // Счётчик сети общий для UID — берём его один раз.
                    downloadBytesPerSecond = members.firstNotNullOfOrNull {
                        it.downloadBytesPerSecond
                    },
                    uploadBytesPerSecond = members.firstNotNullOfOrNull {
                        it.uploadBytesPerSecond
                    },
                    isSystem = members.all { it.isSystem },
                    isSystemApp = members.any { it.isSystemApp },
                    isUnknownAppOwner = members.any { it.isUnknownAppOwner },
                    appEnabled = members.firstNotNullOfOrNull { it.appEnabled },
                    canManage = members.any { it.canManage }
                )
            }
            .sortedByDescending { it.rssKb }
    }

    /** Эвристическая проверка путей исполняемых файлов; это не полноценный антивирус. */
    fun audit(snapshot: TaskSnapshot): ProcessAuditResult {
        val candidates = snapshot.processes
            .filter { it.pid > 0 }
            .map { it.pid }
            .distinct()

        val unknownOwners = snapshot.processes.filter {
            it.isUnknownAppOwner
        }

        if (candidates.isEmpty()) {
            return ProcessAuditResult(0, emptyList(), unknownOwners)
        }

        val pidList = candidates.joinToString(" ")
        val command = buildString {
            append("for p in ")
            append(pidList)
            append("; do ")
            append("exe=$(readlink /proc/\$p/exe 2>/dev/null); ")
            append("case \"\$exe\" in ")
            append("/data/local/tmp/*|/storage/emulated/*|/sdcard/*|/mnt/*) ")
            append("printf '__EXE__%s|%s\\n' \"\$p\" \"\$exe\";; ")
            append("esac; done")
        }

        val result = ShizukuShell.exec(command)
        if (!result.ok && result.out.isBlank()) {
            return ProcessAuditResult(
                checkedProcessCount = candidates.size,
                suspiciousPaths = emptyList(),
                unmappedAppProcesses = unknownOwners,
                error = result.err.ifBlank {
                    "Не удалось прочитать пути процессов"
                }
            )
        }

        val processByPid = snapshot.processes.associateBy { it.pid }
        val findings = result.out.lineSequence().mapNotNull { line ->
            if (!line.startsWith("__EXE__")) return@mapNotNull null

            val payload = line.removePrefix("__EXE__")
            val separator = payload.indexOf('|')
            if (separator <= 0) return@mapNotNull null

            val pid = payload.substring(0, separator).toIntOrNull()
                ?: return@mapNotNull null
            val path = payload.substring(separator + 1).trim()
            if (path.isBlank()) return@mapNotNull null

            val process = processByPid[pid] ?: return@mapNotNull null

            ProcessAuditFinding(
                pid = pid,
                processName = process.processName,
                executablePath = path
            )
        }.toList()

        return ProcessAuditResult(
            checkedProcessCount = candidates.size,
            suspiciousPaths = findings,
            unmappedAppProcesses = unknownOwners
        )
    }

    fun stop(context: Context, packageName: String): ShellResult {
        val validation = validateManageablePackage(context, packageName)
        if (validation != null) return validation

        val appInfo = getApplicationInfo(context, packageName)
            ?: return failure("Приложение не найдено")

        if ((appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0) {
            return failure("Остановка системных приложений через этот экран отключена")
        }

        return ShizukuShell.exec("am force-stop --user current $packageName")
    }

    fun restrictBackground(context: Context, packageName: String): ShellResult {
        val validation = validateManageablePackage(context, packageName)
        return validation ?: Tweaks.restrictBackground(packageName)
    }

    fun allowBackground(context: Context, packageName: String): ShellResult {
        val validation = validateManageablePackage(context, packageName)
        return validation ?: Tweaks.allowBackground(packageName)
    }

    fun compileApp(context: Context, packageName: String): ShellResult {
        val validation = validateManageablePackage(context, packageName)
        return validation ?: ShizukuShell.exec(
            "cmd package compile -m speed-profile -f $packageName"
        )
    }

    fun setGameMode(
        context: Context,
        packageName: String,
        performance: Boolean
    ): ShellResult {
        val validation = validateManageablePackage(context, packageName)
        if (validation != null) return validation

        if (android.os.Build.VERSION.SDK_INT < 31) {
            return failure("Игровые режимы требуют Android 12 или новее")
        }

        val mode = if (performance) "performance" else "standard"
        return ShizukuShell.exec("cmd game mode $mode $packageName")
    }

    fun setEnabled(
        context: Context,
        packageName: String,
        enabled: Boolean
    ): ShellResult {
        val validation = validateManageablePackage(context, packageName)
        if (validation != null) return validation

        return if (enabled) {
            Tweaks.enableApp(packageName)
        } else {
            Tweaks.disableApp(packageName)
        }
    }

    /** Удаляет сторонний пакет из текущего Android-профиля. */
    fun uninstallUserApp(context: Context, packageName: String): ShellResult {
        val validation = validateManageablePackage(context, packageName)
        if (validation != null) return validation

        val appInfo = getApplicationInfo(context, packageName)
            ?: return failure("Приложение уже отсутствует")

        if ((appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0) {
            return failure(
                "Системное приложение нельзя полностью удалить из прошивки. Для него доступно только отключение, если это безопасно."
            )
        }

        return ShizukuShell.exec("pm uninstall --user current $packageName")
    }

    @Synchronized
    fun resetSamples() {
        previousSystemCpuTicks = null
        previousProcessCpuTicks = emptyMap()
        previousNetworkCounters = emptyMap()
        previousNetworkSampleTime = null
    }

    private fun readRuntimeMetrics(
        pids: List<Int>,
        uids: Set<Int>
    ): RuntimeMetrics {
        val command = buildString {
            append("cat /proc/stat 2>/dev/null | head -n 1\n")

            if (pids.isNotEmpty()) {
                append("for p in ")
                append(pids.joinToString(" "))
                append("; do ")
                append("if [ -r /proc/\$p/stat ]; then ")
                append("printf '__PROC__%s|' \"\$p\"; ")
                append("cat /proc/\$p/stat 2>/dev/null; ")
                append("fi; done\n")
            }

            append("echo '__NETWORK_BEGIN__'\n")
            append("if [ -r /proc/net/xt_qtaguid/stats ]; then ")
            append("cat /proc/net/xt_qtaguid/stats 2>/dev/null; fi\n")
            append("echo '__UID_STAT_BEGIN__'\n")

            for (uid in uids.sorted()) {
                append("if [ -r /proc/uid_stat/$uid/tcp_rcv ] && ")
                append("[ -r /proc/uid_stat/$uid/tcp_snd ]; then ")
                append("printf '__UID__${uid}|' ; ")
                append("cat /proc/uid_stat/$uid/tcp_rcv 2>/dev/null; ")
                append("printf '|' ; ")
                append("cat /proc/uid_stat/$uid/tcp_snd 2>/dev/null; ")
                append("echo; fi\n")
            }
        }

        val result = ShizukuShell.exec(command)
        if (!result.ok && result.out.isBlank()) {
            return RuntimeMetrics(null, emptyMap(), emptyMap())
        }

        var systemTicks: TaskManagerCpuTicks? = null
        var networkSection = false
        var uidStatSection = false

        val processTicks = mutableMapOf<Int, Long>()
        val xtNetwork = mutableMapOf<Int, NetworkCounter>()
        val legacyNetwork = mutableMapOf<Int, NetworkCounter>()

        for (line in result.out.lines()) {
            when (line.trim()) {
                "__NETWORK_BEGIN__" -> {
                    networkSection = true
                    continue
                }
                "__UID_STAT_BEGIN__" -> {
                    uidStatSection = true
                    continue
                }
            }

            if (line.startsWith("__PROC__")) {
                val separator = line.indexOf('|')

                // "__PROC__" занимает 8 символов: PID начинается с индекса 8.
                if (separator > 8) {
                    val pid = line.substring(8, separator).toIntOrNull()
                    val ticks = parseProcessCpuTicks(
                        line.substring(separator + 1)
                    )
                    if (pid != null && ticks != null) {
                        processTicks[pid] = ticks
                    }
                }
                continue
            }

            if (!networkSection && line.startsWith("cpu ")) {
                val fields = line.trim()
                    .split(Regex("\\s+"))
                    .drop(1)
                    .mapNotNull { it.toLongOrNull() }

                // guest/guest_nice уже входят в user/nice, поэтому берём первые 8 полей.
                if (fields.isNotEmpty()) {
                    systemTicks = TaskManagerCpuTicks(fields.take(8).sum())
                }
                continue
            }

            if (!networkSection || line.isBlank()) continue

            if (uidStatSection && line.startsWith("__UID__")) {
                val parts = line.removePrefix("__UID__").split('|')

                if (parts.size >= 3) {
                    val uid = parts[0].toIntOrNull()
                    val rx = parts[1].trim().toLongOrNull()
                    val tx = parts[2].trim().toLongOrNull()

                    if (uid != null && rx != null && tx != null) {
                        legacyNetwork[uid] = NetworkCounter(rx, tx)
                    }
                }
                continue
            }

            if (uidStatSection) continue

            // Формат xt_qtaguid:
            // idx iface acct_tag_hex uid_tag_int cnt_set rx_bytes rx_packets tx_bytes tx_packets.
            val columns = line.trim().split(Regex("\\s+"))
            if (columns.size < 9 || columns[0] == "idx") continue

            val uid = columns[3].toIntOrNull() ?: continue
            val rx = columns[5].toLongOrNull() ?: continue
            val tx = columns[7].toLongOrNull() ?: continue
            val old = xtNetwork[uid]

            xtNetwork[uid] = NetworkCounter(
                rxBytes = (old?.rxBytes ?: 0L) + rx,
                txBytes = (old?.txBytes ?: 0L) + tx
            )
        }

        // Используем xt_qtaguid, а недостающие UID дополняем старым /proc/uid_stat.
        val network = xtNetwork.toMutableMap()

        for ((uid, counter) in legacyNetwork) {
            if (uid !in network) network[uid] = counter
        }

        return RuntimeMetrics(
            systemTicks,
            processTicks,
            network
        )
    }

    private fun calculateProcessCpuRates(
        metrics: RuntimeMetrics
    ): Map<Int, Float> {
        val currentSystem = metrics.systemCpuTicks?.total
        val previousSystem = previousSystemCpuTicks

        val totalDelta = if (currentSystem != null && previousSystem != null) {
            currentSystem - previousSystem
        } else {
            0L
        }

        val result = mutableMapOf<Int, Float>()

        if (totalDelta > 0L) {
            for ((pid, currentTicks) in metrics.processCpuTicks) {
                val before = previousProcessCpuTicks[pid] ?: continue
                val delta = currentTicks - before
                if (delta < 0L) continue

                // Процент от суммарной вычислительной мощности всех CPU-ядер.
                result[pid] = (delta.toDouble() * 100.0 / totalDelta)
                    .toFloat()
                    .coerceIn(0f, 100f)
            }
        }

        if (currentSystem != null) {
            previousSystemCpuTicks = currentSystem
        }

        previousProcessCpuTicks = metrics.processCpuTicks
        return result
    }

    private fun calculateNetworkRates(
        current: Map<Int, NetworkCounter>,
        nowElapsed: Long
    ): Map<Int, NetworkRate> {
        val previousTime = previousNetworkSampleTime

        val elapsedSeconds = if (previousTime != null && nowElapsed > previousTime) {
            (nowElapsed - previousTime) / 1000.0
        } else {
            0.0
        }

        val rates = mutableMapOf<Int, NetworkRate>()

        if (elapsedSeconds > 0.0) {
            for ((uid, counter) in current) {
                val previous = previousNetworkCounters[uid] ?: continue

                val rxDelta = counter.rxBytes - previous.rxBytes
                val txDelta = counter.txBytes - previous.txBytes

                if (rxDelta < 0L || txDelta < 0L) continue

                rates[uid] = NetworkRate(
                    rxBytesPerSecond = (rxDelta / elapsedSeconds)
                        .toLong()
                        .coerceAtLeast(0L),
                    txBytesPerSecond = (txDelta / elapsedSeconds)
                        .toLong()
                        .coerceAtLeast(0L)
                )
            }
        }

        previousNetworkCounters = current
        previousNetworkSampleTime = nowElapsed
        return rates
    }

    private fun parseProcessCpuTicks(statLine: String): Long? {
        // comm в скобках может содержать пробелы, поэтому делим после последней ')'.
        val closingParenthesis = statLine.lastIndexOf(')')
        if (closingParenthesis < 0 || closingParenthesis + 1 >= statLine.length) {
            return null
        }

        // Хвост начинается с поля 3 (state): utime=поле 14, stime=поле 15.
        val fields = statLine.substring(closingParenthesis + 1)
            .trim()
            .split(Regex("\\s+"))

        val userTicks = fields.getOrNull(11)?.toLongOrNull() ?: return null
        val systemTicks = fields.getOrNull(12)?.toLongOrNull() ?: return null

        return userTicks + systemTicks
    }

    private fun parseUid(uid: String): Int? {
        uid.toIntOrNull()?.let { return it }

        val appMatch = Regex("^u(\\d+)_a(\\d+)$").matchEntire(uid)
        if (appMatch != null) {
            val userId = appMatch.groupValues[1].toIntOrNull() ?: return null
            val appId = appMatch.groupValues[2].toIntOrNull() ?: return null
            return userId * 100000 + 10000 + appId
        }

        val isolatedMatch = Regex("^u(\\d+)_i(\\d+)$").matchEntire(uid)
        if (isolatedMatch != null) {
            val userId = isolatedMatch.groupValues[1].toIntOrNull() ?: return null
            val isolatedId = isolatedMatch.groupValues[2].toIntOrNull() ?: return null
            return userId * 100000 + 99000 + isolatedId
        }

        return null
    }

    private fun isApplicationUid(uidText: String, uidNumber: Int?): Boolean {
        if (appUidRegex.matches(uidText) || isolatedUidRegex.matches(uidText)) {
            return true
        }

        val appId = uidNumber?.rem(100000) ?: return false
        return appId >= 10000
    }

    private fun isIsolatedUid(uidText: String, uidNumber: Int?): Boolean {
        if (isolatedUidRegex.matches(uidText)) return true

        val appId = uidNumber?.rem(100000) ?: return false
        return appId in 99000..99999
    }

    private fun validateManageablePackage(
        context: Context,
        packageName: String
    ): ShellResult? {
        if (!packageRegex.matches(packageName)) {
            return failure("Некорректное имя пакета")
        }

        if (packageName == context.packageName) {
            return failure(
                "Нельзя управлять самим WS Tweaker Mob из диспетчера"
            )
        }

        if (Tweaks.isProtected(context, packageName)) {
            return failure("Этот системный компонент защищён от изменения")
        }

        if (getApplicationInfo(context, packageName) == null) {
            return failure("Приложение не установлено для текущего пользователя")
        }

        if (!ShizukuShell.isRunning() || !ShizukuShell.hasPermission()) {
            return failure(
                "Нужен запущенный Shizuku с выданным разрешением"
            )
        }

        return null
    }

    @Suppress("DEPRECATION")
    private fun getApplicationInfo(
        context: Context,
        packageName: String
    ): ApplicationInfo? = try {
        context.packageManager.getApplicationInfo(packageName, 0)
    } catch (_: Throwable) {
        null
    }

    private fun failure(message: String): ShellResult =
        ShellResult(-1, "", message)

    fun formatMemory(kb: Long): String {
        return when {
            kb >= 1024L * 1024L -> String.format(
                Locale.getDefault(),
                "%.2f ГБ",
                kb / 1024.0 / 1024.0
            )

            kb >= 1024L -> String.format(
                Locale.getDefault(),
                "%.1f МБ",
                kb / 1024.0
            )

            else -> "$kb КБ"
        }
    }

    fun formatSpeed(bytesPerSecond: Long?): String {
        if (bytesPerSecond == null) return "недоступно"

        val bytes = bytesPerSecond.coerceAtLeast(0L).toDouble()

        return when {
            bytes >= 1024.0 * 1024.0 -> String.format(
                Locale.getDefault(),
                "%.2f МБ/с",
                bytes / 1024.0 / 1024.0
            )

            bytes >= 1024.0 -> String.format(
                Locale.getDefault(),
                "%.1f КБ/с",
                bytes / 1024.0
            )

            else -> String.format(
                Locale.getDefault(),
                "%.0f Б/с",
                bytes
            )
        }
    }
}
