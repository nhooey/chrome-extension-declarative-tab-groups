---
state: implemented
needs:
  - cherry-core-host-and-cli-on-node
  - cherry-extension-reagami-console-and-package
---

# Track 2 Cherry and Node ESM

Owns the JVM-free JS-native Clojure implementation (`impl/cherry/`): persistent Clojure data structures compiled directly to ES modules via `cherry-cljs` and bundled by `esbuild` on `pkgs.nodejs_26` (zero JVM, zero Closure Compiler), with a **Reagami** Hiccup/atom console UI and shared Squint `form-check`.

## Desired state

- `impl/cherry/src/dtg/` mirrors the shared module decomposition in Cherry `.cljs`, sharing `spec/` registries/templates, `.clj-kondo` `never-focus` AST guards, and `impl/shared/form_check.cljs`.
- `packages.cherry` builds offline using solely `pkgs.nodejs_26` and `pkgs.importNpmLock` (`esbuild` bundling `service-worker.js`, `console.js`, `console.css`, `declarative-tab-groups.mjs`, and `declarative-tab-groups-host.mjs`).
- `checks.conformance-cherry` passes 100% of black-box CLI, native-host, extension-bundle, doc-example, and 3-way `test.check` differential parity checks (`ts` = `clj` = `cherry`).

### Check

- `nix build .#cherry` succeeds offline with zero JDK or Maven dependency in its build closure (`nix-store --query --requisites`).
- `nix flake check` passes `checks.conformance-cherry` and 3-way `differential_test.clj` (`ts`, `clj`, `cherry`).

## Scope boundaries

### Non-Goals

- JVM macro libraries (`metosin/malli`, `shadow-cljs`, `no.cjohansen/replicant`); `impl/cherry/` uses pure data-driven Clojure validators and `reagami`.

## Leaf split

- `01 Cherry core host and CLI on Node.md`: Cherry pure core (`protocol`, `json-logic`, `query`, `compile-apply`, `history`, `connection`, `router`, `discover`, `review-queue-core`), `eval-core` worker, and Node 26 `AF_UNIX` host + `parseArgs` CLI.
- `02 Cherry extension Reagami console and package.md`: Cherry MV3 service worker, Reagami + CodeMirror 6 + Bulma console UI, `repl-cherry` `localhost` harness, `esbuild` bundler, `packages.cherry`, and `checks.conformance-cherry`.
