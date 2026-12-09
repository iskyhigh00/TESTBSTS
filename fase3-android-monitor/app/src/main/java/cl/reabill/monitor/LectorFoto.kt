package cl.reabill.monitor

/** Lee el N° de máquina de una foto con ML Kit (en el teléfono, sin internet). */
object LectorFoto {
    class Res(val cands: List<String>?, val raw: String, val photo: android.graphics.Bitmap?, val boxes: Map<String, android.graphics.RectF>)

    fun cargar(cr: android.content.ContentResolver, uri: android.net.Uri): android.graphics.Bitmap {
        fun abrir() = cr.openInputStream(uri) ?: throw IllegalStateException("No se pudo abrir la foto")
        val b = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        abrir().use { android.graphics.BitmapFactory.decodeStream(it, null, b) }
        var muestra = 1
        while (maxOf(b.outWidth, b.outHeight) / muestra > 2400) muestra *= 2
        val o = android.graphics.BitmapFactory.Options().apply { inSampleSize = muestra }
        val bmp = abrir().use { android.graphics.BitmapFactory.decodeStream(it, null, o) }
            ?: throw IllegalStateException("Foto ilegible")
        val grados = try {
            abrir().use {
                when (android.media.ExifInterface(it).getAttributeInt(
                    android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL)) {
                    android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }
        } catch (_: Exception) { 0f }
        if (grados == 0f) return bmp
        val m = android.graphics.Matrix().apply { postRotate(grados) }
        return android.graphics.Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    fun reconocer(cr: android.content.ContentResolver, uri: android.net.Uri): Res {
        val bmp = cargar(cr, uri)
        val img = com.google.mlkit.vision.common.InputImage.fromBitmap(bmp, 0)
        val rec = com.google.mlkit.vision.text.TextRecognition.getClient(
            com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS)
        return try {
            val t = com.google.android.gms.tasks.Tasks.await(rec.process(img))
            val ls = t.textBlocks.flatMap { b -> b.lines }
            val lineas = ls.map { l -> l.text to (l.boundingBox?.height() ?: 0) }
            val cands = MdaOcr.candidatos(lineas)
            val cajas = HashMap<String, android.graphics.RectF>()
            cands.forEach { c ->
                val l = ls.firstOrNull { l ->
                    Regex("(?<!\\d)\\d{3,7}(?!\\d)").findAll(l.text.replace(Regex("(?<=\\d) (?=\\d)"), ""))
                        .any { m -> Mda.norm(m.value) == c } && l.boundingBox != null
                }
                l?.boundingBox?.let { cajas[c] = android.graphics.RectF(it) }
            }
            Res(cands, t.text, bmp, cajas)
        } finally { rec.close() }
    }
}
