package app.mystery0.ims.tensor.ai

import android.content.Context
import app.mystery0.ims.tensor.diagnostics.DiagnosticCaptureEngine
import app.mystery0.ims.tensor.model.PendingDraftImport
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

data class ToolTrace(val tool: String, val result: String, val arguments: String)
data class SnapshotUpdate(val index: Int, val time: Long, val snapshotId: String)
data class Evidence(val time: Long, val lines: List<Pair<Int, String>>)

data class DiagnosisTurn(
    val question: String,
    val snapshotId: String,
    val limited: Boolean = false,
    val answer: String = "",
    val traces: List<ToolTrace> = emptyList(),
    val suggestion: DraftSuggestion? = null,
    val incomplete: Boolean = true,
    val unlimited: Boolean = false,
)

data class DiagnosisState(
    val sessionId: String = UUID.randomUUID().toString(),
    val snapshot: SnapshotOverview? = null,
    val hasPrevious: Boolean = false,
    val lockedSubId: Int? = null,
    val turns: List<DiagnosisTurn> = emptyList(),
    val updates: List<SnapshotUpdate> = emptyList(),
    val previous: SnapshotOverview? = null,
    val epoch: Long = 0,
    val runningTool: String? = null,
    val generating: Boolean = false,
    val capturing: Boolean = false,
    val busy: Boolean = false,
)

