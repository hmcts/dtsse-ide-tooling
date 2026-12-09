# HMCTS Builds

JetBrains IDE plugin for HMCTS CFT Jenkins pipelines, a port of the [VS Code extension](../../../extensions/jenkins). It runs in the cft-workspace: a project whose root contains `workspace.yaml`.

- **Pipelines tool window**: every team (workspace product), collapsed to start with. A team is labelled with its Jenkins view name when it has one and shows its repo count. Expand a team for its repos, then master, nightly master, other branches and pull requests, recent builds and their stages. A team's repos are only listed when it is expanded. Refreshes on a timer, paused while the tool window is hidden. Context menu: Open in Jenkins, Copy Link, Open Pull Request, Investigate with Claude and Refresh, each where it applies. Set Credentials, Sign in to GitHub and Refresh are also on the toolbar and under **Tools | HMCTS Builds**.
- **Repo status**: the status bar shows the last master build of the repo you are editing; click it to open the build.
- **PR alerts**: notifies when the Jenkins build of one of your open pull requests finishes or waits for input, with Open Build, Open PR and (on failure) Investigate with Claude. Not limited to a team. Alerts are application-wide, so one IDE process alerts once however many projects are open.
- **Investigate with Claude**: opens a terminal that runs `hai` (from `@hmcts-cft/hai-cli`) with a prompt describing the failed build, in the workspace root.

## Requirements

- IntelliJ IDEA or another JetBrains IDE, 2025.3 or later, with the Terminal plugin.
- The VPN, for Jenkins (`https://build.hmcts.net`). The tool window shows a "can't reach Jenkins" state rather than errors when it is down. PR alerts use GitHub's commit statuses, which work without the VPN; the failed stage and duration are added when Jenkins is reachable.
- Jenkins credentials (basic auth: your username and an API token), read in order from:
  1. Credentials stored by **Set Credentials**, in the IDE's password safe.
  2. `.claude/.jenkins.env` in the workspace root, with literal `KEY=VALUE` lines (`#` comments and blank lines are skipped): `JENKINS_URL` (optional), `JENKINS_USERNAME`, `JENKINS_PASSWORD` (the API token).
- A GitHub token for PR alerts, read in order from the one saved by **Sign in to GitHub** (a personal access token with the `repo` scope, authorised for the `hmcts` organisation), `GITHUB_TOKEN` or `GH_TOKEN`, then `gh auth token`.
- `hai` on your `PATH`, for Investigate with Claude.

## Settings

Under **Settings | Tools | HMCTS Builds**.

| Setting             | Default                   |                                                                                                                                              |
| ------------------- | ------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------- |
| Jenkins URL         | `https://build.hmcts.net` | Used with the credentials stored by Set Credentials.                                                                                         |
| Product views       | empty                     | Product to Jenkins view name, one `product=View` per line, when they differ. Views are otherwise matched to the product name, ignoring case. |
| Refresh interval    | `60`                      | Tree and status bar refresh interval in seconds, 10 or more.                                                                                 |
| PR alerts           | on                        | Turn PR alerts on or off.                                                                                                                    |
| PR alerts scope     | `workspace`               | `workspace` alerts only for repos in `workspace.yaml`; `all` for every open PR you have in `hmcts`.                                          |
| Investigate command | `hai`                     | Command that starts Claude; extra arguments such as `hai --bg` are split on whitespace.                                                      |
| Investigate prompt  | see Settings              | Placeholders: `{buildUrl} {repo} {clonePath} {pr} {branch} {commit} {failedStage}`. Clauses whose placeholders are all empty are dropped.    |

## Publishing

Every merge to `master` that changes this plugin publishes it to the JetBrains Marketplace, as release `jetbrains-builds-v0.1.<run number>`. `.github/workflows/jetbrains-release.yml` republishes a release's zip with the `tag` input.

The repository needs the secrets `JETBRAINS_MARKETPLACE_TOKEN` (a token from the Marketplace profile, without it publishing is skipped) and `CERTIFICATE_CHAIN`, `PRIVATE_KEY` and `PRIVATE_KEY_PASSWORD` (the plugin signing key, without them the zip is released unsigned).
