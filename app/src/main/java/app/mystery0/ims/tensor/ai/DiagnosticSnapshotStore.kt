package app.mystery0.ims.tensor.ai

import android.content.Context
import android.os.Build
import android.os.SystemClock
import app.mystery0.ims.tensor.diagnostics.DiagnosticCaptureEngine
import app.mystery0.ims.tensor.diagnostics.DiagnosticItemStatus
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

internal const val SESSION_TTL = 24 * 60 * 60 * 1000L

internal class DiagnosticSnapshot(
    val directory: File,
    val manifest: SnapshotManifest,
    val policy: AiDataPolicy,
) {
    val overview get() = manifest.overview
    val id get() = overview.snapshotId
}

/** 所有目录操作由会话互斥锁串行化。冷启动不从磁盘恢复任何聊天或卡身份。 */
internal class DiagnosticSnapshotStore(
    private val root: File,
    private val clock: () -> Long,
    private val elapsed: () -> Long,
    private val deviceInfo: () -> Map<String, String>,
    private val fingerprint: String,
    private val collect: suspend (File) -> app.mystery0.ims.tensor.diagnostics.CaptureResult,
) {
    constructor(context: Context) : this(
        File(context.cacheDir, "ai_diag_session"), System::currentTimeMillis, SystemClock::elapsedRealtime,
        { mapOf("model" to Build.MODEL, "android" to Build.VERSION.RELEASE,
            "patch" to Build.VERSION.SECURITY_PATCH, "baseband" to Build.getRadioVersion().orEmpty()) },
        Build.FINGERPRINT, { DiagnosticCaptureEngine(context).capture(it, strictAiMode = true) },
    )
    @Volatile var currentSnapshot: DiagnosticSnapshot? = null
        private set
    @Volatile var previousSnapshot: DiagnosticSnapshot? = null
        private set

    init {
        clear()
    }

    fun clear() {
        currentSnapshot = null
        previousSnapshot = null
        if (root.exists()) check(root.deleteRecursively())
    }

    fun expire(now: Long) {
        if (currentSnapshot?.let { now - it.overview.startedAt >= SESSION_TTL } == true) clear()
        if (previousSnapshot?.let { now - it.overview.startedAt >= SESSION_TTL } == true) {
            previousSnapshot?.directory?.deleteRecursively()
            previousSnapshot = null
        }
    }

    suspend fun capture(): DiagnosticSnapshot = DiagnosticCaptureEngine.exclusive {
        val start = clock()
        val startTick = elapsed()
        val id = UUID.randomUUID().toString()
        val work = File(root, "tmp_$id")
        val published = File(root, id)
        check(work.mkdirs())
        try {
            val data = collect(work)
            check(data.items.any { it.status == DiagnosticItemStatus.OK || it.status == DiagnosticItemStatus.OK_TRUNCATED })
            val policy = AiDataPolicy(data, fingerprint)
            val sources = data.items.filterNot { it.fileName == "ims_apn_summary.txt" }.associate {
                val file = File(work, it.fileName)
                val lines = if (file.isFile) file.useLines { seq -> seq.count() } else 0
                val direction = when {
                    !it.truncated -> "NONE"
                    it.fileName == "radio_logcat.txt" -> "HEAD"
                    else -> "TAIL"
                }
                it.fileName.removeSuffix(".txt") to SourceInfo(it.status.name, lines, direction)
            }
            val device = deviceInfo()
            val overview = SnapshotOverview(id, start, clock(), elapsed() - startTick,
                data.mode, device.mapValues { (key, value) -> policy.outboundField(key, value) }, sources,
                policy.cards.map { (alias, card) -> policy.overview(alias, card) },
                simListStatus = data.simListStatus.name)
            val manifest = SnapshotManifest(overview, data.epoch, policy.cards.mapValues { policy.config(it.value) })
            File(work, "manifest.json").outputStream().use {
                it.write(Json.encodeToString(manifest).toByteArray())
                it.fd.sync()
            }
            currentCoroutineContext().ensureActive()
            Files.move(work.toPath(), published.toPath(), StandardCopyOption.ATOMIC_MOVE)
            val obsolete = previousSnapshot
            previousSnapshot = currentSnapshot
            DiagnosticSnapshot(published, manifest, policy).also {
                currentSnapshot = it
                obsolete?.directory?.deleteRecursively()
            }
        } finally {
            if (work.exists()) work.deleteRecursively()
        }
    }
}
