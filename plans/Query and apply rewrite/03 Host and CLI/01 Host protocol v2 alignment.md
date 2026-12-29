---
state: implemented
needs:
  - protocol-v2-codec-and-docs
touches:
  - src/host/router.ts
  - src/host/host.ts
  - src/command/discover.ts
  - tests/unit/host/router.test.ts
  - tests/unit/host/entry-point.test.ts
  - tests/unit/command/discover.test.ts
  - tests/e2e/host-process.test.ts
observed-commit: 80d95ee
---

# Host protocol v2 alignment

## Observed state

`src/host/` is command-agnostic, while its unit and e2e test fixtures hardcode protocol `1` `hello` and `get`/`set`/`status` payloads.

## Desired state

- `src/host/host.ts` sends `{ "hello": { "protocol": 2 } }` via `PROTOCOL_VERSION`, refuses unsupported parent browsers with `"unsupported-browser"`, and `src/host/router.ts` relays protocol `2` `query`/`apply` frames without command-specific branching.
- `src/command/discover.ts` discovers only per-instance sockets under `hosts/<browser>-<pid>.sock` with legacy single-socket `host.sock` fallback removed.
- Host unit, discovery, and process e2e tests exercise protocol `2` `query` and `apply` requests, protocol `1` rejection (`unsupported-protocol`), line-length limits, and response ordering.

### Check

- `tsc -p src/host/tsconfig.json` compiles cleanly.
- `node --test 'tests/unit/host/*.test.ts' tests/e2e/host-process.test.ts` passes.

## Transition

1. Update `src/host/router.ts` and `src/host/host.ts` for protocol `2` and `"unsupported-browser"` refusal, and drop legacy `host.sock` fallback from `src/command/discover.ts`.
2. Update `tests/unit/host/router.test.ts`, `tests/unit/host/entry-point.test.ts`, `tests/unit/command/discover.test.ts`, and `tests/e2e/host-process.test.ts` to protocol `2` `query`/`apply` payloads.
3. Run the host typecheck and host/discovery test suites to confirm zero regressions.
