package uk.gov.hmcts.builds.ide

import com.intellij.openapi.options.BoundSearchableConfigurable
import com.intellij.openapi.ui.DialogPanel
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.bindIntText
import com.intellij.ui.dsl.builder.bindItem
import com.intellij.ui.dsl.builder.bindSelected
import com.intellij.ui.dsl.builder.bindText
import com.intellij.ui.dsl.builder.columns
import com.intellij.ui.dsl.builder.panel
import com.intellij.ui.dsl.builder.rows
import uk.gov.hmcts.builds.core.formatProductViews
import uk.gov.hmcts.builds.core.parseProductViews

class BuildsConfigurable : BoundSearchableConfigurable("HMCTS Builds", "uk.gov.hmcts.builds.settings", "uk.gov.hmcts.builds.settings") {
    override fun createPanel(): DialogPanel {
        val state = BuildsSettings.getInstance().state
        return panel {
            row("Jenkins URL:") {
                textField().columns(36).bindText(state::jenkinsUrl)
                    .comment("Used with the credentials stored by Set Credentials. A JENKINS_URL in the workspace's .claude/.jenkins.env applies to that file's credentials.")
            }
            row("Refresh interval (seconds):") {
                intTextField(BuildsSettings.MIN_REFRESH_SECONDS..86_400).bindIntText(state::refreshSeconds)
                    .comment("How often the tree and status bar refresh. Paused while the tool window is hidden.")
            }
            row("Product views:") {
                textArea().rows(4).columns(36).align(AlignX.FILL)
                    .bindText({ formatProductViews(state.productViews) }, { state.productViews = LinkedHashMap(parseProductViews(it)) })
                    .comment("One <code>product=Jenkins view</code> per line, for products whose view is not named after them. Views are otherwise matched to the product name, ignoring case.")
            }
            group("PR Alerts") {
                row {
                    checkBox("Notify when the Jenkins build of one of my open pull requests finishes or waits for input")
                        .bindSelected(state::prAlertsEnabled)
                }
                row("Scope:") {
                    comboBox(listOf(BuildsSettings.SCOPE_WORKSPACE, BuildsSettings.SCOPE_ALL))
                        .bindItem({ state.prAlertsScope }, { state.prAlertsScope = it ?: BuildsSettings.SCOPE_WORKSPACE })
                        .comment("<code>workspace</code> alerts only for repositories in workspace.yaml; <code>all</code> for every open pull request you have in the hmcts organisation.")
                }
            }
            group("Investigate with Claude") {
                row("Command:") {
                    textField().columns(24).bindText(state::investigateCommand)
                        .comment("Command that starts Claude; extra arguments such as <code>hai --bg</code> are split on whitespace.")
                }
                row("Prompt template:") {
                    textArea().rows(6).columns(48).align(AlignX.FILL).bindText(state::investigatePromptTemplate)
                        .comment("Placeholders: <code>{buildUrl} {repo} {clonePath} {pr} {branch} {commit} {failedStage}</code>. Clauses whose placeholders are all empty are dropped.")
                }
            }
        }
    }

    override fun apply() {
        super.apply()
        BuildsSettings.getInstance().notifyChanged()
    }
}
