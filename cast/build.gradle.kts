plugins {
    id("com.android.library")
}

android {
    namespace = "cc.iccmc.epass.cast"
    compileSdk { version = release(36) { minorApiLevel = 1 } }
    ndkVersion = libs.versions.ndk.get()

    externalNativeBuild.cmake {
        path = file("src/main/cpp/CMakeLists.txt")
        version = "3.22.1"
    }
    defaultConfig {
        minSdk = 29
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild.cmake {
            arguments += listOf("-DANDROID_STL=c++_static", "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON")
            providers.gradleProperty("epass.x265Source").orNull?.let {
                arguments += "-DFETCHCONTENT_SOURCE_DIR_X265=" + file(it).absolutePath
            }
            targets += "castencoder"
        }
    }
}

dependencies {
    // ZXing 的 POM 未包含扫码页检查相机权限时使用的 AndroidX 类。
    implementation("androidx.core:core:1.18.0")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    testImplementation("junit:junit:4.13.2")
}
