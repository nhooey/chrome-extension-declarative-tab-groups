# Implementations

This repository maintains three parallel implementations of protocol `2` across four Nix packages (`ts`, `clj`, `clj-native`, and `cherry`), all verified against one shared `spec/` contract and one Babashka `conformance/` suite.
`packages.default` remains aliased to `packages.ts` until live browser verification across all tracks completes.

## Shared contract (`spec/` and `conformance/`)

Every track consumes the same language-agnostic registries, static extension assets, AppleScript templates, and canonical test vectors under `spec/`.

- **`spec/identity.json`:** pins `nativeHostName` and the fixed `extensionId` (`hgooabdnifmafojdaabifdnombnflfii`) so Chrome and Brave treat every track as the same extension identity.
- **`spec/layout.json`:** defines package install paths and macOS native-messaging host directories for Google Chrome and Brave.
- **`spec/protocol-schema.json`:** declares protocol `2` version, commands, error codes, refusals, colors, depths, modes, mismatch policies, node kinds, form states, tab statuses, skip reasons, field registries, mutable fields, clearable defaults, and length limits.
- **`spec/public/manifest.json` and `spec/public/console.html`:** define the shared Manifest V3 extension manifest and console shell document.
- **`spec/applescript/*.applescript`:** store standalone AppleScript templates for `which`, `wake`, and `focus`.
- **`spec/vectors/*.json`:** hold canonical input/output vectors executed against every track's `eval-core` harness.
- **`conformance/`:** runs black-box CLI, native-host, MV3 bundle, `node:vm` `hasUnsubmittedForm`, `docs/protocol.md`, `README.md`, and `org.clojure/test.check` generative differential checks against whichever package derivation is passed to `checks.conformance-*`.
- **`.clj-kondo/hooks/dtg/never_focus.clj`:** enforces designated `js/chrome` edges (`dtg.extension.background`, `dtg.console.main`) and rejects `:active`, `:highlighted`, or truthy `:focused` arguments on `tab-strip` calls across both Clojure tracks.

Because protocol `2` is a plain JSON wire contract over `AF_UNIX` sockets and stdio native-messaging frames, any track's CLI and host interoperate with any track's browser extension.

## Side-by-side module map