/** 会话持有者仅保存进程内历史。没有自行启动的网络任务，调用方取消会直接传递至连接。 */
class AiSessionManager internal constructor(
    val providers: AiProviderRepository,
    private val client: ChatCompletionClient,
    private val clock: () -> Long,
    storeFactory: () -> DiagnosticSnapshotStore,
) {
    internal constructor(context: Context) : this(AiProviderRepository(context),
        ChatCompletionClient(UrlTransport(context)), System::currentTimeMillis, { DiagnosticSnapshotStore(context) })
    val captureBusy = DiagnosticCaptureEngine.busy
    private val mutex = Mutex()
    private val active = AtomicReference<Job?>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val storage = scope.async { storeFactory() }
    private val mutable = MutableStateFlow(DiagnosisState())
    val state = mutable.asStateFlow()
    private val history = mutableListOf<List<ChatMessage>>()
    private var fingerprint: String? = null
    private var expires: Job? = null
    private val claimed = mutableSetOf<String>()

    fun stop() = active.get()?.cancel()

    private suspend fun <T> runExclusive(action: suspend (DiagnosticSnapshotStore) -> T): T =
        withContext(Dispatchers.IO) {
            check(mutex.tryLock()) { "Session busy" }
            val job = currentCoroutineContext().job
            try {
                active.set(job)
                mutable.value = mutable.value.copy(busy = true)
                val store = storage.await()
                expire(store)
                action(store)
            } finally {
                synchronized(active) {
                    active.compareAndSet(job, null)
                    mutable.value = mutable.value.copy(busy = false, runningTool = null, generating = false, capturing = false)
                }
                mutex.unlock()
            }
        }

    private fun reset(store: DiagnosticSnapshotStore) {
        expires?.cancel()
        expires = null
        history.clear()
        synchronized(claimed) {
            claimed.clear()
            mutable.value = DiagnosisState(busy = mutable.value.busy)
        }
        store.clear()
    }

    private fun expire(store: DiagnosticSnapshotStore) {
        store.expire(clock())
        if (store.currentSnapshot == null && mutable.value.snapshot != null) reset(store)
        else mutable.value = mutable.value.copy(hasPrevious = store.previousSnapshot != null, previous = store.previousSnapshot?.overview)
    }

    private fun scheduleExpiry(store: DiagnosticSnapshotStore) {
        expires?.cancel()
        // 采集正在持锁，直接确定首次到期时间。启动计时器不能与下一次用户操作抢锁。
        fun oldestStart() = (store.previousSnapshot ?: store.currentSnapshot)?.overview?.startedAt
        val first = oldestStart() ?: return
        expires = scope.launch {
            var start = first
            while (isActive) {
                delay((start + SESSION_TTL - clock()).coerceAtLeast(1))
                start = mutex.withLock {
                    expire(store)
                    oldestStart()
                } ?: break
            }
        }
    }

    suspend fun clear() {
        stop()
        withContext(Dispatchers.IO) { mutex.withLock { reset(storage.await()) } }
    }

    suspend fun saveProvider(config: AiProviderConfig?) {
        // 页面检查后若恰好开始新任务，等待会话锁，避免保存或清除配置误停生成。
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val store = storage.await()
                val old = fingerprint ?: runCatching { providers.load()?.providerSessionFingerprint }.getOrNull()
                if (config == null) providers.clear() else providers.save(config)
                fingerprint = config?.providerSessionFingerprint
                if (config == null || old != null && old != fingerprint) reset(store)
            }
        }
    }

    suspend fun fetchModels(prepared: AiProviderConfig) = runExclusive { client.fetchModels(prepared) }

    /** 关注卡只涉及内存。若采集或对话已持锁，保持原目标，不排队改变下一轮的关注卡。 */
    fun focus(subId: Int?) {
        if (subId != null && subId < 0 || !mutex.tryLock()) return
        try {
            mutable.value = mutable.value.copy(lockedSubId = subId)
        } finally {
            mutex.unlock()
        }
    }

    suspend fun capture(): SnapshotOverview = runExclusive { store ->
        mutable.value = mutable.value.copy(capturing = true)
        val snapshot = store.capture()
        val old = state.value
        val updates = if (old.turns.isEmpty()) old.updates else old.updates +
            SnapshotUpdate(old.turns.size, snapshot.overview.endedAt, snapshot.id)
        mutable.value = old.copy(snapshot = snapshot.overview, hasPrevious = store.previousSnapshot != null,
            previous = store.previousSnapshot?.overview, epoch = snapshot.manifest.epoch, updates = updates)
        scheduleExpiry(store)
        snapshot.overview
    }

    /** 仅当前会话实际生成且尚未领取的建议可以交给编辑器。 */
    internal fun isCurrent(request: PendingDraftImport): Boolean {
        val now = state.value
        return now.sessionId == request.sessionId && now.snapshot?.snapshotId == request.snapshotId &&
            (now.lockedSubId == null || now.lockedSubId == request.subId) &&
            clock() - now.snapshot.startedAt in 0 until SESSION_TTL &&
            now.turns.any { it.suggestion?.pending === request }
    }

    internal fun claim(request: PendingDraftImport): Boolean = synchronized(claimed) {
        isCurrent(request) && claimed.add(request.requestId)
    }

    /** 证据只按来源代际查找，即使用户在查看期间重新采集也不能串到同名新文件。 */
    suspend fun evidence(ref: EvidenceRef, alias: String?): Evidence? = withContext(Dispatchers.IO) {
        val store = storage.await()
        val snapshot = listOfNotNull(store.currentSnapshot, store.previousSnapshot).firstOrNull {
            it.id == ref.snapshotId && clock() - it.overview.startedAt in 0 until SESSION_TTL
        } ?: return@withContext null
        val lines = if (ref.source == "carrier_config") {
            val config = snapshot.manifest.configs[alias] ?: return@withContext null
            val value = config[ref.feature] ?: return@withContext null
            listOf(0 to snapshot.policy.filter(value).toString())
        } else {
            val number = ref.lineNumber ?: return@withContext null
            val source = DiagnosticSource.parseOrNull(ref.source) ?: return@withContext null
            try {
                snapshot.directory.resolve(source.fileName).useLines { seq ->
                    seq.withIndex().drop((number - 4).coerceAtLeast(0)).takeWhile { it.index < number + 3 }
                        .map { it.index + 1 to snapshot.policy.outbound(it.value) }.toList()
                }
            } catch (_: java.io.IOException) { return@withContext null }
        }
        if (lines.none { it.first == (ref.lineNumber ?: 0) } || !snapshot.directory.isDirectory) null
        else Evidence(snapshot.overview.startedAt, lines)
    }

    suspend fun send(question: String) = runExclusive { store ->
        require(question.isNotBlank() && question.length <= 8192)
        val provider = requireNotNull(providers.load())
        if (fingerprint != null && fingerprint != provider.providerSessionFingerprint) reset(store)
        fingerprint = provider.providerSessionFingerprint
        check(providers.isConfirmed(provider)) { "Consent required" }
        val snapshot = requireNotNull(store.currentSnapshot)
        val previous = store.previousSnapshot
        val locked = state.value.lockedSubId
        val alias = locked?.let { id -> snapshot.policy.cards.entries.singleOrNull { it.value.sim.subId == id }?.key
            ?: "当前关注的 SIM 无快照数据，不能生成建议" }
        val registry = DiagnosticToolRegistry(snapshot, previous, state.value.sessionId, locked)
        val filtered = snapshot.policy.outbound(previous?.policy?.outbound(question) ?: question)
        val messages = mutableListOf(ChatMessage("system", AiSystemPrompt.build(snapshot.id, alias)))
        messages += history.flatten()
        val offset = messages.size
        messages += ChatMessage("user", filtered)
        val turns = state.value.turns
        var turn = DiagnosisTurn(filtered, snapshot.id, unlimited = provider.lookupLimits.isUnlimited)
        mutable.value = mutable.value.copy(generating = true)
        fun publish() {
            mutable.value = mutable.value.copy(turns = turns + turn)
        }
        publish()
        val job = currentCoroutineContext().job
        val budget = TurnBudget(provider.lookupLimits)
        var streamEnabled = provider.stream
        var summarized = false
        provider.lookupLimits.withLookupTimeout {
            while (true) {
                ensureActive()
                val final = budget.summarize
                summarized = final
                if (final) messages += ChatMessage("user", "工具预算已用完，请根据现有证据总结，不再调用工具。")
                val fragment = StringBuilder()
                val prefix = turn.answer
                val before = budget.requests
                val reply = client.streamChat(provider, messages, if (final) null else toolDefinitions,
                    allowFallback = before == 0, streamEnabled = streamEnabled, beforeRequest = budget::request) { text ->
                    synchronized(active) {
                        if (text.isNotEmpty() && job.isActive && active.get() === job) {
                            // 仅为展示分隔两次模型回复，协议历史保留原始正文与工具调用。
                            if (fragment.isEmpty() && prefix.isNotEmpty() && !prefix.endsWith('\n')) {
                                fragment.append("\n\n")
                            }
                            fragment.append(text)
                            turn = turn.copy(answer = prefix + fragment)
                            publish()
                        }
                    }
                }
                ensureActive()
                // 首次请求已降级时，本轮后续工具回包沿用非流式，避免重试计费。
                if (budget.requests - before > 1) streamEnabled = false
                messages += reply
                val calls = reply.toolCalls ?: break
                check(!final)
                val tools = calls.map(registry::prepare)
                for ((i, tool) in tools.withIndex()) {
                    ensureActive()
                    val call = calls[i]
                    mutable.value = mutable.value.copy(runningTool = call.function.name)
                    val result = budget.invoke(tool)
                    mutable.value = mutable.value.copy(runningTool = null)
                    messages += ChatMessage("tool", result, toolCallId = call.id)
                    turn = turn.copy(traces = turn.traces + ToolTrace(call.function.name, result, call.function.arguments))
                    publish()
                }
            }
            ensureActive()
            // 以完整轮次为单位裁剪，绝不拆散 assistant、reasoning_content 与 tool 回包。
            history += messages.drop(offset)
            fun historyLength() = history.sumOf { batch ->
                batch.sumOf { (it.content?.length ?: 0) + (it.reasoningContent?.length ?: 0) }
            }
            while (history.size > 8 || historyLength() > 1024 * 1024) {
                history.removeAt(0)
            }
            turn = turn.copy(incomplete = false, suggestion = registry.suggestion, limited = summarized)
            publish()
        }
    }
}

