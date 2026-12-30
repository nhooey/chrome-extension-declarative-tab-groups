# Decisions — Parallel Clojure implementations

## Reuse and dependency verification

| Sub-capability                                                                   | Tier  | Pinned library / tool                                                                                             | Verified public API entry point                                                                                                                                                                                         |
| -------------------------------------------------------------------------------- | ----- | ----------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Warm Clojure nREPL devshell commands, CIDER test runner, and Kaocha JUnit runner | 2     | `github:nhooey/nix-dev-modules` (`clojure-repl-nix`, locked in `dev/flake.lock`)                                  | `clojureRepl.enable`, `clojureRepl.clojurePackage`, `clojureRepl.aliases`, `clojureRepl.junit.enable`, `clj-skill repl eval`, `clj-skill cider test`                                                                    |
| Polyglot formatting (`nixfmt`, `cljfmt`, `prettier`) and static analysis shell   | 2     | `github:nhooey/nix-dev-modules` + `github:numtide/treefmt-nix`                                                    | `nixDevModules.treefmtPresets`, `treefmt.programs.cljfmt.enable`, `nixDevModules.analysisShell.languages = [ "clojure" "typescript" ]`, `nixDevModules.plansCheck`                                                      |
| Hermetic offline Clojure, ClojureScript, and GraalVM Nix packaging               | 4     | `github:jlesquembre/clj-nix` + `pkgs.importNpmLock`                                                               | `clj-nix.lib.mkCljApp`, `clj-nix.lib.mkCljsApp`, `clj-nix.lib.mkGraalBin`, `nix run .#deps-lock`, `pkgs.importNpmLock.buildNodeModules`                                                                                 |
| Track 1 local CLI, native host, and black-box conformance runner                 | 1 / 4 | `pkgs.babashka` (JDK NIO + built-in batteries)                                                                    | `java.net.UnixDomainSocketAddress/of`, `java.nio.channels.ServerSocketChannel/open`, `babashka.fs/get-attribute`, `babashka.cli/parse-opts`, `babashka.process/process`, `cheshire.core`, `clojure.edn`, `clojure.test` |
| Generative property and differential fuzzing across tracks                       | 4     | `org.clojure/test.check` `1.1.3` + `lambdaisland/kaocha` `1.91.1392`                                              | `clojure.test.check/quick-check`, `clojure.test.check.properties/for-all`, `clojure.test.check.generators`, `kaocha.repl/run`                                                                                           |
| Track 1 portable `.cljc` runtime schema validation                               | 4     | `metosin/malli` `0.20.4`                                                                                          | `malli.core/validate`, `malli.core/explain`, `malli.error/humanize`                                                                                                                                                     |
| Track 1 browser service worker and console compilation                           | 4     | `thheller/shadow-cljs` `3.7.1` (Maven + npm)                                                                      | `shadow.cljs.devtools.cli` (`compile`, `release`, `watch`), `:target :esm`                                                                                                                                              |
| Track 1 pure-data Hiccup console UI rendering                                    | 4     | `no.cjohansen/replicant` `2026.07.1`                                                                              | `replicant.dom/render`, `replicant.dom/set-dispatch!`, `:replicant/on-mount` lifecycle hooks                                                                                                                            |
| Track 2 JVM-free persistent-data Clojure-to-ESM compiler                         | 4     | `cherry-cljs` `^0.6.39` (`devDependencies`, bundled by `esbuild`)                                                 | `cherry` CLI (`compile`, `run`, `nrepl-server`), `cherry-cljs/cljs.core.js`                                                                                                                                             |
| Track 2 lightweight Hiccup/atom console UI rendering                             | 4     | `reagami` `^0.2.41` (`devDependencies`, bundled by `esbuild`)                                                     | `reagami/render`                                                                                                                                                                                                        |
| Standalone zero-import `hasUnsubmittedForm` compilation (Tracks 1 & 2)           | 4     | `squint-cljs` `^0.16.220` (`devDependencies`)                                                                     | `squint compile` emitting zero-import JS function verified in `node:vm` `runInNewContext`                                                                                                                               |
| Static `never-focus` and `CHROME_EDGES` AST enforcement (Tracks 1 & 2)           | 4 / 5 | `pkgs.clj-kondo` + custom `.clj-kondo/hooks/dtg/never_focus.clj`                                                  | `clj-kondo.hooks-api/token-node`, `:hooks {:analyze-call ...}`                                                                                                                                                          |
| Shared console CSS, JSON editor, duration formatting, and shell quoting          | 2 / 4 | Existing `bulma` `^1.0.4`, `codemirror` `^6.0.2`, `@codemirror/*`, `pretty-ms` `^10.0.0`, `shell-quote` `^1.12.1` | `bulma/css/bulma.min.css`, `basicSetup`, `json`, `linter`, `oneDark`, `prettyMs`, `quote`                                                                                                                               |

