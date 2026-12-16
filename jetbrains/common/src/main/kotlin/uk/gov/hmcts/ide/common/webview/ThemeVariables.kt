package uk.gov.hmcts.ide.common.webview

import java.awt.Color

/** The IDE colours and fonts the VS Code theme variables are derived from. */
data class ThemePalette(
    val dark: Boolean,
    val foreground: Color,
    val descriptionForeground: Color,
    val background: Color,
    val editorBackground: Color,
    val editorForeground: Color,
    val widgetBackground: Color,
    val border: Color,
    val inputBackground: Color,
    val inputForeground: Color,
    val inputBorder: Color,
    val focusBorder: Color,
    val buttonBackground: Color,
    val buttonForeground: Color,
    val secondaryButtonBackground: Color,
    val secondaryButtonForeground: Color,
    val dropdownBackground: Color,
    val errorForeground: Color,
    val warningForeground: Color,
    val infoForeground: Color,
    val linkForeground: Color,
    val fontFamily: String,
    val fontSizePx: Int,
    val editorFontFamily: String,
    val editorFontSizePx: Int,
)

object ThemeVariables {
    fun hex(color: Color): String = "#%02x%02x%02x".format(color.red, color.green, color.blue)

    /** `foreground` laid over `background` at `alpha` (0 to 1), the way a translucent tint would render. */
    fun blend(foreground: Color, background: Color, alpha: Double): Color {
        fun channel(top: Int, bottom: Int) = Math.round(top * alpha + bottom * (1 - alpha)).toInt()
        return Color(
            channel(foreground.red, background.red),
            channel(foreground.green, background.green),
            channel(foreground.blue, background.blue),
        )
    }

    fun hover(color: Color, dark: Boolean): Color =
        if (dark) blend(Color.WHITE, color, 0.12) else blend(Color.BLACK, color, 0.1)

    private fun fontList(family: String): String =
        family.split(',').map { it.trim().trim('"', '\'') }.filter { it.isNotEmpty() }
            .joinToString(", ") { if (it.contains(' ')) "\"$it\"" else it }

    /** Every `--vscode-*` variable the notify and template-preview webviews read, plus the common ones around them. */
    fun variables(palette: ThemePalette): Map<String, String> {
        val p = palette
        val shadow = if (p.dark) "rgba(0, 0, 0, 0.36)" else "rgba(0, 0, 0, 0.16)"
        val vars = linkedMapOf<String, String>()
        fun put(name: String, value: String) {
            vars["--vscode-$name"] = value
        }
        fun put(name: String, color: Color) = put(name, hex(color))

        put("font-family", "${fontList(p.fontFamily)}, sans-serif")
        put("font-size", "${p.fontSizePx}px")
        put("font-weight", "normal")
        put("editor-font-family", "${fontList(p.editorFontFamily)}, monospace")
        put("editor-font-size", "${p.editorFontSizePx}px")
        put("foreground", p.foreground)
        put("descriptionForeground", p.descriptionForeground)
        put("disabledForeground", blend(p.foreground, p.background, 0.5))
        put("errorForeground", p.errorForeground)
        put("focusBorder", p.focusBorder)
        put("widget-shadow", shadow)
        put("textLink-foreground", p.linkForeground)
        put("textLink-activeForeground", hover(p.linkForeground, p.dark))
        put("textPreformat-foreground", p.editorForeground)
        put("panel-background", p.background)
        put("panel-border", p.border)
        put("sideBar-background", p.background)
        put("editor-background", p.editorBackground)
        put("editor-foreground", p.editorForeground)
        put("editorWidget-background", p.widgetBackground)
        put("editorWidget-border", p.border)
        put("editorWarning-foreground", p.warningForeground)
        put("editorError-foreground", p.errorForeground)
        put("editorInfo-foreground", p.infoForeground)
        put("input-background", p.inputBackground)
        put("input-foreground", p.inputForeground)
        put("input-border", p.inputBorder)
        put("input-placeholderForeground", p.descriptionForeground)
        put("inputValidation-errorBackground", blend(p.errorForeground, p.background, 0.14))
        put("inputValidation-errorBorder", p.errorForeground)
        put("inputValidation-warningBackground", blend(p.warningForeground, p.background, 0.14))
        put("inputValidation-warningBorder", p.warningForeground)
        put("inputValidation-infoBackground", blend(p.infoForeground, p.background, 0.14))
        put("inputValidation-infoBorder", p.infoForeground)
        put("button-background", p.buttonBackground)
        put("button-foreground", p.buttonForeground)
        put("button-hoverBackground", hover(p.buttonBackground, p.dark))
        put("button-border", p.buttonBackground)
        put("button-secondaryBackground", p.secondaryButtonBackground)
        put("button-secondaryForeground", p.secondaryButtonForeground)
        put("button-secondaryHoverBackground", hover(p.secondaryButtonBackground, p.dark))
        put("dropdown-background", p.dropdownBackground)
        put("dropdown-foreground", p.inputForeground)
        put("dropdown-border", p.inputBorder)
        return vars
    }

    fun themeKind(palette: ThemePalette): String = if (palette.dark) "vscode-dark" else "vscode-light"
}
