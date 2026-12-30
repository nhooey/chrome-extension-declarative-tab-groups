import { readFileSync } from "node:fs";

export const APPLESCRIPT_FILES = {
  focus: "focus.applescript",
  windows: "windows.applescript",
  guarded: "guarded.applescript",
};

const loadTemplate = (file) =>
  readFileSync(
    new URL(`../../../../../spec/applescript/${file}`, import.meta.url),
    "utf8",
  ).trimEnd();

export const APPLESCRIPT_TEMPLATES = {
  focus: loadTemplate(APPLESCRIPT_FILES.focus),
  windows: loadTemplate(APPLESCRIPT_FILES.windows),
  guarded: loadTemplate(APPLESCRIPT_FILES.guarded),
};
