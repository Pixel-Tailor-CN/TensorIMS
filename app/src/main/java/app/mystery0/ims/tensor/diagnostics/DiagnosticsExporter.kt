package app.mystery0.ims.tensor.diagnostics

import android.content.Context
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import app.mystery0.ims.tensor.BuildConfig
import app.mystery0.ims.tensor.ShizukuProvider
import app.mystery0.ims.tensor.bridge.IDiagnosticStreamCallback
import app.mystery0.ims.tensor.privilege.PrivilegeRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class DiagnosticStreamOutcome(
    val status: DiagnosticItemStatus,
    val detail: String? = null,
)

/** 编排定向 IMS 诊断采集、自动脱敏与 ZIP 打包；单项失败绝不阻断整体导出。 */
class DiagnosticsExporter(private val context: Context) {
    data class ExportResult(
        val zipFile: File,
        val items: List<DiagnosticItemRecord>,
        val totalReplacements: Int,
    )

    suspend fun export(): ExportResult = withContext(Dispatchers.IO) {
        val startedAt = SystemClock.elapsedRealtime()
        val exportRoot = context.externalCacheDir ?: context.cacheDir
        // 未脱敏原始采集文件严格只落在应用内部私有 cacheDir，绝不暴露到外部缓存。
        val privateWorkRoot = File(context.cacheDir, "diagnostics_work")
        cleanupStaleExports(exportRoot, privateWorkRoot)

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val uniqueSuffix = UUID.randomUUID().toString().take(8)
        val workDir = File(privateWorkRoot, "${stamp}_$uniqueSuffix")
        workDir.mkdirs()
        val zipFile = File(exportRoot, "tensorims_diag_${BuildConfig.FLAVOR}_${stamp}_${uniqueSuffix.take(4)}.zip")
        val collectedFiles = mutableListOf<CollectedEntry>()

        try {
            // 1. 始终采集本地非特权应用状态与自身缓冲区日志。
            collectedFiles += collectAppState(workDir)
            collectedFiles += collectAppLocalLogcat(workDir)

            // 2. 条件采集特权系统/基带流和 SIM/IMS/APN 摘要。
            val streamCollected = LinkedHashMap<String, CollectedEntry>()
            val skipReason = PrivilegeRuntime.runDiagnosticSession(
                collectStreams = { streamCollector ->
                    for (target in DiagnosticStreamTarget.entries) {
                        if (target.fileName in streamCollected) continue
                        val outFile = File(workDir, target.fileName)
                        val outcome = try {
                            streamCollector(target, outFile)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Throwable) {
                            Log.w(TAG, "Stream target failed: ${target.name}", failure)
                            DiagnosticStreamOutcome(
                                DiagnosticItemStatus.FAILED,
                                failure.message ?: failure.javaClass.simpleName,
                            )
                        }
                        streamCollected[target.fileName] = CollectedEntry(
                            fileName = target.fileName,
                            file = outFile.takeIf { it.isFile && it.length() > 0 },
                            status = outcome.status,
                            maxOutputBytes = target.maxBytes,
                            detail = outcome.detail,
                        )
                    }
                },
                collectSnapshots = {
                    collectedFiles += streamCollected.values
                    collectedFiles += collectImsAndApnSummary(workDir)
                },
            )

            if (skipReason != null) {
                val detail = skipDetail(skipReason)
                DiagnosticStreamTarget.entries.forEach { target ->
                    collectedFiles += CollectedEntry(target.fileName, null, skipReason, target.maxBytes, detail)
                }
                collectedFiles += CollectedEntry("ims_apn_summary.txt", null, skipReason, 512 * 1024, detail)
            }

            // 3. 逐文件流式脱敏并写入 ZIP，最后写入 summary.txt。
            val finalRecords = mutableListOf<DiagnosticItemRecord>()
            ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zip ->
                for (entry in collectedFiles) {
                    val source = entry.file
                    if (source == null || !source.isFile || source.length() == 0L) {
                        finalRecords += DiagnosticItemRecord(
                            fileName = entry.fileName,
                            status = entry.status,
                            detail = entry.detail,
                        )
                        continue
                    }
                    zip.putNextEntry(ZipEntry(entry.fileName))
                    val writer = OutputStreamWriter(zip, Charsets.UTF_8)
                    val stats = source.inputStream().use { input ->
                        DiagnosticRedactor.redactStream(
                            input = InputStreamReader(input, Charsets.UTF_8),
                            output = writer,
                            maxOutputBytes = entry.maxOutputBytes,
                        )
                    }
                    writer.flush()
                    zip.closeEntry()

                    val effectiveStatus = when {
                        entry.status == DiagnosticItemStatus.OK && stats.truncated -> DiagnosticItemStatus.OK_TRUNCATED
                        else -> entry.status
                    }
                    finalRecords += DiagnosticItemRecord(
                        fileName = entry.fileName,
                        status = effectiveStatus,
                        bytes = stats.bytesWritten,
                        replacements = stats.replacements,
                        detail = entry.detail,
                    )
                }

                val durationMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                val backend = PrivilegeRuntime.status.value
                val backendSummary = "${backend.mode.name} / ${backend.connection.name}" +
                    (backend.errorCode?.let { " ($it)" } ?: "")
                val summaryText = DiagnosticSummary.format(
                    appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                    packageName = "${BuildConfig.APPLICATION_ID} (${BuildConfig.FLAVOR})",
                    backendSummary = backendSummary,
                    durationMs = durationMs,
                    items = finalRecords,
                )
                zip.putNextEntry(ZipEntry("summary.txt"))
                zip.write(summaryText.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }

            ExportResult(
                zipFile = zipFile,
                items = finalRecords,
                totalReplacements = finalRecords.sumOf { it.replacements },
            )
        } catch (failure: Throwable) {
            runCatching { zipFile.delete() }
            throw failure
        } finally {
            runCatching { workDir.deleteRecursively() }
        }
    }

