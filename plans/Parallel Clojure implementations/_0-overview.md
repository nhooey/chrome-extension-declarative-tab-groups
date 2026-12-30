---
state: approved
needs:
  - shared-spec-and-ts-layout-goal
  - harmonized-nix-and-repl-workflow-goal
  - clojure-conformance-suite-goal
  - track-1-clojure-babashka-and-cljs-goal
  - track-2-cherry-and-node-esm-goal
  - parity-benchmarks-and-live-gate-goal
---

# Parallel Clojure implementations

Structure `declarative-tab-groups` around a shared language-agnostic specification (`spec/`) and a single Babashka black-box conformance and differential test suite (`conformance/`), driving three behaviorally equivalent implementations side by side: TypeScript on Node 26 (`impl/ts/`), idiomatic `.cljc` with Babashka/GraalVM and `shadow-cljs` (`impl/clj/`), and JVM-free Cherry on Node 26 (`impl/cherry/`).
Unify editing, testing, linting, formatting, and worktree-local warm-REPL iteration across all tracks under harmonized Nix `devshell` commands powered by `nix-dev-modules` and `clojure-repl-nix`.

| Before                                                                                                   | After                                                                                                                                                                                                                                                                                               |
| -------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| One TypeScript implementation under `src/` with constants, schemas, and tests embedded inside TS modules | Shared data registries, static HTML/manifest assets, AppleScript templates, and test vectors under `spec/` consumed by peer implementations under `impl/{ts,clj,cherry}/`                                                                                                                           |
| Process and unit tests written solely in TypeScript (`node --test`)                                      | One Babashka conformance and `test.check` differential test suite (`conformance/`) verifying CLI, native host, unpacked extension bundles, doc examples, and pure-core equivalence across every track                                                                                               |
| Node-only `devshell` (`check`, `fmt`, `update-flake`) with cold process runs                             | Harmonized `devshell` categories (`build`, `dev`, `repl`) providing worktree-local warm nREPL daemons (`repl`, `repl-nrepl`, `repl-eval`, `repl-test`, `repl-bb`, `repl-cljs`, `repl-cherry`, `repl-stop`), `cljfmt` + `prettier` via `nix fmt`, and offline `nix flake check` parity across tracks |
| Single `packages.default` Nix output                                                                     | `packages.{ts,clj,clj-native,cherry}` (`packages.default` aliasing `packages.ts` until cross-track live sign-off) with identical package layout and hot-swappable `chrome.storage.local` console history                                                                                            |

**Scope:** Refactor and multi-runtime parity architecture · Targets `spec/`, `conformance/`, `impl/ts/`, `impl/clj/`, `impl/cherry/`, `scripts/dev/`, `flake.nix`, `dev/`, `nix/`, and `docs/` · Hard constraints: 100% protocol `2` wire and CLI exit-code parity across tracks, strict MV3 CSP compliance (zero `eval`, zero inline `<script>`, zero remote assets), compile/lint-time `never-focus` enforcement in every track, worktree-isolated ephemeral REPL ports, and offline reproducible `nix flake check`.

## Desired state

- `spec/` owns single-source-of-truth JSON and template artifacts (`identity.json`, `layout.json`, `protocol-schema.json`, `public/manifest.json`, `public/console.html`, `applescript/*.applescript`, and `vectors/*.json`) loaded by every track and the Home Manager module without duplicating field lists, defaults, or identifiers in code.
- Three peer tracks under `impl/` implement the identical pure-core module decomposition (`protocol`, `json-logic`, `state`, `query`, `compile-apply`, `run-steps`, `history`, `connection`, `router`, `claim`, `discover`, `review-queue-core`) and expose a dev-only `eval-core` NDJSON harness on `stdin`/`stdout`:
  - **`impl/ts/` (`packages.ts`):** TypeScript, `valibot`, Preact hooks, Bulma v1, CodeMirror 6, Node 26, and `esbuild`.
  - **`impl/clj/` (`packages.clj` and `packages.clj-native`):** portable `.cljc` core with Malli schemas, Babashka host and CLI (plus a single multicall GraalVM `native-image` binary in `packages.clj-native`), `shadow-cljs` (`:esm` `:advanced`) service worker and Replicant pure-data Hiccup console UI, and a zero-import Squint `form-check` function.
  - **`impl/cherry/` (`packages.cherry`):** Cherry (`.cljs` persistent data structures compiled directly to ES modules with zero JVM), Reagami Hiccup/atom console UI, zero-import Squint `form-check`, Node 26 host and CLI, and `esbuild`.
