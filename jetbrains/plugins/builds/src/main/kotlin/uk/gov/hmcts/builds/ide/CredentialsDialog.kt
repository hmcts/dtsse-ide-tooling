package uk.gov.hmcts.builds.ide

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import uk.gov.hmcts.builds.core.DEFAULT_JENKINS_URL
import uk.gov.hmcts.builds.core.isAbsoluteHttpUrl
import javax.swing.JComponent
import javax.swing.JPasswordField
import javax.swing.JTextField

class CredentialsDialog(project: Project?, initialUrl: String, initialUsername: String) : DialogWrapper(project) {
    private val url = JTextField(initialUrl.ifBlank { DEFAULT_JENKINS_URL })
    private val username = JTextField(initialUsername)
    private val token = JPasswordField()

    init {
        title = "Jenkins Credentials"
        init()
    }

    override fun createCenterPanel(): JComponent =
        panel {
            row("Jenkins URL:") { cell(url).align(AlignX.FILL) }
            row("Username:") { cell(username).align(AlignX.FILL) }
            row("API token:") {
                cell(token).align(AlignX.FILL).comment("Create one under your Jenkins user, Configure, API Token.")
            }
        }

    override fun getPreferredFocusedComponent(): JComponent = if (username.text.isEmpty()) username else token

    override fun doValidate(): ValidationInfo? =
        when {
            url.text.isBlank() -> ValidationInfo("Enter the Jenkins URL.", url)
            !isAbsoluteHttpUrl(url.text) -> ValidationInfo("Enter an absolute http or https URL.", url)
            username.text.isBlank() -> ValidationInfo("Enter your Jenkins username.", username)
            token.password.isEmpty() -> ValidationInfo("Enter your Jenkins API token.", token)
            else -> null
        }

    val enteredUrl: String get() = url.text.trim()
    val enteredUsername: String get() = username.text.trim()
    val enteredToken: String get() = String(token.password)
}
