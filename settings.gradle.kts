pluginManagement {
    repositories {
        google()
        mavenCentral()
        // The portal is a broad, user-publishable repository: it may serve only the Kotlin Gradle plugins, so no other plugin can be substituted from it.
        gradlePluginPortal { content { includeGroupByRegex("org\\.jetbrains\\.kotlin.*") } }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "PatronHubDevsIntelligentHDRCamera"

include(":app")            // application: Camera, HDR Studio, Gallery, Manual, Queue, Settings
include(":domain")         // pure Kotlin/JVM: capability policy, exposure-bracket planner, processing-queue state machine
include(":imaging:hdr")    // Kotlin bridge + PH-CIE native library (CMake/NDK) + capture workflow
include(":camera")         // Camera2 capability reader + CameraX controller / frame source
include(":core:media")     // MediaStore image I/O + EXIF helpers
include(":core:data")      // settings + durable job queue (SQLite)
