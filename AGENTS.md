# declarative-tab-groups

A Google Chrome and Brave extension, a native-messaging host, a CLI (`declarative-tab-groups`), and a toolbar-opened command console (`console.html`) that let local programs query and declaratively reconcile browser windows, tab groups, and tabs over protocol `2` without taking focus, on macOS.

## Layout

- `flake.nix`: consumer packages (`packages.ts`, aliased by `packages.default`; `packages.clj` Babashka uberscript + `shadow-cljs` extension; `packages.clj-native` GraalVM multicall binary + `shadow-cljs` extension; `packages.cherry` JVM-free Cherry + Reagami + Node 26 ESM package) and Home Manager module, delegating contributor devShells, formatter, and checks to the `dev/` `flake-parts` partition.
- `dev/flake.nix`, `dev/flake.lock`, `dev/flake-module.nix`: development-only `flake-parts` partition (`devshell`, `nix-dev-modules`, `clojureRepl`, `treefmt-nix`), pinned shared toolchains (`nodejs_26`, `jdk21_headless`, `clojure`, `babashka`, `clj-nix` `deps-lock`), devShells (`default` and `analysis`), formatter (`nixfmt`, `cljfmt`, `prettier`), and checks.
- `deps.edn`, `bb.edn`, `deps-lock.json`: Clojure/ClojureScript/test dependency declarations and `clj-nix` offline lockfile (`:dev`, `:test`, `:kaocha`, `:cljs`).
- `scripts/dev/`: standalone devshell scripts backing `build`, `dev`, and worktree-local warm-REPL `repl` commands (`benchmark.bb`, `build-track.sh`, `conformance.sh`, `lint.sh`, `update-deps.sh`, `repl-bb.sh`, `repl-cljs.sh`, `repl-cherry.sh`, `repl-stop.sh`).
- `scripts/run-npm-script.sh`: build command for checks that run an npm script.
- `scripts/check-conformance.sh`: build command for `checks.conformance-*`, running the Babashka black-box and generative differential conformance suite offline.
- `scripts/check-programs.sh`: build command for the `programs` check, verifying `--help`, `--version`, `impl/ts/scripts/check-host-manifest.ts`, `install --dry-run` on macOS, and host refusal (`unsupported-browser`) outside Chrome and Brave.
- `nix/modules/home-manager/default.nix`: `homeManagerModules.default`, installing the command and symlinks through `home.file` using `spec/layout.json` and `spec/identity.json`.
- `tests/nix/home-manager-module.nix`: `home-manager-module` check evaluating the Home Manager module with `lib.evalModules`.
- `package.json`, `package-lock.json`: Node package written in TypeScript that Node runs by stripping types; all dependencies are `devDependencies` (TypeScript, Node/Chrome types, `esbuild`, `valibot`, `cherry-cljs`, `squint-cljs`, and `shadow-cljs`, plus `preact`, `reagami`, `bulma`, `codemirror`/`@codemirror/*`, `pretty-ms`, and `shell-quote` bundled strictly into `console.js`/`console.css`).
- `impl/ts/tsconfig.base.json` and per-target projects enforcing strict API boundaries:
  - `impl/ts/tsconfig.json`: tests and `impl/ts/scripts/`, with Node types.
  - `impl/ts/src/protocol/tsconfig.json`: protocol module, Web APIs only (no Node, no Chrome).
  - `impl/ts/src/extension/tsconfig.json`: extension service worker, Web APIs and Chrome types (no Node, no DOM/UI libs).
  - `impl/ts/src/console/tsconfig.json`: command console Preact UI (`jsx: "react-jsx"`, `jsxImportSource: "preact"`), DOM and Chrome types.
  - `impl/ts/src/host/tsconfig.json` and `impl/ts/src/command/tsconfig.json`: native host and CLI, Node types.
