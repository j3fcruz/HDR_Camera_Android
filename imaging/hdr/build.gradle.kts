// :imaging:hdr — Kotlin bridge + PH-CIE native library (libphcie_jni.so) + capture workflow.
plugins {
    alias(libs.plugins.android.library)   // AGP 9: Kotlin is built in; org.jetbrains.kotlin.android is NOT applied.
}

android {
    namespace = "com.patronhubdevs.intelligenthdr.imaging.hdr"
    compileSdk = libs.versions.compileSdk.get().toInt()
    ndkVersion = libs.versions.ndk.get()           // pinned explicitly; LiteRT needs >= r26a

    defaultConfig {
        minSdk = 26
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }  // all three: native tests pass for each (arm64/armv7 under QEMU, x86_64 natively)
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_static", "-DPHCIE_BUILD_TESTS=OFF", "-DANDROID_ARM_NEON=ON")
                cppFlags += listOf("-O2", "-fvisibility=hidden")  // JNIEXPORT keeps the JNI entry points visible
            }
        }
        consumerProguardFiles("consumer-rules.pro")
    }
    externalNativeBuild {
        cmake {
            path = file("../../native/imaging/CMakeLists.txt")
            version = libs.versions.cmake.get()
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging { jniLibs { useLegacyPackaging = false } }  // uncompressed, page-aligned .so
}

dependencies {
    api(project(":domain"))   // BracketShot / exposure planning used by the capture workflow
}
