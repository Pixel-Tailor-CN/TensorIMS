package app.mystery0.ims.tensor.viewmodel

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.mystery0.ims.tensor.ConfigurationOperations
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.ShizukuProvider
import app.mystery0.ims.tensor.model.DraftImportCoordinator
import app.mystery0.ims.tensor.model.DraftImportStatus
import app.mystery0.ims.tensor.model.PendingDraftImport
import app.mystery0.ims.tensor.privilege.PrivilegeRuntime
import app.mystery0.ims.tensor.model.Feature
import app.mystery0.ims.tensor.model.FeatureValue
import app.mystery0.ims.tensor.model.ImsEditorState
import app.mystery0.ims.tensor.model.TargetConfigSnapshot
import app.mystery0.ims.tensor.model.extractCustomPresetTargets
import app.mystery0.ims.tensor.model.mergedApplySnapshots
import app.mystery0.ims.tensor.model.stageTargetEdits
import app.mystery0.ims.tensor.model.commonValues
import app.mystery0.ims.tensor.model.refreshedTargetState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 当前快照与待应用目标分离；切卡后忽略旧结果，但完成已发出的写入和历史记录。 */
class ImsConfigViewModel(private val app: Application) : AndroidViewModel(app) {
    private val repository = (app as app.mystery0.ims.tensor.Application).autoRestore.repository
    private val _state = MutableStateFlow(ImsEditorState())
    val state = _state.asStateFlow()
    private val _customPreset = MutableStateFlow(repository.loadCustomPreset())
    val customPreset = _customPreset.asStateFlow()
    private val generation get() = imports.generation
    private var shizukuReady = false

    private val session get() = (app as app.mystery0.ims.tensor.Application).aiSessionManager
    private val imports = DraftImportCoordinator({ session.claim(it) }, { session.isCurrent(it) })
    val draftImportStatus = imports.draftImportStatus
    fun acknowledgeImport() = imports.acknowledge()
    /** 只在用户确认丢弃后用于导航至重置选项，不触发任何系统操作。 */
    fun discardForNavigation() {
        check(!_state.value.applying)
        imports.advance()
        imports.finishImport(DraftImportStatus.EXPIRED)
        _state.value = ImsEditorState()
    }
    fun hasDraftConflict() = imports.hasDraftConflict(state.value)

    fun enqueueDraftImport(request: PendingDraftImport, discardConfirmed: Boolean = false): DraftImportStatus {
        val result = imports.enqueue(request, state.value, PrivilegeRuntime.status.value, discardConfirmed)
        if (result == DraftImportStatus.PENDING) _state.value = ImsEditorState(subId = request.subId, loading = true)
        return result
    }

    /** 只清理成功重置的当前目标，迟到结果不能覆盖用户切换后的草稿。 */
    fun reloadAfterReset(subId: Int, success: Boolean) {
        if (_state.value.subId != subId) return
        imports.finishImport(DraftImportStatus.EXPIRED)
        if (success) {
            load(subId, shizukuReady, discardEdits = true)
        } else {
            // 失败可能发生在部分写入之后：保留草稿，但旧快照不能继续作为写入依据。
            imports.advance()
            _state.value = _state.value.copy(loading = false, applying = false, applied = false,
                snapshots = _state.value.snapshots.map { it.copy(error = "Reset did not complete") },
                error = app.getString(R.string.nav_reset_failed_snapshot))
        }
    }

    fun load(subId: Int?, ready: Boolean, discardEdits: Boolean = false) {
        shizukuReady = ready
        imports.selection(subId, ready, discardEdits)
        val importing = imports.importing
        if (subId == null) {
            imports.advance()
            _state.value = ImsEditorState(subId = null)
            return
        }
        val sameSelection = _state.value.subId == subId
        if (!ready) {
            if (!sameSelection) {
                imports.advance()
                _state.value = ImsEditorState(subId = subId)
            } else if (!_state.value.applying) {
                // 后端失联或进入恢复态时保留同卡草稿与错误详情，不把 loading 卡在 true，
                // 也不在 apply() 收尾期间自增 generation 以免吞掉真实失败原因。
                _state.value = _state.value.copy(loading = false)
            }
            return
        }
        val previous = if (!discardEdits && sameSelection) _state.value else ImsEditorState(subId = subId)
        val request = imports.advance()
        _state.value = previous.copy(loading = true, applying = false, applied = false, error = null)
        viewModelScope.launch {
            try {
                val snapshots = ConfigurationOperations.run {
                    if (request != generation || !shizukuReady) return@run emptyList()
                    if (importing) {
                        val active = ShizukuProvider.readSimInfoResult(app)
                        if (active.error != null || active.sims.none { it.subId == subId } ||
                            !PrivilegeRuntime.status.value.isReady) return@run emptyList()
                    }
                    val ids = if (subId == -1) ShizukuProvider.readSimInfoList(app).map { it.subId }
                        else listOf(subId)
                    ids.map { ShizukuProvider.readTargetConfig(app, it) }
                }
                if (request != generation) return@launch
                val fresh = refreshedTargetState(previous, snapshots).copy(
                    error = if (snapshots.isEmpty()) app.getString(R.string.ims_no_active_sim)
                        else snapshots.filter { it.error != null }.joinToString("\n") {
                            "SIM ${it.subId}: ${it.error}"
                        }.ifBlank { null })
                imports.consume(request, fresh, PrivilegeRuntime.status.value)?.let { _state.value = it }
            } catch (cancelled: CancellationException) {
                if (request == generation && importing) {
                    imports.failed(request)
                    _state.value = _state.value.copy(loading = false)
                }
                throw cancelled
            } catch (e: Exception) {
                Log.e("ImsConfigViewModel", "Configuration read failed", e)
                if (request == generation) {
                    imports.failed(request)
                    _state.value = _state.value.copy(loading = false, error = e.message)
                }
            }
        }
    }

