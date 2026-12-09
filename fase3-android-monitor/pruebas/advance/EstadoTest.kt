package cl.reabill.monitor
/** Estado del SC Advance (sondeo cmd 01) con respuestas reales capturadas: con falla 000A/0030 y sano 0002/0010. */
fun ek(ok: Boolean, m: String) { println((if (ok) "OK    " else "FALLA ") + m); if (!ok) System.exit(1) }
fun hh2(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
fun main() {
    val falla = hh2("0a0001000a003000f448"); val sano = hh2("0a000100020010001f8e")
    fun cliente(resp: ByteArray?): AdvanceClient { val u = UsbSerialManager(); u.responder = { if (resp == null) emptyList() else listOf(resp) }; return AdvanceClient(u) }
    val a = cliente(falla); val e = a.readEstado()
    ek(e == (0x000A to 0x0030) && a.enFalla(e!!.first), "billetero con falla: estado 000A/0030 → en falla")
    val b = cliente(sano); val s = b.readEstado()
    ek(s == (0x0002 to 0x0010) && !b.enFalla(s!!.first), "billetero sano: estado 0002/0010 → sin falla")
    ek(!b.enFalla(0x0001) && !b.enFalla(0x0102) && !b.enFalla(0x0101) && !b.enFalla(0), "los estados de arranque y de descarga (0001, 0101, 0102, 0000) no cuentan como falla")
    ek(cliente(null).readEstado() == null, "sin respuesta → null (no inventa un estado)")
}
