# HMCTS Jira Boards

VS Code extension for working Jira boards, backlogs and tickets without leaving the editor. Every Jira call goes through the Teamwork Graph CLI, `twg`, which must be installed and signed in. The extension never holds a Jira token; it runs `twg` for each request.

- **Sidebar** (activity bar): **My work** (assigned to you and not done), **Boards** (the boards in `hmctsJira.boards`; each scrum board lists its active and future sprints and its Backlog) and **Recent** tickets. **Add Board...** searches by project key or board name and stars the board you pick.
- **Board**: sprint selector with goal and days left, text filter, the board's quick filters, swimlanes (none, epic, assignee), columns from the board configuration with counts and WIP limits. Drag a card to another column to transition it. Where the transition needs a field (such as a resolution), a form asks for it and an optional comment. The card moves at once and shows a spinner; if Jira refuses, it goes back and an error appears. A column that no transition reaches refuses the drop. Cards cannot be re-ranked, because `twg` has no rank command. While the board is visible it polls for tickets changed in the last two minutes and updates only those cards.
- **Ticket** (double-click a card, click a tree item, or **Open Ticket...**): edit the summary inline, change status, edit the description (shown from Jira's document format, edited as markdown), assignee (me, unassign, search), priority, story points, labels and sprint, see links and subtasks, add comments and read the history. **Open in Jira** opens `https://<hmctsJira.site>/browse/KEY`.
- **Backlog**: sprint sections and the backlog. Drag a row into a sprint or back to the backlog.
- **Right-click a card or backlog row**: open the ticket or Jira, copy the key, link or "KEY summary", **Move to...** (the ticket's transitions; from a board it runs as a drop, so required fields use the board's form, elsewhere they are asked in quick inputs), assign to me, unassign, assign to a searched user, set points, set priority and add a comment. The card updates in the open board and backlog afterwards. **Create Branch** makes `feat/KEY-slug` from the remote default branch (`origin/HEAD`, else `origin/master` or `origin/main`) in the repository of the active editor's file, or one you pick. **Start Work** assigns you, moves the ticket to its first In Progress status and creates the branch. **Start with Claude** opens a terminal running `hai` with the ticket as the prompt, in that repository.

## Install

Download `hmcts-jira-boards.vsix` from the CI run's artifacts, then run **Extensions: Install from VSIX...**, or `code --install-extension hmcts-jira-boards.vsix`.

## Signing in

If `twg whoami` fails the sidebar offers **Sign In**, which opens a terminal running `twg login`; the view refreshes once the login succeeds. The extension removes agent markers (`CLAUDECODE`, `CLAUDE_CODE*`, `TWG_AGENT_DEFAULTS`, `AGENT`, `AI_AGENT` and other `*_AGENT*` variables, except the SSH and GPG agent ones) from the environment it gives `twg`, so `twg` prints plain JSON for it.

## Settings

| Setting                   | Default               |                                              |
| ------------------------- | --------------------- | -------------------------------------------- |
| `hmctsJira.twgPath`       | `twg`                 | Path to the `twg` command.                   |
| `hmctsJira.site`          | `hmcts.atlassian.net` | Jira site used for links.                    |
| `hmctsJira.boards`        | `[]`                  | Boards in the sidebar, by id or exact name.  |
| `hmctsJira.pollSeconds`   | `45`                  | How often a visible board looks for changes. |
| `hmctsJira.claudeCommand` | `hai`                 | Command that **Start with Claude** runs.     |

## How a board is built

| What                       | twg command                                                                                      |
| -------------------------- | ------------------------------------------------------------------------------------------------ |
| Columns, WIP, points field | `jira board scope query --id N` (`data.columnConfig.columns[]`, `data.estimation.field.fieldId`) |
| Status names               | `jira workitem statuses query --id S --id S ...`                                                 |
| Board filter               | `jira filter get <data.filter.id>` (`data.jql`) plus `data.subQuery.query`                       |
| Sprints                    | `jira board sprints query --id N --state active\|future`                                         |
| Quick filters              | `jira board quick-filter query --board-id N` (each has a `jql`)                                  |
| Cards                      | `jira workitem query --jql ... --fields ...` (sprint boards add `sprint = ID`)                   |
| Transitions                | `jira workitem transition --id KEY` (read only) then `--transition-id ID [--field k=v]`          |

Transitions name their target status (`toName`) but not its id, so a drop is matched to a column by status name.

## Build and test

```sh
npm run build -w extensions/jira
npm test -w extensions/jira
npm run package -w extensions/jira
```

Webview and `twg` code is split: `src/core` is pure logic with unit tests (no `vscode` import), `src/adapters` is the VS Code and process glue, and `src/webview` is the browser code for the three panels. Webviews send typed, validated messages; they never run `twg`.
