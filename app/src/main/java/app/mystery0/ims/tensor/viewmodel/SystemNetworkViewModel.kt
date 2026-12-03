package app.mystery0.ims.tensor.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.ShizukuProvider
import app.mystery0.ims.tensor.model.ApnIpv6State
import app.mystery0.ims.tensor.model.SimSelection
import app.mystery0.ims.tensor.model.validateCaptivePortalUrls
import app.mystery0.ims.tensor.privilege.PrivilegeRuntime
import app.mystery0.ims.tensor.privileged.ApnIpv6Modifier
import app.mystery0.ims.tensor.ui.CaptivePortalMode
import app.mystery0.ims.tensor.ui.CaptivePortalNotice
import app.mystery0.ims.tensor.ui.CaptivePortalReadRequest
import app.mystery0.ims.tensor.ui.CaptivePortalUiState
import app.mystery0.ims.tensor.ui.captivePortalReadRequest
import app.mystery0.ims.tensor.ui.completeCaptivePortalRead
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class ApnIpv6Notice { NONE, ENABLED, RESTORED }

data class ApnIpv6CardItem(
    val sim: SimSelection,
    val state: ApnIpv6State,
)

data class ApnIpv6UiState(
    val loading: Boolean = false,
    val busySubId: Int? = null,
    val items: List<ApnIpv6CardItem> = emptyList(),
    val error: String? = null,
    val notice: ApnIpv6Notice = ApnIpv6Notice.NONE,
)

class SystemNetworkViewModel(application: Application) : AndroidViewModel(application) {
    private val _uiState = MutableStateFlow(CaptivePortalUiState())
    val uiState = _uiState.asStateFlow()

    private val _apnIpv6State = MutableStateFlow(ApnIpv6UiState())
    val apnIpv6State = _apnIpv6State.asStateFlow()

    /** 页面自动进入和连接刷新仅更新快照，保留所有未提交输入。 */
    fun loadCaptivePortal() = readCaptivePortal(discardDraft = false)

    /** 仅从用户已确认的刷新入口调用，迟到结果仍不能覆盖新输入。 */
    fun discardDraftAndReload() = readCaptivePortal(discardDraft = true)

    private fun readCaptivePortal(discardDraft: Boolean) {
        val current = _uiState.value
        if (current.loading || current.saving) return
        val status = PrivilegeRuntime.status.value
        if (!status.isReady) {
            _uiState.value = current.copy(operationError = getApplication<Application>().getString(R.string.backend_required))
            return
        }
        val request = captivePortalReadRequest(current, status.epoch, discardDraft)
        // 同步置位，避免连续进入页面或点击刷新创建两个覆盖顺序不定的读取。
        _uiState.value = current.copy(loading = true, operationError = null, notice = CaptivePortalNotice.NONE)
        viewModelScope.launch {
            try {
                val (settings, error) = ShizukuProvider.readCaptivePortalSettings(getApplication())
                val epoch = PrivilegeRuntime.status.value.epoch
                _uiState.value = completeCaptivePortalRead(_uiState.value, request, epoch, settings, error)
                if (epoch != request.epoch && PrivilegeRuntime.status.value.isReady) loadCaptivePortal()
            } catch (cancelled: CancellationException) {
                _uiState.value = _uiState.value.copy(loading = false)
                throw cancelled
            } catch (_: Exception) {
                _uiState.value = completeCaptivePortalRead(_uiState.value, request, PrivilegeRuntime.status.value.epoch,
                    null, getApplication<Application>().getString(R.string.backend_portal_read_failed))
            }
        }
    }

    fun setMode(mode: CaptivePortalMode) {
        if (_uiState.value.mode == mode) return
        _uiState.value = editedState().copy(mode = mode)
    }

    fun setHttpUrl(value: String) {
        if (_uiState.value.httpUrl == value) return
        _uiState.value = editedState().copy(httpUrl = value)
    }

    fun setHttpsUrl(value: String) {
        if (_uiState.value.httpsUrl == value) return
        _uiState.value = editedState().copy(httpsUrl = value)
    }

    private fun editedState(): CaptivePortalUiState = _uiState.value.copy(
        draftRevision = _uiState.value.draftRevision + 1,
        httpError = null, httpsError = null, operationError = null, notice = CaptivePortalNotice.NONE,
    )

