import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    alias(libs.plugins.kotlin.jvm)
    id("org.jetbrains.intellij.platform.module")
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

dependencies {
    intellijPlatform {
        intellijIdea(providers.gradleProperty("platformVersion"))
        testFramework(TestFrameworkType.Platform)
    }

    // Library modules inside the IDE are internal to it, so these are bundled. 1.9 is built for the Kotlin 2.2 stdlib of the oldest supported IDE.
    implementation(libs.kotlinx.serialization.json) { exclude(group = "org.jetbrains.kotlin") }

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    // The IDE test runtime needs JUnit 4, and the vintage engine runs the platform fixture test.
    testImplementation(libs.junit4)
    testRuntimeOnly(libs.junit.vintage)
}

tasks.test {
    useJUnitPlatform()
    // The JCEF browser test needs a display; see WebviewHostBrowserTest.
    systemProperty("java.awt.headless", if (providers.gradleProperty("jcefDisplay").isPresent) "false" else "true")
}

tasks.jar {
    archiveBaseName = "hmcts-ide-common"
}
