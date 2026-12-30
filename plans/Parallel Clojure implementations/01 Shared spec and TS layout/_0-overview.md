---
state: implemented
needs:
  - shared-spec-registries-and-templates
  - modularize-typescript-track-and-eval-shim
---

# Shared spec and TS layout

Owns extracting language-agnostic protocol constants, field registries, static extension HTML/manifest assets, AppleScript templates, and canonical test vectors into `spec/`, reorganizing the TypeScript baseline under `impl/ts/`, and exposing an `eval-core` NDJSON dev harness for differential testing.

## Desired state

- `spec/` is the sole owner of `identity.json`, `layout.json`, `protocol-schema.json`, `public/manifest.json`, `public/console.html`, `applescript/*.applescript`, and `vectors/*.json`.
- `impl/ts/` builds the exact unpacked extension and bundled Node programs as `packages.ts` (`packages.default`) while reading shared constants, templates, and static assets from `spec/`.
- `impl/ts/scripts/eval-core.ts` evaluates pure protocol, JsonLogic, query, apply-compilation, history, connection, router, discovery, and review-queue operations over newline-delimited JSON on `stdin`/`stdout`.

### Check

- `npm run typecheck`, `npm test`, and `nix flake check` pass against `impl/ts/` and `spec/` with zero behavioral regressions.
- Piping `spec/vectors/*.json` cases into `node impl/ts/scripts/eval-core.ts` returns deterministic JSON responses matching every expected vector.

## Scope boundaries

### Non-Goals

- Adding Clojure toolchains, `clj-nix`, or `conformance/` runners (owned by `harmonized-nix-and-repl-workflow-goal` and `clojure-conformance-suite-goal`).

## Leaf split

- `01 Shared spec registries and templates.md`: extract `identity.json`, `layout.json`, `protocol-schema.json`, `public/{manifest.json,console.html}`, `applescript/*.applescript`, and baseline `vectors/*.json` into `spec/`.
- `02 Modularize TypeScript track and eval shim.md`: move TypeScript sources, scripts, and white-box tests under `impl/ts/`, expose `packages.ts`, and add `impl/ts/scripts/eval-core.ts`.
