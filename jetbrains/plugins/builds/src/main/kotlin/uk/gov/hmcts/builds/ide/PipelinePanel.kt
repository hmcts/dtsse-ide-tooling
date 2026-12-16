package uk.gov.hmcts.builds.ide

import com.intellij.ide.util.treeView.NodeDescriptor
import com.intellij.ide.util.treeView.NodeRenderer
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.openapi.wm.ex.ToolWindowManagerListener
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TreeUIHelper
import com.intellij.ui.tree.AsyncTreeModel
import com.intellij.ui.tree.StructureTreeModel
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.tree.TreeUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import uk.gov.hmcts.builds.core.Node
import java.awt.BorderLayout
import javax.swing.JPanel
import javax.swing.tree.TreeSelectionModel

object BuildsDataKeys {
    val NODE: DataKey<Node> = DataKey.create("HmctsBuilds.Node")
}

/** The Pipelines tree with its welcome states, refresh timer and context menu. */
class PipelinePanel(
    private val project: Project,
    private val toolWindow: ToolWindow,
    parent: Disposable,
) : JPanel(BorderLayout()), UiDataProvider, Disposable {
    private val workspace = CftWorkspace.getInstance(project)
    private val jenkins = JenkinsService.getInstance(project)
    private val job: Job = SupervisorJob(BuildsProjectScope.of(project).coroutineContext.job)
    private val scope: CoroutineScope = CoroutineScope(BuildsProjectScope.of(project).coroutineContext + job)

    private val structure = PipelineTreeStructure(project, scope) { row -> onChildrenChanged(row) }
    private val structureModel = StructureTreeModel(structure, this)
    private val tree = Tree(AsyncTreeModel(structureModel, this))

    init {
        Disposer.register(parent, this)
        tree.isRootVisible = false
        tree.showsRootHandles = true
        tree.selectionModel.selectionMode = TreeSelectionModel.SINGLE_TREE_SELECTION
        tree.cellRenderer = NodeRenderer()
        TreeUIHelper.getInstance().installTreeSpeedSearch(tree)
        PopupHandler.installPopupMenu(tree, "HmctsBuilds.ContextMenu", ActionPlaces.POPUP)

        val actions = ActionManager.getInstance().getAction("HmctsBuilds.Toolbar") as DefaultActionGroup
        val toolbar = ActionManager.getInstance().createActionToolbar("HmctsBuilds.Toolbar", actions, true)
        toolbar.targetComponent = tree
        add(toolbar.component, BorderLayout.NORTH)
        add(ScrollPaneFactory.createScrollPane(tree, true), BorderLayout.CENTER)

        updateEmptyText()
        jenkins.onStateChange(this) { onStateChange() }
        workspace.onChange(this) { reload() }
        val connection = project.messageBus.connect(this)
        connection.subscribe(RefreshListener.TOPIC, RefreshListener { refresh() })
        connection.subscribe(
            ToolWindowManagerListener.TOPIC,
            object : ToolWindowManagerListener {
                private var wasVisible = toolWindow.isVisible

                override fun stateChanged(toolWindowManager: ToolWindowManager) {
                    val visible = toolWindow.isVisible
                    if (visible && !wasVisible) refresh()
                    wasVisible = visible
                }
            },
        )
        ApplicationManager.getApplication().messageBus.connect(this)
            .subscribe(BuildsSettings.CHANGED, BuildsSettings.Listener { refresh() })

        scope.launch {
            while (isActive) {
                delay(BuildsSettings.getInstance().refreshMs)
                if (toolWindow.isVisible) refresh()
            }
        }
    }

    private fun invokeLater(action: () -> Unit) =
        ApplicationManager.getApplication().invokeLater(action, ModalityState.any()) { project.isDisposed }

    fun refresh() =
        invokeLater {
            structure.invalidateAll()
            structureModel.invalidateAsync()
        }

    private fun reload() =
        invokeLater {
            structure.reset()
            structureModel.invalidateAsync()
            updateEmptyText()
        }

    private fun onStateChange() =
        invokeLater {
            updateEmptyText()
            structure.invalidateAll()
            structureModel.invalidateAsync()
        }

    private fun onChildrenChanged(row: Row) {
        if (row.node == null) {
            structureModel.invalidateAsync().thenRun { invokeLater { updateEmptyText() } }
        } else {
            structureModel.invalidateAsync(row, true)
        }
    }

    private fun updateEmptyText() {
        val text = tree.emptyText
        text.clear()
        when {
            workspace.root == null ->
                text.setText("HMCTS Builds needs the cft-workspace:")
                    .appendLine("open a folder that contains a workspace.yaml listing the HMCTS repositories.")
            jenkins.state == ServiceState.NO_CREDENTIALS ->
                text.setText("Jenkins needs your username and API token.")
                    .appendLine("Put them in the workspace's .claude/.jenkins.env, or store them here.")
                    .appendLine("Set Credentials", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { invokeLater { jenkins.promptForCredentials() } }
            jenkins.state == ServiceState.VPN_DOWN ->
                text.setText("Can't reach Jenkins. Is the VPN connected?")
                    .appendLine("Retry", SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES) { RefreshListener.refreshAll(project) }
            structure.hasLoadedRoots && structure.rootCount == 0 -> text.setText("No products found in workspace.yaml.")
            else -> text.setText("Loading pipelines…")
        }
    }

    override fun uiDataSnapshot(sink: DataSink) {
        val selected = tree.selectionPath?.lastPathComponent
        val descriptor = TreeUtil.getUserObject(selected) as? NodeDescriptor<*>
        sink[BuildsDataKeys.NODE] = (descriptor?.element as? Row)?.node
    }

    override fun dispose() {
        job.cancel()
    }
}
