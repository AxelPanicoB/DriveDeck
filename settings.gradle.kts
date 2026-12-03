pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // libadb-android (car apps mode) is published only there.
        maven("https://jitpack.io") { content { includeGroupByRegex("com[.]github[.]MuntashirAkon.*") } }
    }
}

rootProject.name = "CarAALink"
include(":app")
include(":protocol")
