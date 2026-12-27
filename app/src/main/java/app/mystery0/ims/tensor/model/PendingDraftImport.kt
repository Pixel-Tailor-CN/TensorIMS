package app.mystery0.ims.tensor.model

import app.mystery0.ims.tensor.ai.AiDraftPolicy

enum class DraftImportStatus {
    IDLE, CONFLICT, PENDING, LOADED, ALREADY_MATCHED, EXPIRED, WRONG_SIM, BACKEND_CHANGED,
    READ_FAILED, BASELINE_CHANGED, UNSUPPORTED, BUSY,
}

class PendingDraftImport internal constructor(
    val requestId: String,
    val sessionId: String,
    val snapshotId: String,
    val subId: Int,
    val identityDigest: String,
    val backendEpoch: Long,
    val baselineValues: Map<Feature, FeatureValue>,
    val targets: Map<Feature, FeatureValue>,
    val createdAt: Long,
) {
    /** 只对一次成功的实时单卡回读作决定。返回非 LOADED 状态时不产生任何部分编辑。 */
    fun resolve(fresh: ImsEditorState, epoch: Long): Pair<DraftImportStatus, Map<Feature, FeatureValue>> {
        fun reject(status: DraftImportStatus) = status to emptyMap<Feature, FeatureValue>()
        if (epoch != backendEpoch) return reject(DraftImportStatus.BACKEND_CHANGED)
        val card = fresh.snapshots.singleOrNull() ?: return reject(DraftImportStatus.READ_FAILED)
        if (!fresh.ready || fresh.error != null) return reject(DraftImportStatus.READ_FAILED)
        if (subId < 0 || subId != fresh.subId || card.subId != subId ||
            identityDigest.isBlank() || card.identity != identityDigest) return reject(DraftImportStatus.WRONG_SIM)
        if (fresh.edits.isNotEmpty()) return reject(DraftImportStatus.CONFLICT)
        val keys = AiDraftPolicy.relatedKeys(targets.keys)
        if (keys.any { it !in baselineValues || it !in card.values }) return reject(DraftImportStatus.UNSUPPORTED)
        val matched = targets.all { (key, value) -> card.values[key] == value }
        if (!matched && keys.any { baselineValues[it] != card.values[it] }) return reject(DraftImportStatus.BASELINE_CHANGED)
        val valid = runCatching { AiDraftPolicy.validate(card, targets) }.getOrNull()
            ?: return reject(DraftImportStatus.UNSUPPORTED)
        if (matched) return reject(DraftImportStatus.ALREADY_MATCHED)
        if (valid != targets) return reject(DraftImportStatus.UNSUPPORTED)
        val staged = stageTargetEdits(fresh, targets)
        if (staged.skipped || staged.edits != targets) return reject(DraftImportStatus.UNSUPPORTED)
        return DraftImportStatus.LOADED to staged.edits
    }
}
