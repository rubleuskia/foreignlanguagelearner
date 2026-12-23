plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// The six bundled covers and the iOS key → resource-name map are copied from the iOS tree at build time, so the
// Android app never carries a second copy of either (see knowledgebase/DECISIONS.md).
val bundledCoversDirectory = layout.buildDirectory.dir("generated/bundledCovers")
val copyBundledCovers by tasks.registering(Copy::class) {
    from(rootDir.resolve("../App/Resources/Covers")) { include("*.jpg") }
    into(bundledCoversDirectory.map { it.dir("drawable-nodpi") })
    rename { it.replace('-', '_') }
}
// The subtitle capture script is shared with the iOS app and its share extension; it is copied, never duplicated.
val youtubeCaptureDirectory = layout.buildDirectory.dir("generated/youtubeCapture")
val copyYouTubeCapture by tasks.registering(Copy::class) {
    from(rootDir.resolve("../Shared/YouTubeCapture.js"))
    into(youtubeCaptureDirectory)
}
val stringKeysDirectory = layout.buildDirectory.dir("generated/stringKeys")
val copyStringKeys by tasks.registering(Copy::class) {
    from(rootDir.resolve("../tools/android-strings/keys.json"))
    into(stringKeysDirectory)
    rename { "string-keys.json" }
}

android {
    namespace = "com.rubleuskia.foreignlanguagelearner"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.rubleuskia.foreignlanguagelearner"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.0.1"
        testInstrumentationRunner = "com.rubleuskia.foreignlanguagelearner.HiltTestRunner"
    }

    sourceSets.getByName("main") {
        res.srcDir(bundledCoversDirectory)
        assets.srcDir(stringKeysDirectory)
        assets.srcDir(youtubeCaptureDirectory)
    }

    testOptions {
        // The activity view-model and dashboard tests run on Robolectric: Room in memory, Compose on the JVM.
        unitTests.isIncludeAndroidResources = true
        // android.util.Log and Context in the account model return nothing instead of throwing in JVM tests.
        unitTests.isReturnDefaultValues = true
        managedDevices {
            localDevices {
                create("pixel7Api35") {
                    device = "Pixel 7"
                    apiLevel = 35
                    systemImageSource = "aosp-atd"
                }
            }
        }
    }

    androidResources {
        // The three interface languages of the iOS app; strings come from tools/android-strings.
        localeFilters += listOf("ru", "en", "pl")
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        // The reader view-model tests run in-memory Room and a fake Media3 player under Robolectric.
        unitTests.isIncludeAndroidResources = true
    }

    lint {
        lintConfig = file("lint.xml")
        abortOnError = true
        warningsAsErrors = false
        checkDependencies = true
        // Unused strings are expected while the screens are stubs: every iOS string is converted up front.
        disable += listOf("UnusedResources")
    }
}

kotlin {
    jvmToolchain(17)
}

tasks.named("preBuild") {
    dependsOn(copyBundledCovers, copyStringKeys, copyYouTubeCapture)
}

dependencies {
    implementation(project(":core"))
    implementation(project(":data"))
    implementation(project(":network"))
    implementation(project(":playback"))
    implementation(project(":reader"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material3.adaptive.navigation.suite)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.datastore.preferences)
    implementation(libs.media3.ui)
    implementation(libs.room.runtime)
    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.hilt.android)
    implementation(libs.hilt.navigation.compose)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.junit)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.hilt.android.testing)
    kspAndroidTest(libs.hilt.compiler)
    debugImplementation(libs.compose.ui.test.manifest)
}
