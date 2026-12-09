package cl.reabill.monitor

fun testInterfaz() {
    fun check(c: Boolean, m: String) { println((if (c) "OK    " else "FALLA ") + m); if (!c) throw AssertionError(m) }
    val b = ByteArray(Interfaz.BLOQUE) { (it % 251).toByte() }
    b[Interfaz.OFFSET] = 0
    check(Interfaz.leer(b) == 0 && Interfaz.nombre(0) == "Stand-alone" && Interfaz.nombre(3) == "USB" && Interfaz.nombre(2) == "EBDS / Serie" && Interfaz.nombre(1) == "IGT Netplex", "nombres 0..3")
    check(Interfaz.nombre(9).startsWith("Desconocida") && Interfaz.nombre(null) == "—", "valor desconocido")
    val n = Interfaz.ponerEnBloque(b, 3)
    check(Interfaz.leer(n) == 3 && b[Interfaz.OFFSET].toInt() == 0, "pone la interfaz sin tocar el original")
    check((0 until Interfaz.BLOQUE).all { it == Interfaz.OFFSET || n[it] == b[it] }, "solo cambia el byte de la interfaz")
    check(Interfaz.leer(ByteArray(10)) == null, "bloque corto no se lee")
    check(try { Interfaz.ponerEnBloque(b, 7); false } catch (e: IllegalArgumentException) { true }, "rechaza interfaz desconocida")
    check(try { Interfaz.ponerEnBloque(ByteArray(5), 1); false } catch (e: IllegalArgumentException) { true }, "rechaza bloque de tamaño incorrecto")
    // verificación tras escribir: el equipo recalcula 252-253
    val d = n.copyOf().also { it[252] = 1; it[253] = 2 }
    check(Interfaz.soloCambioEsperado(b, d, 3), "acepta que cambien los bytes recalculados")
    val malo = d.copyOf().also { it[100] = (it[100] + 1).toByte() }
    check(!Interfaz.soloCambioEsperado(b, malo, 3), "detecta otro byte cambiado")
    check(!Interfaz.soloCambioEsperado(b, b, 3), "detecta que no cambió la interfaz")

    // registro por serie
    var r = IfazRegistro.registrar(null, 3, 1000)
    check(r.ultima == 3 && r.habitual == 3 && r.hist.size == 1 && r.hist[0].origen == "primera", "primera lectura: USB queda como habitual")
    r = IfazRegistro.registrar(r, 3, 2000)
    check(r.hist.size == 1 && r.ts == 2000L, "misma interfaz: no se repite en el historial")
    r = IfazRegistro.registrar(r, 0, 3000, "fuera")
    check(r.ultima == 0 && r.habitual == 3 && r.hist.size == 2 && r.hist[1].origen == "fuera", "stand-alone: la habitual sigue siendo USB")
    r = IfazRegistro.registrar(r, 0, 3500)
    check(r.habitual == 3 && r.hist.size == 2, "sigue en stand-alone: nada nuevo")
    r = IfazRegistro.registrar(r, 2, 4000, "app")
    check(r.ultima == 2 && r.habitual == 2 && r.hist.last().origen == "app", "cambio por la app: nueva habitual")
    val r0 = IfazRegistro.registrar(null, 0, 10)
    check(r0.habitual == null && r0.ultima == 0, "primera lectura en stand-alone: no hay habitual")
    val j = IfazRegistro.fromJson(r.toJson())!!
    check(j.ultima == 2 && j.habitual == 2 && j.ts == 4000L && j.hist.size == r.hist.size && j.hist.last().origen == "app", "se guarda y se lee igual")
    check(IfazRegistro.fromJson(r0.toJson())!!.habitual == null, "habitual vacía sobrevive al guardado")
    check(IfazRegistro.fromJson("basura") == null && IfazRegistro.fromJson(null) == null && IfazRegistro.fromJson("") == null, "JSON malo = sin registro")
    var largo: IfazRegistro? = null
    for (i in 0 until 100) largo = IfazRegistro.registrar(largo, i % 4, i * 10L)
    check(largo!!.hist.size == IfazRegistro.MAX_HIST, "el historial tiene tope")
}
