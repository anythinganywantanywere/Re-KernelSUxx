package xx.gusss.ksu.ui.screen.flash

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import xx.gusss.ksu.Natives
import xx.gusss.ksu.R
import xx.gusss.ksu.data.repository.isModulePreflashEnabled
import xx.gusss.ksu.ui.LocalUiMode
import xx.gusss.ksu.ui.UiMode
import xx.gusss.ksu.ui.navigation3.LocalNavigator
import xx.gusss.ksu.ui.util.ModulePreflash
import xx.gusss.ksu.ui.util.ModulePreflashResult
import xx.gusss.ksu.ui.util.RebootSuggestion
import xx.gusss.ksu.ui.screen.module.ShortcutType
import xx.gusss.ksu.ui.util.listModules
import xx.gusss.ksu.ui.util.module.Shortcut
import xx.gusss.ksu.ui.util.reboot
import xx.gusss.ksu.ui.webui.WebUIActivity

@Composable
fun FlashScreen(flashIt: FlashIt, onBackEnabledChange: (Boolean) -> Unit) {
    val navigator = LocalNavigator.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf("") }
    val logContent = remember { StringBuilder() }
    var rebootSuggestion by rememberSaveable { mutableStateOf(RebootSuggestion.NONE) }
    var flashingStatus by rememberSaveable { mutableStateOf(FlashingStatus.FLASHING) }
    var actionInProgress by rememberSaveable { mutableStateOf(false) }
    val needJailbreakWarning = flashIt is FlashIt.FlashBoot && Natives.isLateLoadMode
    val requiresRebootChoice = flashIt is FlashIt.FlashModules &&
        rebootSuggestion == RebootSuggestion.HARD && Natives.isLateLoadMode
    var showRebootOptions by rememberSaveable { mutableStateOf(false) }
    val needModulePreflash = flashIt is FlashIt.FlashModules && isModulePreflashEnabled()
    var preflashConfirmed by rememberSaveable { mutableStateOf(!needModulePreflash) }
    var preflashResults by rememberSaveable { mutableStateOf<List<ModulePreflashResult>>(emptyList()) }
    var isPreflashInspecting by rememberSaveable { mutableStateOf(needModulePreflash && !preflashConfirmed) }
    var flashingEnabled by rememberSaveable { mutableStateOf(!needJailbreakWarning && preflashConfirmed) }
    var warningDismissed by remember { mutableStateOf(false) }
    var hotInstalledWebUiModuleId by rememberSaveable { mutableStateOf<String?>(null) }
    val webUILauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { }
    val uiMode = LocalUiMode.current
    val snackbarHost = remember { SnackbarHostState() }
    val backEnabled = flashingStatus != FlashingStatus.FLASHING

    fun isWarningPending() = needJailbreakWarning && !flashingEnabled && !warningDismissed

    SideEffect { onBackEnabledChange(backEnabled && !showRebootOptions) }
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = !backEnabled,
        onBackCompleted = {},
    )

    fun showMessage(message: String) {
        scope.launch {
            if (uiMode == UiMode.Material) {
                snackbarHost.showSnackbar(message)
            } else {
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun startReboot(suggestion: RebootSuggestion) {
        val reason = when (suggestion) {
            RebootSuggestion.NONE -> return
            RebootSuggestion.SOFT -> "soft_reboot"
            RebootSuggestion.HARD -> ""
        }
        if (actionInProgress) return
        actionInProgress = true
        scope.launch {
            withContext(Dispatchers.IO) { reboot(reason) }
        }
    }

    androidx.compose.runtime.LaunchedEffect(flashIt) {
        if (flashIt is FlashIt.FlashModules && needModulePreflash && !preflashConfirmed && preflashResults.isEmpty()) {
            isPreflashInspecting = true
            withContext(Dispatchers.IO) {
                try {
                    preflashResults = flashIt.uris.map { uri ->
                        ModulePreflash.inspectModuleZip(context, uri)
                    }
                } catch (e: Throwable) {
                    android.util.Log.e("FlashScreen", "Module preflash failed", e)
                } finally {
                    isPreflashInspecting = false
                }
            }
        }
    }

    FlashEffect(
        flashIt = flashIt,
        text = text,
        logContent = logContent,
        onTextUpdate = { text = it },
        onRebootSuggestionChange = { rebootSuggestion = it },
        onFlashingStatusChange = { flashingStatus = it },
        enabled = flashingEnabled,
    )

    // Hot install (no reboot needed): offer the module WebUI right away,
    // like KernelSU-Next 5809300. Alpha has no getModuleMetadata, so the
    // installed ids come from the preflash inspection (or a fresh zip
    // inspection when preflash is off) and are verified against
    // listModules() so only a module that is really installed with a
    // WebUI gets the button.
    androidx.compose.runtime.LaunchedEffect(flashingStatus, rebootSuggestion) {
        if (flashingStatus != FlashingStatus.SUCCESS ||
            rebootSuggestion != RebootSuggestion.NONE ||
            flashIt !is FlashIt.FlashModules
        ) {
            return@LaunchedEffect
        }
        hotInstalledWebUiModuleId = withContext(Dispatchers.IO) {
            runCatching {
                val installed = preflashResults.ifEmpty {
                    flashIt.uris.map { ModulePreflash.inspectModuleZip(context, it) }
                }
                val moduleList = JSONArray(listModules())
                installed.asReversed().firstOrNull { module ->
                    module.hasWebUi && (0 until moduleList.length()).any { index ->
                        val moduleInfo = moduleList.getJSONObject(index)
                        moduleInfo.optString("id") == module.id &&
                            moduleInfo.optBoolean("web")
                    }
                }?.id
            }.getOrNull()
        }
    }

    val state = FlashUiState(
        text = text,
        showRebootAction = rebootSuggestion != RebootSuggestion.NONE,
        flashingStatus = flashingStatus,
        showJailbreakWarning = isWarningPending(),
        rebootLabelRes = when {
            requiresRebootChoice -> R.string.reboot_options
            rebootSuggestion == RebootSuggestion.SOFT -> R.string.reboot_soft
            else -> R.string.reboot
        },
        actionInProgress = actionInProgress,
        showPreflashDialog = needModulePreflash && !preflashConfirmed,
        preflashResults = preflashResults,
        isPreflashInspecting = isPreflashInspecting,
        hotInstalledWebUiModuleId = hotInstalledWebUiModuleId,
    )
    val actions = FlashScreenActions(
        onBack = dropUnlessResumed { if (backEnabled) navigator.pop() },
        onSaveLog = saveLog(logContent, scope) { showMessage(it) },
        onReboot = {
            if (requiresRebootChoice) {
                showRebootOptions = true
            } else {
                startReboot(rebootSuggestion)
            }
        },
        onClose = dropUnlessResumed { navigator.pop() },
        onOpenWebUi = {
            hotInstalledWebUiModuleId?.let { moduleId ->
                webUILauncher.launch(
                    Intent(context, WebUIActivity::class.java)
                        .setData(Shortcut.buildShortcutUri(moduleId, ShortcutType.WebUI))
                )
            }
        },
        onConfirmJailbreakWarning = { if (isWarningPending()) flashingEnabled = true },
        onDismissJailbreakWarning = dropUnlessResumed {
            if (isWarningPending()) {
                warningDismissed = true
                navigator.pop()
            }
        },
        onConfirmPreflash = {
            preflashConfirmed = true
            flashingEnabled = true
        },
        onDismissPreflash = dropUnlessResumed { navigator.pop() },
    )

    when (uiMode) {
        UiMode.Miuix, UiMode.Aurora -> FlashScreenMiuix(state, actions)
        UiMode.Material -> FlashScreenMaterial(state, actions, snackbarHost)
    }

    JailbreakRebootDialog(
        show = showRebootOptions,
        onChoose = { suggestion ->
            if (showRebootOptions) {
                showRebootOptions = false
                startReboot(suggestion)
            }
        },
    )
}
