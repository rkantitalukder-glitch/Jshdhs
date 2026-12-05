package com.example.security

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import java.security.MessageDigest
import java.util.Locale

/**
 * Generates one permanent, deterministic per-device HWID by SHA-256 hashing
 * Settings.Secure.ANDROID_ID together with stable Build hardware properties,
 * formatted cleanly as uppercase grouped code (e.g. D0A4-F74E-BA10-7CB7-4924).
 */
object DeviceHwidProvider {

    data class DeviceFingerprintInputs(
        val androidId: String,
        val board: String,
        val brand: String,
        val device: String,
        val hardware: String,
        val manufacturer: String,
        val model: String,
        val product: String
    )

    fun computeDeterministicHwid(inputs: DeviceFingerprintInputs): String {
        val canonicalPayload = listOf(
            inputs.androidId.trim().lowercase(Locale.US).ifBlank { "unknown-android-id" },
            inputs.board.trim(),
            inputs.brand.trim(),
            inputs.device.trim(),
            inputs.hardware.trim(),
            inputs.manufacturer.trim(),
            inputs.model.trim(),
            inputs.product.trim()
        ).joinToString(separator = "|")

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonicalPayload.toByteArray(Charsets.UTF_8))

        val hexUpper = buildString(digest.size * 2) {
            for (b in digest) {
                append(((b.toInt() ushr 4) and 0x0F).toString(16))
                append((b.toInt() and 0x0F).toString(16))
            }
        }.uppercase(Locale.US)

        // 20 uppercase hex characters split into 5 groups of 4 (XXXX-XXXX-XXXX-XXXX-XXXX)
        return hexUpper.take(20).chunked(4).joinToString("-")
    }

    @SuppressLint("HardwareIds")
    fun computeFromSystem(context: Context): String {
        val appCtx = context.applicationContext
        val androidId = runCatching {
            Settings.Secure.getString(appCtx.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull().orEmpty()

        return computeDeterministicHwid(
            DeviceFingerprintInputs(
                androidId = androidId,
                board = Build.BOARD.orEmpty(),
                brand = Build.BRAND.orEmpty(),
                device = Build.DEVICE.orEmpty(),
                hardware = Build.HARDWARE.orEmpty(),
                manufacturer = Build.MANUFACTURER.orEmpty(),
                model = Build.MODEL.orEmpty(),
                product = Build.PRODUCT.orEmpty()
            )
        )
    }

    fun isFormattedHwid(value: String): Boolean {
        val trimmed = value.trim().uppercase(Locale.US)
        return Regex("^[0-9A-F]{4}(-[0-9A-F]{4}){4}$").matches(trimmed)
    }

    suspend fun resolveOrCache(
        context: Context,
        readCached: suspend () -> String,
        writeCached: suspend (String) -> Unit
    ): String {
        val existing = readCached().trim().uppercase(Locale.US)
        if (isFormattedHwid(existing)) {
            return existing
        }
        val computed = computeFromSystem(context)
        writeCached(computed)
        return computed
    }
}
