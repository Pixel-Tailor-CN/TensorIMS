package app.mystery0.ims.tensor.ui.screens

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.ai.*
import app.mystery0.ims.tensor.ui.components.*
import app.mystery0.ims.tensor.viewmodel.AiDiagnosisViewModel
import kotlinx.coroutines.*

private enum class KeyState { SAVED_UNCHANGED, EMPTY, EDITING_NEW }
private enum class ProviderAction { SAVE, FETCH }

@Composable
fun AiProviderSettingsScreen(vm: AiDiagnosisViewModel, onBack: () -> Unit) {
    val saved by vm.provider.collectAsStateWithLifecycle()
    val loaded by vm.loaded.collectAsStateWithLifecycle()
    val unreadable by vm.unreadableProvider.collectAsStateWithLifecycle()
    if (!loaded) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    val session by vm.session.state.collectAsStateWithLifecycle()
    val storeError = stringResource(R.string.ai_store_error)
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val notices = remember { SnackbarHostState() }
    val lan = rememberLanGate()
    var url by remember(saved) { mutableStateOf(saved?.baseUrl.orEmpty()) }
    var model by remember(saved) { mutableStateOf(saved?.modelId.orEmpty()) }
    var stream by remember(saved) { mutableStateOf(saved?.stream ?: true) }
    var lookupLimits by remember(saved) { mutableStateOf(saved?.lookupLimits ?: AiLookupLimits.RECOMMENDED) }
    var editingLimits by remember { mutableStateOf(false) }
    val endpoint = remember(url) { runCatching { AiEndpointValidator.validateAndNormalize(url) }.getOrNull() }
    val changed = saved?.hasKey == true && endpoint?.baseUrl != saved?.baseUrl
    var mode by remember(saved) { mutableStateOf(if (saved?.hasKey == true) KeyState.SAVED_UNCHANGED else KeyState.EMPTY) }
    var key by remember(saved) { mutableStateOf("") }
    var replacing by remember(saved) { mutableStateOf(false) }
    var removedKey by remember(saved) { mutableStateOf(false) }
    var visible by remember { mutableStateOf(false) }
    var confirmed by remember { mutableStateOf<String?>(null) }
    var risk by remember { mutableStateOf<ProviderAction?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var models by remember { mutableStateOf<List<String>?>(null) }
    var picking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var saving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val busy = job != null || deleting
    val valid = endpoint != null && key.length <= 4096 && key.all { it.code in 33..126 } &&
        model.length <= 256 && model.none { it.isISOControl() } && (!replacing || key.isNotEmpty())

    LifecycleResumeEffect(Unit) { onPauseOrDispose { visible = false } }

    fun clearResult() {
        models = null
        error = null
        picking = false
    }
    fun changeUrl(next: String) {
        val normalized = runCatching { AiEndpointValidator.validateAndNormalize(next).baseUrl }.getOrNull()
        if (normalized != endpoint?.baseUrl || normalized == null) {
            // URL 变更时始终清除旧表单明文与测试结果；仅当编辑回到原已保存端点且未显式移除密钥时恢复绑定态。
            mode = if (saved?.hasKey == true && normalized == saved?.baseUrl && !removedKey) {
                KeyState.SAVED_UNCHANGED
            } else {
                KeyState.EMPTY
            }
            key = ""
            replacing = false
            visible = false
            confirmed = null
            clearResult()
        }
        url = next
    }
    fun perform(action: ProviderAction) {
        if (busy || session.busy) return
        val target = endpoint ?: return
        val secret = if (mode == KeyState.SAVED_UNCHANGED) null else key
        // 同地址沿用已加密保存的密钥（secret == null）时无需重复确认明文风险。
        if (target.isCleartextLan && !secret.isNullOrEmpty() && confirmed != target.baseUrl) {
            risk = action
            return
        }
        val fetch = action == ProviderAction.FETCH
        val start: () -> Unit = {
            clearResult()
            saving = !fetch
            job = scope.launch {
                try {
                    val config = try {
                        vm.prepare(target.baseUrl, model, secret, stream, confirmed == target.baseUrl,
                            lookupLimits = lookupLimits)
                    } catch (e: IllegalArgumentException) {
                        error = R.string.ai_key_invalid
                        return@launch
                    }
                    if (fetch) models = vm.session.fetchModels(config)
                    else {
                        vm.save(config)
                        onBack()
                    }
                } catch (e: Exception) {
                    if (e is CancellationException && e !is TimeoutCancellationException) throw e
                    error = when {
                        !fetch -> R.string.ai_store_error
                        e.message in setOf("HTTP 404", "HTTP 405") -> R.string.ai_models_unsupported
                        else -> vm.failureMessage(e)
                    }
                } finally {
                    job = null
                    saving = false
                }
            }
        }
        if (fetch) lan(target, start) else start()
    }

    Scaffold(contentWindowInsets = pageContentInsets, snackbarHost = { SnackbarHost(notices) }, topBar = {
        CenterAlignedTopAppBar(title = { Text(stringResource(R.string.ai_provider_settings_title)) }, navigationIcon = {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) }
        }, actions = {
            if (saved != null || unreadable) IconButton(enabled = !busy && !session.busy, onClick = { clearing = true }) {
                Icon(Icons.Rounded.DeleteOutline, stringResource(R.string.ai_clear_provider))
            }
        })
    }, bottomBar = {
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 3.dp,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (session.busy) {
                    Text(stringResource(R.string.ai_lookup_save_busy), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Button(onClick = { perform(ProviderAction.SAVE) }, modifier = Modifier.fillMaxWidth(),
                    enabled = valid && model.isNotBlank() && !busy && !session.busy) {
                    if (saving) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(stringResource(R.string.ai_save_provider))
                }
            }
        }
    }) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (unreadable) AiNotice(stringResource(R.string.ai_store_unreadable),
                    Icons.Rounded.ErrorOutline, error = true)
                AiNotice(stringResource(R.string.ai_self_host), Icons.Rounded.PrivacyTip)
                val field = Modifier.fillMaxWidth()
                val shape = RoundedCornerShape(16.dp)
                OutlinedTextField(url, ::changeUrl, field, enabled = !busy, singleLine = true, shape = shape,
                    label = { Text(stringResource(R.string.ai_url)) },
                    placeholder = { Text(stringResource(R.string.ai_url_hint)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                    isError = url.isNotBlank() && endpoint == null,
                    supportingText = {
                        if (url.isNotBlank() && endpoint == null) Text(stringResource(R.string.ai_invalid_url))
                        else if (url.trim().trimEnd('/').endsWith("/chat/completions")) Text(stringResource(R.string.ai_normalize))
                    }, trailingIcon = {
                        IconButton(enabled = !busy, onClick = { changeUrl(if (url.isEmpty()) clipboard.getText()?.text.orEmpty() else "") }) {
                            if (url.isEmpty()) Icon(Icons.Rounded.ContentPaste, stringResource(R.string.ai_paste))
                            else Icon(Icons.Rounded.Clear, stringResource(R.string.ai_clear_url))
                        }
                    })
                if (changed) AiNotice(stringResource(R.string.ai_provider_url_changed_notice), warning = true)
                if (mode == KeyState.SAVED_UNCHANGED) {
                    AiNotice(stringResource(R.string.ai_provider_key_saved), Icons.Rounded.Lock)
                    FlowRow {
                        TextButton(enabled = !busy, onClick = { clearResult(); mode = KeyState.EMPTY; replacing = true; removedKey = false }) {
                            Text(stringResource(R.string.ai_replace_key))
                        }
                        TextButton(enabled = !busy, onClick = { clearResult(); mode = KeyState.EMPTY; removedKey = true }) {
                            Text(stringResource(R.string.ai_remove_key))
                        }
                    }
                } else {
                    OutlinedTextField(key, {
                        clearResult()
                        key = it
                        mode = if (it.isEmpty()) KeyState.EMPTY else KeyState.EDITING_NEW
                    }, field, enabled = !busy, singleLine = true, shape = shape,
                        label = { Text(stringResource(R.string.ai_key)) },
                        placeholder = { Text(stringResource(R.string.ai_optional_key)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = { IconButton(onClick = { visible = !visible }, modifier = Modifier.size(48.dp)) {
                            Icon(if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                stringResource(if (visible) R.string.ai_hide else R.string.ai_show))
                        } })
                    if (replacing || (removedKey && saved?.hasKey == true && endpoint?.baseUrl == saved?.baseUrl)) {
                        TextButton(enabled = !busy, onClick = {
                            mode = KeyState.SAVED_UNCHANGED
                            replacing = false
                            removedKey = false
                            key = ""
                            visible = false
                            clearResult()
                        }) { Text(stringResource(R.string.ai_cancel_key)) }
                    }
                }
                OutlinedTextField(model, { model = it }, field, enabled = !busy, singleLine = true, shape = shape,
                    label = { Text(stringResource(R.string.ai_model)) },
                    placeholder = { Text(stringResource(R.string.ai_model_hint)) })
                if (job != null && !saving) OutlinedButton(onClick = { job?.cancel() }) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.ai_cancel_test))
                } else OutlinedButton(enabled = valid && !busy && !session.busy, onClick = { perform(ProviderAction.FETCH) }) {
                    Text(stringResource(R.string.ai_provider_test_fetch_models))
                }
                error?.let { AiNotice(stringResource(it), Icons.Rounded.ErrorOutline, error = true) }
                models?.let {
                    AiNotice(stringResource(R.string.ai_models_found, it.size), Icons.Rounded.CheckCircleOutline)
                    if (it.isNotEmpty()) TextButton(onClick = { picking = true }) { Text(stringResource(R.string.ai_choose_model)) }
                }
                SettingsSection(stringResource(R.string.ai_transport)) {
                    GroupedSettingsItem(stringResource(R.string.ai_stream), first = true, last = false,
                        enabled = !busy, trailing = { Switch(stream, null, enabled = !busy) }, onClick = { stream = !stream })
                    GroupedSettingsItem(title = stringResource(R.string.ai_lookup_limits), first = false, last = true,
                        enabled = !busy, summaryContent = { LookupSummary(lookupLimits) },
                        onClick = { editingLimits = true })
                }
                if (session.snapshot != null && saved != null && (endpoint?.baseUrl != saved?.baseUrl || model.trim() != saved?.modelId ||
                        mode == KeyState.EDITING_NEW || (saved?.hasKey == true && mode == KeyState.EMPTY))) {
                    AiNotice(stringResource(R.string.ai_new_session), warning = true)
                }
            }
        }
    }
    if (editingLimits) AiLookupLimitDialog(lookupLimits, onDismiss = { editingLimits = false }) {
        lookupLimits = it
        editingLimits = false
    }
    if (picking) ModalBottomSheet(onDismissRequest = { picking = false }) {
        var filter by remember { mutableStateOf("") }
        OutlinedTextField(filter, { filter = it }, Modifier.padding(16.dp).fillMaxWidth(), singleLine = true,
            label = { Text(stringResource(R.string.ai_search_models)) })
        LazyColumn(Modifier.imePadding()) {
            items(models.orEmpty().filter { it.contains(filter, true) }) { item ->
                Text(item, Modifier.fillMaxWidth().clickable { model = item; picking = false }.heightIn(min = 48.dp).padding(16.dp))
            }
        }
    }
    risk?.let { action ->
        AiConfirmation(R.string.ai_provider_cleartext_key_title,
            stringResource(R.string.ai_risk_text,
                endpoint?.baseUrl.orEmpty()), R.string.ai_accept_risk, { risk = null }) {
            risk = null
            confirmed = endpoint?.baseUrl
            perform(action)
        }
    }
    if (clearing) AiConfirmation(R.string.ai_clear_provider, stringResource(R.string.ai_clear_details),
        R.string.ai_clear_provider, { clearing = false }) {
        if (busy || session.busy) return@AiConfirmation
        clearing = false
        deleting = true
        scope.launch {
            try { vm.save(null); onBack() } catch (e: Exception) {
                if (e is CancellationException) throw e
                notices.showSnackbar(storeError)
            } finally {
                deleting = false
            }
        }
    }
}

