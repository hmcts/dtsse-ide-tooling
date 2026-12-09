package uk.gov.hmcts.notify.ide

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.FileEditorPolicy
import com.intellij.openapi.fileEditor.ex.FileEditorProviderManager
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.util.ui.UIUtil
import uk.gov.hmcts.notify.core.TemplateRef
import uk.gov.hmcts.notify.tools.NotifyProduct

/** Opens a template through the IDE's editor manager, with the real providers registered by plugin.xml. */
class NotifyEditorTabTest : BasePlatformTestCase() {
    private val product = NotifyProduct("sptribs", "SPTribs", "sptribs-aat", "uk-gov-notify-api-key")

    private fun openFiles() = FileEditorManager.getInstance(project).openFiles.filterIsInstance<NotifyTemplateFile>()

    fun testOpeningATemplateOpensOneEditorTabTitledWithItsName() {
        val panels = NotifyProject.getInstance(project).panels
        panels.open(product, TemplateRef("t1", "Hearing notice"))
        UIUtil.dispatchAllInvocationEvents()

        val file = openFiles().single()
        assertEquals("Notify: Hearing notice", NotifyTabTitleProvider().getEditorTabTitle(project, file))
    }

    fun testTheIDEOffersOnlyTheNotifyEditorForATemplateFile() {
        val panels = NotifyProject.getInstance(project).panels
        panels.open(product, TemplateRef("t1", "Hearing notice"))
        UIUtil.dispatchAllInvocationEvents()
        val file = openFiles().single()

        val providers = FileEditorProviderManager.getInstance().getProviderList(project, file)
        assertEquals(1, providers.size)
        val provider = providers.single()
        assertInstanceOf(provider, NotifyEditorProvider::class.java)
        assertEquals(FileEditorPolicy.HIDE_DEFAULT_EDITOR, provider.policy)

        val editor = provider.createEditor(project, file)
        try {
            assertInstanceOf(editor, NotifyFileEditor::class.java)
            assertSame(file, editor.file)
            assertFalse(editor.isModified)
            assertTrue(editor.isValid)
        } finally {
            com.intellij.openapi.util.Disposer.dispose(editor)
        }
    }

    fun testOpeningTheSameTemplateAgainReusesItsTab() {
        val panels = NotifyProject.getInstance(project).panels
        panels.open(product, TemplateRef("t1", "Hearing notice"))
        UIUtil.dispatchAllInvocationEvents()
        panels.open(product, TemplateRef("t1", "Hearing notice"))
        UIUtil.dispatchAllInvocationEvents()
        assertEquals(1, openFiles().size)
    }

    fun testATemplateClosedWithItsTabOpensAgain() {
        val panels = NotifyProject.getInstance(project).panels
        panels.open(product, TemplateRef("t1", "Hearing notice"))
        UIUtil.dispatchAllInvocationEvents()
        val file = openFiles().single()
        FileEditorManager.getInstance(project).closeFile(file)
        assertTrue(openFiles().isEmpty())

        panels.open(product, TemplateRef("t1", "Hearing notice"))
        UIUtil.dispatchAllInvocationEvents()
        assertSame(file, openFiles().single())
    }

    fun testOtherFilesKeepTheirEditors() {
        val provider = NotifyEditorProvider()
        val file = myFixture.addFileToProject("a.txt", "text").virtualFile
        assertFalse(provider.accept(project, file))
    }
}
