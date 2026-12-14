// The command's edge: it reads `--urls-from`, sends one request line to the
// host's socket, reads one response line, and prints. It connects once:
// it never starts Chrome or any other program, and never retries.
// `install` and `uninstall` go to their own edge, `install.ts`.

import { readFile } from "node:fs/promises";
import { createConnection } from "node:net";
import { homedir } from "node:os";
import { PassThrough, type Readable, Writable } from "node:stream";

import { encode, type Request, validateRequest } from "../protocol/index.ts";
import { MAX_FRAME_BYTES } from "../host/frame.ts";
import { INITIAL_LINE_STATE, splitLines } from "../host/lines.ts";
import { REQUEST_TIMEOUT_MS } from "../host/router.ts";
import { type Environment, explicitSocketPath } from "../host/socket-path.ts";
import {
  type CommandOutput,
  type ExecResult,
  makeNodeReadBundleId,
  makeNodeWhich,
  nodeRunProcess,
  nodeSpawnProcess,
  type ReadBundleId,
  type RunProcess,
  type SpawnProcess,
  type WhichProgram,
} from "./applescript.ts";
import { parseArguments, type RequestCommand, usageText } from "./arguments.ts";
import { discoverLiveHosts, resolveTarget } from "./discover.ts";
import { runFocus } from "./focus.ts";
import { runSetup, type SetupIo } from "./install.ts";
import { PROGRAM } from "./help.ts";
import {
  EXIT,
  type Outcome,
  output,
  requestFor,
  urlsFromText,
} from "./output.ts";
import { runReviewQueue } from "./review-queue.ts";
import { VERSION } from "./version.ts";
import { runWake, runWhich } from "./which.ts";

export type CommandIo = SetupIo & {
  /** The arguments after the program's path. */
  readonly args: readonly string[];
  readonly env: Environment;
  readonly stdin: Readable;
  readonly stdout: Writable;
  readonly stderr: Writable;
  /** How long to wait for the response line before giving up as `not-connected`. */
  readonly deadlineMs: number;
  readonly runProcess?: RunProcess;
  readonly spawnProcess?: SpawnProcess;
  readonly whichProgram?: WhichProgram;
  readonly readBundleId?: ReadBundleId;
  readonly sleepMs?: (ms: number) => Promise<void>;
  readonly clockSeconds?: () => number;
};

/**
 * How long the command waits for its answer: the host answers every
 * request within its own 120 seconds, and the margin covers the trip.
 */
export const RESPONSE_DEADLINE_MS = REQUEST_TIMEOUT_MS + 10_000;

const write = (stream: Writable, text: string): Promise<void> =>
  text === ""
    ? Promise.resolve()
    : new Promise((resolve) => stream.write(text, () => resolve()));

const readAll = async (stream: Readable): Promise<string> => {
  const chunks: Uint8Array[] = [];
  for await (const chunk of stream) {
    chunks.push(chunk as Uint8Array);
  }
  return Buffer.concat(chunks).toString("utf8");
};

const messageOf = (error: unknown): string =>
  error instanceof Error ? error.message : String(error);

/** `set`'s URLs, from its arguments, its file or standard input. */
const readUrls = async (
  command: RequestCommand,
  stdin: Readable,
): Promise<readonly string[]> => {
  if (command.command !== "set") {
    return [];
  }
  if (command.urls.kind === "arguments") {
    return command.urls.urls;
  }
  const text =
    command.urls.path === "-"
      ? await readAll(stdin)
      : await readFile(command.urls.path, "utf8");
  return urlsFromText(text);
};

/**
 * Sends the request line and reads the first response line. A connection
 * that fails, closes before a whole line, or brings no line within
 * `deadlineMs`, is `not-connected`.
 */
const exchange = (
  path: string,
  request: Request,
  deadlineMs: number,
): Promise<Outcome> =>
  new Promise((resolve) => {
    let lines = INITIAL_LINE_STATE;
    let settled = false;
    const settle = (outcome: Outcome): void => {
      if (!settled) {
        settled = true;
        clearTimeout(deadline);
        socket.destroy();
        resolve(outcome);
      }
    };
    const deadline = setTimeout(
      () =>
        settle({
          kind: "not-connected",
          message: `the host at ${path} did not answer within ${deadlineMs / 1000} seconds`,
        }),
      deadlineMs,
    );
    const socket = createConnection(path, () => {
      socket.write(encode(request));
    });
    socket.on("data", (chunk: Uint8Array) => {
      const split = splitLines(lines, chunk, MAX_FRAME_BYTES);
      lines = split.state;
      const [line] = split.lines;
      if (line !== undefined) {
        settle({ kind: "line", line });
      } else if (split.overflow) {
        settle({
          kind: "not-connected",
          message: `the host's response is longer than ${MAX_FRAME_BYTES} bytes`,
        });
      }
    });
    socket.on("error", (error) => {
      settle({
        kind: "not-connected",
        message: `no host answers on ${path}: ${messageOf(error)}`,
      });
    });
    socket.on("close", () => {
      settle({
        kind: "not-connected",
        message: `the host at ${path} closed the connection without answering`,
      });
    });
  });

const defaultSleepMs = (ms: number): Promise<void> =>
  new Promise((resolve) => setTimeout(resolve, ms));

