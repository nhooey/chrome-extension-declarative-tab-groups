import assert from "node:assert/strict";
import { describe, it } from "node:test";

import { focusScript, runFocus } from "../../../src/command/focus.ts";

describe("focus", () => {
  it("strips double quotes from app names in generated AppleScript", () => {
    const script = focusScript('Google "Chrome"');
    assert.match(script, /tell application "Google Chrome"/);
  });

  it("refuses non-macOS with exit 2", async () => {
    const result = await runFocus(
      { prefix: "https://example.com/", apps: [] },
      { platform: "linux", runProcess: async () => null },
    );
    assert.equal(result.status, 2);
    assert.match(result.stderr, /macOS only/);
  });

  it("skips non-running browsers and focuses the first matching tab", async () => {
    const calls: (readonly string[])[] = [];
    const result = await runFocus(
      {
        prefix: "https://github.com/o/r/pull/12",
        apps: ["Google Chrome", "Brave Browser"],
      },
      {
        platform: "darwin",
        runProcess: async (argv) => {
          calls.push(argv);
          if (argv[0] === "pgrep") {
            return {
              exit: argv[2]?.includes("Brave Browser") ? 0 : 1,
              stdout: "",
              stderr: "",
            };
          }
          return { exit: 0, stdout: "yes\n", stderr: "" };
        },
      },
    );
    assert.equal(result.status, 0);
    assert.equal(result.stdout, "focused in Brave Browser\n");
    assert.equal(calls.length, 3);
    assert.deepEqual(calls[0], [
      "pgrep",
      "-qf",
      "/Google Chrome.app/Contents/MacOS/Google Chrome",
    ]);
    assert.deepEqual(calls[1], [
      "pgrep",
      "-qf",
      "/Brave Browser.app/Contents/MacOS/Brave Browser",
    ]);
    assert.equal(calls[2]?.[0], "osascript");
    assert.equal(calls[2]?.[3], "https://github.com/o/r/pull/12");
  });

  it("exits 1 when no running browser has a matching tab", async () => {
    const result = await runFocus(
      { prefix: "https://missing.example/", apps: ["Google Chrome"] },
      {
        platform: "darwin",
        runProcess: async (argv) =>
          argv[0] === "pgrep"
            ? { exit: 0, stdout: "", stderr: "" }
            : { exit: 0, stdout: "no\n", stderr: "" },
      },
    );
    assert.equal(result.status, 1);
    assert.match(
      result.stderr,
      /no tab starts with https:\/\/missing\.example\/ in a running one of: Google Chrome/,
    );
  });
});
