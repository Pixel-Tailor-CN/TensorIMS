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

    // 四段版本号与 IPv4 外形相同，只在明确的基带字段中保留纯数字版本。
    private const val BASEBAND_VERSION = """[0-9]{1,3}(?:\.[0-9]{1,3}){3}"""
    internal val numericBaseband = Regex(BASEBAND_VERSION)
    private val ipv4Regex = Regex(
        """(?i)(?<![\w.-])(?:gsm\.version\.)?baseband\s*[:=]\s*$BASEBAND_VERSION(?=$|[\s,;}\]])|""" +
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

    private val bareDomain = Regex("""(?i)@ims\.[a-z0-9.-]+""")
    private val credentials = Regex(
        """(?i)\b(?:proxy-)?authorization["']?\s*[:=].*|\b(?:bearer\s+|api[_-]?key["']?\s*[:=]\s*).+|\bsk-[a-z0-9_-]{16,}""",
    )
    private val networkId = Regex(
        """(?i)\b(?:m?b?ssid)["']?\s*[:=].*|(?<![\da-f])(?:[\da-f]{2}[:-]){5}[\da-f]{2}(?![\da-f])""",
    )
    private val subscription = Regex("""(?i)\bm?sub(?:scription)?id["']?\s*[:=]\s*["']?-?\d+""")
    // 路径和整段 APN 记录直接隐藏，配置键仅在赋值、getprop 或 XML 值前隐藏行尾。
    private val privateTail = Regex(
        """(?i)(?:apnsetting|persistent_volte_|privilege_operations|apn_ipv6_).*""",
    )
    private val privateKeyTail = Regex(
        """(?i)(\b(?:carrier_name_string|(?:ims\.)?ims_user_agent(?:_string)?|user-agent|modified apns|build[ .]fingerprint)\b(?:["'\]]?\s*[:=]\s*|["']\s*>)).*""",
    )
    private const val FIELD_VALUE = """(?:"(?:\\.|[^"\\]++)*+"|'(?:\\.|[^'\\]++)*+'|["']?[^\s,;}\]"']++)"""
    private val privateFields = Regex(
        """(?i)(\b(?:identity(?:digest)?|m?apn|username|nonce)["']?\s*[:=]\s*)$FIELD_VALUE""",
    )
    // 未加引号的名称可能包含空格（如 China Mobile），遇到下一个键值对即停止。
    private val privateNames = Regex(
        """(?i)(\bm?(?:carrier|display|apn)name["']?\s*[:=]\s*)(?:[^\s,;}\]"']++(?:[ \t]++(?![\w.-]+\s*[:=])[^\s,;}\]"':=]++)*+|$FIELD_VALUE)""",
    )
    private val digestStart = Regex("""(?i)\bdigest\s+""")
    private val digestParameter = Regex("""(?i)(username|realm|nonce|uri|response|algorithm|cnonce|opaque|qop|nc|auts)(\s*=\s*)$FIELD_VALUE""")
    private val digestSeparator = Regex("""(?:\s*,\s*|\s+)""")

    /** 只识别连续的 Digest 参数，普通 RIL 和 SIP 响应码不属于鉴权数据。 */
    private fun redactDigest(line: String, onMask: () -> Unit): String {
        val start = digestStart.find(line) ?: return line
        return buildString {
            var offset = 0
            var marker: MatchResult? = start
            while (marker != null) {
                val begin = marker.range.last + 1
                append(line, offset, begin)
                offset = begin
                while (true) {
                    val field = digestParameter.matchAt(line, offset) ?: break
                    append(field.groupValues[1]).append(field.groupValues[2]).append("<REDACTED_PRIVATE>")
                    onMask()
                    offset = field.range.last + 1
                    val separator = digestSeparator.matchAt(line, offset) ?: break
                    append(separator.value)
                    offset = separator.range.last + 1
                }
                marker = digestStart.find(line, offset)
            }
            append(line, offset, line.length)
        }
    }

    private val plainPhone = Regex("""(?<!\d)(?:86[- ]?)?1[3-9]\d{9}(?!\d)""")
    private val longNumber = Regex("""(?<!\d)\d{14,}(?!\d)|(?i)\b[0-9a-f]{64}\b""")
    private val strictSip = Regex("""(?i)(?<=sip:)\+?\d{5,}(?=[;>\s]|$)""")
    private val strictCard = Regex("""(?i)\b(?:m?iccid|simSerialNumber|cardId|m?cardString)["']?\s*[=:]\s*["']?[a-f0-9*]{6,}|(?<!\d)\d{19,20}(?!\d)""")

    fun redactLine(line: String, strictAiMode: Boolean = false): Result {
        var count = 0
        var current = line
        fun mask(pattern: Regex, replacement: String) {
            current = pattern.replace(current) {
                count++
                replacement
            }
        }
        if (strictAiMode) {
            mask(strictSip, "<REDACTED_USER>")
            mask(subscription, "subId=<PRIVATE>")
            mask(strictCard, "<REDACTED_ICCID>")
            mask(privateTail, "<REDACTED_PRIVATE>")
            current = redactDigest(current) { count++ }
            for (pattern in listOf(privateKeyTail, privateFields, privateNames)) {
                current = pattern.replace(current) { field ->
                    count++
                    field.groupValues[1] + "<REDACTED_PRIVATE>"
                }
            }
        }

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

        // 本地报告保留已脱敏的 IMS 域名，AI 模式不保留鉴权头的任何参数。
        current = credentials.replace(current) {
            count++
            val domain = if (strictAiMode) null else bareDomain.find(it.value)?.value
            "<REDACTED_AUTH>" + domain.orEmpty()
        }
        mask(networkId, "<REDACTED_NETWORK>")
        mask(plainPhone, "<REDACTED_PHONE>")
        if (strictAiMode) mask(longNumber, "<REDACTED_ID>")

        current = ipv4Regex.replace(current) { match ->
            // 第一分支匹配整组基带键值，第二分支才捕获待脱敏地址。
            val ip = match.groups[1]?.value
            if (ip == null || ip in safeIps) {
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
