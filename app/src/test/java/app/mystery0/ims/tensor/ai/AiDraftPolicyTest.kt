package app.mystery0.ims.tensor.ai

import org.junit.Assert.*
import org.junit.Test
import app.mystery0.ims.tensor.model.*
import app.mystery0.ims.tensor.model.Feature.*
import app.mystery0.ims.tensor.diagnostics.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.io.File

class AiDraftPolicyTest {

    @get:org.junit.Rule val temp = org.junit.rules.TemporaryFolder()
    private val card = sampleCard().config!!
    private val snap by lazy { snapshot(temp.root, "first\nlast\n") }
    private val key get() = EvidenceRef(snap.id, "carrier_config", "VOLTE")
    private fun validate(values: Map<Feature, FeatureValue>, config: TargetConfigSnapshot = card) =
        AiDraftPolicy.validate(config, values)
    private fun reject(values: Map<Feature, FeatureValue>, config: TargetConfigSnapshot = card) {
        assertThrows(IllegalArgumentException::class.java) { validate(values, config) }
    }
    private fun enable(mode: Int) = validate(mapOf(FIVE_G_NR to fv(true)),
        card.copy(values = card.values + (FIVE_G_NR_MODE to fv(mode))))
    private fun propose(refs: List<EvidenceRef> = listOf(key), changes: String = """{"VOLTE":true}""", locked: Int? = 17) =
        AiDraftPolicy.propose(snap, "session", locked, "SIM_1", Json.parseToJsonElement(changes).jsonObject, "reason", refs, NavigationHint.NONE)

    @Test
    fun acceptsExactlyElevenAllowedFeatures() {
        assertEquals(11, AiDraftPolicy.allowed.size)
        for (feature in listOf(VOLTE, VOWIFI, VOWIFI_ROAMING, VT, VONR, CROSS_SIM, UT, ENHANCED_4G_LTE, USSD_METHOD, FIVE_G_NR, FIVE_G_NR_MODE)) {
            val value = if (feature.valueType == FeatureValueType.INTEGER) fv(2) else fv(true)
            assertEquals(value, validate(mapOf(feature to value))[feature])
        }
    }

    @Test
    fun rejectsAllEightForbiddenFeatures() {
        val forbidden = Feature.entries - AiDraftPolicy.allowed
        assertEquals(8, forbidden.size)
        for (feature in forbidden) reject(mapOf(feature to card.values.getValue(feature)))
    }

    @Test
    fun rejectsMixedAllowedAndForbiddenGroup() {
        reject(mapOf(VOLTE to fv(true), IMS_USER_AGENT to fv("evil")))
    }

    @Test
    fun rejectsEmptyOrOversizedChanges() {
        val group = listOf(VOLTE, VOWIFI, VOWIFI_ROAMING, VT, VONR, CROSS_SIM).associateWith { fv(true) }
        reject(emptyMap())
        assertEquals(group, validate(group))
        reject(group + (UT to fv(true)))
    }

    @Test
    fun rejectsUnsupportedFeature() {
        reject(mapOf(CROSS_SIM to fv(true)), card.copy(values = card.values - CROSS_SIM))
    }

    @Test
    fun rejectsFalseForResetRequired() {
        val ex = assertThrows(IllegalArgumentException::class.java) {
            validate(mapOf(VOLTE to fv(false)), card.copy(recovery = mapOf(VOLTE to ConfigRecovery.RESET_REQUIRED)))
        }
        assertEquals("RESET_REQUIRED", ex.message)
    }

    @Test
    fun validatesIntegerDomains() {
        for ((feature, max) in listOf(USSD_METHOD to 3, FIVE_G_NR_MODE to 2)) {
            for (i in 0..max) assertEquals(fv(i), validate(mapOf(feature to fv(i)))[feature])
            for (i in listOf(-1, max + 1)) reject(mapOf(feature to fv(i)))
        }
    }

    @Test
    fun rejectsCoercedJsonTypes() {
        for (item in listOf("\"true\"", "\"1\"", "1.5", "null", "1")) {
            assertThrows(Exception::class.java) { propose(changes = """{"VOLTE":$item}""") }
        }
    }

    @Test
    fun preservesSaOnlyWhenEnablingNr() {
        assertEquals(mapOf(FIVE_G_NR to fv(true), FIVE_G_NR_MODE to fv(1)), enable(1))
    }

    @Test
    fun preservesNsaOnlyWhenEnablingNr() {
        assertEquals(mapOf(FIVE_G_NR to fv(true), FIVE_G_NR_MODE to fv(2)), enable(2))
    }

    @Test
    fun doesNotInventUnknownNrMode() {
        assertEquals(mapOf(FIVE_G_NR to fv(true)), enable(-1))
    }

    @Test
    fun rejectsDisablingNrWithMode() {
        reject(mapOf(FIVE_G_NR to fv(false), FIVE_G_NR_MODE to fv(1)))
    }

    @Test
    fun rejectsModeOnlyWhenNrDisabled() {
        reject(mapOf(FIVE_G_NR_MODE to fv(1)), card.copy(values = card.values + (FIVE_G_NR to fv(false))))
    }

    @Test
    fun countsAutomaticallyAddedModeAgainstLimit() {
        reject(listOf(VOLTE, VT, VOWIFI, VONR, UT, FIVE_G_NR).associateWith { fv(true) })
    }

    @Test
    fun rejectsAllSimOrMissingIdentity() {
        for (invalid in listOf(card.copy(subId = -1), card.copy(identity = ""), card.copy(error = "failed"))) {
            reject(mapOf(VOLTE to fv(true)), invalid)
        }
    }

    @Test
    fun enforcesLockedTargetSim() {
        assertEquals("WRONG_SIM", assertThrows(IllegalArgumentException::class.java) { propose(locked = 42) }.message)
    }

    @Test
    fun requiresCurrentEvidence() {
        val line = EvidenceRef(snap.id, "radio_logcat", lineNumber = 1)
        for (bad in listOf(listOf<EvidenceRef>(), listOf(key.copy(snapshotId = "old")), listOf(key.copy(feature = "BAD")),
            listOf(line.copy(lineNumber = 0)), listOf(line.copy(lineNumber = 3)), listOf(key.copy(lineNumber = 1)),
            listOf(line.copy(feature = "VOLTE")), listOf(key, line.copy(lineNumber = 3)))) {
            assertThrows(IllegalArgumentException::class.java) { propose(bad) }
        }
    }

    @Test
    fun acceptsRealConfigAndLogEvidence() {
        val refs = listOf(key, EvidenceRef(snap.id, "radio_logcat", lineNumber = 1), EvidenceRef(snap.id, "radio_logcat", lineNumber = 2))
        assertEquals(refs, propose(refs).evidence)
    }

    @Test
    fun rejectsUnknownNavigationHint() {
        val registry = DiagnosticToolRegistry(snap, null, "session", null)
        for (hint in listOf("EXEC_SHELL", "https://example.com", "UNKNOWN")) {
            assertThrows(kotlinx.serialization.SerializationException::class.java) {
                registry.prepare(tool(PROPOSE, proposalArgs(snap, hint)))
            }
        }
    }
}
