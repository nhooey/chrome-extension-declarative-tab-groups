import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  evalBoolean,
  evalRule,
  MAX_RULE_DEPTH,
  MAX_RULE_NODES,
  parseRule,
} from "../../../src/protocol/index.ts";

const mustParse = (raw: unknown) => {
  const parsed = parseRule(raw, "rule");
  assert.equal(
    parsed.ok,
    true,
    parsed.ok ? "" : `expected ok, got: ${parsed.error}`,
  );
  return parsed.value;
};

describe("JsonLogic parser", () => {
  it("accepts valid primitives, arrays, and strict operators", () => {
    const rule = mustParse({
      and: [
        { "===": [{ var: "tab.active" }, false] },
        { "!==": [{ var: "tab.status" }, "loading"] },
        {
          ">=": [
            { "-": [{ var: "now" }, { var: "tab.lastAccessed" }] },
            1800000,
          ],
        },
      ],
    });
    assert.equal(
      evalBoolean(rule, {
        now: 2_000_000,
        tab: { active: false, status: "complete", lastAccessed: 100_000 },
      }),
      true,
    );
  });

  it("rejects loose == and != with actionable messages", () => {
    const eq = parseRule({ "==": [{ var: "a" }, 1] }, "where.tab");
    assert.equal(eq.ok, false);
    if (!eq.ok) {
      assert.match(eq.error, /strict "==="/);
    }
    const ne = parseRule({ "!=": [{ var: "a" }, 1] }, "where.tab");
    assert.equal(ne.ok, false);
    if (!ne.ok) {
      assert.match(ne.error, /strict "!=="$/);
    }
  });

  it("rejects unknown operators, multi-key objects, and non-finite numbers", () => {
    assert.equal(parseRule({ method: ["a"] }, "rule").ok, false);
    assert.equal(parseRule({ "===": [1, 1], "!==": [1, 2] }, "rule").ok, false);
    assert.equal(parseRule({}, "rule").ok, false);
    assert.equal(parseRule(Number.NaN, "rule").ok, false);
    assert.equal(parseRule(Number.POSITIVE_INFINITY, "rule").ok, false);
    assert.equal(parseRule({ all: [{ var: "tabs" }] }, "rule").ok, false);
    assert.equal(parseRule({ var: [] }, "rule").ok, false);
    assert.equal(parseRule({ var: { "+": [1, 2] } }, "rule").ok, false);
  });

  it("enforces MAX_RULE_DEPTH and MAX_RULE_NODES", () => {
    const buildDeep = (depth: number): unknown =>
      depth === 0 ? true : { "!": buildDeep(depth - 1) };
    assert.equal(parseRule(buildDeep(MAX_RULE_DEPTH + 1), "rule").ok, false);
    const wide = Array.from({ length: MAX_RULE_NODES + 1 }, () => 1);
    assert.equal(parseRule(wide, "rule").ok, false);
  });
});

