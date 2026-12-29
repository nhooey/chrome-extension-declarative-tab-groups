import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  browserInfo,
  browserVersion,
  isSupportedBrowser,
  supportedBrand,
} from "../../../src/extension/browser.ts";
import { BRANDS } from "../../helpers/brands.ts";

describe("browser detection", () => {
  it("recognizes Google Chrome and Brave only", () => {
    assert.equal(isSupportedBrowser(BRANDS.chrome), true);
    assert.equal(isSupportedBrowser(BRANDS.brave), true);
    assert.equal(isSupportedBrowser(BRANDS.edge), false);
    assert.equal(isSupportedBrowser(BRANDS.chromium), false);
    assert.equal(supportedBrand(BRANDS.chrome), "Google Chrome");
    assert.equal(supportedBrand(BRANDS.brave), "Brave");
    assert.equal(supportedBrand(BRANDS.edge), null);
  });

  it("extracts version and structured browserInfo", () => {
    const full = [{ brand: "Google Chrome", version: "158.0.8127.108" }];
    assert.equal(browserVersion(full, BRANDS.chrome), "158.0.8127.108");
    assert.deepEqual(browserInfo(full, BRANDS.chrome), {
      name: "Google Chrome",
      version: "158.0.8127.108",
    });
    assert.deepEqual(browserInfo(undefined, BRANDS.brave), {
      name: "Brave",
      version: browserVersion(undefined, BRANDS.brave),
    });
    assert.deepEqual(browserInfo(undefined, BRANDS.edge), {
      name: "Unknown",
      version: "unknown",
    });
  });
});
