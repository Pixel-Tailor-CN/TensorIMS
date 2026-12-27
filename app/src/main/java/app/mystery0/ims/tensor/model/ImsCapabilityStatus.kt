package app.mystery0.ims.tensor.model

import androidx.compose.runtime.Immutable

/**
 * 系统真实上报的 IMS 注册制式（来自 ImsRegistrationAttributes.getRegistrationTechnology），
 * 不通过语音能力反推。
 */
enum class ImsRegistrationTech(val wireCode: Int) {
    UNKNOWN(-2),
    NONE(-1),
    LTE(0),
    IWLAN(1),
    CROSS_SIM(2),
    NR(3),
    THREE_G(4);

    companion object {
        fun fromWireCode(code: Int): ImsRegistrationTech =
            entries.firstOrNull { it.wireCode == code } ?: UNKNOWN
    }
}

/**
 * VoLTE 行的综合展示态：区分 LTE 实时激活、5G VoNR / Wi-Fi 承载、5G SA 待机（EPS Fallback）与真正不可用。
 */
enum class VoLteDisplayState {
    AVAILABLE,
    ACTIVE_ON_NR,
    ACTIVE_ON_WIFI,
    STANDBY_ON_5G_SA,
    UNAVAILABLE,
}

/**
 * 当前 SIM 的 APN 数据库修改状态（只读检测）：
 * - IMS_MODIFIED：存在涉及 IMS 的手动新增/修改/删除记录（常导致 IMS 无法注册，触发警示）；
 * - OTHER_MODIFIED：仅修改了普通上网 APN（例如改 IPv4/IPv6 双栈），不触发错误警示。
 */
enum class ApnModificationState(val wireCode: Int) {
    UNKNOWN(-1),
    UNMODIFIED(0),
    IMS_MODIFIED(1),
    OTHER_MODIFIED(2);

    companion object {
        fun fromWireCode(code: Int): ApnModificationState =
            entries.firstOrNull { it.wireCode == code } ?: UNKNOWN

        /** 判断一条 APN 记录是否涉及 IMS（type 含 ims 或通配符 *，或 apn/name 明确为 ims）。 */
        fun isImsRelatedApn(apn: String, type: String, name: String): Boolean {
            val typeTokens = type.split(',')
                .map { it.trim().lowercase(java.util.Locale.ROOT) }
                .filter { it.isNotEmpty() }
            if ("ims" in typeTokens || "*" in typeTokens) return true
            if (apn.trim().equals("ims", ignoreCase = true)) return true
            if (name.trim().equals("ims", ignoreCase = true)) return true
            return false
        }
    }
}

@Immutable
data class ImsCapabilityStatus(
    val isRegistered: Boolean = false,
    val registrationTech: ImsRegistrationTech = ImsRegistrationTech.UNKNOWN,
    val isVolteAvailable: Boolean = false,
    val isVoWifiAvailable: Boolean = false,
    val isVoNrAvailable: Boolean = false,
    val isVtAvailable: Boolean = false,
    val isNrNsaAvailable: Boolean = false,
    val isNrSaAvailable: Boolean = false,
    val apnState: ApnModificationState = ApnModificationState.UNKNOWN,
    val modifiedApnCount: Int = 0,
    val modifiedApnNames: List<String> = emptyList(),
    val isRegistering: Boolean = false,
    val unregisteredReasonCode: Int? = null,
    val unregisteredExtraCode: Int? = null,
) {
    val voLteDisplayState: VoLteDisplayState
        get() = when {
            isVolteAvailable -> VoLteDisplayState.AVAILABLE
            isVoNrAvailable -> VoLteDisplayState.ACTIVE_ON_NR
            isVoWifiAvailable -> VoLteDisplayState.ACTIVE_ON_WIFI
            isRegistered && (isNrSaAvailable || registrationTech == ImsRegistrationTech.NR) ->
                VoLteDisplayState.STANDBY_ON_5G_SA
            else -> VoLteDisplayState.UNAVAILABLE
        }
}
