// Root build: declares the plugins once so each module applies them without versions.
plugins {
    alias(libs.plugins.kotlin.multiplatform) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.android.kmp.library) apply false
}

// JitPack serves multi-module builds as com.github.<user>.<repo>:<module>:<tag>. Publishing
// under that group there keeps Gradle's module metadata (which names each platform
// artifact by its coordinates) pointing at artifacts JitPack actually serves.
// JitPack sets JITPACK, GROUP (com.github.<user>), ARTIFACT (<repo>) and VERSION (<tag>).
val onJitPack = System.getenv("JITPACK") == "true"

allprojects {
    group = if (onJitPack) "${System.getenv("GROUP")}.${System.getenv("ARTIFACT")}" else "dev.t342.tracemark"
    version = if (onJitPack) System.getenv("VERSION") else "0.1.0"
}
