plugins {
    id("com.android.test") // Provided by the Android application plugin on the root classpath.
}

android {
    namespace = "app.kf.benchmark"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.sdkMinor.get().toInt()
        }
    }
    defaultConfig {
        minSdk = 31
        targetSdk = libs.versions.compileSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // FixtureChecks requires an explicit install/upgrade sequence, driven by run.py.
        testInstrumentationRunnerArguments["class"] = "app.kf.benchmark.ReaderBenchmark"
    }
    targetProjectPath = ":benchApp"
    experimentalProperties["android.experimental.self-instrumenting"] = true
    buildTypes {
        create("benchmark") {
            isDebuggable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
    beforeVariants(selector().all()) { it.enable = it.buildType == "benchmark" }
}

dependencies {
    implementation(libs.android.test.runner)
    implementation(libs.android.macrobenchmark)
    implementation(libs.android.uiautomator)
}
