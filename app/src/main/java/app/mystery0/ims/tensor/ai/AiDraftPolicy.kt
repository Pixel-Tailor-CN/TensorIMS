package app.mystery0.ims.tensor.ai

import app.mystery0.ims.tensor.model.*
import app.mystery0.ims.tensor.model.Feature.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*
import java.util.UUID

enum class NavigationHint { NONE, OPEN_APN_IPV6, OPEN_PERSISTENT_VOLTE, OPEN_IMS_CONFIG_FOR_RESET }

@Serializable
data class EvidenceRef(
    val snapshotId: String,
    val source: String,
    val feature: String? = null,
    val lineNumber: Int? = null,
)

class DraftSuggestion internal constructor(
    val pending: PendingDraftImport,
    val alias: String,
    val summary: String,
    val evidence: List<EvidenceRef>,
    val navigationHint: NavigationHint,
    val preservedMode: Boolean,
    val targetLabel: String,
)

object AiDraftPolicy {
    val allowed = setOf(VOLTE, VOWIFI, VOWIFI_ROAMING, VT, VONR, CROSS_SIM, UT,
        ENHANCED_4G_LTE, USSD_METHOD, FIVE_G_NR, FIVE_G_NR_MODE)
    private val nr = setOf(FIVE_G_NR, FIVE_G_NR_MODE)

    fun relatedKeys(keys: Set<Feature>) = if (keys.any { it in nr }) keys + nr else keys

    fun validate(card: TargetConfigSnapshot, changes: Map<Feature, FeatureValue>): Map<Feature, FeatureValue> {
        require(card.subId >= 0 && card.identity.isNotBlank() && card.error == null) { "INVALID_SIM" }
        require(changes.size in 1..6) { "CHANGE_LIMIT" }
        val targets = changes.toMutableMap()
        val mode = card.values[FIVE_G_NR_MODE]
        val enabled = changes[FIVE_G_NR]?.data ?: card.values[FIVE_G_NR]?.data
        if (FIVE_G_NR_MODE in changes) require(enabled == true) { "NR_DISABLED" }
        if (changes[FIVE_G_NR]?.data == true && mode != null && mode.data in setOf(1, 2)) {
            targets.putIfAbsent(FIVE_G_NR_MODE, mode)
        }
        require(targets.size <= 6) { "CHANGE_LIMIT" }
        require(card.values.keys.containsAll(relatedKeys(targets.keys))) { "UNSUPPORTED" }
        for ((feature, value) in targets) {
            require(feature in allowed && CarrierConfigChoices.isValidTarget(feature, value)) { "INVALID_TARGET" }
            val recovery = card.recovery[feature] ?: ConfigRecovery.RESET_REQUIRED
            require(recovery != ConfigRecovery.RESET_REQUIRED || value.data != false) { "RESET_REQUIRED" }
        }
        return targets.toMap()
    }

    internal fun propose(
        snapshot: DiagnosticSnapshot,
        sessionId: String,
        lockedSubId: Int?,
        alias: String,
        changes: JsonObject,
        summary: String,
        evidence: List<EvidenceRef>,
        hint: NavigationHint,
    ): DraftSuggestion {
        val sim = snapshot.policy.cards[alias] ?: error("UNKNOWN_SIM")
        val config = sim.config ?: error("CONFIG_UNAVAILABLE")
        require(config.subId == sim.sim.subId && (lockedSubId == null || lockedSubId == config.subId)) { "WRONG_SIM" }
        require(summary.isNotBlank() && summary.length <= 1024 && evidence.size in 1..12) { "INVALID_EVIDENCE" }
        for (ref in evidence) {
            require(ref.snapshotId == snapshot.id) { "STALE_EVIDENCE" }
            if (ref.source == "carrier_config") {
                require(ref.lineNumber == null && config.values.keys.any { it.name == ref.feature }) { "INVALID_KEY" }
            } else {
                val source = DiagnosticSource.parse(ref.source)
                val lines = snapshot.overview.sources[ref.source]?.lines ?: 0
                require(ref.feature == null && ref.lineNumber != null && ref.lineNumber in 1..lines &&
                    snapshot.directory.resolve(source.fileName).isFile) { "INVALID_LINE" }
            }
        }
        val requested = changes.entries.associate { (key, element) ->
            val feature = allowed.firstOrNull { it.name == key } ?: error("FORBIDDEN_FEATURE")
            val value = element.jsonPrimitive
            require(!value.isString) { "INVALID_TYPE" }
            val data = value.booleanOrNull ?: value.intOrNull ?: error("INVALID_TYPE")
            feature to FeatureValue(data, feature.valueType)
        }
        val targets = validate(config, requested)
        val baseline = config.values.filterKeys { it in relatedKeys(targets.keys) }
        val pending = PendingDraftImport(UUID.randomUUID().toString(), sessionId, snapshot.id, config.subId,
            config.identity, snapshot.manifest.epoch, baseline, targets, System.currentTimeMillis())
        return DraftSuggestion(pending, alias, snapshot.policy.outbound(summary), evidence, hint,
            FIVE_G_NR_MODE in targets && FIVE_G_NR_MODE !in requested, sim.sim.showTitle)
    }
}
