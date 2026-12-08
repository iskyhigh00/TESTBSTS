package cl.reabill.monitor

object MdaOcr {
    private val PERMITIDAS = Regex("(?i)\\b(mda|nro|no|n[°ºo])\\b\\.?")

    fun candidatos(lineas: List<Pair<String, Int>>): List<String> {
        val seis = LinkedHashSet<String>()
        val otros = LinkedHashSet<String>()
        lineas.sortedByDescending { it.second }.forEach { (texto, _) ->
            val sinPermitidas = PERMITIDAS.replace(texto, " ")
            if (sinPermitidas.any { it.isLetter() }) return@forEach
            val limpio = texto.replace(Regex("(?<=\\d) (?=\\d)"), "")
            Regex("(?<!\\d)\\d{3,7}(?!\\d)").findAll(limpio).forEach { m ->
                val n = Mda.norm(m.value)?.takeIf { Mda.valido(it) } ?: return@forEach
                if (m.value.length == 6) seis.add(n) else otros.add(n)
            }
        }
        return (seis + otros).distinct().take(5)
    }

    fun completos(lineas: List<Pair<String, Int>>): List<String> {
        val out = LinkedHashSet<String>()
        lineas.sortedByDescending { it.second }.forEach { (texto, _) ->
            if (PERMITIDAS.replace(texto, " ").any { it.isLetter() }) return@forEach
            val limpio = texto.replace(Regex("(?<=\\d) (?=\\d)"), "")
            Regex("(?<!\\d)\\d{6}(?!\\d)").findAll(limpio).forEach { m -> if (Mda.valido(m.value)) out.add(m.value) }
        }
        return out.toList()
    }

    fun decidir(candidatos: List<String>, previo: List<String>?, enCatalogo: (String) -> Boolean): String? =
        candidatos.firstOrNull(enCatalogo) ?: previo?.let { p -> candidatos.firstOrNull { it in p } }
}
