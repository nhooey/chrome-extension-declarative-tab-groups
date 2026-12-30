import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  applyFormTargetIds,
  compileApply,
} from "../../../src/extension/compile-apply.ts";
import { observeBrowser } from "../../../src/extension/read-state.ts";
import {
  type ApplyRequest,
  toGroupId,
  toSymbolicRef,
  toTabId,
} from "../../../src/protocol/index.ts";
import {
  fakeChrome,
  servicesOf,
  tab,
  world,
} from "../../helpers/fake-chrome.ts";

const tid = (n: number) => {
  const r = toTabId(n);
  assert.equal(r.ok, true);
  return r.value;
};
const gid = (n: number) => {
  const r = toGroupId(n);
  assert.equal(r.ok, true);
  return r.value;
};
const ref = (s: string) => {
  const r = toSymbolicRef(s);
  assert.equal(r.ok, true);
  return r.value;
};

const setupState = async (
  w: ReturnType<typeof world>,
  request: ApplyRequest,
  startNow = 10_000_000,
) => {
  const fake = fakeChrome(w, { startNow });
  const services = servicesOf(fake);
  return observeBrowser(services, services.versions, {
    formTargets: (initial) => applyFormTargetIds(initial, request),
  });
};

describe("pure compileApply", () => {
  const baseWorld = () =>
    world({
      windows: [{ id: 1, type: "normal", focused: true, tabIds: [10, 11, 12] }],
      tabs: [
        tab(10, 1, { active: true, lastAccessed: 9_999_000 }),
        tab(11, 1, {
          groupId: 50,
          url: "https://idle.example/",
          lastAccessed: 1_000_000,
        }),
        tab(12, 1, {
          groupId: 50,
          url: "https://form.example/",
          lastAccessed: 1_000_000,
          frames: [{ result: true }],
        }),
      ],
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

  it("aborts with zero mutations when require or an abort-policy change fails", async () => {
    const req: ApplyRequest = {
      protocol: 2,
      command: "apply",
      onMismatch: "abort",
      require: [{ "===": [{ var: "byId.group.50.title" }, "Wrong"] }],
      changes: [
        { kind: "tab", id: tid(10), to: { discarded: true } },
        { kind: "tab", id: tid(11), to: { discarded: true } },
      ],
    };
    const state = await setupState(baseWorld(), req);
    const compiled = compileApply(state, req, true);
    assert.equal(compiled.kind, "aborted");
    if (compiled.kind === "aborted") {
      assert.equal(compiled.failure.error.code, "precondition-failed");
      assert.equal(compiled.failure.error.mismatches?.length, 2);
      assert.equal(compiled.failure.error.mismatches?.[0]?.scope, "require");
      assert.equal(compiled.failure.error.mismatches?.[1]?.reason, "active");
    }
  });

  it("skips active, gone, and unsubmitted-form tabs in skip mode while ordering discard last", async () => {
    const req: ApplyRequest = {
      protocol: 2,
      command: "apply",
      onMismatch: "skip",
      changes: [
        { kind: "tab", id: tid(11), to: { groupId: null, discarded: true } },
        { kind: "tab", id: tid(10), to: { discarded: true } },
        { kind: "tab", id: tid(12), to: { discarded: true } },
        { kind: "tab", id: tid(999), to: { discarded: true } },
      ],
    };
    const state = await setupState(baseWorld(), req);
    const compiled = compileApply(state, req, true);
    assert.equal(compiled.kind, "execute");
    if (compiled.kind === "execute") {
      assert.deepEqual(
        compiled.steps.map((s) => s.kind),
        ["ungroup-tabs", "discard-tab"],
      );
      assert.equal(compiled.plannedApplied.length, 1);
      assert.deepEqual(
        compiled.skipped.map((s) => s.reason),
        ["active", "unsubmitted-form", "gone"],
      );
    }
  });

  it("allows discarding an unsubmitted-form tab when force is true", async () => {
    const req: ApplyRequest = {
      protocol: 2,
      command: "apply",
      changes: [
        { kind: "tab", id: tid(12), force: true, to: { discarded: true } },
      ],
    };
    const state = await setupState(baseWorld(), req);
    const compiled = compileApply(state, req, true);
    assert.equal(compiled.kind, "execute");
    if (compiled.kind === "execute") {
      assert.deepEqual(
        compiled.steps.map((s) => s.kind),
        ["discard-tab"],
      );
    }
  });

  it("supports dryRun and file:// access pre-check", async () => {
    const fileReq: ApplyRequest = {
      protocol: 2,
      command: "apply",
      changes: [{ kind: "tab", to: { url: "file:///tmp/notes.html" } }],
    };
    const state = await setupState(baseWorld(), fileReq);
    const refused = compileApply(state, fileReq, false);
    assert.equal(refused.kind, "aborted");
    if (refused.kind === "aborted") {
      assert.equal(refused.failure.error.code, "invalid-request");
    }

    const dryReq: ApplyRequest = {
      protocol: 2,
      command: "apply",
      dryRun: true,
      changes: [{ kind: "tab", id: tid(11), to: { discarded: true } }],
    };
    const dry = compileApply(state, dryReq, true);
    assert.equal(dry.kind, "dry-run");
    if (dry.kind === "dry-run") {
      assert.equal(dry.response.dryRun, true);
      assert.equal(dry.response.applied.length, 1);
    }
  });

  it("replaces group metadata and tabs in replace mode while keeping unsubmitted forms", async () => {
    const req: ApplyRequest = {
      protocol: 2,
      command: "apply",
      mode: "replace",
      waitForLoad: true,
      changes: [
        {
          kind: "group",
          id: gid(50),
          to: {
            title: "Reading",
            tabs: [{ url: "https://new.example/", discarded: true }],
          },
        },
      ],
    };
    const state = await setupState(baseWorld(), req);
    const compiled = compileApply(state, req, true);
    assert.equal(compiled.kind, "execute");
    if (compiled.kind === "execute") {
      const kinds = compiled.steps.map((s) => s.kind);
      // update-group resets color blue -> grey in replace mode, closes clean tab 11,
      // keeps unsubmitted tab 12, opens new tab, groups it, waits for load, discards last.
      assert.deepEqual(kinds, [
        "update-group",
        "close-tabs",
        "open-tab",
        "group-tabs",
        "wait-for-load",
        "discard-tab",
      ]);
      const closeStep = compiled.steps[1];
      assert.equal(closeStep?.kind, "close-tabs");
      if (closeStep?.kind === "close-tabs") {
        assert.deepEqual(closeStep.tabIds, [11]);
      }
    }
  });

  it("wires symbolic refs across window, group, and tab creation", async () => {
    const req: ApplyRequest = {
      protocol: 2,
      command: "apply",
      changes: [
        { kind: "window", ref: ref("$w"), to: { url: "https://a.example/" } },
        {
          kind: "group",
          ref: ref("$g"),
          to: {
            windowId: { ref: ref("$w") },
            title: "New",
            tabs: [{ url: "https://b.example/" }],
          },
        },
        {
          kind: "tab",
          to: {
            windowId: { ref: ref("$w") },
            groupId: { ref: ref("$g") },
            url: "https://c.example/",
          },
        },
      ],
    };
    const state = await setupState(world(), req);
    const compiled = compileApply(state, req, true);
    assert.equal(compiled.kind, "execute");
    if (compiled.kind === "execute") {
      assert.deepEqual(
        compiled.steps.map((s) => s.kind),
        ["create-window", "open-tab", "group-tabs", "open-tab", "group-tabs"],
      );
    }
  });
});
