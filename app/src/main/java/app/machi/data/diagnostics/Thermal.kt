package app.machi.data.diagnostics

import android.content.Context
import android.os.PowerManager

/** Current thermal status name for diagnostics (the ThermalGovernor arrives in M5). */
fun thermalStatusName(context: Context): String {
    val pm = context.getSystemService(PowerManager::class.java) ?: return "?"
    return when (pm.currentThermalStatus) {
        PowerManager.THERMAL_STATUS_NONE -> "NONE"
        PowerManager.THERMAL_STATUS_LIGHT -> "LIGHT"
        PowerManager.THERMAL_STATUS_MODERATE -> "MODERATE"
        PowerManager.THERMAL_STATUS_SEVERE -> "SEVERE"
        PowerManager.THERMAL_STATUS_CRITICAL -> "CRITICAL"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "EMERGENCY"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "SHUTDOWN"
        else -> "?"
    }
}