| Layer                      | TypeScript (`impl/ts/src/`)                                                                                                         | Clojure / Babashka / CLJS (`impl/clj/src/dtg/`)                                                                                            | Cherry / Node ESM (`impl/cherry/src/dtg/`)                                                                                                                             |
| -------------------------- | ----------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Spec and JSON bridge       | `protocol/constants.ts`, `protocol/schema.ts`                                                                                       | `spec_macros.cljc`, `json.cljc`                                                                                                            | `spec_data.mjs`, `json.cljs`                                                                                                                                           |
| Protocol `2` validation    | `protocol/{check,request,response,envelope,line,types,index}.ts`                                                                    | `protocol.cljc`                                                                                                                            | `protocol.cljs`                                                                                                                                                        |
| JsonLogic evaluator        | `protocol/json-logic.ts`                                                                                                            | `json_logic.cljc`                                                                                                                          | `json_logic.cljs`                                                                                                                                                      |
| Browser state and query    | `extension/{state,query}.ts`                                                                                                        | `state.cljc`, `query.cljc`                                                                                                                 | `state.cljs`, `query.cljs`                                                                                                                                             |
| Apply compiler             | `extension/{steps,compile-apply}.ts`                                                                                                | `steps.cljc`, `compile_apply.cljc`                                                                                                         | `steps.cljs`, `compile_apply.cljs`                                                                                                                                     |
| History and connection     | `extension/{history,connection}.ts`                                                                                                 | `history.cljc`, `connection.cljc`                                                                                                          | `history.cljs`, `connection.cljs`                                                                                                                                      |
| Unsubmitted form check     | `extension/form-check.ts`                                                                                                           | `impl/shared/form_check.cljs` (via `squint-cljs`)                                                                                          | `impl/shared/form_check.cljs` (via `squint-cljs`)                                                                                                                      |
| Extension worker edge      | `extension/{identity,browser,tab-strip,read-state,run-steps,queue,commands,service-worker,background}.ts`                           | `extension/{identity,browser,macros,narrow_tab_strip,read_state,run_steps,queue,commands,service_worker,background}.cljs`                  | `extension/{identity,browser,narrow_tab_strip,read_state,run_steps,queue,commands,service_worker,background}.cljs`                                                     |
| Console UI model and shell | `console/{model,actions,editor,feed,tree,main}.ts{,x}`, `console/console.css`                                                       | `console/{model,actions,editor,feed,tree,view,main,dev_fake}.cljs`, `console/console.css`                                                  | `console/{model,actions,editor,feed,tree,view,reagami_hiccup,main,dev_fake}.cljs`, `console/dev_mode.mjs`, `console/console.css`                                       |
| Host pure core             | `host/{lines,router}.ts`, `command/discover.ts`                                                                                     | `lines.cljc`, `router.cljc`, `discover.cljc`                                                                                               | `lines.cljs`, `router.cljs`, `discover.cljs`                                                                                                                           |
| Host I/O shell             | `host/{frame,socket-path,guard,claim,host,main}.ts`                                                                                 | `host/{frame,socket_path,guard,claim,host,spec,unix_fs,main}.clj`                                                                          | `host/{frame,socket_path,guard,claim,host,main}.cljs`                                                                                                                  |
| CLI pure core              | `command/{review-queue-core,install-plan}.ts`                                                                                       | `review_queue_core.cljc`, `command/install_plan.clj`                                                                                       | `review_queue_core.cljs`, `command/install_plan.cljs`                                                                                                                  |
| CLI I/O shell              | `command/{arguments,help,output,run,main,version,layout,install,applescript,applescript-templates,which,focus,edn,review-queue}.ts` | `main.clj`, `command/{arguments,discover,fast_entry,focus,help,install,layout,main,output,review_queue,run,version,which,applescript}.clj` | `command/{arguments,edn,focus,help,install,layout,main,output,review_queue,run,which,applescript,applescript_templates}.cljs`, `command/applescript_templates_raw.mjs` |
| `eval-core` harness        | `impl/ts/scripts/eval-core.ts`                                                                                                      | `eval_core.cljc`                                                                                                                           | `eval_core.cljs`, `impl/cherry/scripts/eval-core.mjs`                                                                                                                  |
| Host test launcher         | `impl/ts/tests/helpers/launch-host.ts`                                                                                              | `impl/clj/test/dtg/launch_host.clj`                                                                                                        | `impl/cherry/scripts/launch-host.mjs`                                                                                                                                  |

## Track trade-offs

| Dimension                  | `ts` (Node + TypeScript)                | `clj` (Babashka + `shadow-cljs`)                                                 | `clj-native` (GraalVM + `shadow-cljs`)           | `cherry` (Cherry + Node ESM)                                     |
| -------------------------- | --------------------------------------- | -------------------------------------------------------------------------------- | ------------------------------------------------ | ---------------------------------------------------------------- |
| Local CLI and host runtime | Node 26 ES modules bundled by `esbuild` | Babashka multicall uberscript (SCI)                                              | GraalVM `native-image` multicall binary          | Node 26 ES modules compiled from Cherry and bundled by `esbuild` |
| Runtime dependencies       | `nodejs_26` only                        | `babashka` plus `malli` jars in uberscript                                       | Self-contained native binary (no JDK at runtime) | `nodejs_26` only (JVM-free build and runtime)                    |
| Extension compilation      | `esbuild` (`chrome126`)                 | `shadow-cljs` `:target :esm` `:optimizations :advanced` with `chrome_externs.js` | Same `shadow-cljs` extension as `clj`            | Cherry compiler plus `esbuild` (`chrome126`)                     |
| Console UI paradigm        | Preact JSX hooks                        | Replicant pure-data Hiccup MVU                                                   | Same Replicant console as `clj`                  | Reagami Hiccup with atoms                                        |
| Schema validation          | Valibot                                 | Closed `metosin/malli` schemas                                                   | Closed `metosin/malli` schemas                   | Spec-driven pure JS/CLJS validators                              |
| Form-check isolation       | Plain TS `hasUnsubmittedForm`           | `impl/shared/form_check.cljs` via `squint-cljs`                                  | `impl/shared/form_check.cljs` via `squint-cljs`  | `impl/shared/form_check.cljs` via `squint-cljs`                  |
| REPL ergonomics            | TypeScript watch + `node --test`        | Warm Babashka nREPL + `shadow-cljs` live console harness                         | Shares `clj` REPL; GraalVM compile is batch-only | Warm Cherry nREPL + `127.0.0.1` console dev harness              |
| Live benchmarks            | Run `nix develop --command benchmark`   | Run `nix develop --command benchmark`                                            | Run `nix develop --command benchmark`            | Run `nix develop --command benchmark`                            |

