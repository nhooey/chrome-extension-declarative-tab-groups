// Standalone AppleScript templates, read from `spec/applescript/` when
// running from source and inlined at bundle time by `scripts/build.ts`.

import { readFileSync } from "node:fs";

export const APPLESCRIPT_FILES = {
  focus: "focus.applescript",
  windows: "windows.applescript",
  guarded: "guarded.applescript",
} as const;

export type ApplescriptName = keyof typeof APPLESCRIPT_FILES;

const loadTemplate = (file: string): string =>
  readFileSync(
    new URL(`../../../../spec/applescript/${file}`, import.meta.url),
    "utf8",
  ).trimEnd();

export const APPLESCRIPT_TEMPLATES: Readonly<Record<ApplescriptName, string>> =
  {
    focus: loadTemplate(APPLESCRIPT_FILES.focus),
    windows: loadTemplate(APPLESCRIPT_FILES.windows),
    guarded: loadTemplate(APPLESCRIPT_FILES.guarded),
  };

/** Replaces `__KEY__` placeholders in a standalone AppleScript template. Pure. */
export const renderApplescript = (
  name: ApplescriptName,
  values: Readonly<Record<string, string>>,
): string =>
  Object.entries(values).reduce(
    (script, [key, value]) => script.replaceAll(`__${key}__`, value),
    APPLESCRIPT_TEMPLATES[name],
  );
