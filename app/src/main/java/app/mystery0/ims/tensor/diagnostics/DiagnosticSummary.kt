package app.mystery0.ims.tensor.diagnostics

enum class DiagnosticItemStatus {
    OK,
    OK_TRUNCATED,
    SKIPPED_BACKEND_NOT_READY,
    SKIPPED_RECOVERY_REQUIRED,
    SKIPPED_OPERATION_IN_FLIGHT,
    TIMEOUT,
    FAILED,
}

data class DiagnosticItemRecord(
    val fileName: String,
    val status: DiagnosticItemStatus,
    val bytes: Int = 0,
    val replacements: Int = 0,
    val detail: String? = null,
    val lines: Int = 0,
    val truncated: Boolean = false,
)

object DiagnosticSummary {
    fun format(
        appVersion: String,
        packageName: String,
        backendSummary: String,
        durationMs: Long,
        items: List<DiagnosticItemRecord>,
    ): String = buildString {
        appendLine("TensorIMS Diagnostic Report Summary")
        appendLine("===================================")
        appendLine("App Version: $appVersion")
        appendLine("Package: $packageName")
        appendLine("Backend: $backendSummary")
        appendLine("Duration: ${durationMs} ms")
        appendLine("Total Redactions: ${items.sumOf { it.replacements }}")
        appendLine()
        appendLine("Items:")
        items.forEach { item ->
            val line = buildString {
                append("- ")
                append(item.fileName)
                append(" | ")
                append(item.status.name)
                if (item.bytes > 0 || item.status == DiagnosticItemStatus.OK || item.status == DiagnosticItemStatus.OK_TRUNCATED) {
                    append(" | ")
                    append(item.bytes)
                    append(" B | redacted=")
                    append(item.replacements)
                }
                if (!item.detail.isNullOrBlank()) {
                    append(" | ")
                    append(item.detail)
                }
            }
            appendLine(line)
        }
    }
}
