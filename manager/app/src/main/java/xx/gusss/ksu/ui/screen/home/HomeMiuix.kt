package xx.gusss.ksu.ui.screen.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import xx.gusss.ksu.KernelVersion
import xx.gusss.ksu.Natives
import xx.gusss.ksu.R
import xx.gusss.ksu.ui.component.WarningLevel
import xx.gusss.ksu.ui.component.bottombar.LocalRailCenterObstructionStart
import xx.gusss.ksu.ui.component.bottombar.LocalRailTitleAlpha
import xx.gusss.ksu.ui.component.bottombar.miuixPageHorizontalInsets
import xx.gusss.ksu.ui.component.bottombar.miuixPageTopBarInsets
import xx.gusss.ksu.ui.component.dialog.rememberConfirmDialog
import xx.gusss.ksu.ui.component.miuix.WarningCard
import xx.gusss.ksu.ui.component.rebootlistpopup.RebootListPopupMiuix
import xx.gusss.ksu.ui.component.statustag.StatusTag
import xx.gusss.ksu.ui.theme.LocalEnableBlur
import xx.gusss.ksu.ui.theme.LocalGlassBackground
import xx.gusss.ksu.ui.theme.isInDarkTheme
import xx.gusss.ksu.ui.util.BootStageStatus
import xx.gusss.ksu.ui.util.module.LatestVersionInfo
import xx.gusss.ksu.ui.util.overScrollTopAppBar
import xx.gusss.ksu.ui.util.rememberBlurBackdrop
import xx.gusss.ksu.ui.util.shouldShowSplitPane
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.glass.GlassTopAppBar
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.symbol.BookCourseSchedule
import top.yukonga.miuix.kmp.icon.symbol.ChevronForward
import top.yukonga.miuix.kmp.icon.symbol.Favorites
import top.yukonga.miuix.kmp.icon.symbol.Filter
import top.yukonga.miuix.kmp.icon.symbol.Fingerprint
import top.yukonga.miuix.kmp.icon.symbol.OuterScreenApps
import top.yukonga.miuix.kmp.icon.symbol.PhoneBackupRestore
import top.yukonga.miuix.kmp.icon.symbol.PrivacySecurity
import top.yukonga.miuix.kmp.icon.symbol.Processor
import top.yukonga.miuix.kmp.icon.symbol.SecurityCheck
import top.yukonga.miuix.kmp.icon.symbol.Tags
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.symbol.SymbolWeights
import top.yukonga.miuix.kmp.symbol.toImageVector
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.isDynamicColor
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@Composable
fun HomePagerMiuix(
    state: HomeUiState,
    actions: HomeActions,
    bottomInnerPadding: Dp,
    summary: HomeSummary? = null,
    aurora: Boolean = false,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val enableBlur = LocalEnableBlur.current
    val backdrop = rememberBlurBackdrop(enableBlur)
    Scaffold(
        topBar = {
            TopBar(
                scrollBehavior = scrollBehavior,
                backdrop = backdrop,
            )
        },
        popupHost = { },
        contentWindowInsets = miuixPageHorizontalInsets()
    ) { innerPadding ->
        Box(modifier = if (backdrop != null) Modifier.layerBackdrop(backdrop) else Modifier) {
            LazyColumn(
                modifier = Modifier
                    .focusRestorer()
                    .fillMaxHeight()
                    .scrollEndHaptic()
                    .overScrollTopAppBar(scrollBehavior)
                    .nestedScroll(scrollBehavior.nestedScrollConnection)
                    .padding(horizontal = 12.dp),
                contentPadding = innerPadding,
                overscrollEffect = null,
            ) {
                item {
                    Column(
                        modifier = Modifier.padding(top = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (state.checkUpdateEnabled) {
                            UpdateCard(state = state, actions = actions)
                        }
                        // One boot-health card for both checks: #3722 boot-stage records take
                        // priority, #3706 last-successful-boot fills in when stages look fine.
                        val bootWarningMessage: String?
                        val bootWarningLevel: WarningLevel
                        when (val status = state.bootStageStatus) {
                            is BootStageStatus.Incomplete -> {
                                bootWarningMessage = stringResource(
                                    R.string.home_boot_stages_incomplete,
                                    status.stages.joinToString(", ") { it.displayName },
                                )
                                bootWarningLevel = WarningLevel.Error
                            }

                            BootStageStatus.RecordsMissing -> {
                                bootWarningMessage = stringResource(R.string.home_boot_stage_records_missing)
                                bootWarningLevel = WarningLevel.Notice
                            }

                            BootStageStatus.Successful -> {
                                bootWarningMessage = if (state.showKsudWarning) {
                                    stringResource(
                                        if (state.isLateLoadMode) R.string.home_late_load_warning
                                        else R.string.home_ksud_not_loaded_warning
                                    )
                                } else {
                                    null
                                }
                                bootWarningLevel = WarningLevel.Error
                            }
                        }
                        if (bootWarningMessage != null) {
                            WarningCard(
                                message = bootWarningMessage,
                                level = bootWarningLevel,
                                onClick = actions.onKsudWarningClick,
                            )
                        }
                        if (state.showManagerPrBuildWarning) {
                            WarningCard(stringResource(id = R.string.home_pr_build_warning), level = WarningLevel.Notice)
                        } else if (state.showKernelPrBuildWarning) {
                            WarningCard(stringResource(id = R.string.home_pr_kernel_warning), level = WarningLevel.Notice)
                        }
                        if (state.requiresNewKernel) {
                            WarningCard(
                                stringResource(
                                    id = if (state.canInstallKernelUpdate) R.string.require_kernel_version else R.string.require_kernel_version_gki
                                ),
                                onClick = if (state.canInstallKernelUpdate) actions.onInstallClick else null
                            )
                        }
                        if (state.requiresNewManager) {
                            WarningCard(
                                stringResource(
                                    id = R.string.require_manager_version
                                )
                            )
                        }
                        if (state.showLkmUpdate) {
                            WarningCard(
                                message = stringResource(R.string.home_lkm_update_available),
                                level = WarningLevel.Notice,
                                onClick = actions.onInstallClick,
                            )
                        }
                        // Limited-mode summary with the concrete UAPI numbers. It replaces
                        // the plain root warning, which would only repeat its root line; the
                        // requires-new-kernel/manager cards stay for their install action.
                        val showLimitedMode = state.ksuVersion != null &&
                            !(state.isManager && state.kernelUAPIVersion == Natives.managerUAPIVersion && state.isRootAvailable)
                        if (showLimitedMode) {
                            WarningCard(
                                stringResource(
                                    id = R.string.home_limited_mode,
                                    stringResource(if (state.isManager) R.string.home_limited_yes else R.string.home_limited_no),
                                    stringResource(if (state.isRootAvailable) R.string.home_limited_yes else R.string.home_limited_no),
                                    // Null only when not the manager, which the card condition excludes.
                                    state.kernelUAPIVersion ?: 0,
                                    Natives.managerUAPIVersion
                                )
                            )
                        }
                        if (state.showRootWarning && !showLimitedMode) {
                            WarningCard(stringResource(id = R.string.grant_root_failed))
                        }
                        StatusCard(
                            state = state,
                            actions = actions,
                            aurora = aurora,
                        )
                        val showPendingRebootDialog = rememberPendingRebootDialog(state.pendingReboot)
                        if (state.pendingReboot.isNotEmpty()) {
                            WarningCard(
                                message = stringResource(id = R.string.pending_reboot_card_title, state.pendingReboot.size),
                                level = WarningLevel.Notice,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = showPendingRebootDialog
                            )
                        }
                        // Concept summary cards sit right under the Working
                        // card: status and warnings keep priority at the
                        // top, counts follow before the info card.
                        if (summary != null) {
                            SummaryCards(summary = summary, actions = actions, aurora = aurora)
                        }
                        if (aurora && !state.simpleMode) {
                            LiveSystemPanel()
                        }
                        InfoCard(
                            systemInfo = state.systemInfo,
                            modifier = Modifier.fillMaxWidth(),
                            aurora = aurora,
                            simpleMode = state.simpleMode,
                            showIcons = state.homeCardIcons,
                        )
                        if (!state.simpleMode) {
                            SupportLinks(
                                onOpenUrl = actions.onOpenUrl,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Spacer(
                            Modifier.height(
                                bottomInnerPadding
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateCard(
    state: HomeUiState,
    actions: HomeActions,
) {
    val newVersion = state.latestVersionInfo
    val title = stringResource(id = R.string.module_changelog)
    val updateText = stringResource(id = R.string.module_update)
    val updateDialog = rememberConfirmDialog(onConfirm = { actions.onOpenUrl(newVersion.downloadUrl) })

    AnimatedVisibility(
        visible = state.hasUpdate,
        enter = fadeIn() + expandVertically(),
        exit = shrinkVertically() + fadeOut()
    ) {
        WarningCard(
            message = stringResource(id = R.string.new_version_available, newVersion.versionCode),
            level = WarningLevel.Notice,
            onClick = {
                if (newVersion.changelog.isEmpty()) {
                    actions.onOpenUrl(newVersion.downloadUrl)
                } else {
                    updateDialog.showConfirm(
                        title = title,
                        content = newVersion.changelog,
                        markdown = true,
                        confirm = updateText
                    )
                }
            }
        )
    }
}

@Composable
private fun TopBar(
    scrollBehavior: ScrollBehavior,
    backdrop: LayerBackdrop?,
) {
    GlassTopAppBar(
        expandable = !shouldShowSplitPane(),
        titleAlpha = LocalRailTitleAlpha.current,
        centerObstructionStart = LocalRailCenterObstructionStart.current(),
        contentModifier = Modifier.miuixPageTopBarInsets(),
        defaultWindowInsetsPadding = false,
        backdrop = backdrop,
        progressiveBlur = true,
        title = stringResource(R.string.app_name),
        actions = {
            RebootListPopupMiuix()
        },
        scrollBehavior = scrollBehavior
    )
}

@Composable
private fun StatusCard(
    state: HomeUiState,
    actions: HomeActions,
    aurora: Boolean = false,
) {
    val ksuActive = state.ksuVersion != null
    val notInstalled = !ksuActive && state.kernelVersion.isGKI()
    val glassBackground = LocalGlassBackground.current
    val workingMode = if (ksuActive) {
        when (state.lkmMode) {
            null -> null
            true -> "LKM"
            else -> "GKI"
        }
    } else {
        null
    }
    val selinuxDisplay = when (state.systemInfo.selinuxStatus) {
        "Enforcing" -> stringResource(R.string.selinux_status_enforcing)
        "Permissive" -> stringResource(R.string.selinux_status_permissive)
        "Disabled" -> stringResource(R.string.selinux_status_disabled)
        else -> stringResource(R.string.selinux_status_unknown)
    }
    val statusTitle = when {
        ksuActive -> buildString {
            append(stringResource(id = R.string.home_working))
            if (state.isSafeMode) {
                append(" [${stringResource(id = R.string.safe_mode)}]")
            }
            if (state.isLateLoadMode) {
                append(" [${stringResource(id = R.string.jailbreak_mode)}]")
            }
        }
        notInstalled -> stringResource(R.string.home_not_installed)
        else -> stringResource(R.string.home_unsupported)
    }
    val statusSummary = when {
        ksuActive -> listOfNotNull(
            stringResource(
                R.string.home_working_version,
                "${state.ksuVersion}-${state.kernelUAPIVersion}"
            ),
            workingMode,
            "SELinux $selinuxDisplay",
        ).joinToString(" · ")
        notInstalled -> stringResource(R.string.home_click_to_install)
        else -> stringResource(R.string.home_unsupported_reason)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.defaultColors(
            // Over a custom background the Working header is frosted
            // glass like the rest, not a solid accent fill; the status
            // icon keeps the accent color. Without a background it
            // keeps the normal tonal fill.
            color = when {
                glassBackground && ksuActive -> colorScheme.surfaceContainer
                ksuActive && isDynamicColor -> colorScheme.secondaryContainerVariant
                ksuActive -> colorScheme.secondaryContainer
                isDynamicColor -> colorScheme.errorContainer
                else -> colorScheme.surfaceContainer
            },
            contentColor = when {
                glassBackground && ksuActive -> colorScheme.onSurface
                ksuActive && isDynamicColor -> colorScheme.onSecondaryContainerVariant
                ksuActive -> colorScheme.onSurfaceContainer
                isDynamicColor -> colorScheme.onErrorContainer
                else -> colorScheme.onSurface
            },
        ),
        onClick = {
            if (!state.isLateLoadMode) {
                actions.onInstallClick()
            }
        },
        showIndication = !state.isLateLoadMode,
        pressFeedbackType = PressFeedbackType.Tilt
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(if (aurora) 24.dp else 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(if (aurora) 80.dp else 72.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        if (ksuActive) colorScheme.primaryContainer
                        else colorScheme.errorContainer
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    modifier = Modifier.size(40.dp),
                    imageVector = if (ksuActive) {
                        Icons.Rounded.CheckCircleOutline
                    } else {
                        Icons.Rounded.ErrorOutline
                    },
                    tint = if (ksuActive) colorScheme.primary else colorScheme.error,
                    contentDescription = statusTitle
                )
            }
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(
                                if (ksuActive) Color(0xFF30D158) else colorScheme.error
                            )
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = statusTitle,
                        fontSize = if (aurora) 28.sp else 24.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = statusSummary,
                        modifier = Modifier.weight(1f, fill = false),
                        fontSize = 15.sp,
                    )
                    if (state.showCustomLkmBadge) {
                        Spacer(Modifier.width(8.dp))
                        StatusTag(
                            label = stringResource(R.string.home_lkm_custom),
                            contentColor = if (isDynamicColor) {
                                colorScheme.onTertiaryContainer
                            } else if (isInDarkTheme()) {
                                Color(0xFFB8E8C5)
                            } else {
                                Color(0xFF164A29)
                            },
                            backgroundColor = if (isDynamicColor) {
                                colorScheme.tertiaryContainer
                            } else if (isInDarkTheme()) {
                                Color(0xFF315D3E)
                            } else {
                                Color(0xFFB8E8C5)
                            },
                        )
                    }
                }
            }
            if (notInstalled && state.isSELinuxPermissive) {
                TextButton(
                    text = stringResource(R.string.home_jailbreak),
                    onClick = actions.onJailbreakClick,
                    colors = ButtonDefaults.textButtonColorsPrimary()
                )
            } else if (!state.isLateLoadMode) {
                Icon(
                    imageVector = MiuixIcons.Symbol.ChevronForward.toImageVector(),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }
}

@Composable
private fun SummaryCards(
    summary: HomeSummary,
    actions: HomeActions,
    aurora: Boolean = false,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SummaryCard(
            modifier = Modifier.weight(1f),
            icon = MiuixIcons.Symbol.PrivacySecurity.toImageVector(),
            label = stringResource(R.string.superuser),
            count = summary.superuserCount,
            onClick = actions.onSuperuserClick,
            aurora = aurora,
        )
        SummaryCard(
            modifier = Modifier.weight(1f),
            icon = MiuixIcons.Symbol.OuterScreenApps.toImageVector(),
            label = stringResource(R.string.home_summary_modules),
            count = summary.moduleCount,
            onClick = actions.onModulesClick,
            aurora = aurora,
        )
    }
}

@Composable
private fun SummaryCard(
    modifier: Modifier,
    icon: ImageVector,
    label: String,
    count: Int,
    onClick: () -> Unit,
    aurora: Boolean = false,
) {
    Card(
        modifier = modifier,
        insideMargin = PaddingValues(0.dp),
        onClick = onClick,
        pressFeedbackType = PressFeedbackType.Tilt,
    ) {
        if (aurora) {
            // Compact horizontal stat card: icon left, label and count
            // right, no empty space under the number.
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        modifier = Modifier.size(22.dp),
                        tint = colorScheme.primary,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = label,
                        fontSize = 13.sp,
                        color = colorScheme.onSurface.copy(alpha = 0.85f),
                    )
                    Text(
                        text = count.toString(),
                        fontSize = 24.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSurface,
                    )
                }
                Icon(
                    imageVector = MiuixIcons.Symbol.ChevronForward.toImageVector(),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = colorScheme.onSurface.copy(alpha = 0.7f),
                )
            }
        } else {
            Column(modifier = Modifier.padding(16.dp)) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        modifier = Modifier.size(24.dp),
                        tint = colorScheme.primary,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = label,
                    fontSize = 15.sp,
                    color = colorScheme.onSurfaceVariantSummary,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = count.toString(),
                        fontSize = 30.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colorScheme.onSurface,
                    )
                    Spacer(Modifier.weight(1f))
                    Icon(
                        imageVector = MiuixIcons.Symbol.ChevronForward.toImageVector(),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveSystemPanel() {
    val state = rememberLiveSystemInfo()
    val info = state.info
    val unavailable = stringResource(R.string.home_live_unavailable)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0xFF30D158))
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.home_live_system),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurface,
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LiveTile(
                    modifier = Modifier.weight(1f),
                    label = stringResource(R.string.home_live_memory),
                    value = info.memoryUsedPercent?.let { "$it%" } ?: unavailable,
                    fraction = info.memoryUsedPercent?.let { it / 100f },
                )
                LiveTile(
                    modifier = Modifier.weight(1f),
                    label = stringResource(R.string.home_live_battery),
                    value = info.batteryPercent?.let { "$it%" } ?: unavailable,
                    fraction = info.batteryPercent?.let { it / 100f },
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                LiveTile(
                    modifier = Modifier.weight(1f),
                    label = stringResource(R.string.home_live_cpu),
                    value = info.cpuFreqMhz?.let {
                        if (it >= 1000) "%.2f GHz".format(it / 1000f) else "$it MHz"
                    } ?: unavailable,
                    fraction = null,
                )
                LiveTile(
                    modifier = Modifier.weight(1f),
                    label = stringResource(R.string.home_live_cpu_temp),
                    value = info.cpuTempCelsius?.let { "%.1f \u00B0C".format(it) } ?: unavailable,
                    fraction = null,
                )
            }
            if (state.cpuHistoryMhz.size >= 2) {
                Spacer(Modifier.height(12.dp))
                LiveSparkline(cpuHistoryMhz = state.cpuHistoryMhz)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    LiveLegendDot(
                        color = colorScheme.primary,
                        label = stringResource(R.string.home_live_cpu),
                    )
                }
            }
        }
    }
}

/** CPU frequency history as a gradient line over a glass tile. Memory stays a tile value only; its near-constant line added no signal. */
@Composable
private fun LiveSparkline(
    cpuHistoryMhz: List<Float>,
) {
    val cpuColor = colorScheme.primary
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(72.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(colorScheme.surfaceContainer)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        fun linePath(values: List<Float>, maxValue: Float): Path? {
            if (values.size < 2 || maxValue <= 0f) return null
            val stepX = size.width / (values.size - 1).coerceAtLeast(1)
            return Path().apply {
                values.forEachIndexed { index, value ->
                    val x = index * stepX
                    val y = size.height -
                        (value / maxValue).coerceIn(0f, 1f) * size.height
                    if (index == 0) moveTo(x, y) else lineTo(x, y)
                }
            }
        }
        val cpuMax = maxOf(cpuHistoryMhz.maxOrNull() ?: 0f, 1000f)
        linePath(cpuHistoryMhz, cpuMax)?.let { path ->
            val fill = Path().apply {
                addPath(path)
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            }
            drawPath(
                path = fill,
                brush = Brush.verticalGradient(
                    colors = listOf(cpuColor.copy(alpha = 0.35f), Color.Transparent),
                ),
            )
            drawPath(
                path = path,
                color = cpuColor,
                style = Stroke(width = 2.5f, cap = StrokeCap.Round),
            )
            val lastY = size.height -
                ((cpuHistoryMhz.last() / cpuMax).coerceIn(0f, 1f) * size.height)
            drawCircle(color = cpuColor, radius = 4f, center = Offset(size.width, lastY))
        }
    }
}

@Composable
private fun LiveLegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(color)
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            color = colorScheme.onSurfaceVariantSummary,
        )
    }
}

