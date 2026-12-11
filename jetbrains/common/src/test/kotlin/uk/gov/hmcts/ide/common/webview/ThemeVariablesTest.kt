package uk.gov.hmcts.ide.common.webview

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color

class ThemeVariablesTest {
    private fun palette(dark: Boolean) =
        ThemePalette(
            dark = dark,
            foreground = Color(0xdf, 0xe1, 0xe5),
            descriptionForeground = Color(0x80, 0x80, 0x80),
            background = Color(0x2b, 0x2d, 0x30),
            editorBackground = Color(0x1e, 0x1f, 0x22),
            editorForeground = Color(0xbc, 0xbe, 0xc4),
            widgetBackground = Color(0x31, 0x33, 0x38),
            border = Color(0x39, 0x3b, 0x40),
            inputBackground = Color(0x1e, 0x1f, 0x22),
            inputForeground = Color(0xdf, 0xe1, 0xe5),
            inputBorder = Color(0x4e, 0x51, 0x57),
            focusBorder = Color(0x35, 0x92, 0xc4),
            buttonBackground = Color(0x36, 0x6e, 0xe8),
            buttonForeground = Color.WHITE,
            secondaryButtonBackground = Color(0x2b, 0x2d, 0x30),
            secondaryButtonForeground = Color(0xdf, 0xe1, 0xe5),
            dropdownBackground = Color(0x2b, 0x2d, 0x30),
            errorForeground = Color(0xf7, 0x57, 0x4f),
            warningForeground = Color(0xf2, 0xc5, 0x5c),
            infoForeground = Color(0x54, 0xa1, 0xf3),
            linkForeground = Color(0x54, 0xa1, 0xf3),
            fontFamily = "Inter",
            fontSizePx = 13,
            editorFontFamily = "JetBrains Mono",
            editorFontSizePx = 14,
        )

    /** The variables the notify and template-preview stylesheets read. */
    private val used =
        listOf(
            "descriptionForeground", "editor-font-family", "panel-border", "input-foreground", "input-border", "input-background",
            "editor-background", "inputValidation-errorBorder", "errorForeground", "textPreformat-foreground",
            "inputValidation-warningBorder", "inputValidation-warningBackground", "inputValidation-infoBorder",
            "inputValidation-infoBackground", "inputValidation-errorBackground", "foreground", "font-size", "font-family",
            "focusBorder", "editorWidget-background", "button-secondaryHoverBackground", "button-secondaryForeground",
            "button-secondaryBackground", "button-hoverBackground", "button-foreground", "button-border", "button-background",
            "widget-shadow", "editorWarning-foreground", "editor-font-size", "dropdown-foreground", "dropdown-border",
            "dropdown-background",
        ).map { "--vscode-$it" }

    @Test
    fun definesEveryVariableTheWebviewsUse() {
        val vars = ThemeVariables.variables(palette(dark = true))
        assertEquals(emptyList<String>(), used.filter { it !in vars })
    }

    @Test
    fun mapsColoursAndFonts() {
        val vars = ThemeVariables.variables(palette(dark = true))
        assertEquals("#dfe1e5", vars["--vscode-foreground"])
        assertEquals("#1e1f22", vars["--vscode-editor-background"])
        assertEquals("13px", vars["--vscode-font-size"])
        assertEquals("Inter, sans-serif", vars["--vscode-font-family"])
        assertEquals("\"JetBrains Mono\", monospace", vars["--vscode-editor-font-family"])
        assertEquals("14px", vars["--vscode-editor-font-size"])
    }

    @Test
    fun derivesTintsAndHoverStates() {
        val vars = ThemeVariables.variables(palette(dark = true))
        assertEquals("#f7574f", vars["--vscode-inputValidation-errorBorder"])
        assertEquals(ThemeVariables.hex(ThemeVariables.blend(Color(0xf7, 0x57, 0x4f), Color(0x2b, 0x2d, 0x30), 0.14)), vars["--vscode-inputValidation-errorBackground"])
        assertTrue(vars["--vscode-button-hoverBackground"] != vars["--vscode-button-background"])
    }

    @Test
    fun hoversLightenOnDarkThemesAndDarkenOnLightOnes() {
        val base = Color(0x80, 0x80, 0x80)
        assertTrue(ThemeVariables.hover(base, dark = true).red > base.red)
        assertTrue(ThemeVariables.hover(base, dark = false).red < base.red)
    }

    @Test
    fun usesAStrongerShadowOnDarkThemes() {
        assertEquals("rgba(0, 0, 0, 0.36)", ThemeVariables.variables(palette(true))["--vscode-widget-shadow"])
        assertEquals("rgba(0, 0, 0, 0.16)", ThemeVariables.variables(palette(false))["--vscode-widget-shadow"])
    }

    @Test
    fun namesTheThemeKind() {
        assertEquals("vscode-dark", ThemeVariables.themeKind(palette(true)))
        assertEquals("vscode-light", ThemeVariables.themeKind(palette(false)))
    }

    @Test
    fun blendsTowardsTheForegroundByAlpha() {
        assertEquals(Color(100, 100, 100), ThemeVariables.blend(Color(200, 200, 200), Color(0, 0, 0), 0.5))
        assertEquals("#000000", ThemeVariables.hex(Color.BLACK))
    }
}
