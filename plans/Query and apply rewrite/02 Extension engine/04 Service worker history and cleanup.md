---
state: implemented
needs:
  - pure-apply-compiler-and-step-interpreter
touches:
  - src/extension/history.ts
  - src/extension/commands.ts
  - src/extension/queue.ts
  - src/extension/service-worker.ts
  - src/extension/background.ts
  - src/extension/progress.ts
  - src/extension/progress-store.ts
  - src/extension/view.ts
  - src/extension/status-dom.ts
  - src/extension/status.ts
  - src/extension/empty.ts
  - src/extension/options.ts
  - src/extension/settings.ts
  - public/manifest.json
  - public/status.html
  - public/status.css
  - public/empty.html
  - public/options.html
  - tests/unit/extension/history.test.ts
  - tests/unit/extension/commands.test.ts
  - tests/unit/extension/service-worker.test.ts
  - tests/unit/extension/manifest.test.ts
  - tests/unit/extension/progress.test.ts
  - tests/unit/extension/progress-store.test.ts
  - tests/unit/extension/view.test.ts
  - tests/unit/extension/status-dom.test.ts
  - tests/unit/extension/status-page.test.ts
  - tests/unit/extension/settings.test.ts
observed-commit: 80d95ee
---

# Service worker history and cleanup

## Observed state

`src/extension/commands.ts`, `service-worker.ts`, `background.ts`, and `public/manifest.json` dispatch `set`/`get`/`status` through a per-group queue, manage legacy `status.html`/`empty.html`/`options.html` pages with `chrome.storage.session` progress recovery, and lack a command-history log or console message bridge.

## Desired state

- `src/extension/history.ts` defines pure immutable `HistoryEntry` records (`id`, `at`, `durationMs`, `source: "native-host" | "console"`, `request`, `responsePreview`, and `summary` carrying resolved page titles, URLs, group titles, and `before → after` transitions for `apply` changes), plus pure `appendHistory` (capped at `MAX_HISTORY_ENTRIES = 200`, bounding oversized `query` payloads) and `summarizeExecution`.
- `handleRequest` in `src/extension/commands.ts` dispatches `query` and `apply` under `REQUEST_DEADLINE_MS` with cooperative `AbortSignal` cancellation, returns both the wire `Response` and the human `ExecutionSummary`, and never throws.
- `service-worker.ts` serializes every `query` and `apply` (from both the native-messaging port and `chrome.runtime.onMessage` console requests) through a single bounded FIFO queue (`MAX_WAITING`), appends each completed entry to `chrome.storage.local` (`history` key), handles `clear-history` console messages, and opens or focuses `console.html` solely when a human clicks the extension toolbar icon (`chrome.action.onClicked` in `background.ts`).
- `public/manifest.json` drops `options_ui`, retains `storage` solely for command history, declares `action` (toolbar button opening `console.html`), and all legacy `progress*`, `view.ts`, `status-dom.ts`, `status.ts`, `empty.ts`, `options.ts`, `settings.ts`, and `public/{status.html,status.css,empty.html,options.html}` files and tests are deleted.

### Check

- `tests/unit/extension/history.test.ts` verifies ring-buffer capping at `200`, oversized `query` payload truncation, `apply` tab title/URL/`before → after` diff enrichment, and zero mutation of input arrays.
- `tests/unit/extension/commands.test.ts` and `tests/unit/extension/service-worker.test.ts` verify strict FIFO serialization across interleaved native-host and console requests, history persistence on both success and failure, `MAX_WAITING` overflow, and `REQUEST_DEADLINE_MS` cancellation.
- `tests/unit/extension/manifest.test.ts` verifies `action` is declared, `options_ui` is absent, permissions match the minimal set, and the pinned extension ID is unchanged.

## Transition

1. Implement pure `src/extension/history.ts` and unit tests in `tests/unit/extension/history.test.ts`.
2. Rewrite `src/extension/commands.ts`, simplify `src/extension/queue.ts` to a single FIFO queue, and update `src/extension/service-worker.ts` and `src/extension/background.ts` for history persistence, `chrome.runtime.onMessage` console bridge, and `chrome.action.onClicked` tab opener/focuser.
3. Delete retired extension UI/state modules (`progress.ts`, `progress-store.ts`, `view.ts`, `status-dom.ts`, `status.ts`, `empty.ts`, `options.ts`, `settings.ts`), static assets (`public/{status.html,status.css,empty.html,options.html}`), and their tests.
4. Update `public/manifest.json` and rewrite `commands.test.ts`, `service-worker.test.ts`, and `manifest.test.ts`.
