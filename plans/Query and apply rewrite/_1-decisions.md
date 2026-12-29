# Decisions — Query and apply rewrite

## Reuse and dependency verification

| Sub-capability                                                                    | Tier | Pinned library / tool                                                                                                                                                                                                              | Verified public API entry point                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| --------------------------------------------------------------------------------- | ---- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| JsonLogic 1.x AST parsing and evaluation                                          | 5    | Bespoke `src/protocol/json-logic.ts` (zero deps)                                                                                                                                                                                   | `parseRule`, `evalRule` (strict `Result<Rule, Failure>` validation, `Object.hasOwn` `var` lookup, no `eval`)                                                                                                                                                                                                                                                                                                                                                                      |
| Browser window, group, tab, discard, form-check, action, and history storage APIs | 1    | Chrome Extensions Manifest V3 (`@types/chrome` `^0.3.7`)                                                                                                                                                                           | `chrome.windows.getAll`, `chrome.windows.getLastFocused`, `chrome.windows.create`, `chrome.tabGroups.query`, `chrome.tabGroups.update`, `chrome.tabs.get`, `chrome.tabs.create`, `chrome.tabs.update`, `chrome.tabs.move`, `chrome.tabs.group`, `chrome.tabs.ungroup`, `chrome.tabs.discard`, `chrome.tabs.remove`, `chrome.scripting.executeScript`, `chrome.extension.isAllowedFileSchemeAccess`, `chrome.action.onClicked`, `chrome.runtime.onMessage`, `chrome.storage.local` |
| Native-messaging framing, Unix socket claiming, and request routing               | 2    | Existing `src/host/` modules                                                                                                                                                                                                       | `encodeFrame`, `decodeFrames`, `splitLines`, `route`, `claimSocket`, `run`                                                                                                                                                                                                                                                                                                                                                                                                        |
| Console UI component rendering                                                    | 4    | `preact` `^11.3.0` (`devDependencies`, bundled into `console.js` only)                                                                                                                                                             | `render` from `preact`; `useState`, `useEffect`, `useMemo`, `useRef` from `preact/hooks`; automatic JSX transform via `esbuild`                                                                                                                                                                                                                                                                                                                                                   |
| Console JSON editor, syntax highlighting, folding, and inline lint diagnostics    | 4    | `@codemirror/state` `^6.x`, `@codemirror/view` `^6.x`, `@codemirror/lang-json` `^6.x`, `@codemirror/lint` `^6.x`, `@codemirror/language` `^6.x`, `@codemirror/commands` `^6.x` (`devDependencies`, bundled into `console.js` only) | `EditorState.create`, `EditorView`, `EditorView.updateListener`, `keymap`, `lineNumbers`, `json`, `jsonParseLinter`, `linter`, `lintGutter`, `syntaxHighlighting`, `defaultHighlightStyle`, `foldGutter`, `bracketMatching`, `defaultKeymap`, `history`, `historyKeymap` (zero `eval`; styles via Constructable Stylesheets / `style-mod`, MV3 CSP clean)                                                                                                                         |
| Extension and Node CLI bundling                                                   | 4    | Pinned `esbuild` `^0.28.2`                                                                                                                                                                                                         | `build` in `scripts/build.ts`                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| Formatting, typechecking, and Nix package checks                                  | 2    | Existing `dev/flake-module.nix` (`nix-dev-modules`, `treefmt-nix`)                                                                                                                                                                 | `nix fmt`, `nix flake check`, `npm run typecheck`, `npm test`                                                                                                                                                                                                                                                                                                                                                                                                                     |

## Protocol verbs: `query` and `apply` (protocol `2`)

- **Decision:** Bump `PROTOCOL_VERSION` to `2` with exactly two protocol commands: `query` (including `depth: "meta"` for liveness and version info) and `apply`.
- **Drivers:** `query` signals filtering, depth truncation, and field projection with zero persistence connotation, while `apply` unifies `patch`, `replace`, `dryRun`, preconditions, and tab discarding under one contract.

