---
state: implemented
needs:
  - query-and-apply-cli-subcommands
  - service-worker-history-and-cleanup
touches:
  - src/command/review-queue.ts
  - src/command/review-queue-core.ts
  - tests/unit/command/review-queue.test.ts
  - tests/unit/command/review-queue-core.test.ts
  - tests/unit/command/readme.test.ts
  - README.md
  - AGENTS.md
  - docs/checks-by-hand.md
observed-commit: 80d95ee
---

# Review queue migration and docs

## Observed state

`src/command/review-queue.ts` shells into `get` and `set`, and `README.md`, `AGENTS.md`, and `docs/checks-by-hand.md` describe protocol `1`, `get`/`set`, and the retired in-group status/options UI.

## Desired state

- `review-queue.ts` and `review-queue-core.ts` inspect the target group via `query` (`where.group` matching exact `title`) and reconcile it via `apply` (`kind: "group"`, `mode: "replace"`, `waitForLoad: true`, creating an unfocused window when none exists), stamping `meta: { caller: "review-queue", reason }` so runs appear clearly in the command console.
- `README.md` documents `query`, `apply`, `status`, `review-queue`, `which`, `wake`, `focus`, `install`, `uninstall`, and the toolbar-opened command console with realistic examples (including an idle-discard `apply` pipeline) and exit codes matching the CLI.
- `AGENTS.md` and `docs/checks-by-hand.md` reflect the protocol `2` engine, bundled command console layout, and manual browser checks for `query`, `apply`, `discard`, `abort`/`skip`, form protection, and console replay.

### Check

- `node --test tests/unit/command/{review-queue,review-queue-core,readme}.test.ts` passes, validating every command example and exit code in `README.md`.
- No references to retired `get`, `set`, `status.html`, `empty.html`, `options.html`, or `progress.ts` remain in `src/`, `README.md`, `AGENTS.md`, or `docs/`.

## Transition

1. Update `readGroup`, `setGroup`, and `interpretTabGroupResponse` in `src/command/review-queue.ts` and `src/command/review-queue-core.ts` to construct and parse protocol `2` `query`/`apply` payloads with `meta` provenance.
2. Update `tests/unit/command/review-queue.test.ts` and `review-queue-core.test.ts`.
3. Rewrite `README.md`, `AGENTS.md`, and `docs/checks-by-hand.md`, and run `tests/unit/command/readme.test.ts` to verify all documented examples.
