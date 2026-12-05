package com.example.automation

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.CookieManager
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebViewDatabase
import androidx.core.content.FileProvider
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.extensions.ExtensionJsBridge
import com.example.extensions.ExtensionManager
import com.example.model.AutomationStep
import com.example.model.Country2Fa
import com.example.model.SavedAccountRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.resume
import kotlin.random.Random

enum class SignupCredentialMode {
    HOTMAIL,
    CANADA_PHONE,
    GMAIL
}

class WebViewAutomationEngine(
    private val tempMailClient: TempMailClient,
    private val profileName: String? = null,
    private val allowSharedCookieWipe: () -> Boolean = { true },
    private val onRequestWebViewRebuild: (() -> Unit)? = null,
    private val tabDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    @Volatile
    private var webView: WebView? = null

    @Volatile
    private var tabProfile: Profile? = null

    @Volatile
    private var multiProfileActive = false

    @Volatile
    private var isPageLoading = false

    @Volatile
    private var currentLoadedUrl = ""

    @Volatile
    private var isStopped = true

    @Volatile
    private var rendererGone = false

    @Volatile
    private var lastTargetUrl = ""

    @Volatile
    private var isGridCompact = true

    @Volatile
    private var lastLoadProgress = 0

    @Volatile
    private var lastMainFrameError: String? = null

    @Volatile
    private var lastMainFrameHttpStatus: Int = 0

    @Volatile
    private var documentStartStealthActive: Boolean = false

    @Volatile
    private var stealthRegisteredWebView: WebView? = null

    @Volatile
    private var stealthScriptHandler: ScriptHandler? = null

    @Volatile
    private var extensionRegisteredWebView: WebView? = null

    @Volatile
    private var extensionScriptHandler: ScriptHandler? = null

    @Volatile
    private var extensionRecaptchaScriptHandler: ScriptHandler? = null

    @Volatile
    private var extensionManager: ExtensionManager? = null

    @Volatile
    private var consecutiveAccessDenied = 0

    @Volatile
    private var consecutiveOopsErrors = 0

    @Volatile
    private var emailDomainRotationStep = 0

    @Volatile
    private var cycleAlreadyWiped = false

    private val tabNumber: Int = profileName?.lastOrNull()?.digitToIntOrNull()?.coerceIn(1, 4) ?: 1

    @Volatile
    private var deviceRotationCount = 0

    @Volatile
    private var browserRotationCount = 0

    @Volatile
    private var activeFingerprint: DeviceProfileCatalog.FreshFingerprintBundle =
        DeviceProfileCatalog.allocateFreshFingerprint(tabNumber - 1, 0)

    @Volatile
    private var activeDeviceProfile: SimulatedDeviceProfile = activeFingerprint.deviceProfile

    @Volatile
    private var activeBrowserProfile: SimulatedBrowserProfile = activeFingerprint.browserProfile

    @Volatile
    private var sessionSeed: Int = activeFingerprint.sessionSeed

    @Volatile
    private var activeMacAddress: String = activeFingerprint.macAddress

    @Volatile
    private var activeDeviceId: String = activeFingerprint.deviceId

    @Volatile
    private var activeTimezoneId: String = activeFingerprint.timezoneId

    @Volatile
    private var activeUtcOffsetMinutes: Int = activeFingerprint.utcOffsetMinutes

    @Volatile
    private var activeCanvasNoiseSeed: Int = activeFingerprint.canvasNoiseSeed

    @Volatile
    private var fingerprintConsumedInAttempt: Boolean = false

    @Volatile
    private var currentAutomationStep: AutomationStep = AutomationStep.IDLE

    private fun applyFingerprintBundle(bundle: DeviceProfileCatalog.FreshFingerprintBundle) {
        activeFingerprint = bundle
        activeDeviceProfile = bundle.deviceProfile
        activeBrowserProfile = bundle.browserProfile
        sessionSeed = bundle.sessionSeed
        activeMacAddress = bundle.macAddress
        activeDeviceId = bundle.deviceId
        activeTimezoneId = bundle.timezoneId
        activeUtcOffsetMinutes = bundle.utcOffsetMinutes
        activeCanvasNoiseSeed = bundle.canvasNoiseSeed
    }

    @Volatile
    private var activeProfileName: String? = null

    @Volatile
    private var intentionalRebuildInProgress = false

    @Volatile
    private var cachedChromeVersions: Pair<String, String>? = null

    private var onRendererGoneCallback: (() -> Unit)? = null
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile
    private var pendingRecoveryRunnable: Runnable? = null
    private val stateDetector = WebViewStateDetector(
        pollIntervalMs = 850L,
        watchdogTimeoutMs = 45_000L,
        maxAutoRetries = 3
    )
    private var completedCyclesSinceRebuild = 0

    @Volatile
    private var watchdogForceResetReason: String? = null

    @Volatile
    private var useSoftwareLayerFallback: Boolean = false

    @Volatile
    private var consecutiveRendererCrashes: Int = 0

    @Volatile
    private var lastRendererRecoveryAtMs: Long = 0L

    @Volatile
    private var autoUploadSelfieArmed: Boolean = false

    @Volatile
    private var selfieFileChosenCount: Int = 0

    @Volatile
    private var proxyAuthAttemptHost: String = ""

    @Volatile
    private var proxyAuthAttemptCount: Int = 0

    @Volatile
    private var proxyAuthWindowStartMs: Long = 0L

    @Volatile
    private var lastNavDurationMs: Long = 0L

    @Volatile
    private var isLowRamDevice: Boolean = false

    @Volatile
    private var deviceRamProfile: DeviceRamProfile = TabThreadPool.classifyRamProfile(0L)

    @Volatile
    private var hasCompletedMuseOtpInCycle: Boolean = false

    @Volatile
    private var currentCycleWaitlistHandled: Boolean = false

    @Volatile
    private var currentCycleInMuseOrLater: Boolean = false

    @Volatile
    private var postMuseWaterfallBlockCount: Int = 0

    @Volatile
    private var postWaitlistWaterfallBlockCount: Int = 0

    @Volatile
    private var allowAccountsCenterOAuthUntilMs: Long = 0L

    @Volatile
    private var lastCaptchaCheckboxClickUrl: String = ""

    @Volatile
    private var lastCaptchaCheckboxClickAtMs: Long = 0L

    @Volatile
    private var lastCaptchaChallengeSeenUrl: String = ""

    @Volatile
    private var captchaNavigationLockActive: Boolean = false

    @Volatile
    private var captchaConfirmButtonSubmitted: Boolean = false

    @Volatile
    private var captchaLockedUrl: String = ""

    private fun setCaptchaNavigationLock(active: Boolean, url: String = "") {
        captchaNavigationLockActive = active
        captchaConfirmButtonSubmitted = false
        captchaLockedUrl = if (active) {
            url.ifBlank { currentLoadedUrl.ifBlank { lastTargetUrl } }
        } else {
            ""
        }
    }

    private fun normalizeCaptchaPageKey(url: String): String {
        val raw = url.trim().lowercase()
        if (raw.isBlank()) return ""
        return runCatching {
            val u = Uri.parse(raw)
            val host = u.host.orEmpty()
            val path = u.path.orEmpty().trimEnd('/')
            if (host.isNotBlank()) "$host$path" else raw.substringBefore('?').substringBefore('#').trimEnd('/')
        }.getOrElse { raw.substringBefore('?').substringBefore('#').trimEnd('/') }
    }

    private fun isSameCaptchaPage(urlA: String, urlB: String): Boolean {
        if (urlA.isBlank() || urlB.isBlank()) return false
        if (urlA.equals(urlB, ignoreCase = true)) return true
        val keyA = normalizeCaptchaPageKey(urlA)
        val keyB = normalizeCaptchaPageKey(urlB)
        return keyA.isNotBlank() && keyA == keyB
    }

    private fun isExtensionRecaptchaSolved(): Boolean =
        extensionManager?.isTabRecaptchaSolved(tabNumber - 1) == true

    private fun isExtensionRecaptchaChallengeVisible(): Boolean =
        extensionManager?.isTabRecaptchaChallengeVisible(tabNumber - 1) == true

    private fun shouldBlockWebViewNav(url: String): Boolean {
        val lower = url.trim().lowercase()
        if (lower.isBlank()) return false
        if (shouldBlockReturnToMetaAi(hasCompletedMuseOtpInCycle || currentCycleWaitlistHandled) &&
            isMetaAiDestinationUrl(lower)
        ) {
            return true
        }
        val targetsMuseOrMetaAi = lower.contains("muse.ai") ||
            lower.contains("muse%2eai") ||
            lower.contains("meta.ai") ||
            lower.contains("meta%2eai")
        if ((currentCycleWaitlistHandled || currentAutomationStep in POST_WAITLIST_ACCOUNTS_CENTER_STEPS) &&
            (lower.contains("://auth.meta.com") || lower.contains("auth.meta.com"))
        ) {
            if (targetsMuseOrMetaAi) return true
            if (lower.contains("accountscenter.meta.com") || lower.contains("accountscenter%2emeta%2ecom")) {
                return false
            }
            if (System.currentTimeMillis() < allowAccountsCenterOAuthUntilMs) {
                return false
            }
        }
        return shouldBlockAuthWaterfallNavigation(
            lower,
            currentAutomationStep,
            hasCompletedMuseOtpInCycle,
            currentCycleWaitlistHandled,
            currentCycleInMuseOrLater
        ) || shouldBlockPostWaitlistAuthNavigation(
            lower,
            currentAutomationStep,
            currentCycleWaitlistHandled
        )
    }

    private fun resolveBlockedWaterfallRedirectUrl(countBounce: Boolean = true): String? {
        val waitlistStep = currentCycleWaitlistHandled ||
            (currentAutomationStep in POST_WAITLIST_ACCOUNTS_CENTER_STEPS && !hasCompletedMuseOtpInCycle)
        val hits = when {
            waitlistStep -> if (countBounce) ++postWaitlistWaterfallBlockCount else postWaitlistWaterfallBlockCount
            hasCompletedMuseOtpInCycle -> if (countBounce) ++postMuseWaterfallBlockCount else postMuseWaterfallBlockCount
            else -> 0
        }
        return resolveBlockedWaterfallRedirectTarget(
            currentCycleWaitlistHandled = currentCycleWaitlistHandled,
            step = currentAutomationStep,
            hasCompletedMuseOtpInCycle = hasCompletedMuseOtpInCycle,
            currentCycleInMuseOrLater = currentCycleInMuseOrLater,
            bounceHits = hits
        )
    }

    private val proxyAuthLock = Any()

    private fun isUsableWebView(wv: WebView?): Boolean =
        wv != null && webView === wv && !rendererGone && !WebViewLifecycleManager.isDestroyed(wv)

    fun currentDeviceLabel(): String {
        val base = activeFingerprint.shortSummary()
        val proxy = tempMailClient.proxyPool.currentTabProxy(tabNumber - 1)
        return if (proxy != null) "$base • Proxy ${proxy.label}" else "$base • Direct"
    }

    private fun handleProxyHttpAuthRequest(
        view: WebView?,
        handler: android.webkit.HttpAuthHandler?,
        host: String?
    ): Boolean {
        if (handler == null) return false
        val pool = tempMailClient.proxyPool
        val tabIdx = tabNumber - 1
        val entry = pool.findProxyForAuthHost(host, tabIndex = tabIdx) ?: return false
        val now = System.currentTimeMillis()
        val shouldCancelAndRotate = synchronized(proxyAuthLock) {
            val hostKey = "${entry.host}:${entry.port}"
            if (hostKey != proxyAuthAttemptHost || now - proxyAuthWindowStartMs > 4_000L) {
                proxyAuthAttemptHost = hostKey
                proxyAuthAttemptCount = 0
                proxyAuthWindowStartMs = now
            }
            proxyAuthAttemptCount++
            proxyAuthAttemptCount > 3
        }
        if (shouldCancelAndRotate) {
            pool.rotateTabProxy(tabIdx, cooldownMs = 120_000L)
            view?.context?.let { ctx -> pool.applyWebViewProxyAsync(ctx, forceReapply = true) }
            lastMainFrameError = "ERR_PROXY_AUTH_FAILED"
            handler.cancel()
            return true
        }
        handler.proceed(entry.username, entry.password)
        return true
    }

    private fun getChromeVersions(context: Context): Pair<String, String> {
        cachedChromeVersions?.let { return it }
        return DeviceProfileCatalog.extractChromeVersion(context).also {
            cachedChromeVersions = it
        }
    }

    internal fun materializeVerificationSelfieFile(context: Context): File {
        val assetBytes = context.assets.open(SELFIE_ASSET_NAME).use { it.readBytes() }
        val outFile = File(context.cacheDir, "verification_selfie_tab_$tabNumber.jpg")
        if (!outFile.exists() || outFile.length() != assetBytes.size.toLong()) {
            outFile.outputStream().use { it.write(assetBytes) }
        }
        return outFile
    }

    internal fun getVerificationSelfieUri(context: Context): Uri {
        val file = materializeVerificationSelfieFile(context)
        return runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrElse { Uri.fromFile(file) }
    }

    private fun getVerificationSelfieBase64(context: Context): String {
        cachedSelfieBase64?.let { return it }
        val bytes = context.assets.open(SELFIE_ASSET_NAME).use { it.readBytes() }
        return Base64.encodeToString(bytes, Base64.NO_WRAP).also { cachedSelfieBase64 = it }
    }

    @Volatile
    private var suppressAutoRecoveryForCheckpoint: Boolean = false

    @Volatile
    private var forceMetaAiHomeOnNextOpen: Boolean = false

    private data class CycleContext(
        var email: String = "",
        var initialHotmail: String = "",
        var savedSignupEmail: String = "",
        var swappedToTempMail: Boolean = false,
        var tempMailSwapEmail: String = "",
        var credentialMode: SignupCredentialMode = SignupCredentialMode.CANADA_PHONE,
        var signupCanadaPhone: String = "",
        var triedInitialHotmailConfirm: Boolean = false,
        var token: String = "",
        var emailGeneratedInCycle: Boolean = false,
        var emailDeleted: Boolean = false,
        var password: String = "",
        var country: Country2Fa = Country2Fa.BD,
        var dobYear: Int = 1999,
        var dobMonth: Int = 6,
        var dobDay: Int = 15,
        var username: String = "",
        var displayName: String = "",
        var metaOtpRequested: Boolean = false,
        var metaOtpCode: String = "",
        var museEmail: String = "",
        var museToken: String = "",
        var museOtpCompleted: Boolean = false,
        var postMuseAuthLoginCompleted: Boolean = false,
        var waitlistHandled: Boolean = false,
        var preOtpMailIds: Set<String> = emptySet(),
        var preOtpSnapshotTaken: Boolean = false,
        var phone2fa: String = "",
        var phone2faNational: String = "",
        var phoneAddedConfirmed: Boolean = false,
        var twoFactorKey: String = "",
        var twoFactorEnabled: Boolean = false,
        var twoFactorConfirmed: Boolean = false,
        var capturedCookiesSnapshot: String = "",
        var isStandaloneDobPage: Boolean = false,
        var passwordHideResets: Int = 0,
        var savedToVault: Boolean = false
    )

    private class AccessDeniedResetException(reason: String) : RuntimeException("ACCESS_DENIED_RESET:$reason")
    private class ExistingAccountRestartResetException(reason: String) : RuntimeException("EXISTING_ACCOUNT_RESET:$reason")
    private class MuseOtpRetryResetException(reason: String) : RuntimeException("MUSE_OTP_RETRY_RESET:$reason")
    private class OopsErrorResetException(reason: String) : RuntimeException("OOPS_ERROR_RESET:$reason")
    private class PasswordHideResetException(num: Int) : RuntimeException("PASSWORD_HIDE_RESET:$num")
    private class RendererRecoveredException(reason: String) : RuntimeException("RENDERER_RECOVERED:$reason")
    private class WatchdogTimeoutResetException(reason: String) : RuntimeException("WATCHDOG_RESET:$reason")

    companion object {
        private val sharedCookieWipeMutex = Mutex()
        private val metaEntryMutex = Mutex()
        private val activeRunningTabsCount = java.util.concurrent.atomic.AtomicInteger(0)
        private const val SELFIE_ASSET_NAME = "verification_selfie.jpg"
        @Volatile
        private var cachedSelfieBase64: String? = null
        @Volatile
        private var lastMetaEntryAtMs = 0L
        @Volatile
        private var lastGlobalAccessDeniedAtMs = 0L
        private const val MAX_STEP_RETRIES = 6
        private const val MAX_PASSWORD_HIDE_RESETS = 3
        private const val POLL_ELEMENT_MS = 30_000L
        private const val LONG_POLL_MS = 36_000L
        private const val MAIL_POLL_MS = 40_000L
        private const val CODE_TIMEOUT_MS = 120_000L
        private const val PASSWORD_HIDE_WAIT_MS = 3600L

        private const val DARK_CANVAS_COLOR = 0xFF070D1A.toInt()

        internal const val META_CHOOSER_AUTH_REDIRECT_URL =
            "https://auth.meta.com/?waterfall_id=ab44b0da-91b7-4a80-9428-fe5f9dcd04db&redirect_uri=https://auth.meta.com/oidc/?app_id=1522763855472543&redirect_uri=https%3A%2F%2Fauth.meta.ai%2Fecto&response_type=code&scope=openid%2Blinking&state=eyJjc3JmX3Rva2VuIjoieUtybGk4RTZqejk1bW43RzY1ZkljWGZzcDNqRHZuM203V0JSeGpzVEJ6VSIsInJlZGlyZWN0X3RvIjoiaHR0cHM6Ly93d3cubWV0YS5haS9vaWRjL2NhbGxiYWNrP2VudHJ5cG9pbnQ9bG9naW5fbG9nZ2VkX291dF9sYW5kaW5nX2hlYWRlciZ3YXRlcmZhbGxfaWQ9YWI0NGIwZGEtOTFiNy00YTgwLTk0MjgtZmU1ZjlkY2QwNGRiJnN0YXJ0ZWRfYXQ9MTc5NjM0Mjc5MjMyMiIsInN0YXJ0ZWRfYXQiOjE3OTYzNDI3OTIzMjIsIndhdGVyZmFsbF9pZCI6ImFiNDRiMGRhLTkxYjctNGE4MC05NDI4LWZlNWY5ZGNkMDRkYiIsImVudHJ5cG9pbnQiOiJsb2dpbl9sb2dnZWRfb3V0X2xhbmRpbmdfaGVhZGVyIn0%3D&waterfall_id=ab44b0da-91b7-4a80-9428-fe5f9dcd04db&code_challenge=bW0QgFuZqL297GnLU5aq6IHz6yn9Pu6DgyhyDakZBsg&code_challenge_method=S256&source_app_id=1522763855472543&force_reauth=0&rcs=ATqqlZ7bVoljzDTzxqYj9fS1xIBb63rV_14Q1YTJSlDAzLZoCLL-IxiY_14FRCmaoQdSPKTpJPgP97z-4Ub4zurLs4KQ8GL3aYd_a9xAZy5Ztk5mibA14s2ViLzC8Tp7m5l5SvJVOLZmupMq2kydW8g-F0bROD1R596Lz7A4kpelAIQ0TJ_-SgBy0VEn5E7TppzBLL4tUVMs6w0PhH4diYJfOTtqZ9x3Y01-SI26Nf90n-QqUiF1q8FjRZPpRfiFC66odOYjFuxKyNg-qFmoeQlapKRmog"

        internal fun isUsePasswordSwitchText(
            lowerBody: String,
            visibleButtonTexts: List<String> = emptyList()
        ): Boolean {
            val norm = lowerBody.lowercase().replace('\u2018', '\'').replace('\u2019', '\'').replace(Regex("\\s+"), " ").trim()
            val normBtns = visibleButtonTexts.map {
                it.lowercase().replace('\u2018', '\'').replace('\u2019', '\'').replace(Regex("\\s+"), " ").trim()
            }
            val phrases = listOf(
                "enter password instead",
                "use password instead",
                "log in with password",
                "sign in with password",
                "log in using password",
                "use your password",
                "enter your password instead"
            )
            if (phrases.any { norm.contains(it) }) return true
            return normBtns.any { t ->
                t == "use password" ||
                    t == "enter password" ||
                    t == "password" ||
                    phrases.any { t.contains(it) }
            }
        }

        internal fun isPostOtpMetaAiHomeSnapshot(
            url: String,
            lowerBody: String,
            hasVisiblePasswordOrOtpInput: Boolean,
            hasVisibleComposer: Boolean,
            hasVisibleLoginButton: Boolean,
            hasSelfieText: Boolean = false
        ): Boolean {
            val u = url.lowercase()
            if (!u.contains("meta.ai") || u.contains("auth.meta.com") || u.contains("checkpoint")) {
                return false
            }
            if (hasVisiblePasswordOrOtpInput || hasVisibleLoginButton || hasSelfieText) {
                return false
            }
            val norm = lowerBody.replace('\u2018', '\'').replace('\u2019', '\'').replace(Regex("\\s+"), " ")
            val hardBlockers = listOf(
                "confirm your account", "enter your code", "enter confirmation code",
                "enter the confirmation code", "enter the 6-digit code", "enter 6-digit code",
                "check your email", "we sent a code", "log in or create an account",
                "use mobile number or email", "log in with your meta account",
                "choose an account", "edit mobile number", "confirm that you're human",
                "confirm you're human", "upload verification selfie", "upload a selfie",
                "take a selfie", "upload your selfie"
            )
            if (hardBlockers.any { norm.contains(it) }) return false

            val hasPostOtpPrompt = norm.contains("where should we start") ||
                norm.contains("what should we start") ||
                norm.contains("what can i do for you") ||
                norm.contains("where do we start") ||
                norm.contains("what do we start") ||
                norm.contains("what can we start") ||
                norm.contains("what would you like to start")
            val hasChipRow = (norm.contains("create images") &&
                (norm.contains("learn and grow") || norm.contains("analyze this"))) ||
                (norm.contains("discover") && (norm.contains("ask anything") || norm.contains("take action")))
            val hasChatText = norm.contains("ask meta ai") ||
                norm.contains("message meta ai") ||
                norm.contains("ask anything") ||
                norm.contains("take action")
            return hasPostOtpPrompt || hasChipRow || (hasVisibleComposer && (hasChatText || norm.contains("new chat") || norm.contains("discover"))) || hasVisibleComposer
        }

        internal fun isCheckpointExcludedFromRateLimit(url: String, lowerBody: String, hasVerificationInputs: Boolean): Boolean {
            val u = url.lowercase()
            val isMetaDomain = u.contains("auth.meta.com") || u.contains("meta.com") || u.contains("meta.ai")
            if (!isMetaDomain) return false
            return u.contains("checkpoint") ||
                lowerBody.contains("confirm that you") ||
                lowerBody.contains("confirm you") ||
                lowerBody.contains("human") ||
                lowerBody.contains("upload verification selfie") ||
                lowerBody.contains("upload a selfie") ||
                lowerBody.contains("upload image") ||
                lowerBody.contains("take a selfie") ||
                lowerBody.contains("log in with your meta account") ||
                (lowerBody.contains("meta quest") && lowerBody.contains("log out")) ||
                hasVerificationInputs
        }

        internal fun isMetaQuestLoggedInText(url: String, lowerBody: String, hasBlockingInputs: Boolean): Boolean {
            val u = url.lowercase()
            val isMetaDomain = u.contains("meta.com") || u.contains("meta.ai") || u.contains("facebook.com")
            if (!isMetaDomain || hasBlockingInputs) return false
            val norm = lowerBody.replace('\u2018', '\'').replace('\u2019', '\'')
            val blockers = listOf(
                "confirm that you", "confirm you", "upload verification selfie",
                "upload a selfie", "upload image", "take a selfie",
                "enter your password", "enter your code", "enter confirmation code",
                "log in or create an account", "use mobile number or email",
                "log in with your meta account", "choose an account"
            )
            if (blockers.any { norm.contains(it) }) return false
            val hasQuestHeader = norm.contains("meta quest") && norm.contains("log out")
            val hasQuestLanguage = norm.contains("log out") && norm.contains("language")
            return hasQuestHeader || hasQuestLanguage
        }

        internal enum class ThreatKind {
            NONE,
            ACCESS_DENIED,
            RATE_LIMITED,
            ACCOUNT_LOCKED_OR_DISABLED,
            BROKEN_PAGE
        }

        internal data class ThreatAssessment(
            val kind: ThreatKind,
            val reason: String
        )

        internal fun analyzeThreatSnapshot(
            url: String,
            lowerBody: String,
            httpStatus: Int,
            hasVerificationInputs: Boolean
        ): ThreatAssessment {
            if (httpStatus == 403) {
                return ThreatAssessment(ThreatKind.ACCESS_DENIED, "HTTP 403 Access Denied")
            }
            if (httpStatus == 429) {
                return ThreatAssessment(ThreatKind.RATE_LIMITED, "http 429")
            }
            val u = url.lowercase()
            val norm = lowerBody.replace('\u2018', '\'').replace('\u2019', '\'').replace(Regex("\\s+"), " ").trim()

            val hardAccessDenied = listOf(
                "you are not allowed to access this page at this time",
                "not allowed to access this page",
                "you don't have permission to access",
                "you do not have permission to access",
                "vous n'êtes pas autorisé à accéder",
                "não tem permissão para acessar",
                "no tienes permiso para acceder"
            )
            for (phrase in hardAccessDenied) {
                if (norm.contains(phrase)) {
                    return ThreatAssessment(ThreatKind.ACCESS_DENIED, phrase)
                }
            }
            val shortBodyDenied = listOf(
                "access denied",
                "error 403",
                "403 forbidden",
                "request blocked",
                "edgesuite"
            )
            if (norm.length < 1800 || norm.contains("reference #")) {
                for (phrase in shortBodyDenied) {
                    if (norm.contains(phrase)) {
                        return ThreatAssessment(ThreatKind.ACCESS_DENIED, phrase)
                    }
                }
            }

            val lockedOrDisabled = listOf(
                "your account has been disabled",
                "we suspended your account",
                "your account has been suspended",
                "account has been locked",
                "temporarily locked"
            )
            for (phrase in lockedOrDisabled) {
                if (norm.contains(phrase)) {
                    return ThreatAssessment(ThreatKind.ACCOUNT_LOCKED_OR_DISABLED, phrase)
                }
            }

            val rateLimits = listOf(
                "too many requests",
                "you're temporarily blocked",
                "temporarily blocked",
                "temporarily restricted",
                "rate limit",
                "http 429",
                "action blocked",
                "try again later",
                "try again in a few minutes",
                "wait a few minutes",
                "you've tried too many times",
                "too many attempts",
                "limit reached",
                "suspicious activity",
                "unusual activity"
            )
            for (phrase in rateLimits) {
                if (norm.contains(phrase)) {
                    return ThreatAssessment(ThreatKind.RATE_LIMITED, phrase)
                }
            }

            if (norm.length < 320 && !hasVerificationInputs) {
                val brokenPhrases = listOf(
                    "this page isn't available",
                    "isn't available at the moment",
                    "sorry, something went wrong",
                    "an unexpected error occurred",
                    "error loading page"
                )
                for (phrase in brokenPhrases) {
                    if (norm.contains(phrase)) {
                        return ThreatAssessment(ThreatKind.BROKEN_PAGE, phrase)
                    }
                }
            }

            val isCheckpoint = isCheckpointExcludedFromRateLimit(u, norm, hasVerificationInputs)
            if ((u.contains("/checkpoint/") && !isCheckpoint) || u.contains("rate_limit")) {
                return ThreatAssessment(ThreatKind.RATE_LIMITED, "checkpoint:$u")
            }

            return ThreatAssessment(ThreatKind.NONE, "")
        }

        private val FIRST_NAMES = listOf(
            "John", "James", "Michael", "David", "Robert", "William", "Sarah", "Emily",
            "Liam", "Noah", "Ethan", "Mason", "Logan", "Lucas", "Oliver", "Elijah",
            "Caleb", "Owen", "Julian", "Daniel", "Nathan", "Henry", "Leo", "Jack",
            "Maya", "Aria", "Nora", "Elena", "Clara", "Hannah", "Grace", "Chloe"
        )
        private val LAST_NAMES = listOf(
            "Smith", "Johnson", "Brown", "Davis", "Clark", "Lewis",
            "Carter", "Brooks", "Parker", "Miller", "Turner", "Reed", "Hayes", "Pierce",
            "Bennett", "Foster", "Morgan", "Cooper", "Howard", "Ward", "Gray", "Price"
        )
        private val MONTH_NAMES = listOf(
            "January", "February", "March", "April", "May", "June",
            "July", "August", "September", "October", "November", "December"
        )

        val SIGNUP_EMAIL_DOMAINS = listOf("hotmail.com", "gmail.com")

        private val recentGeneratedEmails = LinkedHashSet<String>()
        private val recentGeneratedSignupPhones = LinkedHashSet<String>()

        fun generateUniqueSignupPhone(country: Country2Fa = Country2Fa.CA): String {
            synchronized(recentGeneratedSignupPhones) {
                repeat(128) {
                    val national = country.generatePhone()
                    val full = "${country.dialCode}$national"
                    if (recentGeneratedSignupPhones.add(full)) {
                        if (recentGeneratedSignupPhones.size > 10_000) {
                            val oldest = recentGeneratedSignupPhones.firstOrNull()
                            if (oldest != null) recentGeneratedSignupPhones.remove(oldest)
                        }
                        return national
                    }
                }
                val fallback = country.generatePhone()
                recentGeneratedSignupPhones.add("${country.dialCode}$fallback")
                return fallback
            }
        }

        fun isExistingAccountLoginPasswordSnapshot(
            url: String,
            lowerBody: String,
            hasPasswordInput: Boolean,
            hasDobInputs: Boolean,
            isStandaloneDobCompleted: Boolean = false
        ): Boolean {
            val u = url.trim().lowercase()
            if (u.contains("muse.ai") || u.contains("accountscenter.meta.com")) return false
            if (u.isNotBlank() &&
                !u.contains("auth.meta.com") &&
                !u.contains("meta.ai") &&
                !u.contains("meta.com") &&
                !u.contains("facebook.com")
            ) {
                return false
            }
            val norm = lowerBody.lowercase()
                .replace('\u2018', '\'')
                .replace('\u2019', '\'')
                .replace(Regex("\\s+"), " ")
                .trim()

            if (hasDobInputs) return false
            val newAccountSignals = listOf(
                "get started on meta ai",
                "we'll create your meta account",
                "we will create your meta account",
                "date of birth",
                "what's your birthday",
                "create a password",
                "create your password",
                "choose a password",
                "set a password",
                "edit your meta ai details",
                "by tapping confirm",
                "you'll create a meta account",
                "name (optional)",
                "enter your code",
                "enter confirmation code",
                "enter the confirmation code",
                "enter the 6-digit code",
                "we sent a confirmation code"
            )
            if (newAccountSignals.any { norm.contains(it) }) {
                return false
            }

            if (hasPasswordInput && !isStandaloneDobCompleted) {
                return true
            }

            val loginPasswordPhrases = listOf(
                "enter your password",
                "enter password",
                "forgot password",
                "forgotten password",
                "log in with password",
                "incorrect password",
                "wrong password",
                "password you entered is incorrect",
                "already registered",
                "account already exists",
                "already associated with an account",
                "this phone number is already",
                "this number is already",
                "this email is already",
                "log in instead"
            )
            if (loginPasswordPhrases.any { norm.contains(it) }) {
                return true
            }
            return hasPasswordInput && norm.contains("not you?")
        }

        internal fun classifyMetaOtpScreenSnapshot(
            url: String,
            lowerBody: String,
            otpNamedCount: Int,
            isMetaAiHome: Boolean = false,
            isEditContactPage: Boolean = false
        ): Boolean {
            if (isEditContactPage) return false
            val u = url.trim().lowercase()
            val norm = lowerBody.lowercase()
                .replace('\u2018', '\'')
                .replace('\u2019', '\'')
                .replace(Regex("\\s+"), " ")
                .trim()
            val strictOtpPhrases = listOf(
                "edit mobile number or email address",
                "edit mobile number or email",
                "edit number or email",
                "edit phone or email",
                "the confirmation code should contain",
                "send code again",
                "enter your code",
                "enter the code",
                "enter confirmation code",
                "enter the confirmation code",
                "enter the 6-digit code",
                "enter 6-digit code",
                "check your email",
                "check your text",
                "check your sms",
                "check your messages",
                "we sent a confirmation code",
                "we sent a code",
                "resend code",
                "didn't get a code",
                "didn't receive a code",
                "haven't received a code",
                "verify your email",
                "security code",
                "confirm with a code"
            )
            val hasPhrase = strictOtpPhrases.any { norm.contains(it) }
            if (isMetaAiHome && !hasPhrase && otpNamedCount <= 0) {
                return false
            }
            val isDetailsOrConfirmScreen = norm.contains("edit your meta ai details") ||
                norm.contains("by tapping confirm") ||
                norm.contains("you'll create a meta account") ||
                norm.contains("agree to these terms and policies") ||
                norm.contains("name (optional)")
            val isSignupFormScreen = norm.contains("get started on meta ai") ||
                norm.contains("we'll create your meta account") ||
                norm.contains("date of birth") ||
                norm.contains("what's your birthday") ||
                norm.contains("what's your mobile number or email") ||
                norm.contains("create a password") ||
                norm.contains("create your password") ||
                norm.contains("log in or create an account") ||
                norm.contains("use mobile number or email address")
            val isCheckpointOrLoginScreen = norm.contains("confirm that you're human") ||
                norm.contains("confirm you are human") ||
                norm.contains("human verification") ||
                norm.contains("upload verification selfie") ||
                norm.contains("take a selfie") ||
                norm.contains("enter your password") ||
                norm.contains("forgot password") ||
                norm.contains("forgotten password")
            if ((isDetailsOrConfirmScreen || isSignupFormScreen || isCheckpointOrLoginScreen) && !hasPhrase) {
                return false
            }
            if (u.contains("/checkpoints") && !hasPhrase && otpNamedCount <= 0) {
                return false
            }
            return otpNamedCount > 0 || hasPhrase
        }

        internal fun classifyDetailsOrConfirmScreenSnapshot(
            lowerBody: String,
            hasConfirmButton: Boolean
        ): Boolean {
            val norm = lowerBody.lowercase()
                .replace('\u2018', '\'')
                .replace('\u2019', '\'')
                .replace(Regex("\\s+"), " ")
                .trim()
            val hasStrictDetailsPhrase = norm.contains("edit your meta ai details") ||
                norm.contains("by tapping confirm") ||
                norm.contains("you'll create a meta account") ||
                norm.contains("agree to these terms and policies") ||
                norm.contains("name (optional)")
            val otpOrEditContactPhrases = listOf(
                "we sent a code",
                "we sent a confirmation code",
                "enter your code",
                "enter the code",
                "enter confirmation code",
                "enter the confirmation code",
                "enter the 6-digit code",
                "enter 6-digit code",
                "the confirmation code should contain",
                "send code again",
                "resend code",
                "edit mobile number or email",
                "edit number or email",
                "edit phone or email",
                "check your text",
                "check your messages",
                "check your email",
                "what's your mobile number or email",
                "confirm with a code"
            )
            if (otpOrEditContactPhrases.any { norm.contains(it) } && !hasStrictDetailsPhrase) {
                return false
            }
            return hasStrictDetailsPhrase || hasConfirmButton
        }

        internal fun isSameEmailAddressErrorText(lowerText: String): Boolean {
            val norm = lowerText.lowercase()
                .replace('\u2018', '\'')
                .replace('\u2019', '\'')
                .replace(Regex("\\s+"), " ")
                .trim()
            return norm.contains("new email address is the same as old") ||
                norm.contains("same as old email") ||
                norm.contains("please enter a new email address") ||
                norm.contains("enter a different email") ||
                norm.contains("email address is the same") ||
                norm.contains("already using this email")
        }

        fun credentialModeForAccessDeniedStep(step: Int): SignupCredentialMode =
            if ((step and 1) == 0) SignupCredentialMode.CANADA_PHONE else SignupCredentialMode.GMAIL

        fun nextCredentialModeAfterAccessDenied(current: SignupCredentialMode): SignupCredentialMode = when (current) {
            SignupCredentialMode.CANADA_PHONE -> SignupCredentialMode.GMAIL
            SignupCredentialMode.GMAIL -> SignupCredentialMode.CANADA_PHONE
            SignupCredentialMode.HOTMAIL -> SignupCredentialMode.CANADA_PHONE
        }

        fun domainForAccessDeniedStep(step: Int): String = when (credentialModeForAccessDeniedStep(step)) {
            SignupCredentialMode.HOTMAIL -> "hotmail.com"
            SignupCredentialMode.CANADA_PHONE -> "canada_phone"
            SignupCredentialMode.GMAIL -> "gmail.com"
        }

        val COUNTRY_PICKER_CONFIRM_TARGETS = listOf(
            "OK",
            "Ok",
            "Okay",
            "Save",
            "Done",
            "Confirm",
            "Apply",
            "Continue",
            "Update",
            "Select",
            "button[type=\"submit\"]"
        )

        fun isCheckpointMenuActionLabel(label: String): Boolean {
            val norm = label.lowercase().replace(Regex("\\s+"), " ").trim()
            return norm == "log out" || norm == "logout" || norm == "sign out" || norm == "signout"
        }

        fun shouldAttemptCheckpointMenuLogout(
            humanContinueFailCount: Int,
            isConfirmHumanVisible: Boolean,
            isCaptchaChallengeActive: Boolean,
            isExtensionChallengeVisible: Boolean,
            isSolved: Boolean
        ): Boolean {
            return isConfirmHumanVisible &&
                humanContinueFailCount >= 1 &&
                !isCaptchaChallengeActive &&
                !(isExtensionChallengeVisible && !isSolved)
        }

        fun isNameNotAllowedText(lowerText: String): Boolean {
            val norm = lowerText.lowercase().replace('\u2018', '\'').replace('\u2019', '\'').replace(Regex("\\s+"), " ")
            return norm.contains("blocklisted") ||
                norm.contains("blacklisted") ||
                norm.contains("name is blocked") ||
                norm.contains("display name is blocked") ||
                norm.contains("display name isn't allowed") ||
                norm.contains("display name is not allowed") ||
                norm.contains("invalid display name") ||
                (norm.contains("display name") && (
                    norm.contains("not allowed") ||
                        norm.contains("isn't allowed") ||
                        norm.contains("blocked") ||
                        norm.contains("invalid") ||
                        norm.contains("different")
                    )) ||
                norm.contains("name isn't allowed") ||
                norm.contains("name is not allowed") ||
                norm.contains("this name isn't allowed") ||
                norm.contains("that name isn't allowed") ||
                norm.contains("choose a different name") ||
                norm.contains("enter a different name") ||
                norm.contains("try a different name") ||
                norm.contains("can't use this name") ||
                norm.contains("cannot use this name") ||
                norm.contains("use a real name") ||
                norm.contains("name violates") ||
                norm.contains("please enter a valid name") ||
                norm.contains("invalid name") ||
                norm.contains("name can't be used") ||
                norm.contains("name cannot be used")
        }

        fun isUsernameNotAllowedText(lowerText: String): Boolean {
            val norm = lowerText.lowercase().replace('\u2018', '\'').replace('\u2019', '\'').replace(Regex("\\s+"), " ")
            return norm.contains("username isn't allowed") ||
                norm.contains("username is not allowed") ||
                norm.contains("username isn't available") ||
                norm.contains("username is not available") ||
                norm.contains("username is already taken") ||
                norm.contains("this username is taken") ||
                norm.contains("choose a different username") ||
                norm.contains("enter a different username") ||
                norm.contains("try a different username") ||
                norm.contains("can't use this username") ||
                norm.contains("cannot use this username")
        }

        fun generateRealisticUsername(displayName: String): String {
            val parts = displayName.lowercase()
                .replace(Regex("[^a-z0-9\\s]"), "")
                .trim()
                .split(Regex("\\s+"))
                .filter { it.isNotBlank() }
            val base = when {
                parts.size >= 2 -> "${parts[0]}_${parts[1]}"
                parts.size == 1 -> parts[0]
                else -> "${FIRST_NAMES.random().lowercase()}_${LAST_NAMES.random().lowercase()}"
            }.take(16).trimEnd('_')
            val suffix = Random.nextInt(1000, 9999)
            return "${base}_$suffix"
        }

        fun shouldBlockReturnToMetaAi(museOtpCompleted: Boolean): Boolean = museOtpCompleted

        fun shouldAdvanceOutOfMuseOtpToAccountsCenter(
            url: String,
            otpSubmitted: Boolean,
            otpCompleted: Boolean,
            waitlistHandled: Boolean,
            accountsCenter2FaUiVisible: Boolean = false
        ): Boolean {
            val lower = url.trim().lowercase()
            if (!lower.contains("accountscenter.meta.com")) return false
            return otpSubmitted || otpCompleted || waitlistHandled || accountsCenter2FaUiVisible
        }

        fun isMetaAiDestinationUrl(url: String): Boolean {
            val lower = url.trim().lowercase()
            if (lower.isBlank()) return false
            val host = runCatching { Uri.parse(lower).host.orEmpty() }.getOrDefault("")
            if (host == "meta.ai" || host.endsWith(".meta.ai")) return true
            if (lower.contains("auth.meta.ai") || lower.contains("://meta.ai") || lower.contains("://www.meta.ai")) {
                return true
            }
            // Block Meta OAuth redirect URLs whose callback target returns to Meta AI (e.g. META_CHOOSER_AUTH_REDIRECT_URL)
            if (host == "auth.meta.com" && (lower.contains("meta.ai") || lower.contains("meta%2eai") || lower.contains("meta.ai%2f"))) {
                return true
            }
            return false
        }

        internal val POST_WAITLIST_ACCOUNTS_CENTER_STEPS = setOf(
            AutomationStep.OPEN_2FA_URL,
            AutomationStep.CLICK_GET_STARTED,
            AutomationStep.CLICK_SMS_WHATSAPP,
            AutomationStep.CLICK_CONTINUE_2FA,
            AutomationStep.FILL_PHONE_2FA,
            AutomationStep.CLICK_NEXT_2FA,
            AutomationStep.OPEN_CONTACT_POINTS,
            AutomationStep.CLICK_ADD_CONTACT,
            AutomationStep.CLICK_ADD_MOBILE,
            AutomationStep.FILL_PHONE_CONTACT,
            AutomationStep.SETUP_AUTH_APP_2FA,
            AutomationStep.VERIFY_AUTH_APP_2FA,
            AutomationStep.CLICK_EMAIL_CONTACT,
            AutomationStep.CLICK_DELETE_EMAIL_OPTION,
            AutomationStep.CONFIRM_DELETE_EMAIL,
            AutomationStep.RELOGIN_AFTER_DELETE,
            AutomationStep.SAVE_CREDENTIALS
        )

        private val MUSE_AND_LATER_STEPS = setOf(
            AutomationStep.MUSE_OTP_REDIRECT,
            AutomationStep.JOIN_WAITLIST_CHECK
        ) + POST_WAITLIST_ACCOUNTS_CENTER_STEPS

        fun isBlockedAuthWaterfallUrl(url: String): Boolean {
            val lower = url.trim().lowercase()
            if (lower.isBlank()) return false
            val host = runCatching { Uri.parse(lower).host.orEmpty() }.getOrDefault("")
            return (host == "auth.meta.com" || lower.contains("auth.meta.com")) &&
                lower.contains("waterfall_id")
        }

        enum class ConfirmHumanAction {
            NONE,
            WAIT_CAPTCHA,
            CLICK_CHECKBOX,
            CLICK_CONTINUE
        }

        fun classifyConfirmHumanSnapshot(
            hasHumanText: Boolean,
            hasHumanBtn: Boolean,
            isCaptchaActive: Boolean,
            hasCheckboxAnchor: Boolean,
            hasSolvedToken: Boolean,
            checkboxClickedRecently: Boolean
        ): ConfirmHumanAction {
            if (isCaptchaActive) return ConfirmHumanAction.WAIT_CAPTCHA
            if (!hasHumanText) {
                return if (hasCheckboxAnchor && !hasSolvedToken) {
                    ConfirmHumanAction.CLICK_CHECKBOX
                } else {
                    ConfirmHumanAction.NONE
                }
            }
            if (hasHumanBtn && (hasSolvedToken || !hasCheckboxAnchor || checkboxClickedRecently)) {
                return ConfirmHumanAction.CLICK_CONTINUE
            }
            if (hasCheckboxAnchor && !hasSolvedToken) {
                return ConfirmHumanAction.CLICK_CHECKBOX
            }
            return if (hasHumanBtn) ConfirmHumanAction.CLICK_CONTINUE else ConfirmHumanAction.NONE
        }

        fun shouldActivateCaptchaNavigationLock(
            step: AutomationStep,
            isCaptchaActive: Boolean,
            isConfirmHumanVisible: Boolean,
            isExtensionChallengeVisible: Boolean
        ): Boolean =
            step == AutomationStep.MANUAL_CAPTCHA ||
                isCaptchaActive ||
                isConfirmHumanVisible ||
                isExtensionChallengeVisible

        fun shouldBlockNavigationUnderCaptchaLock(
            lockActive: Boolean,
            targetUrl: String,
            lockedPageUrl: String = "",
            captchaSolved: Boolean = false
        ): Boolean {
            if (!lockActive || captchaSolved) return false
            val lower = targetUrl.trim().lowercase()
            if (lower.isBlank()) return false
            if (lower.startsWith("javascript:") || lower.startsWith("data:") || lower.startsWith("blob:")) {
                return false
            }
            val isCaptchaInfra = lower.contains("recaptcha") ||
                lower.contains("hcaptcha") ||
                lower.contains("turnstile") ||
                lower.contains("arkose") ||
                lower.contains("challenges.cloudflare.com") ||
                lower.contains("gstatic.com")
            if (isCaptchaInfra) return false
            if (lower == "about:blank" || lower.startsWith("https://localhost/")) return true
            if (isMetaAiDestinationUrl(lower)) return true
            if (isBlockedAuthWaterfallUrl(lower) || lower.contains("/oidc")) return true
            val lockedKey = runCatching {
                val u = Uri.parse(lockedPageUrl.trim().lowercase())
                val h = u.host.orEmpty()
                val p = u.path.orEmpty().trimEnd('/')
                if (h.isNotBlank()) "$h$p" else ""
            }.getOrDefault("")
            if (lockedKey.isNotBlank()) {
                val targetKey = runCatching {
                    val u = Uri.parse(lower)
                    val h = u.host.orEmpty()
                    val p = u.path.orEmpty().trimEnd('/')
                    if (h.isNotBlank()) "$h$p" else ""
                }.getOrDefault("")
                if (targetKey != lockedKey) return true
            }
            return false
        }

        internal fun shouldTreatReloginCheckpointAsIdle(
            url: String,
            hasHumanText: Boolean,
            isCaptchaActive: Boolean,
            isConfirmHuman: Boolean,
            hasCheckboxAnchor: Boolean,
            isSelfie: Boolean,
            isExtensionChallengeVisible: Boolean,
            captchaLockActive: Boolean
        ): Boolean {
            val u = url.trim().lowercase()
            if (!u.contains("auth.meta.com") && !u.contains("checkpoint")) return false
            return !hasHumanText &&
                !isCaptchaActive &&
                !isConfirmHuman &&
                !hasCheckboxAnchor &&
                !isSelfie &&
                !isExtensionChallengeVisible &&
                !captchaLockActive
        }

        internal fun isAccidentalPhoneDeleteScreen(
            lowerBody: String,
            targetEmail: String = "",
            excludePhone: String = ""
        ): Boolean {
            val norm = lowerBody.replace('\u2018', '\'').replace('\u2019', '\'').replace(Regex("\\s+"), " ").trim().lowercase()
            if (norm.contains("delete email") || norm.contains("delete email address") || norm.contains("remove email")) {
                return false
            }
            if (norm.contains("delete mobile number") ||
                norm.contains("delete phone number") ||
                norm.contains("delete number") ||
                norm.contains("remove mobile number") ||
                norm.contains("remove phone number") ||
                norm.contains("who can see this number") ||
                norm.contains("use this number for") ||
                norm.contains("mobile number?") ||
                norm.contains("phone number?")
            ) {
                return true
            }
            val hasPhoneCue = norm.contains("mobile number") ||
                norm.contains("phone number") ||
                (excludePhone.replace(Regex("\\D"), "").takeLast(7).let { digits ->
                    digits.length >= 6 && norm.replace(Regex("\\D"), "").contains(digits)
                })
            val hasEmailCue = (targetEmail.isNotBlank() && norm.contains(targetEmail.trim().lowercase())) ||
                norm.contains("email address") ||
                norm.contains("@")
            return hasPhoneCue && !hasEmailCue && (
                norm.contains("delete") ||
                    norm.contains("remove") ||
                    norm.contains("contact info")
                ) && !norm.contains("add new contact")
        }

        internal fun isAccidentalPhoneDeleteScreen(lowerBody: String): Boolean =
            isAccidentalPhoneDeleteScreen(lowerBody, "", "")

        internal fun isMuseWrongDestinationUrl(url: String): Boolean {
            val u = url.trim().lowercase()
            if (!u.contains("muse.ai")) return false
            val wrongSegs = listOf(
                "/pricing", "/about", "/blog", "/faq", "/help", "/support",
                "/docs", "/privacy", "/terms", "/legal", "/careers", "/contact"
            )
            return wrongSegs.any { u.contains(it) }
        }

        internal fun isMetaWrongHelpOrPolicyUrl(url: String): Boolean {
            val u = url.trim().lowercase()
            val isMetaDomain = u.contains("meta.com") || u.contains("meta.ai") || u.contains("facebook.com")
            if (!isMetaDomain) return false
            val wrongSegs = listOf(
                "/policies", "/privacy", "/terms", "/help", "/legal", "/cookies", "/about"
            )
            return wrongSegs.any { u.contains(it) }
        }

        internal fun shouldRedirectMonitorAuthFallbackToHome(
            attempt: Int,
            isNetworkIssue: Boolean,
            currentUrl: String,
            currentStep: AutomationStep,
            captchaLockActive: Boolean
        ): Boolean {
            if (isNetworkIssue || attempt < 3 || captchaLockActive) return false
            if (!currentUrl.contains("auth.meta.com", ignoreCase = true)) return false
            if (currentStep in setOf(
                    AutomationStep.MANUAL_CAPTCHA,
                    AutomationStep.RELOGIN_CHECKPOINT,
                    AutomationStep.UPLOAD_SELFIE,
                    AutomationStep.VERIFY_META_OTP,
                    AutomationStep.MUSE_OTP_REDIRECT,
                    AutomationStep.JOIN_WAITLIST_CHECK
                ) || currentStep in POST_WAITLIST_ACCOUNTS_CENTER_STEPS
            ) {
                return false
            }
            return true
        }

        fun isImmediateWaitlistRedirectReady(url: String, lowerBody: String): Boolean {
            val u = url.trim().lowercase()
            if (u.startsWith("chrome-error://") || u == "about:blank" || u.startsWith("https://localhost/")) {
                return false
            }
            return isJoinWaitlistText(lowerBody)
        }

        fun shouldEscapeStuckWaterfallLoop(
            fallbackNavigations: Int,
            maxFallbackNavigations: Int = 2
        ): Boolean = fallbackNavigations >= maxFallbackNavigations

        fun isVerificationSelfieSnapshot(
            url: String,
            lowerBody: String,
            hasFileInput: Boolean,
            hasUploadBox: Boolean
        ): Boolean {
            val u = url.trim().lowercase()
            val body = lowerBody.lowercase()
                .replace('\u2018', '\'')
                .replace('\u2019', '\'')
                .replace(Regex("\\s+"), " ")
                .trim()
            val isTerminalThanks = body.contains("thanks for submitting") ||
                body.contains("we're reviewing") ||
                body.contains("you're all set")
            val isMetaAiChatUi = u.contains("meta.ai") &&
                !u.contains("auth.meta.com") &&
                !u.contains("checkpoint") &&
                (body.contains("where should we start") ||
                    body.contains("what should we start") ||
                    body.contains("where do we start") ||
                    body.contains("what do we start") ||
                    body.contains("what can i do for you") ||
                    body.contains("ask meta ai") ||
                    body.contains("message meta ai") ||
                    (body.contains("create images") && body.includesOrContains("learn and grow")))
            val hasSelfieText = body.contains("upload verification selfie") ||
                body.contains("upload a selfie") ||
                body.contains("verification selfie") ||
                body.contains("upload your selfie") ||
                body.contains("take a selfie") ||
                body.contains("upload an image of yourself") ||
                body.contains("upload photo") ||
                body.contains("upload your photo") ||
                body.contains("take a photo") ||
                body.contains("people in the shot") ||
                body.contains("no other people in the shot") ||
                body.contains("add a photo of yourself") ||
                body.contains("photo of yourself") ||
                body.contains("make sure there are no other people") ||
                body.contains("clear photo of your face")
            if (isMetaAiChatUi && !hasSelfieText) return false
            val isMetaDomain = u.contains("meta.com") ||
                u.contains("meta.ai") ||
                u.contains("muse.ai") ||
                u.contains("checkpoint")
            if (!isMetaDomain) return false
            if (isTerminalThanks && !hasUploadBox && !hasFileInput) return false
            val isMuseNormalLibrary = u.contains("muse.ai") &&
                !hasSelfieText &&
                !hasUploadBox &&
                (body.contains("my library") || body.contains("upload video"))
            if (isMuseNormalLibrary) return false
            return hasSelfieText ||
                hasUploadBox ||
                (hasFileInput && (body.contains("selfie") || body.contains("upload") || body.contains("photo") || body.contains("continue")))
        }

        private fun String.includesOrContains(other: String): Boolean = this.contains(other)

        fun shouldBlockAuthWaterfallNavigation(
            url: String,
            step: AutomationStep,
            museOtpCompleted: Boolean,
            waitlistHandled: Boolean,
            inMuseOrLater: Boolean = false
        ): Boolean {
            if (!isBlockedAuthWaterfallUrl(url)) return false
            val lower = url.trim().lowercase()
            val targetsMuseOrMetaAi = lower.contains("muse.ai") ||
                lower.contains("muse%2eai") ||
                lower.contains("meta.ai") ||
                lower.contains("meta%2eai")
            val targetsAccountsCenter = lower.contains("accountscenter.meta.com") ||
                lower.contains("accountscenter%2emeta%2ecom")
            if (waitlistHandled) {
                if (targetsAccountsCenter && !targetsMuseOrMetaAi) return false
                if (step in POST_WAITLIST_ACCOUNTS_CENTER_STEPS && !targetsMuseOrMetaAi) return false
                return true
            }
            if (museOtpCompleted) return false
            return inMuseOrLater || step in MUSE_AND_LATER_STEPS
        }

        fun shouldBlockPostWaitlistAuthNavigation(
            url: String,
            step: AutomationStep,
            waitlistHandled: Boolean
        ): Boolean {
            if (!waitlistHandled) return false
            val lower = url.trim().lowercase()
            if (lower.isBlank()) return false
            if (isMetaAiDestinationUrl(lower)) return true
            if (lower.contains("muse.ai") || lower.contains("muse%2eai")) return true
            if (lower.contains("accountscenter.meta.com") || lower.contains("accountscenter%2emeta%2ecom")) {
                return false
            }
            if (isBlockedAuthWaterfallUrl(lower)) {
                return step !in POST_WAITLIST_ACCOUNTS_CENTER_STEPS
            }
            val host = runCatching { Uri.parse(lower).host.orEmpty() }.getOrDefault("")
            val isAuthMetaHost = host == "auth.meta.com" || lower.contains("://auth.meta.com")
            if (!isAuthMetaHost) return false
            return step == AutomationStep.JOIN_WAITLIST_CHECK
        }

        internal fun resolveBlockedWaterfallRedirectTarget(
            currentCycleWaitlistHandled: Boolean,
            step: AutomationStep,
            hasCompletedMuseOtpInCycle: Boolean,
            currentCycleInMuseOrLater: Boolean,
            bounceHits: Int
        ): String? = when {
            currentCycleWaitlistHandled -> if (bounceHits <= 2) ACCOUNTS_CENTER_HOME_URL else null
            step in POST_WAITLIST_ACCOUNTS_CENTER_STEPS && !hasCompletedMuseOtpInCycle ->
                if (bounceHits <= 2) ACCOUNTS_CENTER_HOME_URL else null
            hasCompletedMuseOtpInCycle -> if (bounceHits <= 4) "https://muse.ai/access" else null
            currentCycleInMuseOrLater || step == AutomationStep.MUSE_OTP_REDIRECT -> "https://muse.ai/"
            else -> null
        }

        internal fun isMuseMetaSignUpCardSnapshot(
            url: String,
            lowerBody: String,
            visibleButtonTexts: List<String> = emptyList()
        ): Boolean {
            val u = url.trim().lowercase()
            if (!u.contains("muse.ai")) return false
            val norm = lowerBody.lowercase()
                .replace('\u2018', '\'')
                .replace('\u2019', '\'')
                .replace(Regex("\\s+"), " ")
                .trim()
            if (isJoinWaitlistText(norm)) return false
            val hasCardText = norm.contains("sign up with your meta account") ||
                norm.contains("log in with your meta account") ||
                norm.contains("1 profile will have access to muse") ||
                (norm.contains("meta account") && norm.contains("muse"))
            val hasSignUpBtn = visibleButtonTexts.any { raw ->
                val t = raw.lowercase().replace(Regex("\\s+"), " ").trim()
                t == "sign up" || (t.startsWith("sign up") && !t.contains("meta account"))
            }
            return hasCardText || (norm.contains("sign up") && hasSignUpBtn)
        }

        internal fun isExactMuseSignUpButtonLabel(rawText: String): Boolean {
            val t = rawText.lowercase()
                .replace('\u2018', '\'')
                .replace('\u2019', '\'')
                .replace(Regex("\\s+"), " ")
                .trim()
            if (t.isBlank()) return false
            if (t.contains("meta account") || t.contains("another account") ||
                t.contains("learn more") || t.contains("privacy") || t.contains("terms")
            ) {
                return false
            }
            return t == "sign up" || t.startsWith("sign up") || t == "continue"
        }

        internal fun shouldSkipMuseActionForSpinner(
            isPageLoading: Boolean,
            isActionButtonBusy: Boolean,
            isFullOverlayBusy: Boolean
        ): Boolean = isPageLoading || isActionButtonBusy || isFullOverlayBusy

        internal fun isStuckAuthRedirectingSnapshot(url: String, lowerBody: String): Boolean {
            val u = url.trim().lowercase()
            if (!u.contains("auth.meta.com") && !u.contains("checkpoint")) return false
            val norm = lowerBody.lowercase()
                .replace('\u2018', '\'')
                .replace('\u2019', '\'')
                .replace(Regex("\\s+"), " ")
                .trim()
            if (norm.isBlank()) return true
            return norm.length <= 64 && (
                norm == "redirecting..." ||
                    norm == "redirecting" ||
                    norm.startsWith("redirecting...") ||
                    norm == "loading..." ||
                    norm == "loading" ||
                    norm == "please wait..." ||
                    norm == "menu" ||
                    norm == "open menu" ||
                    norm == "navigation"
                )
        }

        enum class StuckRedirectAction {
            WAIT,
            RELOAD,
            FALLBACK_NAVIGATE
        }

        internal fun resolveStuckRedirectAction(
            elapsedMs: Long,
            reloadsAttempted: Int,
            waitBeforeReloadMs: Long = 1_800L,
            maxReloads: Int = 2
        ): StuckRedirectAction {
            if (elapsedMs < waitBeforeReloadMs) return StuckRedirectAction.WAIT
            return if (reloadsAttempted < maxReloads) StuckRedirectAction.RELOAD else StuckRedirectAction.FALLBACK_NAVIGATE
        }

        fun isMuseOtpExpiredOrRedErrorText(lowerBody: String): Boolean {
            val norm = lowerBody.lowercase()
                .replace('\u2018', '\'')
                .replace('\u2019', '\'')
                .replace(Regex("\\s+"), " ")
                .trim()
            if (norm.isBlank()) return false
            val phrases = listOf(
                "otp expired",
                "code expired",
                "expired code",
                "code has expired",
                "code is expired",
                "passcode expired",
                "passcode has expired",
                "verification code expired",
                "verification code has expired",
                "this code has expired",
                "your code has expired",
                "request a new code",
                "invalid code",
                "code is invalid",
                "incorrect code",
                "wrong code",
                "does not match",
                "invalid otp",
                "otp is invalid",
                "verification failed",
                "too many incorrect",
                "code doesn't match"
            )
            return phrases.any { norm.contains(it) }
        }

        fun mergeCookieHeaders(cookieHeaders: List<String>): String {
            val map = LinkedHashMap<String, String>()
            for (header in cookieHeaders) {
                if (header.isBlank()) continue
                header.split(";").forEach { rawPair ->
                    val pair = rawPair.trim()
                    val eqIdx = pair.indexOf('=')
                    if (eqIdx > 0) {
                        val name = pair.substring(0, eqIdx).trim()
                        val value = pair.substring(eqIdx + 1).trim()
                        if (name.isNotEmpty()) {
                            map[name] = value
                        }
                    }
                }
            }
            return map.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        fun computeAdaptiveDelayMs(baseMs: Long, isLowRam: Boolean, lastNavMs: Long): Long {
            val cleanBase = baseMs.coerceAtLeast(0L)
            if (cleanBase == 0L) return 0L
            val ramMult = if (isLowRam) 1.35 else 1.0
            val netMult = when {
                lastNavMs >= 6_000L -> 1.30
                lastNavMs >= 3_000L -> 1.15
                else -> 1.0
            }
            val totalMult = (ramMult * netMult).coerceAtMost(1.75)
            return kotlin.math.round(cleanBase * totalMult).toLong()
        }

        fun isSafeOtpTargetUrl(url: String, requireMuseHost: Boolean): Boolean {
            val lower = url.trim().lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
            if (!requireMuseHost) return true
            val host = runCatching { Uri.parse(lower).host.orEmpty() }.getOrDefault("")
            val isMuse = host == "muse.ai" || host.endsWith(".muse.ai") || lower.contains("://muse.ai")
            val isMeta = host.contains("meta.ai") || host.contains("meta.com") || host.contains("facebook.com")
            return isMuse && !isMeta
        }

        fun generateRandomSignupEmail(domain: String = "hotmail.com"): String {
            val cleanDomain = domain.trim().removePrefix("@").ifBlank { "hotmail.com" }
            val resolvedDomain = when {
                cleanDomain.equals("hotmail.com", ignoreCase = true) -> "hotmail.com"
                cleanDomain.equals("gmail.com", ignoreCase = true) -> "gmail.com"
                else -> cleanDomain.lowercase()
            }
            synchronized(recentGeneratedEmails) {
                repeat(16) {
                    val first = FIRST_NAMES.random().lowercase()
                    val last = LAST_NAMES.random().lowercase()
                    val num = Random.nextInt(100, 99999)
                    val tail = (1..3).joinToString("") { ('a'..'z').random().toString() }
                    val sep = when (Random.nextInt(3)) {
                        0 -> ""
                        1 -> "."
                        else -> "_"
                    }
                    val candidate = "${first}${sep}${last}${num}${tail}@$resolvedDomain"
                    if (recentGeneratedEmails.add(candidate)) {
                        if (recentGeneratedEmails.size > 600) {
                            val oldest = recentGeneratedEmails.firstOrNull()
                            if (oldest != null) recentGeneratedEmails.remove(oldest)
                        }
                        return candidate
                    }
                }
                val fallback = "${FIRST_NAMES.random().lowercase()}.${LAST_NAMES.random().lowercase()}.${System.nanoTime().and(0xFFFFF)}@$resolvedDomain"
                recentGeneratedEmails.add(fallback)
                return fallback
            }
        }

        fun generateRandomHotmail(): String = generateRandomSignupEmail("hotmail.com")

        fun generateRandomGmail(): String = generateRandomSignupEmail("gmail.com")

        internal data class CountryPickerResult(
            val hasPicker: Boolean,
            val matched: Boolean
        )

        internal fun formatPhoneForEntry(
            country: Country2Fa,
            national: String,
            hasCountryPicker: Boolean,
            countryPickerMatched: Boolean
        ): String {
            val cleanNational = national.trim()
            if (hasCountryPicker && countryPickerMatched) {
                return cleanNational
            }
            val stripped = if (country == Country2Fa.BD && cleanNational.startsWith("0")) {
                cleanNational.drop(1)
            } else {
                cleanNational
            }
            return "${country.dialCode}$stripped"
        }

        internal fun isMetaChooserOrProfilePrompt(
            url: String,
            lowerBody: String,
            visibleButtonTexts: List<String> = emptyList()
        ): Boolean {
            val u = url.lowercase()
            if (!u.contains("auth.meta.com") && !u.contains("meta.com") && !u.contains("meta.ai")) {
                return false
            }
            val norm = lowerBody.replace('\u2018', '\'').replace('\u2019', '\'').replace(Regex("\\s+"), " ").trim()
            val normBtns = visibleButtonTexts.map {
                it.replace('\u2018', '\'').replace('\u2019', '\'').replace(Regex("\\s+"), " ").trim().lowercase()
            }
            val strongPhrases = listOf(
                "use another profile",
                "use another account",
                "log in to another account",
                "log into another account",
                "switch profile",
                "switch account",
                "continue with another account",
                "log in with your meta account",
                "choose an account"
            )
            if (strongPhrases.any { norm.contains(it) } ||
                normBtns.any { btn -> strongPhrases.any { btn.contains(it) } }
            ) {
                return true
            }
            val hasContinue = normBtns.any { it == "continue" || it.startsWith("continue as ") }
            val hasAlt = normBtns.any {
                it.contains("another profile") ||
                    it.contains("another account") ||
                    it.contains("create new account")
            }
            return hasContinue && hasAlt
        }

        internal fun extractPhoneFormErrorReason(lowerBody: String): String? {
            val norm = lowerBody.lowercase().replace('\u2018', '\'').replace('\u2019', '\'').replace(Regex("\\s+"), " ").trim()
            val candidates = listOf(
                "try changing your settings later",
                "enter valid number",
                "enter a valid number",
                "enter a valid phone number",
                "enter a valid mobile number",
                "valid phone number",
                "valid mobile number",
                "invalid phone number",
                "invalid mobile number",
                "phone number isn't valid",
                "phone number is not valid",
                "not a valid phone",
                "not a valid mobile",
                "not a valid number",
                "doesn't look like a valid",
                "please enter a valid mobile",
                "please enter a valid phone",
                "check the phone number",
                "unable to verify phone",
                "unable to add phone number",
                "unable to add this phone",
                "couldn't add",
                "can't add this phone",
                "already in use",
                "too many accounts",
                "something went wrong",
                "please try again later"
            )
            return candidates.firstOrNull { norm.contains(it) }
        }

        internal fun regeneratePhoneAndEmailPair(
            country: Country2Fa = Country2Fa.CA,
            preferGmail: Boolean = false
        ): Pair<String, String> {
            val freshNational = generateUniqueSignupPhone(country)
            val freshEmail = if (preferGmail) generateRandomGmail() else generateRandomHotmail()
            return freshNational to freshEmail
        }

        internal fun generateRandomDob(): Triple<Int, Int, Int> {
            val year = Random.nextInt(1996, 2005)
            val month = Random.nextInt(1, 13)
            val day = Random.nextInt(1, 29)
            return Triple(year, month, day)
        }

        internal fun dobSelectionOrder(): List<String> = listOf("month", "day", "year")

        internal fun isJoinWaitlistText(lowerBody: String): Boolean {
            val norm = lowerBody.lowercase().replace('\u2018', '\'').replace('\u2019', '\'').replace(Regex("\\s+"), " ").trim()
            return norm.contains("join waitlist") ||
                norm.contains("join the waitlist") ||
                norm.contains("join wait list") ||
                norm.contains("you're on the waitlist") ||
                norm.contains("on the waitlist") ||
                norm.contains("joined the waitlist") ||
                ((norm.contains("isn't available in your country") || norm.contains("not available in your country")) &&
                    (norm.contains("muse") || norm.contains("waitlist")))
        }

        internal const val ACCOUNTS_CENTER_HOME_URL = "https://accountscenter.meta.com/"
        internal const val ACCOUNTS_CENTER_PASSWORD_SECURITY_URL = "https://accountscenter.meta.com/password_and_security"
        internal const val ACCOUNTS_CENTER_TWO_FACTOR_URL = "https://accountscenter.meta.com/password_and_security/two_factor"
        internal const val ACCOUNTS_CENTER_CONTACT_POINTS_URL = "https://accountscenter.meta.com/youraccount/contact_points/"
        internal const val ACCOUNTS_CENTER_CONTACT_POINTS_FALLBACK_URL = "https://accountscenter.meta.com/personal_info/contact_points"
        internal const val CONNECT_DEVICE_NAME = "RS OJANTHA"
        internal const val FAST_HOP_DELAY_MS = 1_000L

        internal fun postWaitlistStageOrder(): List<AutomationStep> = listOf(
            AutomationStep.OPEN_2FA_URL,
            AutomationStep.CLICK_GET_STARTED,
            AutomationStep.CLICK_SMS_WHATSAPP,
            AutomationStep.CLICK_CONTINUE_2FA,
            AutomationStep.FILL_PHONE_2FA,
            AutomationStep.CLICK_NEXT_2FA,
            AutomationStep.OPEN_CONTACT_POINTS,
            AutomationStep.CLICK_ADD_CONTACT,
            AutomationStep.CLICK_ADD_MOBILE,
            AutomationStep.FILL_PHONE_CONTACT,
            AutomationStep.SETUP_AUTH_APP_2FA,
            AutomationStep.VERIFY_AUTH_APP_2FA,
            AutomationStep.CLICK_EMAIL_CONTACT,
            AutomationStep.CLICK_DELETE_EMAIL_OPTION,
            AutomationStep.CONFIRM_DELETE_EMAIL,
            AutomationStep.RELOGIN_AFTER_DELETE
        )

        private val EMAIL_INPUT_SELECTORS = listOf(
            "input[aria-label*=\"mobile number or email\" i]",
            "input[placeholder*=\"mobile number or email\" i]",
            "input[aria-label*=\"mobile number\" i]",
            "input[placeholder*=\"mobile number\" i]",
            "input[type=\"email\"]",
            "input[type=\"tel\"]",
            "input[inputmode=\"email\"]",
            "input[inputmode=\"tel\"]",
            "input[name=\"email\"]",
            "input[aria-label*=\"email\" i]",
            "input[placeholder*=\"email\" i]",
            "input[name*=\"phone\" i]",
            "input[name*=\"contact\" i]",
            "input[autocomplete=\"email\"]",
            "input[autocomplete=\"username\"]",
            "input[type=\"text\"]:not([autocomplete=\"one-time-code\"]):not([maxlength=\"1\"]):not([maxlength=\"6\"]):not([inputmode=\"numeric\"])",
            "input:not([type]):not([autocomplete=\"one-time-code\"]):not([maxlength=\"1\"]):not([maxlength=\"6\"]):not([inputmode=\"numeric\"])"
        )

        private val META_OTP_ONLY_TARGETS = listOf(
            "Edit mobile number or email address",
            "Edit mobile number or email",
            "Edit number or email",
            "Send code again",
            "The confirmation code should contain",
            "Enter your code to sign up",
            "Enter your code",
            "Enter the code",
            "Enter confirmation code",
            "Enter the confirmation code",
            "Enter the 6-digit code",
            "Enter 6-digit code",
            "We sent a confirmation code",
            "We sent a code",
            "Check your text",
            "Check your messages",
            "Security code",
            "Verify your email",
            "Confirm your email",
            "input[autocomplete=\"one-time-code\"]",
            "input[maxlength=\"1\"]",
            "input[maxlength=\"6\"]",
            "input[name*=\"code\" i]",
            "input[aria-label*=\"code\" i]",
            "input[placeholder*=\"code\" i]",
            "input[name*=\"otp\" i]"
        )

        private val CODE_SCREEN_TARGETS = META_OTP_ONLY_TARGETS + listOf(
            "Check your email"
        )

        private val PASSWORD_SELECTORS = listOf(
            "input[type=\"password\"]",
            "input[name=\"password\"]",
            "input[name*=\"pass\" i]",
            "input[autocomplete=\"new-password\"]",
            "input[autocomplete=\"current-password\"]",
            "input[aria-label*=\"Password\" i]",
            "input[placeholder*=\"Password\" i]"
        )

        private val META_DETAILS_OR_CONFIRM_TARGETS = listOf(
            "Edit your Meta AI details",
            "input[name*=\"username\" i]",
            "input[autocomplete=\"username\"]",
            "input[aria-label*=\"Username\" i]",
            "input[placeholder*=\"Username\" i]",
            "Choose your username",
            "Create a username",
            "By tapping Confirm",
            "you'll create a Meta account",
            "agree to these terms and policies"
        )

        private val META_CONFIRM_SCREEN_TARGETS = listOf(
            "Edit your Meta AI details",
            "By tapping Confirm",
            "you'll create a Meta account",
            "agree to these terms and policies"
        )

        private val META_LOGGED_IN_TARGETS = listOf(
            "Where should we start?",
            "Where do we start?",
            "What can I do for you?",
            "Ask Meta AI",
            "Message Meta AI",
            "Discover",
            "Ask anything",
            "Take action",
            "Connect your apps to Meta AI",
            "New chat",
            "Imagine",
            "textarea"
        )

        private const val JS_SCROLL_IF_NEEDED = """
          var resetHorizontalDrift = function(node) {
            try {
              if (window.scrollX && window.scrollX !== 0) {
                window.scrollTo(0, window.scrollY || window.pageYOffset || 0);
              }
              if (document.documentElement && document.documentElement.scrollLeft) {
                document.documentElement.scrollLeft = 0;
              }
              if (document.body && document.body.scrollLeft) {
                document.body.scrollLeft = 0;
              }
              var cur = node ? node.parentElement : null;
              while (cur && cur.nodeType === 1) {
                if (cur.scrollLeft && cur.scrollLeft !== 0) {
                  var cs = window.getComputedStyle(cur);
                  if (cs && cs.overflowX !== 'auto' && cs.overflowX !== 'scroll') {
                    cur.scrollLeft = 0;
                  }
                }
                cur = cur.parentElement;
              }
            } catch(e) {}
          };
          var scrollIfOffscreen = function(el) {
            if (!el || !el.getBoundingClientRect) return;
            try {
              var r = el.getBoundingClientRect();
              var vv = window.visualViewport;
              var ih = (vv && vv.height > 0) ? vv.height : (window.innerHeight || 800);
              if (!r || r.width <= 0 || r.height <= 0) return;
              if (r.top < 14 || r.bottom > ih - 14) {
                var targetCenter = ih * 0.45;
                var deltaY = (r.top + r.height / 2) - targetCenter;
                var scrolledAncestor = false;
                var cur = el.parentElement;
                while (cur && cur !== document.body && cur !== document.documentElement) {
                  var st = window.getComputedStyle(cur);
                  if (st && (st.overflowY === 'auto' || st.overflowY === 'scroll') && cur.scrollHeight > cur.clientHeight + 4) {
                    cur.scrollTop += deltaY;
                    scrolledAncestor = true;
                    break;
                  }
                  cur = cur.parentElement;
                }
                if (!scrolledAncestor) {
                  window.scrollBy(0, deltaY);
                }
              }
              resetHorizontalDrift(el);
            } catch(e) {}
          };
          var safeFocusNoScroll = function(el) {
            if (!el || !el.focus) return;
            try { el.focus({ preventScroll: true }); } catch(e) { try { el.focus(); } catch(e2) {} }
            resetHorizontalDrift(el);
          };
        """

        private const val JS_IS_IN_VIEWPORT_FRAME = """
          var isCaptchaFrameInViewport = function(el) {
            if (!el || !el.isConnected) return false;
            var cur = el;
            while (cur && cur.nodeType === 1) {
              var st = window.getComputedStyle(cur);
              if (st.display === 'none' || st.visibility === 'hidden' || st.visibility === 'collapse' || parseFloat(st.opacity || '1') < 0.05 || st.pointerEvents === 'none') return false;
              if ((st.overflow === 'hidden' || st.overflowY === 'hidden' || st.overflowX === 'hidden') && cur !== el) {
                var pr = cur.getBoundingClientRect();
                if (pr && (pr.width <= 4 || pr.height <= 4)) return false;
              }
              cur = cur.parentElement;
            }
            var r = el.getBoundingClientRect();
            if (!r || r.width <= 12 || r.height <= 12) return false;
            var ih = window.innerHeight || 800;
            var iw = window.innerWidth || 600;
            return r.bottom > 4 && r.right > 4 && r.top > -450 && r.left > -450 && r.top < (ih + 350) && r.left < (iw + 350);
          };
        """

        private const val JS_HAS_SOLVED_CAPTCHA_TOKEN = """
          var hasSolvedCaptchaToken = (function() {
            try {
              var fields = queryDeep('textarea[name="g-recaptcha-response"], textarea[name="h-captcha-response"], input[name="cf-turnstile-response"], textarea[id^="g-recaptcha-response"], input[name*="recaptcha-response" i]');
              for (var fi = 0; fi < fields.length; fi++) {
                if (((fields[fi].value || '').trim().length) > 10) return true;
              }
            } catch(e) {}
            try {
              if (window.grecaptcha) {
                if (typeof window.grecaptcha.getResponse === 'function' && (window.grecaptcha.getResponse() || '').length > 10) return true;
                if (window.grecaptcha.enterprise && typeof window.grecaptcha.enterprise.getResponse === 'function' && (window.grecaptcha.enterprise.getResponse() || '').length > 10) return true;
              }
            } catch(e) {}
            try {
              var checked = queryDeep('.recaptcha-checkbox-checked, [role="checkbox"][aria-checked="true"], input[type="checkbox"]:checked');
              for (var ci = 0; ci < checked.length; ci++) {
                if (isVis(checked[ci])) return true;
              }
            } catch(e) {}
            return false;
          })();
        """

        private const val JS_DETECT_MUSE_EXPIRED_OR_RED_ERROR = """
          var detectMuseExpiredOrRedError = function(bodyText, roots) {
            var b = (bodyText || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
            var expiredOrOtpPhrases = [
              'otp expired', 'code expired', 'expired code', 'code has expired', 'code is expired',
              'passcode expired', 'passcode has expired', 'verification code expired', 'verification code has expired',
              'this code has expired', 'your code has expired', 'invalid code', 'code is invalid',
              'incorrect code', 'wrong code', 'does not match', 'doesn\'t match', 'invalid otp',
              'otp is invalid', 'verification failed', 'too many incorrect', 'too many attempts',
              'code has already been used', 'expired otp'
            ];
            for (var pi = 0; pi < expiredOrOtpPhrases.length; pi++) {
              if (b.indexOf(expiredOrOtpPhrases[pi]) >= 0) return true;
            }
            var parseRgb = function(col) {
              var m = (col || '').match(/rgba?\(\s*(\d+)\s*,\s*(\d+)\s*,\s*(\d+)(?:\s*,\s*([\d.]+))?/i);
              if (!m) return null;
              var alpha = (m[4] !== undefined) ? parseFloat(m[4]) : 1;
              if (alpha < 0.25) return null;
              return [parseInt(m[1], 10), parseInt(m[2], 10), parseInt(m[3], 10)];
            };
            var isRedColor = function(rgb) {
              if (!rgb) return false;
              var r = rgb[0], g = rgb[1], bl = rgb[2];
              return r >= 165 && (r - g) >= 55 && (r - bl) >= 55 && (g <= 145 || Math.abs(g - bl) <= 65);
            };
            var safeWords = ['use another account', 'learn more', 'privacy policy', 'terms', 'sign out', 'log out', 'cookie'];
            var errWords = ['expired', 'invalid', 'incorrect', 'wrong', 'error', 'fail', 'unable', 'try again', 'not valid', 'too many', 'doesn\'t match', 'does not match', 'limit', 'resend'];
            var list = (roots && roots.length) ? roots : [document];
            for (var ri = 0; ri < list.length; ri++) {
              var nodes = [];
              try {
                nodes = Array.from(list[ri].querySelectorAll('[role="alert"], [aria-live="assertive"], [aria-invalid="true"], [class*="error" i], [class*="invalid" i], [data-testid*="error" i], p, span, div, label, strong'));
              } catch(e) {}
              for (var ni = 0; ni < Math.min(nodes.length, 260); ni++) {
                var el = nodes[ni];
                if (!el || !el.isConnected) continue;
                if (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA' || el.tagName === 'SELECT') continue;
                var st = null;
                try { st = window.getComputedStyle(el); } catch(e) {}
                if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.1) continue;
                var rect = el.getBoundingClientRect ? el.getBoundingClientRect() : null;
                if (!rect || rect.width < 8 || rect.height < 8) continue;
                if (el.children && el.children.length > 3) continue;
                if (el.closest && el.closest('nav, footer, a, button, [role="button"]')) continue;
                var txt = (el.innerText || el.textContent || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').trim().toLowerCase();
                if (txt.length < 3 || txt.length > 180) continue;
                var isSafe = safeWords.some(function(sw) { return txt.indexOf(sw) >= 0; });
                if (isSafe) continue;
                var rgb = parseRgb(st.color);
                if (isRedColor(rgb)) return true;
                var roleAlert = el.getAttribute && (el.getAttribute('role') === 'alert' || el.getAttribute('aria-live') === 'assertive');
                if (roleAlert && errWords.some(function(ew) { return txt.indexOf(ew) >= 0; })) return true;
              }
            }
            return false;
          };
        """

        private const val STANDBY_HTML = """
            <!doctype html>
            <html>
            <head>
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <style>
                html, body {
                  margin: 0; padding: 0; height: 100%; width: 100%;
                  background: #070d1a; color: #94a3b8;
                  font-family: -apple-system, BlinkMacSystemFont, sans-serif;
                  display: flex; align-items: center; justify-content: center;
                }
                .card {
                  text-align: center; padding: 20px 24px;
                  border: 1px solid #1e293b; border-radius: 14px;
                  background: #0f172a; max-width: 280px;
                }
                .dot {
                  width: 10px; height: 10px; border-radius: 50%;
                  background: #10b981; display: inline-block; margin-right: 8px;
                }
                .title { color: #f8fafc; font-size: 14px; font-weight: 600; margin-bottom: 6px; }
                .sub { font-size: 12px; line-height: 1.4; }
              </style>
            </head>
            <body>
              <div class="card">
                <div class="title"><span class="dot"></span>Browser Ready</div>
                <div class="sub">Enter password, select 2FA country, and tap Start to begin Meta AI automation.</div>
              </div>
            </body>
            </html>
        """
    }

    private fun activeCookieManager(): CookieManager =
        runCatching { tabProfile?.cookieManager }.getOrNull() ?: CookieManager.getInstance()

    private fun activeWebStorage(): WebStorage =
        runCatching { tabProfile?.webStorage }.getOrNull() ?: WebStorage.getInstance()

    private suspend fun collectSessionCookiesString(): String {
        return withContext(Dispatchers.Main) {
            runCatching {
                val cm = activeCookieManager()
                cm.flush()
                val origins = listOf(
                    "https://www.meta.com",
                    "https://auth.meta.com",
                    "https://accountscenter.meta.com",
                    "https://www.meta.ai",
                    "https://muse.ai",
                    "https://www.facebook.com"
                )
                val headers = origins.mapNotNull { origin ->
                    runCatching { cm.getCookie(origin) }.getOrNull()?.takeIf { it.isNotBlank() }
                }
                mergeCookieHeaders(headers)
            }.getOrDefault("")
        }
    }

    fun isProfileIsolated(): Boolean = multiProfileActive

    fun setGridCompactMode(compact: Boolean) {
        if (isGridCompact == compact) return
        isGridCompact = compact
        val wv = webView ?: return
        if (rendererGone || WebViewLifecycleManager.isDestroyed(wv)) return
        wv.post {
            if (WebViewLifecycleManager.isDestroyed(wv) || rendererGone) return@post
            runCatching {
                WebViewLifecycleManager.applyViewportReset(wv)
                wv.evaluateJavascript(ViewportConfig.VIEWPORT_REASSERT_JS, null)
                wv.requestLayout()
                wv.invalidate()
            }
        }
    }

    private fun applyRendererPriority(wv: WebView, important: Boolean) {
        if (WebViewLifecycleManager.isDestroyed(wv)) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val prio = if (important) {
                    WebView.RENDERER_PRIORITY_IMPORTANT
                } else {
                    WebView.RENDERER_PRIORITY_BOUND
                }
                wv.setRendererPriorityPolicy(prio, false)
            }
        }
    }

    @SuppressLint("RequiresFeature")
    private fun applyDeviceIdentityToSettings(wv: WebView, registerDocumentStart: Boolean) {
        if (WebViewLifecycleManager.isDestroyed(wv)) return
        val (chromeFull, chromeMajor) = getChromeVersions(wv.context)
        runCatching {
            wv.settings.userAgentString = activeDeviceProfile.buildUserAgent(
                chromeVersion = chromeFull,
                browser = activeBrowserProfile
            )
        }
        if (runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST) }.getOrDefault(false)) {
            runCatching {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(wv.settings, emptySet())
            }
        }
        if (runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA) }.getOrDefault(false)) {
            runCatching {
                val includeFormFactors = runCatching {
                    WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA_FORM_FACTORS)
                }.getOrDefault(false)
                val metadata = activeDeviceProfile.buildUserAgentMetadata(
                    chromeFullVersion = chromeFull,
                    chromeMajorVersion = chromeMajor,
                    includeFormFactors = includeFormFactors,
                    browser = activeBrowserProfile
                )
                WebSettingsCompat.setUserAgentMetadata(wv.settings, metadata)
            }
        }
        if (registerDocumentStart &&
            runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)
        ) {
            runCatching {
                stealthScriptHandler?.remove()
                val stealthJs = activeDeviceProfile.buildDocumentStartStealthJs(
                    chromeFullVersion = chromeFull,
                    chromeMajorVersion = chromeMajor,
                    sessionSeed = sessionSeed,
                    browser = activeBrowserProfile,
                    macAddress = activeMacAddress,
                    timezoneId = activeTimezoneId,
                    utcOffsetMinutes = activeUtcOffsetMinutes,
                    deviceId = activeDeviceId,
                    canvasNoiseSeed = activeCanvasNoiseSeed
                )
                val combinedDocStartJs = buildString {
                    append(ViewportConfig.VIEWPORT_LOCK_DOCUMENT_START_JS)
                    append("\n")
                    append(stealthJs)
                }
                stealthScriptHandler = WebViewCompat.addDocumentStartJavaScript(wv, combinedDocStartJs, setOf("*"))
                stealthRegisteredWebView = wv
                documentStartStealthActive = true
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "RequiresFeature")
    fun attachWebView(
        wv: WebView,
        onUrlChanged: (String) -> Unit = {},
        onRendererGone: () -> Unit = {}
    ) {
        val wasRecovering = rendererGone || intentionalRebuildInProgress || (!isStopped && lastTargetUrl.isNotBlank())
        rendererGone = false
        lastMainFrameError = null
        lastMainFrameHttpStatus = 0
        documentStartStealthActive = false
        onRendererGoneCallback = onRendererGone
        tempMailClient.proxyPool.applyWebViewProxyAsync(wv.context)
        deviceRamProfile = TabThreadPool.readDeviceRamProfile(wv.context)
        isLowRamDevice = deviceRamProfile.tier == RamTier.LOW_RAM || deviceRamProfile.isLowMemoryPressure
        val extMgr = extensionManager ?: ExtensionManager.getInstance(wv.context).also { extensionManager = it }

        val baseProfile = profileName?.trim()?.takeIf { it.isNotEmpty() }
        if (baseProfile != null &&
            runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)
        ) {
            runCatching {
                WebViewCompat.setProfile(wv, baseProfile)
                tabProfile = runCatching { WebViewCompat.getProfile(wv) }.getOrNull()
                    ?: ProfileStore.getInstance().getOrCreateProfile(baseProfile)
                activeProfileName = baseProfile
                multiProfileActive = true
            }.onFailure {
                tabProfile = null
                multiProfileActive = false
            }
        } else {
            tabProfile = null
            multiProfileActive = false
        }

        wv.setBackgroundColor(DARK_CANVAS_COLOR)
        WebViewLifecycleManager.configureWebView(
            wv = wv,
            blockHeavyMedia = false,
            useHardwareLayer = !useSoftwareLayerFallback
        )
        wv.onResume()
        wv.resumeTimers()
        applyDeviceIdentityToSettings(wv, registerDocumentStart = stealthRegisteredWebView !== wv)
        runCatching { wv.removeJavascriptInterface("__AT_EXT_BRIDGE__") }
        wv.addJavascriptInterface(
            ExtensionJsBridge(tabNumber - 1, extMgr) { extId, level, msg ->
                android.util.Log.w("ExtensionBridge", "Tab$tabNumber [$extId/$level] $msg")
            },
            "__AT_EXT_BRIDGE__"
        )
        if (runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)) {
            runCatching {
                extensionScriptHandler?.remove()
                extensionRecaptchaScriptHandler?.remove()
                extensionScriptHandler = WebViewCompat.addDocumentStartJavaScript(
                    wv,
                    extMgr.buildDocumentStartScript(),
                    setOf("*")
                )
                extensionRecaptchaScriptHandler = WebViewCompat.addDocumentStartJavaScript(
                    wv,
                    extMgr.buildRecaptchaDocumentStartScript(),
                    setOf("https://*.google.com", "https://*.recaptcha.net")
                )
                extensionRegisteredWebView = wv
            }
        }
        applyRendererPriority(wv, important = !isStopped)
        activeCookieManager().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(wv, true)
        }
        wv.webChromeClient = object : WebChromeClient() {
            override fun onJsBeforeUnload(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                result?.confirm()
                return true
            }

            override fun onJsConfirm(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                result?.confirm()
                return true
            }

            override fun onJsAlert(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                result?.confirm()
                return true
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                val liveUrl = view?.url.orEmpty().lowercase()
                val staleBlank = lastTargetUrl.startsWith("http", ignoreCase = true) &&
                    (liveUrl.isBlank() || liveUrl == "about:blank" || liveUrl.startsWith("https://localhost/"))
                if (staleBlank) return
                lastLoadProgress = newProgress
                if (newProgress in 1..99) {
                    stateDetector.markHeartbeat("progress:$newProgress")
                }
                if (newProgress >= 95) {
                    isPageLoading = false
                } else if (newProgress in 1..85) {
                    isPageLoading = true
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                val wv = webView ?: run {
                    filePathCallback?.onReceiveValue(null)
                    return false
                }
                val acceptImage = fileChooserParams?.acceptTypes?.any {
                    it.isNullOrBlank() || it.contains("image", ignoreCase = true) || it == "*/*"
                } ?: true
                val shouldAutoSupply = autoUploadSelfieArmed || (
                    !isStopped && acceptImage && (
                        currentLoadedUrl.contains("auth.meta.com", ignoreCase = true) ||
                        currentLoadedUrl.contains("checkpoint", ignoreCase = true) ||
                        currentLoadedUrl.contains("meta.com", ignoreCase = true) ||
                        currentLoadedUrl.contains("muse.ai", ignoreCase = true)
                    )
                )
                if (shouldAutoSupply) {
                    val uri = runCatching { getVerificationSelfieUri(wv.context) }.getOrNull()
                    if (uri != null) {
                        autoUploadSelfieArmed = false
                        selfieFileChosenCount++
                        stateDetector.markHeartbeat("selfie_file_chosen:$selfieFileChosenCount")
                        filePathCallback?.onReceiveValue(arrayOf(uri))
                        return true
                    }
                }
                filePathCallback?.onReceiveValue(null)
                return false
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean {
                val mainWv = view ?: return false
                if (WebViewLifecycleManager.isDestroyed(mainWv) || rendererGone) return false
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val openerRef = runCatching { mainWv.url }.getOrNull()
                    ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                    ?: "https://www.meta.ai/"
                val tempWv = runCatching {
                    WebView(mainWv.context).apply {
                        val activeProfName = activeProfileName ?: tabProfile?.name ?: profileName?.trim()?.takeIf { it.isNotEmpty() }
                        if (multiProfileActive && activeProfName != null) {
                            runCatching { WebViewCompat.setProfile(this, activeProfName) }
                        }
                        WebViewLifecycleManager.configureWebView(
                            this,
                            blockHeavyMedia = false,
                            useHardwareLayer = !useSoftwareLayerFallback
                        )
                        applyDeviceIdentityToSettings(this, registerDocumentStart = false)
                        if (runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)) {
                            runCatching {
                                val (chromeFull, chromeMajor) = getChromeVersions(mainWv.context)
                                val stealthJs = activeDeviceProfile.buildDocumentStartStealthJs(
                                    chromeFullVersion = chromeFull,
                                    chromeMajorVersion = chromeMajor,
                                    sessionSeed = sessionSeed,
                                    browser = activeBrowserProfile,
                                    macAddress = activeMacAddress,
                                    timezoneId = activeTimezoneId,
                                    utcOffsetMinutes = activeUtcOffsetMinutes,
                                    deviceId = activeDeviceId,
                                    canvasNoiseSeed = activeCanvasNoiseSeed
                                )
                                WebViewCompat.addDocumentStartJavaScript(this, stealthJs, setOf("*"))
                                WebViewCompat.addDocumentStartJavaScript(this, ViewportConfig.VIEWPORT_LOCK_DOCUMENT_START_JS, setOf("*"))
                            }
                        }
                        activeCookieManager().setAcceptThirdPartyCookies(this, true)
                    }
                }.getOrNull() ?: return false
                val cleanupRunnable = Runnable {
                    WebViewLifecycleManager.destroyWebView(tempWv, emptyList())
                }
                tempWv.webViewClient = object : WebViewClient() {
                    private var redirected = false
                    private fun forward(u: String?) {
                        if (!redirected && !u.isNullOrBlank() && (u.startsWith("http://") || u.startsWith("https://"))) {
                            if (shouldBlockWebViewNav(u)) {
                                val fallbackUrl = resolveBlockedWaterfallRedirectUrl(countBounce = true)
                                if (fallbackUrl != null) {
                                    mainWv.post {
                                        if (!WebViewLifecycleManager.isDestroyed(mainWv) && !rendererGone) {
                                            runCatching { mainWv.loadUrl(fallbackUrl) }
                                        }
                                    }
                                }
                                WebViewLifecycleManager.destroyWebView(tempWv, emptyList())
                                return
                            }
                            redirected = true
                            mainWv.removeCallbacks(cleanupRunnable)
                            mainWv.post {
                                if (!WebViewLifecycleManager.isDestroyed(mainWv) && !rendererGone) {
                                    runCatching { mainWv.loadUrl(u, mapOf("Referer" to openerRef)) }
                                }
                            }
                            WebViewLifecycleManager.destroyWebView(tempWv, emptyList())
                        }
                    }

                    override fun shouldOverrideUrlLoading(v: WebView?, req: WebResourceRequest?): Boolean {
                        forward(req?.url?.toString())
                        return true
                    }

                    override fun onPageStarted(v: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                        forward(url)
                    }

                    override fun onReceivedHttpAuthRequest(
                        v: WebView?,
                        handler: android.webkit.HttpAuthHandler?,
                        host: String?,
                        realm: String?
                    ) {
                        if (!handleProxyHttpAuthRequest(v, handler, host)) {
                            super.onReceivedHttpAuthRequest(v, handler, host, realm)
                        }
                    }

                    override fun onRenderProcessGone(
                        v: WebView?,
                        detail: RenderProcessGoneDetail?
                    ): Boolean {
                        mainWv.removeCallbacks(cleanupRunnable)
                        WebViewLifecycleManager.destroyWebView(v, emptyList(), rendererAlreadyGone = true)
                        return true
                    }
                }
                mainWv.postDelayed(cleanupRunnable, 10_000L)
                transport.webView = tempWv
                resultMsg.sendToTarget()
                return true
            }
        }
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                return extensionManager?.interceptRequest(request)
                    ?: super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val reqUrl = request?.url?.toString().orEmpty()
                val scheme = request?.url?.scheme?.lowercase() ?: return false
                if (scheme != "http" && scheme != "https") return true
                val captchaLockHolding = captchaNavigationLockActive && (!isExtensionRecaptchaSolved() || !captchaConfirmButtonSubmitted)
                if (request?.isForMainFrame == true && captchaLockHolding) {
                    return shouldBlockNavigationUnderCaptchaLock(
                        lockActive = true,
                        targetUrl = reqUrl,
                        lockedPageUrl = captchaLockedUrl,
                        captchaSolved = isExtensionRecaptchaSolved() && captchaConfirmButtonSubmitted
                    )
                }
                if (request?.isForMainFrame == true && shouldBlockWebViewNav(reqUrl)) {
                    val redirectSafeUrl = resolveBlockedWaterfallRedirectUrl(countBounce = true)
                    if (redirectSafeUrl != null && view != null && !WebViewLifecycleManager.isDestroyed(view)) {
                        val curNow = currentLoadedUrl.lowercase()
                        if (!curNow.startsWith(redirectSafeUrl.lowercase())) {
                            view.post {
                                if (!WebViewLifecycleManager.isDestroyed(view) && !rendererGone) {
                                    runCatching { view.loadUrl(redirectSafeUrl) }
                                }
                            }
                        }
                    }
                    return true
                }
                if (request?.isForMainFrame == true &&
                    shouldBlockReturnToMetaAi(hasCompletedMuseOtpInCycle || currentCycleWaitlistHandled) &&
                    isMetaAiDestinationUrl(reqUrl)
                ) {
                    val safeRedirect = resolveBlockedWaterfallRedirectUrl(countBounce = true)
                    if (safeRedirect != null && view != null && !WebViewLifecycleManager.isDestroyed(view)) {
                        val curNow = currentLoadedUrl.lowercase()
                        if (!curNow.startsWith(safeRedirect.lowercase())) {
                            view.post {
                                if (!WebViewLifecycleManager.isDestroyed(view) && !rendererGone) {
                                    runCatching { view.loadUrl(safeRedirect) }
                                }
                            }
                        }
                    }
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                if (view == null || WebViewLifecycleManager.isDestroyed(view)) return
                val lowerUrl = url.orEmpty().lowercase()
                val captchaLockHolding = captchaNavigationLockActive && (!isExtensionRecaptchaSolved() || !captchaConfirmButtonSubmitted)
                if (!captchaLockHolding &&
                    lowerUrl.startsWith("http") &&
                    !lowerUrl.contains("recaptcha") &&
                    !isSameCaptchaPage(lowerUrl, lastCaptchaCheckboxClickUrl) &&
                    !isSameCaptchaPage(lowerUrl, lastCaptchaChallengeSeenUrl)
                ) {
                    lastCaptchaCheckboxClickUrl = ""
                    lastCaptchaCheckboxClickAtMs = 0L
                    lastCaptchaChallengeSeenUrl = ""
                    extensionManager?.clearTabRecaptchaState(tabNumber - 1)
                }
                if (!captchaLockHolding && shouldBlockWebViewNav(url.orEmpty())) {
                    val safeRedirect = resolveBlockedWaterfallRedirectUrl(countBounce = true) ?: return
                    view.post {
                        if (!WebViewLifecycleManager.isDestroyed(view) && !rendererGone) {
                            runCatching {
                                view.stopLoading()
                                view.loadUrl(safeRedirect)
                            }
                        }
                    }
                    return
                }
                val staleBlankDuringHttp = lastTargetUrl.startsWith("http", ignoreCase = true) &&
                    (lowerUrl.isBlank() || lowerUrl == "about:blank" || lowerUrl.startsWith("https://localhost/"))
                if (staleBlankDuringHttp) {
                    view.setBackgroundColor(DARK_CANVAS_COLOR)
                    return
                }
                isPageLoading = true
                lastLoadProgress = 10
                lastMainFrameError = null
                lastMainFrameHttpStatus = 0
                stateDetector.markHeartbeat("page_start:${url.orEmpty()}")
                if (!documentStartStealthActive) {
                    runCatching {
                        val (chromeFull, chromeMajor) = getChromeVersions(view.context)
                        view.evaluateJavascript(ViewportConfig.VIEWPORT_LOCK_DOCUMENT_START_JS, null)
                        view.evaluateJavascript(
                            activeDeviceProfile.buildDocumentStartStealthJs(
                                chromeFullVersion = chromeFull,
                                chromeMajorVersion = chromeMajor,
                                sessionSeed = sessionSeed,
                                browser = activeBrowserProfile,
                                macAddress = activeMacAddress,
                                timezoneId = activeTimezoneId,
                                utcOffsetMinutes = activeUtcOffsetMinutes,
                                deviceId = activeDeviceId,
                                canvasNoiseSeed = activeCanvasNoiseSeed
                            ),
                            null
                        )
                    }
                }
                if (!url.isNullOrBlank()) {
                    if (lowerUrl == "about:blank" || lowerUrl.startsWith("https://localhost/") || (lowerUrl.contains("meta.ai") && !lowerUrl.contains("auth.meta.com"))) {
                        view.setBackgroundColor(DARK_CANVAS_COLOR)
                    }
                    val displayUrl = if (url.startsWith("https://localhost/")) "about:blank" else url
                    currentLoadedUrl = displayUrl
                    onUrlChanged(displayUrl)
                }
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                if (view == null || WebViewLifecycleManager.isDestroyed(view)) return
                if (!url.isNullOrBlank()) {
                    val lowerU = url.lowercase()
                    if (lastTargetUrl.startsWith("http", ignoreCase = true) &&
                        (lowerU == "about:blank" || lowerU.startsWith("https://localhost/"))
                    ) {
                        view.setBackgroundColor(DARK_CANVAS_COLOR)
                        return
                    }
                    runCatching {
                        WebViewLifecycleManager.applyViewportReset(view)
                        view.evaluateJavascript(ViewportConfig.VIEWPORT_LOCK_DOCUMENT_START_JS, null)
                        view.evaluateJavascript(ViewportConfig.VIEWPORT_REASSERT_JS, null)
                    }
                    val keepDark = lowerU == "about:blank" ||
                        lowerU.startsWith("https://localhost/") ||
                        (lowerU.contains("meta.ai") && !lowerU.contains("auth.meta.com"))
                    view.setBackgroundColor(if (keepDark) DARK_CANVAS_COLOR else Color.WHITE)
                    val displayUrl = if (url.startsWith("https://localhost/")) "about:blank" else url
                    currentLoadedUrl = displayUrl
                    onUrlChanged(displayUrl)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (view == null || WebViewLifecycleManager.isDestroyed(view)) return
                val lowerU = url.orEmpty().lowercase()
                if (lastTargetUrl.startsWith("http", ignoreCase = true) &&
                    (lowerU.isBlank() || lowerU == "about:blank" || lowerU.startsWith("https://localhost/"))
                ) {
                    view.setBackgroundColor(DARK_CANVAS_COLOR)
                    return
                }
                isPageLoading = false
                lastLoadProgress = 100
                if (lowerU.startsWith("http")) {
                    consecutiveRendererCrashes = 0
                }
                stateDetector.markHeartbeat("page_finish:${url.orEmpty()}")
                runCatching {
                    WebViewLifecycleManager.applyViewportReset(view)
                    view.evaluateJavascript(ViewportConfig.VIEWPORT_LOCK_DOCUMENT_START_JS, null)
                    view.evaluateJavascript(ViewportConfig.VIEWPORT_REASSERT_JS, null)
                }
                if (!documentStartStealthActive) {
                    runCatching {
                        val (chromeFull, chromeMajor) = getChromeVersions(view.context)
                        view.evaluateJavascript(
                            activeDeviceProfile.buildDocumentStartStealthJs(
                                chromeFullVersion = chromeFull,
                                chromeMajorVersion = chromeMajor,
                                sessionSeed = sessionSeed,
                                browser = activeBrowserProfile,
                                macAddress = activeMacAddress,
                                timezoneId = activeTimezoneId,
                                utcOffsetMinutes = activeUtcOffsetMinutes,
                                deviceId = activeDeviceId,
                                canvasNoiseSeed = activeCanvasNoiseSeed
                            ),
                            null
                        )
                    }
                }
                if (!url.isNullOrBlank()) {
                    val keepDark = lowerU == "about:blank" ||
                        lowerU.startsWith("https://localhost/") ||
                        (lowerU.contains("meta.ai") && !lowerU.contains("auth.meta.com"))
                    view.setBackgroundColor(if (keepDark) DARK_CANVAS_COLOR else Color.WHITE)
                    val displayUrl = if (url.startsWith("https://localhost/")) "about:blank" else url
                    currentLoadedUrl = displayUrl
                    onUrlChanged(displayUrl)
                }
            }

            override fun onReceivedHttpAuthRequest(
                view: WebView?,
                handler: android.webkit.HttpAuthHandler?,
                host: String?,
                realm: String?
            ) {
                if (!handleProxyHttpAuthRequest(view, handler, host)) {
                    super.onReceivedHttpAuthRequest(view, handler, host, realm)
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    lastMainFrameError = error?.description?.toString() ?: "Page load error"
                    isPageLoading = false
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                if (request?.isForMainFrame == true) {
                    val code = errorResponse?.statusCode ?: 0
                    if (code >= 400) {
                        lastMainFrameHttpStatus = code
                    }
                }
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                isPageLoading = false
                rendererGone = true
                consecutiveRendererCrashes = (consecutiveRendererCrashes + 1).coerceAtMost(6)
                if (detail?.didCrash() == true && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    useSoftwareLayerFallback = consecutiveRendererCrashes >= 2
                }
                if (webView === view) {
                    webView = null
                }
                if (stealthRegisteredWebView === view) {
                    stealthRegisteredWebView = null
                    stealthScriptHandler = null
                    documentStartStealthActive = false
                }
                if (extensionRegisteredWebView === view) {
                    extensionRegisteredWebView = null
                    extensionScriptHandler = null
                    extensionRecaptchaScriptHandler = null
                }
                WebViewLifecycleManager.destroyWebView(view, rendererAlreadyGone = true)
                val now = System.currentTimeMillis()
                if (now - lastRendererRecoveryAtMs >= 3_000L) {
                    lastRendererRecoveryAtMs = now
                    val staggerMs = ((tabNumber - 1).coerceIn(0, 3) * 280L) +
                        ((consecutiveRendererCrashes - 1).coerceIn(0, 4) * 350L)
                    pendingRecoveryRunnable?.let { mainHandler.removeCallbacks(it) }
                    if (staggerMs <= 0L) {
                        onRendererGoneCallback?.invoke()
                    } else {
                        val cb = Runnable {
                            pendingRecoveryRunnable = null
                            onRendererGoneCallback?.invoke()
                        }
                        pendingRecoveryRunnable = cb
                        mainHandler.postDelayed(cb, staggerMs)
                    }
                }
                return true
            }
        }
        webView = wv
        if (!wasRecovering && (wv.url.isNullOrBlank() || wv.url == "about:blank")) {
            val tabOffsetMs = ((profileName?.lastOrNull()?.digitToIntOrNull() ?: 1) - 1).coerceIn(0, 3) * 120L
            wv.postDelayed({
                if (webView === wv && isStopped && !rendererGone && (wv.url.isNullOrBlank() || wv.url == "about:blank")) {
                    runCatching {
                        wv.loadDataWithBaseURL("https://localhost/", STANDBY_HTML, "text/html", "utf-8", null)
                    }
                }
            }, tabOffsetMs)
        }
    }

    @SuppressLint("RequiresFeature")
    fun refreshExtensionScripts() {
        val wv = webView ?: return
        if (rendererGone || WebViewLifecycleManager.isDestroyed(wv)) return
        val extMgr = extensionManager ?: ExtensionManager.getInstance(wv.context).also { extensionManager = it }
        wv.post {
            if (!isUsableWebView(wv)) return@post
            if (runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) }.getOrDefault(false)) {
                runCatching {
                    extensionScriptHandler?.remove()
                    extensionRecaptchaScriptHandler?.remove()
                    extensionScriptHandler = WebViewCompat.addDocumentStartJavaScript(
                        wv,
                        extMgr.buildDocumentStartScript(),
                        setOf("*")
                    )
                    extensionRecaptchaScriptHandler = WebViewCompat.addDocumentStartJavaScript(
                        wv,
                        extMgr.buildRecaptchaDocumentStartScript(),
                        setOf("https://*.google.com", "https://*.recaptcha.net")
                    )
                    extensionRegisteredWebView = wv
                }
            }
        }
    }

    fun detachWebView(wv: WebView) {
        pendingRecoveryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRecoveryRunnable = null
        runCatching { wv.handler?.removeCallbacksAndMessages(null) }
        if (webView === wv) {
            webView = null
        }
        if (stealthRegisteredWebView === wv) {
            runCatching { stealthScriptHandler?.remove() }
            stealthScriptHandler = null
            stealthRegisteredWebView = null
            documentStartStealthActive = false
        }
        if (extensionRegisteredWebView === wv) {
            runCatching { extensionScriptHandler?.remove() }
            runCatching { extensionRecaptchaScriptHandler?.remove() }
            extensionScriptHandler = null
            extensionRecaptchaScriptHandler = null
            extensionRegisteredWebView = null
        }
    }

    fun requestStop() {
        isStopped = true
        watchdogForceResetReason = null
        pendingRecoveryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRecoveryRunnable = null
        webView?.let { wv ->
            TabThreadPool.runOnUiThread {
                if (!WebViewLifecycleManager.isDestroyed(wv)) {
                    runCatching {
                        wv.stopLoading()
                        applyRendererPriority(wv, important = false)
                    }
                }
            }
        }
    }

    fun dispose() {
        requestStop()
        onRendererGoneCallback = null
        mainHandler.removeCallbacksAndMessages(null)
        val wv = webView
        if (wv != null) {
            detachWebView(wv)
            WebViewLifecycleManager.destroyWebView(wv)
        }
    }

    private fun checkNotStopped() {
        if (isStopped) throw CancellationException("Aborted")
        val watchdogReason = watchdogForceResetReason
        if (watchdogReason != null) {
            watchdogForceResetReason = null
            throw WatchdogTimeoutResetException(watchdogReason)
        }
    }

    private fun computeEngineDelayMs(baseMs: Long): Long =
        TabThreadPool.computeDynamicDelay(
            baseMs = baseMs,
            ramProfile = deviceRamProfile,
            activeTabCount = activeRunningTabsCount.get().coerceAtLeast(1),
            lastNavMs = lastNavDurationMs
        )

    private suspend fun waitTick(ms: Long, adaptive: Boolean = true) {
        val effectiveMs = if (adaptive) {
            computeEngineDelayMs(ms)
        } else {
            ms.coerceAtLeast(0L)
        }
        val end = System.currentTimeMillis() + effectiveMs
        while (System.currentTimeMillis() < end) {
            checkNotStopped()
            val rem = end - System.currentTimeMillis()
            delay(rem.coerceAtMost(120L).coerceAtLeast(1L))
        }
    }

    private suspend fun awaitMountedWebView(timeoutMs: Long = 7_500L): WebView {
        val deadline = System.currentTimeMillis() + timeoutMs
        var waitedForRecovery = false
        var triggeredLazyRebuild = false
        while (System.currentTimeMillis() < deadline) {
            checkNotStopped()
            val wv = webView
            if (!intentionalRebuildInProgress && isUsableWebView(wv)) {
                if (waitedForRecovery) {
                    throw RendererRecoveredException("WebView reattached cleanly")
                }
                return wv!!
            }
            if (!intentionalRebuildInProgress) {
                waitedForRecovery = true
                if ((wv == null || rendererGone || WebViewLifecycleManager.isDestroyed(wv)) && !triggeredLazyRebuild) {
                    triggeredLazyRebuild = true
                    lastRendererRecoveryAtMs = System.currentTimeMillis()
                    onRequestWebViewRebuild?.let { cb ->
                        withContext(Dispatchers.Main) { cb.invoke() }
                    }
                }
            }
            delay(80L)
        }
        throw IllegalStateException("WebView is not mounted")
    }

    private suspend fun getWebViewUrl(): String {
        val wv = runCatching { awaitMountedWebView(4_000L) }.getOrNull() ?: webView
        return withContext(Dispatchers.Main) {
            if (wv != null && !WebViewLifecycleManager.isDestroyed(wv)) {
                runCatching { wv.url }.getOrNull() ?: currentLoadedUrl
            } else {
                currentLoadedUrl
            }
        }
    }

    private suspend fun evalJs(script: String, timeoutMs: Long = 6_000L): String {
        for (attempt in 0..1) {
            val wv = awaitMountedWebView(7_500L)
            val result = withContext(Dispatchers.Main) {
                if (!isUsableWebView(wv)) return@withContext null
                withTimeoutOrNull(timeoutMs) {
                    suspendCancellableCoroutine<String> { cont ->
                        runCatching {
                            wv.evaluateJavascript(script) { raw ->
                                if (cont.isActive) {
                                    cont.resume(raw ?: "null")
                                }
                            }
                        }.onFailure {
                            if (cont.isActive) cont.resume("null")
                        }
                    }
                }
            }
            if (result != null) {
                if (result != "null") {
                    stateDetector.markHeartbeat()
                }
                return result
            }
            if (attempt == 0 && !isUsableWebView(wv)) {
                delay(150L)
                continue
            }
        }
        return "null"
    }

    private suspend fun evalJsJson(script: String): JSONObject? {
        val raw = evalJs(script).trim()
        if (raw == "null" || raw.isEmpty()) return null
        return try {
            if (raw.startsWith("\"")) {
                val unwrapped = org.json.JSONTokener(raw).nextValue().toString()
                JSONObject(unwrapped)
            } else {
                JSONObject(raw)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun evalJsString(script: String): String? {
        val raw = evalJs(script).trim()
        if (raw == "null" || raw.isEmpty()) return null
        return try {
            org.json.JSONTokener(raw).nextValue().toString()
        } catch (_: Throwable) {
            raw.trim('"')
        }
    }

    private suspend fun rotateDeviceInPlace(
        onLog: (String, Boolean) -> Unit,
        rotateBrowser: Boolean = true,
        rebuildWebView: Boolean = false,
        rotateProxy: Boolean = false
    ) {
        checkNotStopped()
        val tabIdx = tabNumber - 1
        deviceRotationCount++
        if (rotateBrowser) {
            browserRotationCount++
        }
        val rotatedProxy = if (rotateProxy && tempMailClient.proxyPool.isEnabled) {
            tempMailClient.proxyPool.rotateTabProxy(tabIdx, cooldownMs = 90_000L)
        } else {
            tempMailClient.proxyPool.currentTabProxy(tabIdx)
        }
        val freshBundle = DeviceProfileCatalog.allocateFreshFingerprint(
            tabIndex = tabIdx,
            rotationHint = deviceRotationCount + browserRotationCount,
            previousBundle = activeFingerprint
        )
        applyFingerprintBundle(freshBundle)
        fingerprintConsumedInAttempt = false
        val curWv = webView
        val syncContext = curWv?.context
        if (syncContext != null) {
            tempMailClient.proxyPool.syncWebViewProxyForTab(syncContext, tabIdx, forceReapply = rotateProxy)
        }
        val label = currentDeviceLabel()
        val rebuildCb = if (rebuildWebView) onRequestWebViewRebuild else null
        if (rebuildCb != null) {
            intentionalRebuildInProgress = true
            try {
                withContext(Dispatchers.Main) {
                    rebuildCb.invoke()
                }
                val deadline = System.currentTimeMillis() + 4_500L
                while (System.currentTimeMillis() < deadline && !isStopped) {
                    val mounted = webView
                    if (mounted != null && mounted !== curWv && !rendererGone) break
                    delay(45L)
                }
            } finally {
                intentionalRebuildInProgress = false
            }
            refreshExtensionScripts()
        } else if (isUsableWebView(curWv) && curWv != null) {
            withContext(Dispatchers.Main) {
                if (!isUsableWebView(curWv)) return@withContext
                runCatching {
                    WebViewLifecycleManager.configureWebView(
                        wv = curWv,
                        blockHeavyMedia = false,
                        useHardwareLayer = !useSoftwareLayerFallback
                    )
                    applyDeviceIdentityToSettings(curWv, registerDocumentStart = true)
                    curWv.onResume()
                    curWv.resumeTimers()
                    curWv.invalidate()
                }
            }
            refreshExtensionScripts()
        }
        val proxyNote = if (rotatedProxy != null && rotateProxy) " & proxy (${rotatedProxy.label})" else ""
        onLog("Switched Tab $tabNumber fresh fingerprint$proxyNote: [$label].", false)
    }

    private suspend fun acquireMetaEntrySlot(afterAccessDenied: Boolean, denialStreak: Int = 0) {
        checkNotStopped()
        val waitMs = metaEntryMutex.withLock {
            val now = System.currentTimeMillis()
            val recentGlobalDenial = (now - lastGlobalAccessDeniedAtMs) < 25_000L
            val requiredGapMs = when {
                afterAccessDenied && denialStreak <= 1 -> 260L
                afterAccessDenied || recentGlobalDenial ->
                    1_400L + ((denialStreak - 1).coerceIn(0, 4) * 700L)
                else -> 420L
            }
            val scheduledAt = if (lastMetaEntryAtMs > 0L) {
                maxOf(now, lastMetaEntryAtMs + requiredGapMs + Random.nextLong(50L, 120L))
            } else {
                now
            }
            lastMetaEntryAtMs = scheduledAt
            (scheduledAt - now).coerceAtLeast(0L)
        }
        if (waitMs > 0L) {
            waitTick(waitMs)
        }
    }

    suspend fun wipeSessionAndCookies(
        loadStandbyAfterWipe: Boolean = true,
        forceCookieWipe: Boolean = false,
        log: (String) -> Unit = {}
    ) {
        withTimeoutOrNull(450L) {
            runCatching {
                evalJs(
                    """
                    (function() {
                      try { window.onbeforeunload = null; } catch(e) {}
                      try { localStorage.clear(); sessionStorage.clear(); } catch(e) {}
                      try {
                        if (typeof caches !== 'undefined') caches.keys().then(function(ks) { ks.forEach(function(k) { caches.delete(k); }); });
                        if (typeof indexedDB !== 'undefined' && indexedDB.databases) {
                          indexedDB.databases().then(function(dbs) { dbs.forEach(function(d) { if (d && d.name) indexedDB.deleteDatabase(d.name); }); });
                        }
                        if (navigator && navigator.serviceWorker && navigator.serviceWorker.getRegistrations) {
                          navigator.serviceWorker.getRegistrations().then(function(regs) { regs.forEach(function(r) { r.unregister(); }); });
                        }
                        if (navigator && navigator.credentials && navigator.credentials.preventSilentAccess) {
                          navigator.credentials.preventSilentAccess();
                        }
                      } catch(e) {}
                      return true;
                    })();
                    """.trimIndent()
                )
            }
        }
        // Unload active external origin onto dark canvas BEFORE clearing cookies so Meta/auth scripts cannot re-write flagged cookies
        currentLoadedUrl = ""
        lastTargetUrl = ""
        withContext(Dispatchers.Main) {
            webView?.takeIf { !WebViewLifecycleManager.isDestroyed(it) && !rendererGone }?.let { wv ->
                runCatching { wv.stopLoading() }
                runCatching { wv.setBackgroundColor(DARK_CANVAS_COLOR) }
                val liveWUrl = runCatching { wv.url.orEmpty() }.getOrDefault("")
                if (liveWUrl.isNotBlank() && liveWUrl != "about:blank" && !liveWUrl.startsWith("https://localhost/")) {
                    runCatching { wv.loadUrl("about:blank") }
                }
                runCatching { wv.onResume() }
            }
            isPageLoading = false
            lastLoadProgress = 0
            lastMainFrameError = null
            lastMainFrameHttpStatus = 0
        }
        stateDetector.reset()
        extensionManager?.clearTabKvState(tabNumber - 1)

        val canWipeCookies = multiProfileActive || forceCookieWipe || allowSharedCookieWipe()
        var clearedSharedOrIsolatedCookies = false

        val doCookieClear: suspend () -> Unit = {
            withContext(Dispatchers.Main) {
                val cm = activeCookieManager()
                if (canWipeCookies) {
                    clearedSharedOrIsolatedCookies = true
                    runCatching { cm.removeSessionCookies(null) }
                    withTimeoutOrNull(1_600L) {
                        suspendCancellableCoroutine<Unit> { cont ->
                            runCatching {
                                cm.removeAllCookies {
                                    runCatching { cm.flush() }
                                    if (cont.isActive) cont.resume(Unit)
                                }
                            }.onFailure {
                                if (cont.isActive) cont.resume(Unit)
                            }
                        }
                    }
                    val metaDomains = listOf(
                        "https://www.meta.ai",
                        "https://meta.ai",
                        "https://auth.meta.com",
                        "https://www.meta.com",
                        "https://accountscenter.meta.com",
                        "https://www.facebook.com"
                    )
                    val hasResidualCookies = metaDomains.any { d ->
                        !runCatching { cm.getCookie(d) }.getOrNull().isNullOrBlank()
                    }
                    if (hasResidualCookies) {
                        val rootDomainAttrs = listOf(
                            "Path=/",
                            "Domain=.meta.com; Path=/",
                            "Domain=.meta.ai; Path=/",
                            "Domain=.facebook.com; Path=/"
                        )
                        for (domainUrl in metaDomains) {
                            val cookieHeader = runCatching { cm.getCookie(domainUrl) }.getOrNull().orEmpty()
                            if (cookieHeader.isNotBlank()) {
                                cookieHeader.split(";").forEach { pair ->
                                    val name = pair.substringBefore("=").trim()
                                    if (name.isNotEmpty()) {
                                        for (attr in rootDomainAttrs) {
                                            runCatching {
                                                cm.setCookie(domainUrl, "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; $attr")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    runCatching { activeWebStorage().deleteAllData() }
                }
                runCatching {
                    cm.setAcceptCookie(true)
                    webView?.takeIf { !WebViewLifecycleManager.isDestroyed(it) }?.let { cm.setAcceptThirdPartyCookies(it, true) }
                    cm.flush()
                }
                webView?.takeIf { !WebViewLifecycleManager.isDestroyed(it) && !rendererGone }?.let { wv ->
                    runCatching { WebViewDatabase.getInstance(wv.context).clearHttpAuthUsernamePassword() }
                    runCatching { wv.clearFormData() }
                    runCatching { wv.clearHistory() }
                    if (clearedSharedOrIsolatedCookies || forceCookieWipe) {
                        runCatching { wv.clearCache(true) }
                    }
                    if (loadStandbyAfterWipe) {
                        runCatching {
                            wv.loadDataWithBaseURL("https://localhost/", STANDBY_HTML, "text/html", "utf-8", null)
                        }
                    }
                }
            }
        }

        if (multiProfileActive) {
            doCookieClear()
        } else {
            sharedCookieWipeMutex.withLock {
                doCookieClear()
            }
        }

        delay(25)
        if (clearedSharedOrIsolatedCookies) {
            log("Cleared this tab's cookies, WebStorage, cache, and DOM storage.")
        } else {
            log("Cleared this tab's DOM storage, cache, and history (shared cookie jar preserved while other tab runs).")
        }
    }

    private fun isDeviceNetworkOnline(context: Context): Boolean {
        return runCatching {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return true
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
        }.getOrDefault(true)
    }

    private suspend fun waitForNetworkIfOffline(
        onLog: ((String, Boolean) -> Unit)? = null,
        maxWaitMs: Long = 45_000L
    ): Boolean {
        val ctx = webView?.context ?: return false
        if (isDeviceNetworkOnline(ctx)) return false
        onLog?.invoke("Network disconnected — waiting for internet connection...", true)
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            checkNotStopped()
            if (isDeviceNetworkOnline(ctx)) {
                onLog?.invoke("Network reconnected — resuming automation.", false)
                waitTick(350L)
                return true
            }
            waitTick(600L)
        }
        return false
    }

    private suspend fun recoverFromNetworkErrorIfNeeded(
        onLog: ((String, Boolean) -> Unit)? = null
    ): Boolean {
        val wvCtx = webView?.context
        val offlineWaited = if (wvCtx != null && !isDeviceNetworkOnline(wvCtx)) {
            waitForNetworkIfOffline(onLog)
        } else {
            false
        }

        val netCheck = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              var b = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
              var isChromeErr = u.startsWith('chrome-error://') ||
                b.includes('webpage not available') ||
                b.includes("this site can't be reached") ||
                b.includes('net::err_') ||
                b.includes('err_internet_disconnected') ||
                b.includes('err_name_not_resolved') ||
                b.includes('err_connection_timed_out') ||
                b.includes('err_connection_reset') ||
                b.includes('err_connection_closed') ||
                b.includes('err_ssl_protocol_error');
              var isBlank = !u.startsWith('https://localhost/') && u !== 'about:blank' &&
                document.readyState === 'complete' && b.trim().length === 0 &&
                !document.querySelector('button, input, a, textarea, [role="button"]');
              return JSON.stringify({ isChromeErr: isChromeErr, isBlank: isBlank, url: u });
            })();
            """.trimIndent()
        )
        val hasHttpErr = lastMainFrameHttpStatus >= 500
        val hasLoadErr = lastMainFrameError != null
        val isChromeErr = netCheck?.optBoolean("isChromeErr") == true
        var isBlank = netCheck?.optBoolean("isBlank") == true
        if (isBlank && !isChromeErr && !hasLoadErr && !hasHttpErr) {
            // Give slow 4G JS bundles time to hydrate before deciding the viewport is blank
            waitForLoadingToFinish(3_500L)
            val recheck = evalJsJson(
                """
                (function() {
                  var b = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').trim();
                  var hasDom = !!document.querySelector('button, input, a, textarea, select, iframe, img, svg, [role="button"]');
                  return JSON.stringify({ isBlank: b.length === 0 && !hasDom && document.readyState === 'complete' });
                })();
                """.trimIndent()
            )
            isBlank = recheck?.optBoolean("isBlank") == true
        }

        if (offlineWaited || hasLoadErr || hasHttpErr || isChromeErr || isBlank) {
            val isProxyFailure = tempMailClient.proxyPool.isEnabled && (
                lastMainFrameHttpStatus == 407 ||
                    (lastMainFrameError?.contains("PROXY", ignoreCase = true) == true) ||
                    (lastMainFrameError?.contains("TUNNEL", ignoreCase = true) == true) ||
                    isChromeErr
                )
            if (isProxyFailure) {
                val tabIdx = tabNumber - 1
                val nextProxy = tempMailClient.proxyPool.rotateTabProxy(tabIdx, cooldownMs = 75_000L)
                wvCtx?.let { tempMailClient.proxyPool.syncWebViewProxyForTab(it, tabIdx, forceReapply = true) }
                onLog?.invoke(
                    "Tab $tabNumber proxy connection issue (${lastMainFrameError ?: "HTTP $lastMainFrameHttpStatus"}) — rotated proxy to ${nextProxy?.label ?: "Direct"}...",
                    true
                )
            }
            val domUrl = netCheck?.optString("url", "")?.takeIf {
                it.startsWith("http") && !it.startsWith("https://localhost/") && !it.startsWith("chrome-error://")
            }
            val liveUrl = currentLoadedUrl.takeIf {
                it.startsWith("http") && !it.startsWith("https://localhost/") && !it.startsWith("chrome-error://")
            }
            val targetUrl = domUrl ?: liveUrl ?: lastTargetUrl.takeIf { it.startsWith("http") }
            if (targetUrl != null) {
                if (!isProxyFailure) {
                    onLog?.invoke("Detected network/page load issue — reloading current page...", true)
                }
                navigateAndWait(targetUrl, 320L)
                return true
            }
        }
        return false
    }

    private suspend fun reloadCurrentWebViewAndWait(
        onLog: ((String, Boolean) -> Unit)? = null,
        settleMs: Long = 180L
    ) {
        val wv = webView ?: return
        onLog?.invoke("Page stalled on Redirecting... — auto-refreshing current tab...", false)
        withContext(Dispatchers.Main) {
            if (!isUsableWebView(wv)) return@withContext
            isPageLoading = true
            lastLoadProgress = 10
            lastMainFrameError = null
            lastMainFrameHttpStatus = 0
            runCatching {
                wv.stopLoading()
                wv.onResume()
                wv.evaluateJavascript("try{window.onbeforeunload=null;window.onunload=null;}catch(e){}", null)
                wv.reload()
            }
        }
        delay(110L)
        waitForLoadingToFinish(3_500L)
        if (settleMs > 0L) waitTick(settleMs)
    }

    private suspend fun waitForLoadingToFinish(maxWaitMs: Long = 5_500L) {
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            checkNotStopped()
            val state = evalJsJson(
                """
                (function() {
                  var bodyTxt = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
                  if (bodyTxt.includes('you are not allowed to access this page at this time') ||
                      bodyTxt.includes('not allowed to access this page') ||
                      bodyTxt.includes("you don't have permission to access") ||
                      (bodyTxt.includes('access denied') && bodyTxt.length < 320)) {
                    return JSON.stringify({ accessDenied: true });
                  }
                  var rs = document.readyState || '';
                  var pb = document.querySelectorAll('[role="progressbar"], [aria-busy="true"], [data-visualcompletion="loading-state"], svg[aria-label*="Loading" i]');
                  var activeSpinner = false;
                  for (var i = 0; i < pb.length; i++) {
                    var r = pb[i].getBoundingClientRect();
                    if (r && r.width >= 8 && r.height >= 8) { activeSpinner = true; break; }
                  }
                  var hasControls = !!document.querySelector('a[href], button:not([disabled]), input:not([disabled]), textarea:not([disabled]), [role="button"]:not([aria-disabled="true"])');
                  return JSON.stringify({
                    accessDenied: false,
                    readyComplete: rs === 'complete',
                    loading: rs === 'loading',
                    spinner: activeSpinner,
                    hasControls: hasControls,
                    hasText: bodyTxt.length > 20
                  });
                })();
                """.trimIndent()
            )
            if (state?.optBoolean("accessDenied") == true) {
                throw AccessDeniedResetException("You are not allowed to access this page at this time")
            }
            val readyComplete = state?.optBoolean("readyComplete") == true
            val loadingDom = state?.optBoolean("loading") == true
            val spinner = state?.optBoolean("spinner") == true
            val hasControls = state?.optBoolean("hasControls") == true
            val hasText = state?.optBoolean("hasText") == true
            if (readyComplete && !spinner && (hasControls || (hasText && lastLoadProgress >= 85))) {
                isPageLoading = false
                return
            }
            if (!isPageLoading && !loadingDom && !spinner && (hasControls || hasText)) {
                return
            }
            delay(45L)
        }
    }

    private suspend fun navigateAndWait(
        url: String,
        settleMs: Long = 70L,
        extraHeaders: Map<String, String> = emptyMap()
    ): String {
        checkNotStopped()
        if (captchaNavigationLockActive &&
            (!isExtensionRecaptchaSolved() || !captchaConfirmButtonSubmitted) &&
            shouldBlockNavigationUnderCaptchaLock(
                lockActive = true,
                targetUrl = url,
                lockedPageUrl = captchaLockedUrl,
                captchaSolved = isExtensionRecaptchaSolved() && captchaConfirmButtonSubmitted
            )
        ) {
            return getWebViewUrl()
        }
        if (shouldBlockWebViewNav(url)) {
            val safeTarget = resolveBlockedWaterfallRedirectUrl(countBounce = false) ?: return getWebViewUrl()
            if (!getWebViewUrl().lowercase().startsWith(safeTarget.lowercase())) {
                return navigateAndWait(safeTarget, settleMs, extraHeaders)
            }
            return getWebViewUrl()
        }
        lastTargetUrl = url
        waitForNetworkIfOffline(null)
        val wv = awaitMountedWebView(7_500L)
        val parsed = runCatching { android.net.Uri.parse(url) }.getOrNull()
        val targetHost = parsed?.host?.lowercase().orEmpty().removePrefix("www.")
        val targetPathSeg = parsed?.path?.trim('/')?.substringAfterLast('/')?.lowercase().orEmpty()
        val isMetaFamilyTarget = targetHost.contains("meta.") || targetHost.contains("facebook.")
        val urlBefore = withContext(Dispatchers.Main) { wv.url.orEmpty().lowercase() }
        var startMs = System.currentTimeMillis()
        var retriedLoad = 0
        var standbyRetries = 0
        var museBounceRetries = 0
        var redirectReloads = 0
        var rebuiltStuckBlank = false
        val mergedHeaders = buildMap {
            put("Accept-Language", activeDeviceProfile.acceptLanguageHeader())
            putAll(extraHeaders)
        }
        val loadWithHeaders: (WebView) -> Unit = { targetWv ->
            if (!WebViewLifecycleManager.isDestroyed(targetWv)) {
                runCatching {
                    targetWv.loadUrl(url, mergedHeaders)
                }
            }
        }
        withContext(Dispatchers.Main) {
            if (!isUsableWebView(wv)) return@withContext
            isPageLoading = true
            lastLoadProgress = 5
            lastMainFrameError = null
            lastMainFrameHttpStatus = 0
            runCatching {
                wv.stopLoading()
                wv.onResume()
                wv.evaluateJavascript("try{window.onbeforeunload=null;}catch(e){}", null)
                loadWithHeaders(wv)
            }
        }
        delay(25)
        val deadline = System.currentTimeMillis() + 35_000L
        while (System.currentTimeMillis() < deadline) {
            checkNotStopped()
            val curWv = webView
            if (curWv == null || !isUsableWebView(curWv)) {
                val recovered = awaitMountedWebView(7_500L)
                withContext(Dispatchers.Main) {
                    if (!isUsableWebView(recovered)) return@withContext
                    isPageLoading = true
                    lastMainFrameError = null
                    lastMainFrameHttpStatus = 0
                    runCatching { recovered.onResume() }
                    loadWithHeaders(recovered)
                }
                startMs = System.currentTimeMillis()
                delay(90)
                continue
            }
            if (!isDeviceNetworkOnline(curWv.context)) {
                waitForNetworkIfOffline(null)
                withContext(Dispatchers.Main) {
                    if (!isUsableWebView(curWv)) return@withContext
                    isPageLoading = true
                    lastMainFrameError = null
                    lastMainFrameHttpStatus = 0
                    loadWithHeaders(curWv)
                }
                startMs = System.currentTimeMillis()
                delay(120)
                continue
            }
            val elapsed = System.currentTimeMillis() - startMs
            stateDetector.markHeartbeat("nav:${elapsed / 1500}")
            val liveWvUrl = withContext(Dispatchers.Main) {
                if (isUsableWebView(curWv)) runCatching { curWv.url.orEmpty().lowercase() }.getOrDefault("") else ""
            }
            val stuckOnStandbyUrl = url.startsWith("http", ignoreCase = true) &&
                (liveWvUrl.isBlank() || liveWvUrl == "about:blank" || liveWvUrl.startsWith("https://localhost/"))
            if (stuckOnStandbyUrl && elapsed > 2_300L) {
                if (standbyRetries < 2) {
                    standbyRetries++
                    withContext(Dispatchers.Main) {
                        if (!isUsableWebView(curWv)) return@withContext
                        isPageLoading = true
                        lastLoadProgress = 5
                        lastMainFrameError = null
                        lastMainFrameHttpStatus = 0
                        runCatching {
                            curWv.stopLoading()
                            curWv.onResume()
                        }
                        loadWithHeaders(curWv)
                    }
                    startMs = System.currentTimeMillis()
                    delay(220)
                    continue
                } else if (!rebuiltStuckBlank && onRequestWebViewRebuild != null) {
                    rebuiltStuckBlank = true
                    standbyRetries = 0
                    intentionalRebuildInProgress = true
                    try {
                        withContext(Dispatchers.Main) { onRequestWebViewRebuild.invoke() }
                        val rebuildDeadline = System.currentTimeMillis() + 5_000L
                        while (System.currentTimeMillis() < rebuildDeadline && !isStopped) {
                            val mounted = webView
                            if (mounted != null && mounted !== curWv && isUsableWebView(mounted)) break
                            delay(50L)
                        }
                    } finally {
                        intentionalRebuildInProgress = false
                    }
                    val freshWv = webView
                    if (freshWv != null && isUsableWebView(freshWv)) {
                        withContext(Dispatchers.Main) {
                            if (!isUsableWebView(freshWv)) return@withContext
                            isPageLoading = true
                            lastLoadProgress = 5
                            lastMainFrameError = null
                            lastMainFrameHttpStatus = 0
                            runCatching { freshWv.onResume() }
                            loadWithHeaders(freshWv)
                        }
                    }
                    startMs = System.currentTimeMillis()
                    delay(180)
                    continue
                }
            }
            if (targetHost == "accountscenter.meta.com" &&
                liveWvUrl.contains("muse.ai") &&
                elapsed > 1_800L &&
                museBounceRetries < 2
            ) {
                museBounceRetries++
                withContext(Dispatchers.Main) {
                    if (!isUsableWebView(curWv)) return@withContext
                    isPageLoading = true
                    lastLoadProgress = 5
                    lastMainFrameError = null
                    lastMainFrameHttpStatus = 0
                    runCatching {
                        curWv.stopLoading()
                        curWv.onResume()
                    }
                    loadWithHeaders(curWv)
                }
                startMs = System.currentTimeMillis()
                delay(160)
                continue
            }
            if (retriedLoad < 4 && (lastMainFrameError != null || lastMainFrameHttpStatus >= 500 || (elapsed > 14_000L && !isPageLoading && lastLoadProgress < 35))) {
                retriedLoad++
                withContext(Dispatchers.Main) {
                    if (!isUsableWebView(curWv)) return@withContext
                    isPageLoading = true
                    lastMainFrameError = null
                    lastMainFrameHttpStatus = 0
                    loadWithHeaders(curWv)
                }
                startMs = System.currentTimeMillis()
                delay(350)
                continue
            }
            // Avoid spamming evaluateJavascript + layout recalcs across 4 tabs while initial HTML/JS is still streaming
            val fastAcPoll = targetHost == "accountscenter.meta.com" && elapsed >= 80L
            if (!fastAcPoll && isPageLoading && lastLoadProgress < 45 && elapsed < 700L && lastMainFrameError == null && lastMainFrameHttpStatus < 400) {
                delay(45)
                continue
            }
            val readyInfo = evalJsJson(
                """
                (function() {
                  var txt = ((document.body && document.body.textContent) || '').trim();
                  var lower = txt.replace(/\s+/g, ' ').toLowerCase();
                  var href = (window.location.href || '').toLowerCase();
                  var hasInteractive = !!document.querySelector('a[href], button, input, textarea, [contenteditable="true"], [role="textbox"], [role="button"]');
                  var hasSpinner = !!document.querySelector('[role="progressbar"], [aria-busy="true"]');
                  var isStuckRedirect = (href.indexOf('auth.meta.com') >= 0 || href.indexOf('checkpoint') >= 0) &&
                    !hasInteractive &&
                    (lower === 'redirecting...' || lower === 'redirecting' || lower === 'loading...' || lower === 'loading' || lower === 'please wait...' || lower === 'menu' || lower === 'open menu' || lower === '');
                  var hasAccessDenied = lower.includes('you are not allowed to access this page at this time') || lower.includes('not allowed to access this page') || (lower.includes('access denied') && txt.length < 320);
                  var hasRateLimit = lower.includes('too many requests') || lower.includes("you're temporarily blocked") || lower.includes('temporarily blocked');
                  var hasNetError = href.startsWith('chrome-error://') || lower.includes('webpage not available') || lower.includes("this site can't be reached") || lower.includes('err_internet_disconnected') || lower.includes('err_name_not_resolved') || lower.includes('err_connection_timed_out');
                  return JSON.stringify({
                    ready: document.readyState === 'complete',
                    interactive: document.readyState === 'interactive',
                    hasContent: txt.length > 16,
                    hasInteractive: hasInteractive,
                    hasSpinner: hasSpinner,
                    isStuckRedirect: isStuckRedirect,
                    hasAccessDenied: hasAccessDenied,
                    hasRateLimit: hasRateLimit,
                    hasNetError: hasNetError,
                    isStandby: href.startsWith('https://localhost/') || href === 'about:blank' || href === '',
                    url: href
                  });
                })();
                """.trimIndent()
            )
            if (readyInfo == null && elapsed > 4_800L && !rebuiltStuckBlank && onRequestWebViewRebuild != null) {
                rebuiltStuckBlank = true
                intentionalRebuildInProgress = true
                try {
                    withContext(Dispatchers.Main) { onRequestWebViewRebuild.invoke() }
                    val rebuildDeadline = System.currentTimeMillis() + 5_000L
                    while (System.currentTimeMillis() < rebuildDeadline && !isStopped) {
                        val mounted = webView
                        if (mounted != null && mounted !== curWv && !rendererGone) break
                        delay(50L)
                    }
                } finally {
                    intentionalRebuildInProgress = false
                }
                webView?.takeIf { isUsableWebView(it) }?.let { freshWv ->
                    withContext(Dispatchers.Main) {
                        if (!isUsableWebView(freshWv)) return@withContext
                        isPageLoading = true
                        lastLoadProgress = 5
                        lastMainFrameError = null
                        lastMainFrameHttpStatus = 0
                        runCatching { freshWv.onResume() }
                        loadWithHeaders(freshWv)
                    }
                }
                startMs = System.currentTimeMillis()
                delay(180)
                continue
            }
            if (lastMainFrameHttpStatus == 403 && !stuckOnStandbyUrl) {
                isPageLoading = false
                throw AccessDeniedResetException("HTTP 403 Access Denied")
            }
            if (readyInfo != null) {
                if (readyInfo.optBoolean("hasAccessDenied", false) ||
                    (lastMainFrameHttpStatus == 403 && !readyInfo.optBoolean("isStandby", false))
                ) {
                    isPageLoading = false
                    throw AccessDeniedResetException("You are not allowed to access this page at this time")
                }
                if (readyInfo.optBoolean("hasRateLimit", false) || lastMainFrameHttpStatus == 429) {
                    isPageLoading = false
                    throw IllegalStateException("Rate limit detected during navigation")
                }
                if (readyInfo.optBoolean("hasNetError", false) && retriedLoad < 4) {
                    retriedLoad++
                    waitForNetworkIfOffline(null)
                    withContext(Dispatchers.Main) {
                        if (!isUsableWebView(curWv)) return@withContext
                        isPageLoading = true
                        lastMainFrameError = null
                        lastMainFrameHttpStatus = 0
                        runCatching { curWv.loadUrl(url) }
                    }
                    startMs = System.currentTimeMillis()
                    delay(200)
                    continue
                }
                val isStandby = readyInfo.optBoolean("isStandby", false)
                if (isStandby && url.startsWith("http", ignoreCase = true) && elapsed > 2_000L && standbyRetries < 3) {
                    standbyRetries++
                    withContext(Dispatchers.Main) {
                        if (!isUsableWebView(curWv)) return@withContext
                        isPageLoading = true
                        lastLoadProgress = 5
                        lastMainFrameError = null
                        lastMainFrameHttpStatus = 0
                        runCatching {
                            curWv.stopLoading()
                            curWv.onResume()
                        }
                        loadWithHeaders(curWv)
                    }
                    startMs = System.currentTimeMillis()
                    delay(220)
                    continue
                }
                val isStuckRedirect = readyInfo.optBoolean("isStuckRedirect", false)
                if (isStuckRedirect && !isPageLoading && elapsed > 1_800L) {
                    if (redirectReloads < 1) {
                        redirectReloads++
                        withContext(Dispatchers.Main) {
                            if (!isUsableWebView(curWv)) return@withContext
                            isPageLoading = true
                            lastLoadProgress = 10
                            lastMainFrameError = null
                            lastMainFrameHttpStatus = 0
                            runCatching {
                                curWv.stopLoading()
                                curWv.onResume()
                                curWv.reload()
                            }
                        }
                        startMs = System.currentTimeMillis()
                        delay(180)
                        continue
                    } else if (elapsed > 2_000L) {
                        isPageLoading = false
                        break
                    }
                }
                val ready = readyInfo.optBoolean("ready", false)
                val interactive = readyInfo.optBoolean("interactive", false)
                val hasContent = readyInfo.optBoolean("hasContent", false)
                val hasInteractive = readyInfo.optBoolean("hasInteractive", false)
                val hasSpinner = readyInfo.optBoolean("hasSpinner", false)
                val currentUrl = readyInfo.optString("url", "")
                val cleanCur = currentUrl.substringBefore('?').substringBefore('#').trimEnd('/')
                val cleanBefore = urlBefore.substringBefore('?').substringBefore('#').trimEnd('/')
                val sameUrlAsBefore = cleanBefore.isNotBlank() &&
                    cleanCur == cleanBefore &&
                    !cleanBefore.contains(targetHost)
                val sameHostTransition = cleanBefore.isNotBlank() &&
                    targetHost.isNotBlank() &&
                    cleanBefore.contains(targetHost) &&
                    targetPathSeg.isNotBlank() &&
                    !cleanBefore.contains(targetPathSeg)
                val isAccountCenterTarget = targetHost == "accountscenter.meta.com"
                val hostMatched = targetHost.isBlank() ||
                    currentUrl.contains(targetHost) ||
                    (isMetaFamilyTarget && !isAccountCenterTarget && elapsed > 5_500L && !isPageLoading && !sameUrlAsBefore &&
                        (currentUrl.contains("meta.com") || currentUrl.contains("meta.ai") || currentUrl.contains("facebook.com"))) ||
                    (isAccountCenterTarget && elapsed > 2_500L && !isPageLoading && !sameUrlAsBefore && hasInteractive &&
                        (currentUrl.contains("auth.meta.com") || currentUrl.contains("checkpoint")))
                val pathMatched = targetPathSeg.isBlank() ||
                    currentUrl.contains(targetPathSeg) ||
                    (!sameHostTransition && currentUrl.contains(targetHost) && !isPageLoading && elapsed > 600L) ||
                    (sameHostTransition && cleanCur != cleanBefore && !isPageLoading && elapsed > 1_200L) ||
                    elapsed > 3_500L
                val domReadyEnough = !sameUrlAsBefore && (
                    ready ||
                        (isAccountCenterTarget && currentUrl.contains("accountscenter.meta.com") && hasInteractive && !hasSpinner) ||
                        (interactive && (hasInteractive || !hasSpinner) && elapsed > 180L) ||
                        (hasInteractive && elapsed > 240L) ||
                        (!isPageLoading && elapsed > 300L) ||
                        elapsed > 2_200L
                    )
                if (!isStandby && hostMatched && pathMatched && (hasContent || hasInteractive) && domReadyEnough) {
                    isPageLoading = false
                    break
                }
            }
            delay(if (isPageLoading) 45 else 20)
        }
        lastNavDurationMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
        if (settleMs > 0L) waitTick(settleMs)
        return getWebViewUrl()
    }

    private suspend fun detectRateLimitOrBlock(): Pair<Boolean, String?> {
        if (lastMainFrameHttpStatus == 403) {
            throw AccessDeniedResetException("HTTP 403 Access Denied")
        }
        if (lastMainFrameHttpStatus == 429) {
            return true to "http 429"
        }
        val info = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              var b = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').trim().toLowerCase();
              var hasVerifInputs = !!document.querySelector('input[type="file"], input[type="checkbox"], [role="checkbox"], iframe[src*="captcha" i], iframe[src*="recaptcha" i], iframe[src*="turnstile" i], iframe[src*="hcaptcha" i], iframe[src*="arkose" i], .recaptcha-checkbox-border');
              return JSON.stringify({ url: u, body: b.slice(0, 1800), hasVerifInputs: hasVerifInputs });
            })();
            """.trimIndent()
        ) ?: return false to null

        val assessment = analyzeThreatSnapshot(
            url = info.optString("url", ""),
            lowerBody = info.optString("body", ""),
            httpStatus = lastMainFrameHttpStatus,
            hasVerificationInputs = info.optBoolean("hasVerifInputs", false)
        )
        return when (assessment.kind) {
            ThreatKind.ACCESS_DENIED -> throw AccessDeniedResetException(assessment.reason.ifBlank { "access denied" })
            ThreatKind.ACCOUNT_LOCKED_OR_DISABLED -> throw AccessDeniedResetException("Account blocked/locked: ${assessment.reason}")
            ThreatKind.RATE_LIMITED -> true to assessment.reason
            ThreatKind.BROKEN_PAGE -> true to "broken_page:${assessment.reason}"
            ThreatKind.NONE -> false to null
        }
    }

    private suspend fun waitForElement(targets: List<String>, timeoutMs: Long = POLL_ELEMENT_MS): String? {
        val script = SmartDomEngine.buildWaitForElementJs(targets)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            checkNotStopped()
            val res = evalJsString(script)
            if (res == "__META_ACCESS_DENIED__") {
                throw AccessDeniedResetException("You are not allowed to access this page")
            }
            if (!res.isNullOrBlank() && res != "null") {
                return res
            }
            val rem = deadline - System.currentTimeMillis()
            if (rem <= 0L) break
            val activeTabs = activeRunningTabsCount.get().coerceAtLeast(1)
            val baseGap = when {
                isPageLoading && activeTabs >= 3 -> 75L
                isPageLoading -> 55L
                activeTabs >= 3 -> 50L
                else -> 30L
            }
            waitTick(rem.coerceAtMost(baseGap))
        }
        return null
    }

    private suspend fun clickElement(targets: List<String>, waitForEnabledMs: Long = 3500L): JSONObject {
        val clickScript = SmartDomEngine.buildClickElementJs(targets)
        val startMs = System.currentTimeMillis()
        val deadline = startMs + waitForEnabledMs
        var lastError = "Clickable element not found"
        var lastScrollAttemptMs = startMs
        var scrollDirection = 1
        var scrollStepsDone = 0

        while (true) {
            checkNotStopped()
            val res = evalJsJson(clickScript)
            if (res != null && res.optBoolean("ok")) {
                if (res.optBoolean("scrolled")) {
                    delay(18L)
                    val refreshed = measureElementCenterNoScroll(targets)
                    if (refreshed != null && refreshed.optBoolean("ok")) {
                        refreshed.put("preUrl", res.optString("preUrl", ""))
                        refreshed.put("preTextLen", res.optInt("preTextLen", -1))
                        refreshed.put("preTextHead", res.optString("preTextHead", ""))
                        refreshed.put("preChecked", res.optBoolean("preChecked", false))
                        refreshed.put("preExpanded", res.optString("preExpanded", ""))
                        refreshed.put("tag", res.optString("tag", ""))
                        refreshed.put("matchedTarget", res.optString("matchedTarget", ""))
                        return refreshed
                    }
                }
                return res
            }
            val occ = res?.optString("occludedBy", "").orEmpty()
            if (res != null) {
                lastError = res.optString("error", lastError)
            }
            val nowMs = System.currentTimeMillis()
            val rem = deadline - nowMs
            if (rem <= 0L) break

            val shouldGentleScroll = (occ.isNotEmpty() || lastError.contains("not found", ignoreCase = true) || lastError.contains("clipped", ignoreCase = true)) &&
                scrollStepsDone < 10 &&
                rem > 140L &&
                (nowMs - lastScrollAttemptMs >= if (occ.isNotEmpty()) 110L else 220L)
            if (shouldGentleScroll) {
                lastScrollAttemptMs = nowMs
                scrollStepsDone++
                val scrolledStep = evalJsJson(SmartDomEngine.buildStepScrollViewportJs(scrollDirection))
                if (scrolledStep?.optBoolean("atEnd") == true || scrolledStep?.optBoolean("moved") != true) {
                    scrollDirection = if (scrollDirection > 0) -1 else 1
                }
                waitTick(rem.coerceAtMost(140L))
                continue
            }

            val activeTabs = activeRunningTabsCount.get().coerceAtLeast(1)
            waitTick(rem.coerceAtMost(if (activeTabs >= 3) 35L else 20L))
        }
        throw IllegalStateException(lastError)
    }

    private suspend fun measureElementCenter(targets: List<String>): JSONObject? {
        val firstPass = evalJsJson(SmartDomEngine.buildMeasureElementJs(targets, allowScroll = true))
        if (firstPass != null && firstPass.optBoolean("ok") && firstPass.optBoolean("scrolled")) {
            delay(20L)
            return measureElementCenterNoScroll(targets) ?: firstPass
        }
        return firstPass
    }

    private suspend fun measureElementCenterNoScroll(targets: List<String>): JSONObject? {
        return evalJsJson(SmartDomEngine.buildMeasureElementJs(targets, allowScroll = false))
    }

    private suspend fun checkSpinnerBusy(targets: List<String> = emptyList()): JSONObject? =
        evalJsJson(SmartDomEngine.buildSpinnerCheckJs(targets))

    private suspend fun waitWhileButtonOrDialogSpinning(
        targets: List<String> = emptyList(),
        maxWaitMs: Long = 6_000L,
        stopIf: suspend () -> Boolean = { false }
    ): Boolean {
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (System.currentTimeMillis() < deadline) {
            checkNotStopped()
            if (stopIf()) return true
            val spinnerState = checkSpinnerBusy(targets)
            val busy = isPageLoading || spinnerState?.optBoolean("busy") == true
            if (!busy) return false
            waitTick(90L)
        }
        return stopIf()
    }

    private suspend fun clickUntilNextScreen(
        clickTargets: List<String>,
        nextTargets: List<String>,
        maxClicks: Int = 8,
        perClickWaitMs: Long = 2_000L,
        finalPollMs: Long = LONG_POLL_MS
    ) {
        if (waitForElement(nextTargets, 55L) != null) return
        val dismissOverlays = listOf(
            "Decline optional cookies",
            "Only allow essential cookies",
            "Allow all cookies",
            "Not now",
            "Continue on web",
            "Stay on web"
        )
        for (clickTry in 1..maxClicks) {
            checkNotStopped()
            stateDetector.markHeartbeat("click_try:$clickTry")
            if (isPageLoading) {
                waitForLoadingToFinish(3_500L)
            }
            if (lastMainFrameError != null || lastMainFrameHttpStatus >= 500) {
                recoverFromNetworkErrorIfNeeded()
            }
            val (limited, reason) = detectRateLimitOrBlock()
            if (limited) throw IllegalStateException("Rate limit detected ($reason)")
            if (hasOopsErrorDialog()) {
                dismissOopsErrorDialogIfPresent()
                throw OopsErrorResetException("Oops! Something went wrong during signup transition")
            }

            if (waitForElement(nextTargets, 55L) != null) return

            // If button or dialog is currently spinning, pause clicking and wait calmly
            if (checkSpinnerBusy(clickTargets)?.optBoolean("busy") == true) {
                if (waitWhileButtonOrDialogSpinning(clickTargets, perClickWaitMs.coerceAtLeast(5_500L)) {
                        waitForElement(nextTargets, 55L) != null
                    }
                ) return
            }

            val blockingBanner = waitForElement(dismissOverlays, 45L)
            if (blockingBanner != null &&
                clickTargets.none { it.equals(blockingBanner, ignoreCase = true) } &&
                nextTargets.none { it.equals(blockingBanner, ignoreCase = true) }
            ) {
                runCatching { clickElement(listOf(blockingBanner), 650L) }
                waitTick(80L)
                if (waitForElement(nextTargets, 95L) != null) return
            }

            val clicked = runCatching { clickElement(clickTargets, 1100L) }.getOrNull()
            if (clicked != null && clicked.optBoolean("ok")) {
                val verifyScript = SmartDomEngine.buildPostClickVerifyJs(clicked, nextTargets)
                var transitionConfirmed = false
                var spinnerActive = false
                val reactDeadline = System.currentTimeMillis() + 140L
                while (System.currentTimeMillis() < reactDeadline) {
                    if (isPageLoading) {
                        transitionConfirmed = true
                        spinnerActive = true
                        break
                    }
                    val verify = evalJsJson(verifyScript)
                    if (verify != null) {
                        if (verify.optBoolean("nextFound")) return
                        val spinning = verify.optBoolean("isSpinning") ||
                            verify.optBoolean("dialogSpinner") ||
                            verify.optBoolean("targetDisabled")
                        if (spinning) {
                            spinnerActive = true
                            transitionConfirmed = true
                            break
                        }
                        if (verify.optBoolean("effectDetected")) {
                            transitionConfirmed = true
                            break
                        }
                    }
                    delay(30L)
                }

                // Rule: if spinning/loading, stop clicking and wait cleanly; if NOT spinning, click/tap repeatedly
                if (spinnerActive) {
                    if (waitWhileButtonOrDialogSpinning(clickTargets, perClickWaitMs.coerceAtLeast(6_000L)) {
                            if (hasOopsErrorDialog()) {
                                dismissOopsErrorDialogIfPresent()
                                throw OopsErrorResetException("Oops! Something went wrong after click")
                            }
                            waitForElement(nextTargets, 55L) != null
                        }
                    ) return
                } else if (!transitionConfirmed && !isPageLoading) {
                    if (hasOopsErrorDialog()) {
                        dismissOopsErrorDialogIfPresent()
                        throw OopsErrorResetException("Oops! Something went wrong after click")
                    }
                    val fresh = measureElementCenter(clickTargets)?.takeIf { it.optBoolean("ok") }
                    if (fresh != null && fresh.optBoolean("onTop", true)) {
                        tapWebViewVerifiedTarget(fresh)
                        waitTick(110L)
                        val verifyAfterTap = evalJsJson(verifyScript)
                        if (verifyAfterTap?.optBoolean("nextFound") == true) return
                        val tapSpinning = verifyAfterTap?.optBoolean("isSpinning") == true ||
                            verifyAfterTap?.optBoolean("dialogSpinner") == true ||
                            verifyAfterTap?.optBoolean("targetDisabled") == true ||
                            isPageLoading
                        if (tapSpinning) {
                            transitionConfirmed = true
                            if (waitWhileButtonOrDialogSpinning(clickTargets, perClickWaitMs.coerceAtLeast(6_000L)) {
                                    waitForElement(nextTargets, 55L) != null
                                }
                            ) return
                        } else if (verifyAfterTap?.optBoolean("effectDetected") == true) {
                            transitionConfirmed = true
                        }
                    }
                    if (!transitionConfirmed && clickTry >= 2 && !isPageLoading) {
                        val recheck = evalJsJson(verifyScript)
                        if (recheck?.optBoolean("effectDetected") != true &&
                            recheck?.optBoolean("isSpinning") != true &&
                            recheck?.optBoolean("dialogSpinner") != true
                        ) {
                            pressEnterOnWebView()
                            waitTick(60L)
                        }
                    }
                }
            }
            if (hasOopsErrorDialog()) {
                dismissOopsErrorDialogIfPresent()
                throw OopsErrorResetException("Oops! Something went wrong after click")
            }
            if (isPageLoading) {
                waitForLoadingToFinish(perClickWaitMs.coerceAtLeast(3_500L))
            }
            if (waitForElement(nextTargets, perClickWaitMs.coerceAtMost(750L)) != null) return
        }
        if (hasOopsErrorDialog()) {
            dismissOopsErrorDialogIfPresent()
            throw OopsErrorResetException("Oops! Something went wrong on Meta screen")
        }
        waitForElement(nextTargets, finalPollMs)
            ?: throw IllegalStateException("Timed out waiting for next screen after $maxClicks click attempts")
    }

    private suspend fun getInputValueBySelectors(selectors: List<String>): String? {
        val selArray = JSONArray(selectors).toString()
        return evalJsString(
            """
            (function() {
              var selList = $selArray;
              var queryDeep = function(s) {
                var out = [];
                try { out = Array.from(document.querySelectorAll(s)); } catch(e) {}
                if (out.length > 0) return out;
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  if (root !== document) {
                    try { out.push.apply(out, Array.from(root.querySelectorAll(s))); } catch(e) {}
                  }
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVisible = function(n) {
                if (!n) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r.width > 12 && r.height > 8;
              };
              for (var i = 0; i < selList.length; i++) {
                var hits = queryDeep(selList[i]).filter(function(n) { return isVisible(n) && !n.disabled; });
                if (hits.length > 0) return String(hits[0].value || '');
              }
              return null;
            })();
            """.trimIndent()
        )
    }

    private suspend fun typeTextWithNativeInputConnection(text: String) {
        if (text.isEmpty()) return
        val wv = webView?.takeIf { isUsableWebView(it) } ?: return
        withContext(Dispatchers.Main) {
            if (!isUsableWebView(wv)) return@withContext
            runCatching {
                wv.isFocusable = true
                wv.isFocusableInTouchMode = true
                if (!wv.hasFocus()) wv.requestFocus()
                val ic = wv.onCreateInputConnection(EditorInfo())
                if (ic != null) {
                    ic.commitText(text, 1)
                } else {
                    val kcm = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
                    val events = kcm.getEvents(text.toCharArray())
                    events?.forEach { ev -> wv.dispatchKeyEvent(ev) }
                }
            }
        }
    }

    private suspend fun fillInput(
        selectors: List<String>,
        value: String,
        matchDigitsOnly: Boolean = false
    ) {
        val selArray = JSONArray(selectors).toString()
        val valQuoted = JSONObject.quote(value)
        val targetDigits = value.filter { it.isDigit() }

        repeat(5) { attempt ->
            checkNotStopped()
            val res = evalJsJson(
                """
                (function() {
                  var selList = $selArray;
                  var val = $valQuoted;
                  var queryDeep = function(s) {
                    var out = [];
                    try { out = Array.from(document.querySelectorAll(s)); } catch(e) {}
                    if (out.length > 0) return out;
                    var visit = function(root) {
                      if (!root || typeof root.querySelectorAll !== 'function') return;
                      if (root !== document) {
                        try { out.push.apply(out, Array.from(root.querySelectorAll(s))); } catch(e) {}
                      }
                      var all = root.querySelectorAll('*');
                      for (var i = 0; i < all.length; i++) {
                        if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                        if (all[i] && all[i].tagName === 'IFRAME') {
                          try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                        }
                      }
                    };
                    visit(document);
                    return out;
                  };
                  var isVisible = function(n) {
                    if (!n) return false;
                    if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                    var cur = n;
                    while (cur && cur.nodeType === 1) {
                      var st = window.getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                      cur = cur.parentElement;
                    }
                    var r = n.getBoundingClientRect();
                    return r.width > 12 && r.height > 8;
                  };
                  var getMeta = function(i) {
                    var parts = [
                      i.name || '', i.id || '', i.placeholder || '',
                      i.getAttribute('aria-label') || '', i.getAttribute('autocomplete') || ''
                    ];
                    var labelledBy = i.getAttribute('aria-labelledby');
                    if (labelledBy) {
                      labelledBy.split(/\s+/).forEach(function(lid) {
                        var le = document.getElementById(lid);
                        if (le) parts.push(le.innerText || le.textContent || '');
                      });
                    }
                    var p = i.parentElement;
                    for (var depth = 0; depth < 3 && p; depth++) {
                      var nested = p.querySelectorAll ? p.querySelectorAll('input').length : 99;
                      if (nested <= 1) parts.push(p.innerText || p.textContent || '');
                      p = p.parentElement;
                    }
                    return parts.join(' ').replace(/\s+/g, ' ').toLowerCase();
                  };

                  var el = null;
                  for (var sIdx = 0; sIdx < selList.length && !el; sIdx++) {
                    var candidates = queryDeep(selList[sIdx]);
                    el = candidates.find(function(n) { return isVisible(n) && !n.disabled && !n.readOnly; })
                      || candidates.find(function(n) { return isVisible(n) && !n.disabled; });
                  }
                  if (!el) {
                    var allEditable = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"])')
                      .filter(function(n) { return isVisible(n) && !n.disabled && !n.readOnly; });
                    el = allEditable.find(function(n) {
                      var m = getMeta(n);
                      return m.includes('email') || m.includes('mobile') || m.includes('phone') || m.includes('number') || m.includes('contact');
                    }) || (allEditable.length === 1 ? allEditable[0] : null);
                  }
                  if (!el) return JSON.stringify({ ok: false, error: 'Input not found' });

                  $JS_SCROLL_IF_NEEDED
                  scrollIfOffscreen(el);
                  safeFocusNoScroll(el);
                  var r = el.getBoundingClientRect();
                  var vv = window.visualViewport;
                  var ox = vv ? (vv.offsetLeft || 0) : 0;
                  var oy = vv ? (vv.offsetTop || 0) : 0;
                  var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                  var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                  var cx = r.left + r.width / 2;
                  var cy = r.top + r.height / 2;
                  var win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
                  var opts = { bubbles: true, cancelable: true, composed: true, view: win, clientX: cx, clientY: cy, button: 0 };
                  try { el.dispatchEvent(new win.PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                  try { el.dispatchEvent(new win.MouseEvent('mousedown', opts)); } catch(e) {}
                  try { el.dispatchEvent(new win.MouseEvent('mouseup', opts)); } catch(e) {}
                  try { el.click(); } catch(e) {}
                  var proto = el instanceof win.HTMLTextAreaElement ? win.HTMLTextAreaElement.prototype : win.HTMLInputElement.prototype;
                  var setter = (Object.getOwnPropertyDescriptor(proto, 'value') || {}).set;
                  var resetTracker = function(n) { try { if (n._valueTracker && n._valueTracker.setValue) n._valueTracker.setValue('__reset__'); } catch(e) {} };
                  resetTracker(el);
                  if (setter) setter.call(el, ''); else el.value = '';
                  try {
                    el.dispatchEvent(new win.InputEvent('input', { bubbles: true, cancelable: true, composed: true, inputType: 'deleteContentBackward', data: null }));
                  } catch(e) {
                    el.dispatchEvent(new win.Event('input', { bubbles: true }));
                  }
                  try { el.dispatchEvent(new win.InputEvent('beforeinput', { bubbles: true, cancelable: true, composed: true, inputType: 'insertText', data: val })); } catch(e) {}
                  resetTracker(el);
                  if (setter) setter.call(el, val); else el.value = val;
                  try {
                    el.dispatchEvent(new win.InputEvent('input', { bubbles: true, cancelable: true, composed: true, inputType: 'insertText', data: val }));
                  } catch(e) {
                    el.dispatchEvent(new win.Event('input', { bubbles: true }));
                  }
                  el.dispatchEvent(new win.Event('change', { bubbles: true }));
                  try { el.dispatchEvent(new win.KeyboardEvent('keyup', { bubbles: true, key: val.slice(-1) || 'a' })); } catch(e) {}
                  return JSON.stringify({ ok: true, value: String(el.value || ''), cx: cx - ox, cy: cy - oy, iw: iw, ih: ih });
                })();
                """.trimIndent()
            )
            waitTick(18L)
            var liveVal = getInputValueBySelectors(selectors) ?: res?.optString("value", "").orEmpty()
            var retained = liveVal.trim() == value.trim() ||
                (matchDigitsOnly && targetDigits.length >= 6 && liveVal.filter { it.isDigit() }.endsWith(targetDigits))
            if (!retained && res != null && res.optBoolean("ok")) {
                val cx = res.optDouble("cx", -1.0)
                val cy = res.optDouble("cy", -1.0)
                val iw = res.optDouble("iw", 0.0)
                val ih = res.optDouble("ih", 0.0)
                if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                    tapWebViewAtCssPoint(cx, cy, iw, ih)
                    waitTick(30L)
                }
                clearFocusedInputViaKeyEvents(count = maxOf(14, value.length + 4), moveToEnd = true)
                typeTextWithNativeInputConnection(value)
                waitTick(35L)
                liveVal = getInputValueBySelectors(selectors) ?: ""
                retained = liveVal.trim() == value.trim() ||
                    (matchDigitsOnly && targetDigits.length >= 6 && liveVal.filter { it.isDigit() }.endsWith(targetDigits))
            }
            if (retained) return
            if (attempt < 4) waitTick(25L)
        }
        throw IllegalStateException("Input did not retain filled value")
    }

    private suspend fun fillPasswordFieldIfVisible(): Boolean {
        val pwdQuoted = JSONObject.quote(currentPasswordCache)
        val deadline = System.currentTimeMillis() + PASSWORD_HIDE_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            checkNotStopped()
            val res = evalJsJson(
                """
                (function() {
                  var val = $pwdQuoted;
                  var queryDeep = function(sel) {
                    var out = [];
                    var visit = function(root) {
                      if (!root || typeof root.querySelectorAll !== 'function') return;
                      try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                      var all = root.querySelectorAll('*');
                      for (var i = 0; i < all.length; i++) {
                        if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                        if (all[i] && all[i].tagName === 'IFRAME') {
                          try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                        }
                      }
                    };
                    visit(document);
                    return out;
                  };
                  var inputs = queryDeep('input');
                  var pwdEl = inputs.find(function(i) {
                    if (!i || !i.isConnected || i.disabled || i.readOnly) return false;
                    if (i.closest && i.closest('[aria-hidden="true"], [inert]')) return false;
                    var cur = i;
                    while (cur && cur.nodeType === 1) {
                      var st = (i.ownerDocument.defaultView || window).getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                      cur = cur.parentElement;
                    }
                    var r = i.getBoundingClientRect();
                    if (r.width <= 16 || r.height <= 8) return false;
                    var t = (i.type || '').toLowerCase();
                    var meta = ((i.placeholder || '') + ' ' + (i.getAttribute('aria-label') || '') + ' ' + (i.name || '')).toLowerCase();
                    return t === 'password' || meta.includes('password');
                  });
                  if (!pwdEl) return JSON.stringify({ found: false, filled: false });
                  $JS_SCROLL_IF_NEEDED
                  scrollIfOffscreen(pwdEl);
                  safeFocusNoScroll(pwdEl);
                  var r = pwdEl.getBoundingClientRect();
                  var vv = window.visualViewport;
                  var ox = vv ? (vv.offsetLeft || 0) : 0;
                  var oy = vv ? (vv.offsetTop || 0) : 0;
                  var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                  var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                  try { pwdEl.dispatchEvent(new InputEvent('beforeinput', { bubbles: true, cancelable: true, composed: true, inputType: 'insertText', data: val })); } catch(e) {}
                  try { if (pwdEl._valueTracker && pwdEl._valueTracker.setValue) pwdEl._valueTracker.setValue('__reset__'); } catch(e) {}
                  var setter = (Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value') || {}).set;
                  if (setter) setter.call(pwdEl, val); else pwdEl.value = val;
                  try {
                    pwdEl.dispatchEvent(new InputEvent('input', { bubbles: true, cancelable: true, composed: true, inputType: 'insertText', data: val }));
                  } catch(e) { pwdEl.dispatchEvent(new Event('input', { bubbles: true })); }
                  pwdEl.dispatchEvent(new Event('change', { bubbles: true }));
                  try { pwdEl.dispatchEvent(new KeyboardEvent('keyup', { bubbles: true, key: val.slice(-1) || 'a' })); } catch(e) {}
                  return JSON.stringify({ found: true, filled: String(pwdEl.value || '') === val, cx: (r.left + r.width / 2) - ox, cy: (r.top + r.height / 2) - oy, iw: iw, ih: ih });
                })();
                """.trimIndent()
            )
            if (res != null && res.optBoolean("found")) {
                if (!res.optBoolean("filled")) {
                    val cx = res.optDouble("cx", -1.0)
                    val cy = res.optDouble("cy", -1.0)
                    val iw = res.optDouble("iw", 0.0)
                    val ih = res.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                        waitTick(30L)
                    }
                    clearFocusedInputViaKeyEvents(count = maxOf(16, currentPasswordCache.length + 4), moveToEnd = true)
                    typeTextWithNativeInputConnection(currentPasswordCache)
                }
                waitTick(50L)
                return true
            }
            delay(65L)
        }
        return false
    }

    private suspend fun fillDobFields(year: Int, month: Int, day: Int) {
        if (isPageLoading) waitForLoadingToFinish(2_400L)
        val mName = MONTH_NAMES[(month - 1).coerceIn(0, 11)]
        val monthAliases = listOf(mName, mName.take(3), month.toString(), month.toString().padStart(2, '0'))
        val dayAliases = listOf(day.toString(), day.toString().padStart(2, '0'))
        val yearAliases = listOf(year.toString())

        val slotOrderSpecs = listOf(
            Triple("month", monthAliases, "Month"),
            Triple("day", dayAliases, "Day"),
            Triple("year", yearAliases, "Year")
        )

        // Pass 1: Strict Month -> Day -> Year on <select>, <input type="date">, and numeric/text date inputs with per-field DOM verification
        val nativeScript = """
            (function() {
              var targetYear = ${JSONObject.quote(year.toString())};
              var monthAliases = ${JSONArray(monthAliases)};
              var dayAliases = ${JSONArray(dayAliases)};
              var yearAliases = ${JSONArray(yearAliases)};
              var targetMonthPad = ${JSONObject.quote(month.toString().padStart(2, '0'))};
              var targetDayPad = ${JSONObject.quote(day.toString().padStart(2, '0'))};

              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                  }
                };
                visit(document);
                return out;
              };

              var isVisibleAndEnabled = function(n) {
                if (!n || !n.isConnected || n.disabled || n.getAttribute('aria-disabled') === 'true') return false;
                if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                if (n.getClientRects && n.getClientRects().length === 0) return false;
                var cur = n;
                while (cur && cur.nodeType === 1 && cur.tagName !== 'BODY') {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.visibility === 'collapse' || st.opacity === '0' || st.pointerEvents === 'none') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r && r.width >= 14 && r.height >= 14;
              };

              var ensureInViewport = function(el) {
                var r = el.getBoundingClientRect();
                var vv = window.visualViewport;
                var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                if (r.top < 14 || r.bottom > ih - 14) {
                  var deltaY = (r.top + r.height / 2) - (ih * 0.45);
                  window.scrollBy(0, deltaY);
                  if (window.scrollX) window.scrollTo(0, window.scrollY || 0);
                }
              };

              var firePointerSequence = function(el) {
                var r = el.getBoundingClientRect();
                var cx = r.left + r.width / 2;
                var cy = r.top + r.height / 2;
                var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
                try { el.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                el.dispatchEvent(new MouseEvent('mousedown', opts));
                try { el.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                el.dispatchEvent(new MouseEvent('mouseup', opts));
              };

              // Support native <input type="date"> if present
              var dateInputs = queryDeep('input[type="date"]').filter(isVisibleAndEnabled);
              if (dateInputs.length > 0) {
                var dEl = dateInputs[0];
                ensureInViewport(dEl);
                dEl.focus();
                var isoDob = targetYear + '-' + targetMonthPad + '-' + targetDayPad;
                var dSetter = (Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value') || {}).set;
                if (dSetter) dSetter.call(dEl, isoDob); else dEl.value = isoDob;
                dEl.dispatchEvent(new Event('input', { bubbles: true }));
                dEl.dispatchEvent(new Event('change', { bubbles: true }));
                return JSON.stringify({
                  mode: 'date_input',
                  monthOk: dEl.value === isoDob,
                  dayOk: dEl.value === isoDob,
                  yearOk: dEl.value === isoDob
                });
              }

              var selects = queryDeep('select').filter(isVisibleAndEnabled);
              var selectMeta = function(s) {
                return ((s.getAttribute('data-at-dob-slot') || '') + ' ' + (s.name || '') + ' ' + (s.id || '') + ' ' + (s.getAttribute('aria-label') || '') + ' ' + (s.getAttribute('placeholder') || '')).toLowerCase();
              };
              var isMonthSelect = function(s) {
                var m = selectMeta(s);
                if (m.includes('month')) return true;
                var opts = Array.from(s.options || []).map(function(o) { return (o.textContent || '').trim().toLowerCase(); });
                return opts.some(function(t) { return t === 'january' || t === 'february' || t === 'jan' || t === 'feb'; });
              };
              var isYearSelect = function(s) {
                var m = selectMeta(s);
                if (m.includes('year')) return true;
                var opts = Array.from(s.options || []).map(function(o) { return (o.textContent || o.value || '').trim(); });
                return opts.some(function(t) { return /^(19\d\d|20[0-2]\d)$/.test(t); });
              };
              var isDaySelect = function(s) {
                var m = selectMeta(s);
                if (m.includes('day')) return true;
                if (isMonthSelect(s) || isYearSelect(s)) return false;
                var opts = Array.from(s.options || []).map(function(o) { return (o.textContent || o.value || '').trim(); });
                return opts.some(function(t) { return t === '28'; }) && opts.some(function(t) { return t === '1'; }) && opts.length >= 28 && opts.length <= 35;
              };

              var monthSel = selects.find(isMonthSelect) || null;
              var daySel = selects.find(function(s) { return s !== monthSel && isDaySelect(s); }) || null;
              var yearSel = selects.find(function(s) { return s !== monthSel && s !== daySel && isYearSelect(s); }) || null;

              if (monthSel) monthSel.setAttribute('data-at-dob-slot', 'month');
              if (daySel) daySel.setAttribute('data-at-dob-slot', 'day');
              if (yearSel) yearSel.setAttribute('data-at-dob-slot', 'year');

              var verifySelect = function(el, aliases) {
                if (!el) return false;
                var selOpt = (el.options && el.selectedIndex >= 0) ? el.options[el.selectedIndex] : null;
                var curVal = String(el.value || '').trim().toLowerCase();
                var curText = String((selOpt && selOpt.textContent) || '').trim().toLowerCase();
                return aliases.some(function(a) {
                  var al = a.toLowerCase();
                  return curVal === al || curText === al || curText.startsWith(al + ' ');
                });
              };

              var setSelect = function(el, aliases) {
                if (!el) return false;
                var opts = Array.from(el.options || []);
                var match = opts.find(function(o) {
                  var v = String(o.value || '').trim().toLowerCase();
                  var t = String(o.textContent || '').trim().toLowerCase();
                  return aliases.some(function(a) {
                    var al = a.toLowerCase();
                    return v === al || t === al;
                  });
                }) || opts.find(function(o) {
                  var v = String(o.value || '').trim().toLowerCase();
                  var t = String(o.textContent || '').trim().toLowerCase();
                  return aliases.some(function(a) {
                    var al = a.toLowerCase();
                    return t.startsWith(al + ' ') || v === al;
                  });
                });
                if (!match) return false;
                ensureInViewport(el);
                el.focus();
                firePointerSequence(el);
                var setter = (Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value') || {}).set;
                if (setter) setter.call(el, match.value); else el.value = match.value;
                el.dispatchEvent(new Event('input', { bubbles: true }));
                el.dispatchEvent(new Event('change', { bubbles: true }));
                try { el.dispatchEvent(new Event('blur', { bubbles: true })); } catch(e) {}
                return verifySelect(el, aliases);
              };

              // Strict Order: 1. Month -> verify -> 2. Day -> verify -> 3. Year -> verify (+ restore Month/Day if React cleared)
              var monthOk = monthSel ? setSelect(monthSel, monthAliases) : false;
              var dayOk = (daySel && (!monthSel || monthOk)) ? setSelect(daySel, dayAliases) : false;
              var yearOk = (yearSel && (!daySel || dayOk)) ? setSelect(yearSel, yearAliases) : false;
              if (monthSel && !verifySelect(monthSel, monthAliases)) monthOk = setSelect(monthSel, monthAliases);
              if (daySel && !verifySelect(daySel, dayAliases)) dayOk = setSelect(daySel, dayAliases);

              return JSON.stringify({
                mode: 'select',
                selectCount: selects.length,
                hasNativeAll: !!(monthSel && daySel && yearSel),
                monthOk: monthSel ? verifySelect(monthSel, monthAliases) : false,
                dayOk: daySel ? verifySelect(daySel, dayAliases) : false,
                yearOk: yearSel ? verifySelect(yearSel, yearAliases) : false
              });
            })();
        """.trimIndent()
        val nativeRes = evalJsJson(nativeScript)
        if (nativeRes?.optBoolean("monthOk") == true &&
            nativeRes.optBoolean("dayOk") == true &&
            nativeRes.optBoolean("yearOk") == true
        ) {
            waitTick(140L)
            return
        }

        // Pass 2: Pre-tag visible DOB controls (spinbutton/text/combobox/menu) reliably so changing text from "Month" -> "June" never loses slot identity
        evalJsJson(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                };
                visit(document);
                return out;
              };
              var isVis = function(n) {
                if (!n || !n.isConnected || n.disabled || n.getAttribute('aria-disabled') === 'true') return false;
                if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = n;
                while (cur && cur.nodeType === 1 && cur.tagName !== 'BODY') {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r && r.width >= 20 && r.height >= 16;
              };
              var controls = queryDeep('[role="combobox"], [aria-haspopup="listbox"], [aria-haspopup="menu"], select, [role="spinbutton"], input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]), button, [role="button"]')
                .filter(isVis);
              var getMeta = function(c) {
                return ((c.getAttribute('data-at-dob-slot') || '') + ' ' +
                  (c.getAttribute('aria-label') || '') + ' ' +
                  (c.getAttribute('placeholder') || '') + ' ' +
                  (c.name || '') + ' ' + (c.id || '') + ' ' +
                  (c.innerText || c.textContent || '')).replace(/\s+/g, ' ').trim().toLowerCase();
              };
              controls.forEach(function(c) {
                if (c.getAttribute('data-at-dob-slot')) return;
                var m = getMeta(c);
                var role = (c.getAttribute('role') || '').toLowerCase();
                var hasPopup = !!c.getAttribute('aria-haspopup');
                if (c.tagName === 'SELECT' || role === 'combobox' || role === 'spinbutton' || hasPopup || c.tagName === 'INPUT') {
                  if (m.includes('month') || m === 'mm') c.setAttribute('data-at-dob-slot', 'month');
                  else if (m.includes('day') || m === 'dd') c.setAttribute('data-at-dob-slot', 'day');
                  else if (m.includes('year') || m === 'yyyy') c.setAttribute('data-at-dob-slot', 'year');
                } else {
                  var aria = (c.getAttribute('aria-label') || '').toLowerCase();
                  if (aria.includes('month')) c.setAttribute('data-at-dob-slot', 'month');
                  else if (aria.includes('day')) c.setAttribute('data-at-dob-slot', 'day');
                  else if (aria.includes('year')) c.setAttribute('data-at-dob-slot', 'year');
                }
              });
              return JSON.stringify({ tagged: true });
            })();
            """.trimIndent()
        )

        suspend fun selectAndVerifyDobSlot(slotName: String, aliases: List<String>, numericFallback: String): Boolean {
            val aliasesJson = JSONArray(aliases).toString()
            val slotQuoted = JSONObject.quote(slotName)
            val fallbackQuoted = JSONObject.quote(numericFallback)

            for (attempt in 0 until 3) {
                checkNotStopped()
                val triggerInfo = evalJsJson(
                    """
                    (function() {
                      var slotName = $slotQuoted;
                      var aliases = $aliasesJson;
                      var fallbackVal = $fallbackQuoted;
                      var queryDeep = function(sel) {
                        var out = [];
                        var visit = function(root) {
                          if (!root || typeof root.querySelectorAll !== 'function') return;
                          try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                          var all = root.querySelectorAll('*');
                          for (var i = 0; i < all.length; i++) {
                            if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                          }
                        };
                        visit(document);
                        return out;
                      };
                      var isVisibleAndClickable = function(n) {
                        if (!n || !n.isConnected || n.disabled || n.getAttribute('aria-disabled') === 'true') return false;
                        if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                        if (n.getClientRects && n.getClientRects().length === 0) return false;
                        var cur = n;
                        while (cur && cur.nodeType === 1 && cur.tagName !== 'BODY') {
                          var st = window.getComputedStyle(cur);
                          if (st.display === 'none' || st.visibility === 'hidden' || st.visibility === 'collapse' || st.opacity === '0' || st.pointerEvents === 'none') return false;
                          cur = cur.parentElement;
                        }
                        var r = n.getBoundingClientRect();
                        return r && r.width >= 20 && r.height >= 16;
                      };
                      var getLabel = function(c) {
                        return ((c.getAttribute('aria-label') || '') + ' ' + (c.getAttribute('placeholder') || '') + ' ' + (c.name || '') + ' ' + (c.id || '') + ' ' + (c.innerText || c.textContent || '')).replace(/\s+/g, ' ').trim().toLowerCase();
                      };
                      var combos = queryDeep('[data-at-dob-slot], [role="combobox"], [aria-haspopup="listbox"], [aria-haspopup="menu"], [role="spinbutton"], select, input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]), button, [role="button"]')
                        .filter(isVisibleAndClickable);
                      var match = combos.find(function(c) {
                        return (c.getAttribute('data-at-dob-slot') || '').toLowerCase() === slotName;
                      }) || combos.find(function(c) {
                        var role = (c.getAttribute('role') || '').toLowerCase();
                        var hasPopup = c.getAttribute('aria-haspopup');
                        if (!role.includes('combobox') && !role.includes('spinbutton') && !hasPopup && c.tagName !== 'SELECT' && c.tagName !== 'INPUT') {
                          var lbl = (c.getAttribute('aria-label') || '').toLowerCase();
                          if (!lbl.includes(slotName)) return false;
                        }
                        return getLabel(c).includes(slotName);
                      });
                      if (!match) return JSON.stringify({ status: 'not_found' });
                      match.setAttribute('data-at-dob-slot', slotName);

                      var readCurrentValue = function(el) {
                        if (el.tagName === 'SELECT') {
                          var opt = (el.options && el.selectedIndex >= 0) ? el.options[el.selectedIndex] : null;
                          return (((opt && opt.textContent) || '') + ' ' + (el.value || '')).replace(/\s+/g, ' ').trim().toLowerCase();
                        }
                        return ((el.value || '') + ' ' + (el.innerText || el.textContent || '')).replace(/\s+/g, ' ').trim().toLowerCase();
                      };
                      var curTxt = readCurrentValue(match);
                      var alreadySet = aliases.some(function(a) {
                        var al = a.toLowerCase();
                        return curTxt === al || curTxt.startsWith(al + ' ') || curTxt.endsWith(' ' + al) || curTxt.includes(' ' + al + ' ');
                      });
                      if (alreadySet) return JSON.stringify({ status: 'already' });

                      // Numeric/text input or ARIA spinbutton (MM / DD / YYYY)
                      if (match.tagName === 'INPUT' || (match.getAttribute('role') || '').toLowerCase() === 'spinbutton') {
                        var rInp = match.getBoundingClientRect();
                        match.focus();
                        if (match.tagName === 'INPUT') {
                          var setter = (Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value') || {}).set;
                          if (setter) setter.call(match, fallbackVal); else match.value = fallbackVal;
                          if (match._valueTracker && match._valueTracker.setValue) match._valueTracker.setValue('');
                          match.dispatchEvent(new Event('input', { bubbles: true }));
                          match.dispatchEvent(new Event('change', { bubbles: true }));
                          try { match.dispatchEvent(new Event('blur', { bubbles: true })); } catch(e) {}
                        } else {
                          match.textContent = fallbackVal;
                          match.dispatchEvent(new InputEvent('input', { bubbles: true, data: fallbackVal }));
                        }
                        var post = readCurrentValue(match);
                        var setOk = aliases.some(function(a) { return post.includes(a.toLowerCase()); });
                        return JSON.stringify({
                          status: setOk ? 'already' : 'input_filled',
                          cx: rInp.left + rInp.width / 2,
                          cy: rInp.top + rInp.height / 2
                        });
                      }

                      var r = match.getBoundingClientRect();
                      var vv = window.visualViewport;
                      var ox = vv ? (vv.offsetLeft || 0) : 0;
                      var oy = vv ? (vv.offsetTop || 0) : 0;
                      var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                      var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                      var needsScroll = (r.top < 14 || r.bottom > ih - 14);
                      if (needsScroll) {
                        var deltaY = (r.top + r.height / 2) - (ih * 0.45);
                        window.scrollBy(0, deltaY);
                        if (window.scrollX) window.scrollTo(0, window.scrollY || 0);
                        r = match.getBoundingClientRect();
                      }
                      var cx = r.left + r.width / 2;
                      var cy = r.top + r.height / 2;
                      var topEl = (cx > 0 && cy > 0 && cx < iw && cy < ih) ? document.elementFromPoint(cx, cy) : null;
                      var unobstructed = !topEl || topEl === match || match.contains(topEl) || topEl.contains(match);
                      var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
                      if (match.focus) { try { match.focus({ preventScroll: true }); } catch(e) { match.focus(); } }
                      try { match.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                      match.dispatchEvent(new MouseEvent('mousedown', opts));
                      try { match.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                      match.dispatchEvent(new MouseEvent('mouseup', opts));
                      match.click();
                      return JSON.stringify({
                        status: 'opened',
                        needsScroll: needsScroll,
                        unobstructed: unobstructed,
                        cx: cx - ox,
                        cy: cy - oy,
                        iw: iw,
                        ih: ih
                      });
                    })();
                    """.trimIndent()
                ) ?: break

                val status = triggerInfo.optString("status")
                if (status == "already") return true
                if (status == "not_found") break

                if (triggerInfo.optBoolean("needsScroll")) waitTick(110L) else waitTick(150L)

                if (status == "opened") {
                    val hasOpenMenu = evalJsString(
                        """
                        (function() {
                          var menus = Array.from(document.querySelectorAll('[role="listbox"], [role="menu"], [role="option"], [role="menuitem"]'));
                          var anyVis = menus.some(function(m) {
                            var st = window.getComputedStyle(m);
                            var r = m.getBoundingClientRect();
                            return st.display !== 'none' && st.visibility !== 'hidden' && r.width > 16 && r.height > 14;
                          });
                          return anyVis ? 'open' : 'closed';
                        })();
                        """.trimIndent()
                    )
                    if (hasOpenMenu != "open") {
                        val cx = triggerInfo.optDouble("cx", -1.0)
                        val cy = triggerInfo.optDouble("cy", -1.0)
                        val iw = triggerInfo.optDouble("iw", 0.0)
                        val ih = triggerInfo.optDouble("ih", 0.0)
                        if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                            tapWebViewAtCssPoint(cx, cy, iw, ih)
                            waitTick(180L)
                        }
                    }

                    val optClickInfo = evalJsJson(
                        """
                        (function() {
                          var aliases = $aliasesJson;
                          var queryDeep = function(sel) {
                            var out = [];
                            var visit = function(root) {
                              if (!root || typeof root.querySelectorAll !== 'function') return;
                              try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                              var all = root.querySelectorAll('*');
                              for (var i = 0; i < all.length; i++) {
                                if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                              }
                            };
                            visit(document);
                            return out;
                          };
                          var isVisibleItem = function(n) {
                            if (!n || !n.isConnected || n.disabled || n.getAttribute('aria-disabled') === 'true') return false;
                            if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                            if (n.getClientRects && n.getClientRects().length === 0) return false;
                            var cur = n;
                            while (cur && cur.nodeType === 1 && cur.tagName !== 'BODY') {
                              var st = window.getComputedStyle(cur);
                              if (st.display === 'none' || st.visibility === 'hidden' || st.visibility === 'collapse' || st.opacity === '0' || st.pointerEvents === 'none') return false;
                              cur = cur.parentElement;
                            }
                            var r = n.getBoundingClientRect();
                            return r && r.width >= 20 && r.height >= 16 && r.height <= 110;
                          };
                          var menus = queryDeep('[role="listbox"], [role="menu"]').filter(function(m) {
                            var r = m.getBoundingClientRect();
                            return r && r.width > 20 && r.height > 20 && window.getComputedStyle(m).display !== 'none';
                          });
                          var scopeNodes = function(sel) {
                            if (menus.length > 0) {
                              var scoped = [];
                              menus.forEach(function(m) {
                                scoped.push.apply(scoped, Array.from(m.querySelectorAll(sel)));
                              });
                              if (scoped.length > 0) return scoped;
                            }
                            return queryDeep(sel);
                          };
                          var primaryOpts = scopeNodes('[role="option"], [role="menuitem"], option, li, button').filter(isVisibleItem);
                          var matchesAlias = function(node, exactOnly) {
                            var t = (node.innerText || node.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                            if (!t || t.length > 32) return false;
                            return aliases.some(function(a) {
                              var al = a.toLowerCase();
                              if (t === al) return true;
                              return !exactOnly && (t.startsWith(al + ' ') || t === al);
                            });
                          };
                          var item = primaryOpts.find(function(o) { return matchesAlias(o, true); })
                            || primaryOpts.find(function(o) { return matchesAlias(o, false); });
                          if (!item) {
                            var leafNodes = scopeNodes('div, span').filter(function(n) {
                              return n.children.length <= 2 && isVisibleItem(n);
                            });
                            item = leafNodes.find(function(o) { return matchesAlias(o, true); });
                          }
                          if (!item) return JSON.stringify({ clicked: false });

                          var target = (item.closest && item.closest('[role="option"], [role="menuitem"], li, button')) || item;
                          var vv = window.visualViewport;
                          var ox = vv ? (vv.offsetLeft || 0) : 0;
                          var oy = vv ? (vv.offsetTop || 0) : 0;
                          var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                          var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                          var r = target.getBoundingClientRect();
                          if (r.top < 14 || r.bottom > ih - 14) {
                            var deltaY2 = (r.top + r.height / 2) - (ih * 0.45);
                            var sc = target.parentElement;
                            var didSc = false;
                            while (sc && sc !== document.body) {
                              var cs = window.getComputedStyle(sc);
                              if (cs && (cs.overflowY === 'auto' || cs.overflowY === 'scroll') && sc.scrollHeight > sc.clientHeight + 4) {
                                sc.scrollTop += deltaY2;
                                didSc = true;
                                break;
                              }
                              sc = sc.parentElement;
                            }
                            if (!didSc) window.scrollBy(0, deltaY2);
                            if (window.scrollX) window.scrollTo(0, window.scrollY || 0);
                            r = target.getBoundingClientRect();
                          }
                          if (r.width < 12 || r.height < 12 || r.bottom <= 0 || r.top >= ih) {
                            return JSON.stringify({ clicked: false, reason: 'offscreen' });
                          }
                          var cx = r.left + r.width / 2;
                          var cy = r.top + r.height / 2;
                          var topEl = (cx > 0 && cy > 0 && cx < iw && cy < ih) ? document.elementFromPoint(cx, cy) : null;
                          var unobstructed = !topEl || topEl === target || target.contains(topEl) || topEl.contains(target);
                          var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
                          try { target.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                          target.dispatchEvent(new MouseEvent('mousedown', opts));
                          try { target.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                          target.dispatchEvent(new MouseEvent('mouseup', opts));
                          target.click();
                          return JSON.stringify({
                            clicked: true,
                            unobstructed: unobstructed,
                            cx: cx - ox,
                            cy: cy - oy,
                            iw: iw,
                            ih: ih
                          });
                        })();
                        """.trimIndent()
                    )
                    waitTick(110L)
                    if (optClickInfo?.optBoolean("clicked") == true && !optClickInfo.optBoolean("unobstructed", true)) {
                        val cx = optClickInfo.optDouble("cx", -1.0)
                        val cy = optClickInfo.optDouble("cy", -1.0)
                        val iw = optClickInfo.optDouble("iw", 0.0)
                        val ih = optClickInfo.optDouble("ih", 0.0)
                        if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                            tapWebViewAtCssPoint(cx, cy, iw, ih)
                            waitTick(120L)
                        }
                    }

                    // Explicitly wait for the opened dropdown popup/listbox to close completely before verifying & advancing
                    val closeDeadline = System.currentTimeMillis() + 1_800L
                    var sentDismissFallback = false
                    while (System.currentTimeMillis() < closeDeadline) {
                        checkNotStopped()
                        val popupOpen = evalJsString(
                            """
                            (function() {
                              var isVis = function(el) {
                                if (!el || !el.isConnected) return false;
                                var st = window.getComputedStyle(el);
                                if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                                var r = el.getBoundingClientRect();
                                return r && r.width > 12 && r.height > 12;
                              };
                              var openMenus = Array.from(document.querySelectorAll('[role="listbox"], [role="menu"], [role="dialog"] [role="option"], [aria-expanded="true"][role="combobox"]'))
                                .filter(function(el) {
                                  if (!isVis(el)) return false;
                                  if (el.getAttribute('aria-expanded') === 'true') return true;
                                  return el.getAttribute('role') === 'listbox' || el.getAttribute('role') === 'menu' || el.getAttribute('role') === 'option';
                                });
                              return openMenus.length > 0 ? 'open' : 'closed';
                            })();
                            """.trimIndent()
                        )
                        if (popupOpen == "closed") break
                        if (!sentDismissFallback && closeDeadline - System.currentTimeMillis() < 1_300L) {
                            sentDismissFallback = true
                            evalJs(
                                """
                                (function() {
                                  try {
                                    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true }));
                                    document.dispatchEvent(new KeyboardEvent('keyup', { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true }));
                                    if (document.activeElement && typeof document.activeElement.blur === 'function') {
                                      document.activeElement.blur();
                                    }
                                  } catch(e) {}
                                })();
                                """.trimIndent()
                            )
                        }
                        waitTick(80L)
                    }
                    waitTick(90L)
                }

                // Verify the target DOB slot actually holds the selected value in DOM before moving to next slot
                val verified = evalJsString(
                    """
                    (function() {
                      var slotName = $slotQuoted;
                      var aliases = $aliasesJson;
                      var queryDeep = function(sel) {
                        var out = [];
                        var visit = function(root) {
                          if (!root || typeof root.querySelectorAll !== 'function') return;
                          try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                          var all = root.querySelectorAll('*');
                          for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                        };
                        visit(document);
                        return out;
                      };
                      var combos = queryDeep('[data-at-dob-slot], [role="combobox"], [aria-haspopup="listbox"], [aria-haspopup="menu"], [role="spinbutton"], select, input, button, [role="button"]');
                      var match = combos.find(function(c) {
                        return (c.getAttribute('data-at-dob-slot') || '').toLowerCase() === slotName;
                      }) || combos.find(function(c) {
                        var lbl = ((c.getAttribute('aria-label') || '') + ' ' + (c.getAttribute('placeholder') || '') + ' ' + (c.innerText || '')).toLowerCase();
                        return lbl.includes(slotName);
                      });
                      if (!match) return 'not_found';
                      var curTxt = '';
                      if (match.tagName === 'SELECT') {
                        var opt = (match.options && match.selectedIndex >= 0) ? match.options[match.selectedIndex] : null;
                        curTxt = (((opt && opt.textContent) || '') + ' ' + (match.value || '')).replace(/\s+/g, ' ').trim().toLowerCase();
                      } else {
                        curTxt = ((match.value || '') + ' ' + (match.innerText || match.textContent || '')).replace(/\s+/g, ' ').trim().toLowerCase();
                      }
                      var ok = aliases.some(function(a) {
                        var al = a.toLowerCase();
                        return curTxt === al || curTxt.startsWith(al + ' ') || curTxt.endsWith(' ' + al) || curTxt.includes(' ' + al + ' ');
                      });
                      return ok ? 'done' : 'retry';
                    })();
                    """.trimIndent()
                )
                if (verified == "done") return true
                if (attempt < 2) waitTick(140L)
            }
            return false
        }

        // Strict Order Pass 2: 1. Month -> verify -> 2. Day -> verify -> 3. Year -> verify
        val fallbackValues = mapOf(
            "month" to month.toString().padStart(2, '0'),
            "day" to day.toString().padStart(2, '0'),
            "year" to year.toString()
        )
        for ((slotName, aliases, _) in slotOrderSpecs) {
            selectAndVerifyDobSlot(slotName, aliases, fallbackValues[slotName].orEmpty())
            waitTick(90L)
        }

        // Final consistency check: if selecting Year cleared Month or Day in React, re-apply them immediately
        val finalVerify = evalJsJson(
            """
            (function() {
              var mAliases = ${JSONArray(monthAliases)};
              var dAliases = ${JSONArray(dayAliases)};
              var yAliases = ${JSONArray(yearAliases)};
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                };
                visit(document);
                return out;
              };
              var checkSlot = function(slotName, aliases) {
                var el = queryDeep('[data-at-dob-slot="' + slotName + '"]')[0];
                if (!el) return true;
                var curTxt = '';
                if (el.tagName === 'SELECT') {
                  var opt = (el.options && el.selectedIndex >= 0) ? el.options[el.selectedIndex] : null;
                  curTxt = (((opt && opt.textContent) || '') + ' ' + (el.value || '')).replace(/\s+/g, ' ').trim().toLowerCase();
                } else {
                  curTxt = ((el.value || '') + ' ' + (el.innerText || el.textContent || '')).replace(/\s+/g, ' ').trim().toLowerCase();
                }
                return aliases.some(function(a) {
                  var al = a.toLowerCase();
                  return curTxt === al || curTxt.startsWith(al + ' ') || curTxt.endsWith(' ' + al) || curTxt.includes(' ' + al + ' ');
                });
              };
              return JSON.stringify({
                monthOk: checkSlot('month', mAliases),
                dayOk: checkSlot('day', dAliases),
                yearOk: checkSlot('year', yAliases)
              });
            })();
            """.trimIndent()
        )
        if (finalVerify != null) {
            if (!finalVerify.optBoolean("monthOk", true)) {
                selectAndVerifyDobSlot("month", monthAliases, fallbackValues["month"].orEmpty())
            }
            if (!finalVerify.optBoolean("dayOk", true)) {
                selectAndVerifyDobSlot("day", dayAliases, fallbackValues["day"].orEmpty())
            }
            if (!finalVerify.optBoolean("yearOk", true)) {
                selectAndVerifyDobSlot("year", yearAliases, fallbackValues["year"].orEmpty())
            }
        }
    }

    private suspend fun isDetailsNameInputEmpty(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) { return; }
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                };
                visit(document);
                return out;
              };
              var isVisible = function(n) {
                if (!n) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r.width > 12 && r.height > 8;
              };
              var body = ((document.body && document.body.innerText) || '').toLowerCase();
              var isDetails = body.includes('edit your meta ai details') || body.includes('name (optional)');
              if (!isDetails) return JSON.stringify({ isDetails: false, empty: false });
              var inputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"])')
                .filter(function(i) { return isVisible(i) && !i.disabled && !i.readOnly; });
              var anyEmpty = inputs.some(function(i) { return !String(i.value || '').trim(); });
              return JSON.stringify({ isDetails: true, empty: anyEmpty });
            })();
            """.trimIndent()
        ) ?: return false
        return res.optBoolean("isDetails") && res.optBoolean("empty")
    }

    private suspend fun detectDetailsNameNotAllowedError(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var body = ((document.body && document.body.innerText) || '').toLowerCase();
              var parts = [body];
              var collectAlerts = function(root) {
                if (!root || !root.querySelectorAll) return;
                try {
                  var nodes = root.querySelectorAll('[role="alert"], [aria-live], [aria-invalid="true"], span, p');
                  for (var i = 0; i < nodes.length; i++) {
                    var n = nodes[i];
                    var t = (n.innerText || n.textContent || '').toLowerCase().trim();
                    if (t && (t.includes('name') || t.includes('block') || t.includes('allowed') || n.matches('[role="alert"], [aria-live]'))) {
                      parts.push(t);
                    }
                    if (n.getAttribute && n.getAttribute('aria-invalid') === 'true' && n.parentElement) {
                      parts.push((n.parentElement.innerText || n.parentElement.textContent || '').toLowerCase());
                      if (n.parentElement.parentElement) {
                        parts.push((n.parentElement.parentElement.innerText || n.parentElement.parentElement.textContent || '').toLowerCase());
                      }
                    }
                  }
                } catch (e) {}
                try {
                  var all = root.querySelectorAll('*');
                  for (var j = 0; j < Math.min(all.length, 460); j++) {
                    if (all[j] && all[j].shadowRoot) collectAlerts(all[j].shadowRoot);
                  }
                } catch (e) {}
              };
              collectAlerts(document);
              return JSON.stringify({ combined: parts.join(' ').trim() });
            })();
            """.trimIndent()
        ) ?: return false
        return isNameNotAllowedText(res.optString("combined", ""))
    }

    private suspend fun detectDetailsUsernameError(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var body = ((document.body && document.body.innerText) || '').toLowerCase();
              var alerts = Array.from(document.querySelectorAll('[role="alert"], [aria-live], [aria-invalid="true"]'))
                .map(function(el) { return (el.innerText || el.textContent || '').toLowerCase(); })
                .join(' ');
              return JSON.stringify({ combined: (body + ' ' + alerts).trim() });
            })();
            """.trimIndent()
        ) ?: return false
        return isUsernameNotAllowedText(res.optString("combined", ""))
    }

    private fun generateDistinctRealisticName(tried: MutableSet<String>): String {
        repeat(24) {
            val cand = "${FIRST_NAMES.random()} ${LAST_NAMES.random()}"
            if (tried.add(cand)) return cand
        }
        val fallback = "${FIRST_NAMES.random()} ${LAST_NAMES.random()}"
        tried.add(fallback)
        return fallback
    }

    private suspend fun fillDetailsNameAndReadUsername(
        displayName: String,
        desiredUsername: String = generateRealisticUsername(displayName),
        forceReplaceUsername: Boolean = false
    ): String {
        val nameQuoted = JSONObject.quote(displayName)
        val userQuoted = JSONObject.quote(desiredUsername)
        val replaceUserFlag = if (forceReplaceUsername) "true" else "false"
        var lastUsername = ""

        repeat(5) { attempt ->
            checkNotStopped()
            val res = evalJsJson(
                """
                (function() {
                  var val = $nameQuoted;
                  var desiredUser = $userQuoted;
                  var forceUser = $replaceUserFlag;
                  var queryDeep = function(sel) {
                    var out = [];
                    var visit = function(root) {
                      if (!root || typeof root.querySelectorAll !== 'function') return;
                      try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) { return; }
                      var all = root.querySelectorAll('*');
                      for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    };
                    visit(document);
                    return out;
                  };
                  var isVisible = function(n) {
                    if (!n) return false;
                    var cur = n;
                    while (cur && cur.nodeType === 1) {
                      var st = window.getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                      cur = cur.parentElement;
                    }
                    var r = n.getBoundingClientRect();
                    return r.width > 12 && r.height > 8;
                  };
                  var getMeta = function(i) {
                    var parts = [
                      i.name || '',
                      i.id || '',
                      i.placeholder || '',
                      i.getAttribute('aria-label') || '',
                      i.getAttribute('autocomplete') || ''
                    ];
                    var labelledBy = i.getAttribute('aria-labelledby');
                    if (labelledBy) {
                      labelledBy.split(/\s+/).forEach(function(lid) {
                        var le = document.getElementById(lid);
                        if (le) parts.push(le.innerText || le.textContent || '');
                      });
                    }
                    if (i.id) {
                      try {
                        var forLbl = document.querySelector('label[for="' + CSS.escape(i.id) + '"]');
                        if (forLbl) parts.push(forLbl.innerText || forLbl.textContent || '');
                      } catch(e) {}
                    }
                    var wrapLbl = i.closest && i.closest('label');
                    if (wrapLbl) parts.push(wrapLbl.innerText || wrapLbl.textContent || '');
                    var p = i.parentElement;
                    for (var depth = 0; depth < 3 && p; depth++) {
                      var nestedInputs = p.querySelectorAll ? p.querySelectorAll('input').length : 99;
                      if (nestedInputs <= 1) {
                        parts.push(p.innerText || p.textContent || '');
                      }
                      p = p.parentElement;
                    }
                    return parts.join(' ').replace(/\s+/g, ' ').toLowerCase();
                  };

                  var setReactVal = function(el, text) {
                    $JS_SCROLL_IF_NEEDED
                    scrollIfOffscreen(el);
                    safeFocusNoScroll(el);
                    var setter = (Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value') || {}).set;
                    try { if (el._valueTracker && el._valueTracker.setValue) el._valueTracker.setValue('__clear__'); } catch(e) {}
                    if (setter) setter.call(el, ''); else el.value = '';
                    try {
                      el.dispatchEvent(new InputEvent('input', { bubbles: true, cancelable: true, composed: true, inputType: 'deleteContentBackward', data: null }));
                    } catch(e) {
                      el.dispatchEvent(new Event('input', { bubbles: true }));
                    }
                    try { if (el._valueTracker && el._valueTracker.setValue) el._valueTracker.setValue(''); } catch(e) {}
                    if (setter) setter.call(el, text); else el.value = text;
                    try {
                      el.dispatchEvent(new InputEvent('input', { bubbles: true, cancelable: true, composed: true, inputType: 'insertText', data: text }));
                    } catch(e) {
                      el.dispatchEvent(new Event('input', { bubbles: true }));
                    }
                    el.dispatchEvent(new Event('change', { bubbles: true }));
                    try { el.dispatchEvent(new Event('blur', { bubbles: true })); } catch(e) {}
                  };

                  var inputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"])')
                    .filter(isVisible);

                  var nInput = inputs.find(function(i) {
                    if (i.disabled || i.readOnly) return false;
                    var m = getMeta(i);
                    return m.includes('name (optional)') || m.includes('full name') || m.includes('display name') ||
                      (m.includes('name') && !m.includes('username'));
                  });
                  var uInput = inputs.find(function(i) {
                    if (i === nInput) return false;
                    var m = getMeta(i);
                    return m.includes('username') || m.includes('user name') || m.includes('handle');
                  });
                  if (!uInput && inputs.length >= 2) {
                    uInput = inputs.find(function(i) { return i !== nInput; }) || inputs[0];
                  }

                  if (!nInput) {
                    nInput = inputs.find(function(i) {
                      if (i === uInput || i.disabled || i.readOnly) return false;
                      var m = getMeta(i);
                      return m.includes('optional');
                    }) || inputs.find(function(i) {
                      return i !== uInput && !i.disabled && !i.readOnly;
                    });
                  }

                  var username = uInput ? String(uInput.value || '').trim() : '';
                  var filledUsername = false;
                  if (uInput && !uInput.disabled && !uInput.readOnly && (forceUser || username.length < 3)) {
                    setReactVal(uInput, desiredUser);
                    username = String(uInput.value || '').trim();
                    filledUsername = true;
                  }

                  if (!nInput) {
                    return JSON.stringify({
                      username: username,
                      hasEditableUsername: !!(uInput && !uInput.disabled && !uInput.readOnly),
                      filledUsername: filledUsername,
                      nameFound: false,
                      retained: false,
                      inputCount: inputs.length
                    });
                  }

                  setReactVal(nInput, val);

                  return JSON.stringify({
                    username: username,
                    hasEditableUsername: !!(uInput && !uInput.disabled && !uInput.readOnly),
                    filledUsername: filledUsername,
                    nameFound: true,
                    value: String(nInput.value || ''),
                    inputCount: inputs.length
                  });
                })();
                """.trimIndent()
            )
            if (res != null) {
                val u = res.optString("username", "").trim()
                if (u.isNotEmpty()) lastUsername = u
                if (res.optBoolean("nameFound")) {
                    waitTick(180L)
                    val verified = evalJsJson(
                        """
                        (function() {
                          var val = $nameQuoted;
                          var needUserCheck = ${if (res.optBoolean("hasEditableUsername")) "true" else "false"};
                          var queryDeep = function(sel) {
                            var out = [];
                            var visit = function(root) {
                              if (!root || typeof root.querySelectorAll !== 'function') return;
                              try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) { return; }
                              var all = root.querySelectorAll('*');
                              for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                            };
                            visit(document);
                            return out;
                          };
                          var inputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"])');
                          var matched = inputs.some(function(i) { return String(i.value || '').trim() === val.trim(); });
                          var userInput = inputs.find(function(i) {
                            var cur = String(i.value || '').trim();
                            return cur.length >= 3 && cur !== val.trim();
                          });
                          return JSON.stringify({
                            matched: matched && (!needUserCheck || !!userInput),
                            username: userInput ? String(userInput.value || '').trim() : ''
                          });
                        })();
                        """.trimIndent()
                    )
                    val verifiedUser = verified?.optString("username", "")?.trim().orEmpty()
                    if (verifiedUser.isNotEmpty()) lastUsername = verifiedUser
                    if (verified?.optBoolean("matched") == true) {
                        return lastUsername.ifBlank { desiredUsername }
                    }
                }
            }
            if (attempt < 4) waitTick(180L)
        }
        throw IllegalStateException("Could not fill Name (Optional) and Username fields on Meta AI details page")
    }

    private suspend fun performHumanTouchScroll(
        scrollDown: Boolean = true,
        distanceFraction: Float = 0.42f,
        durationMs: Long = 440L
    ) {
        val wv = webView?.takeIf { isUsableWebView(it) } ?: return
        val metrics = withContext(Dispatchers.Main) {
            if (!isUsableWebView(wv) || wv.width < 20 || wv.height < 40) return@withContext null
            val startX = (wv.width * (0.44f + Random.nextFloat() * 0.12f)).coerceIn(8f, (wv.width - 8).toFloat())
            val span = (wv.height * distanceFraction.coerceIn(0.18f, 0.72f))
            val startY = if (scrollDown) wv.height * 0.74f else wv.height * 0.30f
            val endY = if (scrollDown) {
                (startY - span).coerceAtLeast(wv.height * 0.14f)
            } else {
                (startY + span).coerceAtMost(wv.height * 0.86f)
            }
            Triple(startX, startY, endY)
        } ?: return

        val (baseX, startY, endY) = metrics
        val steps = 10
        val stepDelayMs = (durationMs / steps).coerceIn(22L, 65L)
        val downTime = SystemClock.uptimeMillis()
        val touchPressure = 0.58f + Random.nextFloat() * 0.2f
        val props = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        )

        withContext(Dispatchers.Main) {
            if (!isUsableWebView(wv)) return@withContext
            val downCoords = arrayOf(
                MotionEvent.PointerCoords().apply {
                    x = baseX
                    y = startY
                    pressure = touchPressure
                    size = 0.74f
                    touchMajor = 16f
                    touchMinor = 14f
                }
            )
            val down = MotionEvent.obtain(
                downTime, downTime, MotionEvent.ACTION_DOWN,
                1, props, downCoords, 0, 0, 1.0f, 1.0f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0
            )
            try {
                wv.dispatchTouchEvent(down)
            } catch (_: Throwable) {
            } finally {
                down.recycle()
            }
        }

        for (i in 1..steps) {
            checkNotStopped()
            delay(stepDelayMs)
            val t = i.toFloat() / steps.toFloat()
            val eased = t * (2f - t)
            val curY = startY + (endY - startY) * eased
            val curX = baseX + kotlin.math.sin(t * Math.PI).toFloat() * 6f
            withContext(Dispatchers.Main) {
                if (!isUsableWebView(wv)) return@withContext
                val now = SystemClock.uptimeMillis()
                val moveCoords = arrayOf(
                    MotionEvent.PointerCoords().apply {
                        x = curX
                        y = curY
                        pressure = touchPressure
                        size = 0.74f
                        touchMajor = 16f
                        touchMinor = 14f
                    }
                )
                val move = MotionEvent.obtain(
                    downTime, now, MotionEvent.ACTION_MOVE,
                    1, props, moveCoords, 0, 0, 1.0f, 1.0f, 0, 0,
                    InputDevice.SOURCE_TOUCHSCREEN, 0
                )
                try {
                    wv.dispatchTouchEvent(move)
                } catch (_: Throwable) {
                } finally {
                    move.recycle()
                }
            }
        }

        delay(Random.nextLong(25L, 50L))
        withContext(Dispatchers.Main) {
            if (!isUsableWebView(wv)) return@withContext
            val upTime = SystemClock.uptimeMillis()
            val upCoords = arrayOf(
                MotionEvent.PointerCoords().apply {
                    x = baseX
                    y = endY
                    pressure = touchPressure
                    size = 0.74f
                    touchMajor = 16f
                    touchMinor = 14f
                }
            )
            val up = MotionEvent.obtain(
                downTime, upTime, MotionEvent.ACTION_UP,
                1, props, upCoords, 0, 0, 1.0f, 1.0f, 0, 0,
                InputDevice.SOURCE_TOUCHSCREEN, 0
            )
            try {
                wv.dispatchTouchEvent(up)
            } catch (_: Throwable) {
            } finally {
                up.recycle()
            }
        }
    }

    // AI Glasses warmup removed per workflow specification; navigate directly to Meta AI.

    private suspend fun tapWebViewVerifiedTarget(hit: JSONObject): Boolean {
        if (hit.optString("occludedBy") == "offscreen") return false
        val cx = hit.optDouble("cx", -1.0)
        val cy = hit.optDouble("cy", -1.0)
        val iw = hit.optDouble("iw", 0.0)
        val ih = hit.optDouble("ih", 0.0)
        if (cx <= 0.0 || cy <= 0.0 || iw <= 0.0 || ih <= 0.0) return false
        tapWebViewAtCssPoint(
            cx = cx,
            cy = cy,
            innerW = iw,
            innerH = ih,
            leftCss = hit.optDouble("left", -1.0),
            topCss = hit.optDouble("top", -1.0),
            rightCss = hit.optDouble("right", -1.0),
            bottomCss = hit.optDouble("bottom", -1.0)
        )
        return true
    }

    private suspend fun tapWebViewAtCssPoint(
        cx: Double,
        cy: Double,
        innerW: Double,
        innerH: Double,
        leftCss: Double = -1.0,
        topCss: Double = -1.0,
        rightCss: Double = -1.0,
        bottomCss: Double = -1.0
    ) {
        var wv = webView?.takeIf { isUsableWebView(it) }
            ?: runCatching { awaitMountedWebView(2_000L) }.getOrNull()
            ?: return
        if (innerW <= 0.0 || innerH <= 0.0) return
        val jitterX = (Random.nextFloat() - 0.5f) * 2.0f
        val jitterY = (Random.nextFloat() - 0.5f) * 2.0f
        val touchPressure = 0.56f + Random.nextFloat() * 0.24f
        val touchMajorPx = 14f + Random.nextFloat() * 7f
        val touchMinorPx = touchMajorPx * (0.86f + Random.nextFloat() * 0.14f)
        var coords = withContext(Dispatchers.Main) {
            if (!isUsableWebView(wv) || wv.width < 10 || wv.height < 10) return@withContext null
            runCatching {
                // Do NOT call wv.requestFocus() here: in 4-tab Grid mode, concurrent tabs calling requestFocus()
                // steal focus from sibling WebViews mid-tap and dismiss menus/dialogs or miss clicks.
                ViewportConfig.computeSafeTapPoint(
                    cxCss = cx,
                    cyCss = cy,
                    leftCss = leftCss,
                    topCss = topCss,
                    rightCss = rightCss,
                    bottomCss = bottomCss,
                    innerW = innerW,
                    innerH = innerH,
                    viewWidthPx = wv.width,
                    viewHeightPx = wv.height,
                    jitterX = jitterX,
                    jitterY = jitterY
                )?.let { it.x to it.y }
            }.getOrNull()
        }
        if (coords == null) {
            delay(35)
            wv = webView?.takeIf { isUsableWebView(it) } ?: return
            coords = withContext(Dispatchers.Main) {
                if (!isUsableWebView(wv) || wv.width < 10 || wv.height < 10) return@withContext null
                runCatching {
                    ViewportConfig.computeSafeTapPoint(
                        cxCss = cx,
                        cyCss = cy,
                        leftCss = leftCss,
                        topCss = topCss,
                        rightCss = rightCss,
                        bottomCss = bottomCss,
                        innerW = innerW,
                        innerH = innerH,
                        viewWidthPx = wv.width,
                        viewHeightPx = wv.height,
                        jitterX = jitterX,
                        jitterY = jitterY
                    )?.let { it.x to it.y }
                }.getOrNull()
            } ?: return
        }
        val downTime = SystemClock.uptimeMillis()
        withContext(Dispatchers.Main) {
            if (!isUsableWebView(wv)) return@withContext
            val props = arrayOf(
                MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            )
            val pCoords = arrayOf(
                MotionEvent.PointerCoords().apply {
                    x = coords.first
                    y = coords.second
                    pressure = touchPressure
                    size = 0.72f
                    touchMajor = touchMajorPx
                    touchMinor = touchMinorPx
                }
            )
            val down = MotionEvent.obtain(
                downTime,
                downTime,
                MotionEvent.ACTION_DOWN,
                1,
                props,
                pCoords,
                0,
                0,
                1.0f,
                1.0f,
                0,
                0,
                InputDevice.SOURCE_TOUCHSCREEN,
                0
            )
            try {
                wv.dispatchTouchEvent(down)
            } catch (_: Throwable) {
            } finally {
                down.recycle()
            }
        }
        delay(Random.nextLong(16L, 30L))
        withContext(Dispatchers.Main) {
            if (!isUsableWebView(wv)) return@withContext
            val upTime = SystemClock.uptimeMillis()
            val props = arrayOf(
                MotionEvent.PointerProperties().apply {
                    id = 0
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            )
            val pCoords = arrayOf(
                MotionEvent.PointerCoords().apply {
                    x = coords.first
                    y = coords.second
                    pressure = touchPressure
                    size = 0.72f
                    touchMajor = touchMajorPx
                    touchMinor = touchMinorPx
                }
            )
            val up = MotionEvent.obtain(
                downTime,
                upTime,
                MotionEvent.ACTION_UP,
                1,
                props,
                pCoords,
                0,
                0,
                1.0f,
                1.0f,
                0,
                0,
                InputDevice.SOURCE_TOUCHSCREEN,
                0
            )
            try {
                wv.dispatchTouchEvent(up)
            } catch (_: Throwable) {
            } finally {
                up.recycle()
            }
        }
    }

    private suspend fun pressEnterOnWebView() {
        val wv = webView?.takeIf { isUsableWebView(it) } ?: return
        withContext(Dispatchers.Main) {
            if (!isUsableWebView(wv)) return@withContext
            runCatching {
                wv.isFocusable = true
                wv.isFocusableInTouchMode = true
                wv.requestFocus()
                wv.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                wv.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            }
        }
    }

    private suspend fun typeDigitsViaKeyEvents(
        digits: String,
        initialDelayMs: Long = 50L,
        perDigitDelayMs: Long = 45L
    ) {
        val wv = webView?.takeIf { isUsableWebView(it) } ?: return
        withContext(Dispatchers.Main) {
            if (!isUsableWebView(wv)) return@withContext
            runCatching {
                wv.isFocusable = true
                wv.isFocusableInTouchMode = true
                if (!wv.hasFocus()) wv.requestFocus()
            }
        }
        delay(initialDelayMs)
        for (ch in digits) {
            checkNotStopped()
            val keyCode = when (ch) {
                '0' -> KeyEvent.KEYCODE_0
                '1' -> KeyEvent.KEYCODE_1
                '2' -> KeyEvent.KEYCODE_2
                '3' -> KeyEvent.KEYCODE_3
                '4' -> KeyEvent.KEYCODE_4
                '5' -> KeyEvent.KEYCODE_5
                '6' -> KeyEvent.KEYCODE_6
                '7' -> KeyEvent.KEYCODE_7
                '8' -> KeyEvent.KEYCODE_8
                '9' -> KeyEvent.KEYCODE_9
                else -> continue
            }
            withContext(Dispatchers.Main) {
                if (!isUsableWebView(wv)) return@withContext
                runCatching {
                    val ic = wv.onCreateInputConnection(EditorInfo())
                    val committed = ic?.commitText(ch.toString(), 1) == true
                    if (!committed) {
                        val downTime = SystemClock.uptimeMillis()
                        val flags = KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
                        val down = KeyEvent(
                            downTime,
                            downTime,
                            KeyEvent.ACTION_DOWN,
                            keyCode,
                            0,
                            0,
                            KeyCharacterMap.VIRTUAL_KEYBOARD,
                            0,
                            flags,
                            InputDevice.SOURCE_KEYBOARD
                        )
                        val up = KeyEvent(
                            downTime,
                            downTime + 12L,
                            KeyEvent.ACTION_UP,
                            keyCode,
                            0,
                            0,
                            KeyCharacterMap.VIRTUAL_KEYBOARD,
                            0,
                            flags,
                            InputDevice.SOURCE_KEYBOARD
                        )
                        wv.dispatchKeyEvent(down)
                        wv.dispatchKeyEvent(up)
                    }
                }
            }
            delay(perDigitDelayMs)
        }
    }

    private suspend fun clearFocusedInputViaKeyEvents(count: Int = 8, moveToEnd: Boolean = true) {
        val wv = webView?.takeIf { isUsableWebView(it) } ?: return
        withContext(Dispatchers.Main) {
            if (!isUsableWebView(wv)) return@withContext
            runCatching {
                val flags = KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
                if (moveToEnd) {
                    val tEnd = SystemClock.uptimeMillis()
                    wv.dispatchKeyEvent(
                        KeyEvent(
                            tEnd, tEnd, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MOVE_END,
                            0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, InputDevice.SOURCE_KEYBOARD
                        )
                    )
                    wv.dispatchKeyEvent(
                        KeyEvent(
                            tEnd, tEnd + 8L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MOVE_END,
                            0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, InputDevice.SOURCE_KEYBOARD
                        )
                    )
                }
                val ic = wv.onCreateInputConnection(EditorInfo())
                if (ic != null) {
                    ic.deleteSurroundingText(count, 1)
                }
                repeat(count) {
                    val tDel = SystemClock.uptimeMillis()
                    wv.dispatchKeyEvent(
                        KeyEvent(
                            tDel, tDel, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL,
                            0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, InputDevice.SOURCE_KEYBOARD
                        )
                    )
                    wv.dispatchKeyEvent(
                        KeyEvent(
                            tDel, tDel + 8L, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL,
                            0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, flags, InputDevice.SOURCE_KEYBOARD
                        )
                    )
                }
            }
        }
    }

    private suspend fun fillOtpCode(
        code: String,
        slowHumanMode: Boolean = false,
        requireMuseHost: Boolean = false
    ): Boolean {
        val cleanCode = code.filter { it.isDigit() }
        if (cleanCode.length < 4) return false
        val startUrl = getWebViewUrl()
        if (!isSafeOtpTargetUrl(startUrl, requireMuseHost = requireMuseHost)) {
            return false
        }
        val codeQuoted = JSONObject.quote(cleanCode)
        val useBlurAfter = if (slowHumanMode) "false" else "true"
        val requireMuseJs = if (requireMuseHost) "true" else "false"
        val maxAttempts = 4
        val otpCollectHelperJs = """
          var bodyLower = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
          var queryDeep = function(sel) {
            var out = [];
            var seen = typeof Set !== 'undefined' ? new Set() : null;
            var visit = function(root) {
              if (!root || typeof root.querySelectorAll !== 'function') return;
              try {
                var hits = root.querySelectorAll(sel);
                for (var h = 0; h < hits.length; h++) {
                  if (!seen || !seen.has(hits[h])) {
                    if (seen) seen.add(hits[h]);
                    out.push(hits[h]);
                  }
                }
              } catch(e) {}
              var all = root.querySelectorAll('*');
              for (var i = 0; i < Math.min(all.length, 360); i++) {
                if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                if (all[i] && all[i].tagName === 'IFRAME') {
                  try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                }
              }
            };
            visit(document);
            return out;
          };
          var getFieldMeta = function(el) {
            var labelTxt = '';
            try {
              if (el.id) {
                var forLbl = document.querySelector('label[for="' + CSS.escape(el.id) + '"]');
                if (forLbl) labelTxt += ' ' + (forLbl.innerText || forLbl.textContent || '');
              }
              var lbl = el.closest && el.closest('label');
              if (lbl) labelTxt += ' ' + (lbl.innerText || lbl.textContent || '');
            } catch(e) {}
            return ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '') + ' ' + (el.getAttribute('data-testid') || '') + ' ' + labelTxt).toLowerCase();
          };
          var isOtpPrompt = bodyLower.includes('enter your code') ||
            bodyLower.includes('enter code') ||
            bodyLower.includes('enter the code') ||
            bodyLower.includes('to confirm your account') ||
            bodyLower.includes('confirmation code') ||
            bodyLower.includes('6-digit code') ||
            bodyLower.includes('6-digit') ||
            bodyLower.includes('get your code') ||
            bodyLower.includes('authentication app') ||
            bodyLower.includes('check your email') ||
            bodyLower.includes('we sent a code') ||
            bodyLower.includes('we sent') ||
            bodyLower.includes('resend code') ||
            bodyLower.includes('verify your email') ||
            bodyLower.includes('security code') ||
            bodyLower.includes('one-time code') ||
            bodyLower.includes('use password instead') ||
            bodyLower.includes('remember this device') ||
            bodyLower.includes('passcode');
          var isOtpOverlayInput = function(el) {
            if (!el || el.tagName !== 'INPUT') return false;
            var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
            var im = (el.getAttribute('inputmode') || '').toLowerCase();
            var meta = getFieldMeta(el);
            return ac === 'one-time-code' || el.maxLength === 6 ||
              (isOtpPrompt && (im === 'numeric' || meta.includes('code') || meta.includes('otp') || meta.includes('digit') || meta.includes('passcode')));
          };
          var isRendered = function(n, allowTransparentOverlay) {
            if (!n || !n.isConnected) return false;
            if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
            var cur = n;
            while (cur && cur.nodeType === 1) {
              var st = window.getComputedStyle(cur);
              if (st.display === 'none' || st.visibility === 'hidden') return false;
              if (!allowTransparentOverlay && parseFloat(st.opacity || '1') < 0.05) return false;
              cur = cur.parentElement;
            }
            var r = n.getBoundingClientRect();
            if (allowTransparentOverlay) {
              return r && r.width >= 1 && r.height >= 1;
            }
            return r && r.width > 4 && r.height > 4;
          };
          var rawCandidateInputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"]):not([type="search"]):not([type="file"])')
            .filter(function(el) {
              if (el.disabled || el.readOnly) return false;
              return isRendered(el, isOtpOverlayInput(el));
            });
          var smallDigitGroup = rawCandidateInputs.filter(function(el) {
            var r = el.getBoundingClientRect();
            var t = (el.type || '').toLowerCase();
            var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
            var meta = getFieldMeta(el);
            if (t === 'email' || ac === 'email' || ac === 'username') return false;
            if (meta.includes('email') || meta.includes('ask') || meta.includes('search') || meta.includes('chat')) return false;
            return r && r.width > 4 && r.height > 4 && r.width <= 125 && r.height <= 125;
          });
          var editableCells = queryDeep('[contenteditable="true"], [role="textbox"]').filter(function(el) {
            if (el.tagName === 'TEXTAREA' || el.tagName === 'INPUT') return false;
            if (!isRendered(el, false) || el.getAttribute('aria-disabled') === 'true') return false;
            var meta = getFieldMeta(el);
            if (meta.includes('ask') || meta.includes('search') || meta.includes('chat') || meta.includes('email')) return false;
            var r = el.getBoundingClientRect();
            return (r && r.width <= 125 && r.height <= 125) || meta.includes('code') || meta.includes('otp') || meta.includes('digit');
          });
          var hasMultiDigitBoxes = smallDigitGroup.length >= 4 || editableCells.length >= 4;
          var isExcludedNonOtp = function(el) {
            var tag = (el.tagName || '').toUpperCase();
            if (tag === 'TEXTAREA') return true;
            var t = (el.type || '').toLowerCase();
            var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
            var im = (el.getAttribute('inputmode') || '').toLowerCase();
            var role = (el.getAttribute('role') || '').toLowerCase();
            var meta = getFieldMeta(el);
            if (meta.includes('device') && !meta.includes('code')) return true;
            if (role === 'searchbox' || role === 'combobox') return true;
            if (meta.includes('ask') || meta.includes('anything') || meta.includes('message') || meta.includes('prompt') || meta.includes('chat') || meta.includes('search') || meta.includes('imagine')) return true;
            if (t === 'email' || ac === 'email' || ac === 'username' || im === 'email') return true;
            if (meta.includes('email') || meta.includes('username')) return true;
            if (ac === 'one-time-code' || el.maxLength === 1 || el.maxLength === 6 || im === 'numeric' || im === 'decimal' || t === 'number') return false;
            if (meta.includes('code') || meta.includes('otp') || meta.includes('passcode') || meta.includes('verification') || meta.includes('digit') || meta.includes('pin')) return false;
            if (hasMultiDigitBoxes && smallDigitGroup.indexOf(el) >= 0) return false;
            if (isOtpPrompt && !meta.includes('mobile number') && !meta.includes('phone') && !meta.includes('contact')) return false;
            if (t === 'tel' || ac === 'tel') return true;
            return meta.includes('mobile number') || meta.includes('phone') || meta.includes('contact');
          };
          var rawInputs = rawCandidateInputs.length > 0 ? rawCandidateInputs : editableCells;
          var allInputs = smallDigitGroup.length >= 4
            ? smallDigitGroup
            : (rawCandidateInputs.length > 0
                ? rawCandidateInputs.filter(function(el) { return !isExcludedNonOtp(el); })
                : editableCells);
          var readFieldDigits = function(el) {
            var v = (el.tagName === 'INPUT') ? (el.value || '') : (el.innerText || el.textContent || '');
            return String(v).replace(/\D+/g, '');
          };
        """.trimIndent()

        if (slowHumanMode) {
            // Physically click & focus the FIRST OTP box so Chromium binds InputConnection cleanly
            val preTarget = evalJsJson(
                """
                (function() {
                  var uLower = (window.location.href || '').toLowerCase();
                  if ($requireMuseJs && (!uLower.includes('muse.ai') || uLower.includes('meta.ai') || uLower.includes('meta.com'))) {
                    return JSON.stringify({ ok: false, wrongHost: true });
                  }
                  $otpCollectHelperJs
                  var target = allInputs[0];
                  if (!target) return JSON.stringify({ ok: false });
                  $JS_SCROLL_IF_NEEDED
                  scrollIfOffscreen(target);
                  safeFocusNoScroll(target);
                  try { target.click(); } catch(e) {}
                  var r = target.getBoundingClientRect();
                  var vv = window.visualViewport;
                  var ox = vv ? (vv.offsetLeft || 0) : 0;
                  var oy = vv ? (vv.offsetTop || 0) : 0;
                  var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                  var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                  return JSON.stringify({ ok: true, cx: r.left + r.width / 2 - ox, cy: r.top + r.height / 2 - oy, iw: iw, ih: ih });
                })();
                """.trimIndent()
            )
            if (preTarget?.optBoolean("wrongHost") == true) return false
            if (preTarget?.optBoolean("ok") == true) {
                val cx = preTarget.optDouble("cx", -1.0)
                val cy = preTarget.optDouble("cy", -1.0)
                val iw = preTarget.optDouble("iw", 0.0)
                val ih = preTarget.optDouble("ih", 0.0)
                if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                    tapWebViewAtCssPoint(cx, cy, iw, ih)
                    waitTick(140L)
                }
            }
        }

        val jsFillScript = """
            (function() {
              var otp = $codeQuoted;
              var blurAfter = $useBlurAfter;
              var uLower = (window.location.href || '').toLowerCase();
              if ($requireMuseJs && (!uLower.includes('muse.ai') || uLower.includes('meta.ai') || uLower.includes('meta.com'))) {
                return JSON.stringify({ ok: false, count: 0, mode: 'wrong_host' });
              }
              $otpCollectHelperJs
              var singleChar = allInputs.filter(function(el) { return el.maxLength === 1 || el.getAttribute('maxlength') === '1'; });
              var otpNamed = allInputs.filter(function(el) {
                var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                var im = (el.getAttribute('inputmode') || '').toLowerCase();
                var meta = getFieldMeta(el);
                return ac === 'one-time-code' || im === 'numeric' || im === 'decimal' || el.maxLength === 6 ||
                  meta.includes('code') || meta.includes('otp') || meta.includes('passcode') || meta.includes('verification') || meta.includes('digit');
              });

              var hasChatBarOrLogin = uLower.includes('meta.ai') && !uLower.includes('auth.meta.com') &&
                (!!document.querySelector('textarea') || bodyLower.includes('ask anything') || bodyLower.includes('message meta ai') ||
                  Array.from(document.querySelectorAll('a, button, [role="button"]')).some(function(b) {
                    var t = (b.innerText || b.textContent || '').trim().toLowerCase();
                    return t === 'log in' || t === 'sign in';
                  }));
              var hasNonEditContactPrompt = (bodyLower.includes('mobile number or email') && !bodyLower.includes('edit mobile number or email')) ||
                bodyLower.includes('log in or create an account') ||
                bodyLower.includes('log in with your meta account');
              if (!isOtpPrompt && otpNamed.length === 0 && singleChar.length === 0 && !hasMultiDigitBoxes &&
                  (hasNonEditContactPrompt || hasChatBarOrLogin || uLower.includes('/checkpoints'))) {
                return JSON.stringify({ ok: false, count: 0, mode: 'wrong_screen' });
              }

              $JS_SCROLL_IF_NEEDED
              var clickAndFocusBox = function(el) {
                safeFocusNoScroll(el);
                var win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
                var r = el.getBoundingClientRect();
                var cx = r.left + Math.max(2, r.width / 2);
                var cy = r.top + Math.max(2, r.height / 2);
                var mOpts = { bubbles: true, cancelable: true, composed: true, view: win, clientX: cx, clientY: cy, button: 0 };
                try { el.dispatchEvent(new win.PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, mOpts))); } catch(e) {}
                try { el.dispatchEvent(new win.MouseEvent('mousedown', mOpts)); } catch(e) {}
                try { el.dispatchEvent(new win.PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, mOpts))); } catch(e) {}
                try { el.dispatchEvent(new win.MouseEvent('mouseup', mOpts)); } catch(e) {}
                try { el.click(); } catch(e) {}
                safeFocusNoScroll(el);
              };

              var setVal = function(el, val) {
                clickAndFocusBox(el);
                var win = (el.ownerDocument && el.ownerDocument.defaultView) || window;
                var doc = el.ownerDocument || document;
                var ch = val ? val.charAt(val.length - 1) : '';
                var chCode = ch ? ch.charCodeAt(0) : 0;
                var digitCode = (ch >= '0' && ch <= '9') ? ('Digit' + ch) : '';
                try {
                  el.dispatchEvent(new win.KeyboardEvent('keydown', { bubbles: true, cancelable: true, key: ch, code: digitCode, keyCode: chCode, which: chCode }));
                } catch(e) {}
                if (el.tagName !== 'INPUT') {
                  try {
                    el.dispatchEvent(new win.InputEvent('beforeinput', { bubbles: true, cancelable: true, composed: true, inputType: 'insertText', data: val }));
                  } catch(e) {}
                  el.textContent = val;
                  try {
                    el.dispatchEvent(new win.InputEvent('input', { bubbles: true, cancelable: true, composed: true, inputType: 'insertText', data: val }));
                  } catch(e) {
                    el.dispatchEvent(new win.Event('input', { bubbles: true }));
                  }
                  el.dispatchEvent(new win.Event('change', { bubbles: true }));
                  return;
                }
                var setter = (Object.getOwnPropertyDescriptor(win.HTMLInputElement.prototype, 'value') || {}).set;
                var trackerVal = String(el.value || '');
                try { if (el._valueTracker && el._valueTracker.setValue) el._valueTracker.setValue(trackerVal === val ? '__reset__' : ''); } catch(e) {}
                var execOk = false;
                if (!blurAfter && val && typeof doc.execCommand === 'function') {
                  try {
                    if (typeof el.select === 'function') el.select();
                    execOk = !!doc.execCommand('insertText', false, val);
                  } catch(e) { execOk = false; }
                }
                if (!execOk || String(el.value || '').replace(/\s+/g, '') !== val) {
                  try {
                    el.dispatchEvent(new win.InputEvent('beforeinput', { bubbles: true, cancelable: true, composed: true, inputType: val ? 'insertText' : 'deleteContentBackward', data: val }));
                  } catch(e) {}
                  if (setter) setter.call(el, val); else el.value = val;
                  try {
                    el.dispatchEvent(new win.InputEvent('input', { bubbles: true, cancelable: true, composed: true, inputType: val ? 'insertText' : 'deleteContentBackward', data: val }));
                  } catch(e) {
                    el.dispatchEvent(new win.Event('input', { bubbles: true }));
                  }
                  el.dispatchEvent(new win.Event('change', { bubbles: true }));
                }
                try {
                  el.dispatchEvent(new win.KeyboardEvent('keypress', { bubbles: true, cancelable: true, key: ch, code: digitCode, keyCode: chCode, charCode: chCode, which: chCode }));
                } catch(e) {}
                try {
                  el.dispatchEvent(new win.KeyboardEvent('keyup', { bubbles: true, cancelable: true, key: ch, code: digitCode, keyCode: chCode, which: chCode }));
                } catch(e) {}
                if (blurAfter) {
                  try { el.dispatchEvent(new win.Event('blur', { bubbles: true })); } catch(e) {}
                }
              };

              var targetBoxes = singleChar.length >= otp.length
                ? singleChar
                : (allInputs.length >= otp.length ? allInputs : null);

              if (targetBoxes && targetBoxes.length >= otp.length) {
                scrollIfOffscreen(targetBoxes[0]);
                clickAndFocusBox(targetBoxes[0]);
                try {
                  var dtMulti = new DataTransfer();
                  dtMulti.setData('text/plain', otp);
                  targetBoxes[0].dispatchEvent(new ClipboardEvent('paste', { bubbles: true, cancelable: true, clipboardData: dtMulti }));
                } catch(e) {}
                var pastedJoin = targetBoxes.slice(0, otp.length).map(readFieldDigits).join('');
                if (pastedJoin !== otp) {
                  for (var i = 0; i < otp.length; i++) setVal(targetBoxes[i], otp[i]);
                }
                var joined = targetBoxes.slice(0, otp.length).map(readFieldDigits).join('');
                return JSON.stringify({ ok: joined === otp, count: targetBoxes.length, mode: 'multi', digits: joined });
              }

              var single = otpNamed[0] || allInputs[0];
              if (single) {
                scrollIfOffscreen(single);
                clickAndFocusBox(single);
                var existing = readFieldDigits(single);
                if (existing && existing !== otp) {
                  setVal(single, '');
                }
                setVal(single, otp);
                if (readFieldDigits(single) !== otp) {
                  try {
                    var dt = new DataTransfer();
                    dt.setData('text/plain', otp);
                    single.dispatchEvent(new ClipboardEvent('paste', { bubbles: true, cancelable: true, clipboardData: dt }));
                  } catch(e) {}
                }
                var singleDigits = readFieldDigits(single);
                return JSON.stringify({ ok: singleDigits === otp, count: allInputs.length, mode: 'single', digits: singleDigits });
              }
              return JSON.stringify({ ok: false, count: 0, mode: 'none' });
            })();
        """.trimIndent()

        repeat(maxAttempts) { attempt ->
            checkNotStopped()
            if (!isSafeOtpTargetUrl(getWebViewUrl(), requireMuseHost = requireMuseHost)) {
                return false
            }
            val res = evalJsJson(jsFillScript)
            val mode = res?.optString("mode")
            if (mode == "wrong_screen" || mode == "wrong_host") {
                return false
            }
            waitTick(if (slowHumanMode) 260L else 160L)
            val confirmEnabled = evalJsJson(
                """
                (function() {
                  $otpCollectHelperJs
                  var btns = queryDeep('button, [role="button"], input[type="submit"]').filter(function(b) { return isRendered(b, false); });
                  var c = btns.find(function(b) {
                    var t = (b.innerText || b.textContent || b.value || '').replace(/\s+/g, ' ').trim().toLowerCase();
                    return t === 'confirm' || t === 'verify' || t === 'continue' || t === 'next' || t === 'done' || t === 'submit';
                  });
                  var digits = allInputs.map(readFieldDigits).join('');
                  var enabled = c ? (!c.disabled && !c.hasAttribute('disabled') && c.getAttribute('aria-disabled') !== 'true') : false;
                  return JSON.stringify({ digitsOk: digits.includes($codeQuoted), hasBtn: !!c, enabled: enabled });
                })();
                """.trimIndent()
            )
            if (res?.optBoolean("ok") == true && confirmEnabled?.optBoolean("digitsOk") == true) {
                val hasBtn = confirmEnabled.optBoolean("hasBtn")
                val btnEnabled = confirmEnabled.optBoolean("enabled")
                if (!hasBtn || btnEnabled) {
                    return true
                }
                // Give React/Vue one extra hydration tick before clearing for native key fallback
                waitTick(280L)
                val recheckBtn = evalJsJson(
                    """
                    (function() {
                      $otpCollectHelperJs
                      var btns = queryDeep('button, [role="button"], input[type="submit"]').filter(function(b) { return isRendered(b, false); });
                      var c = btns.find(function(b) {
                        var t = (b.innerText || b.textContent || b.value || '').replace(/\s+/g, ' ').trim().toLowerCase();
                        return t === 'confirm' || t === 'verify' || t === 'continue' || t === 'next' || t === 'done' || t === 'submit';
                      });
                      var digits = allInputs.map(readFieldDigits).join('');
                      var enabled = c ? (!c.disabled && !c.hasAttribute('disabled') && c.getAttribute('aria-disabled') !== 'true') : false;
                      return JSON.stringify({ digitsOk: digits.includes($codeQuoted), hasBtn: !!c, enabled: enabled });
                    })();
                    """.trimIndent()
                )
                if (recheckBtn?.optBoolean("digitsOk") == true && recheckBtn.optBoolean("enabled") == true) {
                    return true
                }
            }

            // Native Android Tap + InputConnection/KeyEvent typing per box so React/Chromium commits state
            val boxTargets = evalJsJson(
                """
                (function() {
                  $otpCollectHelperJs
                  $JS_SCROLL_IF_NEEDED
                  var uLower2 = (window.location.href || '').toLowerCase();
                  if ($requireMuseJs && (!uLower2.includes('muse.ai') || uLower2.includes('meta.ai') || uLower2.includes('meta.com'))) {
                    return JSON.stringify({ status: 'wrong_host', boxes: [] });
                  }
                  if (uLower2.includes('meta.ai') && !uLower2.includes('auth.meta.com') && !isOtpPrompt && !hasMultiDigitBoxes) {
                    return JSON.stringify({ status: 'none', boxes: [] });
                  }
                  if (allInputs.length === 0) return JSON.stringify({ status: 'none', boxes: [] });
                  for (var i = 0; i < allInputs.length; i++) {
                    try {
                      if (allInputs[i].tagName === 'INPUT') {
                        var win = (allInputs[i].ownerDocument && allInputs[i].ownerDocument.defaultView) || window;
                        var setter = (Object.getOwnPropertyDescriptor(win.HTMLInputElement.prototype, 'value') || {}).set;
                        if (allInputs[i]._valueTracker && allInputs[i]._valueTracker.setValue) allInputs[i]._valueTracker.setValue(String(allInputs[i].value || ''));
                        if (setter) setter.call(allInputs[i], ''); else allInputs[i].value = '';
                        allInputs[i].dispatchEvent(new win.Event('input', { bubbles: true }));
                      } else {
                        allInputs[i].textContent = '';
                      }
                    } catch(e) {}
                  }
                  scrollIfOffscreen(allInputs[0]);
                  safeFocusNoScroll(allInputs[0]);
                  try { allInputs[0].click(); } catch(e) {}
                  var vv = window.visualViewport;
                  var ox = vv ? (vv.offsetLeft || 0) : 0;
                  var oy = vv ? (vv.offsetTop || 0) : 0;
                  var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                  var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                  var boxArr = allInputs.map(function(el) {
                    var r = el.getBoundingClientRect();
                    return { cx: r.left + r.width / 2 - ox, cy: r.top + r.height / 2 - oy, iw: iw, ih: ih };
                  });
                  return JSON.stringify({ status: 'focused', boxes: boxArr });
                })();
                """.trimIndent()
            )
            if (boxTargets?.optString("status") == "wrong_host") return false
            val boxesJson = boxTargets?.optJSONArray("boxes")
            if (boxTargets?.optString("status") == "focused" && boxesJson != null && boxesJson.length() > 0) {
                if (boxesJson.length() >= cleanCode.length) {
                    for (idx in cleanCode.indices) {
                        checkNotStopped()
                        val b = boxesJson.getJSONObject(idx)
                        val cx = b.optDouble("cx", -1.0)
                        val cy = b.optDouble("cy", -1.0)
                        val iw = b.optDouble("iw", 0.0)
                        val ih = b.optDouble("ih", 0.0)
                        if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                            tapWebViewAtCssPoint(cx, cy, iw, ih)
                            waitTick(if (slowHumanMode) 80L else 50L)
                        }
                        clearFocusedInputViaKeyEvents(count = 1, moveToEnd = false)
                        typeDigitsViaKeyEvents(
                            digits = cleanCode[idx].toString(),
                            initialDelayMs = if (slowHumanMode) 45L else 25L,
                            perDigitDelayMs = if (slowHumanMode) 45L else 30L
                        )
                        waitTick(if (slowHumanMode) 55L else 35L)
                    }
                } else {
                    val b = boxesJson.getJSONObject(0)
                    val cx = b.optDouble("cx", -1.0)
                    val cy = b.optDouble("cy", -1.0)
                    val iw = b.optDouble("iw", 0.0)
                    val ih = b.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                        waitTick(if (slowHumanMode) 120L else 70L)
                    }
                    clearFocusedInputViaKeyEvents(count = 8, moveToEnd = true)
                    if (slowHumanMode) waitTick(60L)
                    typeDigitsViaKeyEvents(
                        digits = cleanCode,
                        initialDelayMs = if (slowHumanMode) 105L else 55L,
                        perDigitDelayMs = if (slowHumanMode) 65L else 38L
                    )
                }
                waitTick(if (slowHumanMode) 260L else 180L)
            }

            var afterKeys = evalJsJson(
                """
                (function() {
                  $otpCollectHelperJs
                  var digits = allInputs.map(readFieldDigits).join('');
                  var btns = queryDeep('button, [role="button"], input[type="submit"]').filter(function(b) { return isRendered(b, false); });
                  var c = btns.find(function(b) {
                    var t = (b.innerText || b.textContent || b.value || '').replace(/\s+/g, ' ').trim().toLowerCase();
                    return t === 'confirm' || t === 'verify' || t === 'continue' || t === 'next' || t === 'done' || t === 'submit';
                  });
                  var enabled = c ? (!c.disabled && !c.hasAttribute('disabled') && c.getAttribute('aria-disabled') !== 'true') : false;
                  return JSON.stringify({ digitsOk: digits.includes($codeQuoted), hasBtn: !!c, enabled: enabled });
                })();
                """.trimIndent()
            )
            // Never leave boxes blank if native InputConnection/KeyEvent didn't populate DOM
            if (afterKeys?.optBoolean("digitsOk") != true) {
                evalJsJson(jsFillScript)
                waitTick(220L)
                afterKeys = evalJsJson(
                    """
                    (function() {
                      $otpCollectHelperJs
                      var digits = allInputs.map(readFieldDigits).join('');
                      var btns = queryDeep('button, [role="button"], input[type="submit"]').filter(function(b) { return isRendered(b, false); });
                      var c = btns.find(function(b) {
                        var t = (b.innerText || b.textContent || b.value || '').replace(/\s+/g, ' ').trim().toLowerCase();
                        return t === 'confirm' || t === 'verify' || t === 'continue' || t === 'next' || t === 'done' || t === 'submit';
                      });
                      var enabled = c ? (!c.disabled && !c.hasAttribute('disabled') && c.getAttribute('aria-disabled') !== 'true') : false;
                      return JSON.stringify({ digitsOk: digits.includes($codeQuoted), hasBtn: !!c, enabled: enabled });
                    })();
                    """.trimIndent()
                )
            }
            if (afterKeys?.optBoolean("digitsOk") == true) {
                val hasBtn = afterKeys.optBoolean("hasBtn")
                val enabled = afterKeys.optBoolean("enabled")
                if (!hasBtn || enabled || attempt >= maxAttempts - 1) {
                    return true
                }
            }
            if (attempt < maxAttempts - 1) waitTick(if (slowHumanMode) 220L else 140L)
        }
        return false
    }

    private suspend fun readCurrentOtpDigits(requireMuseHost: Boolean = false): String {
        val url = getWebViewUrl()
        if (!isSafeOtpTargetUrl(url, requireMuseHost = requireMuseHost)) return ""
        return evalJsString(
            """
            (function() {
              var bodyLower = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < Math.min(all.length, 360); i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isOtpPrompt = bodyLower.includes('enter your code') || bodyLower.includes('enter code') ||
                bodyLower.includes('enter the code') || bodyLower.includes('6-digit') ||
                bodyLower.includes('verification code') || bodyLower.includes('confirmation code') ||
                bodyLower.includes('to confirm your account') || bodyLower.includes('resend code');
              var isVis = function(el, allowOverlay) {
                if (!el || !el.isConnected) return false;
                if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden') return false;
                  if (!allowOverlay && parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && (allowOverlay ? (r.width >= 1 && r.height >= 1) : (r.width > 4 && r.height > 4)) && !el.disabled;
              };
              var raw = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"]):not([type="search"]):not([type="file"])').filter(function(el) {
                var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                var allowOverlay = ac === 'one-time-code' || el.maxLength === 6;
                return isVis(el, allowOverlay);
              });
              var smallGroup = raw.filter(function(el) {
                var t = (el.type || '').toLowerCase();
                var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                if (t === 'email' || ac === 'email' || ac === 'username') return false;
                var r = el.getBoundingClientRect();
                return r && r.width > 4 && r.height > 4 && r.width <= 125 && r.height <= 125;
              });
              var ins = smallGroup.length >= 4 ? smallGroup : raw.filter(function(el) {
                var t = (el.type || '').toLowerCase();
                var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                var im = (el.getAttribute('inputmode') || '').toLowerCase();
                var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                if (t === 'email' || ac === 'email' || ac === 'username') return false;
                if (meta.includes('email') || meta.includes('ask') || meta.includes('search')) return false;
                if (t === 'tel' && !isOtpPrompt && ac !== 'one-time-code' && im !== 'numeric' && el.maxLength !== 1 && el.maxLength !== 6 && !meta.includes('code') && !meta.includes('otp')) return false;
                return true;
              });
              return ins.map(function(el) { return (el.value || el.textContent || '').replace(/\D+/g, ''); }).join('');
            })();
            """.trimIndent()
        ).orEmpty()
    }

    private suspend fun isSms2FaSelected(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                };
                visit(document);
                return out;
              };
              var getText = function(n) {
                return ((n && (n.innerText || n.textContent)) || '').replace(/\s+/g, ' ').trim().toLowerCase();
              };
              var hasBothMethods = function(t) {
                return t.includes('authentication app') && (t.includes('text message') || t.includes('sms') || t.includes('whatsapp'));
              };
              var isRowVisible = function(n) {
                if (!n || !n.isConnected) return false;
                if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r && r.width > 12 && r.height > 8;
              };
              var getOptionRow = function(radio) {
                var cur = radio;
                var best = radio;
                for (var d = 0; d < 7 && cur && cur.parentElement && cur.parentElement.tagName !== 'BODY'; d++) {
                  var p = cur.parentElement;
                  var pt = getText(p);
                  if (hasBothMethods(pt) || pt.length > 420) break;
                  best = p;
                  cur = p;
                }
                return best;
              };
              var isRadioChecked = function(r, row) {
                if (!r) return false;
                if (r.checked === true || r.getAttribute('aria-checked') === 'true' || r.getAttribute('aria-selected') === 'true') return true;
                if (row && (row.getAttribute('aria-checked') === 'true' || row.getAttribute('aria-selected') === 'true')) return true;
                if (row && row.querySelector('input[type="radio"]:checked, [aria-checked="true"]')) return true;
                return false;
              };
              var radios = queryDeep('input[type="radio"], [role="radio"]');
              for (var i = 0; i < radios.length; i++) {
                var r = radios[i];
                var row = getOptionRow(r);
                if (!isRowVisible(row)) continue;
                var t = (getText(row) + ' ' + (r.getAttribute('aria-label') || '')).replace(/\s+/g, ' ').trim().toLowerCase();
                if ((t.includes('text message') || t.includes('sms') || t.includes('whatsapp')) && !t.includes('authentication app')) {
                  if (isRadioChecked(r, row)) return JSON.stringify({ selected: true });
                }
              }
              return JSON.stringify({ selected: false });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("selected") == true
    }

    private suspend fun selectSms2FaOption(): JSONObject? {
        return evalJsJson(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                };
                visit(document);
                return out;
              };
              var getText = function(n) {
                return ((n && (n.innerText || n.textContent)) || '').replace(/\s+/g, ' ').trim().toLowerCase();
              };
              var hasBothMethods = function(t) {
                return t.includes('authentication app') && (t.includes('text message') || t.includes('sms') || t.includes('whatsapp'));
              };
              var isVisibleBox = function(n) {
                if (!n || !n.isConnected) return false;
                if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r && r.width > 12 && r.height > 8;
              };
              var getOptionRow = function(el) {
                var cur = el;
                var best = el;
                for (var d = 0; d < 7 && cur && cur.parentElement && cur.parentElement.tagName !== 'BODY'; d++) {
                  var p = cur.parentElement;
                  var pt = getText(p);
                  if (hasBothMethods(pt) || pt.length > 420) break;
                  best = p;
                  cur = p;
                }
                return best;
              };
              var getCenter = function(el) {
                if (!el) return { cx: -1, cy: -1 };
                var r = el.getBoundingClientRect();
                if (!r || r.width < 2 || r.height < 2) return { cx: -1, cy: -1 };
                var vv = window.visualViewport;
                var ox = vv ? (vv.offsetLeft || 0) : 0;
                var oy = vv ? (vv.offsetTop || 0) : 0;
                return { cx: r.left + r.width / 2 - ox, cy: r.top + r.height / 2 - oy };
              };
              var fireClick = function(el) {
                if (!el) return { cx: -1, cy: -1 };
                var r = el.getBoundingClientRect();
                var vv = window.visualViewport;
                var ox = vv ? (vv.offsetLeft || 0) : 0;
                var oy = vv ? (vv.offsetTop || 0) : 0;
                var clientX = r.left + r.width / 2;
                var clientY = r.top + r.height / 2;
                var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: clientX, clientY: clientY, button: 0 };
                try { el.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                el.dispatchEvent(new MouseEvent('mousedown', opts));
                try { el.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                el.dispatchEvent(new MouseEvent('mouseup', opts));
                try { el.click(); } catch(e) {}
                return { cx: clientX - ox, cy: clientY - oy };
              };

              $JS_SCROLL_IF_NEEDED
              var vvRoot = window.visualViewport;
              var vpW = (vvRoot && vvRoot.width > 0) ? vvRoot.width : window.innerWidth;
              var vpH = (vvRoot && vvRoot.height > 0) ? vvRoot.height : window.innerHeight;
              var vpOx = vvRoot ? (vvRoot.offsetLeft || 0) : 0;
              var vpOy = vvRoot ? (vvRoot.offsetTop || 0) : 0;

              var allRadios = queryDeep('input[type="radio"], [role="radio"]');
              var visibleRadios = allRadios.filter(function(r) { return isVisibleBox(getOptionRow(r)); });
              var anyRadioOnPage = visibleRadios.length > 0;

              var smsRadios = visibleRadios.filter(function(r) {
                var row = getOptionRow(r);
                var t = (getText(row) + ' ' + (r.getAttribute('aria-label') || '')).replace(/\s+/g, ' ').trim().toLowerCase();
                return (t.includes('text message') || t.includes('sms') || t.includes('whatsapp')) && !t.includes('authentication app');
              });

              if (smsRadios.length > 0) {
                var targetRadio = smsRadios.find(function(r) { return r.tagName === 'INPUT'; }) || smsRadios[0];
                var row = getOptionRow(targetRadio);
                scrollIfOffscreen(row);
                var lbl = targetRadio.closest && targetRadio.closest('label');
                var rowPt = fireClick(row);
                if (lbl && lbl !== row) fireClick(lbl);
                var radioPt = { cx: -1, cy: -1 };
                for (var idx = 0; idx < smsRadios.length; idx++) {
                  var sr = smsRadios[idx];
                  var p = getCenter(sr);
                  if (p.cx > 0 && p.cy > 0) {
                    radioPt = p;
                    fireClick(sr);
                  } else {
                    try { sr.click(); } catch(e) {}
                  }
                }
                if (rowPt.cx <= 0 || rowPt.cy <= 0) {
                  var rr = row.getBoundingClientRect();
                  rowPt = { cx: rr.left + rr.width / 2 - vpOx, cy: rr.top + rr.height / 2 - vpOy };
                }
                var isChecked = smsRadios.some(function(r) {
                  return r.checked === true || r.getAttribute('aria-checked') === 'true' || r.getAttribute('aria-selected') === 'true';
                }) || row.getAttribute('aria-checked') === 'true' || !!row.querySelector('input[type="radio"]:checked, [aria-checked="true"]');
                return JSON.stringify({
                  clicked: true,
                  hasRadio: true,
                  anyRadioOnPage: true,
                  selected: isChecked,
                  cx: rowPt.cx,
                  cy: rowPt.cy,
                  rcx: radioPt.cx,
                  rcy: radioPt.cy,
                  iw: vpW,
                  ih: vpH
                });
              }

              var nodes = queryDeep('label, [role="button"], [role="listitem"], [role="radio"], [tabindex="0"], a, span, div').filter(isVisibleBox);
              var matches = nodes.filter(function(n) {
                var t = getText(n);
                return (t.includes('text message (sms)') || t.includes('sms or whatsapp') || t.includes('text message')) && !t.includes('authentication app');
              }).sort(function(a, b) {
                return getText(a).length - getText(b).length;
              });
              if (matches.length > 0) {
                var target = matches[0].closest('label, [role="radio"], [role="button"], [role="listitem"], [tabindex="0"], a') || getOptionRow(matches[0]);
                var pt2 = fireClick(target);
                return JSON.stringify({
                  clicked: true,
                  hasRadio: false,
                  anyRadioOnPage: anyRadioOnPage,
                  selected: false,
                  cx: pt2.cx,
                  cy: pt2.cy,
                  rcx: pt2.cx,
                  rcy: pt2.cy,
                  iw: vpW,
                  ih: vpH
                });
              }
              return JSON.stringify({ clicked: false, hasRadio: false, anyRadioOnPage: anyRadioOnPage, selected: false });
            })();
            """.trimIndent()
        )
    }

    private suspend fun isAuthApp2FaSelected(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                };
                visit(document);
                return out;
              };
              var getText = function(n) {
                return ((n && (n.innerText || n.textContent)) || '').replace(/\s+/g, ' ').trim().toLowerCase();
              };
              var hasBothMethods = function(t) {
                return t.includes('authentication app') && (t.includes('text message') || t.includes('sms') || t.includes('whatsapp'));
              };
              var isRowVisible = function(n) {
                if (!n || !n.isConnected) return false;
                if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r && r.width > 12 && r.height > 8;
              };
              var getOptionRow = function(radio) {
                var cur = radio;
                var best = radio;
                for (var d = 0; d < 7 && cur && cur.parentElement && cur.parentElement.tagName !== 'BODY'; d++) {
                  var p = cur.parentElement;
                  var pt = getText(p);
                  if (hasBothMethods(pt) || pt.length > 420) break;
                  best = p;
                  cur = p;
                }
                return best;
              };
              var radios = queryDeep('input[type="radio"], [role="radio"]');
              for (var i = 0; i < radios.length; i++) {
                var r = radios[i];
                var row = getOptionRow(r);
                if (!isRowVisible(row)) continue;
                var t = (getText(row) + ' ' + (r.getAttribute('aria-label') || '')).replace(/\s+/g, ' ').trim().toLowerCase();
                if (t.includes('authentication app') && !t.includes('text message') && !t.includes('sms') && !t.includes('whatsapp')) {
                  if (r.checked === true || r.getAttribute('aria-checked') === 'true' || r.getAttribute('aria-selected') === 'true' ||
                      row.getAttribute('aria-checked') === 'true' || !!row.querySelector('input[type="radio"]:checked, [aria-checked="true"]')) {
                    return JSON.stringify({ selected: true });
                  }
                }
              }
              return JSON.stringify({ selected: false });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("selected") == true
    }

    private suspend fun selectAuthApp2FaOption(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                };
                visit(document);
                return out;
              };
              var getText = function(n) {
                return ((n && (n.innerText || n.textContent)) || '').replace(/\s+/g, ' ').trim().toLowerCase();
              };
              var hasBothMethods = function(t) {
                return t.includes('authentication app') && (t.includes('text message') || t.includes('sms') || t.includes('whatsapp'));
              };
              var isVisibleBox = function(n) {
                if (!n || !n.isConnected) return false;
                if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r && r.width > 12 && r.height > 8;
              };
              var getOptionRow = function(el) {
                var cur = el;
                var best = el;
                for (var d = 0; d < 7 && cur && cur.parentElement && cur.parentElement.tagName !== 'BODY'; d++) {
                  var p = cur.parentElement;
                  var pt = getText(p);
                  if (hasBothMethods(pt) || pt.length > 420) break;
                  best = p;
                  cur = p;
                }
                return best;
              };
              var fireClick = function(el) {
                if (!el) return { cx: -1, cy: -1 };
                var r = el.getBoundingClientRect();
                var vv = window.visualViewport;
                var ox = vv ? (vv.offsetLeft || 0) : 0;
                var oy = vv ? (vv.offsetTop || 0) : 0;
                var clientX = r.left + r.width / 2;
                var clientY = r.top + r.height / 2;
                var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: clientX, clientY: clientY, button: 0 };
                try { el.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                el.dispatchEvent(new MouseEvent('mousedown', opts));
                try { el.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                el.dispatchEvent(new MouseEvent('mouseup', opts));
                try { el.click(); } catch(e) {}
                return { cx: clientX - ox, cy: clientY - oy };
              };

              $JS_SCROLL_IF_NEEDED
              var vvRoot = window.visualViewport;
              var vpW = (vvRoot && vvRoot.width > 0) ? vvRoot.width : window.innerWidth;
              var vpH = (vvRoot && vvRoot.height > 0) ? vvRoot.height : window.innerHeight;

              var radios = queryDeep('input[type="radio"], [role="radio"]').filter(function(r) { return isVisibleBox(getOptionRow(r)); });
              var authRadios = radios.filter(function(r) {
                var row = getOptionRow(r);
                var t = (getText(row) + ' ' + (r.getAttribute('aria-label') || '')).replace(/\s+/g, ' ').trim().toLowerCase();
                return t.includes('authentication app') && !t.includes('text message') && !t.includes('sms') && !t.includes('whatsapp');
              });

              if (authRadios.length > 0) {
                var targetRadio = authRadios.find(function(r) { return r.tagName === 'INPUT'; }) || authRadios[0];
                var row = getOptionRow(targetRadio);
                scrollIfOffscreen(row);
                var pt = fireClick(row);
                for (var idx = 0; idx < authRadios.length; idx++) {
                  fireClick(authRadios[idx]);
                }
                var selected = authRadios.some(function(r) {
                  return r.checked === true || r.getAttribute('aria-checked') === 'true' || r.getAttribute('aria-selected') === 'true';
                }) || row.getAttribute('aria-checked') === 'true';
                return JSON.stringify({ clicked: true, selected: selected, cx: pt.cx, cy: pt.cy, iw: vpW, ih: vpH });
              }

              var nodes = queryDeep('label, [role="button"], [role="listitem"], [tabindex="0"], a, span, div').filter(isVisibleBox);
              var matches = nodes.filter(function(n) {
                var t = getText(n);
                return t.includes('authentication app') && !t.includes('text message') && !t.includes('sms') && !t.includes('whatsapp');
              }).sort(function(a, b) {
                return getText(a).length - getText(b).length;
              });
              if (matches.length > 0) {
                var target = matches[0].closest('label, [role="radio"], [role="button"], [role="listitem"], [tabindex="0"], a') || getOptionRow(matches[0]);
                scrollIfOffscreen(target);
                var pt2 = fireClick(target);
                return JSON.stringify({ clicked: true, selected: true, cx: pt2.cx, cy: pt2.cy, iw: vpW, ih: vpH });
              }
              return JSON.stringify({ clicked: false, selected: false });
            })();
            """.trimIndent()
        )
        if (res?.optBoolean("clicked") == true) {
            val cx = res.optDouble("cx", -1.0)
            val cy = res.optDouble("cy", -1.0)
            val iw = res.optDouble("iw", 0.0)
            val ih = res.optDouble("ih", 0.0)
            waitTick(90L)
            if (!isAuthApp2FaSelected() && cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                tapWebViewAtCssPoint(cx, cy, iw, ih)
                waitTick(110L)
            }
            return true
        }
        return false
    }

    private suspend fun goBackFromAuthAppQrScreen(onLog: (String, Boolean) -> Unit): Boolean {
        val qrTargets = listOf(
            "Scan this barcode/QR code",
            "barcode/QR code",
            "Scan this QR code",
            "Copy key",
            "We recommend downloading Duo Mobile",
            "Set up via third-party app",
            "Instructions for setup",
            "Connect device",
            "Get your code from your authentication app"
        )
        val methodOrNextTargets = listOf(
            "Text message (SMS) or WhatsApp",
            "Text message (SMS)",
            "SMS or WhatsApp",
            "Choose how you want to receive your notification",
            "Get started",
            "input[type=\"tel\"]"
        )

        suspend fun leftQrScreen(): Boolean {
            if (waitForElement(methodOrNextTargets, 180L) != null) return true
            return waitForElement(qrTargets, 160L) == null
        }

        // Stage 1: Labeled Back button (JS click + native tap if still on QR screen)
        val labeledBack = runCatching {
            clickElement(
                listOf(
                    "[aria-label*=\"Back\" i]",
                    "[aria-label*=\"Previous\" i]",
                    "[title*=\"Back\" i]",
                    "Back"
                ),
                900L
            )
        }.getOrNull()
        if (labeledBack != null) {
            waitTick(450L)
            if (leftQrScreen()) return true
            val cx = labeledBack.optDouble("cx", -1.0)
            val cy = labeledBack.optDouble("cy", -1.0)
            val iw = labeledBack.optDouble("iw", 0.0)
            val ih = labeledBack.optDouble("ih", 0.0)
            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                tapWebViewAtCssPoint(cx, cy, iw, ih)
                waitTick(550L)
                if (leftQrScreen()) return true
            }
        }

        // Stage 2: Unlabeled top-left '<' icon inside modal dialog or page header
        val topLeftBtn = evalJsJson(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                };
                visit(document);
                return out;
              };
              var isVisible = function(n) {
                if (!n || !n.isConnected) return false;
                if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                var r = n.getBoundingClientRect();
                return r && r.width >= 14 && r.width <= 96 && r.height >= 14 && r.height <= 96;
              };
              var dialogs = queryDeep('[role="dialog"]').filter(function(d) {
                var r = d.getBoundingClientRect();
                return r && r.width > 120 && r.height > 120;
              });
              var dlgRect = dialogs.length > 0 ? dialogs[dialogs.length - 1].getBoundingClientRect() : null;
              var btns = queryDeep('button, [role="button"], a, [tabindex="0"]').filter(isVisible);
              var cands = btns.filter(function(b) {
                if (b.disabled || b.getAttribute('aria-disabled') === 'true') return false;
                var lbl = ((b.getAttribute('aria-label') || '') + ' ' + (b.innerText || b.textContent || '')).trim().toLowerCase();
                if (lbl.includes('close') || lbl.includes('dismiss') || lbl === 'x' || lbl === '×' || lbl === '✕') return false;
                if (lbl.includes('copy') || lbl.includes('enter code')) return false;
                var r = b.getBoundingClientRect();
                if (dlgRect) {
                  return r.left >= dlgRect.left - 8 &&
                         r.left <= dlgRect.left + dlgRect.width * 0.30 &&
                         r.top >= dlgRect.top - 8 &&
                         r.top <= dlgRect.top + 120;
                }
                return r.left >= 0 && r.left <= window.innerWidth * 0.30 && r.top >= 0 && r.top <= 240;
              }).sort(function(a, b) {
                var ra = a.getBoundingClientRect();
                var rb = b.getBoundingClientRect();
                return (ra.top + ra.left) - (rb.top + rb.left);
              });
              if (cands.length === 0) return JSON.stringify({ found: false });
              var target = cands[0];
              var r = target.getBoundingClientRect();
              var vv = window.visualViewport;
              var ox = vv ? (vv.offsetLeft || 0) : 0;
              var oy = vv ? (vv.offsetTop || 0) : 0;
              var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
              var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
              var clientX = r.left + r.width / 2;
              var clientY = r.top + r.height / 2;
              var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: clientX, clientY: clientY, button: 0 };
              try { target.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
              target.dispatchEvent(new MouseEvent('mousedown', opts));
              try { target.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
              target.dispatchEvent(new MouseEvent('mouseup', opts));
              try { target.click(); } catch(e) {}
              return JSON.stringify({ found: true, cx: clientX - ox, cy: clientY - oy, iw: iw, ih: ih });
            })();
            """.trimIndent()
        )
        if (topLeftBtn?.optBoolean("found") == true) {
            val cx = topLeftBtn.optDouble("cx", -1.0)
            val cy = topLeftBtn.optDouble("cy", -1.0)
            val iw = topLeftBtn.optDouble("iw", 0.0)
            val ih = topLeftBtn.optDouble("ih", 0.0)
            waitTick(150L, adaptive = false)
            if (leftQrScreen()) return true
            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                tapWebViewAtCssPoint(cx, cy, iw, ih)
                waitTick(220L, adaptive = false)
                if (leftQrScreen()) return true
            }
        }

        // Stage 3: WebView / browser history back (never fire during active loading, Captcha, or Human Verification)
        var didWebBack = false
        val blockAutoBack = isPageLoading ||
            captchaNavigationLockActive ||
            currentAutomationStep == AutomationStep.MANUAL_CAPTCHA ||
            currentAutomationStep == AutomationStep.UPLOAD_SELFIE ||
            isConfirmHumanScreen() ||
            isCaptchaChallengeActive() ||
            isVerificationSelfieScreen()
        if (!blockAutoBack) {
            withContext(Dispatchers.Main) {
                val wv = webView
                if (wv != null && wv.canGoBack()) {
                    wv.goBack()
                    didWebBack = true
                }
            }
            if (!didWebBack) {
                evalJs("(function(){ try { window.history.back(); } catch(e) {} return true; })();")
            }
        }
        waitTick(260L, adaptive = false)
        if (leftQrScreen()) return true

        // Stage 4: Direct reload of 2FA Accounts Center page
        onLog("Reloading 2FA page to exit Authenticator QR screen...", false)
        navigateAndWait("https://accountscenter.meta.com/password_and_security/two_factor", 180L)
        return leftQrScreen()
    }

    private suspend fun dismissCopiedToClipboardToastIfPresent(): Boolean {
        val dismissed = evalJsString(
            """
            (function() {
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                var st = window.getComputedStyle(el);
                if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                var r = el.getBoundingClientRect();
                return r && r.width > 8 && r.height > 8;
              };
              var nodes = Array.from(document.querySelectorAll('div, section, aside, [role="status"], [role="alert"]'))
                .filter(function(el) {
                  if (!isVis(el)) return false;
                  var t = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                  return t.includes('copied to clipboard') && t.length <= 80;
                });
              for (var i = nodes.length - 1; i >= 0; i--) {
                var box = nodes[i];
                var btn = box.querySelector('button, [role="button"], [aria-label*="close" i], [aria-label*="dismiss" i], svg');
                if (btn) {
                  var clickable = (btn.closest && btn.closest('button, [role="button"]')) || btn;
                  try { clickable.click(); return 'closed'; } catch(e) {}
                }
              }
              return 'none';
            })();
            """.trimIndent()
        )
        return dismissed == "closed"
    }

    private suspend fun extract2FaSecretKeyFromDom(allowClipboardClick: Boolean = false): String? {
        val allowClipJs = if (allowClipboardClick) "true" else "false"
        val rawCandidate = evalJsString(
            """
            (function() {
              var allowClip = $allowClipJs;
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVisible = function(n) {
                if (!n) return false;
                var cur = n;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                  cur = cur.parentElement;
                }
                return true;
              };
              var isButtonLike = function(n) {
                return !!(n && n.closest && n.closest('button, a, [role="button"]'));
              };
              var extractFromStr = function(str, strictToken) {
                if (!str) return null;
                var raw = String(str).replace(/\u00A0/g, ' ');
                var otpMatch = raw.match(/[?&]secret=([A-Za-z2-7=]{16,128})/i);
                if (otpMatch && otpMatch[1]) return otpMatch[1].toUpperCase();

                var best = null;
                var consider = function(cand) {
                  if (!cand) return;
                  var up = String(cand).replace(/[^A-Za-z2-7]/g, '').toUpperCase();
                  if (up.length < 16) return;
                  if (!best || up.length > best.length) best = up;
                };

                // Collapse wrapped lines near setup key (e.g. 32-char key split across 2 rows)
                var collapsed = raw.replace(/copy\s*(?:setup\s*)?key/gi, ' ').replace(/\r?\n+/g, ' ');
                var upperGrouped = collapsed.match(/[A-Z2-7]{4}(?:[ \t-]+[A-Z2-7]{4}){3,15}/g);
                if (upperGrouped) {
                  for (var gi = 0; gi < upperGrouped.length; gi++) {
                    var gUp = upperGrouped[gi].replace(/[^A-Z2-7]/g, '');
                    if (!strictToken || /[2-7]/.test(gUp) || gUp.length >= 24) {
                      consider(upperGrouped[gi]);
                    }
                  }
                }
                if (!strictToken) {
                  var anyGrouped = collapsed.match(/[A-Za-z2-7]{4}(?:[ \t-]+[A-Za-z2-7]{4}){3,15}/g);
                  if (anyGrouped) {
                    for (var ai = 0; ai < anyGrouped.length; ai++) {
                      var aUp = anyGrouped[ai].replace(/[^A-Za-z2-7]/g, '').toUpperCase();
                      if (/[2-7]/.test(aUp) || anyGrouped[ai] === anyGrouped[ai].toUpperCase()) {
                        consider(anyGrouped[ai]);
                      }
                    }
                  }
                }
                if (best) return best;

                var lines = raw.split(/\r?\n/);
                for (var li = 0; li < lines.length; li++) {
                  var line = lines[li].trim();
                  if (!line) continue;
                  var low = line.toLowerCase();
                  if (low === 'copy' || low === 'copy key' || low.includes('copy key')) {
                    line = line.replace(/copy\s*(?:setup\s*)?key/gi, '').trim();
                  }
                  if (!line) continue;
                  var grouped = line.match(/\b([A-Z2-7]{4}(?:[ \t-]+[A-Z2-7]{4}){3,15})\b/);
                  if (grouped && grouped[1]) consider(grouped[1]);
                  var compact = line.match(/\b([A-Z2-7]{16,64})\b/);
                  if (compact && compact[1]) {
                    if (!strictToken || /[2-7]/.test(compact[1]) || compact[1].length >= 24) {
                      consider(compact[1]);
                    }
                  } else if (!strictToken) {
                    var lowerCompact = line.match(/\b([A-Za-z2-7]{16,64})\b/);
                    if (lowerCompact && lowerCompact[1] && /[2-7]/.test(lowerCompact[1])) {
                      consider(lowerCompact[1]);
                    }
                  }
                }
                return best;
              };

              var bestCandidate = null;
              var keepBest = function(cand) {
                if (!cand) return;
                var up = String(cand).replace(/[^A-Za-z2-7]/g, '').toUpperCase();
                if (up.length < 16) return;
                if (!bestCandidate || up.length > bestCandidate.length) bestCandidate = up;
              };

              // 1) otpauth links or attributes
              var otpNodes = queryDeep('a[href*="otpauth://"], [data-otpauth]');
              for (var i = 0; i < otpNodes.length; i++) {
                var raw = otpNodes[i].getAttribute('href') || otpNodes[i].getAttribute('data-otpauth') || '';
                keepBest(extractFromStr(raw, false));
              }
              if (bestCandidate) return bestCandidate;

              // 2) Inspect container around "Copy key" button AND capture clipboard write on Copy key tap
              var btns = queryDeep('button, [role="button"], a').filter(function(b) {
                if (!isVisible(b)) return false;
                var t = (b.innerText || b.textContent || b.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                return t === 'copy key' || t.includes('copy key') || t === 'copy setup key' || t === 'copy';
              });
              for (var b = 0; b < btns.length; b++) {
                var p = btns[b].parentElement;
                for (var d = 0; d < 5 && p; d++) {
                  var ins = p.querySelectorAll ? Array.from(p.querySelectorAll('input, textarea')) : [];
                  for (var k = 0; k < ins.length; k++) {
                    keepBest(extractFromStr(ins[k].value || '', false));
                  }
                  var leaves = p.querySelectorAll ? Array.from(p.querySelectorAll('code, pre, strong, b, span, div, p')) : [];
                  for (var l = 0; l < leaves.length; l++) {
                    if (isButtonLike(leaves[l])) continue;
                    var ltxt = (leaves[l].innerText || leaves[l].textContent || '').trim();
                    if (!ltxt || ltxt.length > 220) continue;
                    keepBest(extractFromStr(ltxt, false));
                  }
                  p = p.parentElement;
                }
              }

              // 3) All inputs, code/pre, and leaf text nodes (using raw textContent & skipping buttons)
              if (bestCandidate) return bestCandidate;
              var fields = queryDeep('input, textarea, code, pre, strong, b, span, div, p').filter(function(n) {
                return isVisible(n) && !isButtonLike(n);
              });
              for (var f = 0; f < fields.length; f++) {
                var el = fields[f];
                if (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA') {
                  keepBest(extractFromStr(el.value || '', true));
                  continue;
                }
                if (el.children && el.children.length > 10) continue;
                var txt = (el.innerText || el.textContent || '').trim();
                if (!txt || txt.length > 220) continue;
                keepBest(extractFromStr(txt, true));
              }
              if (bestCandidate) return bestCandidate;

              // 4) Full body text fallback
              var bodyTxt = (document.body && document.body.innerText) || '';
              keepBest(extractFromStr(bodyTxt, true));
              if (bestCandidate) return bestCandidate;

              // 5) Only if NO >=16-char Base32 key was found in DOM AND caller explicitly allows one-shot clipboard probe:
              if (allowClip && btns.length > 0) {
                var clipCaptured = null;
                var origWrite = null;
                var origExec = null;
                try {
                  if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
                    origWrite = navigator.clipboard.writeText;
                    try {
                      navigator.clipboard.writeText = function(txt) {
                        clipCaptured = String(txt || '');
                        return Promise.resolve();
                      };
                    } catch(e) {
                      try {
                        Object.defineProperty(navigator.clipboard, 'writeText', {
                          configurable: true,
                          value: function(txt) { clipCaptured = String(txt || ''); return Promise.resolve(); }
                        });
                      } catch(e2) {}
                    }
                  }
                  if (typeof document.execCommand === 'function') {
                    origExec = document.execCommand;
                    document.execCommand = function(cmd) {
                      if (String(cmd || '').toLowerCase() === 'copy') {
                        try {
                          var sel = window.getSelection ? String(window.getSelection() || '') : '';
                          if (sel) clipCaptured = sel;
                          var act = document.activeElement;
                          if (!clipCaptured && act && typeof act.value === 'string' && act.value) clipCaptured = act.value;
                        } catch(e) {}
                        return true;
                      }
                      return origExec.apply(document, arguments);
                    };
                  }
                  try { btns[0].click(); } catch(e) {}
                } finally {
                  try { if (navigator.clipboard && origWrite) navigator.clipboard.writeText = origWrite; } catch(e) {}
                  try { if (origExec) document.execCommand = origExec; } catch(e) {}
                }
                if (clipCaptured) {
                  keepBest(extractFromStr(clipCaptured, false));
                }
              }
              return bestCandidate;
            })();
            """.trimIndent()
        )?.takeIf { it.isNotBlank() && it != "null" } ?: return null

        val sanitized = TotpGenerator.sanitizeSecret(rawCandidate)
        return sanitized.takeIf { TotpGenerator.isValidBase32Secret(it) }
    }

    private suspend fun readValid2FaKeyFromSystemClipboard(): String? {
        val wv = webView ?: return null
        val appCtx = wv.context?.applicationContext ?: return null
        val clipText = withContext(Dispatchers.Main) {
            runCatching {
                val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clip = cm?.primaryClip
                if (clip != null && clip.itemCount > 0) {
                    clip.getItemAt(0).coerceToText(appCtx)?.toString()
                } else {
                    null
                }
            }.getOrNull()
        } ?: return null
        val otpSecret = Regex("[?&]secret=([A-Za-z2-7=]{16,128})", RegexOption.IGNORE_CASE)
            .find(clipText)?.groupValues?.getOrNull(1)
        val raw = otpSecret ?: clipText
        val sanitized = TotpGenerator.sanitizeSecret(raw)
        return sanitized.takeIf { TotpGenerator.isValidBase32Secret(it) }
    }

    private suspend fun isConnectDeviceScreen(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var body = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').trim().toLowerCase();
              var isConnect = body.includes('connect device') || body.includes('name this device') || body.includes('identify each device');
              var isOtp = body.includes('get your code from your authentication app') || body.includes('6-digit code generated');
              return JSON.stringify({ isConnect: isConnect && !isOtp });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("isConnect") == true
    }

    private suspend fun handleConnectDeviceIfPresent(onLog: (String, Boolean) -> Unit): Boolean {
        if (!isConnectDeviceScreen()) return false
        val nameSelectors = listOf(
            "input[aria-label*=\"Name\" i]",
            "input[placeholder*=\"Name\" i]",
            "input[aria-label*=\"device\" i]",
            "input[placeholder*=\"device\" i]",
            "input[name*=\"name\" i]",
            "input[type=\"text\"]",
            "input:not([type])"
        )
        fillInput(nameSelectors, CONNECT_DEVICE_NAME)
        onLog("Entered Connect device name: $CONNECT_DEVICE_NAME", false)
        waitTick(140L, adaptive = false)
        val nextBtn = runCatching {
            clickElement(listOf("Next", "Continue", "Save", "button[type=\"submit\"]"), 1_800L)
        }.getOrNull()
        waitTick(260L, adaptive = false)
        if (nextBtn != null && isConnectDeviceScreen()) {
            val fresh = measureElementCenter(listOf("Next", "Continue", "Save", "button[type=\"submit\"]"))
                ?.takeIf { it.optBoolean("ok") } ?: nextBtn
            tapWebViewVerifiedTarget(fresh)
            waitTick(260L, adaptive = false)
        }
        return true
    }

    private suspend fun ensureCountryCodeSelectedIfPresent(country: Country2Fa): CountryPickerResult {
        val dial = country.dialCode
        val dialDigits = dial.removePrefix("+")
        val searchTerm = country.searchTerm
        val displayName = country.displayName
        val code = country.code

        repeat(4) { attempt ->
            checkNotStopped()
            val state = evalJsJson(
                """
                (function() {
                  var dial = ${JSONObject.quote(dial.lowercase())};
                  var dialDigits = ${JSONObject.quote(dialDigits)};
                  var code = ${JSONObject.quote(code.lowercase())};
                  var searchTerm = ${JSONObject.quote(searchTerm.lowercase())};
                  var displayName = ${JSONObject.quote(displayName.lowercase())};
                  var dialRe = new RegExp('(?:^|\\D)\\+' + dialDigits + '(?:\\D|$)');
                  var sharedDial = (dial === '+1' || dial === '+7' || dial === '+44' || dial === '+61');
                  var matchesTarget = function(txt) {
                    var low = (txt || '').replace(/\s+/g, ' ').trim().toLowerCase();
                    if (!low) return false;
                    if (low.includes(searchTerm) || low.includes(displayName)) return true;
                    if (!sharedDial && dialRe.test(low)) return true;
                    return dialRe.test(low) && (new RegExp('\\b' + code + '\\b').test(low) || low.includes(searchTerm));
                  };
                  var queryDeep = function(sel) {
                    var out = [];
                    var visit = function(root) {
                      if (!root || typeof root.querySelectorAll !== 'function') return;
                      try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                      var all = root.querySelectorAll('*');
                      for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    };
                    visit(document);
                    return out;
                  };
                  var isVisible = function(n) {
                    if (!n || !n.isConnected) return false;
                    var cur = n;
                    while (cur && cur.nodeType === 1) {
                      var st = window.getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                      cur = cur.parentElement;
                    }
                    var r = n.getBoundingClientRect();
                    return !!r && r.width > 10 && r.height > 8;
                  };
                  var bodyLower = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').trim().toLowerCase();
                  var modalOpen = bodyLower.includes('select your country') ||
                    bodyLower.includes('choose your country') ||
                    bodyLower.includes('select country code') ||
                    (queryDeep('[role="radio"], input[type="radio"]').filter(function(el) {
                      if (!isVisible(el)) return false;
                      var row = (el.closest && el.closest('label, [role="radio"], [role="option"], li, div')) || el;
                      return /\(\+\d{1,4}\)/.test((row.innerText || row.textContent || ''));
                    }).length >= 2);
                  if (modalOpen) {
                    return JSON.stringify({ hasPicker: true, alreadyMatched: false, modalOpen: true });
                  }

                  var selects = queryDeep('select').filter(isVisible);
                  for (var s = 0; s < selects.length; s++) {
                    var sel = selects[s];
                    var opts = Array.from(sel.options || []);
                    var hasDialOpt = opts.some(function(o) { return /\+\d{1,4}/.test(o.text || ''); });
                    if (hasDialOpt) {
                      var curOpt = sel.options[sel.selectedIndex];
                      var curTxt = ((curOpt && (curOpt.text || curOpt.value)) || '').toLowerCase();
                      if (matchesTarget(curTxt)) return JSON.stringify({ hasPicker: true, alreadyMatched: true });
                      var targetOpt = opts.find(function(o) {
                        var ot = ((o.text || '') + ' ' + (o.value || '')).toLowerCase();
                        return (ot.includes(searchTerm) || ot.includes(displayName)) && (dialRe.test(ot) || ot.includes(dialDigits));
                      }) || opts.find(function(o) {
                        var ot = ((o.text || '') + ' ' + (o.value || '')).toLowerCase();
                        return ot.includes(searchTerm) || ot.includes(displayName) || (!sharedDial && dialRe.test(ot));
                      });
                      if (targetOpt) {
                        sel.value = targetOpt.value;
                        sel.dispatchEvent(new Event('input', { bubbles: true }));
                        sel.dispatchEvent(new Event('change', { bubbles: true }));
                        return JSON.stringify({ hasPicker: true, alreadyMatched: true });
                      }
                    }
                  }

                  // Pattern A: Meta Accounts Center "Bangladesh (+880) Change" row
                  var changeNodes = queryDeep('a, button, [role="button"], [role="link"], [tabindex="0"], span, div').filter(function(el) {
                    if (!isVisible(el)) return false;
                    var t = (el.innerText || el.textContent || el.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                    if (t !== 'change' && t !== 'change country' && t !== 'change country code') return false;
                    var p = el.parentElement;
                    for (var d = 0; d < 3 && p; d++) {
                      var pt = (p.innerText || p.textContent || '').replace(/\s+/g, ' ').trim();
                      if (pt.length <= 95 && /\(\+\d{1,4}\)/.test(pt)) return true;
                      p = p.parentElement;
                    }
                    return false;
                  });
                  if (changeNodes.length > 0) {
                    changeNodes.sort(function(a, b) {
                      var ar = a.getBoundingClientRect();
                      var br = b.getBoundingClientRect();
                      return (ar.width * ar.height) - (br.width * br.height);
                    });
                    var chBtn = changeNodes[0];
                    var rowText = '';
                    var p = chBtn.parentElement;
                    for (var d = 0; d < 3 && p; d++) {
                      var pt = (p.innerText || p.textContent || '').replace(/\s+/g, ' ').trim();
                      if (pt.length <= 95 && /\(\+\d{1,4}\)/.test(pt)) { rowText = pt; break; }
                      p = p.parentElement;
                    }
                    var cleanRow = rowText.replace(/\bchange\b/gi, '').replace(/\s+/g, ' ').trim();
                    if (matchesTarget(cleanRow)) {
                      return JSON.stringify({ hasPicker: true, alreadyMatched: true });
                    }
                    var clickEl = (chBtn.closest && chBtn.closest('a, button, [role="button"], [role="link"], [tabindex="0"]')) || chBtn;
                    $JS_SCROLL_IF_NEEDED
                    scrollIfOffscreen(clickEl);
                    try { clickEl.click(); } catch(e) {}
                    var r = clickEl.getBoundingClientRect();
                    var vv = window.visualViewport;
                    var ox = vv ? (vv.offsetLeft || 0) : 0;
                    var oy = vv ? (vv.offsetTop || 0) : 0;
                    var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                    var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                    return JSON.stringify({
                      hasPicker: true,
                      alreadyMatched: false,
                      modalOpen: false,
                      cx: r.left + r.width / 2 - ox,
                      cy: r.top + r.height / 2 - oy,
                      iw: iw,
                      ih: ih
                    });
                  }

                  // Pattern B: Generic dial-code dropdown/button
                  var candidates = queryDeep('button, [role="button"], [role="combobox"], [aria-haspopup], div[tabindex="0"], span[tabindex="0"]').filter(isVisible);
                  var picker = candidates.find(function(b) {
                    var txt = ((b.innerText || b.textContent || '') + ' ' + (b.getAttribute('aria-label') || '')).replace(/\s+/g, ' ').trim();
                    var low = txt.toLowerCase();
                    if (low.length > 75) return false;
                    return (/\+\d{1,4}/.test(txt) || low.includes('country code') || low.includes('country/region')) &&
                      !low.includes('next') && !low.includes('continue') && !low.includes('save');
                  });
                  if (!picker) return JSON.stringify({ hasPicker: false, alreadyMatched: false });

                  var pTxt = ((picker.innerText || picker.textContent || '') + ' ' + (picker.getAttribute('aria-label') || '')).replace(/\s+/g, ' ').toLowerCase();
                  if (matchesTarget(pTxt)) return JSON.stringify({ hasPicker: true, alreadyMatched: true });

                  $JS_SCROLL_IF_NEEDED
                  scrollIfOffscreen(picker);
                  try { picker.click(); } catch(e) {}
                  var r2 = picker.getBoundingClientRect();
                  var vv2 = window.visualViewport;
                  var ox2 = vv2 ? (vv2.offsetLeft || 0) : 0;
                  var oy2 = vv2 ? (vv2.offsetTop || 0) : 0;
                  var iw2 = (vv2 && vv2.width > 0) ? vv2.width : window.innerWidth;
                  var ih2 = (vv2 && vv2.height > 0) ? vv2.height : window.innerHeight;
                  return JSON.stringify({
                    hasPicker: true,
                    alreadyMatched: false,
                    modalOpen: false,
                    cx: r2.left + r2.width / 2 - ox2,
                    cy: r2.top + r2.height / 2 - oy2,
                    iw: iw2,
                    ih: ih2
                  });
                })();
                """.trimIndent()
            ) ?: return CountryPickerResult(hasPicker = false, matched = false)

            if (!state.optBoolean("hasPicker")) {
                return CountryPickerResult(hasPicker = false, matched = false)
            }
            if (state.optBoolean("alreadyMatched")) {
                return CountryPickerResult(hasPicker = true, matched = true)
            }

            if (!state.optBoolean("modalOpen")) {
                waitTick(260L)
                val modalNowOpen = waitForElement(
                    listOf("Select your country", "Choose your country", "input[type=\"search\"]", "input[placeholder*=\"Search\" i]", "[role=\"radio\"]", "[role=\"option\"]"),
                    240L
                ) != null
                if (!modalNowOpen) {
                    val cx = state.optDouble("cx", -1.0)
                    val cy = state.optDouble("cy", -1.0)
                    val iw = state.optDouble("iw", 0.0)
                    val ih = state.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                        waitTick(380L)
                    }
                }
            } else {
                waitTick(140L)
            }

            val searchSelectors = listOf(
                "input[type=\"search\"]",
                "input[placeholder*=\"Search\" i]",
                "input[placeholder*=\"country\" i]",
                "input[aria-label*=\"Search\" i]",
                "input[aria-label*=\"country\" i]"
            )
            runCatching {
                val searchExists = waitForElement(searchSelectors, 360L)
                if (searchExists != null) {
                    fillInput(searchSelectors, searchTerm)
                    waitTick(300L)
                }
            }

            var countryRowPicked = false
            for (scrollTry in 0..24) {
                checkNotStopped()
                val picked = evalJsJson(
                    """
                    (function() {
                      var term = ${JSONObject.quote(searchTerm.lowercase())};
                      var disp = ${JSONObject.quote(displayName.lowercase())};
                      var dial = ${JSONObject.quote(dial.lowercase())};
                      var dialDigits = ${JSONObject.quote(dialDigits)};
                      var dialRe = new RegExp('(?:^|\\D)\\+' + dialDigits + '(?:\\D|$)');
                      var queryDeep = function(sel) {
                        var out = [];
                        var visit = function(root) {
                          if (!root || typeof root.querySelectorAll !== 'function') return;
                          try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                          var all = root.querySelectorAll('*');
                          for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                        };
                        visit(document);
                        return out;
                      };
                      var isVis = function(el) {
                        if (!el || !el.isConnected) return false;
                        var cur = el;
                        while (cur && cur.nodeType === 1) {
                          var st = window.getComputedStyle(cur);
                          if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                          cur = cur.parentElement;
                        }
                        var r = el.getBoundingClientRect();
                        return !!r && r.width > 16 && r.height > 12;
                      };
                      var items = queryDeep('[role="radio"], [role="option"], [role="menuitem"], label, li, [role="button"], div, span');
                      var candidates = items.filter(function(el) {
                        if (!isVis(el)) return false;
                        var r = el.getBoundingClientRect();
                        if (r.height > 120) return false;
                        var t = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                        if (!t || t.length > 90) return false;
                        if (t === 'ok' || t === 'okay' || t === 'save' || t === 'done' || t === 'confirm' || t === 'apply' || t === 'cancel' || t === 'select your country') return false;
                        var stripName = t.replace(/\(\+\d{1,4}\)/g, '').replace(/\s+/g, ' ').trim();
                        var exactName = (stripName === term || stripName === disp);
                        var withDial = (t.includes(term) || t.includes(disp)) && dialRe.test(t);
                        return exactName || withDial;
                      }).sort(function(a, b) {
                        var ta = (a.innerText || a.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                        var tb = (b.innerText || b.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                        var sa = ta.replace(/\(\+\d{1,4}\)/g, '').trim();
                        var sb = tb.replace(/\(\+\d{1,4}\)/g, '').trim();
                        var aExact = ((sa === term || sa === disp) && dialRe.test(ta)) ? 0 : 1;
                        var bExact = ((sb === term || sb === disp) && dialRe.test(tb)) ? 0 : 1;
                        if (aExact !== bExact) return aExact - bExact;
                        var aRole = (a.getAttribute('role') === 'radio' || a.tagName === 'LABEL' || !!a.querySelector('[role="radio"], input[type="radio"]')) ? 0 : 1;
                        var bRole = (b.getAttribute('role') === 'radio' || b.tagName === 'LABEL' || !!b.querySelector('[role="radio"], input[type="radio"]')) ? 0 : 1;
                        if (aRole !== bRole) return aRole - bRole;
                        return ta.length - tb.length;
                      });
                      var hit = candidates[0];
                      if (hit) {
                        var target = (hit.closest && hit.closest('[role="radio"], [role="option"], [role="menuitem"], label, li, [role="button"]')) || hit;
                        if (target.scrollIntoView) {
                          try { target.scrollIntoView({ block: 'center', inline: 'nearest' }); } catch(e) { target.scrollIntoView(); }
                        }
                        var radio = (target.matches && target.matches('input[type="radio"], [role="radio"]'))
                          ? target
                          : (target.querySelector && target.querySelector('input[type="radio"], [role="radio"]'));
                        try { target.click(); } catch(e) {}
                        if (radio && radio !== target) {
                          try { radio.click(); } catch(e) {}
                          if ('checked' in radio && !radio.checked) {
                            radio.checked = true;
                            radio.dispatchEvent(new Event('change', { bubbles: true }));
                          }
                        }
                        var checkedNow = !!(radio && (radio.checked === true || radio.getAttribute('aria-checked') === 'true')) ||
                          target.getAttribute('aria-checked') === 'true';
                        var tapNode = radio || target;
                        var rr = tapNode.getBoundingClientRect();
                        var tr = target.getBoundingClientRect();
                        var vv = window.visualViewport;
                        var ox = vv ? (vv.offsetLeft || 0) : 0;
                        var oy = vv ? (vv.offsetTop || 0) : 0;
                        var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                        var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                        return JSON.stringify({
                          ok: true,
                          checked: checkedNow,
                          cx: tr.left + tr.width / 2 - ox,
                          cy: tr.top + tr.height / 2 - oy,
                          rcx: rr.left + rr.width / 2 - ox,
                          rcy: rr.top + rr.height / 2 - oy,
                          iw: iw,
                          ih: ih
                        });
                      }

                      // Scroll list container to bring target country into view
                      var anyRow = queryDeep('[role="radio"], input[type="radio"], [role="option"]').find(isVis);
                      var scroller = anyRow ? anyRow.parentElement : null;
                      while (scroller && scroller !== document.body && scroller !== document.documentElement) {
                        var st = window.getComputedStyle(scroller);
                        if ((st.overflowY === 'auto' || st.overflowY === 'scroll' || scroller.scrollHeight > scroller.clientHeight + 24) &&
                            scroller.scrollHeight > scroller.clientHeight + 24) {
                          break;
                        }
                        scroller = scroller.parentElement;
                      }
                      if (scroller && scroller !== document.body && scroller !== document.documentElement) {
                        var atEnd = scroller.scrollTop + scroller.clientHeight >= scroller.scrollHeight - 4;
                        if (atEnd) {
                          scroller.scrollTop = 0;
                        } else {
                          scroller.scrollTop = scroller.scrollTop + Math.max(200, Math.floor(scroller.clientHeight * 0.65));
                        }
                      } else {
                        window.scrollBy(0, 280);
                      }
                      return JSON.stringify({ ok: false, scrolled: true });
                    })();
                    """.trimIndent()
                )
                if (picked?.optBoolean("ok") == true) {
                    waitTick(140L)
                    if (!picked.optBoolean("checked")) {
                        val rcx = picked.optDouble("rcx", -1.0)
                        val rcy = picked.optDouble("rcy", -1.0)
                        val cx = picked.optDouble("cx", -1.0)
                        val cy = picked.optDouble("cy", -1.0)
                        val iw = picked.optDouble("iw", 0.0)
                        val ih = picked.optDouble("ih", 0.0)
                        val tapX = if (rcx > 0) rcx else cx
                        val tapY = if (rcy > 0) rcy else cy
                        if (tapX > 0 && tapY > 0 && iw > 0 && ih > 0) {
                            tapWebViewAtCssPoint(tapX, tapY, iw, ih)
                            waitTick(180L)
                        }
                    }
                    countryRowPicked = true
                    break
                }
                waitTick(140L)
            }

            if (countryRowPicked) {
                // Click OK / Save / Done / Confirm button inside "Select your country" modal
                for (confirmTry in 0..2) {
                    checkNotStopped()
                    val saveRes = runCatching {
                        clickElement(COUNTRY_PICKER_CONFIRM_TARGETS, 1_100L)
                    }.getOrNull()
                    waitTick(220L)
                    var stillOpen = waitForElement(listOf("Select your country", "Choose your country", "Select country code"), 110L) != null
                    if (stillOpen) {
                        val fallbackBtn = evalJsJson(
                            """
                            (function() {
                              $JS_SCROLL_IF_NEEDED
                              var queryDeep = function(sel) {
                                var out = [];
                                var visit = function(root) {
                                  if (!root || typeof root.querySelectorAll !== 'function') return;
                                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                                  var all = root.querySelectorAll('*');
                                  for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                                };
                                visit(document);
                                return out;
                              };
                              var isVis = function(el) {
                                if (!el || !el.isConnected) return false;
                                var cur = el;
                                while (cur && cur.nodeType === 1) {
                                  var st = window.getComputedStyle(cur);
                                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                                  cur = cur.parentElement;
                                }
                                var r = el.getBoundingClientRect();
                                return !!r && r.width > 18 && r.height > 16;
                              };
                              var btns = queryDeep('[role="dialog"] button, [aria-modal="true"] button, [role="dialog"] [role="button"], [aria-modal="true"] [role="button"], button, [role="button"], input[type="submit"]');
                              var priority = ['ok', 'okay', 'save', 'done', 'confirm', 'apply', 'continue', 'update', 'select'];
                              var picked = null;
                              for (var pi = 0; pi < priority.length && !picked; pi++) {
                                var needle = priority[pi];
                                picked = btns.find(function(b) {
                                  if (!isVis(b) || b.disabled || b.getAttribute('aria-disabled') === 'true') return false;
                                  var t = (b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                                  return t === needle;
                                });
                              }
                              if (!picked) return JSON.stringify({ ok: false });
                              try { picked.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'nearest' }); } catch(e) { scrollIfOffscreen(picked); }
                              scrollIfOffscreen(picked);
                              var r = picked.getBoundingClientRect();
                              var vv = window.visualViewport;
                              var ox = vv ? (vv.offsetLeft || 0) : 0;
                              var oy = vv ? (vv.offsetTop || 0) : 0;
                              var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                              var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                              var cx = r.left + r.width / 2;
                              var cy = r.top + r.height / 2;
                              var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
                              try { picked.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                              try { picked.dispatchEvent(new MouseEvent('mousedown', opts)); } catch(e) {}
                              try { picked.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                              try { picked.dispatchEvent(new MouseEvent('mouseup', opts)); } catch(e) {}
                              try { picked.click(); } catch(e) {}
                              return JSON.stringify({ ok: true, cx: cx - ox, cy: cy - oy, iw: iw, ih: ih });
                            })();
                            """.trimIndent()
                        )
                        val targetTap = fallbackBtn?.takeIf { it.optBoolean("ok") } ?: saveRes
                        if (targetTap != null) {
                            val cx = targetTap.optDouble("cx", -1.0)
                            val cy = targetTap.optDouble("cy", -1.0)
                            val iw = targetTap.optDouble("iw", 0.0)
                            val ih = targetTap.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(260L)
                            }
                        }
                        stillOpen = waitForElement(listOf("Select your country", "Choose your country", "Select country code"), 90L) != null
                    }
                    if (!stillOpen) {
                        // Verify parent label now reflects the selected country
                        val verified = evalJsString(
                            """
                            (function() {
                              var term = ${JSONObject.quote(searchTerm.lowercase())};
                              var disp = ${JSONObject.quote(displayName.lowercase())};
                              var dialDigits = ${JSONObject.quote(dialDigits)};
                              var code = ${JSONObject.quote(code.lowercase())};
                              var dial = ${JSONObject.quote(dial.lowercase())};
                              var sharedDial = (dial === '+1' || dial === '+7' || dial === '+44' || dial === '+61');
                              var dialRe = new RegExp('(?:^|\\D)\\+' + dialDigits + '(?:\\D|$)');
                              var body = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
                              if (body.includes('select your country') || body.includes('choose your country') || body.includes('select country code')) return 'no';
                              if (sharedDial) {
                                return (body.includes(term) || body.includes(disp) || new RegExp('\\b' + code + '\\b').test(body)) && dialRe.test(body) ? 'yes' : 'no';
                              }
                              return (body.includes(term) || body.includes(disp) || dialRe.test(body)) ? 'yes' : 'no';
                            })();
                            """.trimIndent()
                        )
                        if (verified == "yes") {
                            return CountryPickerResult(hasPicker = true, matched = true)
                        }
                        break
                    } else if (confirmTry < 2) {
                        evalJsJson(SmartDomEngine.buildStepScrollViewportJs(1))
                        waitTick(140L)
                    }
                }
            }
            waitTick(220L * (attempt + 1))
        }
        return CountryPickerResult(hasPicker = true, matched = false)
    }

    private var currentPasswordCache = ""

    suspend fun runAutomationLoop(
        password: String,
        country: Country2Fa,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit,
        onAccountCompleted: suspend (SavedAccountRecord) -> Unit
    ) {
        isStopped = false
        currentPasswordCache = password
        webView?.let { wv ->
            withContext(Dispatchers.Main) {
                applyRendererPriority(wv, important = true)
            }
        }
        val ctx = CycleContext(password = password, country = country)

        val steps = listOf(
            AutomationStep.OPEN_META,
            AutomationStep.CLICK_LOGIN,
            AutomationStep.CLICK_MOBILE_OPTION,
            AutomationStep.FILL_EMAIL,
            AutomationStep.CLICK_CONTINUE_META,
            AutomationStep.FILL_DOB_PASSWORD,
            AutomationStep.CLICK_CONTINUE_META2,
            AutomationStep.FILL_USERNAME,
            AutomationStep.CLICK_CONTINUE_META3,
            AutomationStep.CONFIRM_ACCOUNT_CHECK,
            AutomationStep.VERIFY_META_OTP,
            AutomationStep.MUSE_OTP_REDIRECT,
            AutomationStep.JOIN_WAITLIST_CHECK,
            // Stage 1: 2FA SMS / WhatsApp Number Entry (stops when SMS OTP prompt shows)
            AutomationStep.OPEN_2FA_URL,
            AutomationStep.CLICK_GET_STARTED,
            AutomationStep.CLICK_SMS_WHATSAPP,
            AutomationStep.CLICK_CONTINUE_2FA,
            AutomationStep.FILL_PHONE_2FA,
            AutomationStep.CLICK_NEXT_2FA,
            // Stage 2: Contact Info Mobile Add (same number)
            AutomationStep.OPEN_CONTACT_POINTS,
            AutomationStep.CLICK_ADD_CONTACT,
            AutomationStep.CLICK_ADD_MOBILE,
            AutomationStep.FILL_PHONE_CONTACT,
            // Stage 3: 2FA Authentication App Setup
            AutomationStep.SETUP_AUTH_APP_2FA,
            AutomationStep.VERIFY_AUTH_APP_2FA,
            // Stage 4: Mail Delete + Relogin + Save + Restart
            AutomationStep.CLICK_EMAIL_CONTACT,
            AutomationStep.CLICK_DELETE_EMAIL_OPTION,
            AutomationStep.CONFIRM_DELETE_EMAIL,
            AutomationStep.RELOGIN_AFTER_DELETE,
            AutomationStep.SAVE_CREDENTIALS,
            AutomationStep.CLEAR_AND_NEXT
        )

        var consecutiveRateLimits = 0
        var nextCredentialMode = SignupCredentialMode.CANADA_PHONE
        activeRunningTabsCount.incrementAndGet()

        try {
            while (!isStopped) {
                ctx.email = ""
                ctx.initialHotmail = ""
                ctx.savedSignupEmail = ""
                ctx.swappedToTempMail = false
                ctx.tempMailSwapEmail = ""
                ctx.credentialMode = nextCredentialMode
                ctx.signupCanadaPhone = ""
                ctx.triedInitialHotmailConfirm = false
                ctx.token = ""
                ctx.emailGeneratedInCycle = false
                ctx.emailDeleted = false
                ctx.username = ""
                ctx.displayName = ""
                ctx.metaOtpRequested = false
                ctx.metaOtpCode = ""
                ctx.museEmail = ""
                ctx.museToken = ""
                ctx.museOtpCompleted = false
                ctx.postMuseAuthLoginCompleted = false
                hasCompletedMuseOtpInCycle = false
                currentCycleWaitlistHandled = false
                currentCycleInMuseOrLater = false
                postMuseWaterfallBlockCount = 0
                postWaitlistWaterfallBlockCount = 0
                allowAccountsCenterOAuthUntilMs = 0L
                lastCaptchaCheckboxClickUrl = ""
                lastCaptchaCheckboxClickAtMs = 0L
                lastCaptchaChallengeSeenUrl = ""
                setCaptchaNavigationLock(false)
                extensionManager?.clearTabRecaptchaState(tabNumber - 1)
                ctx.waitlistHandled = false
                ctx.preOtpMailIds = emptySet()
                ctx.preOtpSnapshotTaken = false
                ctx.phone2fa = ""
                ctx.phone2faNational = ""
                ctx.phoneAddedConfirmed = false
                ctx.twoFactorKey = ""
                ctx.twoFactorEnabled = false
                ctx.twoFactorConfirmed = false
                ctx.capturedCookiesSnapshot = ""
                ctx.isStandaloneDobPage = false
                ctx.savedToVault = false
                suppressAutoRecoveryForCheckpoint = false
                val (dobY, dobM, dobD) = generateRandomDob()
                ctx.dobYear = dobY
                ctx.dobMonth = dobM
                ctx.dobDay = dobD

                stateDetector.reset()
                watchdogForceResetReason = null

                try {
                    coroutineScope {
                        val monitorJob = stateDetector.startMonitorLoop(
                            scope = this,
                            dispatcher = tabDispatcher,
                            isTabActive = { !isStopped },
                            probeState = { probeCurrentWebViewHealth() },
                            onRecoveryAction = { action ->
                                handleMonitorRecoveryAction(action, onLog)
                            },
                            shouldSuppressRecovery = {
                                isPageLoading ||
                                    captchaNavigationLockActive ||
                                    suppressAutoRecoveryForCheckpoint ||
                                    currentAutomationStep == AutomationStep.MANUAL_CAPTCHA ||
                                    currentAutomationStep == AutomationStep.UPLOAD_SELFIE ||
                                    (currentAutomationStep == AutomationStep.MUSE_OTP_REDIRECT &&
                                        currentLoadedUrl.contains("muse.ai", ignoreCase = true))
                            }
                        )
                        try {
                            for (step in steps) {
                                checkNotStopped()
                                currentAutomationStep = step
                                stateDetector.markStepProgress(step.key)
                                onStepChanged(step)
                                executeStepWithRetry(step, ctx, onStepChanged, onLog, onAccountCompleted)
                                waitTick(10L)
                            }
                        } finally {
                            monitorJob.cancel()
                        }
                    }
                    consecutiveRateLimits = 0
                    consecutiveAccessDenied = 0
                    consecutiveOopsErrors = 0
                    nextCredentialMode = SignupCredentialMode.CANADA_PHONE
                    emailDomainRotationStep = 0
                    useSoftwareLayerFallback = false
                    cycleAlreadyWiped = false
                } catch (e: CancellationException) {
                    currentAutomationStep = AutomationStep.IDLE
                    onStepChanged(AutomationStep.IDLE)
                    onLog("Automation stopped.", false)
                    return
                } catch (e: WatchdogTimeoutResetException) {
                    onLog("Tab $tabNumber recovered from freeze/timeout (${e.message}) — restarting clean cycle...", true)
                    wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = false) { msg -> onLog(msg, false) }
                    cycleAlreadyWiped = true
                    waitTick(350L)
                } catch (e: RendererRecoveredException) {
                    onLog("WebView renderer recovered; restarting clean cycle...", false)
                    wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = false) { msg -> onLog(msg, false) }
                    cycleAlreadyWiped = true
                    waitTick(220L)
                } catch (e: PasswordHideResetException) {
                    onLog("Password hidden on DOB page; cookies wiped, restarting with fresh contact...", false)
                    cycleAlreadyWiped = true
                    waitTick(250L)
                } catch (e: ExistingAccountRestartResetException) {
                    consecutiveOopsErrors = 0
                    forceMetaAiHomeOnNextOpen = true
                    fingerprintConsumedInAttempt = false
                    onLog(
                        "Login Password screen detected (${e.message}) — wiping session, rotating identity & restarting fresh from Meta AI Home (meta.ai)...",
                        true
                    )
                    wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = true) { msg -> onLog(msg, false) }
                    rotateDeviceInPlace(onLog, rotateBrowser = true, rebuildWebView = true, rotateProxy = true)
                    WebViewLifecycleManager.refreshRenderLayer(webView, useSoftwareFallback = useSoftwareLayerFallback)
                    cycleAlreadyWiped = true
                    waitTick(260L)
                } catch (e: OopsErrorResetException) {
                    consecutiveOopsErrors++
                    runCatching { dismissOopsErrorDialogIfPresent() }
                    if (consecutiveOopsErrors >= 3) {
                        consecutiveOopsErrors = 0
                        fingerprintConsumedInAttempt = true
                        onLog(
                            "Meta 'Oops! Something went wrong' occurred 3 times — rotating device (${activeDeviceProfile.id}), browser & proxy (${tempMailClient.proxyPool.currentTabProxyLabel(tabNumber - 1)}), wiping cookies, and restarting from Meta Home...",
                            true
                        )
                        wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = true) { msg -> onLog(msg, false) }
                        rotateDeviceInPlace(onLog, rotateBrowser = true, rebuildWebView = true, rotateProxy = true)
                        WebViewLifecycleManager.refreshRenderLayer(webView, useSoftwareFallback = useSoftwareLayerFallback)
                        fingerprintConsumedInAttempt = false
                        cycleAlreadyWiped = true
                        waitTick(900L)
                    } else {
                        fingerprintConsumedInAttempt = false
                        onLog(
                            "Meta 'Oops! Something went wrong' (#$consecutiveOopsErrors/3) — wiping session & returning to Meta Home...",
                            true
                        )
                        wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = true) { msg -> onLog(msg, false) }
                        cycleAlreadyWiped = true
                        waitTick(350L)
                    }
                } catch (e: MuseOtpRetryResetException) {
                    consecutiveAccessDenied++
                    consecutiveOopsErrors = 0
                    emailDomainRotationStep++
                    nextCredentialMode = nextCredentialModeAfterAccessDenied(ctx.credentialMode)
                    val nextLabel = when (nextCredentialMode) {
                        SignupCredentialMode.CANADA_PHONE -> "Canada (+1) mobile number"
                        SignupCredentialMode.GMAIL -> "Gmail"
                        SignupCredentialMode.HOTMAIL -> "Canada (+1) mobile number"
                    }
                    val retryDelayMs = Random.nextLong(1_000L, 2_000L)
                    onLog(
                        "Muse AI retry (${e.message}) — wiping session, rotating identity & retrying with $nextLabel after ${retryDelayMs}ms delay...",
                        true
                    )
                    wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = true) { msg -> onLog(msg, false) }
                    rotateDeviceInPlace(onLog, rotateBrowser = true, rebuildWebView = true, rotateProxy = true)
                    WebViewLifecycleManager.refreshRenderLayer(webView, useSoftwareFallback = useSoftwareLayerFallback)
                    fingerprintConsumedInAttempt = false
                    cycleAlreadyWiped = true
                    waitTick(retryDelayMs)
                } catch (e: AccessDeniedResetException) {
                    consecutiveAccessDenied++
                    consecutiveOopsErrors = 0
                    emailDomainRotationStep++
                    lastGlobalAccessDeniedAtMs = System.currentTimeMillis()
                    nextCredentialMode = nextCredentialModeAfterAccessDenied(ctx.credentialMode)
                    val prevLabel = when (ctx.credentialMode) {
                        SignupCredentialMode.CANADA_PHONE -> "Canada (+1) number"
                        SignupCredentialMode.GMAIL -> "Gmail"
                        SignupCredentialMode.HOTMAIL -> "Hotmail"
                    }
                    val nextLabel = when (nextCredentialMode) {
                        SignupCredentialMode.CANADA_PHONE -> "Canada (+1) mobile number"
                        SignupCredentialMode.GMAIL -> "Gmail"
                        SignupCredentialMode.HOTMAIL -> "Canada (+1) mobile number"
                    }
                    onLog(
                        "Access Denied with $prevLabel — immediately retrying with $nextLabel (Canada -> Gmail)...",
                        true
                    )
                    runCatching { clickElement(listOf("OK", "Ok"), 180L) }
                    val immediateGmailRetry = ctx.credentialMode == SignupCredentialMode.CANADA_PHONE &&
                        nextCredentialMode == SignupCredentialMode.GMAIL
                    val cooldownMs = if (immediateGmailRetry) {
                        Random.nextLong(160L, 320L)
                    } else {
                        Random.nextLong(900L, 1_600L)
                    }
                    onLog(
                        "Access Denied (#$consecutiveAccessDenied on ${activeBrowserProfile.displayName} / ${activeDeviceProfile.id} / ${tempMailClient.proxyPool.currentTabProxyLabel(tabNumber - 1)}) — rotating device & proxy, wiping storage & cookies (${cooldownMs}ms delay)...",
                        true
                    )
                    wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = true) { msg -> onLog(msg, false) }
                    rotateDeviceInPlace(onLog, rotateBrowser = true, rebuildWebView = true, rotateProxy = true)
                    WebViewLifecycleManager.refreshRenderLayer(webView, useSoftwareFallback = useSoftwareLayerFallback)
                    fingerprintConsumedInAttempt = false
                    cycleAlreadyWiped = true
                    waitTick(cooldownMs)
                } catch (e: Throwable) {
                    if (!ctx.savedToVault &&
                        (ctx.emailDeleted || ctx.twoFactorConfirmed) &&
                        ctx.twoFactorKey.isNotBlank() &&
                        ctx.phone2faNational.isNotBlank()
                    ) {
                        runCatching {
                            persistCompletedAccountToVault(ctx, onAccountCompleted, onLog)
                        }
                    }
                    val msg = e.message ?: "Unexpected automation error"
                    onLog("Failed after $MAX_STEP_RETRIES retries [${ctx.country.code}]: $msg — wiping cookies & restarting...", true)
                    waitForNetworkIfOffline(onLog)
                    val isRateLimit = msg.contains("rate limit", ignoreCase = true) ||
                        msg.contains("429", ignoreCase = true) ||
                        msg.contains("blocked", ignoreCase = true)
                    if (isRateLimit) {
                        consecutiveRateLimits++
                        val waitMs = (20_000L * consecutiveRateLimits).coerceAtMost(90_000L)
                        onLog("Rate limit backoff: waiting ${waitMs / 1000}s after wiping cookies...", true)
                        wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = true) { m -> onLog(m, false) }
                        cycleAlreadyWiped = true
                        waitTick(waitMs)
                    } else {
                        wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = false) { m -> onLog(m, false) }
                        cycleAlreadyWiped = true
                        waitTick(1100L)
                    }
                }
            }
        } finally {
            activeRunningTabsCount.updateAndGet { c -> (c - 1).coerceAtLeast(0) }
            suppressAutoRecoveryForCheckpoint = false
            setCaptchaNavigationLock(false)
            currentAutomationStep = AutomationStep.IDLE
            webView?.takeIf { !WebViewLifecycleManager.isDestroyed(it) }?.let { wv ->
                TabThreadPool.runOnUiThread {
                    runCatching { applyRendererPriority(wv, important = false) }
                }
            }
        }
        onStepChanged(AutomationStep.IDLE)
    }

    private suspend fun probeCurrentWebViewHealth(): WebViewHealthState {
        val wv = webView
        if (intentionalRebuildInProgress || rendererGone || wv == null) {
            return WebViewHealthState.Loading("Rebuilding WebView", 0)
        }
        val online = isDeviceNetworkOnline(wv.context)
        val rawProbe = withTimeoutOrNull(3_200L) {
            evalJs(WebViewStateDetector.DOM_PROBE_JS, timeoutMs = 3_000L)
        }
        val currentUrl = currentLoadedUrl.ifBlank { lastTargetUrl }
        val onMuseAiNow = currentUrl.contains("muse.ai", ignoreCase = true) ||
            (rawProbe != null && rawProbe.contains("\"isMuseHost\":true"))
        val checkpointStep = currentAutomationStep in setOf(
            AutomationStep.MANUAL_CAPTCHA,
            AutomationStep.UPLOAD_SELFIE,
            AutomationStep.MUSE_OTP_REDIRECT
        )
        val domCheckpointHint = rawProbe != null && (
            rawProbe.contains("\"hasCheckpointInteractive\":true") ||
                rawProbe.contains("\"hasHumanCheck\":true") ||
                rawProbe.contains("\"hasSelfiePrompt\":true")
            )
        suppressAutoRecoveryForCheckpoint = checkpointStep || domCheckpointHint
        val state = WebViewStateDetector.interpretProbe(
            rawProbeJson = rawProbe,
            fallbackUrl = currentUrl,
            mainFrameError = lastMainFrameError,
            mainFrameHttpStatus = lastMainFrameHttpStatus,
            isDeviceOnline = online,
            loadProgress = lastLoadProgress,
            isNativeLoading = isPageLoading,
            lastHeartbeatMs = stateDetector.lastHeartbeatMs,
            isInteractiveCheckpoint = checkpointStep || domCheckpointHint || onMuseAiNow,
            ramProfile = deviceRamProfile
        )
        if (state is WebViewHealthState.Ready || state is WebViewHealthState.Loading) {
            stateDetector.markHeartbeat(rawProbe?.take(64).orEmpty())
        }
        return state
    }

    private suspend fun handleMonitorRecoveryAction(
        action: RecoveryAction,
        onLog: (String, Boolean) -> Unit
    ) {
        if (isStopped || intentionalRebuildInProgress) return
        when (action) {
            is RecoveryAction.ReloadWithBackoff -> {
                onLog(
                    "State Monitor: ${action.reason} — auto-retry (${action.attempt}/${action.maxAttempts}) in ${action.backoffMs / 1000.0}s...",
                    true
                )
                delay(action.backoffMs)
                if (isStopped) return
                if (action.isNetworkIssue) {
                    waitForNetworkIfOffline(onLog, maxWaitMs = 35_000L)
                } else if (action.attempt >= 2) {
                    WebViewLifecycleManager.refreshRenderLayer(webView, useSoftwareFallback = useSoftwareLayerFallback)
                }
                val livePageUrl = currentLoadedUrl.takeIf {
                    it.startsWith("http") && !it.startsWith("https://localhost/") && !it.startsWith("chrome-error://")
                }
                val fallbackUrl = lastTargetUrl.takeIf { it.startsWith("http") }
                withContext(Dispatchers.Main) {
                    val wv = webView ?: return@withContext
                    if (!isUsableWebView(wv)) return@withContext
                    isPageLoading = true
                    lastMainFrameError = null
                    lastMainFrameHttpStatus = 0
                    runCatching {
                        wv.onResume()
                        val wvLiveUrl = wv.url?.takeIf {
                            it.startsWith("http") && !it.startsWith("https://localhost/") && !it.startsWith("chrome-error://")
                        }
                        when {
                            shouldRedirectMonitorAuthFallbackToHome(
                                attempt = action.attempt,
                                isNetworkIssue = action.isNetworkIssue,
                                currentUrl = wvLiveUrl.orEmpty(),
                                currentStep = currentAutomationStep,
                                captchaLockActive = captchaNavigationLockActive
                            ) ->
                                wv.loadUrl(resolveBlockedWaterfallRedirectUrl(countBounce = false) ?: "https://www.meta.ai/")
                            wvLiveUrl != null -> wv.reload()
                            livePageUrl != null -> wv.loadUrl(livePageUrl)
                            fallbackUrl != null -> wv.loadUrl(fallbackUrl)
                        }
                    }
                }
            }
            is RecoveryAction.RebuildStalledWebView -> {
                onLog("State Monitor: ${action.reason} — rebuilding stuck/white WebView cleanly...", true)
                val rebuildCb = onRequestWebViewRebuild
                if (rebuildCb != null) {
                    intentionalRebuildInProgress = true
                    try {
                        withContext(Dispatchers.Main) {
                            rebuildCb.invoke()
                        }
                        val deadline = System.currentTimeMillis() + 5_000L
                        while (System.currentTimeMillis() < deadline && !isStopped) {
                            if (webView != null && !rendererGone) break
                            delay(60L)
                        }
                    } finally {
                        intentionalRebuildInProgress = false
                    }
                }
                watchdogForceResetReason = action.reason
            }
        }
    }

    private suspend fun executeStepWithRetry(
        step: AutomationStep,
        ctx: CycleContext,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit,
        onAccountCompleted: suspend (SavedAccountRecord) -> Unit
    ) {
        var lastError: Throwable? = null
        val totalAttempts = MAX_STEP_RETRIES + 1
        for (attempt in 0..MAX_STEP_RETRIES) {
            checkNotStopped()
            currentAutomationStep = step
            onStepChanged(step)
            stateDetector.markHeartbeat("step:${step.key}:try:$attempt")
            try {
                if (attempt > 0) {
                    val backoff = (550L * attempt).coerceAtMost(2_600L) + Random.nextLong(80L, 220L)
                    onLog("Retrying ${step.key} ($attempt/$MAX_STEP_RETRIES)...", false)
                    waitTick(backoff)
                    recoverFromNetworkErrorIfNeeded(onLog)
                    if (isPageLoading) {
                        waitForLoadingToFinish(5_500L)
                    }
                    stateDetector.markHeartbeat("step:${step.key}:after_wait:$attempt")
                }
                if (step != AutomationStep.OPEN_META &&
                    step != AutomationStep.CLEAR_AND_NEXT &&
                    step !in POST_WAITLIST_ACCOUNTS_CENTER_STEPS
                ) {
                    val (limited, reason) = detectRateLimitOrBlock()
                    if (limited) throw IllegalStateException("Rate limit detected ($reason)")
                }
                if (step != AutomationStep.OPEN_META && step != AutomationStep.CLEAR_AND_NEXT && isPageLoading) {
                    waitForLoadingToFinish(3_500L)
                }
                runStep(step, ctx, onStepChanged, onLog, onAccountCompleted)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: WatchdogTimeoutResetException) {
                throw e
            } catch (e: RendererRecoveredException) {
                throw e
            } catch (e: AccessDeniedResetException) {
                throw e
            } catch (e: ExistingAccountRestartResetException) {
                throw e
            } catch (e: MuseOtpRetryResetException) {
                throw e
            } catch (e: OopsErrorResetException) {
                throw e
            } catch (e: PasswordHideResetException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                onLog("Step ${step.key} attempt ${attempt + 1}/$totalAttempts failed: ${e.message}", true)
                recoverFromNetworkErrorIfNeeded(onLog)
            }
        }
        throw lastError ?: IllegalStateException("Step ${step.key} failed after $MAX_STEP_RETRIES retries")
    }

    private suspend fun runStep(
        step: AutomationStep,
        ctx: CycleContext,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit,
        onAccountCompleted: suspend (SavedAccountRecord) -> Unit
    ) {
        when (step) {
            AutomationStep.IDLE,
            AutomationStep.STARTING,
            AutomationStep.RELOGIN_CHECKPOINT,
            AutomationStep.MANUAL_CAPTCHA,
            AutomationStep.UPLOAD_SELFIE -> Unit

            AutomationStep.OPEN_META,
            AutomationStep.CLICK_LOGIN,
            AutomationStep.CLICK_MOBILE_OPTION,
            AutomationStep.FILL_EMAIL,
            AutomationStep.CLICK_CONTINUE_META,
            AutomationStep.FILL_DOB_PASSWORD,
            AutomationStep.CLICK_CONTINUE_META2,
            AutomationStep.FILL_USERNAME,
            AutomationStep.CLICK_CONTINUE_META3,
            AutomationStep.CONFIRM_ACCOUNT_CHECK -> runMetaSignupStep(step, ctx, onLog, onStepChanged)

            AutomationStep.VERIFY_META_OTP -> runMetaOtpStep(ctx, onStepChanged, onLog)

            AutomationStep.MUSE_OTP_REDIRECT -> runMuseOtpRedirectStep(ctx, onStepChanged, onLog)

            AutomationStep.JOIN_WAITLIST_CHECK -> runJoinWaitlistCheckStep(ctx, onStepChanged, onLog)

            AutomationStep.OPEN_2FA_URL,
            AutomationStep.CLICK_GET_STARTED,
            AutomationStep.CLICK_SMS_WHATSAPP,
            AutomationStep.CLICK_CONTINUE_2FA,
            AutomationStep.FILL_PHONE_2FA,
            AutomationStep.CLICK_NEXT_2FA -> runSms2FaStep(step, ctx, onStepChanged, onLog)

            AutomationStep.OPEN_CONTACT_POINTS,
            AutomationStep.CLICK_ADD_CONTACT,
            AutomationStep.CLICK_ADD_MOBILE,
            AutomationStep.FILL_PHONE_CONTACT -> runContactMobileStep(step, ctx, onLog, onStepChanged)

            AutomationStep.SETUP_AUTH_APP_2FA,
            AutomationStep.VERIFY_AUTH_APP_2FA -> runAuthApp2FaStep(step, ctx, onLog)

            AutomationStep.CLICK_EMAIL_CONTACT,
            AutomationStep.CLICK_DELETE_EMAIL_OPTION,
            AutomationStep.CONFIRM_DELETE_EMAIL,
            AutomationStep.RELOGIN_AFTER_DELETE,
            AutomationStep.SAVE_CREDENTIALS,
            AutomationStep.CLEAR_AND_NEXT -> runEmailDeleteAndSaveStep(step, ctx, onLog, onAccountCompleted)
        }
    }

    private suspend fun runMetaSignupStep(
        step: AutomationStep,
        ctx: CycleContext,
        onLog: (String, Boolean) -> Unit,
        onStepChanged: ((AutomationStep) -> Unit)? = null
    ) {
        when (step) {
            AutomationStep.OPEN_META -> {
                if (fingerprintConsumedInAttempt) {
                    rotateDeviceInPlace(onLog, rotateBrowser = true, rebuildWebView = false, rotateProxy = true)
                } else {
                    webView?.context?.let { tempMailClient.proxyPool.syncWebViewProxyForTab(it, tabNumber - 1) }
                }
                if (!cycleAlreadyWiped) {
                    wipeSessionAndCookies(
                        loadStandbyAfterWipe = false,
                        forceCookieWipe = multiProfileActive || allowSharedCookieWipe()
                    )
                }
                cycleAlreadyWiped = false
                fingerprintConsumedInAttempt = true
                acquireMetaEntrySlot(
                    afterAccessDenied = consecutiveAccessDenied > 0,
                    denialStreak = consecutiveAccessDenied
                )

                val entryReferer = if (activeBrowserProfile.id.startsWith("edge")) {
                    "https://www.bing.com/"
                } else {
                    "https://www.google.com/"
                }
                val entryUrl = if (forceMetaAiHomeOnNextOpen) {
                    forceMetaAiHomeOnNextOpen = false
                    "https://www.meta.ai/"
                } else if (consecutiveAccessDenied % 2 == 1) {
                    "https://meta.ai/"
                } else {
                    "https://www.meta.ai/"
                }
                onLog("[${currentDeviceLabel()}] Opening $entryUrl directly with fresh cookies & storage...", false)
                navigateAndWait(
                    entryUrl,
                    Random.nextLong(45L, 90L),
                    extraHeaders = mapOf("Referer" to entryReferer)
                )
                val (limited, reason) = detectRateLimitOrBlock()
                if (limited) throw IllegalStateException("Rate limit detected ($reason)")
                val ready = waitForElement(
                    listOf(
                        "Log in", "Login", "Sign in", "লগ ইন", "সাইন ইন",
                        "a[href*=\"auth.meta.com\"]", "a[href*=\"/login\"]",
                        "[aria-label*=\"Log in\" i]", "[aria-label*=\"Sign in\" i]",
                        "[data-testid*=\"login\" i]",
                        "Sign up",
                        "button[aria-label*=\"Menu\" i]", "[role=\"button\"][aria-label*=\"Menu\" i]",
                        "button[aria-label*=\"sidebar\" i]", "[role=\"button\"][aria-label*=\"sidebar\" i]",
                        "Decline optional cookies", "Only allow essential cookies", "Allow all cookies",
                        "Use mobile number or email address", "Use mobile number or email",
                        "Log in or sign up"
                    ),
                    LONG_POLL_MS
                ) ?: throw IllegalStateException("meta.ai Log in controls did not render")
                waitTick(Random.nextLong(40L, 75L))
                onLog("Loaded meta.ai ($ready ready).", false)
            }

            AutomationStep.CLICK_LOGIN -> runClickLoginStep(onLog)

            AutomationStep.CLICK_MOBILE_OPTION -> runClickMobileOptionStep(onLog)

            AutomationStep.FILL_EMAIL -> runFillEmailStep(ctx, onLog)

            AutomationStep.CLICK_CONTINUE_META -> {
                ctx.triedInitialHotmailConfirm = ctx.initialHotmail.isNotBlank() && ctx.credentialMode != SignupCredentialMode.CANADA_PHONE
                if (detectExistingAccountLoginPasswordScreen(ctx.isStandaloneDobPage)) {
                    throw ExistingAccountRestartResetException("Credential ${ctx.email} hit existing-account password screen")
                }
                val nextTargets = listOf(
                    "Get started on Meta AI",
                    "We'll create your Meta account",
                    "What's your birthday?",
                    "Enter your password",
                    "Forgot password",
                    "Forgotten password",
                    "input[type=\"password\"]",
                    "select[aria-label*=\"Year\" i]",
                    "[role=\"combobox\"][aria-label*=\"Year\" i]"
                )
                for (phoneErrRetry in 0..2) {
                    val bodyBeforeClick = evalJsString(
                        "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').toLowerCase()"
                    ).orEmpty()
                    val preErr = extractPhoneFormErrorReason(bodyBeforeClick)
                    if (preErr != null && waitForElement(EMAIL_INPUT_SELECTORS, 80L) != null) {
                        val preferGmail = ctx.credentialMode == SignupCredentialMode.GMAIL
                        val (freshNational, freshEmail) = regenerateFreshPhoneAndEmail(
                            ctx = ctx,
                            country = Country2Fa.CA,
                            preferGmail = preferGmail,
                            updateSignupEmail = false
                        )
                        if (phoneErrRetry == 0) {
                            val pickerRes = ensureCountryCodeSelectedIfPresent(Country2Fa.CA)
                            val formattedCa = formatPhoneForEntry(
                                country = Country2Fa.CA,
                                national = freshNational,
                                hasCountryPicker = pickerRes.hasPicker,
                                countryPickerMatched = pickerRes.matched
                            )
                            val fullCa = "${Country2Fa.CA.dialCode}$freshNational"
                            ctx.signupCanadaPhone = fullCa
                            ctx.email = fullCa
                            ctx.savedSignupEmail = freshEmail
                            fillInput(EMAIL_INPUT_SELECTORS, formattedCa, matchDigitsOnly = true)
                            onLog("Detected '$preErr' — generated fresh number ($formattedCa) & email ($freshEmail), retrying...", true)
                        } else {
                            ctx.initialHotmail = freshEmail
                            ctx.savedSignupEmail = freshEmail
                            ctx.email = freshEmail
                            ctx.credentialMode = if (preferGmail) SignupCredentialMode.GMAIL else SignupCredentialMode.HOTMAIL
                            fillInput(EMAIL_INPUT_SELECTORS, freshEmail)
                            onLog("Detected '$preErr' again — generated fresh number & entered fresh email ($freshEmail)...", true)
                        }
                        waitTick(90L)
                    }
                    try {
                        clickUntilNextScreen(
                            clickTargets = listOf("Continue", "Next", "button[type=\"submit\"]"),
                            nextTargets = nextTargets,
                            maxClicks = if (phoneErrRetry == 0) 3 else 4,
                            perClickWaitMs = 1750L,
                            finalPollMs = if (phoneErrRetry < 2) 1_600L else LONG_POLL_MS
                        )
                        break
                    } catch (e: Throwable) {
                        val postBody = evalJsString(
                            "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').toLowerCase()"
                        ).orEmpty()
                        val phoneErr = extractPhoneFormErrorReason(postBody)
                        if (phoneErr != null && phoneErrRetry < 2 && waitForElement(EMAIL_INPUT_SELECTORS, 120L) != null) {
                            val preferGmail = ctx.credentialMode == SignupCredentialMode.GMAIL
                            val (freshNational, freshEmail) = regenerateFreshPhoneAndEmail(
                                ctx = ctx,
                                country = Country2Fa.CA,
                                preferGmail = preferGmail,
                                updateSignupEmail = false
                            )
                            if (phoneErrRetry == 0) {
                                val pickerRes = ensureCountryCodeSelectedIfPresent(Country2Fa.CA)
                                val formattedCa = formatPhoneForEntry(
                                    country = Country2Fa.CA,
                                    national = freshNational,
                                    hasCountryPicker = pickerRes.hasPicker,
                                    countryPickerMatched = pickerRes.matched
                                )
                                val fullCa = "${Country2Fa.CA.dialCode}$freshNational"
                                ctx.signupCanadaPhone = fullCa
                                ctx.email = fullCa
                                ctx.savedSignupEmail = freshEmail
                                fillInput(EMAIL_INPUT_SELECTORS, formattedCa, matchDigitsOnly = true)
                                onLog("Meta showed '$phoneErr' — generated fresh number ($formattedCa) & email ($freshEmail)...", true)
                            } else {
                                ctx.initialHotmail = freshEmail
                                ctx.savedSignupEmail = freshEmail
                                ctx.email = freshEmail
                                ctx.credentialMode = if (preferGmail) SignupCredentialMode.GMAIL else SignupCredentialMode.HOTMAIL
                                fillInput(EMAIL_INPUT_SELECTORS, freshEmail)
                                onLog("Meta repeated '$phoneErr' — switched to fresh generated email ($freshEmail)...", true)
                            }
                            waitTick(90L)
                            continue
                        }
                        throw e
                    }
                }
                waitTick(80L)
                if (detectExistingAccountLoginPasswordScreen(ctx.isStandaloneDobPage)) {
                    throw ExistingAccountRestartResetException("Credential ${ctx.email} showed login password instead of signup")
                }
            }

            AutomationStep.FILL_DOB_PASSWORD -> {
                if (detectExistingAccountLoginPasswordScreen(ctx.isStandaloneDobPage)) {
                    throw ExistingAccountRestartResetException("Credential ${ctx.email} showed login password before DOB")
                }
                if (waitForElement(META_DETAILS_OR_CONFIRM_TARGETS, 220L) != null) return
                onLog("Setting DOB ${ctx.dobMonth}/${ctx.dobDay}/${ctx.dobYear} (Month -> Day -> Year) & password...", false)
                fillDobFields(ctx.dobYear, ctx.dobMonth, ctx.dobDay)
                waitTick(120L)
                if (detectExistingAccountLoginPasswordScreen(ctx.isStandaloneDobPage)) {
                    throw ExistingAccountRestartResetException("Credential ${ctx.email} switched to login password screen")
                }
                val pwdFilled = fillPasswordFieldIfVisible()
                if (pwdFilled) {
                    onLog("Filled DOB and account password.", false)
                    return
                }
                val isStandaloneBirthday = waitForElement(listOf("What's your birthday?"), 220L) != null
                if (isStandaloneBirthday) {
                    ctx.isStandaloneDobPage = true
                    onLog("Standalone birthday page; continuing to password screen...", false)
                    return
                }
                ctx.passwordHideResets += 1
                wipeSessionAndCookies(loadStandbyAfterWipe = false)
                if (ctx.passwordHideResets <= MAX_PASSWORD_HIDE_RESETS) {
                    throw PasswordHideResetException(ctx.passwordHideResets)
                }
                throw IllegalStateException("Password field stayed hidden after session resets")
            }

            AutomationStep.CLICK_CONTINUE_META2 -> {
                if (detectExistingAccountLoginPasswordScreen(ctx.isStandaloneDobPage)) {
                    throw ExistingAccountRestartResetException("Credential ${ctx.email} showed login password on Continue")
                }
                if (waitForElement(META_DETAILS_OR_CONFIRM_TARGETS, 250L) != null) return
                val nextTargets = META_DETAILS_OR_CONFIRM_TARGETS + PASSWORD_SELECTORS + listOf("Create a password", "Enter your password", "Forgot password")
                clickUntilNextScreen(
                    clickTargets = listOf("Continue", "Next", "button[type=\"submit\"]"),
                    nextTargets = nextTargets,
                    maxClicks = 5,
                    perClickWaitMs = 2200L,
                    finalPollMs = LONG_POLL_MS
                )
                if (detectExistingAccountLoginPasswordScreen(ctx.isStandaloneDobPage)) {
                    throw ExistingAccountRestartResetException("Credential ${ctx.email} showed login password after DOB submit")
                }
                if (waitForElement(META_DETAILS_OR_CONFIRM_TARGETS, 160L) == null && fillPasswordFieldIfVisible()) {
                    if (detectExistingAccountLoginPasswordScreen(ctx.isStandaloneDobPage)) {
                        throw ExistingAccountRestartResetException("Credential ${ctx.email} showed login password instead of create password")
                    }
                    clickUntilNextScreen(
                        clickTargets = listOf("Continue", "Next", "button[type=\"submit\"]"),
                        nextTargets = META_DETAILS_OR_CONFIRM_TARGETS,
                        maxClicks = 5,
                        perClickWaitMs = 2200L,
                        finalPollMs = LONG_POLL_MS
                    )
                }
            }

            AutomationStep.FILL_USERNAME -> {
                val alreadyConfirmed = !isMetaOtpInputPresent() &&
                    !isEditEmailInputVisible() &&
                    waitForElement(
                        listOf("By tapping Confirm", "you'll create a Meta account", "agree to these terms and policies"),
                        220L
                    ) != null && waitForElement(
                        listOf(
                            "Edit your Meta AI details",
                            "Name (Optional)",
                            "Username",
                            "input[name*=\"username\" i]",
                            "input[autocomplete=\"username\"]",
                            "input:not([type=\"hidden\"]):not([type=\"submit\"]):not([type=\"button\"])"
                        ),
                        150L
                    ) == null
                if (alreadyConfirmed) return

                waitForElement(
                    listOf("Edit your Meta AI details", "Name (Optional)", "Username", "input"),
                    POLL_ELEMENT_MS
                ) ?: throw IllegalStateException("Edit your Meta AI details form did not appear")
                waitTick(160L)

                val triedNames = mutableSetOf<String>()
                val randomName = generateDistinctRealisticName(triedNames)
                ctx.displayName = randomName
                ctx.username = fillDetailsNameAndReadUsername(randomName)
                onLog("Profile ready: ${ctx.username} (Name: $randomName)", false)
            }

            AutomationStep.CLICK_CONTINUE_META3 -> runClickContinueMeta3Step(ctx, onLog)

            AutomationStep.CONFIRM_ACCOUNT_CHECK -> runConfirmAccountCheckStep(ctx, onLog)

            else -> Unit
        }
    }

    private fun regenerateFreshPhoneAndEmail(
        ctx: CycleContext,
        country: Country2Fa = ctx.country,
        preferGmail: Boolean = false,
        updateSignupEmail: Boolean = true
    ): Pair<String, String> {
        val (freshNational, freshEmail) = regeneratePhoneAndEmailPair(country = country, preferGmail = preferGmail)
        val fullPhone = if (country == Country2Fa.BD) freshNational else "${country.dialCode}$freshNational"
        if (country == Country2Fa.CA && ctx.credentialMode == SignupCredentialMode.CANADA_PHONE) {
            ctx.signupCanadaPhone = fullPhone
        }
        ctx.phone2faNational = freshNational
        ctx.phone2fa = fullPhone
        ctx.savedSignupEmail = freshEmail
        if (updateSignupEmail) {
            ctx.initialHotmail = freshEmail
            ctx.email = freshEmail
        }
        return freshNational to freshEmail
    }

    private suspend fun recoverFromWrongClickNavigation(
        fallbackUrl: String,
        onLog: (String, Boolean) -> Unit
    ): Boolean {
        val cur = getWebViewUrl()
        if (!isMuseWrongDestinationUrl(cur) && !isMetaWrongHelpOrPolicyUrl(cur)) {
            return false
        }
        onLog("Detected wrong-page click ($cur) — navigating back to retry correct target...", true)
        val wentBack = withContext(Dispatchers.Main) {
            val wv = webView
            if (wv != null && isUsableWebView(wv) && wv.canGoBack()) {
                wv.goBack()
                true
            } else {
                false
            }
        }
        if (wentBack) {
            waitTick(180L, adaptive = false)
            waitForLoadingToFinish(3_200L)
        }
        val afterBack = getWebViewUrl()
        if (isMuseWrongDestinationUrl(afterBack) || isMetaWrongHelpOrPolicyUrl(afterBack) || afterBack.isBlank()) {
            navigateAndWait(fallbackUrl, 60L)
        }
        return true
    }

    private suspend fun clickStrictEmailContactRow(email: String, excludePhone: String): JSONObject? {
        val cleanEmail = email.trim().lowercase()
        val localPart = cleanEmail.substringBefore('@')
        val excludeDigits = excludePhone.replace(Regex("\\D"), "").takeLast(7)
        return evalJsJson(
            """
            (function() {
              $JS_SCROLL_IF_NEEDED
              var targetEmail = ${JSONObject.quote(cleanEmail)};
              var localPrefix = ${JSONObject.quote(if (localPart.isNotBlank()) "$localPart@" else "")};
              var excludeDigits = ${JSONObject.quote(excludeDigits)};
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width >= 24 && r.height >= 16;
              };
              var isEnabled = function(el) {
                if (!el || el.disabled || el.getAttribute('aria-disabled') === 'true') return false;
                var st = window.getComputedStyle(el);
                return !st || st.pointerEvents !== 'none';
              };
              var normText = function(el) {
                return (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
              };
              var containsExcludedPhone = function(t) {
                if (t.indexOf('mobile number') >= 0 || t.indexOf('phone number') >= 0 ||
                    t.indexOf('add new contact') >= 0 || t.indexOf('add a new contact') >= 0) return true;
                var digits = t.replace(/\D/g, '');
                if (excludeDigits.length >= 5 && digits.indexOf(excludeDigits) >= 0) return true;
                return /\+\s*\d[\d\s-]{5,}/.test(t) && (!targetEmail || t.indexOf(targetEmail) < 0);
              };
              var rows = Array.from(document.querySelectorAll('a, button, [role="button"], [role="listitem"], [tabindex="0"]'))
                .filter(function(el) {
                  if (!isVis(el) || !isEnabled(el)) return false;
                  var r = el.getBoundingClientRect();
                  return r.height <= 210;
                });
              var scored = [];
              for (var i = 0; i < rows.length; i++) {
                var el = rows[i];
                var t = normText(el);
                if (!t || containsExcludedPhone(t)) continue;
                var pri = -1;
                if (targetEmail && t.indexOf(targetEmail) >= 0) pri = 0;
                else if (localPrefix && t.indexOf(localPrefix) >= 0) pri = 1;
                else if (t.indexOf('@') >= 0) pri = 2;
                if (pri < 0) continue;
                var r = el.getBoundingClientRect();
                scored.push({ el: el, pri: pri, area: r.width * r.height });
              }
              if (scored.length === 0) {
                var leaves = Array.from(document.querySelectorAll('span, div, p')).filter(function(el) {
                  if (!isVis(el)) return false;
                  var t = normText(el);
                  if (!t || containsExcludedPhone(t)) return false;
                  return (targetEmail && t.indexOf(targetEmail) >= 0) || (localPrefix && t.indexOf(localPrefix) >= 0);
                });
                for (var j = 0; j < leaves.length; j++) {
                  var leaf = leaves[j];
                  var row = (leaf.closest && leaf.closest('a, button, [role="button"], [role="listitem"], [tabindex="0"]')) || leaf;
                  var rt = normText(row);
                  var target = (containsExcludedPhone(rt) || row.getBoundingClientRect().height > 210) ? leaf : row;
                  var rr = target.getBoundingClientRect();
                  scored.push({ el: target, pri: 1, area: rr.width * rr.height });
                }
              }
              if (scored.length === 0) return JSON.stringify({ ok: false });
              scored.sort(function(a, b) {
                if (a.pri !== b.pri) return a.pri - b.pri;
                return a.area - b.area;
              });
              var hit = scored[0].el;
              try { hit.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'nearest' }); } catch(e) { scrollIfOffscreen(hit); }
              var r = hit.getBoundingClientRect();
              var vv = window.visualViewport;
              var ox = vv ? (vv.offsetLeft || 0) : 0;
              var oy = vv ? (vv.offsetTop || 0) : 0;
              var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
              var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
              var cx = r.left + r.width / 2;
              var cy = r.top + r.height / 2;
              var topEl = null;
              try { topEl = document.elementFromPoint(cx, cy); } catch(e) {}
              var onTop = !topEl || hit === topEl || hit.contains(topEl) || topEl.contains(hit);
              var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
              try { hit.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
              try { hit.dispatchEvent(new MouseEvent('mousedown', opts)); } catch(e) {}
              try { hit.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
              try { hit.dispatchEvent(new MouseEvent('mouseup', opts)); } catch(e) {}
              try { hit.click(); } catch(e) {}
              return JSON.stringify({
                ok: true,
                onTop: onTop,
                text: normText(hit).slice(0, 80),
                cx: cx - ox,
                cy: cy - oy,
                iw: iw,
                ih: ih
              });
            })();
            """.trimIndent()
        )
    }

    private suspend fun runClickLoginStep(onLog: (String, Boolean) -> Unit) {
        val strictAuthEmailInputs = listOf(
            "input[aria-label*=\"mobile number or email\" i]",
            "input[placeholder*=\"mobile number or email\" i]",
            "input[type=\"email\"]",
            "input[inputmode=\"email\"]",
            "input[name=\"email\"]",
            "input[aria-label*=\"email\" i]",
            "input[placeholder*=\"email\" i]",
            "input[autocomplete=\"email\"]"
        )
        val nextTargets = listOf(
            "Use mobile number or email address",
            "Use mobile number or email",
            "Use phone number or email",
            "Use phone or email",
            "Continue with mobile number or email",
            "Continue with phone or email",
            "Continue with email or phone",
            "Continue with email",
            "Log in or sign up",
            "Sign up with email",
            "Use email address",
            "Use another profile",
            "Use another account",
            "Log in to another account",
            "Log into another account",
            "Continue with another account",
            "Continue with Facebook",
            "Continue with Instagram",
            "Create a Meta account",
            "Create Meta account",
            "Log in to Meta",
            "Sign up for Meta",
            "মোবাইল নম্বর বা ইমেল",
            "লগ ইন বা সাইন আপ"
        ) + strictAuthEmailInputs
        if (waitForElement(nextTargets, 220L) != null) return

        val overlayDismissTargets = listOf(
            "Decline optional cookies",
            "Only allow essential cookies",
            "Allow all cookies",
            "Not now",
            "Continue on web",
            "Stay on web",
            "Dismiss"
        )
        val loginTargets = listOf(
            "a[href*=\"auth.meta.com\"]",
            "a[href*=\"/login\"]",
            "[data-testid*=\"login\" i]",
            "[aria-label*=\"Log in\" i]",
            "[aria-label*=\"Sign in\" i]",
            "Log in or sign up",
            "Log in",
            "Login",
            "Sign in",
            "Sign up",
            "লগ ইন",
            "সাইন ইন"
        )
        val menuTargets = listOf(
            "button[aria-label*=\"menu\" i]",
            "[role=\"button\"][aria-label*=\"menu\" i]",
            "button[aria-label*=\"sidebar\" i]",
            "[role=\"button\"][aria-label*=\"sidebar\" i]",
            "[aria-label*=\"open navigation\" i]",
            "button[aria-label*=\"navigation\" i]",
            "button[aria-label*=\"account\" i]"
        )

        var opened = false
        for (tapAttempt in 1..6) {
            checkNotStopped()
            if (recoverFromWrongClickNavigation("https://www.meta.ai/", onLog)) {
                continue
            }
            if (isMetaAccountChooserPage()) {
                redirectChooserToMetaAuth(clearSessionFirst = true, onLog = onLog)
                if (waitForElement(nextTargets, 2_500L) != null) {
                    opened = true
                    break
                }
                continue
            }
            if (waitForElement(nextTargets, 220L) != null) {
                opened = true
                break
            }

            val curUrlBefore = getWebViewUrl()
            if (curUrlBefore.contains("auth.meta.com", ignoreCase = true) ||
                curUrlBefore.contains("accountscenter.meta.com", ignoreCase = true)
            ) {
                val overlayOnAuth = waitForElement(overlayDismissTargets, 140L)
                if (overlayOnAuth != null) {
                    runCatching { clickElement(listOf(overlayOnAuth), 900L) }
                    waitTick(250L)
                }
                if (waitForElement(nextTargets, 4500L) != null) {
                    opened = true
                    break
                }
            }

            // Dismiss cookie / app banners that swallow taps or shift layout on different phones
            val overlayBtn = waitForElement(overlayDismissTargets, 160L)
            if (overlayBtn != null) {
                runCatching { clickElement(listOf(overlayBtn), 900L) }
                waitTick(240L)
                if (waitForElement(nextTargets, 200L) != null) {
                    opened = true
                    break
                }
            }

            if (tapAttempt >= 2) {
                runCatching {
                    evalJs(
                        """
                        (function() {
                          var btns = Array.from(document.querySelectorAll('button, [role="button"], a'));
                          for (var i = 0; i < btns.length; i++) {
                            var b = btns[i];
                            var r = b.getBoundingClientRect();
                            if (!r || r.top < 0 || r.top > 180 || r.width > 64 || r.height > 64) continue;
                            var aria = (b.getAttribute('aria-label') || '').toLowerCase();
                            var txt = (b.innerText || b.textContent || '').trim();
                            var looksClose = aria.includes('close') || aria.includes('dismiss') || txt === '×' || txt === '✕' || txt === 'X';
                            if (!looksClose) continue;
                            var box = b.parentElement;
                            for (var d = 0; d < 4 && box; d++) {
                              var bt = (box.innerText || '').toLowerCase();
                              if (bt.includes('meta ai') && bt.includes('get')) {
                                b.click();
                                return true;
                              }
                              box = box.parentElement;
                            }
                          }
                          return false;
                        })();
                        """.trimIndent()
                    )
                }
                waitTick(140L)
            }

            var resolvedHref = ""
            var usedText = "Log in"

            if (tapAttempt % 2 == 1) {
                // Odd attempts (starting with 1): pure native finger touch FIRST (preserves user activation + Referer)
                var targetBox = measureElementCenter(loginTargets)
                if (targetBox == null || !targetBox.optBoolean("ok")) {
                    val menuBtn = runCatching { clickElement(menuTargets, 900L) }.getOrNull()
                    if (menuBtn != null) {
                        val freshMenu = measureElementCenter(menuTargets)?.takeIf { it.optBoolean("ok") } ?: menuBtn
                        val mcx = freshMenu.optDouble("cx", -1.0)
                        val mcy = freshMenu.optDouble("cy", -1.0)
                        val miw = freshMenu.optDouble("iw", 0.0)
                        val mih = freshMenu.optDouble("ih", 0.0)
                        if (mcx > 0 && mcy > 0 && miw > 0 && mih > 0 && waitForElement(loginTargets, 200L) == null) {
                            tapWebViewAtCssPoint(mcx, mcy, miw, mih)
                        }
                        waitTick(350L)
                        targetBox = measureElementCenter(loginTargets)
                    }
                }
                if (targetBox != null && targetBox.optBoolean("ok")) {
                    resolvedHref = targetBox.optString("href")
                    usedText = targetBox.optString("text").ifBlank { "Log in" }
                    if (tapWebViewVerifiedTarget(targetBox)) {
                        onLog("Tapped Login ($usedText) [try $tapAttempt/6].", false)
                        waitTick(480L)
                        if (waitForElement(nextTargets, 950L) != null) {
                            opened = true
                            break
                        }
                    }
                    if (!getWebViewUrl().contains("auth.meta.com", ignoreCase = true) &&
                        waitForElement(loginTargets, 140L) != null
                    ) {
                        runCatching { clickElement(loginTargets, 1400L) }
                        waitTick(380L)
                        if (waitForElement(nextTargets, 850L) != null) {
                            opened = true
                            break
                        }
                    }
                } else {
                    waitTick(350L)
                }
            } else {
                // Even attempts: DOM/React clickElement first, then fresh-coordinate finger tap + Enter if still on meta.ai
                var clickRes = runCatching { clickElement(loginTargets, 1800L) }.getOrNull()
                if (clickRes == null) {
                    val menuBtn = runCatching { clickElement(menuTargets, 900L) }.getOrNull()
                    if (menuBtn != null) {
                        val freshMenu = measureElementCenter(menuTargets)?.takeIf { it.optBoolean("ok") } ?: menuBtn
                        val mcx = freshMenu.optDouble("cx", -1.0)
                        val mcy = freshMenu.optDouble("cy", -1.0)
                        val miw = freshMenu.optDouble("iw", 0.0)
                        val mih = freshMenu.optDouble("ih", 0.0)
                        if (mcx > 0 && mcy > 0 && miw > 0 && mih > 0 && waitForElement(loginTargets, 200L) == null) {
                            tapWebViewAtCssPoint(mcx, mcy, miw, mih)
                        }
                        waitTick(350L)
                        clickRes = runCatching { clickElement(loginTargets, 1600L) }.getOrNull()
                    }
                }
                if (clickRes != null) {
                    resolvedHref = clickRes.optString("href")
                    usedText = clickRes.optString("text").ifBlank { "Log in" }
                    onLog("Clicked Login ($usedText) [try $tapAttempt/6].", false)
                    waitTick(320L)
                    if (waitForElement(nextTargets, 850L) != null) {
                        opened = true
                        break
                    }
                    val midUrl = getWebViewUrl()
                    if (!midUrl.contains("auth.meta.com", ignoreCase = true) &&
                        waitForElement(loginTargets, 140L) != null
                    ) {
                        val freshBox = measureElementCenter(loginTargets)?.takeIf { it.optBoolean("ok") } ?: clickRes
                        if (resolvedHref.isBlank()) resolvedHref = freshBox.optString("href")
                        if (tapWebViewVerifiedTarget(freshBox)) {
                            waitTick(600L)
                        }
                        if (waitForElement(nextTargets, 950L) != null) {
                            opened = true
                            break
                        }
                        if (!getWebViewUrl().contains("auth.meta.com", ignoreCase = true)) {
                            pressEnterOnWebView()
                            waitTick(450L)
                        }
                    }
                } else {
                    waitTick(400L)
                }
            }

            if (waitForElement(nextTargets, 950L) != null) {
                opened = true
                break
            }
            val curUrlAfter = getWebViewUrl()
            // Only perform explicit href redirect as a late fallback (attempts 5-6) and preserve Referer!
            if (tapAttempt >= 5 &&
                (resolvedHref.contains("auth.meta.com") || resolvedHref.contains("/login")) &&
                !curUrlAfter.contains("auth.meta.com", ignoreCase = true)
            ) {
                val targetNav = if (resolvedHref.startsWith("/")) "https://www.meta.ai$resolvedHref" else resolvedHref
                val refUrl = curUrlAfter.takeIf { it.startsWith("http") } ?: "https://www.meta.ai/"
                navigateAndWait(targetNav, 500L, extraHeaders = mapOf("Referer" to refUrl))
                if (waitForElement(nextTargets, 3200L) != null) {
                    opened = true
                    break
                }
            }
            if (curUrlAfter.contains("auth.meta.com", ignoreCase = true) ||
                curUrlAfter.contains("accountscenter.meta.com", ignoreCase = true)
            ) {
                if (waitForElement(nextTargets, 4500L) != null) {
                    opened = true
                    break
                }
            }
        }
        if (!opened) {
            waitForElement(nextTargets, LONG_POLL_MS)
                ?: throw IllegalStateException("Auth login screen did not open")
        }
    }

    private suspend fun runClickMobileOptionStep(onLog: (String, Boolean) -> Unit) {
        val strictEmailInputs = listOf(
            "input[aria-label*=\"mobile number or email\" i]",
            "input[placeholder*=\"mobile number or email\" i]",
            "input[type=\"email\"]",
            "input[inputmode=\"email\"]",
            "input[name=\"email\"]",
            "input[aria-label*=\"email\" i]",
            "input[placeholder*=\"email\" i]",
            "input[autocomplete=\"email\"]"
        )
        val switchToEmailTargets = listOf(
            "Use email instead",
            "Sign up with email",
            "Continue with email",
            "Use email address",
            "Use email",
            "ইমেল ব্যবহার করুন"
        )
        val optionTargets = listOf(
            "Use mobile number or email address",
            "Use mobile number or email",
            "Use phone number or email",
            "Use phone or email",
            "Continue with mobile number or email address",
            "Continue with mobile number or email",
            "Continue with phone number or email",
            "Continue with phone or email",
            "Continue with email or phone",
            "Sign up with email or mobile number",
            "Sign up with mobile number or email",
            "Log in or sign up with email",
            "Sign up with email",
            "Continue with email",
            "Use email address",
            "Use email instead",
            "Use email",
            "Log in with mobile number or email",
            "Create new account",
            "Create an account",
            "মোবাইল নম্বর বা ইমেল",
            "ইমেল ব্যবহার করুন"
        )
        val cookieDismissTargets = listOf(
            "Decline optional cookies",
            "Only allow essential cookies",
            "Allow all cookies"
        )

        val deadline = System.currentTimeMillis() + LONG_POLL_MS
        var structuralTries = 0
        while (System.currentTimeMillis() < deadline) {
            checkNotStopped()
            if (recoverFromWrongClickNavigation("https://www.meta.ai/", onLog)) {
                continue
            }
            val curUrl = getWebViewUrl()
            val onAuthHost = curUrl.contains("auth.meta.com", ignoreCase = true) ||
                curUrl.contains("accountscenter.meta.com", ignoreCase = true) ||
                waitForElement(listOf("Log in or sign up", "Continue with Facebook", "Continue with Instagram"), 80L) != null

            if (waitForElement(strictEmailInputs, 120L) != null) return
            val switchBtn = waitForElement(switchToEmailTargets, 90L)
            if (onAuthHost && switchBtn == null && waitForElement(EMAIL_INPUT_SELECTORS, 90L) != null) return

            if (isMetaAccountChooserPage()) {
                onLog("Saved Meta Account chooser detected — redirecting immediately to auth.meta.com login...", false)
                redirectChooserToMetaAuth(clearSessionFirst = true, onLog = onLog)
                if (isMetaAccountChooserPage()) {
                    val switched = runCatching {
                        clickElement(
                            listOf(
                                "Use another account",
                                "Use another profile",
                                "Log in to another account",
                                "Log into another account",
                                "Continue with another account",
                                "Switch profile",
                                "Switch account"
                            ),
                            750L
                        )
                    }.getOrNull()
                    if (switched != null) {
                        waitTick(180L)
                        if (isMetaAccountChooserPage()) {
                            tapWebViewVerifiedTarget(switched)
                            waitTick(220L)
                        }
                    }
                }
                continue
            }

            val cookieBtn = waitForElement(cookieDismissTargets, 90L)
            if (cookieBtn != null) {
                runCatching { clickElement(listOf(cookieBtn), 900L) }
                waitTick(250L)
                continue
            }

            val matched = waitForElement(optionTargets, 140L)
            if (matched != null) {
                val ordered = listOf(matched) + optionTargets.filter { it != matched }
                val clicked = runCatching { clickElement(ordered, 1800L) }.getOrNull()
                waitTick(250L)
                if (waitForElement(strictEmailInputs, 900L) != null) return
                val nowAuth = getWebViewUrl().contains("auth.meta.com", ignoreCase = true)
                if (nowAuth && waitForElement(EMAIL_INPUT_SELECTORS, 120L) != null && waitForElement(switchToEmailTargets, 90L) == null) return
                if (clicked != null && waitForElement(listOf(matched), 100L) != null) {
                    val freshOpt = measureElementCenter(listOf(matched))?.takeIf { it.optBoolean("ok") } ?: clicked
                    val cx = freshOpt.optDouble("cx", -1.0)
                    val cy = freshOpt.optDouble("cy", -1.0)
                    val iw = freshOpt.optDouble("iw", 0.0)
                    val ih = freshOpt.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                        waitTick(350L)
                        if (waitForElement(strictEmailInputs, 1800L) != null) return
                        if (getWebViewUrl().contains("auth.meta.com", ignoreCase = true) &&
                            waitForElement(EMAIL_INPUT_SELECTORS, 120L) != null &&
                            waitForElement(switchToEmailTargets, 90L) == null
                        ) return
                    }
                }
            } else if (onAuthHost && structuralTries < 4) {
                structuralTries++
                // Universal language-independent fallback for auth.meta.com option button (non-Facebook/Instagram)
                val fbHit = evalJsJson(
                    """
                    (function() {
                      var vv0 = window.visualViewport;
                      var vw0 = (vv0 && vv0.width > 0) ? vv0.width : (window.innerWidth || 1080);
                      var isVis = function(el) {
                        if (!el || !el.isConnected) return false;
                        if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                        var cur = el;
                        while (cur && cur.nodeType === 1) {
                          try {
                            var st = window.getComputedStyle(cur);
                            if (st.display === 'none' || st.visibility === 'hidden' || st.opacity === '0') return false;
                          } catch(e) {}
                          cur = cur.parentElement;
                        }
                        var br = el.getBoundingClientRect();
                        var minOptionW = Math.min(120, Math.max(60, vw0 * 0.45));
                        return br && br.width >= minOptionW && br.height >= 24 && br.height <= 120 && br.right > 2 && br.left < vw0 - 2;
                      };
                      var btns = Array.from(document.querySelectorAll('button, a, [role="button"], [tabindex="0"]')).filter(isVis);
                      var cands = btns.filter(function(b) {
                        if (b.disabled || b.getAttribute('aria-disabled') === 'true') return false;
                        var t = (b.innerText || b.textContent || b.getAttribute('aria-label') || '').replace(/[\u200B-\u200D\uFEFF]/g, '').replace(/\s+/g, ' ').trim().toLowerCase();
                        if (!t || t.length > 80) return false;
                        if (t.includes('facebook') || t.includes('instagram') || t.includes('google') || t.includes('apple') ||
                            t.includes('privacy') || t.includes('terms') || t.includes('learn more') || t.includes('help') ||
                            t.includes('cookie') || t === 'back' || t === 'close') return false;
                        return t.includes('email') || t.includes('mobile') || t.includes('phone') || t.includes('ইমেল') || t.includes('মোবাইল') || btns.some(function(o) {
                          var ot = (o.innerText || o.textContent || '').toLowerCase();
                          return ot.includes('facebook') || ot.includes('instagram');
                        });
                      }).sort(function(a, b) {
                        var ta = (a.innerText || a.textContent || '').toLowerCase();
                        var tb = (b.innerText || b.textContent || '').toLowerCase();
                        var aScore = (ta.includes('email') || ta.includes('mobile') || ta.includes('phone')) ? 0 : 1;
                        var bScore = (tb.includes('email') || tb.includes('mobile') || tb.includes('phone')) ? 0 : 1;
                        return aScore - bScore;
                      });
                      $JS_SCROLL_IF_NEEDED
                      var hit = cands[0];
                      if (!hit) return JSON.stringify({ ok: false });
                      scrollIfOffscreen(hit);
                      var r = hit.getBoundingClientRect();
                      var vv = window.visualViewport;
                      var ox = vv ? (vv.offsetLeft || 0) : 0;
                      var oy = vv ? (vv.offsetTop || 0) : 0;
                      var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                      var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                      try { hit.click(); } catch(e) {}
                      return JSON.stringify({ ok: true, cx: r.left + r.width / 2 - ox, cy: r.top + r.height / 2 - oy, iw: iw, ih: ih });
                    })();
                    """.trimIndent()
                )
                if (fbHit?.optBoolean("ok") == true) {
                    waitTick(300L)
                    if (waitForElement(strictEmailInputs, 900L) != null) return
                    val cx = fbHit.optDouble("cx", -1.0)
                    val cy = fbHit.optDouble("cy", -1.0)
                    val iw = fbHit.optDouble("iw", 0.0)
                    val ih = fbHit.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                        waitTick(400L)
                        if (waitForElement(strictEmailInputs, 1200L) != null) return
                    }
                } else {
                    waitTick(180L)
                }
            } else {
                waitTick(140L)
            }
        }
        if (waitForElement(strictEmailInputs, 400L) != null) return
        if (getWebViewUrl().contains("auth.meta.com", ignoreCase = true) &&
            waitForElement(EMAIL_INPUT_SELECTORS, 400L) != null &&
            waitForElement(switchToEmailTargets, 100L) == null
        ) return
        throw IllegalStateException("Mobile/email option not found")
    }

    private suspend fun runFillEmailStep(ctx: CycleContext, onLog: (String, Boolean) -> Unit) {
        val strictAuthEmailInputs = listOf(
            "input[aria-label*=\"mobile number or email\" i]",
            "input[placeholder*=\"mobile number or email\" i]",
            "input[type=\"email\"]",
            "input[inputmode=\"email\"]",
            "input[name=\"email\"]",
            "input[aria-label*=\"email\" i]",
            "input[placeholder*=\"email\" i]",
            "input[autocomplete=\"email\"]"
        )
        val switchToEmailTargets = listOf(
            "Use email instead",
            "Sign up with email",
            "Continue with email",
            "Use email address",
            "Use email"
        )
        val authChooserSignals = listOf(
            "Use mobile number or email address",
            "Use mobile number or email",
            "Use phone or email",
            "Log in or sign up",
            "Continue with Facebook",
            "Continue with Instagram"
        )

        fun hasReachedAuthEmailInput(url: String, hasStrict: Boolean, hasChooser: Boolean, hasSwitch: Boolean): Boolean {
            val onAuthDomain = url.contains("auth.meta.com", ignoreCase = true) ||
                url.contains("accountscenter.meta.com", ignoreCase = true)
            return hasStrict || (onAuthDomain && !hasChooser && !hasSwitch)
        }

        // Always wait until full page loading & spinners complete before clicking or typing into email input
        waitForLoadingToFinish(6_500L)
        val loadReadyDeadline = System.currentTimeMillis() + 3_500L
        while (System.currentTimeMillis() < loadReadyDeadline) {
            checkNotStopped()
            val readyOk = evalJsString(
                """
                (function() {
                  var rs = document.readyState || '';
                  var spinners = Array.from(document.querySelectorAll('[role="progressbar"], [aria-busy="true"]')).some(function(el) {
                    var st = window.getComputedStyle(el);
                    if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                    var r = el.getBoundingClientRect();
                    return r && r.width >= 6 && r.height >= 6;
                  });
                  return (!spinners && rs === 'complete') ? 'ready' : 'wait';
                })();
                """.trimIndent()
            )
            if (!isPageLoading && readyOk == "ready") break
            waitTick(90L)
        }
        waitForElement(strictAuthEmailInputs + authChooserSignals + switchToEmailTargets, 2_500L)

        var curUrl = getWebViewUrl()
        var hasStrict = waitForElement(strictAuthEmailInputs, 250L) != null
        var hasChooser = waitForElement(authChooserSignals, 100L) != null
        var hasSwitch = waitForElement(switchToEmailTargets, 90L) != null

        if (!hasReachedAuthEmailInput(curUrl, hasStrict, hasChooser, hasSwitch)) {
            // Self-recover cleanly instead of failing or generating TempMail on meta.ai homepage
            if (!curUrl.contains("auth.meta.com", ignoreCase = true) && !hasChooser) {
                onLog("Auth screen not open yet; clicking Log in first...", false)
                runClickLoginStep(onLog)
            }
            onLog("Selecting mobile number or email option...", false)
            runClickMobileOptionStep(onLog)
            waitForLoadingToFinish(5_000L)

            curUrl = getWebViewUrl()
            hasStrict = waitForElement(strictAuthEmailInputs, 3000L) != null
            hasChooser = waitForElement(authChooserSignals, 120L) != null
            hasSwitch = waitForElement(switchToEmailTargets, 100L) != null
            if (!hasReachedAuthEmailInput(curUrl, hasStrict, hasChooser, hasSwitch)) {
                throw IllegalStateException("Auth email input did not appear after Login & Mobile/Email step")
            }
        }

        if (consecutiveAccessDenied > 0) {
            val jitterMs = if (ctx.credentialMode == SignupCredentialMode.GMAIL && consecutiveAccessDenied == 1) {
                Random.nextLong(120L, 260L)
            } else {
                Random.nextLong(650L, 1_300L)
            }
            onLog("Retry pacing delay (${jitterMs}ms) before entering ${ctx.credentialMode.name}...", false)
            waitTick(jitterMs)
        }

        when (ctx.credentialMode) {
            SignupCredentialMode.CANADA_PHONE -> {
                val pickerRes = ensureCountryCodeSelectedIfPresent(Country2Fa.CA)
                val caNational = generateUniqueSignupPhone(Country2Fa.CA)
                val caFull = "${Country2Fa.CA.dialCode}$caNational"
                val formattedCa = formatPhoneForEntry(
                    country = Country2Fa.CA,
                    national = caNational,
                    hasCountryPicker = pickerRes.hasPicker,
                    countryPickerMatched = pickerRes.matched
                )
                ctx.signupCanadaPhone = caFull
                ctx.initialHotmail = ""
                ctx.savedSignupEmail = ""
                ctx.email = caFull
                ctx.token = ""
                ctx.emailGeneratedInCycle = false
                ctx.swappedToTempMail = false
                ctx.triedInitialHotmailConfirm = false
                fillInput(EMAIL_INPUT_SELECTORS, formattedCa, matchDigitsOnly = true)
                waitTick(140L)
                onLog("Canada (+1) signup active — filled unique CA number: $formattedCa", false)
            }
            SignupCredentialMode.GMAIL -> {
                ctx.initialHotmail = generateRandomGmail()
                ctx.signupCanadaPhone = ""
                ctx.savedSignupEmail = ctx.initialHotmail
                ctx.email = ctx.initialHotmail
                ctx.token = ""
                ctx.emailGeneratedInCycle = false
                ctx.swappedToTempMail = false
                fillInput(EMAIL_INPUT_SELECTORS, ctx.initialHotmail)
                waitTick(140L)
                onLog("Gmail retry active — filled fresh Gmail: ${ctx.initialHotmail}", false)
            }
            SignupCredentialMode.HOTMAIL -> {
                ctx.initialHotmail = generateRandomHotmail()
                ctx.signupCanadaPhone = ""
                ctx.savedSignupEmail = ctx.initialHotmail
                ctx.email = ctx.initialHotmail
                ctx.token = ""
                ctx.emailGeneratedInCycle = false
                ctx.swappedToTempMail = false
                fillInput(EMAIL_INPUT_SELECTORS, ctx.initialHotmail)
                waitTick(140L)
                onLog("Filled fresh Hotmail: ${ctx.initialHotmail}", false)
            }
        }
    }

    private suspend fun runClickContinueMeta3Step(ctx: CycleContext, onLog: (String, Boolean) -> Unit) {
        val confirmOrNextTargets = META_CONFIRM_SCREEN_TARGETS +
            CODE_SCREEN_TARGETS +
            listOf("Continue as") +
            META_LOGGED_IN_TARGETS
        val isByTappingConfirmVisible = waitForElement(
            listOf("By tapping Confirm", "you'll create a Meta account", "agree to these terms and policies"),
            120L
        ) != null
        val hasConfirmButtonVisible = waitForElement(listOf("Confirm"), 90L) != null
        if (isByTappingConfirmVisible || hasConfirmButtonVisible || waitForElement(confirmOrNextTargets, 220L) != null) return

        val triedNames = mutableSetOf<String>().apply {
            if (ctx.displayName.isNotBlank()) add(ctx.displayName)
        }
        var nameSwapCount = 0
        var usernameSwapCount = 0

        if (isDetailsNameInputEmpty() || detectDetailsNameNotAllowedError() || detectDetailsUsernameError()) {
            val freshName = if (detectDetailsNameNotAllowedError() || ctx.displayName.isBlank()) {
                generateDistinctRealisticName(triedNames)
            } else {
                ctx.displayName
            }
            ctx.displayName = freshName
            ctx.username = fillDetailsNameAndReadUsername(
                displayName = freshName,
                forceReplaceUsername = detectDetailsUsernameError()
            )
            onLog("Filled Name/Username before Continue: $freshName (${ctx.username})", false)
            waitTick(200L)
        }

        for (clickTry in 1..9) {
            checkNotStopped()
            if (isPageLoading) waitForLoadingToFinish(2_200L)
            if (hasOopsErrorDialog()) {
                dismissOopsErrorDialogIfPresent()
                throw OopsErrorResetException("Oops! Something went wrong on Meta details screen")
            }
            if (detectDetailsNameNotAllowedError()) {
                if (nameSwapCount < 6) {
                    nameSwapCount++
                    val replacementName = generateDistinctRealisticName(triedNames)
                    ctx.displayName = replacementName
                    ctx.username = fillDetailsNameAndReadUsername(replacementName)
                    onLog("Name isn't allowed — automatically retrying with new name: $replacementName", false)
                    waitTick(260L)
                } else {
                    throw IllegalStateException("Meta rejected all attempted display names on profile details")
                }
            }
            if (detectDetailsUsernameError()) {
                if (usernameSwapCount < 5) {
                    usernameSwapCount++
                    val activeName = ctx.displayName.ifBlank { generateDistinctRealisticName(triedNames) }
                    ctx.displayName = activeName
                    ctx.username = fillDetailsNameAndReadUsername(
                        displayName = activeName,
                        desiredUsername = generateRealisticUsername(activeName),
                        forceReplaceUsername = true
                    )
                    onLog("Username rejected — automatically retrying with new username: ${ctx.username}", false)
                    waitTick(240L)
                } else {
                    throw IllegalStateException("Meta rejected all attempted usernames on profile details")
                }
            }
            if (isConfirmHumanScreen() || isCaptchaChallengeActive() || isVerificationSelfieScreen()) return
            if (waitForElement(confirmOrNextTargets, 200L) != null || waitForElement(listOf("Confirm"), 90L) != null) return
            if (waitForElement(listOf("Edit your Meta AI details", "Name (Optional)", "Username"), 140L) != null &&
                isDetailsNameInputEmpty()
            ) {
                val fallbackName = generateDistinctRealisticName(triedNames)
                ctx.displayName = fallbackName
                ctx.username = fillDetailsNameAndReadUsername(fallbackName)
                waitTick(180L)
            }
            val clickTargets = listOf("Continue", "Confirm", "Next", "Finish", "Create account", "button[type=\"submit\"]")
            if (checkSpinnerBusy(clickTargets)?.optBoolean("busy") == true) {
                waitWhileButtonOrDialogSpinning(clickTargets, 5_500L) {
                    isConfirmHumanScreen() || isCaptchaChallengeActive() || isVerificationSelfieScreen() ||
                        detectDetailsNameNotAllowedError() || detectDetailsUsernameError() ||
                        waitForElement(confirmOrNextTargets, 55L) != null
                }
                if (isConfirmHumanScreen() || isCaptchaChallengeActive() || isVerificationSelfieScreen()) return
                if (!detectDetailsNameNotAllowedError() && !detectDetailsUsernameError() &&
                    waitForElement(confirmOrNextTargets, 80L) != null
                ) return
                continue
            }
            val clickRes = runCatching {
                clickElement(clickTargets, 1800L)
            }.getOrNull()
            if (hasOopsErrorDialog()) {
                dismissOopsErrorDialogIfPresent()
                throw OopsErrorResetException("Oops! Something went wrong after submitting profile details")
            }
            if (detectDetailsNameNotAllowedError()) {
                if (nameSwapCount < 6) {
                    nameSwapCount++
                    val replacementName = generateDistinctRealisticName(triedNames)
                    ctx.displayName = replacementName
                    ctx.username = fillDetailsNameAndReadUsername(replacementName)
                    onLog("Name isn't allowed after Continue — retrying with new name: $replacementName", false)
                    waitTick(260L)
                    continue
                } else {
                    throw IllegalStateException("Meta rejected all attempted display names on profile details")
                }
            }
            if (detectDetailsUsernameError()) {
                if (usernameSwapCount < 5) {
                    usernameSwapCount++
                    val activeName = ctx.displayName.ifBlank { generateDistinctRealisticName(triedNames) }
                    ctx.username = fillDetailsNameAndReadUsername(
                        displayName = activeName,
                        desiredUsername = generateRealisticUsername(activeName),
                        forceReplaceUsername = true
                    )
                    onLog("Username rejected after Continue — retrying with new username: ${ctx.username}", false)
                    waitTick(240L)
                    continue
                } else {
                    throw IllegalStateException("Meta rejected all attempted usernames on profile details")
                }
            }
            if (isConfirmHumanScreen() || isCaptchaChallengeActive() || isVerificationSelfieScreen()) return
            if (waitForElement(confirmOrNextTargets, 220L) != null) return
            val verifyAfterClick = if (clickRes != null) {
                evalJsJson(SmartDomEngine.buildPostClickVerifyJs(clickRes, confirmOrNextTargets))
            } else null
            val spinningAfterClick = isPageLoading ||
                verifyAfterClick?.optBoolean("isSpinning") == true ||
                verifyAfterClick?.optBoolean("dialogSpinner") == true ||
                verifyAfterClick?.optBoolean("targetDisabled") == true
            if (spinningAfterClick) {
                waitWhileButtonOrDialogSpinning(clickTargets, 5_500L) {
                    isConfirmHumanScreen() || isCaptchaChallengeActive() || isVerificationSelfieScreen() ||
                        hasOopsErrorDialog() || detectDetailsNameNotAllowedError() || detectDetailsUsernameError() ||
                        waitForElement(confirmOrNextTargets, 55L) != null
                }
            } else if (clickRes == null || verifyAfterClick?.optBoolean("effectDetected") != true) {
                val fresh = measureElementCenter(clickTargets)?.takeIf {
                    it.optBoolean("ok") && it.optBoolean("enabled", true)
                } ?: clickRes
                if (fresh != null) {
                    tapWebViewVerifiedTarget(fresh)
                }
                if (clickTry >= 2) pressEnterOnWebView()
            }
            if (hasOopsErrorDialog()) {
                dismissOopsErrorDialogIfPresent()
                throw OopsErrorResetException("Oops! Something went wrong after tapping Continue on profile")
            }
            if (detectDetailsNameNotAllowedError()) {
                if (nameSwapCount < 6) {
                    nameSwapCount++
                    val replacementName = generateDistinctRealisticName(triedNames)
                    ctx.displayName = replacementName
                    ctx.username = fillDetailsNameAndReadUsername(replacementName)
                    onLog("Name isn't allowed after tap — retrying with new name: $replacementName", false)
                    waitTick(260L)
                    continue
                } else {
                    throw IllegalStateException("Meta rejected all attempted display names on profile details")
                }
            }
            if (isConfirmHumanScreen() || isCaptchaChallengeActive() || isVerificationSelfieScreen()) return
            if (waitForElement(confirmOrNextTargets, 900L) != null) return
        }
        if (isConfirmHumanScreen() || isCaptchaChallengeActive() || isVerificationSelfieScreen()) return
        waitForElement(confirmOrNextTargets, LONG_POLL_MS)
            ?: throw IllegalStateException("Timed out waiting for Confirm Your account")
    }

    private suspend fun runConfirmAccountCheckStep(ctx: CycleContext, onLog: (String, Boolean) -> Unit) {
        val confirmOrOtpTargets = META_CONFIRM_SCREEN_TARGETS +
            CODE_SCREEN_TARGETS +
            listOf("Confirm", "Continue as") +
            META_LOGGED_IN_TARGETS
        val checkDeadline = System.currentTimeMillis() + POLL_ELEMENT_MS
        var confirmOrOtpFound = false
        while (System.currentTimeMillis() < checkDeadline) {
            checkNotStopped()
            if (hasOopsErrorDialog()) {
                dismissOopsErrorDialogIfPresent()
                throw OopsErrorResetException("Oops! Something went wrong on Confirm account screen")
            }
            if (isConfirmHumanScreen() || isCaptchaChallengeActive() || isVerificationSelfieScreen()) return
            if (waitForElement(confirmOrOtpTargets, 140L) != null) {
                confirmOrOtpFound = true
                break
            }
            waitTick(140L)
        }
        if (!confirmOrOtpFound) {
            throw IllegalStateException("Confirm Your account or OTP screen not found")
        }

        val triedNames = mutableSetOf<String>().apply {
            if (ctx.displayName.isNotBlank()) add(ctx.displayName)
        }
        var nameSwapCount = 0
        var usernameSwapCount = 0

        val hasConfirmPromptOrBtn = isDetailsOrConfirmScreenVisible() ||
            waitForElement(META_CONFIRM_SCREEN_TARGETS, 130L) != null ||
            waitForElement(listOf("Confirm"), 100L) != null
        if (hasConfirmPromptOrBtn &&
            !isEditEmailInputVisible() &&
            !isMetaOtpInputPresent()
        ) {
            val confirmBtns = listOf("Confirm", "Continue", "Send code", "Get code", "Next", "button[type=\"submit\"]")
            var leftConfirmScreen = false
            var stalledConfirmTaps = 0
            for (tapTry in 1..24) {
                checkNotStopped()
                if (hasOopsErrorDialog()) {
                    dismissOopsErrorDialogIfPresent()
                    throw OopsErrorResetException("Oops! Something went wrong during Confirm account")
                }
                if (isConfirmHumanScreen() || isCaptchaChallengeActive() || isVerificationSelfieScreen()) return
                if (isMetaOtpInputPresent() ||
                    isEditEmailInputVisible() ||
                    isWaitlistVisible() ||
                    (!isDetailsOrConfirmScreenVisible() && waitForElement(META_OTP_ONLY_TARGETS + META_LOGGED_IN_TARGETS, 130L) != null)
                ) {
                    leftConfirmScreen = true
                    break
                }

                // Handle "Name isn't allowed" / Username errors even when Name + Confirm share one screen
                if (detectDetailsNameNotAllowedError()) {
                    stalledConfirmTaps = 0
                    if (nameSwapCount < 8) {
                        nameSwapCount++
                        val replacementName = generateDistinctRealisticName(triedNames)
                        ctx.displayName = replacementName
                        ctx.username = fillDetailsNameAndReadUsername(replacementName)
                        onLog("Name isn't allowed on Confirm screen — automatically retrying with new name: $replacementName", false)
                        waitTick(220L)
                    } else {
                        throw IllegalStateException("Meta rejected all attempted display names on Confirm screen")
                    }
                }
                if (detectDetailsUsernameError()) {
                    stalledConfirmTaps = 0
                    if (usernameSwapCount < 6) {
                        usernameSwapCount++
                        val activeName = ctx.displayName.ifBlank { generateDistinctRealisticName(triedNames) }
                        ctx.displayName = activeName
                        ctx.username = fillDetailsNameAndReadUsername(
                            displayName = activeName,
                            desiredUsername = generateRealisticUsername(activeName),
                            forceReplaceUsername = true
                        )
                        onLog("Username rejected on Confirm screen — retrying with new username: ${ctx.username}", false)
                        waitTick(200L)
                    } else {
                        throw IllegalStateException("Meta rejected all attempted usernames on Confirm screen")
                    }
                }
                if (isDetailsNameInputEmpty()) {
                    stalledConfirmTaps = 0
                    val freshName = ctx.displayName.ifBlank { generateDistinctRealisticName(triedNames) }
                    ctx.displayName = freshName
                    ctx.username = fillDetailsNameAndReadUsername(freshName)
                    onLog("Filled Name/Username on Confirm screen: $freshName (${ctx.username})", false)
                    waitTick(180L)
                }

                if (checkSpinnerBusy(confirmBtns)?.optBoolean("busy") == true) {
                    waitWhileButtonOrDialogSpinning(confirmBtns, 5_500L) {
                        isConfirmHumanScreen() || isCaptchaChallengeActive() || isVerificationSelfieScreen() ||
                            hasOopsErrorDialog() || detectDetailsNameNotAllowedError() || detectDetailsUsernameError() ||
                            isMetaOtpInputPresent() || isEditEmailInputVisible() || isWaitlistVisible() ||
                            (!isDetailsOrConfirmScreenVisible() && waitForElement(META_OTP_ONLY_TARGETS + META_LOGGED_IN_TARGETS, 55L) != null)
                    }
                    continue
                }

                val btn = waitForElement(confirmBtns, 180L)
                if (btn == null && !isDetailsOrConfirmScreenVisible()) {
                    leftConfirmScreen = true
                    break
                }
                val targetList = if (btn != null) listOf(btn) + confirmBtns else confirmBtns
                val res = runCatching { clickElement(targetList, 1200L) }.getOrNull()
                waitTick(220L)
                if (hasOopsErrorDialog()) {
                    dismissOopsErrorDialogIfPresent()
                    throw OopsErrorResetException("Oops! Something went wrong after clicking Confirm")
                }
                if (detectDetailsNameNotAllowedError() || detectDetailsUsernameError()) {
                    continue
                }
                if (isConfirmHumanScreen() || isCaptchaChallengeActive() || isVerificationSelfieScreen()) return
                if (isMetaOtpInputPresent() ||
                    isEditEmailInputVisible() ||
                    isWaitlistVisible() ||
                    (!isDetailsOrConfirmScreenVisible() && waitForElement(META_OTP_ONLY_TARGETS + META_LOGGED_IN_TARGETS, 220L) != null)
                ) {
                    leftConfirmScreen = true
                    break
                }
                val verifyConfirm = if (res != null) {
                    evalJsJson(SmartDomEngine.buildPostClickVerifyJs(res, META_OTP_ONLY_TARGETS + META_LOGGED_IN_TARGETS))
                } else null
                val confirmSpinning = isPageLoading ||
                    verifyConfirm?.optBoolean("isSpinning") == true ||
                    verifyConfirm?.optBoolean("dialogSpinner") == true ||
                    verifyConfirm?.optBoolean("targetDisabled") == true
                if (confirmSpinning) {
                    waitWhileButtonOrDialogSpinning(confirmBtns, 5_500L) {
                        isConfirmHumanScreen() || isCaptchaChallengeActive() || isVerificationSelfieScreen() ||
                            hasOopsErrorDialog() || detectDetailsNameNotAllowedError() || detectDetailsUsernameError() ||
                            isMetaOtpInputPresent() || isEditEmailInputVisible() || isWaitlistVisible() ||
                            (!isDetailsOrConfirmScreenVisible() && waitForElement(META_OTP_ONLY_TARGETS + META_LOGGED_IN_TARGETS, 55L) != null)
                    }
                    if (!isMetaOtpInputPresent() && !isEditEmailInputVisible() && !isWaitlistVisible() && isDetailsOrConfirmScreenVisible()) {
                        stalledConfirmTaps++
                    }
                } else {
                    val fresh = measureElementCenter(targetList)?.takeIf {
                        it.optBoolean("ok") && it.optDouble("cx", -1.0) > 0.0
                    } ?: res
                    if (fresh != null && tapWebViewVerifiedTarget(fresh)) {
                        waitTick(240L)
                    }
                    if (hasOopsErrorDialog()) {
                        dismissOopsErrorDialogIfPresent()
                        throw OopsErrorResetException("Oops! Something went wrong after tapping Confirm")
                    }
                    if (detectDetailsNameNotAllowedError() || detectDetailsUsernameError()) {
                        continue
                    }
                    if (isConfirmHumanScreen() || isCaptchaChallengeActive() || isVerificationSelfieScreen()) return
                    if (isMetaOtpInputPresent() ||
                        isEditEmailInputVisible() ||
                        isWaitlistVisible() ||
                        (!isDetailsOrConfirmScreenVisible() && waitForElement(META_OTP_ONLY_TARGETS + META_LOGGED_IN_TARGETS, 180L) != null)
                    ) {
                        leftConfirmScreen = true
                        break
                    }
                    if (tapTry >= 2) {
                        runCatching {
                            evalJs(
                                """
                                (function() {
                                  var btns = Array.from(document.querySelectorAll('button, [role="button"], input[type="submit"]'));
                                  var c = btns.find(function(b) {
                                    var r = b.getBoundingClientRect();
                                    var t = (b.innerText || b.textContent || b.value || '').replace(/\s+/g, ' ').trim().toLowerCase();
                                    return r && r.width > 12 && r.height > 12 && !b.disabled && (t === 'confirm' || t === 'continue');
                                  });
                                  if (c) {
                                    try { c.scrollIntoView({ block: 'center', behavior: 'instant' }); } catch(e) {}
                                    try { c.click(); } catch(e) {}
                                    if (c.form && typeof c.form.requestSubmit === 'function') {
                                      try { c.form.requestSubmit(c); } catch(e) {}
                                    }
                                  }
                                })();
                                """.trimIndent()
                            )
                        }
                        pressEnterOnWebView()
                        waitTick(240L)
                    }
                    stalledConfirmTaps++
                }

                // If Confirm/Continue spins and returns to the same screen >= 4 times, recover via 3-line/3-dot Log out -> re-login
                if (stalledConfirmTaps >= 4 &&
                    !isMetaOtpInputPresent() &&
                    !isEditEmailInputVisible() &&
                    !isWaitlistVisible()
                ) {
                    if (tryMenuLogoutRecoveryOnHumanScreen(onLog, requireConfirmHumanScreen = false)) {
                        runReloginAndCheckpointFlow(
                            ctx = ctx,
                            logOutFirst = false,
                            targetUrlAfter = null,
                            onStepChanged = {},
                            onLog = onLog
                        )
                        return
                    }
                    stalledConfirmTaps = 0
                }
            }
            if (!leftConfirmScreen &&
                isDetailsOrConfirmScreenVisible() &&
                !isMetaOtpInputPresent() &&
                !isEditEmailInputVisible() &&
                !isWaitlistVisible() &&
                !isConfirmHumanScreen() &&
                !isCaptchaChallengeActive() &&
                !isVerificationSelfieScreen()
            ) {
                if (tryMenuLogoutRecoveryOnHumanScreen(onLog, requireConfirmHumanScreen = false)) {
                    runReloginAndCheckpointFlow(
                        ctx = ctx,
                        logOutFirst = false,
                        targetUrlAfter = null,
                        onStepChanged = {},
                        onLog = onLog
                    )
                    return
                }
                throw IllegalStateException("Confirm account screen remained visible after repeated Confirm clicks")
            }
        }
        onLog("Confirm clicked & submitted — verifying Meta OTP prompt before Muse AI...", false)
    }

    private suspend fun detectExistingAccountLoginPasswordScreen(isStandaloneDobCompleted: Boolean): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').trim().toLowerCase();
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 8 && r.height > 8;
              };
              var pwdInputs = queryDeep('input[type="password"], input[autocomplete="current-password"], input[autocomplete="new-password"]').filter(function(el) {
                return isVis(el) && !el.disabled;
              });
              var dobEls = queryDeep('select, [role="combobox"], input[aria-label*="Day" i], input[aria-label*="Month" i], input[aria-label*="Year" i]').filter(function(el) {
                if (!isVis(el)) return false;
                var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                return meta.includes('day') || meta.includes('month') || meta.includes('year') || meta.includes('birth');
              });
              return JSON.stringify({
                url: u,
                body: body,
                hasPasswordInput: pwdInputs.length > 0,
                hasDobInputs: dobEls.length > 0
              });
            })();
            """.trimIndent()
        ) ?: return false
        return isExistingAccountLoginPasswordSnapshot(
            url = res.optString("url", ""),
            lowerBody = res.optString("body", ""),
            hasPasswordInput = res.optBoolean("hasPasswordInput", false),
            hasDobInputs = res.optBoolean("hasDobInputs", false),
            isStandaloneDobCompleted = isStandaloneDobCompleted
        )
    }

    private suspend fun isDetailsOrConfirmScreenVisible(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').trim().toLowerCase();
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 12 && r.height > 12;
              };
              var hasConfirmBtn = Array.from(document.querySelectorAll('button, [role="button"], input[type="submit"]')).some(function(b) {
                if (!isVis(b) || b.disabled) return false;
                var t = (b.innerText || b.textContent || b.value || '').replace(/\s+/g, ' ').trim().toLowerCase();
                return t === 'confirm';
              });
              return JSON.stringify({ body: body, hasConfirmBtn: hasConfirmBtn });
            })();
            """.trimIndent()
        ) ?: return false
        return classifyDetailsOrConfirmScreenSnapshot(
            lowerBody = res.optString("body", ""),
            hasConfirmButton = res.optBoolean("hasConfirmBtn", false)
        )
    }

    private suspend fun isMetaOtpInputPresent(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').trim().toLowerCase();
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 4 && r.height > 4;
              };
              var isLoginContactOrNameInput = function(el) {
                var tag = (el.tagName || '').toUpperCase();
                if (tag === 'TEXTAREA' || el.isContentEditable) return true;
                var t = (el.type || '').toLowerCase();
                if (t === 'file' || t === 'email' || t === 'tel') return true;
                var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                var im = (el.getAttribute('inputmode') || '').toLowerCase();
                var role = (el.getAttribute('role') || '').toLowerCase();
                var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                if (ac === 'one-time-code' || el.maxLength === 1 || el.maxLength === 6) return false;
                if (/\b(code|otp|verification|passcode|pin)\b/.test(meta) || meta.includes('digit')) return false;
                if (role === 'searchbox' || role === 'combobox') return true;
                if (ac === 'email' || ac === 'username' || ac === 'tel' || ac === 'name' || ac === 'given-name' || ac === 'family-name' || im === 'email') return true;
                if (meta.includes('ask') || meta.includes('anything') || meta.includes('message') || meta.includes('prompt') || meta.includes('chat') || meta.includes('search') || meta.includes('imagine')) return true;
                return meta.includes('mobile number') || meta.includes('phone') || meta.includes('email') || meta.includes('username') || meta.includes('name (optional)') || meta.includes('full name') || meta.includes('display name') || meta.includes('contact');
              };
              var inputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"]):not([type="search"]):not([type="file"])')
                .filter(function(el) { return isVis(el) && !el.disabled && !el.readOnly && !isLoginContactOrNameInput(el); });
              var otpNamed = inputs.filter(function(el) {
                var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                var im = (el.getAttribute('inputmode') || '').toLowerCase();
                var t = (el.type || '').toLowerCase();
                var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                return ac === 'one-time-code' || im === 'numeric' || t === 'number' || el.maxLength === 1 || el.maxLength === 6 ||
                  /\b(code|otp|verification|passcode|pin)\b/.test(meta) || meta.includes('6-digit') || meta.includes('digit');
              });
              var hasPostOtpPrompt = body.includes('where should we start') ||
                body.includes('what should we start') ||
                body.includes('what can i do for you') ||
                body.includes('where do we start') ||
                body.includes('what do we start') ||
                body.includes('what can we start');
              var hasChipRow = body.includes('create images') && (body.includes('learn and grow') || body.includes('analyze this'));
              var hasComposer = queryDeep('textarea, [contenteditable="true"]').some(isVis);
              var isMetaAiHome = u.includes('meta.ai') && !u.includes('auth.meta.com') && !u.includes('checkpoint') &&
                (hasPostOtpPrompt || hasChipRow || hasComposer ||
                  body.includes('ask meta ai') || body.includes('ask anything') || body.includes('message meta ai') ||
                  Array.from(document.querySelectorAll('a, button, [role="button"]')).some(function(b) {
                    if (!isVis(b)) return false;
                    var t = (b.innerText || b.textContent || '').trim().toLowerCase();
                    return t === 'log in' || t === 'sign in';
                  }));
              return JSON.stringify({
                url: u,
                body: body,
                otpNamedCount: otpNamed.length,
                isMetaAiHome: isMetaAiHome
              });
            })();
            """.trimIndent()
        ) ?: return false
        return classifyMetaOtpScreenSnapshot(
            url = res.optString("url", ""),
            lowerBody = res.optString("body", ""),
            otpNamedCount = res.optInt("otpNamedCount", 0),
            isMetaAiHome = res.optBoolean("isMetaAiHome", false),
            isEditContactPage = isEditEmailInputVisible()
        )
    }

    private suspend fun isEditEmailInputVisible(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var body = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 20 && r.height > 10;
              };
              var isOtpField = function(el) {
                var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                var im = (el.getAttribute('inputmode') || '').toLowerCase();
                var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                return ac === 'one-time-code' || el.maxLength === 1 || el.maxLength === 6 || im === 'numeric' ||
                  meta.includes('code') || meta.includes('otp') || meta.includes('digit');
              };
              var inputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"]):not([type="search"]):not([type="file"])')
                .filter(function(el) {
                  if (!isVis(el) || el.disabled || el.readOnly || isOtpField(el)) return false;
                  var role = (el.getAttribute('role') || '').toLowerCase();
                  if (role === 'searchbox' || role === 'combobox') return false;
                  var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                  if (meta.includes('ask') || meta.includes('message') || meta.includes('prompt') || meta.includes('chat') || meta.includes('search') || meta.includes('imagine')) return false;
                  return true;
                });
              if (inputs.length === 0) return JSON.stringify({ visible: false });
              var editContext = body.includes('edit mobile number') ||
                body.includes('edit number or email') ||
                body.includes('edit phone or email') ||
                body.includes('edit phone number') ||
                body.includes('change phone number') ||
                body.includes('change number') ||
                body.includes('new phone number') ||
                body.includes('edit email') ||
                body.includes('change email') ||
                body.includes('update email') ||
                body.includes('use a different email') ||
                body.includes('new email') ||
                body.includes('phone number or email') ||
                body.includes('mobile number or email') ||
                body.includes('mobile number or email address');
              var hasContactInput = inputs.some(function(el) {
                var t = (el.type || '').toLowerCase();
                var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                var im = (el.getAttribute('inputmode') || '').toLowerCase();
                var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                return t === 'email' || t === 'tel' || ac === 'email' || ac === 'username' || im === 'email' ||
                  meta.includes('email') || meta.includes('mobile') || meta.includes('phone') || meta.includes('contact');
              });
              return JSON.stringify({ visible: hasContactInput || (editContext && inputs.length === 1) });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("visible") == true
    }

    private suspend fun isMetaLoggedInWithoutOtp(allowPostOtpChatPhrases: Boolean = false): Boolean {
        val allowPostOtp = if (allowPostOtpChatPhrases) "true" else "false"
        val res = evalJsJson(
            """
            (function() {
              var allowPostOtp = $allowPostOtp;
              var u = (window.location.href || '').toLowerCase();
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 4 && r.height > 4;
              };
              var queryDeep = function(sel) {
                var out = [];
                try { out = Array.from(document.querySelectorAll(sel)); } catch(e) {}
                if (out.length > 0) return out;
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  if (root !== document) {
                    try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  }
                  var all = root.querySelectorAll('*');
                  var cap = Math.min(all.length, 280);
                  for (var i = 0; i < cap; i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                  }
                };
                visit(document);
                return out;
              };
              if (queryDeep('input[type="password"]').some(isVis)) {
                return JSON.stringify({ loggedIn: false });
              }
              var otpInputs = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"]):not([type="search"]):not([type="file"])')
                .some(function(el) {
                  if (!isVis(el) || el.disabled || el.readOnly) return false;
                  var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                  var im = (el.getAttribute('inputmode') || '').toLowerCase();
                  var role = (el.getAttribute('role') || '').toLowerCase();
                  if (role === 'textbox' || role === 'searchbox' || role === 'combobox') return false;
                  var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                  if (meta.includes('ask') || meta.includes('message') || meta.includes('prompt') || meta.includes('chat')) return false;
                  return ac === 'one-time-code' || im === 'numeric' || el.maxLength === 1 || el.maxLength === 6 ||
                    meta.includes('code') || meta.includes('otp') || meta.includes('digit');
                });
              if (otpInputs) return JSON.stringify({ loggedIn: false });

              var hardBlocks = [
                'confirm your account', 'enter your code', 'enter confirmation code', 'enter the confirmation code',
                'enter the 6-digit code', 'enter 6-digit code', 'check your email', 'we sent a code',
                'log in or create an account', 'use mobile number or email', 'log in with your meta account',
                'choose an account', "confirm that you're human", "confirm you're human", 'edit mobile number',
                'upload verification selfie', 'upload a selfie', 'take a selfie', 'upload your selfie'
              ];
              if (hardBlocks.some(function(p) { return body.includes(p); })) return JSON.stringify({ loggedIn: false });

              var isMetaHost = u.includes('meta.com') || u.includes('meta.ai') || u.includes('facebook.com');
              var hasQuestBrand = body.includes('meta quest') ||
                !!document.querySelector('[aria-label*="meta quest" i], [alt*="meta quest" i], [title*="meta quest" i]');
              var isQuest = isMetaHost && body.includes('log out') && (hasQuestBrand || body.includes('language'));
              if (isQuest) return JSON.stringify({ loggedIn: true });
              if (u.includes('accountscenter.meta.com')) return JSON.stringify({ loggedIn: true });
              if (u.includes('auth.meta.com') || u.includes('checkpoint')) return JSON.stringify({ loggedIn: false });

              var hasPostOtpPrompt = body.includes('where should we start') ||
                body.includes('what should we start') ||
                body.includes('what can i do for you') ||
                body.includes('where do we start') ||
                body.includes('what do we start') ||
                body.includes('what can we start');
              var hasChipRow = (body.includes('create images') && (body.includes('learn and grow') || body.includes('analyze this'))) ||
                (body.includes('discover') && (body.includes('ask anything') || body.includes('take action')));
              var hasComposer = queryDeep('textarea, [contenteditable="true"], [role="textbox"]').some(isVis);
              var hasChatUi = hasComposer ||
                body.includes('ask meta ai') ||
                body.includes('message meta ai') ||
                body.includes('ask anything') ||
                body.includes('take action') ||
                hasPostOtpPrompt ||
                hasChipRow ||
                body.includes('new chat') ||
                body.includes('discover');
              var hasLoginBtn = Array.from(document.querySelectorAll('a, button, [role="button"]')).some(function(b) {
                if (!isVis(b)) return false;
                var t = (b.innerText || b.textContent || b.getAttribute('aria-label') || '').trim().toLowerCase();
                return t === 'log in' || t === 'login' || t === 'sign in' || t === 'log in or sign up';
              });
              var isMetaAiHost = u.includes('meta.ai');
              if (allowPostOtp && isMetaAiHost && !hasLoginBtn && (hasPostOtpPrompt || hasChipRow || hasComposer)) {
                return JSON.stringify({ loggedIn: true });
              }
              var softBlocks = ['continue as', 'upload image', 'security check'];
              if (!hasPostOtpPrompt && !hasChipRow && softBlocks.some(function(p) { return body.includes(p); })) {
                return JSON.stringify({ loggedIn: false });
              }
              return JSON.stringify({ loggedIn: isMetaAiHost && hasChatUi && !hasLoginBtn });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("loggedIn") == true
    }

    private suspend fun isMetaAccountChooserPage(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              if (u.includes('muse.ai') && (body.includes('sign up with your meta account') || body.includes('sign up'))) {
                return JSON.stringify({ matched: false });
              }
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 12 && r.height > 10;
              };
              var btns = Array.from(document.querySelectorAll('a, button, [role="button"], input[type="submit"], input[type="button"]'))
                .filter(isVis)
                .map(function(b) { return (b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').trim().toLowerCase(); });
              var hasChooserText = body.includes('log in with your meta account') ||
                body.includes('choose an account') ||
                body.includes('log in to another account') ||
                body.includes('log into another account') ||
                body.includes('use another account') ||
                body.includes('use another profile') ||
                body.includes('switch profile') ||
                body.includes('switch account') ||
                body.includes('continue with another account') ||
                btns.some(function(t) {
                  return t.includes('another profile') || t.includes('another account') || t.includes('switch profile') || t.includes('switch account');
                });
              var hasContAndAlt = btns.some(function(t) { return t === 'continue' || t.startsWith('continue as '); }) &&
                btns.some(function(t) { return t.includes('another') || t.includes('create new account'); });
              var hasMaskedAccount = /\*+@\*+/.test(body) || (u.includes('auth.meta.com') && !!document.querySelector('[aria-label*="settings" i], [aria-label*="Settings" i], svg'));
              var onAuth = u.includes('auth.meta.com') || u.includes('meta.com') || u.includes('meta.ai');
              return JSON.stringify({ matched: onAuth && (hasChooserText || hasContAndAlt || (body.includes('log in with your meta') && hasMaskedAccount)) });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("matched") == true
    }

    private suspend fun isUnauthenticatedMetaAiHome(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              if (!u.includes('meta.ai') || u.includes('auth.meta.com')) return JSON.stringify({ matched: false });
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var blockers = ['enter your code', 'enter confirmation code', 'check your email', 'we sent a code', 'confirm your account', 'edit mobile number', 'confirm that you', 'where should we start', 'what should we start', 'what do we start', 'what can i do for you'];
              if (blockers.some(function(p) { return body.includes(p); })) return JSON.stringify({ matched: false });
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width >= 20 && r.height >= 14;
              };
              var hasLoginBtn = Array.from(document.querySelectorAll('a, button, [role="button"]')).some(function(b) {
                if (!isVis(b)) return false;
                var t = (b.innerText || b.textContent || b.getAttribute('aria-label') || '').trim().toLowerCase();
                return t === 'log in' || t === 'login' || t === 'sign in' || t === 'log in or sign up';
              });
              return JSON.stringify({ matched: hasLoginBtn });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("matched") == true
    }

    private suspend fun isConfirmHumanScreen(): Boolean {
        val currentLoadedUrl = getWebViewUrl().lowercase()
        val extSolved = isExtensionRecaptchaSolved()
        val sameClickPage = isSameCaptchaPage(currentLoadedUrl, lastCaptchaCheckboxClickUrl)
        val clickAgeMs = if (lastCaptchaCheckboxClickAtMs > 0L) {
            (System.currentTimeMillis() - lastCaptchaCheckboxClickAtMs).coerceAtLeast(0L)
        } else {
            Long.MAX_VALUE
        }
        val challengeSeenHere = isSameCaptchaPage(currentLoadedUrl, lastCaptchaChallengeSeenUrl)
        val clickedRecentlyAndSettled = sameClickPage && clickAgeMs in 1_800L until 1_200_000L
        val res = evalJsJson(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < Math.min(all.length, 420); i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 12 && r.height > 12;
              };
              $JS_IS_IN_VIEWPORT_FRAME
              $JS_HAS_SOLVED_CAPTCHA_TOKEN
              var extSolvedCaptcha = ${if (extSolved) "true" else "false"};
              hasSolvedCaptchaToken = hasSolvedCaptchaToken || extSolvedCaptcha;
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var iframes = queryDeep('iframe').filter(isCaptchaFrameInViewport);
              var hasLargeChallengeFrame = iframes.some(function(fr) {
                var r = fr.getBoundingClientRect();
                var meta = ((fr.src || '') + ' ' + (fr.title || '') + ' ' + (fr.getAttribute('aria-label') || '')).toLowerCase();
                var isCap = meta.includes('captcha') || meta.includes('recaptcha') || meta.includes('hcaptcha') ||
                  meta.includes('turnstile') || meta.includes('arkose') || meta.includes('funcaptcha') ||
                  meta.includes('bframe') || meta.includes('challenge') || meta.includes('cf-chl');
                return isCap && r.width >= 150 && r.height >= 165;
              });
              var hasSmallCheckboxFrame = iframes.some(function(fr) {
                var r = fr.getBoundingClientRect();
                var meta = ((fr.src || '') + ' ' + (fr.title || '') + ' ' + (fr.getAttribute('aria-label') || '')).toLowerCase();
                var isCap = meta.includes('captcha') || meta.includes('recaptcha') || meta.includes('hcaptcha') ||
                  meta.includes('turnstile') || meta.includes('anchor') || meta.includes('cf-chl');
                return isCap && r.width >= 140 && r.height >= 38 && r.height <= 165;
              });
              var hasGrid = queryDeep('table.rc-imageselect-table, [class*="imageselect" i], [class*="captcha-grid" i]').some(isVis);
              if (hasLargeChallengeFrame || hasGrid) return JSON.stringify({ matched: false });

              var hasHumanText = body.includes("confirm that you're human") ||
                body.includes("confirm you're human") ||
                body.includes('confirm that you are human') ||
                body.includes('confirm you are human') ||
                body.includes('confirm human') ||
                body.includes("verify you're human") ||
                body.includes('verify you are human') ||
                body.includes('human verification');
              if (!hasHumanText) return JSON.stringify({ matched: false });
              var hasActionBtn = queryDeep('button, [role="button"], input[type="submit"], input[type="button"], a[role="button"], [tabindex="0"]').some(function(b) {
                var r = b.getBoundingClientRect();
                if (!isVis(b) || r.width < 30 || r.height < 20 || r.height > 120) return false;
                if (b.disabled || b.getAttribute('aria-disabled') === 'true') return false;
                var t = (b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                return t === 'continue' || t === 'confirm' || t === 'confirm human' || t === 'verify' || t === 'start' || t === 'next';
              });
              var hasUncheckedDomBox = queryDeep('input[type="checkbox"]:not(:checked), [role="checkbox"][aria-checked="false"], .recaptcha-checkbox-border').some(isVis);
              var clickedRecently = ${if (clickedRecentlyAndSettled || challengeSeenHere) "true" else "false"};
              var allowContinueWithAnchor = hasSolvedCaptchaToken || clickedRecently || (!hasSmallCheckboxFrame && !hasUncheckedDomBox);
              return JSON.stringify({ matched: hasActionBtn && allowContinueWithAnchor });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("matched") == true
    }

    private suspend fun clickConfirmHumanContinueButton(allowUnchecked: Boolean = false): Boolean {
        val extSolved = isExtensionRecaptchaSolved()
        val hit = evalJsJson(
            """
            (function() {
              $JS_SCROLL_IF_NEEDED
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < Math.min(all.length, 460); i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 30 && r.height > 20 && r.height <= 125;
              };
              $JS_HAS_SOLVED_CAPTCHA_TOKEN
              var extSolvedCaptcha = ${if (extSolved) "true" else "false"};
              hasSolvedCaptchaToken = hasSolvedCaptchaToken || extSolvedCaptcha;
              var allowUnchecked = ${if (allowUnchecked) "true" else "false"};
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var hasHumanText = body.includes("confirm that you're human") || body.includes("confirm you're human") ||
                body.includes('confirm that you are human') || body.includes('confirm you are human') ||
                body.includes('confirm human') || body.includes("verify you're human") ||
                body.includes('verify you are human') || body.includes('human verification');
              if (!hasHumanText) return JSON.stringify({ ok: false });

              var cands = queryDeep('button, [role="button"], a[role="button"], input[type="submit"], input[type="button"], [tabindex="0"]')
                .filter(function(b) {
                  if (!isVis(b) || b.disabled || b.getAttribute('aria-disabled') === 'true') return false;
                  if (b.closest && b.closest('[aria-disabled="true"], [disabled], [aria-busy="true"]')) return false;
                  var t = (b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                  return t === 'continue' || t === 'confirm' || t === 'confirm human' || t === 'verify' || t === 'next' || t === 'start';
                })
                .sort(function(a, b) {
                  var ta = (a.innerText || a.textContent || a.value || a.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                  var tb = (b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                  var pa = ta === 'continue' ? 0 : 1;
                  var pb = tb === 'continue' ? 0 : 1;
                  return pa - pb;
                });
              var target = cands[0];
              if (!target) return JSON.stringify({ ok: false });

              try { target.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'nearest' }); } catch(e) { scrollIfOffscreen(target); }
              scrollIfOffscreen(target);
              var doc = target.ownerDocument || document;
              var win = doc.defaultView || window;
              var r = target.getBoundingClientRect();
              var vv = win.visualViewport;
              var ox = vv ? (vv.offsetLeft || 0) : 0;
              var oy = vv ? (vv.offsetTop || 0) : 0;
              var iw = (vv && vv.width > 0) ? vv.width : (win.innerWidth || 1080);
              var ih = (vv && vv.height > 0) ? vv.height : (win.innerHeight || 800);
              var cx = r.left + r.width / 2;
              var cy = r.top + r.height / 2;
              var topEl = null;
              try { topEl = doc.elementFromPoint(cx, cy); } catch(e) {}
              var onTop = !topEl || target === topEl || target.contains(topEl) || topEl.contains(target);
              if (onTop || hasSolvedCaptchaToken || allowUnchecked) {
                try { target.focus({ preventScroll: true }); } catch(e) {}
                var opts = { bubbles: true, cancelable: true, composed: true, view: win, clientX: cx, clientY: cy, button: 0 };
                try {
                  if (typeof win.Touch !== 'undefined' && typeof win.TouchEvent !== 'undefined') {
                    var tObj = new win.Touch({ identifier: 1, target: target, clientX: cx, clientY: cy, pageX: cx + win.scrollX, pageY: cy + win.scrollY });
                    target.dispatchEvent(new win.TouchEvent('touchstart', { bubbles: true, cancelable: true, composed: true, touches: [tObj], targetTouches: [tObj], changedTouches: [tObj] }));
                    target.dispatchEvent(new win.TouchEvent('touchend', { bubbles: true, cancelable: true, composed: true, touches: [], targetTouches: [], changedTouches: [tObj] }));
                  }
                } catch(e) {}
                try { target.dispatchEvent(new win.PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                try { target.dispatchEvent(new win.MouseEvent('mousedown', opts)); } catch(e) {}
                try { target.dispatchEvent(new win.PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                try { target.dispatchEvent(new win.MouseEvent('mouseup', opts)); } catch(e) {}
                try { target.click(); } catch(e) {}
                try {
                  var form = target.closest && target.closest('form');
                  if (form && typeof form.requestSubmit === 'function' && (target.type || '').toLowerCase() === 'submit') {
                    form.requestSubmit(target);
                  }
                } catch(e) {}
              }
              return JSON.stringify({
                ok: true,
                onTop: onTop,
                solved: hasSolvedCaptchaToken,
                cx: cx - ox,
                cy: cy - oy,
                left: r.left - ox,
                top: r.top - oy,
                right: r.right - ox,
                bottom: r.bottom - oy,
                iw: iw,
                ih: ih
              });
            })();
            """.trimIndent()
        )
        if (hit?.optBoolean("ok") != true) {
            val fallback = runCatching {
                clickElement(listOf("Continue", "Confirm", "Confirm human", "Verify", "Next", "Start", "button[type=\"submit\"]"), 650L)
            }.getOrNull() ?: return false
            waitTick(140L)
            if (isConfirmHumanStillVisible()) {
                tapWebViewVerifiedTarget(fallback)
                waitTick(160L)
            }
            captchaConfirmButtonSubmitted = true
            return true
        }
        captchaConfirmButtonSubmitted = true
        waitTick(180L)
        if (isConfirmHumanStillVisible()) {
            val fresh = measureElementCenterNoScroll(listOf("Continue", "Confirm", "Confirm human", "Verify", "Next", "Start", "button[type=\"submit\"]"))
                ?.takeIf { it.optBoolean("ok") } ?: hit
            tapWebViewVerifiedTarget(fresh)
            waitTick(220L)
        }
        return true
    }

    private suspend fun isConfirmHumanStillVisible(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var hasHuman = body.includes("confirm that you're human") || body.includes("confirm you're human") ||
                body.includes('confirm that you are human') || body.includes('confirm you are human') || body.includes('confirm human');
              return JSON.stringify({ still: hasHuman });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("still") == true
    }

    private suspend fun hasSolvedCaptchaTokenInDom(): Boolean {
        if (isExtensionRecaptchaSolved()) return true
        val res = evalJsJson(
            """
            (function() {
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < Math.min(all.length, 420); i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 6 && r.height > 6;
              };
              $JS_HAS_SOLVED_CAPTCHA_TOKEN
              return JSON.stringify({ solved: !!hasSolvedCaptchaToken });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("solved") == true
    }

    private suspend fun isCaptchaChallengeActive(): Boolean {
        val extSolved = isExtensionRecaptchaSolved()
        val extBframe = isExtensionRecaptchaChallengeVisible()
        val res = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < Math.min(all.length, 420); i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 12 && r.height > 12;
              };
              $JS_IS_IN_VIEWPORT_FRAME
              $JS_HAS_SOLVED_CAPTCHA_TOKEN
              var extSolvedCaptcha = ${if (extSolved) "true" else "false"};
              var extBframeActive = ${if (extBframe) "true" else "false"};
              hasSolvedCaptchaToken = hasSolvedCaptchaToken || extSolvedCaptcha;

              var iframes = queryDeep('iframe').filter(isCaptchaFrameInViewport);
              var hasLargeCaptchaFrame = iframes.some(function(fr) {
                var r = fr.getBoundingClientRect();
                var meta = ((fr.src || '') + ' ' + (fr.title || '') + ' ' + (fr.getAttribute('aria-label') || '')).toLowerCase();
                var isCaptchaSrc = meta.includes('captcha') || meta.includes('recaptcha') || meta.includes('hcaptcha') ||
                  meta.includes('turnstile') || meta.includes('arkose') || meta.includes('funcaptcha') ||
                  meta.includes('bframe') || meta.includes('challenge') || meta.includes('cf-chl');
                return isCaptchaSrc && r.width >= 150 && r.height >= 165;
              });

              var hasImageGrid = queryDeep('table.rc-imageselect-table, [class*="imageselect" i], [class*="captcha-grid" i], [id*="captcha" i] img, [class*="captcha" i] canvas, [id*="cf-chl" i]').some(isVis) ||
                queryDeep('canvas').some(function(c) {
                  var r = c.getBoundingClientRect();
                  return isVis(c) && r.width >= 120 && r.height >= 100 && (u.includes('checkpoint') || u.includes('captcha') || body.includes('human') || body.includes('puzzle'));
                });

              var challengePhrases = [
                'select all images',
                'select all squares',
                'click verify once there are none left',
                'type the characters',
                'enter the characters you see',
                'enter the text you see',
                'solve this puzzle',
                'visual challenge',
                'audio challenge',
                'pick the image',
                'verify you are human',
                'verify you are not a robot'
              ];
              var hasChallengeText = challengePhrases.some(function(p) { return body.includes(p); });

              if (hasChallengeText || hasImageGrid || hasLargeCaptchaFrame || (extBframeActive && !hasSolvedCaptchaToken)) {
                return JSON.stringify({ active: true });
              }
              if (hasSolvedCaptchaToken) {
                return JSON.stringify({ active: false });
              }
              var hasContinueHumanBtn = (body.includes("confirm that you're human") || body.includes("confirm you're human") || body.includes('confirm human')) &&
                queryDeep('button, [role="button"]').some(function(b) {
                  var r = b.getBoundingClientRect();
                  var t = (b.innerText || b.textContent || '').trim().toLowerCase();
                  return isVis(b) && r && r.width > 30 && r.height > 20 && r.height < 120 && !b.disabled && (t === 'continue' || t === 'confirm' || t === 'confirm human');
                });
              if (hasContinueHumanBtn) return JSON.stringify({ active: false });

              var hasVisibleAnchorFrame = iframes.some(function(fr) {
                var r = fr.getBoundingClientRect();
                var meta = ((fr.src || '') + ' ' + (fr.title || '') + ' ' + (fr.getAttribute('aria-label') || '')).toLowerCase();
                return r.width >= 120 && r.height >= 32 && r.height <= 165 &&
                  (meta.includes('recaptcha') || meta.includes('turnstile') || meta.includes('hcaptcha') || meta.includes('captcha') || meta.includes('anchor'));
              });
              var hasUncheckedAnchor = queryDeep('input[type="checkbox"]:not(:checked), [role="checkbox"][aria-checked="false"], .recaptcha-checkbox-border').length > 0;
              if ((u.includes('checkpoint') || body.includes('security check')) && !hasUncheckedAnchor && !hasVisibleAnchorFrame &&
                  (body.includes('captcha') || body.includes("help us confirm it's you") || body.includes('robot'))) {
                return JSON.stringify({ active: true });
              }
              return JSON.stringify({ active: false });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("active") == true
    }

    private suspend fun findAndClickEmptyCheckbox(): Boolean {
        val extSolved = isExtensionRecaptchaSolved()
        if (extSolved) return false
        val hit = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < Math.min(all.length, 460); i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 6 && r.height > 6;
              };
              $JS_IS_IN_VIEWPORT_FRAME
              $JS_HAS_SOLVED_CAPTCHA_TOKEN
              var extSolvedCaptcha = ${if (extSolved) "true" else "false"};
              if (hasSolvedCaptchaToken || extSolvedCaptcha) {
                return JSON.stringify({ found: false, alreadySolved: true });
              }
              var frames = queryDeep('iframe').filter(isCaptchaFrameInViewport);
              var hasLargeChallenge = frames.some(function(fr) {
                var r = fr.getBoundingClientRect();
                var meta = ((fr.src || '') + ' ' + (fr.title || '') + ' ' + (fr.getAttribute('aria-label') || '')).toLowerCase();
                var isCap = meta.includes('captcha') || meta.includes('recaptcha') || meta.includes('hcaptcha') ||
                  meta.includes('turnstile') || meta.includes('bframe') || meta.includes('challenge') || meta.includes('cf-chl');
                return isCap && r.width >= 150 && r.height >= 165;
              });
              if (hasLargeChallenge) {
                return JSON.stringify({ found: false, challengeOpen: true });
              }
              var resolveClickableBox = function(el) {
                if (isVis(el)) return el;
                if (el.id) {
                  var lbl = document.querySelector('label[for="' + CSS.escape(el.id) + '"]');
                  if (lbl && isVis(lbl)) return lbl;
                }
                var wrap = el.closest && el.closest('label, [role="checkbox"], [role="button"], div, span');
                if (wrap && isVis(wrap)) return wrap;
                return null;
              };
              var vv = window.visualViewport;
              var ox = vv ? (vv.offsetLeft || 0) : 0;
              var oy = vv ? (vv.offsetTop || 0) : 0;
              var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
              var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;

              $JS_SCROLL_IF_NEEDED
              var checkboxes = queryDeep('input[type="checkbox"], [role="checkbox"], .recaptcha-checkbox-border, #recaptcha-anchor, [id*="cf-chl" i] input[type="checkbox"]')
                .map(function(el) {
                  if (el.disabled) return null;
                  if (el.tagName === 'INPUT' && el.checked) return null;
                  if (el.getAttribute('aria-checked') === 'true') return null;
                  var target = resolveClickableBox(el);
                  return target ? { raw: el, target: target } : null;
                })
                .filter(function(item) { return item !== null; });

              if (checkboxes.length === 0) {
                var humanWidget = queryDeep('div, label, button, [role="button"], span').find(function(el) {
                  if (!isVis(el) || el.disabled) return false;
                  var r = el.getBoundingClientRect();
                  if (!r || r.width < 120 || r.width > 420 || r.height < 32 || r.height > 120) return false;
                  var t = (el.innerText || el.textContent || el.getAttribute('aria-label') || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').trim().toLowerCase();
                  return t === "i'm not a robot" || t === 'i am not a robot' || t === 'verify you are human' || t === 'tap to verify' || t.includes('not a robot');
                });
                if (humanWidget) {
                  scrollIfOffscreen(humanWidget);
                  var wr = humanWidget.getBoundingClientRect();
                  var wcx = wr.left + Math.min(28, wr.width * 0.14) - ox;
                  var wcy = wr.top + wr.height / 2 - oy;
                  try { humanWidget.click(); } catch(e) {}
                  return JSON.stringify({
                    found: true,
                    url: u,
                    mode: 'widget',
                    cx: wcx,
                    cy: wcy,
                    left: wr.left - ox,
                    top: wr.top - oy,
                    right: wr.right - ox,
                    bottom: wr.bottom - oy,
                    iw: iw,
                    ih: ih
                  });
                }
              }

              if (checkboxes.length > 0) {
                var item = checkboxes[0];
                var cb = item.target;
                scrollIfOffscreen(cb);
                var r = cb.getBoundingClientRect();
                var cx = (r.width > 80) ? (r.left + Math.min(26, r.width * 0.15) - ox) : (r.left + r.width / 2 - ox);
                var cy = r.top + r.height / 2 - oy;
                try { item.raw.click(); } catch(e) {}
                if (cb !== item.raw) { try { cb.click(); } catch(e) {} }
                return JSON.stringify({
                  found: true,
                  url: u,
                  mode: 'dom',
                  cx: cx,
                  cy: cy,
                  left: r.left - ox,
                  top: r.top - oy,
                  right: r.right - ox,
                  bottom: r.bottom - oy,
                  iw: iw,
                  ih: ih
                });
              }

              var anchorFrame = frames.find(function(fr) {
                var r = fr.getBoundingClientRect();
                if (r.width < 120 || r.height < 32 || r.height > 170) return false;
                var meta = ((fr.src || '') + ' ' + (fr.title || '') + ' ' + (fr.getAttribute('aria-label') || '')).toLowerCase();
                return meta.includes('recaptcha') || meta.includes('turnstile') || meta.includes('hcaptcha') ||
                  meta.includes('captcha') || meta.includes('challenge') || meta.includes('verify') ||
                  meta.includes('human') || meta.includes('cf-chl') || u.includes('checkpoint') || body.includes('human') || body.includes('robot');
              });
              if (anchorFrame) {
                scrollIfOffscreen(anchorFrame);
                var fr = anchorFrame.getBoundingClientRect();
                var anchorCx = fr.left + Math.min(30, fr.width * 0.14) - ox;
                var anchorCy = fr.top + fr.height / 2 - oy;
                return JSON.stringify({
                  found: true,
                  url: u,
                  mode: 'iframe',
                  cx: anchorCx,
                  cy: anchorCy,
                  left: anchorCx - 12,
                  top: anchorCy - 12,
                  right: anchorCx + 12,
                  bottom: anchorCy + 12,
                  iw: iw,
                  ih: ih
                });
              }
              return JSON.stringify({ found: false });
            })();
            """.trimIndent()
        )
        if (hit?.optBoolean("found") != true) return false
        lastCaptchaCheckboxClickUrl = hit.optString("url", getWebViewUrl().lowercase())
        lastCaptchaCheckboxClickAtMs = System.currentTimeMillis()
        tapWebViewVerifiedTarget(hit)
        return true
    }

    private suspend fun isVerificationSelfieScreen(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var isTerminalThanks = body.includes('thanks for submitting') || body.includes("we're reviewing") || body.includes("you're all set");
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 12 && r.height > 12;
              };
              var queryDeep = function(sel) {
                var out = [];
                try { out = Array.from(document.querySelectorAll(sel)); } catch(e) {}
                if (out.length > 0) return out;
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  if (root !== document) {
                    try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  }
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var hasFileInput = queryDeep('input[type="file"]').length > 0;
              var hasPreviewImg = queryDeep('img[src^="blob:"], img[src^="data:"]').some(function(img) {
                var r = img.getBoundingClientRect();
                return isVis(img) && r && r.width >= 90 && r.height >= 90;
              });
              var hasUploadBox = queryDeep('button, [role="button"], label, a, div, span').some(function(el) {
                if (!isVis(el)) return false;
                var t = (el.innerText || el.textContent || el.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                if (!t || t.length > 60) return false;
                return t === 'upload image' || t === 'upload photo' || t === 'upload your photo' || t === 'choose image' || t === 'choose photo' ||
                  t === 'select image' || t === 'select photo' || t === 'add photo' || t === 'take photo' || t === 'take a photo' ||
                  t === 'change image' || t === 'replace image' || t === 'remove photo' || t === 'delete photo';
              });
              var hasSelfieText = body.includes('upload verification selfie') ||
                body.includes('upload a selfie') ||
                body.includes('verification selfie') ||
                body.includes('upload your selfie') ||
                body.includes('take a selfie') ||
                body.includes('upload an image of yourself') ||
                body.includes('upload photo') ||
                body.includes('upload your photo') ||
                body.includes('take a photo') ||
                body.includes('people in the shot') ||
                body.includes('no other people in the shot') ||
                body.includes('add a photo of yourself') ||
                body.includes('photo of yourself') ||
                body.includes('make sure there are no other people') ||
                body.includes('clear photo of your face');
              var isMetaAiChatUi = u.includes('meta.ai') && !u.includes('auth.meta.com') && !u.includes('checkpoint') &&
                (body.includes('where should we start') || body.includes('what should we start') || body.includes('where do we start') || body.includes('what do we start') || body.includes('what can i do for you') || body.includes('ask meta ai') ||
                  body.includes('message meta ai') || (body.includes('create images') && body.includes('learn and grow')));
              if (isMetaAiChatUi && !hasSelfieText) {
                return JSON.stringify({ matched: false });
              }
              var isMetaDomain = u.includes('meta.com') || u.includes('meta.ai') || u.includes('muse.ai') || u.includes('checkpoint');
              if (isTerminalThanks && !hasUploadBox && !hasFileInput) {
                return JSON.stringify({ matched: false });
              }
              var isMuseNormalLibrary = u.includes('muse.ai') && !hasSelfieText && !hasUploadBox && (body.includes('my library') || body.includes('upload video'));
              if (isMuseNormalLibrary) {
                return JSON.stringify({ matched: false });
              }
              return JSON.stringify({
                matched: isMetaDomain && (hasSelfieText || hasUploadBox || (u.includes('checkpoint') && hasPreviewImg) || (hasFileInput && (body.includes('selfie') || body.includes('upload') || body.includes('photo') || body.includes('continue'))))
              });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("matched") == true
    }

    private suspend fun clickVerificationSelfieContinueButton(): JSONObject? {
        return evalJsJson(
            """
            (function() {
              $JS_SCROLL_IF_NEEDED
              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < Math.min(all.length, 460); i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 30 && r.height > 20 && r.height <= 125;
              };
              var cands = queryDeep('button, [role="button"], a[role="button"], input[type="submit"], input[type="button"], [tabindex="0"]')
                .filter(function(b) {
                  if (!isVis(b) || b.disabled || b.getAttribute('aria-disabled') === 'true' || b.hasAttribute('disabled')) return false;
                  var t = (b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                  return t === 'continue' || t === 'submit' || t === 'next' || t === 'confirm' || t === 'save' || t === 'send';
                })
                .sort(function(a, b) {
                  var ta = (a.innerText || a.textContent || a.value || a.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                  var tb = (b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                  var pa = ta === 'continue' ? 0 : (ta === 'submit' ? 1 : 2);
                  var pb = tb === 'continue' ? 0 : (tb === 'submit' ? 1 : 2);
                  return pa - pb;
                });
              var target = cands[0];
              if (!target) return JSON.stringify({ ok: false });
              try { target.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'nearest' }); } catch(e) { scrollIfOffscreen(target); }
              scrollIfOffscreen(target);
              var doc = target.ownerDocument || document;
              var win = doc.defaultView || window;
              var r = target.getBoundingClientRect();
              var vv = win.visualViewport;
              var ox = vv ? (vv.offsetLeft || 0) : 0;
              var oy = vv ? (vv.offsetTop || 0) : 0;
              var iw = (vv && vv.width > 0) ? vv.width : (win.innerWidth || 1080);
              var ih = (vv && vv.height > 0) ? vv.height : (win.innerHeight || 800);
              var cx = r.left + r.width / 2;
              var cy = r.top + r.height / 2;
              try { target.focus({ preventScroll: true }); } catch(e) {}
              var opts = { bubbles: true, cancelable: true, composed: true, view: win, clientX: cx, clientY: cy, button: 0 };
              try {
                if (typeof win.Touch !== 'undefined' && typeof win.TouchEvent !== 'undefined') {
                  var tObj = new win.Touch({ identifier: 1, target: target, clientX: cx, clientY: cy, pageX: cx + win.scrollX, pageY: cy + win.scrollY });
                  target.dispatchEvent(new win.TouchEvent('touchstart', { bubbles: true, cancelable: true, composed: true, touches: [tObj], targetTouches: [tObj], changedTouches: [tObj] }));
                  target.dispatchEvent(new win.TouchEvent('touchend', { bubbles: true, cancelable: true, composed: true, touches: [], targetTouches: [], changedTouches: [tObj] }));
                }
              } catch(e) {}
              try { target.dispatchEvent(new win.PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
              try { target.dispatchEvent(new win.MouseEvent('mousedown', opts)); } catch(e) {}
              try { target.dispatchEvent(new win.PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
              try { target.dispatchEvent(new win.MouseEvent('mouseup', opts)); } catch(e) {}
              try { target.click(); } catch(e) {}
              try {
                var form = target.closest && target.closest('form');
                if (form && typeof form.requestSubmit === 'function' && (target.type || '').toLowerCase() === 'submit') {
                  form.requestSubmit(target);
                }
              } catch(e) {}
              return JSON.stringify({
                ok: true,
                cx: cx - ox,
                cy: cy - oy,
                left: r.left - ox,
                top: r.top - oy,
                right: r.right - ox,
                bottom: r.bottom - oy,
                iw: iw,
                ih: ih
              });
            })();
            """.trimIndent()
        )
    }

    private suspend fun attachSelfieFileViaJsDataTransfer(context: Context): Boolean {
        val b64 = runCatching { getVerificationSelfieBase64(context) }.getOrNull().orEmpty()
        if (b64.isBlank()) return false
        val b64Quoted = JSONObject.quote(b64)
        val res = evalJsJson(
            """
            (function() {
              var b64 = $b64Quoted;
              var queryDeep = function(sel) {
                var out = [];
                try { out = Array.from(document.querySelectorAll(sel)); } catch(e) {}
                if (out.length > 0) return out;
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  if (root !== document) {
                    try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  }
                  var all = root.querySelectorAll('*');
                  for (var i = 0; i < all.length; i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };
              var inputs = queryDeep('input[type="file"]');
              if (inputs.length === 0) return JSON.stringify({ ok: false, count: 0 });
              var bin = atob(b64);
              var arr = new Uint8Array(bin.length);
              for (var i = 0; i < bin.length; i++) arr[i] = bin.charCodeAt(i);
              var blob = new Blob([arr], { type: 'image/jpeg' });
              var file = new File([blob], 'verification_selfie.jpg', { type: 'image/jpeg', lastModified: Date.now() });
              var attached = 0;
              inputs.forEach(function(inp) {
                try {
                  var dt = new DataTransfer();
                  dt.items.add(file);
                  var desc = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'files');
                  if (desc && desc.set) {
                    desc.set.call(inp, dt.files);
                  } else {
                    inp.files = dt.files;
                  }
                  if (inp._valueTracker && inp._valueTracker.setValue) {
                    inp._valueTracker.setValue('');
                  }
                  inp.dispatchEvent(new Event('input', { bubbles: true, composed: true }));
                  inp.dispatchEvent(new Event('change', { bubbles: true, composed: true }));
                  attached++;
                } catch(e) {}
              });
              return JSON.stringify({ ok: attached > 0, count: attached });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("ok") == true
    }

    private suspend fun handleVerificationSelfieScreen(
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ): Boolean {
        val wv = webView ?: return false
        onStepChanged(AutomationStep.UPLOAD_SELFIE)
        onLog("Upload Verification Selfie detected — uploading photo...", false)

        val baselineChosen = selfieFileChosenCount
        runCatching { materializeVerificationSelfieFile(wv.context) }
        autoUploadSelfieArmed = true
        var alreadyHasPreview = false

        try {
            val probe = evalJsJson(
                """
                (function() {
                  var queryDeep = function(sel) {
                    var out = [];
                    var visit = function(root) {
                      if (!root || typeof root.querySelectorAll !== 'function') return;
                      try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                      var all = root.querySelectorAll('*');
                      for (var i = 0; i < Math.min(all.length, 460); i++) {
                        if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                        if (all[i] && all[i].tagName === 'IFRAME') {
                          try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                        }
                      }
                    };
                    visit(document);
                    return out;
                  };
                  var isVis = function(el) {
                    if (!el || !el.isConnected) return false;
                    var cur = el;
                    while (cur && cur.nodeType === 1) {
                      var st = window.getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                      cur = cur.parentElement;
                    }
                    var r = el.getBoundingClientRect();
                    return r && r.width > 12 && r.height > 12;
                  };
                  var fileInputs = queryDeep('input[type="file"]');
                  var hasPreviewImg = queryDeep('img[src^="blob:"], img[src^="data:"]').some(function(img) {
                    var r = img.getBoundingClientRect();
                    return isVis(img) && r && r.width >= 90 && r.height >= 90;
                  });
                  var hasFileAlready = hasPreviewImg || fileInputs.some(function(inp) { return inp.files && inp.files.length > 0; });
                  var cands = queryDeep('button, [role="button"], label, a, div, span').filter(function(el) {
                    if (!isVis(el)) return false;
                    var t = (el.innerText || el.textContent || el.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                    if (!t || t.length > 60) return false;
                    return t === 'upload image' || t === 'upload photo' || t === 'upload your photo' || t === 'choose image' || t === 'choose photo' ||
                      t === 'select image' || t === 'select photo' || t === 'add photo' || t === 'take photo' || t === 'take a photo';
                  }).sort(function(a, b) {
                    var ta = (a.innerText || a.textContent || '').trim().length;
                    var tb = (b.innerText || b.textContent || '').trim().length;
                    return ta - tb;
                  });
                  var target = cands[0];
                  if (target) {
                    $JS_SCROLL_IF_NEEDED
                    var box = (target.closest && target.closest('button, [role="button"], label, [tabindex="0"]')) || target;
                    scrollIfOffscreen(box);
                    var r = box.getBoundingClientRect();
                    var vv = window.visualViewport;
                    var ox = vv ? (vv.offsetLeft || 0) : 0;
                    var oy = vv ? (vv.offsetTop || 0) : 0;
                    var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                    var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                    return JSON.stringify({
                      ok: true,
                      hasFileAlready: hasFileAlready,
                      hasPreviewImg: hasPreviewImg,
                      hasFileInput: fileInputs.length > 0,
                      cx: r.left + r.width / 2 - ox,
                      cy: r.top + r.height / 2 - oy,
                      iw: iw,
                      ih: ih
                    });
                  }
                  return JSON.stringify({ ok: false, hasFileAlready: hasFileAlready, hasPreviewImg: hasPreviewImg, hasFileInput: fileInputs.length > 0 });
                })();
                """.trimIndent()
            )

            alreadyHasPreview = probe?.optBoolean("hasPreviewImg") == true
            val alreadyHasFile = probe?.optBoolean("hasFileAlready") == true
            if (!alreadyHasFile) {
                stateDetector.markHeartbeat("selfie_pick_start")
                if (probe?.optBoolean("ok") == true) {
                    val cx = probe.optDouble("cx", -1.0)
                    val cy = probe.optDouble("cy", -1.0)
                    val iw = probe.optDouble("iw", 0.0)
                    val ih = probe.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                        val pickDeadline = System.currentTimeMillis() + 650L
                        while (selfieFileChosenCount == baselineChosen && System.currentTimeMillis() < pickDeadline) {
                            waitTick(65L)
                        }
                    }
                }
                if (selfieFileChosenCount == baselineChosen) {
                    runCatching {
                        clickElement(
                            listOf("Upload Image", "Upload Photo", "Upload your photo", "Choose Image", "Choose Photo", "Select Image", "Select Photo", "Add Photo", "input[type=\"file\"]"),
                            900L
                        )
                    }
                    val pickDeadline = System.currentTimeMillis() + 550L
                    while (selfieFileChosenCount == baselineChosen && System.currentTimeMillis() < pickDeadline) {
                        waitTick(65L)
                    }
                }
                if (selfieFileChosenCount == baselineChosen && probe?.optBoolean("ok") == true) {
                    val cx = probe.optDouble("cx", -1.0)
                    val cy = probe.optDouble("cy", -1.0)
                    val iw = probe.optDouble("iw", 0.0)
                    val ih = probe.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                        waitTick(250L)
                    }
                }
                if (selfieFileChosenCount == baselineChosen) {
                    val injected = attachSelfieFileViaJsDataTransfer(wv.context)
                    if (injected) {
                        onLog("Attached verification selfie via DOM file input fallback.", false)
                        waitTick(180L)
                    }
                }
            }
        } finally {
            autoUploadSelfieArmed = false
        }

        // Wait up to 12s for Continue/Submit button to enable after image preview uploads (patient on slow connections)
        val continueTargets = listOf("Continue", "Submit", "Next", "Confirm", "Save", "Upload", "button[type=\"submit\"]")
        val enableDeadline = System.currentTimeMillis() + 12_000L
        var continueReady = false
        while (System.currentTimeMillis() < enableDeadline) {
            checkNotStopped()
            stateDetector.markHeartbeat("selfie_wait_submit")
            val enabledCheck = evalJsJson(
                """
                (function() {
                  var u = (window.location.href || '').toLowerCase();
                  var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
                  var isTerminal = body.includes('thanks for submitting') || body.includes("we're reviewing") || body.includes("you're all set") ||
                    body.includes('join the waitlist') || body.includes('join waitlist');
                  var queryDeep = function(sel) {
                    var out = [];
                    var visit = function(root) {
                      if (!root || typeof root.querySelectorAll !== 'function') return;
                      try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                      var all = root.querySelectorAll('*');
                      for (var i = 0; i < Math.min(all.length, 460); i++) {
                        if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                        if (all[i] && all[i].tagName === 'IFRAME') {
                          try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                        }
                      }
                    };
                    visit(document);
                    return out;
                  };
                  var isVis = function(el) {
                    if (!el || !el.isConnected) return false;
                    var cur = el;
                    while (cur && cur.nodeType === 1) {
                      var st = window.getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                      cur = cur.parentElement;
                    }
                    var r = el.getBoundingClientRect();
                    return r && r.width > 30 && r.height > 20;
                  };
                  var hasPreview = queryDeep('img[src^="blob:"], img[src^="data:"]').some(function(img) {
                    var r = img.getBoundingClientRect();
                    return isVis(img) && r && r.width >= 90 && r.height >= 90;
                  });
                  var btns = queryDeep('button, [role="button"], a[role="button"], input[type="submit"], input[type="button"], [tabindex="0"]').filter(isVis);
                  var cont = btns.find(function(b) {
                    var t = (b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                    if (t !== 'continue' && t !== 'submit' && t !== 'next' && t !== 'confirm' && t !== 'save' && t !== 'send') return false;
                    var disabled = b.disabled || b.getAttribute('aria-disabled') === 'true' || b.hasAttribute('disabled');
                    return !disabled;
                  });
                  var leftSelfie = !u.includes('checkpoint') && !body.includes('selfie') && !body.includes('people in the shot') && !body.includes('upload') && !hasPreview && !cont;
                  return JSON.stringify({ ready: !!cont, hasPreview: hasPreview, doneEarly: isTerminal || leftSelfie });
                })();
                """.trimIndent()
            )
            if (enabledCheck?.optBoolean("hasPreview") == true) {
                alreadyHasPreview = true
            }
            if (enabledCheck?.optBoolean("doneEarly") == true) {
                onLog("Verification selfie submitted automatically; continuing...", false)
                return true
            }
            if (enabledCheck?.optBoolean("ready") == true) {
                continueReady = true
                break
            }
            waitTick(100L)
        }

        if (!continueReady && !alreadyHasPreview) {
            attachSelfieFileViaJsDataTransfer(wv.context)
            waitTick(220L)
        }

        for (contTry in 1..5) {
            checkNotStopped()
            stateDetector.markHeartbeat("selfie_submit_try:$contTry")
            if (!isVerificationSelfieScreen()) break
            val directClick = clickVerificationSelfieContinueButton()
            waitTick(220L)
            if (!isVerificationSelfieScreen()) break
            val clickRes = if (directClick?.optBoolean("ok") == true) directClick else runCatching { clickElement(continueTargets, 900L) }.getOrNull()
            if (clickRes != null) {
                val fresh = measureElementCenterNoScroll(continueTargets)?.takeIf { it.optBoolean("ok") } ?: clickRes
                tapWebViewVerifiedTarget(fresh)
                waitTick(280L)
            }
            if (!isVerificationSelfieScreen()) break
        }

        val stayInMuseAfterSelfie = (currentAutomationStep == AutomationStep.MUSE_OTP_REDIRECT ||
            ((ctxOrMuseStayCheck()) && !getWebViewUrl().contains("accountscenter.meta.com", ignoreCase = true)))
        val stayOutOfMetaAi = shouldBlockReturnToMetaAi(hasCompletedMuseOtpInCycle || currentCycleWaitlistHandled) ||
            stayInMuseAfterSelfie ||
            getWebViewUrl().contains("muse.ai", ignoreCase = true)
        val doneWaitDeadline = System.currentTimeMillis() + 6_500L
        while (System.currentTimeMillis() < doneWaitDeadline) {
            checkNotStopped()
            stateDetector.markHeartbeat("selfie_done_wait")
            if (isPageLoading) waitForLoadingToFinish(1_500L)
            val finishTargets = if (stayOutOfMetaAi || currentAutomationStep == AutomationStep.OPEN_2FA_URL || currentAutomationStep == AutomationStep.MUSE_OTP_REDIRECT) {
                listOf("Done", "OK", "Close")
            } else {
                listOf("Back to Meta AI", "Continue to Meta AI", "Done", "OK", "Close")
            }
            val finishBtn = waitForElement(finishTargets, 85L)
            if (finishBtn != null) {
                runCatching { clickElement(listOf(finishBtn), 800L) }
                waitTick(180L)
                break
            }
            if (!isVerificationSelfieScreen()) break
            waitTick(120L)
        }
        val postSelfieUrl = getWebViewUrl().lowercase()
        if (isMetaAiDestinationUrl(postSelfieUrl)) {
            onLog("Photo uploaded — blocking Meta AI redirect and opening Muse Access...", false)
            navigateAndWait("https://muse.ai/access", 180L)
        }
        onLog("Verification selfie uploaded and continued; advancing to next step...", false)
        return true
    }

    private fun ctxOrMuseStayCheck(): Boolean = hasCompletedMuseOtpInCycle

    private suspend fun isMuseLoggedInOrWaitlistOnMuseHost(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              if (!u.includes('muse.ai')) return JSON.stringify({ ready: false });
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var isWaitlist = body.includes('join the waitlist') || body.includes('join waitlist') ||
                body.includes('join wait list') || body.includes("you're on the waitlist") ||
                body.includes('on the waitlist') || body.includes('joined the waitlist') ||
                body.includes("isn't available in your country");
              var hasLoggedUi = body.includes('sign out') || body.includes('log out') ||
                body.includes('my library') || body.includes('upload video') || body.includes('accounts center');
              return JSON.stringify({ ready: isWaitlist || hasLoggedUi, isWaitlist: isWaitlist });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("ready") == true
    }

    private suspend fun clickSavedMetaAccountCard(ctx: CycleContext): Boolean {
        val hintUser = ctx.username.trim().lowercase()
        val hintName = ctx.displayName.trim().lowercase()
        val hintEmail = (ctx.museEmail.ifBlank { ctx.tempMailSwapEmail }.ifBlank { ctx.savedSignupEmail }.ifBlank { ctx.email }).trim().lowercase()
        val hit = evalJsJson(
            """
            (function() {
              $JS_SCROLL_IF_NEEDED
              var hintUser = ${JSONObject.quote(hintUser)};
              var hintName = ${JSONObject.quote(hintName)};
              var hintEmail = ${JSONObject.quote(hintEmail)};
              var hintLocal = hintEmail.indexOf('@') > 0 ? hintEmail.split('@')[0] : '';
              var hintDomain = hintEmail.indexOf('@') > 0 ? hintEmail.split('@')[1] : '';
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width >= 120 && r.height >= 36 && r.height <= 165;
              };
              var isDisallowed = function(t) {
                return !t ||
                  t.includes('use another') ||
                  t.includes('another account') ||
                  t.includes('another profile') ||
                  t.includes('switch account') ||
                  t.includes('switch profile') ||
                  t.includes('create new account') ||
                  t.includes('privacy') ||
                  t.includes('cookie') ||
                  t.includes('terms') ||
                  t.includes('english') ||
                  t.includes('log out') ||
                  t.includes('help') ||
                  t.includes('log in with your meta');
              };
              var isOnTop = function(el) {
                var r = el.getBoundingClientRect();
                var cx = r.left + r.width / 2;
                var cy = r.top + r.height / 2;
                if (cx <= 1 || cy <= 1 || cx >= window.innerWidth - 1 || cy >= window.innerHeight - 1) return false;
                var topEl = document.elementFromPoint(cx, cy);
                return !topEl || el === topEl || el.contains(topEl) || topEl.contains(el);
              };
              var nodes = Array.from(document.querySelectorAll('a, button, [role="button"], [tabindex="0"], div'));
              var cands = [];
              for (var i = 0; i < nodes.length; i++) {
                var el = nodes[i];
                if (!isVis(el) || el.disabled || el.getAttribute('aria-disabled') === 'true') continue;
                var t = (el.innerText || el.textContent || el.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                if (isDisallowed(t) || t.length > 140) continue;
                var r = el.getBoundingClientRect();
                var tag = (el.tagName || '').toUpperCase();
                var role = (el.getAttribute('role') || '').toLowerCase();
                var clickable = (tag === 'BUTTON' || tag === 'A' || role === 'button' || el.getAttribute('tabindex') === '0' || window.getComputedStyle(el).cursor === 'pointer');
                if (!clickable || !isOnTop(el)) continue;
                var score = 0;
                if (/\*+.*@|\S*\*+\S*/.test(t) || t.includes('@')) score += 60;
                if (hintUser && t.includes(hintUser)) score += 50;
                if (hintName && t.includes(hintName)) score += 45;
                if (hintLocal && hintLocal.length >= 2 && t.indexOf(hintLocal[0]) >= 0 && t.includes('*')) score += 25;
                if (hintDomain && hintDomain.indexOf('.') > 0 && t.includes(hintDomain.split('.').pop())) score += 15;
                if (el.querySelector('img, svg')) score += 10;
                if (score <= 0) continue;
                cands.push({ el: el, score: score, area: r.width * r.height, top: r.top });
              }
              if (cands.length === 0) return JSON.stringify({ found: false });
              cands.sort(function(a, b) {
                if (b.score !== a.score) return b.score - a.score;
                return a.area - b.area;
              });
              var target = cands[0].el;
              scrollIfOffscreen(target);
              if (!isVis(target) || !isOnTop(target)) return JSON.stringify({ found: false });
              var r = target.getBoundingClientRect();
              var vv = window.visualViewport;
              var ox = vv ? (vv.offsetLeft || 0) : 0;
              var oy = vv ? (vv.offsetTop || 0) : 0;
              var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
              var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
              var cx = r.left + r.width / 2;
              var cy = r.top + r.height / 2;
              var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
              try { target.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
              try { target.dispatchEvent(new MouseEvent('mousedown', opts)); } catch(e) {}
              try { target.dispatchEvent(new MouseEvent('mouseup', opts)); } catch(e) {}
              try { target.click(); } catch(e) {}
              return JSON.stringify({ found: true, cx: cx - ox, cy: cy - oy, iw: iw, ih: ih, text: (target.innerText || '').trim().slice(0, 48) });
            })();
            """.trimIndent()
        )
        if (hit?.optBoolean("found") != true) return false
        waitTick(160L)
        if (isMetaAccountChooserPage()) {
            tapWebViewVerifiedTarget(hit)
            waitTick(220L)
        }
        return true
    }

    private suspend fun redirectChooserToMetaAuth(
        clearSessionFirst: Boolean = true,
        onLog: (String, Boolean) -> Unit
    ) {
        if (currentCycleWaitlistHandled || currentAutomationStep in POST_WAITLIST_ACCOUNTS_CENTER_STEPS) {
            onLog("Blocked auth.meta.com/?waterfall_id redirect — opening Accounts Center directly...", false)
            navigateAndWait(ACCOUNTS_CENTER_HOME_URL, 25L)
            return
        }
        if (currentCycleInMuseOrLater ||
            hasCompletedMuseOtpInCycle ||
            shouldBlockReturnToMetaAi(hasCompletedMuseOtpInCycle) ||
            currentAutomationStep == AutomationStep.MUSE_OTP_REDIRECT ||
            currentAutomationStep == AutomationStep.JOIN_WAITLIST_CHECK
        ) {
            val stayUrl = if (hasCompletedMuseOtpInCycle) "https://muse.ai/access" else "https://muse.ai/"
            onLog("Keeping flow inside Muse AI (blocking auth.meta.com/?waterfall_id redirect)...", false)
            navigateAndWait(stayUrl, 100L)
            return
        }
        onLog("Saved Meta Account chooser detected — resetting cleanly to Meta AI login...", false)
        if (clearSessionFirst) {
            wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = multiProfileActive || allowSharedCookieWipe())
        }
        navigateAndWait("https://www.meta.ai/", 25L)
    }

    private suspend fun logOutChooserAndOpenMetaLogin(
        logOutFromChooserFirst: Boolean,
        targetUrlAfter: String?,
        onLog: (String, Boolean) -> Unit
    ) {
        if (shouldBlockReturnToMetaAi(hasCompletedMuseOtpInCycle) &&
            (targetUrlAfter == null || isMetaAiDestinationUrl(targetUrlAfter))
        ) {
            onLog("Blocked Meta login redirect — staying out of Meta AI after Muse OTP confirmation.", false)
            return
        }
        if (logOutFromChooserFirst && isMetaAccountChooserPage()) {
            redirectChooserToMetaAuth(clearSessionFirst = true, onLog = onLog)
            return
        }

        val safeDefaultUrl = when {
            currentCycleWaitlistHandled || currentAutomationStep in POST_WAITLIST_ACCOUNTS_CENTER_STEPS ->
                ACCOUNTS_CENTER_HOME_URL
            currentCycleInMuseOrLater ||
                hasCompletedMuseOtpInCycle ||
                currentAutomationStep == AutomationStep.MUSE_OTP_REDIRECT ||
                currentAutomationStep == AutomationStep.JOIN_WAITLIST_CHECK ->
                if (hasCompletedMuseOtpInCycle) "https://muse.ai/access" else "https://muse.ai/"
            else -> "https://www.meta.ai/"
        }
        val fallbackUrl = targetUrlAfter?.takeUnless { isBlockedAuthWaterfallUrl(it) } ?: safeDefaultUrl
        onLog("Refreshing Meta login session ($fallbackUrl)...", false)
        if (targetUrlAfter == null || isMetaAccountChooserPage()) {
            wipeSessionAndCookies(loadStandbyAfterWipe = false, forceCookieWipe = multiProfileActive || allowSharedCookieWipe())
        }
        navigateAndWait(fallbackUrl, 25L)
    }

    private suspend fun classifyReloginState(): JSONObject? {
        if (lastMainFrameHttpStatus == 403) {
            throw AccessDeniedResetException("HTTP 403 Access Denied")
        }
        if (lastMainFrameHttpStatus == 429) {
            throw IllegalStateException("Rate limit detected (http 429)")
        }
        val extSolved = isExtensionRecaptchaSolved()
        return evalJsJson(
            """
            (function() {
              var u = (window.location.href || '').toLowerCase();
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var isChromeErr = u.startsWith('chrome-error://') ||
                body.includes('webpage not available') ||
                body.includes("this site can't be reached") ||
                body.includes('net::err_') ||
                body.includes('err_internet_disconnected') ||
                body.includes('err_name_not_resolved') ||
                body.includes('err_connection_timed_out') ||
                body.includes('err_connection_reset') ||
                body.includes('err_connection_closed') ||
                body.includes('err_ssl_protocol_error');
              var isBlank = !u.startsWith('https://localhost/') && u !== 'about:blank' &&
                document.readyState === 'complete' && body.trim().length === 0 &&
                !document.querySelector('button, input, a, textarea, [role="button"]');
              if (isChromeErr || isBlank) {
                return JSON.stringify({ isChromeErr: isChromeErr, isBlank: isBlank, url: u });
              }

              var denied = ['you are not allowed to access this page at this time', 'not allowed to access this page', "you don't have permission to access", 'you do not have permission to access', 'access denied', 'error 403', '403 forbidden', 'request blocked', 'edgesuite'];
              for (var di = 0; di < denied.length; di++) {
                if (body.includes(denied[di]) && (di < 4 || body.length < 480 || body.includes('reference #'))) {
                  return JSON.stringify({ accessDenied: true, deniedReason: denied[di] });
                }
              }
              var locked = ['your account has been disabled', 'we suspended your account', 'your account has been suspended', 'account has been locked', 'temporarily locked'];
              for (var li = 0; li < locked.length; li++) {
                if (body.includes(locked[li])) {
                  return JSON.stringify({ accessDenied: true, deniedReason: locked[li] });
                }
              }

              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 8 && r.height > 8;
              };

              var queryDeep = function(sel) {
                var out = [];
                var visit = function(root) {
                  if (!root || typeof root.querySelectorAll !== 'function') return;
                  try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                  var all = root.querySelectorAll('*');
                  var cap = Math.min(all.length, 320);
                  for (var i = 0; i < cap; i++) {
                    if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                    if (all[i] && all[i].tagName === 'IFRAME') {
                      try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                    }
                  }
                };
                visit(document);
                return out;
              };

              var btns = queryDeep('a, button, [role="button"], input[type="submit"], input[type="button"], [tabindex="0"]').filter(isVis);
              var btnTexts = btns.map(function(b) {
                return (b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
              });
              var hasBtnExact = function(arr) {
                return btnTexts.some(function(t) { return arr.indexOf(t) >= 0; });
              };

              var inputs = queryDeep('input:not([type="hidden"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"]):not([type="search"]):not([type="file"])')
                .filter(function(el) { return isVis(el) && !el.disabled && !el.readOnly; });
              var hasPasswordInput = inputs.some(function(el) { return (el.type || '').toLowerCase() === 'password'; });
              var isOtpEl = function(el) {
                var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                var im = (el.getAttribute('inputmode') || '').toLowerCase();
                var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                return ac === 'one-time-code' || el.maxLength === 1 || el.maxLength === 6 || im === 'numeric' ||
                  meta.includes('code') || meta.includes('otp') || meta.includes('digit');
              };
              var hasOtpInput = inputs.some(isOtpEl);
              var isChatOrSearchEl = function(el) {
                var role = (el.getAttribute('role') || '').toLowerCase();
                var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                if (role === 'searchbox' || role === 'combobox') return true;
                return meta.includes('ask') || meta.includes('anything') || meta.includes('message') ||
                  meta.includes('prompt') || meta.includes('chat') || meta.includes('search') || meta.includes('imagine');
              };
              var isAuthEmailEl = function(el) {
                if ((el.type || '').toLowerCase() === 'password' || isOtpEl(el) || isChatOrSearchEl(el)) return false;
                var tp = (el.type || '').toLowerCase();
                var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                var im = (el.getAttribute('inputmode') || '').toLowerCase();
                var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                if (tp === 'email' || ac === 'email' || ac === 'username' || im === 'email' ||
                    meta.includes('email') || meta.includes('mobile') || meta.includes('phone')) return true;
                return u.includes('auth.meta.com') || u.includes('/login');
              };
              var hasEmailInput = inputs.some(isAuthEmailEl);
              var hasFileInput = queryDeep('input[type="file"]').length > 0;

              var hasUploadBox = Array.from(document.querySelectorAll('button, [role="button"], label, a, div, span')).some(function(el) {
                if (!isVis(el)) return false;
                var t = (el.innerText || el.textContent || el.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                if (!t || t.length > 60) return false;
                return t === 'upload image' || t === 'upload photo' || t === 'choose image' || t === 'choose photo' ||
                  t === 'select image' || t === 'select photo';
              });
              var hasSelfieText = body.includes('upload verification selfie') || body.includes('upload a selfie') ||
                body.includes('verification selfie') || body.includes('upload your selfie') ||
                body.includes('take a selfie') || body.includes('upload an image of yourself') ||
                body.includes('upload photo') || body.includes('upload your photo') ||
                body.includes('people in the shot') || body.includes('no other people in the shot') ||
                body.includes('add a photo of yourself') || body.includes('photo of yourself') ||
                body.includes('make sure there are no other people') || body.includes('clear photo of your face');
              var hasPreviewImg = queryDeep('img[src^="blob:"], img[src^="data:"]').some(function(img) {
                var r = img.getBoundingClientRect();
                return isVis(img) && r && r.width >= 90 && r.height >= 90;
              });
              var isMetaAiChatUi = u.includes('meta.ai') && !u.includes('auth.meta.com') && !u.includes('checkpoint') &&
                (body.includes('where should we start') || body.includes('what should we start') || body.includes('where do we start') || body.includes('what do we start') || body.includes('what can i do for you') ||
                  body.includes('ask meta ai') || body.includes('message meta ai') ||
                  (body.includes('discover') && (body.includes('ask anything') || body.includes('take action'))) ||
                  (body.includes('create images') && body.includes('learn and grow')));
              var isTerminalThanks = body.includes('thanks for submitting') || body.includes("we're reviewing") || body.includes("you're all set");
              var isMetaDomain = u.includes('meta.com') || u.includes('meta.ai') || u.includes('muse.ai') || u.includes('checkpoint');
              var isSelfie = !(isMetaAiChatUi && !hasSelfieText) &&
                isMetaDomain && !(isTerminalThanks && !hasUploadBox && !hasFileInput) &&
                (hasSelfieText || hasUploadBox || (u.includes('checkpoint') && hasPreviewImg) || (hasFileInput && (body.includes('selfie') || body.includes('upload') || body.includes('photo') || body.includes('continue'))));

              var isPostSelfieDone = isTerminalThanks &&
                (hasBtnExact(['back to meta ai', 'continue to meta ai', 'done', 'ok']));

              $JS_IS_IN_VIEWPORT_FRAME
              $JS_HAS_SOLVED_CAPTCHA_TOKEN
              var extSolvedCaptcha = ${if (extSolved) "true" else "false"};
              var extChallengeActive = ${if (isExtensionRecaptchaChallengeVisible()) "true" else "false"};
              hasSolvedCaptchaToken = hasSolvedCaptchaToken || extSolvedCaptcha;
              var iframes = queryDeep('iframe').filter(isCaptchaFrameInViewport);
              var hasLargeCaptchaFrame = iframes.some(function(fr) {
                var r = fr.getBoundingClientRect();
                var meta = ((fr.src || '') + ' ' + (fr.title || '') + ' ' + (fr.getAttribute('aria-label') || '')).toLowerCase();
                var isCap = meta.includes('captcha') || meta.includes('recaptcha') || meta.includes('hcaptcha') ||
                  meta.includes('turnstile') || meta.includes('arkose') || meta.includes('funcaptcha') ||
                  meta.includes('bframe') || meta.includes('challenge') || meta.includes('cf-chl');
                return isCap && r.width >= 150 && r.height >= 165;
              });
              var hasImageGrid = queryDeep('table.rc-imageselect-table, [class*="imageselect" i], [class*="captcha-grid" i], [id*="captcha" i] img, [class*="captcha" i] canvas, [id*="cf-chl" i]').some(isVis) ||
                queryDeep('canvas').some(function(c) {
                  var r = c.getBoundingClientRect();
                  return isVis(c) && r.width >= 120 && r.height >= 100 && (u.includes('checkpoint') || u.includes('captcha') || body.includes('human') || body.includes('puzzle'));
                });
              var challengePhrases = ['select all images', 'select all squares', 'click verify once there are none left', 'type the characters', 'enter the characters you see', 'solve this puzzle', 'visual challenge', 'audio challenge', 'pick the image'];
              var hasChallengeText = challengePhrases.some(function(p) { return body.includes(p); });
              var isCaptchaActive = hasLargeCaptchaFrame || hasImageGrid || hasChallengeText || (extChallengeActive && !hasSolvedCaptchaToken);

              var hasCheckboxAnchor = !isCaptchaActive && !hasSolvedCaptchaToken && (
                queryDeep('input[type="checkbox"]:not(:checked), [role="checkbox"][aria-checked="false"], .recaptcha-checkbox-border').some(isVis) ||
                iframes.some(function(fr) {
                  var r = fr.getBoundingClientRect();
                  var meta = ((fr.src || '') + ' ' + (fr.title || '') + ' ' + (fr.getAttribute('aria-label') || '')).toLowerCase();
                  return r.width >= 160 && r.height >= 38 && r.height <= 155 &&
                    (meta.includes('recaptcha') || meta.includes('turnstile') || meta.includes('hcaptcha') || meta.includes('captcha') || meta.includes('challenge') || meta.includes('verify') || u.includes('checkpoint') || body.includes('human'));
                })
              );

              var hasHumanText = body.includes("confirm that you're human") || body.includes("confirm you're human") ||
                body.includes('confirm that you are human') || body.includes('confirm you are human') || body.includes('confirm human') ||
                body.includes("verify you're human") || body.includes('verify you are human') || body.includes('human verification');
              var hasHumanBtn = btns.some(function(b) {
                if (b.disabled || b.getAttribute('aria-disabled') === 'true') return false;
                var br = b.getBoundingClientRect();
                if (!br || br.width < 30 || br.height < 20 || br.height > 125) return false;
                var t = (b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                return t === 'continue' || t === 'confirm' || t === 'confirm human' || t === 'verify' || t === 'next' || t === 'start';
              });
              var isConfirmHuman = !isCaptchaActive && hasHumanText && hasHumanBtn && (hasSolvedCaptchaToken || !hasCheckboxAnchor);

              var hasMuseWaitlist = body.includes('join waitlist') || body.includes('join the waitlist') ||
                body.includes('join wait list') || body.includes("you're on the waitlist") ||
                body.includes('on the waitlist') || body.includes('joined the waitlist') ||
                body.includes("isn't available in your country");
              var hasCookieBanner = hasBtnExact(['decline optional cookies', 'only allow essential cookies', 'allow all cookies']);
              var hasSaveInfo = body.includes('save your login info') || (body.includes('save info') && hasBtnExact(['save', 'not now'])) || body.includes('save login');
              var hasAnotherBtn = btnTexts.some(function(t) {
                return t.includes('another profile') || t.includes('another account') || t.includes('switch profile') || t.includes('switch account');
              });
              var hasContBtn = btnTexts.some(function(t) { return t === 'continue' || t.startsWith('continue as '); });
              var isMuseMetaCard = u.includes('muse.ai') && !hasMuseWaitlist && !hasPasswordInput && !hasEmailInput && !hasOtpInput &&
                (body.includes('sign up with your meta account') ||
                 body.includes('log in with your meta account') ||
                 body.includes('1 profile will have access to muse') ||
                 (body.includes('gets it done for you') && body.includes('sign up')) ||
                 (body.includes('meta account') && body.includes('muse')));
              var hasMuseSignUpBtn = isMuseMetaCard && (
                btns.some(function(b) {
                  if (b.disabled || b.getAttribute('aria-disabled') === 'true') return false;
                  var t = (b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                  if (t.includes('another account') || t.includes('learn more') || t.includes('privacy') || t.includes('terms')) return false;
                  return t === 'sign up' || (t.indexOf('sign up') === 0 && !t.includes('meta account')) || t === 'continue';
                }) ||
                queryDeep('div, span, p, strong').some(function(el) {
                  if (!isVis(el)) return false;
                  var t = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                  return t === 'sign up';
                })
              );
              var isChooser = !isMuseMetaCard && (u.includes('auth.meta.com') || u.includes('meta.com') || u.includes('meta.ai')) && !hasPasswordInput && !hasEmailInput && !hasOtpInput &&
                (body.includes('log in with your meta account') ||
                  body.includes('choose an account') ||
                  body.includes('log in to another account') ||
                  body.includes('log into another account') ||
                  body.includes('use another account') ||
                  body.includes('use another profile') ||
                  body.includes('switch profile') ||
                  body.includes('switch account') ||
                  body.includes('continue with another account') ||
                  hasAnotherBtn ||
                  (hasContBtn && btnTexts.some(function(t) { return t.includes('another') || t.includes('create new account'); })));
              var hasContinueAs = !isChooser && body.includes('continue as ');
              var hasEnterPwdInstead = !hasPasswordInput && !isMetaAiChatUi && !isMuseMetaCard && (
                body.includes('enter password instead') ||
                body.includes('use password instead') ||
                body.includes('log in with password') ||
                body.includes('sign in with password') ||
                body.includes('log in using password') ||
                body.includes('use your password') ||
                (hasOtpInput && body.includes('use password')) ||
                btnTexts.some(function(t) {
                  return t === 'use password' || t === 'enter password' || t === 'password' ||
                    t.includes('password instead') || t.includes('with password') || t.includes('using password') || t.includes('use your password');
                })
              );
              var hasMobileOrEmail = !isMuseMetaCard && (body.includes('use mobile number or email') || body.includes('use phone number or email') || body.includes('use phone or email') || body.includes('use email address') || body.includes('continue with email'));
              var isMetaAiUnauth = u.includes('meta.ai') && !u.includes('auth.meta.com') && hasBtnExact(['log in', 'login', 'sign in', 'log in or sign up']);

              var hasOtpOrLoginBlocker = [
                'confirm your account', 'enter your code', 'enter confirmation code', 'check your email', 'we sent a code',
                'log in or create an account', 'use mobile number or email', 'log in with your meta account',
                'upload verification selfie', 'upload a selfie', 'take a selfie',
                "confirm that you're human", "confirm you're human", 'edit mobile number'
              ].some(function(p) { return body.includes(p); });

              var isMetaHost = u.includes('meta.com') || u.includes('meta.ai') || u.includes('facebook.com');
              var hasQuestBrand = body.includes('meta quest') ||
                !!document.querySelector('[aria-label*="meta quest" i], [alt*="meta quest" i], [title*="meta quest" i]');
              var hasLogOutAction = hasBtnExact(['log out', 'logout', 'sign out']) || body.includes('log out');
              var isQuest = isMetaHost && hasLogOutAction && (hasQuestBrand || body.includes('language')) &&
                !isSelfie && !isConfirmHuman && !isCaptchaActive && !hasPasswordInput && !hasOtpInput &&
                !hasEmailInput && !isChooser && !hasSaveInfo && !hasContinueAs && !hasEnterPwdInstead &&
                !hasMobileOrEmail && !hasOtpOrLoginBlocker;

              var isAccountsCenter = u.includes('accountscenter.meta.com') && !u.includes('auth.meta.com') && !isSelfie && !isConfirmHuman && !isCaptchaActive && !hasPasswordInput;
              var hasChatUi = queryDeep('textarea, [contenteditable="true"], [role="textbox"]').some(isVis) ||
                body.includes('ask meta ai') || body.includes('message meta ai') || body.includes('ask anything') ||
                body.includes('where should we start') || body.includes('what should we start') || body.includes('where do we start') || body.includes('what do we start') || body.includes('what can i do for you') ||
                body.includes('take action') || body.includes('connect your apps to meta ai') ||
                body.includes('create images') || body.includes('learn and grow') || body.includes('analyze this') ||
                body.includes('new chat') || (body.includes('discover') && (body.includes('ask anything') || body.includes('take action')));
              var isMetaAiLoggedIn = u.includes('meta.ai') && !u.includes('auth.meta.com') && !isMetaAiUnauth &&
                !isSelfie && !isConfirmHuman && !isCaptchaActive && !hasPasswordInput && !hasOtpInput && !hasEmailInput &&
                !hasSaveInfo && !hasContinueAs && !hasMobileOrEmail && !hasEnterPwdInstead && !hasOtpOrLoginBlocker && hasChatUi;

              var limits = ['too many requests', "you're temporarily blocked", 'temporarily blocked', 'temporarily restricted', 'rate limit', 'http 429', 'action blocked', 'try again later'];
              var rateReason = '';
              for (var li = 0; li < limits.length; li++) {
                if (body.includes(limits[li])) { rateReason = limits[li]; break; }
              }

              var hasMuseLoggedUi = hasMuseWaitlist || body.includes('my library') || body.includes('upload video') || body.includes('accounts center');
              var isMuseReady = u.includes('muse.ai') && !isMuseMetaCard && !isSelfie && !isPostSelfieDone && !isConfirmHuman &&
                !isCaptchaActive && !hasCheckboxAnchor && !hasPasswordInput && !hasOtpInput && !hasEmailInput &&
                !hasEnterPwdInstead && !hasMobileOrEmail && !isChooser && hasMuseLoggedUi;
              var onlyChromeBtns = btns.length === 0 || btns.every(function(b) {
                var t = (b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                return t === '' || t === 'menu' || t === 'open menu' || t === 'navigation' || t === 'close';
              });
              var hasSkeletonUi = !!document.querySelector('[class*="skeleton" i], [class*="shimmer" i], [data-visualcompletion="loading-state"], [role="progressbar"], [aria-busy="true"]');
              var bodyTrimmed = body.trim();
              var isMinimalAuthChrome = bodyTrimmed === '' || (bodyTrimmed.length <= 64 && (
                bodyTrimmed === 'redirecting...' || bodyTrimmed === 'redirecting' ||
                bodyTrimmed.indexOf('redirecting...') === 0 || bodyTrimmed === 'loading...' ||
                bodyTrimmed === 'loading' || bodyTrimmed === 'please wait...' ||
                bodyTrimmed === 'menu' || bodyTrimmed === 'open menu' || bodyTrimmed === 'navigation' ||
                hasSkeletonUi
              ));
              var isRedirecting = (u.includes('auth.meta.com') || u.includes('checkpoint')) &&
                !isChromeErr && !hasPasswordInput && !hasEmailInput && !hasOtpInput &&
                !isSelfie && !isPostSelfieDone && !hasHumanText && !isConfirmHuman && !isCaptchaActive &&
                !hasCheckboxAnchor && !isChooser && !hasSaveInfo && !hasContinueAs &&
                !hasEnterPwdInstead && !hasMobileOrEmail && !isQuest &&
                (isMinimalAuthChrome || (hasSkeletonUi && onlyChromeBtns && inputs.length === 0 && iframes.length === 0));

              return JSON.stringify({
                isChromeErr: false,
                isBlank: false,
                accessDenied: false,
                rateReason: rateReason,
                url: u,
                isQuest: isQuest,
                isAccountsCenter: isAccountsCenter,
                isMetaAiLoggedIn: isMetaAiLoggedIn,
                isMuseReady: isMuseReady,
                hasMuseWaitlist: hasMuseWaitlist,
                isMuseMetaSignUpCard: isMuseMetaCard,
                hasMuseSignUpBtn: hasMuseSignUpBtn,
                isRedirecting: isRedirecting,
                isSelfie: isSelfie,
                isPostSelfieDone: isPostSelfieDone,
                isConfirmHuman: isConfirmHuman,
                hasSolvedCaptcha: hasSolvedCaptchaToken,
                hasHumanText: hasHumanText,
                hasHumanBtn: hasHumanBtn,
                isCaptchaActive: isCaptchaActive,
                extChallengeActive: extChallengeActive,
                hasCheckboxAnchor: hasCheckboxAnchor,
                hasCookieBanner: hasCookieBanner,
                hasSaveInfo: hasSaveInfo,
                hasContinueAs: hasContinueAs,
                isMetaAiUnauth: isMetaAiUnauth,
                isChooser: isChooser,
                hasPasswordInput: hasPasswordInput,
                hasEnterPwdInstead: hasEnterPwdInstead,
                hasEmailInput: hasEmailInput,
                hasMobileOrEmail: hasMobileOrEmail,
                hasOtpInput: hasOtpInput
              });
            })();
            """.trimIndent()
        )
    }

    private suspend fun navigateAccountsCenterUiPath(
        targetUrl: String,
        onLog: (String, Boolean) -> Unit
    ) {
        val wantTwoFactor = targetUrl.contains("two_factor", ignoreCase = true)
        val wantContactPoints = targetUrl.contains("contact_points", ignoreCase = true)
        val uiDeadline = System.currentTimeMillis() + 10_000L + (deviceRamProfile.shimmerWaitMs / 2)
        var clickedLoginSecurity = false
        var clickedSubSection = false

        while (System.currentTimeMillis() < uiDeadline) {
            checkNotStopped()
            val cur = getWebViewUrl().lowercase()
            if (cur.contains("auth.meta.com") || cur.contains("checkpoint")) return
            if (wantTwoFactor && cur.contains("two_factor")) return
            if (wantContactPoints && cur.contains("contact_points")) return

            val navRes = evalJsJson(
                """
                (function() {
                  $JS_SCROLL_IF_NEEDED
                  var wantTwoFa = ${if (wantTwoFactor) "true" else "false"};
                  var wantContact = ${if (wantContactPoints) "true" else "false"};
                  var isVis = function(el) {
                    if (!el || !el.isConnected) return false;
                    if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                    var cur = el;
                    while (cur && cur.nodeType === 1) {
                      var st = window.getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden' || st.visibility === 'collapse' || parseFloat(st.opacity || '1') <= 0.04) return false;
                      cur = cur.parentElement;
                    }
                    var r = el.getBoundingClientRect();
                    return r && r.width >= 16 && r.height >= 16;
                  };
                  var isEnabled = function(el) {
                    if (!el || el.disabled || (el.hasAttribute && el.hasAttribute('disabled')) || el.getAttribute('aria-disabled') === 'true') return false;
                    if (el.closest && el.closest('[aria-disabled="true"], [disabled], [inert], [aria-busy="true"]')) return false;
                    var st = window.getComputedStyle(el);
                    return !st || (st.pointerEvents !== 'none' && parseFloat(st.opacity || '1') > 0.04);
                  };
                  var isOnTop = function(el) {
                    var r = el.getBoundingClientRect();
                    var cx = r.left + r.width / 2;
                    var cy = r.top + r.height / 2;
                    if (cx <= 1 || cy <= 1 || cx >= window.innerWidth - 1 || cy >= window.innerHeight - 1) return false;
                    var topEl = document.elementFromPoint(cx, cy);
                    return !topEl || el === topEl || el.contains(topEl) || topEl.contains(el);
                  };
                  var norm = function(el) {
                    return (el.innerText || el.textContent || el.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                  };
                  var body = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
                  if (wantTwoFa && (body.includes('get started') || body.includes('add additional method') || body.includes('authentication app') || body.includes('text message (sms)'))) {
                    return JSON.stringify({ stage: 'already_target' });
                  }
                  if (wantContact && (body.includes('add new contact') || body.includes('add a new contact') || body.includes('add mobile number'))) {
                    return JSON.stringify({ stage: 'already_target' });
                  }
                  if (document.querySelector('[role="progressbar"], [aria-busy="true"], [class*="shimmer" i], [class*="skeleton" i]')) {
                    return JSON.stringify({ stage: 'loading' });
                  }
                  var clickables = Array.from(document.querySelectorAll('a, button, [role="button"], [role="link"], [role="listitem"], [tabindex="0"], div, span'))
                    .filter(function(el) { return isVis(el) && isEnabled(el); });
                  var pickExact = function(needles) {
                    var matches = clickables.filter(function(el) {
                      var t = norm(el);
                      var r = el.getBoundingClientRect();
                      if (!t || t.length > 90 || r.height > 140) return false;
                      return needles.some(function(nd) { return t === nd || t.startsWith(nd + ' '); });
                    }).sort(function(a, b) {
                      var atop = isOnTop(a) ? 0 : 1;
                      var btop = isOnTop(b) ? 0 : 1;
                      if (atop !== btop) return atop - btop;
                      var ra = a.getBoundingClientRect();
                      var rb = b.getBoundingClientRect();
                      return (ra.width * ra.height) - (rb.width * rb.height);
                    });
                    return matches[0] || null;
                  };
                  var fireClick = function(el, stage) {
                    scrollIfOffscreen(el);
                    if (!isVis(el) || !isEnabled(el) || !isOnTop(el)) return JSON.stringify({ stage: 'occluded' });
                    var r = el.getBoundingClientRect();
                    var vv = window.visualViewport;
                    var ox = vv ? (vv.offsetLeft || 0) : 0;
                    var oy = vv ? (vv.offsetTop || 0) : 0;
                    var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                    var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                    var cx = r.left + r.width / 2;
                    var cy = r.top + r.height / 2;
                    var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
                    try { el.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                    try { el.dispatchEvent(new MouseEvent('mousedown', opts)); } catch(e) {}
                    try { el.dispatchEvent(new MouseEvent('mouseup', opts)); } catch(e) {}
                    try { el.click(); } catch(e) {}
                    return JSON.stringify({ stage: stage, cx: cx - ox, cy: cy - oy, iw: iw, ih: ih });
                  };

                  if (wantTwoFa) {
                    var twoFaRow = pickExact(['two-factor authentication', 'two factor authentication']);
                    if (twoFaRow) return fireClick(twoFaRow, 'two_factor_row');
                    var loginSecRow = pickExact(['login and security', 'password and security']);
                    if (loginSecRow) return fireClick(loginSecRow, 'login_and_security');
                  }
                  if (wantContact) {
                    var contactRow = pickExact(['contact info', 'contact information', 'personal details']);
                    if (contactRow) return fireClick(contactRow, 'contact_or_personal');
                  }
                  return JSON.stringify({ stage: 'none' });
                })();
                """.trimIndent()
            )
            when (navRes?.optString("stage")) {
                "already_target" -> return
                "loading", "occluded" -> waitTick(240L)
                "login_and_security" -> {
                    if (!clickedLoginSecurity) {
                        clickedLoginSecurity = true
                        onLog("Meta Account: tapped Login and security...", false)
                    }
                    waitTick(520L)
                    if (waitForElement(listOf("Two-factor authentication", "Change password", "Saved login"), 320L) == null) {
                        tapWebViewVerifiedTarget(navRes)
                        waitTick(520L)
                    }
                }
                "two_factor_row", "contact_or_personal" -> {
                    if (!clickedSubSection) {
                        clickedSubSection = true
                        onLog("Accounts Center: tapped target security/contact section...", false)
                    }
                    waitTick(550L)
                    val curAfter = getWebViewUrl().lowercase()
                    if (!curAfter.contains("two_factor") && !curAfter.contains("contact_points")) {
                        tapWebViewVerifiedTarget(navRes)
                        waitTick(550L)
                    }
                }
                else -> break
            }
        }
    }

    private suspend fun forceNavigateToAccountsCenterUrl(
        targetUrl: String,
        onLog: ((String, Boolean) -> Unit)? = null
    ) {
        currentCycleWaitlistHandled = true
        allowAccountsCenterOAuthUntilMs = System.currentTimeMillis() + 15_000L
        postWaitlistWaterfallBlockCount = 0
        withContext(Dispatchers.Main) {
            runCatching { activeCookieManager().flush() }
            val wv = webView
            if (isUsableWebView(wv) && wv != null) {
                runCatching {
                    wv.evaluateJavascript("try{window.onbeforeunload=null;window.onunload=null;}catch(e){}", null)
                }
            }
        }
        navigateAndWait(targetUrl, 0L)
        val curAfter = getWebViewUrl().lowercase()
        if (curAfter.contains("muse.ai") || isBlockedAuthWaterfallUrl(curAfter)) {
            withContext(Dispatchers.Main) {
                val wv = webView
                if (isUsableWebView(wv) && wv != null) {
                    val quotedTarget = JSONObject.quote(targetUrl)
                    runCatching {
                        wv.evaluateJavascript(
                            "try{window.onbeforeunload=null;window.onunload=null;}catch(e){}" +
                                "try{window.top.location.replace($quotedTarget);}catch(e){try{window.location.assign($quotedTarget);}catch(_){}}",
                            null
                        )
                    }
                }
            }
            navigateAndWait(targetUrl, 0L)
        }
    }

    private suspend fun navigateWaitlistToAccountsCenter2FaSequence(
        onLog: (String, Boolean) -> Unit
    ) {
        currentCycleWaitlistHandled = true
        if (currentAutomationStep !in POST_WAITLIST_ACCOUNTS_CENTER_STEPS) {
            currentAutomationStep = AutomationStep.OPEN_2FA_URL
        }
        allowAccountsCenterOAuthUntilMs = System.currentTimeMillis() + 15_000L
        postWaitlistWaterfallBlockCount = 0
        val cur0 = getWebViewUrl().lowercase()
        if (cur0.contains("accountscenter.meta.com") && cur0.contains("two_factor")) return

        // Open https://accountscenter.meta.com/password_and_security/two_factor immediately with 0ms pre-delay (never click Join waitlist)
        onLog("Waitlist detected — opening $ACCOUNTS_CENTER_TWO_FACTOR_URL immediately...", false)
        forceNavigateToAccountsCenterUrl(ACCOUNTS_CENTER_TWO_FACTOR_URL, onLog)

        val afterDirect = getWebViewUrl().lowercase()
        if (afterDirect.contains("accountscenter.meta.com") && afterDirect.contains("two_factor")) return
        if (afterDirect.contains("checkpoint") && !isBlockedAuthWaterfallUrl(afterDirect)) return

        if (afterDirect.contains("muse.ai") || isWaitlistVisible() || isBlockedAuthWaterfallUrl(afterDirect)) {
            onLog("Retrying direct redirect to $ACCOUNTS_CENTER_TWO_FACTOR_URL...", false)
            forceNavigateToAccountsCenterUrl(ACCOUNTS_CENTER_TWO_FACTOR_URL, onLog)
            val afterSecond = getWebViewUrl().lowercase()
            if (afterSecond.contains("accountscenter.meta.com") && afterSecond.contains("two_factor")) return
            if (afterSecond.contains("auth.meta.com") || afterSecond.contains("checkpoint")) return
        }

        val curAfter = getWebViewUrl().lowercase()
        if (curAfter.contains("accountscenter.meta.com") && !curAfter.contains("two_factor")) {
            forceNavigateToAccountsCenterUrl(ACCOUNTS_CENTER_TWO_FACTOR_URL, onLog)
            val afterRetry = getWebViewUrl().lowercase()
            if (afterRetry.contains("accountscenter.meta.com") && !afterRetry.contains("two_factor")) {
                navigateAccountsCenterUiPath(ACCOUNTS_CENTER_TWO_FACTOR_URL, onLog)
            }
        }
    }

    private suspend fun openAccountsCenterFromMetaQuestIfNeeded(
        targetUrl: String,
        onLog: (String, Boolean) -> Unit
    ) {
        allowAccountsCenterOAuthUntilMs = System.currentTimeMillis() + 15_000L
        withContext(Dispatchers.Main) {
            runCatching { activeCookieManager().flush() }
        }
        val initialUrl = getWebViewUrl().lowercase()
        val tryMuseMenuOrPageAccountsCenter = suspend {
            // Fallback Muse AI menu flow: 3-dot (...) -> General -> Meta Account
            val menuDeadline = System.currentTimeMillis() + 9_500L
            var tappedThreeDots = false
            var tappedGeneral = false
            var tappedMetaAccount = false
            while (System.currentTimeMillis() < menuDeadline) {
                checkNotStopped()
                val uNow = getWebViewUrl().lowercase()
                if (uNow.contains("accountscenter.meta.com") || uNow.contains("auth.meta.com") || uNow.contains("checkpoint")) {
                    break
                }
                val stepAction = evalJsJson(
                    """
                    (function() {
                      $JS_SCROLL_IF_NEEDED
                      var isVis = function(el) {
                        if (!el || !el.isConnected) return false;
                        if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                        var cur = el;
                        while (cur && cur.nodeType === 1) {
                          var st = window.getComputedStyle(cur);
                          if (st.display === 'none' || st.visibility === 'hidden' || st.visibility === 'collapse' || parseFloat(st.opacity || '1') <= 0.04) return false;
                          cur = cur.parentElement;
                        }
                        var r = el.getBoundingClientRect();
                        return r && r.width > 12 && r.height > 12;
                      };
                      var isEnabled = function(el) {
                        if (!el || el.disabled || (el.hasAttribute && el.hasAttribute('disabled')) || el.getAttribute('aria-disabled') === 'true') return false;
                        if (el.closest && el.closest('[aria-disabled="true"], [disabled], [inert], [aria-busy="true"]')) return false;
                        var st = window.getComputedStyle(el);
                        return !st || (st.pointerEvents !== 'none' && parseFloat(st.opacity || '1') > 0.04);
                      };
                      var isOnTop = function(el) {
                        var r = el.getBoundingClientRect();
                        var cx = r.left + r.width / 2;
                        var cy = r.top + r.height / 2;
                        if (cx <= 1 || cy <= 1 || cx >= window.innerWidth - 1 || cy >= window.innerHeight - 1) return false;
                        var topEl = document.elementFromPoint(cx, cy);
                        return !topEl || el === topEl || el.contains(topEl) || topEl.contains(el);
                      };
                      var norm = function(el) {
                        return (el.innerText || el.textContent || el.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                      };
                      var pack = function(el, stage) {
                        scrollIfOffscreen(el);
                        if (!isVis(el) || !isEnabled(el) || !isOnTop(el)) {
                          return JSON.stringify({ stage: 'not_ready', wanted: stage });
                        }
                        var r = el.getBoundingClientRect();
                        var vv = window.visualViewport;
                        var ox = vv ? (vv.offsetLeft || 0) : 0;
                        var oy = vv ? (vv.offsetTop || 0) : 0;
                        var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                        var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                        var cx = r.left + r.width / 2;
                        var cy = r.top + r.height / 2;
                        var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
                        try { el.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                        try { el.dispatchEvent(new MouseEvent('mousedown', opts)); } catch(e) {}
                        try { el.dispatchEvent(new MouseEvent('mouseup', opts)); } catch(e) {}
                        try { el.click(); } catch(e) {}
                        return JSON.stringify({ stage: stage, cx: cx - ox, cy: cy - oy, iw: iw, ih: ih });
                      };
                      var clickables = Array.from(document.querySelectorAll('a, button, [role="button"], [role="menuitem"], [tabindex="0"], div, span'))
                        .filter(function(el) { return isVis(el) && isEnabled(el); });

                      var metaAcCands = clickables.filter(function(el) {
                        var t = norm(el);
                        var h = (el.getAttribute('href') || '').toLowerCase();
                        if (!t || t.length > 110) return false;
                        if (t.includes('log in with your meta')) return false;
                        return h.includes('accountscenter.meta.com') ||
                          t === 'meta account' ||
                          t.startsWith('meta account ') ||
                          t.includes('password, security, personal details') ||
                          t === 'accounts center' ||
                          t === 'account center' ||
                          t === 'manage meta account';
                      }).sort(function(a, b) {
                        var atop = isOnTop(a) ? 0 : 1;
                        var btop = isOnTop(b) ? 0 : 1;
                        if (atop !== btop) return atop - btop;
                        var ra = a.getBoundingClientRect();
                        var rb = b.getBoundingClientRect();
                        return (ra.width * ra.height) - (rb.width * rb.height);
                      });
                      if (metaAcCands.length > 0) {
                        return pack(metaAcCands[0], 'meta_account');
                      }

                      var bodyLower = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
                      var hasShimmer = !!document.querySelector('[class*="shimmer" i], [class*="skeleton" i], [data-visualcompletion="loading-state"], [aria-busy="true"]');
                      if ((bodyLower.includes('general') && bodyLower.includes('password, security, personal details') && !bodyLower.includes('meta account')) ||
                          (hasShimmer && bodyLower.includes('general'))) {
                        return JSON.stringify({ stage: 'waiting_meta_shimmer' });
                      }

                      var generalCands = clickables.filter(function(el) {
                        var t = norm(el);
                        var r = el.getBoundingClientRect();
                        return r && r.height >= 24 && r.height <= 120 && (t === 'general' || t === 'general >');
                      }).sort(function(a, b) {
                        var atop = isOnTop(a) ? 0 : 1;
                        var btop = isOnTop(b) ? 0 : 1;
                        if (atop !== btop) return atop - btop;
                        var ra = a.getBoundingClientRect();
                        var rb = b.getBoundingClientRect();
                        var ca = (a.tagName === 'BUTTON' || a.tagName === 'A' || a.getAttribute('role') === 'button') ? 0 : 1;
                        var cb = (b.tagName === 'BUTTON' || b.tagName === 'A' || b.getAttribute('role') === 'button') ? 0 : 1;
                        if (ca !== cb) return ca - cb;
                        return (ra.width * ra.height) - (rb.width * rb.height);
                      });
                      if (generalCands.length > 0) {
                        return pack(generalCands[0], 'general');
                      }

                      var dotsOrMenu = Array.from(document.querySelectorAll('button, [role="button"], a'))
                        .filter(function(el) { return isVis(el) && isEnabled(el) && isOnTop(el); })
                        .find(function(el) {
                          var t = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
                          var al = ((el.getAttribute('aria-label') || '') + ' ' + (el.title || '')).toLowerCase();
                          var r = el.getBoundingClientRect();
                          var isDotsText = t === '...' || t === '•••' || t === '⋯';
                          var isTopRightBtn = r.left >= window.innerWidth * 0.60 && r.top <= window.innerHeight * 0.30 &&
                            r.width >= 24 && r.width <= 104 && r.height >= 24 && r.height <= 104 &&
                            (!!el.querySelector('svg') || isDotsText);
                          var isTopLeftMenu = !!el.querySelector('svg') && r.left < window.innerWidth * 0.25 && r.top < window.innerHeight * 0.25;
                          return isDotsText || al.includes('more') || al.includes('menu') || al.includes('settings') || al.includes('options') || al.includes('navigation') || al.includes('account') || isTopRightBtn || isTopLeftMenu;
                        });
                      if (dotsOrMenu) {
                        return pack(dotsOrMenu, 'three_dots');
                      }
                      return JSON.stringify({ stage: 'none' });
                    })();
                    """.trimIndent()
                )
                when (stepAction?.optString("stage")) {
                    "meta_account" -> {
                        if (!tappedMetaAccount) {
                            tappedMetaAccount = true
                            onLog("Muse menu: tapped Meta Account -> opening Accounts Center...", false)
                        }
                        val navWaitEnd = System.currentTimeMillis() + 1_800L
                        var leftMuse = false
                        while (System.currentTimeMillis() < navWaitEnd) {
                            checkNotStopped()
                            val cur = getWebViewUrl().lowercase()
                            if (cur.contains("accountscenter.meta.com") || cur.contains("auth.meta.com") || cur.contains("checkpoint")) {
                                leftMuse = true
                                break
                            }
                            waitTick(100L)
                        }
                        if (!leftMuse) {
                            tapWebViewVerifiedTarget(stepAction)
                            waitTick(160L, adaptive = false)
                        }
                    }
                    "waiting_meta_shimmer" -> {
                        waitTick(deviceRamProfile.shimmerWaitMs.coerceAtMost(450L), adaptive = false)
                    }
                    "general" -> {
                        if (!tappedGeneral) {
                            tappedGeneral = true
                            onLog("Muse menu: tapped General -> waiting for Meta Account...", false)
                        }
                        val metaVisible = waitForElement(
                            listOf("Meta Account", "Password, security, personal details", "Accounts Center"),
                            deviceRamProfile.shimmerWaitMs
                        ) != null
                        if (!metaVisible &&
                            waitForElement(listOf("Help & support", "Legal & safety"), 100L) != null
                        ) {
                            tapWebViewVerifiedTarget(stepAction)
                            waitTick(150L, adaptive = false)
                        }
                    }
                    "three_dots" -> {
                        if (!tappedThreeDots) {
                            tappedThreeDots = true
                            onLog("Muse waitlist: tapped 3-dot (...) menu -> opening Settings...", false)
                        }
                        val menuOpened = waitForElement(
                            listOf("General", "Help & support", "Meta Account", "Accounts Center"),
                            650L + deviceRamProfile.clickVerifyWaitMs
                        ) != null
                        if (!menuOpened) {
                            tapWebViewVerifiedTarget(stepAction)
                            waitTick(160L, adaptive = false)
                        }
                    }
                    "not_ready" -> waitTick(80L, adaptive = false)
                    else -> waitTick(75L, adaptive = false)
                }
            }
        }

        // Fast direct URL sequence when coming from Muse AI / Waitlist (never click Join waitlist or 3-dot on waitlist)
        if (isWaitlistVisible()) {
            onLog("Waitlist visible — force-opening $targetUrl within 1s...", false)
            forceNavigateToAccountsCenterUrl(targetUrl, onLog)
        } else if (initialUrl.contains("muse.ai")) {
            onLog("Muse AI active — opening $targetUrl directly...", false)
            forceNavigateToAccountsCenterUrl(targetUrl, onLog)
            if (getWebViewUrl().contains("muse.ai", ignoreCase = true) && !isWaitlistVisible()) {
                onLog("Direct redirect stayed on Muse AI — trying General -> Meta Account fallback...", false)
                tryMuseMenuOrPageAccountsCenter()
            }
        }

        val afterMuseAcUrl = getWebViewUrl().lowercase()
        if (afterMuseAcUrl.contains("auth.meta.com") || afterMuseAcUrl.contains("checkpoint")) {
            return
        }

        if (targetUrl.contains("two_factor", ignoreCase = true)) {
            if (!getWebViewUrl().contains("two_factor", ignoreCase = true)) {
                waitTick(180L, adaptive = false)
                forceNavigateToAccountsCenterUrl(ACCOUNTS_CENTER_TWO_FACTOR_URL, onLog)
            }
        } else {
            // Direct navigation to targetUrl (e.g. youraccount/contact_points/) within 1s
            val targetSubpath = targetUrl.substringAfter("accountscenter.meta.com", "")
            if (!getWebViewUrl().contains("accountscenter.meta.com", ignoreCase = true) ||
                (targetSubpath.isNotBlank() && !getWebViewUrl().contains(targetSubpath.trimEnd('/'), ignoreCase = true))
            ) {
                forceNavigateToAccountsCenterUrl(targetUrl, onLog)
            }
        }

        val afterDirectTarget = getWebViewUrl().lowercase()
        if (afterDirectTarget.contains("auth.meta.com") || afterDirectTarget.contains("checkpoint")) {
            return
        }
        val targetSubpath = targetUrl.substringAfter("accountscenter.meta.com", "").trimEnd('/')
        if (afterDirectTarget.contains("accountscenter.meta.com") &&
            targetSubpath.isNotBlank() &&
            !afterDirectTarget.contains(targetSubpath) &&
            !(targetSubpath.contains("contact_points") && afterDirectTarget.contains("contact_points"))
        ) {
            navigateAccountsCenterUiPath(targetUrl, onLog)
        }
        if (getWebViewUrl().contains("accountscenter.meta.com", ignoreCase = true) ||
            getWebViewUrl().contains("auth.meta.com", ignoreCase = true) ||
            getWebViewUrl().contains("checkpoint", ignoreCase = true)
        ) {
            return
        }

        tryMuseMenuOrPageAccountsCenter()
        if (getWebViewUrl().contains("accountscenter.meta.com", ignoreCase = true)) {
            navigateAndWait(targetUrl, 25L)
        }
    }

    private class ReloginLoopState(
        var deadline: Long = System.currentTimeMillis() + 90_000L,
        var saveFailCount: Int = 0,
        var humanContinueFailCount: Int = 0,
        var chooserRedirectCount: Int = 0,
        var chooserClearCount: Int = 0,
        var savedCardClickCount: Int = 0,
        var redirectingSinceMs: Long = 0L,
        var redirectReloadCount: Int = 0,
        var unmatchedSinceMs: Long = 0L,
        var redirectRecoveryCount: Int = 0
    )

    private enum class ReloginStepOutcome { NONE, CONTINUE, RETURN }

    private suspend fun handleReloginChooserStep(
        ctx: CycleContext,
        loopState: ReloginLoopState,
        preferSavedAccountCard: Boolean,
        targetUrlAfter: String?,
        onLog: (String, Boolean) -> Unit
    ) {
        if (preferSavedAccountCard && loopState.savedCardClickCount < 3) {
            if (clickSavedMetaAccountCard(ctx)) {
                loopState.savedCardClickCount++
                onLog("Selected Meta account on chooser screen — waiting for Enter password / verification...", false)
                waitTick(260L)
                return
            }
        }
        if (shouldBlockReturnToMetaAi(ctx.museOtpCompleted || hasCompletedMuseOtpInCycle) && targetUrlAfter != null) {
            val altAccountTargets = listOf(
                "Use another account",
                "Use another profile",
                "Log in to another account",
                "Log into another account",
                "Continue with another account",
                "Switch profile",
                "Switch account"
            )
            val altBtn = waitForElement(altAccountTargets, 80L)
            if (altBtn != null && loopState.chooserClearCount < 2) {
                loopState.chooserClearCount++
                onLog("No account card matched — clicking '$altBtn' for email & password login...", false)
                val res = runCatching { clickElement(listOf(altBtn) + altAccountTargets, 750L) }.getOrNull()
                waitTick(200L)
                if (isMetaAccountChooserPage() && res != null) {
                    tapWebViewVerifiedTarget(res)
                    waitTick(220L)
                }
                return
            }
        }
        if (!shouldBlockReturnToMetaAi(ctx.museOtpCompleted || hasCompletedMuseOtpInCycle)) {
            if (loopState.chooserRedirectCount == 0) {
                loopState.chooserRedirectCount++
                redirectChooserToMetaAuth(clearSessionFirst = true, onLog = onLog)
                waitTick(140L)
                return
            }
            val altAccountTargets = listOf(
                "Use another account",
                "Use another profile",
                "Log in to another account",
                "Log into another account",
                "Continue with another account",
                "Switch profile",
                "Switch account",
                "Create new account"
            )
            val altAccountBtn = waitForElement(altAccountTargets, 80L)
            if (altAccountBtn != null && loopState.chooserClearCount < 2) {
                loopState.chooserClearCount++
                onLog("Profile screen still visible — clicking '$altAccountBtn' to log in with email & password...", false)
                val res = runCatching { clickElement(listOf(altAccountBtn) + altAccountTargets, 750L) }.getOrNull()
                waitTick(180L)
                if (isMetaAccountChooserPage() && res != null) {
                    val fresh = measureElementCenter(listOf(altAccountBtn) + altAccountTargets)?.takeIf { it.optBoolean("ok") } ?: res
                    if (tapWebViewVerifiedTarget(fresh)) {
                        waitTick(220L)
                    }
                }
                return
            }
            loopState.chooserClearCount = 0
            loopState.chooserRedirectCount++
            redirectChooserToMetaAuth(clearSessionFirst = true, onLog = onLog)
            waitTick(140L)
        }
    }

    private suspend fun handleReloginCaptchaStep(
        ctx: CycleContext,
        st: JSONObject,
        curUrl: String,
        loopState: ReloginLoopState,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ): ReloginStepOutcome {
        val effectiveSolvedToken = st.optBoolean("hasSolvedToken") || isExtensionRecaptchaSolved()
        val captchaCurrentlyActive = st.optBoolean("isCaptchaActive") ||
            st.optBoolean("extChallengeActive") ||
            (isExtensionRecaptchaChallengeVisible() && !effectiveSolvedToken)
        if (captchaCurrentlyActive) {
            lastCaptchaChallengeSeenUrl = curUrl
            setCaptchaNavigationLock(true, curUrl)
        }
        val challengeSeenHere = isSameCaptchaPage(curUrl, lastCaptchaChallengeSeenUrl)
        val sameClickPage = isSameCaptchaPage(curUrl, lastCaptchaCheckboxClickUrl)
        val clickAgeMs = if (lastCaptchaCheckboxClickAtMs > 0L) {
            (System.currentTimeMillis() - lastCaptchaCheckboxClickAtMs).coerceAtLeast(0L)
        } else {
            Long.MAX_VALUE
        }
        val checkboxClickedRecently = sameClickPage &&
            clickAgeMs < 1_200_000L &&
            (effectiveSolvedToken || challengeSeenHere || (clickAgeMs >= 1_800L && loopState.humanContinueFailCount < 5))
        val humanAction = classifyConfirmHumanSnapshot(
            hasHumanText = st.optBoolean("hasHumanText"),
            hasHumanBtn = st.optBoolean("hasHumanBtn"),
            isCaptchaActive = captchaCurrentlyActive,
            hasCheckboxAnchor = st.optBoolean("hasCheckboxAnchor"),
            hasSolvedToken = effectiveSolvedToken,
            checkboxClickedRecently = checkboxClickedRecently
        )

        if (st.optBoolean("hasHumanText") &&
            !captchaCurrentlyActive &&
            !st.optBoolean("hasHumanBtn")
        ) {
            setCaptchaNavigationLock(true, curUrl)
            loopState.deadline = maxOf(loopState.deadline, System.currentTimeMillis() + 90_000L)
            waitTick(180L, adaptive = false)
            return ReloginStepOutcome.CONTINUE
        }

        if (humanAction == ConfirmHumanAction.CLICK_CONTINUE || (!captchaCurrentlyActive && st.optBoolean("isConfirmHuman"))) {
            onLog("Confirm Human screen ready — clicking Continue...", false)
            if (confirmHumanAndWaitAdvance(AutomationStep.RELOGIN_CHECKPOINT, onStepChanged, onLog)) {
                loopState.humanContinueFailCount = 0
                loopState.deadline = maxOf(loopState.deadline, System.currentTimeMillis() + 90_000L)
            } else {
                loopState.humanContinueFailCount++
                loopState.deadline = maxOf(loopState.deadline, System.currentTimeMillis() + 90_000L)
                if (shouldAttemptCheckpointMenuLogout(
                        humanContinueFailCount = loopState.humanContinueFailCount,
                        isConfirmHumanVisible = isConfirmHumanStillVisible(),
                        isCaptchaChallengeActive = isCaptchaChallengeActive(),
                        isExtensionChallengeVisible = isExtensionRecaptchaChallengeVisible(),
                        isSolved = effectiveSolvedToken
                    ) && tryMenuLogoutRecoveryOnHumanScreen(onLog)
                ) {
                    loopState.humanContinueFailCount = 0
                    loopState.deadline = maxOf(loopState.deadline, System.currentTimeMillis() + 90_000L)
                    return ReloginStepOutcome.CONTINUE
                }
                if (loopState.humanContinueFailCount >= 5 &&
                    !effectiveSolvedToken &&
                    !challengeSeenHere &&
                    !isExtensionRecaptchaChallengeVisible()
                ) {
                    lastCaptchaCheckboxClickUrl = ""
                }
            }
            return ReloginStepOutcome.CONTINUE
        }

        if (humanAction == ConfirmHumanAction.WAIT_CAPTCHA ||
            humanAction == ConfirmHumanAction.CLICK_CHECKBOX ||
            captchaCurrentlyActive ||
            st.optBoolean("hasCheckboxAnchor")
        ) {
            if (handleHumanVerificationAndCaptcha(AutomationStep.RELOGIN_CHECKPOINT, onStepChanged, onLog)) {
                loopState.deadline = maxOf(loopState.deadline, System.currentTimeMillis() + 90_000L)
                onStepChanged(AutomationStep.RELOGIN_CHECKPOINT)
                val settleEnd = System.currentTimeMillis() + 2_500L
                while (System.currentTimeMillis() < settleEnd) {
                    checkNotStopped()
                    if (isVerificationSelfieScreen()) {
                        handleVerificationSelfieScreen(onStepChanged = onStepChanged, onLog = onLog)
                        onStepChanged(AutomationStep.RELOGIN_CHECKPOINT)
                        break
                    }
                    if (isConfirmHumanScreen() || isConfirmHumanStillVisible()) {
                        if (confirmHumanAndWaitAdvance(AutomationStep.RELOGIN_CHECKPOINT, onStepChanged, onLog)) {
                            break
                        }
                    }
                    val uNow = getWebViewUrl().lowercase()
                    if (uNow.contains("muse.ai") || uNow.contains("accountscenter.meta.com") || isMetaAiDestinationUrl(uNow)) break
                    if (!isPageLoading && System.currentTimeMillis() >= settleEnd - 1_200L) break
                    waitTick(140L)
                }
                val postCapUrl = getWebViewUrl().lowercase()
                if (ctx.waitlistHandled && shouldBlockPostWaitlistAuthNavigation(postCapUrl, AutomationStep.JOIN_WAITLIST_CHECK, true)) {
                    navigateAndWait(ACCOUNTS_CENTER_HOME_URL, 100L)
                    return ReloginStepOutcome.RETURN
                }
                if (!ctx.waitlistHandled && isMetaAiDestinationUrl(postCapUrl) && shouldBlockReturnToMetaAi(ctx.museOtpCompleted || hasCompletedMuseOtpInCycle)) {
                    onLog("Blocked return to Meta AI after verification — opening Muse Access...", false)
                    navigateAndWait("https://muse.ai/access", 180L)
                    return ReloginStepOutcome.RETURN
                }
                return ReloginStepOutcome.CONTINUE
            }
        }
        return ReloginStepOutcome.NONE
    }

    private suspend fun handleReloginCredentialsStep(
        ctx: CycleContext,
        st: JSONObject,
        loginEmail: String,
        submitBtnTargets: List<String>,
        targetUrlAfter: String?,
        onLog: (String, Boolean) -> Unit
    ): ReloginStepOutcome {
        if (st.optBoolean("isMetaAiUnauth")) {
            if (shouldBlockReturnToMetaAi(ctx.museOtpCompleted || hasCompletedMuseOtpInCycle)) {
                onLog("Muse OTP already confirmed — skipping Meta AI Log in and staying out of Meta AI.", false)
                if (targetUrlAfter != null && !isMetaAiDestinationUrl(targetUrlAfter)) {
                    openAccountsCenterFromMetaQuestIfNeeded(targetUrlAfter, onLog)
                } else if (!ctx.waitlistHandled) {
                    navigateAndWait("https://muse.ai/access", 180L)
                }
                return ReloginStepOutcome.RETURN
            }
            onLog("Meta AI shows Log in button — tapping Log in...", false)
            val loginTargets = listOf("a[href*=\"auth.meta.com\"]", "Log in", "Login", "Sign in", "Log in or sign up")
            val res = runCatching { clickElement(loginTargets, 700L) }.getOrNull()
            waitTick(75L)
            if (isUnauthenticatedMetaAiHome() && res != null) {
                val fresh = measureElementCenter(loginTargets)?.takeIf { it.optBoolean("ok") } ?: res
                tapWebViewVerifiedTarget(fresh)
            }
            waitTick(90L)
            return ReloginStepOutcome.CONTINUE
        }

        if (st.optBoolean("hasPasswordInput")) {
            if (fillPasswordFieldIfVisible()) {
                onLog("Filled password — logging in...", false)
                waitTick(35L)
                val clickRes = runCatching { clickElement(submitBtnTargets, 700L) }.getOrNull()
                waitTick(85L)
                if (waitForElement(listOf("input[type=\"password\"]"), 40L) != null && clickRes != null) {
                    val fresh = measureElementCenter(submitBtnTargets)?.takeIf { it.optBoolean("ok") } ?: clickRes
                    tapWebViewVerifiedTarget(fresh)
                }
                waitTick(110L)
                return ReloginStepOutcome.CONTINUE
            }
        }

        if (st.optBoolean("hasEnterPwdInstead")) {
            onLog("Clicking Enter password instead to sign in with password...", false)
            val pwdInsteadTargets = listOf(
                "Enter password instead",
                "Use password instead",
                "Use password",
                "Enter password",
                "Log in with password",
                "Sign in with password",
                "Log in using password",
                "Use your password"
            )
            if (checkSpinnerBusy(pwdInsteadTargets)?.optBoolean("busy") == true) {
                waitWhileButtonOrDialogSpinning(pwdInsteadTargets, 4_000L) {
                    waitForElement(listOf("input[type=\"password\"]"), 60L) != null
                }
                return ReloginStepOutcome.CONTINUE
            }
            val res = runCatching { clickElement(pwdInsteadTargets, 700L) }.getOrNull()
            waitTick(90L)
            if (waitForElement(listOf("input[type=\"password\"]"), 45L) == null &&
                waitForElement(pwdInsteadTargets, 40L) != null &&
                checkSpinnerBusy(pwdInsteadTargets)?.optBoolean("busy") != true &&
                res != null
            ) {
                val fresh = measureElementCenter(pwdInsteadTargets)?.takeIf { it.optBoolean("ok") } ?: res
                tapWebViewVerifiedTarget(fresh)
            }
            waitTick(85L)
            return ReloginStepOutcome.CONTINUE
        }

        if (st.optBoolean("hasEmailInput")) {
            val curEmailVal = getInputValueBySelectors(EMAIL_INPUT_SELECTORS).orEmpty().trim()
            val alreadyFilled = curEmailVal.equals(loginEmail.trim(), ignoreCase = true)
            if (alreadyFilled && checkSpinnerBusy(submitBtnTargets)?.optBoolean("busy") == true) {
                waitWhileButtonOrDialogSpinning(submitBtnTargets, 4_500L) {
                    waitForElement(EMAIL_INPUT_SELECTORS, 50L) == null
                }
                return ReloginStepOutcome.CONTINUE
            }
            if (!alreadyFilled) {
                onLog("Entering email ($loginEmail)...", false)
                fillInput(EMAIL_INPUT_SELECTORS, loginEmail)
                waitTick(45L)
            }
            val clickRes = runCatching { clickElement(submitBtnTargets, 700L) }.getOrNull()
            waitTick(95L)
            if (waitForElement(EMAIL_INPUT_SELECTORS, 40L) != null &&
                checkSpinnerBusy(submitBtnTargets)?.optBoolean("busy") != true &&
                clickRes != null
            ) {
                val fresh = measureElementCenter(submitBtnTargets)?.takeIf { it.optBoolean("ok") } ?: clickRes
                tapWebViewVerifiedTarget(fresh)
            }
            waitTick(100L)
            return ReloginStepOutcome.CONTINUE
        }

        if (st.optBoolean("hasMobileOrEmail")) {
            onLog("Selecting Use mobile number or email address...", false)
            val mobileOpts = listOf(
                "Use mobile number or email address",
                "Use mobile number or email",
                "Use phone number or email",
                "Use email address",
                "Continue with mobile number or email",
                "Continue with email"
            )
            val res = runCatching { clickElement(mobileOpts, 700L) }.getOrNull()
            waitTick(75L)
            if (waitForElement(EMAIL_INPUT_SELECTORS, 45L) == null && res != null) {
                val fresh = measureElementCenter(mobileOpts)?.takeIf { it.optBoolean("ok") } ?: res
                tapWebViewVerifiedTarget(fresh)
            }
            waitTick(85L)
            return ReloginStepOutcome.CONTINUE
        }

        if (st.optBoolean("hasOtpInput")) {
            if (ctx.twoFactorEnabled && ctx.twoFactorKey.isNotBlank()) {
                val totp = TotpGenerator.generateTotp(ctx.twoFactorKey)
                onLog("Entering Authenticator 2FA TOTP ($totp) during Meta re-login...", false)
                fillOtpCode(totp)
                runCatching { clickElement(listOf("Confirm", "Continue", "Next", "Submit", "button[type=\"submit\"]"), 750L) }
                waitTick(140L)
                return ReloginStepOutcome.CONTINUE
            }
            if (targetUrlAfter == null && !ctx.museOtpCompleted) {
                onLog("Meta email OTP screen appeared — returning to redirect to Muse AI instead...", false)
                return ReloginStepOutcome.RETURN
            }
        }
        return ReloginStepOutcome.NONE
    }

    private suspend fun runReloginAndCheckpointFlow(
        ctx: CycleContext,
        logOutFirst: Boolean,
        targetUrlAfter: String?,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ) {
        val loginEmail = if (ctx.museOtpCompleted && ctx.museEmail.isNotBlank()) {
            ctx.museEmail
        } else {
            ctx.museEmail
                .ifBlank { ctx.tempMailSwapEmail }
                .ifBlank { ctx.savedSignupEmail }
                .ifBlank { ctx.email }
                .ifBlank { ctx.initialHotmail }
        }
        if (loginEmail.isBlank()) {
            throw IllegalStateException("No account email stored for Meta re-login flow")
        }

        onStepChanged(AutomationStep.RELOGIN_CHECKPOINT)
        val preferSavedAccountCard = ctx.museOtpCompleted || hasCompletedMuseOtpInCycle || ctx.metaOtpRequested || targetUrlAfter != null
        val initialChooserRedirectCount = if (getWebViewUrl().contains("ab44b0da-91b7-4a80-9428-fe5f9dcd04db")) 1 else 0
        val loopState = ReloginLoopState(
            deadline = System.currentTimeMillis() + 90_000L,
            chooserRedirectCount = initialChooserRedirectCount
        )
        if (logOutFirst && !preferSavedAccountCard && isMetaAccountChooserPage() && loopState.chooserRedirectCount == 0) {
            loopState.chooserRedirectCount++
            redirectChooserToMetaAuth(clearSessionFirst = true, onLog = onLog)
        }

        val submitBtnTargets = listOf("Confirm", "Continue", "Log in", "Login", "Next", "Submit", "button[type=\"submit\"]")

        while (System.currentTimeMillis() < loopState.deadline) {
            checkNotStopped()
            if (lastMainFrameError != null || lastMainFrameHttpStatus >= 500) {
                recoverFromNetworkErrorIfNeeded(onLog)
            }

            val st = classifyReloginState()
            if (st == null) {
                waitTick(30L)
                continue
            }
            if (st.optBoolean("isChromeErr") || st.optBoolean("isBlank")) {
                loopState.redirectingSinceMs = 0L
                loopState.unmatchedSinceMs = 0L
                recoverFromNetworkErrorIfNeeded(onLog)
                waitTick(35L)
                continue
            }
            if (st.optBoolean("isRedirecting")) {
                loopState.unmatchedSinceMs = 0L
                val nowMs = System.currentTimeMillis()
                if (loopState.redirectingSinceMs == 0L) loopState.redirectingSinceMs = nowMs
                when (resolveStuckRedirectAction(nowMs - loopState.redirectingSinceMs, loopState.redirectReloadCount)) {
                    StuckRedirectAction.WAIT -> {
                        waitTick(140L)
                        continue
                    }
                    StuckRedirectAction.RELOAD -> {
                        loopState.redirectReloadCount++
                        loopState.redirectingSinceMs = 0L
                        reloadCurrentWebViewAndWait(onLog)
                        continue
                    }
                    StuckRedirectAction.FALLBACK_NAVIGATE -> {
                        loopState.redirectRecoveryCount++
                        loopState.redirectReloadCount = 0
                        loopState.redirectingSinceMs = 0L
                        when {
                            targetUrlAfter != null && ctx.waitlistHandled -> {
                                onLog("Auth 'Redirecting...' persisted after refresh — opening Accounts Center target directly...", false)
                                navigateAndWait(targetUrlAfter, 40L)
                            }
                            ctx.museOtpCompleted || hasCompletedMuseOtpInCycle -> {
                                onLog("Auth 'Redirecting...' persisted after refresh — opening Muse Access for Join Waitlist...", false)
                                navigateAndWait("https://muse.ai/access", 140L)
                            }
                            loopState.redirectRecoveryCount >= 3 -> {
                                throw OopsErrorResetException("Auth page stuck on Redirecting...")
                            }
                            else -> {
                                onLog("Auth 'Redirecting...' persisted — reloading Meta AI...", false)
                                navigateAndWait("https://www.meta.ai/", 160L)
                            }
                        }
                        continue
                    }
                }
            } else {
                loopState.redirectingSinceMs = 0L
                loopState.redirectReloadCount = 0
            }
            if (st.optBoolean("accessDenied")) {
                throw AccessDeniedResetException(st.optString("deniedReason", "access denied"))
            }
            if (!st.optBoolean("isAccountsCenter") && hasOopsErrorDialog()) {
                dismissOopsErrorDialogIfPresent()
                throw OopsErrorResetException("Meta showed 'Oops! Something went wrong' during checkpoint/login")
            }
            val rateReason = st.optString("rateReason", "")
            if (rateReason.isNotBlank()) {
                throw IllegalStateException("Rate limit detected ($rateReason)")
            }

            if (st.optBoolean("isMuseMetaSignUpCard") && st.optBoolean("hasMuseSignUpBtn")) {
                clickMuseSignUpCardResilient(onLog, maxAttempts = 3)
                loopState.deadline = maxOf(loopState.deadline, System.currentTimeMillis() + 90_000L)
                continue
            }

            val curUrl = st.optString("url", "")
            val isQuest = st.optBoolean("isQuest")
            val isAccountsCenter = st.optBoolean("isAccountsCenter")
            val isMetaAiLoggedIn = st.optBoolean("isMetaAiLoggedIn")
            val isMuseReady = st.optBoolean("isMuseReady")
            val hasMuseWaitlist = st.optBoolean("hasMuseWaitlist")

            if (targetUrlAfter != null && ctx.waitlistHandled && (isAccountsCenter || isQuest || isMetaAiLoggedIn || hasMuseWaitlist)) {
                if (!curUrl.contains("two_factor") && !curUrl.contains("contact_points")) {
                    onLog(
                        when {
                            hasMuseWaitlist -> "Muse AI waitlist detected — opening 2FA target within 1s..."
                            isQuest -> "Meta Quest | LOG OUT active — opening 2FA & phone setup immediately..."
                            else -> "Meta session verified — opening 2FA & phone setup immediately..."
                        },
                        false
                    )
                    openAccountsCenterFromMetaQuestIfNeeded(targetUrlAfter, onLog)
                } else {
                    onLog("Accounts Center target ready — continuing immediately...", false)
                }
                return
            }

            if (targetUrlAfter == null && (hasMuseWaitlist || isQuest || isAccountsCenter || isMetaAiLoggedIn || isMuseReady)) {
                if (hasMuseWaitlist || isWaitlistVisible()) {
                    ctx.waitlistHandled = true
                    currentCycleWaitlistHandled = true
                    onStepChanged(AutomationStep.OPEN_2FA_URL)
                    onLog("Join waitlist detected — opening $ACCOUNTS_CENTER_TWO_FACTOR_URL within 1s...", false)
                    navigateWaitlistToAccountsCenter2FaSequence(onLog)
                    return
                }
                if (isMuseReady && !ctx.waitlistHandled) {
                    onLog("Muse session active — opening https://muse.ai/access to check Join waitlist...", false)
                    navigateAndWait("https://muse.ai/access", 180L)
                    continue
                }
                onLog("Meta session verified — continuing without opening Accounts Center yet...", false)
                return
            }

            if (targetUrlAfter == null &&
                (!ctx.swappedToTempMail || !ctx.museOtpCompleted) &&
                !st.optBoolean("isConfirmHuman") &&
                !st.optBoolean("isCaptchaActive") &&
                !st.optBoolean("isSelfie") &&
                !st.optBoolean("hasEnterPwdInstead") &&
                !st.optBoolean("hasPasswordInput") &&
                (st.optBoolean("hasOtpInput") || isEditEmailInputVisible())
            ) {
                onLog("Checkpoint cleared; checking Meta OTP / contact step...", false)
                return
            }

            if (st.optBoolean("hasCookieBanner")) {
                runCatching {
                    clickElement(listOf("Decline optional cookies", "Only allow essential cookies", "Allow all cookies"), 600L)
                }
                waitTick(45L)
                continue
            }

            if (st.optBoolean("isChooser")) {
                handleReloginChooserStep(ctx, loopState, preferSavedAccountCard, targetUrlAfter, onLog)
                continue
            }

            if (st.optBoolean("hasSaveInfo")) {
                val saveTarget = if (loopState.saveFailCount < 2) listOf("Save") else listOf("Not now", "Save")
                val res = runCatching { clickElement(saveTarget, 650L) }.getOrNull()
                waitTick(65L)
                if (res != null && waitForElement(listOf("Save your login info"), 35L) != null) {
                    val cx = res.optDouble("cx", -1.0)
                    val cy = res.optDouble("cy", -1.0)
                    val iw = res.optDouble("iw", 0.0)
                    val ih = res.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                    }
                }
                loopState.saveFailCount++
                onLog("Handled Save your login info prompt.", false)
                waitTick(65L)
                continue
            }

            if (st.optBoolean("hasContinueAs")) {
                val res = runCatching { clickElement(listOf("Continue as", "Continue"), 650L) }.getOrNull()
                waitTick(65L)
                if (res != null && waitForElement(listOf("Continue as"), 35L) != null) {
                    val cx = res.optDouble("cx", -1.0)
                    val cy = res.optDouble("cy", -1.0)
                    val iw = res.optDouble("iw", 0.0)
                    val ih = res.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) tapWebViewAtCssPoint(cx, cy, iw, ih)
                }
                waitTick(65L)
                continue
            }

            if (st.optBoolean("isSelfie")) {
                handleVerificationSelfieScreen(onStepChanged = onStepChanged, onLog = onLog)
                onStepChanged(AutomationStep.RELOGIN_CHECKPOINT)
                loopState.deadline = System.currentTimeMillis() + 90_000L
                continue
            }

            if (st.optBoolean("isPostSelfieDone")) {
                if (targetUrlAfter != null || shouldBlockReturnToMetaAi(ctx.museOtpCompleted || hasCompletedMuseOtpInCycle)) {
                    val safeDone = waitForElement(listOf("Done", "OK", "Close"), 70L)
                    if (safeDone != null) {
                        runCatching { clickElement(listOf(safeDone), 650L) }
                        waitTick(120L)
                    }
                    if (!ctx.waitlistHandled && !getWebViewUrl().contains("muse.ai", ignoreCase = true) && !getWebViewUrl().contains("accountscenter.meta.com", ignoreCase = true)) {
                        navigateAndWait("https://muse.ai/access", 180L)
                        return
                    } else if (targetUrlAfter != null) {
                        openAccountsCenterFromMetaQuestIfNeeded(targetUrlAfter, onLog)
                        return
                    } else {
                        return
                    }
                }
                runCatching { clickElement(listOf("Back to Meta AI", "Continue to Meta AI", "Done", "OK", "Close"), 650L) }
                waitTick(65L)
                continue
            }

            when (handleReloginCaptchaStep(ctx, st, curUrl, loopState, onStepChanged, onLog)) {
                ReloginStepOutcome.CONTINUE -> continue
                ReloginStepOutcome.RETURN -> return
                ReloginStepOutcome.NONE -> Unit
            }

            when (handleReloginCredentialsStep(ctx, st, loginEmail, submitBtnTargets, targetUrlAfter, onLog)) {
                ReloginStepOutcome.CONTINUE -> continue
                ReloginStepOutcome.RETURN -> return
                ReloginStepOutcome.NONE -> Unit
            }

            if (shouldTreatReloginCheckpointAsIdle(
                    url = curUrl,
                    hasHumanText = st.optBoolean("hasHumanText"),
                    isCaptchaActive = st.optBoolean("isCaptchaActive"),
                    isConfirmHuman = st.optBoolean("isConfirmHuman"),
                    hasCheckboxAnchor = st.optBoolean("hasCheckboxAnchor"),
                    isSelfie = st.optBoolean("isSelfie"),
                    isExtensionChallengeVisible = isExtensionRecaptchaChallengeVisible() && !isExtensionRecaptchaSolved(),
                    captchaLockActive = captchaNavigationLockActive
                )
            ) {
                val nowIdle = System.currentTimeMillis()
                if (loopState.unmatchedSinceMs == 0L) loopState.unmatchedSinceMs = nowIdle
                val idleThresholdMs = if (ctx.museOtpCompleted || hasCompletedMuseOtpInCycle) 7_500L else 12_000L
                if (nowIdle - loopState.unmatchedSinceMs >= idleThresholdMs) {
                    loopState.redirectRecoveryCount++
                    loopState.unmatchedSinceMs = 0L
                    when {
                        targetUrlAfter != null && ctx.waitlistHandled -> {
                            onLog("Auth checkpoint idle without prompt — opening Accounts Center target directly...", false)
                            navigateAndWait(targetUrlAfter, 220L)
                        }
                        ctx.waitlistHandled -> {
                            onLog("Post-waitlist auth idle — opening Accounts Center 2FA directly...", false)
                            navigateWaitlistToAccountsCenter2FaSequence(onLog)
                            return
                        }
                        ctx.museOtpCompleted || hasCompletedMuseOtpInCycle -> {
                            onLog("Post-OTP auth page remained idle — opening Muse Access for Join Waitlist...", false)
                            navigateAndWait("https://muse.ai/access", 220L)
                        }
                    }
                    continue
                }
            } else {
                loopState.unmatchedSinceMs = 0L
            }

            waitTick(50L)
        }

        if (targetUrlAfter != null) {
            navigateAndWait(targetUrlAfter, 30L)
            if (!getWebViewUrl().contains("accountscenter.meta.com", ignoreCase = true) || isMetaAccountChooserPage()) {
                throw IllegalStateException("Meta re-login flow did not reach Accounts Center")
            }
            return
        }
        if (!isMetaLoggedInWithoutOtp(allowPostOtpChatPhrases = true) && !isEditEmailInputVisible() && !isMetaOtpInputPresent()) {
            throw IllegalStateException("Meta re-login flow timed out")
        }
    }

    private suspend fun isWaitlistVisible(): Boolean {
        val bodyLower = evalJsString(
            "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').toLowerCase()"
        ).orEmpty()
        return isJoinWaitlistText(bodyLower)
    }

    private suspend fun tryMenuLogoutRecoveryOnHumanScreen(
        onLog: (String, Boolean) -> Unit,
        requireConfirmHumanScreen: Boolean = true
    ): Boolean {
        if (requireConfirmHumanScreen && !isConfirmHumanStillVisible() && !isConfirmHumanScreen()) return false
        onLog("Confirm/Continue did not advance — opening top-right menu to Log out & re-login...", false)

        val logoutTargets = listOf("Log out", "Sign out", "Logout", "Sign Out")
        var logoutClicked = false
        for (menuTry in 1..3) {
            checkNotStopped()
            val directLogout = evalJsJson(
                """
                (function() {
                  var isVis = function(el) {
                    if (!el || !el.isConnected) return false;
                    var cur = el;
                    while (cur && cur.nodeType === 1) {
                      var st = window.getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                      cur = cur.parentElement;
                    }
                    var r = el.getBoundingClientRect();
                    return !!r && r.width > 20 && r.height > 14;
                  };
                  var nodes = Array.from(document.querySelectorAll('button, a, [role="menuitem"], [role="button"], [tabindex="0"], div, span'));
                  var hit = nodes.find(function(el) {
                    if (!isVis(el)) return false;
                    var t = (el.innerText || el.textContent || el.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                    return t === 'log out' || t === 'logout' || t === 'sign out' || t === 'signout';
                  });
                  if (!hit) return JSON.stringify({ found: false });
                  var tap = (hit.closest && hit.closest('button, a, [role="menuitem"], [role="button"], [tabindex="0"]')) || hit;
                  var r = tap.getBoundingClientRect();
                  var vv = window.visualViewport;
                  var ox = vv ? (vv.offsetLeft || 0) : 0;
                  var oy = vv ? (vv.offsetTop || 0) : 0;
                  var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                  var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                  var cx = r.left + r.width / 2;
                  var cy = r.top + r.height / 2;
                  var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
                  try { tap.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                  try { tap.dispatchEvent(new MouseEvent('mousedown', opts)); } catch(e) {}
                  try { tap.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                  try { tap.dispatchEvent(new MouseEvent('mouseup', opts)); } catch(e) {}
                  try { tap.click(); } catch(e) {}
                  return JSON.stringify({ found: true, cx: cx - ox, cy: cy - oy, iw: iw, ih: ih });
                })();
                """.trimIndent()
            )
            if (directLogout?.optBoolean("found") == true) {
                waitTick(140L)
                if (isConfirmHumanStillVisible() || isDetailsOrConfirmScreenVisible()) {
                    tapWebViewVerifiedTarget(directLogout)
                }
                logoutClicked = true
                break
            }

            // Click the top-right 3-line / 3-dot menu icon
            val menuHit = evalJsJson(
                """
                (function() {
                  var isVis = function(el) {
                    if (!el || !el.isConnected) return false;
                    var cur = el;
                    while (cur && cur.nodeType === 1) {
                      var st = window.getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                      cur = cur.parentElement;
                    }
                    var r = el.getBoundingClientRect();
                    return !!r && r.width >= 14 && r.height >= 14 && r.width <= 140 && r.height <= 140;
                  };
                  var vv = window.visualViewport;
                  var ox = vv ? (vv.offsetLeft || 0) : 0;
                  var oy = vv ? (vv.offsetTop || 0) : 0;
                  var iw = (vv && vv.width > 0) ? vv.width : (window.innerWidth || 1080);
                  var ih = (vv && vv.height > 0) ? vv.height : (window.innerHeight || 800);
                  var nodes = Array.from(document.querySelectorAll('button, [role="button"], a, [aria-haspopup], [tabindex="0"], div, span'));
                  var cands = [];
                  for (var i = 0; i < nodes.length; i++) {
                    var el = nodes[i];
                    if (!isVis(el) || el.disabled || el.getAttribute('aria-disabled') === 'true') continue;
                    var r = el.getBoundingClientRect();
                    if (r.top < -4 || r.top > ih * 0.34 || r.right < iw * 0.52) continue;
                    var t = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                    var aria = (el.getAttribute('aria-label') || el.getAttribute('title') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                    if (t.includes('continue') || t.includes('confirm') || t.includes('log out') || t.includes('download')) continue;
                    var clickable = el.matches('button, [role="button"], a, [aria-haspopup], [tabindex="0"]') || window.getComputedStyle(el).cursor === 'pointer';
                    var hasIcon = !!el.querySelector('svg, path, rect, line, circle, i') || t === '⋮' || t === '⋯' || t === '≡' || t === '...';
                    var ariaMenu = aria.includes('menu') || aria.includes('more') || aria.includes('option') || aria.includes('navigation') || aria.includes('setting');
                    if (!clickable && !ariaMenu) continue;
                    if (!hasIcon && !ariaMenu && t.length > 4) continue;
                    var score = 0;
                    if (ariaMenu) score += 50;
                    if (el.matches('button, [role="button"], [aria-haspopup]')) score += 35;
                    if (hasIcon) score += 25;
                    if (r.top <= ih * 0.20 && r.left >= iw * 0.68) score += 25;
                    cands.push({ el: el, score: score, area: r.width * r.height, right: r.right, top: r.top });
                  }
                  if (cands.length === 0) return JSON.stringify({ found: false });
                  cands.sort(function(a, b) {
                    if (b.score !== a.score) return b.score - a.score;
                    if (Math.abs(a.area - b.area) > 40) return a.area - b.area;
                    return (b.right - b.top) - (a.right - a.top);
                  });
                  var target = cands[0].el;
                  var r = target.getBoundingClientRect();
                  var cx = r.left + r.width / 2;
                  var cy = r.top + r.height / 2;
                  var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
                  try { target.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                  try { target.dispatchEvent(new MouseEvent('mousedown', opts)); } catch(e) {}
                  try { target.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                  try { target.dispatchEvent(new MouseEvent('mouseup', opts)); } catch(e) {}
                  try { target.click(); } catch(e) {}
                  return JSON.stringify({ found: true, cx: cx - ox, cy: cy - oy, iw: iw, ih: ih });
                })();
                """.trimIndent()
            )
            if (menuHit?.optBoolean("found") == true) {
                waitTick(220L)
                // The popup menu frequently renders a loading spinner for ~1-2.5s before showing "Log out" & "Download your information".
                var appeared = waitForElement(logoutTargets, 750L)
                if (appeared == null) {
                    val menuBusy = checkSpinnerBusy(logoutTargets)?.optBoolean("busy") == true
                    val hasDownloadHint = waitForElement(listOf("Download your information"), 40L) != null
                    if (!menuBusy && !hasDownloadHint) {
                        tapWebViewVerifiedTarget(menuHit)
                        waitTick(240L)
                    }
                    val menuPopupDeadline = System.currentTimeMillis() + 3_800L
                    while (System.currentTimeMillis() < menuPopupDeadline && appeared == null) {
                        checkNotStopped()
                        appeared = waitForElement(logoutTargets, 140L)
                        if (appeared != null) break
                        waitTick(110L)
                    }
                }
                if (appeared != null) {
                    val logoutRes = runCatching { clickElement(listOf(appeared) + logoutTargets, 1_100L) }.getOrNull()
                    waitTick(220L)
                    if ((isConfirmHumanStillVisible() || isDetailsOrConfirmScreenVisible()) && logoutRes != null) {
                        val fresh = measureElementCenter(listOf(appeared) + logoutTargets)?.takeIf { it.optBoolean("ok") } ?: logoutRes
                        tapWebViewVerifiedTarget(fresh)
                    }
                    logoutClicked = true
                    break
                }
            }
            waitTick(180L)
        }

        if (!logoutClicked) return false
        val leaveDeadline = System.currentTimeMillis() + 6_500L
        while (System.currentTimeMillis() < leaveDeadline) {
            checkNotStopped()
            val curLower = getWebViewUrl().lowercase()
            if (!isConfirmHumanStillVisible() ||
                isMetaAccountChooserPage() ||
                waitForElement(listOf("Log in with your Meta Account", "Use another account", "Enter password instead"), 50L) != null ||
                !curLower.contains("checkpoint")
            ) {
                setCaptchaNavigationLock(false)
                lastCaptchaCheckboxClickUrl = ""
                lastCaptchaChallengeSeenUrl = ""
                extensionManager?.clearTabRecaptchaState(tabNumber - 1)
                onLog("Logged out from stuck Confirm/Human Verification — logging back in...", false)
                return true
            }
            waitTick(140L)
        }
        return false
    }

    private suspend fun confirmHumanAndWaitAdvance(
        callerStep: AutomationStep,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ): Boolean {
        val continueTargets = listOf("Continue", "Confirm", "Confirm human", "Verify", "Next", "Start", "button[type=\"submit\"]")
        val waitEnableEnd = System.currentTimeMillis() + 10_500L
        var continueClickCount = 0
        var stalledSpinnerCycles = 0
        while (System.currentTimeMillis() < waitEnableEnd && continueClickCount < 3 && stalledSpinnerCycles < 2) {
            checkNotStopped()
            stateDetector.markHeartbeat("confirm_human_enable_wait")
            if (isVerificationSelfieScreen()) {
                captchaConfirmButtonSubmitted = true
                handleVerificationSelfieScreen(onStepChanged = onStepChanged, onLog = onLog)
                onStepChanged(callerStep)
                return true
            }
            if (isCaptchaChallengeActive()) return false
            if (!isConfirmHumanStillVisible()) {
                captchaConfirmButtonSubmitted = true
                lastCaptchaCheckboxClickUrl = ""
                lastCaptchaChallengeSeenUrl = ""
                extensionManager?.clearTabRecaptchaState(tabNumber - 1)
                return true
            }
            if (checkSpinnerBusy(continueTargets)?.optBoolean("busy") == true) {
                val stopped = waitWhileButtonOrDialogSpinning(continueTargets, 5_000L) {
                    !isConfirmHumanStillVisible() || isVerificationSelfieScreen() || isCaptchaChallengeActive()
                }
                if (stopped) {
                    if (isVerificationSelfieScreen()) {
                        captchaConfirmButtonSubmitted = true
                        handleVerificationSelfieScreen(onStepChanged = onStepChanged, onLog = onLog)
                        onStepChanged(callerStep)
                        return true
                    }
                    if (!isConfirmHumanStillVisible()) {
                        captchaConfirmButtonSubmitted = true
                        lastCaptchaCheckboxClickUrl = ""
                        lastCaptchaChallengeSeenUrl = ""
                        extensionManager?.clearTabRecaptchaState(tabNumber - 1)
                        return true
                    }
                }
                stalledSpinnerCycles++
                continue
            }
            if (clickConfirmHumanContinueButton(allowUnchecked = true)) {
                continueClickCount++
                var sawSpinnerAfterClick = false
                val postClickEnd = System.currentTimeMillis() + 3_200L
                while (System.currentTimeMillis() < postClickEnd) {
                    checkNotStopped()
                    stateDetector.markHeartbeat("confirm_human_post_click")
                    if (isVerificationSelfieScreen()) {
                        handleVerificationSelfieScreen(onStepChanged = onStepChanged, onLog = onLog)
                        onStepChanged(callerStep)
                        return true
                    }
                    if (isCaptchaChallengeActive()) return false
                    if (!isConfirmHumanStillVisible()) {
                        lastCaptchaCheckboxClickUrl = ""
                        lastCaptchaChallengeSeenUrl = ""
                        extensionManager?.clearTabRecaptchaState(tabNumber - 1)
                        return true
                    }
                    if (checkSpinnerBusy(continueTargets)?.optBoolean("busy") == true) {
                        sawSpinnerAfterClick = true
                    } else if (sawSpinnerAfterClick) {
                        // Spinner returned to Continue without advancing -> count this stalled cycle cleanly
                        stalledSpinnerCycles++
                        break
                    }
                    waitTick(140L)
                }
            }
            waitTick(140L)
        }
        return !isConfirmHumanStillVisible()
    }

    private suspend fun handleHumanVerificationAndCaptcha(
        callerStep: AutomationStep,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit,
        ctx: CycleContext? = null,
        targetUrlAfter: String? = null
    ): Boolean {
        if (isWaitlistVisible()) return false
        if (isVerificationSelfieScreen()) {
            stateDetector.markHeartbeat("human_verif_selfie")
            handleVerificationSelfieScreen(onStepChanged = onStepChanged, onLog = onLog)
            onStepChanged(callerStep)
            return true
        }
        val challengeActiveInitially = isCaptchaChallengeActive() ||
            (isExtensionRecaptchaChallengeVisible() && !isExtensionRecaptchaSolved() && !hasSolvedCaptchaTokenInDom())
        val shouldLock = shouldActivateCaptchaNavigationLock(
            step = currentAutomationStep,
            isCaptchaActive = challengeActiveInitially,
            isConfirmHumanVisible = isConfirmHumanScreen(),
            isExtensionChallengeVisible = isExtensionRecaptchaChallengeVisible() && !isExtensionRecaptchaSolved()
        )
        if (shouldLock) {
            setCaptchaNavigationLock(true, getWebViewUrl())
        }
        var recoveredViaMenuLogout = false
        try {
            // Check active Captcha challenge FIRST so an underlying "Confirm that you're human" Continue button never traps the loop
            if (!challengeActiveInitially) {
                if (isConfirmHumanScreen()) {
                    setCaptchaNavigationLock(true, getWebViewUrl())
                    stateDetector.markHeartbeat("confirm_human_screen")
                    onLog("Human Verification screen detected — clicking Confirm / Continue...", false)
                    if (confirmHumanAndWaitAdvance(callerStep, onStepChanged, onLog)) {
                        return true
                    }
                    val followDeadline = System.currentTimeMillis() + 2_200L
                    while (System.currentTimeMillis() < followDeadline) {
                        checkNotStopped()
                        stateDetector.markHeartbeat("confirm_human_follow")
                        if (isVerificationSelfieScreen()) {
                            handleVerificationSelfieScreen(onStepChanged = onStepChanged, onLog = onLog)
                            onStepChanged(callerStep)
                            return true
                        }
                        if (isCaptchaChallengeActive() || (isExtensionRecaptchaChallengeVisible() && !isExtensionRecaptchaSolved())) break
                        if (!isConfirmHumanStillVisible()) return true
                        if (!hasSolvedCaptchaTokenInDom() && findAndClickEmptyCheckbox()) {
                            setCaptchaNavigationLock(true, getWebViewUrl())
                            onLog("Clicked Human Verification checkbox — waiting for Captcha Solver Extension...", false)
                            waitTick(280L, adaptive = false)
                            break
                        }
                        waitTick(95L, adaptive = false)
                    }
                    if (!isCaptchaChallengeActive() && !(isExtensionRecaptchaChallengeVisible() && !isExtensionRecaptchaSolved())) {
                        if (isConfirmHumanScreen() || isConfirmHumanStillVisible()) {
                            if (!confirmHumanAndWaitAdvance(callerStep, onStepChanged, onLog) &&
                                isConfirmHumanStillVisible()
                            ) {
                                recoveredViaMenuLogout = tryMenuLogoutRecoveryOnHumanScreen(onLog)
                            }
                        }
                        if (!recoveredViaMenuLogout) return true
                    }
                }
                if (!hasSolvedCaptchaTokenInDom() && findAndClickEmptyCheckbox()) {
                    setCaptchaNavigationLock(true, getWebViewUrl())
                    stateDetector.markHeartbeat("checkbox_clicked")
                    onLog("Clicked Human Verification checkbox — waiting for Captcha Solver Extension...", false)
                    val clickStart = System.currentTimeMillis()
                    val postBoxDeadline = clickStart + 7_500L
                    while (System.currentTimeMillis() < postBoxDeadline) {
                        checkNotStopped()
                        stateDetector.markHeartbeat("post_checkbox_wait")
                        if (isVerificationSelfieScreen()) {
                            setCaptchaNavigationLock(false)
                            handleVerificationSelfieScreen(onStepChanged = onStepChanged, onLog = onLog)
                            onStepChanged(callerStep)
                            return true
                        }
                        if (isCaptchaChallengeActive() || (isExtensionRecaptchaChallengeVisible() && !isExtensionRecaptchaSolved())) break
                        val solvedNow = hasSolvedCaptchaTokenInDom()
                        if ((solvedNow || System.currentTimeMillis() - clickStart >= 1_500L) && isConfirmHumanScreen()) {
                            onLog("Captcha solved — clicking Continue on Confirm Human screen...", false)
                            if (confirmHumanAndWaitAdvance(callerStep, onStepChanged, onLog)) {
                                return true
                            }
                            setCaptchaNavigationLock(true, getWebViewUrl())
                        }
                        waitTick(95L, adaptive = false)
                    }
                    if (!isCaptchaChallengeActive() && !(isExtensionRecaptchaChallengeVisible() && !isExtensionRecaptchaSolved())) {
                        if (isConfirmHumanStillVisible()) {
                            onLog("Human Verification checkbox settled — clicking Continue...", false)
                            confirmHumanAndWaitAdvance(callerStep, onStepChanged, onLog)
                        }
                        return true
                    }
                }
            }
            val activeForManualWait = isCaptchaChallengeActive() ||
                (isExtensionRecaptchaChallengeVisible() && !isExtensionRecaptchaSolved() && !hasSolvedCaptchaTokenInDom())
            if (activeForManualWait) {
                lastCaptchaChallengeSeenUrl = getWebViewUrl().lowercase()
                setCaptchaNavigationLock(true, lastCaptchaChallengeSeenUrl)
                onStepChanged(AutomationStep.MANUAL_CAPTCHA)
                onLog("Human Verification / Captcha active on Tab $tabNumber — navigation locked until Captcha completes...", false)
                val captchaDeadline = System.currentTimeMillis() + 900_000L
                while (System.currentTimeMillis() < captchaDeadline) {
                    checkNotStopped()
                    stateDetector.markHeartbeat("manual_captcha")
                    delay(180L)
                    val solvedNow = isExtensionRecaptchaSolved() || hasSolvedCaptchaTokenInDom()
                    val stillActive = isCaptchaChallengeActive() ||
                        (!solvedNow && isExtensionRecaptchaChallengeVisible())
                    if (!stillActive) {
                        waitTick(140L, adaptive = false)
                        val reSolved = isExtensionRecaptchaSolved() || hasSolvedCaptchaTokenInDom()
                        val reActive = isCaptchaChallengeActive() ||
                            (!reSolved && isExtensionRecaptchaChallengeVisible())
                        if (!reActive) break
                    } else if (solvedNow) {
                        waitTick(140L, adaptive = false)
                        if (!isCaptchaChallengeActive()) break
                    }
                }
                if (isCaptchaChallengeActive()) {
                    throw IllegalStateException("Timed out waiting for Captcha solve")
                }
                if (isVerificationSelfieScreen()) {
                    setCaptchaNavigationLock(false)
                    handleVerificationSelfieScreen(onStepChanged = onStepChanged, onLog = onLog)
                } else if (isConfirmHumanStillVisible() || isConfirmHumanScreen()) {
                    onLog("Captcha solved — clicking Continue button...", false)
                    confirmHumanAndWaitAdvance(callerStep, onStepChanged, onLog)
                }
                stateDetector.markHeartbeat("captcha_cleared")
                onStepChanged(callerStep)
                onLog("Human Verification / Captcha solved! Continuing in active session...", false)
                return true
            }
            return false
        } finally {
            setCaptchaNavigationLock(false)
        }
        if (recoveredViaMenuLogout && ctx != null) {
            runReloginAndCheckpointFlow(
                ctx = ctx,
                logOutFirst = false,
                targetUrlAfter = targetUrlAfter,
                onStepChanged = onStepChanged,
                onLog = onLog
            )
            return true
        }
        return recoveredViaMenuLogout
    }

    private suspend fun hasOopsErrorDialog(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var dialogs = Array.from(document.querySelectorAll('[role="dialog"], [aria-modal="true"]'));
              var dialogText = dialogs.map(function(d) {
                return (d.innerText || '').replace(/[\u2018\u2019]/g, "'").toLowerCase();
              }).join(' ');
              var src = dialogText || body;
              var hasOops = src.includes('something went wrong') ||
                (src.includes('oops!') && (src.includes('try again') || src.includes('working on getting this fixed'))) ||
                src.includes('we couldn\'t update your contact') ||
                src.includes('couldn\'t add that email') ||
                src.includes('please enter a valid email');
              return JSON.stringify({ oops: hasOops });
            })();
            """.trimIndent()
        )
        return res?.optBoolean("oops") == true
    }

    private suspend fun dismissOopsErrorDialogIfPresent(): Boolean {
        if (!hasOopsErrorDialog()) return false
        val dialogOkTargets = listOf(
            "OK",
            "Ok",
            "[role=\"dialog\"] button",
            "[aria-modal=\"true\"] button",
            "Close",
            "[aria-label*=\"Close\" i]"
        )
        val res = runCatching { clickElement(dialogOkTargets, 750L) }.getOrNull()
        waitTick(160L)
        if (hasOopsErrorDialog() && res != null) {
            val fresh = measureElementCenter(dialogOkTargets)?.takeIf { it.optBoolean("ok") } ?: res
            tapWebViewVerifiedTarget(fresh)
            waitTick(180L)
        }
        return true
    }

    private suspend fun hasSameEmailErrorDialog(): Boolean {
        val res = evalJsJson(
            """
            (function() {
              var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var dialogs = Array.from(document.querySelectorAll('[role="dialog"], [aria-modal="true"]'));
              var dialogText = dialogs.map(function(d) {
                return (d.innerText || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              }).join(' ');
              return JSON.stringify({ src: dialogText || body });
            })();
            """.trimIndent()
        ) ?: return false
        return isSameEmailAddressErrorText(res.optString("src", ""))
    }

    private suspend fun dismissSameEmailErrorDialogIfPresent(): Boolean {
        if (!hasSameEmailErrorDialog()) return false
        val dialogOkTargets = listOf(
            "OK",
            "Ok",
            "[role=\"dialog\"] button",
            "[aria-modal=\"true\"] button",
            "Close",
            "[aria-label*=\"Close\" i]"
        )
        val res = runCatching { clickElement(dialogOkTargets, 750L) }.getOrNull()
        waitTick(180L)
        if (hasSameEmailErrorDialog() && res != null) {
            val fresh = measureElementCenter(dialogOkTargets)?.takeIf { it.optBoolean("ok") } ?: res
            tapWebViewVerifiedTarget(fresh)
            waitTick(200L)
        }
        return true
    }

    private suspend fun runMetaOtpStep(
        ctx: CycleContext,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ) {
        var waitInputDeadline = System.currentTimeMillis() + POLL_ELEMENT_MS
        val rejectedEditEmails = mutableSetOf<String>().apply {
            ctx.initialHotmail.trim().lowercase().takeIf { it.contains("@") }?.let { add(it) }
            ctx.email.trim().lowercase().takeIf { it.contains("@") }?.let { add(it) }
        }
        var tempMailAttempt = 0
        while (System.currentTimeMillis() < waitInputDeadline) {
            checkNotStopped()
            if (lastMainFrameError != null || lastMainFrameHttpStatus >= 500) {
                recoverFromNetworkErrorIfNeeded(onLog)
            }
            val (limited, reason) = detectRateLimitOrBlock()
            if (limited) throw IllegalStateException("Rate limit detected ($reason)")

            if (hasOopsErrorDialog()) {
                dismissOopsErrorDialogIfPresent()
                throw OopsErrorResetException("Meta showed 'Oops! Something went wrong' — restarting Meta Home with a new email")
            }

            if (hasSameEmailErrorDialog()) {
                dismissSameEmailErrorDialogIfPresent()
                getInputValueBySelectors(EMAIL_INPUT_SELECTORS).orEmpty().trim().lowercase()
                    .takeIf { it.contains("@") }?.let { rejectedEditEmails.add(it) }
                ctx.tempMailSwapEmail.trim().lowercase().takeIf { it.contains("@") }?.let { rejectedEditEmails.add(it) }
                ctx.museEmail.trim().lowercase().takeIf { it.contains("@") }?.let { rejectedEditEmails.add(it) }
                ctx.swappedToTempMail = false
                ctx.tempMailSwapEmail = ""
                tempMailAttempt++
                waitInputDeadline = maxOf(waitInputDeadline, System.currentTimeMillis() + 25_000L)
                onLog("Meta reported 'New email address is the same as old email address' — dismissed OK, fetching a new TempMail...", false)
                waitTick(220L)
                continue
            }

            if (isWaitlistVisible()) {
                ctx.metaOtpRequested = false
                onLog("Waitlist screen appeared directly after account confirmation — skipping Muse redirect.", false)
                return
            }
            if (isMetaLoggedInWithoutOtp(allowPostOtpChatPhrases = true)) {
                ctx.metaOtpRequested = false
                onLog("Meta AI logged in directly without OTP — checking Join Waitlist...", false)
                return
            }

            // Hard guard: never interpret Details/Confirm screen as Meta OTP screen!
            if (isDetailsOrConfirmScreenVisible() && !isMetaOtpInputPresent() && !isEditEmailInputVisible()) {
                if (detectDetailsNameNotAllowedError()) {
                    val replacementName = generateDistinctRealisticName(mutableSetOf(ctx.displayName))
                    ctx.displayName = replacementName
                    ctx.username = fillDetailsNameAndReadUsername(replacementName)
                    onLog("Name isn't allowed before OTP — retrying with new name: $replacementName", false)
                    waitTick(200L)
                } else if (detectDetailsUsernameError()) {
                    val activeName = ctx.displayName.ifBlank { generateDistinctRealisticName(mutableSetOf()) }
                    ctx.username = fillDetailsNameAndReadUsername(
                        displayName = activeName,
                        desiredUsername = generateRealisticUsername(activeName),
                        forceReplaceUsername = true
                    )
                    onLog("Username rejected before OTP — retrying with new username: ${ctx.username}", false)
                    waitTick(200L)
                }
                val btnTargets = listOf("Confirm", "Continue", "Send code", "Get code", "Next", "button[type=\"submit\"]")
                if (checkSpinnerBusy(btnTargets)?.optBoolean("busy") == true) {
                    waitWhileButtonOrDialogSpinning(btnTargets, 6_000L) {
                        !isDetailsOrConfirmScreenVisible() || isMetaOtpInputPresent() || isEditEmailInputVisible() ||
                            isConfirmHumanScreen() || isCaptchaChallengeActive() || isVerificationSelfieScreen()
                    }
                    waitInputDeadline = maxOf(waitInputDeadline, System.currentTimeMillis() + POLL_ELEMENT_MS)
                    continue
                }
                val res = runCatching { clickElement(btnTargets, 950L) }.getOrNull()
                waitTick(240L)
                if (!isMetaOtpInputPresent() && !isEditEmailInputVisible() &&
                    !isConfirmHumanScreen() && !isCaptchaChallengeActive() && !isVerificationSelfieScreen() &&
                    checkSpinnerBusy(btnTargets)?.optBoolean("busy") != true && res != null
                ) {
                    val fresh = measureElementCenter(btnTargets)?.takeIf { it.optBoolean("ok") } ?: res
                    tapWebViewVerifiedTarget(fresh)
                    waitTick(260L)
                }
                waitInputDeadline = maxOf(waitInputDeadline, System.currentTimeMillis() + POLL_ELEMENT_MS)
                continue
            }

            val editContactTargets = listOf(
                "Edit mobile number or email address",
                "Edit mobile number or email",
                "Edit number or email",
                "Edit phone or email",
                "Edit mobile or email",
                "Update mobile number or email",
                "Edit mobile number",
                "Edit phone number",
                "Change phone number",
                "Change mobile number",
                "Change number",
                "Use a different number or email",
                "Use email instead",
                "Confirm by email",
                "Edit email",
                "Change email",
                "Use a different email"
            )
            if (isEditEmailInputVisible() ||
                waitForElement(editContactTargets, 80L) != null
            ) {
                repeat(3) {
                    if (isEditEmailInputVisible()) return@repeat
                    val editRes = runCatching { clickElement(editContactTargets, 1_200L) }.getOrNull()
                    waitTick(260L)
                    if (!isEditEmailInputVisible()) {
                        val fresh = measureElementCenter(editContactTargets)?.takeIf {
                            it.optBoolean("ok") && it.optBoolean("onTop", true) && it.optBoolean("enabled", true)
                        } ?: editRes
                        if (fresh != null) {
                            tapWebViewVerifiedTarget(fresh)
                            waitTick(260L)
                        }
                    }
                }
                if (hasOopsErrorDialog()) {
                    dismissOopsErrorDialogIfPresent()
                    throw OopsErrorResetException("Meta showed 'Oops! Something went wrong' — restarting Meta Home with a new credential")
                }
                if (hasSameEmailErrorDialog()) {
                    dismissSameEmailErrorDialogIfPresent()
                    ctx.swappedToTempMail = false
                    ctx.tempMailSwapEmail = ""
                    tempMailAttempt++
                }

                if (isEditEmailInputVisible()) {
                    val preInputVal = getInputValueBySelectors(EMAIL_INPUT_SELECTORS).orEmpty().trim()
                    if (preInputVal.contains("@") && !ctx.swappedToTempMail) {
                        rejectedEditEmails.add(preInputVal.lowercase())
                    }
                    val currentTargetLower = ctx.tempMailSwapEmail.trim().lowercase()
                    if (!ctx.swappedToTempMail ||
                        currentTargetLower.isBlank() ||
                        rejectedEditEmails.contains(currentTargetLower)
                    ) {
                        onLog("Edit mobile number or email detected — fetching fresh TempMail (Priyo/Temp.tf)...", false)
                        var realSession = tempMailClient.generateRealTempMailForAttempt(tempMailAttempt) { isStopped }
                        for (dedupeTry in 1..4) {
                            if (!rejectedEditEmails.contains(realSession.email.trim().lowercase())) break
                            tempMailAttempt++
                            realSession = tempMailClient.generateRealTempMailForAttempt(tempMailAttempt) { isStopped }
                        }
                        val preIds = runCatching {
                            tempMailClient.getInboxMailIds(realSession.email, realSession.token) { isStopped }.toSet()
                        }.getOrDefault(emptySet())

                        ctx.tempMailSwapEmail = realSession.email
                        ctx.savedSignupEmail = realSession.email
                        ctx.email = realSession.email
                        ctx.token = realSession.token
                        ctx.museEmail = realSession.email
                        ctx.museToken = realSession.token
                        ctx.swappedToTempMail = true
                        ctx.emailGeneratedInCycle = true
                        ctx.preOtpMailIds = preIds
                        ctx.preOtpSnapshotTaken = true
                    }

                    val targetTempEmail = ctx.tempMailSwapEmail.ifBlank { ctx.museEmail }
                    val curEditVal = getInputValueBySelectors(EMAIL_INPUT_SELECTORS).orEmpty().trim()
                    if (targetTempEmail.isNotBlank() && !curEditVal.equals(targetTempEmail, ignoreCase = true)) {
                        fillInput(EMAIL_INPUT_SELECTORS, targetTempEmail)
                        waitTick(180L)
                        val verifyVal = getInputValueBySelectors(EMAIL_INPUT_SELECTORS).orEmpty().trim()
                        if (!verifyVal.equals(targetTempEmail, ignoreCase = true)) {
                            fillInput(EMAIL_INPUT_SELECTORS, targetTempEmail)
                            waitTick(160L)
                        }
                    }

                    val submitEditTargets = listOf("Continue", "Save", "Update", "Send code", "Next", "button[type=\"submit\"]")
                    if (checkSpinnerBusy(submitEditTargets)?.optBoolean("busy") == true) {
                        waitWhileButtonOrDialogSpinning(submitEditTargets, 5_500L) {
                            !isEditEmailInputVisible() || hasOopsErrorDialog() ||
                                hasSameEmailErrorDialog() || isWaitlistVisible() || isMetaOtpInputPresent()
                        }
                    }
                    var submittedAtMs = 0L
                    var fallbackTapped = false
                    if (isEditEmailInputVisible() && !hasSameEmailErrorDialog()) {
                        runCatching { clickElement(submitEditTargets, 1_100L) }
                        submittedAtMs = System.currentTimeMillis()
                        waitTick(320L)
                    }

                    // Wait cleanly for Meta's network submit to resolve (single-submit prevents double-posting same email!).
                    // NEVER redirect to Muse AI while still on "What's your mobile number or email address?" or Oops/Same-Email modal!
                    var hitSameEmailError = false
                    val settleDeadline = System.currentTimeMillis() + 7_000L
                    while (System.currentTimeMillis() < settleDeadline) {
                        checkNotStopped()
                        if (hasOopsErrorDialog()) {
                            dismissOopsErrorDialogIfPresent()
                            throw OopsErrorResetException("Meta showed 'Oops! Something went wrong' — restarting Meta Home with a new credential")
                        }
                        if (hasSameEmailErrorDialog()) {
                            dismissSameEmailErrorDialogIfPresent()
                            rejectedEditEmails.add(targetTempEmail.trim().lowercase())
                            getInputValueBySelectors(EMAIL_INPUT_SELECTORS).orEmpty().trim().lowercase()
                                .takeIf { it.contains("@") }?.let { rejectedEditEmails.add(it) }
                            ctx.swappedToTempMail = false
                            ctx.tempMailSwapEmail = ""
                            tempMailAttempt++
                            waitInputDeadline = maxOf(waitInputDeadline, System.currentTimeMillis() + 25_000L)
                            onLog("Same email dialog detected after Continue — dismissed OK, retrying with brand-new TempMail...", false)
                            hitSameEmailError = true
                            break
                        }
                        if (handleHumanVerificationAndCaptcha(AutomationStep.VERIFY_META_OTP, onStepChanged, onLog, ctx = ctx)) {
                            waitTick(180L)
                            continue
                        }
                        if (isWaitlistVisible()) {
                            ctx.metaOtpRequested = false
                            onLog("Waitlist screen appeared after TempMail submit — skipping Muse redirect.", false)
                            return
                        }
                        if (isMetaLoggedInWithoutOtp(allowPostOtpChatPhrases = true)) {
                            ctx.metaOtpRequested = false
                            onLog("Meta AI logged in directly after TempMail submit — continuing...", false)
                            return
                        }
                        if (!isEditEmailInputVisible() && !isDetailsOrConfirmScreenVisible() && isMetaOtpInputPresent()) {
                            waitTick(280L)
                            if (hasOopsErrorDialog()) {
                                dismissOopsErrorDialogIfPresent()
                                throw OopsErrorResetException("Meta showed 'Oops! Something went wrong' on OTP transition")
                            }
                            if (hasSameEmailErrorDialog()) {
                                dismissSameEmailErrorDialogIfPresent()
                                rejectedEditEmails.add(targetTempEmail.trim().lowercase())
                                ctx.swappedToTempMail = false
                                ctx.tempMailSwapEmail = ""
                                tempMailAttempt++
                                waitInputDeadline = maxOf(waitInputDeadline, System.currentTimeMillis() + 25_000L)
                                hitSameEmailError = true
                                break
                            }
                            if (!isEditEmailInputVisible() && !isDetailsOrConfirmScreenVisible() && isMetaOtpInputPresent()) {
                                ctx.metaOtpRequested = true
                                onLog("Updated contact to ${ctx.museEmail} & Meta OTP requested — redirecting to Muse AI (https://muse.ai/)...", false)
                                return
                            }
                        }
                        if (!fallbackTapped &&
                            submittedAtMs > 0L &&
                            System.currentTimeMillis() - submittedAtMs >= 1_800L &&
                            !isPageLoading &&
                            isEditEmailInputVisible() &&
                            checkSpinnerBusy(submitEditTargets)?.optBoolean("busy") != true
                        ) {
                            fallbackTapped = true
                            val fresh = measureElementCenter(submitEditTargets)?.takeIf {
                                it.optBoolean("ok") && it.optBoolean("onTop", true) && it.optBoolean("enabled", true)
                            }
                            if (fresh != null) {
                                tapWebViewVerifiedTarget(fresh)
                            } else {
                                pressEnterOnWebView()
                            }
                            waitTick(280L)
                            continue
                        }
                        waitTick(140L)
                    }
                    if (hitSameEmailError) {
                        waitTick(220L)
                        continue
                    }
                }

                if (hasOopsErrorDialog()) {
                    dismissOopsErrorDialogIfPresent()
                    throw OopsErrorResetException("Meta showed 'Oops! Something went wrong' — restarting Meta Home with a new credential")
                }
                if (hasSameEmailErrorDialog()) {
                    dismissSameEmailErrorDialogIfPresent()
                    ctx.tempMailSwapEmail.trim().lowercase().takeIf { it.contains("@") }?.let { rejectedEditEmails.add(it) }
                    ctx.swappedToTempMail = false
                    ctx.tempMailSwapEmail = ""
                    tempMailAttempt++
                    waitInputDeadline = maxOf(waitInputDeadline, System.currentTimeMillis() + 25_000L)
                }
                continue
            }

            if (!isDetailsOrConfirmScreenVisible() && isMetaOtpInputPresent()) {
                if (!ctx.swappedToTempMail) {
                    // Check up to 2.2s for an Edit mobile number or email button before redirecting to Muse AI
                    val lateEdit = waitForElement(editContactTargets, 2_200L)
                    if (lateEdit != null) {
                        val editClick = runCatching { clickElement(listOf(lateEdit) + editContactTargets, 1_100L) }.getOrNull()
                        waitTick(260L)
                        if (!isEditEmailInputVisible()) {
                            val fresh = measureElementCenter(editContactTargets)?.takeIf {
                                it.optBoolean("ok") && it.optBoolean("onTop", true) && it.optBoolean("enabled", true)
                            } ?: editClick
                            if (fresh != null) {
                                tapWebViewVerifiedTarget(fresh)
                                waitTick(240L)
                            }
                        }
                        continue
                    }
                }
                waitTick(250L)
                if (hasOopsErrorDialog()) {
                    dismissOopsErrorDialogIfPresent()
                    throw OopsErrorResetException("Meta showed 'Oops! Something went wrong' — restarting Meta Home with a new credential")
                }
                if (isDetailsOrConfirmScreenVisible() || isEditEmailInputVisible()) {
                    continue
                }
                if (ctx.museEmail.isBlank()) {
                    val existingTemp = ctx.tempMailSwapEmail.ifBlank {
                        ctx.email.takeIf { tempMailClient.isTempMailDomain(it) } ?: ""
                    }
                    if (existingTemp.isNotBlank()) {
                        ctx.museEmail = existingTemp
                        ctx.museToken = ctx.token
                        ctx.savedSignupEmail = existingTemp
                    }
                }
                ctx.metaOtpRequested = true
                onLog("Meta OTP prompt detected (skipping Meta OTP entry) — redirecting to Muse AI (https://muse.ai/)...", false)
                return
            }

            if (isVerificationSelfieScreen() ||
                isConfirmHumanScreen() || isCaptchaChallengeActive() ||
                isMetaAccountChooserPage() || isUnauthenticatedMetaAiHome() ||
                waitForElement(listOf("Use password", "Use password instead", "Enter password instead", "Log in with password", "Save your login info?"), 45L) != null
            ) {
                onLog("Auth/checkpoint screen detected before OTP — resolving with account email...", false)
                runReloginAndCheckpointFlow(
                    ctx = ctx,
                    logOutFirst = isMetaAccountChooserPage(),
                    targetUrlAfter = null,
                    onStepChanged = onStepChanged,
                    onLog = onLog
                )
                onStepChanged(AutomationStep.VERIFY_META_OTP)
                waitInputDeadline = maxOf(waitInputDeadline, System.currentTimeMillis() + POLL_ELEMENT_MS)
                if (hasOopsErrorDialog()) {
                    dismissOopsErrorDialogIfPresent()
                    throw OopsErrorResetException("Meta showed 'Oops! Something went wrong' after checkpoint")
                }
                if (isWaitlistVisible() || isMetaLoggedInWithoutOtp(allowPostOtpChatPhrases = true)) {
                    ctx.metaOtpRequested = false
                    return
                }
                if (!isEditEmailInputVisible() && !isDetailsOrConfirmScreenVisible() && isMetaOtpInputPresent()) {
                    ctx.metaOtpRequested = true
                    onLog("Meta OTP prompt detected — redirecting to Muse AI (https://muse.ai/)...", false)
                    return
                }
                continue
            }

            if (waitForElement(listOf("Continue as"), 45L) != null && !isMetaAccountChooserPage()) {
                val contAs = runCatching { clickElement(listOf("Continue as", "Continue"), 750L) }.getOrNull()
                waitTick(65L)
                val fresh = measureElementCenter(listOf("Continue as", "Continue"))?.takeIf { it.optBoolean("ok") } ?: contAs
                if (fresh != null && waitForElement(listOf("Continue as"), 45L) != null) {
                    tapWebViewVerifiedTarget(fresh)
                }
                waitInputDeadline = maxOf(waitInputDeadline, System.currentTimeMillis() + POLL_ELEMENT_MS)
                waitTick(70L)
                continue
            }
            if (isDetailsOrConfirmScreenVisible() && !isMetaOtpInputPresent() && !isEditEmailInputVisible()) {
                if (detectDetailsNameNotAllowedError()) {
                    val replacementName = generateDistinctRealisticName(mutableSetOf(ctx.displayName))
                    ctx.displayName = replacementName
                    ctx.username = fillDetailsNameAndReadUsername(replacementName)
                    onLog("Name isn't allowed before OTP — retrying with new name: $replacementName", false)
                    waitTick(200L)
                }
                val btnTargets = listOf("Confirm", "Continue", "Send code", "Get code", "Next", "button[type=\"submit\"]")
                if (checkSpinnerBusy(btnTargets)?.optBoolean("busy") == true) {
                    waitWhileButtonOrDialogSpinning(btnTargets, 6_000L) {
                        !isDetailsOrConfirmScreenVisible() || isMetaOtpInputPresent() || isEditEmailInputVisible()
                    }
                    waitInputDeadline = maxOf(waitInputDeadline, System.currentTimeMillis() + POLL_ELEMENT_MS)
                    continue
                }
                val res = runCatching { clickElement(btnTargets, 750L) }.getOrNull()
                waitTick(180L)
                if (!isMetaOtpInputPresent() && !isEditEmailInputVisible() &&
                    checkSpinnerBusy(btnTargets)?.optBoolean("busy") != true && res != null
                ) {
                    val fresh = measureElementCenter(btnTargets)?.takeIf { it.optBoolean("ok") } ?: res
                    tapWebViewVerifiedTarget(fresh)
                }
                waitInputDeadline = maxOf(waitInputDeadline, System.currentTimeMillis() + POLL_ELEMENT_MS)
                waitTick(140L)
                continue
            }
            waitTick(50L)
        }

        if (hasOopsErrorDialog()) {
            dismissOopsErrorDialogIfPresent()
            throw OopsErrorResetException("Meta showed 'Oops! Something went wrong' before OTP")
        }
        val fallbackUrl = getWebViewUrl()
        val fallbackBody = evalJsString("((document.body && document.body.innerText) || '').toLowerCase()").orEmpty()
        val flowState = WebViewStateDetector.classifyAutomationFlowState(
            url = fallbackUrl,
            lowerBody = fallbackBody,
            hasOtpInput = isMetaOtpInputPresent(),
            hasEmailInput = isEditEmailInputVisible(),
            httpStatus = lastMainFrameHttpStatus
        )
        if ((flowState == AutomationFlowState.META_OTP_REQUIRED || isMetaOtpInputPresent()) &&
            !isEditEmailInputVisible() &&
            !isDetailsOrConfirmScreenVisible()
        ) {
            ctx.metaOtpRequested = true
            onLog("Meta OTP state confirmed — redirecting to Muse AI (https://muse.ai/)...", false)
            return
        }
        if (flowState == AutomationFlowState.JOIN_WAITLIST || flowState == AutomationFlowState.META_LOGGED_IN) {
            ctx.metaOtpRequested = false
            return
        }
        if (isEditEmailInputVisible()) {
            throw OopsErrorResetException("Meta remained on email entry without reaching OTP prompt")
        }
        if (isDetailsOrConfirmScreenVisible()) {
            throw IllegalStateException("Confirm account screen did not advance to Meta OTP prompt")
        }
        throw IllegalStateException("Meta AI OTP or post-signup confirmation screen did not appear")
    }

    private class MuseOtpSessionState(
        var musePreIds: Set<String> = emptySet(),
        var preIdsSnapshotted: Boolean = false,
        var emailSubmitted: Boolean = false,
        var lastOtpEntered: String = "",
        var otpRetryCount: Int = 0,
        var postOtpAuthSkeletonRecoveries: Int = 0,
        var deadline: Long = System.currentTimeMillis() + 240_000L
    )

    private suspend fun runMuseOtpRedirectStep(
        ctx: CycleContext,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ) {
        if (!ctx.metaOtpRequested && (isWaitlistVisible() || isMetaLoggedInWithoutOtp(allowPostOtpChatPhrases = true))) {
            onLog("Meta OTP was not required; advancing to Join Waitlist check...", false)
            return
        }
        if (ctx.museOtpCompleted) return

        // Always preserve the exact TempMail email used on Meta AI (never replace it with a random inbox!)
        val metaTempEmail = ctx.tempMailSwapEmail.ifBlank {
            ctx.email.takeIf { tempMailClient.isTempMailDomain(it) } ?: ""
        }
        if (ctx.museEmail.isBlank() && metaTempEmail.isNotBlank()) {
            ctx.museEmail = metaTempEmail
            ctx.museToken = ctx.token
            onLog("Using Meta AI TempMail on Muse AI: ${ctx.museEmail}", false)
        } else if (ctx.museEmail.isBlank()) {
            onLog("Meta did not use a TempMail — fetching fresh TempMail (Priyo/Temp.tf) for Muse AI...", false)
            val session = tempMailClient.generateRealTempMailForAttempt(0) { isStopped }
            ctx.museEmail = session.email
            ctx.museToken = session.token
            ctx.tempMailSwapEmail = session.email
            onLog("Muse AI TempMail ready: ${ctx.museEmail}", false)
        }

        val museUrl = "https://muse.ai/"
        currentCycleInMuseOrLater = true
        webView?.context?.let { tempMailClient.proxyPool.syncWebViewProxyForTab(it, tabNumber - 1) }
        onLog("Redirecting from Meta OTP to Muse AI ($museUrl)...", false)
        navigateAndWait(museUrl, 130L)

        val initialPreIds = if (ctx.museEmail.isNotBlank()) {
            runCatching {
                tempMailClient.getInboxMailIds(ctx.museEmail, ctx.museToken) { isStopped }.toSet()
            }.getOrDefault(emptySet())
        } else emptySet()
        val state = MuseOtpSessionState(
            musePreIds = initialPreIds,
            preIdsSnapshotted = ctx.museEmail.isNotBlank()
        )

        while (System.currentTimeMillis() < state.deadline) {
            checkNotStopped()
            stateDetector.markHeartbeat("muse_otp_loop")
            if (isWaitlistVisible()) {
                hasCompletedMuseOtpInCycle = true
                if (ctx.museEmail.isNotBlank()) {
                    ctx.savedSignupEmail = ctx.museEmail
                    ctx.email = ctx.museEmail
                }
                ctx.museOtpCompleted = true
                ctx.waitlistHandled = true
                currentCycleWaitlistHandled = true
                onStepChanged(AutomationStep.OPEN_2FA_URL)
                onLog("Join the waitlist for Muse detected — opening $ACCOUNTS_CENTER_TWO_FACTOR_URL immediately...", false)
                navigateWaitlistToAccountsCenter2FaSequence(onLog)
                return
            }
            if (lastMainFrameError != null || lastMainFrameHttpStatus >= 500 || lastMainFrameHttpStatus == 407) {
                recoverFromNetworkErrorIfNeeded(onLog)
            }
            val (limited, reason) = detectRateLimitOrBlock()
            if (limited) throw IllegalStateException("Rate limit detected ($reason)")

            val cookieBtn = waitForElement(
                listOf("Decline optional cookies", "Only allow essential cookies", "Allow all cookies", "Accept all", "Accept cookies"),
                45L
            )
            if (cookieBtn != null) {
                runCatching { clickElement(listOf(cookieBtn), 500L) }
                waitTick(75L)
                continue
            }

            if (handleHumanVerificationAndCaptcha(AutomationStep.MUSE_OTP_REDIRECT, onStepChanged, onLog)) {
                state.deadline = maxOf(state.deadline, System.currentTimeMillis() + 240_000L)
                stateDetector.markHeartbeat("muse_after_human_verif")
                waitTick(90L)
                continue
            }

            if (recoverFromWrongClickNavigation("https://muse.ai/access", onLog)) {
                continue
            }

            if (isPageLoading) {
                waitForLoadingToFinish(3_000L)
            }

            val museState = probeMuseOtpState()
            if (museState == null) {
                waitTick(65L)
                continue
            }

            val curMuseUrl = museState.optString("url", "")
            val hasOtpInput = museState.optBoolean("hasOtpInput")
            val hasOtpPhrase = museState.optBoolean("hasOtpPhrase")
            val hasOtpError = museState.optBoolean("hasOtpError")
            val hasExpiredOrRedError = museState.optBoolean("hasExpiredOrRedError")
            val hasResendBtn = museState.optBoolean("hasResendBtn")
            val hasConfirmBtn = museState.optBoolean("hasConfirmBtn")
            val hasPasswordInput = museState.optBoolean("hasPasswordInput")
            val hasEmailInput = museState.optBoolean("hasEmailInput")
            val hasSignOut = museState.optBoolean("hasSignOut")
            val hasAuthTrigger = museState.optBoolean("hasAuthTrigger")
            val isMetaSignUpCard = museState.optBoolean("isMetaSignUpCard")
            val hasSignUpBtn = museState.optBoolean("hasSignUpBtn")
            val hasContinueEmailBtn = museState.optBoolean("hasContinueEmailBtn")
            val topAuthTrigger = museState.optString("topAuthTrigger", "")
            val isBusySpinner = museState.optBoolean("isBusySpinner")
            val scrollY = museState.optInt("scrollY", 0)

            if (hasExpiredOrRedError || hasOtpError) {
                onLog("Muse AI OTP expired or red error text detected — restarting on Meta to create a new account...", true)
                throw MuseOtpRetryResetException("Muse AI OTP expired or red error text detected")
            }

            val hasSubmittedOtpOrCompleted = (state.emailSubmitted && state.lastOtpEntered.isNotBlank()) || hasCompletedMuseOtpInCycle
            val isPostOtpAuthChallenge = hasSubmittedOtpOrCompleted && (
                isMetaAccountChooserPage() ||
                    hasPasswordInput ||
                    isConfirmHumanScreen() ||
                    isCaptchaChallengeActive() ||
                    isVerificationSelfieScreen() ||
                    waitForElement(listOf("Enter password instead", "Use password instead", "Use password"), 35L) != null ||
                    curMuseUrl.contains("checkpoint") ||
                    curMuseUrl.contains("auth.meta.com")
                )

            if (isPostOtpAuthChallenge) {
                handleMusePostOtpChallenge(ctx, state, hasPasswordInput, onStepChanged, onLog)
                continue
            }

            val accountsCenter2FaVisible = curMuseUrl.contains("accountscenter.meta.com") &&
                waitForElement(
                    listOf(
                        "Set up extra protection for your Meta Account",
                        "Get started",
                        "Two-factor authentication",
                        "Add additional method",
                        "Text message (SMS) or WhatsApp",
                        "Authentication app"
                    ),
                    35L
                ) != null
            if (shouldAdvanceOutOfMuseOtpToAccountsCenter(
                    url = curMuseUrl,
                    otpSubmitted = state.emailSubmitted && state.lastOtpEntered.isNotBlank(),
                    otpCompleted = ctx.museOtpCompleted || hasCompletedMuseOtpInCycle,
                    waitlistHandled = ctx.waitlistHandled || currentCycleWaitlistHandled,
                    accountsCenter2FaUiVisible = accountsCenter2FaVisible
                )
            ) {
                hasCompletedMuseOtpInCycle = true
                if (ctx.museEmail.isNotBlank()) {
                    ctx.savedSignupEmail = ctx.museEmail
                    ctx.email = ctx.museEmail
                }
                ctx.museOtpCompleted = true
                ctx.waitlistHandled = true
                currentCycleWaitlistHandled = true
                onStepChanged(AutomationStep.OPEN_2FA_URL)
                onLog("Accounts Center already active ($curMuseUrl) — advancing directly to 2FA setup...", false)
                if (!curMuseUrl.contains("two_factor") && !curMuseUrl.contains("contact_points")) {
                    navigateWaitlistToAccountsCenter2FaSequence(onLog)
                }
                return
            }

            if (!captchaNavigationLockActive &&
                !isCaptchaChallengeActive() &&
                !isConfirmHumanScreen() &&
                !isSafeOtpTargetUrl(curMuseUrl, requireMuseHost = true) &&
                curMuseUrl.startsWith("http")
            ) {
                if (!(state.emailSubmitted && state.lastOtpEntered.isNotBlank() && (curMuseUrl.contains("auth.meta.com") || curMuseUrl.contains("checkpoint")))) {
                    val targetStayUrl = if (state.emailSubmitted && state.lastOtpEntered.isNotBlank()) "https://muse.ai/access" else museUrl
                    onLog("Off muse.ai ($curMuseUrl) — returning strictly into Muse AI session so flow stays in Muse AI...", false)
                    navigateAndWait(targetStayUrl, 120L)
                    continue
                }
            }

            val onWaitlistNow = isWaitlistVisible()
            val onMuseReadyScreen = onWaitlistNow || isMuseLoggedInOrWaitlistOnMuseHost()
            if ((onWaitlistNow || state.emailSubmitted) && !hasOtpInput && !hasOtpPhrase && !hasConfirmBtn && !hasEmailInput && !hasOtpError && !hasExpiredOrRedError && !hasPasswordInput &&
                (onMuseReadyScreen || hasSignOut || (!hasAuthTrigger && state.lastOtpEntered.isNotBlank()))
            ) {
                hasCompletedMuseOtpInCycle = true
                if (!onWaitlistNow) {
                    waitForMusePostOtpVideoAndLoadToSettle(onStepChanged, onLog)
                    if (handleHumanVerificationAndCaptcha(AutomationStep.MUSE_OTP_REDIRECT, onStepChanged, onLog)) {
                        state.deadline = maxOf(state.deadline, System.currentTimeMillis() + 240_000L)
                        waitTick(90L)
                        continue
                    }
                }
                val settledUrl = getWebViewUrl().lowercase()
                if (isMetaAccountChooserPage() ||
                    waitForElement(listOf("Enter password instead", "Use password instead", "Use password", "input[type=\"password\"]"), 40L) != null
                ) {
                    continue
                }
                if (ctx.museEmail.isNotBlank()) {
                    ctx.savedSignupEmail = ctx.museEmail
                    ctx.email = ctx.museEmail
                }
                ctx.museOtpCompleted = true
                if (settledUrl.contains("accountscenter.meta.com")) {
                    ctx.waitlistHandled = true
                    currentCycleWaitlistHandled = true
                    onStepChanged(AutomationStep.OPEN_2FA_URL)
                    if (!settledUrl.contains("two_factor") && !settledUrl.contains("contact_points")) {
                        navigateWaitlistToAccountsCenter2FaSequence(onLog)
                    }
                    return
                }
                if (onWaitlistNow || isWaitlistVisible()) {
                    ctx.waitlistHandled = true
                    currentCycleWaitlistHandled = true
                    onStepChanged(AutomationStep.OPEN_2FA_URL)
                    onLog("Join the waitlist for Muse detected — force-opening $ACCOUNTS_CENTER_TWO_FACTOR_URL within 1s...", false)
                    navigateWaitlistToAccountsCenter2FaSequence(onLog)
                    return
                }
                if (!settledUrl.contains("muse.ai") && !settledUrl.contains("accountscenter.meta.com")) {
                    onLog("Returning inside Muse AI after Captcha / Photo Upload (auth.meta.com blocked)...", false)
                    navigateAndWait("https://muse.ai/access", 160L)
                    continue
                }
                onLog("Muse AI OTP & Human Verification completed inside Muse AI (Meta AI redirect blocked).", false)
                return
            }

            if (!hasEmailInput && !hasOtpInput && !hasOtpPhrase) {
                if (scrollY > 90 && (isMetaSignUpCard || topAuthTrigger.isNotBlank() || !hasAuthTrigger)) {
                    evalJs("window.scrollTo(0, 0);")
                    waitTick(40L, adaptive = false)
                }
                if (isMetaSignUpCard && hasSignUpBtn) {
                    val signUpBtnBusy = museState.optBoolean("isSignUpBtnBusy")
                    if (shouldSkipMuseActionForSpinner(isPageLoading, signUpBtnBusy, false)) {
                        waitTick(75L, adaptive = false)
                        continue
                    }
                    clickMuseSignUpCardResilient(onLog, maxAttempts = 3)
                    val settleDeadline = System.currentTimeMillis() + 1_100L
                    while (System.currentTimeMillis() < settleDeadline) {
                        checkNotStopped()
                        if (handleHumanVerificationAndCaptcha(AutomationStep.MUSE_OTP_REDIRECT, onStepChanged, onLog)) {
                            state.deadline = maxOf(state.deadline, System.currentTimeMillis() + 240_000L)
                            break
                        }
                        if (isWaitlistVisible()) break
                        val afterProbe = probeMuseOtpState()
                        if (afterProbe != null && (
                                afterProbe.optBoolean("hasExpiredOrRedError") ||
                                    afterProbe.optBoolean("hasOtpError") ||
                                    afterProbe.optBoolean("hasEmailInput") ||
                                    afterProbe.optBoolean("hasOtpInput") ||
                                    afterProbe.optBoolean("hasOtpPhrase") ||
                                    afterProbe.optBoolean("hasSignOut") ||
                                    !afterProbe.optBoolean("isMetaSignUpCard")
                                )
                        ) {
                            break
                        }
                        waitTick(75L, adaptive = false)
                    }
                    continue
                }
                if (isBusySpinner || isPageLoading) {
                    waitTick(90L, adaptive = false)
                    continue
                }
                if (hasContinueEmailBtn) {
                    for (emailTry in 1..2) {
                        val clickRes = clickMuseTopAuthControl("email")
                        waitTick(75L, adaptive = false)
                        if (isConfirmHumanScreen() ||
                            isCaptchaChallengeActive() ||
                            isExtensionRecaptchaChallengeVisible() ||
                            isWaitlistVisible() ||
                            isPageLoading ||
                            waitForElement(EMAIL_INPUT_SELECTORS, 55L) != null
                        ) {
                            break
                        }
                        val freshEmailBtn = measureElementCenterNoScroll(
                            listOf("Continue with email", "Sign in with email", "Use email")
                        )?.takeIf { it.optBoolean("ok") && it.optBoolean("onTop", true) } ?: clickRes?.takeIf { it.optBoolean("ok") }
                        if (freshEmailBtn != null) {
                            tapWebViewVerifiedTarget(freshEmailBtn)
                            waitTick(85L, adaptive = false)
                        }
                        if (waitForElement(EMAIL_INPUT_SELECTORS, 45L) != null) break
                    }
                    val waitEnd = System.currentTimeMillis() + 520L
                    while (System.currentTimeMillis() < waitEnd) {
                        checkNotStopped()
                        if (handleHumanVerificationAndCaptcha(AutomationStep.MUSE_OTP_REDIRECT, onStepChanged, onLog)) {
                            state.deadline = maxOf(state.deadline, System.currentTimeMillis() + 240_000L)
                            break
                        }
                        if (waitForElement(EMAIL_INPUT_SELECTORS, 40L) != null) break
                        waitTick(65L, adaptive = false)
                    }
                    continue
                }
                if (topAuthTrigger.isNotBlank()) {
                    for (topTry in 1..2) {
                        val topRes = clickMuseTopAuthControl("top")
                        waitTick(80L, adaptive = false)
                        if (isConfirmHumanScreen() ||
                            isCaptchaChallengeActive() ||
                            isExtensionRecaptchaChallengeVisible() ||
                            isWaitlistVisible() ||
                            isPageLoading ||
                            waitForElement(EMAIL_INPUT_SELECTORS, 45L) != null
                        ) {
                            break
                        }
                        val freshTop = measureElementCenterNoScroll(
                            listOf("Continue with email", "Sign in with email", "Sign up", "Get started", "Sign in", "Log in")
                        )?.takeIf { it.optBoolean("ok") && it.optBoolean("onTop", true) } ?: topRes?.takeIf { it.optBoolean("ok") }
                        if (freshTop != null) {
                            tapWebViewVerifiedTarget(freshTop)
                            waitTick(90L, adaptive = false)
                        }
                        val reProbe = probeMuseOtpState()
                        if (reProbe == null || reProbe.optString("topAuthTrigger", "") != topAuthTrigger) break
                    }
                    waitTick(110L, adaptive = false)
                    continue
                }
                waitTick(100L, adaptive = false)
                continue
            }

            if (hasEmailInput && (!state.emailSubmitted || (!hasOtpInput && !hasOtpPhrase))) {
                handleMuseEmailSubmitStep(ctx, state, hasPasswordInput, onLog)
                continue
            }

            if (hasPasswordInput && !hasEmailInput && !hasOtpInput) {
                fillPasswordFieldIfVisible()
                waitTick(60L)
                val submitTargets = listOf("Continue", "Sign in", "Log in", "Next", "Submit", "button[type=\"submit\"]")
                val res = runCatching { clickElement(submitTargets, 750L) }.getOrNull()
                waitTick(150L, adaptive = false)
                if (res != null) {
                    val fresh = measureElementCenter(submitTargets)?.takeIf { it.optBoolean("ok") } ?: res
                    tapWebViewVerifiedTarget(fresh)
                }
                waitTick(140L, adaptive = false)
                continue
            }

            if (hasOtpInput || hasOtpPhrase) {
                val done = handleMuseOtpEntryAndConfirm(ctx, state, museUrl, hasOtpInput, hasOtpPhrase, hasOtpError || hasExpiredOrRedError, onStepChanged, onLog)
                if (done) return
                continue
            }

            waitTick(95L, adaptive = false)
        }

        throw MuseOtpRetryResetException("Timed out completing Muse AI OTP & Human Verification")
    }

    private suspend fun clickMuseSignUpCardResilient(
        onLog: (String, Boolean) -> Unit,
        maxAttempts: Int = 3
    ): Boolean {
        onLog("Muse 'Sign up with your Meta Account' detected — clicking Sign up immediately...", false)
        for (attempt in 1..maxAttempts) {
            checkNotStopped()
            if (isConfirmHumanScreen() ||
                isCaptchaChallengeActive() ||
                isExtensionRecaptchaChallengeVisible() ||
                isWaitlistVisible() ||
                isMetaAccountChooserPage()
            ) {
                return true
            }
            val urlNow = getWebViewUrl().lowercase()
            if (urlNow.contains("accountscenter.meta.com") || urlNow.contains("auth.meta.com")) {
                return true
            }
            val preProbe = probeMuseOtpState()
            if (preProbe != null && (!preProbe.optBoolean("isMetaSignUpCard") || !preProbe.optBoolean("hasSignUpBtn"))) {
                return true
            }
            if (isPageLoading || preProbe?.optBoolean("isSignUpBtnBusy") == true) {
                waitTick(70L, adaptive = false)
                continue
            }
            val signUpClick = clickMuseTopAuthControl("signup")
            waitTick(55L, adaptive = false)
            if (isConfirmHumanScreen() ||
                isCaptchaChallengeActive() ||
                isExtensionRecaptchaChallengeVisible() ||
                isWaitlistVisible() ||
                isMetaAccountChooserPage() ||
                isPageLoading
            ) {
                return true
            }
            val midProbe = probeMuseOtpState()
            if (midProbe != null && (!midProbe.optBoolean("isMetaSignUpCard") || !midProbe.optBoolean("hasSignUpBtn"))) {
                return true
            }
            val measured = measureElementCenterNoScroll(listOf("Sign up"))?.takeIf {
                it.optBoolean("ok") &&
                    it.optBoolean("onTop", true) &&
                    isExactMuseSignUpButtonLabel(it.optString("text", ""))
            }
            val tapTarget = measured ?: signUpClick?.takeIf { it.optBoolean("ok") }
            if (tapTarget != null) {
                tapWebViewVerifiedTarget(tapTarget)
                waitTick(85L, adaptive = false)
            }
            if (isConfirmHumanScreen() ||
                isCaptchaChallengeActive() ||
                isExtensionRecaptchaChallengeVisible() ||
                isWaitlistVisible() ||
                isMetaAccountChooserPage() ||
                isPageLoading
            ) {
                return true
            }
            val postProbe = probeMuseOtpState()
            if (postProbe == null || !postProbe.optBoolean("isMetaSignUpCard") || !postProbe.optBoolean("hasSignUpBtn")) {
                return true
            }
            if (attempt < maxAttempts) {
                onLog("Muse 'Sign up' click missed — retrying tap (${attempt + 1}/$maxAttempts)...", false)
                waitTick(65L, adaptive = false)
            }
        }
        return false
    }

    private suspend fun clickMuseTopAuthControl(mode: String): JSONObject? = evalJsJson(
        """
        (function() {
          $JS_SCROLL_IF_NEEDED
          var mode = '$mode';
          var sy = window.scrollY || window.pageYOffset || 0;
          var vv = window.visualViewport;
          var ox = vv ? (vv.offsetLeft || 0) : 0;
          var oy = vv ? (vv.offsetTop || 0) : 0;
          var iw = (vv && vv.width > 0) ? vv.width : (window.innerWidth || 400);
          var ih = (vv && vv.height > 0) ? vv.height : (window.innerHeight || 800);
          var maxDocY = Math.max(ih * 1.55, 1300);
          var roots = [document];
          var queryDeep = function(sel) {
            var out = [];
            var visit = function(root) {
              if (!root || typeof root.querySelectorAll !== 'function') return;
              if (roots.indexOf(root) < 0) roots.push(root);
              try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
              var all = root.querySelectorAll('*');
              for (var i = 0; i < Math.min(all.length, 320); i++) {
                if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                if (all[i] && all[i].tagName === 'IFRAME') {
                  try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                }
              }
            };
            visit(document);
            return out;
          };
          var getFrameOffset = function(doc) {
            var fx = 0, fy = 0;
            var curWin = doc ? doc.defaultView : null;
            while (curWin && curWin !== window && curWin.frameElement) {
              try {
                var fr = curWin.frameElement.getBoundingClientRect();
                fx += fr.left;
                fy += fr.top;
                curWin = curWin.parent;
              } catch(e) { break; }
            }
            return { x: fx, y: fy };
          };
          var isVis = function(el) {
            if (!el || !el.isConnected || el.disabled || el.getAttribute('aria-disabled') === 'true') return false;
            if (el.closest && el.closest('[aria-hidden="true"], [inert], [aria-disabled="true"]')) return false;
            var cur = el;
            while (cur && cur.nodeType === 1) {
              var st = window.getComputedStyle(cur);
              if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
              if (st.pointerEvents === 'none') return false;
              cur = cur.parentElement;
            }
            var r = el.getBoundingClientRect();
            return r && r.width >= 20 && r.height >= 18;
          };
          var blockedWords = ['use another account', 'learn more', 'privacy', 'terms', 'cookie', 'sign out', 'log out', 'pricing', 'about', 'help', 'support', 'blog', 'faq', 'docs', 'legal', 'careers', 'contact'];
          var rawInteractive = queryDeep('button, [role="button"], a, input[type="submit"], [tabindex]:not([tabindex="-1"]), label');
          var items = rawInteractive.filter(isVis).map(function(el) {
            var t = (el.innerText || el.textContent || el.value || el.getAttribute('aria-label') || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').trim().toLowerCase();
            var href = (el.getAttribute('href') || '').toLowerCase();
            var r = el.getBoundingClientRect();
            var fo = getFrameOffset(el.ownerDocument || document);
            return { el: el, t: t, href: href, r: r, docTop: r.top + fo.y + sy };
          }).filter(function(item) {
            if (!item.t || item.docTop > maxDocY || item.docTop < -40) return false;
            if (blockedWords.some(function(w) { return item.t.indexOf(w) >= 0; })) return false;
            if (item.href && (item.href.indexOf('/pricing') >= 0 || item.href.indexOf('/about') >= 0 || item.href.indexOf('/blog') >= 0 || item.href.indexOf('/faq') >= 0 || item.href.indexOf('/help') >= 0 || item.href.indexOf('/privacy') >= 0 || item.href.indexOf('/terms') >= 0 || item.href.indexOf('/legal') >= 0)) return false;
            return true;
          });
          var pick = null;
          if (mode === 'email') {
            pick = items.find(function(x) {
              return x.t.indexOf('continue with email') >= 0 || x.t.indexOf('sign in with email') >= 0 ||
                x.t.indexOf('use email') >= 0 || x.t.indexOf('log in with email') >= 0;
            });
          } else if (mode === 'signup') {
            pick = items.find(function(x) { return x.t === 'sign up'; }) ||
              items.find(function(x) { return x.t.indexOf('sign up') === 0 && x.t.indexOf('meta account') < 0; }) ||
              items.find(function(x) { return x.t === 'continue'; });
            if (!pick) {
              var leafHits = queryDeep('div, span, p, strong').filter(isVis).map(function(el) {
                var target = (el.closest && el.closest('button, [role="button"], a, [tabindex]:not([tabindex="-1"]), input[type="submit"]')) || el;
                var t = (target.innerText || target.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                var r = target.getBoundingClientRect();
                var fo = getFrameOffset(target.ownerDocument || document);
                return { el: target, t: t, href: '', r: r, docTop: r.top + fo.y + sy };
              }).filter(function(item) {
                return (item.t === 'sign up' || item.t === 'continue') && item.docTop >= -40 && item.docTop <= maxDocY && item.r.height <= 96;
              });
              if (leafHits.length > 0) pick = leafHits[leafHits.length - 1];
            }
          } else {
            pick = items.find(function(x) {
              return x.t.indexOf('continue with email') >= 0 || x.t.indexOf('sign in with email') >= 0 || x.t.indexOf('use email') >= 0;
            }) || items.find(function(x) {
              return x.t === 'sign up' || x.t === 'get started' || x.t === 'sign in' || x.t === 'log in' || x.t === 'login' || x.t === 'continue';
            });
          }
          if (!pick) return JSON.stringify({ ok: false });
          var el = pick.el;
          try { el.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'nearest' }); } catch(e) { scrollIfOffscreen(el); }
          var r = el.getBoundingClientRect();
          if (r.top < 8 || r.bottom > ih - 8) {
            scrollIfOffscreen(el);
            r = el.getBoundingClientRect();
          } else {
            resetHorizontalDrift(el);
            r = el.getBoundingClientRect();
          }
          var doc = el.ownerDocument || document;
          var win = doc.defaultView || window;
          var fo = getFrameOffset(doc);
          var localCx = r.left + r.width / 2;
          var localCy = r.top + r.height / 2;
          var topEl = null;
          try { topEl = doc.elementFromPoint(localCx, localCy); } catch(e) {}
          var onTop = !topEl || el === topEl || el.contains(topEl) || topEl.contains(el);
          var opts = { bubbles: true, cancelable: true, composed: true, view: win, clientX: localCx, clientY: localCy, button: 0 };
          try { el.focus({ preventScroll: true }); } catch(e) {}
          try {
            if (typeof win.Touch !== 'undefined' && typeof win.TouchEvent !== 'undefined') {
              var tObj = new win.Touch({ identifier: 1, target: el, clientX: localCx, clientY: localCy, pageX: localCx + win.scrollX, pageY: localCy + win.scrollY });
              el.dispatchEvent(new win.TouchEvent('touchstart', { bubbles: true, cancelable: true, composed: true, touches: [tObj], targetTouches: [tObj], changedTouches: [tObj] }));
              el.dispatchEvent(new win.TouchEvent('touchend', { bubbles: true, cancelable: true, composed: true, touches: [], targetTouches: [], changedTouches: [tObj] }));
            }
          } catch(e) {}
          try { el.dispatchEvent(new win.PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
          try { el.dispatchEvent(new win.MouseEvent('mousedown', opts)); } catch(e) {}
          try { el.dispatchEvent(new win.PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
          try { el.dispatchEvent(new win.MouseEvent('mouseup', opts)); } catch(e) {}
          try { el.click(); } catch(e) {}
          var absCx = localCx + fo.x - ox;
          var absCy = localCy + fo.y - oy;
          return JSON.stringify({
            ok: true,
            onTop: onTop,
            label: pick.t,
            cx: absCx,
            cy: absCy,
            left: r.left + fo.x - ox,
            top: r.top + fo.y - oy,
            right: r.right + fo.x - ox,
            bottom: r.bottom + fo.y - oy,
            iw: iw,
            ih: ih
          });
        })();
        """.trimIndent()
    )

    private suspend fun probeMuseOtpState(): JSONObject? = evalJsJson(
        """
        (function() {
          $JS_DETECT_MUSE_EXPIRED_OR_RED_ERROR
          var u = (window.location.href || '').toLowerCase();
          var sy = Math.round(window.scrollY || window.pageYOffset || 0);
          var vv = window.visualViewport;
          var ih = (vv && vv.height > 0) ? vv.height : (window.innerHeight || 800);
          var maxDocY = Math.max(ih * 1.55, 1300);
          var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
          var roots = [document];
          var queryDeep = function(sel) {
            var out = [];
            var visit = function(root) {
              if (!root || typeof root.querySelectorAll !== 'function') return;
              if (roots.indexOf(root) < 0) roots.push(root);
              try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
              var all = root.querySelectorAll('*');
              for (var i = 0; i < Math.min(all.length, 280); i++) {
                if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                if (all[i] && all[i].tagName === 'IFRAME') {
                  try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                }
              }
            };
            visit(document);
            return out;
          };
          var isVis = function(el) {
            if (!el || !el.isConnected) return false;
            if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
            var cur = el;
            while (cur && cur.nodeType === 1) {
              var st = window.getComputedStyle(cur);
              if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
              cur = cur.parentElement;
            }
            var r = el.getBoundingClientRect();
            return r && r.width > 8 && r.height > 8;
          };
          var inputs = queryDeep('input:not([type="hidden"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"]):not([type="search"]):not([type="file"])')
            .filter(function(el) { return isVis(el) && !el.disabled && !el.readOnly; });
          var smallBoxes = inputs.filter(function(el) {
            var t = (el.type || '').toLowerCase();
            var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
            var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
            if (t === 'email' || ac === 'email' || ac === 'username' || meta.includes('email')) return false;
            var r = el.getBoundingClientRect();
            return r && r.width <= 120 && r.height <= 120;
          });
          var hasMultiDigitBoxes = smallBoxes.length >= 4;
          var isOtpField = function(el) {
            var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
            var im = (el.getAttribute('inputmode') || '').toLowerCase();
            var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
            return ac === 'one-time-code' || el.maxLength === 1 || el.maxLength === 6 || im === 'numeric' || im === 'decimal' ||
              meta.includes('code') || meta.includes('otp') || meta.includes('passcode') || meta.includes('verification') || meta.includes('digit') || meta.includes('pin') ||
              (hasMultiDigitBoxes && smallBoxes.indexOf(el) >= 0);
          };
          var hasOtpInput = inputs.some(isOtpField);
          var hasPasswordInput = inputs.some(function(el) { return (el.type || '').toLowerCase() === 'password'; });
          var hasEmailInput = inputs.some(function(el) {
            var t = (el.type || '').toLowerCase();
            var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
            var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
            return !isOtpField(el) && t !== 'password' && (t === 'email' || ac === 'email' || meta.includes('email') || meta.includes('username'));
          });
          var btns = queryDeep('a, button, [role="button"], input[type="submit"], [tabindex="0"]').filter(isVis);
          var btnInfos = btns.map(function(b) {
            var t = (b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').trim().toLowerCase();
            var r = b.getBoundingClientRect();
            return { el: b, t: t, docTop: r.top + sy };
          });
          var btnTexts = btnInfos.map(function(x) { return x.t; });
          var topBtnInfos = btnInfos.filter(function(x) { return x.docTop >= -40 && x.docTop <= maxDocY; });
          var topBtnTexts = topBtnInfos.map(function(x) { return x.t; });
          var hasSignOut = btnTexts.some(function(t) { return t === 'sign out' || t === 'log out' || t === 'logout'; }) ||
            body.includes('sign out') || body.includes('log out') || body.includes('my library') || body.includes('upload video');
          var isMetaSignUpCard = u.includes('muse.ai') && (
            body.includes('sign up with your meta account') ||
            body.includes('log in with your meta account') ||
            body.includes('1 profile will have access to muse') ||
            (body.includes('gets it done for you') && body.includes('sign up')) ||
            body.includes('use another account')
          );
          var signUpBtnInfo = topBtnInfos.find(function(x) {
            return x.t === 'sign up' || (x.t.indexOf('sign up') === 0 && !x.t.includes('meta account')) || x.t === 'continue';
          });
          var hasSignUpTextLeaf = isMetaSignUpCard && !signUpBtnInfo && queryDeep('div, span, p, strong').some(function(el) {
            if (!isVis(el)) return false;
            var t = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
            return t === 'sign up';
          });
          var hasSignUpBtn = !!signUpBtnInfo || hasSignUpTextLeaf;
          var isSignUpBtnBusy = !!(signUpBtnInfo && signUpBtnInfo.el && (
            signUpBtnInfo.el.disabled ||
            signUpBtnInfo.el.getAttribute('aria-disabled') === 'true' ||
            signUpBtnInfo.el.getAttribute('aria-busy') === 'true' ||
            (signUpBtnInfo.el.querySelector && signUpBtnInfo.el.querySelector('[role="progressbar"], [aria-busy="true"], [class*="spinner" i]'))
          ));
          var hasContinueEmailBtn = topBtnTexts.some(function(t) {
            return t.includes('continue with email') || t.includes('sign in with email') || t.includes('use email') || t.includes('log in with email');
          });
          var topAuthTrigger = topBtnTexts.find(function(t) {
            return t.includes('continue with email') || t.includes('sign in with email') || t.includes('use email') ||
              t === 'sign up' || t === 'get started' || t === 'sign in' || t === 'log in' || t === 'login' || t === 'continue';
          }) || '';
          var hasAuthTrigger = topAuthTrigger.length > 0 || isMetaSignUpCard;
          var hasConfirmBtn = btns.some(function(b) {
            var t = (b.innerText || b.textContent || b.value || '').replace(/\s+/g, ' ').trim().toLowerCase();
            return t === 'confirm' || t === 'verify' || t === 'use password instead';
          });
          var visibleSpinners = queryDeep('[role="progressbar"], [aria-busy="true"], [data-visualcompletion="loading-state"], [class*="spinner" i]').filter(isVis);
          var isBusySpinner = visibleSpinners.some(function(sp) {
            if (isMetaSignUpCard && hasSignUpBtn) {
              var sr = sp.getBoundingClientRect();
              if (sr && sr.width <= 44 && sr.height <= 44) return false;
            }
            return true;
          });
          var hasOtpPhrase = body.includes('enter your code') || body.includes('enter code') || body.includes('enter the code') ||
            body.includes('verification code') || body.includes('check your email') || body.includes('to confirm your account') ||
            body.includes('we emailed you') || body.includes('sent a code') || body.includes('resend code') ||
            body.includes('one-time code') || body.includes('passcode') || body.includes('6-digit') ||
            body.includes('use password instead') || body.includes('remember this device') || body.includes('otp');
          var hasExpiredOrRedError = detectMuseExpiredOrRedError(body, roots);
          var hasOtpError = hasExpiredOrRedError || body.includes('invalid code') || body.includes('incorrect code') ||
            body.includes('wrong code') || body.includes('expired code') || body.includes('otp expired') ||
            body.includes('code is invalid') || body.includes('code has expired') ||
            body.includes('does not match') || body.includes('verification failed');
          var hasResendBtn = btnTexts.some(function(t) {
            return t.includes('resend') || t.includes('send again') || t.includes('new code');
          });
          return JSON.stringify({
            url: u,
            scrollY: sy,
            hasOtpInput: hasOtpInput,
            hasOtpPhrase: hasOtpPhrase,
            hasOtpError: hasOtpError,
            hasExpiredOrRedError: hasExpiredOrRedError,
            hasResendBtn: hasResendBtn,
            hasConfirmBtn: hasConfirmBtn,
            hasPasswordInput: hasPasswordInput,
            hasEmailInput: hasEmailInput,
            hasSignOut: hasSignOut,
            hasAuthTrigger: hasAuthTrigger,
            isMetaSignUpCard: isMetaSignUpCard,
            hasSignUpBtn: hasSignUpBtn,
            isSignUpBtnBusy: isSignUpBtnBusy,
            hasContinueEmailBtn: hasContinueEmailBtn,
            topAuthTrigger: topAuthTrigger,
            isBusySpinner: isBusySpinner
          });
        })();
        """.trimIndent()
    )

    private suspend fun handleMusePostOtpChallenge(
        ctx: CycleContext,
        state: MuseOtpSessionState,
        hasPasswordInput: Boolean,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ) {
        hasCompletedMuseOtpInCycle = true
        if (isMetaAccountChooserPage() || hasPasswordInput ||
            waitForElement(listOf("Enter password instead", "Use password instead", "Use password"), 35L) != null
        ) {
            onLog("Post-OTP Meta login screen detected — selecting account -> Enter password instead -> password...", false)
            runReloginAndCheckpointFlow(
                ctx = ctx,
                logOutFirst = false,
                targetUrlAfter = null,
                onStepChanged = onStepChanged,
                onLog = onLog
            )
            onStepChanged(AutomationStep.MUSE_OTP_REDIRECT)
        }
        if (handleHumanVerificationAndCaptcha(AutomationStep.MUSE_OTP_REDIRECT, onStepChanged, onLog)) {
            state.deadline = maxOf(state.deadline, System.currentTimeMillis() + 240_000L)
            val postVerifDeadline = System.currentTimeMillis() + 2_500L
            while (System.currentTimeMillis() < postVerifDeadline) {
                checkNotStopped()
                if (isVerificationSelfieScreen()) {
                    handleVerificationSelfieScreen(onStepChanged = onStepChanged, onLog = onLog)
                    onStepChanged(AutomationStep.MUSE_OTP_REDIRECT)
                    break
                }
                if (isConfirmHumanScreen() || isConfirmHumanStillVisible()) {
                    if (confirmHumanAndWaitAdvance(AutomationStep.MUSE_OTP_REDIRECT, onStepChanged, onLog)) {
                        break
                    }
                }
                val uNow = getWebViewUrl().lowercase()
                if (uNow.contains("muse.ai") || uNow.contains("accountscenter.meta.com") || isMetaAiDestinationUrl(uNow)) break
                if (!isPageLoading && System.currentTimeMillis() >= postVerifDeadline - 1_200L) break
                waitTick(140L)
            }
            if (isMetaAccountChooserPage() ||
                waitForElement(EMAIL_INPUT_SELECTORS + listOf("input[type=\"password\"]", "Enter password instead", "Use password instead"), 45L) != null
            ) {
                onLog("Re-authenticating after Human Verification logout...", false)
                runReloginAndCheckpointFlow(
                    ctx = ctx,
                    logOutFirst = false,
                    targetUrlAfter = null,
                    onStepChanged = onStepChanged,
                    onLog = onLog
                )
                onStepChanged(AutomationStep.MUSE_OTP_REDIRECT)
            }
        }
        val afterChallengeUrl = getWebViewUrl().lowercase()
        if (isMetaAiDestinationUrl(afterChallengeUrl) &&
            !isVerificationSelfieScreen() &&
            !isConfirmHumanScreen() &&
            !isConfirmHumanStillVisible() &&
            !isCaptchaChallengeActive() &&
            !isExtensionRecaptchaChallengeVisible() &&
            !captchaNavigationLockActive
        ) {
            onLog("Post-OTP check finished — staying inside Muse AI (blocking Meta AI redirect)...", false)
            navigateAndWait("https://muse.ai/access", 200L)
            return
        }
        if ((afterChallengeUrl.contains("auth.meta.com") || afterChallengeUrl.contains("checkpoint")) &&
            !isVerificationSelfieScreen() &&
            !isConfirmHumanScreen() &&
            !isConfirmHumanStillVisible() &&
            !isCaptchaChallengeActive() &&
            !isExtensionRecaptchaChallengeVisible() &&
            !captchaNavigationLockActive &&
            !isMetaAccountChooserPage()
        ) {
            val waitIdleDeadline = System.currentTimeMillis() + 4_800L
            var redirectSinceMs = 0L
            var redirectReloads = 0
            while (System.currentTimeMillis() < waitIdleDeadline) {
                checkNotStopped()
                stateDetector.markHeartbeat("muse_post_otp_auth_settle")
                val uNow = getWebViewUrl().lowercase()
                if (!uNow.contains("auth.meta.com") && !uNow.contains("checkpoint")) {
                    if (isMetaAiDestinationUrl(uNow)) {
                        navigateAndWait("https://muse.ai/access", 140L)
                    }
                    return
                }
                if (isVerificationSelfieScreen() ||
                    isConfirmHumanScreen() ||
                    isConfirmHumanStillVisible() ||
                    isCaptchaChallengeActive() ||
                    isExtensionRecaptchaChallengeVisible() ||
                    isMetaAccountChooserPage() ||
                    waitForElement(listOf("Enter password instead", "Use password instead", "Use password", "input[type=\"password\"]"), 35L) != null
                ) {
                    return
                }
                val bodyLower = evalJsString(
                    "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').trim().toLowerCase()"
                ).orEmpty()
                if (isStuckAuthRedirectingSnapshot(uNow, bodyLower)) {
                    val nowMs = System.currentTimeMillis()
                    if (redirectSinceMs == 0L) redirectSinceMs = nowMs
                    when (resolveStuckRedirectAction(nowMs - redirectSinceMs, redirectReloads)) {
                        StuckRedirectAction.WAIT -> Unit
                        StuckRedirectAction.RELOAD -> {
                            redirectReloads++
                            redirectSinceMs = 0L
                            reloadCurrentWebViewAndWait(onLog)
                            continue
                        }
                        StuckRedirectAction.FALLBACK_NAVIGATE -> break
                    }
                } else {
                    redirectSinceMs = 0L
                }
                waitTick(140L)
            }
            val stillAuthUrl = getWebViewUrl().lowercase()
            if ((stillAuthUrl.contains("auth.meta.com") || stillAuthUrl.contains("checkpoint")) &&
                !isVerificationSelfieScreen() &&
                !isConfirmHumanScreen() &&
                !isConfirmHumanStillVisible() &&
                !isCaptchaChallengeActive() &&
                !isExtensionRecaptchaChallengeVisible() &&
                !captchaNavigationLockActive
            ) {
                state.postOtpAuthSkeletonRecoveries++
                if (!ctx.waitlistHandled && state.postOtpAuthSkeletonRecoveries <= 2) {
                    onLog("Post-verification auth.meta.com persisted after refresh — opening Muse Access for Join Waitlist...", false)
                    navigateAndWait("https://muse.ai/access", 160L)
                } else {
                    onLog("Opening checkpoint/re-login recovery from stalled auth page...", false)
                    runReloginAndCheckpointFlow(
                        ctx = ctx,
                        logOutFirst = false,
                        targetUrlAfter = null,
                        onStepChanged = onStepChanged,
                        onLog = onLog
                    )
                    onStepChanged(AutomationStep.MUSE_OTP_REDIRECT)
                }
            }
        }
    }

    private suspend fun handleMuseEmailSubmitStep(
        ctx: CycleContext,
        state: MuseOtpSessionState,
        hasPasswordInput: Boolean,
        onLog: (String, Boolean) -> Unit
    ) {
        val curEmailVal = getInputValueBySelectors(EMAIL_INPUT_SELECTORS).orEmpty().trim()
        if (!curEmailVal.equals(ctx.museEmail, ignoreCase = true)) {
            fillInput(EMAIL_INPUT_SELECTORS, ctx.museEmail)
            waitTick(80L)
        }
        if (hasPasswordInput) {
            fillPasswordFieldIfVisible()
            waitTick(60L)
        }
        if (!state.preIdsSnapshotted && ctx.museEmail.isNotBlank()) {
            state.musePreIds = runCatching {
                tempMailClient.getInboxMailIds(ctx.museEmail, ctx.museToken) { isStopped }.toSet()
            }.getOrDefault(emptySet())
            state.preIdsSnapshotted = true
        }
        val scopedSubmit = evalJsJson(
            """
            (function() {
              $JS_SCROLL_IF_NEEDED
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 12 && r.height > 12;
              };
              var isOnTop = function(el) {
                var r = el.getBoundingClientRect();
                var cx = r.left + r.width / 2;
                var cy = r.top + r.height / 2;
                if (cx <= 0 || cy <= 0 || cx >= window.innerWidth || cy >= window.innerHeight) return false;
                var doc = el.ownerDocument || document;
                var topEl = doc.elementFromPoint(cx, cy);
                if (!topEl) return true;
                return el === topEl || el.contains(topEl) || topEl.contains(el);
              };
              var emailEl = Array.from(document.querySelectorAll('input:not([type="hidden"]):not([type="password"]):not([type="search"]):not([type="checkbox"]):not([type="radio"])'))
                .find(function(el) {
                  if (!isVis(el) || el.disabled || el.readOnly) return false;
                  var t = (el.type || '').toLowerCase();
                  var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                  var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                  return t === 'email' || ac === 'email' || meta.includes('email') || meta.includes('username');
                });
              if (!emailEl) return JSON.stringify({ ok: false });
              var container = (emailEl.closest && emailEl.closest('form, [role="dialog"], section, main')) || emailEl.parentElement || document;
              var candidates = Array.from(container.querySelectorAll('button, [role="button"], input[type="submit"]'))
                .filter(function(b) {
                  if (!isVis(b) || b.disabled || b.getAttribute('aria-disabled') === 'true') return false;
                  var lbl = (b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '').replace(/\s+/g, ' ').trim().toLowerCase();
                  if (!lbl) return false;
                  if (lbl.includes('google') || lbl.includes('apple') || lbl.includes('github') || lbl.includes('facebook') || lbl.includes('microsoft')) return false;
                  if (lbl.includes('back') || lbl.includes('cancel') || lbl.includes('close') || lbl.includes('use another')) return false;
                  return true;
                });
              var target = candidates.find(function(b) { return (b.type || '').toLowerCase() === 'submit'; }) ||
                candidates.find(function(b) {
                  var lbl = (b.innerText || b.textContent || b.value || b.getAttribute('aria-label') || '').toLowerCase();
                  return lbl.includes('continue') || lbl.includes('send') || lbl.includes('code') || lbl.includes('email') || lbl.includes('sign in') || lbl.includes('log in') || lbl.includes('next') || lbl.includes('submit');
                }) || candidates[0];
              if (!target) return JSON.stringify({ ok: false });
              scrollIfOffscreen(target);
              var onTop = isOnTop(target);
              var r = target.getBoundingClientRect();
              var vv = window.visualViewport;
              var ox = vv ? (vv.offsetLeft || 0) : 0;
              var oy = vv ? (vv.offsetTop || 0) : 0;
              var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
              var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
              var cx = r.left + r.width / 2;
              var cy = r.top + r.height / 2;
              if (onTop) {
                var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
                try { target.focus({ preventScroll: true }); } catch(e) {}
                try {
                  if (typeof Touch !== 'undefined' && typeof TouchEvent !== 'undefined') {
                    var tObj = new Touch({ identifier: 1, target: target, clientX: cx, clientY: cy, pageX: cx + window.scrollX, pageY: cy + window.scrollY });
                    target.dispatchEvent(new TouchEvent('touchstart', { bubbles: true, cancelable: true, composed: true, touches: [tObj], targetTouches: [tObj], changedTouches: [tObj] }));
                    target.dispatchEvent(new TouchEvent('touchend', { bubbles: true, cancelable: true, composed: true, touches: [], targetTouches: [], changedTouches: [tObj] }));
                  }
                } catch(e) {}
                try { target.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                target.dispatchEvent(new MouseEvent('mousedown', opts));
                try { target.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                target.dispatchEvent(new MouseEvent('mouseup', opts));
                target.click();
              }
              return JSON.stringify({
                ok: onTop,
                cx: cx - ox,
                cy: cy - oy,
                left: r.left - ox,
                top: r.top - oy,
                right: r.right - ox,
                bottom: r.bottom - oy,
                iw: iw,
                ih: ih
              });
            })();
            """.trimIndent()
        )
        var clickedSubmit = scopedSubmit?.optBoolean("ok") == true
        if (!clickedSubmit) {
            val submitTargets = listOf("Continue", "Send code", "Get code", "Email me a code", "Sign in with email", "button[type=\"submit\"]")
            val fallbackRes = runCatching { clickElement(submitTargets, 550L) }.getOrNull()
            clickedSubmit = fallbackRes != null
        }
        if (clickedSubmit) {
            state.emailSubmitted = true
            onLog("Submitted TempMail (${ctx.museEmail}) on Muse AI — waiting for OTP screen...", false)
        }
        val settleDeadline = System.currentTimeMillis() + 550L
        var transitionedToOtp = false
        while (System.currentTimeMillis() < settleDeadline) {
            checkNotStopped()
            val transitioned = evalJsString(
                """
                (function() {
                  var b = ((document.body && document.body.innerText) || '').toLowerCase();
                  if (b.includes('we emailed you') || b.includes('sent a code') || b.includes('enter your code') || b.includes('enter code') || b.includes('enter the code') || b.includes('verification code') || b.includes('passcode') || b.includes('6-digit') || b.includes('resend code')) return 'yes';
                  var ins = Array.from(document.querySelectorAll('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"])')).filter(function(el) {
                    var r = el.getBoundingClientRect();
                    var t = (el.type || '').toLowerCase();
                    return r && r.width > 4 && r.height > 4 && t !== 'email' && r.width <= 120;
                  });
                  if (ins.length >= 4) return 'yes';
                  var otp = document.querySelector('input[autocomplete="one-time-code"], input[maxlength="1"], input[maxlength="6"], input[inputmode="numeric"]');
                  return otp ? 'yes' : 'no';
                })();
                """.trimIndent()
            ) == "yes"
            if (transitioned) {
                transitionedToOtp = true
                break
            }
            waitTick(65L, adaptive = false)
        }
        if (!transitionedToOtp && scopedSubmit?.optBoolean("ok") == true) {
            tapWebViewVerifiedTarget(scopedSubmit)
            waitTick(110L, adaptive = false)
            if (!clickedSubmit) {
                pressEnterOnWebView()
                waitTick(110L, adaptive = false)
            }
        }
    }

    private suspend fun handleMuseOtpEntryAndConfirm(
        ctx: CycleContext,
        state: MuseOtpSessionState,
        museUrl: String,
        hasOtpInput: Boolean,
        hasOtpPhrase: Boolean,
        hasOtpError: Boolean,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ): Boolean {
        if (hasOtpError) {
            onLog("Muse OTP expired or red error text detected — restarting on Meta to create a new account...", true)
            throw MuseOtpRetryResetException("Muse AI OTP expired or red error text detected")
        }
        if (!isSafeOtpTargetUrl(getWebViewUrl(), requireMuseHost = true)) {
            onLog("Left muse.ai before OTP entry — navigating back to Muse AI...", false)
            navigateAndWait(museUrl, 220L)
            return false
        }
        if (state.lastOtpEntered.isBlank()) {
            var resolvedCode: String? = null
            val pollWindowsMs = longArrayOf(35_000L, 35_000L, 45_000L)
            for ((winIdx, winTimeoutMs) in pollWindowsMs.withIndex()) {
                checkNotStopped()
                val liveCheck = probeMuseOtpState()
                if (liveCheck != null && (liveCheck.optBoolean("hasExpiredOrRedError") || liveCheck.optBoolean("hasOtpError"))) {
                    onLog("Muse OTP expired or red error text detected — restarting on Meta to create a new account...", true)
                    throw MuseOtpRetryResetException("Muse AI OTP expired or red error text detected")
                }
                stateDetector.markHeartbeat("muse_otp_poll:$winIdx")
                onLog(
                    if (winIdx == 0) {
                        "Polling TempMail (${ctx.museEmail}) for Muse AI OTP..."
                    } else {
                        "Polling TempMail (${ctx.museEmail}) after Resend code (window ${winIdx + 1}/${pollWindowsMs.size})..."
                    },
                    false
                )
                resolvedCode = tempMailClient.waitForCode(
                    email = ctx.museEmail,
                    token = ctx.museToken,
                    timeoutMs = winTimeoutMs,
                    excludeIds = state.musePreIds,
                    serviceFilter = TempMailClient.MailServiceFilter.MUSE_ONLY,
                    isAborted = { isStopped }
                )
                if (resolvedCode != null) break

                val afterPollCheck = probeMuseOtpState()
                if (afterPollCheck != null && (afterPollCheck.optBoolean("hasExpiredOrRedError") || afterPollCheck.optBoolean("hasOtpError"))) {
                    onLog("Muse OTP expired or red error text detected — restarting on Meta to create a new account...", true)
                    throw MuseOtpRetryResetException("Muse AI OTP expired or red error text detected")
                }

                if (winIdx < pollWindowsMs.lastIndex) {
                    val resendTargets = listOf("Resend code", "Resend", "Send again", "Send new code")
                    val resendBtn = waitForElement(resendTargets, 250L)
                    if (resendBtn != null) {
                        state.musePreIds = runCatching {
                            tempMailClient.getInboxMailIds(ctx.museEmail, ctx.museToken) { isStopped }.toSet()
                        }.getOrDefault(state.musePreIds)
                        state.preIdsSnapshotted = true
                        val resendRes = runCatching { clickElement(listOf(resendBtn) + resendTargets, 800L) }.getOrNull()
                        waitTick(200L)
                        if (resendRes != null) {
                            val fresh = measureElementCenter(resendTargets)?.takeIf { it.optBoolean("ok") } ?: resendRes
                            tapWebViewVerifiedTarget(fresh)
                            waitTick(180L)
                        }
                        onLog("OTP not in inbox yet — clicked '$resendBtn' to request a fresh code...", false)
                    }
                }
            }
            val code = resolvedCode ?: throw MuseOtpRetryResetException("Muse AI OTP not received within timeout")
            state.lastOtpEntered = code
            state.emailSubmitted = true
            state.deadline = maxOf(state.deadline, System.currentTimeMillis() + 240_000L)
            onLog("Muse AI OTP received ($code) — filling & confirming immediately...", false)

            val readyDeadline = System.currentTimeMillis() + 1_200L
            while (System.currentTimeMillis() < readyDeadline) {
                checkNotStopped()
                val rawProbe = evalJsString(WebViewStateDetector.DOM_PROBE_JS)
                if (WebViewStateDetector.isMuseOtpReady(rawProbe)) break
                waitTick(45L)
            }
            if (!isSafeOtpTargetUrl(getWebViewUrl(), requireMuseHost = true)) {
                onLog("Navigated off muse.ai while waiting for OTP boxes — returning to Muse AI...", false)
                navigateAndWait(museUrl, 220L)
                return false
            }

            val filledPrimary = fillOtpCode(code, slowHumanMode = false, requireMuseHost = true)
            waitTick(85L)
            val verifiedDigits = readCurrentOtpDigits(requireMuseHost = true)
            if (!filledPrimary || !verifiedDigits.contains(code)) {
                onLog("Re-filling Muse AI OTP ($code) to ensure zero missed digits...", false)
                fillOtpCode(code, slowHumanMode = false, requireMuseHost = true)
                waitTick(85L)
            }
        } else if ((hasOtpInput || hasOtpPhrase) && !hasOtpError && state.lastOtpEntered.isNotBlank()) {
            val currentDigits = readCurrentOtpDigits(requireMuseHost = true)
            if (!currentDigits.contains(state.lastOtpEntered)) {
                onLog("Muse OTP field incomplete — re-filling ${state.lastOtpEntered}...", false)
                fillOtpCode(state.lastOtpEntered, slowHumanMode = false, requireMuseHost = true)
                waitTick(85L)
            }
        }

        if (!isSafeOtpTargetUrl(getWebViewUrl(), requireMuseHost = true)) {
            navigateAndWait(museUrl, 220L)
            return false
        }

        val preClickState = evalJsJson(
            """
            (function() {
              var b = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
              var otpPhrase = b.includes('enter your code') || b.includes('enter code') || b.includes('enter the code') || b.includes('6-digit') || b.includes('resend code');
              var logged = b.includes('sign out') || b.includes('log out') || b.includes('my library') || b.includes('upload video');
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width > 8 && r.height > 8;
              };
              var btns = Array.from(document.querySelectorAll('button, [role="button"], input[type="submit"]')).filter(isVis);
              var confirmBtn = btns.find(function(el) {
                var t = (el.innerText || el.textContent || el.value || '').replace(/\s+/g, ' ').trim().toLowerCase();
                return t === 'confirm' || t === 'verify' || t === 'submit' || t === 'continue';
              });
              var confirmEnabled = confirmBtn ? (!confirmBtn.disabled && !confirmBtn.hasAttribute('disabled') && confirmBtn.getAttribute('aria-disabled') !== 'true') : false;
              return JSON.stringify({
                logged: logged && !otpPhrase && !confirmBtn,
                confirmExists: !!confirmBtn,
                confirmEnabled: confirmEnabled
              });
            })();
            """.trimIndent()
        )
        val alreadyTransitioned = preClickState?.optBoolean("logged") == true
        val otpSubmitTargets = listOf("Confirm", "Verify", "Submit", "Continue", "Next", "Sign in", "Done", "button[type=\"submit\"]")
        if (!alreadyTransitioned) {
            if (preClickState?.optBoolean("confirmExists") == true && preClickState.optBoolean("confirmEnabled") != true) {
                if (checkSpinnerBusy(otpSubmitTargets)?.optBoolean("isSpinning") != true) {
                    onLog("Confirm button still disabled — re-entering Muse OTP (${state.lastOtpEntered}) natively...", false)
                    fillOtpCode(state.lastOtpEntered, slowHumanMode = false, requireMuseHost = true)
                    val enableDeadline = System.currentTimeMillis() + 650L
                    while (System.currentTimeMillis() < enableDeadline) {
                        checkNotStopped()
                        val btnReady = measureElementCenter(otpSubmitTargets)?.optBoolean("ok") == true
                        if (btnReady) break
                        waitTick(45L)
                    }
                }
            }

            if (checkSpinnerBusy(otpSubmitTargets)?.optBoolean("isSpinning") != true) {
                val res = runCatching { clickElement(otpSubmitTargets, 1_100L) }.getOrNull()
                waitTick(180L)
                if (handleHumanVerificationAndCaptcha(AutomationStep.MUSE_OTP_REDIRECT, onStepChanged, onLog)) {
                    state.deadline = maxOf(state.deadline, System.currentTimeMillis() + 240_000L)
                    waitTick(110L)
                    return false
                }
                val postVerify = if (res != null) {
                    evalJsJson(SmartDomEngine.buildPostClickVerifyJs(res, listOf("Sign out", "Log out", "My library", "Upload video")))
                } else null
                val confirmSpinning = isPageLoading ||
                    postVerify?.optBoolean("isSpinning") == true ||
                    postVerify?.optBoolean("dialogSpinner") == true ||
                    postVerify?.optBoolean("targetDisabled") == true
                if (!confirmSpinning && postVerify?.optBoolean("effectDetected") != true && res != null) {
                    val fresh = measureElementCenter(otpSubmitTargets)?.takeIf { it.optBoolean("ok") } ?: res
                    tapWebViewVerifiedTarget(fresh)
                    waitTick(140L)
                    if (checkSpinnerBusy(otpSubmitTargets)?.optBoolean("busy") != true) {
                        pressEnterOnWebView()
                        waitTick(120L)
                    }
                }
            }
        }

        var stillOtpVisible = true
        var otpErrorNow = false
        var confirmDisabledNow = false
        val confirmWaitEnd = System.currentTimeMillis() + 6_500L
        while (System.currentTimeMillis() < confirmWaitEnd) {
            checkNotStopped()
            stateDetector.markHeartbeat("muse_otp_confirm_wait")
            if (isWaitlistVisible()) {
                stillOtpVisible = false
                break
            }
            if (handleHumanVerificationAndCaptcha(AutomationStep.MUSE_OTP_REDIRECT, onStepChanged, onLog)) {
                state.deadline = maxOf(state.deadline, System.currentTimeMillis() + 240_000L)
                waitTick(140L)
                break
            }
            val stCheck = evalJsJson(
                """
                (function() {
                  $JS_DETECT_MUSE_EXPIRED_OR_RED_ERROR
                  var roots = [document];
                  var queryDeep = function(sel) {
                    var out = [];
                    var visit = function(root) {
                      if (!root || typeof root.querySelectorAll !== 'function') return;
                      if (roots.indexOf(root) < 0) roots.push(root);
                      try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                      var all = root.querySelectorAll('*');
                      for (var i = 0; i < Math.min(all.length, 320); i++) {
                        if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                        if (all[i] && all[i].tagName === 'IFRAME') {
                          try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                        }
                      }
                    };
                    visit(document);
                    return out;
                  };
                  var isVis = function(el) {
                    if (!el || !el.isConnected) return false;
                    if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                    var r = el.getBoundingClientRect();
                    return r && r.width > 6 && r.height > 6 && !el.disabled;
                  };
                  var raw = queryDeep('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"]):not([type="search"]):not([type="file"])').filter(isVis);
                  var smallBoxes = raw.filter(function(el) {
                    var t = (el.type || '').toLowerCase();
                    var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                    var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                    if (t === 'email' || ac === 'email' || ac === 'username' || meta.includes('email')) return false;
                    var r = el.getBoundingClientRect();
                    return r && r.width <= 120 && r.height <= 120;
                  });
                  var ins = smallBoxes.length >= 4 ? smallBoxes : raw.filter(function(el) {
                    var ac = (el.getAttribute('autocomplete') || '').toLowerCase();
                    var im = (el.getAttribute('inputmode') || '').toLowerCase();
                    var meta = ((el.name || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                    return ac === 'one-time-code' || el.maxLength === 1 || el.maxLength === 6 || im === 'numeric' || im === 'decimal' ||
                      meta.includes('code') || meta.includes('otp') || meta.includes('passcode') || meta.includes('verification') || meta.includes('digit');
                  });
                  var body = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
                  var hasOtpPhrase = body.includes('enter your code') || body.includes('enter code') || body.includes('enter the code') ||
                    body.includes('6-digit') || body.includes('resend code') || body.includes('verification code') || body.includes('to confirm your account');
                  var btns = queryDeep('button, [role="button"], input[type="submit"]');
                  var cBtn = btns.find(function(b) {
                    var t = (b.innerText || b.textContent || b.value || '').replace(/\s+/g, ' ').trim().toLowerCase();
                    return t === 'confirm' || t === 'verify';
                  });
                  var err = detectMuseExpiredOrRedError(body, roots) ||
                    body.includes('invalid code') || body.includes('incorrect code') || body.includes('wrong code') ||
                    body.includes('expired code') || body.includes('otp expired') || body.includes('does not match');
                  var busy = !!document.querySelector('[role="progressbar"], [aria-busy="true"]');
                  return JSON.stringify({
                    hasOtpInput: ins.length > 0,
                    hasOtpPhrase: hasOtpPhrase,
                    hasConfirmBtn: !!cBtn,
                    confirmDisabled: cBtn ? (!!cBtn.disabled || cBtn.getAttribute('aria-disabled') === 'true') : false,
                    hasError: err,
                    busy: busy
                  });
                })();
                """.trimIndent()
            )
            stillOtpVisible = (stCheck?.optBoolean("hasOtpInput") == true) ||
                (stCheck?.optBoolean("hasOtpPhrase") == true) ||
                (stCheck?.optBoolean("hasConfirmBtn") == true)
            otpErrorNow = stCheck?.optBoolean("hasError") == true
            confirmDisabledNow = stCheck?.optBoolean("confirmDisabled") == true && stCheck.optBoolean("busy") != true
            if (otpErrorNow) break
            if (!stillOtpVisible) break
            waitTick(140L)
        }

        if (otpErrorNow) {
            onLog("Muse OTP expired or red error text detected — restarting on Meta to create a new account...", true)
            throw MuseOtpRetryResetException("Muse AI OTP expired or red error text detected")
        }
        if (confirmDisabledNow && state.lastOtpEntered.isNotBlank()) {
            onLog("Muse OTP boxes not committed yet — retrying OTP entry (${state.lastOtpEntered})...", false)
            fillOtpCode(state.lastOtpEntered, slowHumanMode = false, requireMuseHost = true)
            waitTick(120L)
            return false
        }
        if (!stillOtpVisible && !otpErrorNow) {
            hasCompletedMuseOtpInCycle = true
            if (isWaitlistVisible()) {
                if (ctx.museEmail.isNotBlank()) {
                    ctx.savedSignupEmail = ctx.museEmail
                    ctx.email = ctx.museEmail
                }
                ctx.museOtpCompleted = true
                ctx.waitlistHandled = true
                currentCycleWaitlistHandled = true
                onStepChanged(AutomationStep.OPEN_2FA_URL)
                onLog("Join the waitlist for Muse detected — opening $ACCOUNTS_CENTER_TWO_FACTOR_URL immediately...", false)
                navigateWaitlistToAccountsCenter2FaSequence(onLog)
                return true
            }
            waitForMusePostOtpVideoAndLoadToSettle(onStepChanged, onLog)
            if (handleHumanVerificationAndCaptcha(AutomationStep.MUSE_OTP_REDIRECT, onStepChanged, onLog)) {
                state.deadline = maxOf(state.deadline, System.currentTimeMillis() + 240_000L)
                waitTick(140L)
                return false
            }
            if (!isWaitlistVisible() && (isMetaAccountChooserPage() ||
                waitForElement(listOf("Enter password instead", "Use password instead", "Use password", "input[type=\"password\"]"), 45L) != null)
            ) {
                return false
            }
            val settledUrl = getWebViewUrl().lowercase()
            if (isMetaAiDestinationUrl(settledUrl)) {
                onLog("Staying inside Muse AI after verification (Meta AI redirect blocked)...", false)
                navigateAndWait("https://muse.ai/access", 200L)
                return false
            }
            if (ctx.museEmail.isNotBlank()) {
                ctx.savedSignupEmail = ctx.museEmail
                ctx.email = ctx.museEmail
            }
            ctx.museOtpCompleted = true
            if (isWaitlistVisible()) {
                ctx.waitlistHandled = true
                currentCycleWaitlistHandled = true
                onStepChanged(AutomationStep.OPEN_2FA_URL)
                onLog("Join the waitlist for Muse detected — opening $ACCOUNTS_CENTER_TWO_FACTOR_URL immediately...", false)
                navigateWaitlistToAccountsCenter2FaSequence(onLog)
                return true
            }
            if (settledUrl.contains("auth.meta.com") || settledUrl.contains("checkpoint")) {
                onLog("Muse OTP confirmed — completing auth.meta.com verification cleanly before waitlist...", false)
                return true
            }
            onLog("Muse AI OTP & post-OTP Human Verification settled inside Muse AI (Meta AI redirect blocked).", false)
            return true
        }
        return false
    }

    private suspend fun waitForMusePostOtpVideoAndLoadToSettle(
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ) {
        if (isWaitlistVisible()) return
        onLog("Muse OTP confirmed — staying inside Muse AI and checking Human Verification / Captcha / Photo Upload...", false)
        var startMs = System.currentTimeMillis()
        val maxWaitMs = 20_000L
        var quietSinceMs = 0L
        while (System.currentTimeMillis() - startMs < maxWaitMs) {
            checkNotStopped()
            stateDetector.markHeartbeat("muse_post_otp_settle")
            if (isWaitlistVisible()) return
            if (handleHumanVerificationAndCaptcha(AutomationStep.MUSE_OTP_REDIRECT, onStepChanged, onLog)) {
                quietSinceMs = 0L
                startMs = System.currentTimeMillis()
                waitTick(220L)
                continue
            }
            val loadInfo = evalJsJson(
                """
                (function() {
                  var rs = document.readyState || '';
                  var hasSp = Array.from(document.querySelectorAll('[role="progressbar"], [aria-busy="true"], [data-visualcompletion="loading-state"], [class*="spinner" i], [class*="loader" i]'))
                    .some(function(el) {
                      var st = window.getComputedStyle(el);
                      if (!st || st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                      var r = el.getBoundingClientRect();
                      return r && r.width >= 6 && r.height >= 6;
                    });
                  var vidBusy = Array.from(document.querySelectorAll('video')).some(function(v) {
                    var r = v.getBoundingClientRect ? v.getBoundingClientRect() : null;
                    if (!r || r.width < 24 || r.height < 24) return false;
                    return v.readyState < 3 || (!v.paused && !v.ended && (v.currentTime || 0) < 1.2);
                  });
                  return JSON.stringify({ ready: rs === 'complete', hasSp: hasSp, vidBusy: vidBusy });
                })();
                """.trimIndent()
            )
            val stillBusy = isPageLoading ||
                loadInfo == null ||
                loadInfo.optBoolean("ready") != true ||
                loadInfo.optBoolean("hasSp") ||
                loadInfo.optBoolean("vidBusy")
            val now = System.currentTimeMillis()
            if (stillBusy) {
                quietSinceMs = 0L
            } else {
                if (quietSinceMs == 0L) quietSinceMs = now
                if (now - startMs >= 950L && now - quietSinceMs >= 550L) {
                    break
                }
            }
            waitTick(110L)
        }
    }

    private suspend fun performPostMuseAuthLoginIfNeeded(
        ctx: CycleContext,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ): Boolean {
        if (!(ctx.museOtpCompleted || hasCompletedMuseOtpInCycle) || ctx.postMuseAuthLoginCompleted) {
            return false
        }
        // Strict rule: Once confirmed in Muse AI, NEVER wipe Muse session or open Accounts Center until Join Waitlist appears.
        hasCompletedMuseOtpInCycle = true
        onStepChanged(AutomationStep.JOIN_WAITLIST_CHECK)
        val twoFaTargetUrl = ACCOUNTS_CENTER_TWO_FACTOR_URL

        var settleDeadline = System.currentTimeMillis() + 120_000L
        var stuckRedirectSinceMs = 0L
        var stuckRedirectReloads = 0
        var redirectFallbackLoops = 0
        var waitlistConfirmed = ctx.waitlistHandled
        while (System.currentTimeMillis() < settleDeadline) {
            checkNotStopped()
            stateDetector.markHeartbeat("muse_waitlist_settle")
            if (isWaitlistVisible()) {
                waitlistConfirmed = true
                ctx.waitlistHandled = true
                currentCycleWaitlistHandled = true
                onStepChanged(AutomationStep.OPEN_2FA_URL)
                onLog("Muse AI 'Join the waitlist' detected — opening $ACCOUNTS_CENTER_TWO_FACTOR_URL immediately...", false)
                navigateWaitlistToAccountsCenter2FaSequence(onLog)
                val postOpenUrl = getWebViewUrl().lowercase()
                if (postOpenUrl.contains("auth.meta.com") ||
                    postOpenUrl.contains("checkpoint") ||
                    isCaptchaChallengeActive() ||
                    isConfirmHumanScreen() ||
                    isVerificationSelfieScreen() ||
                    isMetaAccountChooserPage()
                ) {
                    onLog("Verification / Captcha required before Accounts Center — completing first...", false)
                    runReloginAndCheckpointFlow(
                        ctx = ctx,
                        logOutFirst = false,
                        targetUrlAfter = twoFaTargetUrl,
                        onStepChanged = onStepChanged,
                        onLog = onLog
                    )
                    settleDeadline = maxOf(settleDeadline, System.currentTimeMillis() + 90_000L)
                    onStepChanged(AutomationStep.JOIN_WAITLIST_CHECK)
                    continue
                }
                break
            }
            if (handleHumanVerificationAndCaptcha(AutomationStep.MUSE_OTP_REDIRECT, onStepChanged, onLog)) {
                settleDeadline = maxOf(settleDeadline, System.currentTimeMillis() + 90_000L)
                stuckRedirectSinceMs = 0L
                stuckRedirectReloads = 0
                waitTick(65L, adaptive = false)
                continue
            }
            if (isMetaAccountChooserPage() ||
                waitForElement(listOf("Enter password instead", "Use password instead", "Use password", "input[type=\"password\"]"), 45L) != null
            ) {
                stuckRedirectSinceMs = 0L
                stuckRedirectReloads = 0
                val curAuthUrl = getWebViewUrl().lowercase()
                val nextTargetAfter = if (ctx.waitlistHandled || curAuthUrl.contains("accountscenter.meta.com")) twoFaTargetUrl else null
                runReloginAndCheckpointFlow(
                    ctx = ctx,
                    logOutFirst = false,
                    targetUrlAfter = nextTargetAfter,
                    onStepChanged = onStepChanged,
                    onLog = onLog
                )
                settleDeadline = maxOf(settleDeadline, System.currentTimeMillis() + 90_000L)
                onStepChanged(AutomationStep.JOIN_WAITLIST_CHECK)
                waitTick(65L, adaptive = false)
                continue
            }
            val curU = getWebViewUrl().lowercase()
            if (curU.contains("auth.meta.com") || curU.contains("checkpoint")) {
                if (isConfirmHumanStillVisible() || isConfirmHumanScreen() || isCaptchaChallengeActive() || isExtensionRecaptchaChallengeVisible() || captchaNavigationLockActive) {
                    waitTick(80L, adaptive = false)
                    continue
                }
                val curBodyLower = evalJsString(
                    "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').trim().toLowerCase()"
                ).orEmpty()
                if (isStuckAuthRedirectingSnapshot(curU, curBodyLower)) {
                    val nowMs = System.currentTimeMillis()
                    if (stuckRedirectSinceMs == 0L) stuckRedirectSinceMs = nowMs
                    when (resolveStuckRedirectAction(nowMs - stuckRedirectSinceMs, stuckRedirectReloads)) {
                        StuckRedirectAction.WAIT -> {
                            waitTick(80L, adaptive = false)
                            continue
                        }
                        StuckRedirectAction.RELOAD -> {
                            stuckRedirectReloads++
                            stuckRedirectSinceMs = 0L
                            reloadCurrentWebViewAndWait(onLog)
                            continue
                        }
                        StuckRedirectAction.FALLBACK_NAVIGATE -> {
                            stuckRedirectReloads = 0
                            stuckRedirectSinceMs = 0L
                            redirectFallbackLoops++
                            if (ctx.waitlistHandled) {
                                onLog("Post-waitlist auth persisted after refresh — opening Accounts Center 2FA directly...", false)
                                navigateWaitlistToAccountsCenter2FaSequence(onLog)
                                val postAcU = getWebViewUrl().lowercase()
                                if (postAcU.contains("accountscenter.meta.com") &&
                                    !isCaptchaChallengeActive() &&
                                    !isConfirmHumanScreen() &&
                                    !isVerificationSelfieScreen()
                                ) {
                                    waitlistConfirmed = true
                                    break
                                }
                            } else if (shouldEscapeStuckWaterfallLoop(redirectFallbackLoops, maxFallbackNavigations = 2)) {
                                onLog("Auth waterfall stuck on 'Redirecting...' loop ($redirectFallbackLoops loops) — resetting session cleanly...", true)
                                throw OopsErrorResetException("Auth waterfall stuck on Redirecting... loop")
                            } else {
                                onLog("Auth Redirecting persisted after refresh ($redirectFallbackLoops/2) — opening Muse Access for Join Waitlist...", false)
                                navigateAndWait("https://muse.ai/access", 60L)
                            }
                            continue
                        }
                    }
                }
                stuckRedirectSinceMs = 0L
                stuckRedirectReloads = 0
                redirectFallbackLoops = 0
                runReloginAndCheckpointFlow(
                    ctx = ctx,
                    logOutFirst = false,
                    targetUrlAfter = if (ctx.waitlistHandled) twoFaTargetUrl else null,
                    onStepChanged = onStepChanged,
                    onLog = onLog
                )
                settleDeadline = maxOf(settleDeadline, System.currentTimeMillis() + 90_000L)
                onStepChanged(AutomationStep.JOIN_WAITLIST_CHECK)
                waitTick(65L, adaptive = false)
                continue
            }
            stuckRedirectSinceMs = 0L
            stuckRedirectReloads = 0
            redirectFallbackLoops = 0
            if (isMetaAiDestinationUrl(curU) || (!curU.contains("muse.ai") && !curU.contains("accountscenter.meta.com") && !curU.contains("auth.meta.com") && !curU.contains("checkpoint"))) {
                onLog("Returning inside Muse AI after verification (Meta AI redirect blocked)...", false)
                navigateAndWait("https://muse.ai/access", 80L)
                waitTick(60L, adaptive = false)
                continue
            }
            if (curU.contains("accountscenter.meta.com") && ctx.waitlistHandled) {
                if (!isCaptchaChallengeActive() && !isConfirmHumanScreen() && !isVerificationSelfieScreen()) {
                    waitlistConfirmed = true
                    break
                }
                continue
            }
            if (isWaitlistVisible()) {
                waitlistConfirmed = true
                ctx.waitlistHandled = true
                currentCycleWaitlistHandled = true
                onStepChanged(AutomationStep.OPEN_2FA_URL)
                onLog("Muse AI 'Join the waitlist' detected — opening $ACCOUNTS_CENTER_TWO_FACTOR_URL immediately...", false)
                navigateWaitlistToAccountsCenter2FaSequence(onLog)
                val postOpenUrl = getWebViewUrl().lowercase()
                if (postOpenUrl.contains("auth.meta.com") ||
                    postOpenUrl.contains("checkpoint") ||
                    isCaptchaChallengeActive() ||
                    isConfirmHumanScreen() ||
                    isVerificationSelfieScreen() ||
                    isMetaAccountChooserPage()
                ) {
                    onLog("Verification / Captcha required before Accounts Center — completing first...", false)
                    runReloginAndCheckpointFlow(
                        ctx = ctx,
                        logOutFirst = false,
                        targetUrlAfter = twoFaTargetUrl,
                        onStepChanged = onStepChanged,
                        onLog = onLog
                    )
                    settleDeadline = maxOf(settleDeadline, System.currentTimeMillis() + 90_000L)
                    onStepChanged(AutomationStep.JOIN_WAITLIST_CHECK)
                    continue
                }
                if (postOpenUrl.contains("accountscenter.meta.com")) {
                    break
                }
            }
            val musePostProbe = probeMuseOtpState()
            if (musePostProbe != null) {
                if (musePostProbe.optBoolean("hasExpiredOrRedError") || musePostProbe.optBoolean("hasOtpError")) {
                    onLog("Muse OTP expired or red error text detected — restarting on Meta to create a new account...", true)
                    throw MuseOtpRetryResetException("Muse AI OTP expired or red error text detected")
                }
                if (musePostProbe.optBoolean("isMetaSignUpCard") && musePostProbe.optBoolean("hasSignUpBtn")) {
                    if (isPageLoading || musePostProbe.optBoolean("isSignUpBtnBusy")) {
                        waitTick(75L, adaptive = false)
                        continue
                    }
                    clickMuseSignUpCardResilient(onLog, maxAttempts = 3)
                    settleDeadline = maxOf(settleDeadline, System.currentTimeMillis() + 60_000L)
                    waitTick(55L, adaptive = false)
                    continue
                }
            }
            waitTick(45L, adaptive = false)
        }

        if (!waitlistConfirmed && !ctx.waitlistHandled && !isWaitlistVisible()) {
            onLog("Join the waitlist screen has not appeared yet — continuing waitlist watch...", false)
            return false
        }
        ctx.postMuseAuthLoginCompleted = true
        ctx.waitlistHandled = true
        currentCycleWaitlistHandled = true
        consecutiveOopsErrors = 0
        onStepChanged(AutomationStep.JOIN_WAITLIST_CHECK)
        if (getWebViewUrl().contains("accountscenter.meta.com", ignoreCase = true)) {
            onLog("Accounts Center 2FA ready — starting Get started -> SMS/WhatsApp -> Contact Info -> Auth App -> Mail Delete...", false)
        }
        return true
    }

    private suspend fun runJoinWaitlistCheckStep(
        ctx: CycleContext,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ) {
        if (ctx.waitlistHandled) {
            if (!ctx.postMuseAuthLoginCompleted && (ctx.museOtpCompleted || hasCompletedMuseOtpInCycle)) {
                performPostMuseAuthLoginIfNeeded(ctx, onStepChanged, onLog)
            }
            if (getWebViewUrl().contains("muse.ai", ignoreCase = true) || isWaitlistVisible()) {
                onStepChanged(AutomationStep.OPEN_2FA_URL)
                onLog("Join the waitlist visible — opening $ACCOUNTS_CENTER_TWO_FACTOR_URL within 1s...", false)
                navigateWaitlistToAccountsCenter2FaSequence(onLog)
            }
            currentCycleWaitlistHandled = true
            return
        }

        if (isWaitlistVisible()) {
            ctx.waitlistHandled = true
            currentCycleWaitlistHandled = true
            consecutiveOopsErrors = 0
            onStepChanged(AutomationStep.OPEN_2FA_URL)
            onLog("Join the waitlist for Muse detected — opening $ACCOUNTS_CENTER_TWO_FACTOR_URL immediately...", false)
            navigateWaitlistToAccountsCenter2FaSequence(onLog)
            return
        }

        var deadline = System.currentTimeMillis() + 120_000L
        var stuckRedirectSinceMs = 0L
        var stuckRedirectReloads = 0
        var redirectFallbackLoops = 0

        while (System.currentTimeMillis() < deadline) {
            checkNotStopped()
            if (isWaitlistVisible()) {
                ctx.waitlistHandled = true
                currentCycleWaitlistHandled = true
                consecutiveOopsErrors = 0
                onStepChanged(AutomationStep.OPEN_2FA_URL)
                onLog("Join the waitlist for Muse detected — opening $ACCOUNTS_CENTER_TWO_FACTOR_URL immediately...", false)
                navigateWaitlistToAccountsCenter2FaSequence(onLog)
                return
            }
            if (lastMainFrameError != null || lastMainFrameHttpStatus >= 500) {
                recoverFromNetworkErrorIfNeeded(onLog)
            }
            val (limited, reason) = detectRateLimitOrBlock()
            if (limited) throw IllegalStateException("Rate limit detected ($reason)")

            if (hasOopsErrorDialog()) {
                dismissOopsErrorDialogIfPresent()
                throw OopsErrorResetException("Meta showed 'Oops! Something went wrong' on Join Waitlist check")
            }

            if (handleHumanVerificationAndCaptcha(AutomationStep.JOIN_WAITLIST_CHECK, onStepChanged, onLog)) {
                deadline = maxOf(deadline, System.currentTimeMillis() + 90_000L)
                stuckRedirectSinceMs = 0L
                stuckRedirectReloads = 0
                waitTick(65L, adaptive = false)
                continue
            }

            val cookieBtn = waitForElement(
                listOf("Decline optional cookies", "Only allow essential cookies", "Allow all cookies"),
                55L
            )
            if (cookieBtn != null) {
                stuckRedirectSinceMs = 0L
                stuckRedirectReloads = 0
                runCatching { clickElement(listOf(cookieBtn), 650L) }
                waitTick(50L, adaptive = false)
                continue
            }

            val curUrl = getWebViewUrl()
            if (recoverFromWrongClickNavigation("https://muse.ai/access", onLog)) {
                continue
            }
            val lowerBody = evalJsString(
                "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').toLowerCase()"
            ).orEmpty()

            if (isImmediateWaitlistRedirectReady(curUrl, lowerBody) || isJoinWaitlistText(lowerBody)) {
                ctx.waitlistHandled = true
                currentCycleWaitlistHandled = true
                consecutiveOopsErrors = 0
                onStepChanged(AutomationStep.OPEN_2FA_URL)
                onLog("Join the waitlist for Muse detected — opening $ACCOUNTS_CENTER_TWO_FACTOR_URL immediately...", false)
                navigateWaitlistToAccountsCenter2FaSequence(onLog)
                return
            }

            if (curUrl.contains("muse.ai", ignoreCase = true)) {
                val museWaitProbe = probeMuseOtpState()
                if (museWaitProbe?.optBoolean("isMetaSignUpCard") == true &&
                    museWaitProbe.optBoolean("hasSignUpBtn")
                ) {
                    if (isPageLoading || museWaitProbe.optBoolean("isSignUpBtnBusy")) {
                        waitTick(75L, adaptive = false)
                        continue
                    }
                    clickMuseSignUpCardResilient(onLog, maxAttempts = 3)
                    deadline = maxOf(deadline, System.currentTimeMillis() + 60_000L)
                    waitTick(55L, adaptive = false)
                    continue
                }
            }

            if (isStuckAuthRedirectingSnapshot(curUrl, lowerBody) &&
                !isConfirmHumanStillVisible() &&
                !isConfirmHumanScreen() &&
                !isCaptchaChallengeActive() &&
                !isExtensionRecaptchaChallengeVisible() &&
                !captchaNavigationLockActive
            ) {
                val nowMs = System.currentTimeMillis()
                if (stuckRedirectSinceMs == 0L) stuckRedirectSinceMs = nowMs
                when (resolveStuckRedirectAction(nowMs - stuckRedirectSinceMs, stuckRedirectReloads)) {
                    StuckRedirectAction.WAIT -> {
                        waitTick(80L, adaptive = false)
                        continue
                    }
                    StuckRedirectAction.RELOAD -> {
                        stuckRedirectReloads++
                        stuckRedirectSinceMs = 0L
                        reloadCurrentWebViewAndWait(onLog)
                        continue
                    }
                    StuckRedirectAction.FALLBACK_NAVIGATE -> {
                        stuckRedirectReloads = 0
                        stuckRedirectSinceMs = 0L
                        redirectFallbackLoops++
                        if (shouldEscapeStuckWaterfallLoop(redirectFallbackLoops, maxFallbackNavigations = 2)) {
                            onLog("Auth waterfall stuck on 'Redirecting...' loop ($redirectFallbackLoops loops) — resetting session cleanly...", true)
                            throw OopsErrorResetException("Auth waterfall stuck on Redirecting... loop")
                        }
                        onLog("Auth 'Redirecting...' persisted after refresh ($redirectFallbackLoops/2) — opening Muse Access for Join Waitlist...", false)
                        navigateAndWait("https://muse.ai/access", 60L)
                        continue
                    }
                }
            }
            stuckRedirectSinceMs = 0L
            stuckRedirectReloads = 0
            redirectFallbackLoops = 0

            val flowState = WebViewStateDetector.classifyAutomationFlowState(
                url = curUrl,
                lowerBody = lowerBody,
                hasOtpInput = isMetaOtpInputPresent(),
                hasEmailInput = isEditEmailInputVisible(),
                hasHumanVerification = isConfirmHumanScreen(),
                hasCaptchaChallenge = isCaptchaChallengeActive(),
                hasSelfiePrompt = isVerificationSelfieScreen(),
                httpStatus = lastMainFrameHttpStatus
            )

            if (flowState == AutomationFlowState.ACCESS_DENIED) {
                throw AccessDeniedResetException("Access denied on waitlist check")
            }

            // Never enter OTP directly in Meta AI — if Edit Email or Meta OTP appears, verify Meta OTP prompt then redirect to Muse AI
            if (isEditEmailInputVisible() && !ctx.swappedToTempMail) {
                runMetaOtpStep(ctx, onStepChanged, onLog)
                if (ctx.metaOtpRequested && !ctx.museOtpCompleted) {
                    runMuseOtpRedirectStep(ctx, onStepChanged, onLog)
                    if (performPostMuseAuthLoginIfNeeded(ctx, onStepChanged, onLog)) return
                }
                deadline = maxOf(deadline, System.currentTimeMillis() + 90_000L)
                onStepChanged(AutomationStep.JOIN_WAITLIST_CHECK)
                waitTick(50L, adaptive = false)
                continue
            }
            if ((flowState == AutomationFlowState.META_OTP_REQUIRED || isMetaOtpInputPresent()) && !ctx.museOtpCompleted) {
                onLog("Meta AI OTP detected — redirecting to Muse AI instead (skipping Meta OTP entry)...", false)
                ctx.metaOtpRequested = true
                runMuseOtpRedirectStep(ctx, onStepChanged, onLog)
                if (performPostMuseAuthLoginIfNeeded(ctx, onStepChanged, onLog)) return
                deadline = maxOf(deadline, System.currentTimeMillis() + 90_000L)
                onStepChanged(AutomationStep.JOIN_WAITLIST_CHECK)
                waitTick(50L, adaptive = false)
                continue
            }

            if (flowState == AutomationFlowState.JOIN_WAITLIST || isJoinWaitlistText(lowerBody)) {
                ctx.waitlistHandled = true
                currentCycleWaitlistHandled = true
                consecutiveOopsErrors = 0
                onStepChanged(AutomationStep.OPEN_2FA_URL)
                onLog("Join the waitlist for Muse detected — opening $ACCOUNTS_CENTER_TWO_FACTOR_URL immediately...", false)
                navigateWaitlistToAccountsCenter2FaSequence(onLog)
                return
            }

            if (isMetaAccountChooserPage() || isUnauthenticatedMetaAiHome() ||
                waitForElement(listOf("Continue as", "Save your login info?", "Use password", "Use password instead", "Enter password instead", "Log in with password"), 55L) != null
            ) {
                runReloginAndCheckpointFlow(
                    ctx = ctx,
                    logOutFirst = isMetaAccountChooserPage(),
                    targetUrlAfter = null,
                    onStepChanged = onStepChanged,
                    onLog = onLog
                )
                deadline = maxOf(deadline, System.currentTimeMillis() + 90_000L)
                onStepChanged(AutomationStep.JOIN_WAITLIST_CHECK)
                waitTick(65L, adaptive = false)
                continue
            }

            waitTick(35L, adaptive = false)
        }

        throw IllegalStateException("Timed out waiting for Join waitlist screen (Accounts Center blocked until Join waitlist appears)")
    }

    private suspend fun ensureAccountsCenterClearBefore2Fa(
        ctx: CycleContext,
        twoFaUrl: String,
        callerStep: AutomationStep,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ): Boolean {
        val uNow = getWebViewUrl().lowercase()
        if (uNow.contains("accountscenter.meta.com") &&
            !uNow.contains("auth.meta.com") &&
            !uNow.contains("checkpoint") &&
            waitForElement(
                listOf(
                    "Get started",
                    "Add additional method",
                    "Text message (SMS) or WhatsApp",
                    "Text message (SMS)",
                    "Authentication app",
                    "Add new contact info",
                    "Add new contact",
                    "Add mobile number"
                ),
                35L
            ) != null
        ) {
            return false
        }
        if (handleHumanVerificationAndCaptcha(callerStep, onStepChanged, onLog, ctx = ctx, targetUrlAfter = twoFaUrl)) {
            onStepChanged(callerStep)
            return true
        }
        val needsCheckpoint = uNow.contains("auth.meta.com") ||
            uNow.contains("checkpoint") ||
            isMetaAccountChooserPage() ||
            isVerificationSelfieScreen() ||
            isConfirmHumanScreen() ||
            isCaptchaChallengeActive() ||
            waitForElement(
                listOf("Log in with your Meta Account", "Enter password instead", "Use password instead", "Log in or create an account", "Use mobile number or email address"),
                45L
            ) != null
        if (!needsCheckpoint) return false
        onLog("Checkpoint / Captcha / Login detected before Accounts Center — completing first...", false)
        runReloginAndCheckpointFlow(
            ctx = ctx,
            logOutFirst = false,
            targetUrlAfter = twoFaUrl,
            onStepChanged = onStepChanged,
            onLog = onLog
        )
        onStepChanged(callerStep)
        return true
    }

    private suspend fun waitForClickableAccountsCenterButton(
        targets: List<String>,
        timeoutMs: Long = 900L
    ): Boolean {
        val targetsJson = JSONArray(targets).toString()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            checkNotStopped()
            val ready = evalJsString(
                """
                (function() {
                  var targetList = $targetsJson;
                  var norm = function(s) {
                    return String(s || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').trim().toLowerCase();
                  };
                  var hasSpinner = function(el) {
                    if (!el || !el.querySelectorAll) return false;
                    if (el.getAttribute && el.getAttribute('aria-busy') === 'true') return true;
                    return !!el.querySelector('[role="progressbar"], [aria-busy="true"], [class*="spinner" i], [class*="loader" i]');
                  };
                  var isVis = function(el) {
                    if (!el || !el.isConnected) return false;
                    if (el.disabled || el.getAttribute('aria-disabled') === 'true') return false;
                    if (el.closest && el.closest('[aria-hidden="true"], [inert], [aria-disabled="true"], [aria-busy="true"]')) return false;
                    var cur = el;
                    while (cur && cur.nodeType === 1) {
                      var st = window.getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.65 || st.pointerEvents === 'none') return false;
                      cur = cur.parentElement;
                    }
                    if (hasSpinner(el)) return false;
                    var r = el.getBoundingClientRect();
                    if (!r || r.width < 16 || r.height < 16) return false;
                    var cx = r.left + r.width / 2;
                    var cy = r.top + r.height / 2;
                    if (cx > 1 && cy > 1 && cx < window.innerWidth - 1 && cy < window.innerHeight - 1) {
                      var topEl = document.elementFromPoint(cx, cy);
                      if (topEl && topEl !== el && !el.contains(topEl) && !topEl.contains(el)) return false;
                    }
                    return true;
                  };
                  var dialogs = Array.from(document.querySelectorAll('[role="dialog"], [aria-modal="true"]'));
                  var root = dialogs.length > 0 ? dialogs[dialogs.length - 1] : document;
                  var cands = Array.from(root.querySelectorAll('button, [role="button"], a[href], input[type="submit"], [tabindex="0"]'));
                  return targetList.some(function(raw) {
                    var needle = norm(raw);
                    if (!needle || needle.indexOf('[') >= 0) return false;
                    return cands.some(function(el) {
                      if (!isVis(el)) return false;
                      var lbl = norm(el.innerText || el.textContent || el.value || el.getAttribute('aria-label') || '');
                      return lbl === needle || lbl.indexOf(needle) >= 0;
                    });
                  }) ? 'yes' : 'no';
                })();
                """.trimIndent()
            )
            if (ready == "yes") return true
            val rem = deadline - System.currentTimeMillis()
            if (rem <= 0L) return false
            waitTick(rem.coerceAtMost(45L), adaptive = false)
        }
    }

    /**
     * Resilient button clicker for Meta Accounts Center / React modal sheets where Bloks overlay wrappers
     * can trigger strict occlusion checks in SmartDomEngine. Verifies visibility, enabled state, non-spinning,
     * and unoccluded top hit before dispatching SmartDomEngine + fallback pointer/mouse/touch + native tap.
     */
    private suspend fun clickAccountsCenterActionButtonResilient(targets: List<String>): JSONObject? {
        waitForClickableAccountsCenterButton(targets, timeoutMs = 850L)
        val smartRes = runCatching { clickElement(targets, 420L) }.getOrNull()
        if (smartRes != null && smartRes.optBoolean("ok")) {
            return smartRes
        }
        val targetsJson = JSONArray(targets).toString()
        val fallbackRes = evalJsJson(
            """
            (function() {
              $JS_SCROLL_IF_NEEDED
              var targetList = $targetsJson;
              var norm = function(s) {
                return String(s || '')
                  .replace(/[\u2018\u2019]/g, "'")
                  .replace(/\s+/g, ' ')
                  .trim()
                  .toLowerCase();
              };
              var isVis = function(el) {
                if (!el || !el.isConnected) return false;
                if (el.disabled || el.getAttribute('aria-disabled') === 'true') return false;
                if (el.closest && el.closest('[aria-hidden="true"], [inert], [aria-disabled="true"]')) return false;
                var cur = el;
                while (cur && cur.nodeType === 1) {
                  var st = window.getComputedStyle(cur);
                  if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') <= 0.04) return false;
                  cur = cur.parentElement;
                }
                var r = el.getBoundingClientRect();
                return r && r.width >= 16 && r.height >= 16;
              };
              var dialogs = Array.from(document.querySelectorAll('[role="dialog"], [aria-modal="true"]')).filter(function(d) {
                var r = d.getBoundingClientRect();
                return r && r.width > 40 && r.height > 40;
              });
              var scopes = dialogs.length > 0 ? [dialogs[dialogs.length - 1], document] : [document];
              var getLabel = function(el) {
                return norm(el.innerText || el.textContent || el.value || el.getAttribute('aria-label') || '');
              };
              var best = null;
              for (var si = 0; si < scopes.length && !best; si++) {
                var cands = Array.from(scopes[si].querySelectorAll('button, [role="button"], a[href], input[type="submit"], [tabindex="0"]')).filter(isVis);
                for (var ti = 0; ti < targetList.length && !best; ti++) {
                  var needle = norm(targetList[ti]);
                  if (!needle || needle.indexOf('[') >= 0) continue;
                  var exact = cands.filter(function(el) { return getLabel(el) === needle; });
                  if (exact.length > 0) {
                    exact.sort(function(a, b) {
                      var ra = a.getBoundingClientRect();
                      var rb = b.getBoundingClientRect();
                      return (ra.width * ra.height) - (rb.width * rb.height);
                    });
                    best = exact[0];
                    break;
                  }
                  var partial = cands.filter(function(el) { return getLabel(el).indexOf(needle) >= 0; });
                  if (partial.length > 0) {
                    partial.sort(function(a, b) {
                      var la = getLabel(a).length;
                      var lb = getLabel(b).length;
                      if (la !== lb) return la - lb;
                      var ra = a.getBoundingClientRect();
                      var rb = b.getBoundingClientRect();
                      return (ra.width * ra.height) - (rb.width * rb.height);
                    });
                    best = partial[0];
                    break;
                  }
                }
              }
              if (!best) return JSON.stringify({ ok: false });
              var br = best.getBoundingClientRect();
              var ih = (window.visualViewport && window.visualViewport.height > 0) ? window.visualViewport.height : (window.innerHeight || 800);
              if (br.top < 8 || br.bottom > ih - 8) {
                scrollIfOffscreen(best);
                br = best.getBoundingClientRect();
              }
              var vv = window.visualViewport;
              var ox = vv ? (vv.offsetLeft || 0) : 0;
              var oy = vv ? (vv.offsetTop || 0) : 0;
              var iw = (vv && vv.width > 0) ? vv.width : (window.innerWidth || 400);
              var ih2 = (vv && vv.height > 0) ? vv.height : (window.innerHeight || 800);
              var cx = br.left + br.width / 2;
              var cy = br.top + br.height / 2;
              var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
              try { best.focus({ preventScroll: true }); } catch(e) {}
              try {
                if (typeof window.Touch !== 'undefined' && typeof window.TouchEvent !== 'undefined') {
                  var tObj = new window.Touch({ identifier: 1, target: best, clientX: cx, clientY: cy, pageX: cx + window.scrollX, pageY: cy + window.scrollY });
                  best.dispatchEvent(new window.TouchEvent('touchstart', { bubbles: true, cancelable: true, composed: true, touches: [tObj], targetTouches: [tObj], changedTouches: [tObj] }));
                  best.dispatchEvent(new window.TouchEvent('touchend', { bubbles: true, cancelable: true, composed: true, touches: [], targetTouches: [], changedTouches: [tObj] }));
                }
              } catch(e) {}
              try { best.dispatchEvent(new window.PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
              try { best.dispatchEvent(new window.MouseEvent('mousedown', opts)); } catch(e) {}
              try { best.dispatchEvent(new window.PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
              try { best.dispatchEvent(new window.MouseEvent('mouseup', opts)); } catch(e) {}
              try { best.click(); } catch(e) {}
              return JSON.stringify({
                ok: true,
                cx: cx - ox,
                cy: cy - oy,
                iw: iw,
                ih: ih2
              });
            })();
            """.trimIndent()
        )
        return fallbackRes?.takeIf { it.optBoolean("ok") }
    }

    private suspend fun runSms2FaStep(
        step: AutomationStep,
        ctx: CycleContext,
        onStepChanged: (AutomationStep) -> Unit,
        onLog: (String, Boolean) -> Unit
    ) {
        when (step) {
            AutomationStep.OPEN_2FA_URL -> {
                val twoFaUrl = ACCOUNTS_CENTER_TWO_FACTOR_URL
                ensureAccountsCenterClearBefore2Fa(ctx, twoFaUrl, AutomationStep.OPEN_2FA_URL, onStepChanged, onLog)
                val curUrl = getWebViewUrl().lowercase()
                val alreadyIn2Fa = curUrl.contains("accountscenter.meta.com") &&
                    curUrl.contains("two_factor") &&
                    !isConfirmHumanScreen() &&
                    !isCaptchaChallengeActive() &&
                    !isVerificationSelfieScreen() &&
                    waitForElement(
                        listOf("Get started", "Add additional method", "Additional methods", "Add a method", "Text message (SMS) or WhatsApp", "Text message (SMS)", "SMS or WhatsApp"),
                        85L
                    ) != null
                if (!alreadyIn2Fa) {
                    onLog("Opening Accounts Center 2FA directly inside active session...", false)
                    if (curUrl.contains("muse.ai") || isWaitlistVisible() || !curUrl.contains("accountscenter.meta.com")) {
                        navigateWaitlistToAccountsCenter2FaSequence(onLog)
                    } else {
                        openAccountsCenterFromMetaQuestIfNeeded(twoFaUrl, onLog)
                    }
                    ensureAccountsCenterClearBefore2Fa(ctx, twoFaUrl, AutomationStep.OPEN_2FA_URL, onStepChanged, onLog)
                }
            }

            AutomationStep.CLICK_GET_STARTED -> {
                val smsMethodTargets = listOf(
                    "Text message (SMS) or WhatsApp",
                    "Text message (SMS)",
                    "SMS or WhatsApp"
                )
                val qrScreenTargets = listOf(
                    "Scan this barcode/QR code",
                    "barcode/QR code",
                    "Scan this QR code",
                    "Copy key",
                    "We recommend downloading Duo Mobile",
                    "Set up via third-party app",
                    "Instructions for setup",
                    "Connect device",
                    "Get your code from your authentication app"
                )
                val phoneTargets = listOf(
                    "input[type=\"tel\"]",
                    "input[name*=\"phone\" i]",
                    "input[name*=\"mobile\" i]",
                    "Enter your phone number",
                    "Add phone number",
                    "Add a phone number",
                    "Add mobile number"
                )
                var deadline = System.currentTimeMillis() + LONG_POLL_MS
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (waitForElement(smsMethodTargets + phoneTargets, 110L) != null) {
                        return
                    }
                    val uNow = getWebViewUrl().lowercase()
                    if (uNow.contains("auth.meta.com") || uNow.contains("checkpoint")) {
                        val reloginSt = classifyReloginState()
                        if (reloginSt?.optBoolean("isQuest") == true) {
                            onLog("Meta Quest | LOG OUT active — opening 2FA setup...", false)
                            openAccountsCenterFromMetaQuestIfNeeded("https://accountscenter.meta.com/password_and_security/two_factor", onLog)
                            waitTick(60L)
                            continue
                        }
                        onLog("2FA session requires Meta re-login — continuing on auth.meta.com...", false)
                        runReloginAndCheckpointFlow(
                            ctx = ctx,
                            logOutFirst = reloginSt?.optBoolean("isChooser") == true,
                            targetUrlAfter = "https://accountscenter.meta.com/password_and_security/two_factor",
                            onStepChanged = onStepChanged,
                            onLog = onLog
                        )
                        onStepChanged(AutomationStep.CLICK_GET_STARTED)
                        deadline = System.currentTimeMillis() + LONG_POLL_MS
                        continue
                    }
                    if (isMetaAccountChooserPage() ||
                        isVerificationSelfieScreen() ||
                        isConfirmHumanScreen() ||
                        isCaptchaChallengeActive() ||
                        waitForElement(
                            listOf("Log in with your Meta Account", "Log in or create an account", "Use mobile number or email address"),
                            55L
                        ) != null
                    ) {
                        onLog("2FA session requires Meta verification — resolving cleanly...", false)
                        runReloginAndCheckpointFlow(
                            ctx = ctx,
                            logOutFirst = isMetaAccountChooserPage(),
                            targetUrlAfter = "https://accountscenter.meta.com/password_and_security/two_factor",
                            onStepChanged = onStepChanged,
                            onLog = onLog
                        )
                        onStepChanged(AutomationStep.CLICK_GET_STARTED)
                        deadline = System.currentTimeMillis() + LONG_POLL_MS
                        continue
                    }
                    val startBtn = waitForElement(listOf("Get started", "Add additional method", "Additional methods", "Add a method", "Set up two-factor authentication"), 55L)
                    if (startBtn != null) {
                        val startTargets = listOf(startBtn, "Get started", "Add additional method", "Additional methods", "Add a method", "Set up two-factor authentication")
                        val startClick = clickAccountsCenterActionButtonResilient(startTargets)
                        waitTick(75L, adaptive = false)
                        if (waitForElement(smsMethodTargets + phoneTargets, 60L) != null) {
                            return
                        }
                        if (startClick != null) {
                            val cx = startClick.optDouble("cx", -1.0)
                            val cy = startClick.optDouble("cy", -1.0)
                            val iw = startClick.optDouble("iw", 0.0)
                            val ih = startClick.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(75L, adaptive = false)
                            }
                        }
                        continue
                    }
                    if (waitForElement(listOf("input[type=\"password\"]", "Enter your password", "Re-enter your password", "Confirm your password"), 50L) != null) {
                        if (fillPasswordFieldIfVisible()) {
                            onLog("Auto-filled password on 2FA Get started...", false)
                            clickAccountsCenterActionButtonResilient(listOf("Continue", "Next", "Submit", "button[type=\"submit\"]"))
                            waitTick(100L)
                            continue
                        }
                    }
                    if (waitForElement(qrScreenTargets, 50L) != null) {
                        onLog("Detected Authenticator QR screen during Get Started; returning to 2FA methods...", false)
                        goBackFromAuthAppQrScreen(onLog)
                        waitTick(85L)
                        continue
                    }
                    val accountCardTargets = listOfNotNull(
                        ctx.username.takeIf { it.isNotBlank() },
                        ctx.username.takeIf { it.isNotBlank() }?.let { "@$it" },
                        ctx.displayName.takeIf { it.isNotBlank() },
                        ctx.email.takeIf { it.isNotBlank() },
                        "Meta account",
                        "Meta Horizon"
                    )
                    val card = if (accountCardTargets.isNotEmpty()) waitForElement(accountCardTargets, 60L) else null
                    if (card != null) {
                        val cardClick = clickAccountsCenterActionButtonResilient(listOf(card))
                        waitTick(100L)
                        if (waitForElement(smsMethodTargets + phoneTargets + listOf("Get started"), 70L) == null && cardClick != null) {
                            val cx = cardClick.optDouble("cx", -1.0)
                            val cy = cardClick.optDouble("cy", -1.0)
                            val iw = cardClick.optDouble("iw", 0.0)
                            val ih = cardClick.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(100L)
                            }
                        }
                        continue
                    }
                    val navTargets = waitForElement(listOf("Two-factor authentication", "Password and security"), 55L)
                    if (navTargets != null) {
                        clickAccountsCenterActionButtonResilient(listOf(navTargets))
                        waitTick(110L)
                        continue
                    }
                    waitTick(45L)
                }
                throw IllegalStateException("Get started button not found on 2FA")
            }

            AutomationStep.CLICK_SMS_WHATSAPP -> {
                val phoneTargets = listOf(
                    "input[type=\"tel\"]",
                    "input[name*=\"phone\" i]",
                    "input[name*=\"mobile\" i]",
                    "Enter your phone number",
                    "Add phone number",
                    "Add a phone number",
                    "Add mobile number"
                )
                val smsMethodTargets = listOf(
                    "Text message (SMS) or WhatsApp",
                    "Text message (SMS)",
                    "SMS or WhatsApp"
                )
                val qrScreenTargets = listOf(
                    "Scan this barcode/QR code",
                    "barcode/QR code",
                    "Scan this QR code",
                    "Copy key",
                    "We recommend downloading Duo Mobile",
                    "Set up via third-party app",
                    "Instructions for setup",
                    "Connect device",
                    "Get your code from your authentication app"
                )
                val twoFaUrl = "https://accountscenter.meta.com/password_and_security/two_factor"
                var deadline = System.currentTimeMillis() + LONG_POLL_MS
                var selected = false
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (ensureAccountsCenterClearBefore2Fa(ctx, twoFaUrl, AutomationStep.CLICK_SMS_WHATSAPP, onStepChanged, onLog)) {
                        deadline = System.currentTimeMillis() + LONG_POLL_MS
                        continue
                    }
                    if (waitForElement(phoneTargets, 60L) != null) {
                        selected = true
                        break
                    }
                    val onMethodPicker = waitForElement(smsMethodTargets, 55L) != null
                    if (!onMethodPicker && waitForElement(qrScreenTargets, 55L) != null) {
                        onLog("Detected Authenticator App screen; going back to select SMS / WhatsApp...", false)
                        goBackFromAuthAppQrScreen(onLog)
                        waitTick(85L)
                        continue
                    }
                    if (!onMethodPicker && waitForElement(listOf("Get started"), 55L) != null) {
                        runCatching { clickElement(listOf("Get started"), 800L) }
                        waitTick(95L)
                        continue
                    }
                    if (isSms2FaSelected() && !isAuthApp2FaSelected()) {
                        selected = true
                        break
                    }
                    val res = selectSms2FaOption()
                    if (res?.optBoolean("clicked") == true) {
                        waitTick(55L)
                        if (waitForElement(phoneTargets, 55L) != null || (isSms2FaSelected() && !isAuthApp2FaSelected())) {
                            selected = true
                            break
                        }
                        val cx = res.optDouble("cx", -1.0)
                        val cy = res.optDouble("cy", -1.0)
                        val rcx = res.optDouble("rcx", -1.0)
                        val rcy = res.optDouble("rcy", -1.0)
                        val iw = res.optDouble("iw", 0.0)
                        val ih = res.optDouble("ih", 0.0)
                        if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                            tapWebViewAtCssPoint(cx, cy, iw, ih)
                            waitTick(75L)
                            if (waitForElement(phoneTargets, 55L) != null || (isSms2FaSelected() && !isAuthApp2FaSelected())) {
                                selected = true
                                break
                            }
                        }
                        if (rcx > 0 && rcy > 0 && iw > 0 && ih > 0 && (rcx != cx || rcy != cy)) {
                            tapWebViewAtCssPoint(rcx, rcy, iw, ih)
                            waitTick(75L)
                            if (waitForElement(phoneTargets, 55L) != null || (isSms2FaSelected() && !isAuthApp2FaSelected())) {
                                selected = true
                                break
                            }
                        }
                        if (!res.optBoolean("hasRadio") && !res.optBoolean("anyRadioOnPage") && !isAuthApp2FaSelected()) {
                            selected = true
                            break
                        }
                    }
                    waitTick(45L)
                }
                if (!selected) {
                    throw IllegalStateException("Could not select Text message (SMS) or WhatsApp option")
                }
                onLog("Selected 2FA method: Text message (SMS) / WhatsApp.", false)
            }

            AutomationStep.CLICK_CONTINUE_2FA -> {
                val phoneTargets = listOf("input[type=\"tel\"]", "input[name*=\"phone\" i]", "input[name*=\"mobile\" i]", "Enter your phone number", "Add phone number", "Add a phone number", "Add mobile number")
                val smsMethodTargets = listOf(
                    "Text message (SMS) or WhatsApp",
                    "Text message (SMS)",
                    "SMS or WhatsApp"
                )
                val authAppTargets = listOf(
                    "Scan this barcode/QR code",
                    "barcode/QR code",
                    "Scan this QR code",
                    "Copy key",
                    "We recommend downloading Duo Mobile",
                    "Set up via third-party app",
                    "Instructions for setup",
                    "Connect device",
                    "Get your code from your authentication app"
                )
                val twoFaUrl = "https://accountscenter.meta.com/password_and_security/two_factor"
                var deadline = System.currentTimeMillis() + LONG_POLL_MS
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (ensureAccountsCenterClearBefore2Fa(ctx, twoFaUrl, AutomationStep.CLICK_CONTINUE_2FA, onStepChanged, onLog)) {
                        deadline = System.currentTimeMillis() + LONG_POLL_MS
                        continue
                    }
                    if (waitForElement(phoneTargets, 60L) != null) return
                    val onMethodPicker = waitForElement(smsMethodTargets, 55L) != null
                    if (!onMethodPicker && waitForElement(authAppTargets, 55L) != null) {
                        onLog("Detected Authenticator App screen; going back to select SMS/WhatsApp...", false)
                        goBackFromAuthAppQrScreen(onLog)
                        waitTick(85L)
                        continue
                    }
                    if (waitForElement(listOf("input[type=\"password\"]"), 55L) != null && fillPasswordFieldIfVisible()) {
                        runCatching { clickElement(listOf("Continue", "Next", "button[type=\"submit\"]"), 800L) }
                        waitTick(100L)
                        continue
                    }
                    if (onMethodPicker) {
                        if (!isSms2FaSelected() || isAuthApp2FaSelected()) {
                            val selRes = selectSms2FaOption()
                            waitTick(55L)
                            if ((!isSms2FaSelected() || isAuthApp2FaSelected()) && selRes != null) {
                                val cx = selRes.optDouble("cx", -1.0)
                                val cy = selRes.optDouble("cy", -1.0)
                                val rcx = selRes.optDouble("rcx", -1.0)
                                val rcy = selRes.optDouble("rcy", -1.0)
                                val iw = selRes.optDouble("iw", 0.0)
                                val ih = selRes.optDouble("ih", 0.0)
                                if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                    tapWebViewAtCssPoint(cx, cy, iw, ih)
                                    waitTick(65L)
                                }
                                if ((!isSms2FaSelected() || isAuthApp2FaSelected()) && rcx > 0 && rcy > 0 && iw > 0 && ih > 0) {
                                    tapWebViewAtCssPoint(rcx, rcy, iw, ih)
                                    waitTick(65L)
                                }
                            }
                            if (waitForElement(phoneTargets, 55L) != null) return
                            if (isAuthApp2FaSelected() || (selRes?.optBoolean("anyRadioOnPage") == true && !isSms2FaSelected())) {
                                continue
                            }
                        }
                    }
                    val nextBtn = clickAccountsCenterActionButtonResilient(listOf("Next", "Continue", "button[type=\"submit\"]"))
                    waitTick(95L)
                    if (waitForElement(phoneTargets, 60L) != null) return
                    if (nextBtn != null) {
                        val cx = nextBtn.optDouble("cx", -1.0)
                        val cy = nextBtn.optDouble("cy", -1.0)
                        val iw = nextBtn.optDouble("iw", 0.0)
                        val ih = nextBtn.optDouble("ih", 0.0)
                        if (cx > 0 && cy > 0 && iw > 0 && ih > 0 && waitForElement(authAppTargets, 50L) == null) {
                            tapWebViewAtCssPoint(cx, cy, iw, ih)
                        }
                    }
                    waitTick(75L)
                }
                throw IllegalStateException("2FA phone screen did not load")
            }

            AutomationStep.FILL_PHONE_2FA -> {
                val phoneInputSelectors = listOf("input[type=\"tel\"]", "input[name*=\"phone\" i]", "input[name*=\"mobile\" i]", "input[type=\"text\"]", "input:not([type])")
                val twoFaUrl = "https://accountscenter.meta.com/password_and_security/two_factor"
                var waitDeadline = System.currentTimeMillis() + POLL_ELEMENT_MS
                var existingNumberSelected = false
                val tailDigits = ctx.phone2faNational.takeLast(6)
                while (System.currentTimeMillis() < waitDeadline) {
                    checkNotStopped()
                    if (ensureAccountsCenterClearBefore2Fa(ctx, twoFaUrl, AutomationStep.FILL_PHONE_2FA, onStepChanged, onLog)) {
                        waitDeadline = System.currentTimeMillis() + POLL_ELEMENT_MS
                        continue
                    }
                    if (waitForElement(listOf("input[type=\"password\"]", "Enter your password", "Re-enter your password"), 65L) != null && fillPasswordFieldIfVisible()) {
                        onLog("Entered password before Add phone number...", false)
                        runCatching { clickElement(listOf("Continue", "Next", "Submit", "button[type=\"submit\"]"), 900L) }
                        waitTick(320L)
                        continue
                    }
                    if (tailDigits.length >= 6) {
                        val existingRadio = evalJsJson(
                            """
                            (function() {
                              var tail = ${JSONObject.quote(tailDigits)};
                              var items = Array.from(document.querySelectorAll('[role="radio"], input[type="radio"], label, [role="listitem"], [role="button"]'));
                              var match = items.find(function(el) {
                                var r = el.getBoundingClientRect();
                                if (!r || r.width < 20 || r.height < 14) return false;
                                var t = (el.innerText || el.textContent || el.getAttribute('aria-label') || '').replace(/\D+/g, '');
                                return t.includes(tail);
                              });
                              if (!match) return JSON.stringify({ found: false });
                              try { match.click(); } catch(e) {}
                              var r = match.getBoundingClientRect();
                              var vv = window.visualViewport;
                              var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                              var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                              return JSON.stringify({ found: true, cx: r.left + r.width / 2, cy: r.top + r.height / 2, iw: iw, ih: ih });
                            })();
                            """.trimIndent()
                        )
                        if (existingRadio?.optBoolean("found") == true) {
                            val cx = existingRadio.optDouble("cx", -1.0)
                            val cy = existingRadio.optDouble("cy", -1.0)
                            val iw = existingRadio.optDouble("iw", 0.0)
                            val ih = existingRadio.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                            }
                            existingNumberSelected = true
                            break
                        }
                    }
                    if (waitForElement(phoneInputSelectors, 110L) != null) break
                    waitTick(80L)
                }
                if (existingNumberSelected) {
                    onLog("Selected existing Contact Info number (${ctx.phone2fa}) for 2FA.", false)
                    waitTick(140L)
                    runCatching { clickElement(listOf("Next", "Continue", "button[type=\"submit\"]"), 900L) }
                    waitTick(160L)
                    return
                }

                // Step 1: FIRST click Change -> select user's chosen country code -> click Save BEFORE filling phone number!
                var pickerResult = ensureCountryCodeSelectedIfPresent(ctx.country)
                if (pickerResult.hasPicker && !pickerResult.matched) {
                    waitTick(350L)
                    pickerResult = ensureCountryCodeSelectedIfPresent(ctx.country)
                }
                if (pickerResult.hasPicker && !pickerResult.matched) {
                    throw IllegalStateException("Could not select ${ctx.country.displayName} (${ctx.country.dialCode}) before entering 2FA phone number")
                }

                val national = ctx.phone2faNational.ifBlank { ctx.country.generatePhone() }
                val phoneToFill = formatPhoneForEntry(
                    country = ctx.country,
                    national = national,
                    hasCountryPicker = pickerResult.hasPicker,
                    countryPickerMatched = pickerResult.matched
                )
                ctx.phone2faNational = national
                ctx.phone2fa = if (ctx.country == Country2Fa.BD) national else "${ctx.country.dialCode}$national"
                onLog(
                    "Country ${ctx.country.displayName} (${ctx.country.dialCode}) ready (pickerMatched=${pickerResult.matched}) — filling phone: $phoneToFill",
                    false
                )
                fillInput(
                    phoneInputSelectors,
                    phoneToFill,
                    matchDigitsOnly = true
                )
                waitTick(140L)
                runCatching { clickElement(listOf("Next", "Continue", "button[type=\"submit\"]"), 900L) }
                waitTick(160L)
            }

            AutomationStep.CLICK_NEXT_2FA -> {
                val smsSentTargets = listOf(
                    "Enter confirmation code",
                    "Enter code",
                    "Enter the 6-digit code",
                    "Check your messages",
                    "We sent a code",
                    "Resend code",
                    "input[autocomplete=\"one-time-code\"]",
                    "input[maxlength=\"6\"]"
                )
                val phoneInputSelectors = listOf("input[type=\"tel\"]", "input[name*=\"phone\" i]", "input[name*=\"mobile\" i]", "input[type=\"text\"]", "input:not([type])")
                var redErrorRecoveryCount = 0
                if (waitForElement(smsSentTargets, 80L) != null) {
                    onLog("SMS/WhatsApp verification prompt active — moving to Contact Info within 1s...", false)
                    dismissModalWithCrossButton(onLog, maxAttempts = 1)
                    return
                }
                for (tapTry in 1..6) {
                    checkNotStopped()
                    if (waitForElement(smsSentTargets, 65L) != null) {
                        onLog("SMS/WhatsApp OTP prompt appeared — moving to Contact Info within 1s...", false)
                        dismissModalWithCrossButton(onLog, maxAttempts = 1)
                        return
                    }
                    val bodyLower = evalJsString("((document.body && document.body.innerText) || '').toLowerCase()").orEmpty()
                    val redError = extractPhoneFormErrorReason(bodyLower)
                    if (redError != null) {
                        if (redErrorRecoveryCount < 3) {
                            redErrorRecoveryCount++
                            waitTick(320L)
                            val recheck = ensureCountryCodeSelectedIfPresent(ctx.country)
                            if (recheck.hasPicker && !recheck.matched) {
                                throw IllegalStateException("Phone rejected ($redError) and country picker could not match ${ctx.country.dialCode}")
                            }
                            val (freshNational, freshEmail) = regenerateFreshPhoneAndEmail(
                                ctx = ctx,
                                country = ctx.country,
                                preferGmail = false,
                                updateSignupEmail = !ctx.emailDeleted && ctx.email.isBlank()
                            )
                            val freshPhone = formatPhoneForEntry(
                                country = ctx.country,
                                national = freshNational,
                                hasCountryPicker = recheck.hasPicker,
                                countryPickerMatched = recheck.matched
                            )
                            onLog("Phone validation error ('$redError') — generated fresh number ($freshPhone) & email ($freshEmail), retrying...", true)
                            fillInput(phoneInputSelectors, freshPhone, matchDigitsOnly = true)
                            waitTick(140L)
                        } else {
                            throw IllegalStateException("Meta phone form rejected ($redError)")
                        }
                    }

                    val telStillPresent = getInputValueBySelectors(
                        listOf("input[type=\"tel\"]", "input[name*=\"phone\" i]", "input[name*=\"mobile\" i]")
                    ) != null
                    val btn = waitForElement(listOf("Next", "Continue", "Done", "button[type=\"submit\"]"), 140L)
                    if (btn != null && telStillPresent) {
                        val submitList = listOf(btn, "Next", "Continue", "Done")
                        if (checkSpinnerBusy(submitList)?.optBoolean("busy") == true) {
                            if (waitWhileButtonOrDialogSpinning(submitList, 5_500L) {
                                    waitForElement(smsSentTargets, 55L) != null
                                }
                            ) {
                                onLog("SMS/WhatsApp OTP prompt appeared — moving to Contact Info within 1s...", false)
                                dismissModalWithCrossButton(onLog, maxAttempts = 1)
                                return
                            }
                            continue
                        }
                        val nextClick = clickAccountsCenterActionButtonResilient(submitList)
                        waitTick(180L)
                        if (waitForElement(smsSentTargets, 140L) != null) {
                            onLog("SMS/WhatsApp OTP prompt appeared — moving to Contact Info within 1s...", false)
                            dismissModalWithCrossButton(onLog, maxAttempts = 1)
                            return
                        }
                        val nextVerify = if (nextClick != null) {
                            evalJsJson(SmartDomEngine.buildPostClickVerifyJs(nextClick, smsSentTargets))
                        } else null
                        val nextSpinning = isPageLoading ||
                            nextVerify?.optBoolean("isSpinning") == true ||
                            nextVerify?.optBoolean("dialogSpinner") == true ||
                            nextVerify?.optBoolean("targetDisabled") == true
                        if (nextSpinning) {
                            if (waitWhileButtonOrDialogSpinning(submitList, 5_500L) {
                                    waitForElement(smsSentTargets, 55L) != null
                                }
                            ) {
                                onLog("SMS/WhatsApp OTP prompt appeared — moving to Contact Info within 1s...", false)
                                dismissModalWithCrossButton(onLog, maxAttempts = 1)
                                return
                            }
                        } else if (nextClick != null) {
                            val cx = nextClick.optDouble("cx", -1.0)
                            val cy = nextClick.optDouble("cy", -1.0)
                            val iw = nextClick.optDouble("iw", 0.0)
                            val ih = nextClick.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(180L)
                            }
                            if (tapTry >= 2 &&
                                checkSpinnerBusy(submitList)?.optBoolean("busy") != true &&
                                waitForElement(smsSentTargets, 140L) == null
                            ) {
                                pressEnterOnWebView()
                                waitTick(150L)
                            }
                        }
                        if (waitForElement(smsSentTargets, 320L) != null) {
                            onLog("SMS/WhatsApp OTP prompt appeared — moving to Contact Info within 1s...", false)
                            dismissModalWithCrossButton(onLog, maxAttempts = 1)
                            return
                        }
                    } else if (!telStillPresent) {
                        if (waitForElement(smsSentTargets, 700L) != null) {
                            onLog("SMS/WhatsApp OTP prompt appeared — moving to Contact Info within 1s...", false)
                            dismissModalWithCrossButton(onLog, maxAttempts = 1)
                        }
                        return
                    } else {
                        waitTick(95L)
                    }
                }
            }

            else -> Unit
        }
    }

    private suspend fun dismissModalWithCrossButton(
        onLog: (String, Boolean) -> Unit,
        maxAttempts: Int = 2
    ): Boolean {
        for (attempt in 1..maxAttempts.coerceAtLeast(1)) {
            checkNotStopped()
            val closeHit = evalJsJson(
                """
                (function() {
                  $JS_SCROLL_IF_NEEDED
                  var isVis = function(el) {
                    if (!el || !el.isConnected) return false;
                    if (el.closest && el.closest('[aria-hidden="true"], [inert]')) return false;
                    var cur = el;
                    while (cur && cur.nodeType === 1) {
                      var st = window.getComputedStyle(cur);
                      if (st.display === 'none' || st.visibility === 'hidden' || st.visibility === 'collapse' || parseFloat(st.opacity || '1') <= 0.04) return false;
                      cur = cur.parentElement;
                    }
                    var r = el.getBoundingClientRect();
                    return r && r.width >= 16 && r.height >= 16;
                  };
                  var isEnabled = function(el) {
                    if (!el || el.disabled || (el.hasAttribute && el.hasAttribute('disabled')) || el.getAttribute('aria-disabled') === 'true') return false;
                    if (el.closest && el.closest('[aria-disabled="true"], [disabled], [inert]')) return false;
                    var st = window.getComputedStyle(el);
                    return !st || st.pointerEvents !== 'none';
                  };
                  var isOnTop = function(el) {
                    var r = el.getBoundingClientRect();
                    var cx = r.left + r.width / 2;
                    var cy = r.top + r.height / 2;
                    if (cx <= 1 || cy <= 1 || cx >= window.innerWidth - 1 || cy >= window.innerHeight - 1) return false;
                    var topEl = document.elementFromPoint(cx, cy);
                    return !topEl || el === topEl || el.contains(topEl) || topEl.contains(el);
                  };
                  var dialogs = Array.from(document.querySelectorAll('[role="dialog"], [aria-modal="true"]')).filter(isVis);
                  var root = dialogs.length > 0 ? dialogs[dialogs.length - 1] : document;
                  var cands = Array.from(root.querySelectorAll('button, [role="button"], a[role="button"], [tabindex="0"]'))
                    .filter(function(el) { return isVis(el) && isEnabled(el) && isOnTop(el); });
                  var rootRect = dialogs.length > 0 ? root.getBoundingClientRect() : { top: 0, left: 0, right: window.innerWidth };
                  var scored = [];
                  for (var i = 0; i < cands.length; i++) {
                    var el = cands[i];
                    var txt = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                    var al = ((el.getAttribute('aria-label') || '') + ' ' + (el.getAttribute('title') || '')).toLowerCase();
                    var r = el.getBoundingClientRect();
                    var score = 0;
                    if (al.includes('close') || al.includes('dismiss')) score += 100;
                    if (txt === '×' || txt === '✕' || txt === 'x' || txt === 'close') score += 95;
                    if (!!el.querySelector('svg') && txt === '' && r.width <= 72 && r.height <= 72 && r.top <= rootRect.top + 120) {
                      score += 65;
                    }
                    if (score <= 0) continue;
                    scored.push({ el: el, score: score, area: r.width * r.height });
                  }
                  if (scored.length === 0) return JSON.stringify({ clicked: false });
                  scored.sort(function(a, b) {
                    if (b.score !== a.score) return b.score - a.score;
                    return a.area - b.area;
                  });
                  var btn = scored[0].el;
                  var r = btn.getBoundingClientRect();
                  var vv = window.visualViewport;
                  var ox = vv ? (vv.offsetLeft || 0) : 0;
                  var oy = vv ? (vv.offsetTop || 0) : 0;
                  var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                  var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                  var cx = r.left + r.width / 2;
                  var cy = r.top + r.height / 2;
                  var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
                  try { btn.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                  try { btn.dispatchEvent(new MouseEvent('mousedown', opts)); } catch(e) {}
                  try { btn.dispatchEvent(new MouseEvent('mouseup', opts)); } catch(e) {}
                  try { btn.click(); } catch(e) {}
                  return JSON.stringify({ clicked: true, cx: cx - ox, cy: cy - oy, iw: iw, ih: ih });
                })();
                """.trimIndent()
            )
            if (closeHit?.optBoolean("clicked") != true) {
                waitTick(90L, adaptive = false)
                continue
            }
            waitTick(160L, adaptive = false)
            val confirmLeave = waitForElement(listOf("Discard", "Leave", "Cancel setup", "Exit"), 160L)
            if (confirmLeave != null) {
                runCatching { clickElement(listOf(confirmLeave, "Discard", "Leave"), 650L) }
                waitTick(140L, adaptive = false)
            }
            val otpStillOpen = waitForElement(listOf("Enter confirmation code", "Resend code", "input[autocomplete=\"one-time-code\"]"), 90L) != null
            if (!otpStillOpen) {
                onLog("Closed SMS 2FA prompt via Cross (X).", false)
                return true
            }
            tapWebViewVerifiedTarget(closeHit)
            waitTick(160L, adaptive = false)
            val confirmLeaveAfter = waitForElement(listOf("Discard", "Leave"), 120L)
            if (confirmLeaveAfter != null) {
                runCatching { clickElement(listOf(confirmLeaveAfter), 650L) }
                waitTick(120L, adaptive = false)
            }
            if (waitForElement(listOf("Enter confirmation code", "Resend code"), 120L) == null) {
                return true
            }
        }
        return false
    }

    private suspend fun runContactMobileStep(
        step: AutomationStep,
        ctx: CycleContext,
        onLog: (String, Boolean) -> Unit,
        onStepChanged: ((AutomationStep) -> Unit)? = null
    ) {
        when (step) {
            AutomationStep.OPEN_CONTACT_POINTS -> {
                onLog("Opening $ACCOUNTS_CENTER_CONTACT_POINTS_URL immediately (phone ${ctx.phone2fa})...", false)
                val targetUrl = ACCOUNTS_CENTER_CONTACT_POINTS_URL
                if (waitForElement(listOf("Enter confirmation code", "Resend code"), 45L) != null) {
                    dismissModalWithCrossButton(onLog, maxAttempts = 1)
                }
                forceNavigateToAccountsCenterUrl(targetUrl, onLog)
                var uNow = getWebViewUrl().lowercase()
                if (!uNow.contains("contact_points") &&
                    !uNow.contains("auth.meta.com") &&
                    !uNow.contains("checkpoint") &&
                    !isMetaAccountChooserPage()
                ) {
                    openAccountsCenterFromMetaQuestIfNeeded(targetUrl, onLog)
                    uNow = getWebViewUrl().lowercase()
                }
                if (!uNow.contains("accountscenter.meta.com") || isMetaAccountChooserPage()) {
                    onLog("Contact Info requires Meta sign-in — completing login with email & password...", false)
                    runReloginAndCheckpointFlow(
                        ctx = ctx,
                        logOutFirst = isMetaAccountChooserPage(),
                        targetUrlAfter = targetUrl,
                        onStepChanged = { st -> onStepChanged?.invoke(st) },
                        onLog = onLog
                    )
                    onStepChanged?.invoke(AutomationStep.OPEN_CONTACT_POINTS)
                }
            }

            AutomationStep.CLICK_ADD_CONTACT -> {
                val addMobileTargets = listOf("Add mobile number", "Add a mobile number", "Add phone number", "Add a phone number")
                val addContactTargets = listOf("Add new contact info", "Add new contact", "Add a new contact", "Add contact info", "Add contact", "Personal details")
                val deadline = System.currentTimeMillis() + LONG_POLL_MS
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (waitForElement(listOf("input[type=\"password\"]", "Enter your password", "Re-enter your password", "Confirm your password"), 55L) != null &&
                        fillPasswordFieldIfVisible()
                    ) {
                        onLog("Auto-filled password on Contact Info...", false)
                        runCatching { clickElement(listOf("Continue", "Next", "Submit", "Confirm", "button[type=\"submit\"]"), 800L) }
                        waitTick(120L)
                        continue
                    }
                    if (waitForElement(addMobileTargets, 55L) != null) return
                    val matched = waitForElement(addContactTargets, 65L)
                    if (matched != null) {
                        val res = runCatching { clickElement(listOf(matched), 850L) }.getOrNull()
                        if (waitForElement(addMobileTargets, 160L) != null) return
                        val pt = res?.takeIf { it.optDouble("cx", -1.0) > 0 } ?: evalJsJson(
                            """
                            (function() {
                              $JS_SCROLL_IF_NEEDED
                              var nodes = Array.from(document.querySelectorAll('a, button, [role="button"], [tabindex="0"], span, div'));
                              var hits = nodes.filter(function(n) {
                                var r = n.getBoundingClientRect();
                                if (!r || r.width < 20 || r.height < 14) return false;
                                var t = (n.innerText || n.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                                return t === 'add new contact info' || t === 'add new contact' || t === 'add a new contact';
                              }).sort(function(a, b) {
                                var ra = a.getBoundingClientRect();
                                var rb = b.getBoundingClientRect();
                                return (ra.width * ra.height) - (rb.width * rb.height);
                              });
                              var el = hits[0];
                              if (!el) return JSON.stringify({ ok: false });
                              scrollIfOffscreen(el);
                              var r = el.getBoundingClientRect();
                              var vv = window.visualViewport;
                              var ox = vv ? (vv.offsetLeft || 0) : 0;
                              var oy = vv ? (vv.offsetTop || 0) : 0;
                              var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                              var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                              return JSON.stringify({ ok: true, cx: r.left + r.width / 2 - ox, cy: r.top + r.height / 2 - oy, iw: iw, ih: ih });
                            })();
                            """.trimIndent()
                        )
                        if (pt != null) {
                            val cx = pt.optDouble("cx", -1.0)
                            val cy = pt.optDouble("cy", -1.0)
                            val iw = pt.optDouble("iw", 0.0)
                            val ih = pt.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                if (waitForElement(addMobileTargets, 520L) != null) return
                            }
                        }
                        waitTick(65L)
                        continue
                    }
                    val contactInfoRow = waitForElement(listOf("Contact info"), 55L)
                    if (contactInfoRow != null &&
                        waitForElement(listOf("Add new contact info", "Add new contact"), 45L) == null
                    ) {
                        runCatching { clickElement(listOf("Contact info"), 750L) }
                        waitTick(90L)
                        continue
                    }
                    waitTick(45L)
                }
                throw IllegalStateException("Add new contact info not found")
            }

            AutomationStep.CLICK_ADD_MOBILE -> {
                val addMobileTargets = listOf("Add mobile number", "Add a mobile number", "Add phone number", "Add a phone number")
                val phoneInputTargets = listOf(
                    "input[type=\"tel\"]",
                    "input[name*=\"phone\" i]",
                    "input[name*=\"mobile\" i]",
                    "input[placeholder*=\"mobile\" i]",
                    "input[placeholder*=\"phone\" i]",
                    "input[aria-label*=\"mobile\" i]",
                    "input[aria-label*=\"phone\" i]",
                    "Enter mobile number",
                    "Enter your mobile number",
                    "Enter your phone number"
                )
                if (waitForElement(phoneInputTargets, 60L) != null) return
                val matched = waitForElement(addMobileTargets, POLL_ELEMENT_MS)
                    ?: throw IllegalStateException("Add mobile number option not found")
                for (clickTry in 1..5) {
                    checkNotStopped()
                    if (waitForElement(listOf("input[type=\"password\"]", "Enter your password", "Re-enter your password", "Confirm your password"), 50L) != null &&
                        fillPasswordFieldIfVisible()
                    ) {
                        onLog("Auto-filled password before Add mobile number...", false)
                        runCatching { clickElement(listOf("Continue", "Next", "Submit", "Confirm", "button[type=\"submit\"]"), 800L) }
                        waitTick(140L)
                    }
                    if (waitForElement(phoneInputTargets, 55L) != null) return
                    val clicked = runCatching { clickElement(listOf(matched) + addMobileTargets, 850L) }.getOrNull()
                    if (waitForElement(phoneInputTargets, 160L) != null) return
                    if (clicked != null) {
                        val cx = clicked.optDouble("cx", -1.0)
                        val cy = clicked.optDouble("cy", -1.0)
                        val iw = clicked.optDouble("iw", 0.0)
                        val ih = clicked.optDouble("ih", 0.0)
                        if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                            tapWebViewAtCssPoint(cx, cy, iw, ih)
                            if (waitForElement(phoneInputTargets, 550L) != null) return
                        }
                    }
                }
                waitForElement(phoneInputTargets, LONG_POLL_MS)
                    ?: throw IllegalStateException("Mobile number input screen did not open")
            }

            AutomationStep.FILL_PHONE_CONTACT -> {
                val phoneSelectors = listOf(
                    "input[type=\"tel\"]",
                    "input[name*=\"phone\" i]",
                    "input[name*=\"mobile\" i]",
                    "input[placeholder*=\"mobile\" i]",
                    "input[placeholder*=\"phone\" i]",
                    "input[aria-label*=\"mobile\" i]",
                    "input[aria-label*=\"phone\" i]",
                    "input[type=\"text\"]",
                    "input:not([type])"
                )
                val waitContactPhoneDeadline = System.currentTimeMillis() + POLL_ELEMENT_MS
                var phoneVisible = false
                while (System.currentTimeMillis() < waitContactPhoneDeadline) {
                    checkNotStopped()
                    if (waitForElement(listOf("input[type=\"password\"]", "Enter your password", "Re-enter your password"), 65L) != null && fillPasswordFieldIfVisible()) {
                        onLog("Entered password before Contact mobile number...", false)
                        runCatching { clickElement(listOf("Continue", "Next", "Submit", "button[type=\"submit\"]"), 900L) }
                        waitTick(300L)
                        continue
                    }
                    if (waitForElement(phoneSelectors, 110L) != null) {
                        phoneVisible = true
                        break
                    }
                    waitTick(80L)
                }
                if (!phoneVisible) {
                    throw IllegalStateException("Phone input not visible on Contact Info")
                }

                // Select country code via Change -> Save BEFORE filling phone number
                var pickerResult = ensureCountryCodeSelectedIfPresent(ctx.country)
                if (pickerResult.hasPicker && !pickerResult.matched) {
                    waitTick(350L)
                    pickerResult = ensureCountryCodeSelectedIfPresent(ctx.country)
                }
                if (pickerResult.hasPicker && !pickerResult.matched) {
                    throw IllegalStateException("Could not select ${ctx.country.displayName} (${ctx.country.dialCode}) before entering contact phone number")
                }

                val national = ctx.phone2faNational.ifBlank { ctx.country.generatePhone() }
                val phone = formatPhoneForEntry(
                    country = ctx.country,
                    national = national,
                    hasCountryPicker = pickerResult.hasPicker,
                    countryPickerMatched = pickerResult.matched
                )
                ctx.phone2faNational = national
                ctx.phone2fa = if (ctx.country == Country2Fa.BD) national else "${ctx.country.dialCode}$national"
                onLog(
                    "Country ${ctx.country.displayName} (${ctx.country.dialCode}) ready (pickerMatched=${pickerResult.matched}) — filling contact phone: $phone",
                    false
                )
                fillInput(phoneSelectors, phone, matchDigitsOnly = true)
                waitTick(120L)

                // Ensure at least one account checkbox is selected if Meta displays account checkboxes on Add mobile number
                val boxRes = evalJsJson(
                    """
                    (function() {
                      $JS_SCROLL_IF_NEEDED
                      var queryDeep = function(sel) {
                        var out = [];
                        var visit = function(root) {
                          if (!root || typeof root.querySelectorAll !== 'function') return;
                          try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                          var all = root.querySelectorAll('*');
                          for (var i = 0; i < all.length; i++) if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                        };
                        visit(document);
                        return out;
                      };
                      var boxes = queryDeep('input[type="checkbox"], [role="checkbox"]');
                      if (boxes.length === 0) return JSON.stringify({ hasBoxes: false, checked: true });
                      var isChecked = function(b) {
                        return b.checked === true || b.getAttribute('aria-checked') === 'true';
                      };
                      if (boxes.some(isChecked)) return JSON.stringify({ hasBoxes: true, checked: true });
                      var first = boxes[0];
                      var row = (first.closest && first.closest('label, [role="checkbox"], [role="listitem"], [role="button"]')) || first;
                      scrollIfOffscreen(row);
                      var r = row.getBoundingClientRect();
                      if (!r || r.width < 2 || r.height < 2) r = first.getBoundingClientRect();
                      var vv = window.visualViewport;
                      var ox = vv ? (vv.offsetLeft || 0) : 0;
                      var oy = vv ? (vv.offsetTop || 0) : 0;
                      var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                      var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                      var cx = r.left + r.width / 2;
                      var cy = r.top + r.height / 2;
                      var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
                      try { row.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                      row.dispatchEvent(new MouseEvent('mousedown', opts));
                      try { row.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                      row.dispatchEvent(new MouseEvent('mouseup', opts));
                      try { row.click(); } catch(e) {}
                      if (!isChecked(first)) { try { first.click(); } catch(e) {} }
                      return JSON.stringify({
                        hasBoxes: true,
                        checked: boxes.some(isChecked),
                        cx: cx - ox,
                        cy: cy - oy,
                        iw: iw,
                        ih: ih
                      });
                    })();
                    """.trimIndent()
                )
                if (boxRes?.optBoolean("hasBoxes") == true && boxRes.optBoolean("checked") != true) {
                    val cx = boxRes.optDouble("cx", -1.0)
                    val cy = boxRes.optDouble("cy", -1.0)
                    val iw = boxRes.optDouble("iw", 0.0)
                    val ih = boxRes.optDouble("ih", 0.0)
                    if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                        tapWebViewAtCssPoint(cx, cy, iw, ih)
                    }
                }
                waitTick(45L)

                var done = false
                for (clickTry in 1..5) {
                    checkNotStopped()
                    val submitBtnTargets = listOf("Next", "Continue", "Save", "button[type=\"submit\"]")
                    if (checkSpinnerBusy(submitBtnTargets)?.optBoolean("busy") == true) {
                        waitWhileButtonOrDialogSpinning(submitBtnTargets, 4_500L)
                    }
                    val res = runCatching { clickElement(submitBtnTargets, 850L) }.getOrNull()
                    waitTick(180L)
                    if (res != null) {
                        val v = evalJsJson(SmartDomEngine.buildPostClickVerifyJs(res, listOf("Done", "Close", "Add new contact info", "You've added your number")))
                        val spinning = isPageLoading || v?.optBoolean("isSpinning") == true || v?.optBoolean("dialogSpinner") == true || v?.optBoolean("targetDisabled") == true
                        if (!spinning && v?.optBoolean("nextFound") != true) {
                            val cx = res.optDouble("cx", -1.0)
                            val cy = res.optDouble("cy", -1.0)
                            val iw = res.optDouble("iw", 0.0)
                            val ih = res.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                            }
                        }
                    }
                    val confirmDeadline = System.currentTimeMillis() + 3400L
                    while (System.currentTimeMillis() < confirmDeadline) {
                        checkNotStopped()
                        val st = evalJsJson(
                            """
                            (function() {
                              var b = ((document.body && document.body.innerText) || '').replace(/\s+/g, ' ').toLowerCase();
                              var onForm = b.includes('add mobile number') || b.includes('add a mobile number') || b.includes('you can use this mobile number') || b.includes('choose accounts for this number');
                              var addedMsg = b.includes("you've added your number") || b.includes('you added your mobile number') || b.includes('your mobile number has been added') || b.includes('phone number added') || b.includes('added your number');
                              var backOnList = b.includes('add new contact info') || b.includes('add new contact') || b.includes('add a new contact');
                              var stayVisible = b.includes('stay on this page');
                              var pwdInput = !!document.querySelector('input[type="password"]');
                              var phoneInputs = Array.from(document.querySelectorAll('input[type="tel"], input[type="text"], input:not([type])')).filter(function(el) {
                                if (el.disabled || el.readOnly) return false;
                                var t = (el.type || '').toLowerCase();
                                if (t === 'hidden' || t === 'password' || t === 'checkbox' || t === 'radio' || t === 'submit' || t === 'button' || t === 'search') return false;
                                var r = el.getBoundingClientRect();
                                return r && r.width > 12 && r.height > 8;
                              });
                              var btns = Array.from(document.querySelectorAll('button, [role="button"], a[role="button"]')).filter(function(el) {
                                var r = el.getBoundingClientRect();
                                return r && r.width > 12 && r.height > 8 && !el.disabled && el.getAttribute('aria-disabled') !== 'true';
                              });
                              var doneBtn = btns.find(function(el) {
                                var l = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim().toLowerCase();
                                return l === 'done' || l === 'close' || l === 'confirm';
                              });
                                return JSON.stringify({
                                  onForm: onForm,
                                  addedMsg: addedMsg,
                                  backOnList: backOnList,
                                  stayVisible: stayVisible,
                                  pwdInput: pwdInput,
                                  hasPhoneInput: phoneInputs.length > 0,
                                  hasDoneBtn: !!doneBtn,
                                  doneText: doneBtn ? (doneBtn.innerText || doneBtn.textContent || '').trim() : '',
                                  bodyLower: b.slice(0, 1200)
                                });
                              })();
                            """.trimIndent()
                        )
                        if (st != null) {
                            val redError = extractPhoneFormErrorReason(st.optString("bodyLower"))
                            if (redError != null) {
                                val recheck = ensureCountryCodeSelectedIfPresent(ctx.country)
                                if (recheck.hasPicker && !recheck.matched) {
                                    throw IllegalStateException("Contact phone rejected ($redError) and country picker could not match ${ctx.country.dialCode}")
                                }
                                val (freshNational, freshEmail) = regenerateFreshPhoneAndEmail(
                                    ctx = ctx,
                                    country = ctx.country,
                                    preferGmail = false,
                                    updateSignupEmail = false
                                )
                                val freshPhone = formatPhoneForEntry(
                                    country = ctx.country,
                                    national = freshNational,
                                    hasCountryPicker = recheck.hasPicker,
                                    countryPickerMatched = recheck.matched
                                )
                                onLog("Contact phone validation error ('$redError') — generated fresh number ($freshPhone) & email ($freshEmail), retrying...", true)
                                fillInput(phoneSelectors, freshPhone, matchDigitsOnly = true)
                                waitTick(140L)
                                break
                            }
                            if (st.optBoolean("stayVisible")) {
                                runCatching { clickElement(listOf("Stay on this page"), 550L) }
                                waitTick(75L)
                            }
                            if (st.optBoolean("pwdInput") && fillPasswordFieldIfVisible()) {
                                runCatching { clickElement(listOf("Continue", "Next", "button[type=\"submit\"]"), 850L) }
                                waitTick(100L)
                                continue
                            }
                            val onForm = st.optBoolean("onForm")
                            val addedMsg = st.optBoolean("addedMsg")
                            val backOnList = st.optBoolean("backOnList")
                            val hasPhoneInput = st.optBoolean("hasPhoneInput")
                            val hasDoneBtn = st.optBoolean("hasDoneBtn")
                            if (hasDoneBtn && (!onForm || addedMsg)) {
                                val label = st.optString("doneText").ifBlank { "Done" }
                                runCatching { clickElement(listOf(label, "Done", "Close", "Confirm"), 700L) }
                                waitTick(80L)
                                done = true
                                break
                            }
                            if ((addedMsg || backOnList) && !onForm) {
                                done = true
                                break
                            }
                            if (!hasPhoneInput && !onForm) {
                                waitTick(65L)
                                done = true
                                break
                            }
                        }
                        waitTick(45L)
                    }
                    if (done) break
                }
                if (!done) {
                    throw IllegalStateException("Mobile number submission did not complete on Contact Info")
                }
                ctx.phoneAddedConfirmed = true
                onLog("Stage 2 confirmed: Added mobile number (${ctx.phone2fa}) to Contact Info.", false)
            }

            else -> Unit
        }
    }

    private suspend fun runAuthApp2FaStep(
        step: AutomationStep,
        ctx: CycleContext,
        onLog: (String, Boolean) -> Unit
    ) {
        when (step) {
            AutomationStep.SETUP_AUTH_APP_2FA -> {
                if (ctx.twoFactorEnabled && ctx.twoFactorKey.isNotBlank()) return
                if (!getWebViewUrl().contains("two_factor", ignoreCase = true)) {
                    onLog("Opening $ACCOUNTS_CENTER_TWO_FACTOR_URL immediately for Authentication app...", false)
                    forceNavigateToAccountsCenterUrl(ACCOUNTS_CENTER_TWO_FACTOR_URL, onLog)
                    ensureAccountsCenterClearBefore2Fa(ctx, ACCOUNTS_CENTER_TWO_FACTOR_URL, AutomationStep.SETUP_AUTH_APP_2FA, { }, onLog)
                    if (!getWebViewUrl().contains("two_factor", ignoreCase = true)) {
                        openAccountsCenterFromMetaQuestIfNeeded(ACCOUNTS_CENTER_TWO_FACTOR_URL, onLog)
                    }
                }

                val otpScreenTargets = listOf(
                    "Get your code from your authentication app",
                    "Enter the 6-digit code generated by your authentication app",
                    "input[aria-label*=\"Enter code\" i]",
                    "input[placeholder*=\"Enter code\" i]"
                )
                val qrTargets = listOf(
                    "Scan this QR code",
                    "Copy key",
                    "Copy and enter 6-digit code",
                    "Set up via third-party app",
                    "Instructions for setup",
                    "Use an authentication app",
                    "Enter this key"
                )
                val enterCodeTargets = listOf("Enter code", "Next", "Continue", "button[type=\"submit\"]")
                var clipboardFallbackTried = false
                val deadline = System.currentTimeMillis() + 55_000L
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (waitForElement(listOf("This page isn't available", "Sorry, something went wrong", "Try again"), 60L) != null &&
                        waitForElement(qrTargets + otpScreenTargets + listOf("Authentication app"), 60L) == null
                    ) {
                        onLog("Accounts Center 2FA showed temporary error; reloading...", true)
                        navigateAndWait("https://accountscenter.meta.com/password_and_security/two_factor", 450L)
                        continue
                    }
                    if (handleConnectDeviceIfPresent(onLog)) {
                        waitTick(320L)
                        if (ctx.twoFactorKey.isNotBlank()) return
                        continue
                    }
                    if (ctx.twoFactorKey.isNotBlank() && waitForElement(otpScreenTargets, 90L) != null) {
                        waitTick(240L)
                        return
                    }

                    if (ctx.twoFactorKey.isBlank()) {
                        val onQrOrKeyScreen = waitForElement(qrTargets, 70L) != null
                        val hasCopyKeyButton = onQrOrKeyScreen && waitForElement(
                            listOf("Copy key", "Copy setup key", "Copy and enter 6-digit code", "Copy"),
                            50L
                        ) != null
                        var extracted = extract2FaSecretKeyFromDom(
                            allowClipboardClick = onQrOrKeyScreen && hasCopyKeyButton && !clipboardFallbackTried
                        )
                        if (hasCopyKeyButton) {
                            clipboardFallbackTried = true
                        }
                        if (extracted == null && hasCopyKeyButton) {
                            // Ensure "Copy key" was explicitly pressed if JS interception missed it, then read system clipboard
                            val copyHit = runCatching {
                                clickElement(listOf("Copy key", "Copy setup key", "Copy and enter 6-digit code", "Copy"), 750L)
                            }.getOrNull()
                            if (copyHit != null) {
                                waitTick(180L, adaptive = false)
                                extracted = extract2FaSecretKeyFromDom(allowClipboardClick = false)
                                    ?: readValid2FaKeyFromSystemClipboard()
                            }
                        }
                        if (extracted != null && TotpGenerator.isValidBase32Secret(extracted)) {
                            ctx.twoFactorKey = extracted
                            onLog("Copied & extracted 2FA Secret Key: $extracted", false)
                            waitTick(120L)
                        }
                    }
                    if (ctx.twoFactorKey.isNotBlank() && TotpGenerator.isValidBase32Secret(ctx.twoFactorKey)) {
                        if (isConnectDeviceScreen()) {
                            handleConnectDeviceIfPresent(onLog)
                            return
                        }
                        if (waitForElement(otpScreenTargets, 90L) != null) {
                            waitTick(220L)
                            return
                        }
                        dismissCopiedToClipboardToastIfPresent()
                        waitTick(90L)
                        if (checkSpinnerBusy(enterCodeTargets)?.optBoolean("busy") == true) {
                            if (waitWhileButtonOrDialogSpinning(enterCodeTargets, 4_500L) {
                                    isConnectDeviceScreen() || waitForElement(otpScreenTargets, 60L) != null
                                }
                            ) {
                                if (isConnectDeviceScreen()) handleConnectDeviceIfPresent(onLog)
                                return
                            }
                        }
                        val enterRes = clickAccountsCenterActionButtonResilient(enterCodeTargets)
                        waitTick(130L, adaptive = false)
                        if (isConnectDeviceScreen()) {
                            handleConnectDeviceIfPresent(onLog)
                            return
                        }
                        if (waitForElement(otpScreenTargets, 320L) != null) {
                            waitTick(110L, adaptive = false)
                            return
                        }
                        if (enterRes != null &&
                            waitForElement(listOf("Copy key", "Copy and enter 6-digit code", "Scan this QR code"), 60L) != null &&
                            checkSpinnerBusy(enterCodeTargets)?.optBoolean("busy") != true
                        ) {
                            dismissCopiedToClipboardToastIfPresent()
                            val fresh = measureElementCenter(enterCodeTargets)?.takeIf { it.optBoolean("ok") } ?: enterRes
                            tapWebViewVerifiedTarget(fresh)
                            waitTick(160L, adaptive = false)
                            if (isConnectDeviceScreen()) {
                                handleConnectDeviceIfPresent(onLog)
                                return
                            }
                            if (waitForElement(otpScreenTargets, 400L) != null) {
                                waitTick(100L, adaptive = false)
                                return
                            }
                        }
                        continue
                    }

                    // If Meta resumed a pending SMS/WhatsApp verification prompt before key extraction, go back to method selection
                    if (ctx.twoFactorKey.isBlank() &&
                        waitForElement(listOf("Check your messages", "sent a code to", "Resend code", "SMS", "WhatsApp"), 80L) != null &&
                        waitForElement(listOf("input[autocomplete=\"one-time-code\"]", "input[maxlength=\"6\"]", "input[name*=\"code\" i]", "input[type=\"tel\"]", "Enter confirmation code"), 80L) != null &&
                        waitForElement(listOf("Authentication app"), 60L) == null
                    ) {
                        onLog("Detected pending SMS verification; returning to select Authentication app...", false)
                        val switched = runCatching {
                            clickElement(listOf("Choose a different method", "Use another method", "Try another way", "Back", "[aria-label*=\"Back\" i]"), 900L)
                        }.isSuccess
                        if (!switched) {
                            navigateAndWait(ACCOUNTS_CENTER_TWO_FACTOR_URL, 180L)
                        }
                        waitTick(260L)
                        continue
                    }

                    if (waitForElement(qrTargets, 80L) != null) {
                        val showKeyBtn = waitForElement(
                            listOf("Can't scan", "Enter key manually", "Setup key", "Manual"),
                            80L
                        )
                        if (showKeyBtn != null) {
                            runCatching { clickElement(listOf(showKeyBtn), 850L) }
                            waitTick(280L)
                            continue
                        }
                    }

                    if (waitForElement(listOf("input[type=\"password\"]", "Enter your password", "Re-enter your password"), 80L) != null &&
                        fillPasswordFieldIfVisible()
                    ) {
                        waitTick(180L)
                        runCatching { clickElement(listOf("Continue", "Next", "Submit", "button[type=\"submit\"]"), 1_000L) }
                        waitTick(340L)
                        continue
                    }

                    if (waitForElement(listOf("Authentication app"), 80L) != null) {
                        if (!isAuthApp2FaSelected()) {
                            selectAuthApp2FaOption()
                            waitTick(220L)
                        }
                        if (isAuthApp2FaSelected()) {
                            onLog("Selected 2FA method: Authentication app.", false)
                            waitTick(160L)
                            val nxt = runCatching { clickElement(listOf("Next", "Continue", "button[type=\"submit\"]"), 1_000L) }.getOrNull()
                            waitTick(320L)
                            if (nxt != null && waitForElement(qrTargets + otpScreenTargets, 140L) == null) {
                                val cx = nxt.optDouble("cx", -1.0)
                                val cy = nxt.optDouble("cy", -1.0)
                                val iw = nxt.optDouble("iw", 0.0)
                                val ih = nxt.optDouble("ih", 0.0)
                                if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                    tapWebViewAtCssPoint(cx, cy, iw, ih)
                                    waitTick(320L)
                                }
                            }
                            continue
                        }
                        val optClick = runCatching { clickElement(listOf("Authentication app", "Set up authentication app"), 900L) }.getOrNull()
                        if (optClick != null && !isAuthApp2FaSelected()) {
                            val cx = optClick.optDouble("cx", -1.0)
                            val cy = optClick.optDouble("cy", -1.0)
                            val iw = optClick.optDouble("iw", 0.0)
                            val ih = optClick.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                            }
                        }
                        waitTick(280L)
                        continue
                    }

                    val addMethodBtn = waitForElement(
                        listOf(
                            "Add additional method",
                            "Additional methods",
                            "Add a method",
                            "Add method",
                            "Get started",
                            "Set up two-factor authentication"
                        ),
                        80L
                    )
                    if (addMethodBtn != null) {
                        val addClick = clickAccountsCenterActionButtonResilient(listOf(addMethodBtn))
                        waitTick(300L)
                        if (addClick != null && waitForElement(listOf("Authentication app"), 140L) == null) {
                            val cx = addClick.optDouble("cx", -1.0)
                            val cy = addClick.optDouble("cy", -1.0)
                            val iw = addClick.optDouble("iw", 0.0)
                            val ih = addClick.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(280L)
                            }
                        }
                        continue
                    }

                    val accountCardTargets = listOfNotNull(
                        ctx.username.takeIf { it.isNotBlank() },
                        ctx.username.takeIf { it.isNotBlank() }?.let { "@$it" },
                        ctx.displayName.takeIf { it.isNotBlank() },
                        ctx.email.takeIf { it.isNotBlank() },
                        "Meta account",
                        "Meta Horizon"
                    )
                    val card = if (accountCardTargets.isNotEmpty()) waitForElement(accountCardTargets, 80L) else null
                    if (card != null) {
                        val cardClick = runCatching { clickElement(listOf(card), 900L) }.getOrNull()
                        waitTick(300L)
                        if (cardClick != null && waitForElement(listOf("Authentication app", "Add additional method", "Add a method"), 140L) == null) {
                            val cx = cardClick.optDouble("cx", -1.0)
                            val cy = cardClick.optDouble("cy", -1.0)
                            val iw = cardClick.optDouble("iw", 0.0)
                            val ih = cardClick.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(280L)
                            }
                        }
                        continue
                    }
                    waitTick(140L)
                }
                if (ctx.twoFactorKey.isBlank()) {
                    throw IllegalStateException("Could not extract Authentication app 2FA secret key")
                }
            }

            AutomationStep.VERIFY_AUTH_APP_2FA -> {
                if (ctx.twoFactorEnabled) return
                var activeSecret = ctx.twoFactorKey
                if (activeSecret.isBlank()) {
                    throw IllegalStateException("Missing 2FA secret key before verification")
                }
                val doneTargets = listOf(
                    "Your two-factor authentication has been set up",
                    "two-factor authentication has been set up",
                    "authentication is now on",
                    "has been set up",
                    "The authentication app security method is ON",
                    "authentication app security method is on",
                    "Authentication app is on",
                    "Authentication app added",
                    "security method is on",
                    "Two-factor authentication is on",
                    "Two-factor authentication is now on",
                    "You're all set",
                    "is turned on",
                    "Recovery codes",
                    "Save your recovery codes",
                    "Backup codes"
                )
                val rejectTargets = listOf(
                    "not able to authenticate",
                    "can't proceed",
                    "Check the code",
                    "Invalid code",
                    "Code expired",
                    "That code didn't work",
                    "This code doesn't work",
                    "didn't match",
                    "doesn't match",
                    "incorrect",
                    "Please try again"
                )
                val codeInputSelectors = listOf(
                    "input[aria-label*=\"Enter code\" i]",
                    "input[placeholder*=\"Enter code\" i]",
                    "input[autocomplete=\"one-time-code\"]",
                    "input[maxlength=\"6\"]",
                    "input[maxlength=\"1\"]",
                    "input[inputmode=\"numeric\"]",
                    "input[name*=\"code\" i]",
                    "input[aria-label*=\"code\" i]",
                    "input[placeholder*=\"code\" i]",
                    "input[type=\"tel\"]",
                    "input[type=\"number\"]",
                    "input[type=\"text\"]"
                )
                val submitBtnTargets = listOf("Next", "Continue", "Confirm", "Verify", "Submit", "Done", "button[type=\"submit\"]")
                val deadline = System.currentTimeMillis() + 70_000L
                var lastSubmittedTotp = ""
                var lastSubmitAtMs = 0L
                var rejectedTotp = ""
                var rejectCount = 0
                var submittedOnce = false
                var codeScreenSettled = false
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (waitForElement(doneTargets, 80L) != null) {
                        ctx.twoFactorEnabled = true
                        ctx.twoFactorConfirmed = true
                        val finishBtn = waitForElement(listOf("Done", "Finish"), 120L)
                        if (finishBtn != null) {
                            val finishList = listOf(finishBtn, "Done", "Finish")
                            if (checkSpinnerBusy(finishList)?.optBoolean("busy") == true) {
                                waitWhileButtonOrDialogSpinning(finishList, 3_500L) {
                                    waitForElement(listOf("Your two-factor authentication has been set up"), 60L) == null
                                }
                            }
                            val finishClick = clickAccountsCenterActionButtonResilient(finishList)
                            waitTick(110L, adaptive = false)
                            if (finishClick != null && waitForElement(listOf("Your two-factor authentication has been set up", "Done"), 60L) != null) {
                                val fresh = measureElementCenter(listOf("Done", "Finish"))?.takeIf { it.optBoolean("ok") } ?: finishClick
                                tapWebViewVerifiedTarget(fresh)
                                waitTick(110L, adaptive = false)
                            }
                        }
                        val snap = collectSessionCookiesString()
                        if (snap.isNotBlank()) ctx.capturedCookiesSnapshot = snap
                        onLog("Stage 3 confirmed: Authentication app 2FA turned ON (Key: $activeSecret).", false)
                        return
                    }

                    // Handle Connect device ("Name this device" -> "RS OJANTHA" -> Next) BEFORE OTP screen
                    if (handleConnectDeviceIfPresent(onLog)) {
                        codeScreenSettled = false
                        waitTick(320L)
                        continue
                    }

                    // If still on QR/Key screen, dismiss clipboard snackbar and tap "Enter code" / "Next" without re-clicking Copy key
                    if (waitForElement(listOf("Copy key", "Copy and enter 6-digit code", "Scan this QR code"), 70L) != null) {
                        codeScreenSettled = false
                        if (activeSecret.isBlank()) {
                            val refreshed = extract2FaSecretKeyFromDom(allowClipboardClick = false)
                            if (refreshed != null) {
                                activeSecret = refreshed
                                ctx.twoFactorKey = refreshed
                                onLog("Extracted 2FA Secret Key: $refreshed", false)
                            }
                        }
                        dismissCopiedToClipboardToastIfPresent()
                        waitTick(110L)
                        val verifyEnterTargets = listOf("Enter code", "Next", "Continue", "button[type=\"submit\"]")
                        if (checkSpinnerBusy(verifyEnterTargets)?.optBoolean("busy") == true) {
                            waitWhileButtonOrDialogSpinning(verifyEnterTargets, 4_500L) {
                                waitForElement(listOf("Copy key", "Copy and enter 6-digit code", "Scan this QR code"), 60L) == null
                            }
                            continue
                        }
                        val enterClick = runCatching { clickElement(verifyEnterTargets, 1_000L) }.getOrNull()
                        waitTick(320L)
                        if (enterClick != null &&
                            waitForElement(listOf("Copy key", "Copy and enter 6-digit code", "Scan this QR code"), 60L) != null &&
                            checkSpinnerBusy(verifyEnterTargets)?.optBoolean("busy") != true
                        ) {
                            dismissCopiedToClipboardToastIfPresent()
                            val fresh = measureElementCenter(verifyEnterTargets)?.takeIf { it.optBoolean("ok") } ?: enterClick
                            tapWebViewVerifiedTarget(fresh)
                            waitTick(320L)
                        }
                        continue
                    }

                    val rejectedHit = waitForElement(rejectTargets, 65L)
                    if (rejectedHit != null) {
                        rejectCount++
                        onLog("Meta rejected 2FA code ($rejectedHit) — preparing fresh TOTP retry #$rejectCount...", true)
                        rejectedTotp = lastSubmittedTotp
                        lastSubmittedTotp = ""
                        lastSubmitAtMs = 0L
                        codeScreenSettled = false
                        if (rejectCount >= 2 || rejectedHit.contains("not able", ignoreCase = true) || rejectedHit.contains("proceed", ignoreCase = true)) {
                            // Navigate back to QR/Setup key screen so Meta resets failed attempt counter and re-verify key
                            val backed = runCatching {
                                clickElement(listOf("[aria-label*=\"Back\" i]", "button[aria-label*=\"Back\" i]", "Back"), 750L)
                            }.isSuccess
                            if (!backed) {
                                val allowWebBack = !isPageLoading &&
                                    !captchaNavigationLockActive &&
                                    currentAutomationStep != AutomationStep.MANUAL_CAPTCHA &&
                                    currentAutomationStep != AutomationStep.UPLOAD_SELFIE &&
                                    !isConfirmHumanScreen() &&
                                    !isCaptchaChallengeActive() &&
                                    !isVerificationSelfieScreen()
                                if (allowWebBack) {
                                    withContext(Dispatchers.Main) {
                                        if (isUsableWebView(webView) && webView?.canGoBack() == true) webView?.goBack()
                                    }
                                }
                            }
                            waitTick(650L)
                            val refreshed = extract2FaSecretKeyFromDom(allowClipboardClick = false)
                            if (refreshed != null && refreshed != activeSecret) {
                                activeSecret = refreshed
                                ctx.twoFactorKey = refreshed
                                onLog("Re-extracted 2FA Secret Key: $refreshed", false)
                            }
                        } else {
                            waitTick(420L)
                        }
                        continue
                    }

                    if (waitForElement(listOf("input[type=\"password\"]"), 70L) != null && fillPasswordFieldIfVisible()) {
                        codeScreenSettled = false
                        waitTick(180L)
                        runCatching { clickElement(listOf("Continue", "Next", "Submit", "button[type=\"submit\"]"), 950L) }
                        waitTick(340L)
                        continue
                    }

                    val isGetYourCodeScreen = waitForElement(
                        listOf("Get your code from your authentication app", "Enter the 6-digit code generated by your authentication app"),
                        80L
                    ) != null
                    val hasCodeInput = !isConnectDeviceScreen() &&
                        (isGetYourCodeScreen || waitForElement(codeInputSelectors, 80L) != null)

                    if (!hasCodeInput) {
                        codeScreenSettled = false
                        val curUrl = getWebViewUrl()
                        if (submittedOnce &&
                            (curUrl.contains("password_and_security", ignoreCase = true) || curUrl.contains("two_factor", ignoreCase = true)) &&
                            waitForElement(listOf("Login and security", "Contact info", "Two-factor authentication", "Authentication app", "Text message"), 80L) != null &&
                            waitForElement(listOf("Get your code", "Connect device", "Copy key"), 60L) == null
                        ) {
                            ctx.twoFactorEnabled = true
                            ctx.twoFactorConfirmed = true
                            val snap = collectSessionCookiesString()
                            if (snap.isNotBlank()) ctx.capturedCookiesSnapshot = snap
                            onLog("Stage 2 confirmed: Authentication app 2FA verified and active (Key: $activeSecret).", false)
                            return
                        }
                        runCatching { clickElement(listOf("Enter code", "Next", "Continue", "Done", "Finish", "button[type=\"submit\"]"), 850L) }
                        waitTick(300L)
                        continue
                    }

                    // Calm settle delay when the 6-digit code modal first mounts so React binds focus/input listeners
                    if (!codeScreenSettled) {
                        waitTick(550L)
                        codeScreenSettled = true
                    }

                    var remSec = TotpGenerator.secondsRemainingInWindow()
                    if (remSec <= 7L) {
                        val waitMs = (remSec + 1L) * 1000L
                        onLog("Waiting ${remSec + 1}s for fresh 2FA TOTP window...", false)
                        waitTick(waitMs)
                        remSec = TotpGenerator.secondsRemainingInWindow()
                    }
                    var totp = TotpGenerator.generateTotp(activeSecret)
                    if (totp == rejectedTotp && totp.isNotBlank()) {
                        val waitMs = ((remSec + 1L).coerceAtLeast(1L)) * 1000L
                        onLog("Waiting ${waitMs / 1000L}s for next TOTP window after rejection...", false)
                        waitTick(waitMs)
                        totp = TotpGenerator.generateTotp(activeSecret)
                    }

                    val nowMs = System.currentTimeMillis()
                    if (totp != lastSubmittedTotp) {
                        val entered = fillOtpCode(totp, slowHumanMode = true)
                        if (!entered) {
                            waitTick(320L)
                            continue
                        }
                        // Give Meta React state time to validate the 6 digits & enable the Next button before tapping
                        waitTick(420L)
                        lastSubmittedTotp = totp
                        submittedOnce = true
                        onLog("Entered 2FA TOTP code: $totp", false)
                        val verifyClick = clickAccountsCenterActionButtonResilient(submitBtnTargets)
                        lastSubmitAtMs = System.currentTimeMillis()

                        // Wait calmly for Meta GraphQL response without spamming Next clicks
                        val waitResponseDeadline = lastSubmitAtMs + 4_200L
                        var sawOutcome = false
                        while (System.currentTimeMillis() < waitResponseDeadline) {
                            checkNotStopped()
                            if (waitForElement(doneTargets, 65L) != null || waitForElement(rejectTargets, 65L) != null) {
                                sawOutcome = true
                                break
                            }
                            if (waitForElement(codeInputSelectors, 65L) == null) {
                                sawOutcome = true
                                break
                            }
                            waitTick(140L)
                        }
                        if (!sawOutcome && verifyClick != null && waitForElement(doneTargets, 65L) == null && waitForElement(rejectTargets, 65L) == null) {
                            val fresh = measureElementCenter(submitBtnTargets)?.takeIf { it.optBoolean("ok") } ?: verifyClick
                            val cx = fresh.optDouble("cx", -1.0)
                            val cy = fresh.optDouble("cy", -1.0)
                            val iw = fresh.optDouble("iw", 0.0)
                            val ih = fresh.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                lastSubmitAtMs = System.currentTimeMillis()
                                waitTick(350L)
                            }
                        }
                    } else if (nowMs - lastSubmitAtMs >= 3_800L) {
                        // Verify the input still holds totp; if cleared by React re-render, re-enter calmly
                        val stillHolds = evalJsString(
                            """
                            (function() {
                              var ins = Array.from(document.querySelectorAll('input:not([type="hidden"]):not([type="password"]):not([type="checkbox"]):not([type="radio"]):not([type="submit"]):not([type="button"]):not([type="search"])'))
                                .filter(function(el) {
                                  var m = ((el.name || '') + ' ' + (el.getAttribute('aria-label') || '') + ' ' + (el.placeholder || '')).toLowerCase();
                                  return !(m.includes('device') && !m.includes('code'));
                                });
                              var joined = ins.map(function(i) { return (i.value || '').replace(/\s+/g, '').trim(); }).join('');
                              return joined.includes(${JSONObject.quote(totp)}) ? 'yes' : 'no';
                            })();
                            """.trimIndent()
                        )
                        if (stillHolds == "no") {
                            lastSubmittedTotp = ""
                            waitTick(250L)
                            continue
                        }
                        val verifyClick = runCatching { clickElement(submitBtnTargets, 850L) }.getOrNull()
                        lastSubmitAtMs = System.currentTimeMillis()
                        if (verifyClick != null && waitForElement(doneTargets, 85L) == null && waitForElement(codeInputSelectors, 70L) != null) {
                            val cx = verifyClick.optDouble("cx", -1.0)
                            val cy = verifyClick.optDouble("cy", -1.0)
                            val iw = verifyClick.optDouble("iw", 0.0)
                            val ih = verifyClick.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                            }
                        }
                        waitTick(360L)
                    } else {
                        waitTick(150L)
                    }
                }
                throw IllegalStateException("Timed out waiting for Authentication app 2FA confirmation")
            }

            else -> Unit
        }
    }

    private suspend fun runEmailDeleteAndSaveStep(
        step: AutomationStep,
        ctx: CycleContext,
        onLog: (String, Boolean) -> Unit,
        onAccountCompleted: suspend (SavedAccountRecord) -> Unit
    ) {
        when (step) {
            AutomationStep.CLICK_EMAIL_CONTACT -> {
                if (ctx.email.isBlank() && ctx.initialHotmail.isNotBlank()) {
                    ctx.email = ctx.initialHotmail
                }
                if (ctx.email.isBlank()) return
                if (!ctx.phoneAddedConfirmed || ctx.phone2fa.isBlank()) {
                    onLog("Stage 4 guard: ensuring Stage 2 (Contact Info Number) is completed before Mail Delete...", false)
                    runContactMobileStep(AutomationStep.OPEN_CONTACT_POINTS, ctx, onLog)
                    runContactMobileStep(AutomationStep.CLICK_ADD_CONTACT, ctx, onLog)
                    runContactMobileStep(AutomationStep.CLICK_ADD_MOBILE, ctx, onLog)
                    runContactMobileStep(AutomationStep.FILL_PHONE_CONTACT, ctx, onLog)
                }
                if (!ctx.twoFactorConfirmed || !ctx.twoFactorEnabled || ctx.twoFactorKey.isBlank()) {
                    onLog("Stage 4 guard: ensuring Stage 3 (Auth App 2FA) is completed before Mail Delete...", false)
                    runAuthApp2FaStep(AutomationStep.SETUP_AUTH_APP_2FA, ctx, onLog)
                    runAuthApp2FaStep(AutomationStep.VERIFY_AUTH_APP_2FA, ctx, onLog)
                }
                val url = getWebViewUrl()
                if (!url.contains("contact_points", ignoreCase = true) ||
                    waitForElement(listOf(ctx.email, ctx.email.lowercase()), 120L) == null
                ) {
                    onLog("Opening $ACCOUNTS_CENTER_CONTACT_POINTS_URL immediately for Mail Delete...", false)
                    forceNavigateToAccountsCenterUrl(ACCOUNTS_CENTER_CONTACT_POINTS_URL, onLog)
                    if (!getWebViewUrl().contains("contact_points", ignoreCase = true) &&
                        !getWebViewUrl().contains("auth.meta.com", ignoreCase = true) &&
                        !getWebViewUrl().contains("checkpoint", ignoreCase = true)
                    ) {
                        openAccountsCenterFromMetaQuestIfNeeded(ACCOUNTS_CENTER_CONTACT_POINTS_URL, onLog)
                    }
                }
                val emailTargets = listOf(ctx.email, ctx.email.lowercase(), "${ctx.email.substringBefore("@")}@")
                val deleteTargets = listOf("Delete email", "Delete email address", "Remove email", "Remove email address")
                val deadline = System.currentTimeMillis() + POLL_ELEMENT_MS
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (waitForElement(listOf("input[type=\"password\"]", "Enter your password", "Re-enter your password", "Confirm your password"), 55L) != null &&
                        fillPasswordFieldIfVisible()
                    ) {
                        onLog("Auto-filled password on Contact Info before Mail Delete...", false)
                        runCatching { clickElement(listOf("Continue", "Next", "Submit", "Confirm", "button[type=\"submit\"]"), 850L) }
                        waitTick(120L)
                        continue
                    }
                    val bodyLowerNow = evalJsString(
                        "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').toLowerCase()"
                    ).orEmpty()
                    if (isAccidentalPhoneDeleteScreen(bodyLowerNow, ctx.email, ctx.phone2fa)) {
                        onLog("Detected accidental phone row selection — returning to Contact Info...", true)
                        runCatching { clickElement(listOf("[aria-label*='Back' i]", "Back", "[aria-label*='Close' i]"), 600L) }
                        waitTick(140L)
                        val bodyAfterClick = evalJsString(
                            "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').toLowerCase()"
                        ).orEmpty()
                        if (isAccidentalPhoneDeleteScreen(bodyAfterClick, ctx.email, ctx.phone2fa)) {
                            withContext(Dispatchers.Main) {
                                val wv = webView
                                if (wv != null && isUsableWebView(wv) && wv.canGoBack()) wv.goBack()
                            }
                            waitTick(180L)
                            val bodyAfterBack = evalJsString(
                                "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').toLowerCase()"
                            ).orEmpty()
                            if (isAccidentalPhoneDeleteScreen(bodyAfterBack, ctx.email, ctx.phone2fa)) {
                                forceNavigateToAccountsCenterUrl(ACCOUNTS_CENTER_CONTACT_POINTS_URL, onLog)
                            }
                        }
                        continue
                    }
                    if (waitForElement(deleteTargets, 55L) != null) return
                    val strictHit = clickStrictEmailContactRow(ctx.email, ctx.phone2fa)
                    if (strictHit?.optBoolean("ok") == true) {
                        waitTick(85L)
                        val postClickBody = evalJsString(
                            "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').toLowerCase()"
                        ).orEmpty()
                        if (isAccidentalPhoneDeleteScreen(postClickBody, ctx.email, ctx.phone2fa)) {
                            continue
                        }
                        if (waitForElement(deleteTargets, 140L) != null) return
                        if (strictHit.optBoolean("onTop", true)) {
                            tapWebViewVerifiedTarget(strictHit)
                            waitTick(110L)
                            val postTapBody = evalJsString(
                                "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').toLowerCase()"
                            ).orEmpty()
                            if (isAccidentalPhoneDeleteScreen(postTapBody, ctx.email, ctx.phone2fa)) {
                                continue
                            }
                            if (waitForElement(deleteTargets, 260L) != null) return
                        }
                        continue
                    }
                    evalJsJson(SmartDomEngine.buildStepScrollViewportJs(1))
                    waitTick(90L)
                }
                throw IllegalStateException("Email entry not found on Contact info")
            }

            AutomationStep.CLICK_DELETE_EMAIL_OPTION -> {
                if (ctx.email.isBlank()) return
                val deleteTargets = listOf("Delete email", "Delete email address", "Remove email", "Remove email address")
                val confirmModalTargets = listOf(
                    "Delete email?",
                    "Delete email address?",
                    "You'll no longer be able to use this email",
                    "no longer be able to use this email",
                    "if this is the only contact info",
                    "Enter your password",
                    "Re-enter your password",
                    "Confirm your password",
                    "For your security",
                    "input[type=\"password\"]"
                )
                val deadline = System.currentTimeMillis() + POLL_ELEMENT_MS
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    if (waitForElement(listOf("input[type=\"password\"]", "Enter your password", "Re-enter your password", "Confirm your password"), 55L) != null &&
                        fillPasswordFieldIfVisible()
                    ) {
                        onLog("Auto-filled password before Delete email option...", false)
                        runCatching { clickElement(listOf("Continue", "Next", "Submit", "Confirm", "button[type=\"submit\"]"), 850L) }
                        waitTick(120L)
                        continue
                    }
                    val bodyLowerNow = evalJsString(
                        "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').toLowerCase()"
                    ).orEmpty()
                    if (isAccidentalPhoneDeleteScreen(bodyLowerNow, ctx.email, ctx.phone2fa)) {
                        onLog("Phone row was opened instead of email — backing out to select strict email row...", true)
                        runCatching { clickElement(listOf("[aria-label*='Back' i]", "Back", "[aria-label*='Close' i]"), 600L) }
                        waitTick(140L)
                        val bodyAfter = evalJsString(
                            "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').toLowerCase()"
                        ).orEmpty()
                        if (isAccidentalPhoneDeleteScreen(bodyAfter, ctx.email, ctx.phone2fa)) {
                            withContext(Dispatchers.Main) {
                                val wv = webView
                                if (wv != null && isUsableWebView(wv) && wv.canGoBack()) wv.goBack()
                            }
                            waitTick(160L)
                            val bodyAfterGoBack = evalJsString(
                                "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').toLowerCase()"
                            ).orEmpty()
                            if (isAccidentalPhoneDeleteScreen(bodyAfterGoBack, ctx.email, ctx.phone2fa)) {
                                forceNavigateToAccountsCenterUrl(ACCOUNTS_CENTER_CONTACT_POINTS_URL, onLog)
                            }
                        }
                        runEmailDeleteAndSaveStep(AutomationStep.CLICK_EMAIL_CONTACT, ctx, onLog) {}
                        continue
                    }
                    if (waitForElement(confirmModalTargets, 55L) != null) return
                    if (checkSpinnerBusy(deleteTargets)?.optBoolean("busy") == true) {
                        if (waitWhileButtonOrDialogSpinning(deleteTargets, 4_500L) {
                                waitForElement(confirmModalTargets, 55L) != null
                            }
                        ) return
                        continue
                    }
                    val matched = waitForElement(deleteTargets, 75L)
                    if (matched != null) {
                        val res = runCatching { clickElement(listOf(matched), 850L) }.getOrNull()
                        waitTick(150L)
                        if (waitForElement(confirmModalTargets, 140L) != null) return
                        val v = if (res != null) evalJsJson(SmartDomEngine.buildPostClickVerifyJs(res, confirmModalTargets)) else null
                        val spinning = isPageLoading || v?.optBoolean("isSpinning") == true || v?.optBoolean("dialogSpinner") == true || v?.optBoolean("targetDisabled") == true
                        if (spinning) {
                            if (waitWhileButtonOrDialogSpinning(deleteTargets, 4_500L) {
                                    waitForElement(confirmModalTargets, 55L) != null
                                }
                            ) return
                            continue
                        }
                        if (res != null && res.optBoolean("onTop", true)) {
                            tapWebViewVerifiedTarget(res)
                        }
                        waitTick(110L)
                        if (waitForElement(confirmModalTargets, 280L) != null) return
                    } else {
                        waitTick(45L)
                    }
                }
                throw IllegalStateException("Delete email option not found")
            }

            AutomationStep.CONFIRM_DELETE_EMAIL -> {
                if (ctx.email.isBlank()) return
                val pageUnavailableTargets = listOf(
                    "This page isn't available",
                    "isn't available at the moment",
                    "try reloading this page",
                    "Reload page",
                    "Page isn't available"
                )
                val deletedConfirmTargets = listOf(
                    "Email address deleted",
                    "Email deleted",
                    "Your email address has been deleted",
                    "removed from your account",
                    "you've deleted"
                )
                val deadline = System.currentTimeMillis() + 38_000L
                var jsClickCount = 0
                var disabledModalSinceMs = 0L
                var verifiedReloadCount = 0
                while (System.currentTimeMillis() < deadline) {
                    checkNotStopped()
                    val bodyLowerGuard = evalJsString(
                        "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').toLowerCase()"
                    ).orEmpty()
                    if (isAccidentalPhoneDeleteScreen(bodyLowerGuard, ctx.email, ctx.phone2fa)) {
                        onLog("Detected phone deletion screen during Confirm Delete Email — backing out to delete email only!", true)
                        runCatching { clickElement(listOf("Cancel", "[aria-label*='Close' i]", "[aria-label*='Back' i]", "Back"), 600L) }
                        waitTick(150L)
                        val bodyAfterClose = evalJsString(
                            "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').toLowerCase()"
                        ).orEmpty()
                        if (isAccidentalPhoneDeleteScreen(bodyAfterClose, ctx.email, ctx.phone2fa)) {
                            withContext(Dispatchers.Main) {
                                val wv = webView
                                if (wv != null && isUsableWebView(wv) && wv.canGoBack()) wv.goBack()
                            }
                            waitTick(160L)
                            val bodyAfterBack = evalJsString(
                                "((document.body && document.body.innerText) || '').replace(/[\\u2018\\u2019]/g, \"'\").replace(/\\s+/g, ' ').toLowerCase()"
                            ).orEmpty()
                            if (isAccidentalPhoneDeleteScreen(bodyAfterBack, ctx.email, ctx.phone2fa)) {
                                forceNavigateToAccountsCenterUrl(ACCOUNTS_CENTER_CONTACT_POINTS_URL, onLog)
                            }
                        }
                        runEmailDeleteAndSaveStep(AutomationStep.CLICK_EMAIL_CONTACT, ctx, onLog) {}
                        runEmailDeleteAndSaveStep(AutomationStep.CLICK_DELETE_EMAIL_OPTION, ctx, onLog) {}
                        continue
                    }
                    if (waitForElement(deletedConfirmTargets, 70L) != null) {
                        ctx.emailDeleted = true
                        onLog("Deleted email from Meta account.", false)
                        return
                    }
                    if (waitForElement(pageUnavailableTargets, 65L) != null) {
                        ctx.emailDeleted = true
                        onLog("Email deleted (Meta showed Reload page); saving account & clearing session...", false)
                        return
                    }
                    val curUrl = getWebViewUrl()
                    if (curUrl.contains("contact_points", ignoreCase = true) &&
                        waitForElement(listOf("Add new contact", "Add a new contact"), 65L) != null &&
                        waitForElement(listOf(ctx.email, ctx.email.lowercase()), 65L) == null
                    ) {
                        ctx.emailDeleted = true
                        onLog("Deleted email from Meta account.", false)
                        return
                    }
                    if (jsClickCount > 0 &&
                        !curUrl.contains("contact_points", ignoreCase = true) &&
                        waitForElement(listOf("Enter your password", "Enter password instead", "Log in", "Authentication app"), 70L) != null
                    ) {
                        ctx.emailDeleted = true
                        onLog("Email deleted; Meta prompted re-authentication.", false)
                        return
                    }
                    if (waitForElement(listOf("input[type=\"password\"]", "re-enter your password", "enter your password", "confirm your password"), 70L) != null) {
                        disabledModalSinceMs = 0L
                        if (fillPasswordFieldIfVisible()) {
                            onLog("Auto-filled password for email deletion...", false)
                            waitTick(110L, adaptive = false)
                            val pwdSubmitTargets = listOf("Continue", "Next", "Submit", "Confirm", "button[type=\"submit\"]")
                            val pwdBtn = runCatching { clickElement(pwdSubmitTargets, 950L) }.getOrNull()
                            waitTick(200L, adaptive = false)
                            if (pwdBtn != null && waitForElement(listOf("input[type=\"password\"]"), 60L) != null) {
                                val fresh = measureElementCenter(pwdSubmitTargets)?.takeIf { it.optBoolean("ok") } ?: pwdBtn
                                tapWebViewVerifiedTarget(fresh)
                                waitTick(200L, adaptive = false)
                            }
                            continue
                        }
                    }

                    val nowMs = System.currentTimeMillis()
                    val deleteInfo = evalJsJson(
                        """
                        (function() {
                          $JS_SCROLL_IF_NEEDED
                          var queryDeep = function(sel) {
                            var out = [];
                            var visit = function(root) {
                              if (!root || typeof root.querySelectorAll !== 'function') return;
                              try { out.push.apply(out, Array.from(root.querySelectorAll(sel))); } catch(e) {}
                              var all = root.querySelectorAll('*');
                              for (var i = 0; i < all.length; i++) {
                                if (all[i] && all[i].shadowRoot) visit(all[i].shadowRoot);
                                if (all[i] && all[i].tagName === 'IFRAME') {
                                  try { if (all[i].contentDocument) visit(all[i].contentDocument); } catch(e) {}
                                }
                              }
                            };
                            visit(document);
                            return out;
                          };
                          var isVisible = function(n) {
                            if (!n || !n.isConnected) return false;
                            if (n.closest && n.closest('[aria-hidden="true"], [inert]')) return false;
                            var cur = n;
                            while (cur && cur.nodeType === 1) {
                              var st = window.getComputedStyle(cur);
                              if (st.display === 'none' || st.visibility === 'hidden' || parseFloat(st.opacity || '1') < 0.05) return false;
                              cur = cur.parentElement;
                            }
                            var r = n.getBoundingClientRect();
                            return r.width >= 20 && r.height >= 16;
                          };
                          var hasSpinnerInside = function(n) {
                            if (!n || !n.querySelectorAll) return false;
                            if (n.getAttribute && n.getAttribute('aria-busy') === 'true') return true;
                            var sp = n.querySelectorAll('[role="progressbar"], [aria-busy="true"], [data-visualcompletion="loading-state"], [class*="spinner" i], [class*="loader" i]');
                            for (var i = 0; i < sp.length; i++) if (isVisible(sp[i])) return true;
                            var svgs = n.querySelectorAll('svg, circle');
                            for (var j = 0; j < svgs.length; j++) {
                              if (!isVisible(svgs[j])) continue;
                              var cs = window.getComputedStyle(svgs[j]);
                              if (cs && cs.animationName && cs.animationName !== 'none' && cs.animationDuration !== '0s') return true;
                            }
                            return false;
                          };
                          var isEnabled = function(n) {
                            if (!n || n.disabled || n.hasAttribute('disabled') || n.getAttribute('aria-disabled') === 'true') return false;
                            if (n.closest && n.closest('[aria-disabled="true"], [aria-busy="true"], [inert]')) return false;
                            var st = window.getComputedStyle(n);
                            if (st && (st.pointerEvents === 'none' || parseFloat(st.opacity || '1') < 0.72)) return false;
                            return !hasSpinnerInside(n);
                          };
                          var getLabel = function(n) {
                            return (n.innerText || n.textContent || n.value || n.getAttribute('aria-label') || '')
                              .replace(/[\u2018\u2019]/g, "'")
                              .replace(/\s+/g, ' ')
                              .trim()
                              .toLowerCase();
                          };
                          var isOnTop = function(n) {
                            var r = n.getBoundingClientRect();
                            var cx = r.left + r.width / 2;
                            var cy = r.top + r.height / 2;
                            if (cx <= 0 || cy <= 0 || cx >= window.innerWidth || cy >= window.innerHeight) return false;
                            var doc = n.ownerDocument || document;
                            var topEl = doc.elementFromPoint(cx, cy);
                            if (!topEl) return true;
                            return n === topEl || n.contains(topEl) || topEl.contains(n);
                          };

                          var bodyLower = ((document.body && document.body.innerText) || '').replace(/[\u2018\u2019]/g, "'").replace(/\s+/g, ' ').toLowerCase();
                          var hasDeleteModal = bodyLower.includes('delete email?') || bodyLower.includes('delete email address?') || bodyLower.includes('no longer be able to use this email');
                          var dialogs = queryDeep('[role="dialog"], [aria-modal="true"]').filter(isVisible);
                          var topDialog = dialogs.length > 0 ? dialogs[dialogs.length - 1] : null;
                          var hasBusySpinner = (topDialog && hasSpinnerInside(topDialog)) ||
                            Array.from(document.querySelectorAll('[role="dialog"] [role="progressbar"], [role="dialog"] [aria-busy="true"], [aria-modal="true"] [role="progressbar"], [aria-modal="true"] [aria-busy="true"]')).some(isVisible);

                          var searchRootBtns = topDialog
                            ? Array.from(topDialog.querySelectorAll('button, [role="button"], input[type="submit"], input[type="button"], a[role="button"], [tabindex="0"]')).filter(isVisible)
                            : [];
                          var allBtns = searchRootBtns.length > 0
                            ? searchRootBtns
                            : queryDeep('button, [role="button"], input[type="submit"], input[type="button"], a[role="button"], [tabindex="0"]').filter(isVisible);

                          var hasDisabledDelete = allBtns.some(function(b) {
                            var l = getLabel(b);
                            return (l === 'delete' || l === 'delete email' || l === 'delete email address') && !isEnabled(b);
                          });

                          if (hasBusySpinner || hasDisabledDelete) {
                            return JSON.stringify({
                              ok: false,
                              hasDeleteModal: hasDeleteModal,
                              hasDisabledDelete: hasDisabledDelete,
                              hasBusySpinner: hasBusySpinner
                            });
                          }

                          var primaryBtns = allBtns.filter(isEnabled);
                          var targets = ['delete', 'delete email', 'delete email address', 'remove', 'confirm'];
                          var hit = null;

                          for (var i = 0; i < targets.length && !hit; i++) {
                            var exactMatches = primaryBtns.filter(function(b) { return getLabel(b) === targets[i]; });
                            var topExact = exactMatches.filter(isOnTop);
                            if (topExact.length > 0) { hit = topExact[topExact.length - 1]; break; }
                            if (exactMatches.length > 0) { hit = exactMatches[exactMatches.length - 1]; break; }
                          }
                          if (!hit) {
                            var scopeRoot = topDialog || document;
                            var textHits = Array.from(scopeRoot.querySelectorAll('span, div, p, a, button')).filter(function(n) {
                              return isVisible(n) && getLabel(n) === 'delete';
                            });
                            for (var j = textHits.length - 1; j >= 0 && !hit; j--) {
                              var t = textHits[j];
                              var cand = (t.closest && t.closest('button, [role="button"], a, [tabindex="0"], input[type="submit"]')) || t;
                              if (cand && isVisible(cand) && isEnabled(cand)) {
                                scrollIfOffscreen(cand);
                                hit = cand;
                              }
                            }
                          }
                          if (!hit) {
                            var fuzzy = primaryBtns.filter(function(b) {
                              var l = getLabel(b);
                              return (l.includes('delete') || l.includes('remove')) && !l.includes('cancel') && !l.includes('?');
                            });
                            if (fuzzy.length > 0) hit = fuzzy[fuzzy.length - 1];
                          }
                          if (!hit) {
                            return JSON.stringify({
                              ok: false,
                              hasDeleteModal: hasDeleteModal,
                              hasDisabledDelete: hasDisabledDelete,
                              hasBusySpinner: hasBusySpinner
                            });
                          }

                          scrollIfOffscreen(hit);
                          safeFocusNoScroll(hit);
                          var r = hit.getBoundingClientRect();
                          var vv = window.visualViewport;
                          var ox = vv ? (vv.offsetLeft || 0) : 0;
                          var oy = vv ? (vv.offsetTop || 0) : 0;
                          var iw = (vv && vv.width > 0) ? vv.width : window.innerWidth;
                          var ih = (vv && vv.height > 0) ? vv.height : window.innerHeight;
                          var cx = r.left + r.width / 2;
                          var cy = r.top + r.height / 2;
                          var opts = { bubbles: true, cancelable: true, composed: true, view: window, clientX: cx, clientY: cy, button: 0 };
                          try { hit.dispatchEvent(new PointerEvent('pointerdown', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                          hit.dispatchEvent(new MouseEvent('mousedown', opts));
                          try { hit.dispatchEvent(new PointerEvent('pointerup', Object.assign({ pointerId: 1, pointerType: 'touch', isPrimary: true }, opts))); } catch(e) {}
                          hit.dispatchEvent(new MouseEvent('mouseup', opts));
                          hit.click();
                          return JSON.stringify({
                            ok: true,
                            label: getLabel(hit),
                            cx: cx - ox,
                            cy: cy - oy,
                            iw: iw,
                            ih: ih
                          });
                        })();
                        """.trimIndent()
                    )
                    if (deleteInfo?.optBoolean("ok") == true) {
                        val preDeleteCookies = collectSessionCookiesString()
                        if (preDeleteCookies.isNotBlank()) {
                            ctx.capturedCookiesSnapshot = preDeleteCookies
                        }
                        disabledModalSinceMs = 0L
                        jsClickCount++
                        waitTick(110L, adaptive = false)
                        // Rule: check if Delete button/dialog is NOW spinning. If spinning -> STOP clicking and wait cleanly; if NOT spinning -> tap natively!
                        val postDeleteSpin = checkSpinnerBusy(listOf("Delete", "Delete email", "Delete email address"))
                        val nowSpinning = isPageLoading || postDeleteSpin?.optBoolean("busy") == true
                        if (!nowSpinning &&
                            waitForElement(deletedConfirmTargets + pageUnavailableTargets + listOf("input[type=\"password\"]"), 45L) == null
                        ) {
                            val cx = deleteInfo.optDouble("cx", -1.0)
                            val cy = deleteInfo.optDouble("cy", -1.0)
                            val iw = deleteInfo.optDouble("iw", 0.0)
                            val ih = deleteInfo.optDouble("ih", 0.0)
                            if (cx > 0 && cy > 0 && iw > 0 && ih > 0) {
                                onLog("Delete button not spinning yet — tapping Delete button natively...", false)
                                tapWebViewAtCssPoint(cx, cy, iw, ih)
                                waitTick(110L, adaptive = false)
                            }
                        } else if (nowSpinning) {
                            waitWhileButtonOrDialogSpinning(listOf("Delete", "Delete email", "Delete email address"), 6_500L) {
                                waitForElement(deletedConfirmTargets + pageUnavailableTargets + listOf("input[type=\"password\"]"), 55L) != null
                            }
                        }
                        continue
                    }

                    val modalStuckDisabled = isPageLoading ||
                        deleteInfo?.optBoolean("hasDisabledDelete") == true ||
                        deleteInfo?.optBoolean("hasBusySpinner") == true
                    if (modalStuckDisabled) {
                        if (disabledModalSinceMs == 0L) {
                            disabledModalSinceMs = nowMs
                        } else if (nowMs - disabledModalSinceMs >= 7_500L && verifiedReloadCount < 2) {
                            verifiedReloadCount++
                            disabledModalSinceMs = 0L
                            jsClickCount = 0
                            onLog("Delete spinner finished/stalled — verifying email removal on Contact info...", false)
                            navigateAndWait(ACCOUNTS_CENTER_CONTACT_POINTS_URL, 50L)
                            waitTick(180L)
                            val stillListed = waitForElement(listOf(ctx.email, ctx.email.lowercase()), 180L) != null
                            if (!stillListed) {
                                ctx.emailDeleted = true
                                onLog("Verified email deleted from Meta account.", false)
                                return
                            }
                            runEmailDeleteAndSaveStep(AutomationStep.CLICK_EMAIL_CONTACT, ctx, onLog) {}
                            runEmailDeleteAndSaveStep(AutomationStep.CLICK_DELETE_EMAIL_OPTION, ctx, onLog) {}
                            continue
                        }
                        waitTick(140L)
                        continue
                    }
                    disabledModalSinceMs = 0L

                    val closeBtn = waitForElement(listOf("Close", "Done"), 70L)
                    if (closeBtn != null) {
                        runCatching { clickElement(listOf(closeBtn), 750L) }
                        waitTick(140L)
                        continue
                    }
                    // Check if we're back on contact_points with email row still visible -> re-open delete option
                    if (curUrl.contains("contact_points", ignoreCase = true) &&
                        deleteInfo?.optBoolean("hasDeleteModal") != true &&
                        waitForElement(listOf(ctx.email, ctx.email.lowercase()), 65L) != null
                    ) {
                        val delOpt = waitForElement(listOf("Delete email", "Delete email address", "Remove email"), 70L)
                        if (delOpt != null) {
                            runCatching { clickElement(listOf(delOpt), 800L) }
                        } else {
                            runCatching { clickElement(listOf(ctx.email, ctx.email.lowercase()), 800L) }
                        }
                        waitTick(180L)
                        continue
                    }
                    delay(65L)
                }
                throw IllegalStateException("Timed out confirming email deletion")
            }

            AutomationStep.RELOGIN_AFTER_DELETE -> {
                if (ctx.email.isBlank() && !ctx.emailDeleted) return
                try {
                    val pageUnavailableTargets = listOf(
                        "This page isn't available",
                        "isn't available at the moment",
                        "try reloading this page",
                        "Reload page",
                        "Page isn't available",
                        "Email address deleted",
                        "Email deleted"
                    )
                    if (ctx.emailDeleted && waitForElement(pageUnavailableTargets, 95L) != null) {
                        ctx.email = ""
                        return
                    }
                    val startMs = System.currentTimeMillis()
                    val deadline = startMs + 22_000L
                    while (System.currentTimeMillis() < deadline) {
                        checkNotStopped()
                        if (ctx.emailDeleted && waitForElement(pageUnavailableTargets, 65L) != null) {
                            ctx.email = ""
                            return
                        }
                        val url = getWebViewUrl()
                        if (url.contains("accountscenter.meta.com/home", ignoreCase = true)) {
                            ctx.email = ""
                            return
                        }
                        if (isMetaAccountChooserPage()) {
                            runCatching {
                                clickElement(
                                    listOf("Use another profile", "Use another account", "Log in to another account", "Switch profile"),
                                    750L
                                )
                            }
                            waitTick(140L)
                            continue
                        }
                        if (waitForElement(listOf("Use mobile number or email address", "Use mobile number or email"), 70L) != null) {
                            runCatching { clickElement(listOf("Use mobile number or email address", "Use mobile number or email"), 750L) }
                            waitTick(120L)
                            continue
                        }
                        val loginIdentifier = if (ctx.emailDeleted && ctx.phone2fa.isNotBlank()) ctx.phone2fa else ctx.email
                        if (loginIdentifier.isNotBlank() &&
                            waitForElement(listOf("input[type=\"email\"]", "input[aria-label*=\"mobile number or email\" i]", "input[placeholder*=\"mobile number or email\" i]"), 60L) != null
                        ) {
                            fillInput(EMAIL_INPUT_SELECTORS, loginIdentifier)
                            waitTick(60L)
                            runCatching { clickElement(listOf("Continue", "Next", "Log in", "button[type=\"submit\"]"), 850L) }
                            waitTick(150L)
                            continue
                        }
                        if (waitForElement(listOf("Enter your password", "input[type=\"password\"]"), 75L) != null) {
                            fillPasswordFieldIfVisible()
                            runCatching { clickElement(listOf("Log in", "Login", "Continue", "button[type=\"submit\"]"), 850L) }
                            waitTick(140L)
                            continue
                        }
                        val usePwdTargets = listOf("Use password", "Use password instead", "Enter password instead", "Log in with password")
                        if (waitForElement(usePwdTargets, 75L) != null) {
                            runCatching { clickElement(usePwdTargets, 800L) }
                            waitTick(80L)
                            continue
                        }
                        if (ctx.twoFactorKey.isNotBlank() &&
                            waitForElement(listOf("Authentication app", "Enter the 6-digit code", "Enter code", "input[autocomplete=\"one-time-code\"]"), 75L) != null
                        ) {
                            waitTick(300L)
                            val rem = TotpGenerator.secondsRemainingInWindow()
                            if (rem <= 7L) waitTick((rem + 1L) * 1000L)
                            val totp = TotpGenerator.generateTotp(ctx.twoFactorKey)
                            val entered = fillOtpCode(totp, slowHumanMode = true)
                            if (entered) {
                                waitTick(320L)
                                runCatching { clickElement(listOf("Continue", "Confirm", "Verify", "Log in", "Next", "button[type=\"submit\"]"), 1_000L) }
                                waitTick(900L)
                            } else {
                                waitTick(200L)
                            }
                            continue
                        }
                        if (System.currentTimeMillis() - startMs > 1200L &&
                            url.contains("accountscenter.meta.com", ignoreCase = true) &&
                            waitForElement(listOf("Add new contact", "Contact information", "Accounts Center"), 70L) != null
                        ) {
                            ctx.email = ""
                            return
                        }
                        delay(45L)
                    }
                    ctx.email = ""
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: Throwable) {
                    if (ctx.emailDeleted) {
                        onLog("Email already deleted — proceeding directly to Vault save (${e.message}).", false)
                        ctx.email = ""
                        return
                    }
                    throw e
                }
            }

            AutomationStep.SAVE_CREDENTIALS -> {
                persistCompletedAccountToVault(ctx, onAccountCompleted, onLog)
            }

            AutomationStep.CLEAR_AND_NEXT -> {
                wipeSessionAndCookies(
                    loadStandbyAfterWipe = false,
                    forceCookieWipe = multiProfileActive || allowSharedCookieWipe()
                ) { m -> onLog(m, false) }
                completedCyclesSinceRebuild++
                if (completedCyclesSinceRebuild >= 5) {
                    completedCyclesSinceRebuild = 0
                    val rebuildCb = onRequestWebViewRebuild
                    if (rebuildCb != null) {
                        onLog("Refreshing WebView instance after 5 accounts to prevent white-screen lockups...", false)
                        intentionalRebuildInProgress = true
                        try {
                            withContext(Dispatchers.Main) {
                                rebuildCb.invoke()
                            }
                            val deadline = System.currentTimeMillis() + 4_500L
                            while (System.currentTimeMillis() < deadline && !isStopped) {
                                if (webView != null && !rendererGone) break
                                delay(60L)
                            }
                        } finally {
                            intentionalRebuildInProgress = false
                        }
                    }
                }
                fingerprintConsumedInAttempt = true
                rotateDeviceInPlace(onLog, rotateBrowser = true, rebuildWebView = false, rotateProxy = true)
                useSoftwareLayerFallback = false
                cycleAlreadyWiped = true
                val cooldown = Random.nextLong(140L, 300L)
                onLog("Cycle finished. Restarting from Home with fresh non-blacklisted fingerprint, proxy, cookies & Canada (+1) signup...", false)
                waitTick(cooldown)
            }

            else -> Unit
        }
    }

    private suspend fun persistCompletedAccountToVault(
        ctx: CycleContext,
        onAccountCompleted: suspend (SavedAccountRecord) -> Unit,
        onLog: (String, Boolean) -> Unit
    ) {
        if (ctx.savedToVault) return
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        val savedPhone = if (ctx.country == Country2Fa.BD) {
            ctx.phone2fa.ifBlank { ctx.phone2faNational }
        } else {
            ctx.phone2fa.ifBlank { "${ctx.country.dialCode}${ctx.phone2faNational}" }
        }
        val resolvedEmail = ctx.savedSignupEmail
            .ifBlank { ctx.tempMailSwapEmail }
            .ifBlank { ctx.museEmail }
            .ifBlank { ctx.initialHotmail }
            .ifBlank { ctx.email }
        val liveCookies = collectSessionCookiesString()
        val capturedCookies = liveCookies.ifBlank { ctx.capturedCookiesSnapshot }
        val record = SavedAccountRecord(
            phone = savedPhone,
            password = ctx.password,
            username = ctx.username.ifBlank { "meta_user" },
            email = resolvedEmail,
            twoFactorKey = ctx.twoFactorKey,
            cookies = capturedCookies,
            country = ctx.country.code,
            dob = "${ctx.dobMonth.toString().padStart(2, '0')}/${ctx.dobDay.toString().padStart(2, '0')}/${ctx.dobYear}",
            createdAtIso = isoFmt.format(Date())
        )
        onAccountCompleted(record)
        ctx.savedToVault = true
        onLog("Saved account to Vault (phone, password, 2FA, cookies): ${record.phone} | 2FA: ${record.twoFactorKey}", false)
    }
}
