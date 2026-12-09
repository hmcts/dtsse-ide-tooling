package uk.gov.hmcts.templatepreview.ide

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.rows
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import uk.gov.hmcts.templatepreview.core.library.DEFAULT_LIBRARIES_JSON

class TemplatePreviewConfigurable :
    BoundSearchableConfigurable("HMCTS Template Preview", "uk.gov.hmcts.templatepreview.settings", "uk.gov.hmcts.templatepreview.settings") {
    override fun createPanel(): DialogPanel {
        val state = TemplatePreviewSettings.getInstance().state
        lateinit var libraries: JBTextArea
        return panel {
            group("Template Libraries") {
                row {
                    comment(
                        "GitHub repositories whose <code>.docx</code> templates the <b>HMCTS Templates</b> tool window lists. " +
                            "Defaults to the <code>Templates</code> folder of <code>hmcts/rdo-docmosis</code>. Setting this replaces " +
                            "the default: to keep it alongside other repositories, include it in the list. Use <code>[]</code> to list none. " +
                            "The repositories don't need to be cloned.",
                    )
                }
                row {
                    textArea().rows(10).align(AlignX.FILL).bindText(state::templateLibraries).applyToComponent { libraries = this }
                        .comment(
                            "A JSON array of <code>{\"repo\": \"owner/name\", \"ref\": \"…\", \"path\": \"folder\", \"label\": \"…\"}</code>. " +
                                "Only <code>repo</code> is required; <code>ref</code> defaults to the default branch and <code>path</code> to the whole repository.",
                        )
                }
                row {
                    button("Reset to Default") { libraries.text = DEFAULT_LIBRARIES_JSON }
                }
            }
        }
    }

    override fun apply() {
        val before = TemplatePreviewSettings.getInstance().state.templateLibraries
        super.apply()
        val text = TemplatePreviewSettings.getInstance().state.templateLibraries
        try {
            if (Json.parseToJsonElement(text) !is JsonArray) throw ConfigurationException("The template libraries must be a JSON array.")
        } catch (e: SerializationException) {
            TemplatePreviewSettings.getInstance().state.templateLibraries = before
            throw ConfigurationException("The template libraries aren't valid JSON: ${e.message?.lineSequence()?.firstOrNull()}")
        } catch (e: ConfigurationException) {
            TemplatePreviewSettings.getInstance().state.templateLibraries = before
            throw e
        }
        TemplatePreviewSettings.getInstance().notifyChanged()
    }
}
