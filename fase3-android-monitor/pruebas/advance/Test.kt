package cl.reabill.monitor
import java.io.File
fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
fun loadTable(vararg names: String): Map<String, ByteArray> {
    val m = HashMap<String, ByteArray>()
    for (n in names) File(n).readLines().filter { it.isNotBlank() }.forEach {
        val (c, p, r) = it.split(" "); m["$c ${if (p == "-") "" else p}"] = hex(r) }
    return m
}
fun fake(t: Map<String, ByteArray>): UsbSerialManager {
    val u = UsbSerialManager()
    u.responder = { req ->
        val cmd = req[2].toInt() and 0x7F
        val payload = req.copyOfRange(4, req.size - 2).joinToString("") { "%02x".format(it) }
        val key = "%02X %s".format(cmd, payload)
        val r = t[key] ?: (if (cmd == 1) hex("0a000100020010001f8e") else null)
        // asegura que la petición que arma el cliente es válida
        check(AdvanceClient.frameOk(req)) { "petición con CRC inválido: $key" }
        if (r == null) emptyList() else listOf(r)
    }
    return u
}
fun check(c: Boolean, name: String) { println((if (c) "OK   " else "FALLA") + " $name"); if (!c) System.exit(1) }
fun main() {
    // 1) CRC: las 3 tramas conocidas
    check(AdvanceClient.crc16(hex("06000100"), 0, 4) == 0x5242, "CRC kermit poll 06 00 01 00 = 4252")
    check(AdvanceClient.buildFrame(0x01).joinToString("") { "%02x".format(it) } == "060001004252", "trama poll")
    check(AdvanceClient.buildFrame(0x17).joinToString("") { "%02x".format(it) } == "060017000393", "trama calibración (cmd 17)")
    // 2) contabilidad antes y después del borrado
    val a = AdvanceClient(fake(loadTable("antes.txt"))).readAccounting().first!!
    println(a); val cAntes = AdvanceClient(fake(loadTable("antes.txt"))); cAntes.readAccounting(); println(cAntes.lastDetail)
    check(cAntes.lastReadComplete, "ANTES: lectura completa y la suma por denominación cuadra")
    check(a.inserted == 50621 && a.accepted == 46092 && a.rejected == 4529 && a.deposited == 61995, "ANTES: ins/acc/rech/depósito")
    check("%.2f".format(a.rate) == "91.05" && a.bcInserted == 1414, "ANTES: tasa aceptados/insertados (46092/50621) y barcodes")
    val d = AdvanceClient(fake(loadTable("despues.txt"))).readAccounting().first!!
    println(d)
    check(d.inserted == 0 && d.accepted == 0 && d.rejected == 0 && d.deposited == 0 && d.bcInserted == 0, "DESPUÉS del borrado: todo en cero")
    // 3) identidad y firmware (otro equipo, captura de calibración)
    val ident = loadTable("ident.txt", "antes.txt")
    val c = AdvanceClient(fake(ident))
    val id = c.readIdentity(); println(id)
    check(id.connected && id.model == "SCN8344U" && id.serial == "90000000011", "identidad modelo/serie")
    val fw = c.readFirmware(); println(fw)
    println(fw); check(fw.first == "286108400" && fw.second == "523361403 v04.03.00", "firmware aplicación 286108400 / variante 523361403 v04.03.00")
    // 4) calibración
    val cal = AdvanceClient(fake(loadTable("ack.txt"))).initiateCalibration()
    check(cal.first, "calibración: ack recibido")

    // 5) secuencia de borrado con equipo simulado: 2E, 1E, sondeos hasta fin de 1E, 20, 2E
    fun resp(cmd: Int, flag: Int): ByteArray {
        val f = ByteArray(10); f[0] = 10; f[2] = cmd.toByte(); f[3] = flag.toByte(); f[4] = 2; f[6] = 0x10
        val c = AdvanceClient.crc16(f, 0, 8); f[8] = (c and 0xFF).toByte(); f[9] = (c ushr 8).toByte(); return f }
    val u = UsbSerialManager(); var busy = 0
    u.responder = { req ->
        val cmd = req[2].toInt() and 0x7F
        listOf(when (cmd) {
            0x1E -> { busy = 0; resp(0x1E, 0x80) }
            0x01 -> { busy++; if (busy < 3) resp(0x1E, 0x80) else resp(0x1E, 0) }
            0x06 -> { val L = (req[6].toInt() and 0xFF) or ((req[7].toInt() and 0xFF) shl 8)
                val f = ByteArray(L + 10); f[0] = (f.size and 0xFF).toByte(); f[1] = (f.size ushr 8).toByte(); f[2] = 6; f[4] = 2; f[6] = 0x10
                val c = AdvanceClient.crc16(f, 0, f.size - 2); f[f.size - 2] = c.toByte(); f[f.size - 1] = (c ushr 8).toByte(); f }
            else -> resp(cmd, 0) })
    }
    check(AdvanceClient(u).resetAccounting(), "borrado: true solo tras confirmar contadores en cero")
    val seq = u.sent.map { it.substring(4, 6).toInt(16) and 0x7F }
    println(seq.map { "%02X".format(it) })
    check(seq == listOf(0x2E, 0x1E, 0x01, 0x01, 0x01, 0x20, 0x2E, 0x06), "borrado: orden 2E,1E,sondeos,20,2E y relectura de contadores")
    // los bits 7 alternan petición a petición
    val bits = u.sent.map { (it.substring(4, 6).toInt(16) ushr 7) }
    check(bits.zipWithNext().all { (a, b) -> a != b }, "bit 7 alterna en cada petición")
    // y si 1E nunca termina, no devuelve true
    val u2 = UsbSerialManager(); u2.responder = { req -> listOf(resp(req[2].toInt() and 0x7F, 0x80)) }
    check(!AdvanceClient(u2).resetAccounting(), "borrado sin fin: devuelve false en <=20 s, no cuelga")
    testFlash(System.getenv("BIN") ?: "")
    testBackup()
    testWeekly()
    testLabelModel()
    testInterfaz()
}
