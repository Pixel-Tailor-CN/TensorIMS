package app.mystery0.ims.tensor.diagnostics

import android.content.Context
import android.os.SystemClock
import app.mystery0.ims.tensor.BuildConfig
import app.mystery0.ims.tensor.privilege.PrivilegeRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** 编排定向 IMS 诊断采集、自动脱敏与 ZIP 打包；单项失败绝不阻断整体导出。 */
class DiagnosticsExporter(private val context: Context) {
    data class ExportResult(
        val zipFile: File,
        val items: List<DiagnosticItemRecord>,
        val totalReplacements: Int,
    )

    suspend fun export(): ExportResult = DiagnosticCaptureEngine.exclusive { exportZip() }

    private suspend fun exportZip(): ExportResult = withContext(Dispatchers.IO) {
        val startedAt = SystemClock.elapsedRealtime()
        val exportRoot = File(context.externalCacheDir ?: context.cacheDir, "diagnostics_exports")
        check(exportRoot.isDirectory || exportRoot.mkdirs())
        val privateWorkRoot = File(context.cacheDir, "diagnostics_work")
        listOfNotNull(context.cacheDir, context.externalCacheDir).forEach {
            cleanupStaleExports(it)
            cleanupStaleExports(File(it, "diagnostics_exports"))
        }

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val uniqueSuffix = UUID.randomUUID().toString().take(8)
        val workDir = File(privateWorkRoot, "${stamp}_$uniqueSuffix")
        workDir.mkdirs()
        val zipFile = File(exportRoot, "tensorims_diag_${BuildConfig.FLAVOR}_${stamp}_${uniqueSuffix.take(4)}.zip")

        try {
            val capture = DiagnosticCaptureEngine(context).capture(workDir, strictAiMode = false)
            val finalRecords = capture.items
            ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zip ->
                for (entry in finalRecords) {
                    val source = File(workDir, entry.fileName)
                    if (!source.isFile || source.length() == 0L) continue
                    zip.putNextEntry(ZipEntry(entry.fileName))
                    source.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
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

    private fun cleanupStaleExports(exportRoot: File) {
        val cutoff = System.currentTimeMillis() - STALE_EXPORT_MS
        runCatching {
            exportRoot.listFiles()
                ?.filter { it.isFile && it.name.startsWith("tensorims_diag_") && it.name.endsWith(".zip") && it.lastModified() < cutoff }
                ?.forEach { it.delete() }
        }
        // 清理历史异常退出可能遗留的未脱敏中间目录（兼容旧外部缓存目录位置）。
        runCatching {
            File(exportRoot, "diagnostics_work").listFiles()
                ?.filter { it.lastModified() < cutoff }
                ?.forEach { it.deleteRecursively() }
        }
    }

    private companion object {
        const val STALE_EXPORT_MS = 24 * 60 * 60 * 1000L
    }
}
