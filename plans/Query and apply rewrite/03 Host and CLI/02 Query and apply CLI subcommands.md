---
state: implemented
needs:
  - host-protocol-v2-alignment
touches:
  - src/command/arguments.ts
  - src/command/help.ts
  - src/command/output.ts
  - src/command/run.ts
  - tests/unit/command/arguments.test.ts
  - tests/unit/command/output.test.ts
  - tests/unit/command/deadline.test.ts
  - tests/unit/command/bundle.test.ts
  - tests/e2e/command-process.test.ts
observed-commit: 80d95ee
---

# Query and apply CLI subcommands

## Observed state

`src/command/{arguments,help,output,run}.ts` parse, send, and render `set`, `get`, and protocol-level `status` requests.

## Desired state

- `declarative-tab-groups` exposes `query` (`--depth`, `--include-{window,group,tab}-fields`, `--exclude-{window,group,tab}-fields`, `--where <json>`, `--where-from <file|->`, `--no-prune-empty`, `--caller <name>`, `--reason <text>`, `--json`) and `apply` (`--from <file|->`, `--mode patch|replace`, `--on-mismatch abort|skip`, `--dry-run`, `--wait-for-load`, `--caller <name>`, `--reason <text>`, `--json`), removes `get` and `set`, and maps `status` directly to `{ protocol: 2, command: "query", depth: "meta" }`.
- Human output renders `query` as a clean indented `{ Window → Group → Tab }` tree (stripping terminal control characters via `printable`), renders `apply` with `applied`, `unchanged`, `skipped`, and `failed` counts and details, and renders `status` as CLI version, extension version, and browser name/version.
- Exit statuses remain deterministic (`0` success, `1` failure including `precondition-failed`, `2` usage error, `3` skipped due to unsubmitted forms, `4` `not-connected`).

### Check

- `node --test tests/unit/command/{arguments,output,deadline,bundle}.test.ts tests/e2e/command-process.test.ts` passes for all `query`, `apply`, and `status` flag combinations, `--caller`/`--reason` metadata, `--json` pass-through, stdin reading (`-`), and error exits.
- `tsc -p src/command/tsconfig.json` compiles with zero errors.

## Transition

1. Replace `set`/`get` parsing with `query`/`apply` (plus thin `status` and `--caller`/`--reason`) in `src/command/arguments.ts` and rewrite `src/command/help.ts`.
2. Rewrite `requestFor`, `renderSuccess`, `exitStatus`, and `output` in `src/command/output.ts` for protocol `2` `QuerySuccess`, `ApplySuccess`, and `precondition-failed` diagnostics.
3. Update `src/command/run.ts` to read `--where-from` / `--from` JSON payloads from files or stdin before validating via `validateRequest`.
4. Rewrite `tests/unit/command/{arguments,output,deadline,bundle}.test.ts` and `tests/e2e/command-process.test.ts`.
