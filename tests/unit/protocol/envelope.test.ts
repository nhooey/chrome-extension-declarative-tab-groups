import assert from "node:assert/strict";
import { describe, it } from "node:test";

import {
  PROTOCOL_VERSION,
  validateExtensionMessage,
  validateHostMessage,
} from "../../../src/protocol/index.ts";

describe("protocol v2 native-messaging envelopes", () => {
  it("validates hello and request envelopes from the host", () => {
    assert.deepEqual(validateHostMessage({ hello: { protocol: 2 } }), {
      ok: true,
      value: { hello: { protocol: 2 } },
    });
    assert.deepEqual(
      validateHostMessage({ hello: { refused: "unsupported-browser" } }),
      {
        ok: true,
        value: { hello: { refused: "unsupported-browser" } },
      },
    );
    const req = validateHostMessage({
      id: "1",
      request: { protocol: 2, command: "query", depth: "meta" },
    });
    assert.equal(req.ok, true);
  });

  it("rejects protocol 1 hello with unsupported-protocol", () => {
    const bad = validateHostMessage({ hello: { protocol: 1 } });
    assert.equal(bad.ok, false);
    if (!bad.ok) {
      assert.equal(bad.error.id, null);
      assert.equal(bad.error.failure.protocol, PROTOCOL_VERSION);
      assert.equal(bad.error.failure.error.code, "unsupported-protocol");
    }
  });

  it("preserves envelope id when a request or response inside it is invalid", () => {
    const badReq = validateHostMessage({
      id: "req-9",
      request: { protocol: 2, command: "bogus" },
    });
    assert.equal(badReq.ok, false);
    if (!badReq.ok) {
      assert.equal(badReq.error.id, "req-9");
      assert.equal(badReq.error.failure.error.code, "invalid-request");
    }

    const badRes = validateExtensionMessage({
      id: "res-4",
      response: { protocol: 2, ok: true, command: "query" },
    });
    assert.equal(badRes.ok, false);
    if (!badRes.ok) {
      assert.equal(badRes.error.id, "res-4");
      assert.equal(badRes.error.failure.error.code, "internal");
    }
  });
});
