package app.machi.render

/**
 * Quality levels of the ThermalGovernor (spec: "Производительность и нагрев"). The governor
 * itself arrives in M5; in M4 the level can only be overridden on the debug screen and stored.
 */
enum class ThermalLevel { NORMAL, WARM, HOT, BATTERY }
