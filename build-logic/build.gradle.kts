plugins {
    `kotlin-dsl`
}

repositories {
    google()
    mavenCentral()
    gradlePluginPortal()
    maven { url = uri("/workspace/.m2/repository") }
}

dependencies {
    implementation(libs.kotlin.gradle.plugin)
    implementation(libs.android.gradle.plugin)
    implementation(libs.kotlin.compose.compiler.plugin)
    implementation(libs.weft.gradle.plugin)
}
