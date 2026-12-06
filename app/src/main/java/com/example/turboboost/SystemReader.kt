package com.example.turboboost

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object SystemReader {
    @Volatile var service: IUserService? = null
    @Volatile var directMode: Boolean = false
    private const val TIMEOUT_MS = 6000L
    private val executor = Executors.newCachedThreadPool()

    fun read(cmd: String): String = read(cmd, TIMEOUT_MS)

    fun read(cmd: String, timeoutMs: Long): String {
        if (executor.isShutdown || cmd.isBlank()) return ""
        val future = try {
            executor.submit(Callable {
                try {
                    val s = service
                    when {
                        s != null -> try {
                            s.exec(cmd)
                        } catch (_: Throwable) {
                            service = null
                            directMode = true
                            ShizukuHelper.execDirect(cmd)
                        }
                        directMode || ShizukuHelper.hasPermission() -> ShizukuHelper.execDirect(cmd)
                        else -> ""
                    }
                } catch (_: Throwable) {
                    ""
                }
            })
        } catch (_: Throwable) {
            return ""
        }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            try { future.cancel(true) } catch (_: Throwable) {}
            ""
        }
    }

    fun read(cmd: String, timeoutMs: Long, arg1: String): String {
        val clean = sanitizeArg(arg1)
        val safe = cmd.replace("\${1}", clean).replace("\$1", clean)
        return read(safe, timeoutMs)
    }

    fun read(cmd: String, arg1: String): String = read(cmd, TIMEOUT_MS, arg1)

    fun sanitizeArg(raw: String): String =
        raw.trim().replace(Regex("[^A-Za-z0-9._:/=,-]"), "")

    fun test(path: String): Boolean = read("test -e ${sanitizeArg(path)} && echo ok").contains("ok")
    fun testWrite(path: String): Boolean = read("test -w ${sanitizeArg(path)} && echo ok").contains("ok")
    fun isReady(): Boolean = service != null || (directMode && ShizukuHelper.hasPermission()) || ShizukuHelper.hasPermission()
}
