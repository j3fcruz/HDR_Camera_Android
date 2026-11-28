// :core:media — scoped-storage image I/O (MediaStore).
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.patronhubdevs.intelligenthdr.core.media"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
