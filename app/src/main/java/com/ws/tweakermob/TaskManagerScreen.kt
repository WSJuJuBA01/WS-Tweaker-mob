package com.ws.tweakermob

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

    var showSystem by remember {
        mutableStateOf(false)
    }

    var loading by remember {
        mutableStateOf(false)
    }

    var selectedProcess by remember {
        mutableStateOf<RunningProcess?>(null)
    }

    var actionMessage by remember {
        mutableStateOf<String?>(null)
    }

    BackHandler(enabled = true, onBack = onBack)

    fun refresh() {
        if (!ready || loading) return

        loading = true
        actionMessage = null

        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val newSnapshot = TaskManager.load(context)
                val newRam = Tweaks.ramMb(context)

                Pair(newSnapshot, newRam)
            }

            snapshot = result.first
            ram = result.second
            loading = false
        }
    }

    LaunchedEffect(ready) {
        if (ready) {
            refresh()
        }
    }

    val filteredProcesses = snapshot.processes.filter { process ->
        val matchesSystem = showSystem || !process.isSystem

        val matchesQuery = query.isBlank() ||
            process.label.contains(query, ignoreCase = true) ||
            process.processName.contains(query, ignoreCase = true) ||
            process.packageName.orEmpty().contains(
                query,
                ignoreCase = true
            ) ||
            process.pid.toString().contains(query)

        matchesSystem && matchesQuery
    }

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
                    style = MaterialTheme.typography.headlineSmall
                )

                Spacer(Modifier.weight(1f))

                TextButton(onClick = onBack) {
                    Text("Назад")
                }
            }

            Text(
                text = "ОЗУ свободно: ${ram.first} из ${ram.second} МБ",
                style = MaterialTheme.typography.bodyMedium
            )

            Text(
                text = "Процессов найдено: ${snapshot.processes.size}",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 2.dp)
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Switch(
                    checked = showSystem,
                    onCheckedChange = { showSystem = it }
                )

                Text(
                    text = "Показать системные процессы",
                    modifier = Modifier.padding(start = 8.dp)
                )
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Поиск по приложению, процессу или PID") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { refresh() },
                    enabled = ready && !loading,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Обновить")
                }

                OutlinedButton(
                    onClick = onBack,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Закрыть")
                }
            }

            if (!ready) {
                Text(
                    text = "Для просмотра процессов запусти Shizuku и выдай WS Tweaker Mob доступ.",
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            if (loading) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                )
            }

            snapshot.error?.let { error ->
                Text(
                    text = "Ошибка: $error",
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            actionMessage?.let { message ->
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = 4.dp)
                )
            }

            if (
                ready &&
                !loading &&
                snapshot.error == null &&
                filteredProcesses.isEmpty()
            ) {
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
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(
                    items = filteredProcesses,
                    key = { "${it.pid}_${it.processName}" }
                ) { process ->

                    Card(
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    text = process.label,
                                    style = MaterialTheme.typography.titleMedium
                                )

                                Text(
                                    text = process.processName,
                                    style = MaterialTheme.typography.bodySmall
                                )

                                Text(
                                    text = "PID: ${process.pid} • UID: ${process.uid}",
                                    style = MaterialTheme.typography.bodySmall
                                )

                                Text(
                                    text = "RAM: ${TaskManager.formatMemory(process.rssKb)}",
                                    style = MaterialTheme.typography.bodyMedium
                                )

                                Text(
                                    text = if (process.isSystem) {
                                        "Системный процесс"
                                    } else {
                                        "Процесс приложения"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )

                                process.packageName?.let { pkg ->
                                    Text(
                                        text = pkg,
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }

                            if (process.canStop) {
                                TextButton(
                                    onClick = {
                                        selectedProcess = process
                                    },
                                    enabled = ready && !loading
                                ) {
                                    Text("Остановить")
                                }
                            } else {
                                Text(
                                    text = if (process.isSystem) {
                                        "Защищено"
                                    } else {
                                        "Просмотр"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    selectedProcess?.let { process ->
        AlertDialog(
            onDismissRequest = {
                selectedProcess = null
            },
            title = {
                Text("Остановить приложение?")
            },
            text = {
                Text(
                    "Будет выполнена команда force-stop для " +
                        "${process.packageName}.\n\n" +
                        "Она завершит все процессы этого приложения, " +
                        "а не только PID ${process.pid}.\n\n" +
                        "Несохранённые данные приложения могут быть потеряны."
                )
            },
            confirmButton = {
                TextButton(
                    enabled = ready && !loading && process.canStop,
                    onClick = {
                        selectedProcess = null

                        scope.launch {
                            loading = true
                            actionMessage = null

                            val result = withContext(Dispatchers.IO) {
                                val stopResult = TaskManager.stop(
                                    context,
                                    process
                                )

                                val updatedSnapshot =
                                    if (stopResult.ok) {
                                        TaskManager.load(context)
                                    } else {
                                        null
                                    }

                                val updatedRam = Tweaks.ramMb(context)

                                Triple(
                                    stopResult,
                                    updatedSnapshot,
                                    updatedRam
                                )
                            }

                            loading = false

                            actionMessage = result.first.msg()

                            result.second?.let {
                                snapshot = it
                            }

                            ram = result.third
                        }
                    }
                ) {
                    Text("Остановить")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        selectedProcess = null
                    }
                ) {
                    Text("Отмена")
                }
            }
        )
    }
}
