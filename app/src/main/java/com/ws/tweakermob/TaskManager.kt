package com.ws.tweakermob

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.SystemClock
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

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
    val sampledAtMillis: Long = System.currentTimeMillis(),
    /** Диагностика: сколько заняла загрузка, какие метрики недоступны. */
    val note: String? = null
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
 * Префикс Tm у приватных типов — чтобы не пересекаться с другими файлами пакета
 * (например, DeviceMonitor.kt объявляет собственный CpuTicks).
 */
private data class TmNetCounter(
    val rxBytes: Long,
    val txBytes: Long
)

private data class TmNetRate(
    val rxBytesPerSecond: Long,
    val txBytesPerSecond: Long
)

private data class TmMetrics(
    val systemCpuTicks: Long?,
    val processCpuTicks: Map<Int, Long>,
    val networkCounters: Map<Int, TmNetCounter>
)

private data class TmRawProcess(
    val pid: Int,
    val uid: String,
    val uidNumber: Int?,
    val processName: String,
    val rssKb: Long
)

object TaskManager {

    private const val PS_TIMEOUT_MS = 15_000L
    private const val METRICS_TIMEOUT_MS = 15_000L
    private const val AUDIT_TIMEOUT_MS = 20_000L

    // Сколько максимум тратим на первую загрузку названий приложений за один проход.
    private const val LABEL_BUDGET_MS = 3_000L
    private const val PROTECT_TTL_MS = 60_000L

    private val packageRegex = Regex(
        "^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$"
    )
    private val appUidRegex = Regex("^u\\d+_a\\d+$")
    private val isolatedUidRegex = Regex("^u\\d+_i\\d+$")
    private val appUidParseRegex = Regex("^u(\\d+)_a(\\d+)$")
    private val isolatedUidParseRegex = Regex("^u(\\d+)_i(\\d+)$")
    private val whitespace = Regex("\\s+")
    private val exeLinkRegex = Regex("/proc/(\\d+)/exe -> (.+)$")

    private val NAME_COLUMNS = listOf("NAME", "COMMAND", "CMD", "ARGS")

    // Разные прошивки поддерживают разные ключи ps — пробуем по очереди.
    private val PS_COMMANDS = listOf(
        "LC_ALL=C ps -A -o PID,UID,RSS,NAME",
        "LC_ALL=C ps -A -o PID,USER,RSS,NAME",
        "LC_ALL=C ps -A",
        "LC_ALL=C ps"
    )

    private val SUSPICIOUS_PREFIXES = listOf(
        "/data/local/tmp/",
        "/storage/emulated/",
        "/sdcard/",
        "/mnt/"
    )

    /*
     * Все метрики одним вызовом shell (один fork на cat, а не по одному на PID).
     * PID берётся из первого поля строки /proc/<pid>/stat.
     */
    private val METRICS_COMMAND = listOf(
        "head -n 1 /proc/stat 2>/dev/null",
        "echo __PROC__",
        "cat /proc/[0-9]*/stat 2>/dev/null",
        "echo __NET__",
        "cat /proc/net/xt_qtaguid/stats 2>/dev/null",
        "echo __UIDSTAT__",
        "if [ -d /proc/uid_stat ]; then for d in /proc/uid_stat/*; do " +
            "u=\${d##*/}; " +
            "r=\$(cat \$d/tcp_rcv 2>/dev/null); " +
            "s=\$(cat \$d/tcp_snd 2>/dev/null); " +
            "echo \"__UID__\$u|\$r|\$s\"; done; fi",
        "echo __END__"
    ).joinToString("\n")

    private val labelCache = ConcurrentHashMap<String, String>()
    private val protectedCache = ConcurrentHashMap<String, Boolean>()

    @Volatile
    private var protectedCacheTime = 0L

    // Последние посчитанные скорости — чтобы значения не мигали «сбор…» при каждом обновлении.
    @Volatile
    private var lastCpuRates: Map<Int, Float> = emptyMap()

