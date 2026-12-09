package uk.gov.hmcts.notify.ide

import com.intellij.openapi.components.Service
import com.intellij.util.EnvironmentUtil
import com.intellij.openapi.components.service
import com.intellij.util.concurrency.AppExecutorUtil
import uk.gov.hmcts.notify.core.NotifyService
import uk.gov.hmcts.notify.tools.KeyStore
import uk.gov.hmcts.notify.tools.mergeProducts
import uk.gov.hmcts.notify.tools.readSecret
import java.util.concurrent.Executor

/** The keys and template lists, which every project's side view and editors share. */
@Service(Service.Level.APP)
class NotifyApp {
    val service =
        NotifyService(
            keys = KeyStore { vault, secret -> readSecret(vault, secret, pathEnv = EnvironmentUtil.getValue("PATH")) },
            products = { mergeProducts(NotifySettings.getInstance().productEntries()) },
        )

    /** Blocking work, such as reading a key with `az` or waiting for Notify, runs here. */
    val pool: Executor = AppExecutorUtil.getAppExecutorService()

    companion object {
        fun getInstance(): NotifyApp = service()
    }
}
