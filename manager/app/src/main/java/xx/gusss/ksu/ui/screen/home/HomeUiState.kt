package xx.gusss.ksu.ui.screen.home

import androidx.compose.runtime.Immutable
import xx.gusss.ksu.KernelVersion
import xx.gusss.ksu.ui.util.BootStageStatus
import xx.gusss.ksu.ui.util.PendingChange
import xx.gusss.ksu.ui.util.module.LatestVersionInfo

@Immutable
data class HomeUiState(
    val kernelVersion: KernelVersion,
    val ksuVersion: Int?,
    val managerUAPIVersion: Int,
    val kernelUAPIVersion: Int?,
    val lkmMode: Boolean?,
    val isLkmBundled: Boolean,
    val isManager: Boolean,
    val isManagerPrBuild: Boolean,
    val isKernelPrBuild: Boolean,
    val requiresNewKernel: Boolean,
    val requiresNewManager: Boolean,
    val isRootAvailable: Boolean,
    val isSafeMode: Boolean,
    val isLateLoadMode: Boolean,
    val checkUpdateEnabled: Boolean,
    val latestVersionInfo: LatestVersionInfo,
    val currentManagerVersionCode: Long,
    val systemInfo: SystemInfo,
    val bootStageStatus: BootStageStatus = BootStageStatus.Successful,
    val showKsudWarning: Boolean = false,
    val simpleMode: Boolean = false,
    val homeCardIcons: Boolean = true,
    val pendingReboot: List<PendingChange> = emptyList(),
) {
    val isSELinuxPermissive: Boolean
        get() = systemInfo.selinuxStatus == "Permissive"

    val showGkiWarning: Boolean
        get() = ksuVersion != null && lkmMode == false

    val showLkmUpdate: Boolean
        get() = isManager &&
                lkmMode == true &&
                isLkmBundled &&
                // Driver versions are milestones, not Manager versionCodes.
                // The bundled LKM is driver 32800; only older drivers need it.
                (ksuVersion ?: Int.MAX_VALUE) < 32800 &&
                !requiresNewKernel &&
                !requiresNewManager

    // Jailbreak mode runs on locked bootloaders, so flashing a boot image would brick the device.
    val canInstallKernelUpdate: Boolean
        get() = lkmMode == true && !isLateLoadMode

    val showCustomLkmBadge: Boolean
        get() = lkmMode == true && !isLkmBundled

    val showRootWarning: Boolean
        get() = ksuVersion != null && !isRootAvailable

    val showManagerPrBuildWarning: Boolean
        get() = isManager && isManagerPrBuild

    val showKernelPrBuildWarning: Boolean
        get() = isManager && !isManagerPrBuild && isKernelPrBuild

    val hasUpdate: Boolean
        get() = latestVersionInfo.versionCode > currentManagerVersionCode
}

@Immutable
data class HomeActions(
    val onInstallClick: () -> Unit,
    val onOpenUrl: (String) -> Unit,
    val onJailbreakClick: () -> Unit = {},
    val onKsudWarningClick: () -> Unit = {},
    val onSuperuserClick: () -> Unit = {},
    val onModulesClick: () -> Unit = {},
)

/** Counts shown on the glass summary cards over a custom background. */
@Immutable
data class HomeSummary(
    val superuserCount: Int,
    val moduleCount: Int,
)