    @Volatile
    private var lastNetRates: Map<Int, TmNetRate> = emptyMap()

    @Volatile
    private var resetRequested = false

    // Предыдущие замеры; трогать только внутри synchronized(metricsLock).
    private val metricsLock = Any()
    private var previousSystemCpuTicks: Long? = null
    private var previousProcessCpuTicks: Map<Int, Long> = emptyMap()
    private var previousNetworkCounters: Map<Int, TmNetCounter> = emptyMap()
    private var previousNetworkSampleTime: Long? = null

    /**
     * Этап 1: быстрый список процессов (ps) + сопоставление с приложениями.
     * Вызывать с фонового потока.
     */
    @Suppress("DEPRECATION")
    fun loadQuick(context: Context): TaskSnapshot {
        val startedAt = SystemClock.elapsedRealtime()
        val appContext = context.applicationContext

        var parsedProcesses: List<TmRawProcess>? = null
        val problems = mutableListOf<String>()

        for (command in PS_COMMANDS) {
            val shortName = command.removePrefix("LC_ALL=C ")
            val result = ShizukuShell.exec(command, PS_TIMEOUT_MS)

            if (result.out.isNotBlank()) {
                val parsed = parsePs(result.out)
                if (!parsed.isNullOrEmpty()) {
                    parsedProcesses = parsed
                    break
                }
                problems += "$shortName: вывод не распознан"
            } else {
                problems += "$shortName: " +
                    result.err.ifBlank { "пустой вывод (код ${result.code})" }
            }

            // Shizuku недоступен или команда зависла — остальные варианты не помогут.
            if (result.code < 0) break
        }

        val rawProcesses = parsedProcesses ?: return TaskSnapshot(
            processes = emptyList(),
            error = problems.joinToString("\n").ifBlank {
                "Не удалось получить список процессов через Shizuku"
            }
        )

        val pm = appContext.packageManager
        val installedApps: List<ApplicationInfo> = try {
            pm.getInstalledApplications(0)
        } catch (_: Throwable) {
            emptyList()
        }

        val appsByPackage = installedApps.associateBy { it.packageName }
        val appsByUid = installedApps.groupBy { it.uid }
        val labelDeadline = SystemClock.elapsedRealtime() + LABEL_BUDGET_MS
        val ownPackage = appContext.packageName
        val cpuRates = lastCpuRates
        val netRates = lastNetRates

        val processes = rawProcesses.map { p ->
            val basePackage = p.processName.substringBefore(':')
            val byName = if (packageRegex.matches(basePackage)) {
                appsByPackage[basePackage]
            } else {
                null
            }
            val appInfo: ApplicationInfo? = byName ?: p.uidNumber?.let { uid ->
                appsByUid[uid]?.singleOrNull()
            }

            val packageName = appInfo?.packageName
            val label = if (appInfo != null) {
                labelFor(pm, appInfo, labelDeadline)
            } else {
                p.processName
            }

            val isolated = isIsolatedUid(p.uid, p.uidNumber)
            val appUid = isApplicationUid(p.uid, p.uidNumber)
            val isSystemApp = appInfo != null &&
                (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isSystemProcess = if (appInfo != null) isSystemApp else !appUid

            val canManage = packageName != null &&
                packageName != ownPackage &&
                !isProtectedCached(appContext, packageName)

            val net = p.uidNumber?.let { netRates[it] }

            RunningProcess(
                pid = p.pid,
                uid = p.uid,
                uidNumber = p.uidNumber,
                processName = p.processName,
                packageName = packageName,
                label = label,
                rssKb = p.rssKb,
                cpuPercent = cpuRates[p.pid],
                downloadBytesPerSecond = net?.rxBytesPerSecond,
                uploadBytesPerSecond = net?.txBytesPerSecond,
                isSystem = isSystemProcess,
                isSystemApp = isSystemApp,
                isIsolated = isolated,
                isUnknownAppOwner = appInfo == null && appUid && !isolated,
                appEnabled = appInfo?.enabled,
                canManage = canManage
            )
        }

        val elapsed = SystemClock.elapsedRealtime() - startedAt

        return TaskSnapshot(
            processes = processes.sortedByDescending { it.rssKb },
            note = "ps ${seconds(elapsed)}"
        )
    }

    /**
     * Этап 2: добавляет CPU и сетевую скорость к уже загруженному списку.
     * Если метрики недоступны — возвращает список как есть с пояснением в note.
     * Вызывать с фонового потока.
     */
    fun enrich(base: TaskSnapshot): TaskSnapshot {
        if (base.processes.isEmpty()) return base

        val startedAt = SystemClock.elapsedRealtime()
        val result = ShizukuShell.exec(METRICS_COMMAND, METRICS_TIMEOUT_MS)

        if (result.out.isBlank()) {
            val reason = result.err.ifBlank { "код ${result.code}" }
            return base.copy(
                note = listOfNotNull(base.note, "CPU/сеть недоступны: $reason")
                    .joinToString(" • ")
            )
        }

        val metrics = parseMetrics(result.out)
        val now = SystemClock.elapsedRealtime()

        val (cpuRates, netRates) = synchronized(metricsLock) {
            if (resetRequested) {
                previousSystemCpuTicks = null
                previousProcessCpuTicks = emptyMap()
                previousNetworkCounters = emptyMap()
                previousNetworkSampleTime = null
                resetRequested = false
            }

            Pair(
                calculateProcessCpuRates(metrics),
                calculateNetworkRates(metrics.networkCounters, now)
            )
        }

        lastCpuRates = cpuRates
        lastNetRates = netRates

        val processes = base.processes.map { p ->
            val net = p.uidNumber?.let { netRates[it] }
            p.copy(
                cpuPercent = cpuRates[p.pid],
                downloadBytesPerSecond = net?.rxBytesPerSecond,
                uploadBytesPerSecond = net?.txBytesPerSecond
            )
        }

        val cpuNote = if (metrics.processCpuTicks.isEmpty()) {
            "CPU процессов закрыт прошивкой"
        } else {
            null
        }
        val netNote = if (metrics.networkCounters.isEmpty()) {
            "сеть: счётчики ядра закрыты"
        } else {
            null
        }

        return base.copy(
            processes = processes,
            note = listOfNotNull(
                base.note,
                "метрики ${seconds(now - startedAt)}",
                cpuNote,
                netNote
            ).joinToString(" • ")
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

        // Один вызов ls вместо readlink на каждый PID.
        val result = ShizukuShell.exec(
            "ls -l /proc/[0-9]*/exe 2>/dev/null",
            AUDIT_TIMEOUT_MS
        )

        if (result.out.isBlank()) {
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
            val match = exeLinkRegex.find(line.trim()) ?: return@mapNotNull null

            val pid = match.groupValues[1].toIntOrNull()
                ?: return@mapNotNull null
            val path = match.groupValues[2].trim()
            if (SUSPICIOUS_PREFIXES.none { path.startsWith(it) }) {
                return@mapNotNull null
            }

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

    /** Не блокирует поток: реальный сброс произойдёт при следующем замере. */
    fun resetSamples() {
        resetRequested = true
        lastCpuRates = emptyMap()
        lastNetRates = emptyMap()
    }

    // ---------- разбор вывода ----------

    private fun parsePs(output: String): List<TmRawProcess>? {
        val lines = output.lines()

        var headerIndex = -1
        var pidIndex = -1
        var uidIndex = -1
        var rssIndex = -1
        var nameIndex = -1

        for ((index, line) in lines.withIndex()) {
            val columns = line.trim()
                .split(whitespace)
                .map { it.uppercase(Locale.ROOT) }

            val pid = columns.indexOf("PID")
            val uid = columns.indexOf("UID").takeIf { it >= 0 }
                ?: columns.indexOf("USER")
            val rss = columns.indexOf("RSS")
            val name = NAME_COLUMNS
                .map { columns.indexOf(it) }
                .firstOrNull { it >= 0 } ?: -1

            if (pid >= 0 && uid >= 0 && rss >= 0 && name >= 0) {
                headerIndex = index
                pidIndex = pid
                uidIndex = uid
                rssIndex = rss
                nameIndex = name
                break
            }
        }

        if (headerIndex < 0) return null

        val requiredIndex = maxOf(pidIndex, uidIndex, rssIndex, nameIndex)
        val result = ArrayList<TmRawProcess>()

        for (line in lines.drop(headerIndex + 1)) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue

            val columns = trimmed.split(whitespace)
            if (columns.size <= requiredIndex) continue

            val pid = columns[pidIndex].toIntOrNull() ?: continue
            if (pid <= 0) continue

            val uid = columns[uidIndex]
            val rssKb = columns[rssIndex].toLongOrNull() ?: continue
            if (rssKb < 0L) continue

            val processName = columns.drop(nameIndex).joinToString(" ").trim()
            if (processName.isEmpty()) continue

            result += TmRawProcess(
                pid = pid,
                uid = uid,
                uidNumber = parseUid(uid),
                processName = processName,
                rssKb = rssKb
            )
        }

        return result
    }

    private fun parseMetrics(output: String): TmMetrics {
        var systemTicks: Long? = null
        val processTicks = HashMap<Int, Long>()
        val xtNetwork = HashMap<Int, TmNetCounter>()
        val legacyNetwork = HashMap<Int, TmNetCounter>()

        // 0 — /proc/stat, 1 — /proc/*/stat, 2 — xt_qtaguid, 3 — uid_stat
        var section = 0

        for (rawLine in output.lineSequence()) {
            val line = rawLine.trimEnd()

            when (line) {
                "__PROC__" -> {
                    section = 1
                    continue
                }
                "__NET__" -> {
                    section = 2
                    continue
                }
                "__UIDSTAT__" -> {
                    section = 3
                    continue
                }
                "__END__" -> break
            }

            if (line.isEmpty()) continue

            when (section) {
                0 -> {
                    if (line.startsWith("cpu ")) {
                        val fields = line.trim()
                            .split(whitespace)
                            .drop(1)
                            .mapNotNull { it.toLongOrNull() }

                        // guest/guest_nice уже входят в user/nice — берём первые 8 полей.
                        if (fields.isNotEmpty()) {
                            systemTicks = fields.take(8).sum()
                        }
                    }
                }

                1 -> {
                    val parsed = parseStatLine(line)
                    if (parsed != null) {
                        processTicks[parsed.first] = parsed.second
                    }
                }

                2 -> {
                    // idx iface acct_tag_hex uid_tag_int cnt_set rx_bytes rx_packets tx_bytes tx_packets ...
                    val columns = line.trim().split(whitespace)
                    if (columns.size >= 9 && columns[0] != "idx") {
                        val uid = columns[3].toIntOrNull()
                        val rx = columns[5].toLongOrNull()
                        val tx = columns[7].toLongOrNull()

                        if (uid != null && rx != null && tx != null) {
                            val old = xtNetwork[uid]
                            xtNetwork[uid] = TmNetCounter(
                                rxBytes = (old?.rxBytes ?: 0L) + rx,
                                txBytes = (old?.txBytes ?: 0L) + tx
                            )
                        }
                    }
                }

                3 -> {
                    if (line.startsWith("__UID__")) {
                        val parts = line.removePrefix("__UID__").split('|')
                        if (parts.size >= 3) {
                            val uid = parts[0].toIntOrNull()
                            val rx = parts[1].trim().toLongOrNull()
                            val tx = parts[2].trim().toLongOrNull()

                            if (uid != null && rx != null && tx != null) {
                                legacyNetwork[uid] = TmNetCounter(rx, tx)
                            }
                        }
                    }
                }
            }
        }

        // xt_qtaguid в приоритете, недостающие UID дополняем старым /proc/uid_stat.
        val network = HashMap<Int, TmNetCounter>(xtNetwork)
        for ((uid, counter) in legacyNetwork) {
            if (uid !in network) network[uid] = counter
        }

        return TmMetrics(systemTicks, processTicks, network)
    }

    /** Строка вида "pid (comm) S ppid ...": возвращает пару (pid, utime + stime). */
    private fun parseStatLine(line: String): Pair<Int, Long>? {
        val open = line.indexOf(" (")
        val close = line.lastIndexOf(')')
        if (open <= 0 || close <= open) return null

        val pid = line.substring(0, open).toIntOrNull() ?: return null

        // comm может содержать пробелы, поэтому делим после последней ')'.
        // Хвост начинается с поля 3 (state): utime = поле 14, stime = поле 15.
        val fields = line.substring(close + 1).trim().split(whitespace)

        val userTicks = fields.getOrNull(11)?.toLongOrNull() ?: return null
        val systemTicks = fields.getOrNull(12)?.toLongOrNull() ?: return null

        return Pair(pid, userTicks + systemTicks)
    }

    private fun calculateProcessCpuRates(metrics: TmMetrics): Map<Int, Float> {
        val currentSystem = metrics.systemCpuTicks
        val previousSystem = previousSystemCpuTicks

        val totalDelta = if (currentSystem != null && previousSystem != null) {
            currentSystem - previousSystem
        } else {
            0L
        }

        val result = HashMap<Int, Float>()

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
        current: Map<Int, TmNetCounter>,
        nowElapsed: Long
    ): Map<Int, TmNetRate> {
        val previousTime = previousNetworkSampleTime

        val elapsedSeconds = if (previousTime != null && nowElapsed > previousTime) {
            (nowElapsed - previousTime) / 1000.0
        } else {
            0.0
        }

        val rates = HashMap<Int, TmNetRate>()

        if (elapsedSeconds > 0.0) {
            for ((uid, counter) in current) {
                val previous = previousNetworkCounters[uid] ?: continue

                val rxDelta = counter.rxBytes - previous.rxBytes
                val txDelta = counter.txBytes - previous.txBytes

                if (rxDelta < 0L || txDelta < 0L) continue

                rates[uid] = TmNetRate(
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

    // ---------- вспомогательное ----------

    private fun labelFor(
        pm: PackageManager,
        info: ApplicationInfo,
        deadline: Long
    ): String {
        labelCache[info.packageName]?.let { return it }

        // Первая загрузка названий может быть медленной — растягиваем на несколько проходов.
        if (SystemClock.elapsedRealtime() > deadline) return info.packageName

        val label = try {
            info.loadLabel(pm).toString().ifBlank { info.packageName }
        } catch (_: Throwable) {
            info.packageName
        }

        labelCache[info.packageName] = label
        return label
    }

    private fun isProtectedCached(context: Context, packageName: String): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - protectedCacheTime > PROTECT_TTL_MS) {
            protectedCache.clear()
            protectedCacheTime = now
        }

        return protectedCache.getOrPut(packageName) {
            try {
                Tweaks.isProtected(context, packageName)
            } catch (_: Throwable) {
                true
            }
        }
    }

    private fun seconds(millis: Long): String =
        String.format(Locale.US, "%.1f с", millis / 1000.0)

    private fun parseUid(uid: String): Int? {
        uid.toIntOrNull()?.let { return it }

        val appMatch = appUidParseRegex.matchEntire(uid)
        if (appMatch != null) {
            val userId = appMatch.groupValues[1].toIntOrNull() ?: return null
            val appId = appMatch.groupValues[2].toIntOrNull() ?: return null
            return userId * 100000 + 10000 + appId
        }

        val isolatedMatch = isolatedUidParseRegex.matchEntire(uid)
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