### Alternatives Considered

- **`snapshot` / `apply`:** Rejected because `snapshot` implies writing or persisting a restorable artifact on disk rather than performing an ephemeral read.
- **`read` / `apply` or `get-state` / `apply-state`:** Rejected because `read` and `get-state` imply whole-object retrieval rather than filtered/projected querying, and `apply-state` clashes with partial `patch` mutations.
- **Separate `plan` verb with stored plan tokens:** Rejected because `query` completes in milliseconds over a local Unix socket and `apply` with `dryRun: true` validates live preconditions and form safety without introducing stateful token expiry in the service worker.
- **Keep `status` as a third protocol verb:** Rejected because `query` with `depth: "meta"` returns `{ capturedAt, extension, browser }` with zero window/tab Chrome calls, keeping the wire protocol strictly two verbs while the CLI retains `status` as one-word sugar.

## Optional `meta: { caller, reason }` provenance on protocol `2` requests

- **Decision:** Allow an optional `meta` object (`{ caller?: string; reason?: string }`, bounded strings without control characters) on both `query` and `apply` requests, and expose `--caller` and `--reason` CLI flags.
- **Drivers:** When agents, resource monitors, or `review-queue` mutate tabs silently in the background, a human inspecting the console feed needs to see _who_ acted and _why_ at a glance rather than reverse-engineering raw JSON payloads.

### Alternatives Considered

- **Infer caller from Unix socket peer or omit provenance:** Rejected because every CLI invocation arrives over the same user-owned Unix socket with no meaningful process description once the client exits.

## Zero-dependency strict JsonLogic evaluator

- **Decision:** Implement a pure, table-driven JsonLogic 1.x parser and evaluator in `src/protocol/json-logic.ts` supporting `var`, `missing`, `missing_some`, `and`, `or`, `!`, `!!`, `if`, `===`, `!==`, `<`, `<=`, `>`, `>=`, `+`, `-`, `*`, `/`, `%`, `min`, `max`, `in`, `cat`, `substr`, `all`, `some`, and `none`.
- **Drivers:** Provides a cross-language standard for external callers (including Rust, Python, and Go tools), supports native relative and absolute math (`now - tab.lastAccessed >= 1800000`), validates rules upfront into `Result<Rule, Failure>` at the protocol boundary, prevents prototype traversal via `Object.hasOwn`, and keeps `src/protocol/` and `service-worker.js` zero-dependency and MV3-CSP-safe.

### Alternatives Considered

- **`json-logic-engine` (Tier 4):** Checked via live web research and rejected because its compiler pipeline (`compiler.js`) relies on `eval`, which Manifest V3 Content Security Policy strictly forbids, and its API is class-based.
- **`json-logic-js` `^2.0.0` (Tier 4):** Checked via live web research (verified no `eval` and `method` removed in `2.0.0`), but rejected because it does not perform upfront structural validation into `Result` errors, permits loose JS equality (`==`), ships as CommonJS/UMD requiring `@types/json-logic-js`, and would add a runtime dependency to `src/protocol/` while still requiring a bespoke structural validator.
- **MongoDB-style `$lte`/`$gte` operator objects:** Rejected because it is a convention rather than a formal cross-language spec and requires synthetic computed fields (`idleMs`) or custom `$ref` pointers for relative arithmetic.
- **CEL (Common Expression Language):** Rejected because it is string-based rather than pure JSON and has no lightweight zero-dependency MV3 TypeScript runtime.

## Replace in-group status/options pages with a toolbar-opened command console

