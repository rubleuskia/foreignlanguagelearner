import io.gitlab.arturbosch.detekt.Detekt

plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
    alias(libs.plugins.detekt)
}

// One detekt configuration for every module: the default rule set plus config/detekt/detekt.yml,
// with the ktlint-based formatting rules. `./gradlew detekt` checks, `./gradlew detekt --auto-correct` fixes formatting.
allprojects {
    apply(plugin = "io.gitlab.arturbosch.detekt")

    detekt {
        buildUponDefaultConfig = true
        config.setFrom(rootProject.files("config/detekt/detekt.yml"))
        source.setFrom(
            files(
                "src/main/kotlin",
                "src/debug/kotlin",
                "src/release/kotlin",
                "src/test/kotlin",
                "src/androidTest/kotlin",
                "build.gradle.kts",
            ),
        )
    }

    dependencies {
        "detektPlugins"(rootProject.libs.detekt.formatting)
    }

    tasks.withType<Detekt>().configureEach {
        jvmTarget = "17"
        reports {
            html.required.set(false)
            xml.required.set(false)
            sarif.required.set(false)
            md.required.set(false)
        }
    }
}
