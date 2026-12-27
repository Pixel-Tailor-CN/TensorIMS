package app.mystery0.ims.tensor.ai

import org.junit.Assert.*
import org.junit.Test
import app.mystery0.ims.tensor.model.*
import app.mystery0.ims.tensor.model.Feature.*
import app.mystery0.ims.tensor.diagnostics.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File

class AiDataPolicyTest {

    private val card = sampleCard()
    private val policy = AiDataPolicy(sampleCapture(listOf(card)), "buildSecret")

    @Test
    fun assignsAliasesBySlot() {
        val other = sampleCard(42, 1, "second")
        val policy = AiDataPolicy(sampleCapture(listOf(other, card)), "buildSecret")
        assertEquals(17, policy.cards.getValue("SIM_1").sim.subId)
        assertEquals(42, policy.cards.getValue("SIM_2").sim.subId)
    }

    @Test
    fun excludesPrivateIdentityFromOverview() {
        val visible = Json.encodeToString(policy.overview("SIM_1", card))
        val cap = Json.parseToJsonElement(visible).jsonObject.getValue("capability").jsonObject
        assertEquals(JsonPrimitive(true), cap["isRegistering"])
        assertEquals(JsonPrimitive(504), cap["unregisteredReasonCode"])
        assertEquals(JsonPrimitive(403), cap["unregisteredExtraCode"])
        assertEquals(JsonPrimitive("IMS_MODIFIED"), cap["apnState"])
        for (word in listOf("subId", "17", "identityDigest", "secretDigest", "extraMessage", "my.secret.apn", "PrivateSIM", "buildSecret")) assertFalse(word in visible)
    }

    @Test
    fun projectsStringsAsOverrideFlags() {
        val config = policy.config(card)
        assertEquals(JsonPrimitive(true), config.getValue("CARRIER_NAME").jsonObject["isOverridden"])
        assertEquals(JsonPrimitive(false), config.getValue("IMS_USER_AGENT").jsonObject["isOverridden"])
        assertFalse("CustomCarrier" in config.toString())
    }

    @Test
    fun doesNotInventMissingFeatureValues() {
        val config = policy.config(card.copy(config = card.config!!.copy(values = card.config.values - VONR)))
        val field = config.getValue("VONR").jsonObject
        assertEquals(JsonPrimitive(false), field["supported"])
        assertFalse("value" in field)
    }

    @Test
    fun redactsUserAndToolTextAgain() {
        val values = listOf("13800138000", "secretDigest", "CustomName", "my.secret.apn", "CustomCarrier", "buildSecret", "PrivateSIM")
        val input = values.joinToString(" / ")
        val result = policy.filter(buildJsonObject { put("result", input) }).toString()
        val parsed = Json.parseToJsonElement(result).jsonObject.getValue("result").jsonPrimitive.content
        for (value in values) {
            assertFalse(value in parsed)
            assertFalse(value in policy.outbound(input))
        }
    }
}

internal fun fv(value: Any) = FeatureValue(value, when (value) {
    is Int -> FeatureValueType.INTEGER
    is Boolean -> FeatureValueType.BOOLEAN
    else -> FeatureValueType.STRING
})

internal fun sampleCard(id: Int = 17, slot: Int = 0, digest: String = "secretDigest"): CapturedSim {
    val values = Feature.entries.associateWith { feature ->
        when (feature) {
            CARRIER_NAME -> fv("CustomCarrier")
            IMS_USER_AGENT -> fv("")
            FIVE_G_NR -> fv(true)
            FIVE_G_NR_MODE -> fv(1)
            else -> if (feature.valueType == FeatureValueType.INTEGER) fv(0) else fv(false)
        }
    }
    return CapturedSim(SimSelection(id, "PrivateSIM", "PrivateCarrier", slot),
        ImsCapabilityStatus(isRegistering = true, unregisteredReasonCode = 504, unregisteredExtraCode = 403,
            apnState = ApnModificationState.IMS_MODIFIED, modifiedApnCount = 1,
            modifiedApnNames = listOf("CustomName (my.secret.apn)")),
        TargetConfigSnapshot(id, digest, values, recovery = values.keys.associateWith { ConfigRecovery.SWITCH }),
        DiagnosticItemStatus.OK, DiagnosticItemStatus.OK)
}

internal fun sampleCapture(cards: List<CapturedSim> = listOf(sampleCard())) =
    CaptureResult("EMBEDDED", 9, cards, listOf("radio_logcat", "dumpsys_carrier_config").map {
        DiagnosticItemRecord("$it.txt", DiagnosticItemStatus.OK)
    })
