plugins {
    id("weft.android-app")
    alias(libs.plugins.koin.compiler)
}

android {
    namespace = "com.easternkite.grrdrivelog.android"

    signingConfigs {
        getByName("debug") {
            // AGP's default debug keystore lives under the JVM's user.home, which is not writable in
            // every build environment. A checked-in throwaway debug key keeps local and CI builds
            // identical; release signing is supplied by the developer, never from this file.
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    defaultConfig {
        applicationId = "com.easternkite.grrdrivelog"
        versionCode = 28
        versionName = "0.2.26"
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(project(":core:drivelog"))
    implementation(project(":feature:recording"))
    implementation(project(":feature:home"))

    implementation(libs.weft.core)
    implementation(libs.weft.gps)
    implementation(libs.weft.bluetooth)
    implementation(libs.weft.live)
    implementation(libs.koin.core)
    implementation(libs.koin.annotations)

    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.weft.designsystem.montage)
    // Android Studio and layoutlib renderers inflate a @Preview through
    // androidx.compose.ui.tooling's ComposeViewAdapter; debug-only, never in a release build.
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.androidx.activity)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}


tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
    inputs.property("grrEndurance", providers.environmentVariable("GRR_ENDURANCE").orElse("0"))
    if (providers.environmentVariable("GRR_ENDURANCE").orNull == "1") {
        outputs.upToDateWhen { false }
        outputs.doNotCacheIf("Measure actual disk writes") { true }
    }
}