    fun saveCaptivePortal() {
        val snapshot = _uiState.value
        val backend = PrivilegeRuntime.status.value
        if (snapshot.loading || snapshot.saving || !backend.isReady) return
        val validation = if (snapshot.mode == CaptivePortalMode.CUSTOM)
            validateCaptivePortalUrls(snapshot.httpUrl, snapshot.httpsUrl) else null
        if (validation != null && !validation.isValid) {
            _uiState.value = snapshot.copy(httpError = validation.httpError, httpsError = validation.httpsError,
                operationError = null, notice = CaptivePortalNotice.NONE)
            return
        }
        val request = captivePortalReadRequest(snapshot, backend.epoch, discardDraft = true)
        _uiState.value = snapshot.copy(saving = true, operationError = null, notice = CaptivePortalNotice.NONE)
        viewModelScope.launch {
            try {
                val error = if (snapshot.mode == CaptivePortalMode.CUSTOM) {
                    ShizukuProvider.writeCaptivePortalSettings(getApplication(), requireNotNull(validation?.settings))
                } else ShizukuProvider.resetCaptivePortalSettings(getApplication())
                if (error == null) {
                    reloadAfterSave(request, if (snapshot.mode == CaptivePortalMode.CUSTOM) CaptivePortalNotice.SAVED else CaptivePortalNotice.RESET)
                } else {
                    _uiState.value = _uiState.value.copy(saving = false, operationError = error)
                }
            } catch (cancelled: CancellationException) {
                _uiState.value = _uiState.value.copy(saving = false)
                throw cancelled
            } catch (_: Exception) {
                _uiState.value = _uiState.value.copy(saving = false,
                    operationError = getApplication<Application>().getString(R.string.backend_portal_save_failed))
            }
        }
    }

    fun clearNotice() {
        if (_uiState.value.notice != CaptivePortalNotice.NONE) {
            _uiState.value = _uiState.value.copy(notice = CaptivePortalNotice.NONE)
        }
    }

    fun loadApnIpv6() {
        val current = _apnIpv6State.value
        if (current.loading || current.busySubId != null) return
        val status = PrivilegeRuntime.status.value
        if (!status.isReady) {
            _apnIpv6State.value = current.copy(
                error = getApplication<Application>().getString(R.string.backend_required),
                notice = ApnIpv6Notice.NONE,
            )
            return
        }
        _apnIpv6State.value = current.copy(loading = true, error = null, notice = ApnIpv6Notice.NONE)
        viewModelScope.launch {
            try {
                val app = getApplication<Application>()
                val simResult = ShizukuProvider.readSimInfoResult(app)
                if (simResult.error != null) {
                    _apnIpv6State.value = _apnIpv6State.value.copy(loading = false, error = simResult.error)
                    return@launch
                }
                val loaded = simResult.sims.map { sim ->
                    ApnIpv6CardItem(sim, ShizukuProvider.apnIpv6(app, sim.subId, ApnIpv6Modifier.QUERY))
                }
                _apnIpv6State.value = _apnIpv6State.value.copy(
                    loading = false,
                    items = loaded,
                    error = null,
                )
            } catch (cancelled: CancellationException) {
                _apnIpv6State.value = _apnIpv6State.value.copy(loading = false)
                throw cancelled
            } catch (_: Exception) {
                _apnIpv6State.value = _apnIpv6State.value.copy(
                    loading = false,
                    error = getApplication<Application>().getString(R.string.apn_ipv6_read_failed),
                )
            }
        }
    }

    fun enableApnIpv6(subId: Int) = runApnIpv6Action(subId, ApnIpv6Modifier.ENABLE, ApnIpv6Notice.ENABLED)

    fun restoreApnIpv6(subId: Int) = runApnIpv6Action(subId, ApnIpv6Modifier.RESTORE, ApnIpv6Notice.RESTORED)

    fun clearApnIpv6Notice() {
        if (_apnIpv6State.value.notice != ApnIpv6Notice.NONE) {
            _apnIpv6State.value = _apnIpv6State.value.copy(notice = ApnIpv6Notice.NONE)
        }
    }

    private fun runApnIpv6Action(subId: Int, action: String, successNotice: ApnIpv6Notice) {
        val current = _apnIpv6State.value
        if (current.loading || current.busySubId != null || !PrivilegeRuntime.status.value.isReady) return
        _apnIpv6State.value = current.copy(busySubId = subId, error = null, notice = ApnIpv6Notice.NONE)
        viewModelScope.launch {
            try {
                val updated = ShizukuProvider.apnIpv6(getApplication(), subId, action)
                val nextItems = _apnIpv6State.value.items.map { item ->
                    if (item.sim.subId == subId) item.copy(state = updated) else item
                }
                _apnIpv6State.value = _apnIpv6State.value.copy(
                    busySubId = null,
                    items = nextItems,
                    error = updated.error,
                    notice = if (updated.error == null) successNotice else ApnIpv6Notice.NONE,
                )
            } catch (cancelled: CancellationException) {
                _apnIpv6State.value = _apnIpv6State.value.copy(busySubId = null)
                throw cancelled
            } catch (_: Exception) {
                _apnIpv6State.value = _apnIpv6State.value.copy(
                    busySubId = null,
                    error = getApplication<Application>().getString(R.string.apn_ipv6_write_failed),
                )
            }
        }
    }

    private suspend fun reloadAfterSave(request: CaptivePortalReadRequest, notice: CaptivePortalNotice) {
        val (settings, error) = ShizukuProvider.readCaptivePortalSettings(getApplication())
        val epoch = PrivilegeRuntime.status.value.epoch
        val next = completeCaptivePortalRead(_uiState.value, request, epoch, settings, error)
        // 保存期间新编辑的输入继续保留；成功通知只代表本次已确认写入。
        _uiState.value = if (request.epoch == epoch && settings != null && error == null) next.copy(notice = notice) else next
    }
}
