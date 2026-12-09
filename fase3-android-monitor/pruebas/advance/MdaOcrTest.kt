package cl.reabill.monitor

/** Visor en vivo de N° de máquina: qué números acepta (`completos`) y cuándo se cierra (`decidir`, mismo criterio que el visor de la Bitácora). */
fun mo(ok: Boolean, m: String) { println((if (ok) "OK    " else "FALLA ") + m); if (!ok) System.exit(1) }
fun main() {
    mo(MdaOcr.completos(listOf("100640" to 40)) == listOf("100640"), "lee un N° completo de 6 dígitos")
    mo(MdaOcr.completos(listOf("640" to 40, "123" to 30, "20108" to 30)).isEmpty(), "ignora números cortos (isla, cantidades): el visor solo acepta N° completos")
    mo(MdaOcr.completos(listOf("MDA 100640" to 40)) == listOf("100640"), "acepta el prefijo «MDA»")
    mo(MdaOcr.completos(listOf("SN 100640X" to 40)).isEmpty(), "una línea con otras letras se descarta")
    mo(MdaOcr.completos(listOf("200640" to 40, "100 641" to 30)) == listOf("100641"), "no empieza con 10 → no es MDA; los dígitos separados por un espacio se juntan")
    mo(MdaOcr.completos(listOf("1006401" to 40)).isEmpty(), "7 dígitos no es un N° de máquina")
    mo(MdaOcr.completos(listOf("100641" to 20, "100640" to 50)) == listOf("100640", "100641"), "primero el de letra más grande")
    // cuándo se cierra
    mo(MdaOcr.decidir(listOf("100640"), null) { it == "100640" } == "100640", "se cierra de inmediato si el N° existe en el catálogo")
    mo(MdaOcr.decidir(listOf("100640", "100999"), null) { it == "100999" } == "100999", "elige el que está en el catálogo entre varios")
    mo(MdaOcr.decidir(listOf("100640"), null) { false } == null, "sin catálogo y con una sola lectura: sigue mirando")
    mo(MdaOcr.decidir(listOf("100640"), listOf("100640")) { false } == "100640", "sin catálogo: se cierra si el mismo N° sale en dos cuadros seguidos")
    mo(MdaOcr.decidir(listOf("100640"), listOf("100641")) { false } == null, "dos lecturas distintas no cierran")
    mo(MdaOcr.decidir(emptyList(), listOf("100640")) { true } == null, "sin candidatos no cierra")
}
