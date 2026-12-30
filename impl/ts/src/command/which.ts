// `which` and `wake`: inspect running Chromium-family browser windows via
// AppleScript, resolve app names/paths to supported bundle IDs, and wake a
// browser without taking focus (macOS only).

import { basename, join } from "node:path";

import type { CommandOutput, ReadBundleId, RunProcess } from "./applescript.ts";
import { renderApplescript } from "./applescript-templates.ts";
import { EXIT } from "./output.ts";

/** Each browser `which` and `wake` read, by bundle ID, with its display name. */
export const BUNDLE_IDS: Readonly<Record<string, string>> = {
  "com.google.Chrome": "Google Chrome",
  "com.brave.Browser": "Brave Browser",
  "com.microsoft.edgemac": "Microsoft Edge",
  "org.chromium.Chromium": "Chromium",
  "com.vivaldi.Vivaldi": "Vivaldi",
  "company.thebrowser.Browser": "Arc",
};

export const APPS: readonly string[] = Object.values(BUNDLE_IDS);

export const WAKE_MODES = ["window", "launch", "off"] as const;
export type WakeMode = (typeof WAKE_MODES)[number];

export const DEFAULT_WAKE_MODE: WakeMode = "window";
export const POLL_SECONDS = 0.5;
export const LAUNCH_SECONDS = 15;
export const SETTLE_SECONDS = 15;
export const STOPPED = "stopped";

export type BrowserWindow = {
  readonly id: string;
  readonly givenName: string;
  readonly title: string;
  readonly urls: readonly string[];
};

export type AppWindows = {
  readonly app: string;
  readonly windows: readonly BrowserWindow[];
};

export type ResolvedApp = {
  readonly name: string;
  readonly bundleId: string;
  readonly path: string;
};

export type ResolveResult =
  | { readonly ok: true; readonly app: ResolvedApp }
  | { readonly ok: false; readonly reason: string };

export type WhichAction =
  | { readonly mode: "marker"; readonly marker: string }
  | { readonly mode: "list"; readonly urls: boolean }
  | { readonly mode: "resolve"; readonly app: string };

export type WakeOptions = {
  readonly app: string;
  readonly mode: WakeMode;
  readonly settle: number;
  readonly neverUse: readonly string[];
};

export type BrowserIo = {
  readonly platform: string;
  readonly home: string;
  readonly runProcess: RunProcess;
  readonly readBundleId: ReadBundleId;
  readonly sleepSeconds: (seconds: number) => Promise<void>;
  readonly clockSeconds: () => number;
};

/**
 * AppleScript that returns one tab-separated line per window:
 * `id`, `given name`, `name`, then every tab URL. Pure.
 */
export const windowsScript = (app: string): string =>
  renderApplescript("windows", { APP: app });

/** Parses `windowsScript` output into window records, skipping blank lines. Pure. */
export const parseWindows = (out: string): readonly BrowserWindow[] =>
  out
    .split(/\r?\n/)
    .filter((line) => line !== "")
    .map((line) => {
      const fields = line.split("\t");
      return {
        id: fields[0] ?? "",
        givenName: fields[1] ?? "",
        title: fields[2] ?? "",
        urls: fields.slice(3),
      };
    });

/** Formats `--list` output: one line per window, and under `--urls` each tab URL prefixed with a tab. Pure. */
export const listLines = (
  found: readonly AppWindows[],
  urls: boolean,
): readonly string[] =>
  found.flatMap(({ app, windows }) =>
    windows.flatMap((win) => [
      `${app}\t${win.id}\t${win.givenName}\t${win.title}`,
      ...(urls ? win.urls.map((url) => `\t${url}`) : []),
    ]),
  );

/** Formats marker-search output: one line per window with a tab URL containing `marker`. Pure. */
export const markerLines = (
  found: readonly AppWindows[],
  marker: string,
): readonly string[] =>
  found.flatMap(({ app, windows }) =>
    windows
      .filter((win) => win.urls.some((url) => url.includes(marker)))
      .map((win) => `${app}\t${win.id}\t${win.givenName}\t${win.title}`),
  );

