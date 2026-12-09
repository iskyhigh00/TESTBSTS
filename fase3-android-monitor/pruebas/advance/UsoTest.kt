package cl.reabill.monitor

fun testUso() {
    var datos: String? = null
    val u = UsoStore({ datos }, { datos = it })
    val d0 = 1_700_000_000_000L; val dia = 86_400_000L
    check(u.filas().isEmpty() && u.desde() == 0L, "uso: vacío al inicio")
    u.registrar("accion.conectar", d0); u.registrar("accion.conectar", d0 + 1000); u.registrar("pantalla.diagnostico", d0 + 2000)
    u.registrar("accion.conectar", d0 + dia)
    val f = u.filas()
    check(f[0].clave == "accion.conectar" && f[0].veces == 3, "uso: cuenta y ordena por veces")
    check(f[0].dias == 2, "uso: cuenta días distintos de uso")
    check(u.desde() == d0 && u.diasActivos() == 2, "uso: desde y días activos")
    check(UsoStore.nombre("accion.conectar") == "Conectar billetero" && UsoStore.nombre("x.y") == "x.y", "uso: nombre legible")
    val u2 = UsoStore({ datos }, { datos = it })
    check(u2.filas().size == 2, "uso: persiste en el almacén")
    var roto: String? = "{no es json"
    val u3 = UsoStore({ roto }, { roto = it }); u3.registrar("a", d0)
    check(u3.filas().size == 1, "uso: se recupera de datos dañados")
    for (i in 0 until 100) u.registrar("x", d0 + i * dia)
    check(u.diasActivos() <= 90, "uso: historial por día limitado a 90")
    u.borrar(); check(u.filas().isEmpty(), "uso: borrar")
}
