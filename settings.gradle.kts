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

// Consume Weft from source when a sibling checkout is present (the harness/CI layout), so the app
// exercises the same modules those documents describe, without publishing artifacts back into the
// Weft checkout. A clean clone with no ../weft builds against the published Weft release pinned as
// `weft` in gradle/libs.versions.toml; set -Pgrr.useLocalWeft=true to demand the source layout.
val weftSibling = file("../weft")
val useLocalWeft = providers.gradleProperty("grr.useLocalWeft")
    .map(String::toBoolean)
    .getOrElse(weftSibling.exists())
check(!useLocalWeft || weftSibling.isDirectory) {
    "grr.useLocalWeft=true needs a Weft checkout at ${weftSibling.path}; clone run-spot/Weft there " +
        "or drop the flag to build against the published Weft release"
}

if (useLocalWeft && weftSibling.exists()) {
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
