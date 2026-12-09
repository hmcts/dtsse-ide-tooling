package uk.gov.hmcts.templatepreview.ide

import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.project.Project
import com.intellij.ui.ColoredTreeCellRenderer
import com.intellij.ui.DoubleClickListener
import com.intellij.ui.PopupHandler
import com.intellij.ui.ScrollPaneFactory
import com.intellij.ui.SimpleTextAttributes
import com.intellij.ui.TreeUIHelper
import com.intellij.ui.components.ActionLink
import com.intellij.ui.components.JBLabel
import com.intellij.ui.treeStructure.Tree
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.tree.TreeUtil
import uk.gov.hmcts.templatepreview.core.library.LibraryNode
import uk.gov.hmcts.templatepreview.core.library.ViewState
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.event.KeyAdapter
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTree
import javax.swing.SwingUtilities
import javax.swing.event.TreeWillExpandListener
import javax.swing.event.TreeExpansionEvent
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreeSelectionModel
import javax.swing.tree.TreePath

private const val CONFIGURE_TEMPLATE_LIBRARIES = "Configure template libraries"

object TemplateDataKeys {
    val NODE: DataKey<LibraryNode> = DataKey.create("HmctsTemplatePreview.Node")
}

private class Row(val node: LibraryNode?) : DefaultMutableTreeNode(node)

/** The Templates tree, with a welcome panel for the states in which there is nothing to list. */
class TemplatesPanel(private val project: Project, parent: Disposable) : JPanel(BorderLayout()), UiDataProvider {
    private val service = TemplateLibraryService.getInstance(project)
    private val model = service.model
    private val treeModel = DefaultTreeModel(DefaultMutableTreeNode())
    private val tree = Tree(treeModel)
    private val note = JBLabel().apply { border = JBUI.Borders.empty(4, 8); isVisible = false }
    private val welcome = JPanel().apply { layout = BoxLayout(this, BoxLayout.Y_AXIS); border = JBUI.Borders.empty(12) }
    private val cards = JPanel(CardLayout())

    /** The [TemplateLibraryService.listingsVersion] the tree was built from, or -1 when it holds nothing current. */
    private var builtVersion = -1
    private var loading = false

    init {
        tree.isRootVisible = false
        tree.showsRootHandles = true
        tree.selectionModel.selectionMode = TreeSelectionModel.SINGLE_TREE_SELECTION
        tree.cellRenderer = TemplateRenderer()
        TreeUIHelper.getInstance().installTreeSpeedSearch(tree)
        tree.addTreeWillExpandListener(
            object : TreeWillExpandListener {
                override fun treeWillExpand(event: TreeExpansionEvent) {
                    val row = event.path.lastPathComponent as? Row ?: return
                    populate(row)
                }

                override fun treeWillCollapse(event: TreeExpansionEvent) = Unit
            },
        )
        PopupHandler.installPopupMenu(tree, "HmctsTemplatePreview.ContextMenu", ActionPlaces.POPUP)
        object : DoubleClickListener() {
            override fun onDoubleClick(event: MouseEvent): Boolean = openSelected()
        }.installOn(tree)
        tree.addKeyListener(
            object : KeyAdapter() {
                override fun keyPressed(event: KeyEvent) {
                    if (event.keyCode == KeyEvent.VK_ENTER && openSelected()) event.consume()
                }
            },
        )

        val actions = ActionManager.getInstance().getAction("HmctsTemplatePreview.Toolbar") as DefaultActionGroup
        val toolbar = ActionManager.getInstance().createActionToolbar("HmctsTemplatePreview.Toolbar", actions, true)
        toolbar.targetComponent = tree
        val top = JPanel(BorderLayout())
        top.add(toolbar.component, BorderLayout.NORTH)
        top.add(note, BorderLayout.CENTER)
        add(top, BorderLayout.NORTH)
        cards.add(ScrollPaneFactory.createScrollPane(tree, true), TREE)
        cards.add(ScrollPaneFactory.createScrollPane(welcome, true), WELCOME)
        add(cards, BorderLayout.CENTER)

        service.onChange(parent) { render() }
        service.refresh(false)
        reload()
        render()
    }

    /** Lists the roots off the event dispatch thread, since that may read the cached index, then rebuilds the tree. */
    private fun reload() {
        if (loading) return
        loading = true
        val version = service.listingsVersion
        service.background {
            try {
                val roots = model.children(null)
                SwingUtilities.invokeLater { showRoots(roots, version) }
            } catch (e: Throwable) {
                SwingUtilities.invokeLater { loading = false }
                throw e
            }
        }
    }

