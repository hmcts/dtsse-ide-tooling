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

val repoRoot: Directory = layout.projectDirectory.dir("..")

// The webview bundles are built from the npm workspaces, so the plugins that host them share one install.
tasks.register<Exec>("npmCi") {
    group = "build"
    description = "Installs the npm workspaces' dependencies, which the webview bundles are built from."
    workingDir = repoRoot.asFile
    val windows = System.getProperty("os.name").startsWith("Windows")
    commandLine(if (windows) listOf("cmd", "/c", "npm", "ci", "--ignore-scripts") else listOf("npm", "ci", "--ignore-scripts"))
    // Workspace folders are listed rather than walked, so node_modules is never scanned.
    val manifests =
        listOf("packages", "extensions").flatMap { dir ->
            repoRoot.dir(dir).asFile.listFiles { f -> f.isDirectory }.orEmpty().map { File(it, "package.json") }.filter(File::exists)
        }
    inputs.files(repoRoot.file("package.json"), repoRoot.file("package-lock.json"), manifests)
    // npm ci rewrites this on every run; the rest of node_modules is too large to fingerprint.
    outputs.file(repoRoot.file("node_modules/.package-lock.json"))
}
