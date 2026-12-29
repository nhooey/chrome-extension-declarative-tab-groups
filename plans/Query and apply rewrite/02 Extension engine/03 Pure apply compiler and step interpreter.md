---
state: implemented
needs:
  - pure-query-engine-and-browser-observer
touches:
  - src/extension/steps.ts
  - src/extension/compile-apply.ts
  - src/extension/run-steps.ts
  - src/extension/plan.ts
  - src/extension/run-plan.ts
  - tests/helpers/simulate.ts
  - tests/helpers/generate.ts
  - tests/unit/extension/compile-apply.test.ts
  - tests/unit/extension/apply-properties.test.ts
  - tests/unit/extension/run-steps.test.ts
  - tests/unit/extension/plan.test.ts
  - tests/unit/extension/plan-properties.test.ts
  - tests/unit/extension/set.test.ts
observed-commit: 80d95ee
---

# Pure apply compiler and step interpreter

## Observed state

`src/extension/steps.ts`, `src/extension/plan.ts`, and `src/extension/run-plan.ts` compile and run single-group `set` plans with status-page activation steps and no support for `discard`, `ungroup`, `patch`/`replace`, JsonLogic preconditions, `dryRun`, or per-change drift reporting.

## Desired state

- `src/extension/steps.ts` defines a closed union of non-focusing steps (`create-window`, `open-tab`, `update-tab`, `move-tab`, `group-tabs`, `ungroup-tabs`, `update-group`, `close-tabs`, `wait-for-load`, `discard-tab`) pinned by `STEP_KINDS`.
- `compileApply` in `src/extension/compile-apply.ts` is a pure synchronous function over `(BrowserState, ApplyRequest, fileAccessAllowed)` that evaluates batch `require` rules, per-change target existence, `when` rules, Chrome constraints (`active` on discard, `file://` permission), unsubmitted-form protection (`form === "unsubmitted"` unless `force: true`), and `patch` vs. `replace` diffs, returning `aborted` (with every mismatch), `dry-run`, or `execute` (with `unchanged`/`skipped` accounting and `discard-tab` steps ordered strictly last).
- `runSteps` in `src/extension/run-steps.ts` executes compiled steps through `narrowTabStrip` with drag-refusal retry (`attempt`), cooperative `AbortSignal` deadline handling, symbolic `ref` ID tracking, and per-change mid-flight drift recovery (`gone`, `active`, `busy`), recording replacement `newId` returned by `tabs.discard`.

### Check

- `tests/unit/extension/compile-apply.test.ts` covers `require` abort, `onMismatch: "abort"` vs. `"skip"`, `dryRun`, `patch` vs. `replace` (including `groupId: null` ungrouping and group `tabs` replacement), unsubmitted-form skipping, `force: true`, `file://` pre-check, symbolic `ref` wiring, and discard-last ordering.
- `tests/unit/extension/apply-properties.test.ts` verifies idempotency (re-compiling the same `apply` against the simulated post-state emits zero steps), zero mutations on abort, and preservation of untargeted tabs.
- `tests/unit/extension/run-steps.test.ts` verifies drag-refusal retries, mid-flight tab disappearance reported as `skipped: "gone"`, `waitForLoad` timeouts, and `tabs.discard` replacement `newId` reporting.

## Transition

1. Rewrite `src/extension/steps.ts` with the non-focusing protocol `2` step union and remove legacy `plan.ts` and `run-plan.ts`.
2. Implement pure `compileApply` (and `formTargetIds` helper identifying tabs needing form checks) in `src/extension/compile-apply.ts`.
3. Implement thin `runSteps` in `src/extension/run-steps.ts` reusing `attempt` and `waitForLoad` mechanics.
4. Update `tests/helpers/simulate.ts` and `tests/helpers/generate.ts`, replace `plan.test.ts`/`plan-properties.test.ts`/`set.test.ts` with `compile-apply.test.ts`/`apply-properties.test.ts`/`run-steps.test.ts`.
