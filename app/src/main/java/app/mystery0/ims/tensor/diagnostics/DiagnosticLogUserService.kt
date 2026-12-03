package app.mystery0.ims.tensor.diagnostics

import androidx.annotation.Keep
import app.mystery0.ims.tensor.bridge.IDiagnosticLogService
import app.mystery0.ims.tensor.bridge.IDiagnosticStreamCallback
import java.util.concurrent.Executors
import kotlin.system.exitProcess

/**
 * 外置 Shizuku 窄作用域只读诊断服务：仅暴露固定整型白名单诊断采集，不接受任意命令。
 * 异步投递至独立单线程执行器，避免阻塞 Binder 线程导致客户端超时控制失效。
 */
@Keep
class DiagnosticLogUserService : IDiagnosticLogService.Stub() {
    private val diagnosticWorker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "tensorims-shizuku-diag").apply { isDaemon = true }
    }

    override fun collectDiagnostic(targetId: Int, callback: IDiagnosticStreamCallback) {
        diagnosticWorker.execute {
            ShellDiagnosticCollector.collect(targetId, callback)
        }
    }

    override fun destroy() {
        runCatching { diagnosticWorker.shutdownNow() }
        exitProcess(0)
    }
}
