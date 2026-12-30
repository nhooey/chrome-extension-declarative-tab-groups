import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  appendHistory,
  createHistoryEntry,
  MAX_HISTORY_ENTRIES,
  parseStoredHistory,
  summarizeApply,
  summarizeQuery,
  truncateResponse,
} from "../../../src/extension/history.ts";
import {
  failure,
  type QueryRequest,
  type QuerySuccess,
} from "../../../src/protocol/index.ts";

describe("pure command history", () => {
  const sampleQuery: QueryRequest = {
    protocol: 2,
    command: "query",
    depth: "meta",
  };
  const sampleMetaResponse: QuerySuccess = {
    protocol: 2,
    ok: true,
    command: "query",
    capturedAt: 1000,
    extension: "0.2.0",
    browser: { name: "Brave", version: "158.0.0.0" },
  };

  it("caps the ring buffer at MAX_HISTORY_ENTRIES without mutating input", () => {
    const start = Array.from({ length: MAX_HISTORY_ENTRIES }, (_, i) =>
      createHistoryEntry({
        id: `old-${i}`,
        at: i,
        durationMs: 1,
        source: "native-host",
        request: sampleQuery,
        response: sampleMetaResponse,
        summary: summarizeQuery(sampleQuery, sampleMetaResponse),
      }),
    );
    const fresh = createHistoryEntry({
      id: "newest",
      at: 9999,
      durationMs: 5,
      source: "console",
      request: sampleQuery,
      response: sampleMetaResponse,
      summary: summarizeQuery(sampleQuery, sampleMetaResponse),
    });
    const next = appendHistory(start, fresh);
    assert.equal(next.length, MAX_HISTORY_ENTRIES);
    assert.equal(next[0]?.id, "newest");
    assert.equal(start[0]?.id, "old-0");
    assert.equal(next.at(-1)?.id, `old-${MAX_HISTORY_ENTRIES - 2}`);
  });

  it("truncates oversized query responses into a bounded preview", () => {
    const hugeTabs = Array.from({ length: 400 }, (_, i) => ({
      kind: "tab" as const,
      url: `https://example.com/${"x".repeat(60)}/${i}`,
      title: `Tab ${i}`,
    }));
    const huge: QuerySuccess = {
      ...sampleMetaResponse,
      windows: [{ kind: "window", items: hugeTabs }],
    };
    const { preview, truncated } = truncateResponse(huge);
    assert.equal(truncated, true);
    assert.deepEqual(preview, {
      protocol: 2,
      ok: true,
      command: "query",
      capturedAt: 1000,
      extension: "0.2.0",
      browser: { name: "Brave", version: "158.0.0.0" },
      truncated: true,
      windows: 1,
      groups: 0,
      tabs: 400,
    });
  });

  it("summarizes aborted and dry-run apply runs cleanly", () => {
    const aborted = summarizeApply(
      { protocol: 2, command: "apply", changes: [] },
      failure("precondition-failed", "1 precondition failed"),
      [],
    );
    assert.equal(aborted.status, "aborted");
    assert.match(aborted.headline, /apply aborted/);

    const dry = summarizeApply(
      { protocol: 2, command: "apply", dryRun: true, changes: [] },
      {
        protocol: 2,
        ok: true,
        command: "apply",
        dryRun: true,
        applied: [{ index: 0, kind: "tab", id: 1 }],
        unchanged: [],
        skipped: [],
        failed: [],
        loading: 0,
      },
      [],
    );
    assert.equal(dry.status, "dry-run");
    assert.match(dry.headline, /would apply 1/);
  });

  it("filters malformed stored entries safely", () => {
    assert.deepEqual(parseStoredHistory(null), []);
    assert.deepEqual(parseStoredHistory(["bad", { id: 1 }]), []);
    const valid = createHistoryEntry({
      id: "ok",
      at: 1,
      durationMs: 2,
      source: "native-host",
      request: sampleQuery,
      response: sampleMetaResponse,
      summary: summarizeQuery(sampleQuery, sampleMetaResponse),
    });
    assert.equal(parseStoredHistory([valid, { bad: true }]).length, 1);
  });
});