describe("JsonLogic evaluator", () => {
  it("supports var lookup with default and blocks prototype traversal", () => {
    const data = { tab: { title: "Docs", tags: ["a", "b"] } };
    assert.equal(evalRule(mustParse({ var: "tab.title" }), data), "Docs");
    assert.equal(evalRule(mustParse({ var: "tab.tags.1" }), data), "b");
    assert.equal(
      evalRule(mustParse({ var: ["tab.missing", "fallback"] }), data),
      "fallback",
    );
    assert.equal(evalRule(mustParse({ var: "" }), "whole"), "whole");
    assert.equal(evalRule(mustParse({ var: "__proto__" }), data), null);
    assert.equal(evalRule(mustParse({ var: "tab.constructor" }), data), null);
    assert.equal(evalRule(mustParse({ var: "tab.toString" }), data), null);
    assert.equal(
      evalRule(mustParse({ var: "tab.prototype.polluted" }), data),
      null,
    );
  });

  it("supports missing and missing_some", () => {
    const data = { a: 1, b: "", c: null };
    assert.deepEqual(
      evalRule(mustParse({ missing: ["a", "b", "c", "d"] }), data),
      ["b", "c", "d"],
    );
    assert.deepEqual(
      evalRule(mustParse({ missing_some: [1, ["a", "d"]] }), data),
      [],
    );
    assert.deepEqual(
      evalRule(mustParse({ missing_some: [2, ["a", "d"]] }), data),
      ["d"],
    );
  });

  it("supports logic, if, strict comparisons, and 3-arg range checks", () => {
    assert.equal(evalRule(mustParse({ and: [true, "ok"] }), {}), "ok");
    assert.deepEqual(evalRule(mustParse({ and: [true, [], "ok"] }), {}), []);
    assert.equal(evalBoolean(mustParse({ "!": [[]] }), {}), true);
    assert.equal(evalBoolean(mustParse({ "!!": [[]] }), {}), false);
    assert.equal(
      evalRule(mustParse({ or: [false, "", "hit", "next"] }), {}),
      "hit",
    );
    assert.equal(
      evalRule(mustParse({ if: [false, "a", true, "b", "c"] }), {}),
      "b",
    );
    assert.equal(evalRule(mustParse({ "<=": [1, 5, 10] }), {}), true);
    assert.equal(evalRule(mustParse({ "<": [1, 5, 5] }), {}), false);
    assert.equal(evalRule(mustParse({ ">": [10, 5, 1] }), {}), true);
    assert.equal(evalRule(mustParse({ ">=": [10, 10, 1] }), {}), true);
  });

  it("supports arithmetic without throwing on division by zero", () => {
    assert.equal(evalRule(mustParse({ "+": [1, 2, 3] }), {}), 6);
    assert.equal(evalRule(mustParse({ "+": "42" }), {}), 42);
    assert.equal(evalRule(mustParse({ "-": [10, 3] }), {}), 7);
    assert.equal(evalRule(mustParse({ "-": 5 }), {}), -5);
    assert.equal(evalRule(mustParse({ "*": [2, 3, 4] }), {}), 24);
    assert.equal(evalRule(mustParse({ "/": [10, 2] }), {}), 5);
    assert.equal(evalRule(mustParse({ "/": [10, 0] }), {}), null);
    assert.equal(evalRule(mustParse({ "%": [10, 3] }), {}), 1);
    assert.equal(evalRule(mustParse({ "%": [10, 0] }), {}), null);
    assert.equal(evalRule(mustParse({ min: [5, 2, 9] }), {}), 2);
    assert.equal(evalRule(mustParse({ max: [5, 2, 9] }), {}), 9);
  });

  it("supports string and array operators (in, cat, substr, all, some, none)", () => {
    assert.equal(
      evalRule(mustParse({ in: ["github.com", { var: "url" }] }), {
        url: "https://github.com/nhooey",
      }),
      true,
    );
    assert.equal(
      evalRule(mustParse({ in: ["complete", ["complete", "unloaded"]] }), {}),
      true,
    );
    assert.equal(evalRule(mustParse({ cat: ["a", "-", 2] }), {}), "a-2");
    assert.equal(evalRule(mustParse({ substr: ["abcdef", 1, 3] }), {}), "bcd");
    assert.equal(evalRule(mustParse({ substr: ["abcdef", -2] }), {}), "ef");
    assert.equal(
      evalRule(mustParse({ substr: ["abcdef", 1, -1] }), {}),
      "bcde",
    );

    const group = { tabs: [{ active: false }, { active: false }] };
    assert.equal(
      evalRule(
        mustParse({
          all: [{ var: "tabs" }, { "===": [{ var: "active" }, false] }],
        }),
        group,
      ),
      true,
    );
    assert.equal(
      evalRule(
        mustParse({
          all: [{ var: "tabs" }, { "===": [{ var: "active" }, false] }],
        }),
        { tabs: [] },
      ),
      false,
    );
    assert.equal(
      evalRule(
        mustParse({
          some: [{ var: "tabs" }, { "===": [{ var: "active" }, true] }],
        }),
        group,
      ),
      false,
    );
    assert.equal(
      evalRule(
        mustParse({
          none: [{ var: "tabs" }, { "===": [{ var: "active" }, true] }],
        }),
        group,
      ),
      true,
    );
  });
});