@Composable
private fun lookupModeTitle(mode: AiLookupLimitMode) = stringResource(when (mode) {
    AiLookupLimitMode.RECOMMENDED -> R.string.ai_lookup_recommended
    AiLookupLimitMode.CUSTOM -> R.string.ai_lookup_custom
    AiLookupLimitMode.UNLIMITED -> R.string.ai_lookup_unlimited
})

@Composable
private fun LookupSummary(limits: AiLookupLimits) {
    ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)) {
        if (limits.isUnlimited) {
            Text(stringResource(R.string.ai_lookup_unlimited), color = MaterialTheme.colorScheme.tertiary)
            Text(stringResource(R.string.ai_lookup_summary_unlimited))
        } else {
            Text(stringResource(R.string.ai_lookup_summary, lookupModeTitle(limits.mode), limits.maxRequests, limits.maxTools))
            Text(stringResource(R.string.ai_lookup_summary_output, limits.maxOutputKiB))
        }
    }
}

@Composable
private fun AiLookupLimitDialog(
    current: AiLookupLimits,
    onDismiss: () -> Unit,
    onConfirm: (AiLookupLimits) -> Unit,
) {
    var mode by remember { mutableStateOf(current.mode) }
    var requests by remember { mutableStateOf(current.maxRequests.toString()) }
    var tools by remember { mutableStateOf(current.maxTools.toString()) }
    var output by remember { mutableStateOf(current.maxOutputKiB.toString()) }
    val recommended = AiLookupLimits.RECOMMENDED
    val selected = when (mode) {
        AiLookupLimitMode.RECOMMENDED -> recommended
        AiLookupLimitMode.CUSTOM -> AiLookupLimits.parseCustom(requests, tools, output)
        AiLookupLimitMode.UNLIMITED -> AiLookupLimits.UNLIMITED
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.ai_lookup_limits)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.ai_lookup_description))
                Column(Modifier.selectableGroup()) {
                    for (option in AiLookupLimitMode.entries) {
                        val checked = mode == option
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected = checked, role = Role.RadioButton, onClick = { mode = option })
                            .padding(vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = checked, onClick = null)
                            Column {
                                Text(lookupModeTitle(option), style = MaterialTheme.typography.titleSmall)
                                val detail = when (option) {
                                    AiLookupLimitMode.RECOMMENDED -> stringResource(R.string.ai_lookup_recommended_detail,
                                        recommended.maxRequests, recommended.maxTools, recommended.maxOutputKiB)
                                    AiLookupLimitMode.CUSTOM -> stringResource(R.string.ai_lookup_custom_detail)
                                    AiLookupLimitMode.UNLIMITED -> stringResource(R.string.ai_lookup_summary_unlimited)
                                }
                                Text(detail, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                when (mode) {
                    AiLookupLimitMode.CUSTOM -> {
                        LookupField(requests, R.string.ai_lookup_requests, R.string.ai_lookup_request_unit,
                            AiLookupLimits.CUSTOM_REQUESTS_RANGE, AiLookupLimits.parseRequests(requests) != null) { requests = it }
                        LookupField(tools, R.string.ai_lookup_tools, R.string.ai_lookup_tool_unit,
                            AiLookupLimits.CUSTOM_TOOLS_RANGE, AiLookupLimits.parseTools(tools) != null) { tools = it }
                        LookupField(output, R.string.ai_lookup_output, R.string.ai_lookup_kib,
                            AiLookupLimits.CUSTOM_OUTPUT_KIB_RANGE, AiLookupLimits.parseOutputKiB(output) != null) { output = it }
                        TextButton(onClick = {
                            requests = recommended.maxRequests.toString()
                            tools = recommended.maxTools.toString()
                            output = recommended.maxOutputKiB.toString()
                            mode = recommended.mode
                        }) { Text(stringResource(R.string.ai_lookup_restore)) }
                    }
                    AiLookupLimitMode.UNLIMITED -> AiNotice(stringResource(R.string.ai_lookup_unlimited_warning),
                        Icons.Rounded.WarningAmber, warning = true)
                    AiLookupLimitMode.RECOMMENDED -> Unit
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } },
        confirmButton = {
            TextButton(enabled = selected != null, onClick = { selected?.let(onConfirm) }) {
                Text(stringResource(android.R.string.ok))
            }
        },
    )
}

@Composable
private fun LookupField(
    value: String, label: Int, unit: Int, range: IntRange, valid: Boolean, onChange: (String) -> Unit,
) {
    OutlinedTextField(value, onChange, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        label = { Text(stringResource(label)) },
        suffix = { Text(stringResource(unit)) },
        isError = !valid,
        supportingText = {
            Text(stringResource(if (valid) R.string.ai_lookup_range else R.string.ai_lookup_range_error,
                range.first, range.last))
        })
}
