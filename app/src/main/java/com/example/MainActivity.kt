package com.example

import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.automation.WebViewLifecycleManager
import com.example.security.AccessGateState
import com.example.security.GitHubLicenseGateRepository
import com.example.ui.components.DockNavItem
import com.example.ui.components.FloatingDockNavigationBar
import com.example.ui.screens.ExtensionsScreen
import com.example.ui.screens.ForceUpdateScreen
import com.example.ui.screens.HwidLockScreen
import com.example.ui.screens.RunnerScreen
import com.example.ui.screens.VaultScreen
import com.example.ui.theme.AppIcons
import com.example.ui.theme.AutoTaskTheme
import com.example.ui.theme.ElectricViolet
import com.example.ui.theme.EmeraldPrimary
import com.example.ui.theme.MutedNebula
import com.example.ui.theme.SoftWhite
import com.example.ui.theme.SpaceDeepNavy
import com.example.ui.theme.SpacePureBlack
import com.example.ui.theme.SunsetOrange
import com.example.viewmodel.MainViewModel
import kotlinx.coroutines.flow.MutableStateFlow

@VisibleForTesting
internal val testGateRepositoryOverride = MutableStateFlow<GitHubLicenseGateRepository?>(null)

private fun resolveTestGateOverride(override: GitHubLicenseGateRepository?): GitHubLicenseGateRepository? {
    // Only honor test gate injection when executing under local Robolectric JVM instrumentation
    return if (override != null && Build.FINGERPRINT.equals("robolectric", ignoreCase = true)) {
        override
    } else {
        null
    }
}

private enum class AppTab(
    val labelRes: Int,
    val icon: ImageVector,
    val testTag: String
) {
    RUNNER(R.string.tab_runner, AppIcons.PlayCircle, "nav_tab_runner"),
    EXTENSIONS(R.string.tab_extensions, AppIcons.Extension, "nav_tab_extensions"),
    VAULT(R.string.tab_vault, AppIcons.Inventory2, "nav_tab_vault")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WebViewLifecycleManager.initGlobalDefaults()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        )
        setContent {
            AutoTaskTheme(darkTheme = true) {
                AutoTaskAppRoot()
            }
        }
    }
}

@Composable
private fun AutoTaskAppRoot() {
    val context = LocalContext.current
    val testOverride by testGateRepositoryOverride.collectAsStateWithLifecycle()
    val effectiveOverride = remember(testOverride) { resolveTestGateOverride(testOverride) }

    val viewModel: MainViewModel = viewModel(
        key = if (effectiveOverride != null) "test-${effectiveOverride.hashCode()}" else "prod",
        factory = remember(effectiveOverride) {
            MainViewModel.provideFactory(context, effectiveOverride)
        }
    )

    // Re-verify live HWID & Force Update state on every ON_RESUME
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshAccessGate(silentIfUnlocked = false)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val gateState by viewModel.accessGateState.collectAsStateWithLifecycle()
    val isCheckingGate by viewModel.isCheckingGate.collectAsStateWithLifecycle()

    when (val currentGate = gateState) {
        is AccessGateState.ForceUpdate -> {
            ForceUpdateScreen(
                config = currentGate.config,
                isChecking = isCheckingGate,
                onCheckAgain = { viewModel.refreshAccessGate(silentIfUnlocked = false) }
            )
        }

        is AccessGateState.Checking,
        is AccessGateState.Locked,
        is AccessGateState.IntegrityBlocked -> {
            HwidLockScreen(
                gateState = currentGate,
                isChecking = isCheckingGate,
                onRetryVerify = { viewModel.refreshAccessGate(silentIfUnlocked = false) }
            )
        }

        is AccessGateState.Unlocked -> {
            AutoTaskShell(viewModel = viewModel)
        }
    }
}

