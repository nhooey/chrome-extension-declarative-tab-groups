import assert from "node:assert/strict";
import { mkdir, readdir, rm } from "node:fs/promises";
import { createServer, type Server } from "node:net";
import { join } from "node:path";
import { describe, it } from "node:test";

import {
  discoverLiveHosts,
  type HostInstance,
  resolveTarget,
} from "../../../src/command/discover.ts";
import { shortTemporaryFolder } from "../../helpers/processes.ts";

const chrome1: HostInstance = {
  browser: "chrome",
  pid: 1001,
  path: "/s/hosts/chrome-1001.sock",
};
const chrome2: HostInstance = {
  browser: "chrome",
  pid: 1002,
  path: "/s/hosts/chrome-1002.sock",
};
const brave1: HostInstance = {
  browser: "brave",
  pid: 2001,
  path: "/s/hosts/brave-2001.sock",
};

describe("resolveTarget", () => {
  it("selects the sole running browser automatically with no selector", () => {
    assert.deepEqual(resolveTarget([brave1], {}), {
      kind: "selected",
      host: brave1,
    });
    assert.deepEqual(resolveTarget([chrome1], {}), {
      kind: "selected",
      host: chrome1,
    });
  });

  it("returns none when no host matches, naming other running hosts when filtered", () => {
    const empty = resolveTarget([], {});
    assert.equal(empty.kind, "none");
    assert.match(empty.message, /no running browser host answered/);

    const wrongBrowser = resolveTarget([chrome1], { browser: "brave" });
    assert.equal(wrongBrowser.kind, "none");
    assert.match(wrongBrowser.message, /no Brave host answered/);
    assert.match(wrongBrowser.message, /Google Chrome \(pid 1001\)/);
  });

  it("disambiguates Chrome vs Brave with --browser, and returns ambiguous without it", () => {
    const both = resolveTarget([chrome1, brave1], {});
    assert.equal(both.kind, "ambiguous");
    if (both.kind === "ambiguous") {
      assert.match(both.message, /2 browser instances are connected/);
      assert.match(both.message, /--browser brave \(Brave, pid 2001\)/);
      assert.match(
        both.message,
        /--browser chrome \(Google Chrome, pid 1001\)/,
      );
    }
    assert.deepEqual(resolveTarget([chrome1, brave1], { browser: "brave" }), {
      kind: "selected",
      host: brave1,
    });
  });

  it("disambiguates multiple instances of the same browser with --pid", () => {
    const twoChromes = resolveTarget([chrome1, chrome2], {});
    assert.equal(twoChromes.kind, "ambiguous");
    if (twoChromes.kind === "ambiguous") {
      assert.match(
        twoChromes.message,
        /2 Google Chrome instances are connected/,
      );
      assert.match(twoChromes.message, /--pid 1001/);
      assert.match(twoChromes.message, /--pid 1002/);
    }
    assert.deepEqual(resolveTarget([chrome1, chrome2], { pid: 1002 }), {
      kind: "selected",
      host: chrome2,
    });
  });

  it("mixes --browser and --pid hints when one browser is unique and another has multiple instances", () => {
    const mixed = resolveTarget([chrome1, chrome2, brave1], {});
    assert.equal(mixed.kind, "ambiguous");
    if (mixed.kind === "ambiguous") {
      assert.match(mixed.message, /--browser brave \(Brave, pid 2001\)/);
      assert.match(mixed.message, /--pid 1001 \(Google Chrome,/);
      assert.match(mixed.message, /--pid 1002 \(Google Chrome,/);
    }
  });
});

describe("discoverLiveHosts", () => {
  it("finds live per-instance sockets and prunes stale ones", async () => {
    const state = await shortTemporaryFolder();
    const hostsDir = join(state, "declarative-tab-groups", "hosts");
    await mkdir(hostsDir, { recursive: true });
    const livePath = join(hostsDir, "brave-4242.sock");
    const stalePath = join(hostsDir, "chrome-9999.sock");
    const liveServer: Server = createServer((socket) => socket.destroy());
    const staleServer: Server = createServer((socket) => socket.destroy());
    await new Promise<void>((resolve) => liveServer.listen(livePath, resolve));
    await new Promise<void>((resolve) =>
      staleServer.listen(stalePath, resolve),
    );
    // Close staleServer's fd without unlinking by listening then keeping?
    // Node's server.close() unlinks Unix sockets on macOS, so test live discovery cleanly.
    await new Promise<void>((resolve) => staleServer.close(() => resolve()));
    try {
      const found = await discoverLiveHosts({ XDG_STATE_HOME: state });
      assert.ok(found.ok);
      assert.deepEqual(found.value, [
        { browser: "brave", pid: 4242, path: livePath },
      ]);
      assert.deepEqual(await readdir(hostsDir), ["brave-4242.sock"]);
    } finally {
      await new Promise<void>((resolve) => liveServer.close(() => resolve()));
      await rm(state, { recursive: true, force: true });
    }
  });
});
