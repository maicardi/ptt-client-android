package com.github.devapro.pttdroid.network

/** The QR payload is the single-use invite code only. Never encode a permanent credential. */
data class InviteQrMatrix(val size: Int, val modules: List<Boolean>) {
    init { require(size > 0 && modules.size == size * size) }
    operator fun get(x: Int, y: Int) = modules[y * size + x]
}
expect object InviteQr {
    fun encode(code: String): InviteQrMatrix?
    /** Decode an image supplied by a platform scanner; reject unrelated QR content. */
    fun decode(argb: IntArray, width: Int, height: Int): String?
}
fun normalizeShortInvite(code: String): String? {
    if (code.length > 32 || code.any { it.code > 127 }) return null
    val normalized = code.filterNot { it == '-' || it == ' ' || it == '\t' }.uppercase()
    return normalized.takeIf { it.matches(Regex("[23456789ABCDEFGHJKLMNPQRSTUVWXYZ]{8}")) }
}
fun validInviteCode(code: String) = normalizeShortInvite(code) != null || code.matches(Regex("[A-Za-z0-9_-]{43}"))
