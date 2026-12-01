pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        maven { url = uri("/workspace/.m2/repository") }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)

    repositories {
        google()
        mavenCentral()
        maven { url = uri("/workspace/.m2/repository") }
    }
}

rootProject.name = "grr-drive-log"

// Weft app layout: top-level core/<capability> and feature/<capability> modules.
include(":androidApp", ":core:drivelog", ":feature:recording", ":feature:home")

includeBuild("build-logic")

// Consume Weft main (65aff0a) from source so the app exercises the same modules the harness
// documents, without publishing artifacts back into the Weft checkout.
includeBuild("../weft") {
    dependencySubstitution {
        substitute(module("run.thespot.weft:weft-core")).using(project(":weft-core"))
        substitute(module("run.thespot.weft:weft-gps")).using(project(":weft-sensor:gps"))
        substitute(module("run.thespot.weft:weft-bluetooth")).using(project(":weft-bluetooth"))
        substitute(module("run.thespot.weft:weft-live")).using(project(":weft-live"))
    }
}
