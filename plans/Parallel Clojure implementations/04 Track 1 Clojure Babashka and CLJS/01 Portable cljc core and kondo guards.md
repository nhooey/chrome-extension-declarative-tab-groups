---
state: implemented
needs:
  - generative-differential-core-harness
touches:
  - impl/clj/src/dtg/
  - impl/clj/test/dtg/
  - .clj-kondo/
  - deps.edn
  - dev/flake-module.nix
observed-commit: 90c1f2b
---

# Portable cljc core and kondo guards

## Observed state

No `.cljc` implementation of protocol `2`, JsonLogic, `query`, `compile-apply`, `history`, `connection`, `router`, `discover`, or `review-queue-core` exists, and `.clj-kondo/` holds no `never-focus` or `CHROME_EDGES` AST hooks.

## Desired state

- `impl/clj/src/dtg/` implements pure `.cljc` namespaces (`protocol`, `json_logic`, `state`, `query`, `compile_apply`, `steps`, `history`, `connection`, `router`, `discover`, `review_queue_core`, and `eval_core`) reading field registries and defaults from `spec/protocol-schema.json` and validating wire payloads with closed `metosin/malli` schemas.
- `.clj-kondo/config.edn` and `.clj-kondo/hooks/dtg/never_focus.clj` enforce two static invariants across ClojureScript sources:
  - Only `dtg.extension.background` and `dtg.console.main` may reference `js/chrome`.
  - Calls to `tab-strip` functions may never supply `:active`, `:highlighted`, or `:focused true`.
- `checks.kondo` runs `clj-kondo` inside `nix flake check`, and `conformance`'s differential `test.check` harness passes 100% between `impl/ts/` and `impl/clj/`'s `eval_core`.

### Check

- `repl-test` runs `dtg.conformance.differential-test` comparing `impl/ts/` and `impl/clj/` across `spec/vectors/*.json` and 200 `test.check` trials with zero diffs.
- `clj-kondo` unit test verifies custom hook errors trigger on forbidden `js/chrome` references and focusing keys.

## Transition

1. Implement `dtg.protocol` and `dtg.json-logic` in `.cljc` backed by `spec/protocol-schema.json` and closed Malli schemas, preserving protocol-version-first `unsupported-protocol` diagnostics.
2. Port `state`, `query`, `compile_apply`, `history`, `connection`, `router`, `discover`, and `review_queue_core` as pure immutable `.cljc` functions and wire `dtg.eval-core` into `differential_test.clj`.
3. Write `.clj-kondo/hooks/dtg/never_focus.clj` + hook tests and register `checks.kondo` in `dev/flake-module.nix`.
