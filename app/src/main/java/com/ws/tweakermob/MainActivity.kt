package com.ws.tweakermob

import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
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
import rikka.shizuku.Shizuku

enum class ShizukuState {
    NOT_RUNNING,
    NO_PERMISSION,
    READY
}

class MainActivity : ComponentActivity() {

    private var shizukuState by mutableStateOf(
        ShizukuState.NOT_RUNNING
    )

    private val binderReceived =
        Shizuku.OnBinderReceivedListener {
            refreshState()
        }

    private val binderDead =
        Shizuku.OnBinderDeadListener {
            refreshState()
        }

    private val permissionListener =
        Shizuku.OnRequestPermissionResultListener { _, _ ->
            refreshState()
        }

    private fun refreshState() {
        shizukuState = when {
            !ShizukuShell.isRunning() ->
                ShizukuState.NOT_RUNNING

            !ShizukuShell.hasPermission() ->
                ShizukuState.NO_PERMISSION

            else ->
                ShizukuState.READY
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(
                Color.TRANSPARENT
            ),
            navigationBarStyle = SystemBarStyle.dark(
                Color.TRANSPARENT
            )
        )

        Shizuku.addBinderReceivedListenerSticky(
            binderReceived
        )

        Shizuku.addBinderDeadListener(
            binderDead
        )

        Shizuku.addRequestPermissionResultListener(
            permissionListener
        )

        refreshState()

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme()
            ) {
                App(shizukuState)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshState()
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(
            binderReceived
        )

        Shizuku.removeBinderDeadListener(
            binderDead
        )

        Shizuku.removeRequestPermissionResultListener(
            permissionListener
        )

        super.onDestroy()
    }
}

