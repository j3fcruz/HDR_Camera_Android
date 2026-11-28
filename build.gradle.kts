// Root build: declares plugins once; modules apply them. Versions live in gradle/libs.versions.toml.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
}

// Dependency locking: `scripts/harden_gradle.sh` writes gradle.lockfile per project; once committed, any resolved version that differs fails the build.
allprojects { dependencyLocking { lockAllConfigurations() } }
