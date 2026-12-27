package app.mystery0.ims.tensor.diagnostics

import android.content.Context
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import app.mystery0.ims.tensor.BuildConfig
import app.mystery0.ims.tensor.ShizukuProvider
import app.mystery0.ims.tensor.bridge.IDiagnosticStreamCallback
import app.mystery0.ims.tensor.model.ImsCapabilityStatus
import app.mystery0.ims.tensor.model.SimSelection
import app.mystery0.ims.tensor.model.TargetConfigSnapshot
import app.mystery0.ims.tensor.privilege.*
import app.mystery0.ims.tensor.privilege.PrivilegeRuntime
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

data class DiagnosticStreamOutcome(
    val status: DiagnosticItemStatus,
    val detail: String? = null,
    val replacements: Int = 0,
    val lines: Int = 0,
    val truncated: Boolean = false,
)

internal data class CapturedSim(
    val sim: SimSelection,
    val capability: ImsCapabilityStatus? = null,
    val config: TargetConfigSnapshot? = null,
    val capabilityStatus: DiagnosticItemStatus = DiagnosticItemStatus.FAILED,
    val configStatus: DiagnosticItemStatus = DiagnosticItemStatus.FAILED,
)

internal data class CaptureResult(
    val mode: String,
    val epoch: Long,
    val sims: List<CapturedSim>,
    val items: List<DiagnosticItemRecord>,
    val simListStatus: DiagnosticItemStatus = DiagnosticItemStatus.OK,
)

internal typealias StreamReader = suspend (DiagnosticStreamTarget, File) -> DiagnosticStreamOutcome

internal interface DiagnosticSources {
    val backend: BackendStatus
    suspend fun session(
        strictAiMode: Boolean,
        collectStreams: suspend (StreamReader) -> Unit,
        collectSnapshots: suspend () -> Unit,
    ): DiagnosticItemStatus?
    suspend fun sims(): SimReadResult<SimSelection>
    suspend fun capability(subId: Int): ImsCapabilityStatus?
    suspend fun config(subId: Int): TargetConfigSnapshot
    fun local(workDir: File, strict: Boolean): DiagnosticItemRecord
    fun logs(workDir: File, strict: Boolean): DiagnosticItemRecord
}

