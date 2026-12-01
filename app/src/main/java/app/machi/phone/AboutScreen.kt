package app.machi.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import app.machi.BuildConfig
import app.machi.appGraph
import app.machi.city.AndroidAssetSource
import app.machi.city.CityRegistry

/** Data sources and licences. Open-Meteo requires attribution under CC BY 4.0. */
@Composable
fun AboutScreen() {
    val context = LocalContext.current
    val cities = context.appGraph.cities.cities
    val source = remember { AndroidAssetSource(context.assets) }
    // Every city in the app, not only the chosen one: all of them are shipped.
    val cityLicenses = remember(cities) {
        cities.map { c -> Triple(c.name, c.attribution, c.licensesPath?.let(source::readText)?.let(::plainMarkdown)) }
    }
    val iblLicenses = remember { source.readText(CityRegistry.SHARED_LICENSES)?.let(::plainMarkdown) }
    val linkStyle = TextLinkStyles(SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline))

    Column(
        Modifier.padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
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
        for ((name, attribution, licenses) in cityLicenses) {
            if (cityLicenses.size > 1) Text(name, style = MaterialTheme.typography.titleSmall)
            attribution?.let { Text(it) }
            licenses?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
        iblLicenses?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        Text("Рендер: Filament (Apache 2.0).")
    }
}

/** LICENSES.md as plain text: headings, tables and code marks stripped. */
private fun plainMarkdown(md: String): String = md.lines()
    .filterNot { it.trimStart().startsWith("| ---") || it.trimStart().startsWith("| Файл") || it.trimStart().startsWith("| Что") }
    .joinToString("\n") { line ->
        line.trim()
            .removePrefix("# ").removePrefix("#")
            .replace("`", "")
            .let { if (it.startsWith("|")) it.trim('|').split("|").joinToString(" · ") { c -> c.trim() } else it }
    }
    .replace(Regex("\n{3,}"), "\n\n")
    .trim()
