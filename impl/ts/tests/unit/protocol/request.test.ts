import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  encode,
  MAX_REQUEST_LINE_BYTES,
  parseRequest,
  PROTOCOL_VERSION,
  validateRequest,
} from "../../../src/protocol/index.ts";

describe("protocol v2 request validation", () => {
  it("accepts minimal and full query requests", () => {
    const minimal = validateRequest({ protocol: 2, command: "query" });
    assert.equal(minimal.ok, true);

    const full = validateRequest({
      protocol: 2,
      command: "query",
      meta: { caller: "cli", reason: "Check idle tabs" },
      depth: "groups",
      fields: {
        window: { include: ["id", "focused"] },
        group: { exclude: ["tabs"] },
        tab: { include: ["id", "url", "form"] },
      },
      where: {
        window: { "===": [{ var: "window.focused" }, false] },
        tab: [{ "===": [{ var: "tab.discarded" }, false] }],
      },
      pruneEmpty: true,
    });
    assert.equal(full.ok, true);
    if (full.ok && full.value.command === "query") {
      assert.equal(full.value.where?.window?.length, 1);
      assert.equal(full.value.where?.tab?.length, 1);
    }
  });

  it("rejects protocol 1 and missing protocol with unsupported-protocol", () => {
    for (const bad of [
      { command: "query" },
      { protocol: 1, command: "get", group: "Reading" },
      { protocol: "2", command: "query" },
    ]) {
      const result = validateRequest(bad);
      assert.equal(result.ok, false);
      if (!result.ok) {
        assert.equal(result.error.protocol, PROTOCOL_VERSION);
        assert.equal(result.error.error.code, "unsupported-protocol");
      }
    }
  });

  it("rejects mutually exclusive or empty field projections", () => {
    const both = validateRequest({
      protocol: 2,
      command: "query",
      fields: { tab: { include: ["id"], exclude: ["url"] } },
    });
    assert.equal(both.ok, false);
    const neither = validateRequest({
      protocol: 2,
      command: "query",
      fields: { tab: {} },
    });
    assert.equal(neither.ok, false);
    const unknown = validateRequest({
      protocol: 2,
      command: "query",
      fields: { tab: { include: ["bogus"] } },
    });
    assert.equal(unknown.ok, false);
  });

  it("accepts apply with create, update, delete, symbolic refs, and pure assertions", () => {
    const res = validateRequest({
      protocol: 2,
      command: "apply",
      meta: {
        caller: "agent",
        reason: "Create window, group, and discard old tab",
      },
      mode: "patch",
      onMismatch: "abort",
      dryRun: true,
      waitForLoad: true,
      require: { ">=": [{ var: "now" }, 0] },
      changes: [
        {
          kind: "window",
          ref: "$win",
          to: { url: "https://example.com/" },
        },
        {
          kind: "group",
          ref: "$grp",
          to: {
            windowId: { ref: "$win" },
            title: "Docs",
            color: "blue",
            tabs: [{ url: "https://example.org/", discarded: true }],
          },
        },
        {
          kind: "tab",
          to: {
            windowId: { ref: "$win" },
            groupId: { ref: "$grp" },
            url: "https://example.net/",
          },
        },
        {
          kind: "tab",
          id: 43,
          when: [{ "===": [{ var: "tab.active" }, false] }],
          to: { groupId: null, discarded: true },
        },
        {
          kind: "tab",
          id: 44,
          to: null,
        },
        {
          kind: "group",
          id: 901,
          when: { "===": [{ var: "group.title" }, "Reading"] },
        },
      ],
    });
    assert.equal(res.ok, true, res.ok ? "" : res.error.error.message);
  });

  it("rejects invalid apply semantics, discarded:false, and bad symbolic refs", () => {
    const badCases: readonly unknown[] = [
      // discarded: false
      {
        protocol: 2,
        command: "apply",
        changes: [{ kind: "tab", id: 1, to: { discarded: false } }],
      },
      // ref on existing id
      {
        protocol: 2,
        command: "apply",
        changes: [{ kind: "tab", id: 1, ref: "$t", to: { pinned: true } }],
      },
      // existing id with neither to nor when
      {
        protocol: 2,
        command: "apply",
        changes: [{ kind: "tab", id: 1 }],
      },
      // create tab without url
      {
        protocol: 2,
        command: "apply",
        changes: [{ kind: "tab", to: { pinned: true } }],
      },
      // create group with empty tabs
      {
        protocol: 2,
        command: "apply",
        changes: [{ kind: "group", to: { title: "Empty", tabs: [] } }],
      },
      // forward ref
      {
        protocol: 2,
        command: "apply",
        changes: [
          {
            kind: "tab",
            to: { windowId: { ref: "$win" }, url: "https://a.example/" },
          },
          { kind: "window", ref: "$win", to: { url: "https://b.example/" } },
        ],
      },
      // wrong-kind ref
      {
        protocol: 2,
        command: "apply",
        changes: [
          { kind: "window", ref: "$win", to: { url: "https://a.example/" } },
          {
            kind: "tab",
            to: { groupId: { ref: "$win" }, url: "https://b.example/" },
          },
        ],
      },
      // duplicate ref
      {
        protocol: 2,
        command: "apply",
        changes: [
          { kind: "window", ref: "$win", to: { url: "https://a.example/" } },
          { kind: "window", ref: "$win", to: { url: "https://b.example/" } },
        ],
      },
      // disallowed URL scheme
      {
        protocol: 2,
        command: "apply",
        changes: [{ kind: "tab", to: { url: "javascript:alert(1)" } }],
      },
      // control character in meta.reason
      {
        protocol: 2,
        command: "query",
        meta: { reason: "bad\nline" },
      },
    ];
    for (const bad of badCases) {
      const res = validateRequest(bad);
      assert.equal(res.ok, false, `should reject ${JSON.stringify(bad)}`);
      if (!res.ok) {
        assert.equal(res.error.error.code, "invalid-request");
      }
    }
  });

  it("enforces MAX_REQUEST_LINE_BYTES and round-trips encode/parseRequest", () => {
    const req = validateRequest({
      protocol: 2,
      command: "query",
      depth: "meta",
    });
    assert.equal(req.ok, true);
    if (req.ok) {
      const line = encode(req.value).slice(0, -1);
      assert.deepEqual(parseRequest(line), req);
    }
    const huge = `{"protocol":2,"command":"query","meta":{"reason":"${"a".repeat(MAX_REQUEST_LINE_BYTES)}"}}`;
    const over = parseRequest(huge);
    assert.equal(over.ok, false);
    if (!over.ok) {
      assert.equal(over.error.error.code, "invalid-request");
    }
  });
});
