plugins {
    alias(libs.plugins.kotlin.jvm) apply false
}

allprojects {
    dependencyLocking {
        lockAllConfigurations()
    }
    group = "uk.gov.hmcts"
    version = "0.1.0"
}
