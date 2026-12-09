package cl.reabill.monitor
import org.json.JSONObject

fun testBackup() {
    fun d(ts: Long, ins: Int, acc: Int) = AccountingData(ins, acc, ins - acc, acc * 100.0 / ins, acc, ins + 5, 3, 0, 3, ts)
    val h = mapOf("90000000011" to listOf(d(1000, 100, 90), d(2000, 200, 180)), "90000000007" to listOf(d(3000, 50, 49)))
    val reg = listOf("2026-10-16 17:03:37\tConectado al billetero.", "2026-10-16 17:03:40\tEquipo: SCN8344U  serie 90000000011")
    val json = Backup.build(h, reg, "1.5.1", 1_792_000_000_000L)
    val o = JSONObject(json)
    check(o.getString("formato") == "billmon-respaldo" && o.getInt("version") == 1 && o.getString("app") == "1.5.1", "respaldo: cabecera (formato, versión, app)")
    check(o.getJSONObject("historial").length() == 2 && o.getJSONArray("registro").length() == 2, "respaldo: 2 equipos y 2 líneas de registro")
    // ida y vuelta exacta
    val c = Backup.parse(json)
    check(c.historial == h && c.registro == reg, "exportar e importar devuelve exactamente lo mismo (incluye decimales y fechas)")
    // caracteres especiales y tabulaciones en el registro
    val raro = listOf("2026-10-16 17:03:37\tcalibración «ok» ñ \"comillas\" \\ barra")
    check(Backup.parse(Backup.build(h, raro, "1.5.1", 0)).registro == raro, "registro con tildes, comillas y barras sobrevive")
    // fusión sin duplicar
    val actual = listOf(d(2000, 200, 180), d(4000, 300, 270))
    val m = Backup.mergeHistory(actual, listOf(d(1000, 100, 90), d(2000, 200, 180)))
    check(m.map { it.timestamp } == listOf(1000L, 2000L, 4000L), "fusión: sin duplicados y en orden (${m.map { it.timestamp }})")
    check(Backup.mergeHistory(actual, actual) == actual.sortedBy { it.timestamp }, "importar dos veces lo mismo no cambia nada")
    val muchos = (1..80).map { d(it.toLong(), 100, 90) }
    check(Backup.mergeHistory(emptyList(), muchos).let { it.size == 50 && it.first().timestamp == 31L && it.last().timestamp == 80L }, "fusión: se conservan las 50 más recientes")
    // registro: fusión ordenada y sin repetir
    val l1 = listOf("2026-10-16 17:00:00\ta", "2026-10-16 18:00:00\tc")
    val l2 = listOf("2026-10-16 17:00:00\ta", "2026-10-16 17:30:00\tb")
    check(Backup.mergeLog(l1, l2) == listOf("2026-10-16 17:00:00\ta", "2026-10-16 17:30:00\tb", "2026-10-16 18:00:00\tc"), "registro: fusión ordenada por fecha y sin repetir")
    check(Backup.mergeLog(l1, l1) == l1, "registro: importar lo mismo dos veces no duplica")
    check(Backup.mergeLog(emptyList(), (1..2500).map { "2026-10-16 17:00:00\tl$it" }).size == 2000, "registro: máximo 2000 líneas")
    // archivos inválidos
    fun falla(t: String, etiqueta: String) {
        val r = try { Backup.parse(t); null } catch (e: Exception) { e }
        check(r != null, "rechaza $etiqueta (${r?.javaClass?.simpleName}: ${r?.message?.take(50)})")
    }
    falla("esto no es json", "texto que no es JSON")
    falla("{}", "JSON sin formato")
    falla("""{"formato":"otra-cosa","version":1}""", "formato ajeno")
    falla("""{"formato":"billmon-respaldo","version":99}""", "versión futura")
    falla("""{"formato":"billmon-respaldo"}""", "sin versión")
    // tolerancia: entradas rotas se ignoran, no tumban la importación
    val parcial = """{"formato":"billmon-respaldo","version":1,"historial":{"A1":[{"ts":5,"ins":10,"acc":9,"rej":1,"rate":90.0,"stk":9,"dep":10,"bcIns":0,"bcAcc":0,"bcRej":0}, 7, {"sin_ts":1}],"":[{"ts":1}],"—":[{"ts":1}],"B2":"no es lista"},"registro":["ok","",3]}"""
    val p = Backup.parse(parcial)
    check(p.historial.keys == setOf("A1") && p.historial["A1"]!!.size == 1 && p.historial["A1"]!![0].timestamp == 5L, "ignora serie vacía, '—', entradas sin fecha o mal formadas")
    check(p.registro == listOf("ok", "3"), "ignora líneas vacías en el registro")
    val vacio = Backup.parse("""{"formato":"billmon-respaldo","version":1}""")
    check(vacio.historial.isEmpty() && vacio.registro.isEmpty(), "respaldo vacío es válido")
}