## Three parallel tracks (`ts`, `clj`, `cherry`) over a shared protocol `2` boundary

- **Decision:** Maintain three peer implementations under `impl/ts/`, `impl/clj/` (`.cljc` + Babashka + optional GraalVM `native-image` + `shadow-cljs`), and `impl/cherry/` (Cherry + Node 26 + `esbuild`), while keeping `packages.default` aliased to `packages.ts` until cross-track conformance and live browser verification complete.
- **Drivers:** Gives maximum learning contrast across static TypeScript, idiomatic JVM/Babashka/Closure Clojure(Script), and JVM-free JS-native Clojure on the exact same problem without jeopardizing daily-driver stability; because protocol `2` is a clean JSON wire boundary, any track's CLI/host can also interoperate directly with any track's browser extension.

### Alternatives Considered

- **Add `nbb` (Node Babashka), `Scittle`, and `Jank` tracks simultaneously:** Rejected after live 2026 audit because `Scittle` requires DOM `<script>` tags and cannot drive an MV3 service worker, `nbb` (~80–150 ms startup) is dominated by `bb` (~15–30 ms) on the local side and `Cherry` (`esbuild` single-file ESM) on Node, and `Jank` (`ClojureNative`) is still `0.1-alpha` with `aarch64-darwin` `bdwgc` threading bugs and no `nixpkgs` derivation.
- **Use `Squint` everywhere for Track 2 instead of `Cherry`:** Rejected as a full-repo dialect because Squint maps vectors and maps to mutable JS arrays and plain objects and compiles keywords to strings, breaking persistent immutability and structural value equality (`=`) in `compile-apply`, `query`, and `router`; Squint is used surgically where zero-runtime JS output is mandatory (`form_check.cljs`).
- **Use Project Leyden (JDK 25 AOT cache) or CRaC instead of Babashka / GraalVM `native-image`:** Rejected because CRaC requires Linux CRIU (unsupported on macOS) and Leyden AOT caches still cold-start in ~200–500 ms with ~80–150 MB RSS, missing both the `<50ms` CLI budget and the `20–50 MB` per-browser host RSS target.

## Single Babashka conformance and `test.check` differential test suite

- **Decision:** Write the cross-track black-box process suite (CLI, native host, unpacked extension bundle, doc examples) and generative `eval-core` differential fuzzer once in Babashka (`conformance/`), keeping per-track white-box tests strictly for static `never-focus` guards and async fake-Chrome step timing.
- **Drivers:** Eliminates maintaining 3× copies of 40+ test files, turns conformance testing itself into a daily warm-REPL Clojure workflow, and mathematically guarantees behavioral equivalence across TypeScript, `.cljc`, and Cherry via `(= ts-out clj-out cherry-out)` over generated `test.check` inputs.

### Alternatives Considered