    private fun showRoots(roots: List<LibraryNode>, version: Int) {
        val expanded = TreeUtil.collectExpandedPaths(tree).mapNotNull(::nodesOf)
        val selection = tree.selectionPath?.let(::nodesOf)
        val root = DefaultMutableTreeNode()
        roots.forEach { root.add(row(it)) }
        treeModel.setRoot(root)
        if (expanded.isEmpty() && selection == null) {
            if (roots.size == 1 && roots[0] is LibraryNode.Library) TreeUtil.expand(tree, 1)
        } else {
            expanded.sortedBy { it.size }.forEach { path -> findRow(path)?.let { tree.expandPath(TreePath(treeModel.getPathToRoot(it))) } }
            selection?.let { path -> findRow(path)?.let { tree.selectionPath = TreePath(treeModel.getPathToRoot(it)) } }
        }
        builtVersion = version
        loading = false
        render()
    }

    /** Replaces a folder's placeholder child with its contents, the first time it is shown. */
    private fun populate(row: Row) {
        if (row.childCount == 1 && (row.firstChild as Row).node == null) {
            row.removeAllChildren()
            model.children(row.node).forEach { row.add(row(it)) }
        }
    }

    private fun nodesOf(path: TreePath): List<LibraryNode>? {
        val nodes = path.path.mapNotNull { (it as? Row)?.node }
        return nodes.takeIf { it.isNotEmpty() }
    }

    /** The row for a chain of nodes from the root, or null when the rebuilt tree no longer has it. */
    private fun findRow(nodes: List<LibraryNode>): Row? {
        var current: DefaultMutableTreeNode = treeModel.root as DefaultMutableTreeNode
        for (node in nodes) {
            if (current is Row) populate(current)
            current = current.children().asSequence().filterIsInstance<Row>().firstOrNull { it.node == node } ?: return null
        }
        return current as? Row
    }

    private fun row(node: LibraryNode): Row {
        val row = Row(node)
        if (model.describe(node).expandable) row.add(Row(null))
        return row
    }

    private fun render() {
        val state = service.state
        val message = service.message
        note.text = message?.let { "<html>${it.replace("&", "&amp;").replace("<", "&lt;")}</html>" }
        note.isVisible = message != null
        val showTree = state == ViewState.READY
        (cards.layout as CardLayout).show(cards, if (showTree) TREE else WELCOME)
        if (showTree) {
            if (builtVersion != service.listingsVersion) reload()
            return
        }
        builtVersion = -1
        welcome.removeAll()
        fun text(value: String) = welcome.add(JBLabel("<html>$value</html>").apply { alignmentX = 0f })

        fun link(label: String, action: () -> Unit) = welcome.add(ActionLink(label) { action() }.apply { alignmentX = 0f })
        when (state) {
            ViewState.NO_LIBRARIES -> {
                text("No template libraries are configured: the setting is empty. Reset it to list hmcts/rdo-docmosis again, or add the GitHub repositories that hold your templates.")
                link(CONFIGURE_TEMPLATE_LIBRARIES) { ConfigureLibrariesAction.open(project) }
            }
            ViewState.SIGNED_OUT -> {
                text("Sign in to GitHub to list the templates in the configured repositories.")
                link("Sign in to GitHub") { service.signIn() }
            }
            ViewState.LOADING -> text("Loading the template list from GitHub...")
            ViewState.EMPTY -> {
                text("The configured libraries have no .docx templates.")
                link(CONFIGURE_TEMPLATE_LIBRARIES) { ConfigureLibrariesAction.open(project) }
            }
            ViewState.ERROR -> {
                text("Couldn't load the template list.")
                link("Retry") { service.refresh(true) }
                link("Sign in to GitHub") { service.signIn() }
                link(CONFIGURE_TEMPLATE_LIBRARIES) { ConfigureLibrariesAction.open(project) }
            }
            ViewState.READY -> Unit
        }
        welcome.revalidate()
        welcome.repaint()
    }

    private fun selected(): LibraryNode? = ((tree.lastSelectedPathComponent as? Row)?.node)

    private fun openSelected(): Boolean {
        val node = selected() as? LibraryNode.TemplateFile ?: return false
        service.open(node.library, node.template)
        return true
    }

    override fun uiDataSnapshot(sink: DataSink) {
        sink[TemplateDataKeys.NODE] = selected()
    }

    private inner class TemplateRenderer : ColoredTreeCellRenderer() {
        override fun customizeCellRenderer(tree: JTree, value: Any?, selected: Boolean, expanded: Boolean, leaf: Boolean, row: Int, hasFocus: Boolean) {
            val node = (value as? Row)?.node ?: return
            val view = model.describe(node)
            icon =
                when (node) {
                    is LibraryNode.Library -> if (view.failed) AllIcons.General.Warning else AllIcons.Nodes.Module
                    is LibraryNode.Folder -> AllIcons.Nodes.Folder
                    is LibraryNode.TemplateFile -> AllIcons.FileTypes.Any_type
                }
            append(view.label)
            view.description?.let { append("  $it", SimpleTextAttributes.GRAYED_ATTRIBUTES) }
            toolTipText = view.tooltip
        }
    }

    private companion object {
        const val TREE = "tree"
        const val WELCOME = "welcome"
    }
}
