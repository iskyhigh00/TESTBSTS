package cl.reabill.monitor
class UsbSerialManager {
    companion object { const val ADVANCE_PID = 0x0500; const val ANY_STX = -2 }
    var responder: (ByteArray) -> List<ByteArray> = { emptyList() }
    val sent = ArrayList<String>()
    @Volatile var lastOut: Int = 0
    var resets = 0
    fun resetEndpoints(level: Int): String { resets++; return "stub" }
    fun productId() = 0x0500
    var responderT: ((ByteArray) -> ByteArray)? = null
    fun transact(m: ByteArray, c: Int = -1, s: Int = -1, firstTimeoutMs: Int = 3000, totalMs: Int = 6000): ByteArray {
        sent.add(m.joinToString("") { "%02x".format(it) })
        return responderT?.invoke(m) ?: ByteArray(0)
    }
    fun transactLe(message: ByteArray, firstTimeoutMs: Int = 3000, totalMs: Int = 6000, accept: (ByteArray) -> Boolean): ByteArray {
        sent.add(message.joinToString("") { "%02x".format(it) })
        for (f in responder(message)) if (accept(f)) return f
        return ByteArray(0)
    }
}
