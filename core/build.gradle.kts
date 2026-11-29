import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.plugin.mpp.apple.XCFramework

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
        // iPhone, iPhone Simulator, and macOS (so the Swift package's tests also run with `swift test`).
        val xcf = XCFramework("OfflineEngineCore")
        listOf(iosArm64(), iosSimulatorArm64(), macosArm64()).forEach {
            it.binaries.framework {
                baseName = "OfflineEngineCore"
                isStatic = true
                xcf.add(this)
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
