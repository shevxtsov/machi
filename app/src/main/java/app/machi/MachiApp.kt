package app.machi

import android.app.Application
import app.machi.render.FilamentRuntime

class MachiApp : Application() {

    val graph: AppGraph by lazy { AppGraph(this) }

    override fun onCreate() {
        super.onCreate()
        FilamentRuntime.init()
    }
}
