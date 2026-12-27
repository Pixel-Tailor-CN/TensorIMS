package app.mystery0.ims.tensor.viewmodel

import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.mystery0.ims.tensor.Application
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.ai.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException

class AiDiagnosisViewModel(application: android.app.Application) : AndroidViewModel(application) {
    val session = (application as Application).aiSessionManager
    private val config = MutableStateFlow<AiProviderConfig?>(null)
    val provider = config.asStateFlow()
    private val claimed = MutableStateFlow<Set<String>>(emptySet())
    val consumed = claimed.asStateFlow()
    fun markClaimed(id: String) { claimed.value += id }

    val loaded = MutableStateFlow(false)
    private val storeFailure = MutableStateFlow(false)
    val unreadableProvider = storeFailure.asStateFlow()
    val consent = MutableStateFlow(false)
    val error = MutableStateFlow<Int?>(null)
    private val retry = MutableStateFlow<DiagnosisTurn?>(null)
    val retryable = retry.asStateFlow()
    val stoppedAt = MutableStateFlow<Int?>(null)
    val draft = MutableStateFlow("")
    private var generation: Job? = null

    init {
        viewModelScope.launch {
            try {
                update(withContext(Dispatchers.IO) { session.providers.load() })
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                storeFailure.value = true
                error.value = R.string.ai_store_error
            } finally {
                loaded.value = true
            }
        }
    }

    private suspend fun update(value: AiProviderConfig?) {
        consent.value = value != null && withContext(Dispatchers.IO) { session.providers.isConfirmed(value) }
        config.value = value
        storeFailure.value = false
    }

    suspend fun prepare(
        url: String, model: String, key: String?, stream: Boolean, confirmed: Boolean,
        lookupLimits: AiLookupLimits = AiLookupLimits.RECOMMENDED,
    ) = withContext(Dispatchers.IO) {
        session.providers.prepare(url, model, key, stream, confirmed, lookupLimits)
    }

    suspend fun save(value: AiProviderConfig?) {
        val previous = config.value
        session.saveProvider(value)
        if (previous?.providerSessionFingerprint != value?.providerSessionFingerprint) {
            draft.value = ""
            stoppedAt.value = null
        }
        update(value)
        retry.value = null
        error.value = null
    }

    private fun action(block: suspend () -> Unit) = viewModelScope.launch {
        retry.value = null
        error.value = null
        try {
            block()
        } catch (_: TimeoutCancellationException) {
            error.value = R.string.ai_timeout
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error.value = failureMessage(e)
        }
    }

    fun focusSim(id: Int?) {
        if (!session.state.value.busy) session.focus(id)
    }

    fun capture() {
        action {
            try { session.capture() } catch (e: Exception) {
                if (e is CancellationException) throw e
                error.value = R.string.ai_capture_failed
            }
        }
    }

    fun clear() {
        action {
            session.clear()
            draft.value = ""
            stoppedAt.value = null
        }
    }

    fun send(text: String, fingerprint: String, confirm: Boolean) {
        if (generation?.isActive == true || config.value?.providerSessionFingerprint != fingerprint) return
        generation = action {
            if (confirm) {
                withContext(Dispatchers.IO) { session.providers.confirm(fingerprint) }
                consent.value = true
            }
            if (config.value?.providerSessionFingerprint != fingerprint) return@action
            if (draft.value == text) draft.value = ""
            val previousCount = session.state.value.turns.size
            try {
                session.send(text)
            } catch (e: java.io.IOException) {
                // 只允许用户手动重试建连前的失败。超时、断流及工具执行后的请求均不重试。
                if (e is java.net.UnknownHostException || e is java.net.ConnectException) {
                    retry.value = session.state.value.turns.getOrNull(previousCount)?.takeIf {
                        it.incomplete && it.traces.isEmpty() && it.answer.isEmpty()
                    }
                }
                throw e
            }
        }
    }

    override fun onCleared() {
        session.stop()
        super.onCleared()
    }

    fun stop() {
        if (generation?.isActive == true) {
            stoppedAt.value = session.state.value.turns.lastIndex
            generation?.cancel()
        }
    }

    fun failureMessage(e: Exception) = when {
        e is SSLException -> R.string.ai_tls
        e is SocketTimeoutException || e is TimeoutCancellationException -> R.string.ai_timeout
        e.message in setOf("HTTP 401", "HTTP 403") -> R.string.ai_auth
        e.message == "Redirect rejected" -> R.string.ai_redirect
        e.message in setOf("HTTP 404", "HTTP 405") -> R.string.ai_missing_api
        e is java.io.EOFException -> R.string.ai_incomplete
        e is IllegalArgumentException || e.message in setOf("Provider error", "HTTP 400", "HTTP 422") -> R.string.ai_protocol
        else -> R.string.ai_network
    }
}
