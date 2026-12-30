// The extension engine never focuses a window and never activates a tab.
// The narrowed interface is the guarantee: its operations and allowed
// argument shapes are pinned here, and `tabs.update` explicitly excludes
// `active` and `highlighted`.

import assert from "node:assert/strict";
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { describe, it } from "node:test";
import { fileURLToPath } from "node:url";

import { transformSync } from "esbuild";

import { handleRequest } from "../../../src/extension/commands.ts";
import { hasUnsubmittedForm } from "../../../src/extension/form-check.ts";
import {
  type ChromeTabStrip,
  narrowTabStrip,
  type TabStrip,
  type TabUpdateProperties,
} from "../../../src/extension/tab-strip.ts";
import { type ApplyRequest, toTabId } from "../../../src/protocol/index.ts";
import {
  type Call,
  fakeChrome,
  servicesOf,
  tab,
  world,
} from "../../helpers/fake-chrome.ts";

/** Every operation of the narrowed interface; none can focus a window or activate a tab. */
const OPERATIONS = [
  "tabs.get",
  "tabs.create",
  "tabs.update",
  "tabs.move",
  "tabs.group",
  "tabs.ungroup",
  "tabs.discard",
  "tabs.remove",
  "tabGroups.query",
  "tabGroups.update",
  "windows.getAll",
  "windows.getLastFocused",
  "windows.create",
  "scripting.executeScript",
  "extension.isAllowedFileSchemeAccess",
];

/** The only source files that may name the `chrome` global. */
const CHROME_EDGES = ["src/console/main.tsx", "src/extension/background.ts"];

const operationNames = (api: object): readonly string[] =>
  Object.entries(api).flatMap(([namespace, members]) =>
    Object.keys(members as object).map((name) => `${namespace}.${name}`),
  );

const shape = (value: unknown): unknown =>
  Array.isArray(value)
    ? "array"
    : typeof value === "object" && value !== null
      ? Object.fromEntries(
          Object.keys(value)
            .toSorted()
            .map((key) => [
              key,
              shape((value as Record<string, unknown>)[key]),
            ]),
        )
      : typeof value;

const ARGUMENTS: { readonly [operation: string]: readonly unknown[] } = {
  "tabs.get": [["number"]],
  "tabs.create": [
    [{ active: "boolean", url: "string", windowId: "number" }],
    [{ active: "boolean", index: "number", url: "string", windowId: "number" }],
    [
      {
        active: "boolean",
        pinned: "boolean",
        url: "string",
        windowId: "number",
      },
    ],
    [
      {
        active: "boolean",
        index: "number",
        pinned: "boolean",
        url: "string",
        windowId: "number",
      },
    ],
  ],
  "tabs.update": [
    ["number", { url: "string" }],
    ["number", { pinned: "boolean" }],
    ["number", { autoDiscardable: "boolean" }],
    ["number", { muted: "boolean" }],
    [
      "number",
      {
        autoDiscardable: "boolean",
        muted: "boolean",
        pinned: "boolean",
        url: "string",
      },
    ],
  ],
  "tabs.move": [
    ["number", { index: "number" }],
    ["number", { index: "number", windowId: "number" }],
  ],
  "tabs.group": [
    [{ groupId: "number", tabIds: "number" }],
    [{ groupId: "number", tabIds: "array" }],
    [{ createProperties: { windowId: "number" }, tabIds: "number" }],
    [{ createProperties: { windowId: "number" }, tabIds: "array" }],
  ],
  "tabs.ungroup": [["array"]],
  "tabs.discard": [["number"]],
  "tabs.remove": [["array"]],
  "tabGroups.query": [[{}]],
  "tabGroups.update": [
    ["number", { collapsed: "boolean" }],
    ["number", { color: "string" }],
    ["number", { title: "string" }],
    ["number", { color: "string", title: "string" }],
    ["number", { collapsed: "boolean", color: "string", title: "string" }],
  ],
  "windows.getAll": [[{ populate: "boolean", windowTypes: "array" }]],
  "windows.getLastFocused": [[{ windowTypes: "array" }]],
  "windows.create": [[{ focused: "boolean", type: "string", url: "string" }]],
  "scripting.executeScript": [
    [
      {
        func: "function",
        injectImmediately: "boolean",
        target: { allFrames: "boolean", tabId: "number" },
      },
    ],
  ],
  "extension.isAllowedFileSchemeAccess": [[]],
};

const assertArguments = (calls: readonly Call[]): void => {
  for (const call of calls) {
    const allowed = ARGUMENTS[call.operation] ?? [];
    const received = call.args.map(shape);
    assert.ok(
      allowed.some((each) => {
        try {
          assert.deepEqual(received, each);
          return true;
        } catch {
          return false;
        }
      }),
      `${call.operation} received ${JSON.stringify(received)}`,
    );
  }
};

const recordingChrome = (): {
  readonly chrome: ChromeTabStrip;
  readonly touched: string[];
  readonly calls: Call[];
} => {
  const touched: string[] = [];
  const calls: Call[] = [];
  const namespace = (name: string): object =>
    new Proxy(
      {},
      {
        get: (_, member) => {
          const operation = `${name}.${String(member)}`;
          touched.push(operation);
          return (...args: unknown[]) => {
            calls.push({ operation, args });
            return Promise.resolve(undefined);
          };
        },
      },
    );
  const chrome = new Proxy(
    {},
    { get: (_, name) => namespace(String(name)) },
  ) as ChromeTabStrip;
  return { chrome, touched, calls };
};

