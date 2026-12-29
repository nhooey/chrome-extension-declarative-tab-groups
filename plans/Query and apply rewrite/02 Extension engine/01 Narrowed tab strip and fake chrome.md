---
state: implemented
needs:
  - protocol-v2-codec-and-docs
touches:
  - src/extension/tab-strip.ts
  - src/extension/browser.ts
  - tests/helpers/fake-chrome.ts
  - tests/unit/extension/never-focus.test.ts
  - tests/unit/extension/browser.test.ts
observed-commit: 80d95ee
---

# Narrowed tab strip and fake chrome

## Observed state

`src/extension/tab-strip.ts` reads a minimal subset of `ChromeTab` fields, lacks `tabs.discard`, `tabs.ungroup`, and `windows.getAll({ populate: true })`, and permits `tabs.update({ active: true })` for the legacy status page.

## Desired state

- `ChromeTab` exposes `id`, `index`, `windowId`, `groupId`, `url`, `pendingUrl`, `title`, `status`, `active`, `pinned`, `discarded`, `frozen`, `autoDiscardable`, `audible`, `mutedInfo`, and `lastAccessed`.
- `TabStrip` and `narrowTabStrip` allow `windows.getAll({ windowTypes: ["normal"], populate: true })`, `tabs.create` (always `active: false`), `tabs.update` (strictly `{ url?, pinned?, autoDiscardable?, muted? }`, never `active` or `highlighted`), `tabs.move({ windowId?, index })`, `tabs.group`, `tabs.ungroup`, `tabs.discard`, `tabs.remove`, `tabGroups.query`, `tabGroups.update`, `windows.getLastFocused`, `windows.create` (always `focused: false`), `scripting.executeScript` (locked to `hasUnsubmittedForm`), and `extension.isAllowedFileSchemeAccess`.
- `browser.ts` returns structured `{ name, version }` metadata alongside `isSupportedBrowser`, and `fakeChrome` faithfully models `discard` (including optional replacement `tab.id` assignment), `ungroup`, `update`, and `populate: true`.

### Check

- `tests/unit/extension/never-focus.test.ts` pins the exact `OPERATIONS` and `ARGUMENTS` tables, fails if `active`, `highlighted`, or `focused: true` can pass through `narrowTabStrip`, and verifies `chrome.` appears only in `src/extension/background.ts`.
- `tests/unit/extension/browser.test.ts` verifies structured `{ name, version }` extraction for Google Chrome and Brave.

## Transition

1. Update `ChromeTab`, `TabStrip`, `ChromeTabStrip`, and `narrowTabStrip` in `src/extension/tab-strip.ts`, removing `{ active: true }` from `tabs.update`.
2. Add structured `browserInfo` helper to `src/extension/browser.ts` and update `tests/unit/extension/browser.test.ts`.
3. Extend `tests/helpers/fake-chrome.ts` with `discard`, `ungroup`, `update` fields, `lastAccessed`/`pinned`/`audible`/`mutedInfo`/`autoDiscardable`, and `windows.getAll({ populate: true })`, then update `tests/unit/extension/never-focus.test.ts`.
