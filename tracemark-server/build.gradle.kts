// tracemark-server: a small local OTLP/HTTP collector that prints what it receives
// in Tracemark's colored format. Run with ./gradlew :tracemark-server:run --args="--help"
// or build a launcher with :tracemark-server:installDist.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    application
    `maven-publish`
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        allWarningsAsErrors.set(true)
    }
}

application {
    mainClass.set("dev.t342.tracemark.server.MainKt")
    applicationName = "tracemark-server"
}

dependencies {
    implementation(project(":tracemark"))
    testImplementation(kotlin("test"))
    testImplementation(project(":tracemark-otlp"))
}

tasks.test { useJUnitPlatform() }

tasks.named<JavaExec>("run") {
    standardInput = System.`in`
}

publishing {
    publications {
        create<MavenPublication>("maven") {
            artifactId = "tracemark-server"
            from(components["java"])
        }
    }
}
