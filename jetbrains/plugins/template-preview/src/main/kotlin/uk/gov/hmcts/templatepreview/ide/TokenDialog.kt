package uk.gov.hmcts.templatepreview.ide

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.ValidationInfo
import com.intellij.ui.dsl.builder.AlignX
import com.intellij.ui.dsl.builder.panel
import javax.swing.JComponent
import javax.swing.JPasswordField

class TokenDialog(project: Project?) : DialogWrapper(project) {
    private val token = JPasswordField()

    init {
        title = "Sign in to GitHub"
        init()
    }

    override fun createCenterPanel(): JComponent =
        panel {
            row {
                text(
                    "Listing and downloading templates reads the repositories you configure. Paste a personal access token with the " +
                        "<b>repo</b> scope, authorised for the organisation if it uses SAML single sign-on. Without one, " +
                        "<code>GITHUB_TOKEN</code> or the token from <code>gh auth token</code> is used.",
                )
            }
            row("Token:") { cell(token).align(AlignX.FILL) }
        }

    override fun getPreferredFocusedComponent(): JComponent = token

    override fun doValidate(): ValidationInfo? = if (token.password.isEmpty()) ValidationInfo("Enter a token.", token) else null

    val value: String get() = String(token.password).trim()
}
