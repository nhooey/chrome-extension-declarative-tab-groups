---
state: implemented
needs:
  - generative-differential-core-harness
  - portable-cljc-core-and-kondo-guards
touches:
  - impl/cherry/src/dtg/
  - impl/cherry/scripts/
observed-commit: 90c1f2b
---

# Cherry core host and CLI on Node

## Observed state

No `impl/cherry/` directory exists to compare JVM-free Cherry persistent-data compilation on Node 26 directly against `impl/ts/` and `impl/clj/`.

## Desired state

- `impl/cherry/src/dtg/` implements the shared pure core namespaces (`protocol`, `json_logic`, `state`, `query`, `compile_apply`, `steps`, `history`, `connection`, `router`, `discover`, `review_queue_core`, and `eval_core`) in Cherry `.cljs` driven by `spec/protocol-schema.json`, plus Node 26 `node:net` `AF_UNIX` host (`claim`, `frame`, `lines`, `guard`, `host`, `main`) and `node:util` `parseArgs` CLI (`arguments`, `help`, `output`, `install`, `applescript`, `which`, `focus`, `edn`, `review_queue`, `run`, `main`).
- `esbuild` bundles `declarative-tab-groups.mjs` and `declarative-tab-groups-host.mjs` as single self-contained Node 26 ES modules importing only `node:*` built-ins.

### Check

- `clj-kondo --lint impl/cherry` passes with zero warnings, and 3-way `differential_test.clj` (`ts`, `clj`, `cherry`) passes all `spec/vectors/*.json` and 200 `test.check` trials.
- `conformance`'s CLI and native-host black-box suites pass against Cherry's bundled `.mjs` programs.

## Transition

1. Compile `impl/cherry/src/dtg/` `.cljs` sources to ESM with `cherry compile` and wire `impl/cherry/scripts/eval-core.mjs` into `differential_test.clj`.
2. Implement the thin Node 26 host and CLI shells over `node:net`, `node:fs/promises`, and `node:util` `parseArgs`, reusing `spec/{identity.json,layout.json,applescript/}`.
3. Bundle both Node programs via `esbuild` (inlining `.applescript` templates) and verify zero non-`node:*` external imports.
