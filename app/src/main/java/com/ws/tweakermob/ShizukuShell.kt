
package com.ws.tweakermob

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class ShellResult(
    val code: Int,
    val out: String,
    val err: String
) {
    val ok: Boolean
        get() = code == 0
}

object ShizukuShell {

    private const val REQUEST_CODE = 1001

    // Защита от бесконечно зависших команд.
    private const val COMMAND_TIMEOUT_MS = 30_000L

    // Не позволяем неожиданно огромному выводу съесть всю память.
    private const val MAX_OUTPUT_BYTES = 1024 * 1024

    fun isRunning(): Boolean =
        try {
            Shizuku.pingBinder()
        } catch (_: Throwable) {
            false
        }

    fun hasPermission(): Boolean =
        try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }

    fun requestPermission() {
        try {
            Shizuku.requestPermission(REQUEST_CODE)
        } catch (_: Throwable) {
        }
    }

    // Shizuku.newProcess приватный в API 13, поэтому вызываем через рефлексию.
    private val newProcess by lazy {
        Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        ).apply {
            isAccessible = true
        }
    }

    /**
     * Выполняет shell-команду через Shizuku.
     *
     * Важно:
     * - Вызывать только с фонового потока.
     * - stdout и stderr читаются параллельно.
     * - Команда автоматически завершается по тайм-ауту.
     */
    fun exec(command: String): ShellResult {
        var process: Process? = null

        return try {
            if (!isRunning()) {
                return ShellResult(
                    -1,
                    "",
                    "Shizuku не запущен"
                )
            }

            if (!hasPermission()) {
                return ShellResult(
                    -1,
                    "",
                    "У приложения нет разрешения Shizuku"
                )
            }

            process = newProcess.invoke(
                null,
                arrayOf("sh", "-c", command),
                null,
                null
            ) as Process

            val output = AtomicReference("")
            val error = AtomicReference("")
            val finished = AtomicBoolean(false)
            val timedOut = AtomicBoolean(false)

            // Оба потока обязательно читаются одновременно:
            // иначе заполнение одного из pipe может заблокировать команду.
            val stdoutThread = Thread(
                {
                    output.set(readLimited(process.inputStream))
                },
                "Shizuku-stdout"
            ).apply {
                isDaemon = true
                start()
            }

            val stderrThread = Thread(
                {
                    error.set(readLimited(process.errorStream))
                },
                "Shizuku-stderr"
            ).apply {
                isDaemon = true
                start()
            }

            // Watchdog уничтожает команду, если она не завершилась вовремя.
            val watchdog = Thread(
                {
                    try {
                        Thread.sleep(COMMAND_TIMEOUT_MS)

                        if (!finished.get()) {
                            timedOut.set(true)
                            process.destroy()

                            try {
                                process.inputStream.close()
                            } catch (_: Throwable) {
                            }

                            try {
                                process.errorStream.close()
                            } catch (_: Throwable) {
                            }
                        }
                    } catch (_: InterruptedException) {
                        // Команда завершилась раньше тайм-аута.
                    }
                },
                "Shizuku-watchdog"
            ).apply {
                isDaemon = true
                start()
            }

            val exitCode = try {
                process.waitFor()
            } finally {
                finished.set(true)
                watchdog.interrupt()
            }

            // Даём потокам дочитать остаток вывода.
            stdoutThread.join(1500L)
            stderrThread.join(1500L)

            if (timedOut.get()) {
                ShellResult(
                    code = -2,
                    out = output.get().trim(),
                    err = "Команда Shizuku превысила лимит ${COMMAND_TIMEOUT_MS / 1000} секунд"
                )
            } else {
                ShellResult(
                    code = exitCode,
                    out = output.get().trim(),
                    err = error.get().trim()
                )
            }
        } catch (throwable: Throwable) {
            try {
                process?.destroy()
            } catch (_: Throwable) {
            }

            ShellResult(
                code = -1,
                out = "",
                err = throwable.message ?: throwable.toString()
            )
        }
    }

    /**
     * Читает поток, не допуская неограниченного роста памяти.
     * Даже после достижения лимита продолжает читать данные,
     * чтобы не заблокировать процесс-источник.
     */
    private fun readLimited(stream: InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)

        try {
            stream.use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break

                    val remaining = MAX_OUTPUT_BYTES - output.size()

                    if (remaining > 0) {
                        output.write(
                            buffer,
                            0,
                            minOf(count, remaining)
                        )
                    }
                }
            }
        } catch (_: Throwable) {
            // Поток мог закрыться при тайм-ауте.
        }

        return output.toString(StandardCharsets.UTF_8.name())
    }
}
