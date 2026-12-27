package app.mystery0.ims.tensor.ui

import androidx.activity.viewModels
import android.widget.Toast
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import app.mystery0.ims.tensor.R
import app.mystery0.ims.tensor.ai.DraftSuggestion
import app.mystery0.ims.tensor.ai.NavigationHint
import app.mystery0.ims.tensor.model.DraftImportStatus
import app.mystery0.ims.tensor.ui.components.AiConfirmation
import app.mystery0.ims.tensor.ui.screens.AiDiagnosisScreen
import app.mystery0.ims.tensor.ui.screens.AiProviderSettingsScreen
import app.mystery0.ims.tensor.viewmodel.AiDiagnosisViewModel
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.mystery0.ims.tensor.ui.screens.AppSettingsScreen
import app.mystery0.ims.tensor.viewmodel.AppSettingsViewModel
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.mystery0.ims.tensor.privilege.BackendMode
import app.mystery0.ims.tensor.ui.components.BackendChoiceDialog
import app.mystery0.ims.tensor.ui.screens.BackendSettingsScreen
import app.mystery0.ims.tensor.model.ShizukuStatus
import app.mystery0.ims.tensor.ui.navigation.TensorImsRoutes
import app.mystery0.ims.tensor.ui.navigation.activityLikeEnterTransition
import app.mystery0.ims.tensor.ui.navigation.activityLikeExitTransition
import app.mystery0.ims.tensor.ui.navigation.activityLikePopEnterTransition
import app.mystery0.ims.tensor.ui.navigation.activityLikePopExitTransition
import app.mystery0.ims.tensor.ui.screens.AdvancedToolsScreen
import app.mystery0.ims.tensor.ui.screens.ApnIpv6Screen
import app.mystery0.ims.tensor.ui.screens.CaptivePortalScreen
import app.mystery0.ims.tensor.ui.screens.HomeScreen
import app.mystery0.ims.tensor.ui.screens.ImsConfigScreen
import app.mystery0.ims.tensor.ui.screens.SystemNetworkScreen
import app.mystery0.ims.tensor.viewmodel.MainViewModel
import app.mystery0.ims.tensor.viewmodel.ImsConfigViewModel
import app.mystery0.ims.tensor.viewmodel.SystemNetworkViewModel

class MainActivity : BaseActivity() {
    private val aiDiagnosisViewModel: AiDiagnosisViewModel by viewModels()
    private val appSettingsViewModel: AppSettingsViewModel by viewModels()
    private val viewModel: MainViewModel by viewModels()
    private val imsConfigViewModel: ImsConfigViewModel by viewModels()
    private val systemNetworkViewModel: SystemNetworkViewModel by viewModels()

