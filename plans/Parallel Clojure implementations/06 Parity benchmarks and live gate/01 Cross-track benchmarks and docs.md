---
state: implemented
needs:
  - track-1-clojure-babashka-and-cljs-goal
  - track-2-cherry-and-node-esm-goal
touches:
  - scripts/dev/benchmark.bb
  - dev/flake-module.nix
  - docs/implementations.md
  - docs/checks-by-hand.md
  - README.md
  - AGENTS.md
observed-commit: 90c1f2b
---

# Cross-track benchmarks and docs

## Observed state

Repository documentation (`README.md`, `AGENTS.md`, `docs/checks-by-hand.md`) describes only the single TypeScript implementation, and no reproducible benchmark compares CLI latency, host RSS, bundle size, and `eval-core` throughput across tracks.

## Desired state

- `scripts/dev/benchmark.bb` (exposed as `benchmark` in `devshells.default` under category `dev`) measures warm-cache CLI startup (`--version`, `--help`, `status`), spawned host idle RSS, `service-worker.js` / `console.js` / `console.css` / program byte sizes, and `eval-core` ops/sec across `packages.{ts,clj,clj-native,cherry}`, emitting a Markdown table to `stdout` (never inside Nix `$out`).
- `docs/implementations.md` documents the side-by-side module map across `impl/{ts,clj,cherry}/`, the shared `spec/` and `conformance/` contract, trade-offs observed across Node/TypeScript, Babashka/GraalVM + `shadow-cljs`/Replicant, and Cherry/Reagami, and the three-loop warm-REPL workflow (`repl`, `repl-nrepl`, `repl-eval`, `repl-test`, `repl-bb`, `repl-cljs`, `repl-cherry`, `repl-stop`).
- `README.md`, `AGENTS.md`, and `docs/checks-by-hand.md` cover selecting an alternate track (`programs.declarative-tab-groups.package` or `declarative-tab-groups install` from `.#clj` / `.#clj-native` / `.#cherry`) while passing `conformance`'s `README.md` command parser checks.

### Check

- `nix develop --command benchmark` exits `0` and prints valid Markdown metrics across all built tracks.
- `nix flake check` passes `treefmt`, `plans`, and all `conformance-*` checks (including `README.md` shell invocation validation).

## Transition

1. Write `scripts/dev/benchmark.bb` and register `benchmark` in `devshells.default.commands` (keeping `self.packages.*` out of `devshells.default` by resolving `.#<track>` lazily via `nix build --no-link --print-out-paths`).
2. Author `docs/implementations.md` and update `README.md`, `AGENTS.md`, and `docs/checks-by-hand.md` (one sentence per line, zero volatile counts).
3. Run `nix fmt` and `nix flake check` to confirm formatting and documentation-parser checks pass.