internal class TurnBudget(private val limits: AiLookupLimits = AiLookupLimits.RECOMMENDED) {
    private companion object {
        const val LIMIT_RESERVE = MAX_TOOL_CALLS_PER_REPLY * "LIMIT".length
        const val MAX_REPEATS = 6
    }

    private val repeats = mutableMapOf<String, Int>()
    private var tools = 0
    private var bytes = 0L
    private var exhausted = false
    var requests = 0
        private set
    val summarize get() = !limits.isUnlimited && (exhausted || requests >= limits.maxRequests - 1 ||
        tools >= limits.maxTools || bytes >= limits.maxOutputBytes)

    fun request() {
        if (!limits.isUnlimited) check(requests < limits.maxRequests)
        requests++
    }

    suspend fun invoke(tool: LocalTool): String {
        val count = repeats.getOrDefault(tool.key, 0)
        repeats[tool.key] = count + 1
        // 为同一回复其余调用预留错误回包，保证每个 id 都能闭合且不超总字节数。
        val value = when {
            !limits.isUnlimited && (exhausted || tools >= limits.maxTools) -> "LIMIT"
            else -> {
                tools++
                if (!limits.isUnlimited && count >= MAX_REPEATS) exhausted = true
                if (count > 0) "CACHED: see previous result" else try {
                    tool.execute()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    val reason = failure.message?.takeIf { it.matches(Regex("[A-Z_]{1,40}")) } ?: "INVALID_ARGUMENTS"
                    """{"error":"$reason"}"""
                }
            }
        }
        if (limits.isUnlimited) return value
        val size = value.toByteArray().size.toLong()
        if (size + bytes > limits.maxOutputBytes - LIMIT_RESERVE) {
            exhausted = true
            bytes += "LIMIT".length
            return "LIMIT"
        }
        bytes += size
        return value
    }
}
