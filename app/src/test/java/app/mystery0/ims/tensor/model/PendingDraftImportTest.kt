package app.mystery0.ims.tensor.model

import org.junit.Assert.*
import org.junit.Test
import app.mystery0.ims.tensor.ai.fv
import app.mystery0.ims.tensor.model.Feature.*
import app.mystery0.ims.tensor.model.DraftImportStatus.*
import app.mystery0.ims.tensor.privilege.*

class PendingDraftImportTest {

    private val card = baselineCard()
    private fun editor(config: TargetConfigSnapshot) = ImsEditorState(config.subId, listOf(config))
    private val fresh = editor(card)
    private fun rejected(expected: DraftImportStatus, state: ImsEditorState = fresh,
        request: PendingDraftImport = pending(), epoch: Long = 9) {
        val result = request.resolve(state, epoch)
        assertEquals(expected, result.first)
        assertTrue(result.second.isEmpty())
    }

    @Test
    fun loadsOnlyAfterMatchingFreshRead() {
        val (status, edits) = pending().resolve(fresh, 9)
        assertEquals(LOADED, status)
        assertEquals(mapOf(VOLTE to fv(true)), edits)
    }

    @Test
    fun rejectsAllSimSelection() {
        rejected(WRONG_SIM, fresh.copy(subId = -1))
    }

    @Test
    fun rejectsDifferentSubscription() {
        rejected(WRONG_SIM, editor(card.copy(subId = 42)))
    }

    @Test
    fun rejectsReusedSubIdWithDifferentIdentity() {
        rejected(WRONG_SIM, editor(card.copy(identity = "B")))
    }

    @Test
    fun rejectsBackendEpochChange() {
        rejected(BACKEND_CHANGED, epoch = 10)
    }

    @Test
    fun rejectsReadFailure() {
        rejected(READ_FAILED, ImsEditorState(17))
        rejected(READ_FAILED, editor(card.copy(error = "unreadable")))
        rejected(READ_FAILED, fresh.copy(loading = true))
    }

    @Test
    fun reportsAlreadyMatchedWithoutEdits() {
        rejected(ALREADY_MATCHED, editor(card.copy(values = mapOf(VOLTE to fv(true)))))
    }

    @Test
    fun rejectsPartialBaselineDrift() {
        rejected(BASELINE_CHANGED, editor(card.copy(values = card.values + (VT to fv(true)))),
            pending(mapOf(VOLTE to fv(true), VT to fv(true))))
    }

    @Test
    fun ignoresUnrelatedFeatureChanges() {
        val other = editor(card.copy(values = card.values + (VT to fv(true))))
        assertEquals(LOADED to mapOf(VOLTE to fv(true)), pending().resolve(other, 9))
    }

    @Test
    fun checksLinkedNrBaseline() {
        rejected(BASELINE_CHANGED, editor(card.copy(values = card.values + (FIVE_G_NR_MODE to fv(2)))),
            pending(mapOf(FIVE_G_NR to fv(true), FIVE_G_NR_MODE to fv(1))))
    }

    @Test
    fun rejectsLostSupportOrRecoveryChange() {
        rejected(UNSUPPORTED, editor(card.copy(values = card.values - VOLTE)))
        rejected(UNSUPPORTED, editor(card.copy(values = card.values + (VOLTE to fv(true)),
            recovery = mapOf(VOLTE to ConfigRecovery.RESET_REQUIRED))), pending(mapOf(VOLTE to fv(false)),
            card.values + (VOLTE to fv(true))))
    }

    @Test
    fun rejectsExistingUnsavedEdits() {
        val edits = mapOf(VT to fv(true))
        val previous = fresh.copy(edits = edits)
        rejected(CONFLICT, previous)
        assertEquals(edits, previous.edits)
    }
}

internal fun baselineCard(): TargetConfigSnapshot {
    val values = mapOf(VOLTE to fv(false), VT to fv(false), FIVE_G_NR to fv(false), FIVE_G_NR_MODE to fv(1))
    return TargetConfigSnapshot(17, "A", values, recovery = values.keys.associateWith { ConfigRecovery.SWITCH })
}

internal fun pending(targets: Map<Feature, FeatureValue> = mapOf(VOLTE to fv(true)),
    baseline: Map<Feature, FeatureValue> = baselineCard().values) =
    PendingDraftImport("request", "session", "snapshot", 17, "A", 9, baseline, targets, 1000)
