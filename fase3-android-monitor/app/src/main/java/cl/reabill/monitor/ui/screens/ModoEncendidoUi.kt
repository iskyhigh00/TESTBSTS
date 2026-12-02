package cl.reabill.monitor.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cl.reabill.monitor.ModoEncendido
import cl.reabill.monitor.MonitorViewModel
import cl.reabill.monitor.ui.components.ActaButton
import cl.reabill.monitor.ui.components.ActaChip
import cl.reabill.monitor.ui.theme.Acta
import cl.reabill.monitor.ui.theme.ActaType

@Composable
internal fun ModoSection(u: MonitorViewModel.ModoUi, onChange: () -> Unit, puedeCambiar: Boolean = true) {
    SectionHeader("Modo de encendido") {
        if (puedeCambiar && !u.soloLectura) ActaButton(
            if (u.trabajando) "Cambiando…" else "Cambiar", onClick = onChange,
            enabled = !u.trabajando && u.valor != null, height = 36.dp,
            modifier = Modifier.padding(vertical = 5.dp).widthIn(min = 96.dp)
        )
    }
    Column(Modifier.padding(horizontal = Gutter)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text("Actual", style = ActaType.Body, modifier = Modifier.weight(1f).alignByBaseline())
            Text(ModoEncendido.nombre(u.valor), style = ActaType.Cell, modifier = Modifier.alignByBaseline())
        }
        if (u.soloLectura) Text("Solo lectura: este equipo usa el bloque de configuración de 1024 bytes y el cambio aún no está probado.", style = ActaType.Label, modifier = Modifier.padding(bottom = 6.dp))
        else if (u.experimental) Text("Cambio EXPERIMENTAL (admin): este equipo usa el bloque de 1024 bytes y STS no se ha capturado escribiéndolo. Se verifica y, si algo más cambia, se vuelve al valor anterior.", style = ActaType.Label.copy(color = Acta.Error), modifier = Modifier.padding(bottom = 6.dp))
        if (u.mensaje.isNotEmpty()) Text(u.mensaje, style = ActaType.Label, modifier = Modifier.padding(bottom = 6.dp))
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun ModoDialog(vm: MonitorViewModel, u: MonitorViewModel.ModoUi, serie: String, sel: Int?, onSel: (Int) -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Cambiar modo de encendido") },
        text = {
            Column {
                Filas(listOf("Serie" to serie, "Modo actual" to ModoEncendido.nombre(u.valor)))
                Text("Nuevo modo", style = ActaType.Label, modifier = Modifier.padding(top = 14.dp))
                FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ModoEncendido.VALORES.forEach { v ->
                        val esActual = v == u.valor
                        ActaChip(ModoEncendido.nombre(v) + if (esActual) " (actual)" else "", sel == v, { if (!esActual) onSel(v) }, Modifier.alpha(if (esActual) 0.45f else 1f))
                    }
                }
                Text(
                    (if (u.experimental) "EXPERIMENTAL: bloque de 1024 bytes sin captura de STS. " else "") + "Escribe el modo de encendido en la configuración del equipo y lo verifica releyéndola. Tarda unos 7 s; no desconectes el billetero. Si no ves el efecto, apaga y enciende el billetero.",
                    style = ActaType.Body.copy(color = Acta.Error, fontWeight = FontWeight.Bold), modifier = Modifier.padding(top = 12.dp)
                )
            }
        },
        confirmButton = {
            ActaButton(
                if (sel == null) "Elige un modo" else "Cambiar a ${ModoEncendido.nombre(sel)}",
                onClick = { if (sel != null) { onClose(); vm.cambiarModo(sel) } },
                danger = true, enabled = sel != null && sel != u.valor && !u.trabajando, height = 44.dp
            )
        },
        dismissButton = { ActaButton("Cancelar", onClick = onClose, height = 44.dp, modifier = Modifier.widthIn(min = 110.dp)) }
    )
}
