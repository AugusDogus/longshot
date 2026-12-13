// Tear's Kotlin host helper isn't published: build it from a Tear checkout, so it always speaks
// the protocol of the tear binary next to it.
val tearHome = providers.gradleProperty("tear.home").orElse(providers.environmentVariable("TEAR_HOME")).orNull
    ?: error("Set TEAR_HOME (or -Ptear.home) to a checkout of https://github.com/anomalyco/tear.")

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

rootProject.name = "longshot-tear-capture"
includeBuild("$tearHome/hosts/kotlin") {
    // The Android adapter isn't needed: the model runs on the JVM.
    dependencySubstitution { substitute(module("dev.tear:tear-host")).using(project(":tear-host")) }
}
