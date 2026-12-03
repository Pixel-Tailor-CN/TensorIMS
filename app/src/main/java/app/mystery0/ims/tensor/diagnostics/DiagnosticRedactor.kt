package app.mystery0.ims.tensor.diagnostics

import java.io.BufferedReader
import java.io.Reader
import java.io.Writer

/** 面向 IMS 诊断报告的逐行自动脱敏器，保留 MCC/MNC、错误码和 CarrierConfig 键。 */
object DiagnosticRedactor {
    private const val TRUNCATED_MARKER = "\n[TRUNCATED]\n"

    data class Result(val text: String, val replacements: Int)

    data class StreamStats(val bytesWritten: Int, val replacements: Int, val truncated: Boolean)

    // 保留 MCC+MNC 前 5 位的 IMSI 类字段。
    private val imsiKeyRegex = Regex(
        """(?i)\b(imsi|mImsi|subscriberId|mSubscriberId)(\s*[=:]\s*["']?)([0-9]{6,20})(["']?)""",
    )

    // 保留发卡行前缀前 6 位的 ICCID / SIM 卡号类字段。
    private val iccidKeyRegex = Regex(
        """(?i)\b(iccid|mIccId|simSerialNumber|cardId|cardString|mCardString)(\s*[=:]\s*["']?)([0-9A-Fa-f]{7,24})(["']?)""",
    )

    // 其余个人身份、号码与精确基站定位字段整体替换（兼容旧版 Android 明文 numberFromCarrier/Ims/Ts43）。
    private val fullRedactKeyRegex = Regex(
        """(?i)\b(imei|mImei|imeiSv|mImeiSv|meid|mMeid|esn|mEsn|deviceId|phoneNumber|line1Number|mLine1Number|msisdn|mMsisdn|mdn|mNumber|numberFromCarrier|numberFromIms|numberFromTs43|eid|mEid|gid1|mGid1|nai|impu|impi|latitude|mLatitude|longitude|mLongitude|mCi|mCid|mLac|mPci|mTac|mNci)(\s*[=:]\s*["']?)([^\s,;}\]"']{1,64})(["']?)""",
    )

    // SubscriptionInfo.toString() 中的 number= 字段；仅匹配电话号码形态避免误伤普通计数字段。
    private val phoneNumberFieldRegex = Regex(
        """(?i)\b(number)(\s*[=:]\s*["']?)(\+?[0-9][0-9-]{5,20})(["']?)""",
    )

    // SIP URI 仅脱敏 @ 之前的用户标识，保留运营商 IMS 域名便于排查注册域。
    private val sipUriRegex = Regex(
        """(?i)\b(sips?:)([^@\s,;>]+)@([A-Za-z0-9.-]+)""",
    )

    // 裸 IMS IMPI（如 Authorization Digest username="460...@ims..."），保留域名。
    private val bareImpiRegex = Regex(
        """(?i)(?<![A-Za-z0-9_:])([0-9]{10,20})@(ims\.[A-Za-z0-9.-]+)""",
    )

    // tel: URI（如 P-Associated-URI 中的 <tel:138...>）。
    private val telUriRegex = Regex(
        """(?i)\b(tel:)(\+?[0-9][0-9-]{4,20})""",
    )

    // 内置服务与电脑启动器命令行参数（避免在 adbd 日志中暴露一次性挑战值或启动令牌）。
    private val embeddedLaunchRegex = Regex(
        """\b(EmbeddedServerMain|ComputerBootstrapMain)\b.*""",
    )

    // 非回环/非全零 IPv4 地址；前后边界排除版本号（如 4.0.5.r258）与构建号。
    private val ipv4Regex = Regex(
        """(?<![0-9A-Za-z._-])((?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)(?:\.(?:25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)){3})(?![0-9A-Za-z.])""",
    )

    // 标准与压缩形式 IPv6 地址（至少 3 个冒号或含双冒号且带十六进制段，不误伤 HH:mm:ss 时间戳）。
    private val ipv6Regex = Regex(
        """(?<![0-9A-Fa-f:])((?:[0-9A-Fa-f]{1,4}:){3,7}[0-9A-Fa-f]{0,4}|(?:[0-9A-Fa-f]{1,4}:){1,6}:[0-9A-Fa-f:]{1,30}|::[0-9A-Fa-f:]{1,30})(?![0-9A-Fa-f:])""",
    )

    // 独立出现的 32 位 eUICC EID。
    private val standaloneEidRegex = Regex(
        """(?<![0-9A-Za-z])(890[0-9]{29})(?!\d)""",
    )

    // 独立出现的 19-20 位纯数字 ICCID（不匹配已脱敏前缀）。
    private val standaloneIccidRegex = Regex(
        """(?<![0-9A-Za-z])(89[0-9]{17,18})(?!\d)""",
    )