All three UI tracks share `spec/public/console.html`, `bulma/css/bulma.min.css`, CodeMirror 6 (`basicSetup`, JSON linting, and `oneDark`), and the identical `chrome.storage.local` command history schema.
Measure current warm-cache CLI latency, spawned host idle RSS, extension/program byte sizes, and `eval-core` throughput on your machine with:

```sh
nix develop --command benchmark
```

The `benchmark` command resolves `.#ts`, `.#clj`, `.#clj-native`, and `.#cherry` lazily via `nix build --no-link --print-out-paths` so `devshells.default` carries zero compiled package derivations.

## Selecting a track

Build any track independently inside the devshell (`build-ts`, `build-clj`, `build-clj-native`, `build-cherry`) or with `nix build`:

```sh
nix build .#ts
nix build .#clj
nix build .#clj-native
nix build .#cherry
```

With Home Manager, set `programs.declarative-tab-groups.package` to the track derivation you want:

```nix
programs.declarative-tab-groups = {
  enable = true;
  package = inputs.declarative-tab-groups.packages.${pkgs.stdenv.hostPlatform.system}.clj;
};
```

Without Home Manager, install the chosen package attribute into your Nix profile and re-run `declarative-tab-groups install` so the host manifests and extension symlink repoint to the new store path.
After switching tracks, reload the extension card at `chrome://extensions` (or `brave://extensions`).

## Warm-REPL workflow

Enter `nix develop` to expose the harmonized three-loop REPL workflow alongside `clojureRepl` commands provided by `nix-dev-modules`:

- **`repl` and `repl-nrepl`:** start or attach to the JVM Clojure REPL configured with `-M:dev:test`.
- **`repl-eval` and `repl-test`:** evaluate expressions or run targeted Clojure tests against the running JVM nREPL without cold-start latency.
- **`repl-bb`:** start a worktree-local Babashka nREPL server on `127.0.0.1:0` and record its port in `.bb-nrepl-port` and PID in `.bb-nrepl.pid`.
- **`repl-cljs`:** stage console assets into `dist/clj/dev-www` and start `shadow-cljs watch service-worker console` with a `localhost` Replicant console harness.
- **`repl-cherry`:** start a worktree-local Cherry nREPL server on `127.0.0.1:0` (writing `.cherry-nrepl-port` and `.cherry-nrepl.pid`) alongside `impl/cherry/scripts/dev-harness.mjs` for live Reagami console work.
- **`repl-stop`:** stop worktree-local REPL servers tracked by `.nrepl-port`, `.bb-nrepl-port`, `.cherry-nrepl-port`, `.bb-nrepl.pid`, and `.cherry-nrepl.pid` and remove those files.

Because every browser REPL runs on `127.0.0.1` against a fake Chrome edge, Manifest V3's ban on `'unsafe-eval'` in `extension_pages` and service workers stays intact in production manifests.
