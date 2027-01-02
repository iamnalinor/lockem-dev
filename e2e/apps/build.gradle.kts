// Three small apps for the end-to-end tests: plain, with an account, and with device admin rights.
// A module of its own, so nothing here can reach Lockem's APK. Plain Java keeps them free of dependencies.
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "lockem.test"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }
    enableKotlin = false

    defaultConfig {
        minSdk = 30
        // The same as Lockem.
        //noinspection OldTargetApi
        targetSdk = 36
        versionCode = 1
        versionName = "1"
    }

    flavorDimensions += "role"
    productFlavors {
        listOf("plain", "account", "admin").forEach { role ->
            create(role) {
                dimension = "role"
                applicationId = "lockem.test.$role"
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
        disable += listOf("AndroidGradlePluginVersion", "GradleDependency", "NewerVersionAvailable")
    }
}

androidComponents {
    beforeVariants(selector().withBuildType("release")) { it.enable = false }
}

tasks.withType<JavaCompile>().configureEach {
    options.compilerArgs.addAll(listOf("-Xlint:all", "-Werror"))
}
