package com.ws.tweakermob

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val MonitorBackground = Color(0xFF111215)
private val MonitorCardColor = Color(0xFF202126)
private val MonitorInnerColor = Color(0xFF29232D)
private val MonitorAccent = Color(0xFFE778D8)
private val MonitorAccentSoft = Color(0xFFB968C8)
private val MonitorTrack = Color(0xFF493448)
private val MonitorText = Color(0xFFF4EFF5)
private val MonitorMuted = Color(0xFFB7B0BA)
private val MonitorGrid = Color(0xFF665A68)

@Composable
fun DeviceMonitorScreen(onBack: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val monitor = remember { DeviceMonitor(context) }

    var snapshot by remember {
        mutableStateOf<DeviceSnapshot?>(null)
    }
    var cpuHistory by remember {
        mutableStateOf<List<Float>>(emptyList())
    }
    var error by remember {
        mutableStateOf<String?>(null)
    }

    BackHandler(onBack = onBack)

    LaunchedEffect(monitor) {
        while (isActive) {
            try {
                val freshSnapshot = withContext(Dispatchers.IO) {
                    monitor.sample()
                }

                snapshot = freshSnapshot
                error = null

                freshSnapshot.cpuUsagePercent?.let { value ->
                    cpuHistory = (cpuHistory + value).takeLast(60)
                }
            } catch (throwable: Throwable) {
                error = throwable.message ?: "Не удалось прочитать показатели"
            }

            delay(1000L)
        }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MonitorBackground
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Мониторинг устройства",
                        color = MonitorText,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = snapshot?.let {
                            val time = SimpleDateFormat(
                                "HH:mm:ss",
                                Locale.getDefault()
                            ).format(Date(it.sampledAtMillis))
                            "Автообновление • $time"
                        } ?: "Сбор показателей...",
                        color = MonitorMuted,
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                TextButton(onClick = onBack) {
                    Text("Назад", color = MonitorAccent)
                }
            }

            error?.let {
                Text(
                    text = "Ошибка мониторинга: $it",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            val data = snapshot
            if (data == null) {
                MonitorCard(title = "Запуск мониторинга") {
                    Text(
                        text = "Получаем данные батареи, процессора, памяти и видеочипа. " +
                            "Первое измерение загрузки CPU появится после следующего опроса.",
                        color = MonitorMuted,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(50))
                            .background(MonitorTrack)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxHeight()
                                .fillMaxWidth(0.35f)
                                .background(MonitorAccent)
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    QuickMetric(
                        title = "Заряд батареи",
                        value = data.batteryPercent?.let { "$it%" } ?: "—",
                        detail = data.batteryStatus,
                        modifier = Modifier.weight(1f)
                    )
                    QuickMetric(
                        title = "Температура",
                        value = formatTemperature(
                            data.socTemperatureC ?: data.batteryTemperatureC
                        ),
                        detail = if (data.socTemperatureC != null) {
                            "Процессор / SoC"
                        } else {
                            "Батарея"
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                MonitorCard(title = "Процессор") {
                    Text(
                        text = data.socName,
                        color = MonitorMuted,
                        style = MaterialTheme.typography.bodyMedium
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = formatPercent(data.cpuUsagePercent),
                                color = MonitorAccent,
                                fontSize = 34.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Общая загрузка CPU",
                                color = MonitorMuted,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Text(
                            text = "${data.cpuCores.size} ядер",
                            color = MonitorText,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    UsageTrack(
                        percent = data.cpuUsagePercent,
                        modifier = Modifier.padding(top = 4.dp)
                    )

                    Text(
                        text = "История загрузки",
                        color = MonitorText,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                    UsageGraph(values = cpuHistory)

                    Text(
                        text = "Частота и загрузка ядер",
                        color = MonitorText,
                        style = MaterialTheme.typography.titleSmall
                    )

                    data.cpuCores.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            pair.forEach { core ->
                                CoreMetric(
                                    core = core,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }

                MonitorCard(title = "Оперативная память") {
                    val ramPercent = if (data.ramTotalBytes > 0L) {
                        data.ramUsedBytes * 100f / data.ramTotalBytes
                    } else {
                        null
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = ramPercent?.let { formatPercent(it) } ?: "—",
                                color = MonitorAccent,
                                fontSize = 32.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text("Используется", color = MonitorMuted)
                        }
                        Text(
                            text = "${formatBytes(data.ramUsedBytes)} / ${formatBytes(data.ramTotalBytes)}",
                            color = MonitorText,
                            style = MaterialTheme.typography.titleSmall,
                            textAlign = TextAlign.End
                        )
                    }

                    UsageTrack(
                        percent = ramPercent,
                        modifier = Modifier.padding(top = 8.dp)
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Занято: ${formatBytes(data.ramUsedBytes)}", color = MonitorMuted)
                        Text("Свободно: ${formatBytes(data.ramAvailableBytes)}", color = MonitorMuted)
                    }
                }

                MonitorCard(title = "Графический процессор") {
                    Text(
                        text = data.gpu.renderer,
                        color = MonitorText,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    InfoRow("Производитель", data.gpu.vendor)
                    InfoRow("OpenGL ES", data.gpu.openGlVersion)
                    InfoRow(
                        "Загрузка GPU",
                        data.gpu.usagePercent?.let { formatPercent(it) }
                            ?: "Датчик недоступен"
                    )
                    InfoRow(
                        "Частота GPU",
                        data.gpu.frequencyMhz?.let { formatFrequency(it) }
                            ?: "Датчик недоступен"
                    )
                    if (data.gpu.usagePercent == null || data.gpu.frequencyMhz == null) {
                        Text(
                            text = "Прошивка может скрывать датчики видеочипа. Название GPU и версия графики читаются отдельно; недоступные значения не заменяются приблизительными цифрами.",
                            color = MonitorMuted,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                MonitorCard(title = "Батарея") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = data.batteryPercent?.let { "$it%" } ?: "—",
                            color = MonitorAccent,
                            fontSize = 34.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(data.batteryStatus, color = MonitorText)
                            Text(
                                text = data.batteryTechnology ?: "Тип батареи не указан",
                                color = MonitorMuted,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    UsageTrack(
                        percent = data.batteryPercent?.toFloat(),
                        modifier = Modifier.padding(vertical = 6.dp)
                    )
                    InfoRow("Температура батареи", formatTemperature(data.batteryTemperatureC))
                    InfoRow(
                        "Напряжение",
                        data.batteryVoltageMv?.let {
                            String.format(Locale.getDefault(), "%.2f В", it / 1000f)
                        } ?: "Недоступно"
                    )
                    InfoRow(
                        "Ток батареи",
                        data.batteryCurrentMa?.let {
                            String.format(Locale.getDefault(), "%+.0f мА", it)
                        } ?: "Недоступно"
                    )
                    InfoRow("Состояние", data.batteryHealth)
                }

                MonitorCard(title = "Температура компонентов") {
                    InfoRow(
                        "Процессор / SoC",
                        formatTemperature(data.socTemperatureC)
                    )
                    InfoRow(
                        "Батарея",
                        formatTemperature(data.batteryTemperatureC)
                    )
                    if (data.socTemperatureC == null) {
                        Text(
                            text = "Системный датчик температуры CPU/SoC закрыт или не найден. Температура батареи берётся из стандартной службы Android и не выдаётся за температуру процессора.",
                            color = MonitorMuted,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }

                MonitorCard(title = "Устройство") {
                    InfoRow("Модель", data.deviceName)
                    InfoRow("Платформа", data.socName)
                    InfoRow("Ядер CPU", data.cpuCores.size.toString())
                }
            }

            Text(
                text = "Показатели обновляются автоматически. Некоторые частоты и температурные датчики зависят от производителя и прошивки.",
                color = MonitorMuted,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(bottom = 12.dp)
            )
        }
    }
}

@Composable
private fun MonitorCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MonitorCardColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
            content = {
                Text(
                    text = title,
                    color = MonitorText,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
                content()
            }
        )
    }
}

@Composable
private fun QuickMetric(
    title: String,
    value: String,
    detail: String,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier,
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MonitorCardColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(title, color = MonitorMuted, style = MaterialTheme.typography.bodySmall)
            Text(
                value,
                color = MonitorAccent,
                fontSize = 27.sp,
                fontWeight = FontWeight.Bold
            )
            Text(detail, color = MonitorText, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun CoreMetric(
    core: CpuCoreReading,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(15.dp))
            .background(MonitorInnerColor)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "CPU ${core.index + 1}",
                color = MonitorText,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = core.frequencyMhz?.let { formatFrequency(it) } ?: "—",
                color = MonitorMuted,
                style = MaterialTheme.typography.labelSmall
            )
        }
        UsageTrack(percent = core.usagePercent)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Загрузка", color = MonitorMuted, style = MaterialTheme.typography.labelSmall)
            Text(
                formatPercent(core.usagePercent),
                color = MonitorText,
                style = MaterialTheme.typography.labelSmall
            )
        }
        if (core.maxFrequencyMhz != null) {
            Text(
                text = "Макс. ${formatFrequency(core.maxFrequencyMhz)}",
                color = MonitorMuted,
                style = MaterialTheme.typography.labelSmall
            )
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            color = MonitorMuted,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            color = MonitorText,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1.2f)
        )
    }
}

@Composable
private fun UsageTrack(
    percent: Float?,
    modifier: Modifier = Modifier
) {
    val fraction = percent?.div(100f)?.coerceIn(0f, 1f) ?: 0f

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(10.dp)
            .clip(RoundedCornerShape(50))
            .background(MonitorTrack)
    ) {
        if (fraction > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fraction)
                    .background(MonitorAccent)
            )
        }
    }
}

@Composable
private fun UsageGraph(values: List<Float>) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(112.dp)
    ) {
        val rowCount = 4
        for (row in 0..rowCount) {
            val y = size.height * row / rowCount
            drawLine(
                color = MonitorGrid,
                start = Offset(0f, y),
                end = Offset(size.width, y),
                strokeWidth = 1.dp.toPx()
            )
        }

        if (values.isEmpty()) return@Canvas

        val path = Path()
        values.forEachIndexed { index, value ->
            val x = if (values.size == 1) {
                size.width / 2f
            } else {
                size.width * index / (values.size - 1).toFloat()
            }
            val y = size.height * (1f - value.coerceIn(0f, 100f) / 100f)

            if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            drawCircle(
                color = MonitorAccentSoft,
                radius = 2.dp.toPx(),
                center = Offset(x, y)
            )
        }

        drawPath(
            path = path,
            color = MonitorAccent,
            style = Stroke(
                width = 2.5.dp.toPx(),
                cap = StrokeCap.Round
            )
        )
    }
}

private fun formatPercent(value: Float?): String = value?.let {
    String.format(Locale.getDefault(), "%.0f%%", it.coerceIn(0f, 100f))
} ?: "—"

private fun formatTemperature(value: Float?): String = value?.let {
    String.format(Locale.getDefault(), "%.1f °C", it)
} ?: "Недоступно"

private fun formatFrequency(value: Float): String = String.format(
    Locale.getDefault(),
    "%.0f МГц",
    value
)

private fun formatBytes(bytes: Long): String {
    val megabytes = bytes.coerceAtLeast(0L) / 1024.0 / 1024.0
    return if (megabytes >= 1024.0) {
        String.format(Locale.getDefault(), "%.2f ГБ", megabytes / 1024.0)
    } else {
        String.format(Locale.getDefault(), "%.0f МБ", megabytes)
    }
}
