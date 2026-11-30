package app.machi.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import app.machi.BuildConfig

/** Data sources and licences. Open-Meteo requires attribution under CC BY 4.0. */
@Composable
fun AboutScreen() {
    val linkStyle = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Machi ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.titleLarge)
        Text("Личное приложение для Android Auto: 3D-квартал, погода и данные машины.")
        HorizontalDivider()
        Text("Источники данных", style = MaterialTheme.typography.titleMedium)
        Text(
            buildAnnotatedString {
                append("Weather data by ")
                withLink(LinkAnnotation.Url("https://open-meteo.com/", linkStyle)) { append("Open-Meteo.com") }
                append(" — ")
                withLink(LinkAnnotation.Url("https://creativecommons.org/licenses/by/4.0/", linkStyle)) { append("CC BY 4.0") }
            },
        )
        Text("3D-модели зданий: Project PLATEAU (MLIT) — появятся вместе со сценой Осаки (M3).")
        Text("Рендер: Filament (Apache 2.0).")
    }
}
