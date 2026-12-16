package uk.gov.hmcts.ide.common.webview

import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.ui.JBColor
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.Color
import javax.swing.UIManager

/** Reads the palette of the IDE's current look and feel and editor colour scheme. */
object IdeTheme {
    private fun ui(key: String, fallback: Color): Color = UIManager.getColor(key) ?: fallback

    fun palette(): ThemePalette {
        val scheme = EditorColorsManager.getInstance().globalScheme
        val dark = !JBColor.isBright()
        val foreground = UIUtil.getLabelForeground()
        val background = UIUtil.getPanelBackground()
        val label = JBUI.Fonts.label()
        val link = JBUI.CurrentTheme.Link.Foreground.ENABLED
        val defaultButton = ui("Button.default.startBackground", link)
        return ThemePalette(
            dark = dark,
            foreground = foreground,
            descriptionForeground = UIUtil.getContextHelpForeground(),
            background = background,
            editorBackground = scheme.defaultBackground,
            editorForeground = scheme.defaultForeground,
            widgetBackground = ThemeVariables.blend(foreground, background, 0.06),
            border = JBColor.border(),
            inputBackground = UIUtil.getTextFieldBackground(),
            inputForeground = ui("TextField.foreground", foreground),
            inputBorder = ui("Component.borderColor", JBColor.border()),
            focusBorder = ui("Component.focusColor", link),
            buttonBackground = defaultButton,
            buttonForeground = ui("Button.default.foreground", Color.WHITE),
            secondaryButtonBackground = ui("Button.startBackground", background),
            secondaryButtonForeground = ui("Button.foreground", foreground),
            dropdownBackground = ui("ComboBox.background", UIUtil.getTextFieldBackground()),
            errorForeground = ui("Component.errorFocusColor", JBColor.RED),
            warningForeground = ui("Component.warningFocusColor", JBColor.ORANGE),
            infoForeground = link,
            linkForeground = link,
            fontFamily = label.family,
            fontSizePx = label.size,
            editorFontFamily = scheme.editorFontName,
            editorFontSizePx = scheme.editorFontSize,
        )
    }

    fun variables(): Map<String, String> = ThemeVariables.variables(palette())

    fun kind(): String = ThemeVariables.themeKind(palette())
}