- `impl/ts/scripts/build.ts`: `buildExtension` (unpacked extension: `manifest.json`, `service-worker.js`, `console.html`, `console.css`, `console.js`) and `buildPrograms` (single-file `.mjs` CLI and native host).
- `impl/ts/scripts/package.ts`: `layOutPackage`, assembling the Nix package layout and host manifest.
- `impl/ts/scripts/check-host-manifest.ts`: `hostManifestProblems` and `packageProblems`.
- `impl/ts/scripts/eval-core.ts`: dev-only NDJSON `stdin`/`stdout` harness exposing `dispatchEvalOp` for cross-track vector and differential testing.
- `spec/`: shared language-agnostic registries, static extension assets, AppleScript templates, and canonical test vectors:
  - `identity.json`: `nativeHostName` and fixed `extensionId`.
  - `layout.json`: package install paths and macOS browser native-messaging host directories.
  - `protocol-schema.json`: protocol `2` version, commands, error codes, refusals, colors, depths, modes, mismatch policies, node kinds, form states, tab statuses, skip reasons, field registries, mutable fields, clearable defaults, and length limits.
  - `public/manifest.json`: Manifest V3 manifest (`incognito: "not_allowed"`, fixed RSA public `key`, `action`, `storage`, `alarms`, `nativeMessaging`, `scripting`, `tabGroups`, `tabs`).
  - `public/console.html`: toolbar-opened command console document loading the esbuild-bundled `console.css` and `console.js`.
  - `applescript/*.applescript`: standalone AppleScript templates loaded from source and inlined at bundle time.
  - `vectors/*.json`: canonical JSON input/output vectors verified against pure core modules.
- `impl/ts/src/protocol/`: pure functional protocol `2` module shared by the extension, console, host, and CLI (`constants.ts`, `schema.ts`, `json-logic.ts`, `types.ts`, Valibot schemas in `check.ts`/`request.ts`/`response.ts`/`envelope.ts`, `line.ts`, `index.ts`).
- `impl/ts/tests/unit/protocol/`: protocol unit tests including `docs.test.ts` validating every fenced `json` example in `docs/protocol.md`, `spec-parity.test.ts` checking `spec/protocol-schema.json`, and `vectors.test.ts` executing `spec/vectors/*.json` directly and via `eval-core.ts`.
- `impl/ts/src/extension/`: extension service worker modules (only `background.ts` reads the `chrome` global; everything else takes narrowed Chrome interfaces for deterministic unit tests):
  - `identity.ts`: `NATIVE_HOST_NAME`, `EXTENSION_ID`, `extensionIdFromKey`.
  - `browser.ts`: `supportedBrand`, `isSupportedBrowser`, `browserVersion`, `browserInfo`.
  - `tab-strip.ts`: narrowed `TabStrip` interface (`windows.getAll`, `windows.create` with `focused: false` only, `tabs.create` with `active: false` only, `tabs.update` excluding `active`/`highlighted`, `tabs.move`, `tabs.group`, `tabs.ungroup`, `tabs.remove`, `tabs.discard`, `tabGroups.*`, `scripting.executeScript` for `hasUnsubmittedForm`), `Clock`, `within`, and `Edge`.
  - `state.ts` and `read-state.ts`: canonical `BrowserState` snapshot and `observeBrowser` (with `metaOnly` fast path and selective form checking).
  - `query.ts`: pure `evaluateQuery` (depth truncation, field projection, JsonLogic `where` filtering, empty-container pruning) and `queryNeedsForms`.
  - `steps.ts`, `compile-apply.ts`, `run-steps.ts`: pure `compileApply` (`require`, per-change `when`, `abort`/`skip`, `patch`/`replace`, `dryRun`, symbolic refs, discard-last ordering) and step executor `runSteps`.
  - `history.ts`: pure capped ring buffer (`MAX_HISTORY_ENTRIES = 200`), `truncateResponse`, and plain-English `summarizeQuery` / `summarizeApply`.
  - `form-check.ts`: `hasUnsubmittedForm` (zero closures/imports for Chrome serialization) and `tabFormState`.
  - `queue.ts`: single serialized FIFO `createQueue` (cap 100) for all `query` and `apply` requests from native port and console.
  - `commands.ts`: `handleRequest` (90-second deadline + abort signal + file-URL permission guard + `query` / `apply` dispatch).
  - `connection.ts`, `service-worker.ts`, `background.ts`: pure native-port state machine, service worker orchestration (native port + console runtime messages + history persistence + `chrome.action.onClicked` console opener), and entry point.
