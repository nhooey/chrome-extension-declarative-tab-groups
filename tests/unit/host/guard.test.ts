import assert from "node:assert/strict";
import { describe, it } from "node:test";

import { EXTENSION_ID } from "../../../src/extension/identity.ts";
import {
  browserFromExecutable,
  EXTENSION_ORIGIN,
  isExtensionOrigin,
} from "../../../src/host/guard.ts";

describe("browserFromExecutable", () => {
  it("accepts stable Google Chrome's and Brave's executables", () => {
    assert.equal(
      browserFromExecutable(
        "/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
      ),
      "chrome",
    );
    assert.equal(
      browserFromExecutable(
        "/Volumes/Apps/Google Chrome.app/Contents/MacOS/Google Chrome",
      ),
      "chrome",
    );
    assert.equal(
      browserFromExecutable(
        "/Applications/Brave Browser.app/Contents/MacOS/Brave Browser",
      ),
      "brave",
    );
  });

  it("refuses every other browser, Chrome's other channels included", () => {
    [
      "/Applications/Google Chrome Beta.app/Contents/MacOS/Google Chrome Beta",
      "/Applications/Google Chrome Canary.app/Contents/MacOS/Google Chrome Canary",
      "/Applications/Google Chrome Dev.app/Contents/MacOS/Google Chrome Dev",
      "/Applications/Brave Browser Beta.app/Contents/MacOS/Brave Browser Beta",
      "/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge",
      "/Applications/Chromium.app/Contents/MacOS/Chromium",
      "/Applications/Arc.app/Contents/MacOS/Arc",
      "/Applications/Google Chrome.app/Contents/Frameworks/Google Chrome Framework.framework/Helpers/Google Chrome Helper.app/Contents/MacOS/Google Chrome Helper",
      "/usr/local/bin/node",
      "Google Chrome",
      "Brave Browser",
    ].forEach((path) => assert.equal(browserFromExecutable(path), null, path));
  });

  it("refuses an empty path and a failed lookup", () => {
    assert.equal(browserFromExecutable(""), null);
    assert.equal(browserFromExecutable(null), null);
  });
});

describe("isExtensionOrigin", () => {
  it("accepts exactly this tool's extension's origin", () => {
    assert.equal(EXTENSION_ORIGIN, `chrome-extension://${EXTENSION_ID}/`);
    assert.equal(isExtensionOrigin(EXTENSION_ORIGIN), true);
  });

  it("refuses any other origin, and none", () => {
    [
      undefined,
      "",
      `chrome-extension://${EXTENSION_ID}`,
      `chrome-extension://${EXTENSION_ID}/x`,
      "chrome-extension://abcdefghijklmnopabcdefghijklmnop/",
      `CHROME-EXTENSION://${EXTENSION_ID}/`,
    ].forEach((origin) =>
      assert.equal(isExtensionOrigin(origin), false, String(origin)),
    );
  });
});
