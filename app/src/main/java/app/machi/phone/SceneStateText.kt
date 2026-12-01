package app.machi.phone

import app.machi.render.Colors
import app.machi.scene.DayPhase
import app.machi.scene.FogLevel
import app.machi.scene.Lighting
import app.machi.scene.Precip
import app.machi.scene.Rgb
import app.machi.scene.SceneFrame
import app.machi.scene.Season
import app.machi.scene.SnowLevel
import kotlin.math.roundToInt

/** SceneState as text under the preview (spec: "SceneState текстом под картинкой"). */
object SceneStateText {

    fun lines(frame: SceneFrame, debug: Boolean): List<String> {
        val s = frame.state
        val l = frame.lighting
        val trees = buildList {
            add("${s.season.label} ${s.foliageTint.hex()}")
            if (s.sakura) add("сакура ${s.sakuraTint.hex()}")
            if (s.frost) add("иней")
        }
        val ground = buildList {
            add("снег: ${s.snow.label}")
            add("мокро ${(s.wetness * 100).roundToInt()} %")
            if (s.icing) add("изморозь")
        }
        val sky = buildList {
            add("облачность ${(s.cloudiness * 100).roundToInt()} %")
            add("туман: ${s.fog.label}")
            add("осадки: ${s.precipitation.label}")
            if (s.storm) add("гроза")
        }
        return listOf(
            phaseText(l, debug),
            "Деревья: " + trees.joinToString(" · "),
            "Земля: " + ground.joinToString(" · "),
            "Небо: " + sky.joinToString(" · "),
            "Свет: солнце ${"%.0f".format(l.sunLux / 1000)} клк · IBL ${l.ibl} · " +
                "подсветка ${if (s.emissiveOn) "вкл" else "выкл"}" + (if (l.shadows) " · тени" else ""),
        )
    }

    private fun phaseText(l: Lighting, debug: Boolean): String {
        val b = l.blend
        val mix = if (b.inTransition) "  ·  ${b.from.label} → ${b.to.label} ${(b.t * 100).roundToInt()} %" else ""
        val source = if (debug) "  ·  отладка" else ""
        return "Фаза: ${b.phase.label}$mix$source  ·  EV ${"%.1f".format(l.ev100)}"
    }

    fun Rgb.hex(): String {
        fun c(v: Float) = (Colors.linearToSrgb(v) * 255f).roundToInt().coerceIn(0, 255)
        return "#%02X%02X%02X".format(c(r), c(g), c(b))
    }

    val Season.label: String
        get() = when (this) {
            Season.WINTER -> "зима"
            Season.SPRING -> "весна"
            Season.SUMMER -> "лето"
            Season.AUTUMN -> "осень"
        }

    val SnowLevel.label: String
        get() = when (this) {
            SnowLevel.NONE -> "нет"
            SnowLevel.LIGHT -> "на крышах"
            SnowLevel.HEAVY -> "везде"
        }

    val FogLevel.label: String
        get() = when (this) {
            FogLevel.NONE -> "нет"
            FogLevel.HAZE -> "дымка"
            FogLevel.FOG -> "туман"
        }

    val Precip.label: String
        get() = when (this) {
            Precip.NONE -> "нет"
            Precip.RAIN -> "дождь"
            Precip.SNOW -> "снег"
        }
}

val DayPhase.label: String
    get() = when (this) {
        DayPhase.NIGHT -> "Ночь"
        DayPhase.DAWN -> "Рассвет"
        DayPhase.DAY -> "День"
        DayPhase.GOLDEN -> "Золотой час"
        DayPhase.DUSK -> "Сумерки"
    }
