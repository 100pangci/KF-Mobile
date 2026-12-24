plugins {
    alias(libs.plugins.androidApp)
    alias(libs.plugins.composeCompiler)
}

// CI archives include the count because git history is absent after extraction.
val archivedCount = rootProject.file("version-code.txt")
val hasGit = rootProject.file(".git").exists()
fun gitRevision(vararg options: String) = providers.exec {
    workingDir(rootProject.projectDir)
    commandLine("git", *options)
}.standardOutput.asText.get().trim()
val commitCount = when {
    hasGit && gitRevision("rev-parse", "--is-shallow-repository") == "false" -> gitRevision("rev-list", "--count", "HEAD").toInt()
    !hasGit && archivedCount.isFile -> archivedCount.readText().trim().toInt()
    else -> null
}

android {
    namespace = "app.kf.mobile"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.sdkMinor.get().toInt()
        }
    }
    defaultConfig {
        applicationId = "app.kf.mobile"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.compileSdk.get().toInt()
        versionCode = commitCount ?: 1
        versionName = "1.1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures { compose = true }
    // Keep the default strings and the two supported UI languages, including system component strings.
    androidResources.localeFilters.addAll(listOf("zh", "en"))
    // Deliver one APK for all ABIs. Android extracts only the installed ABI's compressed libraries.
    packaging.jniLibs.useLegacyPackaging = true
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// A shallow development checkout may run Debug but must not create a misleading Release.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    val count = commitCount
    doFirst { check(count != null && count > 5) { "Release requires full Git history or version-code.txt from the source archive" } }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.activity.compose)
    implementation(libs.compose.material3)
    implementation(libs.lifecycle.viewmodel)
}
