---
state: approved
needs:
  - cross-track-benchmarks-and-docs
  - live-browser-multi-track-verification-gate
---

# Parity benchmarks and live gate

Owns empirical side-by-side benchmarking (`ts` vs. Babashka `clj` vs. GraalVM `clj-native` vs. `cherry`), comparative architecture and warm-REPL documentation, and the final live Chrome and Brave multi-track verification gate.

## Desired state

- A `benchmark` devshell command measures CLI cold-start latency, native-host idle RSS, unpacked extension and program bundle sizes, `eval-core` throughput, and cold Nix build times across all four package outputs without writing wall-clock data into any Nix `$out`.
- `docs/implementations.md`, `README.md`, `AGENTS.md`, and `docs/checks-by-hand.md` document how to switch tracks (`nix build .#ts`, `.#clj`, `.#clj-native`, `.#cherry` or `programs.declarative-tab-groups.package`), how the three tracks compare structurally, and how to run the harmonized three-loop warm-REPL workflow.
- Live Google Chrome and Brave verification confirms every track loads, reconciles tabs without taking focus, and shares `chrome.storage.local` console history seamlessly across track switches.

### Check

- `nix develop --command benchmark` prints a complete comparison table across `ts`, `clj`, `clj-native`, and `cherry` and exits `0`.
- `nix flake check` passes all formatting, lint, package, Home Manager, and 3-way conformance checks offline.
- `live-browser-multi-track-verification-gate` is marked `implemented` after real Chrome and Brave sign-off across tracks.

## Scope boundaries

### Non-Goals

- Adding pre-beta Jank (`ClojureNative`) builds before Jank reaches beta and lands in `nixpkgs`.

## Leaf split

- `01 Cross-track benchmarks and docs.md`: `scripts/dev/benchmark.bb` devshell command plus comparative architecture, package-switching, and warm-REPL documentation.
- `02 Live browser multi-track verification gate.md`: human checkpoint verifying `ts`, `clj`/`clj-native`, and `cherry` in live Google Chrome and Brave.
