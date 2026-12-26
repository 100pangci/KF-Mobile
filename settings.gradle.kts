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
rootProject.name = "KF-Mobile"
include(":shared", ":androidApp")

// Keep the synthetic site, old sources and benchmark dependencies out of regular builds.
providers.gradleProperty("kfBenchmark").orNull?.let { version ->
    require(version in setOf("v1", "v2", "baseline2", "v3", "baseline3", "v4", "baseline4", "v5", "baseline5", "v6")) { "Unknown isolated benchmark target" }
    include(":benchApp", ":benchmark")
}
