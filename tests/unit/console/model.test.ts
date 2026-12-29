import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  countByFilter,
  filterEntries,
  formatDuration,
  formatIdleAge,
  formatRelativeAge,
  matchesFilter,
  matchesSearch,
} from "../../../src/console/model.ts";
import type { HistoryEntry } from "../../../src/extension/history.ts";
import { PROTOCOL_VERSION, toTabId } from "../../../src/protocol/index.ts";

const tabId = (n: number) => {
  const branded = toTabId(n);
  if (!branded.ok) {
    throw new Error(branded.error);
  }
  return branded.value;
};

const queryEntry: HistoryEntry = {
  id: "1",
  at: 1_700_000_000_000,
  durationMs: 12,
  source: "native-host",
  request: {
    protocol: PROTOCOL_VERSION,
    command: "query",
    depth: "tabs",
    meta: { caller: "inspector", reason: "Check open tabs" },
  },
  responsePreview: { ok: true },
  responseTruncated: false,
  summary: {
    headline: "query (tabs) · 1 window, 0 groups, 2 tabs",
    status: "ok",
    counts: { windows: 1, groups: 0, tabs: 2 },
    affectedTabs: [],
  },
};

const applyOkEntry: HistoryEntry = {
  id: "2",
  at: 1_700_000_060_000,
  durationMs: 1450,
  source: "console",
  request: {
    protocol: PROTOCOL_VERSION,
    command: "apply",
    meta: { caller: "tab-sweeper", reason: "Discard idle docs" },
    changes: [{ kind: "tab", id: tabId(42), to: { discarded: true } }],
  },
  responsePreview: { ok: true },
  responseTruncated: false,
  summary: {
    headline: "apply · applied 1",
    status: "ok",
    counts: { applied: 1, unchanged: 0, skipped: 0, failed: 0 },
    affectedTabs: [
      {
        id: 42,
        title: "API Reference",
        url: "https://docs.example.com/api",
        action: "discarded",
        transitions: ["discarded: false → true"],
      },
    ],
  },
};

const applySkippedEntry: HistoryEntry = {
  id: "3",
  at: 1_700_000_120_000,
  durationMs: 85,
  source: "native-host",
  request: {
    protocol: PROTOCOL_VERSION,
    command: "apply",
    changes: [{ kind: "tab", id: tabId(99), to: null }],
  },
  responsePreview: { ok: true },
  responseTruncated: false,
  summary: {
    headline: "apply · 1 skipped",
    status: "ok",
    counts: { applied: 0, unchanged: 0, skipped: 1, failed: 0 },
    affectedTabs: [
      {
        id: 99,
        title: "Compose Draft",
        url: "https://mail.example.com/compose",
        action: "skipped",
        reason: "unsubmitted-form",
      },
    ],
  },
};

const abortedEntry: HistoryEntry = {
  id: "4",
  at: 1_700_000_180_000,
  durationMs: 9,
  source: "native-host",
  request: {
    protocol: PROTOCOL_VERSION,
    command: "apply",
    onMismatch: "abort",
    changes: [],
  },
  responsePreview: { ok: false },
  responseTruncated: false,
  summary: {
    headline: "apply aborted · require rule 0 evaluated to false",
    status: "aborted",
    counts: {},
    affectedTabs: [],
  },
};

describe("console model: filtering, search, and formatting", () => {
  const entries = [abortedEntry, applySkippedEntry, applyOkEntry, queryEntry];

  it("classifies entries into Mutations, Failures & Skips, All, and Queries", () => {
    assert.equal(matchesFilter(queryEntry, "queries"), true);
    assert.equal(matchesFilter(queryEntry, "mutations"), false);
    assert.equal(matchesFilter(applyOkEntry, "mutations"), true);
    assert.equal(matchesFilter(applyOkEntry, "problems"), false);
    assert.equal(matchesFilter(applySkippedEntry, "problems"), true);
    assert.equal(matchesFilter(abortedEntry, "problems"), true);
    assert.deepEqual(countByFilter(entries), {
      mutations: 3,
      problems: 2,
      all: 4,
      queries: 1,
    });
  });

  it("searches across caller, reason, tab titles, URLs, and transitions", () => {
    assert.equal(matchesSearch(applyOkEntry, ""), true);
    assert.equal(matchesSearch(applyOkEntry, "TAB-SWEEPER"), true);
    assert.equal(matchesSearch(applyOkEntry, "docs.example.com"), true);
    assert.equal(matchesSearch(applySkippedEntry, "unsubmitted-form"), true);
    assert.equal(matchesSearch(queryEntry, "docs.example.com"), false);
    assert.deepEqual(
      filterEntries(entries, "mutations", "Compose").map((e) => e.id),
      ["3"],
    );
    assert.deepEqual(filterEntries([], "all", "anything"), []);
  });

  it("formats relative ages, tab idle ages, and durations cleanly", () => {
    const now = 1_700_000_000_000;
    assert.equal(formatRelativeAge(now, now), "now");
    assert.equal(formatRelativeAge(now + 5_000, now), "now");
    assert.equal(formatRelativeAge(now - 30_000, now), "30 sec. ago");
    assert.equal(formatRelativeAge(now - 12 * 60_000, now), "12 min. ago");
    assert.equal(formatRelativeAge(now - 5 * 3_600_000, now), "5 hr. ago");
    assert.equal(formatRelativeAge(now - 3 * 86_400_000, now), "3 days ago");

    assert.equal(formatIdleAge(undefined, now), null);
    assert.equal(formatIdleAge(null, now), null);
    assert.equal(formatIdleAge(now - 15_000, now), "idle <1m");
    assert.equal(formatIdleAge(now - 45 * 60_000, now), "idle 45m");
    assert.equal(formatIdleAge(now - 30 * 3_600_000, now), "idle 1d");
    assert.equal(formatIdleAge(now - 72 * 3_600_000, now), "idle 3d");

    assert.equal(formatDuration(-5), "0ms");
    assert.equal(formatDuration(42.4), "42ms");
    assert.equal(formatDuration(1450), "1.4s");
  });
});
