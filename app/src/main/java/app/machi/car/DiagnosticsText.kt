package app.machi.car

import app.machi.data.car.SpeedDelivery
import app.machi.render.LiveStatus
import app.machi.render.ThermalSnapshot
import app.machi.render.ThermalStatus
import java.util.Locale

/** Short texts about the live mode and heat, shared by the car and phone diagnostics. */
object DiagnosticsText {

    /** "анимация: 30 fps" or "анимация: выкл — едем". */
    fun live(s: LiveStatus): String {
        val d = s.decision
        val text = if (d.animated) "анимация: ${d.fps} fps" else "анимация: выкл — ${d.reason?.text ?: "—"}"
        return if (s.motionOverridden) "$text (движение из отладки)" else text
    }

    /** "нагрев: NORMAL (NONE, запас 0.42, батарея 31.5 °C, 78 %)". */
    fun thermal(t: ThermalSnapshot): String {
        val r = t.reading
        val parts = listOfNotNull(
            ThermalStatus.name(r.status),
            r.headroom?.let { String.format(Locale.US, "запас %.2f", it) },
            r.batteryTempC?.let { String.format(Locale.US, "батарея %.1f °C", it) },
            r.batteryPercent?.let { "$it %" + if (r.charging == true) " ⚡" else "" },
        )
        val level = t.level.name + if (t.override != null) " (отладка)" else ""
        return "нагрев: $level (${parts.joinToString(", ")})"
    }

    /** How the host sends the speed (OPEN_QUESTIONS №11). */
    fun delivery(d: SpeedDelivery): String = when (d) {
        SpeedDelivery.NONE -> "скорости не было"
        SpeedDelivery.ON_CHANGE -> "хост шлёт при изменении"
        SpeedDelivery.STREAM -> "хост шлёт поток"
    }
}
