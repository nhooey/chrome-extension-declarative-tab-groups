import assert from "node:assert/strict";
import { describe, it } from "node:test";

import type { Brand } from "../../../src/extension/browser.ts";
import type { Services } from "../../../src/extension/commands.ts";
import {
  RECONNECT_ALARM,
  RECONNECT_PERIOD_MINUTES,
} from "../../../src/extension/connection.ts";
import { NATIVE_HOST_NAME } from "../../../src/extension/identity.ts";
import {
  type ConsoleReply,
  type NativePort,
  startServiceWorker,
  type WorkerRuntime,
} from "../../../src/extension/service-worker.ts";
import { type ResponseEnvelope, toTabId } from "../../../src/protocol/index.ts";
import { BRANDS } from "../../helpers/brands.ts";
import {
  fakeChrome,
  type FakeHistory,
  fakeHistoryStorage,
  servicesOf,
  tab,
  world,
} from "../../helpers/fake-chrome.ts";

type FakePort = NativePort & {
  readonly posted: ResponseEnvelope[];
  readonly receive: (message: unknown) => void;
  readonly close: () => void;
  readonly closedByWorker: () => boolean;
};

const fakePort = (): FakePort => {
  const posted: ResponseEnvelope[] = [];
  const onMessage: ((message: unknown) => void)[] = [];
  const onDisconnect: (() => void)[] = [];
  let closed = false;
  return {
    posted,
    postMessage: (message) => {
      posted.push(message);
    },
    disconnect: () => {
      closed = true;
    },
    onMessage: { addListener: (listener) => onMessage.push(listener) },
    onDisconnect: { addListener: (listener) => onDisconnect.push(listener) },
    receive: (message) => onMessage.forEach((listener) => listener(message)),
    close: () => onDisconnect.forEach((listener) => listener()),
    closedByWorker: () => closed,
  };
};

type Recorder = {
  readonly runtime: WorkerRuntime;
  readonly ports: FakePort[];
  readonly alarms: string[];
  readonly listeners: string[];
  readonly history: FakeHistory;
  readonly consoleOpened: () => number;
  readonly sendConsole: (message: unknown) => Promise<ConsoleReply>;
  readonly fire: (event: "startup" | "installed" | "alarm" | "action") => void;
};

const fakeRuntime = (
  brands: readonly Brand[] | undefined,
  services: Services = servicesOf(fakeChrome(world())),
  history: FakeHistory = fakeHistoryStorage(),
): Recorder => {
  const ports: FakePort[] = [];
  const alarms: string[] = [];
  const listeners: string[] = [];
  const handlers: { [event: string]: (() => void)[] } = {};
  let consoleHandler: ((msg: unknown) => Promise<ConsoleReply>) | null = null;
  let openCount = 0;
  const listen = (event: string) => ({
    addListener: (listener: () => void) => {
      listeners.push(event);
      handlers[event] = [...(handlers[event] ?? []), listener];
    },
  });
  return {
    ports,
    alarms,
    listeners,
    history,
    consoleOpened: () => openCount,
    sendConsole: async (message) => {
      assert.ok(consoleHandler !== null);
      return consoleHandler(message);
    },
    fire: (event) => (handlers[event] ?? []).forEach((listener) => listener()),
    runtime: {
      brands,
      connectNative: (application) => {
        assert.equal(application, NATIVE_HOST_NAME);
        const port = fakePort();
        ports.push(port);
        return port;
      },
      lastError: () => null,
      onStartup: listen("startup"),
      onInstalled: listen("installed"),
      alarms: {
        create: (name, info) => {
          assert.equal(info.periodInMinutes, RECONNECT_PERIOD_MINUTES);
          alarms.push(`create ${name}`);
          return Promise.resolve();
        },
        clear: (name) => {
          alarms.push(`clear ${name}`);
          return Promise.resolve(true);
        },
        onAlarm: {
          addListener: (listener) =>
            listen("alarm").addListener(() =>
              listener({ name: RECONNECT_ALARM }),
            ),
        },
      },
      history: history.storage,
      onConsoleMessage: (handler) => {
        consoleHandler = handler;
      },
      onActionClicked: listen("action"),
      openConsole: async () => {
        openCount += 1;
      },
      log: () => undefined,
      services,
    },
  };
};

const waitUntil = async (cond: () => boolean): Promise<void> => {
  for (let i = 0; i < 200 && !cond(); i += 1) {
    await new Promise((resolve) => setImmediate(resolve));
  }
};

