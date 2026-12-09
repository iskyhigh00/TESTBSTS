package cl.reabill.monitor

import org.json.JSONObject

/** Contador de uso de la app (solo en este teléfono): cuántas veces se abre cada pantalla y se usa cada acción. Sin datos personales ni de billeteros. */
class UsoStore(private val leer: () -> String?, private val guardar: (String) -> Unit) {
    class Fila(val clave: String, val veces: Int, val ultima: Long, val dias: Int)

    private fun dia(ts: Long) = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date(ts))
    private fun cargar(): JSONObject = try { JSONObject(leer() ?: "{}") } catch (_: Exception) { JSONObject() }

    @Synchronized fun registrar(clave: String, ahora: Long = System.currentTimeMillis()) {
        val o = cargar()
        if (!o.has("d")) o.put("d", ahora)
        val c = o.optJSONObject("c") ?: JSONObject().also { o.put("c", it) }
        val e = c.optJSONObject(clave) ?: JSONObject().put("n", 0).put("d", 0).also { c.put(clave, it) }
        val hoy = dia(ahora)
        e.put("n", e.optInt("n") + 1).put("u", ahora)
        if (e.optString("l") != hoy) e.put("d", e.optInt("d") + 1).put("l", hoy)
        val h = o.optJSONObject("h") ?: JSONObject().also { o.put("h", it) }
        h.put(hoy, h.optInt(hoy) + 1)
        if (h.length() > 90) h.keys().asSequence().toList().sorted().dropLast(90).forEach { h.remove(it) }
        guardar(o.toString())
    }

    @Synchronized fun filas(): List<Fila> {
        val c = cargar().optJSONObject("c") ?: return emptyList()
        return c.keys().asSequence().map { k -> val e = c.getJSONObject(k); Fila(k, e.optInt("n"), e.optLong("u"), e.optInt("d")) }
            .sortedWith(compareByDescending<Fila> { it.veces }.thenBy { it.clave }).toList()
    }

    @Synchronized fun desde(): Long = cargar().optLong("d", 0L)
    @Synchronized fun diasActivos(): Int = cargar().optJSONObject("h")?.length() ?: 0
    @Synchronized fun borrar() = guardar("{}")

    companion object {
        private val NOMBRES = mapOf(
            "app.abrir" to "Abrir la app", "pantalla.mda" to "Pantalla: N° de máquina", "pantalla.buscar" to "Pantalla: buscar máquina",
            "pantalla.lista" to "Pantalla: lista de máquinas", "pantalla.cambios" to "Pantalla: cambios", "pantalla.interfaz" to "Pantalla: interfaz",
            "pantalla.modo" to "Pantalla: modo de encendido", "pantalla.etiquetas" to "Pantalla: etiquetas", "pantalla.impresora" to "Pantalla: impresora",
            "pantalla.preferencias" to "Pantalla: preferencias", "pantalla.visor" to "Pantalla: cámara", "pantalla.historial" to "Pantalla: historial",
            "pantalla.borrar" to "Pantalla: borrar contabilidad", "pantalla.calibracion" to "Pantalla: calibración", "pantalla.diagnostico" to "Pantalla: diagnóstico",
            "pantalla.flasheo" to "Pantalla: Software / bill-set",
            "accion.conectar" to "Conectar billetero", "accion.modo" to "Cambiar modo de encendido", "accion.interfaz" to "Cambiar interfaz",
            "accion.revisar" to "Registrar revisión", "accion.calibrar" to "Calibrar", "accion.borrar" to "Borrar contabilidad", "accion.diagnostico" to "Leer diagnóstico",
            "accion.flasheo" to "Escribir Software / bill-set", "accion.imprimir" to "Imprimir etiquetas", "accion.exportar" to "Exportar respaldo", "accion.importar" to "Importar respaldo",
            "accion.mda" to "Anotar N° de máquina", "accion.semanal" to "Importar reporte semanal", "accion.sincronizar" to "Sincronizar a mano"
        )
        fun nombre(clave: String) = NOMBRES[clave] ?: clave
    }
}
