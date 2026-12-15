// A runnable tour of Tracemark: ./gradlew :samples:demo:run (add FORCE_COLOR=1 for colors through Gradle).
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

application {
    mainClass.set("dev.t342.tracemark.demo.DemoKt")
}

dependencies {
    implementation(project(":tracemark"))
    implementation(project(":tracemark-otlp"))
    implementation(project(":tracemark-coroutines"))
}
