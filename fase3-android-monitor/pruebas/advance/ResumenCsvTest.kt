package cl.reabill.monitor

fun testResumenCsv() {
    val l = AccountingData(accepted = 90, rejected = 10, rate = 90.0, timestamp = 0L)
    val csv = ResumenCsv.armar(
        listOf("90000000001", "90000000002"), mda = { if (it.endsWith("1")) "=1+1" else null },
        info = { ResumenCsv.FilaInfo("Advance", "530", "255") }, maquina = { ResumenCsv.FilaMaq("X\"Y", "Juego", "F", "P") },
        ultima = { if (it.endsWith("1")) l else AccountingData(rate = Double.NaN) }, interfaz = { null })
    val f = csv.trimEnd().split("\n")
    check(f.size == 3, "csv: encabezado + 2 filas")
    check(f[0].startsWith("﻿" + ResumenCsv.ENCABEZADO), "csv: encabezado con BOM")
    check("\"'=1+1\"" in f[1], "csv: valor que empieza con = se neutraliza")
    check("\"X\"\"Y\"" in f[1], "csv: comillas escapadas")
    check(f[1].contains(";90;10;90.0;"), "csv: contadores y tasa con punto")
    check(!csv.contains("NaN"), "csv: tasa NaN no se exporta")
}
