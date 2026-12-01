import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import run.thespot.weft.gradle.WeftExtension

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("run.thespot.weft.verify")
}

val moduleNamespace = "com.easternkite.grrdrivelog." +
    project.path.trim(':').replace(':', '.')

val compileSdkLevel = providers.gradleProperty("android.compileSdk").get().toInt()
val compileSdkMinorLevel = providers.gradleProperty("android.compileSdkMinor").orNull?.toInt()

kotlin {
    android {
        namespace = moduleNamespace
        // AGP 9 supports minor API levels (37.1) only through the CompileSdkSpec DSL; the plain
        // compileSdk property is an Int. Compose 1.13 requires 37.1, so every module uses the spec.
        if (compileSdkMinorLevel != null) {
            compileSdk {
                version = release(compileSdkLevel) {
                    minorApiLevel = compileSdkMinorLevel
                }
            }
        } else {
            compileSdk = compileSdkLevel
        }
        minSdk = providers.gradleProperty("android.minSdk").get().toInt()

        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }

        withHostTest {
            isReturnDefaultValues = true
        }
    }

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
    }
}

extensions.configure<WeftExtension>("weft") {
    enforceDependencyWhitelist.set(true)
}
