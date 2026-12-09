package cl.reabill.monitor
import java.io.File
/**
 * Prueba de la lista aprobada de Software y de AdvanceClient.readBoot (con la trama real de la captura de STS).
 * Uso: SW_A=<N3048F400029354.bin> SW_B=<N3028F400029354.bin> SW_C=<N3028F501336401.bin> SW_D=<paquete 403> BOOT_FRAME=<boot_frame.hex> java -cp t.jar cl.reabill.monitor.SoftwareTestKt
 */
fun c(ok: Boolean, m: String) { println((if (ok) "OK    " else "FALLA ") + m); if (!ok) System.exit(1) }
fun main() {
    val a = File(System.getenv("SW_A")!!).readBytes()
    val (f, err) = FirmwareFile.parse("a.bin", a)
    c(f != null, "el Software A (N3048F400029354) se acepta ($err)")
    f!!
    c(f.kind == FirmwareFile.KIND_SOFTWARE && f.software?.boot == "01.24.00" && f.software?.app == "286109400" && f.label == "510294354", "detectado: Software Boot 01.24.00, aplicación 286109400, bill-set 354")
    c(f.records.size == 311 && f.records.sumOf { it.size } == a.size, "311 registros que suman el archivo exacto (se envían tal cual)")
    // cualquier cambio de un solo byte → rechazado
    for (pos in intArrayOf(0, 100, a.size / 2, a.size - 3)) {
        val x = a.copyOf(); x[pos] = (x[pos].toInt() xor 1).toByte()
        c(FirmwareFile.parse("x", x).first == null, "un byte cambiado en $pos → rechazado")
    }
    c(FirmwareFile.parse("x", a.copyOf(a.size - 1)).first == null, "archivo truncado → rechazado")
    c(FirmwareFile.parse("x", a + ByteArray(1)).first == null, "archivo con un byte de más → rechazado")
    // los otros Software NO están aprobados
    for ((v, n) in listOf("SW_B" to "B (N3028F400, aplicación 286110400)", "SW_C" to "C (N3028F501, Boot 01.25.00)", "SW_D" to "D (paquete 403, el que falló en la Trimline)")) {
        val p = System.getenv(v) ?: continue
        val r = FirmwareFile.parse("x", File(p).readBytes())
        c(r.first == null && r.second.contains("lista aprobada"), "Software $n → rechazado (${r.second.take(50)})")
    }
    // readBoot con la trama real
    val frame = File(System.getenv("BOOT_FRAME")!!).readText().trim().chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    val u = UsbSerialManager()
    u.responder = { listOf(frame) }
    val boot = AdvanceClient(u).readBoot()
    c(boot == "286098124286098124 v01.24.00", "readBoot lee «$boot»")
    val u2 = UsbSerialManager(); u2.responder = { emptyList() }
    c(AdvanceClient(u2).readBoot() == "—", "sin respuesta → «—»")
}
