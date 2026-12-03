package app.mystery0.ims.tensor.privileged

import android.os.PersistableBundle
import android.os.SystemClock
import android.telephony.CarrierConfigManager
import android.util.Log
import app.mystery0.ims.tensor.bridge.CarrierWritePermissionDenied

private const val OVERRIDE_TAG = "CarrierConfigOverride"

/** 只在实际 overrideConfig 调用明确抛出权限拒绝时标记；回读异常不能冒充写前拒绝。 */
internal fun invokeCarrierOverride(manager: CarrierConfigManager, subId: Int, values: PersistableBundle?) {
    val method = try {
        manager.javaClass.getMethod("overrideConfig", Int::class.javaPrimitiveType,
            PersistableBundle::class.java, Boolean::class.javaPrimitiveType)
    } catch (_: NoSuchMethodException) {
        manager.javaClass.getMethod("overrideConfig", Int::class.javaPrimitiveType, PersistableBundle::class.java)
    }
    val signature = if (method.parameterTypes.size == 3) "3-arg(persistent=false)" else "2-arg"
    val payloadSummary = if (values == null) "reset(null)" else "keys=${values.size()}"
    val startMs = SystemClock.elapsedRealtime()
    try {
        if (method.parameterTypes.size == 3) method.invoke(manager, subId, values, false)
        else method.invoke(manager, subId, values)
        Log.i(
            OVERRIDE_TAG,
            "overrideConfig returned: subId=$subId, signature=$signature, $payloadSummary, elapsedMs=${SystemClock.elapsedRealtime() - startMs}",
        )
    } catch (failure: java.lang.reflect.InvocationTargetException) {
        val cause = failure.targetException
        Log.w(
            OVERRIDE_TAG,
            "overrideConfig threw ${cause?.javaClass?.simpleName ?: failure.javaClass.simpleName}: " +
                "subId=$subId, signature=$signature, $payloadSummary, message=${cause?.message ?: failure.message}",
        )
        if (cause is SecurityException) throw CarrierWritePermissionDenied(cause)
        throw failure
    }
}

internal fun carrierValues(values: Map<String, Any>): PersistableBundle = PersistableBundle().apply {
    values.forEach { (key, value) ->
        when (value) {
            is Boolean -> putBoolean(key, value)
            is String -> putString(key, value)
            is Int -> putInt(key, value)
            is IntArray -> putIntArray(key, value)
            else -> error("Unsupported carrier configuration type")
        }
    }
}
