// Shared helpers for running external macOS commands (osascript, pgrep,
// mdfind, open, plutil, gh, afplay, terminal-notifier) and reading app
// bundle identifiers. I/O stays in the `node*` defaults; tests pass fakes.

import { execFile, spawn } from "node:child_process";
import { access, constants, readFile } from "node:fs/promises";
import { delimiter, join } from "node:path";

/** The result of running a child process to completion. */
export type ExecResult = {
  readonly exit: number;
  readonly stdout: string;
  readonly stderr: string;
};

/**
 * Runs a command and resolves to its exit status and output, or `null`
 * when the process could not be started or timed out.
 */
export type RunProcess = (
  argv: readonly string[],
  options?: { readonly timeoutMs?: number },
) => Promise<ExecResult | null>;

/** Starts a command without waiting for it to exit. */
export type SpawnProcess = (argv: readonly string[]) => void;

/** Whether an executable of `name` is available on `PATH`. */
export type WhichProgram = (name: string) => Promise<boolean>;

/** Reads `CFBundleIdentifier` from an application bundle's `Info.plist`. */
export type ReadBundleId = (appPath: string) => Promise<string | null>;

/** The output and exit status of a standalone subcommand. */
export type CommandOutput = {
  readonly stdout: string;
  readonly stderr: string;
  readonly status: number;
};

const DEFAULT_TIMEOUT_MS = 30_000;

/** Quotes a string as an AppleScript string literal. */
export const applescriptString = (value: string): string =>
  `"${value.replace(/\\/g, "\\\\").replace(/"/g, '\\"')}"`;

/**
 * Extracts `CFBundleIdentifier` from an XML `Info.plist` text, or `null`
 * if absent or malformed. Pure.
 */
export const parseXmlBundleId = (xml: string): string | null => {
  const match = xml.match(
    /<key>\s*CFBundleIdentifier\s*<\/key>\s*<string>([^<]+)<\/string>/,
  );
  const value = match?.[1]?.trim();
  return value ? value : null;
};

/** Default `RunProcess` backed by `node:child_process.execFile`. */
export const nodeRunProcess: RunProcess = (argv, options) => {
  const [file, ...args] = argv;
  if (file === undefined) {
    return Promise.resolve(null);
  }
  return new Promise((resolve) => {
    execFile(
      file,
      args,
      {
        encoding: "utf8",
        timeout: options?.timeoutMs ?? DEFAULT_TIMEOUT_MS,
        maxBuffer: 16 * 1024 * 1024,
      },
      (error, stdout, stderr) => {
        if (error === null) {
          resolve({ exit: 0, stdout, stderr });
          return;
        }
        const err = error as NodeJS.ErrnoException & {
          readonly killed?: boolean;
          readonly signal?: NodeJS.Signals | null;
          readonly status?: number;
          readonly code?: string | number;
        };
        if (err.killed || typeof err.code === "string") {
          resolve(null);
          return;
        }
        const exit = typeof err.code === "number" ? err.code : 1;
        resolve({ exit, stdout, stderr });
      },
    );
  });
};

/** Default `SpawnProcess` backed by `node:child_process.spawn`. */
export const nodeSpawnProcess: SpawnProcess = (argv) => {
  const [file, ...args] = argv;
  if (file === undefined) {
    return;
  }
  try {
    const child = spawn(file, args, {
      stdio: "ignore",
      detached: true,
    });
    child.on("error", () => {});
    child.unref();
  } catch {
    // Ignore spawn errors for fire-and-forget sounds.
  }
};

/** Default `WhichProgram` checking `PATH` entries for an executable file. */
export const makeNodeWhich =
  (pathEnv: string | undefined): WhichProgram =>
  async (name) => {
    if (name === "") {
      return false;
    }
    if (name.includes("/")) {
      return access(name, constants.X_OK).then(
        () => true,
        () => false,
      );
    }
    const dirs = (pathEnv ?? "").split(delimiter).filter((dir) => dir !== "");
    for (const dir of dirs) {
      const ok = await access(join(dir, name), constants.X_OK).then(
        () => true,
        () => false,
      );
      if (ok) {
        return true;
      }
    }
    return false;
  };

/**
 * Default `ReadBundleId`: reads `<appPath>/Contents/Info.plist`, parses XML
 * directly, and falls back to `plutil -convert json -o -` for binary plists.
 */
export const makeNodeReadBundleId =
  (run: RunProcess): ReadBundleId =>
  async (appPath) => {
    const plistPath = join(appPath, "Contents", "Info.plist");
    let raw: Buffer;
    try {
      raw = await readFile(plistPath);
    } catch {
      return null;
    }
    const header = raw.subarray(0, 6).toString("ascii");
    if (header !== "bplist") {
      return parseXmlBundleId(raw.toString("utf8"));
    }
    const converted = await run([
      "plutil",
      "-convert",
      "json",
      "-o",
      "-",
      plistPath,
    ]);
    if (converted === null || converted.exit !== 0) {
      return null;
    }
    try {
      const parsed: unknown = JSON.parse(converted.stdout);
      if (
        typeof parsed === "object" &&
        parsed !== null &&
        !Array.isArray(parsed)
      ) {
        const value = (parsed as Readonly<Record<string, unknown>>)
          .CFBundleIdentifier;
        return typeof value === "string" && value !== "" ? value : null;
      }
      return null;
    } catch {
      return null;
    }
  };
