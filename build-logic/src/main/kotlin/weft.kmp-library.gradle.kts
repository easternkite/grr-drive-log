import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import run.thespot.weft.gradle.WeftExtension

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("run.thespot.weft.verify")
}

val moduleNamespace = "com.easternkite.grrdrivelog." +
    project.path.trim(':').replace(':', '.')

kotlin {
    android {
        namespace = moduleNamespace
        compileSdk = providers.gradleProperty("android.compileSdk").get().toInt()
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
