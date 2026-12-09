import org.jetbrains.intellij.platform.gradle.extensions.IntelliJPlatformExtension

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
}

allprojects {
    dependencyLocking {
        lockAllConfigurations()
    }
    group = "uk.gov.hmcts"
    version = providers.gradleProperty("pluginVersion").get()
}

// Signing reads the environment, so builds without the secrets still configure.
subprojects {
    plugins.withId("org.jetbrains.intellij.platform") {
        extensions.configure<IntelliJPlatformExtension> {
            signing {
                certificateChain = providers.environmentVariable("CERTIFICATE_CHAIN")
                privateKey = providers.environmentVariable("PRIVATE_KEY")
                password = providers.environmentVariable("PRIVATE_KEY_PASSWORD")
            }
        }
    }
}
