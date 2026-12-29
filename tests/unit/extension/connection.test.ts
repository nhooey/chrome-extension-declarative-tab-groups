import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  type ConnectionEvent,
  type ConnectionState,
  eventFromMessage,
  INITIAL_STATE,
  transition,
  type Transition,
} from "../../../src/extension/connection.ts";
import { failure, type RequestEnvelope } from "../../../src/protocol/index.ts";

const disconnected: ConnectionState = { kind: "disconnected" };
const connecting: ConnectionState = { kind: "connecting" };
const serving: ConnectionState = { kind: "serving" };
const stopped: ConnectionState = { kind: "stopped" };
const STATES = [disconnected, connecting, serving, stopped];

const envelope: RequestEnvelope = {
  id: "7",
  request: { protocol: 2, command: "query", depth: "meta" },
};

const runEvents = (events: readonly ConnectionEvent[]): readonly Transition[] =>
  events.reduce<readonly Transition[]>(
    (done, event) => [
      ...done,
      transition(done.at(-1)?.state ?? INITIAL_STATE, event),
    ],
    [],
  );

const kinds = (step: Transition) => step.effects.map((effect) => effect.kind);

describe("the connection: connecting", () => {
  it("connects on start, and serves once the protocol 2 hello is accepted", () => {
    const [start, hello] = runEvents([
      { kind: "start" },
      { kind: "hello", hello: { protocol: 2 } },
    ]);
    assert.deepEqual(start, {
      state: connecting,
      effects: [{ kind: "connect" }, { kind: "start-hello-timer" }],
    });
    assert.deepEqual(hello, {
      state: serving,
      effects: [{ kind: "cancel-reconnect" }],
    });
  });

  it("drops a port with no hello in 10 seconds and retries from the alarm", () => {
    const [, timedOut, alarm] = runEvents([
      { kind: "start" },
      { kind: "hello-timeout" },
      { kind: "alarm" },
    ]);
    assert.deepEqual(timedOut, {
      state: disconnected,
      effects: [
        { kind: "disconnect" },
        { kind: "schedule-reconnect" },
        { kind: "log", message: "the host sent no hello within 10 seconds" },
      ],
    });
    assert.deepEqual(alarm?.state, connecting);
  });

  it("ignores the hello timer once the hello came or the port went", () => {
    for (const state of [disconnected, serving, stopped]) {
      assert.deepEqual(transition(state, { kind: "hello-timeout" }), {
        state,
        effects: [],
      });
    }
  });
});

describe("the connection: refusals", () => {
  it("stops for good when the host refuses this browser as unsupported", () => {
    const refused = transition(connecting, {
      kind: "hello",
      hello: { refused: "unsupported-browser" },
    });
    assert.deepEqual(refused.state, stopped);
    assert.deepEqual(kinds(refused), ["disconnect", "cancel-reconnect", "log"]);
    for (const event of [
      { kind: "alarm" },
      { kind: "start" },
      { kind: "disconnected", reason: null },
    ] as const) {
      assert.deepEqual(transition(stopped, event).state, stopped);
      assert.equal(
        kinds(transition(stopped, event)).includes("connect"),
        false,
      );
    }
  });

  it("retries from the alarm when another host serves the socket or protocol mismatches", () => {
    const busy = transition(connecting, {
      kind: "hello",
      hello: { refused: "socket-in-use" },
    });
    assert.deepEqual(busy.state, disconnected);
    const oldProto = eventFromMessage({ hello: { protocol: 1 } });
    assert.equal(oldProto.kind, "fault");
    assert.deepEqual(transition(connecting, oldProto).state, disconnected);
  });
});

describe("the connection: requests", () => {
  it("handles a request while serving and rejects pre-hello requests", () => {
    assert.deepEqual(transition(serving, { kind: "request", envelope }), {
      state: serving,
      effects: [{ kind: "handle", envelope }],
    });
    assert.deepEqual(transition(connecting, { kind: "request", envelope }), {
      state: connecting,
      effects: [
        {
          kind: "post",
          envelope: {
            id: "7",
            response: failure(
              "internal",
              "the host sent a request before the extension accepted its hello",
            ),
          },
        },
      ],
    });
  });

  it("answers an invalid request under its envelope id", () => {
    const event = eventFromMessage({
      id: "8",
      request: { protocol: 2, command: "apply" },
    });
    assert.deepEqual(transition(serving, event), {
      state: serving,
      effects: [
        {
          kind: "post",
          envelope: {
            id: "8",
            response: failure("invalid-request", 'missing field "changes"'),
          },
        },
      ],
    });
  });

  it("never connects twice without an event between", () => {
    for (const state of STATES) {
      for (const event of [{ kind: "start" }, { kind: "alarm" }] as const) {
        const next = transition(state, event);
        assert.ok(kinds(next).filter((k) => k === "connect").length <= 1);
      }
    }
  });
});
