package uk.gov.hmcts.notify.ide

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.rows
import uk.gov.hmcts.notify.tools.asArray
import uk.gov.hmcts.notify.tools.parseJson

class NotifyConfigurable :
    BoundSearchableConfigurable("GOV.UK Notify Templates", "uk.gov.hmcts.notify.settings", "uk.gov.hmcts.notify.settings") {
    override fun createPanel(): DialogPanel {
        val state = NotifySettings.getInstance().state
        return panel {
            row {
                label("Products:")
            }
            row {
                textArea().rows(10).columns(60).align(AlignX.FILL)
                    .bindText(state::products)
                    .validationOnApply {
                        val text = it.text.trim()
                        if (text.isNotEmpty() && parseJson(text).asArray() == null) error("Enter a JSON array of products, or leave this blank.") else null
                    }
                    .comment(
                        "A JSON array of products to add to the built-in list, or to replace a built-in entry with the same <code>id</code>. " +
                            "Each entry names the AAT Key Vault and secret holding the product's Notify API key, which is read with your own <code>az login</code>: " +
                            "<code>[{\"id\": \"civil-live\", \"label\": \"Civil (live key)\", \"vault\": \"civil-aat\", \"secret\": \"gov-notify-api-key\"}]</code>. " +
                            "<code>id</code>, <code>vault</code> and <code>secret</code> are letters, digits and hyphens; <code>label</code> and <code>note</code> are optional.",
                    )
            }
            row {
                comment(
                    "Set <code>HMCTS_NOTIFY_URL</code> in the environment the IDE starts in to use another Notify API, such as a local stub.",
                )
            }
        }
    }

    override fun apply() {
        super.apply()
        NotifySettings.getInstance().notifyChanged()
    }
}
