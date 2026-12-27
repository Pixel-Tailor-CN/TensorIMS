package app.mystery0.ims.tensor.privileged

import android.annotation.SuppressLint
import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.provider.Telephony
import android.telephony.AccessNetworkConstants
import android.telephony.NetworkRegistrationInfo
import android.telephony.TelephonyManager
import android.telephony.ims.ImsMmTelManager
import android.telephony.ims.ImsReasonInfo
import android.telephony.ims.ImsRegistrationAttributes
import android.telephony.ims.RegistrationManager
import android.util.Log
import app.mystery0.ims.tensor.model.ApnModificationState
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
        const val REGISTERING = "registering"
        const val REASON_CODE = "reason_code"
        const val EXTRA_CODE = "extra_code"
        const val BUNDLE_APN_STATE = "apn_state"
        const val BUNDLE_MODIFIED_APN_COUNT = "modified_apn_count"
        const val BUNDLE_MODIFIED_APN_NAMES = "modified_apn_names"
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

        // Telephony.Carriers.EDITED_STATUS / UNEDITED 为隐藏常量，使用稳定列名与值兼容公开 SDK。
        private const val COLUMN_EDITED_STATUS = "edited"
        private const val APN_UNEDITED = 0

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
            val observation = queryRegistrationTech(mmTelManager)
            val regTech = observation.tech
            result.putBoolean(REGISTERING, observation.registering)
            observation.reason?.let { result.putInt(REASON_CODE, it) }
            observation.extra?.let { result.putInt(EXTRA_CODE, it) }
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

            // 4. 只读检测当前 SIM 的 APN 是否被手动修改/新增/删除（容错隔离，不影响 IMS 能力读取）
            val apnCheck = queryApnModification(subId, tm)
            result.putInt(BUNDLE_APN_STATE, apnCheck.state.wireCode)
            result.putInt(BUNDLE_MODIFIED_APN_COUNT, apnCheck.count)
            result.putStringArrayList(BUNDLE_MODIFIED_APN_NAMES, ArrayList(apnCheck.names))

            Log.i(
                TAG,
                "IMS capability snapshot: subId=$subId, registered=$imsRegistered, regTech=$regTech, " +
                    "volte=$volte, vonr=$vonr, vowifi=$vowifi, vt=$vt, nrNsa=$nrNsa, nrSa=$nrSa, " +
                    "apnState=${apnCheck.state}(count=${apnCheck.count})",
            )
        }
        if (failure != null) {
            Log.e(TAG, "read IMS capabilities failed", failure)
            result.putString(BUNDLE_RESULT_MSG, failure.toPrivilegedErrorMessage())
        }
        finish(Activity.RESULT_OK, result)
    }

    private data class ApnCheckResult(
        val state: ApnModificationState,
        val count: Int = 0,
        val names: List<String> = emptyList(),
    )

    /**
     * 通过 TelephonyProvider 只读查询当前 SIM 是否存在非默认（edited != 0）的 APN 记录：
     * 1) carriers/subId/<subId> 由系统按当前卡与 MVNO 过滤，检出用户/外部新增或修改的 APN；
     * 2) carriers 主表补充检出用户/外部删除默认 APN 的记录（subId 视图会过滤 deleted 状态）。
     * 仅读取 _id、name、apn、type、edited，绝不读取账号或密码列。
     */
    @SuppressLint("MissingPermission")
    private fun queryApnModification(subId: Int, tm: TelephonyManager): ApnCheckResult = try {
        val resolver = context.contentResolver
        val projection = arrayOf(
            Telephony.Carriers._ID,
            Telephony.Carriers.NAME,
            Telephony.Carriers.APN,
            Telephony.Carriers.TYPE,
            COLUMN_EDITED_STATUS,
        )
        val seenIds = LinkedHashSet<Long>()
        val imsIds = LinkedHashSet<Long>()
        val imsLabels = LinkedHashSet<String>()
        val otherIds = LinkedHashSet<Long>()
        val otherLabels = LinkedHashSet<String>()
        var queried = false

        fun collectFromCursor(cursor: android.database.Cursor?) {
            if (cursor == null) return
            queried = true
            cursor.use {
                val idIdx = it.getColumnIndex(Telephony.Carriers._ID)
                val nameIdx = it.getColumnIndex(Telephony.Carriers.NAME)
                val apnIdx = it.getColumnIndex(Telephony.Carriers.APN)
                val typeIdx = it.getColumnIndex(Telephony.Carriers.TYPE)
                val editedIdx = it.getColumnIndex(COLUMN_EDITED_STATUS)
                while (it.moveToNext()) {
                    val edited = if (editedIdx >= 0) it.getInt(editedIdx) else APN_UNEDITED
                    if (edited == APN_UNEDITED) continue
                    val rowId = if (idIdx >= 0) it.getLong(idIdx) else -1L
                    if (rowId >= 0 && !seenIds.add(rowId)) continue
                    val name = if (nameIdx >= 0) it.getString(nameIdx)?.trim().orEmpty() else ""
                    val apn = if (apnIdx >= 0) it.getString(apnIdx)?.trim().orEmpty() else ""
                    val type = if (typeIdx >= 0) it.getString(typeIdx)?.trim().orEmpty() else ""
                    val label = when {
                        apn.isNotEmpty() && name.isNotEmpty() && !name.equals(apn, ignoreCase = true) -> "$name ($apn)"
                        apn.isNotEmpty() -> apn
                        name.isNotEmpty() -> name
                        type.isNotEmpty() -> type
                        else -> "#$rowId"
                    }
                    if (ApnModificationState.isImsRelatedApn(apn = apn, type = type, name = name)) {
                        if (rowId >= 0) imsIds.add(rowId)
                        imsLabels.add(label)
                    } else {
                        if (rowId >= 0) otherIds.add(rowId)
                        otherLabels.add(label)
                    }
                }
            }
        }

        val subUri = Uri.withAppendedPath(Telephony.Carriers.CONTENT_URI, "subId/$subId")
        collectFromCursor(resolver.query(subUri, projection, null, null, null))

        // carriers/subId/<subId> 会过滤 USER_DELETED(2/3) 与 CARRIER_DELETED(5/6)，按当前运营商补充检查删除记录。
        val mccmnc = tm.simOperator.orEmpty()
        val carrierId = tm.simSpecificCarrierId
        val matchClauses = mutableListOf<String>()
        val matchArgs = mutableListOf<String>()
        if (mccmnc.isNotBlank()) {
            matchClauses += "${Telephony.Carriers.NUMERIC} = ?"
            matchArgs += mccmnc
        }
        if (carrierId != TelephonyManager.UNKNOWN_CARRIER_ID) {
            matchClauses += "${Telephony.Carriers.CARRIER_ID} = ?"
            matchArgs += carrierId.toString()
        }
        if (matchClauses.isNotEmpty()) {
            val deletedSelection = "(${matchClauses.joinToString(" OR ")}) AND " +
                "$COLUMN_EDITED_STATUS IN (2, 3, 5, 6) AND " +
                "(${Telephony.Carriers.MVNO_TYPE} IS NULL OR ${Telephony.Carriers.MVNO_TYPE} = '')"
            collectFromCursor(
                resolver.query(
                    Telephony.Carriers.CONTENT_URI,
                    projection,
                    deletedSelection,
                    matchArgs.toTypedArray(),
                    null,
                ),
            )
        }

        when {
            !queried -> ApnCheckResult(ApnModificationState.UNKNOWN)
            imsIds.isNotEmpty() || imsLabels.isNotEmpty() -> ApnCheckResult(
                state = ApnModificationState.IMS_MODIFIED,
                count = maxOf(imsIds.size, imsLabels.size),
                names = imsLabels.take(3),
            )
            otherIds.isNotEmpty() || otherLabels.isNotEmpty() -> ApnCheckResult(
                state = ApnModificationState.OTHER_MODIFIED,
                count = maxOf(otherIds.size, otherLabels.size),
                names = otherLabels.take(3),
            )
            else -> ApnCheckResult(ApnModificationState.UNMODIFIED)
        }
    } catch (e: Throwable) {
        Log.w(TAG, "Failed to inspect APN modification state for subId=$subId", e)
        ApnCheckResult(ApnModificationState.UNKNOWN)
    }

    private data class Registration(
        val tech: ImsRegistrationTech = ImsRegistrationTech.UNKNOWN,
        val registering: Boolean = false,
        val reason: Int? = null,
        val extra: Int? = null,
    )

    /**
     * 通过公开的 RegistrationCallback 读取系统当前真实注册制式；
     * getRegistrationTechnology() 为 @SystemApi（API 31+），读取失败或超时降级为 UNKNOWN。
     */
    @SuppressLint("MissingPermission")
    private fun queryRegistrationTech(mmTelManager: ImsMmTelManager): Registration {
        val observed = AtomicReference<Registration?>()
        val latch = CountDownLatch(1)
        val callback = object : RegistrationManager.RegistrationCallback() {
            override fun onRegistered(attributes: ImsRegistrationAttributes) {
                val rawTech = try {
                    attributes.javaClass.getMethod("getRegistrationTechnology").invoke(attributes) as Int
                } catch (e: Throwable) {
                    Log.w(TAG, "Failed to read getRegistrationTechnology", e)
                    Int.MIN_VALUE
                }
                observed.compareAndSet(null, Registration(mapRawRegTech(rawTech)))
                latch.countDown()
            }

            override fun onRegistering(attributes: ImsRegistrationAttributes) {
                observed.compareAndSet(null, Registration(ImsRegistrationTech.NONE, registering = true))
                latch.countDown()
            }

            override fun onUnregistered(info: ImsReasonInfo) {
                observed.compareAndSet(null, Registration(ImsRegistrationTech.NONE, reason = info.code, extra = info.extraCode))
                latch.countDown()
            }
        }
        return try {
            mmTelManager.registerImsRegistrationCallback({ it.run() }, callback)
            latch.await(REG_CALLBACK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            observed.get() ?: Registration()
        } catch (e: Throwable) {
            Log.w(TAG, "Failed to query IMS registration tech", e)
            Registration()
        } finally {
            runCatching { mmTelManager.unregisterImsRegistrationCallback(callback) }
        }
    }
}
