// The command as a process, against a socket the test serves in the
// host's place: it records each request line and answers with a canned
// response line.

import assert from "node:assert/strict";
import { rm, writeFile } from "node:fs/promises";
import { createServer, type Server } from "node:net";
import { join } from "node:path";
import { afterEach, beforeEach, describe, it } from "node:test";

import { VERSION } from "../../src/command/version.ts";
import {
  type ApplySuccess,
  encode,
  failure,
  type QuerySuccess,
  type Response,
  toGroupId,
  toTabId,
  toWindowId,
} from "../../src/protocol/index.ts";
import {
  COMMAND_ENTRY,
  type Finished,
  runProgram,
  shortTemporaryFolder,
  staleSocket,
} from "../helpers/processes.ts";

const queryMeta: QuerySuccess = {
  protocol: 2,
  ok: true,
  command: "query",
  capturedAt: 1_700_000_000_000,
  extension: "0.2.0",
  browser: { name: "Google Chrome", version: "142.0.7444.176" },
};

const unwrap = <T>(
  r:
    | { readonly ok: true; readonly value: T }
    | { readonly ok: false; readonly error: string },
): T => {
  if (!r.ok) {
    throw new Error(r.error);
  }
  return r.value;
};

const queryTree: QuerySuccess = {
  ...queryMeta,
  windows: [
    {
      kind: "window",
      id: unwrap(toWindowId(7)),
      focused: false,
      tabCount: 2,
      items: [
        {
          kind: "group",
          id: unwrap(toGroupId(20)),
          title: "Reading",
          color: "blue",
          collapsed: false,
          tabCount: 2,
          tabs: [
            {
              kind: "tab",
              id: unwrap(toTabId(101)),
              url: "https://a.example/",
              title: "A",
            },
            {
              kind: "tab",
              id: unwrap(toTabId(102)),
              url: "https://b.example/",
              title: "B",
              discarded: true,
            },
          ],
        },
      ],
    },
  ],
};

const applySuccess: ApplySuccess = {
  protocol: 2,
  ok: true,
  command: "apply",
  dryRun: false,
  applied: [{ index: 0, kind: "tab", id: 101, detail: "discarded tab" }],
  unchanged: [],
  skipped: [],
  failed: [],
  loading: 0,
};

