---
state: implemented
needs:
  - process-black-box-conformance-runner
touches:
  - conformance/
  - deps.edn
  - dev/flake-module.nix
observed-commit: 90c1f2b
---

# Generative differential core harness

## Observed state

No cross-language differential test driver or `test.check` generator exists to compare pure core outputs (`protocol`, `json-logic`, `query`, `compile-apply`, `history`, `connection`, `router`, `discover`, `review-queue`) across tracks.

## Desired state

- `conformance/src/dtg/conformance/differential_test.clj` spawns long-lived `eval-core` worker processes for every enabled track (keeping pipes warm across thousands of test cases so process startup is paid once) and verifies:
  - 100% pass on deterministic `spec/vectors/*.json` fixtures for every track.
  - `org.clojure/test.check` generative properties (`>= 200` trials in `nix flake check`, configurable via `DTG_TEST_TRIALS`) generating random `{ Window → Group | Tab }` browser states, JsonLogic ASTs (valid and malformed), `query` projections/filters, `apply` patch/replace/symbolic-ref plans, and `router`/`connection` event sequences, asserting identical normalized JSON outcomes across all enabled tracks.
- `dev/flake-module.nix` wires `checks.conformance-ts` into `nix flake check` (with a reusable `mkConformanceCheck` helper ready for `clj`, `clj-native`, and `cherry`).

### Check

- `nix flake check` runs `checks.conformance-ts` (both black-box process tests and 200-trial `test.check` properties against `impl/ts/`) cleanly offline.
- Running `(kaocha.repl/run 'dtg.conformance.differential-test)` via `repl-test` executes 200 trials across persistent `eval-core` pipes in under 2 seconds.

## Transition

1. Implement persistent NDJSON subprocess worker pooling in `conformance/src/dtg/conformance/eval_pool.clj` with deterministic error normalization (comparing error `code` + structured `mismatches` while allowing human prose variations only where explicitly permitted by protocol `2`).
2. Author `org.clojure/test.check` generators in `conformance/src/dtg/conformance/generators.clj` driven directly by `spec/protocol-schema.json` field sets and colors.
3. Add `mkConformanceCheck` to `dev/flake-module.nix` and enable `checks.conformance-ts`.
