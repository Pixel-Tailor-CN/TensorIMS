package app.mystery0.ims.tensor.privileged

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.PersistableBundle
import android.os.SystemClock
import android.telephony.CarrierConfigManager
import android.util.Log
import app.mystery0.ims.tensor.bridge.BridgeProtocol
import app.mystery0.ims.tensor.bridge.CarrierReadbackMismatchException
import app.mystery0.ims.tensor.bridge.CarrierWriteFailurePolicy
import app.mystery0.ims.tensor.bridge.CarrierWritePermissionDenied
import app.mystery0.ims.tensor.bridge.CarrierWriteProgress
import app.mystery0.ims.tensor.model.TargetConfigMapper
import app.mystery0.ims.tensor.model.TargetConfigProtocol
import app.mystery0.ims.tensor.model.TargetConfigSnapshot

/** 主路径与 Broker 共享目标语义，必须在 Instrumentation 工作线程执行有限回读。 */
internal fun Instrumentation.applyTargetConfiguration(arguments: Bundle) {
    val subId = arguments.getInt(TargetConfigProtocol.SUB_ID, -1)
    var snapshot = TargetConfigSnapshot(subId)
    val progress = CarrierWriteProgress()
    val failure = runWithShellPermissionDelegation("TargetConfiguration") {
        val reader = TargetConfigurationReader(context, subId)
        val identity = arguments.getString(TargetConfigProtocol.IDENTITY).orEmpty()
        check(identity.isNotBlank() && reader.identity() == identity) { "SIM identity changed; refresh configuration" }
        snapshot = reader.snapshot()
        val encoded = requireNotNull(arguments.getBundle(TargetConfigProtocol.VALUES)) { "Missing target configuration" }
        val targets = TargetConfigProtocol.decode(encoded)
        require(targets.isNotEmpty() && targets.size == encoded.size()) { "Invalid target configuration" }
        check(targets.keys.all { it in snapshot.values }) { "Target configuration has unsupported or unreadable features" }
        val defaults = reader.defaults()
        // 5G NR 开关与模式共用数组键，按整体目标及写入前实际值计算，避免两项相互覆盖。
        val expected = TargetConfigMapper.targetWrites(targets, snapshot.values, defaults)
        check(expected.isNotEmpty()) { "No writable targets" }
        check(reader.identity() == identity) { "SIM identity changed before writing" }
        val beforeRaw = reader.raw()
        val alreadyMatched = TargetConfigMapper.matches(beforeRaw, expected)
        Log.i(
            "TargetConfiguration",
            "Apply start: subId=$subId, features=${targets.keys.joinToString(",") { it.name }}, " +
                "keys=${expected.keys.joinToString(",")}, alreadyMatched=$alreadyMatched, " +
                "carrierConfigVersion=${beforeRaw[CarrierConfigManager.KEY_CARRIER_CONFIG_VERSION_STRING]}",
        )
        if (!alreadyMatched) {
            val values = PersistableBundle().apply {
                expected.forEach { (key, value) ->
                    when (value) {
                        is Boolean -> putBoolean(key, value)
                        is String -> putString(key, value)
                        is Int -> putInt(key, value)
                        is IntArray -> putIntArray(key, value)
                        else -> error("Unsupported carrier configuration type")
                    }
                }
            }
            progress.beginWrite()
            try { invokeCarrierOverride(reader.manager, subId, values) } catch (denied: CarrierWritePermissionDenied) {
                progress.permissionRejected()
                throw denied
            }
            progress.writeAccepted()
        }
        // 服务端异步合并；在主进程 15 秒超时以内回读，不能把 API 返回当作配置生效。
        val verifyStart = SystemClock.elapsedRealtime()
        val deadline = verifyStart + 4_000L
        var verified = false
        var attempts = 0
        do {
            attempts++
            check(reader.identity() == identity) { "SIM identity changed during verification" }
            if (TargetConfigMapper.matches(reader.raw(), expected)) {
                snapshot = reader.snapshot(expected)
                check(snapshot.identity == identity) { "SIM identity changed during verification" }
                verified = true
                break
            }
            Thread.sleep(150)
        } while (SystemClock.elapsedRealtime() < deadline)
        val verifyElapsedMs = SystemClock.elapsedRealtime() - verifyStart
        if (!verified) {
            check(reader.identity() == identity) { "SIM identity changed during verification" }
            val finalRaw = reader.raw()
            val diffs = TargetConfigMapper.mismatches(finalRaw, expected)
            if (diffs.isEmpty()) {
                snapshot = reader.snapshot(expected)
                check(snapshot.identity == identity) { "SIM identity changed during verification" }
                verified = true
            } else {
                val changed = TargetConfigMapper.changedKeys(beforeRaw, finalRaw, expected.keys)
                val summary = TargetConfigMapper.describeMismatches(beforeRaw, finalRaw, expected)
                Log.w(
                    "TargetConfiguration",
                    "Read-back mismatch: subId=$subId, elapsedMs=$verifyElapsedMs, attempts=$attempts, " +
                        "matched=${expected.size - diffs.size}/${expected.size}, " +
                        "changedAfterWrite=${changed.size}/${expected.size}, " +
                        "carrierConfigVersion=${finalRaw[CarrierConfigManager.KEY_CARRIER_CONFIG_VERSION_STRING]}, " +
                        "diffs=[$summary]",
                )
                // 回读不匹配但同一 SIM 快照完整可读时，带回最新观测值供页面更新系统基线。
                runCatching { reader.snapshot() }.getOrNull()?.takeIf { it.identity == identity }?.let { snapshot = it }
                val mismatchedNames = diffs.map { it.key }
                val preview = mismatchedNames.take(3).joinToString(", ") +
                    if (mismatchedNames.size > 3) " (+${mismatchedNames.size - 3} more)" else ""
                throw CarrierReadbackMismatchException(
                    mismatchedKeys = mismatchedNames,
                    message = "Configuration read-back did not match (${changed.size}/${expected.size} keys changed; mismatched: $preview); check app logs",
                )
            }
        }
        Log.i(
            "TargetConfiguration",
            "Target configuration verified: subId=$subId, elapsedMs=$verifyElapsedMs, attempts=$attempts",
        )
    }
    if (failure != null) {
        if (failure is CarrierReadbackMismatchException) {
            Log.w("TargetConfiguration", "Target configuration read-back did not match for subId=$subId: ${failure.message}")
        } else {
            Log.e("TargetConfiguration", "Target configuration failed for subId=$subId", failure)
        }
        snapshot = snapshot.copy(error = failure.toPrivilegedErrorMessage())
    }
    val result = TargetConfigurationReader.encode(snapshot)
    if (failure != null) {
        val errorCode = CarrierWriteFailurePolicy.errorCode(progress, failure)
        if (errorCode != null) result.putString(BridgeProtocol.ERROR_CODE, errorCode)
        else if (progress.retryAllowed) result.putBoolean(BridgeProtocol.BROKER_RETRY_ALLOWED, true)
    }
    finish(Activity.RESULT_OK, result)
}
