// Root build: declares the plugins once so each module applies them without versions.
plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.android.kmp.library) apply false
}

allprojects {
    group = "dev.t342.tracemark"
    version = "0.1.0"
}
