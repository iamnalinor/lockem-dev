import dev.detekt.gradle.extensions.FailOnSeverity
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Lockem's own detekt rules. Runs on the build machine only, never in the APK.
plugins {
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.detekt)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        allWarningsAsErrors =
            providers.gradleProperty("lockem.warningsAsErrors").map(String::toBoolean).orElse(true)
    }
}

detekt {
    buildUponDefaultConfig = true
    failOnSeverity = FailOnSeverity.Info
    config.setFrom(rootProject.file("config/detekt.yml"))
}

dependencies {
    compileOnly(libs.detekt.api)
    testImplementation(libs.detekt.api)
    testImplementation(libs.detekt.test)
    testImplementation(libs.detekt.test.assertj)
    testImplementation(libs.detekt.test.junit)
    testImplementation(libs.assertj.core)
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    // Without this a snippet that does not compile just yields no findings.
    systemProperty("compile-test-snippets", "true")
}
