plugins {
    alias(libs.plugins.kmp)
    alias(libs.plugins.androidKmp)
    alias(libs.plugins.compose)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.serialization)
}

kotlin {
    android {
        namespace = "app.kf.mobile.shared"
        compileSdk {
            version = release(libs.versions.compileSdk.get().toInt()) {
                minorApiLevel = libs.versions.sdkMinor.get().toInt()
            }
        }
        minSdk = libs.versions.minSdk.get().toInt()
        androidResources.enable = true
        withHostTestBuilder {}.configure {}
        withDeviceTestBuilder { sourceSetTreeName = "test" }.configure {
            instrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        }
    }
    iosArm64()
    iosSimulatorArm64()
    sourceSets {
        commonMain.dependencies {
            implementation(libs.compose.runtime)
            implementation(libs.compose.ui)
            implementation(libs.compose.foundation)
            implementation(libs.compose.material3)
            implementation(libs.lifecycle.compose)
            implementation(libs.coroutines.core)
            implementation(libs.json)
            implementation(libs.ktor.core)
            implementation(libs.okio)
            implementation(libs.ksoup)
            implementation(libs.sqlite)
            implementation(libs.coil.compose)
            implementation(libs.coil.network)
        }
        androidMain.dependencies {
            implementation(libs.activity.compose)
            implementation(libs.ktor.okhttp)
            implementation(libs.coil.base)
            implementation(libs.coil.gif)
        }
        getByName("androidDeviceTest").dependencies {
            implementation(libs.lifecycle.viewmodel)
            implementation(libs.android.test.runner)
            implementation(libs.android.compose.test)
            implementation(libs.android.compose.manifest)
        }
        iosMain.dependencies { implementation(libs.ktor.darwin) }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.coroutines.test)
            implementation(libs.ktor.mock)
        }
    }
}