const callEvery = async (api: TabStrip): Promise<void> => {
  const extra = {
    active: true,
    highlighted: true,
    focused: true,
    state: "maximized",
  };
  await api.tabs.get(1);
  await api.tabs.create(
    Object.assign(
      { windowId: 1, url: "https://a.example/", active: false },
      extra,
    ) as Parameters<TabStrip["tabs"]["create"]>[0],
  );
  await api.tabs.update(1, {
    url: "https://b.example/",
    pinned: true,
    autoDiscardable: false,
    muted: true,
    ...extra,
  } as TabUpdateProperties);
  await api.tabs.move(1, { index: 0, windowId: 2, ...extra } as {
    index: number;
    windowId: number;
  });
  await api.tabs.group({ tabIds: [1], groupId: 1, ...extra } as {
    tabIds: [number];
    groupId: number;
  });
  await api.tabs.ungroup([1]);
  await api.tabs.discard(1);
  await api.tabs.remove([1]);
  await api.tabGroups.query({});
  await api.tabGroups.update(1, { collapsed: true, ...extra } as {
    collapsed: boolean;
  });
  await api.windows.getAll({ windowTypes: ["normal"], populate: true });
  await api.windows.getLastFocused({ windowTypes: ["normal"] });
  await api.windows.create(
    Object.assign(
      { url: "https://a.example/", focused: false, type: "normal" as const },
      extra,
    ) as Parameters<TabStrip["windows"]["create"]>[0],
  );
  await api.scripting.executeScript({
    target: { tabId: 1, allFrames: true },
    func: () => false,
    injectImmediately: true,
  } as { target: { tabId: number; allFrames: true } });
  await api.extension.isAllowedFileSchemeAccess();
};

describe("the narrowed tab strip", () => {
  // Compile-time guard: `tabs.update` forbids `active` and `highlighted`.
  type ForbidsActive = "active" extends keyof TabUpdateProperties
    ? false
    : true;
  type ForbidsHighlighted = "highlighted" extends keyof TabUpdateProperties
    ? false
    : true;
  const noActive: ForbidsActive = true;
  const noHighlighted: ForbidsHighlighted = true;

  it("lists exactly these operations, none of which can focus a window or activate a tab", () => {
    const { chrome } = recordingChrome();
    assert.deepEqual(operationNames(narrowTabStrip(chrome)), OPERATIONS);
    assert.deepEqual(operationNames(fakeChrome(world()).tabStrip), OPERATIONS);
    for (const focusing of ["windows.update", "tabs.highlight"]) {
      assert.equal(OPERATIONS.includes(focusing), false);
    }
    assert.ok(noActive && noHighlighted);
  });

  it("strips extra focusing/activating fields from every operation", async () => {
    const { chrome, touched, calls } = recordingChrome();
    const narrowed = narrowTabStrip(chrome);
    assert.deepEqual(touched, []);
    await callEvery(narrowed);
    assert.deepEqual(touched, OPERATIONS);
    assertArguments(calls);
    const updateCall = calls.find((c) => c.operation === "tabs.update");
    assert.deepEqual(updateCall?.args, [
      1,
      {
        url: "https://b.example/",
        pinned: true,
        autoDiscardable: false,
        muted: true,
      },
    ]);
    const injected = calls.filter(
      (call) => call.operation === "scripting.executeScript",
    );
    assert.deepEqual(injected, [
      {
        operation: "scripting.executeScript",
        args: [
          {
            target: { tabId: 1, allFrames: true },
            func: hasUnsubmittedForm,
            injectImmediately: true,
          },
        ],
      },
    ]);
  });

  it("names the chrome global only in designated edges", () => {
    const root = fileURLToPath(new URL("../../../", import.meta.url));
    const sources = readdirSync(join(root, "src"), {
      recursive: true,
      encoding: "utf8",
    })
      .filter((path) => path.endsWith(".ts") || path.endsWith(".tsx"))
      .map((path) => join("src", path));
    assert.ok(sources.includes("src/extension/tab-strip.ts"));
    const naming = sources.filter((path) =>
      /\bchrome\./.test(
        transformSync(readFileSync(join(root, path), "utf8"), {
          loader: path.endsWith(".tsx") ? "tsx" : "ts",
        }).code,
      ),
    );
    assert.deepEqual(naming.toSorted(), CHROME_EDGES);
  });
});

describe("apply never focuses or activates", () => {
  it("opens windows unfocused, tabs inactive, and leaves user focus untouched", async () => {
    const id2 = toTabId(2);
    assert.equal(id2.ok, true);
    const start = world({
      windows: [{ id: 1, type: "normal", focused: true, tabIds: [1, 2] }],
      tabs: [tab(1, 1, { active: true }), tab(2, 1, { groupId: 50 })],
      groups: [
        {
          id: 50,
          windowId: 1,
          title: "Reading",
          color: "blue",
          collapsed: false,
        },
      ],
      lastFocused: 1,
    });
    const fake = fakeChrome(start);
    const request: ApplyRequest = {
      protocol: 2,
      command: "apply",
      changes: [
        { kind: "window", to: { url: "https://a.example/" } },
        { kind: "tab", to: { url: "https://b.example/" } },
        { kind: "tab", id: id2.value, to: { discarded: true } },
      ],
    };
    const { response } = await handleRequest(servicesOf(fake), request);
    assert.equal(response.ok, true);
    assertArguments(fake.calls());
    for (const call of fake.calls()) {
      if (call.operation === "tabs.create") {
        assert.equal((call.args[0] as { active: boolean }).active, false);
      }
      if (call.operation === "windows.create") {
        assert.equal((call.args[0] as { focused: boolean }).focused, false);
      }
    }
    assert.equal(fake.world().tabs.find((t) => t.id === 1)?.active, true);
    assert.equal(fake.world().lastFocused, 1);
  });
});
