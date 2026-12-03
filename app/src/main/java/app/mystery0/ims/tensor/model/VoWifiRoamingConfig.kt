package app.mystery0.ims.tensor.model

import android.os.Bundle

object VoWifiRoamingConfig {
    // 该 CarrierConfig 键为隐藏 API，使用字符串保持 Android 版本兼容。
    const val KEY_CARRIER_DEFAULT_WFC_IMS_ROAMING_ENABLED_BOOL =
        "carrier_default_wfc_ims_roaming_enabled_bool"

    fun putOverride(bundle: Bundle, enabled: Boolean) {
        if (enabled) {
            bundle.putBoolean(KEY_CARRIER_DEFAULT_WFC_IMS_ROAMING_ENABLED_BOOL, true)
        }
    }
}
