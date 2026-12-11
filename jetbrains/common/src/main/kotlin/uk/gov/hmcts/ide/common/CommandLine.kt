package uk.gov.hmcts.ide.common

import java.io.File
import java.nio.file.Files
import java.nio.file.Path

data class SplitCommand(val command: String, val args: List<String>)

/** Splits on whitespace; there is no shell quoting. */
fun splitCommand(commandLine: String): SplitCommand {
    val parts = commandLine.trim().split(Regex("\\s+"))
    return SplitCommand(parts.first(), parts.drop(1))
}

fun findOnPath(
    command: String,
    pathEnv: String?,
    exists: (String) -> Boolean,
    extensions: List<String> = listOf(""),
    separator: String = File.pathSeparator,
): String? {
    if (command.isEmpty()) return null
    if (command.contains('/') || command.contains('\\')) return command.takeIf(exists)
    for (dir in (pathEnv ?: "").split(separator)) {
        if (dir.isEmpty()) continue
        for (extension in extensions) {
            val candidate = dir.trimEnd('/', '\\') + File.separator + command + extension
            if (exists(candidate)) return candidate
        }
    }
    return null
}

/** Resolves [command] against [pathEnv] (pass the shell-environment PATH, not the IDE process's) so GUI launches find user tools. */
fun resolveExecutable(
    command: String,
    pathEnv: String?,
    windows: Boolean = System.getProperty("os.name").startsWith("Windows"),
    exists: (String) -> Boolean = { Files.isExecutable(Path.of(it)) },
): String? = findOnPath(command, pathEnv, exists, if (windows) listOf("", ".exe", ".cmd", ".bat") else listOf(""))

enum class VpnState { UP, DOWN, UNKNOWN }

/** `f5-cli status` exits non-zero when the tunnel is down; a missing binary says nothing about the VPN. */
fun vpnStateFromExit(exitCode: Int?, spawnFailed: Boolean): VpnState {
    if (spawnFailed || exitCode == null) return VpnState.UNKNOWN
    return if (exitCode == 0) VpnState.UP else VpnState.DOWN
}
