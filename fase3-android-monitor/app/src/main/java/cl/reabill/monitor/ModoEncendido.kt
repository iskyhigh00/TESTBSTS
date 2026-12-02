package cl.reabill.monitor

/** «Modo de encendido» del SC Advance (STS): byte 15 del bloque de configuración de 544 B, una letra A–D guardada como ASCII (0x41–0x44). */
object ModoEncendido {
    const val OFFSET = 15
    val VALORES = listOf(0x41, 0x42, 0x43, 0x44)
    val RECALCULADOS = Interfaz.RECALCULADOS

    fun nombre(v: Int?): String = if (v == null) "—" else if (v in VALORES) v.toChar().toString() else "Desconocido ($v)"

    fun leer(bloque: ByteArray?): Int? =
        if (bloque != null && (bloque.size == Interfaz.BLOQUE || bloque.size == Interfaz.BLOQUE_LARGO)) bloque[OFFSET].toInt() and 0xFF else null

    fun ponerEnBloque(bloque: ByteArray, valor: Int): ByteArray {
        require(bloque.size == Interfaz.BLOQUE) { "el bloque de configuración debe tener ${Interfaz.BLOQUE} bytes" }
        require(valor in VALORES) { "modo de encendido desconocido: $valor" }
        return bloque.copyOf().also { it[OFFSET] = valor.toByte() }
    }

    fun soloCambioEsperado(antes: ByteArray, despues: ByteArray, valor: Int): Boolean {
        if (antes.size != Interfaz.BLOQUE || despues.size != Interfaz.BLOQUE) return false
        for (i in 0 until Interfaz.BLOQUE) {
            if (i in RECALCULADOS) continue
            val esperado = if (i == OFFSET) valor.toByte() else antes[i]
            if (despues[i] != esperado) return false
        }
        return true
    }
}