/** Spotlight query for application bundles named `<name>.app`. Pure. */
export const appQuery = (name: string): string =>
  `kMDItemContentType == "com.apple.application-bundle" && kMDItemFSName == "${name}.app"`;

const stripAppSuffix = (value: string): string =>
  value.toLowerCase().endsWith(".app") ? value.slice(0, -4) : value;

/** Expands a leading `~` or `~/` using `home`; returns `null` for `~otheruser`. Pure. */
export const expandTilde = (input: string, home: string): string | null => {
  if (input === "~") {
    return home;
  }
  if (input.startsWith("~/")) {
    return join(home, input.slice(2));
  }
  if (input.startsWith("~")) {
    return null;
  }
  return input;
};

/** Lowercased forms of a `--never-use` entry, with and without a `.app` suffix. Pure. */
export const entryKeys = (entry: string): ReadonlySet<string> => {
  const folded = entry.toLowerCase();
  return new Set([folded, stripAppSuffix(folded)]);
};

const KNOWN_BY_KEY: ReadonlyMap<string, string> = new Map(
  Object.entries(BUNDLE_IDS).flatMap(([bundleId, name]) => [
    [bundleId.toLowerCase(), bundleId],
    [name.toLowerCase(), bundleId],
  ]),
);

/**
 * The bundle ID a `--never-use` entry refers to: a known browser's bundle ID
 * or name (case-insensitive), or the bundle ID at an entry's path; else `null`.
 */
export const entryBundleId = async (
  entry: string,
  readBundleId: ReadBundleId,
  home: string,
): Promise<string | null> => {
  for (const key of entryKeys(entry)) {
    const known = KNOWN_BY_KEY.get(key);
    if (known !== undefined) {
      return known;
    }
  }
  if (!entry.includes("/") && !entry.startsWith("~")) {
    return null;
  }
  const expanded = expandTilde(entry, home);
  return expanded === null ? null : readBundleId(expanded);
};

/**
 * Returns the first `--never-use` entry matching `app` (ignoring case and
 * `.app` suffix) by name, bundle ID, path, bundle file name, or the bundle ID
 * at the entry's path; else `null`.
 */
export const neverToUse = async (
  app: ResolvedApp,
  entries: readonly string[],
  readBundleId: ReadBundleId,
  home: string,
): Promise<string | null> => {
  const own = new Set(
    [app.name, app.bundleId, app.path, stripAppSuffix(basename(app.path))].map(
      (value) => value.toLowerCase(),
    ),
  );
  for (const entry of entries) {
    const keys = entryKeys(entry);
    for (const key of keys) {
      if (own.has(key)) {
        return entry;
      }
    }
    if ((await entryBundleId(entry, readBundleId, home)) === app.bundleId) {
      return entry;
    }
  }
  return null;
};

/**
 * AppleScript that evaluates `expression` inside `target` only if it is
 * running, otherwise returns `STOPPED`. Checking and acting in one script
 * prevents a race where `tell` would launch a quitting app. Pure.
 */
export const guardedScript = (target: string, expression: string): string =>
  renderApplescript("guarded", {
    TARGET: target,
    EXPRESSION: expression,
    STOPPED,
  });

const runOsascript = async (
  script: string,
  runProcess: RunProcess,
): Promise<string | null> => {
  const result = await runProcess(["osascript", "-e", script]);
  return result !== null && result.exit === 0 ? result.stdout : null;
};

