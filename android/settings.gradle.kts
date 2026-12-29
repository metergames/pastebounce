pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories { google(); mavenCentral() }
}
rootProject.name = "PasteBounce"
include(":app")

// Runs the phone's network code against the PC app. See tests/ProtocolHarness.kt.
include(":transfer-test")
project(":transfer-test").projectDir = file("../tests")
