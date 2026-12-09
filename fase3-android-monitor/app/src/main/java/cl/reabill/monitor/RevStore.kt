package cl.reabill.monitor

import android.content.Context
import org.json.JSONObject

class RevDatos(
    val quien: String, val cambiado: Boolean, val usado: Boolean,
    val calibraste: Boolean, val limpiaste: Boolean, val variant: Boolean, val pieza: Boolean, val firmware: String,

    val modelo: String = ""
)

class Rev(
    val mda: String, val estado: String, val isla: String, val modMaq: String, val mod: String, val fw: String,
    val pct: Double?, val etiqueta: String, val fecha: String, val ts: Long
) {

    val modeloLista: String get() = if (mod.equals("Cashflow", true)) "Cashflow" else if (mod.equals("Advance", true)) "Advance" else ""

    val detalle: String get() = listOfNotNull(
        isla.takeIf { it.isNotBlank() }?.let { "isla $it" },
        mod.takeIf { it.isNotBlank() },
        fw.takeIf { it.isNotBlank() }?.let { "fw $it" },
        pct?.let { String.format(java.util.Locale("es", "CL"), "%.1f", it) + "%" }
    ).joinToString(" · ")
}

class RevStore(context: Context) {
    private val prefs = context.getSharedPreferences("rev", Context.MODE_PRIVATE)

    fun ts(mda: String): Long = prefs.getLong("ts:$mda", 0L)

    fun valor(mda: String): JSONObject? = try {
        prefs.getString("v:$mda", null)?.let { JSONObject(it) }
    } catch (e: Exception) { aviso("leer revisión", e); null }

    fun put(mda: String, v: JSONObject, ts: Long) {
        prefs.edit().putString("v:$mda", v.toString()).putLong("ts:$mda", ts).apply()
    }

    fun quitar(id: String) { prefs.edit().remove("v:$id").remove("ts:$id").apply() }

    fun ids(): Set<String> = prefs.all.keys.filter { it.startsWith("v:") }.map { it.removePrefix("v:") }.toSet()

    fun leer(mda: String): Rev? {
        val v = valor(mda) ?: return null

        if (v.optString("tipo").let { it.isNotEmpty() && it != "revision" }) return null
        return Rev(
            mda, v.optString("estado"), v.optString("isla"), v.optString("mod_maq"), v.optString("mod"), v.optString("fw"),
            if (v.isNull("pct") || !v.has("pct")) null else v.optDouble("pct").takeIf { !it.isNaN() },
            v.optString("etiqueta"), v.optString("fecha"), ts(mda)
        )
    }

    fun pendientes(): List<Rev> = ids().mapNotNull { leer(it) }.filter { it.estado == "pendiente" }
        .sortedWith(compareBy({ it.isla.ifBlank { "~" } }, { it.mda }))

    fun revisar(mda: String, d: RevDatos, ahora: Long = System.currentTimeMillis()): Boolean {
        val v = valor(mda) ?: return false
        val n = JSONObject(v.toString())
        val previa = v.optString("estado") == "revisada"
        val cambiado = d.cambiado || (previa && v.optString("resultado") == "cambiado")
        val quienNuevo = d.quien.trim()
        val quienPrevio = if (previa) v.optString("quien").trim() else ""
        n.put("estado", "revisada").put("revisada", ahora)
        n.put("quien", (when {
            quienNuevo.isEmpty() -> quienPrevio
            quienPrevio.isEmpty() -> quienNuevo
            quienPrevio.split(" y ").contains(quienNuevo) -> quienPrevio
            else -> "$quienPrevio y $quienNuevo"
        }).take(40))
        n.put("resultado", if (cambiado) "cambiado" else "mismo")
        if (cambiado) n.put("tipo_cambio", if (d.cambiado) (if (d.usado) "usado" else "nuevo") else v.optString("tipo_cambio", "nuevo")) else n.remove("tipo_cambio")
        n.put("calibraste", d.calibraste || (previa && v.optBoolean("calibraste"))).put("limpiaste", d.limpiaste || (previa && v.optBoolean("limpiaste")))
        n.put("variant", d.variant || (previa && v.optBoolean("variant"))).put("pieza", d.pieza || (previa && v.optBoolean("pieza")))
        n.put("firmware", d.firmware.trim().ifEmpty { if (previa) v.optString("firmware") else "" }.take(30))
        if (d.modelo == "Cashflow" || d.modelo == "Advance") n.put("modelo", d.modelo)
        else if (previa && v.optString("modelo").isNotEmpty()) n.put("modelo", v.optString("modelo")) else n.remove("modelo")
        n.put("revisiones", if (previa) v.optInt("revisiones", 1) + 1 else 1)
        put(mda, n, maxOf(ahora, ts(mda) + 1))
        return true
    }

    fun cambio(mda: String, quien: String, usado: Boolean, firmware: String, modelo: String, serie: String, serieAnt: String, ahora: Long = System.currentTimeMillis()) {
        if (valor(mda) == null) put(mda, JSONObject().put("tipo", "revision").put("estado", "pendiente").put("mda", mda), ahora - 1)
        val anteriorOriginal = valor(mda)?.takeIf { it.optString("estado") == "revisada" }?.optString("serie_ant").orEmpty()
        revisar(mda, RevDatos(quien, true, usado, false, false, false, false, firmware, modelo), ahora)
        val v = valor(mda) ?: return
        v.put("serie", serie).put("serie_ant", anteriorOriginal.ifEmpty { serieAnt }).put("origen", "billmon-cambio")
        put(mda, v, ts(mda))
    }

    fun quien(): String = prefs.getString("quien", "") ?: ""
    fun setQuien(q: String) { prefs.edit().putString("quien", q.trim().take(40)).apply() }
}
