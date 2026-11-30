plugins {
    alias(libs.plugins.android.application) apply false
    // Kotlin is built into AGP 9; the plugin is declared only to pin the Kotlin version.
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
