plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "ai.fanak.den.testapp"
    compileSdk = 36
    // The NDK of backends/llamacpp, so the native libraries are stripped when the APK is packed.
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "ai.fanak.den.testapp"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += "arm64-v8a" }
    }

    // Debug builds the native code without optimization (~3x slower decode); test with release.
    buildTypes {
        release { signingConfig = signingConfigs.getByName("debug") }
    }

    // With the Hexagon NPU (den.hexagon), native libraries are extracted: the DSP reads its skel from that folder.
    packaging { jniLibs { useLegacyPackaging = !providers.gradleProperty("den.hexagon").orNull.isNullOrBlank() } }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":sdk:kotlin"))
    implementation(project(":backends:llamacpp"))
    implementation(project(":backends:litertlm"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
