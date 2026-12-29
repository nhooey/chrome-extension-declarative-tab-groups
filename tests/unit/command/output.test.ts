import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  buildRawRequest,
  EXIT,
  exitStatus,
  output,
  printable,
} from "../../../src/command/output.ts";
import {
  encode,
  failure,
  PROTOCOL_VERSION,
  validateRequest,
} from "../../../src/protocol/index.ts";

describe("command request building and output rendering", () => {
  it("builds query, apply, and status requests", () => {
    const st = buildRawRequest({ command: "status", json: false });
    assert.equal(st.ok, true);
    if (st.ok) {
      const checked = validateRequest(st.value);
      assert.equal(checked.ok, true);
      assert.deepEqual(checked.ok ? checked.value : null, {
        protocol: PROTOCOL_VERSION,
        command: "query",
        depth: "meta",
      });
    }

    const q = buildRawRequest(
      {
        command: "query",
        depth: "tabs",
        meta: { caller: "cli" },
        json: true,
      },
      '{"tab":{"===":[{"var":"tab.discarded"},false]}}',
    );
    assert.equal(q.ok, true);
    if (q.ok) {
      assert.equal(validateRequest(q.value).ok, true);
    }

    const a = buildRawRequest(
      {
        command: "apply",
        from: "-",
        mode: "patch",
        onMismatch: "abort",
        dryRun: true,
        waitForLoad: false,
        meta: { reason: "CLI override" },
        json: false,
      },
      JSON.stringify({
        meta: { caller: "file" },
        changes: [{ kind: "tab", id: 1, to: { discarded: true } }],
      }),
    );
    assert.equal(a.ok, true);
    if (a.ok) {
      const checked = validateRequest(a.value);
      assert.equal(checked.ok, true);
      if (checked.ok && checked.value.command === "apply") {
        assert.equal(checked.value.dryRun, true);
        assert.equal(checked.value.onMismatch, "abort");
        assert.deepEqual(checked.value.meta, {
          caller: "file",
          reason: "CLI override",
        });
      }
    }
  });

  it("renders status, query tree, apply summary, and precondition failures", () => {
    const statusOut = output(
      { command: "status", json: false },
      {
        kind: "line",
        line: encode({
          protocol: 2,
          ok: true,
          command: "query",
          capturedAt: 1,
          extension: "0.2.0",
          browser: { name: "Brave", version: "158.0.0.0" },
        }).trimEnd(),
      },
      "0.2.0",
    );
    assert.equal(statusOut.status, EXIT.success);
    assert.equal(
      statusOut.stdout,
      "declarative-tab-groups 0.2.0\nextension 0.2.0\nBrave 158.0.0.0\n",
    );

    const applyOut = output(
      {
        command: "apply",
        from: "-",
        dryRun: false,
        waitForLoad: false,
        json: false,
      },
      {
        kind: "line",
        line: encode({
          protocol: 2,
          ok: true,
          command: "apply",
          dryRun: false,
          applied: [
            { index: 0, kind: "tab", id: 4, newId: 9, detail: "discarded" },
          ],
          unchanged: [],
          skipped: [
            {
              index: 1,
              kind: "tab",
              id: 5,
              reason: "unsubmitted-form",
              message: "tab 5 holds an unsubmitted form",
            },
          ],
          failed: [],
          loading: 0,
        }).trimEnd(),
      },
      "0.2.0",
    );
    assert.equal(applyOut.status, EXIT.kept);
    assert.match(applyOut.stdout, /applied \[0\] tab #4 → #9: discarded/);
    assert.match(applyOut.stdout, /skipped \[1\] tab #5 \(unsubmitted-form\)/);

    const abortOut = output(
      {
        command: "apply",
        from: "-",
        dryRun: false,
        waitForLoad: false,
        json: false,
      },
      {
        kind: "line",
        line: encode(
          failure("precondition-failed", "1 precondition failed", [
            {
              scope: "require",
              index: 0,
              reason: "precondition-failed",
              message: "require rule #0 evaluated to false",
            },
          ]),
        ).trimEnd(),
      },
      "0.2.0",
    );
    assert.equal(abortOut.status, EXIT.failure);
    assert.match(abortOut.stderr, /precondition-failed/);
    assert.match(abortOut.stderr, /require\[0\]/);
  });

  it("maps exit statuses and strips terminal control characters", () => {
    assert.equal(
      exitStatus(failure("not-connected", "down")),
      EXIT.notConnected,
    );
    assert.equal(exitStatus(failure("invalid-request", "bad")), EXIT.failure);
    assert.equal(printable("hello\u001b[31mworld"), "hello\uFFFD[31mworld");
  });
});
