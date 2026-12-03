package app.mystery0.ims.tensor.privileged

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.provider.Telephony
import android.telephony.SubscriptionManager
import android.util.Log
import app.mystery0.ims.tensor.bridge.BridgeProtocol
import app.mystery0.ims.tensor.bridge.OperationRecoveryPolicy
import app.mystery0.ims.tensor.model.ApnIpv6Selection
import app.mystery0.ims.tensor.model.ApnProtocolCandidate

/**
 * 按单张 SIM 读写默认上网 APN 的 IPv4/IPv6 双栈协议（protocol / roaming_protocol）。
 * 严格限定仅操作启用且不含 IMS 的普通 default 数据 APN，绝不触碰 IMS/MMS/DUN APN 及账号密码列。
 */
class ApnIpv6Modifier : SessionInstrumentation() {
    companion object {
        private const val TAG = "ApnIpv6Modifier"
        private val operationLock = Any()

        const val SUB_ID = "sub_id"
        const val ACTION = "action"
        const val QUERY = "query"
        const val ENABLE = "enable"
        const val RESTORE = "restore"

        const val COMPLETED = "completed"
        const val ERROR = "error"
        const val ROW_ID = "row_id"
        const val APN_NAME = "apn_name"
        const val APN = "apn"
        const val PROTOCOL = "protocol"
        const val ROAMING_PROTOCOL = "roaming_protocol"
        const val CAN_RESTORE = "can_restore"
        const val ORIGINAL_PROTOCOL = "original_protocol"
        const val ORIGINAL_ROAMING_PROTOCOL = "original_roaming_protocol"

        // Telephony.Carriers.EDITED_STATUS 为隐藏常量，AOSP 列名固定为 "edited"。
        private const val COLUMN_EDITED_STATUS = "edited"

        private val SAFE_PROJECTION = arrayOf(
            Telephony.Carriers._ID,
            Telephony.Carriers.NAME,
            Telephony.Carriers.APN,
            Telephony.Carriers.TYPE,
            Telephony.Carriers.PROTOCOL,
            Telephony.Carriers.ROAMING_PROTOCOL,
            Telephony.Carriers.CARRIER_ENABLED,
            COLUMN_EDITED_STATUS,
        )
    }

