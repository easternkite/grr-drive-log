pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        mavenLocal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)

    repositories {
        google()
        mavenCentral()
        mavenLocal()
    }
}

rootProject.name = "grr-drive-log"

// Weft app layout: top-level core/<capability> and feature/<capability> modules.
include(":androidApp", ":core:drivelog", ":feature:recording", ":feature:home", ":feature:overlay")

includeBuild("build-logic") { name = "grr-build-logic" }

// Consume Weft main (e3a58ea) from source so the app exercises the same modules the harness
// documents, without publishing artifacts back into the Weft checkout.
if (file("../weft").exists()) {
    includeBuild("../weft") {
        dependencySubstitution {
            substitute(module("run.thespot.weft:weft-core")).using(project(":weft-core"))
            substitute(module("run.thespot.weft:weft-gps")).using(project(":weft-sensor:gps"))
            substitute(module("run.thespot.weft:weft-bluetooth")).using(project(":weft-bluetooth"))
            substitute(module("run.thespot.weft:weft-live")).using(project(":weft-live"))
            substitute(module("run.thespot.weft:weft-navigation")).using(project(":weft-navigation"))
            substitute(module("run.thespot.weft:weft-designsystem-montage")).using(project(":weft-designsystem:montage"))
        }
    }
}
