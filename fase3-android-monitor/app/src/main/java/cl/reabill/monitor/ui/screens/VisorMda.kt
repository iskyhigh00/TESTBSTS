package cl.reabill.monitor.ui.screens

import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import cl.reabill.monitor.MdaOcr
import cl.reabill.monitor.ui.components.ActaButton
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
@Composable
internal fun VisorMda(enCatalogo: (String) -> Boolean, onHallado: (String) -> Unit, onSinResultado: () -> Unit, onFallo: () -> Unit, onCerrar: () -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var mensaje by remember { mutableStateOf("Apunta al número de la máquina…") }
    var camara by remember { mutableStateOf<Camera?>(null) }
    var linterna by remember { mutableStateOf(false) }
    val enCat by rememberUpdatedState(enCatalogo)
    val hallado by rememberUpdatedState(onHallado)
    val sinRes by rememberUpdatedState(onSinResultado)
    val fallo by rememberUpdatedState(onFallo)
    val cerrado = remember { AtomicBoolean(false) }
    val vista = remember { PreviewView(ctx).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE; scaleType = PreviewView.ScaleType.FILL_CENTER } }

    DisposableEffect(owner) {
        val ejecutor = Executors.newSingleThreadExecutor()
        val reconocedor = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val futuro = ProcessCameraProvider.getInstance(ctx)
        var proveedor: ProcessCameraProvider? = null
        val principal = ContextCompat.getMainExecutor(ctx)
        val t0 = System.currentTimeMillis()
        val previo = AtomicReference<List<String>?>(null)
        var ultimo = 0L
        val analisis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        analisis.setAnalyzer(ejecutor) { img: ImageProxy ->
            val ahora = System.currentTimeMillis()
            val media = img.image
            if (cerrado.get() || media == null || ahora - ultimo < 350) { img.close(); return@setAnalyzer }
            ultimo = ahora
            if (ahora - t0 > 40_000) {
                if (cerrado.compareAndSet(false, true)) principal.execute { sinRes() }
                img.close(); return@setAnalyzer
            }
            val rot = img.imageInfo.rotationDegrees
            val an = if (rot % 180 == 0) img.width else img.height
            val al = if (rot % 180 == 0) img.height else img.width
            reconocedor.process(InputImage.fromMediaImage(media, rot))
                .addOnSuccessListener { t ->
                    if (cerrado.get()) return@addOnSuccessListener
                    val lineas = t.textBlocks.flatMap { it.lines }
                        .filter { l -> l.boundingBox?.let { b -> b.centerX() in (an * 0.12).toInt()..(an * 0.88).toInt() && b.centerY() in (al * 0.25).toInt()..(al * 0.75).toInt() } ?: false }
                        .map { it.text to (it.boundingBox?.height() ?: 0) }
                    val cands = MdaOcr.completos(lineas)
                    val n = MdaOcr.decidir(cands, previo.get()) { enCat(it) }
                    if (n != null) { if (cerrado.compareAndSet(false, true)) hallado(n) }
                    else { previo.set(cands); mensaje = if (cands.isEmpty()) "Apunta al número de la máquina…" else "Mantén firme el celular…" }
                }
                .addOnCompleteListener { img.close() }
        }
        futuro.addListener({
            try {
                val p = futuro.get(); proveedor = p
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(vista.surfaceProvider) }
                p.unbindAll()
                camara = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analisis)
            } catch (e: Exception) { if (cerrado.compareAndSet(false, true)) fallo() }
        }, principal)
        onDispose {
            cerrado.set(true)
            analisis.clearAnalyzer()
            try { proveedor?.unbindAll() } catch (_: Exception) {}
            ejecutor.shutdown()
            reconocedor.close()
        }
    }

    Dialog(onDismissRequest = onCerrar, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Box(
            Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) {
                detectTransformGestures { _, _, z, _ ->
                    camara?.let { c ->
                        val zs = c.cameraInfo.zoomState.value
                        val r = zs?.zoomRatio ?: 1f
                        c.cameraControl.setZoomRatio((r * z).coerceIn(zs?.minZoomRatio ?: 1f, zs?.maxZoomRatio ?: 1f))
                    }
                }
            }
        ) {
            AndroidView({ vista }, Modifier.fillMaxSize())
            Box(Modifier.align(Alignment.Center).fillMaxWidth(0.76f).fillMaxHeight(0.16f).border(3.dp, Color(0xFF00E39A)))
            Text(mensaje, color = Color.White, modifier = Modifier.align(Alignment.Center).padding(top = 150.dp).background(Color(0x99000000)).padding(horizontal = 12.dp, vertical = 6.dp))
            Row(Modifier.align(Alignment.TopEnd).padding(12.dp)) {
                if (camara?.cameraInfo?.hasFlashUnit() == true) ActaButton(
                    if (linterna) "Linterna: sí" else "Linterna", onClick = { linterna = !linterna; camara?.cameraControl?.enableTorch(linterna) },
                    height = 44.dp, modifier = Modifier.widthIn(min = 120.dp).padding(end = 8.dp)
                )
                ActaButton("Cerrar", onClick = onCerrar, filled = true, height = 44.dp, modifier = Modifier.widthIn(min = 100.dp))
            }
            Row(Modifier.align(Alignment.BottomCenter).padding(24.dp)) {
                ActaButton("−", onClick = { camara?.let { c -> val zs = c.cameraInfo.zoomState.value; c.cameraControl.setZoomRatio(((zs?.zoomRatio ?: 1f) / 1.4f).coerceAtLeast(zs?.minZoomRatio ?: 1f)) } }, antiRebote = false, height = 48.dp, modifier = Modifier.widthIn(min = 72.dp).padding(end = 12.dp))
                ActaButton("+", onClick = { camara?.let { c -> val zs = c.cameraInfo.zoomState.value; c.cameraControl.setZoomRatio(((zs?.zoomRatio ?: 1f) * 1.4f).coerceAtMost(zs?.maxZoomRatio ?: 1f)) } }, antiRebote = false, height = 48.dp, modifier = Modifier.widthIn(min = 72.dp))
            }
        }
    }
}
