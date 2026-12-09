package cl.reabill.monitor
import java.io.File
fun testFlash(binPath: String) {
    val bin = File(binPath).readBytes()
    val (f, err) = FirmwareFile.parse("403_SCN83_CLP.BIN", bin)
    check(f != null, "parse del .BIN Advance ($err)")
    f!!
    check(f.kind == "ADVANCE" && f.label == "523361403" && f.version == "04.03.00" && f.records.size == 47 && f.blocks == 47,
        "bill-set detectado: ADVANCE #523361403 v04.03.00, 47 registros")
    // archivos mal formados NO se aceptan
    check(FirmwareFile.parse("x.bin", bin.copyOf(bin.size - 1)).first == null, "rechaza .BIN truncado")
    check(FirmwareFile.parse("x.bin", ByteArray(65248) { 7 }).first == null, "rechaza archivo cualquiera")
    val mal = bin.copyOf(); mal[2] = 0x7F   // tipo de registro desconocido
    check(FirmwareFile.parse("x.bin", mal).first == null, "rechaza registro de tipo desconocido")
    // direcciones: un registro de datos 04/04 apuntando fuera de la zona del bill-set se rechaza
    val iDato = f.records.indexOfFirst { (it[2].toInt() == 4 && it[3].toInt() == 4) }
    var off = 0; for (k in 0 until iDato) off += f.records[k].size
    val fuera = bin.copyOf(); fuera[off + 7] = 0x00   // 0x640D0000 -> 0x000D0000
    val rf = FirmwareFile.parse("x.bin", fuera)
    check(rf.first == null && rf.second.contains("fuera de lo esperado"), "rechaza registro de datos con dirección fuera de zona (${rf.second.take(60)})")
    val ram = bin.copyOf(); ram[7] = 0x64                    // primer registro 03/04: RAM 0x2000A000 -> 0x6400A000
    check(FirmwareFile.parse("x.bin", ram).first == null, "rechaza código con dirección fuera de la RAM")
    for (n in intArrayOf(0, 1, 3, 4, 5)) {
        val r0 = try { FirmwareFile.parse("v.bin", ByteArray(n)).first } catch (e: Exception) { check(false, "parse de $n bytes lanzó ${e.javaClass.simpleName}"); null }
        check(r0 == null, "archivo de $n bytes: rechazado sin lanzar excepción")
    }
    // un SC83 sintético se detecta como SC83
    val sc = ByteArray(65248); "CASHFLOW MEI # 490487255 sc83 cashflow".toByteArray().copyInto(sc)
    val r = FirmwareFile.parse("sc83.bin", sc).first
    check(r != null && r.kind == "SC83" && r.label == "490487255", "un bill-set SC83 se detecta como SC83")

    // secuencia completa contra STS: cada trama que arma el cliente debe ser idéntica a la capturada
    val pairs = File("flash.txt").readLines().filter { it.isNotBlank() }.map { it.split(" ") }
    var idx = 0
    val u = UsbSerialManager()
    u.responder = { req ->
        val got = req.joinToString("") { "%02x".format(it) }
        check(idx < pairs.size && got == pairs[idx][0], "trama ${idx + 1}/${pairs.size} idéntica a la de STS")
        val resp = pairs[idx++][1]
        if (resp == "-") emptyList() else listOf(hex(resp))
    }
    val c = AdvanceClient(u); c.newSession()
    check(c.confirmDownload() == null, "0A en modo descarga: confirmado (flag 01)")
    f.records.forEachIndexed { i, rec -> val e = c.writeRecord(rec, i + 1); if (e != null) check(false, "registro ${i + 1}: $e") }
    check(true, "47 registros escritos (incl. 1 'ocupado' con sondeo)")
    check(c.finishDownload() == null, "cierre 02")
    check(idx == pairs.size, "se enviaron las ${pairs.size} tramas de STS, ni una más ni una menos")

    // sondeo de calibración (como STS): ocupado x3 y luego el final con el resultado
    val u5 = UsbSerialManager(); var np = 0
    u5.responder = { req ->
        val rr = if (++np < 4) ByteArray(10).also { it[0] = 10; it[2] = 0x17; it[3] = 0x80.toByte(); it[4] = 2; it[6] = 0x18 }
                 else ByteArray(11).also { it[0] = 11; it[2] = 0x17; it[3] = 0; it[4] = 2; it[6] = 0x18; it[8] = 3 }
        val cc = AdvanceClient.crc16(rr, 0, rr.size - 2); rr[rr.size - 2] = cc.toByte(); rr[rr.size - 1] = (cc ushr 8).toByte(); listOf(rr) }
    check(AdvanceClient(u5).awaitCalibration(10_000) == 3 && np == 4, "calibración: sondea hasta el final y devuelve el resultado 3")
    // seguridad: si el equipo responde como en modo NORMAL, no se escribe nada
    val u2 = UsbSerialManager(); var enviados = 0
    u2.responder = { enviados++
        val rr = hex("0a000a00020010000000")   // respuesta de modo NORMAL, con CRC válido
        val cc = AdvanceClient.crc16(rr, 0, 8); rr[8] = cc.toByte(); rr[9] = (cc ushr 8).toByte(); listOf(rr) }
    val e = AdvanceClient(u2).confirmDownload()
    check(e != null && e.contains("no está en modo descarga"), "modo normal (flag 00): se niega a escribir ($e)")
    check(enviados == 1, "solo se envió la pregunta 0A")
    // error del equipo en un registro: aborta
    val u3 = UsbSerialManager()
    u3.responder = { req -> val rr = ByteArray(10); rr[0] = 10; rr[2] = req[2]; rr[4] = 1
        val cc = AdvanceClient.crc16(rr, 0, 8); rr[8] = cc.toByte(); rr[9] = (cc ushr 8).toByte(); listOf(rr) }
    check(AdvanceClient(u3).writeRecord(f.records[0], 1) != null, "estado de error del equipo en un registro: aborta")
    // el 2E lleva la fecha real en BCD
    val u4 = UsbSerialManager(); var p2e: ByteArray? = null
    u4.responder = { req -> if ((req[2].toInt() and 0x7F) == 0x2E) p2e = req.copyOfRange(4, 8)
        val rr = ByteArray(10); rr[0] = 10; rr[2] = req[2]
        val cc = AdvanceClient.crc16(rr, 0, 8); rr[8] = cc.toByte(); rr[9] = (cc ushr 8).toByte(); listOf(rr) }
    AdvanceClient(u4).beginDownload()
    val cal = java.util.Calendar.getInstance()
    fun bcd(b: Byte) = ((b.toInt() shr 4) and 0xF) * 10 + (b.toInt() and 0xF)
    val x = p2e!!
    check(bcd(x[1]) == cal.get(java.util.Calendar.YEAR) % 100 && bcd(x[2]) == cal.get(java.util.Calendar.DAY_OF_MONTH) &&
          bcd(x[3]) == cal.get(java.util.Calendar.MONTH) + 1, "2E: año/día/mes reales en BCD (${x.joinToString(" ") { "%02X".format(it) }})")

    // v1.6.1: el primer intento no toca el USB (sin SET_INTERFACE), como STS
    val uA = fake(loadTable("ident.txt", "antes.txt"))
    val cA = AdvanceClient(uA); cA.readIdentity(); cA.readFirmware()
    check(uA.resets == 0, "lecturas sin reintento: no se llama a resetEndpoints (sin SET_INTERFACE) -> ${uA.resets} llamadas")
    // si el primer intento no responde, el reintento sí reinicia el USB (nivel 2) y funciona
    val uB = fake(loadTable("ident.txt", "antes.txt")); var primera = true
    val resp0 = uB.responder
    uB.responder = { req -> if (primera) { primera = false; emptyList() } else resp0(req) }
    val idB = AdvanceClient(uB).readIdentity()
    check(idB.connected && uB.resets == 1, "primer intento sin respuesta: el reintento (nivel 2) recupera la lectura (resets=${uB.resets})")
    // diagnóstico del borrado
    fun resp(cmd: Int, flag: Int): ByteArray { val f = ByteArray(10); f[0] = 10; f[2] = cmd.toByte(); f[3] = flag.toByte(); f[4] = 2; f[6] = 0x10
        val c = AdvanceClient.crc16(f, 0, 8); f[8] = c.toByte(); f[9] = (c ushr 8).toByte(); return f }
    val uC = UsbSerialManager(); var bz = 0
    uC.responder = { req -> val cmd = req[2].toInt() and 0x7F
        listOf(when (cmd) { 0x1E -> { bz = 0; resp(0x1E, 0x80) }; 0x01 -> { bz++; if (bz < 3) resp(0x1E, 0x80) else resp(0x1E, 0) }
            0x06 -> { val L = (req[6].toInt() and 0xFF) or ((req[7].toInt() and 0xFF) shl 8)
                val f = ByteArray(L + 10); f[0] = (f.size and 0xFF).toByte(); f[1] = (f.size ushr 8).toByte(); f[2] = 6; f[4] = 2; f[6] = 0x10
                val c = AdvanceClient.crc16(f, 0, f.size - 2); f[f.size - 2] = c.toByte(); f[f.size - 1] = (c ushr 8).toByte(); f }
            else -> resp(cmd, 0) }) }
    val cC = AdvanceClient(uC)
    check(cC.resetAccounting(), "borrado simulado ok")
    println(cC.lastResetNote)
    check(cC.lastResetNote.contains("fecha(2E)=ok") && cC.lastResetNote.contains("borrar(1E)=") && cC.lastResetNote.contains("sondeos=") &&
          cC.lastResetNote.contains("20=ok") && cC.lastResetNote.contains("verificación: insertados=0"), "el borrado deja el diagnóstico paso a paso")
    val uD = UsbSerialManager(); uD.responder = { emptyList() }
    val cD = AdvanceClient(uD)
    check(!cD.resetAccounting() && cD.lastResetNote.contains("fecha(2E)=sin respuesta"), "borrado sin respuesta: devuelve false y dice en qué paso (${cD.lastResetNote})")

    // v1.6.1: si el ack de 1E se pierde, NO se reenvía 1E: se sondea y el éxito lo decide la verificación de contadores
    val uE = UsbSerialManager(); var env1E = 0
    uE.responder = { req -> val cmd = req[2].toInt() and 0x7F
        if (cmd == 0x1E) env1E++
        when (cmd) { 0x1E -> emptyList()
            0x06 -> { val L = (req[6].toInt() and 0xFF) or ((req[7].toInt() and 0xFF) shl 8)
                val f = ByteArray(L + 10); f[0] = (f.size and 0xFF).toByte(); f[1] = (f.size ushr 8).toByte(); f[2] = 6; f[4] = 2; f[6] = 0x10
                val c = AdvanceClient.crc16(f, 0, f.size - 2); f[f.size - 2] = c.toByte(); f[f.size - 1] = (c ushr 8).toByte(); listOf(f) }
            else -> listOf(resp(cmd, 0)) } }
    val cE = AdvanceClient(uE)
    val okE = cE.resetAccounting()
    println(cE.lastResetNote)
    check(okE && env1E == 1, "ack de 1E perdido: 1E se envía UNA sola vez ($env1E) y el borrado se confirma por los contadores")
    check(cE.lastResetNote.contains("sin ack (se sondea igual)") && cE.lastResetNote.contains("libre="), "el diagnóstico dice que no hubo ack y que el equipo quedó libre")

    // v1.6.2: tiempos, comandos y reintentos por operación, para el Registro
    val uT = fake(loadTable("ident.txt", "antes.txt")); val cT = AdvanceClient(uT)
    cT.readIdentity()
    println("identidad: " + cT.timingNote)
    check(Regex("\\d+ ms, 1 comandos, 0 reintentos").matches(cT.timingNote), "identidad: 1 comando, 0 reintentos, con milisegundos (${cT.timingNote})")
    cT.readFirmware()
    check(Regex("\\d+ ms, 3 comandos, 0 reintentos").matches(cT.timingNote), "firmware: 3 comandos (app, variante, versión) y 0 reintentos (${cT.timingNote})")
    val uT2 = fake(loadTable("ident.txt", "antes.txt")); var p1 = true; val r1 = uT2.responder
    uT2.responder = { req -> if (p1) { p1 = false; emptyList() } else r1(req) }
    val cT2 = AdvanceClient(uT2); cT2.readIdentity()
    check(Regex("\\d+ ms, 1 comandos, 1 reintentos").matches(cT2.timingNote), "un fallo y su reintento se cuentan (${cT2.timingNote})")
    check(AdvanceClient(fake(loadTable("antes.txt"))).also { it.readAccounting() }.timingNote.contains("3 comandos"), "contabilidad: 3 lecturas")
    check(MeiClient(UsbSerialManager()).timingNote.isEmpty(), "el cliente del Cashflow no cambia: sin sufijo de tiempos")
}
