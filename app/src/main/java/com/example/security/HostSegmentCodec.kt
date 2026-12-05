package com.example.security

/**
 * Stores XOR-encoded scheme, hostnames, cache header directives, query fragments, and APK digest.
 * Temporary byte buffers are explicitly scrubbed after reconstruction.
 */
internal object HostSegmentCodec {

    private val PROTO_K = byteArrayOf(0x5A.toByte(), 0x33.toByte(), 0xC1.toByte(), 0x17.toByte())
    private val PROTO_D = byteArrayOf(
        0x35.toByte(), 0x5D.toByte(), 0x98.toByte(), 0x27.toByte(),
        0x7A.toByte(), 0x6F.toByte(), 0x97.toByte(), 0xB4.toByte()
    )

    private val H_API_K = byteArrayOf(0x71.toByte(), 0x2B.toByte(), 0x94.toByte(), 0x4E.toByte(), 0x1D.toByte())
    private val H_API_D = byteArrayOf(
        0x17.toByte(), 0x41.toByte(), 0xD0.toByte(), 0x20.toByte(), 0x29.toByte(),
        0x7E.toByte(), 0x26.toByte(), 0x70.toByte(), 0xA4.toByte(), 0xCD.toByte(),
        0x9A.toByte(), 0x90.toByte(), 0x10.toByte(), 0xDD.toByte()
    )

    private val H_RAW_K = byteArrayOf(0x39.toByte(), 0xA4.toByte(), 0x62.toByte(), 0x8F.toByte(), 0x11.toByte())
    private val H_RAW_D = byteArrayOf(
        0x4C.toByte(), 0xDF.toByte(), 0x38.toByte(), 0xE1.toByte(), 0x25.toByte(),
        0x36.toByte(), 0xA9.toByte(), 0x86.toByte(), 0x65.toByte(), 0xC1.toByte(),
        0x89.toByte(), 0x0F.toByte(), 0xEC.toByte(), 0x03.toByte(), 0x63.toByte(),
        0x72.toByte(), 0xFD.toByte(), 0x5C.toByte(), 0xB7.toByte(), 0x0F.toByte(),
        0xCE.toByte(), 0x1C.toByte(), 0xA8.toByte(), 0x5C.toByte(), 0xB3.toByte()
    )

    private val Q_REF_K = byteArrayOf(0x24.toByte(), 0x81.toByte(), 0x5E.toByte())
    private val Q_REF_D = byteArrayOf(0x1C.toByte(), 0xE9.toByte(), 0x16.toByte(), 0x02.toByte(), 0xEF.toByte())

    private val Q_TS_K = byteArrayOf(0x6D.toByte(), 0x19.toByte(), 0xB2.toByte())
    private val Q_TS_D = byteArrayOf(0x55.toByte(), 0x77.toByte(), 0xA2.toByte())

    private val HDR_CC_K = byteArrayOf(0x42.toByte(), 0x9D.toByte(), 0x1E.toByte(), 0x73.toByte())
    private val HDR_CC_D = byteArrayOf(
        0x06.toByte(), 0xE6.toByte(), 0x50.toByte(), 0x5B.toByte(), 0x74.toByte(),
        0xD6.toByte(), 0x24.toByte(), 0x90.toByte(), 0xB3.toByte(), 0x5B.toByte(),
        0xA9.toByte(), 0xC4.toByte(), 0xC5.toByte()
    )

    private val HDR_VAL_K = byteArrayOf(0x1A.toByte(), 0x7E.toByte(), 0xC5.toByte(), 0x31.toByte())
    private val HDR_VAL_D = byteArrayOf(
        0x73.toByte(), 0x0B.toByte(), 0xC5.toByte(), 0x12.toByte(), 0x28.toByte(),
        0x7B.toByte(), 0xD4.toByte(), 0xD8.toByte(), 0xA9.toByte(), 0xEC.toByte(),
        0x6E.toByte(), 0x86.toByte(), 0xDC.toByte(), 0xF3.toByte(), 0xA0.toByte(),
        0x7A.toByte(), 0x5F.toByte(), 0x51.toByte(), 0xB4.toByte(), 0x61.toByte(),
        0xF4.toByte(), 0x9D.toByte(), 0x1F.toByte(), 0xF9.toByte(), 0xF8.toByte(),
        0xEE.toByte(), 0x55.toByte(), 0x4F.toByte(), 0x60.toByte(), 0x3C.toByte(),
        0xED.toByte(), 0x01.toByte(), 0x1C.toByte(), 0x70.toByte(), 0x2D.toByte()
    )

