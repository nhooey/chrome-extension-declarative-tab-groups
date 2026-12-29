import assert from "node:assert/strict";
import { describe, it } from "node:test";

import { parseArguments, usageText } from "../../../src/command/arguments.ts";
import {
  APPLY_HELP,
  MAIN_HELP,
  QUERY_HELP,
  STATUS_HELP,
} from "../../../src/command/help.ts";

const usageError = (args: readonly string[]): string => {
  const result = parseArguments(args);
  assert.equal(result.kind, "usage-error", JSON.stringify(result));
  return result.message;
};

describe("parseArguments (protocol 2 CLI)", () => {
  it("parses query with depth, field projections, where, provenance, and json", () => {
    assert.deepEqual(
      parseArguments([
        "query",
        "--browser",
        "brave",
        "--depth",
        "tabs",
        "--include-window-fields",
        "id,focused",
        "--exclude-tab-fields",
        "pendingUrl,muted",
        "--where",
        '{"tab":{"===":[{"var":"tab.discarded"},false]}}',
        "--no-prune-empty",
        "--caller",
        "cli",
        "--reason",
        "Inspect tabs",
        "--json",
      ]),
      {
        kind: "run",
        command: {
          command: "query",
          browser: "brave",
          depth: "tabs",
          fields: {
            window: { include: ["id", "focused"] },
            tab: { exclude: ["pendingUrl", "muted"] },
          },
          where: {
            kind: "inline",
            text: '{"tab":{"===":[{"var":"tab.discarded"},false]}}',
          },
          pruneEmpty: false,
          meta: { caller: "cli", reason: "Inspect tabs" },
          json: true,
        },
      },
    );
  });

  it("rejects invalid query flags", () => {
    assert.match(usageError(["query", "--depth", "deep"]), /--depth/);
    assert.match(
      usageError([
        "query",
        "--include-tab-fields",
        "id",
        "--exclude-tab-fields",
        "url",
      ]),
      /cannot both be given/,
    );
    assert.match(
      usageError(["query", "--include-tab-fields", "bogus"]),
      /unknown field/,
    );
    assert.match(
      usageError(["query", "--where", "{}", "--where-from", "-"]),
      /cannot both be given/,
    );
    assert.match(usageError(["query", "extra"]), /takes no arguments/);
  });

  it("parses apply with --from, mode, on-mismatch, dry-run, wait-for-load, and provenance", () => {
    assert.deepEqual(
      parseArguments([
        "apply",
        "--from",
        "-",
        "--mode",
        "replace",
        "--on-mismatch",
        "abort",
        "--dry-run",
        "--wait-for-load",
        "--caller",
        "sweeper",
        "--reason",
        "Sleep idle tabs",
        "--json",
      ]),
      {
        kind: "run",
        command: {
          command: "apply",
          from: "-",
          mode: "replace",
          onMismatch: "abort",
          dryRun: true,
          waitForLoad: true,
          meta: { caller: "sweeper", reason: "Sleep idle tabs" },
          json: true,
        },
      },
    );
  });

  it("rejects invalid apply flags and removed legacy set/get commands", () => {
    assert.equal(usageError(["apply"]), "apply needs --from <file>");
    assert.match(
      usageError(["apply", "--from", "-", "--mode", "merge"]),
      /--mode/,
    );
    assert.match(
      usageError(["apply", "--from", "-", "--on-mismatch", "fail"]),
      /--on-mismatch/,
    );
    assert.match(usageError(["set", "--group", "g"]), /unknown command "set"/);
    assert.match(usageError(["get", "--group", "g"]), /unknown command "get"/);
  });

  it("parses status, help, version, and usage errors", () => {
    assert.deepEqual(parseArguments(["status", "--browser=chrome", "--json"]), {
      kind: "run",
      command: { command: "status", browser: "chrome", json: true },
    });
    assert.deepEqual(parseArguments(["--help"]), {
      kind: "help",
      text: MAIN_HELP,
    });
    assert.deepEqual(parseArguments(["query", "--help"]), {
      kind: "help",
      text: QUERY_HELP,
    });
    assert.deepEqual(parseArguments(["apply", "-h"]), {
      kind: "help",
      text: APPLY_HELP,
    });
    assert.deepEqual(parseArguments(["status", "--help"]), {
      kind: "help",
      text: STATUS_HELP,
    });
    assert.deepEqual(parseArguments(["--version"]), { kind: "version" });
    assert.match(
      usageText("oops", "apply"),
      /declarative-tab-groups apply --help/,
    );
  });
});
