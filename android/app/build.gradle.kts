plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.lyricswidget.app"
    compileSdk = 34
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.lyricswidget.app.release"
        minSdk = 26
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86") }
        targetSdk = 34
        versionCode = 28
        versionName = "2.0.0"
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".qa.rust"
            versionNameSuffix = "-rust-qa"
        }
        release {
            isMinifyEnabled = false
        }
    }

    packaging {
        jniLibs { useLegacyPackaging = true }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

// Compile and include the Rust cdylib as part of every Android app variant.
val nativeCrate = rootProject.layout.projectDirectory.dir("../lyrics-core")
val nativeOutput = layout.buildDirectory.dir("generated/rustJniLibs")
val androidSdk = androidComponents.sdkComponents.sdkDirectory
val nativeBuild = tasks.register<Exec>("buildLyraRust") {
    group = "build"
    description = "Build the shared Rust backend for Android with the pinned NDK"
    workingDir(nativeCrate)
    inputs.files(nativeCrate.file("Cargo.toml"), nativeCrate.file("Cargo.lock"))
    inputs.dir(nativeCrate.dir("src"))
    inputs.property("androidNdkVersion", android.ndkVersion)
    outputs.dir(nativeOutput)
    commandLine("cargo", "ndk", "-t", "arm64-v8a", "-t", "armeabi-v7a", "-t", "x86_64", "-t", "x86",
        "--platform", "26", "-o", nativeOutput.get().asFile.absolutePath, "build", "--release", "--locked", "--lib")
    doFirst {
        val ndk = androidSdk.get().asFile.resolve("ndk/" + android.ndkVersion)
        check(ndk.isDirectory) { "Install Android NDK ${android.ndkVersion} from the SDK Manager." }
        nativeOutput.get().asFile.mkdirs()
        environment("ANDROID_NDK_HOME", ndk.absolutePath)
    }
}
android.sourceSets.named("main") { jniLibs.srcDir(nativeOutput) }
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(nativeBuild) }

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
}
