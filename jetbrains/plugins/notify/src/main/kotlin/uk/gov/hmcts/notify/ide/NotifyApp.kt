package uk.gov.hmcts.notify.ide

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.util.concurrency.AppExecutorUtil
import uk.gov.hmcts.notify.core.NotifyService
import uk.gov.hmcts.notify.tools.mergeProducts
import java.util.concurrent.Executor

/** The keys and template lists, which every project's side view and editors share. */
@Service(Service.Level.APP)
class NotifyApp {
    val service = NotifyService(products = { mergeProducts(NotifySettings.getInstance().productEntries()) })

    /** Blocking work, such as reading a key with `az` or waiting for Notify, runs here. */
    val pool: Executor = AppExecutorUtil.getAppExecutorService()

    companion object {
        fun getInstance(): NotifyApp = service()
    }
}
