package app.mystery0.ims.tensor.diagnostics

import android.util.Log
import java.io.InputStream
import app.mystery0.ims.tensor.bridge.IDiagnosticStreamCallback
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 运行在 shell/root 进程内的固定只读诊断采集器。
 * 仅接受 DiagnosticStreamTarget 白名单整型 ID，按 64 KB 分块回传，避免跨 SELinux 域传递 FD。
 */
object ShellDiagnosticCollector {
    private const val TAG = "ShellDiagCollector"
    internal const val RADIO_HARD_LIMIT = 24 * 1024 * 1024
    private const val CHUNK_SIZE = 64 * 1024

    private val watchdog = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "tensorims-diag-watchdog").apply { isDaemon = true }
    }

    fun collect(targetId: Int, callback: IDiagnosticStreamCallback) {
        val target = DiagnosticStreamTarget.fromId(targetId)
        if (target == null) {
            runCatching { callback.onComplete(false, -1, "INVALID_TARGET") }
            return
        }
        var process: Process? = null
        val timedOut = AtomicBoolean(false)
        var truncated = false
        var exitCode = -1
        var errorMessage: String? = null
        var watchdogTask: java.util.concurrent.ScheduledFuture<*>? = null

        try {
            val started = ProcessBuilder(target.command)
                .redirectErrorStream(true)
                .start()
            process = started
            watchdogTask = watchdog.schedule({
                timedOut.set(true)
                runCatching { started.destroyForcibly() }
            }, target.timeoutMs, TimeUnit.MILLISECONDS)

            truncated = started.inputStream.use { input ->
                readBounded(target, input) { callback.onChunk(it) }
            }
            if (truncated) started.destroyForcibly()
            if (!timedOut.get() && !truncated) {
                if (started.waitFor(500, TimeUnit.MILLISECONDS)) {
                    exitCode = started.exitValue()
                } else {
                    started.destroyForcibly()
                }
            } else if (truncated) {
                exitCode = 0
            }
            if (timedOut.get()) {
                errorMessage = "TIMEOUT"
            }
        } catch (failure: Throwable) {
            if (timedOut.get()) {
                errorMessage = "TIMEOUT"
            } else {
                Log.w(TAG, "Diagnostic collection failed: target=${target.name}", failure)
                errorMessage = failure.message ?: failure.javaClass.simpleName
            }
        } finally {
            watchdogTask?.cancel(false)
            runCatching { process?.destroyForcibly() }
            runCatching { callback.onComplete(truncated, exitCode, errorMessage) }
        }
    }

    /** 仅探测一个额外字节判断截断，不再向 Binder 发送上限之外的数据。 */
    internal fun readBounded(target: DiagnosticStreamTarget, input: InputStream, send: (ByteArray) -> Unit): Boolean {
        var remaining = if (target == DiagnosticStreamTarget.RADIO_LOGCAT) RADIO_HARD_LIMIT else target.maxBytes
        val buffer = ByteArray(CHUNK_SIZE)
        while (remaining > 0) {
            val size = input.read(buffer, 0, minOf(remaining, buffer.size))
            if (size < 0) return false
            check(size > 0)
            send(buffer.copyOf(size))
            remaining -= size
        }
        return input.read() != -1
    }
}
