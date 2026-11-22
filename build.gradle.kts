plugins {
    alias(libs.plugins.android.application) apply false
}

buildscript {
    dependencies {
        // AGP 9 compiles Kotlin itself; this pins the Kotlin compiler version it uses.
        classpath(libs.kotlin.gradle.plugin)
    }
}
