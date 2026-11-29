import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform") version "2.2.21"
}

group = "dev.offlineengine"
version = "0.1.0-SNAPSHOT"

// iOS targets need Xcode, so they are only declared on macOS (CI's macOS job).
val isMac = System.getProperty("os.name").startsWith("Mac")

kotlin {
    explicitApi()

    jvm {
        compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
        testRuns["test"].executionTask.configure {
            systemProperty("vectors.dir", rootDir.resolve("../spec/vectors").absolutePath)
        }
    }
    if (isMac) {
        listOf(iosArm64(), iosSimulatorArm64()).forEach {
            it.binaries.framework {
                baseName = "OfflineEngineCore"
                isStatic = true
            }
        }
    }

    sourceSets {
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        jvmTest.dependencies {
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
        }
    }
}
