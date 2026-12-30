---
state: implemented
needs:
  - unified-flake-toolchains-and-formatters
touches:
  - dev/flake-module.nix
  - scripts/dev/
  - .gitignore
observed-commit: 90c1f2b
---

# Worktree warm REPLs and devshell commands

## Observed state

`devshells.default` exposes only `check`, `fmt`, and `update-flake`, leaves `clojureRepl` disabled, and provides no worktree-local Babashka, `shadow-cljs`, or Cherry nREPL launchers or dependency-refresh commands.

## Desired state

- `dev/flake-module.nix` enables `clojureRepl` (`clojurePackage = clojure`, `aliases = "-M:dev:test"`, `junit = { enable = true; projectName = "declarative-tab-groups"; }`), contributing `clj-skill`, `repl`, `repl-eval`, `repl-nrepl`, `repl-test`, `tests-junit`, `clojure-lsp`, `clj-kondo`, and `checks.clj-skill`.
- Standalone scripts under `scripts/dev/` back sorted `(category, name)` commands in `devshells.default` without referencing `self.packages.*`:
  - **`build`:** `build-cherry`, `build-clj`, `build-clj-native`, `build-ts`.
  - **`dev`:** `check`, `conformance`, `fmt`, `lint`, `tests-junit`, `update-deps` (regenerating `deps-lock.json` and `package-lock.json` while unlinking `./node_modules` only when `readlink -f` starts with `/nix/store`), `update-flake`.
  - **`repl`:** `clj-skill`, `repl`, `repl-bb` (worktree-local `.bb-nrepl-port` on `127.0.0.1:0`), `repl-cherry` (worktree-local `.cherry-nrepl-port` + `http://localhost` console harness), `repl-cljs` (worktree-local `shadow-cljs` watch + `http://localhost` console harness), `repl-eval`, `repl-nrepl`, `repl-stop` (cleanly terminating all worktree-local REPL daemons and removing port files), `repl-test`.
- `.gitignore` excludes worktree-local ephemeral REPL and cache artifacts (`/.nrepl-port`, `/.bb-nrepl-port`, `/.cherry-nrepl-port`, `/.shadow-cljs/`, `/.cpcache/`, `/.clj-kondo/.cache/`).

### Check

- `nix develop --command menu` lists all commands grouped cleanly under `build`, `dev`, and `repl` with zero shadowed shell builtins.
- Starting `repl-nrepl` and `repl-bb` in a linked worktree creates `.nrepl-port` and `.bb-nrepl-port` strictly inside that worktree, `repl-eval '(+ 1 2)'` returns `3`, and `repl-stop` terminates both daemons and removes both port files.
- `nix-store --query --requisites "$(nix eval --raw .#devShells.aarch64-darwin.default.drvPath)"` excludes `self.packages.*`.

## Transition

1. Enable `clojureRepl` in `dev/flake-module.nix` using the pinned `clojure` package and Kaocha JUnit cache output.
2. Write standalone bash/Babashka scripts in `scripts/dev/` (`repl-bb.sh`, `repl-cljs.sh`, `repl-cherry.sh`, `repl-stop.sh`, `lint.sh`, `update-deps.sh`, `conformance.sh`, `build-track.sh`) that resolve the worktree root via `git rev-parse --show-toplevel` and bind `127.0.0.1:0`.
3. Register the sorted `build`, `dev`, and `repl` command entries in `devshells.default.commands` and anchor ephemeral port/cache ignores in `.gitignore`.
