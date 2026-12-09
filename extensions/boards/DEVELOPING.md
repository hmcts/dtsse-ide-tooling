# Developing HMCTS Boards

Developer notes, not shipped in the extension.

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

The `hmctsBoards.cliPath` setting overrides the executable; when empty the extension runs `twg` (`CLI_EXECUTABLE` in `src/core/twgClient.ts`).

The client always passes `--output json --output-summary none` so twg prints plain JSON.

## Build and test

```sh
npm run build -w extensions/boards
npm test -w extensions/boards
npm run package -w extensions/boards
```

Webview and `twg` code is split: `src/core` is pure logic with unit tests (no `vscode` import), `src/adapters` is the VS Code and process glue, and `src/webview` is the browser code for the three panels. Webviews send typed, validated messages; they never run `twg`.
