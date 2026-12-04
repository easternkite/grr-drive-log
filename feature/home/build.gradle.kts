plugins {
    id("weft.kmp-library")
    id("weft.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
    alias(libs.plugins.koin.compiler)
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(project(":core:drivelog"))
            api(project(":feature:recording"))
            api(project(":feature:overlay"))
            api(libs.weft.core)
            // This feature owns its serializable routes and Navigation 3 entries.
            api(libs.weft.navigation)
            api(libs.jetbrains.navigation3.runtime)
            api(libs.koin.core)
            api(libs.compose.runtime)
            api(libs.compose.foundation)
            api(libs.compose.ui)
            api(libs.weft.designsystem.montage)
            // @Preview annotations for the screens and components in this module; compile-time only.
            implementation(libs.compose.ui.tooling.preview)
            implementation(libs.kotlinx.coroutines.core)
            implementation(libs.koin.annotations)
            implementation(libs.kotlinx.serialization.json)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}
