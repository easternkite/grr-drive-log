plugins {
    id("weft.kmp-library")
    id("weft.compose")
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvm()

    sourceSets {
        commonMain.dependencies {
            api(project(":core:drivelog"))
            api(libs.compose.runtime)
            api(libs.compose.foundation)
            api(libs.compose.ui)
            // @Preview for the HUD components; compile-time only.
            implementation(libs.compose.ui.tooling.preview)
        }
        androidMain.dependencies {
            // The WeftTheme -> OverlayHudTheme bridge; the design system itself is the app's job.
            implementation(libs.weft.core)
        }
        commonTest.dependencies {
            implementation(libs.kotlinx.coroutines.test)
        }
    }
}

weft {
    // Shared Android + JVM Compose HUD primitives; the Android app owns the design-system leaf
    // and bridges LocalWeftTheme through OverlayHudTheme.fromWeft(...).
    requireDesignSystemForComposeUi = false
}

tasks.register<JavaExec>("renderOverlay") {
    group = "overlay"
    description = "Headless HUD renderer; pass flags with -PoverlayArgs=\"--session ... --preview-png ...\""
    dependsOn("jvmMainClasses")
    val jvmMain = kotlin.jvm().compilations.getByName("main")
    classpath = jvmMain.output.allOutputs + jvmMain.runtimeDependencyFiles
    mainClass.set("com.easternkite.grrdrivelog.overlay.render.OverlayRenderMainKt")
    workingDir = rootProject.projectDir
    args((project.findProperty("overlayArgs") as String? ?: "").split(" ").filter { it.isNotBlank() })
}
