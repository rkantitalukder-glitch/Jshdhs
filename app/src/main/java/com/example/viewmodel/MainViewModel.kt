package com.example.viewmodel

import android.content.Context
import android.net.Uri
import android.webkit.WebView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.automation.TabThreadPool
import com.example.automation.TempMailClient
import com.example.automation.WebViewAutomationEngine
import com.example.data.LocalAccountStore
import com.example.data.TelegramConfigRepository
import com.example.extensions.ExtensionManager
import com.example.extensions.InstalledExtension
import com.example.model.AutomationLogEntry
import com.example.model.AutomationStep
import com.example.model.Country2Fa
import com.example.model.RunnerTabUiState
import com.example.model.SavedAccountRecord
import com.example.model.TelegramChannelConfig
import com.example.security.AccessGateState
import com.example.security.ChannelTokenVault
import com.example.security.DeviceHwidProvider
import com.example.security.GitHubLicenseGateRepository
import com.example.security.IntegrityResult
import com.example.security.RuntimeIntegrityGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainViewModel(
    val deviceId: String,
    private val telegramConfigRepository: TelegramConfigRepository,
    private val localAccountStore: LocalAccountStore,
    val extensionManager: ExtensionManager,
    private val gateRepository: GitHubLicenseGateRepository,
    private val integrityGuard: RuntimeIntegrityGuard? = null
) : ViewModel() {

    private val _activeTabIndex = MutableStateFlow(0)
    val activeTabIndex: StateFlow<Int> = _activeTabIndex.asStateFlow()

    private val _tabStates = MutableStateFlow(
        List(TAB_COUNT) { idx -> RunnerTabUiState(tabIndex = idx, title = "Tab ${idx + 1}") }
    )
    val tabStates: StateFlow<List<RunnerTabUiState>> = _tabStates.asStateFlow()

    val anyTabRunning: StateFlow<Boolean> = _tabStates
        .map { tabs -> tabs.any { it.isRunning } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val totalCompletedCount: StateFlow<Int> = _tabStates
        .map { tabs -> tabs.sumOf { it.completedCount } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    private val _tabWebViewEpochs = MutableStateFlow(List(TAB_COUNT) { 0 })
    val tabWebViewEpochs: StateFlow<List<Int>> = _tabWebViewEpochs.asStateFlow()

    private val _accessGateState = MutableStateFlow<AccessGateState>(AccessGateState.Checking(deviceId))
    val accessGateState: StateFlow<AccessGateState> = _accessGateState.asStateFlow()

    private val _isCheckingGate = MutableStateFlow(true)
    val isCheckingGate: StateFlow<Boolean> = _isCheckingGate.asStateFlow()

    private val gateMutex = Mutex()
    private var logSequence = 0L
    private val tabJobs = arrayOfNulls<Job>(TAB_COUNT)
    private var batchStartJob: Job? = null

    private val sharedTempMailClient = TempMailClient()
    private val tabThreadPool = TabThreadPool(TAB_COUNT)

    private val engines: List<WebViewAutomationEngine> = List(TAB_COUNT) { idx ->
        WebViewAutomationEngine(
            tempMailClient = sharedTempMailClient,
            profileName = "autotask_tab_${idx + 1}",
            allowSharedCookieWipe = {
                _tabStates.value.withIndex().none { (otherIdx, st) ->
                    otherIdx != idx &&
                        st.isRunning &&
                        st.currentStep != AutomationStep.OPEN_META &&
                        st.currentStep != AutomationStep.STARTING &&
                        st.currentStep != AutomationStep.CLEAR_AND_NEXT
                }
            },
            onRequestWebViewRebuild = { requestWebViewRebuild(idx) },
            tabDispatcher = tabThreadPool.dispatcherForTab(idx)
        )
    }

    val savedPassword: StateFlow<String> = localAccountStore.accountPassword
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    val selectedCountry: StateFlow<Country2Fa> = localAccountStore.selectedCountry
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), Country2Fa.BD)

    val joinedTelegramUrl: StateFlow<String> = localAccountStore.joinedTelegramUrl
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    val telegramConfig: StateFlow<TelegramChannelConfig> =
        telegramConfigRepository.observeTelegramConfig("")
            .catch { emit(defaultTelegramConfig()) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), defaultTelegramConfig())

    val hasJoinedTelegramChannel: StateFlow<Boolean> = combine(
        telegramConfig,
        joinedTelegramUrl
    ) { config, joinedUrl ->
        val currentUrl = config.normalizedJoinUrl()
        currentUrl.isNotBlank() && joinedUrl.equals(currentUrl, ignoreCase = true)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val savedAccounts: StateFlow<List<SavedAccountRecord>> = localAccountStore.savedAccounts
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _mailProxyEnabled = MutableStateFlow(false)
    val mailProxyEnabled: StateFlow<Boolean> = _mailProxyEnabled.asStateFlow()

    val activeProxyLabel: StateFlow<String> = sharedTempMailClient.proxyPool.activeDeviceProxyLabelFlow

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var hasLocalProxyOverride = false

    val extensions: StateFlow<List<InstalledExtension>> = extensionManager.extensions

    private val _extensionNotice = MutableStateFlow<Pair<String, Boolean>?>(null)
    val extensionNotice: StateFlow<Pair<String, Boolean>?> = _extensionNotice.asStateFlow()

    private val _isImportingExtension = MutableStateFlow(false)
    val isImportingExtension: StateFlow<Boolean> = _isImportingExtension.asStateFlow()

    init {
        sharedTempMailClient.setProxyEnabled(false)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { localAccountStore.wipeLegacyLicenseData() }
            verifyAccessNow(silentIfUnlocked = false)
            while (isActive) {
                delay(LIVE_CHECK_INTERVAL_MS)
                verifyAccessNow(silentIfUnlocked = true)
            }
        }
        viewModelScope.launch {
            extensionManager.ensureDefaultExtensionsSeeded()
        }
        viewModelScope.launch {
            extensionManager.revision.drop(1).collect {
                engines.forEach { it.refreshExtensionScripts() }
            }
        }
        viewModelScope.launch {
            localAccountStore.mailProxyEnabled
                .catch { /* preserve default on read error */ }
                .collect { persistedEnabled ->
                    if (!hasLocalProxyOverride) {
                        _mailProxyEnabled.value = persistedEnabled
                        sharedTempMailClient.setProxyEnabled(persistedEnabled)
                        appContext?.let { ctx ->
                            sharedTempMailClient.proxyPool.applyWebViewProxyAsync(ctx, forceReapply = true)
                        }
                    }
                }
        }
    }

    fun refreshAccessGate(silentIfUnlocked: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            verifyAccessNow(silentIfUnlocked = silentIfUnlocked)
        }
    }

    suspend fun verifyAccessNow(silentIfUnlocked: Boolean = false): AccessGateState =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            gateMutex.withLock {
                val current = _accessGateState.value
                if (!silentIfUnlocked && current !is AccessGateState.Unlocked) {
                    _isCheckingGate.value = true
                }
                try {
                    val resolvedHwid = runCatching {
                        localAccountStore.getOrSaveDeviceHwid { deviceId }
                    }.getOrDefault(deviceId)

                    val evaluated = gateRepository.evaluateAccess(resolvedHwid)
                    _accessGateState.value = evaluated
                    if (evaluated !is AccessGateState.Unlocked) {
                        if (_tabStates.value.any { it.isRunning }) {
                            stopAllTabs()
                        }
                        val lockReason = when (evaluated) {
                            is AccessGateState.ForceUpdate -> "Update v${evaluated.config.version} required — automation locked."
                            is AccessGateState.IntegrityBlocked -> evaluated.reason
                            is AccessGateState.Locked -> evaluated.reason
                            is AccessGateState.Checking -> "Verifying device license..."
                            is AccessGateState.Unlocked -> ""
                        }
                        if (lockReason.isNotBlank()) {
                            appendTabLog(_activeTabIndex.value, lockReason, isError = true)
                        }
                    }
                    evaluated
                } finally {
                    _isCheckingGate.value = false
                }
            }
        }

    private fun isAccessUnlockedNow(tabIndex: Int = _activeTabIndex.value): Boolean {
        val guardResult = integrityGuard?.verify()
        if (guardResult is IntegrityResult.Tampered) {
            stopAllTabs()
            _accessGateState.value = AccessGateState.IntegrityBlocked(
                hwid = _accessGateState.value.hwid,
                reason = guardResult.reason
            )
            appendTabLog(tabIndex, guardResult.reason, isError = true)
            return false
        }
        if (_accessGateState.value !is AccessGateState.Unlocked) {
            appendTabLog(tabIndex, "Access locked until live HWID & update verification passes.", isError = true)
            return false
        }
        return true
    }

    fun importExtension(uri: Uri, displayName: String? = null) {
        if (!isAccessUnlockedNow()) return
        viewModelScope.launch {
            _isImportingExtension.value = true
            try {
                val res = extensionManager.installFromUri(uri, displayName)
                res.onSuccess { ext ->
                    _extensionNotice.value = "Installed \"${ext.name}\" v${ext.version} across all 4 tabs." to false
                    appendTabLog(_activeTabIndex.value, "Extension installed: ${ext.name} v${ext.version} (active on all 4 tabs).", isError = false)
                }.onFailure { err ->
                    _extensionNotice.value = (err.localizedMessage ?: "Failed to install extension archive.") to true
                }
            } finally {
                _isImportingExtension.value = false
            }
        }
    }

    fun installBundledHalper() {
        if (!isAccessUnlockedNow()) return
        viewModelScope.launch {
            _isImportingExtension.value = true
            try {
                val res = extensionManager.installBundledHalper()
                res.onSuccess { ext ->
                    _extensionNotice.value = "Installed \"${ext.name}\" v${ext.version} across all 4 tabs." to false
                    appendTabLog(_activeTabIndex.value, "Bundled extension installed: ${ext.name} v${ext.version}.", isError = false)
                }.onFailure { err ->
                    _extensionNotice.value = (err.localizedMessage ?: "Failed to install bundled extension.") to true
                }
            } finally {
                _isImportingExtension.value = false
            }
        }
    }

    fun toggleExtension(extId: String, enabled: Boolean) {
        if (!isAccessUnlockedNow()) return
        viewModelScope.launch {
            extensionManager.toggleExtension(extId, enabled)
            val extName = extensions.value.firstOrNull { it.id == extId }?.name ?: extId
            _extensionNotice.value = (if (enabled) "Enabled \"$extName\" on all 4 tabs." else "Paused \"$extName\".") to false
            appendTabLog(_activeTabIndex.value, if (enabled) "Extension enabled on all 4 tabs: $extName" else "Extension disabled: $extName", isError = false)
        }
    }

    fun removeExtension(extId: String) {
        if (!isAccessUnlockedNow()) return
        viewModelScope.launch {
            val extName = extensions.value.firstOrNull { it.id == extId }?.name ?: extId
            extensionManager.removeExtension(extId)
            _extensionNotice.value = "Removed \"$extName\"." to false
        }
    }

    fun clearExtensionNotice() {
        _extensionNotice.value = null
    }

    fun markTelegramChannelJoined(normalizedUrl: String) {
        if (normalizedUrl.isBlank()) return
        viewModelScope.launch {
            localAccountStore.markTelegramJoined(normalizedUrl)
            appendTabLog(_activeTabIndex.value, "Opened Telegram channel: $normalizedUrl", isError = false)
        }
    }

    fun selectTab(tabIndex: Int) {
        if (tabIndex in engines.indices) {
            _activeTabIndex.value = tabIndex
        }
    }

    fun setGridCompactMode(compact: Boolean) {
        engines.forEach { it.setGridCompactMode(compact) }
    }

    private fun requestWebViewRebuild(tabIndex: Int) {
        _tabWebViewEpochs.update { list ->
            list.mapIndexed { idx, epoch -> if (idx == tabIndex) epoch + 1 else epoch }
        }
    }

    fun attachWebView(tabIndex: Int, webView: WebView) {
        appContext = webView.context.applicationContext
        val engine = engines.getOrNull(tabIndex) ?: return
        engine.attachWebView(
            wv = webView,
            onUrlChanged = { url ->
                updateTab(tabIndex) { it.copy(currentWebUrl = url) }
            },
            onRendererGone = {
                appendTabLog(tabIndex, "WebView renderer restarted by OS; recovering cleanly...", isError = true)
                requestWebViewRebuild(tabIndex)
            }
        )
        updateTab(tabIndex) { it.copy(isIsolatedProfile = engine.isProfileIsolated()) }
    }

    fun detachWebView(tabIndex: Int, webView: WebView) {
        engines.getOrNull(tabIndex)?.detachWebView(webView)
    }

    fun updatePassword(password: String) {
        viewModelScope.launch {
            localAccountStore.savePassword(password)
        }
    }

    fun updateCountry(country: Country2Fa) {
        viewModelScope.launch {
            localAccountStore.saveCountry(country)
        }
    }

    fun setMailProxyEnabled(enabled: Boolean) {
        hasLocalProxyOverride = true
        _mailProxyEnabled.value = enabled
        sharedTempMailClient.setProxyEnabled(enabled)
        appContext?.let { ctx ->
            sharedTempMailClient.proxyPool.applyWebViewProxyAsync(ctx, forceReapply = true)
        }
        val activeProxy = sharedTempMailClient.proxyPool.currentTabProxyLabel(_activeTabIndex.value)
        appendTabLog(
            _activeTabIndex.value,
            if (enabled) {
                "Proxy ON (${sharedTempMailClient.proxyCount()} IPs • Tab ${_activeTabIndex.value + 1} $activeProxy + Priyo/Temp.tf)"
            } else {
                "Proxy OFF (Direct connection — WebView & Priyo/Temp.tf)"
            },
            isError = false
        )
        viewModelScope.launch {
            localAccountStore.saveMailProxyEnabled(enabled)
        }
    }

    fun startTab(tabIndex: Int, passwordInput: String, country: Country2Fa) {
        if (tabIndex !in engines.indices) return
        if (_tabStates.value[tabIndex].isRunning) return
        if (!isAccessUnlockedNow(tabIndex)) {
            refreshAccessGate()
            return
        }

        val cleanPwd = passwordInput.trim()
        if (cleanPwd.length < 6) {
            appendTabLog(tabIndex, "Password must be at least 6 characters before starting.", isError = true)
            return
        }

        val engine = engines[tabIndex]
        updateTab(tabIndex) {
            it.copy(
                isRunning = true,
                currentStep = AutomationStep.STARTING,
                lastError = null
            )
        }
        val isolationLabel = if (engine.isProfileIsolated()) "isolated profile" else "shared session"
        appendTabLog(
            tabIndex,
            "Tab ${tabIndex + 1} started [${engine.currentDeviceLabel()}] (${country.displayName} ${country.dialCode}, $isolationLabel).",
            isError = false
        )

        synchronized(tabJobs) {
            tabJobs[tabIndex]?.cancel()
            val launchedJob = viewModelScope.launch(tabThreadPool.dispatcherForTab(tabIndex)) {
                val currentJob = coroutineContext[Job]
                val verified = verifyAccessNow(silentIfUnlocked = true)
                if (verified !is AccessGateState.Unlocked) {
                    updateTab(tabIndex) { it.copy(isRunning = false, currentStep = AutomationStep.IDLE) }
                    return@launch
                }
                localAccountStore.savePassword(cleanPwd)
                localAccountStore.saveCountry(country)
                try {
                    engine.runAutomationLoop(
                        password = cleanPwd,
                        country = country,
                        onStepChanged = { step ->
                            updateTab(tabIndex) { it.copy(currentStep = step) }
                        },
                        onLog = { msg, err ->
                            appendTabLog(tabIndex, msg, err)
                        },
                        onAccountCompleted = { record ->
                            localAccountStore.upsertSavedAccount(record)
                            updateTab(tabIndex) { it.copy(completedCount = it.completedCount + 1) }
                        }
                    )
                } finally {
                    synchronized(tabJobs) {
                        if (tabJobs[tabIndex] === currentJob) {
                            tabJobs[tabIndex] = null
                            updateTab(tabIndex) { it.copy(isRunning = false, currentStep = AutomationStep.IDLE) }
                        }
                    }
                }
            }
            tabJobs[tabIndex] = launchedJob
        }
    }

    fun stopTab(tabIndex: Int) {
        if (tabIndex !in engines.indices) return
        engines[tabIndex].requestStop()
        synchronized(tabJobs) {
            tabJobs[tabIndex]?.cancel()
            tabJobs[tabIndex] = null
        }
        updateTab(tabIndex) { it.copy(isRunning = false, currentStep = AutomationStep.IDLE) }
        appendTabLog(tabIndex, "Tab ${tabIndex + 1} stopped.", isError = false)
    }

    fun startAllTabs(passwordInput: String, country: Country2Fa) {
        if (!isAccessUnlockedNow()) {
            refreshAccessGate()
            return
        }
        val cleanPwd = passwordInput.trim()
        if (cleanPwd.length < 6) {
            appendTabLog(_activeTabIndex.value, "Password must be at least 6 characters before starting.", isError = true)
            return
        }
        batchStartJob?.cancel()
        val ramStaggerMs = appContext?.let {
            TabThreadPool.readDeviceRamProfile(it).staggerLaunchMs
        } ?: TabThreadPool.STAGGERED_TAB_LAUNCH_DELAY_MS
        batchStartJob = viewModelScope.launch(Dispatchers.Default) {
            val verified = verifyAccessNow(silentIfUnlocked = true)
            if (verified !is AccessGateState.Unlocked) return@launch
            for (idx in engines.indices) {
                if (!_tabStates.value[idx].isRunning) {
                    TabThreadPool.runOnUiThread {
                        startTab(idx, cleanPwd, country)
                    }
                    if (idx < engines.lastIndex) {
                        delay(ramStaggerMs)
                    }
                }
            }
        }
    }

    fun stopAllTabs() {
        batchStartJob?.cancel()
        batchStartJob = null
        for (i in engines.indices) {
            val hasJob = synchronized(tabJobs) { tabJobs[i] != null }
            if (_tabStates.value[i].isRunning || hasJob) {
                stopTab(i)
            }
        }
    }

    fun wipeTabSession(tabIndex: Int) {
        if (tabIndex !in engines.indices) return
        if (_tabStates.value[tabIndex].isRunning) return
        if (!isAccessUnlockedNow(tabIndex)) {
            refreshAccessGate()
            return
        }
        viewModelScope.launch(tabThreadPool.dispatcherForTab(tabIndex)) {
            engines[tabIndex].wipeSessionAndCookies { msg ->
                appendTabLog(tabIndex, msg, isError = false)
            }
            updateTab(tabIndex) { it.copy(lastError = null) }
        }
    }

    fun clearTabLogs(tabIndex: Int) {
        if (tabIndex !in engines.indices) return
        updateTab(tabIndex) { it.copy(logs = emptyList()) }
    }

    fun clearSavedAccounts() {
        viewModelScope.launch {
            localAccountStore.clearSavedAccounts()
            appendTabLog(_activeTabIndex.value, "Cleared saved accounts from vault.", isError = false)
        }
    }

    private val logTimeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private inline fun updateTab(tabIndex: Int, crossinline transform: (RunnerTabUiState) -> RunnerTabUiState) {
        _tabStates.update { current ->
            current.mapIndexed { idx, item ->
                if (idx == tabIndex) transform(item) else item
            }
        }
    }

    @Synchronized
    private fun appendTabLog(tabIndex: Int, message: String, isError: Boolean) {
        if (tabIndex !in engines.indices) return
        val ts = logTimeFormat.format(Date())
        val entry = AutomationLogEntry(
            id = ++logSequence,
            timestamp = ts,
            message = message,
            isError = isError
        )
        _tabStates.update { current ->
            current.mapIndexed { idx, tab ->
                if (idx != tabIndex) {
                    tab
                } else {
                    val updatedLogs = if (tab.logs.size >= 60) {
                        tab.logs.drop(tab.logs.size - 59) + entry
                    } else {
                        tab.logs + entry
                    }
                    tab.copy(
                        logs = updatedLogs,
                        lastError = if (isError) message else tab.lastError
                    )
                }
            }
        }
    }

    override fun onCleared() {
        batchStartJob?.cancel()
        synchronized(tabJobs) {
            for (i in tabJobs.indices) {
                tabJobs[i]?.cancel()
                tabJobs[i] = null
            }
        }
        engines.forEach { runCatching { it.dispose() } }
        tabThreadPool.shutdown()
        super.onCleared()
    }

    companion object {
        const val TAB_COUNT = 4
        private const val LIVE_CHECK_INTERVAL_MS = 15_000L

        private fun defaultTelegramConfig(): TelegramChannelConfig =
            TelegramConfigRepository.DEFAULT_TELEGRAM_CONFIG.copy(
                channelUrl = ChannelTokenVault.telegramUrl()
            )

        fun resolveDeviceId(context: Context): String =
            DeviceHwidProvider.computeFromSystem(context.applicationContext)

        fun provideFactory(
            context: Context,
            gateRepositoryOverride: GitHubLicenseGateRepository? = null
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val appContext = context.applicationContext
                val guard = RuntimeIntegrityGuard(appContext)
                val repo = gateRepositoryOverride ?: GitHubLicenseGateRepository(integrityGuard = guard)
                MainViewModel(
                    deviceId = resolveDeviceId(appContext),
                    telegramConfigRepository = TelegramConfigRepository(appContext),
                    localAccountStore = LocalAccountStore(appContext),
                    extensionManager = ExtensionManager.getInstance(appContext),
                    gateRepository = repo,
                    integrityGuard = if (gateRepositoryOverride != null) null else guard
                )
            }
        }
    }
}
