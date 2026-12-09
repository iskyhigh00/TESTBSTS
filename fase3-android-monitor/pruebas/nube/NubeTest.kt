package cl.reabill.monitor
import android.content.Context

class Tel(val nombre: String) {
    val ctx = object : Context() {}
    val mda = MdaStore(ctx); val store = AccountingStore(ctx); val nube = Nube(ctx, mda, store)
}
fun chk(c: Boolean, m: String) { println((if (c) "OK    " else "FALLA ") + m); if (!c) throw AssertionError(m) }
fun lectura(ts: Long, acc: Int) = AccountingData(acc + 10, acc, 10, acc * 100.0 / (acc + 10), acc, acc, 0, 0, 0, ts)

fun main(args: Array<String>) {
    val url = args[0]
    BuildConfig.SUPA_URL = url; BuildConfig.SUPA_KEY = "KEY"
    val S1 = "90000000012"; val S2 = "90000000008"
    val a = Tel("A"); val b = Tel("B")
    a.nube.guardarCuenta("billmon@test", "ok"); b.nube.guardarCuenta("billmon@test", "ok")

    // A carga datos y sincroniza
    a.mda.setMda(S1, "100500")
    a.mda.setInfo(S1, "SCN8342U", "286108400", "523361403 v04.03.00")
    a.mda.setIfaz(S1, IfazRegistro.registrar(null, 3, 1000))
    a.store.save(S1, lectura(5000, 100)); a.store.save(S1, lectura(6000, 200))
    // el reporte semanal solo lo sube el admin (o REACBILL): los técnicos lo reciben
    val adm0 = Tel("ADM0"); adm0.nube.guardarCuenta("admin@robrist.app", "ok")
    adm0.mda.setWeekly(WeeklyData("18/10/2026", mapOf("100500" to 0.6), conteos = mapOf("100500" to (36 to 24))))
    a.mda.setMda("DEMO0000001", "100500")   // demo: no debe subir
    val r1 = a.nube.sincronizar()
    println("A1: ${r1.mensaje}")
    chk(r1.ok && r1.subidos >= 4, "A sube sus datos (${r1.subidos})")
    adm0.nube.sincronizar()

    // B (vacío) baja todo
    val r2 = b.nube.sincronizar()
    println("B1: ${r2.mensaje}")
    chk(r2.ok && r2.huboCambios, "B baja los datos")
    chk(b.mda.mda(S1) == "100500", "B: N° de máquina")
    chk(b.mda.info(S1)?.modelo == "SCN8342U" && b.mda.info(S1)?.billSet == "523361403 v04.03.00", "B: identidad")
    chk(b.mda.ifaz(S1)?.ultima == 3 && b.mda.ifaz(S1)?.habitual == 3, "B: interfaz")
    chk(b.store.history(S1).map { it.timestamp } == listOf(6000L, 5000L), "B: lecturas")
    chk(b.mda.weekly()?.pct("100500") == 0.6 && b.mda.weekly()?.conteo("100500") == (36 to 24), "B: reporte semanal con cantidades")
    chk(b.mda.mda("DEMO0000001") == null, "el demo no sube")

    // sin cambios: nada que subir ni bajar
    val r3 = b.nube.sincronizar()
    chk(r3.ok && r3.subidos == 0 && r3.mensaje == "Todo al día." , "B sin cambios: todo al día (${r3.mensaje} s=${r3.subidos})")

    // cambios cruzados
    b.mda.setMda(S2, "100501"); b.store.save(S2, lectura(7000, 50))
    Thread.sleep(5)
    a.mda.setIfaz(S1, IfazRegistro.registrar(a.mda.ifaz(S1), 0, 8000, "fuera"))
    b.mda.setIfaz(S1, IfazRegistro.registrar(b.mda.ifaz(S1), 2, 9000, "app"))
    a.store.save(S1, lectura(8500, 300))
    val rb = b.nube.sincronizar(); val ra = a.nube.sincronizar(); val rb2 = b.nube.sincronizar()
    println("cruce: B ${rb.mensaje} | A ${ra.mensaje} | B ${rb2.mensaje}")
    chk(a.mda.mda(S2) == "100501", "A recibe la máquina de B")
    chk(a.store.history(S2).size == 1, "A recibe la lectura de B")
    chk(b.store.history(S1).map { it.timestamp } == listOf(8500L, 6000L, 5000L), "B recibe la lectura nueva de A")

    // cambios del billetero (cam:): eventos inmutables que se suman entre teléfonos
    fun cfg(vararg p: Pair<Int, Int>): String { val z = ByteArray(544); p.forEach { z[it.first] = it.second.toByte() }; return z.joinToString("") { "%02x".format(it) } }
    val boot = "286098124286098124 v01.24.00"
    val e1 = a.nube.cambios.registrar(S1, CambiosStore.Estado(boot, "286108400", "523361403 v04.03.00", 2, cfg()), "Ana", 20000)
    chk(e1 != null && e1.txt == "Primera lectura", "cambios: la primera lectura se guarda")
    chk(a.nube.cambios.registrar(S1, CambiosStore.Estado(boot, "286108400", "523361403 v04.03.00", 2, cfg()), "Ana", 20500) == null, "cambios: igual a la última → no guarda nada")
    chk(a.nube.cambios.registrar(S1, CambiosStore.Estado(boot, "286108400", "523361403 v04.03.00", 2, cfg(252 to 7, 253 to 9)), "Ana", 20600) == null, "cambios: los bytes de suma (252-253) no cuentan")
    val e2 = a.nube.cambios.registrar(S1, CambiosStore.Estado(boot, "286109400", "523361403 v04.03.00", 1, cfg(16 to 1, 18 to 1, 528 to 255, 540 to 3)), "Ana", 21000)
    println("cambio: ${e2?.txt}")
    chk(e2 != null && e2.txt.contains("Aplicación 286108400 → 286109400") && e2.txt.contains("Interfaz EBDS / Serie → IGT Netplex") &&
        e2.txt.contains("bytes 18, 528, 540: 0, 0, 0 → 1, 255, 3"), "cambios: describe versión, interfaz y los bytes de configuración")
    chk(a.nube.cambios.registrar("DEMO0000001", CambiosStore.Estado(boot, "1", "2", 1, ""), "Ana", 22000) != null, "cambios: el demo se anota solo en local")
    a.nube.sincronizar(); b.nube.sincronizar()
    chk(b.nube.cambios.eventos(S1).map { it.t } == listOf(20000L, 21000L), "cambios: B recibe los eventos de A")
    chk(b.nube.cambios.series().none { it.startsWith("DEMO") }, "cambios: el demo no sube")
    chk(b.nube.cambios.ultimo(S1)?.app == "286109400" && b.nube.cambios.ultimo(S1)?.interfaz == 1, "cambios: B conoce el último estado")
    val e3 = b.nube.cambios.registrar(S1, CambiosStore.Estado(boot, "286109400", "510294354 v01.00.00", 1, cfg(16 to 1, 18 to 1, 528 to 255, 540 to 3)), "Beto", 23000)
    chk(e3 != null && e3.txt == "Bill-set 523361403 v04.03.00 → 510294354 v01.00.00", "cambios: B detecta el cambio de bill-set (${e3?.txt})")
    b.nube.sincronizar(); a.nube.sincronizar(); b.nube.sincronizar()
    chk(a.nube.cambios.eventos(S1).map { it.t } == listOf(20000L, 21000L, 23000L) && b.nube.cambios.eventos(S1).size == 3, "cambios: ambos quedan con los 3 eventos, sin duplicar")
    chk(a.nube.cambios.eventos(S1).last().por == "Beto", "cambios: cada evento conserva quién lo anotó")
    val ia = a.mda.ifaz(S1)!!; val ib = b.mda.ifaz(S1)!!
    chk(ia.hist.size == ib.hist.size && ia.hist.size == 3 && ia.ultima == ib.ultima && ia.habitual == ib.habitual, "interfaz: ambos quedan igual (${ia.hist.size} cambios, ultima ${ia.ultima}, habitual ${ia.habitual})")
    chk(ia.ultima == 2 && ia.habitual == 2, "interfaz: gana la lectura más nueva")

    // gana la hora más nueva y se propaga un borrado
    Thread.sleep(5); a.mda.setMda(S1, "100502"); a.nube.sincronizar(); b.nube.sincronizar()
    chk(b.mda.mda(S1) == "100502", "B recibe el cambio de máquina")
    Thread.sleep(5); b.mda.setMda(S1, null); b.nube.sincronizar(); a.nube.sincronizar()
    chk(a.mda.mda(S1) == null, "A recibe que se quitó la máquina")
    // cambio viejo no pisa uno nuevo: A escribe con hora vieja
    a.mda.setMdaConTs(S2, "100999", 5L)
    a.nube.sincronizar(); b.nube.sincronizar()
    chk(b.mda.mda(S2) == "100501", "un cambio viejo no pisa uno más nuevo")

    // etiquetas de intercambio (REACBILL escribe la fila etq:<id>; BILLMON la baja, imprime y marca como impresa)
    run {
        val reac = NubeHttp(url, "KEY"); reac.login("billmon@test", "ok")
        val v = org.json.JSONObject("""{"tipo":"intercambio","id":"1793000000000","estado":"pendiente","fecha":"2026-10-25","nota":"Sector 3","por":"Ricardo Obrist",
            "a":{"mda":"100403","loc":"S1","mod":"SC83","fw":"285336520","pct":79.13},"b":{"mda":"100500","loc":"S2","mod":"SC83","fw":"285336520","pct":69.79}}""")
        reac.subir(listOf(FilaNube("etq:1793000000000", v, 1793000000000L)), "Ricardo Obrist", true)
        val mdaAntes = a.mda.mdaSeries().size; val lecAntes = a.store.serials().size
        a.nube.sincronizar(); b.nube.sincronizar()
        val pa = a.nube.etq.pendientes(); val pb = b.nube.etq.pendientes()
        chk(pa.size == 1 && pb.size == 1, "etq: A y B reciben el intercambio pendiente")
        val e = pa[0]
        chk(e.a == "100403" && e.b == "100500" && e.detalle("27-10-2026") == "27-10-2026  Sector 3", "etq: datos (${e.a} ${e.b} '${e.detalle("27-10-2026")}')")
        val et = e.etiquetas("27-10-2026")
        chk(et.size == 2 && et[0][0].text == "100403 → 100500" && et[0][0].bold && et[1][0].text == "100500 → 100403" && et[0][1].text == "27-10-2026  Sector 3" && !et[0][1].bold, "etq: dos etiquetas (${et.map { it[0].text }})")
        chk(a.mda.mdaSeries().size == mdaAntes && a.store.serials().size == lecAntes && a.mda.mda("etq:1793000000000") == null, "etq: no toca mda/info/lec")
        // imprimir en A: queda «impresa» con hora nueva y B lo ve
        chk(a.nube.etq.marcarImpresa(e.id), "etq: marcar impresa")
        chk(a.nube.etq.ts(e.id) > 1793000000000L, "etq: hora nueva")
        val ra = a.nube.sincronizar(); b.nube.sincronizar()
        chk(ra.subidos >= 1, "etq: A sube el estado impresa (${ra.mensaje})")
        chk(a.nube.etq.pendientes().isEmpty() && b.nube.etq.pendientes().isEmpty(), "etq: ya no está pendiente en ningún teléfono")
        chk(b.nube.etq.valor(e.id)?.optString("estado") == "impresa" && b.nube.etq.valor(e.id)?.has("impresa") == true, "etq: B ve estado impresa")
        // un pendiente viejo que llega tarde no «des-imprime»
        reac.subir(listOf(FilaNube("etq:1793000000000", v, 1793000000000L)), "Ricardo Obrist", true)
        a.nube.sincronizar(); b.nube.sincronizar()
        chk(a.nube.etq.pendientes().isEmpty() && b.nube.etq.pendientes().isEmpty(), "etq: un pendiente viejo no pisa lo impreso")
    }

    // billeteros por revisar (REACBILL escribe rev:<mda> «pendiente»; BILLMON los revisa y sube «revisada»; la Bitácora marca «aplicada»)
    run {
        val reac = NubeHttp(url, "KEY"); reac.login("billmon@test", "ok")
        val t0 = System.currentTimeMillis() + 10_000_000L
        fun pend(mda: String, isla: String) = org.json.JSONObject("""{"tipo":"revision","estado":"pendiente","mda":"$mda","lista":"b","etiqueta":"Lista B","fecha":"2026-10-25","por":"Ricardo Obrist",
            "isla":"$isla","mod_maq":"X","mod":"Cashflow","fw":"285336520","pct":79.13}""")
        reac.subir(listOf(FilaNube("rev:100403", pend("100403", "20502"), t0), FilaNube("rev:100500", pend("100500", "10604"), t0)), "Ricardo Obrist", true)
        val mdaAntes = a.mda.mdaSeries().size; val lecAntes = a.store.serials().size
        a.nube.sincronizar(); b.nube.sincronizar()
        chk(a.nube.rev.pendientes().map { it.mda } == listOf("100500", "100403") && b.nube.rev.pendientes().size == 2, "rev: A y B reciben los 2 pendientes, ordenados por isla (${a.nube.rev.pendientes().map { it.mda }})")
        val r0 = a.nube.rev.pendientes()[1]
        chk(r0.isla == "20502" && r0.mod == "Cashflow" && r0.fw == "285336520" && r0.pct == 79.13 && r0.detalle == "isla 20502 · Cashflow · fw 285336520 · 79,1%", "rev: datos (${r0.detalle})")
        chk(a.mda.mdaSeries().size == mdaAntes && a.store.serials().size == lecAntes && a.mda.mda("rev:100403") == null, "rev: no toca mda/info/lec")
        // revisar en A: «lo cambié, nuevo», calibró y variant
        chk(!a.nube.rev.revisar("999999", RevDatos("x", false, false, false, false, false, false, "")), "rev: una máquina que no existe no se revisa")
        chk(a.nube.rev.revisar("100403", RevDatos("Rubén", true, false, true, false, true, false, "285336521", "Cashflow")), "rev: A revisa 100403")
        val ra = a.nube.sincronizar(); b.nube.sincronizar()
        chk(ra.subidos >= 1, "rev: A sube la revisión (${ra.mensaje})")
        chk(a.nube.rev.pendientes().map { it.mda } == listOf("100500") && b.nube.rev.pendientes().map { it.mda } == listOf("100500"), "rev: 100403 ya no está pendiente en ningún teléfono")
        val fila = reac.traer(null).first.first { it.clave == "rev:100403" }
        val v = fila.valor
        chk(v.optString("estado") == "revisada" && v.optLong("revisada") > 1793000000000L && v.optString("quien") == "Rubén" && v.optString("resultado") == "cambiado" && v.optString("tipo_cambio") == "nuevo", "rev: la nube ve lo contestado (${v})")
        chk(v.optBoolean("calibraste") && !v.optBoolean("limpiaste") && v.optBoolean("variant") && !v.optBoolean("pieza") && v.optString("firmware") == "285336521" && v.optString("modelo") == "Cashflow", "rev: banderas, firmware y modelo elegido")
        chk(v.optString("mod") == "Cashflow" && v.optString("tipo") == "revision" && fila.ts > t0, "rev: conserva los datos originales y la hora es nueva")
        // la Bitácora la marca «aplicada» (hora nueva): deja de ser pendiente y no vuelve
        reac.subir(listOf(FilaNube("rev:100403", org.json.JSONObject(v.toString()).put("estado", "aplicada").put("aplicada", fila.ts + 1), fila.ts + 1)), "Ricardo Obrist", true)
        a.nube.sincronizar(); b.nube.sincronizar()
        chk(a.nube.rev.valor("100403")?.optString("estado") == "aplicada" && a.nube.rev.pendientes().map { it.mda } == listOf("100500"), "rev: aplicada no es pendiente")
        // un «pendiente» viejo que llega tarde no «des-revisa»
        reac.subir(listOf(FilaNube("rev:100403", pend("100403", "20502"), t0)), "Ricardo Obrist", true)
        a.nube.sincronizar(); b.nube.sincronizar()
        chk(a.nube.rev.valor("100403")?.optString("estado") == "aplicada", "rev: un pendiente viejo no pisa lo revisado")
        // si REACBILL la manda otra vez (hora nueva), vuelve a quedar pendiente
        val t1 = System.currentTimeMillis() + 20_000_000L
        reac.subir(listOf(FilaNube("rev:100403", pend("100403", "20502"), t1)), "Ricardo Obrist", true)
        a.nube.sincronizar(); b.nube.sincronizar()
        chk(b.nube.rev.pendientes().map { it.mda }.toSet() == setOf("100403", "100500"), "rev: reenviada desde REACBILL vuelve a pendiente")
        // sin elegir modelo no se manda el campo; el de la lista de REACBILL queda como `modeloLista`
        chk(a.nube.rev.revisar("100500", RevDatos("Elena", false, false, false, false, false, false, "")), "rev: revisar sin modelo")
        chk(!a.nube.rev.valor("100500")!!.has("modelo") && a.nube.rev.valor("100500")!!.optString("resultado") == "mismo", "rev: sin modelo elegido no se manda")
        chk(Rev("1", "pendiente", "", "", "cashflow", "", null, "", "", 0).modeloLista == "Cashflow" && Rev("1", "pendiente", "", "", "—", "", null, "", "", 0).modeloLista == "", "rev: modeloLista")
        // «quien» se recuerda en el teléfono
        a.nube.rev.setQuien("  Elena  "); chk(a.nube.rev.quien() == "Elena", "rev: recuerda quién revisó")
        // la Bitácora elimina la lista (borra las filas): deja de verse como pendiente en todos los teléfonos
        fun borrar(k: String) { java.net.URL(url + "/__borrar?clave=" + java.net.URLEncoder.encode(k, "UTF-8")).readText() }
        val t2 = System.currentTimeMillis() + 30_000_000L
        reac.subir(listOf(FilaNube("rev:100777", pend("100777", "30101"), t2), FilaNube("rev:100888", pend("100888", "30102"), t2)), "Ricardo Obrist", true)
        a.nube.sincronizar(); b.nube.sincronizar()
        chk("100777" in a.nube.rev.pendientes().map { it.mda } && "100777" in b.nube.rev.pendientes().map { it.mda }, "rev borrada: primero está pendiente")
        borrar("rev:100777")
        a.nube.sincronizar(); b.nube.sincronizar()
        chk("100777" !in a.nube.rev.pendientes().map { it.mda } && "100777" !in b.nube.rev.pendientes().map { it.mda } && a.nube.rev.valor("100777") == null, "rev borrada: la Bitácora la borró y ya no aparece en A ni en B")
        chk("100888" in b.nube.rev.pendientes().map { it.mda } && "100403" in b.nube.rev.pendientes().map { it.mda }, "rev borrada: las demás siguen")
        // una revisión hecha aquí y aún sin subir NO se pierde aunque la fila ya no esté en la nube
        chk(a.nube.rev.revisar("100888", RevDatos("Elena", false, false, false, true, false, false, "")), "rev borrada: A revisa 100888")
        borrar("rev:100888")
        a.nube.sincronizar()
        chk(a.nube.rev.valor("100888")?.optString("estado") == "revisada" && reac.traer(null).first.any { it.clave == "rev:100888" && it.valor.optString("estado") == "revisada" }, "rev borrada: la revisión sin subir se conserva y se vuelve a subir")
        // último trabajo del historial de billeteros (la Bitácora escribe trab:<mda>; BILLMON solo lo lee)
        val t3 = System.currentTimeMillis() + 40_000_000L
        reac.subir(listOf(
            FilaNube("trab:100403", org.json.JSONObject("""{"ts":"2026-10-12T14:30:00.000Z","quien":"Elena Ibarra","resultado":"cambiado","tipo_cambio":"nuevo","firmware":"285336520","calibraste":true,"limpiaste":true,"n":3}"""), t3),
            FilaNube("trab:100500", org.json.JSONObject("""{"ts":"2026-10-01T09:00:00Z","quien":"Rubén Fuentes","resultado":"quitado","motivo":"x"}"""), t3),
            FilaNube("trab:100600", org.json.JSONObject("""{"ts":"2026-10-02T09:00:00Z","quien":"Omar Díaz","resultado":"trasladado","origenMda":"100111"}"""), t3)), "Ricardo Obrist", true)
        a.nube.sincronizar(); b.nube.sincronizar()
        val tr = a.nube.trab.leer("100403")
        chk(tr != null && tr.quien == "Elena Ibarra" && tr.total == 3 && tr.que == "Cambiado (nuevo) · fw 285336520 · se calibró, se limpió", "trab: A recibe el último trabajo (${tr?.que})")
        chk(b.nube.trab.leer("100403")?.quien == "Elena Ibarra", "trab: B también")
        chk(tr!!.fechaCorta == "12-10-2026", "trab: fecha corta (${tr.fechaCorta})")
        chk(a.nube.trab.leer("100500") == null, "trab: «quitado sin revisión» no cuenta como trabajo")
        chk(a.nube.trab.leer("100600")?.que == "Se le instaló el billetero de la MDA 100111", "trab: traslado")
        chk(a.nube.trab.leer("999999") == null, "trab: máquina sin historial no muestra nada")
        chk(a.mda.mdaSeries().size == mdaAntes && a.nube.rev.valor("100403")?.has("quien") != null, "trab: no toca mda ni rev")
        chk(reac.traer(null).first.first { it.clave == "trab:100403" }.valor.optString("quien") == "Elena Ibarra", "trab: BILLMON no reescribe la fila")
        borrar("trab:100600")
        a.nube.sincronizar()
        chk(a.nube.trab.leer("100600") == null && a.nube.trab.leer("100403") != null, "trab borrada: desaparece solo esa")
        // usuarios de la Bitácora: correo → nombre (la Bitácora escribe `usuarios`; BILLMON solo lo lee)
        val t4 = System.currentTimeMillis() + 50_000_000L
        chk(a.nube.nombre == null, "usuarios: sin la lista no se sabe el nombre")
        reac.subir(listOf(FilaNube("usuarios", org.json.JSONObject("""{"lista":[{"correo":"billmon@test","nombre":"Elena Ibarra","rol":"tecnico"},{"correo":"otro@x","nombre":"Rubén Fuentes","rol":"tecnico"}]}"""), t4)), "Ricardo Obrist", true)
        a.nube.sincronizar()
        chk(a.nube.nombre == "Elena Ibarra" && a.nube.usuarios.rolDe("OTRO@x") == "tecnico" && a.nube.usuarios.nombreDe("nadie@x") == null, "usuarios: nombre por correo (${a.nube.nombre})")
        val ul = a.nube.usuarios.lista()
        chk(ul.map { it.corto } == listOf("Elena", "Rubén"), "usuarios: nombres cortos (${ul.map { it.corto }})")
        reac.subir(listOf(FilaNube("usuarios", org.json.JSONObject("""{"lista":[{"correo":"e1@x","nombre":"Elena Ibarra"},{"correo":"e2@x","nombre":"Elena Soto"},{"correo":"r@x","nombre":"Rubén Fuentes"},{"correo":"E1@X","nombre":"Repetido"}]}"""), t4 + 1)), "Ricardo Obrist", true)
        a.nube.sincronizar()
        chk(a.nube.usuarios.lista().map { it.corto } == listOf("Elena I.", "Elena S.", "Rubén"), "usuarios: dos con el mismo nombre llevan inicial (${a.nube.usuarios.lista().map { it.corto }})")
        chk(reac.traer(null).first.first { it.clave == "usuarios" }.valor.optJSONArray("lista")!!.length() == 4, "usuarios: BILLMON no reescribe la lista")
        // cambiar de usuario en el mismo teléfono: lo propio del teléfono se conserva y se baja todo de nuevo para el usuario nuevo
        val ultAntes = a.nube.ultima
        a.nube.cambiarUsuario("billmon@test", "ok")
        val rr = a.nube.sincronizar()
        chk(rr.ok && a.nube.ultima >= ultAntes, "cambiarUsuario: sigue sincronizando (vuelve a bajar todo para el usuario nuevo) (${rr.mensaje})")
        // permisos y bill-sets compartidos: el admin decide, los técnicos reciben
        val adm = Tel("ADM"); adm.nube.guardarCuenta("admin@robrist.app", "ok")
        // para trabajar, un técnico necesita figurar en la lista de usuarios y que el admin ya haya publicado la configuración
        reac.subir(listOf(FilaNube("usuarios", org.json.JSONObject("""{"lista":[{"correo":"billmon@test","nombre":"Elena Ibarra","rol":"tecnico"}]}"""), t4 + 5)), "Ricardo Obrist", true)
        adm.nube.cfg.actualizarSiCambio(org.json.JSONObject("""{"etq":{"mm":40},"tema":"clasico"}"""))
        adm.nube.sincronizar(); a.nube.sincronizar(); b.nube.sincronizar()
        chk(a.nube.configuracionVerificada && a.nube.sesionLista && a.nube.acceso().puede(Proc.LEER) && a.nube.acceso().puede(Proc.IMPRIMIR), "sesión: el técnico queda listo (leer e imprimir por defecto)")
        chk(adm.nube.esAdmin && !a.nube.esAdmin, "roles: admin@ es admin; billmon@test es técnico")
        chk(!a.nube.acceso().puede(Proc.CALIBRAR) && !a.nube.acceso().puede(Proc.BILLSET) && adm.nube.acceso().puede(Proc.BORRAR), "roles: el técnico no puede calibrar ni cargar libre; el admin todo")
        val head = "CASHFLOW sc83 MEI # 255".map { listOf(0, it.code) }.flatten()
        val fake = ByteArray(63 * 1024 + 500) { i -> if (i < head.size) head[i].toByte() else 0 }
        adm.nube.bs.agregar("255_CLP.BIN", fake)
        adm.nube.sincronizar(); a.nube.sincronizar(); b.nube.sincronizar()
        chk(a.nube.bs.nombres() == listOf("255_CLP.BIN") && java.io.File(a.nube.bs.dir, "255_CLP.BIN").readBytes().contentEquals(fake) && b.nube.bs.nombres().size == 1, "bill-sets: el archivo del admin llega igual a los técnicos")
        chk(!a.nube.bs.probado("255_CLP.BIN", "SC8307"), "bill-sets: sin probar por el admin, el técnico no puede escribirlo")
        chk(adm.nube.bs.marcarProbado("255_CLP.BIN", "SC8307", "Ricardo") && !adm.nube.bs.marcarProbado("255_CLP.BIN", "SC8307", "Ricardo"), "bill-sets: el admin lo prueba una vez en un modelo")
        adm.nube.sincronizar(); a.nube.sincronizar()
        chk(a.nube.bs.probado("255_CLP.BIN", "sc8307") && !a.nube.bs.probado("255_CLP.BIN", "SCN8342U") && !a.nube.bs.probado("255_CLP.BIN", "—"), "bill-sets: probado en ese modelo y no en otro")
        a.nube.bs.aplicarBs("raro.bin", org.json.JSONObject().put("b64", java.util.Base64.getEncoder().encodeToString(ByteArray(10))), 1L)
        chk(a.nube.bs.nombres() == listOf("255_CLP.BIN"), "bill-sets: un archivo que no es bill-set no se guarda")
        chk(adm.nube.permisos.marcarHecho(Proc.CALIBRAR) && !adm.nube.permisos.marcarHecho(Proc.CALIBRAR), "permisos: el admin marca lo que ya hizo")
        adm.nube.permisos.autorizar("Billmon@Test", Proc.CALIBRAR, true); adm.nube.permisos.autorizar("billmon@test", Proc.BORRAR, true)
        adm.nube.sincronizar(); a.nube.sincronizar()
        chk(a.nube.acceso().puede(Proc.CALIBRAR) && !a.nube.acceso().puede(Proc.BORRAR) && !a.nube.acceso().puede(Proc.INTERFAZ), "permisos: autorizado y hecho = puede; autorizado sin hacer = no (${a.nube.permisos.valor()})")
        a.nube.permisos.autorizar("billmon@test", Proc.INTERFAZ, true); a.nube.permisos.marcarHecho(Proc.INTERFAZ)
        a.nube.sincronizar()
        chk(!(reac.traer(null).first.first { it.clave == "permisos" }.valor.toString().contains("interfaz")), "permisos: un técnico no sube permisos a la nube")
        adm.nube.bs.quitar("255_CLP.BIN"); adm.nube.sincronizar(); a.nube.sincronizar()
        chk(a.nube.bs.nombres().isEmpty() && adm.nube.bs.nombres().isEmpty(), "bill-sets: lo que el admin quita desaparece en los técnicos")
        // lo mismo con las etiquetas de intercambio
        reac.subir(listOf(FilaNube("etq:1793000000999", org.json.JSONObject("""{"tipo":"intercambio","id":"1793000000999","estado":"pendiente","fecha":"2026-10-25","nota":"x","a":{"mda":"100111"},"b":{"mda":"100222"}}"""), t2)), "Ricardo Obrist", true)
        a.nube.sincronizar(); b.nube.sincronizar()
        chk(a.nube.etq.pendientes().any { it.id == "1793000000999" }, "etq borrada: primero está pendiente")
        borrar("etq:1793000000999")
        a.nube.sincronizar(); b.nube.sincronizar()
        chk(a.nube.etq.pendientes().none { it.id == "1793000000999" } && b.nube.etq.pendientes().none { it.id == "1793000000999" }, "etq borrada: ya no aparece")
    }

    // el reporte semanal que publica REACBILL (formato reacbill-aceptacion v2) llega y se ve en BILLMON
    run {
        val reac = NubeHttp(url, "KEY"); reac.login("billmon@test", "ok")
        val rep = org.json.JSONObject("""{"formato":"reacbill-aceptacion","version":2,"semana":"2026-10-25","unidad":"porcentaje",
            "maquinas":[{"mda":"100403","aceptacion_billetes":79.13,"aceptacion_tarjetas":null,"billetes_aceptados":91,"billetes_rechazados":24},
                        {"mda":"100500","aceptacion_billetes":69.79,"aceptacion_tarjetas":55.0,"billetes_aceptados":67,"billetes_rechazados":29}]}""")
        reac.subir(listOf(FilaNube("semanal", org.json.JSONObject().put("w", rep), System.currentTimeMillis() + 3_600_000L)), "Ricardo Obrist", true)
        a.nube.sincronizar(); b.nube.sincronizar()
        for ((n, t) in listOf("A" to a, "B" to b)) {
            val w = t.mda.weekly()
            chk(w != null && w.fecha == "25/10/2026" && w.pct("100403") == 0.7913 && w.pct("100500") == 0.6979, "semanal REACBILL: $n ve la semana nueva (${w?.fecha})")
            chk(w?.conteo("100403") == (91 to 24), "semanal REACBILL: $n ve las cantidades")
        }
        // también como texto (otra forma de guardarlo) y una versión que no se conoce se ignora sin romper
        reac.subir(listOf(FilaNube("semanal", org.json.JSONObject().put("w", rep.put("version", 9).toString()), System.currentTimeMillis() + 7_200_000L)), "x", true)
        a.nube.sincronizar()
        chk(a.mda.weekly()?.fecha == "25/10/2026", "semanal REACBILL: una versión desconocida no pisa lo que hay")
    }

    // configuración compartida (cfg): la define el admin y llega a todos; los técnicos la replican y no la suben
    run {
        val adm = Tel("ADMCFG"); adm.nube.guardarCuenta("admin@robrist.app", "ok")
        val cfgA = org.json.JSONObject("""{"etq":{"mm":40,"scale":100,"campos":"mda,acep","imp":{"addr":"AA:BB","name":"P12_TEST"}},"tema":"premium"}""")
        chk(adm.nube.cfg.actualizarSiCambio(cfgA), "cfg: el admin guarda su configuración")
        chk(!adm.nube.cfg.actualizarSiCambio(org.json.JSONObject("""{"tema":"premium","etq":{"imp":{"name":"P12_TEST","addr":"AA:BB"},"campos":"mda,acep","scale":100,"mm":40}}""")), "cfg: el mismo contenido en otro orden no cuenta como cambio")
        adm.nube.sincronizar(); a.nube.sincronizar(); b.nube.sincronizar()
        chk(b.nube.cfg.valor()?.optJSONObject("etq")?.optInt("mm") == 40 && b.nube.cfg.valor()?.optString("tema") == "premium" && a.nube.cfg.valor()?.optJSONObject("etq")?.optJSONObject("imp")?.optString("addr") == "AA:BB", "cfg: los técnicos reciben la configuración (con la impresora)")
        chk(!b.nube.cfg.actualizarSiCambio(b.nube.cfg.valor()!!), "cfg: lo recibido no se vuelve a publicar (sin ciclos)")
        // un técnico que cambia su copia local NO la sube: la nube sigue con la del admin
        Thread.sleep(5)
        b.nube.cfg.actualizarSiCambio(org.json.JSONObject("""{"etq":{"mm":99},"tema":"clasico"}"""))
        b.nube.sincronizar(); adm.nube.sincronizar()
        chk(adm.nube.cfg.valor()?.optJSONObject("etq")?.optInt("mm") == 40, "cfg: lo que cambia un técnico no se sube")
        // el admin cambia el largo: los técnicos lo reciben
        Thread.sleep(5)
        chk(adm.nube.cfg.actualizarSiCambio(org.json.JSONObject("""{"etq":{"mm":60,"scale":100,"campos":"mda,acep"},"tema":"premium"}""")), "cfg: el admin cambia el largo")
        adm.nube.sincronizar(); a.nube.sincronizar(); b.nube.sincronizar()
        chk(a.nube.cfg.valor()?.optJSONObject("etq")?.optInt("mm") == 60 && b.nube.cfg.valor()?.optJSONObject("etq")?.optInt("mm") == 60, "cfg: los técnicos reciben el cambio del admin (aun con una copia local distinta)")
        // un teléfono nuevo baja lo que ya hay
        val g = Tel("G"); g.nube.guardarCuenta("billmon@test", "ok"); g.nube.sincronizar()
        chk(g.nube.cfg.valor()?.optJSONObject("etq")?.optInt("mm") == 60 && g.nube.cfg.ts() == a.nube.cfg.ts(), "cfg: un teléfono nuevo recibe la configuración vigente")
        // un cambio con hora vieja no pisa uno nuevo
        val reac = NubeHttp(url, "KEY"); reac.login("billmon@test", "ok")
        reac.subir(listOf(FilaNube("cfg", org.json.JSONObject("""{"etq":{"mm":10}}"""), 5L)), "x", true)
        a.nube.sincronizar()
        chk(a.nube.cfg.valor()?.optJSONObject("etq")?.optInt("mm") == 60, "cfg: una configuración vieja no pisa la nueva")
    }

    // lo que se añadió al revisar el código de GPT: permisos por defecto, sesión recordada, paginación estable y autoría
    run {
        val adm = Tel("ADMX"); adm.nube.guardarCuenta("admin@robrist.app", "ok")
        val tec = Tel("TECX"); tec.nube.guardarCuenta("billmon@test", "ok")
        val reac = NubeHttp(url, "KEY"); reac.login("billmon@test", "ok")
        val tx = System.currentTimeMillis() + 90_000_000L
        reac.subir(listOf(FilaNube("usuarios", org.json.JSONObject("""{"lista":[{"correo":"billmon@test","nombre":"Elena Ibarra","rol":"tecnico"}]}"""), tx)), "x", true)
        adm.nube.cfg.actualizarSiCambio(org.json.JSONObject("""{"etq":{"mm":40,"addr":"AA:BB","pname":"P12"},"tema":"clasico"}"""))
        adm.nube.sincronizar(); tec.nube.sincronizar()
        // lectura e impresión: permitidas por defecto, el admin puede quitarlas a un técnico
        chk(tec.nube.permisos.permitidos("nuevo@test") == setOf(Proc.LEER, Proc.IMPRIMIR) && tec.nube.acceso().puede(Proc.LEER) && tec.nube.acceso().puede(Proc.IMPRIMIR), "permisos: por defecto un técnico nuevo lee e imprime")
        adm.nube.permisos.autorizar("billmon@test", Proc.LEER, false)
        adm.nube.sincronizar(); tec.nube.sincronizar()
        chk(!tec.nube.acceso().puede(Proc.LEER) && tec.nube.acceso().puede(Proc.IMPRIMIR), "permisos: el admin le quita leer y solo imprime")
        adm.nube.permisos.autorizar("billmon@test", Proc.LEER, true)
        adm.nube.sincronizar(); tec.nube.sincronizar()
        chk(tec.nube.acceso().puede(Proc.LEER), "permisos: se lo devuelve")
        // sesión recordada: al reabrir la app sin internet sigue lista
        val reabierta = Nube(tec.ctx, tec.mda, tec.store)
        chk(reabierta.sesionLista && reabierta.acceso().puede(Proc.LEER), "sesión: se recuerda para trabajar sin internet")
        tec.nube.cambiarUsuario("billmon@test", "ok")
        chk(!Nube(tec.ctx, tec.mda, tec.store).sesionLista, "sesión: al cambiar de usuario hay que volver a verificar")
        tec.nube.sincronizar()
        // paginación por posición: con páginas de 2 se leen todas las filas, una sola vez
        val todas = reac.traer(null, pagina = 100).first.map { it.clave }
        val pag = reac.traer(null, pagina = 2).first.map { it.clave }
        chk(pag.size == pag.toSet().size && pag.toSet() == todas.toSet(), "paginación: páginas de 2 traen las ${todas.size} filas sin repetir ni perder")
        chk(reac.traer(null, pagina = 2).first.all { it.por != null }, "paginación: cada fila trae quién la subió")
        // registro del teléfono: sube a la nube pero no se baja a los demás
        tec.nube.registros.actualizar("billmon@test:2026-11-01", org.json.JSONObject().put("correo", "billmon@test").put("lineas", org.json.JSONArray().put("2026-11-01 10:00:00\tHola")))
        chk(!tec.nube.registros.actualizar("billmon@test:2026-11-01", org.json.JSONObject().put("lineas", org.json.JSONArray().put("2026-11-01 10:00:00\tHola")).put("correo", "billmon@test")), "registro: lo mismo no cuenta como cambio")
        val rReg = tec.nube.sincronizar()
        chk(rReg.subidos == 0, "registro: no cuenta como «subió» (${rReg.mensaje})")
        chk("reg:billmon@test:2026-11-01" in reac.claves("reg:"), "registro: sube a la nube")
        chk(reac.traer(null).first.none { it.clave.startsWith("reg:") }, "registro: no se baja a los demás teléfonos")
        tec.nube.registros.purgar("2026-11-02")
        chk(tec.nube.registros.ids().isEmpty(), "registro: se olvidan los días viejos")
        // autoría: lo que hizo un usuario y quedó sin subir sale a su nombre aunque entre otro usuario
        val S9 = "90000000010"
        tec.mda.setMda(S9, "100777")
        adm.mda.setMda("90000000009", "100778")
        tec.nube.cambiarUsuario("admin@robrist.app", "ok")   // entra el admin en el mismo teléfono con la lectura del técnico sin subir
        tec.nube.sincronizar()
        val fila = reac.traer(null).first.first { it.clave == "mda:$S9" }
        chk(fila.por == "billmon@test", "autoría: el N° de máquina queda a nombre de quien lo anotó (${fila.por})")
    }

    // el admin borra la lista de billeteros por revisar: desaparece de la nube y de los teléfonos
    run {
        val adm = Tel("ADMDEL"); adm.nube.guardarCuenta("admin@robrist.app", "ok")
        val tec = Tel("TECDEL"); tec.nube.guardarCuenta("billmon@test", "ok")
        val reac = NubeHttp(url, "KEY"); reac.login("billmon@test", "ok")
        val td = System.currentTimeMillis() + 120_000_000L
        fun fila(m: String, e: String) = FilaNube("rev:$m", org.json.JSONObject("""{"tipo":"revision","estado":"$e","mda":"$m","isla":"20101"}"""), td)
        reac.subir(listOf(fila("109001", "pendiente"), fila("109002", "pendiente"), fila("109003", "aplicada")), "x", true)
        adm.nube.sincronizar(); tec.nube.sincronizar()
        chk(tec.nube.rev.pendientes().map { it.mda }.containsAll(listOf("109001", "109002")), "borrar lista: los pendientes están en el teléfono")
        chk(tec.nube.borrarPendientesRev() == "Solo el admin puede borrar la lista.", "borrar lista: un técnico no puede")
        chk(adm.nube.borrarPendientesRev() == null, "borrar lista: el admin la borra")
        chk("rev:109001" !in reac.claves("rev:") && "rev:109002" !in reac.claves("rev:") && "rev:109003" in reac.claves("rev:"), "borrar lista: en la nube solo quedan los que no estaban pendientes")
        tec.nube.sincronizar()
        chk(tec.nube.rev.pendientes().none { it.mda == "109001" || it.mda == "109002" } && adm.nube.rev.pendientes().isEmpty(), "borrar lista: desaparecen en los teléfonos")
    }

    // tramas USB en la nube: las sube cualquier teléfono, no se bajan a los demás y solo el admin arma el ZIP
    run {
        val tec = Tel("TRT"); tec.nube.guardarCuenta("billmon@test", "ok")
        val gz = { txt: String -> val bo = java.io.ByteArrayOutputStream(); java.util.zip.GZIPOutputStream(bo).use { it.write(txt.toByteArray()) }; java.util.Base64.getEncoder().encodeToString(bo.toByteArray()) }
        fun v(serie: String, modelo: String, txt: String) = org.json.JSONObject().put("serie", serie).put("modelo", modelo).put("archivo", "20261119-135000-123_${modelo}_$serie.txt")
            .put("tam", txt.length).put("tramas", 3).put("gz", gz(txt))
        chk(tec.nube.subirTrama("tr:aaaa1111:20261119-135000-123_SCN8347_90000000002", v("90000000002", "SCN8347", "1 OUT 0102\n2 IN 0a0b\n"), 1793000010000L) == null, "tramas: el técnico sube una sesión")
        chk(tec.nube.subirTrama("tr:aaaa1111:20261119-135000-123_SCN8347_90000000002", v("90000000002", "SCN8347", "OTRO TEXTO"), 1793000020000L) == null, "tramas: subirla otra vez no da error")
        chk(tec.nube.subirTrama("tr:bbbb2222:20261119-140000-456_SC8307_90000000003", v("90000000003", "SC8307", "9 OUT ff\n"), 1793000030000L) == null, "tramas: otro teléfono sube otra sesión")
        val bajo = Tel("TRB"); bajo.nube.guardarCuenta("billmon@test", "ok")
        val rb = bajo.nube.sincronizar()
        chk(rb.ok && bajo.nube.registros.ids().none { it.startsWith("tr:") } && bajo.mda.mda("90000000002") == null, "tramas: la sincronización normal NO las baja a los demás teléfonos")
        val admT = Tel("TRA"); admT.nube.guardarCuenta("admin@robrist.app", "ok")
        val zip = java.io.ByteArrayOutputStream(); val prog = ArrayList<String>()
        val err = admT.nube.bajarTramasZip(zip) { i, t -> prog.add("$i/$t") }
        chk(err == null, "tramas: el admin arma el ZIP ($err)")
        val zin = java.util.zip.ZipInputStream(zip.toByteArray().inputStream()); val ent = LinkedHashMap<String, String>(); var en = zin.nextEntry
        while (en != null) { ent[en.name] = zin.readBytes().toString(Charsets.UTF_8); en = zin.nextEntry }
        chk(ent.keys.contains("INDICE.txt") && ent["INDICE.txt"]!!.contains("SCN8347") && ent["INDICE.txt"]!!.contains("SC8307"), "tramas: el ZIP trae el índice con las dos sesiones")
        chk(ent["90000000002/aaaa1111_20261119-135000-123_SCN8347_90000000002.txt"] == "1 OUT 0102\n2 IN 0a0b\n" && ent.keys.any { it.startsWith("90000000003/bbbb2222_") }, "tramas: una carpeta por serie y el texto vuelve idéntico (${ent.keys})")
        chk(prog.isNotEmpty() && prog.last() == "2/2", "tramas: avisa el avance (${prog})")
        chk(tec.nube.bajarTramasZip(java.io.ByteArrayOutputStream()) == "Solo el admin puede bajar las tramas.", "tramas: un técnico no puede bajarlas")
        // catálogo de máquinas de la Bitácora: la fila «maquinas» llega a los teléfonos y da el modelo y juego por MDA
        val bit = NubeHttp(url, "KEY"); bit.login("admin@robrist.app", "ok")
        bit.subir(listOf(FilaNube("maquinas", org.json.JSONObject("""{"lista":[{"m":"100268","mo":"G20","j":"Fortuna","f":"AGS","p":"A201"},{"m":"100300","mo":"Trimline","j":"","f":"IGT","p":"B105"}]}"""), 1793000050000L)), "Ricardo Obrist", true)
        val mq = Tel("MQ"); mq.nube.guardarCuenta("billmon@test", "ok"); mq.nube.sincronizar()
        chk(mq.nube.maquinas.cantidad() == 0, "máquinas: un técnico NO baja el catálogo (cuida el egress)")
        val mqa = Tel("MQA"); mqa.nube.guardarCuenta("admin@robrist.app", "ok"); mqa.nube.sincronizar()
        chk(mqa.nube.maquinas.resumen("100268") == "Fortuna · G20 (AGS)" && mqa.nube.maquinas.de("100300")?.posicion == "B105" && mqa.nube.maquinas.resumen("999999") == null, "máquinas: el admin recibe el catálogo (${mqa.nube.maquinas.resumen("100268")})")
        chk(mqa.nube.maquinas.cantidad() == 2 && mqa.nube.maquinas.resumen("100300") == "Trimline (IGT)", "máquinas: sin juego se muestra el modelo y el fabricante")
        val rm = mqa.nube.sincronizar()
        chk(rm.ok && rm.subidos == 0, "máquinas: el catálogo no se vuelve a subir desde el teléfono (${rm.mensaje})")
        // «lo nuevo»: tras una descarga (también la de «todo») no hay nada nuevo; al subir otra sesión trae solo esa
        val zn1 = java.io.ByteArrayOutputStream(); val e1 = admT.nube.bajarTramasZip(zn1, true)
        chk(e1 != null && e1.startsWith("No hay tramas nuevas"), "tramas: tras bajar todo, «lo nuevo» dice que no hay nada nuevo (${e1})")
        tec.nube.subirTrama("tr:dddd4444:20261120-100000-111_SCN8347_nueva1", org.json.JSONObject().put("serie", "nueva1").put("modelo", "SCN8347").put("archivo", "20261120-100000-111_SCN8347_nueva1.txt").put("tam", 5).put("tramas", 1).put("gz", java.util.Base64.getEncoder().encodeToString(java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write("y".toByteArray()) } }.toByteArray())), System.currentTimeMillis() + 1000)
        val zn3 = java.io.ByteArrayOutputStream(); val e3 = admT.nube.bajarTramasZip(zn3, true)
        val nombres3 = java.util.zip.ZipInputStream(zn3.toByteArray().inputStream()).let { zi -> val l = ArrayList<String>(); var en = zi.nextEntry; while (en != null) { l.add(en.name); en = zi.nextEntry }; l }
        chk(e3 == null && nombres3.size == 2 && nombres3.any { it.startsWith("nueva1/") }, "tramas: tras subir otra sesión «lo nuevo» trae solo esa ($nombres3)")
        // las tramas llevan MDA y máquina en el índice
        tec.nube.subirTrama("tr:cccc3333:20261119-150000-789_SCN8347_90000000002b", org.json.JSONObject().put("serie", "90000000002b").put("modelo", "SCN8347").put("archivo", "20261119-150000-789_SCN8347_90000000002b.txt").put("tam", 5).put("tramas", 1).put("mda", "100268").put("maq", "Fortuna · G20 (AGS)").put("gz", java.util.Base64.getEncoder().encodeToString(java.io.ByteArrayOutputStream().also { o -> java.util.zip.GZIPOutputStream(o).use { it.write("x".toByteArray()) } }.toByteArray())), 1793000060000L)
        val zip2 = java.io.ByteArrayOutputStream(); admT.nube.bajarTramasZip(zip2)
        val ind = java.util.zip.ZipInputStream(zip2.toByteArray().inputStream()).let { zi -> var e2 = zi.nextEntry; var txt = ""; while (e2 != null) { if (e2.name == "INDICE.txt") txt = zi.readBytes().toString(Charsets.UTF_8); e2 = zi.nextEntry }; txt }
        chk(ind.contains("| 100268 | Fortuna · G20 (AGS) |") && ind.contains("ORIGEN: NUBE") && ind.contains("Por usuario:") && ind.contains("fecha-hora | modelo | serie | MDA | máquina | usuario"), "tramas: el índice trae MDA y máquina")
    }

    // diagnósticos: los suben los teléfonos, NO se bajan a los demás y solo el admin arma el CSV
    run {
        val tec = Tel("DGT"); tec.nube.guardarCuenta("billmon@test", "ok")
        fun dg(serie: String, sensor: Int) = org.json.JSONObject().put("serie", serie).put("mda", "100268").put("maq", "Fortuna · G20 (AGS)").put("modelo", "SCN8347").put("app", "286108400").put("bs", "403")
            .put("sensor", sensor).put("umbral", 4000).put("a", 899).put("c", 156).put("e", 11).put("f", 99).put("ok", true).put("vida", 91.5).put("rec", org.json.JSONObject.NULL).put("sis", 90.1)
            .put("ver", "3.2.0").put("auto", true).put("t", 1793000100000L).put("usuario", "Carlos")
        chk(tec.nube.subirTrama("dg:90000000002:20261128-101500", dg("90000000002", 32272), 1793000100000L) == null, "diagnósticos: el técnico sube uno")
        chk(tec.nube.subirTrama("dg:90000000003:20261128-102500", dg("90000000003", 30000), 1793000110000L) == null, "diagnósticos: otro billetero")
        val otro = Tel("DGB"); otro.nube.guardarCuenta("billmon@test", "ok")
        val ro = otro.nube.sincronizar()
        chk(ro.ok && otro.nube.registros.ids().none { it.startsWith("dg:") }, "diagnósticos: la sincronización normal NO los baja a los demás teléfonos")
        chk(otro.nube.bajarDiagnosticosCsv(java.io.ByteArrayOutputStream()) == "Solo el admin puede bajar los diagnósticos.", "diagnósticos: un técnico no puede bajarlos")
        val adm = Tel("DGA"); adm.nube.guardarCuenta("admin@robrist.app", "ok")
        val bo = java.io.ByteArrayOutputStream()
        chk(adm.nube.bajarDiagnosticosCsv(bo) == null, "diagnósticos: el admin arma el CSV")
        val lin = bo.toString("UTF-8").trimEnd().split("\n")
        chk(lin.size == 3 && lin[0].contains("sensor;umbral;A;C;E;F") && lin[1].contains("\"90000000002\"") && lin[1].contains(";32272;4000;899;156;11;99;91.5;;90.1;true;true;") && lin[2].contains(";30000;"), "diagnósticos: CSV con una fila por diagnóstico y campos vacíos en lo que no hay (${lin.size} líneas)")
    }

    // cambio de billetero: arma la fila rev «revisada» (nuevo/usado, serie nueva y anterior) y llega a otro teléfono
    run {
        val t = Tel("CB1"); t.nube.guardarCuenta("billmon@test", "ok")
        t.nube.rev.cambio("100148", "Ricardo", true, "403", "Advance", "90000000006", "90000000001")
        val v = t.nube.rev.valor("100148")!!
        chk(v.optString("estado") == "revisada" && v.optString("resultado") == "cambiado" && v.optString("tipo_cambio") == "usado" && v.optString("serie") == "90000000006" &&
            v.optString("serie_ant") == "90000000001" && v.optString("firmware") == "403" && v.optString("modelo") == "Advance" && v.optLong("revisada") > 0 && v.optString("origen") == "billmon-cambio", "cambio de billetero: fila rev revisada con serie y serie anterior")
        t.nube.rev.put("100149", org.json.JSONObject().put("tipo", "revision").put("estado", "pendiente").put("mda", "100149").put("isla", "20108").put("mod", "Advance"), 1000L)
        t.nube.rev.cambio("100149", "Ricardo", false, "", "", "90000000005", "")
        val v2 = t.nube.rev.valor("100149")!!
        chk(v2.optString("isla") == "20108" && v2.optString("estado") == "revisada" && v2.optString("tipo_cambio") == "nuevo" && t.nube.rev.pendientes().none { it.mda == "100149" || it.mda == "100148" }, "cambio de billetero: si estaba pendiente conserva la isla y sale de pendientes")
        val rs = t.nube.sincronizar()
        val o = Tel("CB2"); o.nube.guardarCuenta("billmon@test", "ok"); o.nube.sincronizar()
        chk(rs.ok && o.nube.rev.valor("100148")?.optString("serie_ant") == "90000000001", "cambio de billetero: la fila llega a otro teléfono")
    }

    // revisiones repetidas de la misma MDA antes de que la Bitácora importe la anterior: se juntan, no se pierde nada
    run {
        val t = Tel("RV1"); t.nube.guardarCuenta("billmon@test", "ok")
        t.nube.rev.put("100300", org.json.JSONObject().put("tipo", "revision").put("estado", "pendiente").put("mda", "100300").put("isla", "20108"), 1000L)
        t.nube.rev.revisar("100300", RevDatos("Ana", false, false, true, false, false, false, "403", "Advance"), 5000L)
        t.nube.rev.revisar("100300", RevDatos("Beto", true, false, false, true, false, false, "", ""), 6000L)
        val v = t.nube.rev.valor("100300")!!
        chk(v.optString("resultado") == "cambiado" && v.optString("tipo_cambio") == "nuevo" && v.optBoolean("calibraste") && v.optBoolean("limpiaste") &&
            v.optString("firmware") == "403" && v.optString("modelo") == "Advance" && v.optString("quien") == "Ana y Beto" && v.optInt("revisiones") == 2 && v.optString("isla") == "20108" && v.optLong("revisada") == 6000L,
            "revisiones repetidas: se juntan (cambió + calibró + limpió, bill-set y modelo conservados, los dos nombres, 2 revisiones)")
        t.nube.rev.revisar("100300", RevDatos("Ana", false, false, false, false, false, false, "", ""), 7000L)
        val v2 = t.nube.rev.valor("100300")!!
        chk(v2.optString("resultado") == "cambiado" && v2.optInt("revisiones") == 3 && v2.optString("quien").length <= 40, "una tercera revisión «sin cambios» no borra el cambio anterior")
        t.nube.rev.put("100300", org.json.JSONObject(v2.toString()).put("estado", "aplicada"), 8000L)
        t.nube.rev.revisar("100300", RevDatos("Cami", false, false, false, false, false, false, "", ""), 9000L)
        val v3 = t.nube.rev.valor("100300")!!
        chk(v3.optString("resultado") == "mismo" && v3.optInt("revisiones") == 1 && v3.optString("quien") == "Cami" && !v3.optBoolean("calibraste"), "cuando la Bitácora ya importó la anterior, la nueva revisión empieza de cero")
        t.nube.rev.put("100301", org.json.JSONObject().put("tipo", "revision").put("estado", "pendiente").put("mda", "100301"), 1000L)
        t.nube.rev.cambio("100301", "Ana", false, "403", "Advance", "900000000020", "900000000010", 5000L)
        t.nube.rev.cambio("100301", "Ana", true, "403", "Advance", "900000000030", "900000000020", 6000L)
        val c = t.nube.rev.valor("100301")!!
        chk(c.optString("serie") == "900000000030" && c.optString("serie_ant") == "900000000010" && c.optString("tipo_cambio") == "usado", "dos cambios seguidos de billetero: queda el original como anterior y el último como nuevo")
    }

    // errores
    val c = Tel("C"); c.nube.guardarCuenta("billmon@test", "mala")
    val rc = c.nube.sincronizar()
    chk(!rc.ok && rc.mensaje == "Correo o clave incorrectos.", "clave mala: '${rc.mensaje}'")
    chk(c.nube.probarCuenta("billmon@test", "ok") == null && c.nube.probarCuenta("x@y", "z") == "Correo o clave incorrectos.", "probarCuenta")
    // la app exige un usuario propio: sin cuenta, con la cuenta compartida de antes o con una clave que ya no entra, se pide de nuevo
    chk(Tel("SIN").nube.requiereUsuario, "usuario: sin cuenta se exige")
    val leg = Tel("LEG"); leg.nube.guardarCuenta("Billmon@Robrist.app", "ok")
    chk(leg.nube.requiereUsuario, "usuario: la cuenta compartida de antes ya no vale")
    chk(c.nube.requiereUsuario, "usuario: una clave guardada que ya no entra se vuelve a pedir")
    c.nube.cambiarUsuario("billmon@test", "ok")
    chk(!c.nube.requiereUsuario && c.nube.sincronizar().ok, "usuario: al entrar con la clave buena ya no se exige")
    chk(!a.nube.requiereUsuario, "usuario: con cuenta propia que entra, se usa normal")
    val d = Tel("D"); d.nube.guardarCuenta("billmon@test", "ok")
    val rd = d.nube.sincronizar().also { println("D: ${it.mensaje}") }
    chk(rd.ok, "D baja todo en limpio")
    chk(d.mda.mda(S2) == "100501" && d.store.history(S1).size == 3, "D tiene lo mismo")
    BuildConfig.SUPA_URL = "http://127.0.0.1:1"
    val e = Tel("E"); e.nube.guardarCuenta("billmon@test", "ok")
    val re = e.nube.sincronizar()
    chk(!re.ok && re.mensaje.startsWith("Sin conexión"), "sin servidor: '${re.mensaje}'")
    BuildConfig.SUPA_URL = url
    println("NUBE OK")
}
