package cl.reabill.monitor
import java.io.File
/** Cambio de interfaz del Cashflow (SC83) con las tramas reales de STS (SC8304: USB → Netplex). La trama que se escribe debe ser IDÉNTICA a la de STS. */
fun k(ok: Boolean, m: String) { println((if (ok) "OK    " else "FALLA ") + m); if (!ok) System.exit(1) }
fun hh(p: String) = File(p).readText().trim().chunked(2).map { it.toInt(16).toByte() }.toByteArray()
fun main() {
    val D = System.getenv("CF_DIR")!!
    val antes = hh("$D/cf_antes.hex"); val escribe = hh("$D/cf_escribe.hex"); val ack = hh("$D/cf_ack.hex"); val despues = hh("$D/cf_despues.hex")
    fun montar(lee0: ByteArray, lee1: ByteArray, ackR: ByteArray): Pair<UsbSerialManager, ArrayList<ByteArray>> {
        val u = UsbSerialManager(); val escritos = ArrayList<ByteArray>(); var hecho = false
        u.responderT = { req ->
            val sub = if (req.size > 6) req[6].toInt() else 0
            when {
                req.size == 9 && sub == 1 -> if (hecho) lee1 else lee0
                req.size == 99 && sub == 2 -> { escritos.add(req); hecho = true; ackR }
                else -> ByteArray(0)
            }
        }
        return u to escritos
    }
    k(MeiClient(UsbSerialManager()).interfacesPermitidas(3, "SC8304")!!.isEmpty(), "por defecto (persistencia sin comprobar) la app no ofrece ningún cambio")
    MeiClient.PERSISTENCIA_COMPROBADA = true
    val (u, esc) = montar(antes, despues, ack)
    val c = MeiClient(u)
    k(c.supportsInterface, "el SC83 declara que lee/cambia la interfaz")
    k(c.readInterface().first == 3, "lee la interfaz: USB (3)")
    k(c.interfacesPermitidas(3, "SC8304") == listOf(1), "SC8304 desde USB: solo Netplex")
    k(c.interfacesPermitidas(1, "SC8304")!!.isEmpty() && c.interfacesPermitidas(2, "SC8304")!!.isEmpty() && c.interfacesPermitidas(0, "SC8304")!!.isEmpty(), "SC8304 desde otra interfaz: ningún cambio")
    k(c.interfacesPermitidas(3, "SC8307")!!.isEmpty() && c.interfacesPermitidas(3, "SC8308G")!!.isEmpty() && c.interfacesPermitidas(3, "")!!.isEmpty(), "otros modelos: ningún cambio")
    val (ok, nota) = c.writeInterface(1)
    k(ok, "escribe Netplex y verifica ($nota)")
    k(esc.size == 1 && esc[0].contentEquals(escribe), "la trama escrita es IDÉNTICA a la de STS (99 B, incluido el CRC)")
    // valores no probados: no se escribe nada
    for (v in intArrayOf(0, 2, 3)) {
        val (u2, e2) = montar(antes, despues, ack)
        val (ok2, n2) = MeiClient(u2).writeInterface(v)
        k(!ok2 && e2.isEmpty(), "valor $v no está probado → no escribe nada ($n2)")
    }
    // billetero que ya está en Netplex: nada que cambiar
    val (u3, e3) = montar(despues, despues, ack)
    k(MeiClient(u3).readInterface().first == 1 && !MeiClient(u3).writeInterface(1).first && e3.isEmpty(), "ya en Netplex: no escribe")
    // si tras escribir cambió otro byte, se avisa
    val raro = despues.copyOf(); raro[40] = 9
    val (u4, _) = montar(antes, raro, ack)
    val (ok4, n4) = MeiClient(u4).writeInterface(1)
    k(!ok4 && n4.contains("algo más"), "si cambia otro byte además de la interfaz → falla ($n4)")
    // si no hay confirmación
    val (u5, _) = montar(antes, despues, ByteArray(0))
    k(!MeiClient(u5).writeInterface(1).first, "sin confirmación de la escritura → falla")
    // bloque con formato inesperado
    val cortado = antes.copyOf(60)
    val (u6, e6) = montar(cortado, despues, ack)
    k(MeiClient(u6).readInterface().first == null && !MeiClient(u6).writeInterface(1).first && e6.isEmpty(), "bloque con formato inesperado → no lee ni escribe")
}