- `impl/ts/src/console/`: toolbar-opened command console UI (Bulma v1 + Preact + CodeMirror 6, bundled strictly into `dist/extension/console.{js,css}`):
  - `model.ts` and `actions.ts`: pure filtering, search, native `Intl.RelativeTimeFormat` / `pretty-ms` formatting, dry-run derivation, `shell-quote` CLI rendering, JSONL export, templates, and node snippet builders.
  - `console.css`, `css.d.ts`, `editor.tsx`, `feed.tsx`, `tree.tsx`, `main.tsx`: minimal CodeMirror height CSS layered over `bulma/css/bulma.min.css`, Preact components, and Chrome edge wiring.
- `impl/ts/src/host/`: native-messaging host (`frame.ts`, `lines.ts`, `socket-path.ts`, `guard.ts`, `router.ts`, `claim.ts`, `host.ts`, `main.ts`).
- `impl/ts/src/command/`: `declarative-tab-groups` CLI (`arguments.ts`, `discover.ts`, `help.ts`, `output.ts`, `run.ts`, `main.ts`, `version.ts`, `layout.ts`, `install-plan.ts`, `install.ts`, `applescript.ts`, `applescript-templates.ts`, `which.ts`, `focus.ts`, `edn.ts`, `review-queue-core.ts`, `review-queue.ts`).
- `impl/ts/tests/`: unit tests under `impl/ts/tests/unit/{protocol,extension,console,host,command}/`, end-to-end process tests under `impl/ts/tests/e2e/`, helpers under `impl/ts/tests/helpers/`, and fixtures under `impl/ts/tests/fixtures/`.
- `tests/nix/home-manager-module.nix`: `home-manager-module` check evaluating the Home Manager module with `lib.evalModules`.
- `conformance/src/dtg/conformance/`: Babashka black-box CLI, native-host, MV3 bundle, `node:vm` `hasUnsubmittedForm`, `docs/protocol.md`, `README.md`, and `org.clojure/test.check` generative differential conformance suite (`unix_socket.clj`, `framing.clj`, `config.clj`, `eval_pool.clj`, `generators.clj`, `cli_test.clj`, `host_test.clj`, `bundle_and_docs_test.clj`, `differential_test.clj`, `runner.clj`).
- `impl/shared/form_check.cljs`: standalone zero-import unsubmitted-form check compiled via `squint-cljs` (`--elide-imports`) so Chrome can serialize `hasUnsubmittedForm` into isolated page frames without ClojureScript runtime scope.
- `impl/clj/src/dtg/`, `impl/clj/shadow-cljs.edn`, `impl/clj/externs/chrome_externs.js`, `impl/clj/scripts/`, and `impl/clj/test/dtg/`: portable pure `.cljc` core modules (`spec_macros.cljc`, `json.cljc`, `protocol.cljc`, `json_logic.cljc`, `state.cljc`, `query.cljc`, `steps.cljc`, `compile_apply.cljc`, `history.cljc`, `connection.cljc`, `lines.cljc`, `router.cljc`, `discover.cljc`, `review_queue_core.cljc`, `eval_core.cljc`) backed by `spec/protocol-schema.json` and closed `metosin/malli` schemas, Java NIO `AF_UNIX` host and CLI (`host/`, `command/`, `main.clj`), `shadow-cljs` (`:target :esm`, `:optimizations :advanced`) MV3 extension (`extension/`) against a minimal 15-operation `chrome_externs.js`, Replicant pure-data Hiccup + CodeMirror 6 console UI and `localhost` fake-Chrome REPL harness (`console/`), plus `clojure.test` vector, host/CLI, and hook suites.
- `impl/cherry/src/dtg/` and `impl/cherry/scripts/`: JVM-free Cherry `.cljs` pure core (`protocol.cljs`, `json_logic.cljs`, `state.cljs`, `query.cljs`, `steps.cljs`, `compile_apply.cljs`, `history.cljs`, `connection.cljs`, `lines.cljs`, `router.cljs`, `discover.cljs`, `review_queue_core.cljs`, `eval_core.cljs`), Node 26 `AF_UNIX` host and CLI (`host/`, `command/`), `esbuild`-bundled MV3 service worker (`extension/`), and Reagami Hiccup/atom + CodeMirror 6 console UI and `127.0.0.1` dev harness (`console/`, `scripts/dev-harness.mjs`).
- `.clj-kondo/`: `config.edn` and `hooks/dtg/never_focus.clj` enforcing designated `js/chrome` edges (`dtg.extension.background`, `dtg.console.main`) and forbidding `:active`, `:highlighted`, or truthy `:focused` arguments on `tab-strip` calls.
- `docs/`: `protocol.md` (protocol `2` reference validated by `docs.test.ts` and `bundle_and_docs_test.clj`), `implementations.md` (side-by-side module map, trade-offs, track selection, and warm-REPL workflow), and `checks-by-hand.md` (live browser verification checklist, including multi-track switching).
- `plans/`: declarative plan graph files validated by `plans check --strict`.
- `.agents/skills.yaml` and `.agents/skills/*.preferences.md`: repository AI skills and preferences.

