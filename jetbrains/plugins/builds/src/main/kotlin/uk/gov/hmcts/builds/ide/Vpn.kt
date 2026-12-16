package uk.gov.hmcts.builds.ide

import com.intellij.util.EnvironmentUtil
import uk.gov.hmcts.ide.common.VpnState
import uk.gov.hmcts.ide.common.resolveExecutable
import uk.gov.hmcts.ide.common.vpnStateFromExit
import java.io.IOException
import java.util.concurrent.TimeUnit

object Vpn {
    /** Runs `f5-cli status`, the user's own VPN client on their PATH. Blocks for up to ten seconds. */
    fun state(): VpnState {
        val executable = resolveExecutable("f5-cli", EnvironmentUtil.getValue("PATH")) ?: return vpnStateFromExit(null, spawnFailed = true)
        val process =
            try {
                ProcessBuilder(executable, "status")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .also { it.environment().putAll(EnvironmentUtil.getEnvironmentMap()) }
                    .start()
            } catch (_: IOException) {
                return vpnStateFromExit(null, spawnFailed = true)
            }
        process.outputStream.close()
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return vpnStateFromExit(null, spawnFailed = true)
        }
        return vpnStateFromExit(process.exitValue(), spawnFailed = false)
    }
}