    private val SIG_K = byteArrayOf(0x88.toByte(), 0x4F.toByte(), 0x23.toByte(), 0xD6.toByte(), 0x5B.toByte(), 0x19.toByte())
    private val SIG_D = byteArrayOf(
        0xB9.toByte(), 0x37.toByte(), 0x36.toByte(), 0xAF.toByte(), 0x3B.toByte(), 0x1A.toByte(), 0xC8.toByte(), 0xF2.toByte(),
        0xD8.toByte(), 0x05.toByte(), 0xFB.toByte(), 0xF9.toByte(), 0x55.toByte(), 0x81.toByte(), 0x04.toByte(), 0x91.toByte(),
        0x5C.toByte(), 0x6A.toByte(), 0xB0.toByte(), 0x5B.toByte(), 0xC5.toByte(), 0x78.toByte(), 0x96.toByte(), 0x97.toByte(),
        0x77.toByte(), 0x9F.toByte(), 0xB5.toByte(), 0xE8.toByte(), 0x72.toByte(), 0x07.toByte(), 0xFC.toByte(), 0x2F.toByte(),
        0x71.toByte(), 0x9A.toByte(), 0xB4.toByte(), 0x8F.toByte(), 0x0F.toByte(), 0xE8.toByte(), 0xCC.toByte(), 0x0A.toByte(),
        0x90.toByte(), 0x3C.toByte(), 0x9C.toByte(), 0x15.toByte(), 0x5B.toByte(), 0xEA.toByte(), 0x18.toByte(), 0xAD.toByte(),
        0x7E.toByte(), 0xDD.toByte(), 0xAE.toByte(), 0x36.toByte(), 0x8B.toByte(), 0x8B.toByte(), 0xB3.toByte(), 0x6B.toByte(),
        0x6F.toByte(), 0xF7.toByte(), 0x38.toByte(), 0x48.toByte(), 0xC3.toByte(), 0xF0.toByte(), 0xE0.toByte(), 0x01.toByte()
    )

    internal fun decodeAndScrub(data: ByteArray, key: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        for (i in data.indices) {
            val d = data[i].toInt() and 0xFF
            val k = key[i % key.size].toInt() and 0xFF
            val salt = (i * 19 + 7) and 0xFF
            out[i] = (d xor k xor salt).toByte()
        }
        return out
    }

    internal inline fun <T> withDecodedString(data: ByteArray, key: ByteArray, block: (String) -> T): T {
        val buf = decodeAndScrub(data, key)
        return try {
            block(String(buf, Charsets.UTF_8))
        } finally {
            buf.fill(0)
        }
    }

    fun schemePrefixBytes(): ByteArray = decodeAndScrub(PROTO_D, PROTO_K)
    fun apiHostBytes(): ByteArray = decodeAndScrub(H_API_D, H_API_K)
    fun rawHostBytes(): ByteArray = decodeAndScrub(H_RAW_D, H_RAW_K)
    fun refQueryBytes(): ByteArray = decodeAndScrub(Q_REF_D, Q_REF_K)
    fun tsQueryBytes(): ByteArray = decodeAndScrub(Q_TS_D, Q_TS_K)

    fun cacheControlHeaderName(): String = withDecodedString(HDR_CC_D, HDR_CC_K) { it }
    fun cacheControlHeaderValue(): String = withDecodedString(HDR_VAL_D, HDR_VAL_K) { it }
    fun expectedCertSha256(): String = withDecodedString(SIG_D, SIG_K) { it }
}
