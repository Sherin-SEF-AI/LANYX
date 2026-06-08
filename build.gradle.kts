// Top-level build file. Plugin versions come from gradle/libs.versions.toml.
plugins {
    alias(libs.plugins.android.application) apply false
    // Kotlin is built into AGP 9+ — no separate Kotlin plugin.
}