- `conformance/` (written once in Babashka with `clojure.test` and `org.clojure/test.check`) runs black-box CLI, native-host, extension-bundle, `node:vm` `hasUnsubmittedForm`, `docs/protocol.md`, and `README.md` checks against any built package, plus generative differential fuzzing asserting `(= ts-out clj-out cherry-out)` across all `eval-core` operations.
- Static `never-focus` and `CHROME_EDGES` boundaries are enforced in `impl/ts/` by `tsc` + `never-focus.test.ts` and in `impl/clj/` + `impl/cherry/` by custom `.clj-kondo/hooks/` AST rules (plus a minimal 15-method `chrome_externs.js` for Closure `:advanced`).
- `dev/flake-module.nix` enables `clojureRepl` (`nix-dev-modules` / `clojure-repl-nix`), `treefmt.programs.cljfmt`, and `analysisShell` (`["clojure" "typescript"]`), exposing harmonized `numtide/devshell` commands for the three-loop warm-REPL workflow (worktree-local `.nrepl-port` / `.bb-nrepl-port` / `.cherry-nrepl-port` + `http://localhost` console UI harnesses for live HMR and browser nREPL outside MV3's `chrome-extension://` CSP).

### Check

- `nix flake check` builds `packages.{ts,clj,clj-native,cherry}`, runs `programs`, `typecheck`, `kondo`, `clj-skill`, `home-manager-module`, `treefmt` (`nixfmt`, `cljfmt`, `prettier`), and passes `conformance-{ts,clj,clj-native,cherry}` plus differential `test.check` fuzzing completely offline.
- `nix-store --query --requisites "$(nix eval --raw .#devShells.aarch64-darwin.default.drvPath)"` contains none of `self.packages.*`, keeping `nix develop` instant across source edits.
- Starting `repl-nrepl`, `repl-bb`, `repl-cljs`, or `repl-cherry` inside a linked git worktree binds `127.0.0.1:0`, writes its port file strictly inside that worktree root, executes `repl-eval` / `repl-test` in milliseconds, and tears down cleanly via `repl-stop`.
- Live verification in Google Chrome and Brave passes `docs/checks-by-hand.md` for each track and confirms hot-swapping unpacked extensions preserves `chrome.storage.local` command history.

## Scope boundaries

### Non-Goals

- **Protocol `2` wire changes or host-side sweep daemons:** protocol `2` remains fixed as specified in `docs/protocol.md` and [Query and apply rewrite](../Query%20and%20apply%20rewrite/_0-overview.md).
- **Scittle, `nbb`, or Jank production tracks:** Scittle cannot run an MV3 service worker, `nbb` misses `<50ms` CLI startup while overlapping Babashka and Cherry, and Jank (`ClojureNative`) remains pre-beta (`0.1-alpha`) without `nixpkgs` packaging; Jank stays a future local-track addition once stabilized on `aarch64-darwin`.
- **Forcing artificial cross-language anti-idioms:** TypeScript keeps static branded types and `valibot` while Clojure uses Malli and `.clj-kondo` hooks; Node uses `node:net` and `parseArgs` while Babashka/JVM uses `ServerSocketChannel` and `babashka.cli`.

### Rabbit Holes

> [!WARNING]
> Do not serialize a `shadow-cljs` or `cherry-cljs` function referencing `cljs.core` into `chrome.scripting.executeScript({ func })`; Chrome evaluates `func.toString()` in isolated page frames with zero runtime scope, so `form_check.cljs` must compile via Squint with zero imports and pass the `node:vm` isolation check.
> Do not attempt `eval`-based `shadow-cljs` or Vite HMR/nREPL inside `chrome-extension://` pages; MV3 strictly blocks `'unsafe-eval'`, so run live browser REPLs against the `http://localhost` console harness wired to a fake or host-relayed Chrome edge.
> Do not rely on `BasicFileAttributes.isOther()` for Unix socket detection or structured `errno` on `ConnectException` in Babashka/GraalVM; check `S_IFSOCK` (`0140000`) on `"unix:mode"` via `NOFOLLOW_LINKS` and default ambiguous claim-socket errors to `:answered` so a live socket is never unlinked.
> Do not wrap CLI binaries in shell `makeWrapper` scripts that alter `argv[0]` / `realpath`; `declarative-tab-groups install` resolves `$out/share/declarative-tab-groups/...` from the executable's real path.

## Architecture and domains

### Multi-track topology and differential conformance

```mermaid
flowchart TB
  Spec["spec/\n(identity, layout, protocol-schema,\npublic HTML/manifest, applescript, vectors)"]
  Conf["conformance/ (Babashka)\nclojure.test + test.check"]

  subgraph Tracks["Peer Implementations (identical module map & package layout)"]
    TS["impl/ts/\nNode 26 + TypeScript + Valibot + Preact"]
    CLJ["impl/clj/\n.cljc + Malli + Babashka / GraalVM\n+ shadow-cljs + Replicant + Squint"]
    CH["impl/cherry/\nCherry ESM + Reagami + Squint\n+ Node 26 + esbuild"]
  end

  Spec --> TS
  Spec --> CLJ
  Spec --> CH
  Spec --> Conf
  Conf <-->|"AF_UNIX + framed stdio + eval-core NDJSON"| TS
  Conf <-->|"AF_UNIX + framed stdio + eval-core NDJSON"| CLJ
  Conf <-->|"AF_UNIX + framed stdio + eval-core NDJSON"| CH
```

### Track comparison matrix

| Axis                                      | Track 0 (`impl/ts/`)               | Track 1 (`impl/clj/`)                                                | Track 2 (`impl/cherry/`)                         |
| ----------------------------------------- | ---------------------------------- | -------------------------------------------------------------------- | ------------------------------------------------ |
| **Nix outputs**                           | `packages.ts` (`packages.default`) | `packages.clj` (Babashka), `packages.clj-native` (GraalVM multicall) | `packages.cherry`                                |
| **Shared core & validation**              | TypeScript + `valibot`             | Portable `.cljc` + `metosin/malli`                                   | Cherry `.cljs` + pure data validator             |
| **MV3 service worker & `form-check`**     | TS → `esbuild`                     | `shadow-cljs` `:esm` `:advanced` + Squint `form-check`               | Cherry → `esbuild` + Squint `form-check`         |
| **Console UI (`Bulma` + `CodeMirror 6`)** | Preact JSX + hooks                 | `no.cjohansen/replicant` (pure-data Hiccup MVU)                      | `reagami` (lightweight Hiccup + atoms)           |
| **Native host & CLI runtime**             | Node 26 single-file `.mjs`         | Babashka uberscript (`<30ms`) & GraalVM binary (`<15ms`)             | Node 26 single-file `.mjs`                       |
| **`never-focus` static guard**            | `tsc` + `never-focus.test.ts`      | `.clj-kondo/hooks/` + 15-method `chrome_externs.js`                  | `.clj-kondo/hooks/` + runtime `narrow-tab-strip` |

### Harmonized three-loop REPL & `devshell` workflow

| Loop                          | Cadence                            | Devshell commands (`menu`)                                                            | Purpose                                                                                     |
| ----------------------------- | ---------------------------------- | ------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------- |
| **Inner (warm REPL)**         | Every edit (sub-second)            | `repl`, `repl-nrepl`, `repl-eval`, `repl-test`, `repl-bb`, `repl-cljs`, `repl-cherry` | Worktree-local ephemeral nREPL daemons + `localhost` console UI HMR                         |
| **Middle (async checkpoint)** | Every ~5–10 edits or symbol rename | `lint`, `conformance --fast`                                                          | Non-blocking clean-process `tsc`, `clj-kondo`, and targeted conformance checks              |
| **Outer (pre-PR gate)**       | Before commit / PR push            | `fmt`, `conformance --all`, `check`, `repl-stop`                                      | Full cold `nix fmt`, all-track differential fuzzing, `nix flake check`, and daemon teardown |

### Domains

| Domain                               | Owns                                                                                                                                                             | Overview                                                                                                |
| ------------------------------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------- |
| 01 Shared spec and TS layout         | `spec/` extraction (`identity`, `layout`, `protocol-schema`, `public`, `applescript`, `vectors`), `impl/ts/` modularization, and TS `eval-core` NDJSON shim      | [01 Shared spec and TS layout](01%20Shared%20spec%20and%20TS%20layout/_0-overview.md)                   |
| 02 Harmonized Nix and REPL workflow  | `clj-nix` + JDK/Babashka/Node toolchain pinning, `cljfmt` + `analysisShell`, `clojureRepl` integration, and worktree-local `repl-*` / `devshell` commands        | [02 Harmonized Nix and REPL workflow](02%20Harmonized%20Nix%20and%20REPL%20workflow/_0-overview.md)     |
| 03 Clojure conformance suite         | Babashka black-box CLI/host/bundle/doc conformance runner and `test.check` generative differential `eval-core` fuzzer                                            | [03 Clojure conformance suite](03%20Clojure%20conformance%20suite/_0-overview.md)                       |
| 04 Track 1 Clojure Babashka and CLJS | `impl/clj/` `.cljc` + Malli core, `.clj-kondo` `never-focus` hooks, Babashka + GraalVM multicall host/CLI, and `shadow-cljs` + Replicant + Squint browser bundle | [04 Track 1 Clojure Babashka and CLJS](04%20Track%201%20Clojure%20Babashka%20and%20CLJS/_0-overview.md) |
| 05 Track 2 Cherry and Node ESM       | `impl/cherry/` JVM-free Cherry core, Node 26 host/CLI, Reagami console UI + Squint `form-check`, and `esbuild` packaging                                         | [05 Track 2 Cherry and Node ESM](05%20Track%202%20Cherry%20and%20Node%20ESM/_0-overview.md)             |
| 06 Parity benchmarks and live gate   | Cross-track latency/RSS/bundle benchmark script, comparative architecture and REPL documentation, and live Chrome + Brave multi-track sign-off gate              | [06 Parity benchmarks and live gate](06%20Parity%20benchmarks%20and%20live%20gate/_0-overview.md)       |

- **Settled ADRs and reuse-ladder verification:** [`_1-decisions.md`](_1-decisions.md)
