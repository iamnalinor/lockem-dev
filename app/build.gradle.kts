import dev.detekt.gradle.extensions.FailOnSeverity
import org.gradle.api.tasks.PathSensitivity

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
        externalNativeBuild {
            cmake { arguments += "-DLOCKEM_VERSION_CODE=$versionCode" }
        }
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

    buildFeatures {
        compose = true
    }

    packaging {
        // The daemon is a program, so Android has to unpack it to a file.
        jniLibs { useLegacyPackaging = true }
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
            task.inputs
                .file(rootProject.file("daemon/src/protocol.h"))
                .withPropertyName("protocolHeader")
                .withPathSensitivity(PathSensitivity.RELATIVE)
            System.getProperty("lockem.daemonRig")?.let { rig ->
                task.systemProperty("lockem.daemonRig", rig)
                task.inputs
                    .file(rig)
                    .withPropertyName("daemonRig")
                    .withPathSensitivity(PathSensitivity.NONE)
            }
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
    config.setFrom(rootProject.file("config/detekt.yml"))
}

licensee {
    allow("Apache-2.0")
    allowUrl("https://www.bouncycastle.org/licence.html") {
        because("Bouncy Castle has its own license, the same as MIT in meaning")
    }
    // With the version, so that an update makes someone read the license again.
    allowDependency("com.github.MuntashirAkon", "libadb-android", "3.1.1") {
        because("GPL-3.0-or-later or Apache-2.0, and Lockem takes Apache-2.0. The POM does not say it")
    }
    allowDependency("com.github.MuntashirAkon.spake2-java", "spake2-android", "2.2.1") {
        because("LGPL-3.0. Its text, the GPL-3.0 and the link to the sources are in src/main/assets/licenses")
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    implementation(libs.libadb)
    // libadb takes Android's hidden TLS when this one is missing.
    implementation(libs.conscrypt)
    // Builds the certificate around the ADB key. libadb brings the same version.
    implementation(libs.bouncy.castle)

    testImplementation(libs.junit.jupiter)
    testImplementation(libs.coroutines.test)
    testRuntimeOnly(libs.junit.platform.launcher)

    detektPlugins(libs.compose.rules.detekt)
    detektPlugins(project(":lint-rules"))
}
