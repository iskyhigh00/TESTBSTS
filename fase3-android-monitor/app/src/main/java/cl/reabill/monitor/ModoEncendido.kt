package cl.reabill.monitor

/** «Modo de encendido» del SC Advance (STS): byte 15 del bloque de configuración (544 o 1024 B), una letra A–D guardada como ASCII (0x41–0x44). */
object ModoEncendido {
    const val OFFSET = 15
    val VALORES = listOf(0x41, 0x42, 0x43, 0x44)
    val RECALCULADOS = Interfaz.RECALCULADOS
    /** Bloque de 1024 B (sin captura de STS escribiéndolo): bytes que se vieron cambiar solos entre lecturas del mismo equipo (517 y el checksum 542-543). */
    val TOLERADOS_1024 = setOf(252, 253, 517, 542, 543)

    fun nombre(v: Int?): String = if (v == null) "—" else if (v in VALORES) v.toChar().toString() else "Desconocido ($v)"

    fun leer(bloque: ByteArray?): Int? =
        if (bloque != null && (bloque.size == Interfaz.BLOQUE || bloque.size == Interfaz.BLOQUE_LARGO)) bloque[OFFSET].toInt() and 0xFF else null

    fun ponerEnBloque(bloque: ByteArray, valor: Int): ByteArray {
        require(bloque.size == Interfaz.BLOQUE || bloque.size == Interfaz.BLOQUE_LARGO) { "el bloque de configuración debe tener ${Interfaz.BLOQUE} o ${Interfaz.BLOQUE_LARGO} bytes" }
        require(valor in VALORES) { "modo de encendido desconocido: $valor" }
        return bloque.copyOf().also { it[OFFSET] = valor.toByte() }
    }

    fun soloCambioEsperado(antes: ByteArray, despues: ByteArray, valor: Int): Boolean {
        if (antes.size != despues.size || (antes.size != Interfaz.BLOQUE && antes.size != Interfaz.BLOQUE_LARGO)) return false
        val tolerados = if (antes.size == Interfaz.BLOQUE) RECALCULADOS.toSet() else TOLERADOS_1024
        for (i in antes.indices) {
            if (i in tolerados) continue
            val esperado = if (i == OFFSET) valor.toByte() else antes[i]
            if (despues[i] != esperado) return false
        }
        return true
    }
}