    @Composable
    override fun content() {
        val systemInfo by viewModel.systemInfo.collectAsStateWithLifecycle()
        val canStartEmbeddedForRecovery by viewModel.canStartEmbeddedForRecovery.collectAsStateWithLifecycle()
        val canRequestOfficialPermissionForRecovery by viewModel.canRequestOfficialPermissionForRecovery.collectAsStateWithLifecycle()
        val canRecoverPersistentVolte by viewModel.canRecoverPersistentVolte.collectAsStateWithLifecycle()
        val backendStatus by viewModel.backendStatus.collectAsStateWithLifecycle()
        val backendAction by viewModel.backendAction.collectAsStateWithLifecycle()
        val wirelessAdbState by viewModel.wirelessAdbState.collectAsStateWithLifecycle()
        var firstChoiceDismissed by rememberSaveable { mutableStateOf(false) }
        val shizukuStatus by viewModel.shizukuStatus.collectAsStateWithLifecycle()
        val simReadError by viewModel.simReadError.collectAsStateWithLifecycle()
        val simReadCompleted by viewModel.simReadCompleted.collectAsStateWithLifecycle()
        val allSimList by viewModel.allSimList.collectAsStateWithLifecycle()
        val isOperationInProgress by viewModel.isOperationInProgress.collectAsStateWithLifecycle()
        val persistentVolteState by viewModel.persistentVolteState.collectAsStateWithLifecycle()
        val autoRestoreEnabled by viewModel.autoRestoreEnabled.collectAsStateWithLifecycle()
        val systemNetworkState by systemNetworkViewModel.uiState.collectAsStateWithLifecycle()

        var selectedSubId by rememberSaveable { mutableStateOf<Int?>(null) }
        val selectedSim = allSimList.firstOrNull { it.subId == selectedSubId }

        LaunchedEffect(allSimList, selectedSubId, simReadError) {
            val actualSims = allSimList.filter { it.subId >= 0 }
            if (actualSims.size == 1 && simReadError == null) {
                selectedSubId = actualSims.single().subId
            } else if (allSimList.isEmpty()) {
                selectedSubId = null
            } else if (selectedSim == null) {
                selectedSubId = allSimList.firstOrNull { it.subId != -1 }?.subId
                    ?: allSimList.first().subId
            }
        }

        LaunchedEffect(selectedSim?.subId, shizukuStatus) {
            viewModel.selectPersistentVolteSim(
                selectedSim?.subId?.takeIf {
                    it >= 0 && shizukuStatus == ShizukuStatus.READY
                },
            )
        }

        val importStatus by imsConfigViewModel.draftImportStatus.collectAsStateWithLifecycle()
        LaunchedEffect(importStatus) {
            val message = when (importStatus) {
                DraftImportStatus.IDLE, DraftImportStatus.PENDING -> return@LaunchedEffect
                DraftImportStatus.LOADED -> R.string.ai_loaded
                DraftImportStatus.ALREADY_MATCHED -> R.string.ai_matched
                DraftImportStatus.BASELINE_CHANGED -> R.string.ai_drift
                DraftImportStatus.WRONG_SIM -> R.string.ai_wrong_card
                DraftImportStatus.BACKEND_CHANGED -> R.string.ai_epoch_changed
                DraftImportStatus.READ_FAILED -> R.string.ai_read_failed
                DraftImportStatus.UNSUPPORTED -> R.string.ai_unsupported
                DraftImportStatus.BUSY -> R.string.ai_wait
                DraftImportStatus.CONFLICT -> R.string.ai_diag_draft_conflict_title
                DraftImportStatus.EXPIRED -> R.string.ai_import_expired
            }
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            imsConfigViewModel.acknowledgeImport()
        }

        val navController = rememberNavController()
        fun navigate(route: String) {
            navController.navigate(route) {
                launchSingleTop = true
            }
        }
        val onBack: () -> Unit = { navController.popBackStack() }

        NavHost(
            navController = navController,
            startDestination = TensorImsRoutes.HOME,
            enterTransition = { activityLikeEnterTransition() },
            exitTransition = { activityLikeExitTransition() },
            popEnterTransition = { activityLikePopEnterTransition() },
            popExitTransition = { activityLikePopExitTransition() },
            predictivePopEnterTransition = { activityLikePopEnterTransition() },
            predictivePopExitTransition = { activityLikePopExitTransition() },
        ) {
            composable(TensorImsRoutes.HOME) {
                HomeScreen(
                    systemInfo = systemInfo,
                    backendStatus = backendStatus,
                    busy = isOperationInProgress,
                    allSimList = allSimList,
                    simReadError = simReadError,
                    simReadCompleted = simReadCompleted,
                    selectedSim = selectedSim,
                    autoRestoreEnabled = autoRestoreEnabled,
                    automaticStartupRunning = wirelessAdbState.active && wirelessAdbState.automatic,
                    onSelectSim = { selectedSubId = it.subId },
                    onRefresh = viewModel::refreshBackendStatus,
                    onRequestPermission = viewModel::requestOfficialPermission,
                    onOpenBackendSettings = { navigate(TensorImsRoutes.BACKEND_SETTINGS) },
                    onOpenImsConfig = { navigate(TensorImsRoutes.IMS_CONFIG) },
                    onOpenSystemNetwork = { navigate(TensorImsRoutes.SYSTEM_NETWORK) },
                    onOpenAdvancedTools = { navigate(TensorImsRoutes.ADVANCED_TOOLS) },
                    onOpenAppSettings = { navigate(TensorImsRoutes.APP_SETTINGS) },
                    onAutoRestoreEnabledChange = viewModel::setAutoRestoreEnabled,
                    onOpenAiDiagnosticsForSim = { id ->
                        aiDiagnosisViewModel.focusSim(id)
                        navigate(TensorImsRoutes.AI_DIAGNOSTICS)
                    },
                    onLoadImsStatus = viewModel::loadRealSystemConfig,
                    onRestartIms = { sim, complete ->
                        viewModel.onResetIms(sim, backendStatus.epoch, complete)
                    },
                )
            }

            composable(TensorImsRoutes.APP_SETTINGS) {
                val provider by aiDiagnosisViewModel.provider.collectAsStateWithLifecycle()
                val capturing by aiDiagnosisViewModel.session.captureBusy.collectAsStateWithLifecycle()
                val languageTag by appSettingsViewModel.languageTag.collectAsStateWithLifecycle()
                val theme by appSettingsViewModel.theme.collectAsStateWithLifecycle()
                val exportingDiagnostics by appSettingsViewModel.exportingDiagnostics.collectAsStateWithLifecycle()
                LifecycleResumeEffect(Unit) {
                    appSettingsViewModel.refreshLanguage()
                    onPauseOrDispose { }
                }
                AppSettingsScreen(
                    theme = theme,
                    backendReady = backendStatus.isReady,
                    exportingDiagnostics = exportingDiagnostics,
                    captureBusy = capturing,
                    aiModel = provider?.modelId,
                    onOpenAiDiagnostics = {
                        aiDiagnosisViewModel.focusSim(null)
                        navigate(TensorImsRoutes.AI_DIAGNOSTICS)
                    },
                    onSelectTheme = appSettingsViewModel::selectTheme,
                    onExportDiagnostics = appSettingsViewModel::exportDiagnostics,
                    languageTag = languageTag,
                    supportedLanguageTags = appSettingsViewModel.supportedLanguageTags,
                    onSelectLanguage = appSettingsViewModel::selectLanguage,
                    onBack = onBack,
                )
            }

            composable(TensorImsRoutes.AI_PROVIDER_SETTINGS) {
                AiProviderSettingsScreen(aiDiagnosisViewModel, onBack)
            }

            composable(TensorImsRoutes.AI_DIAGNOSTICS) {
                val editor by imsConfigViewModel.state.collectAsStateWithLifecycle()
                val consumed by aiDiagnosisViewModel.consumed.collectAsStateWithLifecycle()
                var conflict by remember { mutableStateOf<Pair<DraftSuggestion, NavigationHint>?>(null) }
                fun handoff(suggestion: DraftSuggestion, hint: NavigationHint, confirmed: Boolean) {
                    val request = suggestion.pending
                    val session = aiDiagnosisViewModel.session
                    if (session.state.value.busy || !session.isCurrent(request) ||
                        !backendStatus.isReady || backendStatus.epoch != request.backendEpoch ||
                        allSimList.none { it.subId == request.subId }) {
                        Toast.makeText(this@MainActivity, R.string.ai_import_expired, Toast.LENGTH_LONG).show()
                        return
                    }
                    if (hint == NavigationHint.OPEN_APN_IPV6) {
                        navigate(TensorImsRoutes.APN_IPV6)
                        return
                    }
                    if (hint == NavigationHint.OPEN_PERSISTENT_VOLTE) {
                        if (!imsConfigViewModel.hasDraftConflict()) selectedSubId = request.subId
                        navigate(TensorImsRoutes.ADVANCED_TOOLS)
                        return
                    }
                    if (imsConfigViewModel.state.value.applying) {
                        Toast.makeText(this@MainActivity, R.string.ai_wait, Toast.LENGTH_LONG).show()
                        return
                    }
                    if (imsConfigViewModel.hasDraftConflict() && !confirmed) {
                        conflict = suggestion to hint
                        return
                    }
                    if (hint == NavigationHint.NONE) {
                        // 入队成功后才提交选卡，防止失效请求改变首页。
                        if (imsConfigViewModel.enqueueDraftImport(request, confirmed) != DraftImportStatus.PENDING) return
                        aiDiagnosisViewModel.markClaimed(request.requestId)
                    } else if (confirmed) {
                        imsConfigViewModel.discardForNavigation()
                    }
                    selectedSubId = request.subId
                    navigate(TensorImsRoutes.IMS_CONFIG)
                }
                AiDiagnosisScreen(aiDiagnosisViewModel, backendStatus, allSimList, consumed, onBack,
                    { navigate(TensorImsRoutes.AI_PROVIDER_SETTINGS) }, { navigate(TensorImsRoutes.BACKEND_SETTINGS) },
                    { suggestion, hint -> handoff(suggestion, hint, false) })
                conflict?.let { (suggestion, hint) ->
                    val old = allSimList.find { it.subId == editor.subId }?.showTitle ?: stringResource(R.string.ai_wrong_card)
                    val message = if (hint == NavigationHint.OPEN_IMS_CONFIG_FOR_RESET) {
                        stringResource(R.string.ai_reset_conflict_body, old, editor.edits.size, suggestion.targetLabel)
                    } else {
                        stringResource(R.string.ai_conflict_body, old, editor.edits.size, suggestion.targetLabel,
                            suggestion.pending.targets.size)
                    }
                    AiConfirmation(R.string.ai_diag_draft_conflict_title, message,
                        if (hint == NavigationHint.NONE) R.string.ai_replace else R.string.ai_discard_open,
                        { conflict = null }) {
                        conflict = null
                        handoff(suggestion, hint, true)
                    }
                }
            }

            composable(TensorImsRoutes.BACKEND_SETTINGS) {
                val computerAdbCommand by viewModel.computerAdbCommand.collectAsStateWithLifecycle()
                val idleStopEnabled by appSettingsViewModel.idleStopEnabled.collectAsStateWithLifecycle()
                val idleStopMinutes by appSettingsViewModel.idleStopMinutes.collectAsStateWithLifecycle()
                val autoStartEnabled by appSettingsViewModel.autoStartEnabled.collectAsStateWithLifecycle()
                val autoStartState by appSettingsViewModel.autoStartState.collectAsStateWithLifecycle()
                BackendSettingsScreen(
                    autoStartEnabled = autoStartEnabled,
                    autoStartState = autoStartState,
                    onAutoStartEnabledChange = appSettingsViewModel::setAutoStartEnabled,
                    idleStopEnabled = idleStopEnabled,
                    idleStopMinutes = idleStopMinutes,
                    onIdleStopEnabledChange = appSettingsViewModel::setIdleStopEnabled,
                    onIdleStopMinutesChange = appSettingsViewModel::setIdleStopMinutes,
                    status = backendStatus,
                    action = backendAction,
                    wirelessState = wirelessAdbState,
                    busy = isOperationInProgress,
                    canRecoverPersistentVolte = canRecoverPersistentVolte,
                    canStartEmbeddedForRecovery = canStartEmbeddedForRecovery,
                    canRequestOfficialPermissionForRecovery = canRequestOfficialPermissionForRecovery,
                    onRecoverPersistentVolte = viewModel::recoverPersistentVolte,
                    onRecoverCorruptJournal = viewModel::recoverCorruptJournal,
                    onChooseMode = viewModel::chooseBackend,
                    onRequestPermission = viewModel::requestOfficialPermission,
                    onRefresh = viewModel::refreshBackendStatus,
                    onPair = viewModel::startEmbeddedPairing,
                    onStartWireless = viewModel::startEmbeddedWireless,
                    onCancelWireless = viewModel::cancelEmbeddedWireless,
                    onStartRoot = viewModel::startEmbeddedRoot,
                    computerAdbCommand = computerAdbCommand,
                    onStartComputer = viewModel::startEmbeddedComputer,
                    onCancelComputer = viewModel::cancelEmbeddedComputer,
                    onOpenImsConfig = { navigate(TensorImsRoutes.IMS_CONFIG) },
                    onHome = { navController.popBackStack(TensorImsRoutes.HOME, false) },
                    onBack = onBack,
                )
            }

            composable(TensorImsRoutes.IMS_CONFIG) {
                val editorState by imsConfigViewModel.state.collectAsStateWithLifecycle()
                val customPreset by imsConfigViewModel.customPreset.collectAsStateWithLifecycle()
                LaunchedEffect(selectedSim?.subId, shizukuStatus, allSimList.map { it.subId }) {
                    imsConfigViewModel.load(selectedSim?.subId, shizukuStatus == ShizukuStatus.READY)
                }
                ImsConfigScreen(
                    selectedSim = selectedSim,
                    shizukuStatus = shizukuStatus,
                    backendConnection = backendStatus.connection,
                    isOperationInProgress = isOperationInProgress,
                    state = editorState,
                    customPreset = customPreset,
                    onEdit = imsConfigViewModel::edit,
                    onPreset = imsConfigViewModel::editAll,
                    onSaveCustomPreset = imsConfigViewModel::saveCustomPreset,
                    onClearCustomPreset = imsConfigViewModel::clearCustomPreset,
                    onLoadHistory = imsConfigViewModel::loadHistory,
                    onRefresh = { imsConfigViewModel.load(selectedSim?.subId, shizukuStatus == ShizukuStatus.READY, discardEdits = true) },
                    onRetryRead = { imsConfigViewModel.load(selectedSim?.subId, shizukuStatus == ShizukuStatus.READY) },
                    onApply = imsConfigViewModel::apply,
                    backendEpoch = backendStatus.epoch,
                    onReset = { sim ->
                        val epoch = backendStatus.epoch
                        viewModel.onResetConfiguration(sim, epoch) { success ->
                            if (viewModel.backendStatus.value.epoch == epoch) {
                                imsConfigViewModel.reloadAfterReset(sim.subId, success)
                            }
                        }
                    },
                    onOpenBackendSettings = { navigate(TensorImsRoutes.BACKEND_SETTINGS) },
                    onBack = onBack,
                )
            }

            composable(TensorImsRoutes.SYSTEM_NETWORK) {
                SystemNetworkScreen(
                    state = systemNetworkState,
                    onRefresh = systemNetworkViewModel::loadCaptivePortal,
                    onDiscardDraftAndReload = systemNetworkViewModel::discardDraftAndReload,
                    onOpenCaptivePortal = { navigate(TensorImsRoutes.CAPTIVE_PORTAL) },
                    onOpenApnIpv6 = { navigate(TensorImsRoutes.APN_IPV6) },
                    onBack = onBack,
                )
            }

            composable(TensorImsRoutes.APN_IPV6) {
                val apnIpv6State by systemNetworkViewModel.apnIpv6State.collectAsStateWithLifecycle()
                ApnIpv6Screen(
                    state = apnIpv6State,
                    backendReady = shizukuStatus == ShizukuStatus.READY,
                    onRefresh = systemNetworkViewModel::loadApnIpv6,
                    onEnable = systemNetworkViewModel::enableApnIpv6,
                    onRestore = systemNetworkViewModel::restoreApnIpv6,
                    onNoticeShown = systemNetworkViewModel::clearApnIpv6Notice,
                    onBack = onBack,
                )
            }

            composable(TensorImsRoutes.CAPTIVE_PORTAL) {
                CaptivePortalScreen(
                    state = systemNetworkState,
                    shizukuStatus = shizukuStatus,
                    onRefresh = systemNetworkViewModel::loadCaptivePortal,
                    onDiscardDraftAndReload = systemNetworkViewModel::discardDraftAndReload,
                    onModeChange = systemNetworkViewModel::setMode,
                    onHttpUrlChange = systemNetworkViewModel::setHttpUrl,
                    onHttpsUrlChange = systemNetworkViewModel::setHttpsUrl,
                    onSave = systemNetworkViewModel::saveCaptivePortal,
                    onNoticeShown = systemNetworkViewModel::clearNotice,
                    onBack = onBack,
                )
            }

            composable(TensorImsRoutes.ADVANCED_TOOLS) {
                AdvancedToolsScreen(
                    selectedSim = selectedSim,
                    shizukuStatus = shizukuStatus,
                    isOperationInProgress = isOperationInProgress,
                    persistentVolteState = persistentVolteState,
                    onEnablePersistentVolte = {
                        viewModel.onPersistentVolteChange(it, restore = false)
                    },
                    onRestorePersistentVolte = {
                        viewModel.onPersistentVolteChange(it, restore = true)
                    },
                    onRefreshPersistentVolte = viewModel::refreshPersistentVolte,
                    onBack = onBack,
                )
            }
        }
        if (backendStatus.mode == BackendMode.UNSET && !firstChoiceDismissed) {
            BackendChoiceDialog(
                currentMode = backendStatus.mode,
                enabled = backendUiActions(backendStatus, backendAction.inProgress, isOperationInProgress).canChooseMode,
                onChoose = { mode ->
                    firstChoiceDismissed = true
                    viewModel.chooseBackend(mode)
                    navigate(TensorImsRoutes.BACKEND_SETTINGS)
                },
                onDismiss = { firstChoiceDismissed = true },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshBackendStatus()
        viewModel.refreshPersistentVolte()
    }
}
