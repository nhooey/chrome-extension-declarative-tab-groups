---
state: implemented
needs:
  - tree-schema-and-branded-types
  - jsonlogic-parser-and-evaluator
  - protocol-v2-codec-and-docs
---

# Protocol and JSON Logic

Owns protocol `2` wire types, branded node identifiers, the single-owner field schema, the pure zero-dependency JsonLogic 1.x parser and evaluator, request/response/envelope codecs, and `docs/protocol.md`.

## Desired state

- `src/protocol/` remains pure synchronous TypeScript with zero runtime dependencies and zero imports from Node or Chrome APIs.
- Every fixed vocabulary (node fields, mutable fields, clearable defaults, depths, apply modes, mismatch policies, skip reasons, error codes, colors, and JsonLogic operators) has a single `as const` owner shared by compile-time types and runtime parsers.
- Every `json` example in `docs/protocol.md` parses cleanly through the corresponding protocol `2` codec.

### Check

- `tsc -p src/protocol/tsconfig.json` passes with zero errors under `strict`, `exactOptionalPropertyTypes`, `noUncheckedIndexedAccess`, and `erasableSyntaxOnly`.
- `node --test 'tests/unit/protocol/*.test.ts'` passes all schema, JsonLogic, codec, envelope, and documentation-example tests.

## Scope boundaries

### Non-Goals

- Chrome API observation, step execution, or service-worker queuing (owned by `extension-engine-goal`).
- CLI argument parsing and human terminal rendering (owned by `host-and-cli-goal`).

## Leaf split

- `01 Tree schema and branded types.md`: single-owner field tables, mutable/clearable metadata, and branded `WindowId`/`GroupId`/`TabId` constructors.
- `02 JsonLogic parser and evaluator.md`: pure zero-dependency JsonLogic 1.x AST validator and evaluator with prototype guards and depth/node caps.
- `03 Protocol v2 codec and docs.md`: `query`/`apply` request, response, and envelope parsers plus `docs/protocol.md` rewrite and doc tests.
