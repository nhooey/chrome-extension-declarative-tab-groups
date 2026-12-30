---
state: implemented
touches:
  - spec/identity.json
  - spec/layout.json
  - spec/protocol-schema.json
  - spec/public/manifest.json
  - spec/public/console.html
  - spec/applescript/
  - spec/vectors/
  - nix/modules/home-manager/default.nix
  - tests/nix/home-manager-module.nix
  - src/protocol/constants.ts
  - src/protocol/schema.ts
  - src/extension/identity.ts
  - src/command/layout.ts
  - src/command/applescript-templates.ts
observed-commit: 90c1f2b
---

# Shared spec registries and templates

## Observed state

Extension identity (`src/extension/identity.json`), package layout (`src/command/layout.json`), AppleScript templates (`src/command/applescript/`), static extension HTML/manifest (`public/`), and protocol `2` field vocabularies (`src/protocol/{constants,schema}.ts`) live scattered inside TypeScript directories with no shared language-agnostic vector corpus.

## Desired state

- `spec/` holds `identity.json`, `layout.json`, `protocol-schema.json` (version, commands, error codes, refusals, colors, depths, modes, mismatch policies, node kinds, form states, tab statuses, skip reasons, per-node field lists, mutable fields, clearable defaults, and string length bounds), `public/{manifest.json,console.html}`, `applescript/*.applescript`, and `vectors/*.json`.
- TypeScript modules and `nix/modules/home-manager/default.nix` derive their constants, install paths, and templates directly from `spec/` without duplicating literal sets.

### Check

- `tsc` confirms literal union types derived from `spec/protocol-schema.json` (`as const` assertions or generated/checked types) stay narrow and exhaustive.
- `nix flake check` passes `home-manager-module`, `typecheck`, `tests`, and `package`.

## Transition

1. Move `identity.json`, `layout.json`, `public/{manifest.json,console.html}`, and `applescript/*.applescript` into `spec/` and update `nix/modules/home-manager/default.nix`, `tests/nix/home-manager-module.nix`, and TypeScript loaders to point at `spec/`.
2. Extract protocol `2` vocabularies and field/default tables into `spec/protocol-schema.json` and wire `src/protocol/constants.ts` and `src/protocol/schema.ts` to validate and re-export them with narrow literal types.
3. Capture canonical JSON input/output vectors under `spec/vectors/` covering protocol validation, JsonLogic evaluation, `query`, `compileApply`, `history`, `connection`, `router`, `discover`, and `review-queue`.
