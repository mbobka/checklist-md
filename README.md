# CHECKLIST.md

A JetBrains IDE plugin that keeps the project's task list in a `CHECKLIST.md` file and lets you work through it from
a tool window on the right, without opening the file. Works in Rider, IntelliJ IDEA and any other IDE on IntelliJ
Platform 2026.2 or newer: it depends only on `com.intellij.modules.platform`.

Install: **Settings | Plugins | Marketplace**, search for **CHECKLIST.md**.

![The file and the tool window side by side](docs/screenshots/1-overview.png)

| Done / Undo on hover | Completed items shown, an item renamed in place |
|---|---|
| ![Done button on hover](docs/screenshots/2-hover-done.png) | ![Completed items and in-place rename](docs/screenshots/3-completed-and-rename.png) |

## What it reads

```markdown
# Release            ← every heading becomes a card with a progress bar and a done/total counter
- [x] Build
- [ ] Run `tests`    ← `- [ ]` / `* [x]` / `1. [ ]` lines become items
  - [ ] Nested       ← nesting follows indentation
## Docs              ← deeper headings become subheadings inside the card
Plain text, plain bullets and fenced code blocks are left alone and kept in the file.
```

Inline `**bold**`, `*italic*`, `~~strike~~` and `` `code` `` are shown styled; link labels are underlined. Click an HTTP or HTTPS link to open it in the browser.

## Using it

| Action | How |
|---|---|
| Mark an item or empty section done / not done | hover a row and click **Done** / **Undo**, or press Space |
| Rename an item or a section | double click, F2 — edited in place: Enter or a click elsewhere saves, Esc cancels |
| Add an item after the selected item or into the selected section; a section at the end when nothing is selected | the field at the bottom, Enter (click the empty space below the cards to select nothing; a new section is not selected, so several can be typed in a row) |
| Add an item right after the selected one / nested in it / into the selected section | context menu, Insert / Alt+Insert |
| Add a section after the current card | context menu or ⋮ menu, **Add New Section** |
| Remove an item (with nested items) or a section (with everything under it) | context menu, trash button in the header, Delete |
| Move an item anywhere | drag it: onto the upper or lower half of another item, or onto the lower half of a heading (first in that section); dropped right below an item with nested items, it becomes the first of them |
| Split an item off into a section of its own | drag it onto the upper half of a heading (or the gap above a card), or below the last card: it becomes a heading there, at that level, and its nested items the section's items |
| Move a section with everything under it | drag its heading onto the upper half of another heading (before that section, at its level) or below the last card |
| Merge a section into another | drag its heading onto that section (its items or the lower half of its heading): the heading becomes the last item there, its items nest under it, its subsections follow to the end of that section |
| Move among siblings | context menu, Alt+↑ / Alt+↓ |
| Nest an item in the item above / take it out after its parent | context menu, Tab / Shift+Tab |
| Remove completed items and completed empty sections | context menu on a heading (that section), ⋮ menu (the whole checklist) |
| Jump to the line in the editor | context menu, F4 |
| Show / fold a card's completed items | click **✓ N completed** at the bottom of the card |
| Collapse / expand a card (empty sections have no chevron) | click the chevron, Left / Right |
| Hide completed items entirely | eye button in the header |
| Expand / collapse all cards, open the file, reload, settings | ⋮ menu in the header |

Completed items (an item counts as completed when it and everything nested in it is checked) are folded into one
row per card; shown, they are greyed out and struck through. Long items wrap to the width of the tool window. When
the file starts with its only top-level heading (a title such as `# Checklist`), that heading gets no card of its
own: its items and subheadings are shown directly. The header shows the overall `3 / 7` count, the thin line under
it the overall progress.

An empty section counts as one task. Marking it done writes `[x]` before its heading text (for example `## [x] Review`). Adding its first item reopens it and progress follows its items.

Every change is one undoable command in the file's editor and is saved to disk immediately. The panel follows the
file: edits in the editor, `git checkout` or other tools show up right away. If the file does not exist, the panel
offers to create it.

The path can be changed in **Settings | Tools | CHECKLIST.md** (relative to the project directory, or absolute).

## Building

The whole build runs in Docker (BuildKit); nothing else is needed locally.

```powershell
./build.ps1                                          # tests + plugin zip + structure check
./build.ps1 -Tasks 'check buildPlugin verifyPlugin'  # plus Plugin Verifier against IDEA 2026.2
./build.ps1 -Context my-remote-docker                # build on another Docker context
```

The plugin lands in `out/distributions/checklist-md-<version>.zip`, test and verifier reports in `out/reports/`.
The first build downloads IntelliJ IDEA 2026.2.6 (~1.6 GB) into a BuildKit cache; later builds take about a minute.

To try a build: **Settings | Plugins | ⚙ | Install Plugin from Disk…** → the zip.

Publishing an update to JetBrains Marketplace (the first version is uploaded by hand on the site):

```powershell
$env:PUBLISH_TOKEN = '<token from Marketplace: profile → My Tokens>'
./build.ps1 -Tasks 'check buildPlugin publishPlugin' -NoCache
```

The token reaches the build as a BuildKit secret and is not stored in any image layer.

## Layout

- `model/` — Markdown parsing and text edits, plain Kotlin with unit tests.
- `ChecklistService` — follows the file's document and VFS events, applies edits as write commands.
- `ui/RowModel` — turns the parsed checklist into cards of rows (folding, collapsing), plain logic with unit tests.
- `ui/ChecklistView` — the painted list: cards, wrapping text, hover button, in-place editing, keyboard.
- `ui/ChecklistPanel` — the tool window: wires the view, the input at the bottom and the actions to the service.
- `ChecklistSettings` — per-project file path and the settings page.

## License

[MIT](LICENSE) © Vladimir Ivchenkov
