---
state: proposed
needs:
  - automated-flake-and-package-verification
---

# Live browser verification gate

## Desired state

- The rebuilt unpacked extension loads cleanly in both Google Chrome and Brave with zero manifest or CSP warnings and connects to the native-messaging host.
- `declarative-tab-groups status`, `query` (at `meta`, `windows`, `groups`, and `tabs` depths with `fields`, `where`, and `--caller`/`--reason`), `apply --dry-run`, `apply` tab discarding with `lastAccessed` JsonLogic guards, `onMismatch: "abort"` zero-mutation behavior, unsubmitted-form protection, and group `replace` (`review-queue`) all succeed without raising or focusing any browser window.
- Clicking the extension toolbar icon opens or reuses `console.html` in both Google Chrome and Brave, streams live agent commands with human-readable summaries and per-tab titles/URLs, and successfully runs Re-run, Dry-run, Edit copy (with live CodeMirror + `validateRequest` lint diagnostics), Reopen closed tab, JSONL export, and the Live Tree Inspector.

### Check

- Every scenario in `docs/checks-by-hand.md` passes in both Google Chrome and Brave with zero DevTools console or CSP errors.
- Explicit operator confirmation is recorded before closing the plan (`Plan: close: Query and apply rewrite`).
