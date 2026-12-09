package cl.reabill.monitor

fun testWeekly() {
    check(Mda.norm("500") == "100500" && Mda.norm("0500") == "100500" && Mda.norm("100500") == "100500" && Mda.norm("MDA 100500") == "100500", "MDA: 500, 0500 y 100500 son la misma máquina")
    check(Mda.norm("") == null && Mda.norm("abc") == null && Mda.norm(null) == null, "MDA: sin dígitos = null")

    // Exportación de la Bitácora (config.termoplanoPct)
    val bit = """{"config":{"x":1,"termoplanoPct":{"fecha":"21/09/2026","datos":{"100500":[0.99,null],"100501":[0.7,0.5],"300":[0.8123,null],"100502":[null,0.9]},
        "semanas":["14-09","21-09"],"hist":{"100500":[null,[0.99,null]],"100501":[[0.65,null],[0.7,0.5]]}}},"team":[]}"""
    val w = WeeklyImport.parse(bit)
    check(w.fecha == "21/09/2026", "semanal: fecha de la Bitácora")
    check(w.pct("100500") == 0.99 && w.pct("100501") == 0.7, "semanal: % de billetes por MDA")
    check(w.pct("300") == 0.8123 && w.pct("100300") == 0.8123, "semanal: la clave '300' se normaliza a 100300")
    check(w.pct("100502") == null && w.pct("999999") == null, "semanal: sin dato de billetes = null")
    check(w.semanas == listOf("14-09", "21-09") && w.hist["100501"] == listOf(0.65, 0.7) && w.hist["100500"] == listOf(null, 0.99), "semanal: historial por semana")
    // ida y vuelta por JSON interno
    val r = WeeklyData.fromJson(w.toJson())
    check(r != null && r.fecha == w.fecha && r.datos == w.datos && r.hist == w.hist, "semanal: guardar y leer devuelve lo mismo")
    check(WeeklyData.fromJson(null) == null && WeeklyData.fromJson("basura") == null, "semanal: guardado dañado = null")

    // solo el objeto termoplanoPct y valores en porcentaje
    val sol = WeeklyImport.parse("""{"fecha":"01/10/2026","datos":{"100700":[98.4,null]}}""")
    check(sol.pct("100700") == 0.984, "semanal: valores mayores a 1 se toman como porcentaje")

    // CSV / texto
    val csv = "Semana: 28/09/2026\nMDA;% aceptación\n100500;98,4 %\n501;97.5\n502\t0,91\nbasura\n503;abc\n504;250\n"
    val c = WeeklyImport.parse(csv)
    check(c.fecha == "28/09/2026", "csv: fecha de la línea 'Semana:'")
    check(c.pct("100500") == 0.984 && c.pct("501") == 0.975 && c.pct("502") == 0.91, "csv: coma decimal, punto y tabulación")
    check(c.pct("503") == null && c.pct("504") == null && c.datos.size == 3, "csv: ignora filas mal formadas o fuera de rango")
    check(WeeklyImport.parse("500,98,4\n501,0.9").let { it.pct("500") == 0.984 && it.pct("501") == 0.9 }, "csv: separador coma")

    fun falla(t: String, e: String) { val x = try { WeeklyImport.parse(t); null } catch (ex: Exception) { ex }; check(x != null, "rechaza $e (${x?.message?.take(40)})") }
    falla("", "archivo vacío")
    falla("   \n ", "solo espacios")
    falla("""{"config":{"x":1}}""", "JSON sin reporte semanal")
    falla("hola\nmundo", "texto sin líneas MDA;%")
    falla("[1,2]", "JSON que no es objeto")

    // respaldo con N° de máquina
    val mda = mapOf("90000000011" to "100500", "90000000007" to "100777")
    val json = Backup.build(emptyMap(), emptyList(), "1.11.0", 0, mda)
    check(Backup.parse(json).mda == mda, "respaldo: N° de máquina ida y vuelta")
    check(Backup.parse(Backup.build(emptyMap(), emptyList(), "1.11.0", 0)).mda.isEmpty(), "respaldo sin MDA es válido")
    check(Backup.parse("""{"formato":"billmon-respaldo","version":1,"mda":{"A":"500","":"1","—":"2","B":"x","C":7}}""").mda == mapOf("A" to "100500", "C" to "100007"), "respaldo: MDA mal formado se ignora o se normaliza")
    check(Backup.mergeMda(mapOf("A" to "100500"), mapOf("A" to "100999", "B" to "100600")) == mapOf("A" to "100500", "B" to "100600"), "respaldo: el MDA local gana sobre el importado")

    // Formato oficial reacbill-aceptacion v1
    val ofi = """{"formato":"reacbill-aceptacion","version":1,"semana":"2026-10-18","generado":"2026-10-22T04:12:00.000Z","unidad":"porcentaje",
        "maquinas":[{"mda":"100239","aceptacion_billetes":72.39,"aceptacion_tarjetas":null},{"mda":"100844","aceptacion_billetes":85.26,"aceptacion_tarjetas":92.1},
        {"mda":"100900","aceptacion_billetes":null,"aceptacion_tarjetas":50.0},{"mda":"100901","aceptacion_billetes":0.5},{"mda":"100902","aceptacion_billetes":100},
        {"mda":"100903","aceptacion_billetes":150},{"mda":"basura","aceptacion_billetes":90}]}"""
    val r2 = WeeklyImport.parse(ofi)
    check(r2.fecha == "18/10/2026", "oficial: semana AAAA-MM-DD se muestra como DD/MM/AAAA (${r2.fecha})")
    check(r2.pct("100239") == 0.7239 && r2.pct("100844") == 0.8526, "oficial: 72.39 es 72,39 % y 85.26 es 85,26 %")
    check(r2.pct("100900") == null, "oficial: null en billetes = sin dato")
    check(r2.pct("100901") == 0.005, "oficial: 0.5 es 0,5 % (porcentaje, no fracción)")
    check(r2.pct("100902") == 1.0 && r2.pct("100903") == null && r2.datos.size == 5 - 1 + 0, "oficial: 100 vale, 150 se ignora, MDA inválido se ignora (${r2.datos.size})")
    fun rechaza(t: String, e: String) { val x = try { WeeklyImport.parse(t); null } catch (ex: Exception) { ex }; check(x != null, "oficial: rechaza $e (${x?.message?.take(50)})") }
    rechaza("""{"formato":"reacbill-aceptacion","version":3,"maquinas":[]}""", "versión desconocida")
    rechaza("""{"formato":"reacbill-aceptacion","version":0,"maquinas":[]}""", "versión 0")
    val v2 = WeeklyImport.parse("""{"formato":"reacbill-aceptacion","version":2,"semana":"2026-10-18","generado":"2026-10-22T04:12:00.000Z","unidad":"porcentaje","maquinas":[
      {"mda":"100239","aceptacion_billetes":72.39,"billetes_aceptados":300,"billetes_rechazados":114,"aceptacion_tarjetas":null},
      {"mda":"100500","aceptacion_billetes":0,"billetes_aceptados":0,"billetes_rechazados":12,"aceptacion_tarjetas":null},
      {"mda":"100844","aceptacion_billetes":85.26,"billetes_aceptados":920,"billetes_rechazados":159,"aceptacion_tarjetas":92.1},
      {"mda":"100900","aceptacion_billetes":null,"billetes_aceptados":0,"billetes_rechazados":0,"aceptacion_tarjetas":50.0},
      {"mda":"100901","aceptacion_billetes":50.0,"billetes_aceptados":-3,"billetes_rechazados":2.5}]}""")
    check(v2.pct("100239") == 0.7239 && v2.pct("100500") == 0.0 && v2.pct("100900") == null, "v2: porcentajes")
    check(v2.conteo("100239") == (300 to 114) && v2.conteo("100500") == (0 to 12) && v2.conteo("100844") == (920 to 159), "v2: aceptados y rechazados")
    check(v2.conteo("100900") == null && v2.conteo("100901") == null && v2.pct("100901") == 0.5, "v2: cantidades inválidas o sin billetes se ignoran sin perder el %")
    check(WeeklyData.fromJson(v2.toJson())!!.conteo("100844") == (920 to 159), "v2: las cantidades sobreviven al guardado")
    check(WeeklyImport.parse(ofi).conteo("100239") == null, "v1: sin cantidades")
    rechaza("""{"formato":"reacbill-aceptacion","version":1,"unidad":"fraccion","maquinas":[]}""", "unidad distinta de porcentaje")
    rechaza("""{"formato":"reacbill-aceptacion","version":1}""", "sin lista de máquinas")
    check(WeeklyImport.parse("""{"formato":"reacbill-aceptacion","version":1,"semana":"2026-10-18","maquinas":[]}""").datos.isEmpty(), "oficial: lista vacía es válida")
    check(WeeklyData.fromJson(r2.toJson())?.pct("100844") == 0.8526, "oficial: guardado interno conserva el valor")
}
