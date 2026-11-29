package com.ws.tweakermob

import android.content.pm.PackageManager
import rikka.shizuku.Shizuku

data class ShellResult(val code: Int, val out: String, val err: String) {
    val ok: Boolean get() = code == 0
}

object ShizukuShell {

    private const val REQUEST_CODE = 1001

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

    // Shizuku.newProcess приватный в API 13, поэтому вызываем через рефлексию
    private val newProcess by lazy {
        Shizuku::class.java.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java
        ).apply { isAccessible = true }
    }

    // Вызывать только не из главного потока
    fun exec(command: String): ShellResult =
        try {
            val process = newProcess.invoke(null, arrayOf("sh", "-c", command), null, null) as Process
            val out = process.inputStream.bufferedReader().readText()
            val err = process.errorStream.bufferedReader().readText()
            val code = process.waitFor()
            ShellResult(code, out.trim(), err.trim())
        } catch (t: Throwable) {
            ShellResult(-1, "", t.message ?: t.toString())
        }
}
