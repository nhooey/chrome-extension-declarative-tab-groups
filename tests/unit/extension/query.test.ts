import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  evaluateQuery,
  queryNeedsForms,
} from "../../../src/extension/query.ts";
import { observeBrowser } from "../../../src/extension/read-state.ts";
import {
  fakeChrome,
  servicesOf,
  tab,
  world,
} from "../../helpers/fake-chrome.ts";

const sampleWorld = () =>
  world({
    windows: [
      { id: 1, type: "normal", focused: true, tabIds: [10, 11, 12] },
      { id: 2, type: "normal", focused: false, tabIds: [20] },
    ],
    tabs: [
      tab(10, 1, {
        active: true,
        url: "https://active.example/",
        lastAccessed: 9_900_000,
      }),
      tab(11, 1, {
        groupId: 50,
        url: "https://idle.example/",
        title: "Idle page",
        lastAccessed: 1_000_000,
      }),
      tab(12, 1, {
        groupId: 50,
        url: "https://sleeping.example/",
        discarded: true,
        lastAccessed: 1_000_000,
      }),
      tab(20, 2, {
        active: true,
        url: "https://other.example/",
        lastAccessed: 9_950_000,
      }),
    ],
    groups: [
      {
        id: 50,
        windowId: 1,
        title: "Reading",
        color: "blue",
        collapsed: false,
      },
    ],
    lastFocused: 1,
  });

describe("pure evaluateQuery", () => {
  it("supports meta, windows, groups, and tabs depths", async () => {
    const fake = fakeChrome(sampleWorld(), { startNow: 10_000_000 });
    const services = servicesOf(fake);
    const state = await observeBrowser(services, services.versions);

    const meta = evaluateQuery(state, {
      protocol: 2,
      command: "query",
      depth: "meta",
    });
    assert.equal(meta.windows, undefined);
    assert.equal(meta.browser.name, "Google Chrome");

    const wins = evaluateQuery(state, {
      protocol: 2,
      command: "query",
      depth: "windows",
    });
    assert.equal(wins.windows?.length, 2);
    assert.equal(wins.windows?.[0]?.items, undefined);
    assert.equal(wins.windows?.[0]?.tabCount, 3);

    const grps = evaluateQuery(state, {
      protocol: 2,
      command: "query",
      depth: "groups",
    });
    assert.equal(grps.windows?.[0]?.items?.length, 1);
    const onlyGroup = grps.windows?.[0]?.items?.[0];
    assert.equal(onlyGroup?.kind, "group");
    if (onlyGroup?.kind === "group") {
      assert.equal(onlyGroup.tabs, undefined);
      assert.equal(onlyGroup.tabCount, 2);
    }
  });

  it("filters tabs by relative JsonLogic idle time and prunes empty windows", async () => {
    const fake = fakeChrome(sampleWorld(), { startNow: 10_000_000 });
    const services = servicesOf(fake);
    const state = await observeBrowser(services, services.versions);

    const res = evaluateQuery(state, {
      protocol: 2,
      command: "query",
      fields: {
        window: { include: ["kind", "id"] },
        group: { include: ["kind", "id", "title"] },
        tab: { include: ["kind", "id", "url", "lastAccessed"] },
      },
      where: {
        tab: [
          { "===": [{ var: "tab.discarded" }, false] },
          {
            ">=": [
              { "-": [{ var: "now" }, { var: "tab.lastAccessed" }] },
              1_800_000,
            ],
          },
        ],
      },
    });
    assert.equal(res.windows?.length, 1);
    assert.deepEqual(Object.keys(res.windows![0]!).toSorted(), [
      "id",
      "items",
      "kind",
    ]);
    const item = res.windows![0]!.items![0]!;
    assert.equal(item.kind, "group");
    if (item.kind === "group") {
      assert.equal(item.tabs?.length, 1);
      assert.deepEqual(item.tabs![0], {
        kind: "tab",
        id: 11,
        url: "https://idle.example/",
        lastAccessed: 1_000_000,
      });
    }
  });

  it("supports exclude projections and detects when form checks are requested", async () => {
    const fake = fakeChrome(sampleWorld(), { startNow: 10_000_000 });
    const services = servicesOf(fake);
    const state = await observeBrowser(services, services.versions);

    const res = evaluateQuery(state, {
      protocol: 2,
      command: "query",
      fields: { tab: { exclude: ["pendingUrl", "muted"] } },
    });
    const firstTab = res.windows?.[0]?.items?.[0];
    assert.equal(firstTab?.kind, "tab");
    if (firstTab?.kind === "tab") {
      assert.equal(Object.hasOwn(firstTab, "pendingUrl"), false);
      assert.equal(Object.hasOwn(firstTab, "muted"), false);
      assert.equal(firstTab.url, "https://active.example/");
    }

    assert.equal(queryNeedsForms({ protocol: 2, command: "query" }), false);
    assert.equal(
      queryNeedsForms({
        protocol: 2,
        command: "query",
        fields: { tab: { include: ["id", "form"] } },
      }),
      true,
    );
  });
});
