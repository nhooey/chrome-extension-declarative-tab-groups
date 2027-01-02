// The command's edge: reads `--where-from` / `--from` payloads, validates
// protocol `2` requests, discovers live host sockets, exchanges one NDJSON
// line, and renders the response.

import { readFile } from "node:fs/promises";
import { createConnection } from "node:net";
import type { Readable, Writable } from "node:stream";

import { MAX_FRAME_BYTES } from "../host/frame.ts";
import { INITIAL_LINE_STATE, splitLines } from "../host/lines.ts";
import { REQUEST_TIMEOUT_MS } from "../host/router.ts";
import { type Environment, explicitSocketPath } from "../host/socket-path.ts";
import { encode, type Request, validateRequest } from "../protocol/index.ts";
import { parseArguments, type RequestCommand, usageText } from "./arguments.ts";
import { discoverLiveHosts, resolveTarget } from "./discover.ts";
import { PROGRAM } from "./help.ts";
import { runSetup, type SetupIo } from "./install.ts";
import {
  buildRawRequest,
  EXIT,
  type Outcome,
  type Output,
  output,
} from "./output.ts";
import {
  findPlugin as defaultFindPlugin,
  type FindPlugin,
  isValidPluginName,
  type RunPlugin,
  runPluginProcess,
} from "./plugin.ts";
import { VERSION } from "./version.ts";

export type CommandIo = SetupIo & {
  readonly args: readonly string[];
  readonly env: Environment;
  readonly stdin: Readable;
  readonly stdout: Writable;
  readonly stderr: Writable;
  readonly deadlineMs: number;
  readonly findPlugin?: FindPlugin;
  readonly runPlugin?: RunPlugin;
};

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

const readPayloadText = async (
  command: RequestCommand,
  stdin: Readable,
): Promise<string | undefined> => {
  if (command.command === "status") {
    return undefined;
  }
  if (command.command === "query") {
    if (command.where === undefined) {
      return undefined;
    }
    if (command.where.kind === "inline") {
      return command.where.text;
    }
    return command.where.path === "-"
      ? readAll(stdin)
      : readFile(command.where.path, "utf8");
  }
  return command.from === "-" ? readAll(stdin) : readFile(command.from, "utf8");
};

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

const finish = async (
  io: Pick<CommandIo, "stdout" | "stderr">,
  result: Output,
): Promise<number> => {
  await write(io.stdout, result.stdout);
  await write(io.stderr, result.stderr);
  return result.status;
};

export const runCommand = async (io: CommandIo): Promise<number> => {
  const invocation = parseArguments(io.args);
  switch (invocation.kind) {
    case "help":
      await write(io.stdout, invocation.text);
      return EXIT.success;
    case "version":
      await write(io.stdout, `${PROGRAM} ${VERSION}\n`);
      return EXIT.success;
    case "usage-error": {
      const [first, ...rest] = io.args;
      if (
        invocation.subcommand === null &&
        first !== undefined &&
        isValidPluginName(first)
      ) {
        const envRecord = io.env as Readonly<
          Record<string, string | undefined>
        >;
        const pluginPath = await (io.findPlugin ?? defaultFindPlugin)(
          first,
          envRecord.PATH,
        );
        if (pluginPath !== null) {
          return (io.runPlugin ?? runPluginProcess)(
            pluginPath,
            rest,
            envRecord,
            io.entry,
          );
        }
      }
      await write(
        io.stderr,
        usageText(invocation.message, invocation.subcommand),
      );
      return EXIT.usage;
    }
    case "run":
      break;
  }
  const { command } = invocation;
  switch (command.command) {
    case "install":
    case "uninstall":
      return finish(io, await runSetup(command, io));
    case "query":
    case "apply":
    case "status":
      break;
  }
  const subcommand = command.command;
  const payload = await readPayloadText(command, io.stdin).then(
    (value) => ({ ok: true as const, value }),
    (error: unknown) => ({ ok: false as const, error: messageOf(error) }),
  );
  if (!payload.ok) {
    await write(
      io.stderr,
      usageText(`cannot read input: ${payload.error}`, subcommand),
    );
    return EXIT.usage;
  }
  const raw = buildRawRequest(command, payload.value);
  if (!raw.ok) {
    await write(io.stderr, usageText(raw.error, subcommand));
    return EXIT.usage;
  }
  const request = validateRequest(raw.value);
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
  }
  const result = output(
    command,
    await exchange(targetPath, request.value, io.deadlineMs),
    VERSION,
  );
  await write(io.stdout, result.stdout);
  await write(io.stderr, result.stderr);
  return result.status;
};