describe("service worker gating and lifecycle", () => {
  it("does nothing in unsupported browsers", () => {
    for (const brands of [BRANDS.edge, BRANDS.chromium, undefined]) {
      const recorder = fakeRuntime(brands);
      assert.equal(startServiceWorker(recorder.runtime), false);
      assert.deepEqual(recorder.ports, []);
      assert.deepEqual(recorder.listeners, []);
    }
  });

  it("connects in Chrome and Brave, handles toolbar clicks, and stops on unsupported-browser refusal", () => {
    const brave = fakeRuntime(BRANDS.brave);
    assert.equal(startServiceWorker(brave.runtime), true);
    assert.equal(brave.ports.length, 1);
    brave.fire("action");
    assert.equal(brave.consoleOpened(), 1);

    brave.ports[0]?.receive({ hello: { refused: "unsupported-browser" } });
    assert.equal(brave.ports[0]?.closedByWorker(), true);
    brave.fire("alarm");
    assert.equal(brave.ports.length, 1);
  });
});

describe("single serialized queue & persistent command history", () => {
  it("serializes interleaved native-host apply and query so query observes post-apply state", async () => {
    const id2 = toTabId(2);
    assert.equal(id2.ok, true);
    const fake = fakeChrome(
      world({
        windows: [{ id: 1, type: "normal", focused: true, tabIds: [1, 2] }],
        tabs: [tab(1, 1, { active: true }), tab(2, 1)],
        lastFocused: 1,
      }),
      { stall: (op) => (op === "tabs.discard" ? 50 : 0) },
    );
    const recorder = fakeRuntime(BRANDS.chrome, servicesOf(fake));
    startServiceWorker(recorder.runtime);
    const [port] = recorder.ports;
    assert.ok(port !== undefined);
    port.receive({ hello: { protocol: 2 } });

    // Pipeline apply followed immediately by query.
    port.receive({
      id: "1",
      request: {
        protocol: 2,
        command: "apply",
        meta: { caller: "agent", reason: "Sleep tab 2" },
        changes: [{ kind: "tab", id: id2.value, to: { discarded: true } }],
      },
    });
    port.receive({
      id: "2",
      request: { protocol: 2, command: "query", depth: "tabs" },
    });

    await waitUntil(() => port.posted.length === 2);
    assert.deepEqual(
      port.posted.map((p) => p.id),
      ["1", "2"],
    );
    const queryResp = port.posted[1]!.response;
    assert.equal(queryResp.ok, true);
    if (queryResp.ok && queryResp.command === "query") {
      const t2 = queryResp.windows?.[0]?.items?.find(
        (item) => item.kind === "tab" && item.id === 2,
      );
      assert.equal(t2?.kind, "tab");
      if (t2?.kind === "tab") {
        assert.equal(t2.discarded, true);
      }
    }
    // Both runs were recorded in history (newest first).
    assert.equal(recorder.history.entries().length, 2);
    assert.equal(recorder.history.entries()[0]?.request.command, "query");
    assert.equal(recorder.history.entries()[1]?.request.command, "apply");
    assert.equal(recorder.history.entries()[1]?.source, "native-host");
    assert.equal(recorder.history.entries()[1]?.request.meta?.caller, "agent");
  });

  it("handles console execute and clear-history messages and survives storage failures", async () => {
    const recorder = fakeRuntime(BRANDS.chrome);
    startServiceWorker(recorder.runtime);
    const reply = await recorder.sendConsole({
      type: "execute",
      request: { protocol: 2, command: "query", depth: "meta" },
    });
    assert.equal(reply.ok, true);
    assert.equal(recorder.history.entries().length, 1);
    assert.equal(recorder.history.entries()[0]?.source, "console");

    const cleared = await recorder.sendConsole({ type: "clear-history" });
    assert.deepEqual(cleared, { ok: true, cleared: true });
    assert.equal(recorder.history.entries().length, 0);

    // Rejecting storage still answers requests cleanly.
    const broken = fakeRuntime(
      BRANDS.chrome,
      servicesOf(fakeChrome(world())),
      fakeHistoryStorage([], { reject: true }),
    );
    startServiceWorker(broken.runtime);
    const res = await broken.sendConsole({
      type: "execute",
      request: { protocol: 2, command: "query", depth: "meta" },
    });
    assert.equal(res.ok, true);
  });
});
