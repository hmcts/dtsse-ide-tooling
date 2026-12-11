package uk.gov.hmcts.builds.ide

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.roots.ModuleRootEvent
import com.intellij.openapi.roots.ModuleRootListener
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import uk.gov.hmcts.builds.core.RepoEntry
import uk.gov.hmcts.builds.core.parseWorkspaceYaml
import uk.gov.hmcts.builds.core.repoForPath
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/** The project's cft-workspace: a content root holding a `workspace.yaml`. */
@Service(Service.Level.PROJECT)
class CftWorkspace(private val project: Project) : Disposable {
    private val log = logger<CftWorkspace>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    @Volatile
    var root: Path? = null
        private set

    @Volatile
    var repos: List<RepoEntry> = emptyList()
        private set

    init {
        load()
        val bus = project.messageBus.connect(this)
        bus.subscribe(
            VirtualFileManager.VFS_CHANGES,
            object : BulkFileListener {
                override fun after(events: List<VFileEvent>) {
                    val manifests = candidates().map { it.resolve(MANIFEST).toString().replace('\\', '/') }.toSet()
                    if (events.any { it.path in manifests }) reload()
                }
            },
        )
        bus.subscribe(
            ModuleRootListener.TOPIC,
            object : ModuleRootListener {
                override fun rootsChanged(event: ModuleRootEvent) = reload()
            },
        )
    }

    fun onChange(parent: Disposable, listener: () -> Unit) {
        listeners.add(listener)
        com.intellij.openapi.util.Disposer.register(parent) { listeners.remove(listener) }
    }

    private fun candidates(): List<Path> {
        val roots = ApplicationManager.getApplication().runReadAction<List<Path>> {
            ProjectRootManager.getInstance(project).contentRoots.mapNotNull { runCatching { it.toNioPath() }.getOrNull() }
        }
        return roots + listOfNotNull(project.basePath?.let(Path::of))
    }

    private fun load() {
        root = candidates().firstOrNull { Files.isRegularFile(it.resolve(MANIFEST)) }
        repos =
            root?.let {
                try {
                    parseWorkspaceYaml(Files.readString(it.resolve(MANIFEST)))
                } catch (e: IOException) {
                    log.warn("Cannot read $MANIFEST in $it", e)
                    emptyList()
                }
            } ?: emptyList()
    }

    private fun reload() {
        val before = root to repos
        load()
        if (before != (root to repos)) listeners.forEach { it() }
    }

    /** The path of [absolute] relative to the workspace root, or null when it lies outside. */
    fun relativePath(absolute: Path): String? {
        val base = root ?: return null
        return if (absolute.startsWith(base)) base.relativize(absolute).toString().replace('\\', '/') else null
    }

    fun repoFor(absolute: Path): RepoEntry? = relativePath(absolute)?.let { repoForPath(repos, it) }

    override fun dispose() = listeners.clear()

    companion object {
        const val MANIFEST = "workspace.yaml"

        fun getInstance(project: Project): CftWorkspace = project.service()

        /** Projects that currently have a workspace, for the application-wide PR alerts. */
        fun open(): List<Project> = ProjectManager.getInstance().openProjects.filter { !it.isDisposed && getInstance(it).root != null }
    }
}
