---
state: implemented
needs:
  - cherry-core-host-and-cli-on-node
  - shadow-cljs-extension-replicant-console-and-squint-form-check
touches:
  - impl/cherry/src/dtg/extension/
  - impl/cherry/src/dtg/console/
  - impl/cherry/scripts/build.mjs
  - package.json
  - package-lock.json
  - flake.nix
  - dev/flake-module.nix
observed-commit: 90c1f2b
---

# Cherry extension Reagami console and package

## Observed state

`impl/cherry/` lacks the MV3 extension service worker, Reagami console workbench, `packages.cherry` Nix derivation, and `checks.conformance-cherry` flake check.

## Desired state

- `impl/cherry/src/dtg/extension/` compiles to `service-worker.js` via Cherry + `esbuild` (`chrome126`, zero UI imports), importing the shared Squint-compiled `hasUnsubmittedForm` function from `impl/shared/form_check.cljs`.
- `impl/cherry/src/dtg/console/` implements the command console UI using **Reagami** (`reagami/render` over Hiccup + Clojure atoms), CodeMirror 6 (`basicSetup`, `oneDark`, live Cherry `validate-request` linter), `pretty-ms`, `shell-quote`, and `esbuild`-bundled Bulma v1 `console.css`, with `repl-cherry` serving a `localhost` dev harness.
- `flake.nix` exports `packages.cherry` built purely with `pkgs.buildNpmPackage` / `pkgs.importNpmLock` (zero JDK in its build closure), and `dev/flake-module.nix` enables `checks.conformance-cherry` + 3-way differential fuzzing in `nix flake check`.

### Check

- `nix-store --query --requisites "$(nix eval --raw .#packages.aarch64-darwin.cherry.drvPath)"` contains zero `jdk` or `openjdk` derivations.
- `nix flake check` passes `checks.conformance-cherry` and 3-way differential `test.check` fuzzing offline.

## Transition

1. Add `cherry-cljs` and `reagami` to `package.json` `devDependencies` and implement `impl/cherry/src/dtg/{extension,console}/` plus the `localhost` console dev harness for `repl-cherry`.
2. Bundle `dist/extension/{service-worker.js,console.js,console.css}` + `spec/public/{manifest.json,console.html}` via `impl/cherry/scripts/build.mjs`.
3. Add `packages.cherry` to `flake.nix` and `checks.conformance-cherry` (plus 3-way differential testing) to `dev/flake-module.nix`.
