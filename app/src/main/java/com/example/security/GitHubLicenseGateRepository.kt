package com.example.security

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ForceUpdateConfig(
    val updateEnabled: Boolean,
    val version: String,
    val title: String,
    val message: String,
    val telegramChannelUrl: String,
    val forceJoinTelegram: Boolean,
    val updatedAt: String = ""
)

sealed interface AccessGateState {
    val hwid: String

    data class Checking(override val hwid: String) : AccessGateState

    data class ForceUpdate(
        val config: ForceUpdateConfig,
        override val hwid: String
    ) : AccessGateState

    data class IntegrityBlocked(
        override val hwid: String,
        val reason: String
    ) : AccessGateState

    data class Locked(
        override val hwid: String,
        val reason: String,
        val isNetworkError: Boolean = false
    ) : AccessGateState

    data class Unlocked(override val hwid: String) : AccessGateState
}

/**
 * Live fail-closed HWID license & force-update verifier.
 * Never persists any local approval flag; queries live endpoints with no-cache directives.
 */
open class GitHubLicenseGateRepository(
    private val httpClient: OkHttpClient = defaultClient(),
    private val integrityGuard: RuntimeIntegrityGuard? = null
) {

    open suspend fun evaluateAccess(hwid: String): AccessGateState = withContext(Dispatchers.IO) {
        val cleanHwid = hwid.trim().uppercase(Locale.US)

        // 1. Runtime integrity & anti-tamper gate before any network unlock
        integrityGuard?.verify()?.let { result ->
            if (result is IntegrityResult.Tampered) {
                return@withContext AccessGateState.IntegrityBlocked(
                    hwid = cleanHwid,
                    reason = result.reason
                )
            }
        }

        // 2. Unskippable Force Update check
        val updateOutcome = checkForceUpdate()
        if (updateOutcome is UpdateCheckOutcome.UpdateRequired) {
            return@withContext AccessGateState.ForceUpdate(
                config = updateOutcome.config,
                hwid = cleanHwid
            )
        }
        if (updateOutcome is UpdateCheckOutcome.Error) {
            return@withContext AccessGateState.Locked(
                hwid = cleanHwid,
                reason = updateOutcome.reason,
                isNetworkError = true
            )
        }

        // 3. Live HWID line-by-line check against remote authorization list
        if (cleanHwid.isBlank()) {
            return@withContext AccessGateState.Locked(
                hwid = cleanHwid,
                reason = "Unable to derive a permanent Device ID.",
                isNetworkError = false
            )
        }

        when (val keyOutcome = checkHwidAuthorized(cleanHwid)) {
            HwidCheckOutcome.Authorized -> AccessGateState.Unlocked(cleanHwid)
            is HwidCheckOutcome.NotFound -> AccessGateState.Locked(
                hwid = cleanHwid,
                reason = "This device is not activated in the authorized HWID list.",
                isNetworkError = false
            )
            is HwidCheckOutcome.Error -> AccessGateState.Locked(
                hwid = cleanHwid,
                reason = keyOutcome.reason,
                isNetworkError = true
            )
        }
    }

    internal sealed class UpdateCheckOutcome {
        data object NoUpdate : UpdateCheckOutcome()
        data class UpdateRequired(val config: ForceUpdateConfig) : UpdateCheckOutcome()
        data class Error(val reason: String) : UpdateCheckOutcome()
    }

    internal sealed class HwidCheckOutcome {
        data object Authorized : HwidCheckOutcome()
        data object NotFound : HwidCheckOutcome()
        data class Error(val reason: String) : HwidCheckOutcome()
    }

    internal open fun checkForceUpdate(): UpdateCheckOutcome {
        val apiUrl = ChannelTokenVault.buildUpdateApiUrl()
        val rawUrl = ChannelTokenVault.buildUpdateRawUrl(System.currentTimeMillis())

        val apiResult = executeNoCacheGet(apiUrl, isApiCall = true)
        val payloadText = when (apiResult) {
            is FetchOutcome.Success -> decodeContentsApiOrPlain(apiResult.body)
            FetchOutcome.NotFound -> return UpdateCheckOutcome.NoUpdate
            is FetchOutcome.Failure -> {
                when (val rawResult = executeNoCacheGet(rawUrl, isApiCall = false)) {
                    is FetchOutcome.Success -> rawResult.body
                    FetchOutcome.NotFound -> return UpdateCheckOutcome.NoUpdate
                    is FetchOutcome.Failure -> return UpdateCheckOutcome.Error(rawResult.reason)
                }
            }
        } ?: return UpdateCheckOutcome.Error("Invalid update payload format.")

        val parsed = parseForceUpdateJson(payloadText)
            ?: return UpdateCheckOutcome.Error("Malformed update configuration payload.")

        return if (parsed.updateEnabled) {
            UpdateCheckOutcome.UpdateRequired(parsed)
        } else {
            UpdateCheckOutcome.NoUpdate
        }
    }

    internal open fun checkHwidAuthorized(cleanHwid: String): HwidCheckOutcome {
        val apiUrl = ChannelTokenVault.buildKeyApiUrl()
        val rawUrl = ChannelTokenVault.buildKeyRawUrl(System.currentTimeMillis())

        val apiResult = executeNoCacheGet(apiUrl, isApiCall = true)
        val rawKeyFile = when (apiResult) {
            is FetchOutcome.Success -> decodeContentsApiOrPlain(apiResult.body)
            FetchOutcome.NotFound,
            is FetchOutcome.Failure -> {
                when (val rawResult = executeNoCacheGet(rawUrl, isApiCall = false)) {
                    is FetchOutcome.Success -> rawResult.body
                    FetchOutcome.NotFound -> return HwidCheckOutcome.NotFound
                    is FetchOutcome.Failure -> return HwidCheckOutcome.Error(rawResult.reason)
                }
            }
        } ?: return HwidCheckOutcome.Error("Unable to decode live HWID list.")

        val matched = rawKeyFile
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .any { it.equals(cleanHwid, ignoreCase = true) }

        return if (matched) HwidCheckOutcome.Authorized else HwidCheckOutcome.NotFound
    }

    private sealed class FetchOutcome {
        data class Success(val body: String) : FetchOutcome()
        data object NotFound : FetchOutcome()
        data class Failure(val reason: String) : FetchOutcome()
    }

    private fun executeNoCacheGet(url: String, isApiCall: Boolean): FetchOutcome {
        return try {
            val builder = Request.Builder()
                .url(url)
                .get()
                .cacheControl(CacheControl.FORCE_NETWORK)
                .header(ChannelTokenVault.cacheControlHeaderName(), ChannelTokenVault.cacheControlHeaderValue())
                .header(ChannelTokenVault.pragmaHeaderName(), ChannelTokenVault.pragmaHeaderValue())

            if (isApiCall) {
                builder.header(ChannelTokenVault.acceptHeaderName(), ChannelTokenVault.acceptHeaderValue())
            }

            httpClient.newCall(builder.build()).execute().use { resp ->
                val code = resp.code
                val body = resp.body?.string().orEmpty()
                when {
                    code == 200 -> FetchOutcome.Success(body)
                    code == 404 -> FetchOutcome.NotFound
                    else -> FetchOutcome.Failure("Server verification returned HTTP $code.")
                }
            }
        } catch (_: IOException) {
            FetchOutcome.Failure("Internet connection required for live license verification.")
        } catch (t: Throwable) {
            FetchOutcome.Failure(t.localizedMessage ?: "Live verification failed.")
        }
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .cache(null)
            .build()

        internal fun decodeContentsApiOrPlain(rawBody: String): String? {
            val trimmed = rawBody.trim()
            if (trimmed.startsWith("{")) {
                val obj = runCatching { JSONObject(trimmed) }.getOrNull()
                if (obj != null && obj.has("content") && obj.optString("encoding").equals("base64", ignoreCase = true)) {
                    val encoded = obj.optString("content").replace("\n", "").replace("\r", "")
                    return runCatching {
                        val decoded = Base64.decode(encoded, Base64.DEFAULT)
                        try {
                            String(decoded, Charsets.UTF_8)
                        } finally {
                            decoded.fill(0)
                        }
                    }.getOrNull()
                }
            }
            return rawBody
        }

        internal fun parseForceUpdateJson(jsonText: String): ForceUpdateConfig? {
            return runCatching {
                val obj = JSONObject(jsonText.trim())
                val enabled = obj.optBoolean("updateEnabled", false)
                val fallbackChannel = ChannelTokenVault.telegramUrl()
                val rawChannel = obj.optString("telegramChannelUrl", "").trim()
                val safeChannel = if (rawChannel.startsWith("https://") || rawChannel.startsWith("http://")) {
                    rawChannel
                } else {
                    fallbackChannel
                }
                ForceUpdateConfig(
                    updateEnabled = enabled,
                    version = obj.optString("version", "").trim().ifBlank { "Latest" },
                    title = obj.optString("title", "").trim().ifBlank { "Update Required" },
                    message = obj.optString("message", "").trim()
                        .ifBlank { "A mandatory update has been published. Please join the official Telegram channel to continue." },
                    telegramChannelUrl = safeChannel,
                    forceJoinTelegram = obj.optBoolean("forceJoinTelegram", true),
                    updatedAt = obj.optString("updatedAt", "").trim()
                )
            }.getOrNull()
        }
    }
}
