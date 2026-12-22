// Book downloads from S3, the built-in library catalog, the Cognito account session, the operator API clients.
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

// The built-in library's fallback metadata is the iOS file itself, copied at build time rather than duplicated.
val bundledMetadataDirectory = layout.buildDirectory.dir("generated/bundledMetadata")
val copyBundledMetadata by tasks.registering(Copy::class) {
    from(rootDir.resolve("../App/Resources/BookLibraryMetadata.json"))
    into(bundledMetadataDirectory)
}

// The Cognito pool, hosted login and API of the iOS app (AccountSession.swift, BuiltinLibraryService.swift). Another
// backend is selected with Gradle properties, e.g. `-Pfll.accountApiUrl=https://…`; the values are validated at runtime.
fun accountProperty(name: String, default: String): String = (project.findProperty(name) as String?) ?: default

android {
    namespace = "com.rubleuskia.foreignlanguagelearner.network"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        buildConfigField(
            "String",
            "ACCOUNT_CLIENT_ID",
            "\"${accountProperty("fll.accountClientId", "6lsol40jf4jq189v89ar5o73cu")}\"",
        )
        buildConfigField(
            "String",
            "ACCOUNT_LOGIN_URL",
            "\"${accountProperty(
                "fll.accountLoginUrl",
                "https://fll-operator-558378327643.auth.eu-north-1.amazoncognito.com",
            )}\"",
        )
        buildConfigField(
            "String",
            "ACCOUNT_API_URL",
            "\"${accountProperty("fll.accountApiUrl", "https://5h6q49tdi4.execute-api.eu-north-1.amazonaws.com")}\"",
        )
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // android.util.Log in the session and login code returns nothing instead of throwing in JVM tests.
        unitTests.isReturnDefaultValues = true
    }

    sourceSets.getByName("main").resources.srcDir(bundledMetadataDirectory)
}

tasks.named("preBuild") { dependsOn(copyBundledMetadata) }

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(project(":core"))
    implementation(project(":data"))
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.androidx.browser)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}
