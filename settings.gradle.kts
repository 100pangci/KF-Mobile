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
    require(version in setOf("v1", "v2")) { "Use -PkfBenchmark=v1 or -PkfBenchmark=v2" }
    include(":benchApp", ":benchmark")
}
