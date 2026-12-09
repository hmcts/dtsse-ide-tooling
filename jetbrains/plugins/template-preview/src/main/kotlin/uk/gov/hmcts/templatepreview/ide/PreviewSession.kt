package uk.gov.hmcts.templatepreview.ide

import com.intellij.ide.projectView.ProjectView
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.util.Alarm
import com.intellij.util.concurrency.AppExecutorUtil
import uk.gov.hmcts.ide.common.webview.WebviewHost
import uk.gov.hmcts.templatepreview.core.PreviewController
import uk.gov.hmcts.templatepreview.core.PreviewUi
import uk.gov.hmcts.templatepreview.core.WebviewMessage
import java.nio.file.Path
import java.util.concurrent.CompletableFuture

/** Connects one open preview to the IDE: the webview host, dialogs, notifications and file changes. */
class PreviewSession(
    private val project: Project,
    private val file: VirtualFile,
    host: WebviewHost,
    parent: Disposable,
) : Disposable {
    private val log = logger<PreviewSession>()
    private val docx: Path = file.toNioPath()
    private val handler = AppExecutorUtil.createBoundedApplicationPoolExecutor("HMCTS Template Preview", 1)
    private val reload = Alarm(Alarm.ThreadToUse.POOLED_THREAD, this)

    private val controller =
        PreviewController(
            docx = docx,
            root = workspaceRootFor(project, file, docx),
            post = host::post,
            ui =
                object : PreviewUi {
                    override fun log(line: String) = log.info(line)

                    override fun showError(text: String) {
                        NotificationGroupManager.getInstance().getNotificationGroup(TemplateLibraryService.NOTIFICATION_GROUP)
                            .createNotification(text, NotificationType.ERROR)
                            .notify(project)
                    }

                    override fun chooseDataFile(startDir: Path): Path? {
                        val chosen = CompletableFuture<Path?>()
                        ApplicationManager.getApplication().invokeLater({
                            val descriptor = FileChooserDescriptorFactory.singleFile().withExtensionFilter("JSON", "json").withTitle("Load Data")
                            val start = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(startDir)
                            chosen.complete(FileChooser.chooseFile(descriptor, project, start)?.toNioPath())
                        }, ModalityState.any())
                        return chosen.get()
                    }

                    override fun reveal(file: Path) {
                        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)?.let { saved ->
                            ApplicationManager.getApplication().invokeLater({ ProjectView.getInstance(project).select(null, saved, true) }, project.disposed)
                        }
                    }
                },
            renderDir = TemplateLibraryService.systemDirectory().resolve("render"),
            renderExecutor = AppExecutorUtil.getAppExecutorService(),
        )

    init {
        Disposer.register(parent, this)
        host.onMessage { json ->
            val message =
                try {
                    WebviewMessage.parse(json)
                } catch (e: Exception) {
                    log.warn("Unreadable webview message: $json", e)
                    null
                }
            if (message != null) handler.execute { controller.handleSafely(message) }
        }
        ApplicationManager.getApplication().messageBus.connect(this).subscribe(
            VirtualFileManager.VFS_CHANGES,
            object : BulkFileListener {
                override fun after(events: List<VFileEvent>) {
                    if (events.any { it.path == file.path }) {
                        reload.cancelAllRequests()
                        reload.addRequest(controller::reloadTemplate, RELOAD_DELAY_MS)
                    }
                }
            },
        )
    }

    override fun dispose() = controller.dispose()

    companion object {
        private const val RELOAD_DELAY_MS = 300

        /** The content root holding the template, else the project's folder, else the template's own. */
        fun workspaceRootFor(project: Project, file: VirtualFile, docx: Path): Path =
            ProjectFileIndex.getInstance(project).getContentRootForFile(file)?.toNioPath()
                ?: project.basePath?.let(Path::of)
                ?: docx.parent
    }
}
