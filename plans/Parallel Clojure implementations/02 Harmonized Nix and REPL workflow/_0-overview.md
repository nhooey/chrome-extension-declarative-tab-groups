---
state: implemented
needs:
  - unified-flake-toolchains-and-formatters
  - worktree-warm-repls-and-devshell-commands
---

# Harmonized Nix and REPL workflow

Owns pinning shared Node, JDK, Clojure, Babashka, and `clj-nix` toolchains across `flake.nix` and `dev/`, enabling polyglot formatting (`nixfmt`, `cljfmt`, `prettier`) and static analysis (`analysisShell`), and wiring a harmonized worktree-local warm-REPL and `numtide/devshell` command surface via `nix-dev-modules` and `clojure-repl-nix`.

## Desired state

- `flake.nix` and `dev/flake-module.nix` share pinned `nodejs_26`, headless JDK, `clojure.override { jdk = pinnedJdk; }`, `babashka`, and `clj-nix` (`deps-lock.json`) alongside `pkgs.importNpmLock` (`package-lock.json`).
- `nix fmt` formats Nix (`nixfmt`), Clojure/ClojureScript (`cljfmt`), and TypeScript/TSX/CSS/HTML/JSON/Markdown/YAML (`prettier`), while `devshells.analysis` includes both `"clojure"` (`clj-kondo`, `clojure-lsp`) and `"typescript"` (`biome`, `oxlint`) presets.
- `devshells.default` enables `clojureRepl` (`repl`, `repl-nrepl`, `repl-eval`, `repl-test`, `clj-skill`, `tests-junit`) and adds sorted `(category, name)` commands under `build`, `dev`, and `repl` (`repl-bb`, `repl-cljs`, `repl-cherry`, `repl-stop`), keeping `devshells.default` completely free of compiled `self.packages.*` derivations.

### Check

- `nix flake check` passes `treefmt`, `plans`, `clj-skill`, and `dev-flake-input-shadowing` offline.
- `nix-store --query --requisites "$(nix eval --raw .#devShells.aarch64-darwin.default.drvPath)"` lists zero `declarative-tab-groups` package derivations.
- Each `repl*` command binds `127.0.0.1:0`, writes its ephemeral port file strictly in the active worktree root, and cleans up on `repl-stop` or exit.

## Scope boundaries

### Non-Goals

- Implementing `conformance/` test suites or track runtime code (owned by Domains `03`–`05`).

## Leaf split

- `01 Unified flake toolchains and formatters.md`: add `clj-nix`, pin `jdk`/`clojure`/`babashka`/`nodejs`, enable `cljfmt` and `plansCheck`, and expand `analysisShell` to `["clojure" "typescript"]`.
- `02 Worktree warm REPLs and devshell commands.md`: enable `clojureRepl`, author standalone `scripts/dev/*` wrappers, wire harmonized `build`/`dev`/`repl` devshell commands, and gitignore ephemeral REPL state.
