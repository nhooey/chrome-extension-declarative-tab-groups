---
state: implemented
needs:
  - modularize-typescript-track-and-eval-shim
touches:
  - flake.nix
  - flake.lock
  - dev/flake.nix
  - dev/flake.lock
  - dev/flake-module.nix
  - deps.edn
  - deps-lock.json
  - bb.edn
observed-commit: 90c1f2b
---

# Unified flake toolchains and formatters

## Observed state

`flake.nix` and `dev/flake-module.nix` provision only `pkgs.nodejs_26`, `treefmt` lacks `cljfmt`, `analysisShell` lists only `"typescript"`, and no `deps.edn`, `bb.edn`, or `clj-nix` `deps-lock.json` exists.

## Desired state

- `flake.nix` adds `clj-nix` (`inputs.nixpkgs.follows = "nixpkgs"`), pins a single headless JDK (`pinnedJdk`) shared by `clojure`, `clj-nix`, and `dev/`, and provides `pkgs.babashka` and `pkgs.nodejs_26`.
- Root `deps.edn`, `bb.edn`, and `deps-lock.json` declare and lock shared Clojure/ClojureScript/test dependencies (`org.clojure/clojure`, `org.clojure/clojurescript`, `org.clojure/test.check`, `metosin/malli`, `no.cjohansen/replicant`, `thheller/shadow-cljs`, `lambdaisland/kaocha`, `nrepl/nrepl`, `cider/cider-nrepl`) for offline Nix builds.
- `dev/flake-module.nix` enables `treefmt.programs.cljfmt.enable = true` and sets `nixDevModules.analysisShell.languages = [ "clojure" "typescript" ]`.

### Check

- `nix fmt` formats `.nix`, `.clj`, `.cljc`, `.cljs`, `.edn`, `.ts`, `.tsx`, `.css`, `.html`, `.json`, `.yaml`, and `.md` files with zero warnings.
- `nix develop .#analysis --command clj-kondo --version` and `nix develop .#analysis --command clojure-lsp --version` succeed offline.

## Transition

1. Add `clj-nix` to `flake.nix` (ordered alphabetically after `nixpkgs`, `flake-parts`, `systems` per `nix-flakes` input rules) and hoist `pinnedJdk` and `clojure = pkgs.clojure.override { jdk = pinnedJdk; }`.
2. Create root `deps.edn` and `bb.edn` with `:dev`, `:test`, and `:shadow-cljs` aliases, and generate `deps-lock.json` with `clj-nix#deps-lock`.
3. Enable `treefmt.programs.cljfmt` and add `"clojure"` to `nixDevModules.analysisShell.languages` in `dev/flake-module.nix`.
