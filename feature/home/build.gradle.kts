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
            api(libs.compose.material3)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
