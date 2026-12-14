pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "SyncNest"
include(":core", ":desktop")
// The desktop build machines (Windows, Linux) do not need the Android SDK.
if (System.getenv("SYNCNEST_DESKTOP_ONLY") == null) include(":app")
