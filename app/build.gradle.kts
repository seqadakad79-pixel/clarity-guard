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
        versionCode = 11
        versionName = "1.3.6"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.13.1")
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
