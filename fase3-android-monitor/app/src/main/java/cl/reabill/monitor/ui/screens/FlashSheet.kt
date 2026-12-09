package cl.reabill.monitor.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cl.reabill.monitor.MonitorViewModel
import cl.reabill.monitor.ui.components.ActaButton
import cl.reabill.monitor.ui.components.Hairline
import cl.reabill.monitor.ui.components.HoldButton
import cl.reabill.monitor.ui.theme.Acta
import cl.reabill.monitor.ui.theme.ActaType

@Composable
fun FlashSheet(
    visible: Boolean, vm: MonitorViewModel, serial: String, billSet: String, onClose: () -> Unit
) {
    val ui by vm.flash.collectAsStateWithLifecycle()
    val libraryTodos by vm.library.collectAsStateWithLifecycle()
    val acceso by vm.acceso.collectAsStateWithLifecycle()
    val libre = acceso.puede(cl.reabill.monitor.Proc.BILLSET)

    val library = (if (libre) libraryTodos else libraryTodos.filter { vm.billsetProbado(it.name) })
        .filter { it.kind != cl.reabill.monitor.FirmwareFile.KIND_SOFTWARE || acceso.admin }
    var quitar by remember { mutableStateOf<cl.reabill.monitor.FirmwareFile?>(null) }
    quitar?.let { q ->
        AlertDialog(
            onDismissRequest = { quitar = null },
            title = { Text("¿Quitar «${q.name}»?") },
            text = { Text("Se borra de la biblioteca de este teléfono. Podrás volver a agregarlo desde el archivo.") },
            confirmButton = { TextButton(onClick = { vm.removeFromLibrary(q); quitar = null }) { Text("Quitar") } },
            dismissButton = { TextButton(onClick = { quitar = null }) { Text("Cancelar") } }
        )
    }
    val close = { if (!ui.running) { vm.resetFlash(); onClose() } }
    BackHandler(enabled = visible, onBack = { close() })

    val view = LocalView.current
    DisposableEffect(ui.running) {
        view.keepScreenOn = ui.running
        onDispose { view.keepScreenOn = false }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.pickFirmware(uri)
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(250)) + slideInVertically(tween(380, easing = FastOutSlowInEasing)) { it / 14 },
        exit = fadeOut(tween(180)) + slideOutVertically(tween(220)) { it / 14 }
    ) {
        Column(Modifier.fillMaxSize().background(Acta.Paper).padding(Gutter)) {
            Text("Equipo $serial", style = ActaType.Label)
            Text("Cargar bill-set", style = ActaType.Title, modifier = Modifier.padding(top = 6.dp))
            Text(
                "Bill-set actual $billSet",
                style = ActaType.Body.copy(color = Acta.Ink2), modifier = Modifier.padding(top = 4.dp, bottom = 18.dp)
            )
            Hairline(color = Acta.Ink)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                if (libre && acceso.puede(cl.reabill.monitor.Proc.INTERFAZ)) {
                    val igt by vm.igt.collectAsStateWithLifecycle()
                    if (igt.mensaje.isNotEmpty())
                        Text(igt.mensaje, style = ActaType.Body.copy(color = if (igt.listo && !igt.ok) Acta.Error else Acta.Ink), modifier = Modifier.padding(top = 14.dp, bottom = 8.dp))
                    if (igt.listo) ActaButton("Entendido", onClick = { vm.cerrarIgt() }, height = 40.dp, modifier = Modifier.padding(bottom = 8.dp))
                    cl.reabill.monitor.Recetas.TODAS.forEach { r ->
                        Text(r.nombre.uppercase(), style = ActaType.Label, modifier = Modifier.padding(top = 14.dp))
                        Text(
                            r.resumen + " Escribe el Software y el bill-set en el billetero: no desconectes el cable.",
                            style = ActaType.Body.copy(color = Acta.Ink2), modifier = Modifier.padding(vertical = 6.dp)
                        )
                        HoldButton(
                            "Actualizar para ${r.nombre}", "mantener presionado", onArmed = { vm.iniciarProcedimiento(r) },
                            enabled = !ui.running && !igt.activo, modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Hairline(Modifier.padding(top = 14.dp))
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(ui.file?.name ?: (if (libre) "Ningún archivo elegido" else "Elige un bill-set"), style = ActaType.Body)
                        ui.file?.let {
                            Text(it.software?.let { s -> "Software · Boot ${s.boot} · aplicación ${s.app} · ${it.blocks} registros" } ?: "Bill-set #${it.label} · ${it.blocks} bloques · ${it.data.size} B", style = ActaType.Label)
                        }
                        if (ui.file?.software?.probado == false)
                            Text(
                                "Aviso: este Software no está en la lista de los ya cargados con STS (huella ${ui.file?.software?.nombre?.removePrefix("no probado ")}). Se puede escribir; revisa que sea el correcto.",
                                style = ActaType.Body.copy(color = Acta.Error), modifier = Modifier.padding(top = 4.dp)
                            )
                        if (ui.error.isNotEmpty())
                            Text(ui.error, style = ActaType.Body.copy(color = Acta.Error), modifier = Modifier.padding(top = 4.dp))
                    }
                    if (libre) ActaButton("Agregar archivo", onClick = { picker.launch(arrayOf("*/*")) }, enabled = !ui.running, height = 40.dp, modifier = Modifier.padding(start = 8.dp))
                }
                Hairline()
                if (!libre && library.isEmpty() && !ui.done)
                    Text("Ningún bill-set disponible para este equipo todavía.", style = ActaType.Body.copy(color = Acta.Ink2), modifier = Modifier.padding(top = 14.dp))

                if (library.isNotEmpty() && !ui.done) {
                    Text("DISPONIBLES", style = ActaType.Label, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
                    library.forEach { f ->
                        val sel = ui.file?.name == f.name
                        Row(
                            Modifier.fillMaxWidth().clickable(enabled = !ui.running) { vm.selectFromLibrary(f) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(f.name, style = ActaType.Body.copy(color = if (sel) Acta.Accent else Acta.Ink))
                                Text(f.software?.let { s -> "Software · Boot ${s.boot} · aplicación ${s.app}" } ?: "Bill-set #${f.label}", style = ActaType.Label)
                            }
                            if (libre) ActaButton("Quitar", onClick = { quitar = f }, danger = true, enabled = !ui.running, height = 36.dp, modifier = Modifier.padding(start = 8.dp))
                        }
                        Hairline()
                    }
                }

                if (ui.running || ui.done) {
                    Text(
                        if (ui.running) ui.step else if (ui.ok) "ESCRITURA TERMINADA" else "ESCRITURA FALLÓ",
                        style = ActaType.Log.copy(color = if (ui.done && !ui.ok) Acta.Error else if (ui.done) Acta.Accent else Acta.Ink),
                        modifier = Modifier.padding(top = 14.dp)
                    )
                    Box(Modifier.fillMaxWidth().padding(vertical = 10.dp).height(3.dp).background(Acta.Hairline)) {
                        Box(
                            Modifier.fillMaxWidth(ui.progress.coerceIn(0, 100) / 100f).height(3.dp)
                                .background(if (ui.done && !ui.ok) Acta.Error else Acta.Accent)
                        )
                    }
                    if (ui.message.isNotEmpty())
                        Text(ui.message, style = ActaType.Body, modifier = Modifier.padding(bottom = 8.dp))
                }
                if (ui.running)
                    Text(
                        "No desconectes el cable.",
                        style = ActaType.Body.copy(color = Acta.Ink2), modifier = Modifier.padding(top = 8.dp)
                    )
            }
            if (!ui.done || !ui.ok) {
                HoldButton(
                    if (ui.done) "Reintentar la escritura" else "Escribir en el equipo", "mantener presionado", onArmed = { vm.startFlash() },
                    enabled = ui.file != null && !ui.running, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
            }
            ActaButton("Volver", onClick = { close() }, enabled = !ui.running, modifier = Modifier.fillMaxWidth())
        }
    }
}
