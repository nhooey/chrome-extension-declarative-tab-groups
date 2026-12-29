// The service worker's edge: Chrome's callbacks become connection events,
// effects become Chrome calls, and both native-host and command-console
// requests flow through one serialized FIFO queue with pure history folding
// persisted to `chrome.storage.local`.

import {
  failure,
  type Request,
  type RequestEnvelope,
  type Response,
  type ResponseEnvelope,
  validateRequest,
} from "../protocol/index.ts";
import { type Brand, isSupportedBrowser } from "./browser.ts";
import { handleRequest, type Services } from "./commands.ts";
import {
  type ConnectionEvent,
  type ConnectionState,
  type Effect,
  eventFromMessage,
  HELLO_TIMEOUT_MS,
  INITIAL_STATE,
  RECONNECT_ALARM,
  RECONNECT_PERIOD_MINUTES,
  transition,
} from "./connection.ts";
import {
  appendHistory,
  createHistoryEntry,
  HISTORY_STORAGE_KEY,
  type HistoryEntry,
  type HistorySource,
  parseStoredHistory,
} from "./history.ts";
import { NATIVE_HOST_NAME } from "./identity.ts";
import { createQueue, MAX_WAITING } from "./queue.ts";
import { messageOf } from "./tab-strip.ts";

type Listen<T extends unknown[]> = {
  readonly addListener: (listener: (...args: T) => void) => void;
};

/** The members of a `chrome.runtime.Port` the worker uses. */
export type NativePort = {
  readonly postMessage: (message: ResponseEnvelope) => void;
  readonly disconnect: () => void;
  readonly onMessage: Listen<[message: unknown]>;
  readonly onDisconnect: Listen<[]>;
};

/** The members of `chrome.storage.local` used for capped command history. */
export type HistoryStorage = {
  readonly get: (key: string) => Promise<{ readonly [key: string]: unknown }>;
  readonly set: (items: {
    readonly [HISTORY_STORAGE_KEY]: readonly HistoryEntry[];
  }) => Promise<void>;
};

export type ConsoleMessage =
  | { readonly type: "execute"; readonly request: unknown }
  | { readonly type: "clear-history" };

export type ConsoleReply =
  | { readonly ok: true; readonly response: Response }
  | { readonly ok: true; readonly cleared: true }
  | { readonly ok: false; readonly error: string };

/** What the service worker needs of Chrome besides the tab strip. */
export type WorkerRuntime = {
  /** `navigator.userAgentData.brands`, undefined when the browser has none. */
  readonly brands: readonly Brand[] | undefined;
  readonly connectNative: (application: string) => NativePort;
  /** `chrome.runtime.lastError`'s message, read inside a disconnect listener. */
  readonly lastError: () => string | null;
  readonly onStartup: Listen<[]>;
  readonly onInstalled: Listen<[]>;
  readonly alarms: {
    readonly create: (
      name: string,
      info: { periodInMinutes: number },
    ) => Promise<void>;
    readonly clear: (name: string) => Promise<boolean>;
    readonly onAlarm: Listen<[alarm: { readonly name: string }]>;
  };
  readonly history: HistoryStorage;
  /** Optional message channel from `console.html`. */
  readonly onConsoleMessage?: (
    handler: (message: unknown) => Promise<ConsoleReply>,
  ) => void;
  /** Optional toolbar action click handler opening `console.html`. */
  readonly onActionClicked?: Listen<[]>;
  readonly openConsole?: () => Promise<void>;
  readonly log: (message: string) => void;
  readonly services: Services;
};

const post = (port: NativePort | null, envelope: ResponseEnvelope): void => {
  try {
    port?.postMessage(envelope);
  } catch {
    // The port closed while the request ran.
  }
};

/**
 * Starts the worker in a supported browser (Google Chrome or Brave):
 * connects to the native host, serializes every `query`/`apply` from both
 * the native port and the command console through a single FIFO queue, and
 * records each completed execution in `chrome.storage.local`.
 */
