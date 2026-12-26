import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.androidApp)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.serialization)
}

val target = providers.gradleProperty("kfBenchmark").get()
val legacy = target == "v1"
val pinnedReader = target in setOf("baseline2", "baseline3", "baseline4", "baseline5")
val baseline = when (target) {
    "baseline5" -> "1b07d0742e3b4ed4ce96a855876b94fe09da5133"
    "baseline4" -> "13ae43eab3e0732bfb8071d91cf1db2ec9c6c9f1"
    "baseline3" -> "4708c968543ec54ada76cfc91a69b1b57754347c"
    "baseline2" -> "68e138b299539cc26112c2d47eecb32f70370d7b"
    else -> "3e9db0d1df0e0711d887387cd4e97244f0474518"
}
val snapshot = layout.buildDirectory.file("snapshot/$baseline.zip")
val archive = tasks.register<Exec>("archive") {
    workingDir(rootDir)
    outputs.file(snapshot)
    doFirst { snapshot.get().asFile.parentFile.mkdirs() }
    commandLine("git", "archive", "--format=zip", "--output=${snapshot.get().asFile}", baseline,
        "shared/src/commonMain/kotlin", if (pinnedReader) "shared/src/androidMain/kotlin" else "androidApp/src/main/kotlin/app/kf/mobile/AndroidFiles.kt")
}

abstract class BaselineSources : DefaultTask() {
    @get:InputFile abstract val sourceZip: RegularFileProperty
    @get:Input abstract val injectLegacyClient: Property<Boolean>
    @get:OutputDirectory abstract val output: DirectoryProperty

    @TaskAction fun extract() {
        val folder = output.get().asFile
        folder.deleteRecursively()
        folder.mkdirs()
        var injected = false
        ZipFile(sourceZip.get().asFile).use { zip ->
            for (entry in zip.entries()) {
                if (!entry.name.endsWith(".kt")) continue
                val file = folder.resolve(entry.name)
                file.parentFile.mkdirs()
                check(!file.exists())
                val code = zip.getInputStream(entry).use { it.readBytes().decodeToString() }
                // The pinned client predates the injectable transport. Only change this creation site.
                if (injectLegacyClient.get() && file.name == "ForumModel.kt") {
                    val original = "ForumClient(session, ::persist)"
                    check(code.split(original).size == 2)
                    file.writeText(code.replace(original, "ForumClient(session, ::persist, app.kf.bench.localClient())"))
                    injected = true
                } else file.writeText(code)
            }
        }
        check(injected == injectLegacyClient.get())
    }
}

val legacySources = tasks.register<BaselineSources>("legacySources") {
    dependsOn(archive)
    sourceZip.set(snapshot)
    injectLegacyClient.set(legacy)
    output.set(layout.buildDirectory.dir("generated/$target"))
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
        versionCode = when (target) {
            "v1" -> 1
            "v3", "baseline3" -> 3
            "v4", "baseline4" -> 4
            "v5", "baseline5" -> 5
            "v6" -> 6
            else -> 2
        }
        versionName = "0.$versionCode.0-bench"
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
        else if (pinnedReader) kotlin.srcDir("src/v2/kotlin")
        else kotlin.srcDirs("src/v2/kotlin", "../shared/src/commonMain/kotlin", "../shared/src/androidMain/kotlin")
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
    if (legacy || pinnedReader) onVariants { it.sources.kotlin!!.addGeneratedSourceDirectory(legacySources, BaselineSources::output) }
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
    implementation(libs.okio)
    implementation(libs.ktor.okhttp)
    implementation(libs.ktor.mock)
    implementation(libs.ksoup)
    implementation(libs.sqlite)
    implementation(libs.coil.base)
    if (!legacy && (!pinnedReader || target == "baseline5")) implementation(libs.coil.gif)
    implementation(libs.coil.compose)
    implementation(libs.coil.network)
}
