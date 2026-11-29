package com.ws.tweakermob

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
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
fun AutoTweakDialog(
    apps: List<AppItem>,
    ready: Boolean,
    onDismiss: () -> Unit,
    onDone: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()

    var profile by remember { mutableStateOf<DeviceProfile?>(null) }
    var steps by remember { mutableStateOf<List<TweakStep>>(emptyList()) }
    val checked = remember { mutableStateMapOf<String, Boolean>() }
    var running by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<List<String>?>(null) }

    LaunchedEffect(Unit) {
        val p = withContext(Dispatchers.IO) { DeviceProfile.detect(context) }
        val s = AutoTweak.buildPlan(context, p, apps)
        s.forEach { checked[it.id] = it.defaultOn }
        profile = p
        steps = s
    }

    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text("Автотвик") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val p = profile
                if (p == null) {
                    Text("Определяю устройство…")
                } else {
                    Text(p.summary(), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(12.dp))

                    val rep = report
                    if (rep == null) {
                        Text("Что будет сделано:", style = MaterialTheme.typography.titleSmall)
                        steps.forEach { step ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !running) {
                                        checked[step.id] = !(checked[step.id] ?: false)
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.Top
                            ) {
                                Checkbox(
                                    checked = checked[step.id] == true,
                                    onCheckedChange = null
                                )
                                Column(Modifier.padding(start = 8.dp)) {
                                    Text(step.title, style = MaterialTheme.typography.bodyMedium)
                                    Text(step.desc, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        if (running) {
                            Spacer(Modifier.height(8.dp))
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text("Применяю, это может занять время…", style = MaterialTheme.typography.bodySmall)
                        }
                        if (!ready) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Shizuku не подключён, применить нельзя",
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    } else {
                        Text("Результат:", style = MaterialTheme.typography.titleSmall)
                        rep.forEach { line ->
                            Text("• $line", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (report == null) {
                TextButton(
                    enabled = ready && !running && profile != null &&
                        steps.any { checked[it.id] == true },
                    onClick = {
                        val chosen = steps.filter { checked[it.id] == true }
                        scope.launch {
                            running = true
                            val lines = withContext(Dispatchers.IO) { AutoTweak.run(chosen) }
                            report = lines
                            running = false
                            onDone()
                        }
                    }
                ) { Text("Применить") }
            } else {
                TextButton(onClick = onDismiss) { Text("Готово") }
            }
        },
        dismissButton = {
            if (report == null) {
                TextButton(enabled = !running, onClick = onDismiss) { Text("Отмена") }
            }
        }
    )
}
