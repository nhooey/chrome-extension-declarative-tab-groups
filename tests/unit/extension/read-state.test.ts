import assert from "node:assert/strict";
import { describe, it } from "node:test";

import { observeBrowser } from "../../../src/extension/read-state.ts";
import {
  fakeChrome,
  servicesOf,
  tab,
  world,
} from "../../helpers/fake-chrome.ts";

describe("observeBrowser", () => {
  it("skips window and tab queries completely when metaOnly is true", async () => {
    const fake = fakeChrome(
      world({
        windows: [{ id: 1, type: "normal", focused: true, tabIds: [1] }],
        tabs: [tab(1, 1)],
      }),
    );
    const services = servicesOf(fake);
    const state = await observeBrowser(services, services.versions, {
      metaOnly: true,
    });
    assert.deepEqual(state.windows, []);
    assert.equal(state.extension, "0.2.0");
    assert.equal(state.browser.name, "Google Chrome");
    assert.deepEqual(fake.calls(), []);
  });

  it("orders windows by id and folds contiguous grouped tabs in strip order", async () => {
    const fake = fakeChrome(
      world({
        windows: [
          { id: 20, type: "normal", focused: false, tabIds: [5] },
          { id: 10, type: "normal", focused: true, tabIds: [1, 2, 3, 4] },
          { id: 30, type: "popup", focused: false, tabIds: [6] },
        ],
        tabs: [
          tab(1, 10, { active: true }),
          tab(2, 10, { groupId: 50 }),
          tab(3, 10, { groupId: 50, discarded: true }),
          tab(4, 10, { pinned: true }),
          tab(5, 20, { active: true }),
          tab(6, 30, { active: true }),
        ],
        groups: [
          {
            id: 50,
            windowId: 10,
            title: "Docs",
            color: "blue",
            collapsed: false,
          },
        ],
        lastFocused: 10,
      }),
      { startNow: 5000 },
    );
    const services = servicesOf(fake);
    const state = await observeBrowser(services, services.versions);
    assert.deepEqual(
      state.windows.map((w) => w.id),
      [10, 20],
    );
    assert.equal(state.lastFocusedWindowId, 10);
    const win10 = state.windows[0]!;
    assert.equal(win10.activeTabId, 1);
    assert.equal(win10.groupCount, 1);
    assert.equal(win10.tabCount, 4);
    assert.deepEqual(
      win10.items.map((item) => item.kind),
      ["tab", "group", "tab"],
    );
    const grp = win10.items[1]!;
    assert.equal(grp.kind, "group");
    if (grp.kind === "group") {
      assert.deepEqual(
        grp.tabs.map((t) => t.id),
        [2, 3],
      );
    }
    assert.equal(state.byId.group["50"]?.title, "Docs");
    assert.equal(state.byId.tab["3"]?.discarded, true);
  });

  it("runs form checks only for selected targets and marks discarded/hung tabs unchecked", async () => {
    const fake = fakeChrome(
      world({
        windows: [
          { id: 1, type: "normal", focused: true, tabIds: [1, 2, 3, 4] },
        ],
        tabs: [
          tab(1, 1, { frames: [{ result: true }] }),
          tab(2, 1, { discarded: true, frames: [{ result: true }] }),
          tab(3, 1, { frames: "hang" }),
          tab(4, 1, { frames: [{ result: false }] }),
        ],
        lastFocused: 1,
      }),
    );
    const services = servicesOf(fake);
    const state = await observeBrowser(services, services.versions, {
      formTargets: () => new Set([1, 2, 3]),
    });
    assert.equal(state.byId.tab["1"]?.form, "unsubmitted");
    assert.equal(state.byId.tab["2"]?.form, "unchecked");
    assert.equal(state.byId.tab["3"]?.form, "unchecked");
    assert.equal(state.byId.tab["4"]?.form, undefined);
    const injectedTabIds = fake
      .calls()
      .filter((c) => c.operation === "scripting.executeScript")
      .map((c) => (c.args[0] as { target: { tabId: number } }).target.tabId);
    assert.deepEqual(injectedTabIds.toSorted(), [1, 3]);
  });
});