/** Resolves an app path or Spotlight name to a supported browser bundle. */
export const resolveApp = async (
  app: string,
  io: Pick<BrowserIo, "home" | "runProcess" | "readBundleId">,
): Promise<ResolveResult> => {
  const name = app.endsWith(".app") ? app.slice(0, -4) : app;
  let path: string;
  if (app.includes("/") || app.startsWith("~")) {
    const expanded = expandTilde(app, io.home);
    if (expanded === null) {
      return { ok: false, reason: `not an app path: ${JSON.stringify(app)}` };
    }
    path = expanded;
  } else if (name === "" || /["\\*]/.test(name)) {
    return { ok: false, reason: `not an app name: ${JSON.stringify(app)}` };
  } else {
    const result = await io.runProcess(["mdfind", appQuery(name)]);
    if (result === null || result.exit !== 0) {
      return {
        ok: false,
        reason: `Spotlight (mdfind) failed looking up ${name}; set its path instead`,
      };
    }
    const paths = [
      ...new Set(result.stdout.split(/\r?\n/).filter((line) => line !== "")),
    ];
    if (paths.length === 0) {
      return {
        ok: false,
        reason: `no app named ${name}.app found by Spotlight; set its path instead`,
      };
    }
    if (paths.length > 1) {
      return {
        ok: false,
        reason: `${paths.length} apps named ${name}.app: ${paths.join(", ")}; set the path of the one to use`,
      };
    }
    path = paths[0] ?? "";
  }
  const bundleId = await io.readBundleId(path);
  if (bundleId === null) {
    return { ok: false, reason: `${path} has no bundle id; is it an app?` };
  }
  const browser = BUNDLE_IDS[bundleId];
  if (browser === undefined) {
    return {
      ok: false,
      reason: `${path} (${bundleId}) is none of the browsers this script reads: ${APPS.join(", ")}`,
    };
  }
  return { ok: true, app: { name: browser, bundleId, path } };
};

/** Queries every running Chromium-family app for its open windows and tabs. */
export const runningApps = async (
  runProcess: RunProcess,
): Promise<{
  readonly apps: readonly AppWindows[];
  readonly stderr: string;
}> => {
  const apps: AppWindows[] = [];
  const warnings: string[] = [];
  for (const app of APPS) {
    const running = await runOsascript(
      `application "${app}" is running`,
      runProcess,
    );
    if ((running ?? "").trim() !== "true") {
      continue;
    }
    const out = await runOsascript(windowsScript(app), runProcess);
    if (out === null) {
      warnings.push(
        `declarative-tab-groups which: ${app} is running but did not answer; skipped\n`,
      );
      continue;
    }
    apps.push({ app, windows: parseWindows(out) });
  }
  return { apps, stderr: warnings.join("") };
};

/** Gives `app` a window if it has none, launching it first only under `launch`. */
export const wakeApp = async (
  app: ResolvedApp,
  mode: WakeMode,
  settle: number,
  io: Pick<BrowserIo, "runProcess" | "sleepSeconds" | "clockSeconds">,
): Promise<{ readonly status: number; readonly line: string }> => {
  const target = `application id "${app.bundleId}"`;
  const ask = async (expression: string): Promise<string | null> => {
    const out = await runOsascript(
      guardedScript(target, expression),
      io.runProcess,
    );
    return out === null ? null : out.trim();
  };
  const hasWindow = async (): Promise<boolean> => {
    const count = await ask("count windows");
    return count !== null && count !== STOPPED && count !== "0";
  };

  if (mode === "off") {
    return {
      status: EXIT.failure,
      line: `wake is off; ${app.name} left as it is`,
    };
  }
  const isRunning =
    (
      (await runOsascript(`${target} is running`, io.runProcess)) ?? ""
    ).trim() === "true";
  const launched = !isRunning;
  if (launched) {
    if (mode !== "launch") {
      return {
        status: EXIT.failure,
        line: `${app.name} is not running, and wake --mode window never launches it`,
      };
    }
    const opened = await io.runProcess(["open", "-g", app.path]);
    if (opened === null || opened.exit !== 0) {
      return { status: EXIT.failure, line: `could not launch ${app.path}` };
    }
    const deadline = io.clockSeconds() + LAUNCH_SECONDS;
    while (!(await hasWindow()) && io.clockSeconds() < deadline) {
      await io.sleepSeconds(POLL_SECONDS);
    }
  }
  const count = await ask("count windows");
  if (count === STOPPED) {
    return {
      status: EXIT.failure,
      line: launched
        ? `${app.name} did not start within ${LAUNCH_SECONDS} s`
        : `${app.name} quit`,
    };
  }
  if (count === null || !/^\d+$/.test(count)) {
    return {
      status: EXIT.failure,
      line: `${app.name} did not answer; the terminal may lack Automation permission for it`,
    };
  }
  const opening = count === "0";
  const windowId = await ask(
    opening ? "id of (make new window)" : "id of window 1",
  );
  if (!windowId || windowId === STOPPED) {
    return {
      status: EXIT.failure,
      line: `${app.name} did not give a window id`,
    };
  }
  const action = launched ? "launched" : opening ? "opened" : "already-open";
  if (action !== "already-open") {
    await io.sleepSeconds(settle);
  }
  return { status: EXIT.success, line: `${app.name}\t${windowId}\t${action}` };
};

/** Runs `which` (marker search, `--list [--urls]`, or `resolve --app`). */
export const runWhich = async (
  action: WhichAction,
  io: BrowserIo,
): Promise<CommandOutput> => {
  if (io.platform !== "darwin") {
    return {
      stdout: "",
      stderr:
        "declarative-tab-groups which: macOS only (it uses AppleScript)\n",
      status: EXIT.usage,
    };
  }
  switch (action.mode) {
    case "resolve": {
      const resolved = await resolveApp(action.app, io);
      if (!resolved.ok) {
        return {
          stdout: "",
          stderr: `declarative-tab-groups which: ${resolved.reason}\n`,
          status: EXIT.failure,
        };
      }
      return {
        stdout: `${resolved.app.name}\t${resolved.app.bundleId}\t${resolved.app.path}\n`,
        stderr: "",
        status: EXIT.success,
      };
    }
    case "list": {
      const { apps, stderr } = await runningApps(io.runProcess);
      const lines = listLines(apps, action.urls);
      return {
        stdout: lines.length === 0 ? "" : `${lines.join("\n")}\n`,
        stderr,
        status: EXIT.success,
      };
    }
    case "marker": {
      const { apps, stderr } = await runningApps(io.runProcess);
      const hits = markerLines(apps, action.marker);
      return {
        stdout: hits.length === 0 ? "" : `${hits.join("\n")}\n`,
        stderr,
        status: hits.length > 0 ? EXIT.success : EXIT.failure,
      };
    }
  }
};

/** Runs `wake`. */
export const runWake = async (
  options: WakeOptions,
  io: BrowserIo,
): Promise<CommandOutput> => {
  if (io.platform !== "darwin") {
    return {
      stdout: "",
      stderr: "declarative-tab-groups wake: macOS only (it uses AppleScript)\n",
      status: EXIT.usage,
    };
  }
  if (options.mode === "off") {
    return {
      stdout: "",
      stderr: "declarative-tab-groups wake: wake is off; nothing done\n",
      status: EXIT.failure,
    };
  }
  const resolved = await resolveApp(options.app, io);
  if (!resolved.ok) {
    return {
      stdout: "",
      stderr: `declarative-tab-groups wake: ${resolved.reason}\n`,
      status: EXIT.failure,
    };
  }
  const refused = await neverToUse(
    resolved.app,
    options.neverUse,
    io.readBundleId,
    io.home,
  );
  if (refused !== null) {
    return {
      stdout: "",
      stderr: `declarative-tab-groups wake: refusing to wake ${resolved.app.name}: it matches --never-use ${refused}\n`,
      status: EXIT.usage,
    };
  }
  const warnings: string[] = [];
  for (const entry of options.neverUse) {
    if ((await entryBundleId(entry, io.readBundleId, io.home)) === null) {
      warnings.push(
        `declarative-tab-groups wake: --never-use ${entry} names no browser this script reads; ignored\n`,
      );
    }
  }
  const woken = await wakeApp(resolved.app, options.mode, options.settle, io);
  if (woken.status === EXIT.success) {
    return {
      stdout: `${woken.line}\n`,
      stderr: warnings.join(""),
      status: EXIT.success,
    };
  }
  return {
    stdout: "",
    stderr: `${warnings.join("")}declarative-tab-groups wake: ${woken.line}\n`,
    status: woken.status,
  };
};
