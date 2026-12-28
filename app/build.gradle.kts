import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.clarityguard.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.clarityguard.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 42
        versionName = "2.3.1"
    }

    buildTypes {
        // v2.3 size: minify + shrink even the debug APK Sakib installs.
        // No AndroidX/AppCompat anymore (platform Activity + theme),
        // which was most of the 3.3 MB.
        debug {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}


// Surface Kotlin compile errors as GitHub Actions annotations.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    val listener = org.gradle.api.logging.StandardOutputListener { msg ->
        val lines = msg.toString().lines()
            .filter { it.startsWith("e:") && !it.contains("::error::") }
        if (lines.isNotEmpty()) {
            File("/tmp/kotlin-errors.txt")
                .appendText(lines.joinToString(separator = "\n") + "\n")
        }
    }
    logging.addStandardOutputListener(listener)
    logging.addStandardErrorListener(listener)
}
