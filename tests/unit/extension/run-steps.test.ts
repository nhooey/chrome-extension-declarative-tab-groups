import assert from "node:assert/strict";
import { describe, it } from "node:test";

import { handleRequest } from "../../../src/extension/commands.ts";
import { STEP_KINDS } from "../../../src/extension/steps.ts";
import { toTabId } from "../../../src/protocol/index.ts";
import {
  fakeChrome,
  servicesOf,
  tab,
  world,
} from "../../helpers/fake-chrome.ts";

const tid = (n: number) => {
  const r = toTabId(n);
  assert.equal(r.ok, true);
  return r.value;
};

describe("runSteps execution & drift handling", () => {
  it("pins STEP_KINDS to strictly non-focusing steps", () => {
    assert.deepEqual(STEP_KINDS, [
      "create-window",
      "open-tab",
      "update-tab",
      "move-tab",
      "group-tabs",
      "ungroup-tabs",
      "update-group",
      "close-tabs",
      "wait-for-load",
      "discard-tab",
    ]);
  });

  it("records replacement newId when Chromium reassigns tab.id on discard", async () => {
    const start = world({
      windows: [{ id: 1, type: "normal", focused: true, tabIds: [1, 2] }],
      tabs: [tab(1, 1, { active: true }), tab(2, 1)],
      lastFocused: 1,
      nextId: 500,
    });
    const fake = fakeChrome(start, { replaceIdOnDiscard: true });
    const { response, summary } = await handleRequest(servicesOf(fake), {
      protocol: 2,
      command: "apply",
      changes: [{ kind: "tab", id: tid(2), to: { discarded: true } }],
    });
    assert.equal(response.ok, true);
    if (response.ok && response.command === "apply") {
      assert.equal(response.applied[0]?.id, 2);
      assert.equal(response.applied[0]?.newId, 500);
    }
    assert.equal(summary.affectedTabs[0]?.newId, 500);
  });

  it("retries Chrome drag refusals and succeeds once dragging ends", async () => {
    const start = world({
      windows: [{ id: 1, type: "normal", focused: true, tabIds: [1, 2] }],
      tabs: [tab(1, 1, { active: true }), tab(2, 1)],
      lastFocused: 1,
    });
    const fake = fakeChrome(start, { dragRefusals: 2 });
    const { response } = await handleRequest(servicesOf(fake), {
      protocol: 2,
      command: "apply",
      changes: [{ kind: "tab", id: tid(2), to: { discarded: true } }],
    });
    assert.equal(response.ok, true);
    if (response.ok && response.command === "apply") {
      assert.equal(response.applied.length, 1);
    }
  });

  it("reports busy when drag refusal exceeds DRAG_RETRY_MS", async () => {
    const start = world({
      windows: [{ id: 1, type: "normal", focused: true, tabIds: [1, 2] }],
      tabs: [tab(1, 1, { active: true }), tab(2, 1)],
      lastFocused: 1,
    });
    const fake = fakeChrome(start, { dragUntil: 10_000 });
    const { response } = await handleRequest(servicesOf(fake), {
      protocol: 2,
      command: "apply",
      changes: [{ kind: "tab", id: tid(2), to: { discarded: true } }],
    });
    assert.equal(response.ok, true);
    if (response.ok && response.command === "apply") {
      assert.equal(response.failed[0]?.code, "busy");
    }
  });

  it("records mid-flight tab disappearance as skipped: gone without aborting sibling changes", async () => {
    let removedMidFlight = false;
    const start = world({
      windows: [{ id: 1, type: "normal", focused: true, tabIds: [1, 2, 3] }],
      tabs: [tab(1, 1, { active: true }), tab(2, 1), tab(3, 1)],
      lastFocused: 1,
    });
    const fake = fakeChrome(start, {
      before: (op, w) => {
        if (op === "tabs.discard" && !removedMidFlight) {
          removedMidFlight = true;
          return {
            ...w,
            tabs: w.tabs.filter((t) => t.id !== 2),
            windows: w.windows.map((win) => ({
              ...win,
              tabIds: win.tabIds.filter((id) => id !== 2),
            })),
          };
        }
        return w;
      },
    });
    const { response } = await handleRequest(servicesOf(fake), {
      protocol: 2,
      command: "apply",
      changes: [
        { kind: "tab", id: tid(2), to: { discarded: true } },
        { kind: "tab", id: tid(3), to: { discarded: true } },
      ],
    });
    assert.equal(response.ok, true);
    if (response.ok && response.command === "apply") {
      assert.equal(response.skipped[0]?.id, 2);
      assert.equal(response.skipped[0]?.reason, "gone");
      assert.equal(response.applied[0]?.id, 3);
    }
  });

  it("waits for newly opened tabs when waitForLoad is true and reports still-loading count on timeout", async () => {
    const start = world({
      windows: [{ id: 1, type: "normal", focused: true, tabIds: [1] }],
      tabs: [tab(1, 1, { active: true })],
      lastFocused: 1,
    });
    const fake = fakeChrome(start, {
      loadMs: (u) => (u.includes("slow") ? 60_000 : 100),
    });
    const { response } = await handleRequest(servicesOf(fake), {
      protocol: 2,
      command: "apply",
      waitForLoad: true,
      changes: [
        { kind: "tab", to: { url: "https://fast.example/" } },
        { kind: "tab", to: { url: "https://slow.example/" } },
      ],
    });
    assert.equal(response.ok, true);
    if (response.ok && response.command === "apply") {
      assert.equal(response.applied.length, 2);
      assert.equal(response.loading, 1);
    }
  });
});
