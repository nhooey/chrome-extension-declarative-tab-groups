---
state: implemented
needs:
  - portable-cljc-core-and-kondo-guards
  - babashka-and-graalvm-host-and-cli
touches:
  - impl/shared/form_check.cljs
  - impl/clj/src/dtg/extension/
  - impl/clj/src/dtg/console/
  - impl/clj/shadow-cljs.edn
  - impl/clj/externs/chrome_externs.js
  - package.json
  - package-lock.json
  - flake.nix
  - dev/flake-module.nix
observed-commit: 90c1f2b
---

# Shadow-cljs extension Replicant console and Squint form-check

## Observed state

No ClojureScript MV3 service worker, Squint `hasUnsubmittedForm` module, Replicant console UI, or `packages.{clj,clj-native}` Nix derivation exists.

## Desired state

- `impl/shared/form_check.cljs` compiles via `squint-cljs` into a standalone, zero-import JavaScript function `hasUnsubmittedForm` passing isolated `node:vm` `runInNewContext` verification.
- `impl/clj/shadow-cljs.edn` compiles `service-worker.js` (`:target :esm`, `:optimizations :advanced`, zero UI dependencies) against a minimal `chrome_externs.js` declaring strictly the 15 non-focusing `TabStrip` operations, and compiles `console.js` using pure-data **Replicant** Hiccup + CodeMirror 6 lifecycle hooks (`basicSetup`, `oneDark`, live `.cljc` Malli request linter) paired with `esbuild`-bundled Bulma v1 `console.css` and shared `spec/public/{manifest.json,console.html}`.
- `repl-cljs` serves an `http://localhost` console workbench harness wired to an in-memory/relayed Chrome fake so live `shadow-cljs` HMR and browser nREPL run without MV3 `chrome-extension://` CSP blocks.
- `flake.nix` exports `packages.clj` (Babashka local + `shadow-cljs` extension) and `packages.clj-native` (GraalVM multicall local + `shadow-cljs` extension), and `dev/flake-module.nix` enables `checks.conformance-clj` and `checks.conformance-clj-native`.

### Check

- `nix flake check` builds `packages.clj` and `packages.clj-native` offline (`clj-nix` + `importNpmLock`) and passes `conformance-clj` and `conformance-clj-native` (including zero `eval`, zero external CSS URLs, zero UI code in `service-worker.js`, `node:vm` `hasUnsubmittedForm`, and 200-trial differential parity).

## Transition

1. Install `squint-cljs` and `shadow-cljs` in `package.json` `devDependencies`, write `impl/shared/form_check.cljs` with zero `squint.core` runtime references, and verify its compiled JS output in `node:vm`.
2. Implement `impl/clj/src/dtg/extension/` (`narrow_tab_strip`, `read_state`, `run_steps`, `queue`, `commands`, `service_worker`, `background`) with `impl/clj/externs/chrome_externs.js`, plus `impl/clj/src/dtg/console/` in Replicant with CodeMirror 6 `:replicant/on-mount` integration and the `localhost` dev harness.
3. Wire `packages.clj`, `packages.clj-native` (`mkCljsApp` + Babashka / `mkGraalBin`), `checks.conformance-clj`, and `checks.conformance-clj-native` into `flake.nix` and `dev/flake-module.nix`.
