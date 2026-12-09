package cl.reabill.monitor
import java.io.File
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
fun t(ok: Boolean, m: String) { println((if (ok) "OK    " else "FALLA ") + m); if (!ok) System.exit(1) }
fun main() {
    val d = File(System.getProperty("java.io.tmpdir"), "traza_test_" + System.nanoTime())
    val z = TrazaUsb(d, topeSesion = 2000, topeTotal = 10_000_000)
    z.abrirSesion("prueba"); z.out(byteArrayOf(1, 2, 3)); z.inn(byteArrayOf(0x0a, 0x0b, 0xff.toByte()), 3); z.marca("Equipo: X")
    z.etiquetar("SCN8347", "90000000002")
    z.out(byteArrayOf(9)); z.cerrarSesion()
    val a = d.listFiles()!!.filter { it.name.endsWith(".txt") }
    t(a.size == 1 && a[0].name.contains("_SCN8347_90000000002.txt"), "una sesión por billetero, con modelo y serie en el nombre (${a.map { it.name }})")
    val txt = a[0].readText()
    t(txt.contains(" OUT 010203") && txt.contains(" IN 0a0bff") && txt.contains("Equipo: X") && txt.contains("sesión cerrada"), "guarda tramas, el Registro y el cierre")
    z.out(byteArrayOf(5))   // trama sin sesión: abre una sola
    z.cerrarSesion()
    z.abrirSesion("segunda"); z.etiquetar("SC8307", "90000000003"); z.etiquetar("OTRO", "999"); z.cerrarSesion()
    t(d.listFiles()!!.count { it.name.endsWith(".txt") } == 3 && d.listFiles()!!.any { it.name.endsWith("_SC8307_90000000003.txt") } && d.listFiles()!!.none { it.name.contains("999") }, "tres sesiones; etiquetar solo cuenta la primera vez")
    z.abrirSesion("grande"); for (i in 0 until 200) z.out(ByteArray(100)); z.cerrarSesion()
    val g = d.listFiles()!!.filter { it.name.endsWith(".txt") }.maxByOrNull { it.name }!!
    t(g.length() < 4000 && g.readText().contains("tope de"), "la sesión se detiene al llegar al tope (${g.length()} B)")
    val o = ByteArrayOutputStream(); val n = z.exportarZip(o)
    val zin = ZipInputStream(o.toByteArray().inputStream()); val nombres = ArrayList<String>(); var e = zin.nextEntry
    while (e != null) { nombres.add(e.name); e = zin.nextEntry }
    t(n >= 4 && nombres.contains("INDICE.txt") && nombres.any { it.startsWith("90000000002/") } && nombres.any { it.startsWith("90000000003/") }, "ZIP con INDICE y una carpeta por serie ($nombres)")
    z.activa = false
    val z2 = TrazaUsb(d)
    t(!z2.activa, "la pausa queda guardada al reabrir")
    z2.out(byteArrayOf(1)); val antes = d.listFiles()!!.count { it.name.endsWith(".txt") }
    t(antes == n, "en pausa no se graba nada")
    z2.activa = true; t(TrazaUsb(d).activa, "reanudar también queda guardado")
    // poda por tamaño total
    val p = TrazaUsb(File(d, "poda"), topeSesion = 1_000_000, topeTotal = 3000)
    for (i in 0 until 6) { p.abrirSesion("s$i"); p.out(ByteArray(500)); p.cerrarSesion(); Thread.sleep(1100) }
    val fs = File(d, "poda").listFiles()!!.filter { it.name.endsWith(".txt") }
    t(fs.sumOf { it.length() } <= 3000 + 1100 && fs.size < 6, "la poda borra lo más antiguo (${fs.size} quedan, ${fs.sumOf { it.length() }} B)")
    z.limpiar(); t(!z.hayDatos(), "borrar todo")
    d.deleteRecursively()
}