- **Decision:** Retire `status.html`, `status.css`, `empty.html`, `options.html`, `options_ui`, `progress.ts`, `progress-store.ts`, `view.ts`, `status-dom.ts`, `settings.ts`, and `tabs.update({ active: true })`; replace them with a single toolbar-opened extension console tab (`console.html` + `console.css` + `console.js`, bundled with `preact` and CodeMirror 6 via `esbuild`) backed by a pure capped command-history ring buffer in `chrome.storage.local`.
- **Drivers:** Gives humans zero-friction live observability, human-readable per-tab diffs (real titles, clickable URLs, group names), one-click recovery of closed tabs, and Re-run / Dry-run / Edit copy inside Chrome and Brave without polluting user tab groups, without stealing focus on agent requests, and without running a local HTTP server.

### Alternatives Considered

- **CLI-served local web UI (`declarative-tab-groups ui` on `127.0.0.1`) + host `history.jsonl`:** Rejected as the primary UI because checking what an agent just did would require switching to a terminal to launch a server and would introduce a localhost HTTP surface (CORS/DNS-rebinding/CSRF considerations); optional host-side JSONL logging remains easy to add later without changing the extension.
- **Dynamic CDN imports (`esm.sh`) inside `console.html`:** Rejected because Manifest V3 strictly enforces `script-src 'self'` (blocking remote scripts at install and runtime) and offline Nix builds require pinned lockfile dependencies bundled by `esbuild`.
- **`chrome.sidePanel` instead of `chrome.action.onClicked` tab:** Rejected after live research confirmed Brave Sidebar conflicts, focus-stealing glitches, and disappearing-panel bugs with `chrome.sidePanel`; a dedicated `console.html` tab works identically across Chrome and Brave and provides full width for side-by-side feed and JSON editor panes.
- **Keep `empty.html` for empty groups:** Rejected because Chrome natively deletes a tab group when its last tab closes; matching Chrome's native invariant avoids synthetic placeholder tabs leaking into `query` trees.

## Single serialized queue for `query` and `apply`

- **Decision:** Route every `query` and `apply` request (from both the native-messaging port and the command console via `chrome.runtime.onMessage`) through a single FIFO queue in the service worker (bounded by `MAX_WAITING`).
- **Drivers:** Guarantees strict read-your-writes consistency when a client pipelines `apply` followed by `query` on a socket connection, serializes console replays with concurrent agent requests, and prevents interleaved mutations across windows and groups.

### Alternatives Considered

- **Per-group queue (legacy model):** Rejected because `apply` can span multiple windows, multiple groups, and ungrouped tabs in a single request.
- **Concurrent `query` outside the `apply` lock:** Rejected because a `query` sent immediately after an `apply` could observe half-applied intermediate Chrome state.

## Drop legacy `get` and `set` CLI subcommands

- **Decision:** Remove `get` and `set` from the CLI, replace them with `query` and `apply`, keep `status` as a thin alias for `query --depth meta`, and migrate `review-queue` onto `query` and `apply`.
- **Drivers:** Avoids maintaining two parallel mental models and keeps CLI documentation, help texts, and tests aligned with protocol `2`.

### Alternatives Considered

- **Keep `set` as a CLI wrapper over `apply`:** Rejected in favor of a clean break with no legacy `get`/`set` surface.

## RFC 7396 `patch` vs. `replace` and discard-last execution

- **Decision:** Support `mode: "patch"` (omitted fields untouched, `null` clears clearable fields) and `mode: "replace"` (omitted mutable fields reset to defaults) on `apply`, and always execute `discard-tab` steps last after all creates, updates, moves, grouping, closes, and optional `wait-for-load`.
- **Drivers:** `patch` makes targeted sweeps (such as discarding idle tabs or ungrouping via `groupId: null`) concise and safe against unintended resets; `replace` subsumes exact-set group reconciliation (`review-queue`); ordering `discard-tab` last prevents Chromium's post-discard `tab.id` reassignment from invalidating subsequent steps.

### Alternatives Considered

- **Execute changes strictly in caller array order:** Rejected because discarding a tab before moving or grouping it would either fail or reference a stale `tab.id`.
