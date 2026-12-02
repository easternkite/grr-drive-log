import run.thespot.weft.gradle.WeftExtension

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("run.thespot.weft.verify")
}

val compileSdkLevel = providers.gradleProperty("android.compileSdk").get().toInt()
val compileSdkMinorLevel = providers.gradleProperty("android.compileSdkMinor").orNull?.toInt()

android {
    compileSdk = compileSdkLevel
    // The application extension has both forms; compileSdkMinor is the one AGP applies on the app
    // side (the CompileSdkSpec form is used by the KMP library convention).
    compileSdkMinor = compileSdkMinorLevel

    defaultConfig {
        minSdk = providers.gradleProperty("android.minSdk").get().toInt()
        targetSdk = providers.gradleProperty("android.targetSdk").orNull?.toInt() ?: compileSdkLevel
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

extensions.configure<WeftExtension>("weft") {
    enforceDependencyWhitelist.set(true)
    installedTypes.addAll("GpsPlugin", "BluetoothPlugin", "LiveActivityPlugin")
}
