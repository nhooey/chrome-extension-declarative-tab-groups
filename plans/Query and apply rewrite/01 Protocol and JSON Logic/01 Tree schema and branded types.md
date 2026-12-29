---
state: implemented
touches:
  - src/protocol/constants.ts
  - src/protocol/schema.ts
  - tests/unit/protocol/schema.test.ts
observed-commit: 80d95ee
---

# Tree schema and branded types

## Observed state

`src/protocol/constants.ts` defines protocol `1` constants (`set`, `get`, `status`) with unbranded numeric IDs and no node-field or mutability tables.

## Desired state

- `PROTOCOL_VERSION` is `2`, `COMMANDS` is `["query", "apply"]`, `REFUSALS` uses `"unsupported-browser"` (replacing `"not-google-chrome"`), and `ERROR_CODES` includes `"precondition-failed"` and `"unsupported-browser"` while dropping single-group legacy codes (`ambiguous-group`, `no-group`, `no-window`, `not-google-chrome`).
- `src/protocol/schema.ts` owns single `as const` tables for `DEPTHS`, `APPLY_MODES`, `MISMATCH_POLICIES`, `SKIP_REASONS`, `FORM_STATES`, `TAB_STATUSES`, `WINDOW_FIELDS`, `GROUP_FIELDS`, `TAB_FIELDS`, `MUTABLE_TAB_FIELDS`, `MUTABLE_GROUP_FIELDS`, and clearable defaults.
- `WindowId`, `GroupId`, and `TabId` are branded non-negative safe integers created solely through validating constructors in `src/protocol/schema.ts`.

### Check

- `tsc -p src/protocol/tsconfig.json` passes with branded IDs preventing cross-assignment between `WindowId`, `GroupId`, and `TabId`.
- `tests/unit/protocol/schema.test.ts` verifies constructor validation (rejecting negatives, floats, `NaN`, non-numbers) and verifies every mutable field is a subset of its node's readable fields.

## Transition

1. Update `src/protocol/constants.ts` to protocol `2` constants and error codes.
2. Author `src/protocol/schema.ts` with single-owner `as const` field registries, derived union types, and branded ID constructors.
3. Add unit tests in `tests/unit/protocol/schema.test.ts`.
