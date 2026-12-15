import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  browserVersion,
  isSupportedBrowser,
  supportedBrand,
} from "../../../src/extension/browser.ts";
import { BRANDS } from "../../helpers/brands.ts";

describe("isSupportedBrowser", () => {
  it("is true for Google Chrome's and Brave's brands", () => {
    assert.equal(isSupportedBrowser(BRANDS.chrome), true);
    assert.equal(supportedBrand(BRANDS.chrome), "Google Chrome");
    assert.equal(isSupportedBrowser(BRANDS.brave), true);
    assert.equal(supportedBrand(BRANDS.brave), "Brave");
  });

  it("is false for Edge's, Chromium's and empty brands", () => {
    assert.equal(isSupportedBrowser(BRANDS.edge), false);
    assert.equal(isSupportedBrowser(BRANDS.chromium), false);
    assert.equal(isSupportedBrowser([]), false);
  });
});

describe("browserVersion", () => {
  it("prefers the full version list for Chrome and Brave", () => {
    assert.equal(
      browserVersion(
        [
          { brand: "Chromium", version: "142.0.7444.176" },
          { brand: "Google Chrome", version: "142.0.7444.176" },
        ],
        BRANDS.chrome,
      ),
      "142.0.7444.176",
    );
    assert.equal(
      browserVersion(
        [
          { brand: "Chromium", version: "142.0.7444.176" },
          { brand: "Brave", version: "142.0.7444.176" },
        ],
        BRANDS.brave,
      ),
      "142.0.7444.176",
    );
  });

  it("falls back to the brands' major version, then to unknown", () => {
    assert.equal(browserVersion(undefined, BRANDS.chrome), "142");
    assert.equal(browserVersion(undefined, BRANDS.brave), "142");
    assert.equal(browserVersion([], BRANDS.edge), "unknown");
  });
});
