package cl.reabill.monitor.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cl.reabill.monitor.ui.theme.ActaType

@Composable
internal fun BienvenidaConectar() {
    Column(Modifier.padding(horizontal = Gutter).padding(top = 24.dp, bottom = 8.dp)) {
        Text("Conecta un billetero", style = ActaType.Title, modifier = Modifier.semantics { heading() })
    }
}
