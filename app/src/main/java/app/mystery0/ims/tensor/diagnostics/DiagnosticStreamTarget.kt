package app.mystery0.ims.tensor.diagnostics

/** 仅允许固定只读诊断项；绝不接受任意命令字符串或外部参数拼接。 */
enum class DiagnosticStreamTarget(
    val id: Int,
    val fileName: String,
    val command: List<String>,
    val timeoutMs: Long,
    val maxBytes: Int,
) {
    SYSTEM_RADIO_LOGCAT(
        id = 1,
        fileName = "system_radio_logcat.txt",
        command = listOf("logcat", "-b", "main,system,radio", "-d", "-v", "threadtime", "-t", "5000"),
        timeoutMs = 8_000L,
        maxBytes = 4 * 1024 * 1024,
    ),
    DUMPSYS_CARRIER_CONFIG(
        id = 2,
        fileName = "dumpsys_carrier_config.txt",
        command = listOf("dumpsys", "carrier_config"),
        timeoutMs = 5_000L,
        maxBytes = 4 * 1024 * 1024,
    ),
    DUMPSYS_PHONE(
        id = 3,
        fileName = "dumpsys_phone.txt",
        command = listOf("dumpsys", "phone"),
        timeoutMs = 5_000L,
        maxBytes = 4 * 1024 * 1024,
    ),
    DUMPSYS_ISUB(
        id = 4,
        fileName = "dumpsys_isub.txt",
        command = listOf("dumpsys", "isub"),
        timeoutMs = 5_000L,
        maxBytes = 2 * 1024 * 1024,
    ),
    DUMPSYS_TELEPHONY_REGISTRY(
        id = 5,
        fileName = "dumpsys_telephony_registry.txt",
        command = listOf("dumpsys", "telephony.registry"),
        timeoutMs = 5_000L,
        maxBytes = 2 * 1024 * 1024,
    );

    companion object {
        fun fromId(id: Int): DiagnosticStreamTarget? = entries.firstOrNull { it.id == id }
    }
}
