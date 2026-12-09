package uk.gov.hmcts.builds.ide

import com.intellij.util.EnvironmentUtil
import uk.gov.hmcts.ide.common.VpnState
import uk.gov.hmcts.ide.common.vpnStateFromExit
import java.io.IOException
import java.util.concurrent.TimeUnit

object Vpn {
    /** Runs `f5-cli status`, the user's own VPN client on their PATH. Blocks for up to ten seconds. */
    fun state(): VpnState {
        val process =
            try {
                ProcessBuilder("f5-cli", "status").redirectErrorStream(true).also { it.environment().putAll(EnvironmentUtil.getEnvironmentMap()) }.start()
            } catch (_: IOException) {
                return vpnStateFromExit(null, spawnFailed = true)
            }
        process.outputStream.close()
        process.inputStream.close()
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return vpnStateFromExit(null, spawnFailed = true)
        }
        return vpnStateFromExit(process.exitValue(), spawnFailed = false)
    }
}
