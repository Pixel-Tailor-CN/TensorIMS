package app.mystery0.ims.tensor.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImsCapabilityStatusTest {
    @Test
    fun distinguishesImsApnChangesFromNormalDataApnProtocolEdits() {
        // 仅修改普通上网 APN 协议（如 IPv4 -> IPv4/IPv6 双栈）不应判定为 IMS APN 异常。
        assertFalse(ApnModificationState.isImsRelatedApn(apn = "3gnet", type = "default,supl,hipri", name = "中国联通"))
        assertFalse(ApnModificationState.isImsRelatedApn(apn = "cmnet", type = "default,supl", name = "CMNET"))

        // 手动添加 ims APN、在 type 中加入 ims 或通配符 * 均应命中。
        assertTrue(ApnModificationState.isImsRelatedApn(apn = "ims", type = "ims", name = "IMS"))
        assertTrue(ApnModificationState.isImsRelatedApn(apn = "IMS", type = "", name = "custom"))
        assertTrue(ApnModificationState.isImsRelatedApn(apn = "3gnet", type = "default, supl, IMS", name = "联通"))
        assertTrue(ApnModificationState.isImsRelatedApn(apn = "custom", type = "*", name = "all"))
        assertTrue(ApnModificationState.isImsRelatedApn(apn = "other", type = "default", name = "ims"))
    }
}
