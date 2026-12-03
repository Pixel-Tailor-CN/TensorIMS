package app.mystery0.ims.tensor.model

import androidx.compose.runtime.Immutable
import java.util.Locale

data class ApnProtocolCandidate(
    val rowId: Long,
    val name: String,
    val apn: String,
    val type: String,
    val protocol: String,
    val roamingProtocol: String,
    val carrierEnabled: Boolean,
    val edited: Int,
)

/** 纯 Kotlin 的默认上网 APN 选定策略：仅允许启用且不含 IMS 的普通 default 数据 APN。 */
object ApnIpv6Selection {
    const val PROTOCOL_IPV4V6 = "IPV4V6"
    const val PROTOCOL_IP = "IP"

    fun normalizeProtocol(raw: String?): String =
        raw?.trim()?.uppercase(Locale.ROOT)?.ifEmpty { PROTOCOL_IP } ?: PROTOCOL_IP

    fun isDualStack(protocol: String?, roamingProtocol: String?): Boolean =
        normalizeProtocol(protocol) == PROTOCOL_IPV4V6 &&
            normalizeProtocol(roamingProtocol) == PROTOCOL_IPV4V6

    fun isSafeDefaultDataApn(candidate: ApnProtocolCandidate): Boolean {
        if (!candidate.carrierEnabled) return false
        if (ApnModificationState.isImsRelatedApn(candidate.apn, candidate.type, candidate.name)) return false
        val tokens = candidate.type.split(',')
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { it.isNotEmpty() }
        return "default" in tokens
    }

    fun selectTarget(
        preferred: ApnProtocolCandidate?,
        candidates: List<ApnProtocolCandidate>,
    ): ApnProtocolCandidate? {
        if (preferred != null && isSafeDefaultDataApn(preferred)) return preferred
        val safe = candidates.filter(::isSafeDefaultDataApn)
        return safe.firstOrNull { it.edited == 0 } ?: safe.firstOrNull()
    }
}

@Immutable
data class ApnIpv6State(
    val subId: Int,
    val rowId: Long = -1L,
    val apnName: String = "",
    val apn: String = "",
    val protocol: String = "",
    val roamingProtocol: String = "",
    val canRestore: Boolean = false,
    val originalProtocol: String? = null,
    val originalRoamingProtocol: String? = null,
    val error: String? = null,
) {
    val hasTarget: Boolean get() = rowId >= 0L && apn.isNotBlank()
    val isDualStack: Boolean get() = hasTarget && ApnIpv6Selection.isDualStack(protocol, roamingProtocol)
    val displayApnLabel: String
        get() = when {
            apnName.isNotBlank() && apn.isNotBlank() && !apnName.equals(apn, ignoreCase = true) -> "$apnName ($apn)"
            apn.isNotBlank() -> apn
            apnName.isNotBlank() -> apnName
            else -> ""
        }
}
