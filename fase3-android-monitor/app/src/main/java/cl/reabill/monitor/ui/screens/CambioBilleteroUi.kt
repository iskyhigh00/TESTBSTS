package cl.reabill.monitor.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cl.reabill.monitor.MonitorViewModel
import cl.reabill.monitor.ui.components.ActaButton
import cl.reabill.monitor.ui.components.ActaChip
import cl.reabill.monitor.ui.theme.Acta
import cl.reabill.monitor.ui.theme.ActaType

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun CambioBilleteroDialog(vm: MonitorViewModel, c: MonitorViewModel.CambioUi) {
    var usado by remember(c.mda, c.serieNueva) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { vm.cerrarCambio() },
        title = { Text("Cambio de billetero · MDA ${c.mda}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Billetero nuevo (el conectado)", style = ActaType.Label)
                Filas(listOfNotNull("Serie" to c.serieNueva, c.modeloNuevo.takeIf { it.isNotBlank() }?.let { "Modelo" to it }, c.fwNuevo.takeIf { it.isNotBlank() }?.let { "Bill-set" to it }))
                Text("Billetero anterior", style = ActaType.Label, modifier = Modifier.padding(top = 12.dp))
                if (c.serieAnt != null) Filas(listOfNotNull("Serie" to c.serieAnt, c.modeloAnt.takeIf { it.isNotBlank() }?.let { "Modelo" to it }, c.fwAnt.takeIf { it.isNotBlank() }?.let { "Bill-set" to it }))
                else Text("No hay otro billetero con este N° de máquina en este teléfono.", style = ActaType.Body.copy(color = Acta.Ink2), modifier = Modifier.padding(top = 4.dp))
                FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActaChip("Nuevo", !usado, { usado = false })
                    ActaChip("Usado", usado, { usado = true })
                }
                Text(
                    "Queda anotado como «Lo cambié» en el historial de Billeteros de la Bitácora, y el billetero anterior deja de estar asociado a esta máquina.",
                    style = ActaType.Label, modifier = Modifier.padding(top = 12.dp)
                )
            }
        },
        confirmButton = { ActaButton("Registrar cambio", onClick = { vm.registrarCambio(usado) }, filled = true, height = 44.dp, modifier = Modifier.widthIn(min = 150.dp)) },
        dismissButton = { ActaButton("No fue un cambio", onClick = { vm.cerrarCambio() }, height = 44.dp, modifier = Modifier.widthIn(min = 110.dp)) }
    )
}
