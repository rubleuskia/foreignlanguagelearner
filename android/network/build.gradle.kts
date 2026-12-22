// Book downloads from S3 and the built-in library catalog.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
}

// The built-in library's fallback metadata is the iOS file itself, copied at build time rather than duplicated.
val bundledMetadataDirectory = layout.buildDirectory.dir("generated/bundledMetadata")
val copyBundledMetadata by tasks.registering(Copy::class) {
    from(rootDir.resolve("../App/Resources/BookLibraryMetadata.json"))
    into(bundledMetadataDirectory)
}

android {
    namespace = "com.rubleuskia.foreignlanguagelearner.network"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets.getByName("main").resources.srcDir(bundledMetadataDirectory)
}

tasks.named("preBuild") { dependsOn(copyBundledMetadata) }

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
