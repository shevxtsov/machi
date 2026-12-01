package app.machi.phone

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.machi.BuildConfig
import app.machi.R
import app.machi.appGraph

class MainActivity : ComponentActivity() {

    private val locationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        appGraph.location.onPermissionMaybeChanged()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Weather is polled while the phone app is open (and while Android Auto shows the app).
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            private var release: (() -> Unit)? = null
            override fun onStart(owner: LifecycleOwner) {
                release = appGraph.weather.acquire()
            }

            override fun onStop(owner: LifecycleOwner) {
                release?.invoke()
                release = null
            }
        })

        if (savedInstanceState == null &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            locationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
        }

        setContent {
            MachiTheme { MachiPhoneApp() }
        }
    }
}

private enum class Tab(val titleRes: Int) {
    PREVIEW(R.string.tab_preview),
    DEBUG(R.string.tab_debug),
    SETTINGS(R.string.tab_settings),
    DIAGNOSTICS(R.string.tab_diagnostics),
    ABOUT(R.string.tab_about),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MachiPhoneApp() {
    // The debug tab (overrides, "run all states", FPS) exists only in debug builds.
    val tabs = remember { Tab.entries.filter { BuildConfig.DEBUG || it != Tab.DEBUG } }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding()) {
            PrimaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 0.dp) {
                tabs.forEachIndexed { i, t ->
                    Tab(
                        selected = tab == i,
                        onClick = { tab = i },
                        text = { Text(stringResource(t.titleRes), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    )
                }
            }
            when (tabs[tab.coerceIn(0, tabs.lastIndex)]) {
                Tab.PREVIEW -> PreviewScreen()
                Tab.DEBUG -> DebugScreen()
                Tab.SETTINGS -> SettingsScreen()
                Tab.DIAGNOSTICS -> DiagnosticsScreen()
                Tab.ABOUT -> AboutScreen()
            }
        }
    }
}

@Composable
fun MachiTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
