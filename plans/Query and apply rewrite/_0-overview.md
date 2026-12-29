---
state: approved
needs:
  - protocol-and-json-logic-goal
  - extension-engine-goal
  - host-and-cli-goal
  - command-console-ui-goal
  - verification-goal
---

# Query and apply rewrite

Replace the single-group `get`/`set`/`status` protocol with a purely functional browser-tree engine exposing two protocol verbs: `query` and `apply` (protocol `2`), paired with a toolbar-opened human command console.
External callers such as resource monitors and agents inspect `{ Window → Tab Group | Tab }` state with depth, field projection, and JsonLogic filtering, submit idempotent `patch` or `replace` changes with upfront precondition guarantees and tab discarding, and leave a live, human-readable audit and replay log inside Chrome and Brave.

| Before                                                                                                   | After                                                                                                                                                                                           |
| -------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Three single-group verbs (`get`, `set`, `status`) returning only `{ url, title }`                        | Two general tree verbs (`query`, `apply`) on protocol `2` with full browser-tree metadata, browser/extension version, and optional `meta: { caller, reason }` provenance                        |
| No tab discarding, no field/depth projection, no cross-tab preconditions                                 | `discarded: true` mutation, `depth`/`fields`/`where` projection, and JsonLogic `require`/`when` with `abort` or `skip`                                                                          |
| Per-group `status.html`/`empty.html` tabs injected into user groups plus `tabs.update({ active: true })` | Zero pages injected into user groups, zero tab-activating or window-focusing APIs in `TabStrip`, and one toolbar-opened `console.html` workbench showing live agent activity, diffs, and replay |
| Per-group request queue (`status` unqueued)                                                              | Single serialized queue ordering every `query` and `apply` (from native host and console) for read-your-writes consistency                                                                      |
| CLI exposes `get`, `set`, `status`, and `review-queue` over `get`/`set`                                  | CLI exposes `query`, `apply`, thin `status` (`query --depth meta`), and `review-queue` over `query`/`apply`                                                                                     |

**Scope:** API, protocol, or schema change (with pure extension engine refactor, CLI migration, and bundled command console UI) · Targets `src/protocol/`, `src/extension/`, `src/console/`, `public/`, `src/host/`, `src/command/`, `scripts/`, `docs/`, and `tests/` · Hard constraints: zero runtime dependencies in `src/protocol/` and `service-worker.js`, zero `eval` or remote CDN scripts (MV3 CSP), offline reproducible Nix builds, strict `never-focus` guarantee, and macOS Google Chrome + Brave parity.

## Desired state

- Protocol `2` defines two commands (`query` and `apply`) with optional `meta: { caller, reason }`, strict branded node identifiers (`WindowId`, `GroupId`, `TabId`), a single-owner field schema, and a zero-dependency pure JsonLogic 1.x parser and evaluator.
- `query` observes normal windows, tab groups, and tabs with deterministic canonical ordering, applies JsonLogic `where` filters, `pruneEmpty`, `depth` (`meta` | `windows` | `groups` | `tabs`), and per-node `include`/`exclude` field projection, and runs form checks only when `"form"` is projected.
- `apply` runs under a single serialized service-worker queue, evaluates `require`, per-change `when`, Chrome eligibility, and unsubmitted-form checks upfront before mutating, aborts cleanly with zero mutations on `require` or `onMismatch: "abort"` failures, supports `dryRun`, `mode: "patch"` (RFC 7396) and `mode: "replace"`, executes `discard` steps last, and reports per-change `applied`, `unchanged`, `skipped`, and `failed` outcomes.
- Every `query` and `apply` invocation (native host or console) appends a human-enriched record (caller, reason, tab titles, clickable URLs, group titles, `before → after` diffs, and bounded request/response JSON) into a capped `chrome.storage.local` ring buffer via a pure fold.
- Clicking the extension toolbar icon opens or focuses `console.html` (bundled with `preact` and CodeMirror 6 JSON packages via `esbuild`, isolated from `service-worker.js`), displaying a live filterable activity feed, one-click Re-run / Dry-run / Edit copy / Reopen closed URLs / Copy JSON / Copy CLI controls, and a live `{ Window → Group → Tab }` inspector.
- `narrowTabStrip` prohibits `windows.update`, `tabs.highlight`, `focused: true`, `active: true`, and `highlighted: true`, and no extension page is ever injected into a user tab group.
- The CLI replaces `get` and `set` with `query` and `apply` (retaining `status` as thin sugar over `query --depth meta` and migrating `review-queue`), while preserving `install`, `uninstall`, `which`, `wake`, and `focus`.

### Check

- `npm run typecheck` passes across all six `tsconfig` projects with `src/protocol/` free of Node/Chrome/UI types and `src/extension/` free of Node and UI-library types.
- `npm test` passes all unit, property, documentation-example (`docs/protocol.md`, `README.md`), `never-focus`, console view-model, and process e2e suites.
- `nix fmt -- --fail-on-change` and `nix flake check` pass cleanly offline, building the package, verifying the host manifest, running installed programs, and evaluating the Home Manager module.
- Live verification in both Google Chrome and Brave passes every scenario in `docs/checks-by-hand.md`, including live agent history arrival and replay inside `console.html`.

## Scope boundaries

### Non-Goals

- **OS-level memory/CPU measurement and external process-monitor plugins:** owned by external tools and orchestrators consuming protocol `2`.
- **Policy scheduling, idle-sweep daemons, and cross-browser orchestration:** belong outside the extension in caller workflows.
- **Cross-browser merged host-side `history.jsonl`:** per-browser `chrome.storage.local` history plus JSONL export satisfies console supervision; optional host-side logging can be added independently later.
- **Protocol `1` backwards compatibility:** protocol `2` is a clean break; `PROTOCOL_VERSION` bumps from `1` to `2` and rejects `1` with `unsupported-protocol`.
- **AppleScript helpers (`which`, `wake`, `focus`) and installer mechanics (`install`, `uninstall`, Home Manager module):** keep behavior unchanged outside extension bundle file lists.

