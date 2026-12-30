// `focus`: bring the first running Chromium-family browser tab whose URL
// starts with a given prefix to the front via AppleScript (macOS only).

import type { CommandOutput, RunProcess } from "./applescript.ts";
import { renderApplescript } from "./applescript-templates.ts";
import { EXIT } from "./output.ts";

/** Default Chromium-family browsers searched when no `--app` is passed. */
export const DEFAULT_FOCUS_APPS = [
  "Google Chrome",
  "Brave Browser",
  "Chromium",
  "Microsoft Edge",
  "Vivaldi",
  "Google Chrome Beta",
  "Google Chrome Canary",
] as const;

export type FocusOptions = {
  readonly prefix: string;
  readonly apps: readonly string[];
};

export type FocusIo = {
  readonly platform: string;
  readonly runProcess: RunProcess;
};

/**
 * AppleScript that focuses the first tab in `appName` whose URL starts with
 * `argv[1]`, returning `"yes"` if matched or `"no"` otherwise. Pure.
 */
export const focusScript = (appName: string): string =>
  renderApplescript("focus", { APP: appName.replace(/"/g, "") });

/** Runs `focus`, checking only running browsers so AppleScript never launches one. */
export const runFocus = async (
  options: FocusOptions,
  io: FocusIo,
): Promise<CommandOutput> => {
  if (io.platform !== "darwin") {
    return {
      stdout: "",
      stderr: "declarative-tab-groups focus: macOS only\n",
      status: EXIT.usage,
    };
  }
  const apps = options.apps.length > 0 ? options.apps : DEFAULT_FOCUS_APPS;
  for (const name of apps) {
    const running = await io.runProcess([
      "pgrep",
      "-qf",
      `/${name}.app/Contents/MacOS/${name}`,
    ]);
    if (running === null || running.exit !== 0) {
      continue;
    }
    const result = await io.runProcess([
      "osascript",
      "-e",
      focusScript(name),
      options.prefix,
    ]);
    if (
      result !== null &&
      result.exit === 0 &&
      result.stdout.trim() === "yes"
    ) {
      return {
        stdout: `focused in ${name}\n`,
        stderr: "",
        status: EXIT.success,
      };
    }
  }
  return {
    stdout: "",
    stderr: `no tab starts with ${options.prefix} in a running one of: ${apps.join(" ")}\n`,
    status: EXIT.failure,
  };
};
