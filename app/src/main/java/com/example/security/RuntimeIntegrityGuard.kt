package com.example.security

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Debug
import com.example.BuildConfig
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.Locale

sealed class IntegrityResult {
    data object Passed : IntegrityResult()
    data class Tampered(val reason: String) : IntegrityResult()
}

interface IntegrityEnvironment {
    fun isDebuggerAttached(): Boolean
    fun isDebuggableBuildFlagPresent(): Boolean
    fun detectHookingFramework(): String?
    fun currentSigningCertSha256List(): List<String>
    fun allowBuildDebugMode(): Boolean
}

class AndroidIntegrityEnvironment(
    private val context: Context
) : IntegrityEnvironment {

    private val appContext = context.applicationContext

    override fun isDebuggerAttached(): Boolean {
        return Debug.isDebuggerConnected() || Debug.waitingForDebugger()
    }

    override fun isDebuggableBuildFlagPresent(): Boolean {
        val flags = appContext.applicationInfo?.flags ?: 0
        return (flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    override fun detectHookingFramework(): String? {
        // 1. Check runtime classes & stacktrace for Xposed / LSPosed
        val suspiciousClasses = listOf(
            "de.robv.android.xposed.XposedBridge",
            "de.robv.android.xposed.XposedHelpers"
        )
        for (cls in suspiciousClasses) {
            if (runCatching { Class.forName(cls) }.isSuccess) {
                return "Instrumentation framework detected ($cls)"
            }
        }
        val stackHits = Throwable().stackTrace.any { frame ->
            val name = frame.className.lowercase(Locale.US)
            name.contains("xposed") || name.contains("edxp") || name.contains("lsposed")
        }
        if (stackHits) {
            return "Instrumentation hook detected in call stack"
        }

        // 2. Check /proc/self/maps for Frida / Xposed / Substrate artifacts
        val mapsHit = runCatching {
            val mapsFile = File("/proc/self/maps")
            if (!mapsFile.canRead()) null
            else mapsFile.bufferedReader().useLines { lines ->
                lines.firstOrNull { line ->
                    val lower = line.lowercase(Locale.US)
                    lower.contains("frida") ||
                        lower.contains("xposed") ||
                        lower.contains("substrate") ||
                        lower.contains("lsposed")
                }
            }
        }.getOrNull()
        if (mapsHit != null) {
            return "Suspicious native injection mapped in process"
        }

        // 3. Probe common Frida server local ports with short timeout
        for (port in intArrayOf(27042, 27043)) {
            val open = runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", port), 60)
                    true
                }
            }.getOrDefault(false)
            if (open) {
                return "Local instrumentation daemon detected on port $port"
            }
        }
        return null
    }

    @Suppress("DEPRECATION")
    override fun currentSigningCertSha256List(): List<String> {
        return runCatching {
            val pm = appContext.packageManager
            val pkg = appContext.packageName
            val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
                val signingInfo = info.signingInfo ?: return@runCatching emptyList()
                buildList {
                    signingInfo.apkContentsSigners?.let { addAll(it) }
                    if (!signingInfo.hasMultipleSigners()) {
                        signingInfo.signingCertificateHistory?.let { addAll(it) }
                    }
                }
            } else {
                val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
                info.signatures.orEmpty().toList()
            }

            signatures.map { sig ->
                val digest = MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                digest.joinToString("") { "%02x".format(it) }.lowercase(Locale.US)
            }.distinct()
        }.getOrDefault(emptyList())
    }

    override fun allowBuildDebugMode(): Boolean = BuildConfig.DEBUG
}

/**
 * Multi-signal pre-unlock integrity & anti-tamper guard.
 * Fails closed if debugger, hooking framework, or repackaged APK signature is detected.
 */
class RuntimeIntegrityGuard(
    private val env: IntegrityEnvironment,
    private val expectedCertProvider: () -> String = { BuildCertDigest.expectedSha256() }
) {
    constructor(context: Context) : this(AndroidIntegrityEnvironment(context))

    fun verify(): IntegrityResult {
        if (env.isDebuggerAttached()) {
            return IntegrityResult.Tampered("Security violation: active debugger attached.")
        }
        if (!env.allowBuildDebugMode() && env.isDebuggableBuildFlagPresent()) {
            return IntegrityResult.Tampered("Security violation: debuggable manifest flag detected.")
        }
        env.detectHookingFramework()?.let { hookReason ->
            return IntegrityResult.Tampered("Security violation: $hookReason.")
        }

        val expected = expectedCertProvider().trim().lowercase(Locale.US)
        if (expected.length != 64) {
            return IntegrityResult.Tampered("Security violation: invalid expected signature digest.")
        }
        val actualList = env.currentSigningCertSha256List()
        if (actualList.isEmpty()) {
            return IntegrityResult.Tampered("Security violation: APK signing certificate missing.")
        }

        val expectedBytes = expected.toByteArray(Charsets.UTF_8)
        val matched = actualList.any { actual ->
            val actualBytes = actual.trim().lowercase(Locale.US).toByteArray(Charsets.UTF_8)
            MessageDigest.isEqual(actualBytes, expectedBytes)
        }
        if (!matched) {
            return IntegrityResult.Tampered("Security violation: modified or repackaged APK signature.")
        }

        return IntegrityResult.Passed
    }
}
