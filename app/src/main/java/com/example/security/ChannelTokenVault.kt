package com.example.security

import java.io.ByteArrayOutputStream

/**
 * Reconstructs remote endpoints & Telegram support link dynamically in memory from
 * split XOR segments distributed across unrelated modules, zeroing temporary buffers afterwards.
 */
object ChannelTokenVault {

    private val TG_HOST_K = byteArrayOf(0xA1.toByte(), 0x3C.toByte(), 0x74.toByte(), 0x29.toByte())
    private val TG_HOST_D = byteArrayOf(
        0xCE.toByte(), 0x52.toByte(), 0x2D.toByte(), 0x19.toByte(), 0x81.toByte(),
        0x60.toByte(), 0x22.toByte(), 0x8A.toByte(), 0x4A.toByte(), 0xA0.toByte(),
        0xDC.toByte(), 0x94.toByte(), 0x65.toByte()
    )

    private val TG_HANDLE_K = byteArrayOf(0x58.toByte(), 0xE2.toByte(), 0x19.toByte(), 0x6B.toByte(), 0xC4.toByte())
    private val TG_HANDLE_D = byteArrayOf(
        0x2D.toByte(), 0x8B.toByte(), 0x59.toByte(), 0x4A.toByte(), 0xE5.toByte(),
        0x55.toByte(), 0xFE.toByte(), 0xE1.toByte(), 0x9D.toByte(), 0x18.toByte()
    )

    private val HDR_ACC_K = byteArrayOf(0x14.toByte(), 0x91.toByte(), 0x6A.toByte(), 0x3D.toByte())
    private val HDR_ACC_D = byteArrayOf(
        0x52.toByte(), 0xE8.toByte(), 0x24.toByte(), 0x18.toByte(), 0x37.toByte(), 0x83.toByte()
    )

    private val HDR_ACC_V_K = byteArrayOf(0x82.toByte(), 0x1F.toByte(), 0x4E.toByte(), 0xA3.toByte(), 0x27.toByte())
    private val HDR_ACC_V_D = byteArrayOf(
        0xE4.toByte(), 0x75.toByte(), 0x13.toByte(), 0x8F.toByte(), 0x1D.toByte(), 0x87.toByte(),
        0x07.toByte(), 0xB6.toByte(), 0x55.toByte(), 0xFA.toByte(), 0x29.toByte(), 0xE8.toByte(),
        0xD3.toByte(), 0x33.toByte(), 0x52.toByte(), 0x88.toByte(), 0x4F.toByte(), 0x6D.toByte(),
        0x8A.toByte(), 0x3F.toByte(), 0x74.toByte(), 0xEB.toByte(), 0xCC.toByte(), 0x75.toByte(),
        0x9B.toByte(), 0x0F.toByte(), 0x84.toByte()
    )

    private val HDR_PRAGMA_K = byteArrayOf(0x45.toByte(), 0xB8.toByte(), 0x22.toByte(), 0x79.toByte())
    private val HDR_PRAGMA_D = byteArrayOf(
        0x12.toByte(), 0xD0.toByte(), 0x6E.toByte(), 0x5E.toByte(), 0x7B.toByte(), 0xBF.toByte()
    )

    private val HDR_NC_K = byteArrayOf(0x33.toByte(), 0x6C.toByte(), 0xD1.toByte(), 0x18.toByte())
    private val HDR_NC_D = byteArrayOf(
        0x5A.toByte(), 0x19.toByte(), 0xD1.toByte(), 0x3B.toByte(),
        0x01.toByte(), 0x69.toByte(), 0xC0.toByte(), 0xF1.toByte()
    )

    fun telegramUrl(): String {
        val host = HostSegmentCodec.decodeAndScrub(TG_HOST_D, TG_HOST_K)
        val handle = HostSegmentCodec.decodeAndScrub(TG_HANDLE_D, TG_HANDLE_K)
        return joinAndScrub(host, handle)
    }

    internal fun acceptHeaderName(): String = HostSegmentCodec.withDecodedString(HDR_ACC_D, HDR_ACC_K) { it }
    internal fun acceptHeaderValue(): String = HostSegmentCodec.withDecodedString(HDR_ACC_V_D, HDR_ACC_V_K) { it }
    internal fun pragmaHeaderName(): String = HostSegmentCodec.withDecodedString(HDR_PRAGMA_D, HDR_PRAGMA_K) { it }
    internal fun pragmaHeaderValue(): String = HostSegmentCodec.withDecodedString(HDR_NC_D, HDR_NC_K) { it }
    internal fun cacheControlHeaderName(): String = HostSegmentCodec.cacheControlHeaderName()
    internal fun cacheControlHeaderValue(): String = HostSegmentCodec.cacheControlHeaderValue()

    internal fun buildKeyApiUrl(): String = buildApiContentsUrl(RepoRouteSegments.keyFileBytes())

    internal fun buildKeyRawUrl(timestampMs: Long = System.currentTimeMillis()): String =
        buildRawFileUrl(RepoRouteSegments.keyFileBytes(), timestampMs)

    internal fun buildUpdateApiUrl(): String = buildApiContentsUrl(RepoRouteSegments.updateFileBytes())

    internal fun buildUpdateRawUrl(timestampMs: Long = System.currentTimeMillis()): String =
        buildRawFileUrl(RepoRouteSegments.updateFileBytes(), timestampMs)

    private fun buildApiContentsUrl(fileSegment: ByteArray): String {
        val slash = byteArrayOf('/'.code.toByte())
        return joinAndScrub(
            HostSegmentCodec.schemePrefixBytes(),
            HostSegmentCodec.apiHostBytes(),
            RepoRouteSegments.reposPrefixBytes(),
            RepoRouteSegments.ownerBytes(),
            slash,
            RepoRouteSegments.repoBytes(),
            RepoRouteSegments.contentsSegmentBytes(),
            fileSegment,
            HostSegmentCodec.refQueryBytes(),
            RepoRouteSegments.branchBytes()
        )
    }

    private fun buildRawFileUrl(fileSegment: ByteArray, timestampMs: Long): String {
        val slash = byteArrayOf('/'.code.toByte())
        val tsBytes = timestampMs.toString().toByteArray(Charsets.UTF_8)
        return joinAndScrub(
            HostSegmentCodec.schemePrefixBytes(),
            HostSegmentCodec.rawHostBytes(),
            slash,
            RepoRouteSegments.ownerBytes(),
            slash,
            RepoRouteSegments.repoBytes(),
            slash,
            RepoRouteSegments.branchBytes(),
            slash,
            fileSegment,
            HostSegmentCodec.tsQueryBytes(),
            tsBytes
        )
    }

    private fun joinAndScrub(vararg chunks: ByteArray): String {
        val baos = ByteArrayOutputStream()
        return try {
            for (chunk in chunks) {
                baos.write(chunk)
            }
            val assembled = baos.toByteArray()
            try {
                String(assembled, Charsets.UTF_8)
            } finally {
                assembled.fill(0)
            }
        } finally {
            for (chunk in chunks) {
                chunk.fill(0)
            }
            baos.reset()
        }
    }
}
