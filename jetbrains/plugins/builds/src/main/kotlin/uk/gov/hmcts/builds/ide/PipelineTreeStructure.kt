package uk.gov.hmcts.builds.ide

import com.intellij.ide.projectView.PresentationData
import com.intellij.ide.util.treeView.AbstractTreeStructure
import com.intellij.ide.util.treeView.NodeDescriptor
import com.intellij.ide.util.treeView.PresentableNodeDescriptor
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.ui.SimpleTextAttributes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import uk.gov.hmcts.builds.core.JenkinsError
import uk.gov.hmcts.builds.core.MessageNode
import uk.gov.hmcts.builds.core.Node
import uk.gov.hmcts.builds.core.PipelineLoader
import uk.gov.hmcts.builds.core.presentationOf
import uk.gov.hmcts.builds.core.subtreeOf
import kotlin.coroutines.cancellation.CancellationException
import java.util.concurrent.ConcurrentHashMap

/** The element the tree holds for a row; its [node] is replaced in place as fresh data arrives. */
class Row(@Volatile var node: Node?)

/**
 * Children come from a cache that is filled in the background. A row asked for the first time shows
 * "Loading…"; after a refresh it keeps showing the old children until the new ones arrive, so nothing collapses.
 */
class PipelineTreeStructure(
    private val project: Project,
    private val scope: CoroutineScope,
    private val onChildrenChanged: (Row) -> Unit,
) : AbstractTreeStructure() {
    private class Entry(val children: List<Row>, val generation: Int)

    private val log = logger<PipelineTreeStructure>()
    private val root = Row(null)
    private val rows = ConcurrentHashMap<String, Row>()
    private val entries = ConcurrentHashMap<Row, Entry>()
    private val inFlight = ConcurrentHashMap.newKeySet<Row>()

    @Volatile
    private var generation = 0

    @Volatile
    var hasLoadedRoots = false
        private set

    @Volatile
    var rootCount = 0
        private set

    private val workspace = CftWorkspace.getInstance(project)
    private val jenkins = JenkinsService.getInstance(project)

    /** Marks every cached list stale; rows still shown reload when the tree asks for them again. */
    fun invalidateAll() {
        generation++
    }

    fun reset() {
        entries.clear()
        rows.clear()
        hasLoadedRoots = false
        rootCount = 0
        generation++
    }

    override fun getRootElement(): Any = root

    override fun getChildElements(element: Any): Array<Any> {
        val row = element as Row
        val node = row.node
        if (node != null && !hasChildren(node)) return emptyArray()
        val entry = entries[row]
        if (entry == null || entry.generation != generation) load(row)
        return entry?.children?.toTypedArray() ?: arrayOf(loadingRow(row))
    }

    private fun hasChildren(node: Node) = presentationOf(node, 0).expandable

    private fun loadingRow(parent: Row): Row = rows.computeIfAbsent("loading:${parent.node?.key}") { Row(MessageNode("Loading…", parent.node?.key ?: "root")) }

    private fun load(row: Row) {
        if (!inFlight.add(row)) return
        val requested = generation
        scope.launch(Dispatchers.IO) {
            try {
                val children = fetch(row)
                val fresh = children.map { child -> rows.computeIfAbsent(child.key) { Row(child) }.also { it.node = child } }
                val previous = entries.put(row, Entry(fresh, requested))
                if (previous != null) prune(previous.children - fresh.toSet())
                if (row === root) {
                    hasLoadedRoots = true
                    rootCount = fresh.size
                }
                onChildrenChanged(row)
            } catch (e: Throwable) {
                log.warn("Could not load the children of ${row.node?.key}", e)
            } finally {
                inFlight.remove(row)
            }
        }
    }

    private fun prune(removed: List<Row>) {
        for (dropped in subtreeOf(removed) { entries[it]?.children.orEmpty() }) {
            entries.remove(dropped)
            dropped.node?.let { rows.remove(it.key, dropped) }
        }
    }

    private fun fetch(row: Row): List<Node> {
        val node = row.node
        return try {
            if (workspace.root == null) return emptyList()
            val client = jenkins.client() ?: return emptyList()
            val loader = PipelineLoader(client, jenkins.baseUrl, workspace.repos, BuildsSettings.getInstance().state.productViews)
            val children = if (node == null) loader.roots() else loader.children(node)
            if (node == null) jenkins.markReady()
            children
        } catch (e: JenkinsError) {
            if (jenkins.handleError(e) && node != null) listOf(MessageNode(PipelineLoader.NO_JOB, node.key)) else emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("Could not load the children of ${node?.key}", e)
            listOf(MessageNode("Could not load: ${e.message ?: e.javaClass.simpleName}", node?.key ?: "root"))
        }
    }

    override fun getParentElement(element: Any): Any? = null

    override fun createDescriptor(element: Any, parentDescriptor: NodeDescriptor<*>?): NodeDescriptor<*> =
        RowDescriptor(project, parentDescriptor, element as Row)

    override fun commit() {
        // The tree holds no pending edits, so there is nothing to commit.
    }

    override fun hasSomethingToCommit(): Boolean = false

    private class RowDescriptor(project: Project, parent: NodeDescriptor<*>?, private val row: Row) :
        PresentableNodeDescriptor<Row>(project, parent) {
        override fun getElement(): Row = row

        override fun update(presentation: PresentationData) {
            val node = row.node ?: return
            val shown = presentationOf(node, System.currentTimeMillis())
            presentation.presentableText = shown.text
            presentation.addText(shown.text, SimpleTextAttributes.REGULAR_ATTRIBUTES)
            if (shown.description.isNotEmpty()) presentation.addText("  ${shown.description}", SimpleTextAttributes.GRAYED_ATTRIBUTES)
            presentation.setIcon(BuildIcons.of(shown.icon))
            presentation.tooltip = shown.tooltip
        }
    }
}
