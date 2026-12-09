import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        // The IDE ships its own Kotlin runtime, so stay at the oldest supported IDE's level.
        languageVersion = KotlinVersion.KOTLIN_2_3
        freeCompilerArgs.addAll("-Xsuppress-version-warnings", "-jvm-default=no-compatibility")
        apiVersion = KotlinVersion.KOTLIN_2_2
    }
}

val commonJar = project(":common").tasks.named("jar")

dependencies {
    // The stdlib comes from the IDE at run time, so it is not bundled.
    compileOnly(kotlin("stdlib"))
    implementation(libs.kotlinx.serialization.json) { exclude(group = "org.jetbrains.kotlin") }
    implementation(files(commonJar))

    testImplementation(kotlin("stdlib"))
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
}

tasks.jar {
    archiveBaseName = "hmcts-notify-core"
}
