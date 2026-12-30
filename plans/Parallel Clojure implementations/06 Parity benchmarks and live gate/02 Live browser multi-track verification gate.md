---
state: proposed
needs:
  - cross-track-benchmarks-and-docs
---

# Live browser multi-track verification gate

## Desired state

- Unpacked extensions and native hosts from `packages.ts`, `packages.clj`, `packages.clj-native`, and `packages.cherry` load cleanly in both Google Chrome and Brave with zero manifest, DevTools, or MV3 Content Security Policy errors.
- Each track passes the `query`, `apply` (`patch`, `replace`, `discarded: true`, `onMismatch: "abort"`, `--dry-run`), unsubmitted-form protection, `review-queue`, `never-focus`, and `console.html` (Preact, Replicant, and Reagami) scenarios in `docs/checks-by-hand.md`.
- Switching the installed package symlink across `ts` → `clj` → `cherry` and reloading the extension preserves existing `chrome.storage.local` command history entries and renders them identically in every console UI.

### Check

- Every scenario in `docs/checks-by-hand.md` passes in live Google Chrome and Brave across all tracks.
- Explicit operator sign-off is recorded (including whether `packages.default` remains `packages.ts` or flips to `packages.clj` / `packages.clj-native`) before closing `plans/Parallel Clojure implementations/`.
