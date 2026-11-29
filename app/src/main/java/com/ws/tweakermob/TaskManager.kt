package com.ws.tweakermob

import android.content.Context
import java.util.Locale

data class RunningProcess(
    val pid: Int,
    val uid: String,
    val processName: String,
    val packageName: String?,
    val label: String,
    val rssKb: Long,
    val isSystem: Boolean,
    val canStop: Boolean
)

data class TaskSnapshot(
    val processes: List<RunningProcess>,
    val error: String? = null
)

object TaskManager {

    private val packageRegex = Regex(
        "^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$"
    )

    private val appUidRegex = Regex(
        "^u\\d+_(?:a|i)\\d+$"
    )

    fun load(context: Context): TaskSnapshot {
        val appContext = context.applicationContext

        val result = ShizukuShell.exec(
            "LC_ALL=C ps -A -o PID,UID,RSS,NAME"
        )

        if (!result.ok) {
            return TaskSnapshot(
                processes = emptyList(),
                error = result.err.ifBlank {
                    result.out.ifBlank {
                        "Не удалось получить список процессов"
                    }
                }
            )
        }

        val lines = result.out.lines()

        val headerIndex = lines.indexOfFirst { line ->
            val columns = line.trim()
                .split(Regex("\\s+"))
                .map { it.uppercase(Locale.ROOT) }

            columns.contains("PID") &&
                columns.contains("UID") &&
                columns.contains("RSS") &&
                (
                    columns.contains("NAME") ||
                        columns.contains("COMMAND") ||
                        columns.contains("CMD")
                    )
        }

        if (headerIndex < 0) {
            return TaskSnapshot(
                emptyList(),
                "Не удалось распознать формат вывода команды ps"
            )
        }

        val header = lines[headerIndex]
            .trim()
            .split(Regex("\\s+"))
            .map { it.uppercase(Locale.ROOT) }

        val pidIndex = header.indexOf("PID")
        val uidIndex = header.indexOf("UID")
        val rssIndex = header.indexOf("RSS")

        val nameIndex = listOf("NAME", "COMMAND", "CMD")
            .firstNotNullOfOrNull { column ->
                header.indexOf(column).takeIf { it >= 0 }
            } ?: -1

        if (
            pidIndex < 0 ||
            uidIndex < 0 ||
            rssIndex < 0 ||
            nameIndex < 0
        ) {
            return TaskSnapshot(
                emptyList(),
                "В выводе ps отсутствуют нужные столбцы"
            )
        }

        val installedApps = try {
            Tweaks.loadApps(appContext).associateBy { it.pkg }
        } catch (t: Throwable) {
            return TaskSnapshot(
                emptyList(),
                "Не удалось получить список приложений: ${t.message}"
            )
        }

        val processes = mutableListOf<RunningProcess>()

        for (line in lines.drop(headerIndex + 1)) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue

            val columns = trimmed.split(Regex("\\s+"))

            val requiredIndex = maxOf(
                pidIndex,
                uidIndex,
                rssIndex,
                nameIndex
            )

            if (columns.size <= requiredIndex) continue

            val pid = columns[pidIndex].toIntOrNull() ?: continue
            if (pid <= 0) continue

            val uid = columns[uidIndex]
            val rssKb = columns[rssIndex].toLongOrNull() ?: continue

            if (rssKb < 0) continue

            val processName = columns
                .drop(nameIndex)
                .joinToString(" ")
                .trim()

            if (processName.isEmpty()) continue

            val basePackage = processName.substringBefore(':')

            val app = if (packageRegex.matches(basePackage)) {
                installedApps[basePackage]
            } else {
                null
            }

            // Не показываем сам WS Tweaker Mob.
            if (app?.pkg == appContext.packageName) continue

            val appUid = isApplicationUid(uid)

            val isSystem = when {
                app != null -> app.isSystem
                else -> !appUid
            }

            val canStop = app != null &&
                appUid &&
                !app.isSystem &&
                !Tweaks.isProtected(appContext, app.pkg)

            processes += RunningProcess(
                pid = pid,
                uid = uid,
                processName = processName,
                packageName = app?.pkg,
                label = app?.label ?: processName,
                rssKb = rssKb,
                isSystem = isSystem,
                canStop = canStop
            )
        }

        return TaskSnapshot(
            processes = processes.sortedByDescending { it.rssKb }
        )
    }

    private fun isApplicationUid(uid: String): Boolean {
        if (appUidRegex.matches(uid)) return true

        val numericUid = uid.toIntOrNull()
        return numericUid != null && numericUid >= 10000
    }

    fun stop(
        context: Context,
        process: RunningProcess
    ): ShellResult {
        val pkg = process.packageName
            ?: return ShellResult(
                -1,
                "",
                "Для этого процесса не удалось определить пакет"
            )

        if (!packageRegex.matches(pkg)) {
            return ShellResult(
                -1,
                "",
                "Некорректное имя пакета"
            )
        }

        if (
            !process.canStop ||
            process.isSystem ||
            !isApplicationUid(process.uid)
        ) {
            return ShellResult(
                -1,
                "",
                "Остановка этого процесса запрещена"
            )
        }

        if (
            pkg == context.packageName ||
            Tweaks.isProtected(context, pkg)
        ) {
            return ShellResult(
                -1,
                "",
                "Это приложение защищено от остановки"
            )
        }

        return ShizukuShell.exec(
            "am force-stop --user current $pkg"
        )
    }

    fun formatMemory(kb: Long): String {
        return when {
            kb >= 1024L * 1024L -> {
                String.format(
                    Locale.getDefault(),
                    "%.2f ГБ",
                    kb / 1024.0 / 1024.0
                )
            }

            kb >= 1024L -> {
                String.format(
                    Locale.getDefault(),
                    "%.1f МБ",
                    kb / 1024.0
                )
            }

            else -> "$kb КБ"
        }
    }
}
