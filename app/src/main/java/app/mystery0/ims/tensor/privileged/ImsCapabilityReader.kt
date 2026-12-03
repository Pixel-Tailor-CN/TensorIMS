package app.mystery0.ims.tensor.privileged

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.telephony.AccessNetworkConstants
import android.telephony.NetworkRegistrationInfo
import android.telephony.TelephonyManager
import android.telephony.ims.ImsMmTelManager
import android.telephony.ims.ImsReasonInfo
import android.telephony.ims.ImsRegistrationAttributes
import android.telephony.ims.RegistrationManager
import android.util.Log
import app.mystery0.ims.tensor.model.ImsRegistrationTech
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class ImsCapabilityReader : SessionInstrumentation() {
    private var readerArguments: Bundle? = null

    companion object {
        private const val TAG = "ImsCapabilityReader"
        const val BUNDLE_SELECT_SIM_ID = "select_sim_id"
        const val BUNDLE_IMS_REGISTERED = "ims_registered"
        const val BUNDLE_REG_TECH = "ims_reg_tech"
        const val BUNDLE_VOLTE = "volte"
        const val BUNDLE_VOWIFI = "vowifi"
        const val BUNDLE_VONR = "vonr"
        const val BUNDLE_VT = "vt"
        const val BUNDLE_NR_NSA = "nr_nsa"
        const val BUNDLE_NR_SA = "nr_sa"
        const val BUNDLE_RESULT_MSG = "result_msg"

        // AOSP ImsRegistrationImplBase 常量；优先反射读取，避免不同 Android 版本常量值漂移。
        private val REGISTRATION_TECH_NONE = readRegTechConstant("REGISTRATION_TECH_NONE", -1)
        private val REGISTRATION_TECH_LTE = readRegTechConstant("REGISTRATION_TECH_LTE", 0)
        private val REGISTRATION_TECH_IWLAN = readRegTechConstant("REGISTRATION_TECH_IWLAN", 1)
        private val REGISTRATION_TECH_CROSS_SIM = readRegTechConstant("REGISTRATION_TECH_CROSS_SIM", 2)
        private val REGISTRATION_TECH_NR = readRegTechConstant("REGISTRATION_TECH_NR", 3)
        private val REGISTRATION_TECH_3G = readRegTechConstant("REGISTRATION_TECH_3G", 4)

        // MmTelCapabilities 能力类型常量（来自 MmTelFeature.MmTelCapabilities，值稳定）
        private const val CAPABILITY_TYPE_VOICE = 1
        private const val CAPABILITY_TYPE_VIDEO = 2

        private const val REG_CALLBACK_TIMEOUT_MS = 1_000L

        private fun readRegTechConstant(fieldName: String, fallback: Int): Int = try {
            Class.forName("android.telephony.ims.stub.ImsRegistrationImplBase")
                .getField(fieldName)
                .getInt(null)
        } catch (_: Throwable) {
            fallback
        }

        private fun mapRawRegTech(rawTech: Int): ImsRegistrationTech = when (rawTech) {
            REGISTRATION_TECH_NONE -> ImsRegistrationTech.NONE
            REGISTRATION_TECH_LTE -> ImsRegistrationTech.LTE
            REGISTRATION_TECH_IWLAN -> ImsRegistrationTech.IWLAN
            REGISTRATION_TECH_CROSS_SIM -> ImsRegistrationTech.CROSS_SIM
            REGISTRATION_TECH_NR -> ImsRegistrationTech.NR
            REGISTRATION_TECH_3G -> ImsRegistrationTech.THREE_G
            else -> ImsRegistrationTech.UNKNOWN
        }
    }

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        if (arguments == null) {
            finish(Activity.RESULT_CANCELED, Bundle())
            return
        }
        readerArguments = Bundle(arguments)
        // 在工作线程中执行能力查询与注册制式回调等待，避免阻塞主线程。
        start()
    }

    // serviceState 与 ImsMmTelManager 由 shell permission delegation 授权，委托失败会转换为结果错误。
    @SuppressLint("MissingPermission")
    override fun onStart() {
        val result = Bundle()
        val subId = readerArguments?.getInt(BUNDLE_SELECT_SIM_ID, -1) ?: -1
        if (subId < 0) {
            result.putString(BUNDLE_RESULT_MSG, "invalid subId")
            finish(Activity.RESULT_OK, result)
            return
        }

        val failure = runWithShellPermissionDelegation(TAG) {
            // 1. 整体 IMS 注册状态（隐藏 API，通过已有 stub 调用）
            val imsRegistered = privilegeSession.isImsRegistered(operationId, subId)
            result.putBoolean(BUNDLE_IMS_REGISTERED, imsRegistered)

            // 2. 逐项 IMS 能力（@SystemApi ImsMmTelManager，通过反射调用）
            val mmTelClass = Class.forName("android.telephony.ims.ImsMmTelManager")
            // createForSubscriptionId 是 @SystemApi，公开 SDK 不暴露，使用反射调用
            val createMethod = mmTelClass.getMethod("createForSubscriptionId", Int::class.javaPrimitiveType)
            val mmTelManager = createMethod.invoke(null, subId) as ImsMmTelManager
            // isAvailable 是 @SystemApi，公开 SDK 不暴露，使用反射调用
            val isAvailableMethod = mmTelClass.getMethod(
                "isAvailable",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
            fun isAvailable(capability: Int, tech: Int): Boolean =
                isAvailableMethod.invoke(mmTelManager, capability, tech) as Boolean

            // 直接向系统注册一次性回调读取真实注册制式，不通过能力状态反推。
            val regTech = queryRegistrationTech(mmTelManager)
            result.putInt(BUNDLE_REG_TECH, regTech.wireCode)

            val volte = isAvailable(CAPABILITY_TYPE_VOICE, REGISTRATION_TECH_LTE)
            // 与 AOSP ImsPhoneCallTracker.isVowifiEnabled() 对齐：包含 IWLAN 与 Cross-SIM。
            val vowifi = isAvailable(CAPABILITY_TYPE_VOICE, REGISTRATION_TECH_IWLAN) ||
                isAvailable(CAPABILITY_TYPE_VOICE, REGISTRATION_TECH_CROSS_SIM)
            val vonr = isAvailable(CAPABILITY_TYPE_VOICE, REGISTRATION_TECH_NR)
            // 与 AOSP ImsPhoneCallTracker.isVideoCallEnabled() 对齐：不局限于 LTE，覆盖当前任意有效注册制式。
            val vt = listOf(
                REGISTRATION_TECH_LTE,
                REGISTRATION_TECH_NR,
                REGISTRATION_TECH_IWLAN,
                REGISTRATION_TECH_CROSS_SIM,
            ).any { tech -> isAvailable(CAPABILITY_TYPE_VIDEO, tech) }

            result.putBoolean(BUNDLE_VOLTE, volte)
            result.putBoolean(BUNDLE_VOWIFI, vowifi)
            result.putBoolean(BUNDLE_VONR, vonr)
            result.putBoolean(BUNDLE_VT, vt)

            // 3. NR NSA/SA 可用性（来自 ServiceState，API 30+ 公开 API）
            val tm = context.getSystemService(TelephonyManager::class.java)
                .createForSubscriptionId(subId)
            val ss = tm.serviceState
            val nrRegInfo = ss?.networkRegistrationInfoList?.firstOrNull {
                it.transportType == AccessNetworkConstants.TRANSPORT_TYPE_WWAN &&
                        (it.domain and NetworkRegistrationInfo.DOMAIN_PS) != 0
            }
            // getNrState 是 @hide API，使用反射调用
            val nrState = if (nrRegInfo != null) {
                val getNrStateMethod = nrRegInfo.javaClass.getMethod("getNrState")
                getNrStateMethod.invoke(nrRegInfo) as Int
            } else {
                NetworkRegistrationInfo.NR_STATE_NONE
            }
            val nrNsa = nrState == NetworkRegistrationInfo.NR_STATE_CONNECTED ||
                nrState == NetworkRegistrationInfo.NR_STATE_NOT_RESTRICTED
            val nrSa = nrRegInfo?.accessNetworkTechnology == TelephonyManager.NETWORK_TYPE_NR
            result.putBoolean(BUNDLE_NR_NSA, nrNsa)
            result.putBoolean(BUNDLE_NR_SA, nrSa)

            Log.i(
                TAG,
                "IMS capability snapshot: subId=$subId, registered=$imsRegistered, regTech=$regTech, " +
                    "volte=$volte, vonr=$vonr, vowifi=$vowifi, vt=$vt, nrNsa=$nrNsa, nrSa=$nrSa",
            )
        }
        if (failure != null) {
            Log.e(TAG, "read IMS capabilities failed", failure)
            result.putString(BUNDLE_RESULT_MSG, failure.toPrivilegedErrorMessage())
        }
        finish(Activity.RESULT_OK, result)
    }

    /**
     * 通过公开的 RegistrationCallback 读取系统当前真实注册制式；
     * getRegistrationTechnology() 为 @SystemApi（API 31+），读取失败或超时降级为 UNKNOWN。
     */
    @SuppressLint("MissingPermission")
    private fun queryRegistrationTech(mmTelManager: ImsMmTelManager): ImsRegistrationTech {
        val observed = AtomicReference(ImsRegistrationTech.UNKNOWN)
        val latch = CountDownLatch(1)
        val callback = object : RegistrationManager.RegistrationCallback() {
            override fun onRegistered(attributes: ImsRegistrationAttributes) {
                val rawTech = try {
                    attributes.javaClass.getMethod("getRegistrationTechnology").invoke(attributes) as Int
                } catch (e: Throwable) {
                    Log.w(TAG, "Failed to read getRegistrationTechnology", e)
                    Int.MIN_VALUE
                }
                observed.set(mapRawRegTech(rawTech))
                latch.countDown()
            }

            override fun onRegistering(attributes: ImsRegistrationAttributes) {
                observed.compareAndSet(ImsRegistrationTech.UNKNOWN, ImsRegistrationTech.NONE)
                latch.countDown()
            }

            override fun onUnregistered(info: ImsReasonInfo) {
                observed.set(ImsRegistrationTech.NONE)
                latch.countDown()
            }
        }
        return try {
            mmTelManager.registerImsRegistrationCallback({ it.run() }, callback)
            latch.await(REG_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            observed.get()
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to query IMS registration tech", e)
            ImsRegistrationTech.UNKNOWN
        } finally {
            runCatching { mmTelManager.unregisterImsRegistrationCallback(callback) }
        }
    }
}
