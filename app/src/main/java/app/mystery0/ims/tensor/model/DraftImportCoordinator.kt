package app.mystery0.ims.tensor.model

import app.mystery0.ims.tensor.privilege.BackendStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 在编辑器所属线程串行使用。只有发起读取的代际仍有效时才能结束交接。 */
internal class DraftImportCoordinator(
    private val claim: (PendingDraftImport) -> Boolean,
    private val isCurrent: (PendingDraftImport) -> Boolean,
) {
    var generation = 0
        private set
    val importing get() = pending != null
    fun advance() = ++generation
    fun acknowledge() {
        if (!importing) importState.value = DraftImportStatus.IDLE
    }

    fun selection(subId: Int?, ready: Boolean, discardEdits: Boolean) {
        pending?.let {
            if (subId != it.subId || !ready || discardEdits) {
                ++generation
                finishImport(when {
                    subId != it.subId -> DraftImportStatus.WRONG_SIM
                    !ready -> DraftImportStatus.BACKEND_CHANGED
                    else -> DraftImportStatus.EXPIRED
                })
            }
        }
    }

    fun failed(token: Int) {
        if (generation == token) finishImport(DraftImportStatus.READ_FAILED)
    }

    private var pending: PendingDraftImport? = null
    private val importState = MutableStateFlow(DraftImportStatus.IDLE)
    val draftImportStatus = importState.asStateFlow()

    fun hasDraftConflict(state: ImsEditorState) = state.edits.isNotEmpty()

    /** 与 load、edit 同在主线程串行执行。确认丢弃前不切卡、不领取、不触碰旧草稿。 */
    fun enqueue(request: PendingDraftImport, state: ImsEditorState, backend: BackendStatus,
        discardConfirmed: Boolean = false): DraftImportStatus {
        val status = when {
            pending != null || state.applying -> DraftImportStatus.BUSY
            request.subId < 0 || request.identityDigest.isBlank() -> DraftImportStatus.WRONG_SIM
            !backend.isReady || backend.epoch != request.backendEpoch -> DraftImportStatus.BACKEND_CHANGED
            hasDraftConflict(state) && !discardConfirmed -> DraftImportStatus.CONFLICT
            !claim(request) -> DraftImportStatus.EXPIRED
            else -> {
                ++generation
                pending = request
                DraftImportStatus.PENDING
            }
        }
        if (pending == null || status == DraftImportStatus.PENDING) importState.value = status
        return status
    }

    fun finishImport(status: DraftImportStatus) {
        if (pending == null) return
        pending = null
        importState.value = status
    }

    fun consume(token: Int, fresh: ImsEditorState, backend: BackendStatus): ImsEditorState? {
        if (token != generation) return null
        val request = pending ?: return fresh
        if (!backend.isReady) {
            finishImport(DraftImportStatus.BACKEND_CHANGED)
            return fresh
        }
        if (!isCurrent(request)) {
            finishImport(DraftImportStatus.EXPIRED)
            return fresh
        }
        val (status, edits) = request.resolve(fresh, backend.epoch)
        finishImport(status)
        return if (status == DraftImportStatus.LOADED) fresh.copy(edits = edits) else fresh
    }

}
