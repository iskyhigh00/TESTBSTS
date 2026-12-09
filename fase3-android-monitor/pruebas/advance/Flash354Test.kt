package cl.reabill.monitor
import java.io.File
/**
 * Prueba de FirmwareFile.parse con archivos reales de IGT (no van al repo): el bill-set 354 (registro final de 28 B) se acepta y todo lo
 * peligroso se sigue rechazando (Software con flash, registro final de otro largo, direcciones fuera de zona, tipos desconocidos).
 * Uso: BIN354=<510294354_SCN83_CLP_FLASH.BIN> SW403=<paquete Software 403> SWIGT=<N3028F501336401.bin> java -cp t.jar cl.reabill.monitor.Flash354TestKt
 */
fun ck(c: Boolean, m: String) { println((if (c) "OK    " else "FALLA ") + m); if (!c) System.exit(1) }
fun main() {
    val bin = File(System.getenv("BIN354")!!).readBytes()
    val (f, err) = FirmwareFile.parse("354.bin", bin)
    ck(f != null, "el bill-set 354 se acepta ($err)")
    f!!
    ck(f.kind == "ADVANCE" && f.label == "510294354" && f.version == "03.54.00" && f.records.size == 48, "354 detectado: ADVANCE #510294354 v03.54.00, 48 registros")
    ck(f.records.last().size == 28 && f.records.sumOf { it.size } == bin.size, "los 48 registros suman el archivo exacto (se envían tal cual)")
    // registro final de otro largo → rechazado
    val iniFin = bin.size - 28
    val fin20 = bin.copyOfRange(0, iniFin) + ByteArray(20).also { it[0] = 20 }
    ck(FirmwareFile.parse("x", fin20).first == null, "rechaza registro final de 20 B")
    val fin34 = bin.copyOfRange(0, iniFin) + ByteArray(34).also { it[0] = 34 }
    ck(FirmwareFile.parse("x", fin34).first == null, "rechaza registro final de 34 B (el del Software)")
    ck(FirmwareFile.parse("x", bin.copyOf(bin.size - 1)).first == null, "rechaza .BIN truncado")
    ck(FirmwareFile.parse("x", bin.copyOfRange(0, iniFin)).first == null, "rechaza .BIN sin registro final")
    // un registro de datos con dirección fuera de zona → rechazado
    var off = 0; val iDato = f.records.indexOfFirst { it[2].toInt() == 4 && it[3].toInt() == 4 }
    for (k in 0 until iDato) off += f.records[k].size
    val fuera = bin.copyOf(); fuera[off + 7] = 0x00
    ck(FirmwareFile.parse("x", fuera).first == null, "rechaza dato con dirección fuera de zona")
    // un registro de datos convertido a «flash del equipo» (tipo 04/02) → rechazado
    val flash = bin.copyOf(); flash[off + 3] = 0x04; flash[off + 2] = 0x02
    ck(FirmwareFile.parse("x", flash).first == null, "rechaza registro de flash (tipo 0402)")
    val raro = bin.copyOf(); raro[2] = 0x7F
    ck(FirmwareFile.parse("x", raro).first == null, "rechaza tipo desconocido")
    // los paquetes de Software NO se aceptan como bill-set (escriben el programa del equipo)
    for (v in listOf("SW403", "SWIGT")) {
        val p = System.getenv(v) ?: continue
        val r = FirmwareFile.parse("sw.bin", File(p).readBytes())
        ck(r.first == null, "paquete $v rechazado como bill-set (${r.second.take(70)})")
    }
    for (n in intArrayOf(0, 1, 3, 4, 5, 27, 28)) ck((try { FirmwareFile.parse("v", ByteArray(n)).first } catch (e: Exception) { ck(false, "excepción con $n bytes"); null }) == null, "archivo de $n bytes: rechazado")
}