export const startServiceWorker = (runtime: WorkerRuntime): boolean => {
  if (runtime.brands === undefined || !isSupportedBrowser(runtime.brands)) {
    return false;
  }
  let state: ConnectionState = INITIAL_STATE;
  let port: NativePort | null = null;
  let entrySeq = 0;
  const enqueue = createQueue(MAX_WAITING);

  const persistEntry = async (entry: HistoryEntry): Promise<void> => {
    try {
      const stored = await runtime.history.get(HISTORY_STORAGE_KEY);
      const next = appendHistory(
        parseStoredHistory(stored[HISTORY_STORAGE_KEY]),
        entry,
      );
      await runtime.history.set({ [HISTORY_STORAGE_KEY]: next });
    } catch {
      // History storage failures never break command execution.
    }
  };

  const executeSerialized = (
    request: Request,
    source: HistorySource,
  ): Promise<Response> => {
    const full = (): Response =>
      failure("busy", `${MAX_WAITING} requests already wait in the queue`);
    return enqueue(async () => {
      const started = runtime.services.clock.now();
      const handled = await handleRequest(runtime.services, request);
      const finished = runtime.services.clock.now();
      entrySeq += 1;
      await persistEntry(
        createHistoryEntry({
          id: `${finished}-${entrySeq}`,
          at: finished,
          durationMs: finished - started,
          source,
          request,
          response: handled.response,
          summary: handled.summary,
        }),
      );
      return handled.response;
    }, full);
  };

  const answerNative = (
    to: NativePort | null,
    envelope: RequestEnvelope,
  ): void => {
    void executeSerialized(envelope.request, "native-host").then((response) =>
      post(to, { id: envelope.id, response }),
    );
  };

  const handleConsole = async (message: unknown): Promise<ConsoleReply> => {
    if (typeof message !== "object" || message === null) {
      return { ok: false, error: "invalid console message" };
    }
    const type = (message as { readonly type?: unknown }).type;
    if (type === "clear-history") {
      try {
        await runtime.history.set({ [HISTORY_STORAGE_KEY]: [] });
        return { ok: true, cleared: true };
      } catch (error) {
        return { ok: false, error: messageOf(error) };
      }
    }
    if (type === "execute") {
      const raw = (message as { readonly request?: unknown }).request;
      const checked = validateRequest(raw);
      if (!checked.ok) {
        return { ok: true, response: checked.error };
      }
      const response = await executeSerialized(checked.value, "console");
      return { ok: true, response };
    }
    return { ok: false, error: `unknown console message type ${String(type)}` };
  };

  const connect = (): void => {
    try {
      const opened = runtime.connectNative(NATIVE_HOST_NAME);
      port = opened;
      opened.onMessage.addListener((message) => {
        if (port === opened) {
          dispatch(eventFromMessage(message));
        }
      });
      opened.onDisconnect.addListener(() => {
        if (port === opened) {
          port = null;
          dispatch({ kind: "disconnected", reason: runtime.lastError() });
        }
      });
    } catch (error) {
      port = null;
      dispatch({ kind: "disconnected", reason: messageOf(error) });
    }
  };

  const perform = (effect: Effect): void => {
    switch (effect.kind) {
      case "connect":
        connect();
        return;
      case "start-hello-timer": {
        const waiting = port;
        if (waiting !== null) {
          void runtime.services.clock.sleep(HELLO_TIMEOUT_MS).then(() => {
            if (port === waiting) {
              dispatch({ kind: "hello-timeout" });
            }
          });
        }
        return;
      }
      case "disconnect": {
        const closing = port;
        port = null;
        try {
          closing?.disconnect();
        } catch {
          // Already closed.
        }
        return;
      }
      case "schedule-reconnect":
        void runtime.alarms.create(RECONNECT_ALARM, {
          periodInMinutes: RECONNECT_PERIOD_MINUTES,
        });
        return;
      case "cancel-reconnect":
        void runtime.alarms.clear(RECONNECT_ALARM);
        return;
      case "handle":
        answerNative(port, effect.envelope);
        return;
      case "post":
        post(port, effect.envelope);
        return;
      case "log":
        runtime.log(effect.message);
        return;
    }
  };

  const dispatch = (event: ConnectionEvent): void => {
    const next = transition(state, event);
    state = next.state;
    next.effects.forEach(perform);
  };

  runtime.onStartup.addListener(() => dispatch({ kind: "start" }));
  runtime.onInstalled.addListener(() => dispatch({ kind: "start" }));
  runtime.alarms.onAlarm.addListener((alarm) => {
    if (alarm.name === RECONNECT_ALARM) {
      dispatch({ kind: "alarm" });
    }
  });
  runtime.onConsoleMessage?.(handleConsole);
  runtime.onActionClicked?.addListener(() => {
    void runtime.openConsole?.();
  });
  dispatch({ kind: "start" });
  return true;
};
