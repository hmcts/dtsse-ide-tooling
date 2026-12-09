plugins {
    alias(libs.plugins.kotlin.jvm) apply false
}

allprojects {
    group = "uk.gov.hmcts"
    version = "0.1.0"
}

val repoRoot: Directory = layout.projectDirectory.dir("..")

// The webview bundles are built from the npm workspaces, so the plugins that host them share one install.
tasks.register<Exec>("npmCi") {
    description = "Installs the npm workspaces' dependencies, which the webview bundles are built from."
    workingDir = repoRoot.asFile
    val windows = System.getProperty("os.name").startsWith("Windows")
    commandLine(if (windows) listOf("cmd", "/c", "npm", "ci", "--ignore-scripts") else listOf("npm", "ci", "--ignore-scripts"))
    inputs.files(fileTree(repoRoot) { include("package.json", "package-lock.json", "packages/*/package.json", "extensions/*/package.json") })
    outputs.dir(repoRoot.dir("node_modules"))
}
