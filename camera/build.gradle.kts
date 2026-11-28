// :camera — Camera2 capability reader + the CameraX controller / frame source (the only code that touches CameraX).
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.patronhubdevs.intelligenthdr.camera"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":domain"))
    api(project(":imaging:hdr"))
    api(libs.androidx.camera.core)
    api(libs.androidx.camera.lifecycle)
    api(libs.androidx.camera.view)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.core.ktx)
}
