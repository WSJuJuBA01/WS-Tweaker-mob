
package com.ws.tweakermob

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun TaskManagerScreen(
    ready: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var snapshot by remember {
        mutableStateOf(TaskSnapshot(emptyList()))
    }
    var ram by remember {
        mutableStateOf(Tweaks.ramMb(context))
    }
    var query by remember {
        mutableStateOf("")
    }

    // Включено по умолчанию: показываем и приложения, и системные/фоновые процессы.
    var showSystem by remember {
        mutableStateOf(true)
    }
    var loading by remember {
        mutableStateOf(false)
    }
    var actionBusy by remember {
        mutableStateOf(false)
    }
    var auditBusy by remember {
        mutableStateOf(false)
    }
    var selectedGroup by remember {
        mutableStateOf<ProcessGroup?>(null)
    }
    var uninstallTarget by remember {
        mutableStateOf<ProcessGroup?>(null)
    }
    var auditResult by remember {
        mutableStateOf<ProcessAuditResult?>(null)
    }
    var actionMessage by remember {
        mutableStateOf<String?>(null)
    }
    var showPerformance by remember {
        mutableStateOf(false)
    }

    BackHandler(enabled = !showPerformance, onBack = onBack)

    fun refresh() {
        if (!ready || loading || actionBusy) return

        loading = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val newSnapshot = TaskManager.load(context)
                    val newRam = Tweaks.ramMb(context)
                    Pair(newSnapshot, newRam)
                }
                snapshot = result.first
                ram = result.second
            } catch (throwable: Throwable) {
                snapshot = TaskSnapshot(
                    emptyList(),
                    throwable.message ?: "Ошибка чтения процессов"
                )
            } finally {
                loading = false
            }
        }
    }

    fun executeAction(
        title: String,
        operation: () -> ShellResult
    ) {
        if (!ready || actionBusy) return

        selectedGroup = null
        actionBusy = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                try {
                    operation()
                } catch (throwable: Throwable) {
                    ShellResult(-1, "", throwable.message ?: "Неизвестная ошибка")
                }
            }
            actionBusy = false
            val detail = result.out.ifBlank { result.err }
            actionMessage = if (result.ok) {
                "$title: ${detail.ifBlank { "выполнено" }.take(180)}"
            } else {
                "$title: ${detail.ifBlank { "ошибка, код ${result.code}" }.take(180)}"
            }
            TaskManager.resetSamples()
            refresh()
        }
    }

    LaunchedEffect(ready) {
        if (ready) {
            TaskManager.resetSamples()
            refresh()
            while (isActive) {
                delay(2500L)
                if (!loading && !actionBusy) refresh()
            }
        } else {
            snapshot = TaskSnapshot(emptyList())
        }
    }

    val allGroups = remember(snapshot.processes) {
        TaskManager.groupProcesses(snapshot.processes)
    }
    val shownGroups = allGroups.filter { group ->
        val matchesSystem = showSystem || !group.isSystem
        val matchesQuery = query.isBlank() ||
            group.label.contains(query, ignoreCase = true) ||
            group.packageName.orEmpty().contains(query, ignoreCase = true) ||
            group.uid.contains(query, ignoreCase = true) ||
            group.processes.any { process ->
                process.processName.contains(query, ignoreCase = true) ||
                    process.pid.toString().contains(query)
            }
        matchesSystem && matchesQuery
    }

    if (showPerformance) {
        TurboScreen(
            ready = ready,
            onBack = { showPerformance = false }
        )
    } else {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .padding(horizontal = 16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Диспетчер задач",
                        style = MaterialTheme.typography.headlineSmall,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onBack) {
                        Text("Назад")
                    }
                }

                Text(
                    text = "ОЗУ свободно: ${ram.first} из ${ram.second} МБ",
                    style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    text = "Процессов: ${snapshot.processes.size} • Групп: ${allGroups.size}",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 2.dp)
                )
                Text(
                    text = "Список ps -A: фоновые и системные процессы включены. Доступность зависит от прав Shizuku и ограничений прошивки.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.padding(top = 3.dp)
                )
                Text(
                    text = "RAM показана как RSS: сумма резидентной памяти процессов, поэтому общие страницы могут учитываться повторно.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { refresh() },
                        enabled = ready && !loading && !actionBusy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Обновить")
                    }
                    OutlinedButton(
                        onClick = {
                            if (!auditBusy && ready && snapshot.processes.isNotEmpty()) {
                                auditBusy = true
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        TaskManager.audit(snapshot)
                                    }
                                    auditResult = result
                                    auditBusy = false
                                }
                            }
                        },
                        enabled = ready && !auditBusy && !loading && snapshot.processes.isNotEmpty(),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (auditBusy) "Проверка…" else "Проверить процессы")
                    }
                }

                OutlinedButton(
                    onClick = { showPerformance = true },
                    enabled = ready,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                ) {
                    Text("Режимы производительности")
                }
                Text(
                    text = "Это безопасные системные твики из раздела «Ускорение», а не аппаратный разгон частот CPU/GPU.",
                    color = MaterialTheme.colorScheme.secondary,
                    style = MaterialTheme.typography.bodySmall
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Switch(
                        checked = showSystem,
                        onCheckedChange = { showSystem = it }
                    )
                    Text(
                        text = "Показывать системные процессы",
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Поиск по приложению, процессу, UID или PID") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                )

                if (!ready) {
                    Text(
                        text = "Для чтения полного списка процессов запусти Shizuku и выдай WS Tweaker Mob разрешение.",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }

                if (loading || actionBusy) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 5.dp)
                    )
                }

                actionMessage?.let { message ->
                    Text(
                        text = message,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                }

                snapshot.error?.let { error ->
                    Text(
                        text = "Ошибка: $error",
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                }
                Text(
                    text = "Сетевая скорость зависит от UID-счётчиков ядра. Если они закрыты прошивкой, вместо скорости будет указано «недоступно».",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )

                if (ready && !loading && snapshot.error == null && shownGroups.isEmpty()) {
                    Text(
                        text = if (snapshot.processes.isEmpty()) {
                            "Процессы не найдены."
                        } else {
                            "По этому запросу ничего не найдено."
                        },
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    items(
                        items = shownGroups,
                        key = { it.key }
                    ) { group ->
                        ProcessGroupCard(
                            group = group,
                            enabled = ready && !loading && !actionBusy,
                            onManage = { selectedGroup = group }
                        )
                    }
                }
            }
        }
    }

    selectedGroup?.let { group ->
        val packageName = group.packageName
        AlertDialog(
            onDismissRequest = { selectedGroup = null },
            title = { Text(group.label) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Text(
                        text = packageName ?: "Отдельный системный/фоновый процесс",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text("UID: ${group.uid}")
                    Text("Процессов: ${group.processes.size}")
                    Text("RAM: ${TaskManager.formatMemory(group.rssKb)}")
                    Text("CPU: ${formatCpu(group.cpuPercent)} от общей мощности устройства")
                    Text("↓ ${TaskManager.formatSpeed(group.downloadBytesPerSecond)} • ↑ ${TaskManager.formatSpeed(group.uploadBytesPerSecond)}")

                    group.processes.forEach { process ->
                        Text(
                            text = "PID ${process.pid}: ${process.processName}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    if (packageName == null) {
                        Text(
                            text = "Пакет не сопоставлен. Для такого процесса нельзя безопасно открыть меню приложения.",
                            color = MaterialTheme.colorScheme.secondary
                        )
                    } else if (!group.canManage) {
                        Text(
                            text = "Это приложение защищено или является самим WS Tweaker Mob. Управление заблокировано.",
                            color = MaterialTheme.colorScheme.error
                        )
                    } else {
                        TextButton(
                            enabled = ready && !actionBusy && !group.isSystemApp,
                            onClick = {
                                executeAction("Остановка") {
                                    TaskManager.stop(context, packageName)
                                }
                            }
                        ) {
                            Text("Остановить приложение")
                        }

                        TextButton(
                            enabled = ready && !actionBusy,
                            onClick = {
                                executeAction("Запрет фоновой работы") {
                                    TaskManager.restrictBackground(context, packageName)
                                }
                            }
                        ) {
                            Text("Запретить фон")
                        }

                        TextButton(
                            enabled = ready && !actionBusy,
                            onClick = {
                                executeAction("Разрешение фоновой работы") {
                                    TaskManager.allowBackground(context, packageName)
                                }
                            }
                        ) {
                            Text("Разрешить фон")
                        }

                        TextButton(
                            enabled = ready && !actionBusy,
                            onClick = {
                                executeAction("Оптимизация приложения") {
                                    TaskManager.compileApp(context, packageName)
                                }
                            }
                        ) {
                            Text("Ускорить запуск (speed-profile)")
                        }

                        if (Build.VERSION.SDK_INT >= 31) {
                            TextButton(
                                enabled = ready && !actionBusy,
                                onClick = {
                                    executeAction("Игровой режим") {
                                        TaskManager.setGameMode(context, packageName, true)
                                    }
                                }
                            ) {
                                Text("Игровой режим: производительность")
                            }
                            TextButton(
                                enabled = ready && !actionBusy,
                                onClick = {
                                    executeAction("Игровой режим") {
                                        TaskManager.setGameMode(context, packageName, false)
                                    }
                                }
                            ) {
                                Text("Игровой режим: обычный")
                            }
                        }

                        TextButton(
                            enabled = ready && !actionBusy,
                            onClick = {
                                executeAction(
                                    if (group.appEnabled == false) "Включение приложения" else "Отключение приложения"
                                ) {
                                    TaskManager.setEnabled(
                                        context,
                                        packageName,
                                        enabled = group.appEnabled == false
                                    )
                                }
                            }
                        ) {
                            Text(if (group.appEnabled == false) "Включить приложение" else "Отключить приложение")
                        }

                        if (!group.isSystemApp) {
                            TextButton(
                                enabled = ready && !actionBusy,
                                onClick = {
                                    uninstallTarget = group
                                    selectedGroup = null
                                }
                            ) {
                                Text(
                                    "Удалить приложение",
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        } else {
                            Text(
                                text = "Системное приложение: APK встроен в прошивку. Полное удаление из раздела системы недоступно.",
                                color = MaterialTheme.colorScheme.secondary,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedGroup = null }) {
                    Text("Закрыть")
                }
            }
        )
    }

    uninstallTarget?.let { group ->
        val packageName = group.packageName
        AlertDialog(
            onDismissRequest = { uninstallTarget = null },
            title = { Text("Удалить приложение?") },
            text = {
                Text(
                    "Приложение «${group.label}» будет удалено из текущего Android-профиля вместе с его пользовательскими данными. Это действие нельзя отменить из WS Tweaker Mob.\n\nПакет: ${packageName ?: "неизвестен"}"
                )
            },
            confirmButton = {
                TextButton(
                    enabled = ready && !actionBusy && packageName != null,
                    onClick = {
                        uninstallTarget = null
                        if (packageName != null) {
                            executeAction("Удаление приложения") {
                                TaskManager.uninstallUserApp(context, packageName)
                            }
                        }
                    }
                ) {
                    Text("Удалить", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { uninstallTarget = null }) {
                    Text("Отмена")
                }
            }
        )
    }

    auditResult?.let { result ->
        AlertDialog(
            onDismissRequest = { auditResult = null },
            title = { Text("Проверка процессов") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Text("Проверено процессов: ${result.checkedProcessCount}")
                    Text("Необычные пути исполняемых файлов: ${result.suspiciousPaths.size}")
                    Text("Процессы с UID приложения без найденного пакета: ${result.unmappedAppProcesses.size}")

                    result.error?.let {
                        Text("Ошибка проверки: $it", color = MaterialTheme.colorScheme.error)
                    }

                    if (result.suspiciousPaths.isNotEmpty()) {
                        Text(
                            "Требуют ручной проверки:",
                            fontWeight = FontWeight.Bold
                        )
                        result.suspiciousPaths.forEach { finding ->
                            Text(
                                "PID ${finding.pid} • ${finding.processName}\n${finding.executablePath}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }

                    if (result.unmappedAppProcesses.isNotEmpty()) {
                        Text(
                            "Не сопоставленные процессы:",
                            fontWeight = FontWeight.Bold
                        )
                        result.unmappedAppProcesses.take(12).forEach { process ->
                            Text(
                                "PID ${process.pid} • UID ${process.uid} • ${process.processName}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        if (result.unmappedAppProcesses.size > 12) {
                            Text("И ещё ${result.unmappedAppProcesses.size - 12}…")
                        }
                    }

                    if (result.suspiciousPaths.isEmpty() && result.unmappedAppProcesses.isEmpty()) {
                        Text("По выбранным эвристикам подозрительных признаков не найдено.")
                    }

                    Text(
                        text = "Это не антивирус и не доказательство заражения. Неизвестный UID или необычный путь могут быть легитимными системными/изолированными процессами. Ничего автоматически не удаляется.",
                        color = MaterialTheme.colorScheme.secondary,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { auditResult = null }) {
                    Text("Понятно")
                }
            }
        )
    }
}

@Composable
private fun ProcessGroupCard(
    group: ProcessGroup,
    enabled: Boolean,
    onManage: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = group.label,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = group.packageName ?: group.processes.first().processName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }

                if (group.canManage) {
                    TextButton(
                        onClick = onManage,
                        enabled = enabled
                    ) {
                        Text("Управление")
                    }
                } else {
                    Text(
                        text = if (group.isSystem) "Системный" else "Без меню",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                SmallMetric(
                    title = "RAM",
                    value = TaskManager.formatMemory(group.rssKb),
                    modifier = Modifier.weight(1f)
                )
                SmallMetric(
                    title = "CPU",
                    value = formatCpu(group.cpuPercent),
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                SmallMetric(
                    title = "↓ Скачивание",
                    value = TaskManager.formatSpeed(group.downloadBytesPerSecond),
                    modifier = Modifier.weight(1f)
                )
                SmallMetric(
                    title = "↑ Отдача",
                    value = TaskManager.formatSpeed(group.uploadBytesPerSecond),
                    modifier = Modifier.weight(1f)
                )
            }

            Text(
                text = "UID: ${group.uid} • PID: ${group.processes.joinToString { it.pid.toString() }}",
                color = MaterialTheme.colorScheme.secondary,
                style = MaterialTheme.typography.labelSmall
            )

            if (group.processes.size > 1 || group.packageName == null) {
                group.processes.forEach { process ->
                    Text(
                        text = "${process.processName}  [PID ${process.pid}]",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            if (group.isUnknownAppOwner) {
                Text(
                    text = "UID приложения не сопоставлен с установленным пакетом — проверь вручную",
                    color = MaterialTheme.colorScheme.tertiary,
                    style = MaterialTheme.typography.labelSmall
                )
            }
            if (group.appEnabled == false) {
                Text(
                    text = "Приложение отключено",
                    color = MaterialTheme.colorScheme.secondary,
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }
}

@Composable
private fun SmallMetric(
    title: String,
    value: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.padding(vertical = 2.dp)
    ) {
        Text(
            text = title,
            color = MaterialTheme.colorScheme.secondary,
            style = MaterialTheme.typography.labelSmall
        )
        Text(
            text = value,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
    }
}

private fun formatCpu(value: Float?): String = value?.let {
    String.format(Locale.getDefault(), "%.1f%%", it.coerceIn(0f, 100f))
} ?: "сбор…"