## Style

The TypeScript is functional: pure functions over `readonly` values, with no classes, no enums, no `any`, and no mutation of inputs; I/O stays in the named edge modules.
Local accumulators inside a single pure function are permitted where recursion would risk stack overflow or repeated copying.

## Minimum Chrome version

`manifest.json` requires Chrome 126 or later (for `URL.parse`, CSS `light-dark()`, 30-second reconnect alarms, and module service workers).
esbuild targets Chrome 126.

## Build and test

Enter the dev shell with `nix develop` (or `nix develop .#analysis` for structural analysis) and run `npm ci` once to install development dependencies.

- `npm test`: runs all unit and e2e tests under `node --test`.
- `npm run typecheck`: type-checks every `tsconfig*.json` project.
- `npm run build`: writes the unpacked extension (`manifest.json`, `service-worker.js`, `console.html`, `console.css`, `console.js`) to `dist/extension/` and the bundled CLI and host to `dist/programs/`.
- `nix build`: builds the default TypeScript package (`bin/declarative-tab-groups`, `libexec/declarative-tab-groups-host`, `share/declarative-tab-groups/extension/`, `share/declarative-tab-groups/native-messaging-host/`); pass `.#clj`, `.#clj-native`, or `.#cherry` for alternate tracks, and select them via `programs.declarative-tab-groups.package` or `declarative-tab-groups install`.
- `nix develop --command benchmark`: runs `scripts/dev/benchmark.bb` to compare warm-cache CLI startup, spawned host idle RSS, extension/program byte sizes, and `eval-core` throughput across all four tracks.
- `nix fmt`: formats Nix with `nixfmt`, Clojure/ClojureScript/EDN with `cljfmt`, and Markdown, TypeScript, TSX, CSS, HTML, JSON, and YAML with Prettier (`package-lock.json` and `deps-lock.json` excluded).
- `nix flake check`: builds the package, verifies the installed programs, runs typechecking and all tests, checks formatting, runs `clj-skill` smoke checks, and checks `dev/flake.nix` shadowing.
