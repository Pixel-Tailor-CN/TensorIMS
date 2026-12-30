package app.mystery0.ims.tensor.ui.screens

import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.ai.*
import app.mystery0.ims.tensor.model.*
import app.mystery0.ims.tensor.privilege.BackendStatus
import app.mystery0.ims.tensor.ui.components.*
import app.mystery0.ims.tensor.viewmodel.AiDiagnosisViewModel
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
fun AiDiagnosisScreen(
    vm: AiDiagnosisViewModel, backend: BackendStatus, sims: List<SimSelection>, consumed: Set<String>,
    onBack: () -> Unit, settings: () -> Unit, openBackend: () -> Unit,
    onProposal: (DraftSuggestion, NavigationHint) -> Unit,
) {
    val state by vm.session.state.collectAsStateWithLifecycle()
    val captureBusy by vm.session.captureBusy.collectAsStateWithLifecycle()
    val provider by vm.provider.collectAsStateWithLifecycle()
    val consent by vm.consent.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val retry by vm.retryable.collectAsStateWithLifecycle()
    val stopped by vm.stoppedAt.collectAsStateWithLifecycle()
    val draft by vm.draft.collectAsStateWithLifecycle()
    val canCapture = !state.busy && !captureBusy
    val configured = provider != null
    val lan = rememberLanGate()
    var clear by remember { mutableStateOf(false) }
    var local by remember { mutableStateOf(false) }
    var outgoing by remember(provider, state.sessionId) { mutableStateOf<String?>(null) }
    var evidence by remember { mutableStateOf<Pair<EvidenceRef, String?>?>(null) }
    val compare = stringResource(R.string.ai_diag_compare_changes)
    val focus = sims.find { it.subId == state.lockedSubId }
    val capture = { if (backend.isReady) vm.capture() else local = true }
    val view = LocalView.current
    val keepAwake = state.generating || state.capturing
    DisposableEffect(view, keepAwake) {
        if (keepAwake) view.keepScreenOn = true
        onDispose { if (keepAwake) view.keepScreenOn = false }
    }

    fun dispatch(text: String, confirm: Boolean) {
        val config = provider ?: return
        lan(config.endpoint) { vm.send(text, config.providerSessionFingerprint, confirm) }
    }
    fun ask(text: String) {
        if (text.isBlank() || state.busy || state.snapshot == null || provider == null) return
        if (!consent) outgoing = text else dispatch(text, false)
    }

    Scaffold(
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        topBar = {
            CenterAlignedTopAppBar(navigationIcon = {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
            }, title = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.ai_diag_title), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (state.lockedSubId != null) Text(focus?.showTitle ?: stringResource(R.string.ai_wrong_card),
                        style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }, actions = {
                IconButton(onClick = { clear = true }, enabled = !state.capturing && (state.snapshot != null || state.turns.isNotEmpty())) {
                    Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.ai_clear_chat))
                }
                IconButton(onClick = settings) {
                    BadgedBox(badge = { if (!configured) Badge(containerColor = MaterialTheme.colorScheme.tertiary) }) {
                        Icon(Icons.Rounded.Tune, stringResource(R.string.ai_provider_settings_title))
                    }
                }
            })
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 2.dp) {
                Row(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)
                    .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!configured) {
                        Icon(Icons.Rounded.KeyOff, null)
                        Text(stringResource(R.string.ai_configure_hint), Modifier.weight(1f))
                        FilledTonalButton(onClick = settings) { Text(stringResource(R.string.ai_go_setup)) }
                    } else {
                        val container = MaterialTheme.colorScheme.surfaceContainerHigh
                        TextField(draft, { if (it.length <= 8192) vm.draft.value = it }, Modifier.weight(1f),
                            minLines = 1, maxLines = 4, shape = RoundedCornerShape(24.dp),
                            colors = TextFieldDefaults.colors(focusedContainerColor = container, unfocusedContainerColor = container,
                                focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                                unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent),
                            placeholder = { Text(stringResource(if (state.snapshot == null) R.string.ai_first_capture
                                else R.string.ai_question)) })
                        if (state.generating) FilledTonalIconButton(vm::stop, Modifier.size(48.dp),
                            colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer)) {
                            Icon(Icons.Rounded.Stop, stringResource(R.string.ai_stop))
                        } else FilledIconButton({ ask(draft) }, Modifier.size(48.dp),
                            enabled = draft.isNotBlank() && state.snapshot != null && !state.busy) {
                            Icon(Icons.AutoMirrored.Rounded.Send, stringResource(R.string.ai_send))
                        }
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            Column {
                AiSnapshotPanel(state, backend, sims, canCapture, capture, { vm.focusSim(it) }, openBackend)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val list = rememberLazyListState()
                    val scope = rememberCoroutineScope()
                    val distance = with(LocalDensity.current) { 64.dp.roundToPx() }
                    val nearBottom by remember(list, distance) { derivedStateOf {
                        val info = list.layoutInfo
                        val last = info.visibleItemsInfo.lastOrNull()
                        info.totalItemsCount == 0 || last != null && last.index == info.totalItemsCount - 1 &&
                            last.offset + last.size - info.viewportEndOffset <= distance
                    } }
                    val current by rememberUpdatedState(state)
                    var previousCount by remember { mutableIntStateOf(state.turns.size) }
                    val lastIndex = state.turns.size + state.updates.size + (if (error != null) 1 else 0)
                    LaunchedEffect(state.turns.size) {
                        if (state.turns.size > previousCount)
                            list.animateScrollToItem(lastIndex)
                        previousCount = state.turns.size
                    }
                    // 用末端锚点让超长回答也能滚到最后一行。上翻后不再跟随流式增量。
                    LaunchedEffect(list) {
                        snapshotFlow { current.turns.lastOrNull()?.let { Triple(it.answer.length, it.traces.size, it.incomplete) } }
                            .distinctUntilChanged().conflate().collect {
                                if (nearBottom && !list.isScrollInProgress && it != null)
                                    list.scrollToItem((list.layoutInfo.totalItemsCount - 1).coerceAtLeast(0))
                                delay(120)
                            }
                    }
                    LazyColumn(Modifier.fillMaxSize(), state = list,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (state.turns.isEmpty()) item {
                            SnapshotGuide(state, configured, canCapture, capture, settings, ::ask)
                        }
                        for (i in 0..state.turns.size) {
                            state.updates.filter { it.index == i }.forEach { update ->
                                item(key = update.snapshotId) {
                                    UpdateDivider(update.time, configured && !state.busy && update.snapshotId == state.snapshot?.snapshotId &&
                                        state.hasPrevious) { ask(compare) }
                                }
                            }
                            val turn = state.turns.getOrNull(i) ?: continue
                            item(key = "${state.sessionId}:$i") {
                                val running = i == state.turns.lastIndex && state.generating
                                val searching = running && state.runningTool != null
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    UserBubble(turn.question)
                                    if (turn.traces.isNotEmpty() || searching) ToolTraceGroup(turn, searching) { evidence = it to null }
                                    if (turn.answer.isNotEmpty()) AiMessageBlocks(turn.answer)
                                    if (running && !searching) Row(verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 2.dp)
                                        Text(stringResource(R.string.ai_generating))
                                    } else if (!running && (turn.incomplete || turn.limited)) {
                                        val notice = when {
                                            turn.limited -> R.string.ai_limited
                                            stopped == i -> R.string.ai_stopped
                                            else -> R.string.ai_incomplete
                                        }
                                        // 末轮下方错误卡片已展示同文案的断流提示时，避免上下重复堆叠两条相同提示条。
                                        if (!(i == state.turns.lastIndex && notice == R.string.ai_incomplete && error == R.string.ai_incomplete)) {
                                            AiNotice(stringResource(notice), Icons.Rounded.WarningAmber, warning = true)
                                        }
                                    }
                                    turn.suggestion?.let { suggestion ->
                                        AiDraftProposalCard(suggestion, state, backend, sims, suggestion.pending.requestId in consumed,
                                            { evidence = it to suggestion.alias }, { onProposal(suggestion, NavigationHint.NONE) },
                                            { onProposal(suggestion, it) })
                                    }
                                }
                            }
                        }
                        error?.let { id -> item {
                            AiNotice(stringResource(id), Icons.Rounded.ErrorOutline, error = true)
                            FlowRow {
                                TextButton(settings) { Text(stringResource(R.string.ai_check_provider)) }
                                retry?.takeIf { it === state.turns.lastOrNull() && it.snapshotId == state.snapshot?.snapshotId }?.let {
                                    TextButton({ ask(it.question) }, enabled = configured && !state.busy) {
                                        Text(stringResource(R.string.ai_retry))
                                    }
                                }
                            }
                        } }
                        item { Spacer(Modifier.height(1.dp)) }
                    }
                    androidx.compose.animation.AnimatedVisibility(!nearBottom, Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 12.dp),
                        enter = fadeIn() + scaleIn()) {
                        SmallFloatingActionButton(onClick = { scope.launch { list.animateScrollToItem(list.layoutInfo.totalItemsCount - 1) } }) {
                            Icon(Icons.Rounded.ArrowDownward, stringResource(R.string.ai_latest))
                        }
                    }
                }
            }
        }
    }
    evidence?.let { EvidenceViewerSheet(vm, it.first, it.second, state) { evidence = null } }
    if (clear) AiConfirmation(R.string.ai_clear_chat,
        stringResource(R.string.ai_clear_chat_body),
        R.string.ai_clear_chat, { clear = false }) { clear = false; vm.clear() }
    if (local) AiConfirmation(R.string.ai_need_ready, stringResource(R.string.ai_local_warning),
        R.string.ai_local_only, { local = false }, cancel = R.string.ai_backend,
        secondary = { local = false; openBackend() }) { local = false; vm.capture() }
    outgoing?.let { text ->
        provider?.let { config ->
            AiConfirmation(R.string.ai_diag_privacy_title, stringResource(R.string.ai_privacy_body,
                config.baseUrl, config.modelId), R.string.ai_agree, { outgoing = null }, Icons.Rounded.PrivacyTip) {
                outgoing = null
                dispatch(text, true)
            }
        }
    }
}