describe("the command as a process", () => {
  let folder = "";
  let socket = "";
  let server: Server | null = null;
  let requests: unknown[] = [];

  /** Serves the socket, answering every request line with `answer`, or closing for null. */
  const serve = (answer: string | null): Promise<void> =>
    new Promise((resolve) => {
      server = createServer((connection) => {
        let buffered = "";
        connection.on("data", (chunk: Buffer) => {
          buffered += chunk.toString("utf8");
          const end = buffered.indexOf("\n");
          if (end !== -1) {
            requests.push(JSON.parse(buffered.slice(0, end)));
            if (answer === null) {
              connection.destroy();
            } else {
              connection.write(answer);
            }
          }
        });
        connection.on("error", () => undefined);
      });
      server.listen(socket, resolve);
    });

  const respond = (response: Response): Promise<void> =>
    serve(encode(response));

  const command = (args: readonly string[], input = ""): Promise<Finished> =>
    runProgram(
      COMMAND_ENTRY,
      args,
      { DECLARATIVE_TAB_GROUPS_SOCKET: socket },
      input,
    );

  beforeEach(async () => {
    folder = await shortTemporaryFolder();
    socket = join(folder, "h.sock");
    requests = [];
  });

  afterEach(async () => {
    await new Promise<void>((resolve) =>
      server === null ? resolve() : server.close(() => resolve()),
    );
    server = null;
    await rm(folder, { recursive: true, force: true });
  });

  it("runs query with projection, where filter, and provenance", async () => {
    await respond(queryTree);
    const finished = await command([
      "query",
      "--depth",
      "tabs",
      "--include-tab-fields",
      "id,url,title,discarded",
      "--where",
      '{"group":{"===":[{"var":"group.title"},"Reading"]}}',
      "--caller",
      "cli-test",
      "--reason",
      "Inspect reading group",
    ]);
    assert.equal(finished.status, 0);
    assert.equal(finished.stderr, "");
    assert.match(finished.stdout, /window #7/);
    assert.match(finished.stdout, /group #20 "Reading" \[blue\]/);
    assert.match(
      finished.stdout,
      /tab #102 https:\/\/b\.example\/ "B" \[discarded\]/,
    );
    assert.deepEqual(requests, [
      {
        protocol: 2,
        command: "query",
        meta: { caller: "cli-test", reason: "Inspect reading group" },
        depth: "tabs",
        fields: { tab: { include: ["id", "url", "title", "discarded"] } },
        where: { group: [{ "===": [{ var: "group.title" }, "Reading"] }] },
      },
    ]);
  });

  it("reads apply payload from standard input with --from - and forwards overrides", async () => {
    const received = `${JSON.stringify(applySuccess, null, 0)}\n`;
    await serve(received);
    const finished = await command(
      [
        "apply",
        "--from",
        "-",
        "--dry-run",
        "--mode",
        "patch",
        "--on-mismatch",
        "abort",
        "--caller",
        "sweeper",
        "--json",
      ],
      JSON.stringify({
        changes: [{ kind: "tab", id: 101, to: { discarded: true } }],
      }),
    );
    assert.deepEqual(finished, { status: 0, stdout: received, stderr: "" });
    assert.deepEqual(requests, [
      {
        protocol: 2,
        command: "apply",
        meta: { caller: "sweeper" },
        mode: "patch",
        onMismatch: "abort",
        dryRun: true,
        changes: [{ kind: "tab", id: 101, to: { discarded: true } }],
      },
    ]);
  });

  it("reads apply payload from a file with --from <file>", async () => {
    await respond(applySuccess);
    const file = join(folder, "changes.json");
    await writeFile(
      file,
      JSON.stringify({
        changes: [{ kind: "tab", id: 101, to: { discarded: true } }],
      }),
    );
    const finished = await command(["apply", "--from", file]);
    assert.equal(finished.status, 0);
    assert.match(
      finished.stdout,
      /^apply: applied 1, unchanged 0, skipped 0, failed 0\n/,
    );
    assert.deepEqual(requests, [
      {
        protocol: 2,
        command: "apply",
        changes: [{ kind: "tab", id: 101, to: { discarded: true } }],
      },
    ]);
  });

  it("exits 3 when apply skipped a tab with an unsubmitted form", async () => {
    await respond({
      ...applySuccess,
      applied: [],
      skipped: [
        {
          index: 0,
          kind: "tab",
          id: 101,
          reason: "unsubmitted-form",
          message: "tab 101 holds an unsubmitted form",
        },
      ],
    });
    const finished = await command(
      ["apply", "--from", "-"],
      JSON.stringify({ changes: [{ kind: "tab", id: 101, to: null }] }),
    );
    assert.equal(finished.status, 3);
    assert.match(
      finished.stdout,
      /skipped \[0\] tab #101 \(unsubmitted-form\)/,
    );
  });

  it("prints the versions for status via query --depth meta", async () => {
    await respond(queryMeta);
    assert.deepEqual(await command(["status"]), {
      status: 0,
      stdout: `declarative-tab-groups ${VERSION}\nextension 0.2.0\nGoogle Chrome 142.0.7444.176\n`,
      stderr: "",
    });
    assert.deepEqual(requests, [
      { protocol: 2, command: "query", depth: "meta" },
    ]);
  });

  it("exits 1 on a failure response, printing mismatch details on standard error", async () => {
    await respond(
      failure(
        "precondition-failed",
        "apply aborted due to precondition mismatch",
        [
          {
            scope: "require",
            index: 0,
            reason: "precondition-failed",
            message: "require rule 0 evaluated to false",
          },
        ],
      ),
    );
    const finished = await command(
      ["apply", "--from", "-"],
      JSON.stringify({ changes: [] }),
    );
    assert.equal(finished.status, 1);
    assert.equal(finished.stdout, "");
    assert.match(
      finished.stderr,
      /precondition-failed: apply aborted due to precondition mismatch\n {2}require\[0\] \(precondition-failed\): require rule 0 evaluated to false\n/,
    );
  });

  it("exits 4 on the failure not-connected", async () => {
    await respond(failure("not-connected", "Chrome is not running"));
    const finished = await command(["status"]);
    assert.equal(finished.status, 4);
    assert.match(finished.stderr, /not-connected: Chrome is not running/);
  });

  it("exits 4 when no socket exists", async () => {
    const finished = await command(["status"]);
    assert.equal(finished.status, 4);
    assert.match(
      finished.stderr,
      /^declarative-tab-groups: not-connected: no host answers on /,
    );
  });

  it("exits 4 when the socket refuses the connection", async () => {
    await staleSocket(socket);
    const finished = await command(["status", "--json"]);
    assert.equal(finished.status, 4);
    assert.match(
      finished.stdout,
      /^\{"protocol":2,"ok":false,"error":\{"code":"not-connected"/,
    );
  });

  it("exits 4 when the host closes the connection without answering", async () => {
    await serve(null);
    const finished = await command(["status"]);
    assert.equal(finished.status, 4);
    assert.match(finished.stderr, /closed the connection without answering/);
  });

  it("exits 2 on each usage error, without connecting", async () => {
    await respond(applySuccess);
    for (const args of [
      [],
      ["open"],
      ["get", "--group", "g"],
      ["set", "--group", "g"],
      ["query", "--depth", "invalid"],
      ["query", "--include-tab-fields", "url", "--exclude-tab-fields", "title"],
      ["query", "--where", "{bad"],
      ["apply"],
      ["apply", "--from", join(folder, "missing.json")],
      ["apply", "--from", "-", "--mode", "merge"],
      ["apply", "--from", "-", "--on-mismatch", "ignore"],
      ["status", "extra"],
    ]) {
      const finished = await command(args, "{}");
      assert.equal(finished.status, 2, JSON.stringify(args));
      assert.equal(finished.stdout, "");
      assert.match(
        finished.stderr,
        /^declarative-tab-groups: .*\nRun "declarative-tab-groups( [a-z-]+)? --help" for usage\.\n$/,
      );
    }
    assert.deepEqual(requests, []);
  });

  it("exits 2 when the socket path is too long", async () => {
    const finished = await runProgram(COMMAND_ENTRY, ["status"], {
      DECLARATIVE_TAB_GROUPS_SOCKET: `/${"x".repeat(120)}`,
    });
    assert.equal(finished.status, 2);
    assert.match(finished.stderr, /holds at most 103/);
  });

  it("prints help and the version, exiting 0", async () => {
    for (const args of [
      ["--help"],
      ["query", "--help"],
      ["apply", "--help"],
      ["status", "--help"],
    ]) {
      const finished = await command(args);
      assert.equal(finished.status, 0);
      assert.match(finished.stdout, /\nExample:\n/);
    }
    assert.deepEqual(await command(["--version"]), {
      status: 0,
      stdout: `declarative-tab-groups ${VERSION}\n`,
      stderr: "",
    });
  });
});
