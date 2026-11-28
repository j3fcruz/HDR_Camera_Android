// :core:data — persistence: settings (SharedPreferences) and the durable job queue store (SQLite, patronhub_camera.db).
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "com.patronhubdevs.intelligenthdr.core.data"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":domain"))
}
