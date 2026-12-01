package app.machi.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.machi.appGraph
import app.machi.settings.WeatherSource

/** Phone settings. Same DataStore as Android Auto, so changes apply in the car too. */
@Composable
fun SettingsScreen() {
    val graph = LocalContext.current.appGraph
    val settings by graph.settings.settings.collectAsState()
    val city by graph.city.collectAsState()

    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Город", style = MaterialTheme.typography.titleMedium)
        // Cities come from assets/cities/*/city.json; switching without restart arrives in M6.
        graph.cities.cities.forEach { c ->
            Row(
                Modifier.fillMaxWidth().selectable(
                    selected = city.id == c.id,
                    onClick = { graph.settings.setCity(c.id) },
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = city.id == c.id, onClick = null)
                Text("${c.name} — ${c.sceneTitle}", Modifier.padding(start = 12.dp))
            }
        }
        HorizontalDivider()

        Text("Погода", style = MaterialTheme.typography.titleMedium)
        WeatherSource.entries.forEach { source ->
            Row(
                Modifier.fillMaxWidth().selectable(
                    selected = settings.weatherSource == source,
                    onClick = { graph.settings.setWeatherSource(source) },
                ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = settings.weatherSource == source, onClick = null)
                Text(
                    when (source) {
                        WeatherSource.HERE -> "Здесь (по геолокации телефона)"
                        WeatherSource.SCENE_CITY -> "В городе сцены (${city.name})"
                    },
                    Modifier.padding(start = 12.dp),
                )
            }
        }
        HorizontalDivider()

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Анимация на стоянке", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(checked = settings.animateWhenParked, onCheckedChange = graph.settings::setAnimateWhenParked)
        }
        Text(
            "Через 5 с стоянки идут дождь и снег, качаются деревья (30 fps). В движении, без данных " +
                "о скорости, при нагреве или после 10 минут анимации сцена статична.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
