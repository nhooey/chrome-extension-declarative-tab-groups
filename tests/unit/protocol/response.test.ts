import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  encode,
  failure,
  parseResponse,
  PROTOCOL_VERSION,
  validateResponse,
} from "../../../src/protocol/index.ts";

describe("protocol v2 response validation", () => {
  it("accepts meta and full query responses", () => {
    const meta = validateResponse({
      protocol: 2,
      ok: true,
      command: "query",
      capturedAt: 1000,
      extension: "0.1.0",
      browser: { name: "Google Chrome", version: "158.0.0.0" },
    });
    assert.equal(meta.ok, true);

    const full = validateResponse({
      protocol: 2,
      ok: true,
      command: "query",
      capturedAt: 1000,
      extension: "0.1.0",
      browser: { name: "Brave", version: "158.0.0.0" },
      windows: [
        {
          kind: "window",
          id: 1,
          focused: false,
          activeTabId: 10,
          groupCount: 1,
          tabCount: 2,
          items: [
            {
              kind: "group",
              id: 50,
              windowId: 1,
              title: "Reading",
              color: "blue",
              collapsed: false,
              tabCount: 1,
              tabs: [
                {
                  kind: "tab",
                  id: 10,
                  windowId: 1,
                  groupId: 50,
                  index: 0,
                  url: "https://example.com/",
                  pendingUrl: null,
                  title: "Example",
                  active: true,
                  pinned: false,
                  discarded: false,
                  frozen: false,
                  autoDiscardable: true,
                  audible: false,
                  muted: false,
                  status: "complete",
                  lastAccessed: 999,
                  form: "clean",
                },
              ],
            },
          ],
        },
      ],
    });
    assert.equal(full.ok, true);
  });

  it("accepts apply responses and failures with mismatches", () => {
    const apply = validateResponse({
      protocol: 2,
      ok: true,
      command: "apply",
      dryRun: false,
      applied: [
        { index: 0, kind: "tab", id: 10, newId: 11, detail: "discarded" },
      ],
      unchanged: [{ index: 1, kind: "tab", id: 12 }],
      skipped: [
        {
          index: 2,
          kind: "tab",
          id: 13,
          reason: "unsubmitted-form",
          message: "tab holds an unsubmitted form",
        },
      ],
      failed: [],
      loading: 0,
    });
    assert.equal(apply.ok, true);

    const err = failure("precondition-failed", "aborted", [
      {
        scope: "require",
        index: 0,
        reason: "precondition-failed",
        message: "require rule #0 evaluated to false",
        failedRuleIndex: 0,
      },
    ]);
    const roundTrip = parseResponse(encode(err).slice(0, -1));
    assert.deepEqual(roundTrip, { ok: true, value: err });
  });

  it("reports unsupported-protocol for protocol 1 responses and internal for malformed ones", () => {
    const old = validateResponse({ protocol: 1, ok: true, command: "status" });
    assert.equal(old.ok, false);
    if (!old.ok) {
      assert.equal(old.error.protocol, PROTOCOL_VERSION);
      assert.equal(old.error.error.code, "unsupported-protocol");
    }

    const bad = validateResponse({
      protocol: 2,
      ok: true,
      command: "apply",
      dryRun: false,
    });
    assert.equal(bad.ok, false);
    if (!bad.ok) {
      assert.equal(bad.error.error.code, "internal");
    }
  });
});
