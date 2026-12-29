---
state: implemented
needs:
  - console-workbench-and-history-feed
touches:
  - src/console/tree.tsx
  - src/console/actions.ts
  - src/console/model.ts
  - src/console/feed.tsx
  - src/console/main.tsx
  - tests/unit/console/model.test.ts
  - tests/unit/console/actions.test.ts
observed-commit: 80d95ee
---

# Live tree inspector and replay

## Observed state

The command console displays history and executes hand-written JSON but lacks one-click replay, safe dry-run conversion, closed-tab recovery, CLI snippet copying, JSONL export, and a live browser-tree inspector.

## Desired state

- Every history entry provides one-click **Re-run** (re-issues saved request and saves the new run), **Dry-run** (for `apply` entries, runs a copy with `dryRun: true`), **Edit copy** (loads formatted JSON into the CodeMirror editor), **Copy JSON**, **Copy CLI** (`declarative-tab-groups query|apply ...`), and clickable **Reopen** links for every closed tab recorded in an `apply` diff.
- The workbench includes starter templates (`Full tree`, `Idle non-discarded tabs`, `Dry-run discard`, `Meta status`), history **Export JSONL** download, and **Clear history** confirmation.
- A **Live Tree** tab issues `query` (`depth: "tabs"`) and renders `{ Window → Group → Tab }` with `discarded`, `frozen`, `active`, `audible`, `pinned`, and human idle-age badges, where clicking any window, group, or tab inserts a ready-to-edit `query` or `apply` snippet into the editor.
- All pure transformations (`toDryRun`, `toCliCommand`, `toJsonl`, `filterEntries`, `snippetForNode`) live in `src/console/model.ts` and `src/console/actions.ts` as pure functions tested under `node --test`.

### Check

- `node --test 'tests/unit/console/*.test.ts'` passes for all replay/dry-run/CLI-quoting/JSONL/filtering/tree-snippet transformations, including control-character-safe shell escaping and edge cases (empty history, aborted entries, ungrouped tabs).
- `tsc -p src/console/tsconfig.json` and `npm run build` succeed with zero warnings.

## Transition

1. Implement pure replay, dry-run rewrite, CLI command formatting, JSONL serialization, and tree-node snippet builders in `src/console/actions.ts` and `src/console/model.ts`.
2. Add the Live Tree Inspector component in `src/console/tree.tsx` and wire action buttons, templates, export, and clear controls into `src/console/feed.tsx` and `src/console/main.tsx`.
3. Add comprehensive pure unit tests in `tests/unit/console/model.test.ts` and `tests/unit/console/actions.test.ts`.
