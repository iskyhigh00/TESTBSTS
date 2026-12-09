package cl.reabill.monitor

/** «Modo de encendido» (byte 15, letras A–D): objeto puro + lectura/escritura contra un billetero simulado (bloque de 544 B, como la captura real de STS). */
fun mc(ok: Boolean, m: String) { println((if (ok) "OK    " else "FALLA ") + m); if (!ok) System.exit(1) }
fun resp(cmd: Int, data: ByteArray): ByteArray {
    val n = 8 + data.size + 2; val f = ByteArray(n)
    f[0] = (n and 0xFF).toByte(); f[1] = (n ushr 8).toByte(); f[2] = cmd.toByte(); f[4] = 2; f[6] = 0x10
    data.copyInto(f, 8)
    val c = AdvanceClient.crc16(f, 0, n - 2); f[n - 2] = (c and 0xFF).toByte(); f[n - 1] = (c ushr 8).toByte()
    return f
}
fun main() {
    val b = ByteArray(Interfaz.BLOQUE) { (it % 251).toByte() }; b[ModoEncendido.OFFSET] = 0x41
    mc(ModoEncendido.leer(b) == 0x41 && ModoEncendido.nombre(0x41) == "A" && ModoEncendido.nombre(0x44) == "D" && ModoEncendido.nombre(null) == "—" && ModoEncendido.nombre(9).startsWith("Desconocido"), "nombres A–D")
    val n = ModoEncendido.ponerEnBloque(b, 0x43)
    mc(ModoEncendido.leer(n) == 0x43 && b[ModoEncendido.OFFSET].toInt() == 0x41 && (0 until Interfaz.BLOQUE).all { it == ModoEncendido.OFFSET || n[it] == b[it] }, "solo cambia el byte 15")
    mc(try { ModoEncendido.ponerEnBloque(b, 0x45); false } catch (e: IllegalArgumentException) { true }, "rechaza un modo desconocido")
    mc(ModoEncendido.leer(ByteArray(10)) == null && ModoEncendido.leer(ByteArray(1024).also { it[15] = 0x42 }) == 0x42, "bloque de 1024 B: se lee (solo lectura); otros tamaños no")
    // billetero simulado: cada escritura 0x24 cambia el bloque y el equipo recalcula 252-253 (como en la captura)
    val cfg = b.copyOf(); var escrituras = 0
    val u = UsbSerialManager()
    u.responder = { req ->
        when (req[2].toInt() and 0x7F) {
            0x23 -> listOf(resp(0x23, cfg))
            0x24 -> { escrituras++; for (i in 0 until Interfaz.BLOQUE) cfg[i] = req[4 + i]; cfg[252] = (cfg[15] + 1).toByte(); cfg[253] = (cfg[15] + 2).toByte(); listOf(resp(0x24, ByteArray(0))) }
            0x01 -> listOf(resp(0x01, ByteArray(0)))
            else -> emptyList()
        }
    }
    val c = AdvanceClient(u)
    mc(c.readModo() == (0x41 to ""), "lee el modo actual: A")
    val (ok, det) = c.writeModo(0x42)
    mc(ok && det == "verificado" && cfg[15].toInt() == 0x42 && escrituras == 1, "A → B: escribe una vez y verifica ($det)")
    mc(c.writeModo(0x44).first && cfg[15].toInt() == 0x44, "B → D")
    mc(c.writeModo(0x41).first && cfg[15].toInt() == 0x41, "D → A (como en la captura)")
    val antesEsc = escrituras
    mc(!c.writeModo(0x50).first && escrituras == antesEsc, "un valor inválido no escribe nada")
    // bloque de 1024 B: sin permiso no escribe; con permiso (admin) escribe, verifica y tolera 517/542/543
    val cfg2 = ByteArray(1024) { (it % 200).toByte() }; cfg2[15] = 0x41
    var mala = false; var esc2 = 0
    val u2 = UsbSerialManager()
    u2.responder = { req ->
        when (req[2].toInt() and 0x7F) {
            0x23 -> listOf(resp(0x23, cfg2))
            0x24 -> { esc2++; for (i in 0 until 1024) cfg2[i] = req[4 + i]; cfg2[252] = (cfg2[15] + 3).toByte(); cfg2[253] = (cfg2[16] + 5).toByte(); cfg2[542] = (cfg2[15] + 7).toByte(); cfg2[543] = (cfg2[15] + 9).toByte(); if (mala && esc2 == 1) cfg2[100] = (cfg2[100] + 1).toByte(); listOf(resp(0x24, ByteArray(0))) }
            0x01 -> listOf(resp(0x01, ByteArray(0)))
            else -> emptyList()
        }
    }
    val c2 = AdvanceClient(u2)
    mc(c2.readModo() == (0x41 to ""), "con bloque de 1024 B también lee el modo")
    val (ok2, n2) = c2.writeModo(0x42)
    mc(!ok2 && n2.contains("1024") && esc2 == 0, "sin permiso no escribe con 1024 B: $n2")
    val (ok3, n3) = c2.writeModo(0x42, permitir1024 = true)
    mc(ok3 && n3 == "verificado" && cfg2[15].toInt() == 0x42 && esc2 == 1, "con permiso escribe 1024 B y verifica (tolera el checksum)")
    mala = true; esc2 = 0
    val (ok4, n4) = c2.writeModo(0x43, permitir1024 = true)
    mc(!ok4 && n4.contains("otros bytes") && esc2 == 2 && cfg2[15].toInt() == 0x42, "si otro byte cambia, vuelve al modo anterior (2 escrituras): $n4")
    // interfaz con bloque de 1024 B: sin permiso no se ofrece ni escribe; con permiso escribe, verifica y tolera 517/542/543
    val c3 = AdvanceClient(u2); c3.readModo()
    mc(c3.interfacesPermitidas(2, "X")!!.isEmpty(), "interfaz 1024 B: sin permiso no se ofrece")
    esc2 = 0; mala = false
    val (oi0, ni0) = c3.writeInterface(1)
    mc(!oi0 && esc2 == 0, "interfaz 1024 B: sin permiso no escribe: $ni0")
    c3.permitir1024 = true
    mc(c3.interfacesPermitidas(2, "X") == null, "interfaz 1024 B: con permiso (admin) se ofrece")
    val (oi1, ni1) = c3.writeInterface(1)
    mc(oi1 && ni1 == "verificado" && cfg2[16].toInt() == 1 && esc2 == 1, "interfaz 1024 B: escribe y verifica (tolera el checksum): $ni1")
    mala = true; esc2 = 0
    val (oi2, ni2) = c3.writeInterface(3)
    mc(!oi2 && ni2.contains("otros bytes") && esc2 == 2 && cfg2[16].toInt() == 1, "interfaz 1024 B: si otro byte cambia, vuelve a la anterior: $ni2")
}
