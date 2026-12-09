package uk.gov.hmcts.ide.common.webview

import uk.gov.hmcts.ide.common.jsonString

/** The script that runs before the page's own, standing in for the VS Code webview runtime. */
object WebviewShim {
    /**
     * @param bridgeJs a JS function expression taking one string, which hands it to the host
     */
    fun script(bridgeJs: String, theme: Map<String, String>, kind: String): String =
        """
        (function () {
          var post = $bridgeJs;
          var stateKey = 'hmcts-webview-state:' + location.pathname;
          var state;
          try { var saved = sessionStorage.getItem(stateKey); state = saved === null ? undefined : JSON.parse(saved); } catch (e) { state = undefined; }
          var api = Object.freeze({
            postMessage: function (message) { post(JSON.stringify(message === undefined ? null : message)); },
            getState: function () { return state; },
            setState: function (next) {
              state = next;
              try { sessionStorage.setItem(stateKey, JSON.stringify(next)); } catch (e) {}
              return next;
            }
          });
          var acquired = false;
          window.acquireVsCodeApi = function () {
            if (acquired) { throw new Error('An instance of the VS Code API has already been acquired'); }
            acquired = true;
            return api;
          };
          window.__hmctsApplyTheme = function (theme) {
            var root = document.documentElement;
            Object.keys(theme.variables).forEach(function (name) { root.style.setProperty(name, theme.variables[name]); });
            root.setAttribute('data-vscode-theme-kind', theme.kind);
            [root, document.body].forEach(function (element) {
              if (!element) { return; }
              element.classList.remove('vscode-light', 'vscode-dark');
              element.classList.add(theme.kind);
            });
          };
          window.__hmctsApplyTheme(${themeJson(theme, kind)});
          document.addEventListener('DOMContentLoaded', function () { window.__hmctsApplyTheme(${themeJson(theme, kind)}); });
        })();
        """.trimIndent()

    fun themeJson(theme: Map<String, String>, kind: String): String {
        val variables = theme.entries.joinToString(",") { (name, value) -> "${jsonString(name)}:${jsonString(value)}" }
        return "{\"kind\":${jsonString(kind)},\"variables\":{$variables}}"
    }

    /** JS that re-applies the theme in a page that already ran [script]. */
    fun applyThemeScript(theme: Map<String, String>, kind: String): String =
        "window.__hmctsApplyTheme && window.__hmctsApplyTheme(${themeJson(theme, kind)});"
}
