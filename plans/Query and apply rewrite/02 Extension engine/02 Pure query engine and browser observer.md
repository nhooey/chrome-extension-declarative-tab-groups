---
state: implemented
needs:
  - narrowed-tab-strip-and-fake-chrome
touches:
  - src/extension/state.ts
  - src/extension/read-state.ts
  - src/extension/query.ts
  - tests/unit/extension/read-state.test.ts
  - tests/unit/extension/query.test.ts
observed-commit: 80d95ee
---

# Pure query engine and browser observer

## Observed state

`src/extension/state.ts` and `src/extension/read-state.ts` read only groups matching one title and carry status-page/empty-page classification state, with no tree builder, projection, depth control, or JsonLogic filtering.

## Desired state

- `src/extension/state.ts` defines the immutable `BrowserState` (`capturedAt`, `extension`, `browser`, `windows`, and pure `byId` lookup tables for `window`, `group`, and `tab`) with canonical ordering (windows sorted by `id`, items ordered by tab-strip `index` folding contiguous grouped tabs into `group` items).
- `observeBrowser` in `src/extension/read-state.ts` skips window/tab reads entirely when `depth === "meta"`, otherwise fetches normal windows and groups in parallel and runs `formStateOf` only for explicitly requested tab IDs (when `"form"` is projected or targeted by `apply`).
- `evaluateQuery` in `src/extension/query.ts` is a pure synchronous function over `(BrowserState, QueryRequest)` that evaluates JsonLogic `where` rules per level (`window`, `group`, `tab`), applies `pruneEmpty`, truncates to `depth` (`meta` | `windows` | `groups` | `tabs`), and projects `fields` (`include` / `exclude`) deterministically.

### Check

- `tests/unit/extension/read-state.test.ts` verifies canonical window/group/ungrouped-tab ordering, `depth: "meta"` zero-tab-query behavior, and selective `formStateOf` execution (including timeout and discarded/frozen `unchecked` handling).
- `tests/unit/extension/query.test.ts` verifies every `depth`, `include`/`exclude` projection, `where` filtering with relative `now - tab.lastAccessed` arithmetic, and `pruneEmpty` true/false semantics.

## Transition

1. Rewrite `src/extension/state.ts` with immutable `BrowserState`, `WindowNode`, `GroupNode`, `TabNode`, and pure `indexById` builders.
2. Rewrite `src/extension/read-state.ts` around `observeBrowser` using `windows.getAll({ windowTypes: ["normal"], populate: true })` and `tabGroups.query({})`, removing extension own-page URL classification.
3. Implement pure `evaluateQuery` in `src/extension/query.ts` and add unit tests in `tests/unit/extension/read-state.test.ts` and `tests/unit/extension/query.test.ts`.
