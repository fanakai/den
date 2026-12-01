// The LiteRT-LM backend: .litertlm files on the CPU and the GPU, through Google's runtime from Google Maven.
plugins {
    id("com.android.library")
    kotlin("android")
    id("org.jetbrains.dokka")
    id("com.vanniktech.maven.publish")
}

val litertlm = "0.20.0"

mavenPublishing {
    configure(com.vanniktech.maven.publish.AndroidSingleVariantLibrary("release", sourcesJar = true, publishJavadocJar = false))
}
val javadocJar = tasks.register<Jar>("dokkaJavadocJar") {
    archiveClassifier.set("javadoc")
    from(tasks.named("dokkaHtml"))
}
publishing.publications.withType<MavenPublication>().configureEach { artifact(javadocJar) }

android {
    namespace = "ai.fanak.den.backend.litertlm"
    compileSdk = 36

    defaultConfig {
        consumerProguardFiles("consumer-rules.pro")
        minSdk = 28
        ndk { abiFilters += "arm64-v8a" }
        buildConfigField("String", "LITERTLM_VERSION", "\"$litertlm\"")
    }

    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    jvmToolchain(17)
}

android.testOptions.unitTests.all {
    it.testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

// The LiteRT-LM AAR carries its licence and the notices of the code in its native library: they ship under
// assets/den/notices/litertlm, taken from the AAR of the version in use, so every app with this backend carries them.
val litertlmAar: Configuration by configurations.creating {
    isTransitive = false
    isCanBeConsumed = false
}

abstract class CopyNotices : DefaultTask() {
    @get:InputFiles
    abstract val aar: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val fs: FileSystemOperations

    @get:Inject
    abstract val archives: ArchiveOperations

    @TaskAction
    fun run() {
        val files = aar.files
        check(files.size == 1) { "Expected one LiteRT-LM AAR, got $files" }
        fs.sync {
            from(archives.zipTree(files.single())) { include("LICENSE", "THIRD_PARTY_NOTICE.txt"); into("den/notices/litertlm") }
            into(outputDir)
        }
        check(outputDir.file("den/notices/litertlm/THIRD_PARTY_NOTICE.txt").get().asFile.exists()) {
            "The LiteRT-LM AAR has no THIRD_PARTY_NOTICE.txt any more"
        }
    }
}

val copyNotices = tasks.register<CopyNotices>("copyNotices") {
    aar.from(litertlmAar)
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyNotices, CopyNotices::outputDir)
    }
}

dependencies {
    api(project(":core"))
    implementation("com.google.ai.edge.litertlm:litertlm-android:$litertlm")
    litertlmAar("com.google.ai.edge.litertlm:litertlm-android:$litertlm@aar")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    testImplementation(kotlin("test-junit"))
}
