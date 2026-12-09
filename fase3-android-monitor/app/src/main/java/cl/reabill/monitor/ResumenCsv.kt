package cl.reabill.monitor

/** Resumen de billeteros en CSV (planilla para el admin). Lógica pura: los datos entran por funciones, así se prueba sin Android. */
object ResumenCsv {
    class FilaMaq(val modelo: String?, val juego: String?, val fabricante: String?, val posicion: String?)
    class FilaInfo(val modelo: String, val firmware: String, val billSet: String)

    const val ENCABEZADO = "serie;MDA;maquina_modelo;maquina_juego;maquina_fabricante;maquina_posicion;billetero_modelo;aplicacion;bill_set;interfaz;aceptados;rechazados;aceptacion_pct;ultima_lectura"

    fun armar(
        series: Collection<String>, mda: (String) -> String?, info: (String) -> FilaInfo?, maquina: (String?) -> FilaMaq?,
        ultima: (String) -> AccountingData?, interfaz: (String) -> Int?
    ): String {
        fun c(s: String?): String {
            val t = (s ?: "").let { if (it.isNotEmpty() && it[0] in "=+-@") "'$it" else it }
            return "\"" + t.replace("\"", "\"\"") + "\""
        }
        val sb = StringBuilder("\uFEFF").append(ENCABEZADO).append("\n")
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US)
        for (serie in series) {
            val m0 = mda(serie); val i = info(serie); val m = maquina(m0); val l = ultima(serie); val ifz = interfaz(serie)
            sb.append(listOf(
                c(serie), c(m0), c(m?.modelo), c(m?.juego), c(m?.fabricante), c(m?.posicion), c(i?.modelo), c(i?.firmware), c(i?.billSet),
                c(if (ifz == null) "" else Interfaz.nombre(ifz)), l?.accepted?.toString() ?: "", l?.rejected?.toString() ?: "",
                l?.takeIf { it.rate.isFinite() }?.let { "%.1f".format(java.util.Locale.US, it.rate) } ?: "", l?.let { fmt.format(java.util.Date(it.timestamp)) } ?: ""
            ).joinToString(";")).append("\n")
        }
        return sb.toString()
    }
}
