import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    alias(libs.plugins.kotlin.jvm)
    id("org.jetbrains.intellij.platform")
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        languageVersion = KotlinVersion.KOTLIN_2_3
        freeCompilerArgs.addAll("-Xsuppress-version-warnings", "-jvm-default=no-compatibility")
        apiVersion = KotlinVersion.KOTLIN_2_2
    }
}

val commonJar = project(":common").tasks.named("jar")

dependencies {
    intellijPlatform {
        intellijIdea(providers.gradleProperty("platformVersion"))
        bundledPlugin("org.jetbrains.plugins.terminal")
        pluginVerifier()
        zipSigner()
    }

    // The module plugin would place the project in lib/modules, which is only loaded for declared content modules.
    implementation(files(commonJar))
    implementation(libs.snakeyaml)
    implementation(libs.kotlinx.serialization.json) { exclude(group = "org.jetbrains.kotlin") }

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    // The IDE test runtime loads JUnit 4 rules even when the tests are JUnit 5.
    testRuntimeOnly(libs.junit4)
}

intellijPlatform {
    pluginConfiguration {
        id = "uk.gov.hmcts.builds"
        name = "HMCTS Builds"
        version = project.version.toString()
        description = "Watch HMCTS CFT Jenkins pipelines by team, get alerts when your pull request builds finish, and investigate failures with Claude."
        vendor {
            name = "HMCTS"
            url = "https://github.com/hmcts/dtsse-ide-tooling"
        }
        ideaVersion {
            sinceBuild = "253"
            untilBuild = provider { null }
        }
    }
    pluginVerification {
        ides {
            create(IntelliJPlatformType.IntellijIdea, providers.gradleProperty("platformVersion").get())
            create(IntelliJPlatformType.IntellijIdea, "2026.3.1")
        }
    }
}

tasks.test {
    useJUnitPlatform()
    systemProperty("java.awt.headless", "true")
}
