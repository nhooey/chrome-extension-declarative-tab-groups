---
state: implemented
needs:
  - portable-cljc-core-and-kondo-guards
  - babashka-and-graalvm-host-and-cli
  - shadow-cljs-extension-replicant-console-and-squint-form-check
---

# Track 1 Clojure Babashka and CLJS

Owns the idiomatic Clojure/ClojureScript implementation (`impl/clj/`): a portable `.cljc` core with Malli schemas, custom `.clj-kondo` `never-focus` AST hooks, a Babashka host and CLI (`packages.clj`) paired with a single multicall GraalVM `native-image` build (`packages.clj-native`), and a `shadow-cljs` (`:esm` `:advanced`) MV3 extension + Replicant console UI + Squint `form-check`.

## Desired state

- `impl/clj/src/dtg/` mirrors the TypeScript module decomposition 1-to-1 in `.cljc`, sharing protocol `2` Malli schemas, JsonLogic evaluation, `query`, `compile-apply`, `history`, `connection`, `router`, `discover`, and `review-queue-core` across JVM, Babashka, GraalVM, and `shadow-cljs`.
- `.clj-kondo/hooks/dtg/never_focus.clj` fails static lint on any direct `js/chrome` usage outside designated edge namespaces or any `:active`, `:highlighted`, or truthy `:focused` option passed to `tab-strip`.
- `packages.clj` (Babashka uberscript) and `packages.clj-native` (multicall GraalVM `native-image` binary) both pass `checks.conformance-clj` and `checks.conformance-clj-native` offline in `nix flake check` with 100% differential parity against `impl/ts/`.

### Check

- `clj-kondo --lint impl/clj` exits `0` on `impl/clj/` and exits non-zero on negative-fixture violations of `never-focus` or `CHROME_EDGES`.
- `nix flake check` builds `packages.clj` and `packages.clj-native` offline and passes black-box process conformance plus 200-trial `test.check` differential fuzzing against `impl/ts/`.

## Scope boundaries

### Non-Goals

- JVM-free Node ESM Clojure compilation (owned by `track-2-cherry-and-node-esm-goal`).

## Leaf split

- `01 Portable cljc core and kondo guards.md`: `.cljc` pure core modules, Malli schemas driven by `spec/protocol-schema.json`, `eval-core` worker, and `.clj-kondo` `never-focus` AST hooks.
- `02 Babashka and GraalVM host and CLI.md`: Java NIO `AF_UNIX` host and CLI (`babashka.cli`, native `clojure.edn`, `osascript` helpers) packaged as both `packages.clj` (`bb`) and `packages.clj-native` (multicall GraalVM `native-image`).
- `03 Shadow-cljs extension Replicant console and Squint form-check.md`: Squint `form_check.cljs`, `shadow-cljs` `:esm` `:advanced` service worker with 15-method `chrome_externs.js`, Replicant + CodeMirror 6 + Bulma console UI, `localhost` REPL harness, and full `conformance-clj` check.
