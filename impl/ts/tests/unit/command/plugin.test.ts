import assert from "node:assert/strict";
import { chmod, mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { delimiter, join } from "node:path";
import { PassThrough, Writable } from "node:stream";
import { describe, it } from "node:test";

import { nodeFiles } from "../../../src/command/install.ts";
import {
  findPlugin,
  isValidPluginName,
  pluginExecutableName,
} from "../../../src/command/plugin.ts";
import { RESPONSE_DEADLINE_MS, runCommand } from "../../../src/command/run.ts";

const makeBuffer = (): {
  readonly stream: Writable;
  readonly text: () => string;
} => {
  const chunks: Buffer[] = [];
  const stream = new Writable({
    write(chunk, _encoding, callback) {
      chunks.push(Buffer.isBuffer(chunk) ? chunk : Buffer.from(String(chunk)));
      callback();
    },
  });
  return {
    stream,
    text: () => Buffer.concat(chunks).toString("utf8"),
  };
};

describe("CLI plugin discovery and dispatch", () => {
  it("validates plugin names and computes executable names", () => {
    assert.equal(isValidPluginName("focus"), true);
    assert.equal(isValidPluginName("review-queue"), true);
    assert.equal(isValidPluginName("tab2"), true);
    assert.equal(isValidPluginName(""), false);
    assert.equal(isValidPluginName("-flag"), false);
    assert.equal(isValidPluginName("bad/path"), false);
    assert.equal(isValidPluginName("BadCase"), false);
    assert.equal(isValidPluginName("a.b"), false);
    assert.equal(pluginExecutableName("focus"), "declarative-tab-groups-focus");
  });

  it("finds the first executable plugin file on PATH, skipping directories and non-executables", async () => {
    const root = await mkdtemp(join(tmpdir(), "dtg-plugin-test-"));
    try {
      const dir1 = join(root, "dir1");
      const dir2 = join(root, "dir2");
      const dir3 = join(root, "dir3");
      await mkdir(dir1);
      await mkdir(dir2);
      await mkdir(dir3);

      // Directory with the same name must be skipped.
      await mkdir(join(dir1, "declarative-tab-groups-demo"));
      // Non-executable file must be skipped.
      const nonExec = join(dir2, "declarative-tab-groups-demo");
      await writeFile(nonExec, "#!/bin/sh\nexit 0\n");
      await chmod(nonExec, 0o644);
      // Executable file in dir3 should be found.
      const execPath = join(dir3, "declarative-tab-groups-demo");
      await writeFile(execPath, "#!/bin/sh\nexit 0\n");
      await chmod(execPath, 0o755);

      const pathEnv = [dir1, "", dir2, dir3].join(delimiter);
      assert.equal(await findPlugin("demo", pathEnv), execPath);
      assert.equal(await findPlugin("missing", pathEnv), null);
      assert.equal(await findPlugin("../escape", pathEnv), null);
    } finally {
      await rm(root, { recursive: true, force: true });
    }
  });

  it("dispatches unknown valid subcommands to resolved plugins with DECLARATIVE_TAB_GROUPS_BIN", async () => {
    const calls: (readonly [
      string,
      readonly string[],
      string,
      string | undefined,
    ])[] = [];
    const out = makeBuffer();
    const err = makeBuffer();
    const stdin = new PassThrough();
    stdin.end();

    const status = await runCommand({
      args: ["focus", "--app", "Google Chrome", "https://example.com"],
      env: { PATH: "/custom/bin" },
      platform: "darwin",
      entry: "/opt/bin/declarative-tab-groups",
      files: nodeFiles,
      stdin,
      stdout: out.stream,
      stderr: err.stream,
      deadlineMs: RESPONSE_DEADLINE_MS,
      findPlugin: async (name, pathEnv) =>
        name === "focus" && pathEnv === "/custom/bin"
          ? "/custom/bin/declarative-tab-groups-focus"
          : null,
      runPlugin: async (executable, args, env, entry) => {
        calls.push([executable, args, entry, env["PATH"]]);
        return 7;
      },
    });

    assert.equal(status, 7);
    assert.equal(out.text(), "");
    assert.equal(err.text(), "");
    assert.deepEqual(calls, [
      [
        "/custom/bin/declarative-tab-groups-focus",
        ["--app", "Google Chrome", "https://example.com"],
        "/opt/bin/declarative-tab-groups",
        "/custom/bin",
      ],
    ]);
  });

  it("falls back to usage error when no plugin matches and never shadows built-ins", async () => {
    const out = makeBuffer();
    const err = makeBuffer();
    const stdin = new PassThrough();
    stdin.end();

    const status = await runCommand({
      args: ["nonexistent", "--flag"],
      env: { PATH: "/empty" },
      platform: "darwin",
      entry: "/opt/bin/declarative-tab-groups",
      files: nodeFiles,
      stdin,
      stdout: out.stream,
      stderr: err.stream,
      deadlineMs: RESPONSE_DEADLINE_MS,
      findPlugin: async () => null,
      runPlugin: async () => {
        throw new Error("should not run");
      },
    });

    assert.equal(status, 2);
    assert.match(err.text(), /unknown command "nonexistent"/);

    // Built-in `status --help` must never call findPlugin.
    let findCalled = false;
    const helpOut = makeBuffer();
    const helpErr = makeBuffer();
    const helpStatus = await runCommand({
      args: ["status", "--help"],
      env: { PATH: "/custom/bin" },
      platform: "darwin",
      entry: "/opt/bin/declarative-tab-groups",
      files: nodeFiles,
      stdin: new PassThrough(),
      stdout: helpOut.stream,
      stderr: helpErr.stream,
      deadlineMs: RESPONSE_DEADLINE_MS,
      findPlugin: async () => {
        findCalled = true;
        return "/custom/bin/declarative-tab-groups-status";
      },
    });

    assert.equal(helpStatus, 0);
    assert.equal(findCalled, false);
    assert.match(helpOut.text(), /declarative-tab-groups status:/);
  });
});
