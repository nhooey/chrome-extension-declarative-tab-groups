// CLI plugin discovery and execution (`declarative-tab-groups-<name>` on PATH).

import { spawn } from "node:child_process";
import { constants } from "node:fs";
import { access, stat } from "node:fs/promises";
import { delimiter, join } from "node:path";

import { PROGRAM } from "./help.ts";

const PLUGIN_NAME_RE = /^[a-z0-9][a-z0-9-]*$/;

export type FindPlugin = (
  name: string,
  pathEnv: string | undefined,
) => Promise<string | null>;

export type RunPlugin = (
  executable: string,
  args: readonly string[],
  env: Readonly<Record<string, string | undefined>>,
  entry: string,
) => Promise<number>;

/** Whether `name` is a valid CLI plugin subcommand name. */
export const isValidPluginName = (name: string): boolean =>
  PLUGIN_NAME_RE.test(name);

/** The executable filename on `PATH` for plugin `name`. */
export const pluginExecutableName = (name: string): string =>
  `${PROGRAM}-${name}`;

const isExecutableFile = async (filePath: string): Promise<boolean> => {
  try {
    const info = await stat(filePath);
    if (!info.isFile()) {
      return false;
    }
    await access(filePath, constants.X_OK);
    return true;
  } catch {
    return false;
  }
};

/** Resolves `declarative-tab-groups-<name>` on `PATH`, or `null` if absent. */
export const findPlugin: FindPlugin = async (name, pathEnv) => {
  if (!isValidPluginName(name) || !pathEnv) {
    return null;
  }
  const filename = pluginExecutableName(name);
  for (const dir of pathEnv.split(delimiter)) {
    if (dir === "") {
      continue;
    }
    const candidate = join(dir, filename);
    if (await isExecutableFile(candidate)) {
      return candidate;
    }
  }
  return null;
};

/** Runs a resolved plugin executable with inherited stdio and returns its exit code. */
export const runPluginProcess: RunPlugin = (executable, args, env, entry) =>
  new Promise((resolve) => {
    const child = spawn(executable, [...args], {
      stdio: "inherit",
      env: {
        ...env,
        DECLARATIVE_TAB_GROUPS_BIN: entry,
      },
    });
    child.on("error", () => resolve(1));
    child.on("close", (code, signal) => {
      if (code !== null) {
        resolve(code);
        return;
      }
      resolve(signal === null ? 1 : 128);
    });
  });
