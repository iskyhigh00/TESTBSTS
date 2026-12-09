package cl.reabill.monitor
import java.io.File
/** Prueba de AdvanceClient.readDiagnostic (con las tramas reales de STS) y de Rendimiento.reciente. */
fun d(ok: Boolean, m: String) { println((if (ok) "OK    " else "FALLA ") + m); if (!ok) System.exit(1) }
fun hx(p: String) = File(p).readText().trim().chunked(2).map { it.toInt(16).toByte() }.toByteArray()
fun main() {
    val data = hx(System.getenv("DIAG_DATA")!!); val fin = hx(System.getenv("DIAG_FINAL")!!); val busy = hx(System.getenv("DIAG_BUSY")!!)
    val enviados = ArrayList<Int>()
    val u = UsbSerialManager()
    var ocupadoUnaVez = true
    u.responder = { req ->
        val cmd = req[2].toInt() and 0x7F; val arg = if (req.size > 4) req[4].toInt() else -1
        enviados.add(cmd * 256 + (if (cmd == 0x0D) arg else 0))
        when {
            cmd == 0x0D && arg == 1 -> listOf(busy)
            cmd == 0x01 && ocupadoUnaVez -> { ocupadoUnaVez = false; listOf(busy) }
            cmd == 0x01 -> listOf(data)
            cmd == 0x0D && arg == 2 -> listOf(fin)
            else -> emptyList()
        }
    }
    val (r, err) = AdvanceClient(u).readDiagnostic()
    d(r != null, "readDiagnostic devuelve resultado ($err)")
    r!!
    d(r.valido && r.sensor == 32272 && r.umbral == 4000 && r.a == 899 && r.c == 156 && r.e == 11 && r.f == 99, "campos: sensor 32272, umbral 4000, A 899, C 156, E 11, F 99 (como el .xds)")
    d(r.final.size == 3 && enviados.count { it == 0x0D01 } == 1 && enviados.count { it == 0x0D02 } == 1, "se envía 0D(1) una vez y 0D(2) una vez; sin otros comandos distintos de los sondeos (${enviados.map { Integer.toHexString(it) }})")
    d(enviados.all { it == 0x0D01 || it == 0x0D02 || it == 0x0100 }, "solo 0D y sondeos 01")
    val u2 = UsbSerialManager(); u2.responder = { emptyList() }
    d(AdvanceClient(u2).readDiagnostic().first == null, "sin respuesta → null (sin reintentos)")
    // progreso, cancelación y cierre
    val env2 = ArrayList<Int>(); val pr = ArrayList<Float>()
    val u3 = UsbSerialManager(); u3.responder = { req ->
        val cmd = req[2].toInt() and 0x7F; val arg = if (req.size > 4) req[4].toInt() else -1
        env2.add(cmd * 256 + (if (cmd == 0x0D) arg else 0))
        when { cmd == 0x0D && arg == 2 -> listOf(fin); cmd == 0x0D -> listOf(busy); cmd == 0x01 -> listOf(busy); else -> emptyList() }
    }
    var cancelar = false
    val (rc2, er2) = AdvanceClient(u3).readDiagnostic({ pr.add(it); if (pr.size >= 3) cancelar = true }, { cancelar })
    d(rc2 == null && er2 == "cancelado", "cancelar mientras está ocupado → null y «cancelado» ($er2)")
    d(env2.last() == 0x0D02, "al cancelar manda el cierre 0D(2) (${env2.map { Integer.toHexString(it) }})")
    d(pr.size >= 3 && pr.zipWithNext().all { it.second >= it.first - 1e-6 } && pr.all { it in 0f..1f }, "el progreso nunca baja y queda entre 0 y 1 ($pr)")
    val pr2 = ArrayList<Float>(); val u4 = UsbSerialManager(); var oc = 2
    u4.responder = { req ->
        val cmd = req[2].toInt() and 0x7F; val arg = if (req.size > 4) req[4].toInt() else -1
        when { cmd == 0x0D && arg == 1 -> listOf(busy); cmd == 0x01 && oc > 0 -> { oc--; listOf(busy) }; cmd == 0x01 -> listOf(data); cmd == 0x0D && arg == 2 -> listOf(fin); else -> emptyList() }
    }
    val (rc3, _) = AdvanceClient(u4).readDiagnostic({ pr2.add(it) }, { false })
    d(rc3 != null && pr2.last() == 1f && pr2.first() < 0.1f && pr2.zipWithNext().all { it.second >= it.first - 1e-6 }, "completo: el progreso va de ~0 a 1 sin retroceder ($pr2)")
    // Rendimiento
    fun l(ts: Long, ins: Int, acc: Int) = AccountingData(ins, acc, ins - acc, 0.0, acc, acc, 0, 0, 0, ts)
    val dia = 86_400_000L; val t0 = 1_000_000_000_000L
    val h = listOf(l(t0, 1000, 950), l(t0 + 3 * dia, 1200, 1100), l(t0 + 6 * dia, 1500, 1350))
    val rc = Rendimiento.reciente(h)!!
    d(Math.abs(rc.pct - 80.0) < 0.01 && rc.insertados == 500 && Math.abs(rc.dias - 6.0) < 0.01, "reciente: (1350-950)/(1500-1000) = 80 % en 6 días")
    d(Rendimiento.reciente(listOf(l(t0, 1000, 950))) == null, "con una sola lectura → null")
    d(Rendimiento.reciente(listOf(l(t0, 1000, 950), l(t0 + dia, 1005, 955))) == null, "menos de 20 billetes → null")
    val reset = listOf(l(t0, 5000, 4500), l(t0 + dia, 100, 95), l(t0 + 2 * dia, 300, 280))
    val rr = Rendimiento.reciente(reset)!!
    d(Math.abs(rr.pct - 92.5) < 0.01 && rr.insertados == 200, "no cruza un borrado de contabilidad (usa solo desde el borrado)")
    d(Rendimiento.reciente(listOf(l(t0, 1000, 950), l(t0 + 20 * dia, 1500, 1400))) == null, "lecturas fuera de los 7 días → null")
}
