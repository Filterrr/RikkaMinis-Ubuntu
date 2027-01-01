pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement { repositories { mavenCentral() } }
rootProject.name = "rikka-desktop"
include(":shared-core", ":service")
project(":shared-core").projectDir = file("../shared/core")
