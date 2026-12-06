pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

rootProject.name = "logguard"
include("apps:api", "apps:shop", "apps:collector", "apps:loadgen")

