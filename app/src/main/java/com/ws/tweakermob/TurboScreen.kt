package com.ws.tweakermob

import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
fun TurboScreen(ready: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()

    BackHandler { onBack() }

    val ramTotal = remember { Tweaks.ramMb(context).second }
    val tweaks = remember { Turbo.tweaks(ramTotal, Build.VERSION.SDK_INT) }
    val states = remember { mutableStateMapOf<String, Boolean>() }
    var busy by remember { mutableStateOf(false) }
    var log by remember { mutableStateOf<List<String>>(emptyList()) }

    fun refresh() {
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                if (ready) tweaks.associate { it.id to Turbo.isOn(it) }
                else emptyMap<String, Boolean>()
            }
            states.clear()
            states.putAll(res)
        }
    }

    fun doWork(block: () -> List<String>) {
        if (!ready) {
            Toast.makeText(context, "Сначала запусти Shizuku и дай доступ", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            busy = true
            val lines = withContext(Dispatchers.IO) { block() }
            log = lines
            busy = false
            refresh()
        }
    }

    LaunchedEffect(ready) { refresh() }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .systemBarsPadding()
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState())
        ) {
            TextButton(onClick = onBack) { Text("← Назад") }
            Text("Ускорение", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Каждый переключатель можно откатить, исходные значения запоминаются.",
                style = MaterialTheme.typography.bodySmall
            )

            if (!ready) {
                Text(
                    "Shizuku не подключён, применить нельзя",
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
            }

            Button(
                onClick = { doWork { Turbo.applyRecommended(context, tweaks) } },
                enabled = !busy && ready,
                modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
            ) { Text("Турбо одной кнопкой") }
            Text(
                "Включит рекомендуемые переключатели и запустит очистку и оптимизацию.",
                style = MaterialTheme.typography.bodySmall
            )

            Spacer(Modifier.height(16.dp))
            Text("Переключатели", style = MaterialTheme.typography.titleMedium)

            tweaks.forEach { t ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(t.title, style = MaterialTheme.typography.bodyLarge)
                        Text(t.desc, style = MaterialTheme.typography.bodySmall)
                        Text(
                            "Риск: ${t.risk.label}" + if (t.recommended) ", рекомендуется" else "",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    Switch(
                        checked = states[t.id] == true,
                        enabled = !busy && ready,
                        onCheckedChange = { on ->
                            doWork {
                                val r = if (on) Turbo.apply(context, t) else Turbo.turnOff(context, t, tweaks)
                                listOf("${t.title}: ${r.msg()}")
                            }
                        }
                    )
                }
                HorizontalDivider()
            }

            Spacer(Modifier.height(16.dp))
            Text("Действия", style = MaterialTheme.typography.titleMedium)

            Turbo.actions.forEach { a ->
                OutlinedButton(
                    onClick = { doWork { listOf("${a.title}: ${a.run().msg()}") } },
                    enabled = !busy && ready,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                ) { Text(a.title) }
                Text(a.desc, style = MaterialTheme.typography.bodySmall)
            }

            OutlinedButton(
                onClick = { doWork { Turbo.revertAll(context, tweaks) } },
                enabled = !busy && ready,
                modifier = Modifier.fillMaxWidth().padding(top = 20.dp)
            ) { Text("Откатить все переключатели") }

            Spacer(Modifier.height(16.dp))
            Text("Подсказка для Realme", style = MaterialTheme.typography.titleMedium)
            Text(
                "Настройки → Об устройстве → ОЗУ: включи динамическое расширение памяти и перезагрузи телефон. " +
                    "Эту функцию система включает только вручную.",
                style = MaterialTheme.typography.bodySmall
            )

            if (log.isNotEmpty()) {
                Spacer(Modifier.height(16.dp))
                Text("Результат", style = MaterialTheme.typography.titleMedium)
                log.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}
