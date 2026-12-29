---
state: implemented
needs:
  - extension-engine-goal
  - host-and-cli-goal
  - command-console-ui-goal
touches:
  - scripts/check-programs.sh
  - scripts/package.ts
  - dev/flake-module.nix
  - tests/e2e/install-process.test.ts
  - tests/nix/home-manager-module.nix
observed-commit: 80d95ee
---

# Automated flake and package verification

## Observed state

Packaging scripts, `dev/flake-module.nix` (`treefmt` includes for `*.tsx`), and flake checks currently build and validate the protocol `1` layout without `src/console/`.

## Desired state

- `dev/flake-module.nix` formats `*.tsx` via Prettier alongside `*.ts`, and offline `importNpmLock` builds all `devDependencies` (including `preact` and CodeMirror 6) cleanly inside the Nix sandbox.
- `scripts/package.ts`, `scripts/check-programs.sh` (expecting `"unsupported-browser"` refusal outside Chrome/Brave), `tests/e2e/install-process.test.ts`, and `tests/nix/home-manager-module.nix` validate the unpacked extension (`manifest.json`, `service-worker.js`, `console.html`, `console.css`, `console.js`) and protocol `2` programs.
- `npm run typecheck`, `npm test`, `npm run build`, `nix fmt`, and `nix flake check` all pass cleanly.

### Check

- `npm run typecheck` exits `0` across all six TypeScript project configs.
- `npm test` exits `0` with all unit and e2e suites green.
- `nix flake check` exits `0`, confirming `package`, `programs`, `typecheck`, `tests`, `home-manager-module`, and `treefmt`.

## Transition

1. Add `*.tsx` to `extraPrettierIncludes` in `dev/flake-module.nix` and verify `scripts/package.ts`, `scripts/check-programs.sh`, `tests/e2e/install-process.test.ts`, and `tests/nix/home-manager-module.nix` match the protocol `2` + console extension bundle.
2. Run `nix fmt`, `npm run typecheck`, `npm test`, and `nix flake check` and fix any remaining formatting, lockfile, or packaging mismatches.
