import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  GROUP_FIELDS,
  MUTABLE_GROUP_FIELDS,
  MUTABLE_TAB_FIELDS,
  TAB_FIELDS,
  toGroupId,
  toSymbolicRef,
  toTabId,
  toWindowId,
} from "../../../src/protocol/index.ts";

describe("protocol schema and branded IDs", () => {
  it("brands non-negative safe integers for window, group, and tab IDs", () => {
    for (const ctor of [toWindowId, toGroupId, toTabId]) {
      assert.deepEqual(ctor(0), { ok: true, value: 0 });
      assert.deepEqual(ctor(42), { ok: true, value: 42 });
      assert.equal(ctor(-1).ok, false);
      assert.equal(ctor(1.5).ok, false);
      assert.equal(ctor(Number.NaN).ok, false);
      assert.equal(ctor(Number.POSITIVE_INFINITY).ok, false);
      assert.equal(ctor("42").ok, false);
      assert.equal(ctor(null).ok, false);
    }
  });

  it("validates symbolic references", () => {
    assert.deepEqual(toSymbolicRef("$win"), { ok: true, value: "$win" });
    assert.deepEqual(toSymbolicRef("$group_1-a"), {
      ok: true,
      value: "$group_1-a",
    });
    assert.equal(toSymbolicRef("win").ok, false);
    assert.equal(toSymbolicRef("$").ok, false);
    assert.equal(toSymbolicRef("$bad space").ok, false);
    assert.equal(toSymbolicRef(`$${"a".repeat(64)}`).ok, false);
    assert.equal(toSymbolicRef(123).ok, false);
  });

  it("keeps every mutable field a subset of its node's readable fields", () => {
    const groupSet = new Set<string>(GROUP_FIELDS);
    for (const field of MUTABLE_GROUP_FIELDS) {
      assert.ok(groupSet.has(field), `mutable group field ${field}`);
    }
    const tabSet = new Set<string>(TAB_FIELDS);
    for (const field of MUTABLE_TAB_FIELDS) {
      assert.ok(tabSet.has(field), `mutable tab field ${field}`);
    }
  });
});
