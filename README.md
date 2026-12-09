# dtsse-ide-tooling

Tooling for HMCTS template authors, as an npm workspaces monorepo.

| Path | What it is |
|---|---|
| [`packages/docmosis-tools`](packages/docmosis-tools) | `@hmcts-cft/docmosis-tools`: the `docmosis` CLI and library for reading, checking, editing and rendering Docmosis `.docx` templates. Published to the `hmcts-lib` feed. |
| [`packages/notify-tools`](packages/notify-tools) | `@hmcts-cft/notify-tools`: GOV.UK Notify template support: placeholders, an approximate local preview and a read-only API client. Published to the `hmcts-lib` feed. |
| [`extensions/template-preview`](extensions/template-preview) | HMCTS Template Preview, a VS Code extension that previews Docmosis templates. Published to the Marketplace. |
| [`extensions/notify`](extensions/notify) | GOV.UK Notify Templates, a VS Code extension that browses, previews and drafts changes to GOV.UK Notify templates. Published to the Marketplace. |
| [`extensions/jenkins`](extensions/jenkins) | HMCTS Builds, a VS Code extension that watches HMCTS CFT Jenkins pipelines by team, alerts when your pull request builds finish and investigates failures with Claude. Published to the Marketplace. |
| [`extensions/jira`](extensions/jira) | HMCTS Jira Boards, a VS Code extension that works Jira boards, backlogs and tickets through the Teamwork Graph CLI (`twg`): a sidebar of your work and boards, a drag-and-drop board, a ticket editor and a sprint backlog. Published to the Marketplace. |
| [`jetbrains/plugins/builds`](jetbrains/plugins/builds) | HMCTS Builds for JetBrains IDEs, a native Kotlin port of the Jenkins extension. Built with Gradle. |
| [`jetbrains/plugins/template-preview`](jetbrains/plugins/template-preview) | HMCTS Template Preview for JetBrains IDEs, a native Kotlin port of the Template Preview extension that runs its webview in the IDE's browser. Built with Gradle; Node is needed only to bundle the webview. |
| [`jetbrains/common`](jetbrains/common) | Kotlin library shared by the JetBrains plugins, including a JCEF host for running the VS Code webview bundles. |
| [`jetbrains/docmosis-core`](jetbrains/docmosis-core) | Kotlin port of `@hmcts-cft/docmosis-tools` (reading and checking `.docx` templates, schema inference and the dtsse-doc-render client), with no IDE or Node dependency. Used by the JetBrains plugins. |

## Build and test

Node 24 or later.

```sh
npm ci
npm test                                               # library and extension tests
npm run build                                          # typecheck and bundle the extensions
npm run package                                        # a .vsix in each extension directory
```

Release and publishing are described in each package's README and in [`extensions/template-preview/PUBLISHING.md`](extensions/template-preview/PUBLISHING.md).
