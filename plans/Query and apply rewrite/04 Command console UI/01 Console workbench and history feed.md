---
state: implemented
needs:
  - service-worker-history-and-cleanup
touches:
  - package.json
  - package-lock.json
  - tsconfig.json
  - src/console/tsconfig.json
  - src/console/main.tsx
  - src/console/editor.tsx
  - src/console/feed.tsx
  - src/console/model.ts
  - src/console/console.css
  - src/console/css.d.ts
  - public/console.html
  - scripts/build.ts
  - tests/unit/extension/build.test.ts
  - tests/unit/extension/never-focus.test.ts
observed-commit: 80d95ee
---

# Console workbench and history feed

## Observed state

`scripts/build.ts` still expects retired `empty`/`status`/`options` page entry points, `package.json` holds no UI packages, and no `console.html` or `src/console/` workbench exists.

## Desired state

- `package.json` (`devDependencies`) and `package-lock.json` pin `preact`, `bulma`, `codemirror` (`basicSetup`), `@codemirror/lang-json`, `@codemirror/lint`, `@codemirror/theme-one-dark`, `pretty-ms`, and `shell-quote`, and `scripts/build.ts` bundles `service-worker.js` (zero UI deps), `console.js`, and `console.css` (Bulma v1 + minimal CodeMirror height override) plus copies `manifest.json` and `console.html`.
- `src/console/tsconfig.json` type-checks `src/console/` with `jsx: "react-jsx"` and `jsxImportSource: "preact"`, and `package.json`'s `typecheck` script includes `tsc -p src/console/tsconfig.json`.
- `console.html` subscribes to `chrome.storage.local` (`history` key) via `chrome.storage.onChanged`, renders live entries with plain-English summaries, caller/reason badges, resolved tab titles/URLs/`before → after` diffs, collapsible raw JSON, filter tabs (`Mutations`, `Failures & Skips`, `All`, `Queries`), text search, and empty/loading/error states styled with Bulma v1's automatic light/dark mode (`prefers-color-scheme`).
- The CodeMirror 6 JSON editor uses `basicSetup` with `@codemirror/theme-one-dark` matching `prefers-color-scheme: dark`, inline JSON parse errors plus live `validateRequest` protocol `2` lint diagnostics, and `Cmd/Ctrl+Enter` execution via `chrome.runtime.sendMessage`.

### Check

- `npm run typecheck` passes across all six `tsconfig` projects, and `tests/unit/extension/never-focus.test.ts` pins `CHROME_EDGES` to `src/extension/background.ts` and `src/console/main.tsx` only.
- `tests/unit/extension/build.test.ts` confirms `dist/extension/` contains strictly `manifest.json`, `service-worker.js`, `console.html`, `console.css`, and `console.js`, and confirms `service-worker.js` contains zero references to `preact` or `@codemirror`.

## Transition

1. Install `preact` and CodeMirror 6 JSON packages into `package.json` `devDependencies` (regenerating `package-lock.json`) and add `src/console/tsconfig.json` plus `package.json`'s `typecheck` entry.
2. Update `scripts/build.ts` to emit `service-worker.js`, `console.js`, `manifest.json`, `console.html`, and `console.css`, and update `tests/unit/extension/build.test.ts` and `never-focus.test.ts`.
3. Implement pure console state/filter helpers in `src/console/model.ts`, the CodeMirror 6 JSON + `validateRequest` editor component in `src/console/editor.tsx`, the live activity feed in `src/console/feed.tsx`, and the Preact entry shell in `src/console/main.tsx` with `public/console.html` and `public/console.css`.
