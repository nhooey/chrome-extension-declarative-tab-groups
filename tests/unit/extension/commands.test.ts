import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  handleRequest,
  REQUEST_DEADLINE_MS,
} from "../../../src/extension/commands.ts";
import {
  fakeChrome,
  servicesOf,
  tab,
  world,
} from "../../helpers/fake-chrome.ts";

describe("handleRequest", () => {
  it("answers query meta and full tree cleanly", async () => {
    const fake = fakeChrome(
      world({
        windows: [{ id: 1, type: "normal", focused: true, tabIds: [1] }],
        tabs: [tab(1, 1, { active: true, url: "https://a.example/" })],
        lastFocused: 1,
      }),
    );
    const meta = await handleRequest(servicesOf(fake), {
      protocol: 2,
      command: "query",
      depth: "meta",
    });
    assert.equal(meta.response.ok, true);
    assert.match(meta.summary.headline, /query \(meta\)/);

    const full = await handleRequest(servicesOf(fake), {
      protocol: 2,
      command: "query",
    });
    assert.equal(full.response.ok, true);
    if (full.response.ok && full.response.command === "query") {
      assert.equal(full.response.windows?.length, 1);
    }
  });

  it("answers internal after REQUEST_DEADLINE_MS when Chrome hangs", async () => {
    const fake = fakeChrome(world(), { hang: () => true });
    const { response, summary } = await handleRequest(servicesOf(fake), {
      protocol: 2,
      command: "query",
    });
    assert.equal(response.ok, false);
    if (!response.ok) {
      assert.equal(response.error.code, "internal");
      assert.match(
        response.error.message,
        new RegExp(`${REQUEST_DEADLINE_MS / 1000} seconds`),
      );
    }
    assert.equal(summary.status, "error");
  });
});
