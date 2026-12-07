plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.offlineengine.spike"
    compileSdk = 36

    defaultConfig {
        // Same ID as the iOS app (owner decision, 2026-12-07). The Kotlin package stays dev.offlineengine.spike.
        // CI's Play upload passes -PappId from vars.SPIKE_APP_ID.
        applicationId = (project.findProperty("appId") as String?) ?: "com.mohager.oespike"
        // L2CAP connection-oriented channels need API 29 (Android 10).
        minSdk = 29
        targetSdk = 36
        // CI passes -PversionCode=<run number> so every Play upload is newer than the last.
        versionCode = (project.findProperty("versionCode") as String?)?.toInt() ?: 1
        versionName = "0.1.0-spike"
    }

    signingConfigs {
        // Play upload key, only when CI provides it (play-internal.yml). Otherwise release
        // builds stay debug-signed so testers can sideload them.
        val keystore = System.getenv("ANDROID_KEYSTORE_PATH")
        if (!keystore.isNullOrEmpty()) {
            create("upload") {
                storeFile = file(keystore)
                storePassword = System.getenv("ANDROID_STORE_PASSWORD")
                keyAlias = System.getenv("ANDROID_KEY_ALIAS")
                keyPassword = System.getenv("ANDROID_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("upload") ?: signingConfigs.getByName("debug")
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
