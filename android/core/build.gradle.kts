// Pure Kotlin/JVM: models, portable formats and algorithms shared with iOS semantics. No Android dependencies.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(17)
}

// The ported Swift algorithms keep the shape of the iOS source; core/detekt.yml relaxes the structural rules for this module only.
detekt {
    config.setFrom(rootProject.files("config/detekt/detekt.yml"), files("detekt.yml"))
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(platform(libs.junit5.bom))
    testImplementation(libs.junit5.jupiter)
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.junit5.platform.launcher)
}

// Golden fixtures shared with the iOS tests; `Tests/Unit/FixtureExportTests.swift` regenerates them.
val sharedFixtures = rootProject.file("../Tests/Fixtures")

tasks.test {
    useJUnitPlatform()
    inputs.dir(sharedFixtures)
    systemProperty("fixtures.dir", sharedFixtures.absolutePath)
}
