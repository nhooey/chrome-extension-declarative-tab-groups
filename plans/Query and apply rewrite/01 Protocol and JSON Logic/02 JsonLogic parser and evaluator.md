---
state: implemented
touches:
  - src/protocol/json-logic.ts
  - tests/unit/protocol/json-logic.test.ts
observed-commit: 80d95ee
---

# JsonLogic parser and evaluator

## Observed state

`src/protocol/` has no predicate language or expression evaluator for filtering queries or checking preconditions.

## Desired state

- `src/protocol/json-logic.ts` exports a pure, zero-dependency, `eval`-free JsonLogic 1.x parser (`parseRule`) and evaluator (`evalRule`) covering `var`, `missing`, `missing_some`, `and`, `or`, `!`, `!!`, `if`, `===`, `!==`, `<`, `<=`, `>`, `>=` (including 3-argument range checks), `+`, `-`, `*`, `/`, `%`, `min`, `max`, `in`, `cat`, `substr`, `all`, `some`, and `none`.
- `parseRule` validates untrusted JSON upfront into `Result<JsonLogicRule, Failure>`, rejecting unknown operators, multi-key operator objects, loose `==`/`!=`, non-finite numbers, and rules exceeding `MAX_RULE_DEPTH` (`32`) or `MAX_RULE_NODES` (`512`) with exact JSON-path error messages.
- `evalRule` traverses `var` dot paths strictly with `Object.hasOwn` (never reaching `Object.prototype`, `__proto__`, `constructor`, or `prototype`) and never throws on runtime edge cases such as division by zero or missing paths.

### Check

- `tests/unit/protocol/json-logic.test.ts` tests every supported operator, 3-argument range comparators, relative time arithmetic (`now - tab.lastAccessed >= 1800000`), prototype-chain blocking, depth/node cap rejection, and malformed AST diagnostics.
- `tsc -p src/protocol/tsconfig.json` compiles `src/protocol/json-logic.ts` with zero `any`, zero `let`, and zero classes.

## Transition

1. Define the `JSON_LOGIC_OPS` registry, `JsonLogicRule` AST union, and bounded recursive validator `parseRule` in `src/protocol/json-logic.ts`.
2. Implement the pure table-driven evaluator `evalRule` with `Object.hasOwn` path traversal and JsonLogic truthiness helpers.
3. Add exhaustive operator, security, and error-path tests in `tests/unit/protocol/json-logic.test.ts`.
