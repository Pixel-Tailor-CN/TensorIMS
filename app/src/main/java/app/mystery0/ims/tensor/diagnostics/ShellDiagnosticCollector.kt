package app.mystery0.ims.tensor.diagnostics

import android.util.Log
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

            val buffer = ByteArray(CHUNK_SIZE)
            var remaining = target.maxBytes
            started.inputStream.use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    if (read > remaining) {
                        if (remaining > 0) {
                            callback.onChunk(buffer.copyOf(remaining))
                        }
                        truncated = true
                        started.destroyForcibly()
                        break
                    }
                    callback.onChunk(if (read == buffer.size) buffer.copyOf() else buffer.copyOf(read))
                    remaining -= read
                    if (remaining == 0) {
                        // 继续探测是否还有后续字节以准确标记截断。
                        val extra = input.read()
                        if (extra != -1) {
                            truncated = true
                            started.destroyForcibly()
                        }
                        break
                    }
                }
            }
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
}