    private var arguments = Bundle()

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        this.arguments = arguments ?: Bundle()
        start()
    }

    @SuppressLint("MissingPermission")
    override fun onStart() {
        val result = Bundle()
        val subId = arguments.getInt(SUB_ID, -1)
        val action = arguments.getString(ACTION)
        var writeStarted = false
        synchronized(operationLock) {
            val failure = runWithShellPermissionDelegation(TAG) {
                require(subId >= 0) { "Select a single active SIM" }
                require(action in setOf(QUERY, ENABLE, RESTORE)) { "Invalid APN IPv6 action" }
                when (action) {
                    QUERY -> populateSnapshot(subId, result)
                    ENABLE -> enableDualStack(subId, result) { writeStarted = true }
                    RESTORE -> restoreOriginal(subId, result) { writeStarted = true }
                }
            }
            if (failure != null) {
                if (OperationRecoveryPolicy.required(rollbackFailed = failure.suppressed.isNotEmpty()) ||
                    (writeStarted && failure.suppressed.isNotEmpty())) {
                    result.putString(BridgeProtocol.ERROR_CODE, "OPERATION_INDETERMINATE")
                }
                Log.e(TAG, "APN IPv6 operation failed: action=$action, subId=$subId", failure)
                result.putString(ERROR, failure.toPrivilegedErrorMessage())
            }
            result.putBoolean(COMPLETED, failure == null && !result.containsKey(ERROR))
        }
        finish(Activity.RESULT_OK, result)
    }

    private fun populateSnapshot(subId: Int, result: Bundle) {
        val identity = simIdentityDigest(subId)
        val target = resolveTarget(subId)
        val backup = ApnIpv6Backup(targetContext, subId).read()
        val matchedBackup = backup?.takeIf { entry ->
            entry.identity == identity && target != null && entry.rowId == target.rowId
        }
        if (target != null) {
            result.putLong(ROW_ID, target.rowId)
            result.putString(APN_NAME, target.name)
            result.putString(APN, target.apn)
            result.putString(PROTOCOL, ApnIpv6Selection.normalizeProtocol(target.protocol))
            result.putString(ROAMING_PROTOCOL, ApnIpv6Selection.normalizeProtocol(target.roamingProtocol))
        } else {
            result.putLong(ROW_ID, -1L)
        }
        result.putBoolean(CAN_RESTORE, matchedBackup != null)
        if (matchedBackup != null) {
            result.putString(ORIGINAL_PROTOCOL, matchedBackup.protocol)
            result.putString(ORIGINAL_ROAMING_PROTOCOL, matchedBackup.roamingProtocol)
        }
    }

    private fun enableDualStack(subId: Int, result: Bundle, onWrite: () -> Unit) {
        val identity = simIdentityDigest(subId)
        val target = resolveTarget(subId) ?: error("No safe default data APN found for this SIM")
        val currentProtocol = ApnIpv6Selection.normalizeProtocol(target.protocol)
        val currentRoaming = ApnIpv6Selection.normalizeProtocol(target.roamingProtocol)
        if (ApnIpv6Selection.isDualStack(currentProtocol, currentRoaming)) {
            populateSnapshot(subId, result)
            return
        }

        val backupStore = ApnIpv6Backup(targetContext, subId)
        val existing = backupStore.read()
        if (existing == null || existing.identity != identity || existing.rowId != target.rowId) {
            backupStore.save(
                ApnIpv6Backup.Entry(
                    identity = identity,
                    rowId = target.rowId,
                    apn = target.apn,
                    name = target.name,
                    protocol = currentProtocol,
                    roamingProtocol = currentRoaming,
                ),
            )
        }

        try {
            onWrite()
            updateRowProtocol(target.rowId, ApnIpv6Selection.PROTOCOL_IPV4V6, ApnIpv6Selection.PROTOCOL_IPV4V6)
            check(simIdentityDigest(subId) == identity) { "SIM identity changed during APN update" }
            val verified = queryByRowId(target.rowId) ?: error("Updated APN row disappeared")
            check(ApnIpv6Selection.isDualStack(verified.protocol, verified.roamingProtocol)) {
                "APN protocol read-back did not match IPV4V6"
            }
            Log.i(TAG, "Enabled IPv4/IPv6 dual-stack on subId=$subId, rowId=${target.rowId}, apn=${target.apn}")
        } catch (failure: Throwable) {
            try {
                check(simIdentityDigest(subId) == identity) { "SIM changed; APN rollback deferred" }
                updateRowProtocol(target.rowId, currentProtocol, currentRoaming)
                val rolledBack = queryByRowId(target.rowId)
                check(
                    rolledBack != null &&
                        ApnIpv6Selection.normalizeProtocol(rolledBack.protocol) == currentProtocol &&
                        ApnIpv6Selection.normalizeProtocol(rolledBack.roamingProtocol) == currentRoaming,
                ) { "APN rollback verification failed" }
                Log.i(TAG, "Rolled back APN protocol on subId=$subId, rowId=${target.rowId}")
            } catch (rollbackFailure: Throwable) {
                failure.addSuppressed(rollbackFailure)
                Log.e(TAG, "APN protocol rollback failed on subId=$subId", rollbackFailure)
            }
            throw failure
        }

        populateSnapshot(subId, result)
    }

    private fun restoreOriginal(subId: Int, result: Bundle, onWrite: () -> Unit) {
        val identity = simIdentityDigest(subId)
        val backupStore = ApnIpv6Backup(targetContext, subId)
        val entry = backupStore.read() ?: error("No saved original APN protocol record")
        check(entry.identity == identity) { "SIM identity does not match backup record" }
        val row = queryByRowId(entry.rowId) ?: error("Original APN row no longer exists")
        check(ApnIpv6Selection.isSafeDefaultDataApn(row)) { "Target APN is no longer a safe default data APN" }

        val beforeProtocol = ApnIpv6Selection.normalizeProtocol(row.protocol)
        val beforeRoaming = ApnIpv6Selection.normalizeProtocol(row.roamingProtocol)

        try {
            onWrite()
            updateRowProtocol(entry.rowId, entry.protocol, entry.roamingProtocol)
            check(simIdentityDigest(subId) == identity) { "SIM identity changed during APN restore" }
            val verified = queryByRowId(entry.rowId) ?: error("Restored APN row disappeared")
            check(
                ApnIpv6Selection.normalizeProtocol(verified.protocol) == entry.protocol &&
                    ApnIpv6Selection.normalizeProtocol(verified.roamingProtocol) == entry.roamingProtocol,
            ) { "Restored APN protocol read-back did not match" }
            backupStore.clear()
            Log.i(TAG, "Restored original APN protocol on subId=$subId, rowId=${entry.rowId}")
        } catch (failure: Throwable) {
            try {
                check(simIdentityDigest(subId) == identity) { "SIM changed; restore rollback deferred" }
                updateRowProtocol(entry.rowId, beforeProtocol, beforeRoaming)
            } catch (rollbackFailure: Throwable) {
                failure.addSuppressed(rollbackFailure)
            }
            throw failure
        }

        populateSnapshot(subId, result)
    }

    private fun updateRowProtocol(rowId: Long, protocol: String, roamingProtocol: String) {
        val uri = ContentUris.withAppendedId(Telephony.Carriers.CONTENT_URI, rowId)
        val values = ContentValues().apply {
            put(Telephony.Carriers.PROTOCOL, protocol)
            put(Telephony.Carriers.ROAMING_PROTOCOL, roamingProtocol)
        }
        val updated = targetContext.contentResolver.update(uri, values, null, null)
        check(updated == 1) { "Expected 1 APN row updated, got $updated" }
    }

    private fun resolveTarget(subId: Int): ApnProtocolCandidate? {
        val resolver = targetContext.contentResolver
        val preferUri = Uri.withAppendedPath(Telephony.Carriers.CONTENT_URI, "preferapn/subId/$subId")
        val preferred = runCatching {
            resolver.query(preferUri, SAFE_PROJECTION, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) readCandidate(cursor) else null
            }
        }.getOrNull()
        val subUri = Uri.withAppendedPath(Telephony.Carriers.CONTENT_URI, "subId/$subId")
        val candidates = resolver.query(subUri, SAFE_PROJECTION, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(readCandidate(cursor))
                }
            }
        }.orEmpty()
        return ApnIpv6Selection.selectTarget(preferred, candidates)
    }

    private fun queryByRowId(rowId: Long): ApnProtocolCandidate? {
        val uri = ContentUris.withAppendedId(Telephony.Carriers.CONTENT_URI, rowId)
        return targetContext.contentResolver.query(uri, SAFE_PROJECTION, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) readCandidate(cursor) else null
        }
    }

    private fun readCandidate(cursor: Cursor): ApnProtocolCandidate {
        val idIdx = cursor.getColumnIndex(Telephony.Carriers._ID)
        val nameIdx = cursor.getColumnIndex(Telephony.Carriers.NAME)
        val apnIdx = cursor.getColumnIndex(Telephony.Carriers.APN)
        val typeIdx = cursor.getColumnIndex(Telephony.Carriers.TYPE)
        val protoIdx = cursor.getColumnIndex(Telephony.Carriers.PROTOCOL)
        val roamProtoIdx = cursor.getColumnIndex(Telephony.Carriers.ROAMING_PROTOCOL)
        val enabledIdx = cursor.getColumnIndex(Telephony.Carriers.CARRIER_ENABLED)
        val editedIdx = cursor.getColumnIndex(COLUMN_EDITED_STATUS)
        return ApnProtocolCandidate(
            rowId = if (idIdx >= 0) cursor.getLong(idIdx) else -1L,
            name = if (nameIdx >= 0) cursor.getString(nameIdx)?.trim().orEmpty() else "",
            apn = if (apnIdx >= 0) cursor.getString(apnIdx)?.trim().orEmpty() else "",
            type = if (typeIdx >= 0) cursor.getString(typeIdx)?.trim().orEmpty() else "",
            protocol = if (protoIdx >= 0) cursor.getString(protoIdx)?.trim().orEmpty() else "",
            roamingProtocol = if (roamProtoIdx >= 0) cursor.getString(roamProtoIdx)?.trim().orEmpty() else "",
            carrierEnabled = if (enabledIdx >= 0) cursor.getInt(enabledIdx) != 0 else true,
            edited = if (editedIdx >= 0) cursor.getInt(editedIdx) else 0,
        )
    }

    @SuppressLint("MissingPermission")
    private fun simIdentityDigest(subId: Int): String {
        val info = targetContext.getSystemService(SubscriptionManager::class.java)
            .getActiveSubscriptionInfo(subId) ?: error("Subscription is not active")
        val iccId = info.iccId.takeIf { it.isNotBlank() } ?: error("SIM identity is unavailable")
        return PersistentVolteBackup.identityDigest(iccId)
    }
}
