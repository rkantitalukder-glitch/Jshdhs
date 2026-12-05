package com.example.security

/**
 * Holds XOR-encoded repository route segments split independently from host/channel modules.
 */
internal object RepoRouteSegments {

    private val P_REPOS_K = byteArrayOf(0x4B.toByte(), 0x29.toByte(), 0x8E.toByte(), 0x12.toByte())
    private val P_REPOS_D = byteArrayOf(
        0x63.toByte(), 0x41.toByte(), 0xC6.toByte(), 0x22.toByte(),
        0x77.toByte(), 0x3C.toByte(), 0xD8.toByte()
    )

    private val OWNER_K = byteArrayOf(0x93.toByte(), 0x27.toByte(), 0x5C.toByte(), 0xE4.toByte(), 0x18.toByte())
    private val OWNER_D = byteArrayOf(
        0xF9.toByte(), 0x54.toByte(), 0x1D.toByte(), 0xCB.toByte(), 0x25.toByte(),
        0xC2.toByte(), 0x69.toByte(), 0xE7.toByte(), 0x4C.toByte(), 0x9D.toByte(),
        0x61.toByte(), 0xC8.toByte(), 0x8F.toByte(), 0x37.toByte(), 0x6A.toByte(),
        0xD8.toByte(), 0x74.toByte(), 0x73.toByte()
    )

    private val REPO_K = byteArrayOf(0x3D.toByte(), 0xB2.toByte(), 0x68.toByte(), 0x91.toByte())
    private val REPO_D = byteArrayOf(
        0x73.toByte(), 0xE6.toByte(), 0x68.toByte(), 0x82.toByte(),
        0x26.toByte(), 0x95.toByte(), 0x3C.toByte(), 0x5C.toByte(),
        0xEE.toByte(), 0x4C.toByte(), 0xEC.toByte(), 0x01.toByte()
    )

    private val BRANCH_K = byteArrayOf(0x77.toByte(), 0xC3.toByte(), 0x2E.toByte(), 0x45.toByte())
    private val BRANCH_D = byteArrayOf(0x1D.toByte(), 0xB8.toByte(), 0x6A.toByte(), 0x6B.toByte())

    private val P_CONT_K = byteArrayOf(0x51.toByte(), 0x8A.toByte(), 0x34.toByte(), 0xF0.toByte())
    private val P_CONT_D = byteArrayOf(
        0x79.toByte(), 0xF3.toByte(), 0x76.toByte(), 0xDE.toByte(), 0x76.toByte(),
        0x89.toByte(), 0x23.toByte(), 0x08.toByte(), 0xBD.toByte(), 0x17.toByte()
    )

    private val F_KEY_K = byteArrayOf(0x6E.toByte(), 0x15.toByte(), 0x9B.toByte(), 0x42.toByte(), 0xD7.toByte())
    private val F_KEY_D = byteArrayOf(
        0x3C.toByte(), 0x7C.toByte(), 0xD3.toByte(), 0x70.toByte(), 0xEF.toByte(),
        0x6D.toByte(), 0x15.toByte(), 0x39.toByte(), 0xA9.toByte(), 0x1D.toByte(), 0xDF.toByte()
    )

    private val F_UPD_K = byteArrayOf(0x2C.toByte(), 0xA8.toByte(), 0x53.toByte(), 0x9E.toByte(), 0x17.toByte())
    private val F_UPD_D = byteArrayOf(
        0x7E.toByte(), 0xC2.toByte(), 0x1A.toByte(), 0xBF.toByte(), 0x30.toByte(),
        0x2F.toByte(), 0xFF.toByte(), 0xB5.toByte(), 0x72.toByte(), 0xCA.toByte(), 0x87.toByte()
    )

    fun reposPrefixBytes(): ByteArray = HostSegmentCodec.decodeAndScrub(P_REPOS_D, P_REPOS_K)
    fun ownerBytes(): ByteArray = HostSegmentCodec.decodeAndScrub(OWNER_D, OWNER_K)
    fun repoBytes(): ByteArray = HostSegmentCodec.decodeAndScrub(REPO_D, REPO_K)
    fun branchBytes(): ByteArray = HostSegmentCodec.decodeAndScrub(BRANCH_D, BRANCH_K)
    fun contentsSegmentBytes(): ByteArray = HostSegmentCodec.decodeAndScrub(P_CONT_D, P_CONT_K)
    fun keyFileBytes(): ByteArray = HostSegmentCodec.decodeAndScrub(F_KEY_D, F_KEY_K)
    fun updateFileBytes(): ByteArray = HostSegmentCodec.decodeAndScrub(F_UPD_D, F_UPD_K)
}
