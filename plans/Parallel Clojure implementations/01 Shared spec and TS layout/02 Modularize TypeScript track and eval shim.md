---
state: implemented
needs:
  - shared-spec-registries-and-templates
touches:
  - impl/ts/
  - src/
  - scripts/
  - tests/
  - tsconfig.json
  - tsconfig.base.json
  - package.json
  - flake.nix
  - dev/flake-module.nix
observed-commit: 90c1f2b
---

# Modularize TypeScript track and eval shim

## Observed state

TypeScript sources (`src/`), build scripts (`scripts/`), and tests (`tests/`) occupy the repository root as the sole implementation, `flake.nix` exposes only `packages.default`, and no standalone `stdin`/`stdout` harness exposes pure core functions to external test runners.

## Desired state

- All TypeScript sources, `tsconfig*.json` projects, build/package scripts, and TS-specific white-box tests (`never-focus`, fake-Chrome async `runSteps`) live cleanly under `impl/ts/` while reading shared assets from `../../spec/`.
- `flake.nix` exports `packages.ts` and aliases `packages.default = packages.ts` with zero change to the installed output tree (`bin/`, `libexec/`, `share/`).
- `impl/ts/scripts/eval-core.ts` reads NDJSON `{ op, input }` lines on `stdin` and writes deterministic JSON `{ ok, result }` lines on `stdout` for every pure core subsystem (`validate-request`, `validate-response`, `validate-envelope`, `json-logic`, `query`, `compile-apply`, `history`, `connection`, `router`, `discover`, `review-queue`).

### Check

- `nix build .#ts` and `nix build` produce identical store layouts passing `scripts/check-host-manifest.ts` and `programs`.
- Running `node impl/ts/scripts/eval-core.ts` over every file in `spec/vectors/*.json` exits `0` with 100% matching outputs.

## Transition

1. Relocate `src/`, TS `scripts/`, `tsconfig*.json`, and TS tests into `impl/ts/`, updating `package.json` scripts, `flake.nix` `lib.fileset.unions`, and `dev/flake-module.nix` paths in lockstep.
2. Export `packages.ts` alongside `packages.default = packages.ts` in `flake.nix`.
3. Implement `impl/ts/scripts/eval-core.ts` as a thin NDJSON dispatcher over the pure modules in `impl/ts/src/` and verify it against `spec/vectors/*.json`.
