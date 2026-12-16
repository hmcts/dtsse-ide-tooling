# HMCTS Boards

VS Code extension for working boards, backlogs and tickets without leaving the editor. It needs the HMCTS command-line tool for the ticket site installed and signed in; see DEVELOPING.md in the repository. The extension never holds a token; it runs the tool for each request.

- **Sidebar** (activity bar): **My work** (assigned to you and not done), **Boards** (the boards in `hmctsBoards.boards`; each scrum board lists its active and future sprints and its Backlog) and **Recent** tickets. **Add Board...** searches by project key or board name and stars the board you pick.
- **Board**: sprint selector with goal and days left, text filter, epic, type and assignee dropdown filters, the board's quick filters, swimlanes (none, epic, assignee), columns from the board configuration with counts and WIP limits. Click selects a card, Ctrl/Cmd-click adds or removes one, Shift-click selects the range in the card's column cell (within its swimlane), and Esc clears the selection. Drag a card, or the selected cards together, to another column to transition them. Where the transition needs a field (such as a resolution), a form asks for it and an optional comment. The card moves at once and shows a spinner; if the update is refused, it goes back and an error appears. A column that no transition reaches refuses the drop. Cards cannot be re-ranked. While the board is visible it polls for tickets changed in the last two minutes and updates only those cards.
- **Ticket** (double-click a card, click a tree item, or **Open Ticket...**): edit the summary inline, change status, edit the description (shown from the ticket's document format, edited as markdown), assignee (me, unassign, search), priority, story points, labels and sprint, see links and subtasks, add comments and read the history. **Open in Browser** opens the ticket on the signed-in site (or `hmctsBoards.site`, if set).
- **Backlog**: sprint sections and the backlog. Drag a row into a sprint or back to the backlog.
- **Right-click a card or backlog row**: open the ticket or the site, copy the key, link or "KEY summary", **Move to...** (the ticket's transitions; from a board it runs as a drop, so required fields use the board's form, elsewhere they are asked in quick inputs), assign to me, unassign, assign to a searched user, set points, set priority and add a comment. The card updates in the open board and backlog afterwards. **Create Branch** makes `feat/KEY-slug` from the remote default branch (`origin/HEAD`, else `origin/master` or `origin/main`) in the repository of the active editor's file, or one you pick. **Start Work** assigns you, moves the ticket to its first In Progress status and creates the branch. **Start with Claude** opens a terminal running `hai` with the ticket as the prompt, in that repository.

## Install

Download `hmcts-boards.vsix` from the CI run's artifacts, then run **Extensions: Install from VSIX...**, or `code --install-extension hmcts-boards.vsix`.

## Signing in

If you are not signed in the sidebar offers **Sign In**, which opens a terminal that signs you in; the view refreshes once the login succeeds.

## Settings

| Setting                     | Default |                                                          |
| --------------------------- | ------- | -------------------------------------------------------- |
| `hmctsBoards.cliPath`       | (empty) | Path to the command-line tool; empty uses the default.   |
| `hmctsBoards.site`          | (empty) | Site host name for links; empty uses the signed-in site. |
| `hmctsBoards.boards`        | `[]`    | Boards in the sidebar, by id or exact name.              |
| `hmctsBoards.pollSeconds`   | `45`    | How often a visible board looks for changes.             |
| `hmctsBoards.claudeCommand` | `hai`   | Command that **Start with Claude** runs.                 |
