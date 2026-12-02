plugins {
    id("weft.kmp-library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":core:drivelog"))
            api(libs.weft.core)
            api(libs.weft.gps)
            api(libs.weft.bluetooth)
            api(libs.weft.live)
            api(libs.koin.core)
            api(libs.kotlinx.coroutines.core)
        }
        androidMain.dependencies {
            implementation(libs.kotlinx.coroutines.android)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

weft {
    // These capabilities are installed by contribution classes that live in Weft artifacts, so the
    // source scan cannot see their `install(...)` calls.
    installedTypes.addAll("GpsPlugin", "BluetoothPlugin")
}