- **Port every `tests/unit/**` file into each track:** Rejected because 3× test duplication guarantees drift and hides subtle edge-case divergences between implementations.
- **Keep the conformance runner in TypeScript (`node --test`):** Rejected because Babashka boots in ~12.5 ms, speaks EDN and JSON natively, provides `org.clojure/test.check` generative shrinking, and supports interactive CIDER nREPL test execution.

## Distinct idiomatic UI renderers sharing Bulma v1, CodeMirror 6, and `history` storage

- **Decision:** Pair each track's console UI with its ecosystem's cleanest lightweight paradigm—Preact JSX hooks in `impl/ts/`, **Replicant** pure-data Hiccup MVU in `impl/clj/`, and **Reagami** Hiccup/atoms in `impl/cherry/`—while sharing `spec/public/console.html`, `bulma/css/bulma.min.css`, CodeMirror 6 (`basicSetup` + `oneDark`), and the identical `chrome.storage.local` `history` JSON schema.
- **Drivers:** Teaches three genuinely distinct functional UI architectures (hooks vs. pure-data MVU virtual DOM vs. minimal atom-watched Hiccup) without pulling 45+ KB of React/ReactDOM into `console.js`, while keeping visual styling and persisted command history 100% interchangeable across tracks.

### Alternatives Considered

- **Reagent + Re-frame in `impl/clj/`:** Rejected because Reagent wraps React class/lifecycle machinery that is heavier than Replicant's zero-dependency pure-data Hiccup renderer for a single-tab workbench, and Replicant aligns 1:1 with the repo's pure-core `{ state, effects }` style.
- **UIx (React 19) across both Clojure tracks:** Rejected as default because Cherry does not target JVM ClojureScript macro stacks like UIx without friction, and Replicant + Reagami keep both Clojure bundles React-free and small.

## Squint isolation for `hasUnsubmittedForm` and `.clj-kondo` hooks for `never-focus`

- **Decision:** Compile `form_check.cljs` via `squint-cljs` with zero runtime imports (verified in `node:vm` `runInNewContext`), and enforce `never-focus` + `CHROME_EDGES` statically in Clojure tracks via custom `.clj-kondo/hooks/` `analyze-call` rules plus a minimal 15-method `chrome_externs.js` for `shadow-cljs` `:advanced`.
- **Drivers:** Preserves the exact security and focus-safety guarantees of the TypeScript `TabStrip` interface and `chrome.scripting.executeScript({ func })` contract without injecting `cljs.core` into user web pages or adopting TypedClojure.

### Alternatives Considered

- **TypedClojure for static `TabStrip` typing:** Rejected because TypedClojure is JVM-centric, adds heavy annotation ceremony, and does not cover Cherry or Squint.

## Harmonized `nix-dev-modules` / `clojure-repl-nix` devshell and `localhost` UI REPL harness

- **Decision:** Enable `clojureRepl` (already locked in `dev/flake.lock` via `nix-dev-modules`) alongside worktree-local `repl-bb`, `repl-cljs`, `repl-cherry`, and `repl-stop` commands in `devshells.default`, and run live browser HMR/nREPL for `console.html` on `http://localhost` against a fake or host-relayed Chrome edge.
- **Drivers:** Reuses the estate's tested `clojure-repl-nix` module (`repl`, `repl-nrepl`, `repl-eval`, `repl-test`, `clj-skill`, `tests-junit`) rather than hand-rolling nREPL wrappers, prevents cross-worktree REPL port collisions, keeps `devshells.default` free of compiled package derivations, and sidesteps Chrome MV3's strict ban on `eval`-based HMR inside `chrome-extension://` pages.

### Alternatives Considered

- **Relax MV3 `content_security_policy` to allow `'unsafe-eval'` in dev manifests:** Rejected because Chrome Manifest V3 forbids `'unsafe-eval'` in `extension_pages` and service workers (allowing `'wasm-unsafe-eval'` only), and maintaining divergent dev/prod manifests risks shipping broken CSP assumptions.
