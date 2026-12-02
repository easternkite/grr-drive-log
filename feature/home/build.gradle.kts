plugins {
    id("weft.kmp-library")
    id("weft.compose")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":core:drivelog"))
            api(project(":feature:recording"))
            api(libs.weft.core)
            api(libs.koin.core)
            api(libs.compose.runtime)
            api(libs.compose.foundation)
            api(libs.compose.ui)
            api(libs.montage)
            // @Preview annotations for the screens and components in this module; compile-time only.
            implementation(libs.compose.ui.tooling.preview)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