@Composable
fun App(state: ShizukuState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var apps by remember {
        mutableStateOf<List<AppItem>>(emptyList())
    }

    var query by remember {
        mutableStateOf("")
    }

    var showSystem by remember {
        mutableStateOf(false)
    }

    var selected by remember {
        mutableStateOf<AppItem?>(null)
    }

    var ram by remember {
        mutableStateOf(Tweaks.ramMb(context))
    }

    var busy by remember {
        mutableStateOf(false)
    }

    var autoOpen by remember {
        mutableStateOf(false)
    }

    var showTurbo by remember {
        mutableStateOf(false)
    }

    var showTasks by remember {
        mutableStateOf(false)
    }

    var showMonitor by remember {
        mutableStateOf(false)
    }

    val ready = state == ShizukuState.READY

    fun reload() {
        scope.launch {
            apps = withContext(Dispatchers.IO) {
                Tweaks.loadApps(context)
            }

            ram = Tweaks.ramMb(context)
        }
    }

    fun act(action: () -> String) {
        if (!ready) {
            Toast.makeText(
                context,
                "Сначала запусти Shizuku и дай доступ",
                Toast.LENGTH_SHORT
            ).show()

            return
        }

        scope.launch {
            busy = true

            val msg = withContext(Dispatchers.IO) {
                action()
            }

            busy = false

            Toast.makeText(
                context,
                msg,
                Toast.LENGTH_SHORT
            ).show()

            reload()
        }
    }

    LaunchedEffect(Unit) {
        reload()
    }

    val shown = apps.filter {
        (showSystem || !it.isSystem) &&
            (
                query.isBlank() ||
                    it.label.contains(query, ignoreCase = true) ||
                    it.pkg.contains(query, ignoreCase = true)
                )
    }

    if (showMonitor) {
        DeviceMonitorScreen(
            onBack = {
                showMonitor = false
                reload()
            }
        )
    } else if (showTasks) {
        TaskManagerScreen(
            ready = ready,
            onBack = {
                showTasks = false
                reload()
            }
        )
    } else if (showTurbo) {
        TurboScreen(
            ready = ready,
            onBack = {
                showTurbo = false
                reload()
            }
        )
    } else {
        Surface(
            modifier = Modifier.fillMaxSize()
        ) {
            Column(
                modifier = Modifier
                    .systemBarsPadding()
                    .padding(horizontal = 16.dp)
            ) {
                Text(
                    text = "WS Tweaker Mob",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(top = 12.dp)
                )

                Text(
                    text = "ОЗУ свободно: ${ram.first} из ${ram.second} МБ",
                    style = MaterialTheme.typography.bodyMedium
                )

                when (state) {
                    ShizukuState.NOT_RUNNING -> {
                        Text(
                            text = "Shizuku не запущен. Открой Shizuku и запусти его.",
                            color = MaterialTheme.colorScheme.error
                        )
                    }

                    ShizukuState.NO_PERMISSION -> {
                        Button(
                            onClick = {
                                ShizukuShell.requestPermission()
                            }
                        ) {
                            Text("Дать доступ Shizuku")
                        }
                    }

                    ShizukuState.READY -> {
                        Text("Shizuku: подключено")
                    }
                }

                if (busy) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Button(
                    onClick = {
                        autoOpen = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                ) {
                    Text("Автотвик под моё устройство")
                }

                Button(
                    onClick = {
                        showTurbo = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                ) {
                    Text("Ускорение")
                }

                Button(
                    onClick = {
                        showTasks = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                ) {
                    Text("Диспетчер задач")
                }

                Button(
                    onClick = {
                        showMonitor = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                ) {
                    Text("Мониторинг устройства")
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            act {
                                "Остановлено приложений: ${
                                    Tweaks.cleanMemory(context)
                                }"
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Очистить ОЗУ")
                    }

                    OutlinedButton(
                        onClick = {
                            act {
                                Tweaks.trimCaches().msg()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Кэш")
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            act {
                                Tweaks.setAnimations("0.5").msg()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Анимации 0.5x")
                    }

                    OutlinedButton(
                        onClick = {
                            act {
                                Tweaks.setAnimations("1").msg()
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Анимации 1x")
                    }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                    },
                    label = {
                        Text("Поиск")
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Switch(
                        checked = showSystem,
                        onCheckedChange = {
                            showSystem = it
                        }
                    )

                    Spacer(
                        Modifier.width(8.dp)
                    )

                    Text("Показать системные")
                }

                LazyColumn(
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(
                        items = shown,
                        key = { it.pkg }
                    ) { app ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selected = app
                                }
                                .padding(vertical = 10.dp)
                        ) {
                            Text(
                                text = app.label +
                                    if (!app.enabled) {
                                        " (выключено)"
                                    } else {
                                        ""
                                    },
                                style = MaterialTheme.typography.bodyLarge
                            )

                            Text(
                                text = app.pkg,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        HorizontalDivider()
                    }
                }
            }
        }
    }

    if (autoOpen) {
        AutoTweakDialog(
            apps = apps,
            ready = ready,
            onDismiss = {
                autoOpen = false
            },
            onDone = {
                reload()
            }
        )
    }

    selected?.let { app ->
        AlertDialog(
            onDismissRequest = {
                selected = null
            },
            title = {
                Text(app.label)
            },
            text = {
                Column(
                    Modifier.verticalScroll(
                        rememberScrollState()
                    )
                ) {
                    Text(
                        app.pkg,
                        style = MaterialTheme.typography.bodySmall
                    )

                    Spacer(
                        Modifier.height(8.dp)
                    )

                    TextButton(
                        onClick = {
                            selected = null

                            act {
                                Tweaks.forceStop(app.pkg).msg()
                            }
                        }
                    ) {
                        Text("Остановить")
                    }

                    TextButton(
                        onClick = {
                            selected = null

                            act {
                                Tweaks.restrictBackground(app.pkg).msg()
                            }
                        }
                    ) {
                        Text("Запретить фон")
                    }

                    TextButton(
                        onClick = {
                            selected = null

                            act {
                                Tweaks.allowBackground(app.pkg).msg()
                            }
                        }
                    ) {
                        Text("Разрешить фон")
                    }

                    TextButton(
                        onClick = {
                            selected = null

                            act {
                                ShizukuShell.exec(
                                    "cmd package compile -m speed-profile -f ${app.pkg}"
                                ).msg()
                            }
                        }
                    ) {
                        Text("Ускорить запуск (speed-profile)")
                    }

                    if (Build.VERSION.SDK_INT >= 31) {
                        TextButton(
                            onClick = {
                                selected = null

                                act {
                                    ShizukuShell.exec(
                                        "cmd game mode performance ${app.pkg}"
                                    ).msg()
                                }
                            }
                        ) {
                            Text("Игровой режим: производительность")
                        }

                        TextButton(
                            onClick = {
                                selected = null

                                act {
                                    ShizukuShell.exec(
                                        "cmd game mode standard ${app.pkg}"
                                    ).msg()
                                }
                            }
                        ) {
                            Text("Игровой режим: обычный")
                        }
                    }

                    if (!app.enabled) {
                        TextButton(
                            onClick = {
                                selected = null

                                act {
                                    Tweaks.enableApp(app.pkg).msg()
                                }
                            }
                        ) {
                            Text("Включить")
                        }
                    } else if (Tweaks.isProtected(context, app.pkg)) {
                        Text(
                            text = "Критичный компонент, отключать нельзя",
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        TextButton(
                            onClick = {
                                selected = null

                                act {
                                    Tweaks.disableApp(app.pkg).msg()
                                }
                            }
                        ) {
                            Text("Отключить")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        selected = null
                    }
                ) {
                    Text("Закрыть")
                }
            }
        )
    }
}
