package app.mystery0.ims.tensor.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApnIpv6SelectionTest {
    private fun candidate(
        id: Long,
        apn: String,
        type: String,
        name: String = apn,
        protocol: String = "IP",
        roamingProtocol: String = "IP",
        enabled: Boolean = true,
        edited: Int = 0,
    ) = ApnProtocolCandidate(id, name, apn, type, protocol, roamingProtocol, enabled, edited)

    @Test
    fun prefersSafePreferredDefaultApnOverOtherCandidates() {
        val preferred = candidate(id = 89, apn = "3gnet", type = "default,supl,hipri", name = "中国联通")
        val other = candidate(id = 90, apn = "wonet", type = "default,supl")

        val chosen = ApnIpv6Selection.selectTarget(preferred, listOf(other, preferred))
        assertEquals(89L, chosen?.rowId)
    }

    @Test
    fun rejectsImsDisabledAndNonDefaultApns() {
        val ims = candidate(id = 1, apn = "ims", type = "ims")
        val mixedIms = candidate(id = 2, apn = "3gnet", type = "default,ims")
        val wildcard = candidate(id = 3, apn = "any", type = "*")
        val mms = candidate(id = 4, apn = "3gwap", type = "mms")
        val disabled = candidate(id = 5, apn = "cmnet", type = "default", enabled = false)
        val safeDefault = candidate(id = 6, apn = "cmnet", type = "default,supl")

        assertFalse(ApnIpv6Selection.isSafeDefaultDataApn(ims))
        assertFalse(ApnIpv6Selection.isSafeDefaultDataApn(mixedIms))
        assertFalse(ApnIpv6Selection.isSafeDefaultDataApn(wildcard))
        assertFalse(ApnIpv6Selection.isSafeDefaultDataApn(mms))
        assertFalse(ApnIpv6Selection.isSafeDefaultDataApn(disabled))
        assertTrue(ApnIpv6Selection.isSafeDefaultDataApn(safeDefault))

        // preferred 是 ims 或非法记录时自动回退到安全的 default 数据 APN。
        assertEquals(6L, ApnIpv6Selection.selectTarget(ims, listOf(ims, mixedIms, mms, disabled, safeDefault))?.rowId)
        assertNull(ApnIpv6Selection.selectTarget(ims, listOf(ims, mixedIms, wildcard, mms, disabled)))
    }

    @Test
    fun dualStackCheckRequiresBothHomeAndRoamingProtocols() {
        assertTrue(ApnIpv6Selection.isDualStack("IPV4V6", "ipv4v6"))
        assertFalse(ApnIpv6Selection.isDualStack("IPV4V6", "IP"))
        assertFalse(ApnIpv6Selection.isDualStack("IP", "IPV4V6"))
    }

    @Test
    fun allOperationTypeNamesPassJournalValidationRegex() {
        app.mystery0.ims.tensor.privilege.OperationType.entries.forEach { op ->
            assertTrue(
                "OperationType.${op.name} must match OperationJournal.OPERATION_NAME_REGEX",
                op.name.matches(app.mystery0.ims.tensor.privilege.OperationJournal.OPERATION_NAME_REGEX),
            )
        }
    }
}