@Composable
private fun AutoTaskShell(viewModel: MainViewModel) {
    val telegramConfig by viewModel.telegramConfig.collectAsStateWithLifecycle()
    val hasJoinedTelegram by viewModel.hasJoinedTelegramChannel.collectAsStateWithLifecycle()
    val activeTabIndex by viewModel.activeTabIndex.collectAsStateWithLifecycle()
    val tabStates by viewModel.tabStates.collectAsStateWithLifecycle()
    val tabWebViewEpochs by viewModel.tabWebViewEpochs.collectAsStateWithLifecycle()
    val savedPassword by viewModel.savedPassword.collectAsStateWithLifecycle()
    val selectedCountry by viewModel.selectedCountry.collectAsStateWithLifecycle()
    val savedAccounts by viewModel.savedAccounts.collectAsStateWithLifecycle()
    val extensions by viewModel.extensions.collectAsStateWithLifecycle()
    val extensionNotice by viewModel.extensionNotice.collectAsStateWithLifecycle()
    val isImportingExtension by viewModel.isImportingExtension.collectAsStateWithLifecycle()
    val mailProxyEnabled by viewModel.mailProxyEnabled.collectAsStateWithLifecycle()
    val activeProxyLabel by viewModel.activeProxyLabel.collectAsStateWithLifecycle()

    var selectedTab by remember { mutableStateOf(AppTab.RUNNER) }
    val runningTabCount = remember(tabStates) { tabStates.count { it.isRunning } }
    val activeExtensionCount = remember(extensions) { extensions.count { it.enabled } }
    val visibleTabs = remember { AppTab.entries }

    // Never auto-exit app on Back press when automation or secondary tabs are active
    BackHandler(enabled = selectedTab != AppTab.RUNNER || runningTabCount > 0) {
        if (selectedTab != AppTab.RUNNER) {
            selectedTab = AppTab.RUNNER
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 720.dp

        Scaffold(
            containerColor = SpacePureBlack,
            contentWindowInsets = if (useRail) {
                WindowInsets.systemBars.union(WindowInsets.displayCutout)
            } else {
                WindowInsets.statusBars.union(WindowInsets.displayCutout)
            },
            bottomBar = {
                if (!useRail) {
                    val dockItems = visibleTabs.map { tab ->
                        val label = stringResource(tab.labelRes)
                        val badgeText = when (tab) {
                            AppTab.RUNNER -> if (runningTabCount > 0) "$runningTabCount" else null
                            AppTab.EXTENSIONS -> if (activeExtensionCount > 0) "$activeExtensionCount" else null
                            AppTab.VAULT -> if (savedAccounts.isNotEmpty()) "${savedAccounts.size}" else null
                        }
                        val badgeColor = when (tab) {
                            AppTab.RUNNER -> EmeraldPrimary
                            AppTab.EXTENSIONS -> ElectricViolet
                            AppTab.VAULT -> SunsetOrange
                        }
                        DockNavItem(
                            id = tab.name,
                            label = label,
                            icon = tab.icon,
                            testTag = tab.testTag,
                            badgeText = badgeText,
                            badgeColor = badgeColor
                        )
                    }
                    FloatingDockNavigationBar(
                        items = dockItems,
                        selectedId = selectedTab.name,
                        onSelect = { selectedId ->
                            AppTab.entries.firstOrNull { it.name == selectedId }?.let {
                                selectedTab = it
                            }
                        }
                    )
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = SpaceDeepNavy
                    ) {
                        visibleTabs.forEach { tab ->
                            NavigationRailItem(
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = tab.icon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = SoftWhite,
                                    selectedTextColor = SoftWhite,
                                    indicatorColor = ElectricViolet.copy(alpha = 0.28f),
                                    unselectedIconColor = MutedNebula,
                                    unselectedTextColor = MutedNebula
                                ),
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }

                // Keep RunnerScreen permanently mounted so WebViews never get destroyed when inspecting Vault
                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    RunnerScreen(
                        tabStates = tabStates,
                        activeTabIndex = activeTabIndex,
                        tabWebViewEpochs = tabWebViewEpochs,
                        savedPassword = savedPassword,
                        selectedCountry = selectedCountry,
                        telegramConfig = telegramConfig,
                        hasJoinedTelegram = hasJoinedTelegram,
                        activeExtensionCount = activeExtensionCount,
                        isRunnerVisible = selectedTab == AppTab.RUNNER,
                        onOpenExtensions = { selectedTab = AppTab.EXTENSIONS },
                        onGridModeChanged = viewModel::setGridCompactMode,
                        onTelegramOpened = viewModel::markTelegramChannelJoined,
                        onSelectTab = viewModel::selectTab,
                        onAttachWebView = viewModel::attachWebView,
                        onDetachWebView = viewModel::detachWebView,
                        onPasswordChange = viewModel::updatePassword,
                        onCountryChange = viewModel::updateCountry,
                        onStartTab = viewModel::startTab,
                        onStopTab = viewModel::stopTab,
                        onStartAll = viewModel::startAllTabs,
                        onStopAll = viewModel::stopAllTabs,
                        onWipeTab = viewModel::wipeTabSession,
                        onClearTabLogs = viewModel::clearTabLogs,
                        mailProxyEnabled = mailProxyEnabled,
                        activeProxyLabel = activeProxyLabel,
                        onToggleMailProxy = viewModel::setMailProxyEnabled
                    )

                    if (selectedTab == AppTab.EXTENSIONS) {
                        Surface(
                            color = MaterialTheme.colorScheme.background,
                            modifier = Modifier
                                .fillMaxSize()
                                .zIndex(1f)
                        ) {
                            ExtensionsScreen(
                                extensions = extensions,
                                extensionManager = viewModel.extensionManager,
                                isImporting = isImportingExtension,
                                notice = extensionNotice,
                                onImportUri = viewModel::importExtension,
                                onInstallBundledHalper = viewModel::installBundledHalper,
                                onToggleExtension = viewModel::toggleExtension,
                                onRemoveExtension = viewModel::removeExtension,
                                onDismissNotice = viewModel::clearExtensionNotice
                            )
                        }
                    }

                    if (selectedTab == AppTab.VAULT) {
                        Surface(
                            color = MaterialTheme.colorScheme.background,
                            modifier = Modifier
                                .fillMaxSize()
                                .zIndex(1f)
                        ) {
                            VaultScreen(
                                accounts = savedAccounts,
                                onClearAll = viewModel::clearSavedAccounts
                            )
                        }
                    }
                }
            }
        }
    }
}