    private fun collectAppState(workDir: File): CollectedEntry {
        val file = File(workDir, "app_state.txt")
        return try {
            val status = PrivilegeRuntime.status.value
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
            file.writeText(content, Charsets.UTF_8)
            CollectedEntry("app_state.txt", file, DiagnosticItemStatus.OK, 512 * 1024)
        } catch (failure: Throwable) {
            Log.w(TAG, "Failed to collect app state", failure)
            CollectedEntry("app_state.txt", null, DiagnosticItemStatus.FAILED, 512 * 1024, failure.message)
        }
    }

    private fun collectAppLocalLogcat(workDir: File): CollectedEntry {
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

            var truncated = false
            val buffer = ByteArray(16 * 1024)
            var remaining = maxBytes
            FileOutputStream(file).use { out ->
                started.inputStream.use { input ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        if (read > remaining) {
                            if (remaining > 0) out.write(buffer, 0, remaining)
                            truncated = true
                            started.destroyForcibly()
                            break
                        }
                        out.write(buffer, 0, read)
                        remaining -= read
                    }
                }
            }
            if (!timedOut.get() && !truncated && !started.waitFor(500, TimeUnit.MILLISECONDS)) {
                started.destroyForcibly()
                timedOut.set(true)
            }
            val status = when {
                timedOut.get() -> DiagnosticItemStatus.TIMEOUT
                truncated -> DiagnosticItemStatus.OK_TRUNCATED
                else -> DiagnosticItemStatus.OK
            }
            val detail = if (timedOut.get()) "Local logcat timed out" else null
            CollectedEntry("app_logcat.txt", file.takeIf { it.length() > 0 }, status, maxBytes, detail)
        } catch (failure: Throwable) {
            if (timedOut.get()) {
                CollectedEntry("app_logcat.txt", file.takeIf { it.length() > 0 }, DiagnosticItemStatus.TIMEOUT, maxBytes, "Local logcat timed out")
            } else {
                Log.w(TAG, "Failed to collect local app logcat", failure)
                CollectedEntry("app_logcat.txt", file.takeIf { it.length() > 0 }, DiagnosticItemStatus.FAILED, maxBytes, failure.message)
            }
        } finally {
            watchdogTask?.cancel(false)
            runCatching { process?.destroyForcibly() }
        }
    }

    private suspend fun collectImsAndApnSummary(workDir: File): CollectedEntry {
        val file = File(workDir, "ims_apn_summary.txt")
        return try {
            val simResult = ShizukuProvider.readSimInfoResult(context)
            val content = buildString {
                appendLine("=== SIM / IMS Capability / APN Summary ===")
                if (simResult.error != null) {
                    appendLine("SIM Read Error: ${simResult.error}")
                }
                appendLine("Active SIM Count: ${simResult.sims.size}")
                for (sim in simResult.sims) {
                    appendLine()
                    appendLine("--- SIM subId=${sim.subId} slot=${sim.simSlotIndex} ---")
                    appendLine("DisplayName: ${sim.displayName}")
                    appendLine("CarrierName: ${sim.carrierName}")
                    val cap = try {
                        ShizukuProvider.readImsCapabilities(context, sim.subId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Throwable) {
                        Log.w(TAG, "Failed to read capabilities for subId=${sim.subId}", failure)
                        null
                    }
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
                        if (cap.modifiedApnNames.isNotEmpty()) {
                            appendLine("Modified APNs: ${cap.modifiedApnNames.joinToString(", ")}")
                        }
                    }
                }
            }
            file.writeText(content, Charsets.UTF_8)
            val status = if (simResult.error != null && simResult.sims.isEmpty()) {
                DiagnosticItemStatus.FAILED
            } else {
                DiagnosticItemStatus.OK
            }
            CollectedEntry("ims_apn_summary.txt", file, status, 512 * 1024, simResult.error)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            Log.w(TAG, "Failed to collect IMS and APN summary", failure)
            CollectedEntry("ims_apn_summary.txt", null, DiagnosticItemStatus.FAILED, 512 * 1024, failure.message)
        }
    }

    private fun cleanupStaleExports(exportRoot: File, privateWorkRoot: File) {
        val cutoff = System.currentTimeMillis() - STALE_EXPORT_MS
        runCatching {
            exportRoot.listFiles()
                ?.filter { it.isFile && it.name.startsWith("tensorims_diag_") && it.name.endsWith(".zip") && it.lastModified() < cutoff }
                ?.forEach { it.delete() }
        }
        // 清理历史异常退出可能遗留的未脱敏中间目录（兼容旧外部缓存目录位置）。
        listOf(privateWorkRoot, File(exportRoot, "diagnostics_work")).forEach { root ->
            runCatching {
                root.listFiles()
                    ?.filter { it.lastModified() < cutoff }
                    ?.forEach { it.deleteRecursively() }
            }
        }
    }

    private fun skipDetail(status: DiagnosticItemStatus): String = when (status) {
        DiagnosticItemStatus.SKIPPED_BACKEND_NOT_READY -> "Privileged backend not ready"
        DiagnosticItemStatus.SKIPPED_RECOVERY_REQUIRED -> "Backend in recovery state"
        DiagnosticItemStatus.SKIPPED_OPERATION_IN_FLIGHT -> "Another privileged operation is in flight"
        else -> status.name
    }

    private fun readSystemProperty(key: String): String = try {
        val cls = Class.forName("android.os.SystemProperties")
        val method = cls.getMethod("get", String::class.java, String::class.java)
        (method.invoke(null, key, "") as? String).orEmpty()
    } catch (_: Throwable) {
        ""
    }

    private data class CollectedEntry(
        val fileName: String,
        val file: File?,
        val status: DiagnosticItemStatus,
        val maxOutputBytes: Int,
        val detail: String? = null,
    )

    companion object {
        private const val TAG = "DiagnosticsExporter"
        private const val STALE_EXPORT_MS = 24 * 60 * 60 * 1000L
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
            invoke: (IDiagnosticStreamCallback) -> Unit,
        ): DiagnosticStreamOutcome {
            val done = CompletableDeferred<DiagnosticStreamOutcome>()
            val writeLock = Any()
            val out = BufferedOutputStream(FileOutputStream(outputFile))
            var closed = false

            fun closeQuietly() = synchronized(writeLock) {
                if (!closed) {
                    closed = true
                    runCatching { out.flush() }
                    runCatching { out.close() }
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
                        if (!closed) {
                            runCatching { out.write(data) }
                        }
                    }
                }

                override fun onComplete(truncated: Boolean, exitCode: Int, error: String?) {
                    closeQuietly()
                    val status = when {
                        error == "TIMEOUT" -> DiagnosticItemStatus.TIMEOUT
                        error != null -> DiagnosticItemStatus.FAILED
                        truncated -> DiagnosticItemStatus.OK_TRUNCATED
                        exitCode != 0 && outputFile.length() == 0L -> DiagnosticItemStatus.FAILED
                        else -> DiagnosticItemStatus.OK
                    }
                    val detail = when {
                        error != null -> error
                        exitCode != 0 -> "exitCode=$exitCode"
                        else -> null
                    }
                    done.complete(DiagnosticStreamOutcome(status, detail))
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