### Rabbit Holes

> [!WARNING]
> Do not load UI dependencies dynamically from remote CDNs; Manifest V3 enforces `script-src 'self'` and Nix builds run offline.
> Do not pull in `json-logic-engine` or any library compiling rules via `eval` or `new Function`; MV3 CSP rejects `unsafe-eval`.
> Do not use `chrome.sidePanel` as the primary UI surface; Brave Sidebar has documented conflicts and timing glitches with extension side panels, whereas `chrome.action.onClicked` opening `console.html` works identically in Chrome and Brave.
> Do not execute `tabs.discard` before other operations targeting the same tab; Chromium can assign a replacement `tab.id` upon discarding.
> Do not allow `tabs.update` inside `TabStrip` to accept `active` or `highlighted`; keeping those fields out of `TabStrip` keeps the `never-focus` invariant mechanically enforceable for all agent commands.

## Architecture and domains

### Wire contract sketch (protocol `2`)

`query` request and response:

```json
{
  "protocol": 2,
  "command": "query",
  "meta": { "caller": "tab-sweeper", "reason": "Find idle tabs over 30m" },
  "depth": "tabs",
  "fields": {
    "tab": {
      "include": ["id", "url", "title", "active", "discarded", "lastAccessed"]
    }
  },
  "where": {
    "tab": [
      { "===": [{ "var": "tab.discarded" }, false] },
      {
        ">=": [
          { "-": [{ "var": "now" }, { "var": "tab.lastAccessed" }] },
          1800000
        ]
      }
    ]
  },
  "pruneEmpty": true
}
```

```json
{
  "protocol": 2,
  "ok": true,
  "command": "query",
  "capturedAt": 1798551200000,
  "extension": "0.1.0",
  "browser": { "name": "Brave", "version": "158.0.0.0" },
  "windows": [
    {
      "kind": "window",
      "id": 1265725144,
      "items": [
        {
          "kind": "group",
          "id": 901,
          "tabs": [
            {
              "kind": "tab",
              "id": 43,
              "url": "https://example.com/",
              "title": "Example",
              "active": false,
              "discarded": false,
              "lastAccessed": 1798540000000
            }
          ]
        }
      ]
    }
  ]
}
```

`apply` `patch` vs. `replace` semantics:

| Mode                | Present field in `to`    | Omitted field in `to`                                                                   | Explicit `null` in `to`                                                       | `to: null`               |
| ------------------- | ------------------------ | --------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------- | ------------------------ |
| `"patch"` (default) | Updated to desired value | Untouched                                                                               | Clears clearable field (`groupId: null` ungroups; `title: null` clears title) | Closes or deletes target |
| `"replace"`         | Set to desired value     | Reset to mutable default (`tabs: []`, `title: ""`, `color: "grey"`, `collapsed: false`) | Clears clearable field                                                        | Closes or deletes target |

### Subsystem ownership

```mermaid
flowchart LR
  CLI["CLI / external callers\n(src/command/ + tools)"] -->|"NDJSON protocol 2"| Host["Native host\n(src/host/)"]
  Host -->|"framed envelopes"| SW["Service worker shell\n(single serialized queue)"]
  UI["Command console UI\n(src/console/, Preact + CodeMirror)"] <-->|"runtime.sendMessage + storage.onChanged"| SW
  SW --> Obs["observeBrowser()\n(narrowTabStrip reads)"]
  Obs -->|"BrowserState"| Query["evaluateQuery()\n(pure: where, prune, depth, fields)"]
  Obs -->|"BrowserState"| Compile["compileApply()\n(pure: require, when, forms, diff)"]
  Compile -->|"Step[]"| Run["runSteps()\n(thin shell + drag retry + drift)"]
  SW -->|"pure ring-buffer fold"| Hist["chrome.storage.local\n(capped command history)"]
```

| Domain                     | Owns                                                                                                                                                      | Overview                                                                        |
| -------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------- |
| 01 Protocol and JSON Logic | Tree schema, branded IDs, strict JsonLogic parser/evaluator, protocol `2` wire codec (`meta`, `query`, `apply`) and docs                                  | [01 Protocol and JSON Logic](01%20Protocol%20and%20JSON%20Logic/_0-overview.md) |
| 02 Extension engine        | Narrowed `TabStrip`, browser observer, pure `query` and `apply` core, step interpreter, pure history fold, serialized worker, legacy page retirement      | [02 Extension engine](02%20Extension%20engine/_0-overview.md)                   |
| 03 Host and CLI            | Host protocol `2` alignment, `query`/`apply`/`status` CLI (`--caller`/`--reason`), `review-queue` migration, README and agent docs                        | [03 Host and CLI](03%20Host%20and%20CLI/_0-overview.md)                         |
| 04 Command console UI      | Toolbar-opened `console.html` workbench (Preact + CodeMirror 6), live activity feed with human diffs, Re-run/Dry-run/Edit/Reopen, and live tree inspector | [04 Command console UI](04%20Command%20console%20UI/_0-overview.md)             |
| 05 Verification            | Automated typecheck/test/flake verification and live Chrome + Brave sign-off gate                                                                         | [05 Verification](05%20Verification/_0-overview.md)                             |

- **Settled ADRs and reuse-ladder verification:** [`_1-decisions.md`](_1-decisions.md)
