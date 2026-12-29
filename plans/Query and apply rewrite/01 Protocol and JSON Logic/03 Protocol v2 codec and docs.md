---
state: implemented
needs:
  - tree-schema-and-branded-types
  - jsonlogic-parser-and-evaluator
touches:
  - src/protocol/check.ts
  - src/protocol/types.ts
  - src/protocol/request.ts
  - src/protocol/response.ts
  - src/protocol/envelope.ts
  - src/protocol/index.ts
  - docs/protocol.md
  - tests/unit/protocol/request.test.ts
  - tests/unit/protocol/response.test.ts
  - tests/unit/protocol/envelope.test.ts
  - tests/unit/protocol/docs.test.ts
observed-commit: 80d95ee
---

# Protocol v2 codec and docs

## Observed state

`src/protocol/types.ts`, `request.ts`, `response.ts`, `envelope.ts`, and `docs/protocol.md` implement and document protocol `1` (`set`, `get`, `status`).

## Desired state

- `parseRequest` and `validateRequest` validate protocol `2` `query` (including optional `meta: { caller?, reason? }`, `depth`, mutually exclusive `fields.*.include`/`exclude`, `where`, and `pruneEmpty`) and `apply` (including optional `meta: { caller?, reason? }`, `mode`, `onMismatch`, `dryRun`, `waitForLoad`, `require`, and `changes[]` with mutable-only `to`, `discarded: true`-only check, `ref` syntax, and URL validation).
- `parseResponse` and `validateExtensionMessage` validate `QuerySuccess`, `ApplySuccess`, and `Failure` (including structured `mismatches` on `precondition-failed`), and `envelope.ts` validates protocol `2` `Hello`, `RequestEnvelope`, and `ResponseEnvelope`.
- `docs/protocol.md` documents protocol `2` completely with executable `request`, `response`, `host-message`, and `extension-message` JSON examples.

### Check

- `node --test 'tests/unit/protocol/*.test.ts'` passes, including `docs.test.ts` validating every fenced `json` block in `docs/protocol.md`.
- Sending protocol `1` requests yields `unsupported-protocol` with `protocol: 2` in the failure payload.

## Transition

1. Rewrite `src/protocol/types.ts` and shared validator helpers in `src/protocol/check.ts` using `schema.ts` and `json-logic.ts`, including bounded no-control-char validation for `meta.caller` and `meta.reason`.
2. Rewrite `src/protocol/request.ts`, `response.ts`, `envelope.ts`, and barrel exports in `src/protocol/index.ts`.
3. Update `docs/protocol.md` and rewrite `tests/unit/protocol/{request,response,envelope,docs}.test.ts` to cover valid payloads and every rejection rule.
