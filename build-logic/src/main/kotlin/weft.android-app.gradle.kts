import run.thespot.weft.gradle.WeftExtension

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("run.thespot.weft.verify")
}

val compileSdkLevel = providers.gradleProperty("android.compileSdk").get().toInt()
val compileSdkMinor = providers.gradleProperty("android.compileSdkMinor").orNull?.toInt()

android {
    if (compileSdkMinor != null) {
        compileSdk {
            version = release(compileSdkLevel) {
                minorApiLevel = compileSdkMinor
            }
        }
    } else {
        compileSdk = compileSdkLevel
    }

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
    installedTypes.addAll("GpsPlugin", "BluetoothPlugin")
}