@Composable
private fun LiveTile(
    modifier: Modifier,
    label: String,
    value: String,
    fraction: Float?,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(colorScheme.surfaceContainer)
            .padding(12.dp),
    ) {
        Text(text = label, fontSize = 13.sp, color = colorScheme.onSurface.copy(alpha = 0.85f))
        Spacer(Modifier.height(2.dp))
        Text(
            text = value,
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
            color = colorScheme.onSurface,
        )
        if (fraction != null) {
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(colorScheme.outline.copy(alpha = 0.25f)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction.coerceIn(0f, 1f))
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(colorScheme.primary),
                )
            }
        }
    }
}

@Composable
private fun SupportLinks(
    onOpenUrl: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val learnMoreUrl = stringResource(R.string.home_learn_kernelsu_url)

    Card(modifier = modifier) {
        ArrowPreference(
            title = stringResource(R.string.home_support_title),
            summary = stringResource(R.string.home_support_content),
            startAction = {
                Icon(
                    imageVector = MiuixIcons.Symbol.Favorites.toImageVector(weight = SymbolWeights.Medium),
                    contentDescription = stringResource(R.string.home_support_title),
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = { onOpenUrl("https://patreon.com/weishu") },
        )
        HomeInsetDivider(startPadding = 16.dp)
        ArrowPreference(
            title = stringResource(R.string.home_learn_kernelsu),
            summary = stringResource(R.string.home_click_to_learn_kernelsu),
            startAction = {
                Icon(
                    imageVector = MiuixIcons.Symbol.BookCourseSchedule.toImageVector(weight = SymbolWeights.Medium),
                    contentDescription = stringResource(R.string.home_learn_kernelsu),
                    modifier = Modifier.padding(end = 6.dp),
                    tint = colorScheme.onBackground,
                )
            },
            onClick = { onOpenUrl(learnMoreUrl) },
        )
    }
}

@Composable
private fun InfoCard(
    systemInfo: SystemInfo,
    modifier: Modifier = Modifier,
    aurora: Boolean = false,
    simpleMode: Boolean = false,
    showIcons: Boolean = true,
) {
    @Composable
    fun InfoText(
        icon: ImageVector,
        title: String,
        content: String,
        bottomPadding: Dp = 12.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = bottomPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showIcons) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    modifier = Modifier
                        .padding(end = 12.dp)
                        .size(24.dp),
                    tint = colorScheme.onSurface,
                )
            }
            Column {
                Text(
                    text = title,
                    fontSize = MiuixTheme.textStyles.headline1.fontSize,
                    fontWeight = FontWeight.Medium,
                    color = colorScheme.onSurface,
                )
                Text(
                    text = content,
                    fontSize = MiuixTheme.textStyles.body2.fontSize,
                    color = colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }

    val selinuxDisplay = when (systemInfo.selinuxStatus) {
        "Enforcing" -> stringResource(R.string.selinux_status_enforcing)
        "Permissive" -> stringResource(R.string.selinux_status_permissive)
        "Disabled" -> stringResource(R.string.selinux_status_disabled)
        else -> stringResource(R.string.selinux_status_unknown)
    }
    val seccompDisplay = when (systemInfo.seccompStatus) {
        -1 -> stringResource(R.string.seccomp_status_not_supported)
        0 -> stringResource(R.string.seccomp_status_disabled)
        1 -> stringResource(R.string.seccomp_status_strict)
        2 -> stringResource(R.string.seccomp_status_filter)
        else -> stringResource(R.string.seccomp_status_unknown)
    }

    if (aurora) {
        // Compact two-column info grid; fingerprint spans full width
        // because its value never fits half a row.
        @Composable
        fun InfoCell(
            cellModifier: Modifier,
            icon: ImageVector,
            title: String,
            content: String,
        ) {
            Column(
                modifier = cellModifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(colorScheme.surfaceContainer)
                    .padding(12.dp),
            ) {
                if (showIcons) {
                    Icon(
                        imageVector = icon,
                        contentDescription = title,
                        modifier = Modifier.size(20.dp),
                        tint = colorScheme.primary,
                    )
                    Spacer(Modifier.height(6.dp))
                }
                Text(
                    text = title,
                    fontSize = 12.sp,
                    color = colorScheme.onSurface.copy(alpha = 0.85f),
                )
                Text(
                    text = content,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = colorScheme.onSurface,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        Card(modifier = modifier) {
            Column(
                modifier = Modifier.padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                InfoCell(
                    Modifier.fillMaxWidth(),
                    MiuixIcons.Symbol.Processor.toImageVector(weight = SymbolWeights.Medium),
                    stringResource(R.string.home_kernel),
                    systemInfo.kernelVersion,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    InfoCell(
                        Modifier.weight(1f),
                        MiuixIcons.Symbol.Tags.toImageVector(weight = SymbolWeights.Medium),
                        stringResource(R.string.home_manager_version),
                        systemInfo.managerVersion,
                    )
                    InfoCell(
                        Modifier.weight(1f),
                        MiuixIcons.Symbol.PhoneBackupRestore.toImageVector(weight = SymbolWeights.Medium),
                        stringResource(R.string.home_device_model),
                        systemInfo.deviceModel,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    InfoCell(
                        Modifier.weight(1f),
                        MiuixIcons.Symbol.SecurityCheck.toImageVector(weight = SymbolWeights.Medium),
                        stringResource(R.string.home_selinux_status),
                        selinuxDisplay,
                    )
                    InfoCell(
                        Modifier.weight(1f),
                        MiuixIcons.Symbol.Filter.toImageVector(weight = SymbolWeights.Medium),
                        stringResource(R.string.home_seccomp_status),
                        seccompDisplay,
                    )
                }
                if (!simpleMode) {
                    val extras = buildList {
                        if (systemInfo.androidVersion.isNotEmpty()) {
                            add(stringResource(R.string.home_android_version) to systemInfo.androidVersion)
                        }
                        if (systemInfo.hookType.isNotEmpty()) {
                            add(stringResource(R.string.home_hook_type) to systemInfo.hookType)
                        }
                        if (systemInfo.zygisk.isNotEmpty()) {
                            add(stringResource(R.string.home_zygisk) to systemInfo.zygisk)
                        }
                        if (systemInfo.metamodule.isNotEmpty()) {
                            add(stringResource(R.string.home_metamodule) to systemInfo.metamodule)
                        }
                        if (systemInfo.susfs.isNotEmpty()) {
                            add(stringResource(R.string.home_susfs) to systemInfo.susfs)
                        }
                    }
                    extras.chunked(2).forEach { pair ->
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            pair.forEach { (title, content) ->
                                InfoCell(
                                    Modifier.weight(1f),
                                    MiuixIcons.Symbol.Processor.toImageVector(weight = SymbolWeights.Medium),
                                    title,
                                    content,
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
                InfoCell(
                    Modifier.fillMaxWidth(),
                    MiuixIcons.Symbol.Fingerprint.toImageVector(weight = SymbolWeights.Regular),
                    stringResource(R.string.home_fingerprint),
                    systemInfo.fingerprint,
                )
            }
        }
        return
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                InfoText(
                    icon = MiuixIcons.Symbol.Tags.toImageVector(weight = SymbolWeights.Medium),
                    title = stringResource(R.string.home_manager_version),
                    content = systemInfo.managerVersion,
                )
                HomeInsetDivider()
                InfoText(
                    icon = MiuixIcons.Symbol.Processor.toImageVector(weight = SymbolWeights.Medium),
                    title = stringResource(R.string.home_kernel),
                    content = systemInfo.kernelVersion,
                )
                HomeInsetDivider()
                InfoText(
                    icon = MiuixIcons.Symbol.PhoneBackupRestore.toImageVector(weight = SymbolWeights.Medium),
                    title = stringResource(R.string.home_device_model),
                    content = systemInfo.deviceModel,
                )
                HomeInsetDivider()
                InfoText(
                    icon = MiuixIcons.Symbol.Fingerprint.toImageVector(weight = SymbolWeights.Regular),
                    title = stringResource(R.string.home_fingerprint),
                    content = systemInfo.fingerprint,
                    bottomPadding = 0.dp,
                )
            }
        }
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                InfoText(
                    icon = MiuixIcons.Symbol.SecurityCheck.toImageVector(weight = SymbolWeights.Medium),
                    title = stringResource(R.string.home_selinux_status),
                    content = selinuxDisplay,
                )
                HomeInsetDivider()
                InfoText(
                    icon = MiuixIcons.Symbol.Filter.toImageVector(weight = SymbolWeights.Medium),
                    title = stringResource(R.string.home_seccomp_status),
                    content = seccompDisplay,
                    bottomPadding = if (simpleMode) 0.dp else 12.dp,
                )
                if (!simpleMode) {
                    val extras = buildList {
                        if (systemInfo.androidVersion.isNotEmpty()) {
                            add(stringResource(R.string.home_android_version) to systemInfo.androidVersion)
                        }
                        if (systemInfo.hookType.isNotEmpty()) {
                            add(stringResource(R.string.home_hook_type) to systemInfo.hookType)
                        }
                        if (systemInfo.zygisk.isNotEmpty()) {
                            add(stringResource(R.string.home_zygisk) to systemInfo.zygisk)
                        }
                        if (systemInfo.metamodule.isNotEmpty()) {
                            add(stringResource(R.string.home_metamodule) to systemInfo.metamodule)
                        }
                        if (systemInfo.susfs.isNotEmpty()) {
                            add(stringResource(R.string.home_susfs) to systemInfo.susfs)
                        }
                    }
                    extras.forEachIndexed { index, (title, content) ->
                        HomeInsetDivider()
                        InfoText(
                            icon = MiuixIcons.Symbol.Processor.toImageVector(weight = SymbolWeights.Medium),
                            title = title,
                            content = content,
                            bottomPadding = if (index == extras.lastIndex) 0.dp else 12.dp,
                        )
                    }
                }
            }
        }
    }
}

@Preview(name = "Activated")
@Composable
private fun StatusCardActivatedPreview() {
    StatusCard(
        state = previewHomeScreenState(ksuVersion = 12345, lkmMode = true),
        actions = HomeActions({}, {})
    )
}

@Preview(name = "Not Activated")
@Composable
private fun StatusCardNotActivatedPreview() {
    StatusCard(state = previewHomeScreenState(ksuVersion = null, lkmMode = null), actions = HomeActions({}, {}))
}

@Preview(name = "Permissive")
@Composable
private fun StatusCardPermissivePreview() {
    StatusCard(
        state = previewHomeScreenState(ksuVersion = null, lkmMode = null, selinuxStatus = "Permissive"),
        actions = HomeActions({}, {})
    )
}

@Preview(name = "Jailbreak")
@Composable
private fun StatusCardJailbreakPreview() {
    StatusCard(
        state = previewHomeScreenState(ksuVersion = 12345, lkmMode = true, isLateLoadMode = true),
        actions = HomeActions({}, {})
    )
}

private val previewSystemInfo = SystemInfo(
    kernelVersion = "6.12.23-android16-5-g123456789000-abogki123456789-4k",
    managerVersion = "3.0.0 (30000)",
    deviceModel = "Xiaomi 17 Pro Max",
    fingerprint = "Xiaomi/popsicle/popsicle:16/BQ2A.250705.001-BP2A.250605.031.A3/OS3.0.313.0.WPBCNXM:user/release-keys",
    selinuxStatus = "Enforcing",
    seccompStatus = 2
)

private val previewUriHandler = object : UriHandler {
    override fun openUri(uri: String) {}
}

@Composable
private fun HomeScreenPreviewContent(
    ksuVersion: Int?,
    lkmMode: Boolean?,
    isSafeMode: Boolean = false,
    isLateLoadMode: Boolean = false,
    selinuxStatus: String = "Enforcing",
) {
    CompositionLocalProvider(LocalUriHandler provides previewUriHandler) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val actions = HomeActions({}, {})
            StatusCard(
                state = previewHomeScreenState(
                    ksuVersion = ksuVersion,
                    lkmMode = lkmMode,
                    isSafeMode = isSafeMode,
                    isLateLoadMode = isLateLoadMode,
                    selinuxStatus = selinuxStatus,
                ),
                actions = actions
            )
            InfoCard(
                systemInfo = previewSystemInfo.copy(selinuxStatus = selinuxStatus),
                modifier = Modifier.fillMaxWidth(),
            )
            SupportLinks(
                onOpenUrl = {},
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Preview(name = "Home Activated", showBackground = true)
@Composable
private fun HomeScreenActivatedPreview() {
    HomeScreenPreviewContent(ksuVersion = 12345, lkmMode = true)
}

@Preview(name = "Home Not Activated", showBackground = true)
@Composable
private fun HomeScreenNotActivatedPreview() {
    HomeScreenPreviewContent(ksuVersion = null, lkmMode = null)
}

@Preview(name = "Home Permissive", showBackground = true)
@Composable
private fun HomeScreenPermissivePreview() {
    HomeScreenPreviewContent(ksuVersion = null, lkmMode = null, selinuxStatus = "Permissive")
}

@Preview(name = "Home Jailbreak", showBackground = true)
@Composable
private fun HomeScreenJailbreakPreview() {
    HomeScreenPreviewContent(ksuVersion = 12345, lkmMode = true, isLateLoadMode = true)
}

private fun previewHomeScreenState(
    ksuVersion: Int?,
    lkmMode: Boolean?,
    isSafeMode: Boolean = false,
    isLateLoadMode: Boolean = false,
    selinuxStatus: String = "Enforcing",
) = HomeUiState(
    kernelVersion = KernelVersion(6, 1, 0),
    ksuVersion = ksuVersion,
    lkmMode = lkmMode,
    isLkmBundled = lkmMode == true,
    isManager = true,
    isManagerPrBuild = false,
    isKernelPrBuild = false,
    requiresNewKernel = false,
    requiresNewManager = false,
    isRootAvailable = ksuVersion != null,
    isSafeMode = isSafeMode,
    isLateLoadMode = isLateLoadMode,
    checkUpdateEnabled = false,
    latestVersionInfo = LatestVersionInfo(),
    currentManagerVersionCode = 10000,
    systemInfo = previewSystemInfo.copy(selinuxStatus = selinuxStatus),
    kernelUAPIVersion = 1,
    managerUAPIVersion = 1,
)

/** Indented hairline between rows of an inset grouped card. */
@Composable
private fun HomeInsetDivider(startPadding: Dp = 36.dp) {
    HorizontalDivider(
        modifier = Modifier.padding(start = startPadding, bottom = 12.dp),
        thickness = 0.5.dp,
        color = colorScheme.outline.copy(alpha = 0.5f),
    )
}
