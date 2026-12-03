package app.mystery0.ims.tensor.diagnostics

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import app.mystery0.ims.tensor.BuildConfig
import app.mystery0.ims.tensor.bridge.IDiagnosticLogService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

/** 外置 Shizuku 临时诊断服务客户端；单次导出按需绑定，结束或异常时必定解绑销毁。 */
object OfficialDiagnosticClient {
    private const val TAG = "OfficialDiagClient"
    private const val BIND_TIMEOUT_MS = 5_000L

    suspend fun <T> withService(
        context: Context,
        block: suspend (IDiagnosticLogService) -> T,
    ): T {
        val args = Shizuku.UserServiceArgs(
            ComponentName(context.packageName, DiagnosticLogUserService::class.java.name),
        )
            .daemon(false)
            .processNameSuffix("diagnostics")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)

        val connected = CompletableDeferred<IDiagnosticLogService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val service = binder?.let(IDiagnosticLogService.Stub::asInterface)
                if (service != null) {
                    connected.complete(service)
                } else {
                    connected.completeExceptionally(IllegalStateException("Null diagnostic binder"))
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                if (!connected.isCompleted) {
                    connected.completeExceptionally(IllegalStateException("Diagnostic service disconnected"))
                }
            }
        }

        Shizuku.bindUserService(args, connection)
        try {
            val service = withTimeoutOrNull(BIND_TIMEOUT_MS) { connected.await() }
                ?: throw IllegalStateException("Bind diagnostic UserService timed out")
            return block(service)
        } finally {
            runCatching { Shizuku.unbindUserService(args, connection, true) }
                .onFailure { Log.w(TAG, "Failed to unbind diagnostic UserService", it) }
        }
    }
}
