import run.thespot.weft.gradle.WeftExtension

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("run.thespot.weft.verify")
}

android {
    compileSdk = providers.gradleProperty("android.compileSdk").get().toInt()
    providers.gradleProperty("android.compileSdkMinor").orNull?.let { compileSdkMinor = it.toInt() }

    defaultConfig {
        minSdk = providers.gradleProperty("android.minSdk").get().toInt()
        targetSdk = providers.gradleProperty("android.compileSdk").get().toInt()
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
    installedTypes.addAll("GpsPlugin", "BluetoothPlugin")
}
