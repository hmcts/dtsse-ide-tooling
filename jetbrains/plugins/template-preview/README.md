# HMCTS Template Preview

JetBrains IDE plugin for previewing Docmosis `.docx` templates, a port of the [VS Code extension](../../../extensions/template-preview). GOV.UK Notify templates have their own plugin.

- Reads the template's instructions (fields, conditions, repeats and expressions) and infers the data it needs.
- Builds an input form from that: text and date inputs, checkboxes and repeat sections with add and remove row. Each input shows which `cs_`/`cr_` block it controls.
- Renders on the hosted [dtsse-doc-render](https://github.com/hmcts/dtsse-doc-render) service and shows the PDF beside the form. It re-renders 600 ms after you stop typing, and when the `.docx` changes on disk.
- Reports coverage: values the template uses that the data lacks, and data keys the template never uses.

The form and PDF pane are the extension's own webview bundle, run unchanged in the IDE's embedded browser (JCEF). The `.docx` reading, schema inference and render client are `jetbrains/docmosis-core`, a Kotlin port of `@hmcts-cft/docmosis-tools`, so the plugin and the `docmosis` CLI agree on what a template contains. Nothing runs on Node.

It sends the template and data to dtsse-doc-render, which is reachable only over the VPN, so connect it first (a render that fails with "Can't reach dtsse-doc-render: is the VPN connected?" means it is not). Set `DOC_RENDER_URL` in the environment the IDE starts in to use another instance. The service implements a subset of the Docmosis template language (see its `docs/template-language.md`), so a successful preview is not proof that a template works in Docmosis.

## Use

Right-click a `.docx` in the Project view (or its editor tab) and choose **Preview Docmosis Template**, or use **Tools | HMCTS Template Preview | Preview Docmosis Template** for the open or selected `.docx`. The plugin registers as an editor for `.docx`, placed after any default editor the IDE has for it.

Toolbar:

| Button | What it does |
|---|---|
| Render | Renders now. |
| Load data... | Merges a JSON file into the form. |
| Save data | Writes the form data to the sidecar file. |
| Dev mode | Renders field errors into the document instead of failing (the service's `devMode`). |
| Open PDF | Saves the PDF beside the data and selects it in the Project view. |

Data is saved on every render at `<content root>/.hmcts-template-preview/<template path>/default.json`, where `<template path>` is the template's path in the content root without `.docx`, so `a/X.docx` and `b/X.docx` keep separate data. This is the layout the VS Code extension uses, so the same files serve both. Data saved by earlier versions under `.hmcts-template-preview/<template name>/default.json` is loaded when the new file doesn't exist yet. The folder contains a `.gitignore` with `*`, so it is never committed. The form holds only the values you supplied; missing values aren't defaulted.

## The Templates tool window

**HMCTS Templates** (left side) lists the `.docx` templates in one or more GitHub repositories. The repositories don't need to be cloned. Double-click or press Enter on a template, or use **Preview Library Template** in its context menu, to open it in the preview. **Search Templates** in the tool window's toolbar searches every template by file name and folder; you can also type in the tree to filter it.

By default it lists the `Templates/` folder of [hmcts/rdo-docmosis](https://github.com/hmcts/rdo-docmosis), so it works with no configuration. To list other repositories, set **Template libraries** under **Settings | Tools | HMCTS Template Preview**. It is JSON, and replaces the default rather than adding to it, so include the hmcts/rdo-docmosis entry to keep it alongside the others:

```json
[
  { "repo": "hmcts/rdo-docmosis", "path": "Templates" },
  { "repo": "acme/letters", "path": "templates", "label": "Letters" },
  { "repo": "acme/orders", "ref": "release" }
]
```

Use `[]` to list no repositories and **Reset to Default** to go back to the default. The setting is application-wide, not per project.

| Key | |
|---|---|
| `repo` | The repository, as `owner/name`. Required. |
| `ref` | Branch, tag or commit. Defaults to the repository's default branch. |
| `path` | Folder to list. Defaults to the whole repository. |
| `label` | Name shown for the library when there are several. |

The same repository can be listed more than once at different refs or folders. Owner and repository names are matched without regard to case, as GitHub does; refs and folders are case-sensitive. An entry that repeats an earlier one (same repository, ref and folder) is ignored and logged to `idea.log`.

GitHub access uses, in order, the token saved by **Sign in to GitHub for Templates** (a personal access token with the `repo` scope, kept in the IDE's password safe), `GITHUB_TOKEN` or `GH_TOKEN`, then the GitHub CLI's login (`gh auth token`). If GitHub rejects one of these tokens, the next is tried before the tool window shows its sign-in prompt. For a repository in an organisation that uses SAML single sign-on, the token must be authorised for that organisation; the error notification links to the page that does this.

The file list is saved, so the tool window shows it at once and checks GitHub in the background for changes when it opens, at most every 5 minutes. A check that finds no change doesn't count against GitHub's rate limit. **Refresh Templates** checks now. Opening a template also checks its library when the last check is more than 5 minutes old, without waiting for the check. A template is downloaded the first time you open it, and again only when its content changes, including when that check finds a newer version of a template you just opened. Downloads are kept in the IDE's system directory (`hmcts-template-preview/libraries/<owner>/<repo>/<ref>/<path in the repo>`), where `<ref>` is `default` for the default branch and otherwise the ref's name made safe for a file name, plus a short hash of it. Each version of a template from one ref is downloaded to the same path, so a preview that is open reloads when a newer version arrives and keeps its saved data. Changes you make to a downloaded copy are overwritten when a newer version is downloaded.

## Differences from the VS Code extension

- No `docmosis` command in the terminal and no `terminalCommand` setting: that puts the Node CLI on the `PATH`, and this plugin has no Node. To get the CLI, install `@hmcts-cft/docmosis-tools` from the hmcts-lib feed (see the [library README](../../../packages/docmosis-tools/README.md#install)).
- No notice about Notify having moved out of Template Preview: this plugin never contained it.
- The webview uses pdf.js's legacy build, which polyfills newer JavaScript. The IDE's embedded Chromium is older than VS Code's, and the current build fails there with `toHex is not a function`.
- Libraries are configured as JSON in the settings page, and the GitHub sign-in is a saved token rather than a VS Code account.

## Requirements

- IntelliJ IDEA or another JetBrains IDE, 2025.3 or later, running on a runtime with JCEF.
- The VPN, for dtsse-doc-render and, for a repository that needs it, GitHub.

## Build

JDK 21. Node 24 or later is needed to build, never to run: Gradle runs `npm ci` at the repository root and the extension's esbuild to bundle the webview, which it copies into the plugin together with the pdf.js worker. The bundle isn't committed.

```sh
cd jetbrains
./gradlew build verifyPluginStructure buildPlugin --max-workers=4   # the plugin zip is in plugins/template-preview/build/distributions
./gradlew :plugins:template-preview:verifyPlugin                      # against IntelliJ IDEA 2025.3 and the latest release
xvfb-run -a ./gradlew :plugins:template-preview:test -PjcefDisplay   # also runs the JCEF test, which loads the real bundle
```

Source layout: `core/` is free of IDE classes and holds the data, dates, validation, coverage, sidecar, render and library logic; `ide/` holds the file editor, tool window, actions and settings. `jetbrains/docmosis-core` is the library port.