const defaultClockSeconds = (): number => performance.now() / 1000;

const captureBuffer = (): {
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

const finish = async (
  io: Pick<CommandIo, "stdout" | "stderr">,
  result: CommandOutput,
): Promise<number> => {
  await write(io.stdout, result.stdout);
  await write(io.stderr, result.stderr);
  return result.status;
};

const makeBrowserIo = (io: CommandIo) => {
  const runProcess = io.runProcess ?? nodeRunProcess;
  const sleepMs = io.sleepMs ?? defaultSleepMs;
  return {
    platform: io.platform,
    home: io.env.HOME ?? homedir(),
    runProcess,
    readBundleId: io.readBundleId ?? makeNodeReadBundleId(runProcess),
    sleepSeconds: (seconds: number) => sleepMs(seconds * 1000),
    clockSeconds: io.clockSeconds ?? defaultClockSeconds,
  };
};

/** Runs the command and resolves to its exit status once its output is written. */
export const runCommand = async (io: CommandIo): Promise<number> => {
  const invocation = parseArguments(io.args);
  switch (invocation.kind) {
    case "help":
      await write(io.stdout, invocation.text);
      return EXIT.success;
    case "version":
      await write(io.stdout, `${PROGRAM} ${VERSION}\n`);
      return EXIT.success;
    case "usage-error":
      await write(
        io.stderr,
        usageText(invocation.message, invocation.subcommand),
      );
      return EXIT.usage;
    case "run":
      break;
  }
  const { command } = invocation;
  switch (command.command) {
    case "install":
    case "uninstall":
      return finish(io, await runSetup(command, io));
    case "which":
      return finish(io, await runWhich(command.action, makeBrowserIo(io)));
    case "wake":
      return finish(io, await runWake(command.options, makeBrowserIo(io)));
    case "focus":
      return finish(
        io,
        await runFocus(command.options, {
          platform: io.platform,
          runProcess: io.runProcess ?? nodeRunProcess,
        }),
      );
    case "review-queue": {
      const runProcess = io.runProcess ?? nodeRunProcess;
      const pathEnv = (io.env as Readonly<Record<string, string | undefined>>)
        .PATH;
      return finish(
        io,
        await runReviewQueue(command.options, {
          runProcess,
          spawnProcess: io.spawnProcess ?? nodeSpawnProcess,
          which: io.whichProgram ?? makeNodeWhich(pathEnv),
          sleepMs: io.sleepMs ?? defaultSleepMs,
          readQueueText: (file) =>
            file === undefined || file === "-"
              ? readAll(io.stdin)
              : readFile(file, "utf8"),
          runTabGroup: async (args): Promise<ExecResult> => {
            const out = captureBuffer();
            const err = captureBuffer();
            const stdin = new PassThrough();
            stdin.end();
            const exit = await runCommand({
              ...io,
              args,
              stdin,
              stdout: out.stream,
              stderr: err.stream,
            });
            return { exit, stdout: out.text(), stderr: err.text() };
          },
        }),
      );
    }
    case "set":
    case "get":
    case "status":
      break;
  }
  const subcommand = command.command;
  const urls = await readUrls(command, io.stdin).then(
    (value) => ({ ok: true as const, value }),
    (error: unknown) => ({ ok: false as const, error: messageOf(error) }),
  );
  if (!urls.ok) {
    await write(
      io.stderr,
      usageText(`cannot read the URLs: ${urls.error}`, subcommand),
    );
    return EXIT.usage;
  }
  const request = validateRequest(requestFor(command, urls.value));
  if (!request.ok) {
    await write(io.stderr, usageText(request.error.error.message, subcommand));
    return EXIT.usage;
  }
  const explicit = explicitSocketPath(io.env, command.socket);
  if (!explicit.ok) {
    await write(io.stderr, usageText(explicit.error, subcommand));
    return EXIT.usage;
  }
  let targetPath: string;
  let resolvedBrowser = command.browser;
  if (explicit.value !== null) {
    targetPath = explicit.value;
  } else {
    const discovered = await discoverLiveHosts(io.env);
    if (!discovered.ok) {
      await write(io.stderr, usageText(discovered.error, subcommand));
      return EXIT.usage;
    }
    const target = resolveTarget(discovered.value, {
      ...(command.browser === undefined ? {} : { browser: command.browser }),
      ...(command.pid === undefined ? {} : { pid: command.pid }),
    });
    if (target.kind === "none") {
      const result = output(
        command,
        { kind: "not-connected", message: target.message },
        VERSION,
      );
      await write(io.stdout, result.stdout);
      await write(io.stderr, result.stderr);
      return result.status;
    }
    if (target.kind === "ambiguous") {
      const result = output(
        command,
        { kind: "ambiguous-browser", message: target.message },
        VERSION,
      );
      await write(io.stdout, result.stdout);
      await write(io.stderr, result.stderr);
      return result.status;
    }
    targetPath = target.host.path;
    resolvedBrowser = target.host.browser;
  }
  const result = output(
    command,
    await exchange(targetPath, request.value, io.deadlineMs),
    VERSION,
    resolvedBrowser,
  );
  await write(io.stdout, result.stdout);
  await write(io.stderr, result.stderr);
  return result.status;
};
