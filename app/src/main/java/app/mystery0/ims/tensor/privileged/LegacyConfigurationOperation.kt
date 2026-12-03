package app.mystery0.ims.tensor.privileged

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.os.SystemClock
import android.telephony.CarrierConfigManager
import android.telephony.SubscriptionManager
import android.util.Log
import app.mystery0.ims.tensor.bridge.BridgeProtocol
import app.mystery0.ims.tensor.bridge.CarrierBatchAdapter
import app.mystery0.ims.tensor.bridge.CarrierBatchRunner
import app.mystery0.ims.tensor.bridge.CarrierReadbackMismatchException
import app.mystery0.ims.tensor.bridge.CarrierResetCompletionPolicy
import app.mystery0.ims.tensor.bridge.CarrierVerification
import app.mystery0.ims.tensor.bridge.CarrierWriteFailurePolicy
import app.mystery0.ims.tensor.bridge.CarrierWriteProgress
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.model.TargetConfigMapper

/** 主路径与 Broker 共用逐卡写入/回读；旧历史 false 不生成新关闭值。 */
@Suppress("DEPRECATION")
// 仅由成功建立本次 shell 权限委托的路径调用；统一边界捕获撤权后的 SecurityException。
@SuppressLint("MissingPermission")
internal fun SessionInstrumentation.applyLegacyConfiguration(arguments: Bundle) {
    val result = Bundle()
    val resetRequested = arguments.getBoolean(ImsModifier.BUNDLE_RESET, false)
    val progress = CarrierWriteProgress()
    val observed = Bundle()
    var verified = emptySet<Int>()
    var unverifiedResetIds = emptySet<Int>()
    var completedReset = false
    val failure = runWithShellPermissionDelegation("LegacyConfiguration") {
        val selected = arguments.getInt(ImsModifier.BUNDLE_SELECT_SIM_ID, -1)
        val reset = arguments.getBoolean(ImsModifier.BUNDLE_RESET, false)
        val expected = arguments.keySet().filterNot {
            it == ImsModifier.BUNDLE_SELECT_SIM_ID || it == ImsModifier.BUNDLE_RESET
        }.associateWith { requireNotNull(arguments.get(it)) }
        val targets = if (selected >= 0) listOf(selected) else
            context.getSystemService(SubscriptionManager::class.java).activeSubscriptionInfoList.orEmpty().map { it.subscriptionId }
        require(targets.isNotEmpty()) { "No active SIM available" }
        val identities = targets.associateWith { requireExpectedIdentity(it) }
        val readers = targets.associateWith { TargetConfigurationReader(context, it) }
        val beforeRaws = mutableMapOf<Int, Map<String, Any>>()
        Log.i(
            "LegacyConfiguration",
            "Legacy apply start: reset=$reset, targets=$targets, keys=${expected.keys.joinToString(",")}",
        )
        val values = if (reset) null else carrierValues(expected)
        val adapter = object : CarrierBatchAdapter {
            override fun identity(subId: Int) = readers.getValue(subId).identity()
            override fun alreadyMatches(subId: Int): Boolean {
                val raw = readers.getValue(subId).raw()
                beforeRaws[subId] = raw
                return TargetConfigMapper.matches(raw, expected)
            }
            override fun write(subId: Int) = invokeCarrierOverride(readers.getValue(subId).manager, subId, values)
            override fun verify(subId: Int, resetting: Boolean): CarrierVerification {
                val reader = readers.getValue(subId)
                if (resetting) {
                    observed.putBundle(subId.toString(), TargetConfigurationReader.encode(reader.snapshot()))
                    // 合并后配置没有覆盖来源信息；不能从 framework 默认或任意一次回读推断覆盖已删除。
                    return CarrierVerification.UNPROVABLE
                }
                if (!TargetConfigMapper.matches(reader.raw(), expected)) return CarrierVerification.NOT_YET
                // 最终交付的快照本身必须核对目标，不能以较早一次读取代替成功证据。
                val verifiedSnapshot = reader.snapshot(expected)
                observed.putBundle(subId.toString(), TargetConfigurationReader.encode(verifiedSnapshot))
                return CarrierVerification.VERIFIED
            }
        }
        val outcome = CarrierBatchRunner(SystemClock::elapsedRealtime, Thread::sleep)
            .run(targets, identities, reset, adapter, progress)
        verified = outcome.verified
        unverifiedResetIds = outcome.unverifiedResetIds
        completedReset = CarrierResetCompletionPolicy.completedWithoutRemovalProof(reset, targets.toSet(),
            verified, unverifiedResetIds, outcome.failure != null)
        outcome.failure?.let { failed ->
            if (failed is CarrierReadbackMismatchException && !reset) {
                val failedSubId = targets.firstOrNull { it !in verified }
                if (failedSubId != null) {
                    val before = beforeRaws[failedSubId].orEmpty()
                    val after = runCatching { readers.getValue(failedSubId).raw() }.getOrDefault(emptyMap())
                    val diffs = TargetConfigMapper.mismatches(after, expected)
                    val changed = TargetConfigMapper.changedKeys(before, after, expected.keys)
                    val summary = TargetConfigMapper.describeMismatches(before, after, expected)
                    Log.w(
                        "LegacyConfiguration",
                        "Read-back mismatch: subId=$failedSubId, matched=${expected.size - diffs.size}/${expected.size}, " +
                            "changedAfterWrite=${changed.size}/${expected.size}, " +
                            "carrierConfigVersion=${after[CarrierConfigManager.KEY_CARRIER_CONFIG_VERSION_STRING]}, " +
                            "diffs=[$summary]",
                    )
                }
            }
            throw failed
        }
    }
    // 已完成请求也不能冒充删除已核验；独立结果码让 Runtime 区分业务提示与安全恢复态。
    result.putBoolean(ImsModifier.BUNDLE_RESULT, failure == null && !completedReset)
    result.putIntArray(BridgeProtocol.VERIFIED_SUB_IDS, verified.toIntArray())
    result.putIntArray(BridgeProtocol.UNVERIFIED_RESET_SUB_IDS, unverifiedResetIds.toIntArray())
    result.putBundle(BridgeProtocol.OBSERVED_CONFIGS, observed)
    if (failure == null && completedReset) {
        val message = context.getString(R.string.reset_request_unverified)
        result.putString(ImsModifier.BUNDLE_RESULT_MSG, message)
        result.putString(BridgeProtocol.MESSAGE, message)
        result.putString(BridgeProtocol.ERROR_CODE, CarrierResetCompletionPolicy.UNVERIFIED)
        Log.i("LegacyConfiguration", "Carrier reset request completed without removal proof")
    }
    if (failure != null) {
        if (failure is CarrierReadbackMismatchException) {
            Log.w("LegacyConfiguration", "Carrier configuration read-back did not match: ${failure.message}")
        } else {
            Log.e("LegacyConfiguration", "Carrier configuration result is not successful", failure)
        }
        val errorCode = CarrierWriteFailurePolicy.errorCode(progress, failure)
        val message = if (resetRequested && errorCode == "OPERATION_INDETERMINATE") {
            "已尝试清除运营商配置覆盖，但系统没有提供可独立核验的删除完成证据，未记为重置成功。请先核对当前配置，自动恢复保持暂停。"
        } else failure.toPrivilegedErrorMessage()
        result.putString(ImsModifier.BUNDLE_RESULT_MSG, message)
        result.putString(BridgeProtocol.MESSAGE, message)
        if (errorCode != null) result.putString(BridgeProtocol.ERROR_CODE, errorCode)
        else if (progress.retryAllowed) result.putBoolean(BridgeProtocol.BROKER_RETRY_ALLOWED, true)
    }
    finish(Activity.RESULT_OK, result)
}
