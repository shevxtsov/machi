package app.machi

import android.app.Application
import app.machi.render.FilamentRuntime

class MachiApp : Application() {
    override fun onCreate() {
        super.onCreate()
        FilamentRuntime.init()
    }
}
