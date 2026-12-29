// Which browser runs the extension, from `navigator.userAgentData`: the
// tool serves Google Chrome and Brave, and other Chromium browsers name
// themselves in the brand list too.

import type { BrowserInfo } from "../protocol/index.ts";

/** One entry of `navigator.userAgentData.brands` or of its `fullVersionList`. */
export type Brand = { readonly brand: string; readonly version: string };

export const GOOGLE_CHROME = "Google Chrome";
export const BRAVE = "Brave";

export type SupportedBrand = typeof GOOGLE_CHROME | typeof BRAVE;

/** The supported browser named in the brand list, or null for any other browser. */
export const supportedBrand = (
  brands: readonly Brand[],
): SupportedBrand | null =>
  brands.some((brand) => brand.brand === GOOGLE_CHROME)
    ? GOOGLE_CHROME
    : brands.some((brand) => brand.brand === BRAVE)
      ? BRAVE
      : null;

/** Whether the brand list is a supported browser's (Google Chrome or Brave). */
export const isSupportedBrowser = (brands: readonly Brand[]): boolean =>
  supportedBrand(brands) !== null;

/**
 * The supported browser's version from the most precise list given: the full
 * version list when there is one, else the brands' major version; "unknown"
 * when neither names Google Chrome or Brave.
 */
export const browserVersion = (
  fullVersionList: readonly Brand[] | undefined,
  brands: readonly Brand[],
): string => {
  const all = [...(fullVersionList ?? []), ...brands];
  const target = supportedBrand(all);
  return target === null
    ? "unknown"
    : (all.find((brand) => brand.brand === target)?.version ?? "unknown");
};

/** Structured `{ name, version }` for protocol `2` `query` responses. */
export const browserInfo = (
  fullVersionList: readonly Brand[] | undefined,
  brands: readonly Brand[],
): BrowserInfo => {
  const all = [...(fullVersionList ?? []), ...brands];
  const target = supportedBrand(all);
  return {
    name: target ?? "Unknown",
    version: browserVersion(fullVersionList, brands),
  };
};
