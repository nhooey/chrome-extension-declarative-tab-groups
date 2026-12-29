// The real entry point refuses outside Google Chrome: the test runner that
// starts it is Node, so its parent check fails. This is the proof that the
// guard runs; nothing switches it off.

import assert from "node:assert/strict";
import { rm, stat } from "node:fs/promises";
import { join } from "node:path";
import { describe, it } from "node:test";

import {
  HOST_ENTRY,
  shortTemporaryFolder,
  startHost,
} from "../../helpers/processes.ts";

describe("the host's real entry point", () => {
  it("refuses as unsupported-browser when its parent is not Chrome or Brave", async () => {
    const folder = await shortTemporaryFolder();
    try {
      const socket = join(folder, "d", "h.sock");
      const host = startHost(socket, { entry: HOST_ENTRY });
      assert.deepEqual(await host.nextMessage(), {
        hello: { refused: "unsupported-browser" },
      });
      assert.equal(await host.nextMessage(), null);
      assert.notEqual(await host.exited, 0);
      assert.match(host.stderr(), /is neither Google Chrome nor Brave/);
      await assert.rejects(stat(join(folder, "d")), "it made no socket folder");
    } finally {
      await rm(folder, { recursive: true, force: true });
    }
  });
});
