plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.offlineengine.spike"
    compileSdk = 36

    defaultConfig {
        // Same ID as the iOS app (owner decision, 2026-12-07). The Kotlin package stays dev.offlineengine.spike.
        applicationId = "com.mohager.oespike"
        // L2CAP connection-oriented channels need API 29 (Android 10).
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0-spike"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Spike builds are debug-signed so testers can sideload them.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests.all { it.systemProperty("vectors.dir", rootProject.file("../test-vectors").absolutePath) }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