class DiagnosticCaptureEngine internal constructor(
    private val sources: DiagnosticSources,
    private val elapsed: () -> Long,
) {
    internal constructor(context: Context) : this(AndroidSources(context), SystemClock::elapsedRealtime)

    /** 由外层持有采集门禁，直到快照发布或 ZIP 关闭。协调器持锁期间不要另起协程。 */
    internal suspend fun capture(workDir: File, strictAiMode: Boolean): CaptureResult {
        val owner = currentCoroutineContext()
        val deadline = elapsed() + 60_000
        var backend = sources.backend
        val items = linkedMapOf<String, DiagnosticItemRecord>()
        val cards = mutableListOf<CapturedSim>()
        var simListStatus = DiagnosticItemStatus.FAILED
        fun blocked(): DiagnosticItemStatus? {
            owner.ensureActive()
            val now = sources.backend
            return when {
                now.connection == ConnectionState.RECOVERY_REQUIRED -> DiagnosticItemStatus.SKIPPED_RECOVERY_REQUIRED
                !now.isReady || now.epoch != backend.epoch -> DiagnosticItemStatus.SKIPPED_BACKEND_NOT_READY
                elapsed() >= deadline -> DiagnosticItemStatus.TIMEOUT
                else -> null
            }
        }
        val skip = sources.session(
            strictAiMode = strictAiMode,
            collectStreams = { collect ->
                backend = sources.backend
                for (target in DiagnosticStreamTarget.entries) {
                    if (target.fileName in items) continue
                    val file = File(workDir, target.fileName)
                    val outcome = blocked()?.let { DiagnosticStreamOutcome(it) }
                        ?: attempt { collect(target, file) } ?: DiagnosticStreamOutcome(DiagnosticItemStatus.FAILED)
                    items[target.fileName] = record(file, outcome)
                }
            },
            collectSnapshots = {
                val reason = blocked()
                val result = if (reason == null) attempt { sources.sims() } else null
                simListStatus = reason ?: if (result == null || result.error != null) DiagnosticItemStatus.FAILED
                    else DiagnosticItemStatus.OK
                result?.sims?.filter { it.subId >= 0 }?.sortedBy { it.simSlotIndex }?.forEach {
                    cards += CapturedSim(it)
                }
                for ((i, card) in cards.withIndex()) {
                    val stop = blocked()
                    val cap = if (stop == null) attempt { sources.capability(card.sim.subId) } else null
                    cards[i] = card.copy(capability = cap, capabilityStatus = stop ?:
                        if (cap == null) DiagnosticItemStatus.FAILED else DiagnosticItemStatus.OK)
                }
                if (strictAiMode) for ((i, card) in cards.withIndex()) {
                    val stop = blocked()
                    val config = if (stop == null) attempt { sources.config(card.sim.subId) } else null
                    cards[i] = card.copy(config = config?.takeIf { it.error == null }, configStatus = stop ?:
                        if (config == null || config.error != null) DiagnosticItemStatus.FAILED else DiagnosticItemStatus.OK)
                }
                items[SUMMARY] = DiagnosticItemRecord(SUMMARY, simListStatus)
            },
        )
        if (skip != null) {
            simListStatus = skip
            for (target in DiagnosticStreamTarget.entries) {
                items.putIfAbsent(target.fileName, DiagnosticItemRecord(target.fileName, skip))
            }
            items.putIfAbsent(SUMMARY, DiagnosticItemRecord(SUMMARY, skip))
        }
        owner.ensureActive()
        if (!strictAiMode && skip == null) {
            val text = buildString {
                appendLine("Active SIM Count: ${cards.size}")
                for ((sim, cap) in cards) {
                    appendLine("--- SIM subId=${sim.subId} slot=${sim.simSlotIndex} ---")
                    appendLine("DisplayName: ${sim.displayName}")
                    appendLine("CarrierName: ${sim.carrierName}")
                    if (cap == null) {
                        appendLine("Capabilities: unavailable")
                    } else {
                        appendLine("IMS Registered: ${cap.isRegistered}")
                        appendLine("Registration Tech: ${cap.registrationTech}")
                        appendLine("VoLTE: ${cap.isVolteAvailable} (display=${cap.voLteDisplayState})")
                        appendLine("VoWiFi: ${cap.isVoWifiAvailable}")
                        appendLine("VoNR: ${cap.isVoNrAvailable}")
                        appendLine("VT: ${cap.isVtAvailable}")
                        appendLine("NR NSA: ${cap.isNrNsaAvailable}, NR SA: ${cap.isNrSaAvailable}")
                        appendLine("APN State: ${cap.apnState} (modifiedCount=${cap.modifiedApnCount})")
                    }
                }
            }
            items[SUMMARY] = localText(File(workDir, SUMMARY), text, false).copy(status = items.getValue(SUMMARY).status)
        }
        val state = sources.local(workDir, strictAiMode)
        items[state.fileName] = state
        owner.ensureActive()
        val log = sources.logs(workDir, strictAiMode)
        items[log.fileName] = log
        return CaptureResult(backend.mode.name, backend.epoch, cards.toList(), items.values.toList(), simListStatus)
    }

    private suspend fun <T> attempt(read: suspend () -> T): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private class AndroidSources(private val context: Context) : DiagnosticSources {
        override val backend get() = PrivilegeRuntime.status.value
        override suspend fun session(
            strictAiMode: Boolean,
            collectStreams: suspend (StreamReader) -> Unit,
            collectSnapshots: suspend () -> Unit,
        ) = PrivilegeRuntime.runDiagnosticSession(strictAiMode, collectStreams = collectStreams,
            collectSnapshots = collectSnapshots)

        override suspend fun sims() = ShizukuProvider.readSimInfoResult(context)
        override suspend fun capability(subId: Int) = ShizukuProvider.readImsCapabilities(context, subId)
        override suspend fun config(subId: Int) = ShizukuProvider.readTargetConfig(context, subId)

        override fun local(workDir: File, strict: Boolean): DiagnosticItemRecord {
            val file = File(workDir, "app_state.txt")
            return try {
                val status = PrivilegeRuntime.status.value
                if (strict) return localText(file, "Mode: ${status.mode}\nConnection: ${status.connection}\n", true)
                val autoRestorePrefs = context.getSharedPreferences("auto_restore", Context.MODE_PRIVATE)
                val backendPrefs = context.getSharedPreferences("privilege_backend", Context.MODE_PRIVATE)
                val appSettingsPrefs = context.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
                val content = buildString {
                    appendLine("=== App Info ===")
                    appendLine("App Version: ${BuildConfig.VERSION_NAME} (code=${BuildConfig.VERSION_CODE})")
                    appendLine("Application ID: ${BuildConfig.APPLICATION_ID} (flavor=${BuildConfig.FLAVOR}, debug=${BuildConfig.DEBUG})")
                    appendLine()
                    appendLine("=== Device Info ===")
                    appendLine("Manufacturer: ${Build.MANUFACTURER}")
                    appendLine("Model: ${Build.MODEL}")
                    appendLine("Device: ${Build.DEVICE}")
                    appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    appendLine("Build Display: ${Build.DISPLAY}")
                    appendLine("Build Fingerprint: ${Build.FINGERPRINT}")
                    appendLine("Security Patch: ${Build.VERSION.SECURITY_PATCH}")
                    appendLine()
                    appendLine("=== Key System Properties ===")
                    KEY_SYSTEM_PROPERTIES.forEach { key ->
                        val value = readSystemProperty(key)
                        if (value.isNotEmpty()) appendLine("$key=$value")
                    }
                    appendLine()
                    appendLine("=== Backend & Recovery State ===")
                    appendLine("Mode: ${status.mode}")
                    appendLine("Connection: ${status.connection}")
                    appendLine("Epoch: ${status.epoch}")
                    appendLine("Runtime UID: ${status.runtimeUid}")
                    appendLine("Backend Version: ${status.version}")
                    appendLine("Error Code: ${status.errorCode}")
                    appendLine("Message: ${status.message}")
                    appendLine("Auto Restore Paused: ${status.automaticRestorePaused}")
                    status.recovery?.let { rec ->
                        appendLine("Recovery Reason: ${rec.reason}")
                        appendLine("Recovery Operation: ${rec.operation}")
                        appendLine("Recovery Step: ${rec.step}")
                        appendLine("Recovery Connection Error: ${rec.connectionError}")
                    }
                    appendLine("Chosen Mode Pref: ${backendPrefs.getString("chosen_mode", null)}")
                    appendLine("Auto Restore Enabled: ${autoRestorePrefs.getBoolean("enabled", false)}")
                    appendLine("Embedded Auto Start: ${appSettingsPrefs.getBoolean("embedded_auto_start", false)}")
                    appendLine("Embedded Idle Stop: ${appSettingsPrefs.getBoolean("embedded_idle_stop", false)} (${appSettingsPrefs.getInt("embedded_idle_minutes", 2)} min)")
                    val journalDir = File(context.noBackupFilesDir, "privilege_operations")
                    val journalFiles = journalDir.listFiles()?.map { "${it.name}(${it.length()}B)" }.orEmpty()
                    appendLine("Journal Files: ${if (journalFiles.isEmpty()) "none" else journalFiles.joinToString(", ")}")
                    val volteBackups = context.noBackupFilesDir.listFiles()
                        ?.filter { it.name.startsWith("persistent_volte_") }
                        ?.map { it.name }
                        .orEmpty()
                    appendLine("Persistent VoLTE Backups: ${if (volteBackups.isEmpty()) "none" else volteBackups.joinToString(", ")}")
                }
                localText(file, content, strict)
            } catch (_: Exception) {
                DiagnosticItemRecord(file.name, DiagnosticItemStatus.FAILED)
            }
        }

        override fun logs(workDir: File, strict: Boolean): DiagnosticItemRecord {
            val file = File(workDir, "app_logcat.txt")
            val maxBytes = 2 * 1024 * 1024
            var process: Process? = null
            val timedOut = AtomicBoolean(false)
            var watchdogTask: java.util.concurrent.ScheduledFuture<*>? = null
            return try {
                val started = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "3000")
                    .redirectErrorStream(true)
                    .start()
                process = started
                watchdogTask = localWatchdog.schedule({
                    timedOut.set(true)
                    runCatching { started.destroyForcibly() }
                }, 5_000L, TimeUnit.MILLISECONDS)

                val buffer = ByteArray(16 * 1024)
                file.outputStream().buffered().use { out ->
                    val sink = RedactedLineSink(out, maxBytes, strict)
                    started.inputStream.use { input ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            sink.write(buffer, read)
                        }
                    }
                    if (!started.waitFor(500, TimeUnit.MILLISECONDS)) timedOut.set(true)
                    sink.finish(!timedOut.get())
                    val status = when {
                        timedOut.get() -> DiagnosticItemStatus.TIMEOUT
                        started.exitValue() != 0 -> DiagnosticItemStatus.FAILED
                        sink.truncated -> DiagnosticItemStatus.OK_TRUNCATED
                        else -> DiagnosticItemStatus.OK
                    }
                    record(file, DiagnosticStreamOutcome(status, replacements = sink.replacements,
                        lines = sink.lines, truncated = sink.truncated))
                }
            } catch (_: Exception) {
                DiagnosticItemRecord(file.name, if (timedOut.get()) DiagnosticItemStatus.TIMEOUT else DiagnosticItemStatus.FAILED)
            } finally {
                watchdogTask?.cancel(false)
                runCatching { process?.destroyForcibly() }
            }
        }

        // 本地 ZIP 所需的基带与系统属性没有统一公开 API，反射不可用时省略该项。
        private fun readSystemProperty(key: String): String = try {
            val cls = Class.forName("android.os.SystemProperties")
            val method = cls.getMethod("get", String::class.java, String::class.java)
            (method.invoke(null, key, "") as? String).orEmpty()
        } catch (_: Throwable) {
            ""
        }

    }

    companion object {
        private fun record(file: File, outcome: DiagnosticStreamOutcome) = DiagnosticItemRecord(
            file.name, outcome.status, file.length().toInt(), outcome.replacements,
            outcome.detail?.let { DiagnosticRedactor.redactLine(it).text }, outcome.lines, outcome.truncated,
        )

        private fun localText(file: File, text: String, strict: Boolean): DiagnosticItemRecord =
            file.outputStream().buffered().use { out ->
                val sink = RedactedLineSink(out, 512 * 1024, strict)
                sink.write(text.toByteArray())
                sink.finish(true)
                record(file, DiagnosticStreamOutcome(if (sink.truncated) DiagnosticItemStatus.OK_TRUNCATED else DiagnosticItemStatus.OK,
                    replacements = sink.replacements, lines = sink.lines, truncated = sink.truncated))
            }

        private const val SUMMARY = "ims_apn_summary.txt"
        private const val TAG = "DiagnosticCapture"
        private val active = MutableStateFlow(false)
        val busy = active.asStateFlow()

        internal suspend fun <T> exclusive(block: suspend () -> T): T {
            check(active.compareAndSet(false, true)) { "Diagnostic capture busy" }
            return try {
                block()
            } finally {
                active.value = false
            }
        }

        private val localWatchdog = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "tensorims-local-diag-watchdog").apply { isDaemon = true }
        }

        private val KEY_SYSTEM_PROPERTIES = listOf(
            "gsm.version.baseband",
            "gsm.version.ril-impl",
            "gsm.sim.operator.numeric",
            "gsm.operator.numeric",
            "gsm.network.type",
            "ro.carrier",
            "ro.product.model",
            "ro.build.type",
            "persist.dbg.ims_volte_enable",
            "persist.dbg.volte_avail_ovr",
            "persist.dbg.vt_avail_ovr",
            "persist.dbg.wfc_avail_ovr",
            "persist.dbg.allow_ims_off",
        )

        /** 接收跨进程分块流并写入本地临时文件；挂 DeathRecipient 与超时兜底防止远端异常时永久阻塞。 */
        suspend fun collectStreamToFile(
            binder: IBinder,
            target: DiagnosticStreamTarget,
            outputFile: File,
            strictAiMode: Boolean,
            invoke: (IDiagnosticStreamCallback) -> Unit,
        ): DiagnosticStreamOutcome {
            val done = CompletableDeferred<DiagnosticStreamOutcome>()
            val writeLock = Any()
            val out = BufferedOutputStream(FileOutputStream(outputFile))
            val sink = RedactedLineSink(out, target.maxBytes, strictAiMode, target == DiagnosticStreamTarget.RADIO_LOGCAT)
            var failed = false
            var closed = false

            fun closeQuietly(complete: Boolean = false) = synchronized(writeLock) {
                if (!closed) {
                    closed = true
                    runCatching { out.use { sink.finish(complete) } }.onFailure { failed = true }
                }
            }

            val death = IBinder.DeathRecipient {
                closeQuietly()
                done.complete(DiagnosticStreamOutcome(DiagnosticItemStatus.FAILED, "Diagnostic service died"))
            }
            val callback = object : IDiagnosticStreamCallback.Stub() {
                override fun onChunk(data: ByteArray?) {
                    if (data == null || data.isEmpty()) return
                    synchronized(writeLock) {
                        if (!closed && !failed) {
                            runCatching { sink.write(data) }.onFailure { failed = true }
                        }
                    }
                }

                override fun onComplete(truncated: Boolean, exitCode: Int, error: String?) {
                    closeQuietly(!truncated && error == null && exitCode == 0)
                    val status = when {
                        error == "TIMEOUT" -> DiagnosticItemStatus.TIMEOUT
                        failed || error != null -> DiagnosticItemStatus.FAILED
                        truncated || sink.truncated -> DiagnosticItemStatus.OK_TRUNCATED
                        exitCode != 0 && outputFile.length() == 0L -> DiagnosticItemStatus.FAILED
                        else -> DiagnosticItemStatus.OK
                    }
                    val detail = when {
                        error != null -> error
                        exitCode != 0 -> "exitCode=$exitCode"
                        else -> null
                    }
                    done.complete(DiagnosticStreamOutcome(status, detail, sink.replacements, sink.lines, truncated || sink.truncated))
                }
            }

            try {
                binder.linkToDeath(death, 0)
                invoke(callback)
                return withTimeoutOrNull(target.timeoutMs + 2_000L) { done.await() }
                    ?: DiagnosticStreamOutcome(DiagnosticItemStatus.TIMEOUT, "Client stream wait timed out")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                Log.w(TAG, "Stream invocation failed: target=${target.name}", failure)
                return DiagnosticStreamOutcome(
                    DiagnosticItemStatus.FAILED,
                    failure.message ?: failure.javaClass.simpleName,
                )
            } finally {
                closeQuietly()
                runCatching { binder.unlinkToDeath(death, 0) }
            }
        }
    }
}
