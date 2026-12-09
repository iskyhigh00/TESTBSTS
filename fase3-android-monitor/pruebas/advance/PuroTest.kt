package cl.reabill.monitor

/** Pruebas de lógica pura (sin capturas ni archivos): interfaz, respaldo, reporte semanal y modelo de etiqueta. */
fun check(ok: Boolean, m: String) { println((if (ok) "OK    " else "FALLA ") + m); if (!ok) System.exit(1) }

fun main() {
    testInterfaz()
    testBackup()
    testWeekly()
    testLabelModel()
    testRendimiento()
    testResumenCsv()
    testUso()
    println("OK    puro: todas las comprobaciones terminaron")
}

/** Aceptación «reciente» a partir de las lecturas guardadas (misma lógica que usa el diagnóstico). */
fun testRendimiento() {
    fun l(ts: Long, ins: Int, acc: Int) = AccountingData(ins, acc, ins - acc, 0.0, acc, acc, 0, 0, 0, ts)
    val dia = 86_400_000L; val t0 = 1_000_000_000_000L
    val h = listOf(l(t0, 1000, 950), l(t0 + 3 * dia, 1200, 1100), l(t0 + 6 * dia, 1500, 1350))
    val rc = Rendimiento.reciente(h)!!
    check(Math.abs(rc.pct - 80.0) < 0.01 && rc.insertados == 500 && Math.abs(rc.dias - 6.0) < 0.01, "reciente: (1350-950)/(1500-1000) = 80 % en 6 días")
    check(Rendimiento.reciente(listOf(l(t0, 1000, 950))) == null, "con una sola lectura → null")
    check(Rendimiento.reciente(listOf(l(t0, 1000, 950), l(t0 + dia, 1005, 955))) == null, "menos de 20 billetes → null")
    val reset = listOf(l(t0, 5000, 4500), l(t0 + dia, 100, 95), l(t0 + 2 * dia, 300, 280))
    val rr = Rendimiento.reciente(reset)!!
    check(Math.abs(rr.pct - 92.5) < 0.01 && rr.insertados == 200, "no cruza un borrado de contabilidad (usa solo desde el borrado)")
    check(Rendimiento.reciente(listOf(l(t0, 1000, 950), l(t0 + 20 * dia, 1500, 1400))) == null, "lecturas fuera de los 7 días → null")
}