    fun edit(feature: Feature, value: FeatureValue) = editAll(mapOf(feature to value))

    fun editAll(values: Map<Feature, FeatureValue>) {
        val current = _state.value
        if (!current.ready || current.applying || ConfigurationOperations.busy.value || !shizukuReady) return
        val staged = stageTargetEdits(current, values)
        _state.value = current.copy(edits = staged.edits, applied = false,
            notice = if (staged.skipped) R.string.ims_some_targets_skipped else null)
    }

    fun loadHistory() {
        val current = _state.value
        if (current.subId == null || !current.ready || current.applying) return
        val histories = current.snapshots.map { repository.loadTargetsForSim(it.subId, it.identity).orEmpty() }
        val targets = commonValues(histories)
        if (targets.isNullOrEmpty()) {
            _state.value = current.copy(notice = R.string.ims_no_history)
        } else editAll(targets)
    }

    /** 将当前页面显示的完整配置（已读取值加草稿）显式保存为全局唯一的自定义预设。 */
    fun saveCustomPreset() {
        val current = _state.value
        if (!current.ready || current.applying || ConfigurationOperations.busy.value || !shizukuReady) return
        val histories = current.snapshots.map { repository.loadTargetsForSim(it.subId, it.identity).orEmpty() }
        val targets = extractCustomPresetTargets(current, commonValues(histories))
        val saved = repository.saveCustomPreset(targets)
        if (saved == null) {
            _state.value = current.copy(notice = R.string.custom_preset_nothing_to_save)
        } else {
            _customPreset.value = saved
            _state.value = current.copy(notice = R.string.custom_preset_saved)
        }
    }

    fun clearCustomPreset() {
        val current = _state.value
        if (current.applying || ConfigurationOperations.busy.value) return
        repository.clearCustomPreset()
        _customPreset.value = null
        _state.value = current.copy(notice = R.string.custom_preset_deleted)
    }

    fun apply() {
        val current = _state.value
        if (!current.ready || current.applying || current.edits.isEmpty() || !shizukuReady ||
            ConfigurationOperations.busy.value) return
        val request = generation
        val targets = current.edits.toMap()
        _state.value = current.copy(applying = true, error = null, notice = null, applied = false)
        viewModelScope.launch {
            val results = mutableListOf<TargetConfigSnapshot>()
            try {
                ConfigurationOperations.run {
                    if (current.subId == -1) {
                        val activeIds = ShizukuProvider.readSimInfoList(app).map { it.subId }.toSet()
                        check(activeIds == current.snapshots.map { it.subId }.toSet()) {
                            app.getString(R.string.ims_sim_list_changed)
                        }
                    }
                    for (snapshot in current.snapshots) {
                        if (request != generation || !shizukuReady) break
                        val result = ShizukuProvider.applyTargetConfig(app, snapshot.subId, snapshot.identity, targets)
                        results += result
                        if (result.error == null) {
                            repository.saveTargets(snapshot.subId, targets, result.identity, result.historyValues)
                            repository.markManualApply(listOf(snapshot.subId))
                        }
                    }
                }
                if (request != generation) return@launch
                val failed = results.filter { it.error != null }
                val complete = results.size == current.snapshots.size && failed.isEmpty()
                _state.value = current.copy(
                    snapshots = mergedApplySnapshots(current.snapshots, results),
                    edits = if (complete) emptyMap() else targets,
                    applying = false,
                    applied = complete,
                    error = if (complete) null else app.getString(R.string.ims_apply_incomplete) + "\n" +
                        failed.joinToString("\n") { "SIM ${it.subId}: ${it.error}" },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                Log.e("ImsConfigViewModel", "Configuration apply failed", e)
                if (request == generation) _state.value = current.copy(error = e.message)
            }
        }
    }
}
