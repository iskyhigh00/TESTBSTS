package cl.reabill.monitor

fun testLabelModel() {
    fun d(ts: Long, ins: Int, acc: Int) = AccountingData(ins, acc, ins - acc, if (ins > 0) acc * 100.0 / ins else 0.0, acc, acc, 0, 0, 0, ts)
    // Lectura para la etiqueta: la actual, o la última con billetes si está en cero (recién borrada)
    val antes = d(2000, 200, 190); val viejo = d(1000, 100, 90); val cero = d(3000, 0, 0)
    check(LabelPick.reading(antes, listOf(viejo)) == (antes to false), "etiqueta: usa la lectura actual si tiene billetes")
    check(LabelPick.reading(cero, listOf(cero, antes, viejo)) == (antes to true), "etiqueta: tras borrar usa la última lectura con billetes (la de antes de borrar)")
    check(LabelPick.reading(cero, listOf(cero)) == (cero to false), "etiqueta: sin lecturas anteriores usa la actual aunque sea 0")
    check(LabelPick.reading(null, listOf(antes)) == (antes to true), "etiqueta: sin lectura actual usa la última guardada")
    check(LabelPick.reading(null, emptyList()) == null, "etiqueta: sin nada no hay lectura")

    val dat = LabelData(1_792_540_800_000L, "SC8307", "90000000004", "286108400", "523361403 v04.03.00", "100500", 97.14, 98.4)
    val todo = LabelFields.ALL.toSet()
    val l = LabelText.lines(dat, todo).map { it.text }
    check(l.size == 3 && l[0] == "MDA 100500", "etiqueta: línea 1 = MDA (${l.getOrNull(0)})")
    check(l[1] == "AR 97,1%  AS 98,4%", "etiqueta: línea 2 = AR y AS (${l.getOrNull(1)})")
    check(l[2].contains("-2026  SC8307  S/N 90000000004  FW 286108400  BS 403 v04.03.00"), "etiqueta: línea 3 = fecha, modelo, serie, FW y BS (3 últimos dígitos, con versión) (${l.getOrNull(2)})")
    LabelText.lines(dat, LabelFields.DEFAULT).map { it.text }.let { d3 ->
        check(d3.size == 3 && d3[2].matches(Regex("\\d\\d-\\d\\d-2026  FW 286108400  BS 403")), "etiqueta: por defecto la fecha va con FW y BS (solo 403, sin versión) (${d3.getOrNull(2)})")
    }
    check(LabelText.lines(dat, setOf(LabelFields.DATE, LabelFields.BS)).map { it.text }.single().endsWith("  BS 403") && LabelText.lines(dat.copy(billSet = "49"), setOf(LabelFields.BS)).single().text == "BS 49", "etiqueta: bill-set con los últimos 3 dígitos (y si tiene menos, los que haya)")
    check(LabelText.lines(dat.copy(mda = null, weeklyRate = null), setOf(LabelFields.MDA, LabelFields.REAL, LabelFields.WEEK)).map { it.text } == listOf("MDA —", "AR 97,1%  AS —"), "etiqueta: sin MDA ni reporte semanal muestra —")
    check(LabelText.lines(dat, setOf(LabelFields.REAL)).map { it.text } == listOf("AR 97,1%"), "etiqueta: solo aceptación real")
    check(LabelText.lines(dat, emptySet()).isEmpty(), "etiqueta: sin datos elegidos no hay líneas")
    // textos editables
    val nom = mapOf(LabelFields.REAL to "AC", LabelFields.WEEK to "", LabelFields.MDA to "MAQ")
    check(LabelText.lines(dat, setOf(LabelFields.MDA, LabelFields.REAL, LabelFields.WEEK), nom).map { it.text } == listOf("MAQ 100500", "AC 97,1%  98,4%"), "etiqueta: textos cambiados (AC, sin texto, MAQ)")
    val cod = LabelFields.encodeNames(nom)
    val dec = LabelFields.parseNames(cod)
    check(dec[LabelFields.REAL] == "AC" && dec[LabelFields.WEEK] == "" && dec[LabelFields.MDA] == "MAQ", "etiqueta: textos se guardan y se leen ($cod)")
    check(LabelFields.encodeNames(mapOf(LabelFields.REAL to "AR")) == "", "etiqueta: lo predeterminado no se guarda")
    check(LabelFields.parseNames("basura\n=x\nzzz=1\nacep=AAAAAAAAAAAAAAAAAAAA")[LabelFields.REAL]?.length == 12, "etiqueta: claves ajenas se ignoran y el texto se recorta a 12")
    check(LabelFields.parse("fecha,acep,xx") == setOf(LabelFields.DATE, LabelFields.REAL), "etiqueta: selección guardada antes sigue valiendo")

    // Reconocimiento de número de máquina
    check(MdaOcr.candidatos(listOf("MDA" to 30, "500" to 120, "SN 123456789" to 40)) == listOf("100500"), "foto: el número más grande primero y los de 9 dígitos se ignoran")
    check(MdaOcr.candidatos(listOf("100 501" to 90, "1234" to 50, "12" to 200, "x" to 10)) == listOf("100501", "101234"), "foto: junta '100 501', ignora números cortos")
    check(MdaOcr.candidatos(listOf("500" to 100, "0500" to 90, "100500" to 80)) == listOf("100500"), "foto: el mismo MDA escrito distinto no se repite")
    // Fotos de ejemplo del usuario: etiqueta grande 100794 y otra etiqueta "Nº SCJ 0778"
    check(MdaOcr.candidatos(listOf("Nº SCJ 0778" to 55, "100794" to 130)) == listOf("100794"), "foto 1: lee 100794 y no confunde la otra etiqueta")
    check(MdaOcr.candidatos(listOf("100795" to 150, "N" to 40)) == listOf("100795"), "foto 2: lee 100795")
    check(MdaOcr.candidatos(listOf("MDA 100794" to 80, "Nro. 0500" to 60)) == listOf("100794", "100500"), "foto: 'MDA' y 'Nro.' se aceptan, los de 6 dígitos primero")
    check(MdaOcr.candidatos(listOf("500" to 300, "100795" to 100)) == listOf("100795", "100500"), "foto: 6 dígitos antes que otros aunque sean más chicos")
    check(MdaOcr.candidatos(listOf("120345" to 100, "100794" to 80)) == listOf("100794"), "foto: descarta números que no empiezan con 10")
    check(Mda.valido("100500") && Mda.valido(Mda.norm("500")) && !Mda.valido(Mda.norm("10025")) && !Mda.valido("110025") && !Mda.valido("1005000"), "MDA válido: 6 dígitos y empieza con 10")
    run {
        val img = Array(LabelProtocol.HEAD_DOTS) { BooleanArray(16) }
        val norm = LabelProtocol.buildJob(img, false)
        val corto = LabelProtocol.buildJob(img, false, null, 32)
        val i = norm.size - 7
        check(norm[i] == 0x1B.toByte() && norm[i + 1] == 0x4A.toByte() && norm[i + 2] == 0x5B.toByte(), "etiqueta continua: salida normal = 0x5B (91 puntos)")
        check(corto.size == norm.size && corto[i + 2] == 32.toByte(), "etiqueta continua: salida corta cambia solo ese byte")
    }
    check(MdaOcr.candidatos(emptyList()).isEmpty() && MdaOcr.candidatos(listOf("abc" to 10)).isEmpty(), "foto: sin números = vacío")

    // 2 líneas: lo fuerte (MDA + aceptaciones) y lo suave (fecha + firmware)
    val dos = LabelText.lines(dat, LabelFields.DEFAULT, emptyMap(), twoLines = true)
    check(dos.size == 2 && dos[0].bold && dos[0].text == "MDA 100500  AR 97,1%  AS 98,4%" && !dos[1].bold && dos[1].text.endsWith("FW 286108400  BS 403"), "etiqueta: 2 líneas = (MDA AR AS) y (fecha FW BS) (${dos.map { it.text }})")
    check(LabelText.lines(dat, setOf(LabelFields.MDA, LabelFields.REAL), emptyMap(), twoLines = true).size == 2, "etiqueta: con pocos datos 2 líneas no cambia nada")

    // Tamaño relativo a lo que cabe en los 96 puntos
    val k4 = LabelFit.factor(121.7f, 4, 100)
    check(Math.abs(k4 * 121.7f + 12f - 94f) < 0.01f, "tamaño: Máximo llena justo el alto (4 líneas): ${k4 * 121.7f + 12f}")
    check(LabelFit.factor(121.7f, 4, 60) < LabelFit.factor(121.7f, 4, 80) && LabelFit.factor(121.7f, 4, 80) < LabelFit.factor(121.7f, 4, 100), "tamaño: Chico < Medio < Máximo también con 4 líneas")
    check(LabelFit.factor(56f, 1, 100) > 1f && LabelFit.factor(56f, 1, 100) * 56f <= 94f + 0.01f, "tamaño: con 1 línea el máximo es mayor que el base y cabe")
    check(LabelFit.snap(70) == 60 && LabelFit.snap(85) == 80 && LabelFit.snap(120) == 100 && LabelFit.snap(140) == 100 && LabelFit.snap(100) == 100, "tamaño: valores guardados antes pasan al más cercano")

    // Flujo del billetero demo: leer, borrar, y la etiqueta usa la lectura de antes del borrado
    val demo = DemoClient()
    val hist = ArrayList<AccountingData>()
    fun guardar(a: AccountingData) { val u = hist.maxByOrNull { it.timestamp }; if (u == null || u.copy(timestamp = 0) != a.copy(timestamp = 0)) hist.add(a) }
    var t = 1000L
    val l1 = demo.readAccounting().first!!.copy(timestamp = t++); guardar(l1)
    val l2 = demo.readAccounting().first!!.copy(timestamp = t++); guardar(l2)
    check(l2.inserted > l1.inserted, "demo: la segunda lectura trae más billetes")
    demo.readAccounting().first!!.copy(timestamp = t++).also { guardar(it) }
    val prev = demo.readAccounting().first!!.copy(timestamp = t++); guardar(prev)
    check(demo.resetAccounting(), "demo: borrar responde bien")
    val post = demo.readAccounting().first!!.copy(timestamp = t++)
    check(post.inserted == 0 && post.rate == 0.0, "demo: tras borrar la contabilidad queda en cero (inserted=${post.inserted})")
    val (usada, previa) = LabelPick.reading(post, hist.sortedByDescending { it.timestamp })!!
    check(previa && usada.timestamp == prev.timestamp && usada.rate == prev.rate && usada.rate > 90.0, "demo: la etiqueta usa la lectura de antes de borrar (${usada.rate}% previa=$previa)")
    val etiqueta = LabelText.lines(LabelData(usada.timestamp, "SC8307", "DEMO0000001", "286108400", "523361403", "100500", usada.rate, 98.4, previa), LabelFields.DEFAULT).map { it.text }
    check(etiqueta[1].startsWith("AR ") && !etiqueta[1].startsWith("AR 0,0") && etiqueta[1].endsWith("AS 98,4%"), "demo: etiqueta tras borrar = ${etiqueta[1]}")

    check(LabelProtocol.cleanName("P12_ZC2C7_BLE\uFFFD") == "P12_ZC2C7_BLE" && LabelProtocol.cleanName("P12_ZC2C7_BLE\u0000\u0000 ") == "P12_ZC2C7_BLE" && LabelProtocol.cleanName(null) == "", "impresora: el nombre se limpia de signos de relleno")
    check(LabelProtocol.isP12Name("P12_ZC2C7_BLE\uFFFD") && !LabelProtocol.isP12Name("Mouse"), "impresora: sigue reconociendo P12 con relleno al final")
}
