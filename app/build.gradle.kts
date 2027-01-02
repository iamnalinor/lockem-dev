import dev.detekt.gradle.extensions.FailOnSeverity
import org.gradle.api.tasks.PathSensitivity
import java.time.Duration

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.detekt)
    alias(libs.plugins.licensee)
}

android {
    namespace = "dev.nalinor.lockem"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "dev.nalinor.lockem"
        minSdk = 30
        // The spec ships with 36: targeting 37 brings a local network permission prompt on Android 17.
        //noinspection OldTargetApi
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
        // Phones and CI emulators. Nothing else gets the daemon.
        //noinspection ChromeOsAbiSupport
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    signingConfigs {
        // dev-debug.p12 is public on purpose, with Android's conventional debug password and alias,
        // so that a new dev build installs over the previous one. It signs only testOnly dev builds
        // and must never sign a release. CI checks its certificate on every APK.
        create("dev") {
            storeFile = file("dev-debug.p12")
            storeType = "pkcs12"
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        // Always testOnly (see src/dev), so Device Owner can be removed with adb.
        create("dev") {
            initWith(getByName("debug"))
            signingConfig = signingConfigs.getByName("dev")
        }
        release {
            isMinifyEnabled = false
        }
    }

    // AGP 9 creates unit test tasks only for testBuildType; `debug` is disabled below.
    testBuildType = "dev"

    flavorDimensions += "store"
    productFlavors {
        // GitHub and F-Droid: Android knows the app as Quick Gestures.
        create("github") {
            dimension = "store"
            applicationId = "com.quickgestures"
        }
        // Google Play keeps the base name and package.
        create("play") {
            dimension = "store"
        }
    }

    // Unit tests run against the dev build: it has the gallery of components.
    testBuildType = "dev"

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { configureUnitTest(it) }
        }
    }

    buildFeatures {
        compose = true
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    testOptions {
        unitTests.all { task ->
            task.useJUnitPlatform()
            task.inputs
                .file(rootProject.file("daemon/tests/combo_cases.txt"))
                .withPropertyName("comboCases")
                .withPathSensitivity(PathSensitivity.RELATIVE)
            task.inputs
                .file(rootProject.file("daemon/src/combo.c"))
                .withPropertyName("comboSource")
                .withPathSensitivity(PathSensitivity.RELATIVE)
            task.inputs
                .file(rootProject.file("daemon/src/combo.h"))
                .withPropertyName("comboHeader")
                .withPathSensitivity(PathSensitivity.RELATIVE)
            task.inputs
                .file(file("src/main/cpp/combo_jni.c"))
                .withPropertyName("comboJniSource")
                .withPathSensitivity(PathSensitivity.RELATIVE)
            System.getProperty("lockem.nativeLibDir")?.let { dir ->
                task.systemProperty("java.library.path", dir)
                task.inputs
                    .file(file(dir).resolve("liblockem_combo.so"))
                    .withPropertyName("nativeComboLib")
                    .withPathSensitivity(PathSensitivity.NAME_ONLY)
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
        // These report releases made after the commit, so they would turn CI red with no change here.
        disable += listOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable")
    }
}

androidComponents {
    beforeVariants(selector().withBuildType("debug")) { it.enable = false }
}

kotlin {
    compilerOptions {
        // CI's static analysis turns this off so that a compiler warning does not hide the linters.
        // The build job keeps it on.
        allWarningsAsErrors =
            providers.gradleProperty("lockem.warningsAsErrors").map(String::toBoolean).orElse(true)
    }
}

detekt {
    buildUponDefaultConfig = true
    failOnSeverity = FailOnSeverity.Info
    config.setFrom(rootProject.file("config/detekt.yml"), rootProject.file("config/detekt-compose.yml"))
}

licensee {
    allow("Apache-2.0")
}

// Robolectric would download this 210 MB Android by itself, without a check of its checksum.
val robolectricSdk = configurations.dependencyScope("robolectricSdk")
val robolectricSdkFiles =
    configurations.resolvable("robolectricSdkFiles") {
        extendsFrom(robolectricSdk.get())
        isTransitive = false
    }

/**
 * Tests that draw the screens are slow and need Robolectric, so they run only with
 * -Plockem.screens=verify (compare with the accepted pictures) or =record (replace them).
 */
fun configureUnitTest(test: Test) {
    test.useJUnitPlatform()
    val screens = providers.gradleProperty("lockem.screens").orNull
    if (screens == null) {
        test.exclude("dev/nalinor/lockem/screens/**")
        return
    }
    require(screens == "verify" || screens == "record") { "lockem.screens is $screens" }
    test.include("dev/nalinor/lockem/screens/**")
    test.maxHeapSize = "3g"
    // Fails a stuck test before CI cancels the job, which would leave no pictures to look at.
    test.timeout = Duration.ofMinutes(12)
    test.inputs.files(fileTree("src/testDev/screens"))
    test.outputs.upToDateWhen { screens == "verify" }
    test.outputs.cacheIf { screens == "verify" }
    test.systemProperty("roborazzi.test.$screens", "true")
    // Relative to this module, where Gradle runs the tests.
    test.systemProperty("roborazzi.compare.output.dir", "build/outputs/screens")
    test.jvmArgumentProviders.add(RobolectricSdk(files(robolectricSdkFiles)))
}

class RobolectricSdk(
    @get:Classpath val jar: FileCollection,
) : CommandLineArgumentProvider {
    override fun asArguments() =
        listOf("-Drobolectric.offline=true", "-Drobolectric.dependency.dir=${jar.singleFile.parent}")
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.activity.compose)
    implementation(libs.navigation3.runtime)
    implementation(libs.navigation3.ui)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.junit4)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testRuntimeOnly(libs.junit.platform.launcher)
    testRuntimeOnly(libs.junit.vintage.engine)
    robolectricSdk(libs.robolectric.android)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)

    detektPlugins(libs.compose.rules.detekt)
    detektPlugins(project(":lint-rules"))
}
