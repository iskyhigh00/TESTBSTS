package cl.reabill.monitor
/** En la prueba no hay Android Keystore: se imita con un prefijo. */
object Cifra { fun cifrar(t: String) = "c:" + t; fun descifrar(s: String): String? = s.removePrefix("c:") }
