package com.example

import android.content.Context
import android.os.Looper
import android.util.Base64
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import com.example.automation.AutomationFlowState
import com.example.automation.BrowserProfileCatalog
import com.example.automation.DeviceProfileCatalog
import com.example.automation.MailProxyPool
import com.example.automation.PageStateSignal
import com.example.automation.TabThreadPool
import com.example.automation.TempMailClient
import com.example.automation.ViewportConfig
import com.example.automation.WebViewLifecycleManager
import com.example.automation.WebViewHealthState
import com.example.automation.WebViewStateDetector
import com.example.data.LocalAccountStore
import com.example.data.TelegramConfigRepository
import com.example.extensions.ExtensionManager
import com.example.model.Country2Fa
import com.example.security.AccessGateState
import com.example.security.ForceUpdateConfig
import com.example.security.GitHubLicenseGateRepository
import com.example.viewmodel.MainViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AutomationReliabilityRobolectricTest {

    private class SwitchableGateRepository : GitHubLicenseGateRepository() {
        @Volatile
        var currentOutcome: AccessGateState = AccessGateState.Unlocked("AAAA-BBBB-CCCC-DDDD-EEEE")

        override suspend fun evaluateAccess(hwid: String): AccessGateState = currentOutcome
    }

    @Test
    fun `live hwid ban or force update push immediately stops running tabs and locks access`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val hwid = "AAAA-BBBB-CCCC-DDDD-EEEE"
        val switchableRepo = SwitchableGateRepository()

        val vm = MainViewModel(
            deviceId = hwid,
            telegramConfigRepository = TelegramConfigRepository(context),
            localAccountStore = LocalAccountStore(context),
            extensionManager = ExtensionManager.getInstance(context),
            gateRepository = switchableRepo
        )
        val webViews = List(4) { WebView(context) }
        try {
            webViews.forEachIndexed { idx, wv ->
                WebViewLifecycleManager.configureWebView(wv, blockHeavyMedia = false, useHardwareLayer = true)
                vm.attachWebView(idx, wv)
            }

            assertTrue(vm.verifyAccessNow() is AccessGateState.Unlocked)
            vm.startAllTabs("MetaPass123", Country2Fa.BD)
            repeat(20) {
                Shadows.shadowOf(Looper.getMainLooper()).idle()
                if (vm.tabStates.value.all { it.isRunning }) return@repeat
                delay(100L)
            }
            assertTrue("All 4 tabs should be running while HWID is unlocked", vm.tabStates.value.all { it.isRunning })

            // Simulate Admin removing HWID from Userkey.txt -> live check stops tabs immediately and locks UI
            switchableRepo.currentOutcome = AccessGateState.Locked(hwid, "HWID removed from list", isNetworkError = false)
            vm.verifyAccessNow()
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertFalse("Tabs must stop when HWID is revoked", vm.anyTabRunning.value)
            assertTrue("Every tab must be stopped", vm.tabStates.value.none { it.isRunning })
            assertTrue(vm.accessGateState.value is AccessGateState.Locked)

            // Guard prevents starting tabs while locked
            vm.startTab(0, "MetaPass123", Country2Fa.BD)
            assertFalse(vm.tabStates.value[0].isRunning)

            // Simulate Admin enabling Force Update while user is active
            switchableRepo.currentOutcome = AccessGateState.ForceUpdate(
                config = ForceUpdateConfig(
                    updateEnabled = true,
                    version = "2.5",
                    title = "Mandatory Security Update",
                    message = "Download v2.5 from Telegram.",
                    telegramChannelUrl = "https://t.me/rsmarketin",
                    forceJoinTelegram = true
                ),
                hwid = hwid
            )
            vm.verifyAccessNow()
            assertTrue(vm.accessGateState.value is AccessGateState.ForceUpdate)
        } finally {
            vm.stopAllTabs()
            webViews.forEachIndexed { idx, wv ->
                vm.detachWebView(idx, wv)
                WebViewLifecycleManager.destroyWebView(wv, rendererAlreadyGone = true)
            }
        }
    }

    @Test
    fun `github license repository decodes base64 contents api, uses raw fallback, and fails closed offline`() = runBlocking {
        val hwid = "D0A4-F74E-BA10-7CB7-4924"
        var mode = "unlocked_api"
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val req = chain.request()
                val (code, body) = when (mode) {
                    "unlocked_api" -> {
                        if (url.contains("Update")) 404 to "{}"
                        else {
                            val b64 = Base64.encodeToString("  1111-2222-3333-4444-5555  \n  $hwid \r\n".toByteArray(), Base64.NO_WRAP)
                            200 to JSONObject().put("encoding", "base64").put("content", b64).toString()
                        }
                    }
                    "raw_fallback" -> {
                        if (url.contains("api.")) 403 to "rate limit"
                        else if (url.contains("Update")) 404 to "Not Found"
                        else 200 to "\n$hwid\n"
                    }
                    "force_update" -> {
                        if (url.contains("Update")) {
                            val json = """{"updateEnabled":true,"version":"3.0","title":"Critical Update","message":"Update now","telegramChannelUrl":"https://t.me/rsmarketin","forceJoinTelegram":true}"""
                            val b64 = Base64.encodeToString(json.toByteArray(), Base64.NO_WRAP)
                            200 to JSONObject().put("encoding", "base64").put("content", b64).toString()
                        } else {
                            200 to hwid
                        }
                    }
                    "not_listed" -> {
                        if (url.contains("Update")) 404 to "{}"
                        else 200 to "AAAA-BBBB-CCCC-DDDD-EEEE\n"
                    }
                    else -> throw java.io.IOException("Simulated offline")
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("Mock")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val repo = GitHubLicenseGateRepository(httpClient = client)

        assertTrue(repo.evaluateAccess(hwid) is AccessGateState.Unlocked)

        mode = "raw_fallback"
        assertTrue(repo.evaluateAccess(hwid) is AccessGateState.Unlocked)

        mode = "force_update"
        val upd = repo.evaluateAccess(hwid)
        assertTrue(upd is AccessGateState.ForceUpdate && upd.config.version == "3.0")

        mode = "not_listed"
        val denied = repo.evaluateAccess(hwid)
        assertTrue(denied is AccessGateState.Locked && !denied.isNetworkError)

        mode = "offline"
        val offline = repo.evaluateAccess(hwid)
        assertTrue(offline is AccessGateState.Locked && offline.isNetworkError)
    }

    @Test
    fun `temp_tf client strictly isolates Muse AI OTP from Meta AI OTP in shared inbox`() = runBlocking {
        var pollStep = 0
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val url = chain.request().url.toString()
                val json = when {
                    url.startsWith(TempMailClient.TEMPTF_CHECK_URL) -> {
                        pollStep++
                        val arr = JSONArray()
                        // Always include Meta's email so a naive poll would return 111222
                        arr.put(JSONObject().apply {
                            put("id", "202")
                            put("from", "Meta AI <noreply@accountscenter.meta.com>")
                            put("subject", "111222 is your Meta confirmation code")
                            put("body", "Enter this code on Meta AI: 111222")
                        })
                        if (pollStep >= 2) {
                            arr.put(JSONObject().apply {
                                put("id", "203")
                                put("from", "Muse AI <noreply@muse.ai>")
                                put("subject", "Your Muse verification code")
                                put("body", "<html><body style='color:#123456'>Sign in to Muse AI with passcode: 889977</body></html>")
                            })
                        }
                        JSONObject().put("data", arr).toString()
                    }
                    else -> "{}"
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val client = TempMailClient(mockClient)
        assertFalse("Fake llsz.xyz must be rejected", client.isTempMailDomain("user@llsz.xyz"))
        assertFalse("Legacy mailto.plus must be rejected", client.isTempMailDomain("user@mailto.plus"))
        assertFalse("Removed grabmail.io must be rejected", client.isTempMailDomain("user@grabmail.io"))
        assertFalse("Removed mixozia.com must be rejected", client.isTempMailDomain("user@mixozia.com"))
        assertTrue(client.isTempMailDomain("user@high.edu.pl"))
        assertTrue(client.isTempMailDomain("user@priyo.email"))
        assertFalse(client.isTempMailDomain("user@hotmail.com"))
        assertFalse(client.isTempMailDomain("+14165550100"))

        // Even though mail 202 (Meta) is present on poll #1, MUSE_ONLY must wait for mail 203 (Muse) and return 889977
        val museOtp = client.waitForCode(
            email = "testuser@high.edu.pl",
            token = "",
            timeoutMs = 5_000L,
            excludeIds = emptySet(),
            serviceFilter = TempMailClient.MailServiceFilter.MUSE_ONLY
        )
        assertEquals("889977", museOtp)

        // META_ONLY must return Meta's 111222 even when both Meta and Muse exist in the same inbox
        val metaOtp = client.waitForCode(
            email = "testuser@high.edu.pl",
            token = "",
            timeoutMs = 5_000L,
            excludeIds = emptySet(),
            serviceFilter = TempMailClient.MailServiceFilter.META_ONLY
        )
        assertEquals("111222", metaOtp)

        // Contextual passcode in HTML body wins over hex colors & plain numbers in subject
        val htmlMail = JSONObject().apply {
            put("subject", "Order 999888 Muse login notice")
            put("html", "<div style='background:#654321'>Confirmation code <span style='letter-spacing:2px;'>445566</span></div>")
        }
        assertEquals("445566", client.extractSixDigitCode(htmlMail))

        // Strict filter unit checks
        val metaMail = JSONObject().apply {
            put("from", "Meta <security@facebookmail.com>")
            put("subject", "Confirm your code 111222")
        }
        assertFalse(client.matchesServiceFilter(metaMail, TempMailClient.MailServiceFilter.MUSE_ONLY))
        assertTrue(client.matchesServiceFilter(metaMail, TempMailClient.MailServiceFilter.META_ONLY))
    }

    @Test
    fun `browser pools, viewport settings, and state detector classify Muse OTP and Tab 1-4 cleanly`() {
        val forbiddenLegacyTokens = listOf("Whale/", "DuckDuckGo/", "Ecosia", "OPX/")
        for (tabIdx in 0..3) {
            val seenIds = mutableSetOf<String>()
            for (rot in 0..2) {
                val bundle = DeviceProfileCatalog.allocateFreshFingerprint(tabIdx, rot)
                val browser = BrowserProfileCatalog.browserFor(tabIdx, rot)
                seenIds.add(browser.id)
                val ua = bundle.deviceProfile.buildUserAgent("134.0.6998.135", browser)
                forbiddenLegacyTokens.forEach { bad ->
                    assertFalse("Tab ${tabIdx + 1} UA must not use $bad", ua.contains(bad))
                }
                assertTrue("Tab ${tabIdx + 1} UA must include Mobile Safari/537.36", ua.contains("Mobile Safari/537.36"))
            }
            assertEquals("Tab ${tabIdx + 1} must have 3 distinct browsers", 3, seenIds.size)
        }

        val context = ApplicationProvider.getApplicationContext<Context>()
        val wv = WebView(context)
        try {
            WebViewLifecycleManager.configureWebView(wv, blockHeavyMedia = false, useHardwareLayer = true)
            assertFalse("loadWithOverviewMode must be disabled to prevent zoom jumps", wv.settings.loadWithOverviewMode)
            assertTrue("useWideViewPort must be enabled", wv.settings.useWideViewPort)
            WebViewLifecycleManager.applyViewportReset(wv)
            assertFalse(wv.settings.loadWithOverviewMode)
        } finally {
            WebViewLifecycleManager.destroyWebView(wv, rendererAlreadyGone = true)
        }

        assertTrue(ViewportConfig.VIEWPORT_LOCK_DOCUMENT_START_JS.contains("overflow-x: clip !important"))
        assertTrue(ViewportConfig.VIEWPORT_LOCK_DOCUMENT_START_JS.contains("max-width: 100vw !important"))
        assertEquals(110L, TabThreadPool.STAGGERED_TAB_LAUNCH_DELAY_MS)
        assertEquals(1_250L, WebViewStateDetector.DEFAULT_POLL_INTERVAL_MS)

        assertEquals(
            AutomationFlowState.MUSE_AI_OTP_REQUIRED,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://muse.ai/login",
                lowerBody = "we emailed you a 6-digit passcode",
                hasOtpInput = false
            )
        )
        assertEquals(
            AutomationFlowState.HUMAN_VERIFICATION_CAPTCHA,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://auth.meta.com/checkpoint",
                lowerBody = "verify you are not a robot",
                hasCaptchaChallenge = true
            )
        )
        assertEquals(
            AutomationFlowState.META_OTP_REQUIRED,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://auth.meta.com/",
                lowerBody = "edit mobile number or email",
                hasOtpInput = true
            )
        )
    }

    @Test
    fun `priyo mail Livewire session fails over cleanly with Temp_tf, rotates on 429, and supports proxy ON OFF toggle`() = runBlocking {
        var priyoRandomized = false
        var fetchCalls = 0
        var injected429 = false

        fun escapeHtmlAttr(raw: String): String =
            raw.replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("'", "&#039;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")

        fun buildPriyoHtml(assignedEmail: String): String {
            val randomSnap = JSONObject().apply {
                put("data", JSONObject())
                put("memo", JSONObject().put("id", "rnd1").put("name", "random-account"))
            }.toString()
            val inboxSnap = JSONObject().apply {
                put("data", JSONObject().put("email", assignedEmail).put("messages", JSONArray()))
                put("memo", JSONObject().put("id", "inb1").put("name", "inbox-message"))
            }.toString()
            return """
                <html>
                  <head><meta name="csrf-token" content="csrf_tok_123"></head>
                  <body>
                    <div wire:snapshot="${escapeHtmlAttr(randomSnap)}" csrf="csrf_tok_123"></div>
                    <div wire:snapshot="${escapeHtmlAttr(inboxSnap)}"></div>
                  </body>
                </html>
            """.trimIndent()
        }

        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()

                // Force Temp.tf /api/account to fail with HTTP 400 so failover to Priyo Mail triggers on attempt 0
                if (url.startsWith(TempMailClient.TEMPTF_CREATE_URL)) {
                    return@Interceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(400)
                        .message("Temp.tf Unavailable")
                        .body("{\"error\":\"unavailable\"}".toResponseBody("application/json".toMediaType()))
                        .build()
                }

                if (url == "${TempMailClient.PRIYO_BASE_URL}/") {
                    val assigned = if (priyoRandomized) {
                        "loganfoster91@usm.ovh"
                    } else {
                        "pending@priyo.email"
                    }
                    val html = buildPriyoHtml(assigned)
                    return@Interceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .header("Set-Cookie", "priyo_session=sess1; Path=/")
                        .body(html.toResponseBody("text/html".toMediaType()))
                        .build()
                }

                if (url == TempMailClient.PRIYO_UPDATE_URL) {
                    val reqBody = okio.Buffer().apply { req.body?.writeTo(this) }.readUtf8()
                    if (reqBody.contains("\"method\":\"random\"")) {
                        priyoRandomized = true
                        val respJson = JSONObject().put(
                            "components",
                            JSONArray().put(
                                JSONObject().put(
                                    "snapshot",
                                    JSONObject().apply {
                                        put("data", JSONObject().put("email", "loganfoster91@usm.ovh"))
                                        put("memo", JSONObject().put("id", "rnd1").put("name", "random-account"))
                                    }.toString()
                                )
                            )
                        ).toString()
                        return@Interceptor Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(respJson.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    if (reqBody.contains("fetchMessages")) {
                        fetchCalls++
                        if (fetchCalls == 1 && !injected429) {
                            injected429 = true
                            return@Interceptor Response.Builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .code(429)
                                .message("Too Many Requests")
                                .body("{\"error\":\"rate limit\"}".toResponseBody("application/json".toMediaType()))
                                .build()
                        }
                        val signupTuple = JSONArray().put(
                            JSONObject().apply {
                                put("id", 101)
                                put("sender_email", "notification@email.meta.com")
                                put("sender_name", "Meta")
                                put("subject", "Confirm your email address for your new Meta account")
                                put("content", "Confirmation code 877102")
                            }
                        ).put(JSONObject().put("s", "arr"))
                        val museTuple = JSONArray().put(
                            JSONObject().apply {
                                put("id", 102)
                                put("sender_email", "noreply@muse.ai")
                                put("sender_name", "Muse AI")
                                put("subject", "Your Muse verification code")
                                put("content", "<p>Sign in to Muse AI using passcode: 320684</p>")
                            }
                        ).put(JSONObject().put("s", "arr"))
                        val updatedInboxSnap = JSONObject().apply {
                            put("data", JSONObject().put("email", "loganfoster91@usm.ovh").put("messages", JSONArray().put(museTuple).put(signupTuple)))
                            put("memo", JSONObject().put("id", "inb1").put("name", "inbox-message"))
                        }.toString()
                        val respJson = JSONObject().put(
                            "components",
                            JSONArray().put(JSONObject().put("snapshot", updatedInboxSnap))
                        ).toString()
                        return@Interceptor Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(respJson.toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                }

                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val client = TempMailClient(mockClient)
        assertEquals(26, client.proxyCount())
        assertFalse(client.isProxyEnabled())
        assertEquals("Direct", client.proxyPool.activeDeviceProxyLabelFlow.value)
        client.setProxyEnabled(true)
        assertTrue(client.isProxyEnabled())

        // 1. Attempt 0 tries Temp.tf -> fails over automatically to Priyo Mail Livewire flow
        val session = client.generateRealTempMailForAttempt(attempt = 0)
        assertEquals("loganfoster91@usm.ovh", session.email)
        assertTrue(client.isTempMailDomain(session.email))
        assertEquals(TempMailClient.TempMailProvider.PRIYO, client.getProviderForEmail(session.email))

        // 2. Sticky proxy binds cleanly for this Priyo mailbox while Proxy is ON
        val stickyBefore429 = client.proxyPool.currentStickyProxy(session.email)
        assertNotNull(stickyBefore429)
        val (proxiedOkHttp, boundEntry) = client.proxyPool.clientForRequest(mockClient, session.email)
        assertEquals(stickyBefore429, boundEntry)
        assertNotNull(proxiedOkHttp.proxy)

        // 3. Polling encounters HTTP 429 -> rotates proxy and extracts Muse OTP 320684 from Livewire tuple snapshot
        val otp = client.waitForCode(
            email = session.email,
            token = session.token,
            timeoutMs = 8_000L,
            serviceFilter = TempMailClient.MailServiceFilter.MUSE_ONLY
        )
        assertEquals("320684", otp)
        assertTrue("Expected 429 to be encountered and retried", injected429)
        val stickyAfter429 = client.proxyPool.currentStickyProxy(session.email)
        assertNotNull(stickyAfter429)
        assertTrue(
            "Sticky proxy must auto-rotate after 429 rate limit",
            stickyBefore429 != stickyAfter429
        )

        // 4. Toggling Proxy OFF switches mail client to direct connection (no proxy)
        client.setProxyEnabled(false)
        assertFalse(client.isProxyEnabled())
        assertNull(client.proxyPool.currentStickyProxy(session.email))
        val (directClient, directEntry) = client.proxyPool.clientForRequest(mockClient, session.email)
        assertNull(directEntry)
        assertNull(directClient.proxy)

        // 5. Toggling Proxy ON restores proxy routing
        client.setProxyEnabled(true)
        assertTrue(client.isProxyEnabled())
        assertNotNull(client.proxyPool.currentStickyProxy(session.email))
    }

    @Test
    fun `per-tab and device proxy pool starts OFF by default, rotates cleanly across tabs, matches auth host, and respects ON OFF toggle`() {
        val pool = MailProxyPool()
        assertEquals(26, pool.proxyCount)
        assertFalse(pool.isEnabled)
        assertNull(pool.currentDeviceProxy())
        assertNull(pool.currentTabProxy(0))
        assertEquals("Direct", pool.activeDeviceProxyLabelFlow.value)

        pool.isEnabled = true
        val initialTab1 = pool.currentTabProxy(0)
        val initialTab2 = pool.currentTabProxy(1)
        assertNotNull(initialTab1)
        assertNotNull(initialTab2)
        assertTrue("Tab 1 and Tab 2 initial proxies should differ", initialTab1 != initialTab2)

        val rotatedTab1 = pool.rotateTabProxy(0, cooldownMs = 90_000L)
        assertNotNull(rotatedTab1)
        assertTrue("Rotated Tab 1 proxy must differ from initial", rotatedTab1 != initialTab1)
        assertTrue("Rotated Tab 1 proxy should avoid colliding with Tab 2", rotatedTab1 != initialTab2)
        assertEquals(rotatedTab1!!.label, pool.activeDeviceProxyLabelFlow.value)

        val rotated = pool.rotateDeviceProxy(cooldownMs = 90_000L)
        assertNotNull(rotated)
        assertEquals(rotated!!.label, pool.activeDeviceProxyLabelFlow.value)

        val authEntry = pool.findProxyForAuthHost(rotated.host)
        assertNotNull(authEntry)
        assertEquals(rotated.username, authEntry!!.username)
        assertEquals(rotated.password, authEntry.password)

        val proxyConfig = pool.buildWebViewProxyConfig(rotated)
        assertTrue(proxyConfig.proxyRules.any { it.url == "${rotated.host}:${rotated.port}" })
        assertTrue(proxyConfig.bypassRules.contains("localhost"))
        assertTrue(proxyConfig.bypassRules.contains("127.0.0.1"))

        pool.isEnabled = false
        assertNull(pool.currentDeviceProxy())
        assertNull(pool.currentTabProxy(0))
        assertNull(pool.findProxyForAuthHost(rotated.host))
        assertEquals("Direct", pool.activeDeviceProxyLabelFlow.value)

        pool.isEnabled = true
        assertNotNull(pool.currentDeviceProxy())
        assertNotNull(pool.currentTabProxy(0))
        assertTrue(pool.activeDeviceProxyLabelFlow.value.contains(":"))
    }

    @Test
    fun `temp_tf rotates on 403, parses all HTML OTP patterns, extracts tag-split OTP, and preserves Muse emails with Meta footer`() = runBlocking {
        var injected403 = false
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.startsWith(TempMailClient.TEMPTF_CHECK_URL) && !injected403) {
                    injected403 = true
                    return@Interceptor Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(403)
                        .message("Forbidden")
                        .body("{\"error\":\"cf_403\"}".toResponseBody("application/json".toMediaType()))
                        .build()
                }
                val json = when {
                    url.startsWith(TempMailClient.TEMPTF_CREATE_URL) -> JSONObject().apply {
                        put("email", "sarahdavis@high.edu.pl")
                    }.toString()
                    url.startsWith(TempMailClient.TEMPTF_CHECK_URL) -> JSONObject().apply {
                        put("data", JSONArray().put(JSONObject().apply {
                            put("id", "tf_split")
                            put("from", "Muse AI <noreply@muse.ai>")
                            put("subject", "Sign in to Muse")
                            put(
                                "body",
                                "<div style='color:#654321'>Your verification code is <span>7</span><span>4</span><span>1</span><span>8</span><span>5</span><span>2</span><p>Meta Platforms Inc.</p></div>"
                            )
                        }))
                    }.toString()
                    else -> "{}"
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val client = TempMailClient(mockClient)
        client.setProxyEnabled(true)
        val created = client.generateRealTempMailForAttempt(attempt = 0)
        assertEquals("sarahdavis@high.edu.pl", created.email)

        val initialProxy = client.proxyPool.currentStickyProxy("sarahdavis@high.edu.pl")
        assertNotNull(initialProxy)
        val code = client.waitForCode(
            email = "sarahdavis@high.edu.pl",
            timeoutMs = 8_000L,
            serviceFilter = TempMailClient.MailServiceFilter.MUSE_ONLY
        )
        assertTrue("Expected HTTP 403 to trigger retry & proxy rotation", injected403)
        assertEquals("741852", code)
        val rotatedProxy = client.proxyPool.currentStickyProxy("sarahdavis@high.edu.pl")
        assertNotNull(rotatedProxy)
        assertTrue(initialProxy != rotatedProxy)
    }

    @Test
    fun `temp mail polls rapidly at 250ms for Muse OTP while still isolating Meta confirmation mails`() = runBlocking {
        assertTrue(
            "Default OTP poll interval should be <= 300ms for instant Muse OTP pickup",
            TempMailClient.DEFAULT_POLL_INTERVAL_MS <= 300L
        )
        var polls = 0
        val mockClient = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val url = chain.request().url.toString()
                val json = if (url.startsWith(TempMailClient.TEMPTF_CHECK_URL)) {
                    polls++
                    val arr = JSONArray()
                    arr.put(JSONObject().apply {
                        put("id", "meta_signup_1")
                        put("from", "Meta <notification@email.meta.com>")
                        put("subject", "Confirm your email address")
                        put("body", "Your code is 877102")
                    })
                    if (polls >= 2) {
                        arr.put(JSONObject().apply {
                            put("id", "muse_otp_1")
                            put("from", "Muse AI <noreply@muse.ai>")
                            put("subject", "Muse login code")
                            put("body", "Your verification code is 556677")
                        })
                    }
                    JSONObject().put("data", arr).toString()
                } else {
                    "{}"
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(json.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()

        val client = TempMailClient(mockClient)
        val startMs = System.currentTimeMillis()
        val otp = client.waitForCode(
            email = "fastuser@high.edu.pl",
            timeoutMs = 2_000L,
            excludeIds = emptySet(),
            serviceFilter = TempMailClient.MailServiceFilter.MUSE_ONLY
        )
        val elapsedMs = System.currentTimeMillis() - startMs
        assertEquals("556677", otp)
        assertTrue("Expected fast pickup under 1.2s, took ${elapsedMs}ms", elapsedMs < 1_200L)
    }

    @Test
    fun `step 1-3 Muse AI session lock blocks Meta AI return, extends timeouts, and strengthens Captcha extension`() {
        // Step 1: Once Muse OTP is confirmed, Meta AI destinations & OAuth redirect URL are blocked while Muse & Accounts Center remain allowed
        assertFalse(com.example.automation.WebViewAutomationEngine.shouldBlockReturnToMetaAi(false))
        assertTrue(com.example.automation.WebViewAutomationEngine.shouldBlockReturnToMetaAi(true))
        assertTrue(com.example.automation.WebViewAutomationEngine.isMetaAiDestinationUrl("https://www.meta.ai/"))
        assertTrue(com.example.automation.WebViewAutomationEngine.isMetaAiDestinationUrl("https://meta.ai/login"))
        assertTrue(com.example.automation.WebViewAutomationEngine.isMetaAiDestinationUrl("https://auth.meta.ai/"))
        assertTrue(
            com.example.automation.WebViewAutomationEngine.isMetaAiDestinationUrl(
                com.example.automation.WebViewAutomationEngine.META_CHOOSER_AUTH_REDIRECT_URL
            )
        )
        assertFalse(com.example.automation.WebViewAutomationEngine.isMetaAiDestinationUrl("https://muse.ai/"))
        assertFalse(com.example.automation.WebViewAutomationEngine.isMetaAiDestinationUrl("https://muse.ai/access"))
        assertFalse(com.example.automation.WebViewAutomationEngine.isMetaAiDestinationUrl("https://muse.ai/verify"))
        assertFalse(
            com.example.automation.WebViewAutomationEngine.isMetaAiDestinationUrl(
                "https://accountscenter.meta.com/password_and_security/two_factor"
            )
        )
        assertEquals(
            AutomationFlowState.JOIN_WAITLIST,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://muse.ai/access",
                lowerBody = "join the waitlist for muse muse isn't available in your country or region yet"
            )
        )

        // Step 2: Muse AI state detector avoids premature BlackScreen/TimedOut across Captcha & photo upload transitions
        assertEquals(480_000L, WebViewStateDetector.MUSE_WATCHDOG_TIMEOUT_MS)
        assertEquals(25_000L, WebViewStateDetector.MUSE_HYDRATION_GRACE_MS)
        assertTrue(WebViewStateDetector.DOM_PROBE_JS.contains("queryDeep"))
        assertTrue(WebViewStateDetector.DOM_PROBE_JS.contains("upload photo"))

        val now = 1_000_000L
        val nullProbeOnMuse = WebViewStateDetector.interpretProbe(
            rawProbeJson = null,
            fallbackUrl = "https://muse.ai/",
            mainFrameError = null,
            mainFrameHttpStatus = 200,
            isDeviceOnline = true,
            loadProgress = 100,
            isNativeLoading = false,
            lastHeartbeatMs = now - 30_000L,
            nowMs = now
        )
        assertTrue("Muse null probe at 30s must stay Loading, got $nullProbeOnMuse", nullProbeOnMuse is WebViewHealthState.Loading)

        val hydratingMuseJson = JSONObject().apply {
            put("url", "https://muse.ai/")
            put("isMuseHost", true)
            put("readyState", "complete")
            put("textLen", 0)
            put("lowerBodySample", "")
            put("spinner", false)
            put("hasCheckpointInteractive", false)
            put("hasHumanCheck", false)
            put("hasSelfiePrompt", false)
            put("interactiveCount", 0)
            put("mediaCount", 0)
            put("rootHeight", 0)
        }.toString()
        val hydratingMuse = WebViewStateDetector.interpretProbe(
            rawProbeJson = hydratingMuseJson,
            fallbackUrl = "https://muse.ai/",
            mainFrameError = null,
            mainFrameHttpStatus = 200,
            isDeviceOnline = true,
            loadProgress = 100,
            isNativeLoading = false,
            lastHeartbeatMs = now - 18_000L,
            nowMs = now
        )
        assertTrue("Muse SPA transition at 18s must stay Loading (25s grace), got $hydratingMuse", hydratingMuse is WebViewHealthState.Loading)

        assertEquals(
            AutomationFlowState.VERIFICATION_SELFIE,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://muse.ai/",
                lowerBody = "upload your photo to verify your identity"
            )
        )
        assertEquals(
            AutomationFlowState.HUMAN_VERIFICATION_CAPTCHA,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://muse.ai/",
                lowerBody = "human verification confirm you are human"
            )
        )

        // Step 3: ExtensionManager retries about:blank frames, clears per-tab KV state safely, and seeds updated Halper scripts
        val context = ApplicationProvider.getApplicationContext<Context>()
        val extManager = ExtensionManager.getInstance(context)
        runBlocking { extManager.ensureDefaultExtensionsSeeded() }
        val script = extManager.buildDocumentStartScript()
        assertTrue("Bootstrap should retry dynamic about:blank iframes", script.contains("attemptSchedule"))

        val halperExt = extManager.extensions.value.firstOrNull { ext ->
            ext.contentScripts.any { it.js.any { f -> f.contains("recaptcha-visibility.js") } }
        }
        assertNotNull("Default Captcha Solver extension (Halper.zip) must be seeded", halperExt)
        val extId = halperExt!!.id

        val visJs = extManager.readTextFile(extId, "recaptcha-visibility.js").orEmpty()
        assertTrue("recaptcha-visibility.js should support Shadow DOM queryDeep", visJs.contains("queryDeep"))
        assertTrue("recaptcha-visibility.js should track per-frame ownership before writing false", visJs.contains("wasImageOwned"))
        assertNotNull("Halper dist/ort-wasm-simd.wasm runtime must be present", extManager.readAssetBytes(extId, "dist/ort-wasm-simd.wasm"))
        assertNotNull("Halper fire_hydrant.ort model must be present", extManager.readAssetBytes(extId, "models/fire_hydrant.ort"))

        val recaptchaScript = extManager.buildRecaptchaDocumentStartScript()
        assertTrue("reCAPTCHA origin script must inline recaptcha.js", recaptchaScript.contains("recaptcha_auto_solve"))
        assertTrue("reCAPTCHA origin script must declare lazyJs: [] to bypass CSP unsafe-eval", recaptchaScript.contains("lazyJs: []"))
        assertTrue(
            "Missing extension assets (e.g. unsupported boats.ort) must reject fetch so Halper clicks reload",
            recaptchaScript.contains("Promise.reject(new TypeError('Failed to fetch extension asset:")
        )

        extManager.handleRuntimeMessage(
            tabIndex = 0,
            extId = extId,
            msgJson = JSONObject().apply {
                put("type", "KV_SET")
                put("label", JSONObject().put("key", "recaptcha_image_visible").put("tab_specific", true).put("value", true))
            }.toString()
        )
        extManager.handleRuntimeMessage(
            tabIndex = 1,
            extId = extId,
            msgJson = JSONObject().apply {
                put("type", "KV_SET")
                put("label", JSONObject().put("key", "recaptcha_image_visible").put("tab_specific", true).put("value", true))
            }.toString()
        )
        extManager.clearTabKvState(0)

        val tab0After = JSONObject(
            extManager.handleRuntimeMessage(
                tabIndex = 0,
                extId = extId,
                msgJson = JSONObject().apply {
                    put("type", "KV_GET")
                    put("label", JSONObject().put("key", "recaptcha_image_visible").put("tab_specific", true))
                }.toString()
            )
        )
        val tab1After = JSONObject(
            extManager.handleRuntimeMessage(
                tabIndex = 1,
                extId = extId,
                msgJson = JSONObject().apply {
                    put("type", "KV_GET")
                    put("label", JSONObject().put("key", "recaptcha_image_visible").put("tab_specific", true))
                }.toString()
            )
        )
        assertFalse("Tab 0 KV state must be cleared", tab0After.has("value"))
        assertTrue("Tab 1 KV state must remain intact", tab1After.optBoolean("value"))
        extManager.clearTabKvState(1)
    }

    @Test
    fun `4-tab thread pool isolates worker threads, scales dynamically by RAM tier, and cleans up destroyed WebViews`() {
        val pool = TabThreadPool(TabThreadPool.DEFAULT_POOL_SIZE)
        try {
            assertTrue(pool.isActive())
            val latch = java.util.concurrent.CountDownLatch(4)
            val threadNames = java.util.concurrent.ConcurrentHashMap<Int, String>()
            for (tabIdx in 0 until 4) {
                pool.executeForTab(tabIdx) {
                    threadNames[tabIdx] = Thread.currentThread().name
                    latch.countDown()
                }
            }
            assertTrue("All 4 tab tasks must finish promptly", latch.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertEquals(4, threadNames.values.toSet().size)
            for (tabIdx in 0 until 4) {
                val expectedPrefix = "AutoTask-TabPool-${tabIdx + 1}-"
                assertTrue(
                    "Tab $tabIdx thread name '${threadNames[tabIdx]}' should start with $expectedPrefix",
                    threadNames[tabIdx].orEmpty().startsWith(expectedPrefix)
                )
                assertEquals(threadNames[tabIdx], pool.threadNameForTab(tabIdx))
            }
        } finally {
            pool.shutdown()
            assertFalse(pool.isActive())
        }

        val lowRam = TabThreadPool.classifyRamProfile(totalRamBytes = 3_000_000_000L, isLowMemoryPressure = true)
        val midRam = TabThreadPool.classifyRamProfile(totalRamBytes = 4_500_000_000L)
        val highRam = TabThreadPool.classifyRamProfile(totalRamBytes = 8_000_000_000L)
        assertEquals(com.example.automation.RamTier.LOW_RAM, lowRam.tier)
        assertEquals(com.example.automation.RamTier.MID_RAM, midRam.tier)
        assertEquals(com.example.automation.RamTier.HIGH_RAM, highRam.tier)
        assertTrue(lowRam.staggerLaunchMs > highRam.staggerLaunchMs)
        assertTrue(lowRam.shimmerWaitMs > highRam.shimmerWaitMs)

        val singleHighDelay = TabThreadPool.computeDynamicDelay(500L, highRam, activeTabCount = 1, lastNavMs = 800L)
        val quadLowDelay = TabThreadPool.computeDynamicDelay(500L, lowRam, activeTabCount = 4, lastNavMs = 6_500L)
        assertTrue("Quad-tab LOW_RAM slow-network delay ($quadLowDelay) must scale above single-tab HIGH_RAM ($singleHighDelay)", quadLowDelay > singleHighDelay)

        val context = ApplicationProvider.getApplicationContext<Context>()
        val detectedProfile = TabThreadPool.readDeviceRamProfile(context)
        assertNotNull(detectedProfile)

        val wv = WebView(context)
        WebViewLifecycleManager.configureWebView(wv, blockHeavyMedia = false, useHardwareLayer = true)
        assertFalse(WebViewLifecycleManager.isDestroyed(wv))
        WebViewLifecycleManager.destroyWebView(wv, rendererAlreadyGone = false)
        assertTrue(WebViewLifecycleManager.isDestroyed(wv))
    }

    @Test
    fun `state detector classifies Meta Account, Login and security, shimmer loading, and RAM-aware grace cleanly`() {
        assertEquals(
            AutomationFlowState.ACCOUNTS_CENTER_META_ACCOUNT,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://accountscenter.meta.com/",
                lowerBody = "meta account control how your account works across meta apps and devices login and security manage account"
            )
        )
        assertEquals(
            AutomationFlowState.ACCOUNTS_CENTER_LOGIN_SECURITY,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://accountscenter.meta.com/password_and_security",
                lowerBody = "login and security change password two-factor authentication saved login"
            )
        )
        assertEquals(
            AutomationFlowState.ACCOUNTS_CENTER_2FA,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://accountscenter.meta.com/password_and_security/two_factor",
                lowerBody = "two-factor authentication authentication app sms or whatsapp"
            )
        )
        assertEquals(
            AutomationFlowState.ACCOUNTS_CENTER_CONTACT,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://accountscenter.meta.com/personal_info/contact_points",
                lowerBody = "contact information add new contact delete email"
            )
        )
        assertTrue(WebViewStateDetector.DOM_PROBE_JS.contains("isShimmerLoading"))
        assertTrue(com.example.automation.SmartDomEngine.buildClickElementJs(listOf("General")).contains("isClickReady"))
        assertTrue(com.example.automation.SmartDomEngine.buildClickElementJs(listOf("General")).contains("occluded: true"))

        val now = 2_000_000L
        val lowRam = TabThreadPool.classifyRamProfile(totalRamBytes = 2_500_000_000L, isLowMemoryPressure = true)
        val probeDuringLowRamHydration = WebViewStateDetector.interpretProbe(
            rawProbeJson = null,
            fallbackUrl = "https://accountscenter.meta.com/",
            mainFrameError = null,
            mainFrameHttpStatus = 200,
            isDeviceOnline = true,
            loadProgress = 100,
            isNativeLoading = false,
            lastHeartbeatMs = now - 16_000L,
            nowMs = now,
            ramProfile = lowRam
        )
        assertTrue("LOW_RAM Accounts Center hydration at 16s must stay Loading, got $probeDuringLowRamHydration", probeDuringLowRamHydration is WebViewHealthState.Loading)
    }

    @Test
    fun `vault store persists complete account credentials including 2FA secret and cookies`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val storeScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
        )
        val testDataStore = androidx.datastore.preferences.core.PreferenceDataStoreFactory.create(
            scope = storeScope,
            produceFile = { java.io.File(context.filesDir, "vault_test_${System.nanoTime()}.preferences_pb") }
        )
        val store = LocalAccountStore(context, dataStore = testDataStore)
        try {
            store.clearSavedAccounts()

            val saved = com.example.model.SavedAccountRecord(
                phone = "+8801712345678",
                password = "MetaPass#2026",
                username = "test.user.vault",
                email = "temp123@high.edu.pl",
                country = "BD",
                dob = "06/15/1999",
                twoFactorKey = "JBSWY3DPEHPK3PXP",
                cookies = "c_user=10001; xs=secret_session_cookie; datr=abc123",
                createdAtIso = "2026-12-04T10:30:00Z"
            )
            store.upsertSavedAccount(saved)

            val storedList = store.savedAccounts.first()
            assertEquals(1, storedList.size)
            val loaded = storedList.first()
            assertEquals(saved.phone, loaded.phone)
            assertEquals(saved.password, loaded.password)
            assertEquals(saved.email, loaded.email)
            assertEquals(saved.twoFactorKey, loaded.twoFactorKey)
            assertEquals(saved.cookies, loaded.cookies)
            store.clearSavedAccounts()
        } finally {
            (storeScope.coroutineContext[kotlinx.coroutines.Job] as? kotlinx.coroutines.Job)?.cancel()
        }
    }

    @Test
    fun `waitlist detector classifies Join the waitlist for Muse and country unavailable text immediately`() {
        val waitlistBody = "join the waitlist for muse muse isn't available in your country or region yet. we'll let you know when it's available to you. join waitlist"
        assertEquals(
            AutomationFlowState.JOIN_WAITLIST,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://muse.ai/access",
                lowerBody = waitlistBody
            )
        )
        assertTrue(com.example.automation.WebViewAutomationEngine.isJoinWaitlistText(waitlistBody))
        assertTrue(
            com.example.automation.WebViewAutomationEngine.isJoinWaitlistText(
                "muse not available in your country yet join waitlist"
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.isJoinWaitlistText(
                "muse studio dashboard create project"
            )
        )

        assertTrue(WebViewStateDetector.DOM_PROBE_JS.contains("isJoinWaitlist"))
        assertTrue(WebViewStateDetector.DOM_PROBE_JS.contains("isPageTransitioning"))
        assertTrue(WebViewStateDetector.DOM_PROBE_JS.contains("hasActionButton"))
    }

    @Test
    fun `smart dom click script enforces visibility and occlusion checks and tab pool survives per-tab exceptions`() {
        val clickJs = com.example.automation.SmartDomEngine.buildClickElementJs(listOf("Login and security", "Two-factor authentication"))
        assertTrue("Click JS must verify readiness via isClickReady", clickJs.contains("isClickReady"))
        assertTrue("Click JS must reject occluded targets", clickJs.contains("occluded: true"))
        assertTrue("Click JS must scroll into safe viewport first", clickJs.contains("scrollIntoSafeZone"))

        val pool = TabThreadPool(4)
        try {
            val recoveryLatch = java.util.concurrent.CountDownLatch(2)
            val tab1StillWorks = java.util.concurrent.atomic.AtomicBoolean(false)
            val tab2StillWorks = java.util.concurrent.atomic.AtomicBoolean(false)

            pool.executeForTab(0) {
                throw IllegalStateException("Simulated uncaught tab 1 failure")
            }
            pool.executeForTab(0) {
                tab1StillWorks.set(Thread.currentThread().name.startsWith("AutoTask-TabPool-1-"))
                recoveryLatch.countDown()
            }
            pool.executeForTab(1) {
                tab2StillWorks.set(Thread.currentThread().name.startsWith("AutoTask-TabPool-2-"))
                recoveryLatch.countDown()
            }

            assertTrue(recoveryLatch.await(5, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue("Tab 1 worker must recover after uncaught exception", tab1StillWorks.get())
            assertTrue("Tab 2 worker must run independently without blocking", tab2StillWorks.get())
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun `waitlist 1s hop URLs, RS OJANTHA connect device name, and contact points state match specification`() {
        assertEquals(
            "https://accountscenter.meta.com/",
            com.example.automation.WebViewAutomationEngine.ACCOUNTS_CENTER_HOME_URL
        )
        assertEquals(
            "https://accountscenter.meta.com/password_and_security",
            com.example.automation.WebViewAutomationEngine.ACCOUNTS_CENTER_PASSWORD_SECURITY_URL
        )
        assertEquals(
            "https://accountscenter.meta.com/password_and_security/two_factor",
            com.example.automation.WebViewAutomationEngine.ACCOUNTS_CENTER_TWO_FACTOR_URL
        )
        assertEquals(
            "https://accountscenter.meta.com/youraccount/contact_points/",
            com.example.automation.WebViewAutomationEngine.ACCOUNTS_CENTER_CONTACT_POINTS_URL
        )
        assertEquals(
            "RS OJANTHA",
            com.example.automation.WebViewAutomationEngine.CONNECT_DEVICE_NAME
        )
        assertEquals(
            1_000L,
            com.example.automation.WebViewAutomationEngine.FAST_HOP_DELAY_MS
        )
        assertEquals(
            AutomationFlowState.ACCOUNTS_CENTER_CONTACT,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://accountscenter.meta.com/youraccount/contact_points/",
                lowerBody = "contact information add new contact delete email"
            )
        )
    }

    @Test
    fun `auth waterfall blocking, Meta Confirm account detection, and Muse OTP expired error detection work accurately`() {
        val waterfallUrl = "https://auth.meta.com/?waterfall_id=12345abc&app_id=999"
        val waitlistRedirectUrl = com.example.automation.WebViewAutomationEngine.META_CHOOSER_AUTH_REDIRECT_URL

        assertTrue(com.example.automation.WebViewAutomationEngine.isBlockedAuthWaterfallUrl(waterfallUrl))
        assertTrue(com.example.automation.WebViewAutomationEngine.isBlockedAuthWaterfallUrl(waitlistRedirectUrl))
        assertFalse(com.example.automation.WebViewAutomationEngine.isBlockedAuthWaterfallUrl("https://accountscenter.meta.com/"))

        assertFalse(
            com.example.automation.WebViewAutomationEngine.shouldBlockAuthWaterfallNavigation(
                url = waterfallUrl,
                step = com.example.model.AutomationStep.OPEN_META,
                museOtpCompleted = false,
                waitlistHandled = false,
                inMuseOrLater = false
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.shouldBlockAuthWaterfallNavigation(
                url = waitlistRedirectUrl,
                step = com.example.model.AutomationStep.CLICK_LOGIN,
                museOtpCompleted = false,
                waitlistHandled = false,
                inMuseOrLater = false
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.shouldBlockAuthWaterfallNavigation(
                url = waitlistRedirectUrl,
                step = com.example.model.AutomationStep.MANUAL_CAPTCHA,
                museOtpCompleted = false,
                waitlistHandled = false,
                inMuseOrLater = false
            )
        )
        assertTrue(
            com.example.automation.WebViewAutomationEngine.shouldBlockAuthWaterfallNavigation(
                url = waitlistRedirectUrl,
                step = com.example.model.AutomationStep.MUSE_OTP_REDIRECT,
                museOtpCompleted = false,
                waitlistHandled = false,
                inMuseOrLater = true
            )
        )
        assertTrue(
            com.example.automation.WebViewAutomationEngine.shouldBlockAuthWaterfallNavigation(
                url = waterfallUrl,
                step = com.example.model.AutomationStep.MANUAL_CAPTCHA,
                museOtpCompleted = false,
                waitlistHandled = false,
                inMuseOrLater = true
            )
        )
        assertTrue(
            com.example.automation.WebViewAutomationEngine.shouldBlockAuthWaterfallNavigation(
                url = waterfallUrl,
                step = com.example.model.AutomationStep.JOIN_WAITLIST_CHECK,
                museOtpCompleted = false,
                waitlistHandled = true,
                inMuseOrLater = true
            )
        )

        assertEquals(
            AutomationFlowState.META_CONFIRM_ACCOUNT,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://auth.meta.com/",
                lowerBody = "username wren_alligator_8956 name (optional) by tapping confirm, you'll create a meta account and agree to these terms and policies. confirm"
            )
        )

        assertTrue(com.example.automation.WebViewAutomationEngine.isMuseOtpExpiredOrRedErrorText("OTP expired. Please try again."))
        assertTrue(com.example.automation.WebViewAutomationEngine.isMuseOtpExpiredOrRedErrorText("Your code has expired"))
        assertTrue(com.example.automation.WebViewAutomationEngine.isMuseOtpExpiredOrRedErrorText("Invalid code entered"))
        assertFalse(com.example.automation.WebViewAutomationEngine.isMuseOtpExpiredOrRedErrorText("Muse, AI that books reservations Sign up with your Meta Account Use another account"))
    }

    @Test
    fun `canada to gmail access denied, realistic username generation, name-not-allowed errors, and edit number OTP states classify accurately`() {
        val username = com.example.automation.WebViewAutomationEngine.generateRealisticUsername("John Smith")
        assertTrue("Expected john_smith_ prefix: $username", username.startsWith("john_smith_"))
        assertTrue("Expected numeric suffix on $username", username.substringAfter("john_smith_").length == 4)

        assertTrue(com.example.automation.WebViewAutomationEngine.isNameNotAllowedText("Name isn't allowed"))
        assertTrue(com.example.automation.WebViewAutomationEngine.isNameNotAllowedText("Please enter a valid name"))
        assertTrue(com.example.automation.WebViewAutomationEngine.isUsernameNotAllowedText("Username isn't available. Try a different username."))
        assertFalse(com.example.automation.WebViewAutomationEngine.isUsernameNotAllowedText("Edit your Meta AI details"))

        val paddedFormWithAccessDenied = ("meta ai log in or sign up terms privacy policy ".repeat(14)) + "access denied"
        assertTrue(paddedFormWithAccessDenied.length in 500..1500)
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.ThreatKind.ACCESS_DENIED,
            com.example.automation.WebViewAutomationEngine.analyzeThreatSnapshot(
                url = "https://auth.meta.com/",
                lowerBody = paddedFormWithAccessDenied,
                httpStatus = 200,
                hasVerificationInputs = false
            ).kind
        )
        assertEquals(
            AutomationFlowState.ACCESS_DENIED,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://auth.meta.com/",
                lowerBody = paddedFormWithAccessDenied
            )
        )
        assertEquals(
            AutomationFlowState.META_OTP_REQUIRED,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://auth.meta.com/",
                lowerBody = "we sent a confirmation code to +14165550199. edit number or email"
            )
        )
    }

    @Test
    fun `unique Canada phone generator never repeats, Confirm screen never triggers OTP, and login password screen triggers home restart`() {
        val seenNumbers = HashSet<String>()
        repeat(600) {
            val phone = com.example.automation.WebViewAutomationEngine.generateUniqueSignupPhone(Country2Fa.CA)
            assertEquals("Canadian national number must be 10 digits: $phone", 10, phone.length)
            assertTrue("Generated digits only expected: $phone", phone.all { it.isDigit() })
            assertTrue("Duplicate phone number detected: $phone", seenNumbers.add(phone))
        }

        // Video bug check: Edit your Meta AI details + Name (optional) + By tapping Confirm MUST NOT trigger OTP detector!
        val detailsBody = "edit your meta ai details username ostrich_puffin_2439 name (optional) james brown by tapping confirm, you'll create a meta account and agree to these terms and policies. confirm"
        assertFalse(
            "Details/Confirm screen must NEVER trigger OTP screen detector",
            com.example.automation.WebViewAutomationEngine.classifyMetaOtpScreenSnapshot(
                url = "https://auth.meta.com/",
                lowerBody = detailsBody,
                otpNamedCount = 0,
                isMetaAiHome = false,
                isEditContactPage = false
            )
        )
        assertEquals(
            AutomationFlowState.META_CONFIRM_ACCOUNT,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://auth.meta.com/",
                lowerBody = detailsBody,
                hasOtpInput = true
            )
        )

        // Real OTP screen after clicking Confirm
        assertTrue(
            com.example.automation.WebViewAutomationEngine.classifyMetaOtpScreenSnapshot(
                url = "https://auth.meta.com/",
                lowerBody = "enter confirmation code we sent a confirmation code to +14378658803 edit mobile number or email continue",
                otpNamedCount = 1,
                isMetaAiHome = false,
                isEditContactPage = false
            )
        )

        // Existing-account Login Password screen (used number/email) -> MUST return true to restart from Meta AI home
        assertTrue(
            com.example.automation.WebViewAutomationEngine.isExistingAccountLoginPasswordSnapshot(
                url = "https://auth.meta.com/",
                lowerBody = "enter your password log in forgot password?",
                hasPasswordInput = true,
                hasDobInputs = false,
                isStandaloneDobCompleted = false
            )
        )
        // New-account Get started on Meta AI (DOB + Password + "I already have an account" link) -> MUST return false!
        assertFalse(
            com.example.automation.WebViewAutomationEngine.isExistingAccountLoginPasswordSnapshot(
                url = "https://auth.meta.com/",
                lowerBody = "get started on meta ai we'll create your meta account using +14378658803 date of birth day month year password save login info continue i already have an account",
                hasPasswordInput = true,
                hasDobInputs = true,
                isStandaloneDobCompleted = false
            )
        )
        // Standalone Create a password page after standalone birthday page -> MUST return false!
        assertFalse(
            com.example.automation.WebViewAutomationEngine.isExistingAccountLoginPasswordSnapshot(
                url = "https://auth.meta.com/",
                lowerBody = "create a password password continue",
                hasPasswordInput = true,
                hasDobInputs = false,
                isStandaloneDobCompleted = true
            )
        )

        // Video bug #2 check: Meta's OTP screen has heading "Confirm your account" + "We sent a code to +15679722536. Edit mobile number or email address" + "Send code again".
        // Details/Confirm detector MUST return false and OTP detector/flow classifier MUST return true / META_OTP_REQUIRED!
        val confirmYourAccountOtpBody = "confirm your account we sent a code to +15679722536. edit mobile number or email address code the confirmation code should contain 6 digits. continue send code again i already have an account"
        assertFalse(
            "OTP screen titled 'Confirm your account' must NEVER be treated as Details/Confirm screen",
            com.example.automation.WebViewAutomationEngine.classifyDetailsOrConfirmScreenSnapshot(
                lowerBody = confirmYourAccountOtpBody,
                hasConfirmButton = false
            )
        )
        assertTrue(
            "Real Details/Confirm screen must return true",
            com.example.automation.WebViewAutomationEngine.classifyDetailsOrConfirmScreenSnapshot(
                lowerBody = detailsBody,
                hasConfirmButton = true
            )
        )
        assertTrue(
            "Video 'Confirm your account' OTP screen must trigger classifyMetaOtpScreenSnapshot",
            com.example.automation.WebViewAutomationEngine.classifyMetaOtpScreenSnapshot(
                url = "https://auth.meta.com/?waterfall_id=abc",
                lowerBody = confirmYourAccountOtpBody,
                otpNamedCount = 1,
                isMetaAiHome = false,
                isEditContactPage = false
            )
        )
        assertEquals(
            AutomationFlowState.META_OTP_REQUIRED,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://auth.meta.com/?waterfall_id=abc",
                lowerBody = confirmYourAccountOtpBody,
                hasOtpInput = false
            )
        )

        // Screenshot bug check: "New email address is the same as old email address" dialog detection
        assertTrue(
            com.example.automation.WebViewAutomationEngine.isSameEmailAddressErrorText(
                "What's your mobile number or email address? New email address is the same as old email address Please enter a new email address. OK"
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.isSameEmailAddressErrorText(
                "What's your mobile number or email address? Enter a mobile number or email address where you can be contacted. Continue"
            )
        )

        // Post-OTP "Redirecting..." stall detection on auth.meta.com/?waterfall_id=...
        assertTrue(
            com.example.automation.WebViewAutomationEngine.isStuckAuthRedirectingSnapshot(
                url = "https://auth.meta.com/?waterfall_id=abc123",
                lowerBody = "Redirecting..."
            )
        )
        assertTrue(
            com.example.automation.WebViewAutomationEngine.isStuckAuthRedirectingSnapshot(
                url = "https://auth.meta.com/checkpoint/",
                lowerBody = ""
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.isStuckAuthRedirectingSnapshot(
                url = "https://auth.meta.com/?waterfall_id=abc123",
                lowerBody = "Enter password instead Continue Forgot password"
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.isStuckAuthRedirectingSnapshot(
                url = "https://muse.ai/access",
                lowerBody = "Redirecting..."
            )
        )
    }

    @Test
    fun `post otp auth completes before waitlist while post waitlist blocks auth meta return`() {
        // Before Join the waitlist appears (waitlistHandled = false), post-OTP auth.meta.com must NOT bounce back to muse.ai
        assertFalse(
            com.example.automation.WebViewAutomationEngine.shouldBlockAuthWaterfallNavigation(
                url = "https://auth.meta.com/?waterfall_id=abc123",
                step = com.example.model.AutomationStep.JOIN_WAITLIST_CHECK,
                museOtpCompleted = true,
                waitlistHandled = false,
                inMuseOrLater = true
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.shouldBlockPostWaitlistAuthNavigation(
                url = "https://auth.meta.com/oidc/?app_id=123",
                step = com.example.model.AutomationStep.JOIN_WAITLIST_CHECK,
                waitlistHandled = false
            )
        )

        // Once Join the waitlist has appeared (waitlistHandled = true), auth.meta.com and meta.ai MUST be blocked
        assertTrue(
            com.example.automation.WebViewAutomationEngine.shouldBlockAuthWaterfallNavigation(
                url = "https://auth.meta.com/?waterfall_id=abc123",
                step = com.example.model.AutomationStep.JOIN_WAITLIST_CHECK,
                museOtpCompleted = true,
                waitlistHandled = true,
                inMuseOrLater = true
            )
        )
        assertTrue(
            com.example.automation.WebViewAutomationEngine.shouldBlockPostWaitlistAuthNavigation(
                url = "https://auth.meta.com/oidc/?next=https%3A%2F%2Fmuse.ai%2Faccess",
                step = com.example.model.AutomationStep.OPEN_2FA_URL,
                waitlistHandled = true
            )
        )
        assertTrue(
            com.example.automation.WebViewAutomationEngine.shouldBlockPostWaitlistAuthNavigation(
                url = "https://www.meta.ai/",
                step = com.example.model.AutomationStep.JOIN_WAITLIST_CHECK,
                waitlistHandled = true
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.shouldBlockPostWaitlistAuthNavigation(
                url = "https://accountscenter.meta.com/password_and_security/two_factor",
                step = com.example.model.AutomationStep.OPEN_2FA_URL,
                waitlistHandled = true
            )
        )
        assertFalse(
            "Accounts Center OIDC redirect must be allowed after transitioning to OPEN_2FA_URL",
            com.example.automation.WebViewAutomationEngine.shouldBlockPostWaitlistAuthNavigation(
                url = "https://auth.meta.com/oidc/?next=https%3A%2F%2Faccountscenter.meta.com%2Fpassword_and_security%2Ftwo_factor",
                step = com.example.model.AutomationStep.OPEN_2FA_URL,
                waitlistHandled = true
            )
        )
        assertFalse(
            "Accounts Center waterfall redirect must NOT be aborted during OPEN_2FA_URL",
            com.example.automation.WebViewAutomationEngine.shouldBlockAuthWaterfallNavigation(
                url = "https://auth.meta.com/?waterfall_id=abc123&next=https%3A%2F%2Faccountscenter.meta.com%2Fpassword_and_security%2Ftwo_factor",
                step = com.example.model.AutomationStep.OPEN_2FA_URL,
                museOtpCompleted = true,
                waitlistHandled = true,
                inMuseOrLater = true
            )
        )
    }

    @Test
    fun `solved captcha confirm human screen triggers continue click instead of reclicking checkbox`() {
        // Screenshot 1: Solved reCAPTCHA Enterprise anchor remains mounted alongside "Confirm that you're human" + "Continue"
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.ConfirmHumanAction.CLICK_CONTINUE,
            com.example.automation.WebViewAutomationEngine.classifyConfirmHumanSnapshot(
                hasHumanText = true,
                hasHumanBtn = true,
                isCaptchaActive = false,
                hasCheckboxAnchor = true,
                hasSolvedToken = true,
                checkboxClickedRecently = false
            )
        )
        // Even if Enterprise token is hidden/delayed, a recently clicked checkbox with no active challenge clicks Continue
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.ConfirmHumanAction.CLICK_CONTINUE,
            com.example.automation.WebViewAutomationEngine.classifyConfirmHumanSnapshot(
                hasHumanText = true,
                hasHumanBtn = true,
                isCaptchaActive = false,
                hasCheckboxAnchor = true,
                hasSolvedToken = false,
                checkboxClickedRecently = true
            )
        )
        // Active large image challenge waits for captcha
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.ConfirmHumanAction.WAIT_CAPTCHA,
            com.example.automation.WebViewAutomationEngine.classifyConfirmHumanSnapshot(
                hasHumanText = true,
                hasHumanBtn = true,
                isCaptchaActive = true,
                hasCheckboxAnchor = true,
                hasSolvedToken = false,
                checkboxClickedRecently = false
            )
        )
        // Fresh unsolved anchor checkbox clicks checkbox first
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.ConfirmHumanAction.CLICK_CHECKBOX,
            com.example.automation.WebViewAutomationEngine.classifyConfirmHumanSnapshot(
                hasHumanText = true,
                hasHumanBtn = true,
                isCaptchaActive = false,
                hasCheckboxAnchor = true,
                hasSolvedToken = false,
                checkboxClickedRecently = false
            )
        )
    }

    @Test
    fun `uploaded verification selfie preview screen is detected for continue click`() {
        // Screenshot 2: After upload completes, DOM shows uploaded photo preview + "people in the shot." + "Continue"
        val previewBody = "make sure there are no other people in the shot. continue"
        assertTrue(
            com.example.automation.WebViewAutomationEngine.isVerificationSelfieSnapshot(
                url = "https://auth.meta.com/checkpoint/?id=123",
                lowerBody = previewBody,
                hasFileInput = false,
                hasUploadBox = false
            )
        )
        assertEquals(
            AutomationFlowState.VERIFICATION_SELFIE,
            WebViewStateDetector.classifyAutomationFlowState(
                url = "https://auth.meta.com/checkpoint/?id=123",
                lowerBody = previewBody,
                hasOtpInput = false
            )
        )
        // Terminal submission screen exits selfie state
        assertFalse(
            com.example.automation.WebViewAutomationEngine.isVerificationSelfieSnapshot(
                url = "https://auth.meta.com/checkpoint/?id=123",
                lowerBody = "thanks for submitting we're reviewing your info",
                hasFileInput = false,
                hasUploadBox = false
            )
        )
    }

    @Test
    fun `oidc menu skeleton and blocked post otp redirect route into muse access for waitlist`() {
        // Grey skeleton page on auth.meta.com/oidc with only menu chrome is detected as stuck redirecting/skeleton
        assertTrue(
            com.example.automation.WebViewAutomationEngine.isStuckAuthRedirectingSnapshot(
                url = "https://auth.meta.com/oidc/?app_id=998877",
                lowerBody = "menu"
            )
        )
        assertTrue(
            com.example.automation.WebViewAutomationEngine.isStuckAuthRedirectingSnapshot(
                url = "https://auth.meta.com/oidc/?app_id=998877",
                lowerBody = "open menu"
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.isStuckAuthRedirectingSnapshot(
                url = "https://auth.meta.com/oidc/?app_id=998877",
                lowerBody = "confirm that you're human continue"
            )
        )

        // Post-OTP / post-selfie blocked Meta AI redirects before waitlist route cleanly to https://muse.ai/access
        assertEquals(
            "https://muse.ai/access",
            com.example.automation.WebViewAutomationEngine.resolveBlockedWaterfallRedirectTarget(
                currentCycleWaitlistHandled = false,
                step = com.example.model.AutomationStep.JOIN_WAITLIST_CHECK,
                hasCompletedMuseOtpInCycle = true,
                currentCycleInMuseOrLater = true,
                bounceHits = 1
            )
        )
        // Once waitlist is handled, blocked redirects jump to Accounts Center
        assertEquals(
            "https://accountscenter.meta.com/",
            com.example.automation.WebViewAutomationEngine.resolveBlockedWaterfallRedirectTarget(
                currentCycleWaitlistHandled = true,
                step = com.example.model.AutomationStep.JOIN_WAITLIST_CHECK,
                hasCompletedMuseOtpInCycle = true,
                currentCycleInMuseOrLater = true,
                bounceHits = 1
            )
        )
    }

    @Test
    fun `extension manager tracks cross origin recaptcha anchor solved state per tab for slow solves`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val extManager = ExtensionManager.getInstance(context)
        extManager.clearTabKvState(0)
        extManager.clearTabKvState(1)

        // Simulate active image challenge followed by slow completion checking the anchor iframe
        extManager.reportRecaptchaFrameState(1, "bframe_visible", true)
        assertTrue(extManager.isTabRecaptchaChallengeVisible(1))
        assertFalse(extManager.isTabRecaptchaSolved(1))
        assertFalse(extManager.isTabRecaptchaSolved(0))

        // Once anchor becomes checked (even minutes later), challenge clears and solved state stays true until reset
        extManager.reportRecaptchaFrameState(1, "anchor_checked", true)
        assertTrue(extManager.isTabRecaptchaSolved(1))
        assertFalse(extManager.isTabRecaptchaChallengeVisible(1))

        // Reset on page navigation / completion clears only the targeted tab
        extManager.clearTabRecaptchaState(1)
        assertFalse(extManager.isTabRecaptchaSolved(1))

        // Document-start recaptcha observer is present even when no custom extensions are enabled
        val recapScript = extManager.buildRecaptchaDocumentStartScript()
        assertTrue(recapScript.contains("reportRecaptchaState"))
        assertTrue(recapScript.contains("anchor_checked"))
        assertTrue(recapScript.contains("anchor_expired"))
        assertTrue(recapScript.contains("bframe_visible"))
        assertTrue(recapScript.contains("recaptcha-checkbox-checkmark"))

        // Slow solve: expiry clears solved state cleanly without blocking subsequent solve
        extManager.reportRecaptchaFrameState(1, "anchor_checked", true)
        assertTrue(extManager.isTabRecaptchaSolved(1))
        extManager.reportRecaptchaFrameState(1, "anchor_expired", true)
        assertFalse(extManager.isTabRecaptchaSolved(1))
    }

    @Test
    fun `muse meta signup card and strict waitlist gate prevent premature accounts center jump`() {
        // Screenshot 4: "Sign up with your Meta Account" + "Sign up" + "Use another account" + "Learn more" on muse.ai
        assertTrue(
            com.example.automation.WebViewAutomationEngine.isMuseMetaSignUpCardSnapshot(
                url = "https://muse.ai/",
                lowerBody = "muse sign up with your meta account 1 profile will have access to muse meta account sign up use another account learn more",
                visibleButtonTexts = listOf("Sign up", "Use another account", "Learn more")
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.isMuseMetaSignUpCardSnapshot(
                url = "https://muse.ai/access",
                lowerBody = "join the waitlist for muse join waitlist",
                visibleButtonTexts = listOf("Join waitlist")
            )
        )

        // Strict waitlist gate: JOIN_WAITLIST_CHECK must stay in Muse/earlier set, NOT post-waitlist AC steps
        assertFalse(
            com.example.model.AutomationStep.JOIN_WAITLIST_CHECK in
                com.example.automation.WebViewAutomationEngine.POST_WAITLIST_ACCOUNTS_CENTER_STEPS
        )
        assertEquals(
            "https://muse.ai/access",
            com.example.automation.WebViewAutomationEngine.resolveBlockedWaterfallRedirectTarget(
                currentCycleWaitlistHandled = false,
                step = com.example.model.AutomationStep.JOIN_WAITLIST_CHECK,
                hasCompletedMuseOtpInCycle = true,
                currentCycleInMuseOrLater = true,
                bounceHits = 3
            )
        )
    }

    @Test
    fun `stuck auth Redirecting refreshes current tab at 1_8s before fallback navigation`() {
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.StuckRedirectAction.WAIT,
            com.example.automation.WebViewAutomationEngine.resolveStuckRedirectAction(
                elapsedMs = 1_200L,
                reloadsAttempted = 0
            )
        )
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.StuckRedirectAction.RELOAD,
            com.example.automation.WebViewAutomationEngine.resolveStuckRedirectAction(
                elapsedMs = 1_800L,
                reloadsAttempted = 0
            )
        )
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.StuckRedirectAction.RELOAD,
            com.example.automation.WebViewAutomationEngine.resolveStuckRedirectAction(
                elapsedMs = 1_800L,
                reloadsAttempted = 1
            )
        )
        assertEquals(
            com.example.automation.WebViewAutomationEngine.Companion.StuckRedirectAction.FALLBACK_NAVIGATE,
            com.example.automation.WebViewAutomationEngine.resolveStuckRedirectAction(
                elapsedMs = 1_800L,
                reloadsAttempted = 2
            )
        )
    }

    @Test
    fun `muse otp loop advances immediately to 2FA when already on accountscenter meta com`() {
        assertTrue(
            com.example.automation.WebViewAutomationEngine.shouldAdvanceOutOfMuseOtpToAccountsCenter(
                url = "https://accountscenter.meta.com/password_and_security/two_factor",
                otpSubmitted = true,
                otpCompleted = false,
                waitlistHandled = false,
                accountsCenter2FaUiVisible = false
            )
        )
        assertTrue(
            com.example.automation.WebViewAutomationEngine.shouldAdvanceOutOfMuseOtpToAccountsCenter(
                url = "https://accountscenter.meta.com/password_and_security/two_factor",
                otpSubmitted = false,
                otpCompleted = false,
                waitlistHandled = false,
                accountsCenter2FaUiVisible = true
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.shouldAdvanceOutOfMuseOtpToAccountsCenter(
                url = "https://www.meta.ai/",
                otpSubmitted = true,
                otpCompleted = true,
                waitlistHandled = true,
                accountsCenter2FaUiVisible = true
            )
        )
    }

    @Test
    fun `waitlist redirect readiness and stuck waterfall loop escape trigger cleanly`() {
        assertTrue(
            com.example.automation.WebViewAutomationEngine.isImmediateWaitlistRedirectReady(
                url = "https://muse.ai/access",
                lowerBody = "join the waitlist for muse muse isn't available in your country or region yet join waitlist"
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.isImmediateWaitlistRedirectReady(
                url = "https://auth.meta.com/?waterfall_id=123",
                lowerBody = "redirecting..."
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.isImmediateWaitlistRedirectReady(
                url = "about:blank",
                lowerBody = "join waitlist"
            )
        )

        assertFalse(com.example.automation.WebViewAutomationEngine.shouldEscapeStuckWaterfallLoop(0))
        assertFalse(com.example.automation.WebViewAutomationEngine.shouldEscapeStuckWaterfallLoop(1))
        assertTrue(com.example.automation.WebViewAutomationEngine.shouldEscapeStuckWaterfallLoop(2))
        assertTrue(com.example.automation.WebViewAutomationEngine.shouldEscapeStuckWaterfallLoop(3))
    }

    @Test
    fun `captcha navigation lock blocks back and stray redirects until captcha is solved`() {
        assertTrue(
            com.example.automation.WebViewAutomationEngine.shouldActivateCaptchaNavigationLock(
                step = com.example.model.AutomationStep.MANUAL_CAPTCHA,
                isCaptchaActive = false,
                isConfirmHumanVisible = false,
                isExtensionChallengeVisible = false
            )
        )
        assertTrue(
            com.example.automation.WebViewAutomationEngine.shouldActivateCaptchaNavigationLock(
                step = com.example.model.AutomationStep.MUSE_OTP_REDIRECT,
                isCaptchaActive = true,
                isConfirmHumanVisible = false,
                isExtensionChallengeVisible = false
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.shouldActivateCaptchaNavigationLock(
                step = com.example.model.AutomationStep.JOIN_WAITLIST_CHECK,
                isCaptchaActive = false,
                isConfirmHumanVisible = false,
                isExtensionChallengeVisible = false
            )
        )

        val lockedUrl = "https://auth.meta.com/checkpoint/?id=999"
        // Stray redirects to meta.ai, muse.ai, about:blank, or waterfall must be BLOCKED while locked
        assertTrue(
            com.example.automation.WebViewAutomationEngine.shouldBlockNavigationUnderCaptchaLock(
                lockActive = true,
                targetUrl = "https://www.meta.ai/",
                lockedPageUrl = lockedUrl,
                captchaSolved = false
            )
        )
        assertTrue(
            com.example.automation.WebViewAutomationEngine.shouldBlockNavigationUnderCaptchaLock(
                lockActive = true,
                targetUrl = "https://muse.ai/access",
                lockedPageUrl = lockedUrl,
                captchaSolved = false
            )
        )
        assertTrue(
            com.example.automation.WebViewAutomationEngine.shouldBlockNavigationUnderCaptchaLock(
                lockActive = true,
                targetUrl = "https://auth.meta.com/?waterfall_id=abc",
                lockedPageUrl = lockedUrl,
                captchaSolved = false
            )
        )
        assertTrue(
            com.example.automation.WebViewAutomationEngine.shouldBlockNavigationUnderCaptchaLock(
                lockActive = true,
                targetUrl = "about:blank",
                lockedPageUrl = lockedUrl,
                captchaSolved = false
            )
        )

        // Captcha provider infra frames must remain ALLOWED while locked
        assertFalse(
            com.example.automation.WebViewAutomationEngine.shouldBlockNavigationUnderCaptchaLock(
                lockActive = true,
                targetUrl = "https://www.google.com/recaptcha/enterprise/bframe?k=123",
                lockedPageUrl = lockedUrl,
                captchaSolved = false
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.shouldBlockNavigationUnderCaptchaLock(
                lockActive = true,
                targetUrl = "https://challenges.cloudflare.com/cdn-cgi/challenge-platform",
                lockedPageUrl = lockedUrl,
                captchaSolved = false
            )
        )

        // Once captchaSolved = true or lockActive = false, forward navigation is unlocked
        assertFalse(
            com.example.automation.WebViewAutomationEngine.shouldBlockNavigationUnderCaptchaLock(
                lockActive = true,
                targetUrl = "https://muse.ai/access",
                lockedPageUrl = lockedUrl,
                captchaSolved = true
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.shouldBlockNavigationUnderCaptchaLock(
                lockActive = false,
                targetUrl = "https://www.meta.ai/",
                lockedPageUrl = lockedUrl,
                captchaSolved = false
            )
        )
    }

    @Test
    fun `fast tab pool profile preserves ram ordering and strict 4 tab thread names`() = runBlocking {
        val low = TabThreadPool.classifyRamProfile(3_000L * 1024L * 1024L)
        val mid = TabThreadPool.classifyRamProfile(6_000L * 1024L * 1024L)
        val high = TabThreadPool.classifyRamProfile(10_000L * 1024L * 1024L)

        val quadHigh = TabThreadPool.computeDynamicDelay(100L, high, activeTabCount = 4, lastNavMs = 500L)
        val quadLow = TabThreadPool.computeDynamicDelay(100L, low, activeTabCount = 4, lastNavMs = 4_500L)
        assertTrue("High RAM 4-tab delay should stay crisp (<=110ms), got $quadHigh", quadHigh <= 110L)
        assertTrue("Quad low RAM delay must stay bounded (<=150ms), got $quadLow", quadLow <= 150L)
        assertTrue("Low RAM multiplier > Mid RAM > High RAM", low.delayMultiplier > mid.delayMultiplier && mid.delayMultiplier > high.delayMultiplier)

        val pool = TabThreadPool(4)
        try {
            val threadNames = (0 until 4).map { idx ->
                kotlinx.coroutines.withContext(pool.dispatcherForTab(idx)) {
                    Thread.currentThread().name
                }
            }
            assertEquals(4, threadNames.toSet().size)
            threadNames.forEachIndexed { idx, name ->
                assertTrue("Expected AutoTask-TabPool-${idx + 1}, got $name", name.contains("AutoTask-TabPool-${idx + 1}"))
            }
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun `state detector classifies confirmation captcha waitlist loading and black screen signals`() {
        val confirmFlow = WebViewStateDetector.classifyAutomationFlowState(
            url = "https://accountscenter.meta.com/password_and_security/two_factor",
            lowerBody = "your two-factor authentication has been set up done",
            hasOtpInput = false
        )
        assertEquals(AutomationFlowState.ACCOUNTS_CENTER_CONFIRMATION, confirmFlow)
        assertEquals(
            PageStateSignal.CONFIRMATION_PAGE,
            WebViewStateDetector.classifyPageStateSignal(WebViewHealthState.Ready, confirmFlow, isConfirmationPage = true)
        )

        val mailDeletedFlow = WebViewStateDetector.classifyAutomationFlowState(
            url = "https://accountscenter.meta.com/youraccount/contact_points/",
            lowerBody = "email address deleted close",
            hasOtpInput = false
        )
        assertEquals(AutomationFlowState.ACCOUNTS_CENTER_CONFIRMATION, mailDeletedFlow)

        val captchaFlow = WebViewStateDetector.classifyAutomationFlowState(
            url = "https://auth.meta.com/checkpoint/",
            lowerBody = "confirm that you're human select all images with buses",
            hasCaptchaChallenge = true
        )
        assertEquals(
            PageStateSignal.CAPTCHA_ACTIVE,
            WebViewStateDetector.classifyPageStateSignal(WebViewHealthState.Ready, captchaFlow)
        )

        val waitlistFlow = WebViewStateDetector.classifyAutomationFlowState(
            url = "https://muse.ai/access",
            lowerBody = "join the waitlist for muse join waitlist"
        )
        assertEquals(
            PageStateSignal.WAITLIST_READY,
            WebViewStateDetector.classifyPageStateSignal(WebViewHealthState.Ready, waitlistFlow)
        )

        assertEquals(
            PageStateSignal.LOADING,
            WebViewStateDetector.classifyPageStateSignal(
                WebViewHealthState.Loading("Hydrating", 40),
                AutomationFlowState.UNKNOWN
            )
        )
        assertEquals(
            PageStateSignal.BLACK_SCREEN,
            WebViewStateDetector.classifyPageStateSignal(
                WebViewHealthState.BlackScreen("Blank", "https://muse.ai/"),
                AutomationFlowState.UNKNOWN
            )
        )
    }

    @Test
    fun `muse log into muse card and strict base32 secret extraction behave accurately`() {
        assertTrue(
            com.example.automation.WebViewAutomationEngine.isMuseMetaSignUpCardSnapshot(
                url = "https://muse.ai/",
                lowerBody = "muse log into muse jack turner s******y@m****.site log in use another account",
                visibleButtonTexts = listOf("Log in", "Use another account")
            )
        )
        assertTrue(com.example.automation.WebViewAutomationEngine.isExactMuseSignUpButtonLabel("Log in"))
        assertTrue(com.example.automation.WebViewAutomationEngine.isExactMuseSignUpButtonLabel("Login"))
        assertTrue(com.example.automation.WebViewAutomationEngine.isExactMuseSignUpButtonLabel("Sign up"))
        assertFalse(com.example.automation.WebViewAutomationEngine.isExactMuseSignUpButtonLabel("Use another account"))

        assertEquals(
            "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP",
            com.example.automation.WebViewAutomationEngine.extractStrictBase32SecretCandidate(
                "Copy key\nJBSW Y3DP EHPK 3PXP JBSW Y3DP EHPK 3PXP\nNext"
            )
        )
        assertEquals(
            "MFRGGZDFMZTWQ2LK",
            com.example.automation.WebViewAutomationEngine.extractStrictBase32SecretCandidate(
                "otpauth://totp/Meta:test@example.com?secret=MFRGGZDFMZTWQ2LK&issuer=Meta"
            )
        )
        assertNull(
            com.example.automation.WebViewAutomationEngine.extractStrictBase32SecretCandidate(
                "Set up extra protection for your Meta Account or Connect device RS OJANTHA"
            )
        )
        assertNull(
            com.example.automation.WebViewAutomationEngine.extractStrictBase32SecretCandidate(
                "This code isn't right. Please try again."
            )
        )
    }

    @Test
    fun `double logout cycle cap allows max two cycles and stops on third`() {
        assertEquals(2, com.example.automation.WebViewAutomationEngine.MAX_LOGOUT_RELOGIN_CYCLES)
        assertTrue(com.example.automation.WebViewAutomationEngine.canAttemptDoubleLogoutCycle(0))
        assertTrue(com.example.automation.WebViewAutomationEngine.canAttemptDoubleLogoutCycle(1))
        assertFalse(com.example.automation.WebViewAutomationEngine.canAttemptDoubleLogoutCycle(2))
        assertFalse(com.example.automation.WebViewAutomationEngine.canAttemptDoubleLogoutCycle(3))
    }

    @Test
    fun `accidental phone delete guard detects phone screens while allowing email delete screens`() {
        assertTrue(
            com.example.automation.WebViewAutomationEngine.isAccidentalPhoneDeleteScreen(
                lowerBody = "manage mobile number +1 705-555-1234 confirmed delete number",
                targetEmail = "user@example.com",
                excludePhone = "+17055551234"
            )
        )
        assertTrue(
            com.example.automation.WebViewAutomationEngine.isAccidentalPhoneDeleteScreen(
                lowerBody = "change who can see this number (705) 555-1234 confirmed",
                targetEmail = "user@example.com",
                excludePhone = "(705) 555-1234"
            )
        )
        assertFalse(
            com.example.automation.WebViewAutomationEngine.isAccidentalPhoneDeleteScreen(
                lowerBody = "delete email address user@example.com confirm",
                targetEmail = "user@example.com",
                excludePhone = "+17055551234"
            )
        )
    }

    @Test
    fun `smart dom engine enforces instant scrolling center inline and fuzzy token matching`() {
        val runtimeJs = com.example.automation.SmartDomEngine.ENSURE_RUNTIME_JS
        assertTrue(runtimeJs.contains("behavior: 'instant'"))
        assertTrue(runtimeJs.contains("inline: 'center'"))
        assertTrue(runtimeJs.contains("var stripPunct"))
        assertFalse(runtimeJs.contains("behavior: 'smooth'"))

        val clickJs = com.example.automation.SmartDomEngine.buildClickElementJs(
            targets = listOf("Continue", "Log out")
        )
        assertTrue(clickJs.contains("scrollIntoSafeZone"))
        assertTrue(clickJs.contains("findCandidate"))
    }
}



