package cl.reabill.monitor
import java.io.File
/**
 * Bloque de configuración de 1024 bytes (SC Advance con App 286108530 / V5.30) y bloque de identidad del Cashflow con marca 0x42 (App 285336520),
 * con tramas reales capturadas con «Grabar tramas». Los archivos .hex llevan seriales: no se versionan (carpeta en CFG_DIR).
 */
fun ck(ok: Boolean, m: String) { println((if (ok) "OK    " else "FALLA ") + m); if (!ok) System.exit(1) }
fun hx(p: String) = File(p).readText().trim().chunked(2).map { it.toInt(16).toByte() }.toByteArray()
fun main() {
    val D = System.getenv("CFG_DIR")!!
    val adv = hx("$D/adv530.hex"); val req = hx("$D/adv_req.hex"); val cf = hx("$D/cf285_id.hex")
    ck(adv.size == 1034, "la trama real del Advance 5.30 mide 1034 B")
    val u = UsbSerialManager(); u.responder = { m -> if (m.contentEquals(req)) listOf(adv) else emptyList() }
    val c = AdvanceClient(u)
    val (v, nota) = c.readInterface()
    ck(v == 2 && nota.isEmpty(), "lee la interfaz del bloque de 1024 B: EBDS (2)")
    ck(c.lastConfigBlock?.size == 1024, "guarda el bloque de 1024 B completo")
    ck(c.interfacesPermitidas(2, "SCN8342U")!!.isEmpty(), "con bloque de 1024 B no se ofrece ningún cambio")
    val enviados0 = u.sent.size
    val (ok, n) = c.writeInterface(1)
    ck(!ok && n.contains("1024") && u.sent.drop(enviados0).none { it.length > 6 && it.substring(4, 6).toInt(16) and 0x7F == 0x24 }, "no escribe con bloque de 1024 B (solo relee): $n")
    // el de 544 sigue igual: ofrece todo
    ck(AdvanceClient(UsbSerialManager()).interfacesPermitidas(1, "SCN8342U") == null, "sin lectura previa o con 544 B: sin restricción nueva")
    // Cashflow con marca 0x42
    val m = UsbSerialManager(); m.responderT = { r -> if (r.size == 9 && r[6].toInt() == 1) cf else ByteArray(0) }
    val (iv, inota) = MeiClient(m).readInterface()
    ck(iv == 3 && inota.isEmpty(), "Cashflow con marca 0x42: lee la interfaz (USB = 3)")
}
