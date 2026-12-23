import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.androidApp)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.serialization)
}

val legacy = providers.gradleProperty("kfBenchmark").get() == "v1"
val baseline = "3e9db0d1df0e0711d887387cd4e97244f0474518"
val snapshot = layout.buildDirectory.file("snapshot/$baseline.zip")
val archive = tasks.register<Exec>("archive") {
    workingDir(rootDir)
    outputs.file(snapshot)
    doFirst { snapshot.get().asFile.parentFile.mkdirs() }
    commandLine("git", "archive", "--format=zip", "--output=${snapshot.get().asFile}", baseline,
        "shared/src/commonMain/kotlin", "androidApp/src/main/kotlin/app/kf/mobile/AndroidFiles.kt")
}

abstract class BaselineSources : DefaultTask() {
    @get:InputFile abstract val sourceZip: RegularFileProperty
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction fun extract() {
        val folder = output.get().asFile
        folder.deleteRecursively()
        folder.mkdirs()
        var injected = false
        ZipFile(sourceZip.get().asFile).use { zip ->
            for (entry in zip.entries()) {
                if (!entry.name.endsWith(".kt")) continue
                val file = folder.resolve(entry.name.substringAfterLast('/'))
                check(!file.exists())
                val code = zip.getInputStream(entry).use { it.readBytes().decodeToString() }
                // The pinned client predates the injectable transport. Only change this creation site.
                if (file.name == "ForumModel.kt") {
                    val original = "ForumClient(session, ::persist)"
                    check(code.split(original).size == 2)
                    file.writeText(code.replace(original, "ForumClient(session, ::persist, app.kf.bench.localClient())"))
                    injected = true
                } else file.writeText(code)
            }
        }
        check(injected)
    }
}

val legacySources = tasks.register<BaselineSources>("legacySources") {
    dependsOn(archive)
    sourceZip.set(snapshot)
    output.set(layout.buildDirectory.dir("generated/v1"))
}

android {
    namespace = "app.kf.bench"
    compileSdk {
        version = release(libs.versions.compileSdk.get().toInt()) {
            minorApiLevel = libs.versions.sdkMinor.get().toInt()
        }
    }
    defaultConfig {
        applicationId = "app.kf.mobile.bench"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.compileSdk.get().toInt()
        versionCode = if (legacy) 1 else 2
        versionName = if (legacy) "0.1.0-bench" else "0.2.0-bench"
    }
    buildTypes {
        create("benchmark") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            matchingFallbacks += "release"
        }
    }
    sourceSets.getByName("main").apply {
        if (legacy) kotlin.srcDir("src/v1/kotlin")
        else kotlin.srcDirs("src/v2/kotlin", "../shared/src/commonMain/kotlin", "../shared/src/androidMain/kotlin")
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
    if (legacy) onVariants { it.sources.kotlin!!.addGeneratedSourceDirectory(legacySources, BaselineSources::output) }
}

dependencies {
    implementation(libs.activity.compose)
    implementation(libs.compose.runtime)
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.lifecycle.compose)
    implementation(libs.lifecycle.viewmodel)
    implementation(libs.coroutines.core)
    implementation(libs.json)
    implementation(libs.ktor.core)
    implementation(libs.ktor.okhttp)
    implementation(libs.ktor.mock)
    implementation(libs.ksoup)
    implementation(libs.sqlite)
    implementation(libs.coil.base)
    implementation(libs.coil.compose)
    implementation(libs.coil.network)
}
