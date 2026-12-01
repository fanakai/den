plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "ai.fanak.den.demo"
    compileSdk = 36
    // The NDK of backends/llamacpp, so the native libraries are stripped when the APK is packed.
    ndkVersion = "29.0.14206865"

    defaultConfig {
        applicationId = "ai.fanak.den.demo"
        minSdk = 28
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        ndk { abiFilters += "arm64-v8a" }
    }

    buildTypes {
        // Minified as most apps ship, so the consumer rules of the SDK and the backends are checked.
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")
        }
    }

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
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
}
