---
state: approved
needs:
  - automated-flake-and-package-verification
  - live-browser-verification-gate
---

# Verification

Owns full automated verification (`npm run typecheck`, `npm test`, `nix fmt`, `nix flake check`) and the human sign-off gate verifying live Google Chrome and Brave behavior including the command console UI.

## Desired state

- Every automated build, format, typecheck, unit, e2e, package, program, and Home Manager check passes cleanly offline on the Nix flake.
- Live verification confirms `query`, `apply`, `discard`, `patch`/`replace`, `abort`/`skip`, unsubmitted-form protection, `never-focus`, and the toolbar-opened `console.html` activity feed, replay, and tree inspector in both Google Chrome and Brave.

### Check

- `nix flake check` exits `0` with zero formatting diffs and zero skipped test suites.
- `live-browser-verification-gate` is marked `implemented` after real Chrome and Brave checks pass.

## Scope boundaries

### Non-Goals

- Implementing downstream process-monitor plugins or external discard policies.

## Leaf split

- `01 Automated flake and package verification.md`: run full typecheck, tests, build, packaging, Home Manager module evaluation, and offline `nix flake check`.
- `02 Live browser verification gate.md`: human checkpoint verifying the reloaded unpacked extension and command console in real Google Chrome and Brave.
