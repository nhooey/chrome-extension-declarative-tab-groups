---
state: implemented
needs:
  - narrowed-tab-strip-and-fake-chrome
  - pure-query-engine-and-browser-observer
  - pure-apply-compiler-and-step-interpreter
  - service-worker-history-and-cleanup
---

# Extension engine

Owns the Chrome/Brave Manifest V3 extension core and service worker: narrowed `TabStrip`, minimal browser observation, pure `query` and `apply` compilation, drift-safe step execution, pure command-history folding, single-queue serialization, and retirement of legacy in-group UI modules.

## Desired state

- All decision logic (`state.ts`, `query.ts`, `compile-apply.ts`, `steps.ts`, `history.ts`, `connection.ts`, `browser.ts`) is pure synchronous TypeScript over `readonly` values with `Result` errors, zero UI-library dependencies, and zero `chrome.*` imports.
- `narrowTabStrip` exposes only non-focusing, non-activating Chrome operations (`tabs.update` excludes `active` and `highlighted`; `windows.update` and `tabs.highlight` do not exist).
- The service worker serializes every `query` and `apply` (from both the native-messaging port and the command console via `chrome.runtime.onMessage`) through a single FIFO queue, persists a capped human-enriched command-history ring buffer to `chrome.storage.local`, opens/reuses `console.html` solely on `chrome.action.onClicked`, and contains zero legacy status/empty/options page code.

### Check

- `tsc -p src/extension/tsconfig.json` compiles cleanly with zero Node types, zero UI-library imports, and zero `chrome` global references outside `src/extension/background.ts`.
- `node --test 'tests/unit/extension/*.test.ts'` passes all unit, property, `never-focus`, history, manifest, and build tests.

## Scope boundaries

### Non-Goals

- Native host socket transport and CLI argument parsing (owned by `host-and-cli-goal`).
- Console page rendering, CodeMirror editor, and Preact components (owned by `command-console-ui-goal`).
- External process-memory inspection and discard heuristics (owned by callers outside the extension).

## Leaf split

- `01 Narrowed tab strip and fake chrome.md`: expand `ChromeTab` and `TabStrip` with read fields plus `tabs.discard`/`tabs.ungroup`/`tabs.update` (non-activating) and update `never-focus.test.ts` and `fake-chrome.ts`.
- `02 Pure query engine and browser observer.md`: implement immutable `BrowserState`, `observeBrowser`, and pure `evaluateQuery` (`where`, `pruneEmpty`, `depth`, `fields`).
- `03 Pure apply compiler and step interpreter.md`: replace `plan.ts`/`run-plan.ts` with pure `compileApply` (`require`, `when`, `abort`/`skip`, `patch`/`replace`, form safety, discard-last ordering) and thin `runSteps`.
- `04 Service worker history and cleanup.md`: add pure `history.ts` ring buffer and human diff builder, wire single-queue native + console dispatch and `chrome.action.onClicked`, and retire legacy status/empty/options pages and progress/settings modules.
