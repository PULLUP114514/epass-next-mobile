plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kmp)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    android {
        namespace = "cc.iccmc.epassnext.shared"
        compileSdk {
            version = release(36) { minorApiLevel = 1 }
        }
        minSdk = 29
        androidResources.enable = true
    }

    listOf(iosArm64(), iosSimulatorArm64(), iosX64()).forEach { target ->
        target.binaries.framework {
            baseName = "EPassShared"
            isStatic = true
        }
    }
    sourceSets.commonMain.dependencies {
        api("org.jetbrains.compose.foundation:foundation:1.9.1")
    }
}
