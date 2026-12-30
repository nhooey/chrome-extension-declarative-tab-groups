import assert from "node:assert/strict";
import { describe, it } from "node:test";

import { handleRequest } from "../../../src/extension/commands.ts";
import {
  type ApplyRequest,
  toGroupId,
  toTabId,
} from "../../../src/protocol/index.ts";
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
const gid = (n: number) => {
  const r = toGroupId(n);
  assert.equal(r.ok, true);
  return r.value;
};

describe("apply declarative invariants", () => {
  it("is idempotent: re-applying the same patch or replace produces zero mutations", async () => {
    const start = world({
      windows: [{ id: 1, type: "normal", focused: true, tabIds: [1, 2, 3] }],
      tabs: [
        tab(1, 1, { active: true }),
        tab(2, 1, { groupId: 50, url: "https://old.example/" }),
        tab(3, 1, { pinned: false, muted: false }),
      ],
      groups: [
        {
          id: 50,
          windowId: 1,
          title: "Work",
          color: "red",
          collapsed: false,
        },
      ],
      lastFocused: 1,
    });
    const fake = fakeChrome(start);
    const services = servicesOf(fake);

    const req: ApplyRequest = {
      protocol: 2,
      command: "apply",
      changes: [
        {
          kind: "tab",
          id: tid(3),
          to: { pinned: true, muted: true, discarded: true },
        },
        {
          kind: "group",
          id: gid(50),
          mode: "replace",
          to: {
            title: "Work",
            color: "green",
            collapsed: true,
            tabs: [
              { url: "https://a.example/" },
              { url: "https://b.example/" },
            ],
          },
        },
      ],
    };

    const first = await handleRequest(services, req);
    assert.equal(first.response.ok, true);
    if (first.response.ok && first.response.command === "apply") {
      assert.equal(first.response.applied.length, 2);
      assert.equal(first.response.unchanged.length, 0);
    }

    const callsBeforeSecond = fake.calls().length;
    const second = await handleRequest(services, req);
    assert.equal(second.response.ok, true);
    if (second.response.ok && second.response.command === "apply") {
      assert.equal(second.response.applied.length, 0);
      assert.equal(second.response.unchanged.length, 2);
    }
    const mutatingCalls = fake
      .calls()
      .slice(callsBeforeSecond)
      .filter(
        (c) =>
          !c.operation.startsWith("windows.get") &&
          c.operation !== "tabGroups.query" &&
          c.operation !== "scripting.executeScript",
      );
    assert.deepEqual(mutatingCalls, []);
  });

  it("leaves untargeted tabs untouched and mutates nothing on abort", async () => {
    const start = world({
      windows: [{ id: 1, type: "normal", focused: true, tabIds: [1, 2, 3] }],
      tabs: [
        tab(1, 1, { active: true }),
        tab(2, 1, { url: "https://target.example/", lastAccessed: 500 }),
        tab(3, 1, { url: "https://untouched.example/", lastAccessed: 100 }),
      ],
      lastFocused: 1,
    });
    const fake = fakeChrome(start, { startNow: 1000 });
    const services = servicesOf(fake);

    const aborted = await handleRequest(services, {
      protocol: 2,
      command: "apply",
      onMismatch: "abort",
      changes: [
        {
          kind: "tab",
          id: tid(2),
          when: [{ "<=": [{ var: "tab.lastAccessed" }, 400] }],
          to: { discarded: true },
        },
      ],
    });
    assert.equal(aborted.response.ok, false);
    assert.deepEqual(fake.world(), start);

    const applied = await handleRequest(services, {
      protocol: 2,
      command: "apply",
      changes: [{ kind: "tab", id: tid(2), to: { discarded: true } }],
    });
    assert.equal(applied.response.ok, true);
    assert.equal(fake.world().tabs.find((t) => t.id === 2)?.discarded, true);
    assert.equal(fake.world().tabs.find((t) => t.id === 3)?.discarded, false);
  });
});
