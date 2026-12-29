// The extension's service worker entry point: hands Chrome to
// `startServiceWorker`, passing the tab strip through `narrowTabStrip`
// only, wiring `chrome.storage.local` for command history,
// `chrome.runtime.onMessage` for console requests, and
// `chrome.action.onClicked` to open or focus `console.html` solely on
// explicit human toolbar clicks.

import { type Brand, browserInfo } from "./browser.ts";
import { startServiceWorker } from "./service-worker.ts";
import { narrowTabStrip } from "./tab-strip.ts";

/** `navigator.userAgentData`, which Chromium browsers give a service worker. */
type UserAgentData = {
  readonly brands: readonly Brand[];
  readonly getHighEntropyValues: (
    hints: string[],
  ) => Promise<{ readonly fullVersionList?: readonly Brand[] }>;
};

const userAgentData = (navigator as { readonly userAgentData?: UserAgentData })
  .userAgentData;

/** Opens `console.html`, reusing and focusing an existing console tab when present. */
const openConsoleTab = async (): Promise<void> => {
  const url = chrome.runtime.getURL("console.html");
  const existing = await chrome.tabs.query({ url });
  const first = existing[0];
  if (first?.id !== undefined) {
    await chrome.tabs.update(first.id, { active: true });
    if (first.windowId !== undefined) {
      await chrome.windows.update(first.windowId, { focused: true });
    }
    return;
  }
  await chrome.tabs.create({ url, active: true });
};

startServiceWorker({
  brands: userAgentData?.brands,
  connectNative: (application) => chrome.runtime.connectNative(application),
  lastError: () => chrome.runtime.lastError?.message ?? null,
  onStartup: chrome.runtime.onStartup,
  onInstalled: {
    addListener: (listener) =>
      chrome.runtime.onInstalled.addListener(() => listener()),
  },
  alarms: {
    create: (name, info) => chrome.alarms.create(name, info),
    clear: (name) => chrome.alarms.clear(name),
    onAlarm: chrome.alarms.onAlarm,
  },
  history: {
    get: (key) => chrome.storage.local.get(key),
    set: (items) => chrome.storage.local.set(items),
  },
  onConsoleMessage: (handler) => {
    chrome.runtime.onMessage.addListener((message, sender, sendResponse) => {
      if (sender.id !== chrome.runtime.id) {
        return false;
      }
      void handler(message).then(sendResponse);
      return true;
    });
  },
  onActionClicked: chrome.action.onClicked,
  openConsole: openConsoleTab,
  log: (message) => console.info(`declarative-tab-groups: ${message}`),
  services: {
    tabStrip: narrowTabStrip(chrome),
    clock: {
      now: () => Date.now(),
      sleep: (milliseconds, signal) =>
        new Promise((resolve) => {
          const timer = setTimeout(resolve, milliseconds);
          signal?.addEventListener("abort", () => clearTimeout(timer), {
            once: true,
          });
        }),
    },
    versions: async () => ({
      extension: chrome.runtime.getManifest().version,
      browser: browserInfo(
        (await userAgentData?.getHighEntropyValues(["fullVersionList"]))
          ?.fullVersionList,
        userAgentData?.brands ?? [],
      ),
    }),
  },
});