    // 独立出现的带国际区号中国大陆手机号。
    private val chinaPhoneRegex = Regex(
        """(?<![0-9A-Za-z])\+86[- ]?1[3-9]\d{9}(?!\d)""",
    )

    private val ignorableValues = setOf("null", "none", "unknown", "unavailable", "<redacted>", "***")
    private val safeIps = setOf("127.0.0.1", "0.0.0.0", "::1", "::")

    fun redactLine(line: String): Result {
        var count = 0
        var current = line

        current = embeddedLaunchRegex.replace(current) { match ->
            count++
            "${match.groupValues[1]} <REDACTED_ARGS>"
        }

        current = sipUriRegex.replace(current) { match ->
            val scheme = match.groupValues[1]
            val user = match.groupValues[2]
            val host = match.groupValues[3]
            if (user.equals("<REDACTED_USER>", ignoreCase = true)) {
                match.value
            } else {
                count++
                "$scheme<REDACTED_USER>@$host"
            }
        }

        current = bareImpiRegex.replace(current) { match ->
            val host = match.groupValues[2]
            count++
            "<REDACTED_USER>@$host"
        }

        current = telUriRegex.replace(current) { match ->
            val scheme = match.groupValues[1]
            count++
            "$scheme<REDACTED_PHONE>"
        }

        current = imsiKeyRegex.replace(current) { match ->
            val key = match.groupValues[1]
            val sep = match.groupValues[2]
            val value = match.groupValues[3]
            val tail = match.groupValues[4]
            count++
            "$key$sep${value.take(5)}***$tail"
        }

        current = iccidKeyRegex.replace(current) { match ->
            val key = match.groupValues[1]
            val sep = match.groupValues[2]
            val value = match.groupValues[3]
            val tail = match.groupValues[4]
            count++
            "$key$sep${value.take(6)}***$tail"
        }

        current = fullRedactKeyRegex.replace(current) { match ->
            val key = match.groupValues[1]
            val sep = match.groupValues[2]
            val value = match.groupValues[3]
            val tail = match.groupValues[4]
            if (isAlreadySafeOrRedacted(value)) {
                match.value
            } else {
                count++
                "$key$sep<REDACTED>$tail"
            }
        }

        current = phoneNumberFieldRegex.replace(current) { match ->
            val key = match.groupValues[1]
            val sep = match.groupValues[2]
            val tail = match.groupValues[4]
            count++
            "$key$sep<REDACTED>$tail"
        }

        current = standaloneEidRegex.replace(current) {
            count++
            "<REDACTED_EID>"
        }

        current = standaloneIccidRegex.replace(current) { match ->
            val value = match.groupValues[1]
            count++
            "${value.take(6)}***"
        }

        current = chinaPhoneRegex.replace(current) {
            count++
            "<REDACTED_PHONE>"
        }

        current = ipv4Regex.replace(current) { match ->
            val ip = match.groupValues[1]
            if (ip in safeIps) {
                match.value
            } else {
                count++
                "<REDACTED_IP>"
            }
        }

        current = ipv6Regex.replace(current) { match ->
            val ip = match.groupValues[1]
            if (ip.lowercase() in safeIps || ip.all { it == ':' }) {
                match.value
            } else {
                count++
                "<REDACTED_IP>"
            }
        }

        return Result(current, count)
    }

    private fun isAlreadySafeOrRedacted(value: String): Boolean {
        val lower = value.lowercase()
        return lower in ignorableValues ||
            lower.startsWith("<redacted") ||
            lower.startsWith("[*") ||
            lower.contains("***")
    }

    fun redactStream(
        input: Reader,
        output: Writer,
        maxOutputBytes: Int = 4 * 1024 * 1024,
    ): StreamStats {
        val reader = input as? BufferedReader ?: BufferedReader(input)
        var bytesWritten = 0
        var totalReplacements = 0
        var truncated = false
        var firstLine = true

        while (true) {
            val rawLine = reader.readLine() ?: break
            val redacted = redactLine(rawLine)
            val piece = if (firstLine) redacted.text else "\n${redacted.text}"
            val pieceBytes = piece.toByteArray(Charsets.UTF_8).size
            if (bytesWritten + pieceBytes > maxOutputBytes) {
                truncated = true
                break
            }
            output.write(piece)
            bytesWritten += pieceBytes
            totalReplacements += redacted.replacements
            firstLine = false
        }

        if (truncated) {
            output.write(TRUNCATED_MARKER)
            bytesWritten += TRUNCATED_MARKER.toByteArray(Charsets.UTF_8).size
        }
        output.flush()
        return StreamStats(bytesWritten, totalReplacements, truncated)
    }
}
