---
state: implemented
needs:
  - console-workbench-and-history-feed
  - live-tree-inspector-and-replay
---

# Command console UI

Owns the toolbar-opened human command console (`console.html`, `console.css`, `src/console/`), bundled with `preact` and CodeMirror 6 JSON packages via `esbuild` and strictly isolated from `src/protocol/` and `service-worker.js`.

## Desired state

- Clicking the extension toolbar icon opens or focuses `console.html` with a two-pane workbench: a live filterable agent/console activity feed alongside a syntax-highlighted JSON command editor and a live `{ Window → Group → Tab }` tree inspector.
- Every history item leads with a plain-English human summary (caller, reason, status, counts, duration, relative timestamp, resolved page titles, clickable URLs, group names, and `before → after` diffs) with raw request/response JSON expandable on demand.
- Operators can filter (`Mutations`, `Failures & Skips`, `All`, `Queries`), search, export JSONL, clear history, one-click Re-run, Dry-run, Edit copy, Reopen closed URLs, Copy JSON, Copy CLI, and click any node in the live tree to seed a `query` or `apply` snippet.
- UI dependencies (`preact` and CodeMirror 6 JSON packages) are pinned in `package.json` `devDependencies`, bundled exclusively into `dist/extension/console.js` with zero `eval` and zero remote CDN requests, and clean across empty, loading, error, 200-entry history, and light/dark appearance states.

### Check

- `tsc -p src/console/tsconfig.json` passes with Preact automatic JSX types while `src/protocol/tsconfig.json` and `src/extension/tsconfig.json` remain free of UI-library imports.
- `tests/unit/console/*.test.ts` verifies pure console view-models (filtering, search, CLI snippet rendering, dry-run transform, JSONL export, and tree-node snippet builders), and `tests/unit/extension/build.test.ts` verifies the extension bundle contains `manifest.json`, `service-worker.js`, `console.html`, `console.css`, and `console.js`.

## Scope boundaries

### Non-Goals

- Capturing or mutating Chrome tabs directly from `console.html`; every command routes through `chrome.runtime.sendMessage` to the service worker's serialized queue so history and `never-focus` invariants stay uniform.
- Host-side disk `history.jsonl` logging or a local HTTP UI server (outside the extension).

## Leaf split

- `01 Console workbench and history feed.md`: add `preact` and CodeMirror 6 `devDependencies`, `src/console/tsconfig.json`, `esbuild` console bundle, `console.html`/`console.css`, live `chrome.storage.onChanged` activity feed, filters, search, and JSON editor with live `validateRequest` lint diagnostics.
- `02 Live tree inspector and replay.md`: wire Re-run, Dry-run, Edit copy, Reopen closed URLs, Copy JSON/CLI, starter templates, JSONL export, and the live `{ Window → Group → Tab }` inspector tab with pure view-model unit tests.
