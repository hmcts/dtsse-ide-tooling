# GOV.UK Notify Templates

JetBrains IDE plugin for browsing, previewing and drafting changes to [GOV.UK Notify](https://www.notifications.service.gov.uk) templates, a port of the [VS Code extension](../../../extensions/notify). The webviews are the extension's own bundles, run unchanged in the IDE's embedded browser (JCEF); the host side is Kotlin.

Notify templates can only be changed in the Notify web app: its API lists, reads and previews them, but can't write them. The plugin is for trying personalisation against a product's templates and drafting a change before you paste it into Notify.

- **GOV.UK Notify tool window**: choose a product, then a template from the dropdown, which groups them into email, text message and letter and can be filtered by name. **Open** (or Enter, or double-click) opens the template in an editor tab. The chosen product is remembered. Refresh is on the tool window's title bar and under **Tools | GOV.UK Notify Templates**.
- **Editor tab**: **View** mode shows a personalisation form beside Notify's own preview, which updates 600 ms after you stop typing. A placeholder you leave empty is sent as `((name))`, because Notify refuses a preview with personalisation missing. **Edit** mode adds subject and body boxes; fields are added to the form as you add placeholders, and the preview is rendered locally and is approximate. To publish a draft, use **Copy subject** and **Copy body**, then **Open in Notify** and paste them there. **Show diff** compares the draft with Notify's version in the IDE's diff viewer, and **Revert to Notify version** discards the draft.
- **API keys**: each product's Notify API key is read from its AAT Key Vault with your own `az` login, kept in memory for the IDE session and never written to disk. **Tools | GOV.UK Notify Templates | Forget GOV.UK Notify API Keys** drops them, for example after being granted access or switching `az` account.
- **Saved data and drafts**: each template's form data is saved at `.hmcts-template-preview/notify/<product>/<template id>/default.json` and its draft at `draft.json`, under the project root and never committed (the folder ignores itself). The draft records the Notify version it was started from, and a banner warns when Notify's template has changed since. Placeholders are matched to data the way Notify matches them, ignoring case, spaces, underscores and hyphens, and a `((name??text))` conditional gets a checkbox.

## Requirements

- IntelliJ IDEA or another JetBrains IDE, 2025.3 or later, running on a JetBrains Runtime with JCEF (the default).
- The [Azure CLI](https://learn.microsoft.com/cli/azure/install-azure-cli) on the `PATH` the IDE starts with, `az login` done, and read access to secrets in the product's AAT vault. The VPN isn't needed: Key Vault and the Notify API are public. With no access to a vault, the tool window says "Forbidden" and names the vault.

## Settings

Under **Settings | Tools | GOV.UK Notify Templates**.

| Setting  | Default |                                                                                                                                                                                                                                                                        |
| -------- | ------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Products | empty   | A JSON array of products to add to the built-in list, or to replace a built-in entry with the same `id`. Each entry needs `id`, `vault` and `secret` (letters, digits and hyphens); `label` and `note` are optional. Entries that can't be used are dropped. |

```json
[
  { "id": "civil-live", "label": "Civil (live key)", "vault": "civil-aat", "secret": "gov-notify-api-key" }
]
```

The built-in products and their vaults and secrets are `BUILT_IN_PRODUCTS` in [`notify-core`](../../notify-core), a Kotlin port of `@hmcts-cft/notify-tools`.

Set `HMCTS_NOTIFY_URL` in the environment the IDE starts in to use another Notify API, such as a local stub. The tool window then names that API in its status line.

## Differences from the VS Code extension

- The editor is an editor tab on a virtual file rather than a webview panel, so closing the tab and opening the template again loads it afresh from Notify and the saved data.
- Show diff uses the IDE's diff viewer.
- The Products setting is one JSON text area; there is no fallback to the HMCTS Template Preview extension's `notify.products`, which has no JetBrains counterpart.
- Saved data and drafts go under the project's base path; the extension's fall back to its global storage when no folder is open, and this plugin falls back to the IDE's system directory.

## Develop

From `jetbrains/`:

| Command | |
|---|---|
| `./gradlew :plugins:notify:buildPlugin` | Build the plugin zip into `plugins/notify/build/distributions`. |
| `./gradlew :plugins:notify:test` | Unit tests: the host logic, with the webviews and Notify API faked. |
| `xvfb-run -a ./gradlew :plugins:notify:test -PjcefDisplay` | The same, plus `NotifyWebviewBrowserTest`, which loads the real bundles into a JCEF browser and drives them against a stand-in for the Notify API. Needs a display. |
| `./gradlew :plugins:notify:verifyPlugin` | Check the plugin against IntelliJ IDEA 2025.3 and the latest release. |
| `./gradlew :plugins:notify:runIde` | Start a sandbox IDE with the plugin. |

The build needs Node 24 or later: `npmCi` runs `npm ci` at the repository root once, then `buildWebview` runs the extension's `esbuild.mjs --webview` and the output is packaged under `/webview` in the plugin jar. Node is a build-time dependency only, and built JavaScript isn't committed.

Layout: `uk.gov.hmcts.notify.core` is the host logic (the extension's `service.ts`, `panel.ts`, `sidebar.ts`, `storage.ts`, `sidecar.ts`, `messages.ts`, `data.ts` and `latestRenderer.ts`) with no IDE types, behind `EditorEnvironment`, `PickerEnvironment` and `EditorPanel`; `uk.gov.hmcts.notify.ide` is the tool window, editor, settings and actions that implement them. The webview host is `jetbrains/common`.
