---
state: implemented
needs:
  - host-protocol-v2-alignment
  - query-and-apply-cli-subcommands
  - review-queue-migration-and-docs
---

# Host and CLI

Owns native-messaging host protocol `2` alignment, the `query`/`apply`/`status` CLI subcommands, `review-queue` migration onto `query` and `apply`, and repository documentation (`README.md`, `AGENTS.md`, `docs/checks-by-hand.md`).

## Desired state

- The native-messaging host relays protocol `2` requests and responses unchanged over its per-instance Unix sockets while preserving Chrome/Brave parent validation and socket claiming.
- `declarative-tab-groups` exposes `query`, `apply`, and `status` (thin sugar over `query --depth meta`) alongside `review-queue`, `which`, `wake`, `focus`, `install`, and `uninstall`, with `get` and `set` removed.
- `review-queue` reads and reconciles its target group purely through `query` and `apply` (`kind: "group"`, `mode: "replace"`, `waitForLoad: true`).

### Check

- `tsc -p src/host/tsconfig.json` and `tsc -p src/command/tsconfig.json` pass with zero errors.
- `node --test 'tests/unit/host/*.test.ts' 'tests/unit/command/*.test.ts' 'tests/e2e/*.test.ts'` passes, including `readme.test.ts` verifying every documented CLI example and exit status.

## Scope boundaries

### Non-Goals

- Protocol `2` wire definitions (owned by `protocol-and-json-logic-goal`).
- Extension internals and Chrome tab-strip execution (owned by `extension-engine-goal`).

## Leaf split

- `01 Host protocol v2 alignment.md`: align host hello/envelope tests and e2e process fixtures to protocol `2`.
- `02 Query and apply CLI subcommands.md`: replace `get`/`set` with `query`/`apply` (keeping thin `status`), human tree/outcome renderers, and exit codes.
- `03 Review queue migration and docs.md`: migrate `review-queue` onto `query`/`apply` and update `README.md`, `AGENTS.md`, `docs/checks-by-hand.md`, and e2e tests.
