import assert from "node:assert/strict";
import { describe, it } from "node:test";

import { parse as parseShell } from "shell-quote";

import { parseArguments } from "../../../src/command/arguments.ts";
import {
  reopenTabRequest,
  shellQuoteArgs,
  snippetForNode,
  STARTER_TEMPLATES,
  toCliCommand,
  toDryRun,
  toJsonl,
} from "../../../src/console/actions.ts";
import type { HistoryEntry } from "../../../src/extension/history.ts";
import {
  type ApplyRequest,
  PROTOCOL_VERSION,
  type QueryRequest,
  toGroupId,
  toTabId,
  toWindowId,
  validateRequest,
} from "../../../src/protocol/index.ts";

const tabId = (n: number) => {
  const r = toTabId(n);
  if (!r.ok) throw new Error(r.error);
  return r.value;
};

const groupId = (n: number) => {
  const r = toGroupId(n);
  if (!r.ok) throw new Error(r.error);
  return r.value;
};

const windowId = (n: number) => {
  const r = toWindowId(n);
  if (!r.ok) throw new Error(r.error);
  return r.value;
};

describe("console actions: replay, dry-run, CLI quoting, JSONL, and snippets", () => {
  it("converts apply requests to dry-run copies and returns null for query", () => {
    const query: QueryRequest = {
      protocol: PROTOCOL_VERSION,
      command: "query",
      depth: "meta",
    };
    assert.equal(toDryRun(query), null);

    const apply: ApplyRequest = {
      protocol: PROTOCOL_VERSION,
      command: "apply",
      changes: [{ kind: "tab", id: tabId(7), to: { discarded: true } }],
    };
    const dry = toDryRun(apply);
    assert.deepEqual(dry, { ...apply, dryRun: true });
    assert.equal(apply.dryRun, undefined);
  });

  it("safely quotes POSIX shell arguments including quotes, expansions, and control chars", () => {
    assert.equal(shellQuoteArgs(["plain"]), "plain");
    const quoted = shellQuoteArgs(["it's $(rm -rf /)"]);
    assert.deepEqual(parseShell(quoted), ["it's $(rm -rf /)"]);
    const scrubbed = shellQuoteArgs(["line1\nline2\u001b[31m"]);
    assert.doesNotMatch(scrubbed, /[\u0000-\u001f\u007f-\u009f]/);
  });

  it("renders query and apply requests as valid CLI commands", () => {
    const query: QueryRequest = {
      protocol: PROTOCOL_VERSION,
      command: "query",
      depth: "tabs",
      fields: { tab: { include: ["id", "url"] } },
      where: { group: [{ "===": [{ var: "group.title" }, "O'Reilly"] }] },
      pruneEmpty: false,
      meta: { caller: "ops", reason: "Check 'reading' tabs" },
    };
    const qCmd = toCliCommand(query);
    const words = parseShell(qCmd);
    assert.ok(words.every((w): w is string => typeof w === "string"));
    assert.equal(words[0], "declarative-tab-groups");
    const parsed = parseArguments(words.slice(1));
    assert.equal(parsed.kind, "run");
    if (parsed.kind === "run" && parsed.command.command === "query") {
      assert.equal(parsed.command.depth, "tabs");
      assert.deepEqual(parsed.command.fields, {
        tab: { include: ["id", "url"] },
      });
      assert.equal(parsed.command.pruneEmpty, false);
      assert.deepEqual(parsed.command.meta, {
        caller: "ops",
        reason: "Check 'reading' tabs",
      });
      assert.equal(parsed.command.json, true);
    }

    const apply: ApplyRequest = {
      protocol: PROTOCOL_VERSION,
      command: "apply",
      changes: [{ kind: "tab", id: tabId(5), to: null }],
    };
    const aCmd = toCliCommand(apply);
    assert.ok(aCmd.startsWith("printf "));
    assert.ok(aCmd.endsWith(" | declarative-tab-groups apply --from - --json"));
    assert.ok(aCmd.includes('"command":"apply"'));
  });

  it("serializes history entries to JSONL and handles empty history", () => {
    assert.equal(toJsonl([]), "");
    const entry: HistoryEntry = {
      id: "1",
      at: 100,
      durationMs: 5,
      source: "console",
      request: { protocol: PROTOCOL_VERSION, command: "query", depth: "meta" },
      responsePreview: { ok: true },
      responseTruncated: false,
      summary: {
        headline: "query (meta)",
        status: "ok",
        counts: {},
        affectedTabs: [],
      },
    };
    const jsonl = toJsonl([entry, { ...entry, id: "2" }]);
    const lines = jsonl.trimEnd().split("\n");
    assert.equal(lines.length, 2);
    assert.equal(JSON.parse(lines[0]!).id, "1");
    assert.equal(JSON.parse(lines[1]!).id, "2");
  });

  it("builds valid protocol 2 requests for all starter templates, reopen actions, and tree snippets", () => {
    for (const tpl of STARTER_TEMPLATES) {
      const checked = validateRequest(tpl.request);
      assert.equal(checked.ok, true, `template ${tpl.id} must validate`);
    }

    const reopened = reopenTabRequest(
      "https://example.com/page",
      "Example Page",
    );
    assert.equal(validateRequest(reopened).ok, true);
    assert.equal(reopened.meta?.reason, "Reopen Example Page");

    const win = { kind: "window" as const, id: windowId(1), focused: true };
    const grp = {
      kind: "group" as const,
      id: groupId(10),
      title: "Work",
      collapsed: false,
    };
    const t = {
      kind: "tab" as const,
      id: tabId(42),
      url: "https://a.example/",
    };

    const snippets = [
      snippetForNode({ kind: "window", window: win, action: "query" }),
      snippetForNode({ kind: "window", window: win, action: "open-tab" }),
      snippetForNode({ kind: "window", window: win, action: "close" }),
      snippetForNode({ kind: "group", group: grp, action: "query" }),
      snippetForNode({ kind: "group", group: grp, action: "toggle-collapse" }),
      snippetForNode({ kind: "group", group: grp, action: "close" }),
      snippetForNode({ kind: "tab", tab: t, action: "query" }),
      snippetForNode({ kind: "tab", tab: t, action: "discard" }),
      snippetForNode({ kind: "tab", tab: t, action: "ungroup" }),
      snippetForNode({ kind: "tab", tab: t, action: "close" }),
    ];
    for (const snippet of snippets) {
      assert.ok(snippet !== null);
      assert.equal(validateRequest(snippet).ok, true, JSON.stringify(snippet));
    }

    // Missing IDs return null cleanly
    assert.equal(
      snippetForNode({
        kind: "tab",
        tab: { url: "https://a.example/" },
        action: "discard",
      }),
      null,
    );
  });
});
