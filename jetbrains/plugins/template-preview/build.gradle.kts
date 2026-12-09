import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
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
        testFramework(TestFrameworkType.Platform)
        pluginVerifier()
        zipSigner()
    }

    // The module plugin would place the project in lib/modules, which is only loaded for declared content modules.
    implementation(files(commonJar))
    implementation(project(":docmosis-core"))
    implementation(libs.kotlinx.serialization.json) { exclude(group = "org.jetbrains.kotlin") }

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    // The IDE test runtime loads JUnit 4 rules even when the tests are JUnit 5, and the vintage engine runs the platform fixture test.
    testImplementation(libs.junit4)
    testRuntimeOnly(libs.junit.platform.launcher)
    testRuntimeOnly(libs.junit.vintage)
}

intellijPlatform {
    pluginConfiguration {
        id = "uk.gov.hmcts.templatepreview"
        name = "HMCTS Template Preview"
        version = project.version.toString()
        description = "Preview Docmosis .docx templates through the hosted dtsse-doc-render service, and browse the templates in GitHub repositories."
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

// The webview bundle is the VS Code extension's own, built by its esbuild config for the webview entry only.
// Node is needed to build, never to run.
val repoRoot = rootProject.layout.projectDirectory.dir("..")
val extensionDir = repoRoot.dir("extensions/template-preview")
val webviewBundle = layout.buildDirectory.dir("generated/webview")

val buildWebview =
    tasks.register<Exec>("buildWebview") {
        group = "build"
        description = "Bundles the Template Preview webview, its stylesheet and the pdf.js worker with the extension's esbuild config."
        dependsOn(rootProject.tasks.named("npmCi"))
        workingDir = extensionDir.asFile
        commandLine("node", "esbuild.mjs", "--webview", "--outdir=${webviewBundle.get().asFile}")
        inputs.dir(extensionDir.dir("src"))
        inputs.dir(extensionDir.dir("media"))
        inputs.file(extensionDir.file("esbuild.mjs"))
        inputs.file(repoRoot.file("package-lock.json"))
        inputs.dir(repoRoot.dir("packages/docmosis-tools/lib"))
        outputs.dir(webviewBundle)
    }

tasks.processResources {
    from(buildWebview) { into("webview") }
}

tasks.test {
    useJUnitPlatform()
    // The JCEF browser test needs a display; see WebviewBundleBrowserTest.
    systemProperty("java.awt.headless", if (providers.gradleProperty("jcefDisplay").isPresent) "false" else "true")
}
