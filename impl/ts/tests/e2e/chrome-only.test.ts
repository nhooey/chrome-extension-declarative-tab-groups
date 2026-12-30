// The install code and the Home Manager module name no browser folders but
// Google Chrome's and Brave's: they never write where another browser reads.

import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { describe, it } from "node:test";

/** The files that decide where `install` and the module put links. */
const FILES = [
  "impl/ts/src/command/install.ts",
  "impl/ts/src/command/install-plan.ts",
  "impl/ts/src/command/layout.ts",
  "spec/layout.json",
  "nix/modules/home-manager/default.nix",
] as const;

const OTHER_BROWSERS =
  /\b(?:Chromium|Microsoft Edge|Chrome Beta|Chrome Canary|Chrome Dev|Brave Beta|Brave Nightly|Arc|Vivaldi|Opera)\b/;

const read = (path: string): string =>
  readFileSync(new URL(`../../../../${path}`, import.meta.url), "utf8");

describe("the install code and the Home Manager module", () => {
  it("name no other browser", () => {
    FILES.forEach((path) => {
      const match = read(path).match(OTHER_BROWSERS);
      assert.equal(match, null, `${path} names ${match?.[0]}`);
    });
  });

  it("name only Google Chrome's and Brave's native-messaging folders", () => {
    const folders = FILES.flatMap((path) =>
      [...read(path).matchAll(/Application Support(?:\/[\w.-]+)+/g)].map(
        (match) => match[0],
      ),
    );
    assert.deepEqual([...new Set(folders)].toSorted(), [
      "Application Support/BraveSoftware/Brave-Browser/NativeMessagingHosts",
      "Application Support/Google/Chrome/NativeMessagingHosts",
    ]);
  });
});
